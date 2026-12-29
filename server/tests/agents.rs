//! Os agentes de IA, com aparelhos de verdade conversando com eles e serviços de mentira em volta.

use std::{
    collections::VecDeque,
    sync::{Arc, Mutex},
    time::{Duration, Instant},
};

use aes_gcm::{
    Aes256Gcm, KeyInit,
    aead::{Aead, Payload},
};
use axum::{
    Form, Json, Router,
    extract::{Query, State},
    http::HeaderMap,
    routing,
};
use base64::{Engine, engine::general_purpose::STANDARD};
use phup_crypto::{Device, Invitee};
use phup_server::{
    App,
    agents::{self, Agents, calendar::Google, clock, mind::Mind, web::Web, worker},
    auth::hash_token,
    hub::Hub,
    mail::Mailer,
    push::Pusher,
    router,
};
use reqwest::{Method, StatusCode};
use serde_json::{Value, json};
use sqlx::PgPool;
use uuid::Uuid;

/// O que os serviços de mentira receberam e o que vão responder.
#[derive(Default)]
struct Outside {
    /// Mensagens que o modelo vai devolver, em ordem. Sem nenhuma, ele falha.
    replies: VecDeque<Value>,
    /// O modelo recusa pedidos com imagens.
    blind: bool,
    asked: Vec<Value>,
    /// O que foi pesquisado na internet.
    searched: Vec<String>,
    revoked: usize,
    scope: String,
    events: Vec<Value>,
}

type Shared = Arc<Mutex<Outside>>;

async fn serve(router: Router) -> String {
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}", listener.local_addr().unwrap());
    tokio::spawn(async move { axum::serve(listener, router).await.unwrap() });
    url
}

async fn outside() -> (String, Shared) {
    let shared = Shared::default();
    shared.lock().unwrap().scope =
        "https://www.googleapis.com/auth/calendar.events.readonly".into();
    let chat = async |State(shared): State<Shared>, Json(body): Json<Value>| {
        let mut outside = shared.lock().unwrap();
        let images = body["messages"][1]["content"].is_array();
        outside.asked.push(body);
        if images && outside.blind {
            return Err(StatusCode::BAD_REQUEST);
        }
        match outside.replies.pop_front() {
            Some(message) => Ok(Json(json!({ "choices": [{ "message": message }] }))),
            None => Err(StatusCode::INTERNAL_SERVER_ERROR),
        }
    };
    let token = async |State(shared): State<Shared>, Form(form): Form<Vec<(String, String)>>| {
        assert!(form.contains(&("client_secret".into(), "segredo-google".into())));
        let scope = shared.lock().unwrap().scope.clone();
        Json(json!({ "access_token": "curta", "refresh_token": "duradoura", "scope": scope }))
    };
    let revoke = async |State(shared): State<Shared>| shared.lock().unwrap().revoked += 1;
    let events = async |State(shared): State<Shared>| {
        Json(json!({ "items": shared.lock().unwrap().events }))
    };
    let rates = async || Json(json!([{ "data": "28/12/2026", "valor": "5.4321" }]));
    let search = async |State(shared): State<Shared>,
                        headers: HeaderMap,
                        Query(asked): Query<Vec<(String, String)>>| {
        assert_eq!(headers["x-subscription-token"], "chave-brave");
        assert!(asked.contains(&("safesearch".into(), "strict".into())));
        shared.lock().unwrap().searched.push(asked[0].1.clone());
        let page = "https://exemplo.com/praia";
        Json(json!({
            "grounding": { "generic": [{ "url": page, "title": "Praia", "snippets": ["Sol no dia 3"] }], "map": [] },
            "sources": { page: { "title": "Praia", "hostname": "exemplo.com",
                "age": ["Monday, December 28, 2026", "2026-12-28", "1 day ago", null] } },
        }))
    };
    let places = async |State(shared): State<Shared>,
                        headers: HeaderMap,
                        Query(asked): Query<Vec<(String, String)>>| {
        assert_eq!(headers["x-subscription-token"], "chave-brave");
        let near = asked.iter().find(|(name, _)| name == "location");
        let near = near.map_or("", |(_, near)| near);
        let searched = format!("{} em {near}", asked[0].1);
        shared.lock().unwrap().searched.push(searched);
        Json(json!({
            "type": "locations",
            "results": [
                { "title": "Sem ponto", "coordinates": null },
                { "title": "Mercado Público", "coordinates": [-27.5969, -48.5495],
                  "postal_address": { "type": "PostalAddress", "displayAddress": "R. Jerônimo Coelho, 60" } },
            ],
            "cities": [{ "name": "Florianópolis", "coordinates": [-27.6, -48.5] }],
        }))
    };
    let router = Router::new()
        .route("/res/v1/llm/context", routing::get(search))
        .route("/res/v1/local/place_search", routing::get(places))
        .route("/chat/completions", routing::post(chat))
        .route("/token", routing::post(token))
        .route("/revoke", routing::post(revoke))
        .route("/calendars/primary/events", routing::get(events))
        .route("/dados/serie/{*rest}", routing::get(rates))
        .with_state(Arc::clone(&shared));
    (serve(router).await, shared)
}

struct World {
    app: App,
    url: String,
    http: reqwest::Client,
    outside: Shared,
    /// O relógio que os agentes veem.
    now: i64,
}

struct Person {
    id: Uuid,
    name: String,
    token: String,
    device: Device,
    group: Option<(i32, String)>,
    seen: i64,
}

fn call(name: &str, arguments: Value) -> Value {
    json!({ "role": "assistant", "content": null, "tool_calls": [{
        "id": "c1", "type": "function",
        "function": { "name": name, "arguments": arguments.to_string() },
    }] })
}

fn silence() -> Value {
    json!({ "role": "assistant", "content": "Nada a acrescentar." })
}

