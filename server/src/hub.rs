use std::{
    collections::HashMap,
    sync::{Arc, Mutex},
    time::Duration,
};

use axum::{
    extract::{
        State, WebSocketUpgrade,
        ws::{Message as Frame, Utf8Bytes, WebSocket},
    },
    http::StatusCode,
    response::Response,
};
use serde::{Deserialize, Serialize};
use tokio::{sync::mpsc, time};
use uuid::Uuid;

use crate::{
    App, auth::Session, browsers, chats, chats::Envelope, error::Error, keys::Blob,
    positions::Position, safety,
};

/// Eventos perdidos não são guardados: ao reconectar, o app busca o que faltou pela API.
#[derive(Serialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum Event {
    Envelope {
        envelope: Envelope,
    },
    Receipt {
        chat_id: Uuid,
        delivered_id: i64,
        read_id: i64,
    },
    Typing {
        chat_id: Uuid,
        user_id: Uuid,
    },
    Position {
        #[serde(flatten)]
        position: Position,
    },
    /// As pessoas da conversa mudaram: o app deve buscá-la de novo.
    Members {
        chat_id: Uuid,
    },
    /// O vínculo com o guardião ou os pedidos de aprovação mudaram.
    Guardian,
    /// Um navegador ligado a esta conta abriu ou fechou a página.
    Browser {
        id: Uuid,
        online: bool,
    },
    /// O que um navegador disse ao celular. O servidor não sabe abrir.
    BrowserData {
        id: Uuid,
        payload: Blob,
    },
}

struct Connection {
    id: Uuid,
    session: Uuid,
    sender: mpsc::Sender<Utf8Bytes>,
}

/// Conexões abertas neste processo. Com mais de uma réplica, os eventos
/// precisarão passar por Redis ou LISTEN/NOTIFY.
#[derive(Clone, Default)]
pub struct Hub {
    people: Arc<Mutex<HashMap<Uuid, Vec<Connection>>>>,
    pub browsers: browsers::Pages,
}

impl Hub {
    pub fn send(&self, user: Uuid, event: &Event) {
        let mut users = self.people.lock().unwrap();
        if let Some(connections) = users.get_mut(&user) {
            let text = Utf8Bytes::from(serde_json::to_string(event).expect("evento serializável"));
            // Quem não dá conta de receber é desconectado e se atualiza ao voltar.
            connections.retain(|c| c.sender.try_send(text.clone()).is_ok());
        }
    }

    pub fn send_all(&self, users: &[Uuid], event: &Event) {
        for user in users {
            self.send(*user, event);
        }
    }

    pub fn is_online(&self, user: Uuid) -> bool {
        self.people.lock().unwrap().contains_key(&user)
    }

    pub fn online(&self) -> usize {
        let users = self.people.lock().unwrap();
        users.values().filter(|c| !c.is_empty()).count()
    }

    /// O aparelho desta sessão está conectado.
    pub fn has_session(&self, user: Uuid, session: Uuid) -> bool {
        let users = self.people.lock().unwrap();
        users
            .get(&user)
            .is_some_and(|all| all.iter().any(|c| c.session == session))
    }

    /// Derruba as conexões da pessoa, menos as da sessão `except`. Os navegadores ligados a elas vão junto.
    pub fn close(&self, user: Uuid, except: Option<Uuid>) {
        if let Some(connections) = self.people.lock().unwrap().get_mut(&user) {
            connections.retain(|c| Some(c.session) == except);
        }
        self.browsers.close(user, except);
    }

    fn join(&self, session: &Session) -> (Uuid, mpsc::Receiver<Utf8Bytes>) {
        let (sender, receiver) = mpsc::channel(256);
        let id = Uuid::new_v4();
        self.people
            .lock()
            .unwrap()
            .entry(session.user_id)
            .or_default()
            .push(Connection {
                id,
                session: session.id,
                sender,
            });
        (id, receiver)
    }

    fn leave(&self, user: Uuid, connection: Uuid) {
        let mut users = self.people.lock().unwrap();
        if let Some(connections) = users.get_mut(&user) {
            connections.retain(|c| c.id != connection);
            if connections.is_empty() {
                users.remove(&user);
            }
        }
    }
}

