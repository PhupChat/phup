//! O Phup no navegador. A página não tem conta nem chaves de conversa: ela mostra o que está no
//! celular e pede a ele que envie. O servidor só leva os pacotes cifrados de um lado para o outro,
//! sem guardar nenhum.
//!
//! Para ligar os dois, a página cria um segredo e o mostra em um QR code. O segredo passa pela câmera
//! do celular, nunca por aqui.

use std::{
    collections::HashMap,
    net::SocketAddr,
    sync::{Arc, Mutex},
    time::Duration,
};

use axum::{
    Json,
    extract::{
        ConnectInfo, Path, State, WebSocketUpgrade,
        ws::{Message as Frame, Utf8Bytes, WebSocket},
    },
    http::{HeaderMap, StatusCode},
    response::Response,
};
use serde::{Deserialize, Serialize};
use sqlx::PgPool;
use tokio::{
    sync::mpsc,
    time::{self, Instant},
};
use uuid::Uuid;

use crate::{
    App,
    auth::{self, Session},
    error::{Error, Result},
    hub::Event,
    keys::Blob,
    push,
};

const MAX_BROWSERS: i64 = 4;
/// Páginas com o QR code à mostra, no total e por endereço.
const MAX_WAITING: usize = 5_000;
const MAX_WAITING_PER_IP: usize = 20;
/// Depois disso, a página mostra outro código.
const CODE_LIFE: Duration = Duration::from_secs(3 * 60);
const FIRST_FRAME: Duration = Duration::from_secs(10);
/// Um celular que não atende não é chamado sem parar.
const CALL_INTERVAL: Duration = Duration::from_secs(15);
const MAX_FRAME: usize = 64 * 1024;

/// O que a página recebe.
#[derive(Serialize)]
#[serde(tag = "type", rename_all = "snake_case")]
enum Notice<'a> {
    /// O código pode ser lido.
    Waiting,
    /// Um celular leu o código. O conteúdo só abre com o segredo que estava nele.
    Linked {
        payload: &'a Blob,
    },
    /// O celular está ou não conectado.
    Phone {
        online: bool,
    },
    Data {
        payload: &'a Blob,
    },
    /// Esta ligação não existe mais: é preciso ler um código novo.
    Unlinked,
}

impl Notice<'_> {
    fn text(&self) -> Utf8Bytes {
        serde_json::to_string(self)
            .expect("aviso serializável")
            .into()
    }
}

/// Uma página ligada a um celular.
#[derive(Clone, Copy)]
struct Owner {
    user: Uuid,
    session: Uuid,
}

struct Page {
    connection: Uuid,
    owner: Owner,
    sender: mpsc::Sender<Utf8Bytes>,
}

struct Waiting {
    ip: String,
    token_hash: String,
    sender: mpsc::Sender<Utf8Bytes>,
}

#[derive(Default)]
struct Open {
    linked: HashMap<Uuid, Page>,
    waiting: HashMap<Uuid, Waiting>,
}

/// As páginas abertas neste processo.
#[derive(Clone, Default)]
pub struct Pages(Arc<Mutex<Open>>);

impl Pages {
    /// Entrega à página o que o celular da sessão mandou.
    pub fn tell(&self, session: Uuid, id: Uuid, payload: Blob) {
        let mut open = self.0.lock().unwrap();
        let Some(page) = open.linked.get(&id) else {
            return;
        };
        if page.owner.session != session {
            return;
        }
        let text = Notice::Data { payload: &payload }.text();
        // Quem não dá conta de receber é desconectado e recomeça ao voltar.
        if page.sender.try_send(text).is_err() {
            open.linked.remove(&id);
        }
    }

    pub fn close(&self, user: Uuid, except: Option<Uuid>) {
        self.end(|_, owner| owner.user == user && Some(owner.session) != except);
    }

    fn end(&self, which: impl Fn(Uuid, Owner) -> bool) {
        self.0.lock().unwrap().linked.retain(|id, page| {
            let ended = which(*id, page.owner);
            if ended {
                let _ = page.sender.try_send(Notice::Unlinked.text());
            }
            !ended
        });
    }

    fn is_open(&self, id: Uuid) -> bool {
        self.0.lock().unwrap().linked.contains_key(&id)
    }