impl World {
    async fn new(db: PgPool) -> Self {
        let (outside_url, outside) = outside().await;
        let mut google = Google::new(
            "cliente".into(),
            "segredo-google".into(),
            "https://exemplo.com",
        )
        .unwrap();
        google.accounts = outside_url.clone();
        google.calendar = outside_url.clone();
        let http = reqwest::Client::builder().no_proxy().build().unwrap();
        let mind = Mind::new(outside_url.clone(), "chave".into(), "modelo".into(), 5).unwrap();
        let app = App {
            db,
            mailer: Mailer::Memory(Arc::default()),
            hub: Hub::default(),
            pusher: Pusher::Memory(Arc::default()),
            push_grace: Duration::from_millis(1),
            stores: Default::default(),
            secret: "segredo-de-teste".into(),
            turn: None,
            gifs: None,
            review: None,
            documents: None,
            agents: Agents {
                mind: Some(mind),
                google: Some(google),
                web: Some(Web {
                    url: outside_url.clone(),
                    key: "chave-brave".into(),
                    daily: 2,
                }),
                rates: outside_url,
                http: http.clone(),
            },
            trust_proxy: false,
            admins: Arc::new([]),
            panel: Arc::default(),
            site: Arc::default(),
            started: Instant::now(),
            monitor: Default::default(),
        };
        let url = serve(router(app.clone())).await;
        // Meio-dia, para o silêncio da noite não mudar o resultado conforme a hora do teste.
        let today = clock::day(clock::now());
        let now = clock::parse_local(&format!("{today}T12:00")).unwrap() + clock::DAY;
        Self {
            app,
            url,
            http,
            outside,
            now,
        }
    }

    async fn person(&self, username: &str) -> Person {
        let name = username.to_uppercase();
        let id: Uuid = sqlx::query_scalar(
            "INSERT INTO users (email, username, name) VALUES ($1, $2, $3) RETURNING id",
        )
        .bind(format!("{username}@exemplo.com"))
        .bind(username)
        .bind(&name)
        .fetch_one(&self.app.db)
        .await
        .unwrap();
        let token = Uuid::new_v4().to_string();
        sqlx::query("INSERT INTO sessions (user_id, token_hash, device) VALUES ($1, $2, 'teste')")
            .bind(id)
            .bind(hash_token(&token))
            .execute(&self.app.db)
            .await
            .unwrap();
        let device = Device::create(id.to_string(), Uuid::new_v4().to_string()).unwrap();
        let packages = device.key_packages(20).unwrap();
        let keys = json!({
            "key_packages": packages.iter().map(|p| STANDARD.encode(p)).collect::<Vec<_>>(),
            "last_resort": STANDARD.encode(device.last_resort_key_package().unwrap()),
        });
        let person = Person {
            id,
            name,
            token,
            device,
            group: None,
            seen: 0,
        };
        self.ok(&person, Method::PUT, "/keys", keys).await;
        person
    }

    async fn call(
        &self,
        who: &Person,
        method: Method,
        path: &str,
        body: Value,
    ) -> (StatusCode, Value) {
        let response = self
            .http
            .request(method, format!("{}/v1{path}", self.url))
            .bearer_auth(&who.token)
            .json(&body)
            .send()
            .await
            .unwrap();
        let status = response.status();
        let text = response.text().await.unwrap();
        (status, serde_json::from_str(&text).unwrap_or(Value::Null))
    }

    async fn ok(&self, who: &Person, method: Method, path: &str, body: Value) -> Value {
        let (status, answer) = self.call(who, method, path, body).await;
        assert!(status.is_success(), "{path}: {status} {answer}");
        answer
    }

    async fn refused(&self, who: &Person, method: Method, path: &str, body: Value) -> String {
        let (status, answer) = self.call(who, method, path, body).await;
        assert!(status.is_client_error(), "{path}: {status} {answer}");
        answer["code"].as_str().unwrap_or_default().to_owned()
    }

    async fn group(&self, admin: &Person, others: &[&str]) -> Uuid {
        let id = Uuid::new_v4();
        let path = format!("/groups/{id}");
        self.ok(admin, Method::PUT, &path, json!({ "usernames": others }))
            .await;
        id
    }

    async fn add(&self, admin: &Person, chat: Uuid, kind: &str) -> Value {
        let path = format!("/groups/{chat}/agent");
        self.ok(admin, Method::PUT, &path, json!({ "kind": kind }))
            .await
    }

    /// Escreve como o app: abre um grupo de criptografia novo quando o atual não serve.
    async fn say(&self, who: &mut Person, chat: Uuid, body: Value) -> String {
        self.read(who, chat).await;
        let (generation, ready): (i32, bool) =
            sqlx::query_as("SELECT generation, ready FROM chats WHERE id = $1")
                .bind(chat)
                .fetch_one(&self.app.db)
                .await
                .unwrap();
        if !ready || who.group.as_ref().is_none_or(|g| g.0 != generation) {
            let path = format!("/chats/{chat}/claim");
            let claimed = self.ok(who, Method::POST, &path, Value::Null).await;
            let invitees = claimed["members"].as_array().unwrap().iter();
            let invitees = invitees.map(|m| Invitee {
                user_id: m["user_id"].as_str().unwrap().into(),
                key_package: STANDARD.decode(m["key_package"].as_str().unwrap()).unwrap(),
            });
            let new = who.device.create_group(invitees.collect()).unwrap();
            let request = json!({
                "client_id": Uuid::new_v4(), "generation": claimed["generation"],
                "welcome": STANDARD.encode(new.welcome),
            });
            self.ok(who, Method::POST, &format!("/chats/{chat}/group"), request)
                .await;
            who.group = Some((claimed["generation"].as_i64().unwrap() as i32, new.group.id));
        }
        let (generation, group) = who.group.clone().unwrap();
        let id = Uuid::new_v4().to_string();
        let mut full = json!({
            "id": id, "text": "", "sent_at": self.now, "title": "Praia", "title_at": 1,
        });
        full.as_object_mut()
            .unwrap()
            .extend(body.as_object().unwrap().clone());
        let payload = who
            .device
            .encrypt(group, full.to_string().into_bytes())
            .unwrap();
        let message = json!({
            "client_id": id, "generation": generation, "payload": STANDARD.encode(payload),
        });
        self.ok(
            who,
            Method::POST,
            &format!("/chats/{chat}/messages"),
            message,
        )
        .await;
        id
    }