pub async fn connect(State(app): State<App>, session: Session, ws: WebSocketUpgrade) -> Response {
    ws.max_message_size(64 * 1024)
        .on_upgrade(move |socket| run(app, session, socket))
}

#[derive(Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
enum Command {
    Typing {
        chat_id: Uuid,
    },
    /// O que o celular diz a um navegador ligado a ele.
    Browser {
        id: Uuid,
        payload: Blob,
    },
    /// Uma mensagem pela conexão que já está aberta, sem o custo de um pedido HTTP novo.
    Send {
        request_id: i64,
        chat_id: Uuid,
        #[serde(flatten)]
        message: chats::NewMessage,
    },
}

/// Resposta a um [`Command::Send`], só para quem pediu.
#[derive(Serialize)]
#[serde(tag = "type", rename_all = "snake_case")]
enum Reply {
    Sent {
        request_id: i64,
        id: i64,
        sent_at: i64,
    },
    Refused {
        request_id: i64,
        status: u16,
        code: &'static str,
        message: &'static str,
    },
}

async fn run(app: App, session: Session, mut socket: WebSocket) {
    let (connection, mut events) = app.hub.join(&session);
    browsers::phone_changed(&app, &session);
    let mut ping = time::interval(Duration::from_secs(25));
    let mut last_seen = time::Instant::now();
    loop {
        tokio::select! {
            event = events.recv() => {
                // Canal fechado: a sessão saiu ou ficou para trás.
                let Some(text) = event else { break };
                if socket.send(Frame::Text(text)).await.is_err() {
                    break;
                }
            }
            frame = socket.recv() => {
                let Some(Ok(frame)) = frame else { break };
                last_seen = time::Instant::now();
                if let Frame::Text(text) = frame {
                    let Some(reply) = handle(&app, &session, &text).await else { continue };
                    let reply = serde_json::to_string(&reply).expect("resposta serializável");
                    if socket.send(Frame::Text(reply.into())).await.is_err() {
                        break;
                    }
                }
            }
            _ = ping.tick() => {
                if last_seen.elapsed() > Duration::from_secs(60)
                    || socket.send(Frame::Ping(Default::default())).await.is_err()
                {
                    break;
                }
            }
        }
    }
    app.hub.leave(session.user_id, connection);
    browsers::phone_changed(&app, &session);
}

/// Não é um pedido HTTP, mas conta na monitoria como um: é por aqui que sai quase toda mensagem.
async fn send(
    app: &App,
    session: &Session,
    chat: Uuid,
    message: chats::NewMessage,
) -> Result<chats::Sent, (StatusCode, &'static str, &'static str)> {
    let work = async {
        let sent = chats::post(app, session, chat, message).await;
        sent.map_err(Error::describe)
    };
    let status = |sent: &Result<_, (StatusCode, _, _)>| match sent {
        Ok(_) => StatusCode::OK,
        Err((status, ..)) => *status,
    };
    let name = "Mensagem pela conexão aberta".into();
    app.monitor.serve(name, work, status).await
}

async fn handle(app: &App, session: &Session, text: &str) -> Option<Reply> {
    match serde_json::from_str(text).ok()? {
        Command::Typing { chat_id } => {
            let user_id = session.user_id;
            if let Ok(others) = chats::others(&app.db, chat_id, user_id).await
                && let Ok(mut db) = app.db.acquire().await
                && let Ok((false, false)) = safety::between(&mut db, chat_id, user_id).await
            {
                app.hub
                    .send_all(&others, &Event::Typing { chat_id, user_id });
            }
            None
        }
        Command::Browser { id, payload } => {
            app.hub.browsers.tell(session.id, id, payload);
            None
        }
        Command::Send {
            request_id,
            chat_id,
            message,
        } => Some(match send(app, session, chat_id, message).await {
            Ok(sent) => Reply::Sent {
                request_id,
                id: sent.id,
                sent_at: sent.sent_at,
            },
            Err((status, code, message)) => Reply::Refused {
                request_id,
                status: status.as_u16(),
                code,
                message,
            },
        }),
    }
}