    fn wait(&self, id: Uuid, waiting: Waiting) -> bool {
        let mut open = self.0.lock().unwrap();
        let same_ip = open.waiting.values().filter(|w| w.ip == waiting.ip).count();
        if open.waiting.len() >= MAX_WAITING
            || same_ip >= MAX_WAITING_PER_IP
            || open.waiting.contains_key(&id)
        {
            return false;
        }
        open.waiting.insert(id, waiting);
        true
    }

    /// A página passa a ser desta conexão. Uma cópia aberta em outra aba perde a vez.
    fn join(&self, id: Uuid, owner: Owner, connection: Uuid, sender: mpsc::Sender<Utf8Bytes>) {
        self.0.lock().unwrap().linked.insert(
            id,
            Page {
                connection,
                owner,
                sender,
            },
        );
    }

    fn owns(&self, id: Uuid, connection: Uuid) -> bool {
        let open = self.0.lock().unwrap();
        open.linked
            .get(&id)
            .is_some_and(|p| p.connection == connection)
    }

    /// `false` se outra conexão já tinha tomado o lugar desta, ou se a ligação acabou.
    fn leave(&self, id: Uuid, connection: Uuid) -> bool {
        let mut open = self.0.lock().unwrap();
        let current = open
            .linked
            .get(&id)
            .is_some_and(|p| p.connection == connection);
        if current {
            open.linked.remove(&id);
        }
        current
    }
}

/// O celular entrou ou saiu do ar: conta às páginas ligadas a ele, e conta a ele quais estão abertas.
pub fn phone_changed(app: &App, session: &Session) {
    let online = app.hub.has_session(session.user_id, session.id);
    let ids: Vec<Uuid> = {
        let open = app.hub.browsers.0.lock().unwrap();
        let mine = open
            .linked
            .iter()
            .filter(|(_, p)| p.owner.session == session.id);
        mine.map(|(id, page)| {
            let _ = page.sender.try_send(Notice::Phone { online }.text());
            *id
        })
        .collect()
    };
    if online {
        for id in ids {
            app.hub
                .send(session.user_id, &Event::Browser { id, online: true });
        }
    }
}

#[derive(Serialize, sqlx::FromRow)]
pub struct Browser {
    id: Uuid,
    /// Milissegundos desde 1970.
    created_at: i64,
    last_used_at: i64,
    #[sqlx(default)]
    online: bool,
}

pub async fn list(State(app): State<App>, session: Session) -> Result<Json<Vec<Browser>>> {
    let mut all: Vec<Browser> = sqlx::query_as(
        "SELECT id, (extract(epoch FROM created_at) * 1000)::bigint AS created_at,
                (extract(epoch FROM last_used_at) * 1000)::bigint AS last_used_at
         FROM browsers WHERE session_id = $1 ORDER BY created_at",
    )
    .bind(session.id)
    .fetch_all(&app.db)
    .await?;
    for browser in &mut all {
        browser.online = app.hub.browsers.is_open(browser.id);
    }
    Ok(Json(all))
}

#[derive(Deserialize)]
pub struct Link {
    /// Cifrado com o segredo do QR code.
    payload: Blob,
}

/// O celular leu o código de uma página que está esperando.
pub async fn link(
    State(app): State<App>,
    session: Session,
    Path(id): Path<Uuid>,
    Json(body): Json<Link>,
) -> Result<StatusCode> {
    if !(1..=4096).contains(&body.payload.0.len()) {
        return Err(Error::invalid("browser_invalid", "Código inválido."));
    }
    let expired = || {
        Error::not_found(
            "browser_not_found",
            "Este código venceu. Leia o que está agora na tela do computador.",
        )
    };
    let token_hash = {
        let open = app.hub.browsers.0.lock().unwrap();
        open.waiting.get(&id).map(|w| w.token_hash.clone())
    }
    .ok_or_else(expired)?;

    let mut tx = app.db.begin().await?;
    // Dois códigos lidos ao mesmo tempo não podem furar o limite.
    sqlx::query("SELECT 1 FROM sessions WHERE id = $1 FOR UPDATE")
        .bind(session.id)
        .execute(&mut *tx)
        .await?;
    let count: i64 = sqlx::query_scalar("SELECT count(*) FROM browsers WHERE session_id = $1")
        .bind(session.id)
        .fetch_one(&mut *tx)
        .await?;
    if count >= MAX_BROWSERS {
        return Err(Error::conflict(
            "browsers_full",
            "Você já tem 4 navegadores conectados. Desconecte um para usar outro.",
        ));
    }
    let added = sqlx::query(
        "INSERT INTO browsers (id, session_id, token_hash) VALUES ($1, $2, $3)
         ON CONFLICT (id) DO NOTHING",
    )
    .bind(id)
    .bind(session.id)
    .bind(token_hash)
    .execute(&mut *tx)
    .await?;
    if added.rows_affected() == 0 {
        return Err(expired());
    }
    tx.commit().await?;

    let page = app.hub.browsers.0.lock().unwrap().waiting.remove(&id);
    let text = Notice::Linked {
        payload: &body.payload,
    }
    .text();
    if page.is_none_or(|page| page.sender.try_send(text).is_err()) {
        // A página fechou neste instante e nunca vai conhecer a chave.
        remove(&app.db, id).await?;
        return Err(expired());
    }
    Ok(StatusCode::NO_CONTENT)
}