    /// Sobe um arquivo cifrado como o app faz.
    async fn upload(&self, who: &Person, chat: Uuid, plain: &[u8]) -> (Uuid, String) {
        let (id, key) = (Uuid::new_v4(), [7; 32]);
        let context = id.to_string();
        let payload = Payload {
            msg: plain,
            aad: context.as_bytes(),
        };
        let nonce = [9; 12];
        let cipher = Aes256Gcm::new_from_slice(&key).unwrap();
        let sealed = cipher.encrypt(&nonce.into(), payload).unwrap();
        let url = format!("{}/v1/chats/{chat}/files/{id}", self.url);
        let body = [nonce.as_slice(), &sealed].concat();
        let sent = self.http.put(url).bearer_auth(&who.token).body(body);
        assert!(sent.send().await.unwrap().status().is_success());
        (id, STANDARD.encode(key))
    }

    /// Manda uma foto com legenda. Devolve o id da mensagem.
    async fn photo(&self, who: &mut Person, chat: Uuid, plain: &[u8], caption: &str) -> String {
        let (id, key) = self.upload(who, chat, plain).await;
        let file = json!({ "type": "photo", "id": id, "key": key });
        self.say(who, chat, json!({ "text": caption, "file": file }))
            .await
    }

    async fn files(&self) -> i64 {
        sqlx::query_scalar("SELECT count(*) FROM files")
            .fetch_one(&self.app.db)
            .await
            .unwrap()
    }

    async fn text(&self, who: &mut Person, chat: Uuid, text: &str) -> String {
        self.say(who, chat, json!({ "text": text })).await
    }

    /// O que chegou para a pessoa desde a última vez, já decifrado.
    async fn read(&self, who: &mut Person, chat: Uuid) -> Vec<Value> {
        let path = format!("/chats/{chat}/messages?after={}", who.seen);
        let envelopes = self.ok(who, Method::GET, &path, Value::Null).await;
        let mut read = vec![];
        for envelope in envelopes.as_array().unwrap() {
            who.seen = envelope["id"].as_i64().unwrap();
            let payload = STANDARD
                .decode(envelope["payload"].as_str().unwrap())
                .unwrap();
            let sender = envelope["sender_id"].as_str().unwrap().to_owned();
            let generation = envelope["generation"].as_i64().unwrap() as i32;
            if envelope["kind"] == "welcome" {
                let group = who.device.join_group(payload, sender, false).unwrap();
                who.group = Some((generation, group.id));
            } else if let Some((_, group)) = who.group.clone().filter(|g| g.0 == generation) {
                let opened = who.device.decrypt(group, payload).unwrap();
                let body: Value = serde_json::from_slice(&opened.plaintext).unwrap();
                assert_eq!(body["id"], envelope["client_id"]);
                read.push(body);
            }
        }
        let receipt = json!({ "message_id": who.seen, "read": true });
        self.ok(
            who,
            Method::POST,
            &format!("/chats/{chat}/receipt"),
            receipt,
        )
        .await;
        read
    }

    /// Passa o tempo, com os agentes acordando no caminho.
    async fn pass(&mut self, millis: i64) {
        // Primeiro o que já chegou, na hora em que chegou.
        worker::tick(&self.app, self.now).await.unwrap();
        self.now += millis;
        worker::tick(&self.app, self.now).await.unwrap();
    }

    fn will(&self, replies: impl IntoIterator<Item = Value>) {
        self.outside.lock().unwrap().replies.extend(replies);
    }

    fn asked(&self) -> Vec<Value> {
        std::mem::take(&mut self.outside.lock().unwrap().asked)
    }

    /// Liga a agenda da pessoa, passando pelo Google de mentira.
    async fn connect(&self, who: &Person, chat: Uuid) -> String {
        let path = format!("/groups/{chat}/agent/calendar");
        let link = self.ok(who, Method::POST, &path, Value::Null).await;
        let url = reqwest::Url::parse(link["url"].as_str().unwrap()).unwrap();
        let state = url.query_pairs().find(|(k, _)| k == "state").unwrap().1;
        let back = format!("{}/agenda?state={state}&code=codigo", self.url);
        let page = self.http.get(back).send().await.unwrap();
        let text = page.text().await.unwrap();
        text.split_once("phup://agenda/")
            .and_then(|(_, rest)| rest.split_once('"'))
            .map(|(ticket, _)| ticket.to_owned())
            .unwrap_or_default()
    }
}

/// O que foi dito ao modelo em um pedido.
fn prompt(asked: &Value) -> &str {
    let content = &asked["messages"][1]["content"];
    content
        .as_str()
        .or_else(|| content[0]["text"].as_str())
        .unwrap()
}

/// As fotos que foram com um pedido.
fn images(asked: &Value) -> Vec<Vec<u8>> {
    let content = asked["messages"][1]["content"].as_array();
    let urls = content
        .into_iter()
        .flatten()
        .filter_map(|part| part["image_url"]["url"].as_str());
    urls.map(|url| {
        let data = url.strip_prefix("data:image/jpeg;base64,").unwrap();
        STANDARD.decode(data).unwrap()
    })
    .collect()
}

#[sqlx::test]
async fn entra_se_apresenta_e_responde(db: PgPool) {
    let mut world = World::new(db).await;
    let (mut ana, mut beto) = (world.person("ana").await, world.person("beto").await);
    let chat = world.group(&ana, &["beto"]).await;
    let kinds = world.ok(&ana, Method::GET, "/agents", Value::Null).await;
    assert_eq!(kinds.as_array().unwrap().len(), 5);
    assert_eq!(kinds[2]["kind"], "viagens");

    world.text(&mut ana, chat, "segredo antigo").await;
    let changed = world.add(&ana, chat, "viagens").await;
    let agent = changed["members"]
        .as_array()
        .unwrap()
        .iter()
        .find(|m| m["agent"] == "viagens")
        .unwrap()
        .clone();
    assert_eq!(agent["name"], "Malu (IA)");
    assert_eq!(agent["username"], Value::Null);
    // Repetir o pedido não coloca outro.
    let again = world.add(&ana, chat, "viagens").await;
    assert_eq!(again["members"].as_array().unwrap().len(), 3);

    world.pass(10_000).await;
    let intro = world.read(&mut beto, chat).await;
    let intro = intro.last().unwrap()["text"].as_str().unwrap().to_owned();
    assert!(intro.contains("inteligência artificial") && intro.contains("Vultr"));

    let question = world
        .text(&mut ana, chat, "que dia a gente sai, @malu?")
        .await;
    world.will([call("falar", json!({ "texto": "Dia 3!", "responde_a": 1 }))]);
    world.pass(3_000).await;
    let said = world.read(&mut beto, chat).await;
    let answer = said.last().unwrap();
    assert_eq!(answer["text"], "Dia 3!");
    assert_eq!(answer["reply"]["id"], question);
    assert_eq!(answer["reply"]["author"], ana.id.to_string());
    assert_eq!(answer["title"], "Praia");
    assert_eq!(
        world.read(&mut ana, chat).await.last().unwrap()["text"],
        "Dia 3!"
    );

    // O que foi escrito antes de ele entrar não chega a ele.
    let asked = world.asked();
    assert_eq!(asked.len(), 1);
    assert_eq!(asked[0]["model"], "modelo");
    assert!(prompt(&asked[0]).contains("que dia a gente sai, @malu?"));
    assert!(!prompt(&asked[0]).contains("segredo antigo"));
    // Tudo o que todos leram sai da fila.
    let left: i64 = sqlx::query_scalar("SELECT count(*) FROM envelopes")
        .fetch_one(&world.app.db)
        .await
        .unwrap();
    assert_eq!(left, 0);
}

#[sqlx::test]
async fn toma_a_iniciativa_mas_sabe_ficar_quieto(db: PgPool) {
    let mut world = World::new(db).await;
    let mut ana = world.person("ana").await;
    world.person("beto").await;
    let chat = world.group(&ana, &["beto"]).await;
    world.add(&ana, chat, "familia").await;
    world.pass(10_000).await;
    world.read(&mut ana, chat).await;
    world.now += clock::HOUR;

    // Espera a conversa parar, e uma resposta sem a ferramenta não vai para o grupo.
    world
        .text(&mut ana, chat, "amanhã tem reunião da escola às 9h")
        .await;
    world.pass(5_000).await;
    assert!(world.asked().is_empty());
    world.will([silence()]);
    world.pass(20_000).await;
    assert_eq!(world.asked().len(), 1);
    assert!(world.read(&mut ana, chat).await.is_empty());

    // Curta demais para pensar.
    world.text(&mut ana, chat, "kkkk").await;
    world.pass(30_000).await;
    assert!(world.asked().is_empty());

    // Marca um lembrete sem ninguém pedir e avisa na hora, sem o modelo.
    let due = world.now + 2 * clock::HOUR;
    let when = clock::rfc3339(due)[..16].to_owned();
    world
        .text(&mut ana, chat, "o dentista do João é daqui a duas horas")
        .await;
    world.will([
        call(
            "lembrar",
            json!({ "quando": when, "texto": "dentista do João" }),
        ),
        call(
            "falar",
            json!({ "texto": "Marquei um lembrete do dentista." }),
        ),
    ]);
    world.pass(30_000).await;
    let said = world.read(&mut ana, chat).await;
    assert_eq!(said[0]["text"], "Marquei um lembrete do dentista.");
    let asked = world.asked();
    let result = &asked[1]["messages"][3];
    assert_eq!(
        (&result["role"], &result["tool_call_id"]),
        (&json!("tool"), &json!("c1"))
    );
    world.pass(2 * clock::HOUR).await;
    let said = world.read(&mut ana, chat).await;
    assert_eq!(said[0]["text"], "⏰ Lembrete: dentista do João");
    assert!(world.asked().is_empty());

    // Um "sim" logo depois de uma fala dele é ouvido.
    world.text(&mut ana, chat, "sim").await;
    world.will([silence()]);
    world.pass(30_000).await;
    assert_eq!(world.asked().len(), 1);

    // Mais um pedido e chega ao limite de 5 do dia; avisa uma vez só.
    for expected in [1, 1, 0] {
        world.text(&mut ana, chat, "agente, e agora?").await;
        world.will([call("falar", json!({ "texto": "Oi!" }))]);
        world.pass(3_000).await;
        assert_eq!(world.read(&mut ana, chat).await.len(), expected);
        world.outside.lock().unwrap().replies.clear();
    }

    // No dia seguinte, olha a conversa de manhã.
    world.asked();
    world.will([call("falar", json!({ "texto": "Hoje tem reunião às 9h." }))]);
    let morning = clock::next_morning(world.now);
    world.now = morning;
    world.pass(1_000).await;
    let said = world.read(&mut ana, chat).await;
    assert_eq!(said[0]["text"], "Hoje tem reunião às 9h.");
    assert!(prompt(&world.asked()[0]).contains("olhada da manhã"));
}