pub async fn unlink(
    State(app): State<App>,
    session: Session,
    Path(id): Path<Uuid>,
) -> Result<StatusCode> {
    sqlx::query("DELETE FROM browsers WHERE id = $1 AND session_id = $2")
        .bind(id)
        .bind(session.id)
        .execute(&app.db)
        .await?;
    app.hub
        .browsers
        .end(|open, owner| open == id && owner.session == session.id);
    Ok(StatusCode::NO_CONTENT)
}

async fn remove(db: &PgPool, id: Uuid) -> sqlx::Result<()> {
    sqlx::query("DELETE FROM browsers WHERE id = $1")
        .bind(id)
        .execute(db)
        .await?;
    Ok(())
}

/// Um navegador que ninguém abre há 30 dias precisa ler um código novo.
pub async fn delete_expired(db: &PgPool) -> anyhow::Result<()> {
    sqlx::query("DELETE FROM browsers WHERE last_used_at < now() - interval '30 days'")
        .execute(db)
        .await?;
    Ok(())
}

pub async fn connect(
    State(app): State<App>,
    ConnectInfo(peer): ConnectInfo<SocketAddr>,
    headers: HeaderMap,
    ws: WebSocketUpgrade,
) -> Response {
    let ip = auth::client_ip(&app, peer, &headers);
    ws.max_message_size(MAX_FRAME)
        .on_upgrade(move |socket| run(app, ip, socket))
}

/// O que a página manda. O token vai na primeira mensagem porque o navegador não deixa pôr
/// cabeçalhos em um WebSocket, e no endereço ele acabaria em registros.
#[derive(Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
enum Command {
    /// Mostra um QR code e espera um celular.
    Wait {
        id: Uuid,
        token: String,
    },
    /// Já está ligada a um celular.
    Resume {
        id: Uuid,
        token: String,
    },
    Data {
        payload: Blob,
    },
    /// A pessoa está olhando para a página, e o celular não responde.
    Call,
    Unlink,
}

async fn receive(socket: &mut WebSocket) -> Option<Command> {
    loop {
        if let Frame::Text(text) = socket.recv().await?.ok()? {
            return serde_json::from_str(&text).ok();
        }
    }
}

async fn run(app: App, ip: String, mut socket: WebSocket) {
    let Ok(Some(first)) = time::timeout(FIRST_FRAME, receive(&mut socket)).await else {
        return;
    };
    match first {
        Command::Wait { id, token } if token.len() >= 32 => {
            if let Err(error) = wait(&app, ip, id, &token, &mut socket).await {
                tracing::warn!("falha ao esperar um celular: {error:?}");
            }
        }
        Command::Resume { id, token } => match find(&app.db, id, &token).await {
            Ok(Some(owner)) => serve(&app, id, owner, &mut socket).await,
            Ok(None) => {
                let _ = socket.send(Frame::Text(Notice::Unlinked.text())).await;
            }
            Err(error) => tracing::warn!("falha ao reabrir um navegador: {error:?}"),
        },
        _ => {}
    }
}