#[sqlx::test]
async fn respeita_o_que_foi_apagado_corrigido_e_nao_abre_midia(db: PgPool) {
    let mut world = World::new(db).await;
    let (mut ana, mut beto) = (world.person("ana").await, world.person("beto").await);
    let chat = world.group(&ana, &["beto"]).await;
    world.add(&ana, chat, "financas").await;
    world.pass(10_000).await;
    let secret = world.text(&mut ana, chat, "minha senha é 1234").await;
    let price = world.text(&mut ana, chat, "o hotel custa 100").await;
    // Outra pessoa não apaga nem corrige o que não escreveu.
    world
        .say(
            &mut beto,
            chat,
            json!({ "event": "erase", "target": price }),
        )
        .await;
    world
        .say(&mut beto, chat, json!({ "edits": price, "text": "falso" }))
        .await;
    world
        .say(
            &mut ana,
            chat,
            json!({ "event": "erase", "target": secret }),
        )
        .await;
    world
        .say(
            &mut ana,
            chat,
            json!({ "edits": price, "text": "✏️ Mensagem editada:\no hotel custa 200" }),
        )
        .await;
    world
        .say(
            &mut ana,
            chat,
            json!({ "text": "veja em -23.5,-46.6", "location": { "lat": 1 } }),
        )
        .await;
    world
        .say(&mut ana, chat, json!({ "event": "reaction", "text": "👍" }))
        .await;
    world
        .text(&mut ana, chat, "agente, quanto está o dólar?")
        .await;
    world.will([
        call("indices", json!({})),
        json!({ "role": "assistant", "content": "<think>hum</think>\nR$ 5,43." }),
    ]);
    world.pass(3_000).await;
    // Um modelo que responde sem a ferramenta também é ouvido, se alguém perguntou.
    let said = world.read(&mut beto, chat).await;
    assert_eq!(said.last().unwrap()["text"], "R$ 5,43.");
    let asked = world.asked();
    let prompt = prompt(&asked[0]);
    assert!(prompt.contains("custa 200") && prompt.contains("[localização]"));
    for hidden in ["1234", "falso", "-23.5", "👍", "custa 100"] {
        assert!(!prompt.contains(hidden), "{hidden}");
    }
    let rates = asked[1]["messages"][3]["content"].as_str().unwrap();
    assert!(rates.contains("5.4321") && rates.contains("28/12/2026"));

    // Nada disso fica legível no banco.
    let state: Vec<u8> = sqlx::query_scalar("SELECT state FROM agents")
        .fetch_one(&world.app.db)
        .await
        .unwrap();
    assert!(!String::from_utf8_lossy(&state).contains("hotel"));
}

#[sqlx::test]
async fn so_quem_administra_coloca_e_o_grupo_nao_fica_com_ele(db: PgPool) {
    let mut world = World::new(db).await;
    let mut ana = world.person("ana").await;
    let mut beto = world.person("beto").await;
    let eva = world.person("eva").await;
    let chat = world.group(&ana, &["beto"]).await;
    let path = format!("/groups/{chat}/agent");
    let kind = json!({ "kind": "festas" });
    assert_eq!(
        world.refused(&beto, Method::PUT, &path, kind.clone()).await,
        "not_admin"
    );
    assert_eq!(
        world.refused(&eva, Method::PUT, &path, kind.clone()).await,
        "chat_not_found"
    );
    assert_eq!(
        world
            .refused(&ana, Method::PUT, &path, json!({ "kind": "outro" }))
            .await,
        "agent_unknown"
    );
    assert_eq!(
        world.refused(&ana, Method::GET, &path, Value::Null).await,
        "agent_not_found"
    );
    world.add(&ana, chat, "festas").await;
    assert_eq!(
        world
            .refused(&ana, Method::PUT, &path, json!({ "kind": "familia" }))
            .await,
        "agent_exists"
    );
    assert_eq!(
        world.refused(&eva, Method::GET, &path, Value::Null).await,
        "chat_not_found"
    );
    let status = world.ok(&beto, Method::GET, &path, Value::Null).await;
    assert_eq!(
        (&status["kind"], &status["calendar"]),
        (&json!("festas"), &json!(true))
    );
    let agent = status["user_id"].as_str().unwrap().to_owned();
    let members = format!("/groups/{chat}/members");
    world
        .refused(
            &ana,
            Method::PUT,
            &format!("{members}/{agent}/admin"),
            Value::Null,
        )
        .await;

    // Fora do grupo, ele não lê mais nada.
    world.pass(10_000).await;
    world.text(&mut ana, chat, "antes de sair").await;
    world
        .ok(
            &ana,
            Method::DELETE,
            &format!("{members}/{agent}"),
            Value::Null,
        )
        .await;
    world.text(&mut ana, chat, "agente, está aí?").await;
    world.pass(10_000).await;
    assert!(world.asked().is_empty());
    let count = async |table: &str| -> i64 {
        sqlx::query_scalar(&format!("SELECT count(*) FROM {table}"))
            .fetch_one(&world.app.db)
            .await
            .unwrap()
    };
    assert_eq!(count("agents").await, 0);
    world.read(&mut beto, chat).await;
    agents::delete_expired(&world.app.db).await.unwrap();
    assert_eq!(count("users").await, 3);

    // Quem administra sai: assume uma pessoa. Sem ninguém, o grupo acaba com o agente dentro.
    world.add(&ana, chat, "festas").await;
    for who in [&ana, &beto] {
        let leave = format!("{members}/{}", who.id);
        world.ok(who, Method::DELETE, &leave, Value::Null).await;
        let admin: Option<Uuid> =
            sqlx::query_scalar("SELECT user_id FROM chat_members WHERE admin AND chat_id = $1")
                .bind(chat)
                .fetch_optional(&world.app.db)
                .await
                .unwrap();
        assert_eq!(admin, (who.id == ana.id).then_some(beto.id));
    }
    assert_eq!(count("chats").await + count("agents").await, 0);
    agents::delete_expired(&world.app.db).await.unwrap();
    assert_eq!(count("users").await, 3);
}

#[sqlx::test]
async fn so_o_guardiao_coloca_um_agente_perto_do_adolescente(db: PgPool) {
    let world = World::new(db).await;
    let (ana, beto) = (world.person("ana").await, world.person("beto").await);
    let leo = world.person("leo").await;
    let chat = world.group(&ana, &["beto", "leo"]).await;
    sqlx::query(
        "UPDATE users SET birth_date = current_date - interval '14 years', guardian_id = $2
         WHERE id = $1",
    )
    .bind(leo.id)
    .bind(beto.id)
    .execute(&world.app.db)
    .await
    .unwrap();
    let path = format!("/groups/{chat}/agent");
    let kind = json!({ "kind": "estudos" });
    assert_eq!(
        world.refused(&ana, Method::PUT, &path, kind.clone()).await,
        "agent_guardian"
    );
    let admin = format!("/groups/{chat}/members/{}/admin", beto.id);
    world.ok(&ana, Method::PUT, &admin, Value::Null).await;
    world.add(&beto, chat, "estudos").await;
    assert_eq!(
        world
            .refused(&leo, Method::POST, &format!("{path}/calendar"), Value::Null)
            .await,
        "calendar_minor"
    );
}

#[sqlx::test]
async fn liga_a_agenda_e_avisa_do_que_vem(db: PgPool) {
    let mut world = World::new(db).await;
    let (mut ana, beto) = (world.person("ana").await, world.person("beto").await);
    let chat = world.group(&ana, &["beto"]).await;
    world.add(&ana, chat, "familia").await;
    world.pass(10_000).await;

    // Sem a permissão da agenda, nada é ligado.
    world.outside.lock().unwrap().scope = "openid".into();
    assert_eq!(world.connect(&ana, chat).await, "");
    world.outside.lock().unwrap().scope =
        "https://www.googleapis.com/auth/calendar.events.readonly".into();

    // O bilhete só serve a quem começou, e uma vez.
    let ticket = json!({ "ticket": world.connect(&ana, chat).await });
    assert_eq!(
        world
            .refused(&beto, Method::POST, "/calendar", ticket.clone())
            .await,
        "ticket_expired"
    );
    let connected = world
        .ok(&ana, Method::POST, "/calendar", ticket.clone())
        .await;
    assert_eq!(connected["chat_id"], chat.to_string());
    assert_eq!(
        world.refused(&ana, Method::POST, "/calendar", ticket).await,
        "ticket_expired"
    );
    let path = format!("/groups/{chat}/agent");
    let status = world.ok(&beto, Method::GET, &path, Value::Null).await;
    assert_eq!(
        status["calendars"],
        json!([{ "id": ana.id, "name": ana.name }])
    );

    world.outside.lock().unwrap().events = vec![json!({
        "id": "e1", "summary": "Dentista", "description": "não contar",
        "start": { "dateTime": clock::rfc3339(world.now + 2 * clock::HOUR) },
    })];
    world.will([
        call("agenda", json!({ "de": "2026-12-28", "ate": "2026-12-29" })),
        call(
            "falar",
            json!({ "texto": "Ana tem dentista daqui a pouco." }),
        ),
    ]);
    world.read(&mut ana, chat).await;
    world.pass(31 * clock::MINUTE).await;
    let said = world.read(&mut ana, chat).await;
    assert_eq!(said[0]["text"], "Ana tem dentista daqui a pouco.");
    let asked = world.asked();
    assert!(prompt(&asked[0]).contains("Dentista"));
    assert!(!asked[1].to_string().contains("não contar"));
    // Um compromisso só o faz pensar uma vez.
    world.pass(31 * clock::MINUTE).await;
    assert!(world.asked().is_empty());

    // A autorização no Google só acaba quando a pessoa desliga do último grupo.
    let other = world.group(&ana, &["beto"]).await;
    world.add(&ana, other, "viagens").await;
    let ticket = json!({ "ticket": world.connect(&ana, other).await });
    world.ok(&ana, Method::POST, "/calendar", ticket).await;
    for (group, revoked) in [(chat, 0), (other, 1)] {
        let path = format!("/groups/{group}/agent/calendar");
        world.ok(&ana, Method::DELETE, &path, Value::Null).await;
        assert_eq!(world.outside.lock().unwrap().revoked, revoked);
    }
}

#[sqlx::test]
async fn um_modelo_fora_do_ar_nao_prende_a_conversa(db: PgPool) {
    let mut world = World::new(db).await;
    let mut ana = world.person("ana").await;
    let mut beto = world.person("beto").await;
    let chat = world.group(&ana, &["beto"]).await;
    world.add(&ana, chat, "familia").await;
    world.pass(10_000).await;
    world.read(&mut ana, chat).await;
    world.text(&mut ana, chat, "agente, me ajuda?").await;
    world.pass(3_000).await;
    world.pass(2 * clock::MINUTE).await;
    world.pass(3 * clock::MINUTE).await;
    assert_eq!(world.asked().len(), 3);
    let said = world.read(&mut ana, chat).await;
    assert!(
        said[0]["text"]
            .as_str()
            .unwrap()
            .starts_with("Não consegui")
    );

    // Desligado, ele segue recebendo, para as mensagens saírem da fila, mas ninguém o coloca.
    world.app.agents.mind = None;
    world.read(&mut beto, chat).await;
    world.text(&mut ana, chat, "agente, voltou?").await;
    world.pass(10_000).await;
    world.read(&mut beto, chat).await;
    assert!(world.asked().is_empty());
    let left: i64 = sqlx::query_scalar("SELECT count(*) FROM envelopes")
        .fetch_one(&world.app.db)
        .await
        .unwrap();
    assert_eq!(left, 0);
    assert_eq!(worker::tick(&world.app, world.now).await.unwrap(), 0);
}

/// O começo de um JPEG, que é por onde o servidor reconhece o formato.
const JPEG: [u8; 5] = [0xFF, 0xD8, 0xFF, 0xE0, 1];