async fn find(db: &PgPool, id: Uuid, token: &str) -> sqlx::Result<Option<Owner>> {
    let found: Option<(Uuid, Uuid)> = sqlx::query_as(
        "UPDATE browsers b SET last_used_at = now() FROM sessions s
         WHERE b.id = $1 AND b.token_hash = $2 AND s.id = b.session_id
         RETURNING s.user_id, s.id",
    )
    .bind(id)
    .bind(auth::hash_token(token))
    .fetch_optional(db)
    .await?;
    Ok(found.map(|(user, session)| Owner { user, session }))
}

async fn wait(
    app: &App,
    ip: String,
    id: Uuid,
    token: &str,
    socket: &mut WebSocket,
) -> anyhow::Result<()> {
    let (sender, mut events) = mpsc::channel(4);
    let waiting = Waiting {
        ip,
        token_hash: auth::hash_token(token),
        sender,
    };
    if !app.hub.browsers.wait(id, waiting) {
        return Ok(());
    }
    let linked = async {
        socket
            .send(Frame::Text(Notice::Waiting.text()))
            .await
            .ok()?;
        let end = time::sleep(CODE_LIFE);
        tokio::pin!(end);
        loop {
            tokio::select! {
                event = events.recv() => return event,
                // Nada do que ela diga antes de estar ligada interessa, só se ela se foi.
                frame = socket.recv() => { frame?.ok()?; }
                () = &mut end => return None,
            }
        }
    }
    .await;
    // Uma leitura no último instante ainda pode estar no canal.
    app.hub.browsers.0.lock().unwrap().waiting.remove(&id);
    let Some(text) = linked.or_else(|| events.try_recv().ok()) else {
        return Ok(());
    };
    if socket.send(Frame::Text(text)).await.is_err() {
        // Sem a chave, que estava nesta mensagem, a ligação não serve para nada.
        remove(&app.db, id).await?;
        return Ok(());
    }
    if let Some(owner) = find(&app.db, id, token).await? {
        serve(app, id, owner, socket).await;
    }
    Ok(())
}

async fn serve(app: &App, id: Uuid, owner: Owner, socket: &mut WebSocket) {
    let (sender, mut events) = mpsc::channel(256);
    let connection = Uuid::new_v4();
    app.hub.browsers.join(id, owner, connection, sender);
    let online = app.hub.has_session(owner.user, owner.session);
    let mut called = None;
    if online {
        app.hub.send(owner.user, &Event::Browser { id, online });
    } else {
        push::call_for_browser(app, owner.session);
        called = Some(Instant::now());
    }
    let mut ping = time::interval(Duration::from_secs(25));
    let mut last_seen = Instant::now();
    let mut greeted = socket
        .send(Frame::Text(Notice::Phone { online }.text()))
        .await
        .is_ok();
    while greeted {
        tokio::select! {
            event = events.recv() => {
                let Some(text) = event else { break };
                greeted = socket.send(Frame::Text(text)).await.is_ok();
            }
            frame = socket.recv() => {
                let Some(Ok(frame)) = frame else { break };
                last_seen = Instant::now();
                let Frame::Text(text) = frame else { continue };
                match serde_json::from_str(&text) {
                    Ok(Command::Data { payload }) => {
                        // Uma aba que perdeu a vez não fala mais com o celular.
                        if !app.hub.browsers.owns(id, connection) { break }
                        app.hub.send(owner.user, &Event::BrowserData { id, payload });
                    }
                    Ok(Command::Call) => {
                        let recent = called.is_some_and(|at: Instant| at.elapsed() < CALL_INTERVAL);
                        if !recent && !app.hub.has_session(owner.user, owner.session) {
                            push::call_for_browser(app, owner.session);
                            called = Some(Instant::now());
                        }
                    }
                    Ok(Command::Unlink) => {
                        if let Err(error) = remove(&app.db, id).await {
                            tracing::warn!("falha ao desligar um navegador: {error:?}");
                        }
                        break;
                    }
                    _ => {}
                }
            }
            _ = ping.tick() => {
                greeted = last_seen.elapsed() < Duration::from_secs(60)
                    && socket.send(Frame::Ping(Default::default())).await.is_ok();
            }
        }
    }
    // Se outra aba tomou o lugar, para o celular nada mudou.
    if app.hub.browsers.leave(id, connection) {
        app.hub
            .send(owner.user, &Event::Browser { id, online: false });
    }
}