#[sqlx::test]
async fn ve_as_fotos_e_solta_as_que_nao_vai_mais_olhar(db: PgPool) {
    let mut world = World::new(db).await;
    let (mut ana, beto) = (world.person("ana").await, world.person("beto").await);
    let chat = world.group(&ana, &["beto"]).await;
    world.add(&ana, chat, "financas").await;
    world.pass(10_000).await;

    // Uma foto sozinha já é motivo para pensar, e vai junto uma vez só.
    let bill = world.photo(&mut ana, chat, &JPEG, "").await;
    world.will([silence()]);
    world.pass(30_000).await;
    let asked = world.asked();
    assert_eq!(images(&asked[0]), [JPEG]);
    assert!(prompt(&asked[0]).contains("\"imagem\":1"));
    world
        .text(&mut ana, chat, "o jantar de ontem foi ótimo")
        .await;
    world.will([silence()]);
    world.pass(30_000).await;
    assert!(images(&world.asked()[0]).is_empty());

    // Quem fala com ele pode perguntar da foto depois, mesmo dias depois se responder a ela.
    world
        .text(&mut ana, chat, "nico, quanto deu a conta?")
        .await;
    world.will([silence()]);
    world.pass(3_000).await;
    assert_eq!(images(&world.asked()[0]).len(), 1);
    world.now += 3 * clock::DAY;
    world.will([silence(), silence()]);
    world.pass(1_000).await;
    world.asked();
    world.outside.lock().unwrap().replies.clear();
    world.text(&mut ana, chat, "nico, tudo bem?").await;
    world.will([silence()]);
    world.pass(3_000).await;
    assert!(images(&world.asked()[0]).is_empty());
    let reply = json!({ "id": bill, "author": ana.id, "text": "[foto]" });
    world
        .say(
            &mut ana,
            chat,
            json!({ "text": "@nico e essa?", "reply": reply }),
        )
        .await;
    world.will([silence()]);
    world.pass(3_000).await;
    let asked = world.asked();
    assert_eq!(images(&asked[0]).len(), 1);
    assert!(prompt(&asked[0]).contains("\"responde_a\":"));

    // A foto espera por ele mesmo depois de todo mundo baixar, e some quando é apagada para todos.
    let file: Uuid = sqlx::query_scalar("SELECT id FROM files")
        .fetch_one(&world.app.db)
        .await
        .unwrap();
    let path = format!("/chats/{chat}/files/{file}");
    world.ok(&beto, Method::DELETE, &path, Value::Null).await;
    assert_eq!(world.files().await, 1);
    world
        .say(&mut ana, chat, json!({ "event": "erase", "target": bill }))
        .await;
    world.pass(3_000).await;
    assert_eq!(world.files().await, 0);

    // O que não é foto, ele solta depois de um tempo. O que passa do limite nem espera por ele.
    world.upload(&ana, chat, b"planilha").await;
    let big = vec![0; phup_server::files::MAX_PHOTO];
    world.upload(&ana, chat, &big).await;
    let waiting = async || -> i64 {
        sqlx::query_scalar("SELECT coalesce(sum(cardinality(waiting)), 0) FROM files")
            .fetch_one(&world.app.db)
            .await
            .unwrap()
    };
    assert_eq!(waiting().await, 3);
    sqlx::query("UPDATE files SET created_at = now() - interval '2 hours'")
        .execute(&world.app.db)
        .await
        .unwrap();
    world.text(&mut ana, chat, "ok").await;
    worker::tick(&world.app, world.now).await.unwrap();
    assert_eq!(waiting().await, 2);
}

#[sqlx::test]
async fn um_modelo_que_nao_enxerga_responde_sem_a_foto(db: PgPool) {
    let mut world = World::new(db).await;
    let mut ana = world.person("ana").await;
    world.person("beto").await;
    let chat = world.group(&ana, &["beto"]).await;
    world.add(&ana, chat, "familia").await;
    world.pass(10_000).await;
    world.read(&mut ana, chat).await;
    world.outside.lock().unwrap().blind = true;
    world
        .photo(&mut ana, chat, &JPEG, "@lia o que é isso?")
        .await;
    world.will([call(
        "falar",
        json!({ "texto": "Não consegui ver a foto." }),
    )]);
    world.pass(3_000).await;
    let asked = world.asked();
    assert_eq!((asked.len(), images(&asked[1]).len()), (2, 0));
    assert!(prompt(&asked[1]).contains("As fotos não abriram"));
    let said = world.read(&mut ana, chat).await;
    assert_eq!(said[0]["text"], "Não consegui ver a foto.");
}

#[sqlx::test]
async fn so_abre_fotos_depois_de_avisar_e_longe_de_adolescentes(db: PgPool) {
    let mut world = World::new(db).await;
    let (mut ana, beto) = (world.person("ana").await, world.person("beto").await);
    let leo = world.person("leo").await;
    let chat = world.group(&ana, &["beto", "leo"]).await;
    let protect =
        "UPDATE users SET birth_date = current_date - interval '14 years', guardian_id = $2
         WHERE id = $1";
    let protect = sqlx::query(protect).bind(leo.id).bind(beto.id);
    protect.execute(&world.app.db).await.unwrap();
    let admin = format!("/groups/{chat}/members/{}/admin", beto.id);
    world.ok(&ana, Method::PUT, &admin, Value::Null).await;
    world.add(&beto, chat, "familia").await;
    world.pass(10_000).await;
    let intro = world.read(&mut ana, chat).await;
    assert!(
        intro[0]["text"]
            .as_str()
            .unwrap()
            .contains("Não abro fotos")
    );
    world.photo(&mut ana, chat, &JPEG, "@lia olha").await;
    world.will([silence()]);
    world.pass(3_000).await;
    assert!(images(&world.asked()[0]).is_empty());

    // Sem o adolescente, ele avisa o grupo antes. As fotos de antes do aviso continuam fechadas.
    let member = format!("/groups/{chat}/members/{}", leo.id);
    world.ok(&ana, Method::DELETE, &member, Value::Null).await;
    world.pass(3_000).await;
    let news = world.read(&mut ana, chat).await;
    let news = news.last().unwrap()["text"].as_str().unwrap();
    assert!(news.contains("ver as fotos"));
    world.photo(&mut ana, chat, &JPEG, "@lia e agora?").await;
    world.will([silence()]);
    world.pass(3_000).await;
    assert_eq!(images(&world.asked()[0]).len(), 1);
}

#[sqlx::test]
async fn pesquisa_na_internet_ate_o_limite_do_dia(db: PgPool) {
    let mut world = World::new(db).await;
    let mut ana = world.person("ana").await;
    world.person("beto").await;
    let chat = world.group(&ana, &["beto"]).await;

    world.app.agents.mind.as_mut().unwrap().daily_calls = 10;

    // Sem a chave, a ferramenta nem aparece.
    let web = world.app.agents.web.take();
    world.add(&ana, chat, "viagens").await;
    world.pass(10_000).await;
    let intro = world.read(&mut ana, chat).await;
    assert!(!intro[0]["text"].as_str().unwrap().contains("Brave"));
    world.text(&mut ana, chat, "@malu vai fazer sol?").await;
    world.will([call("pesquisar", json!({ "busca": "sol" })), silence()]);
    world.pass(3_000).await;
    let asked = world.asked();
    assert!(!asked[0]["tools"].to_string().contains("pesquisar"));
    assert!(
        asked[1]["messages"][3]["content"]
            .as_str()
            .unwrap()
            .starts_with("Erro")
    );
    world.read(&mut ana, chat).await;

    // Com ela, avisa o grupo antes.
    world.app.agents.web = web;
    world.text(&mut ana, chat, "@malu e agora?").await;
    let search = || call("pesquisar", json!({ "busca": "  previsão   do tempo " }));
    let answer = call(
        "falar",
        json!({ "texto": "Sol! https://exemplo.com/praia" }),
    );
    world.will([search(), search(), search(), answer]);
    world.pass(3_000).await;
    let said = world.read(&mut ana, chat).await;
    assert!(said[0]["text"].as_str().unwrap().contains("Brave"));
    assert_eq!(said[1]["text"], "Sol! https://exemplo.com/praia");
    let asked = world.asked();
    let result = |n: usize| asked[3]["messages"][n]["content"].as_str().unwrap();
    assert!(result(3).contains("Sol no dia 3") && result(3).contains("\"2026-12-28\""));
    assert!(result(7).contains("as pesquisas de hoje acabaram"));
    let searched = world.outside.lock().unwrap().searched.clone();
    assert_eq!(searched, ["previsão do tempo"; 2]);
}

#[sqlx::test]
async fn formata_sugere_respostas_e_mostra_o_mapa(db: PgPool) {
    let mut world = World::new(db).await;
    let mut ana = world.person("ana").await;
    world.person("beto").await;
    let chat = world.group(&ana, &["beto"]).await;
    world.app.agents.mind.as_mut().unwrap().daily_calls = 10;
    world.add(&ana, chat, "viagens").await;
    world.pass(10_000).await;
    world.read(&mut ana, chat).await;

    world
        .text(&mut ana, chat, "@malu onde a gente almoça?")
        .await;
    let lost = json!({ "texto": "Aqui", "mapa": [3] });
    let answer = json!({
        "texto": "Que tal **amanhã**?\n- Mercado Público\n- Praia",
        "sugestoes": ["Pode **ser**", "Pode ser", "", "x".repeat(41), "Prefiro sábado"],
        "mapa": [1, 1],
    });
    world.will([
        call(
            "procurar_lugar",
            json!({ "busca": "mercado  público", "cidade": "florianopolis brasil" }),
        ),
        call("falar", lost),
        call("falar", answer),
    ]);
    world.pass(3_000).await;
    let asked = world.asked();
    let result = |n: usize| asked[2]["messages"][n]["content"].as_str().unwrap();
    assert!(result(3).contains("\"numero\":1") && result(3).contains("Jerônimo Coelho"));
    assert!(result(3).contains("Florianópolis") && !result(3).contains("Sem ponto"));
    assert!(result(5).starts_with("Erro"));
    assert_eq!(
        world.outside.lock().unwrap().searched,
        ["mercado público em florianopolis brasil"]
    );

    let said = world.read(&mut ana, chat).await;
    assert_eq!(said.len(), 2);
    assert_eq!(
        said[1]["text"],
        "Que tal amanhã?\n• Mercado Público\n• Praia"
    );
    assert_eq!(
        said[1]["styles"],
        json!([
            { "look": "bold", "start": 8, "end": 14 },
            { "look": "item", "start": 16, "end": 33 },
            { "look": "item", "start": 34, "end": 41 },
        ])
    );
    assert_eq!(
        said[1]["suggestions"],
        json!(["Pode ser", "Prefiro sábado"])
    );
    assert!(said[1]["location"].is_null());
    let pin = &said[0]["location"];
    assert_eq!(pin["name"], "Mercado Público");
    assert_eq!(pin["address"], "R. Jerônimo Coelho, 60");
    assert_eq!(pin["place"]["latitude"], -27.5969);
    assert!(said[0]["text"].as_str().unwrap().contains("openstreetmap"));
}

#[sqlx::test]
async fn os_lembretes_aparecem_para_quem_esta_no_grupo(db: PgPool) {
    let mut world = World::new(db).await;
    let mut ana = world.person("ana").await;
    let beto = world.person("beto").await;
    let caio = world.person("caio").await;
    let chat = world.group(&ana, &["beto"]).await;
    world.add(&ana, chat, "familia").await;
    world.pass(10_000).await;
    let path = format!("/groups/{chat}/agent");
    let status = world.ok(&beto, Method::GET, &path, Value::Null).await;
    assert_eq!(status["reminders"], json!([]));

    world
        .text(&mut ana, chat, "@lia lembra da escola e do dentista")
        .await;
    let remind = |hours: i64, text: &str| {
        let at = clock::rfc3339(world.now + hours * clock::HOUR)[..16].to_owned();
        call("lembrar", json!({ "quando": at, "texto": text }))
    };
    let calls = [remind(5, "Escola"), remind(2, "Dentista"), silence()];
    world.will(calls);
    world.pass(3_000).await;
    let status = world.ok(&beto, Method::GET, &path, Value::Null).await;
    let texts = |status: &Value| -> Vec<String> {
        let all = status["reminders"].as_array().unwrap().iter();
        all.map(|r| r["text"].as_str().unwrap().to_owned())
            .collect()
    };
    assert_eq!(texts(&status), ["Dentista", "Escola"]);
    assert!(status["reminders"][0]["at"].as_i64().unwrap() > world.now);
    world.refused(&caio, Method::GET, &path, Value::Null).await;

    // Depois de avisar, ele sai da lista.
    world.pass(3 * clock::HOUR).await;
    let status = world.ok(&beto, Method::GET, &path, Value::Null).await;
    assert_eq!(texts(&status), ["Escola"]);
}
