//! Agentes de IA que participam de grupos.
//!
//! Um agente é uma pessoa a mais no grupo, com chaves próprias, e a conversa segue cifrada como
//! qualquer outra. A diferença é que as chaves dele ficam aqui: o servidor lê o que é escrito
//! depois que ele entra e manda a parte recente para o modelo de linguagem. Quem administra o
//! grupo decide se ele entra, todos veem que ele está lá, e tirá-lo encerra a leitura.

pub mod calendar;
pub mod clock;
pub mod kinds;
pub mod mind;
mod photos;
pub mod rates;
pub mod state;
pub mod style;
pub mod web;
pub mod worker;

use axum::{
    Json,
    extract::{Path, State as Extract},
};
use phup_crypto::Device;
use serde::{Deserialize, Serialize};
use sqlx::{PgConnection, PgPool};
use uuid::Uuid;

use crate::{
    App,
    auth::{Session, hash_token},
    chats,
    error::{Error, Result},
    guardian,
    hub::Event,
    keys,
};
use kinds::{KINDS, Kind};
use state::{Memory, Reminder, State};

/// Pacotes de chaves que cada agente deixa prontos.
const PACKAGES: u32 = 10;
/// Espera antes de se apresentar, para o app contar ao grupo quem entrou.
const INTRODUCTION_DELAY: i64 = 6_000;

#[derive(Clone)]
pub struct Agents {
    /// Sem ele, ninguém consegue colocar um agente, e os que existem ficam calados.
    pub mind: Option<mind::Mind>,
    /// Sem ele, não dá para ligar agendas.
    pub google: Option<calendar::Google>,
    /// Sem ele, os agentes não pesquisam na internet.
    pub web: Option<web::Web>,
    pub rates: String,
    pub http: reqwest::Client,
}

impl Default for Agents {
    fn default() -> Self {
        Self {
            mind: None,
            google: None,
            web: None,
            rates: rates::URL.into(),
            http: reqwest::Client::new(),
        }
    }
}

/// Os agentes que dá para colocar em um grupo. Vazio, o app não mostra nada disso.
pub async fn list(Extract(app): Extract<App>, _: Session) -> Json<&'static [Kind]> {
    Json(if app.agents.mind.is_some() {
        &KINDS
    } else {
        &[]
    })
}

fn no_agent() -> Error {
    Error::not_found("agent_not_found", "Este grupo não tem um agente de IA.")
}

/// O agente do grupo, se quem pede participa dele.
async fn find_agent(db: &mut PgConnection, chat: Uuid, user: Uuid) -> Result<Uuid> {
    chats::others(&mut *db, chat, user).await?;
    sqlx::query_scalar("SELECT user_id FROM agents WHERE chat_id = $1")
        .bind(chat)
        .fetch_optional(db)
        .await?
        .ok_or_else(no_agent)
}

#[derive(Serialize, sqlx::FromRow)]
pub struct Owner {
    id: Uuid,
    name: Option<String>,
}

#[derive(Serialize)]
pub struct Status {
    user_id: Uuid,
    #[serde(flatten)]
    kind: &'static Kind,
    /// Dá para ligar o Google Agenda.
    calendar: bool,
    /// De quem são as agendas já ligadas.
    calendars: Vec<Owner>,
    /// O que ele vai lembrar ao grupo, do mais próximo ao mais distante.
    reminders: Vec<Reminder>,
}

pub async fn status(
    Extract(app): Extract<App>,
    session: Session,
    Path(chat): Path<Uuid>,
) -> Result<Json<Status>> {
    let mut db = app.db.acquire().await?;
    let user_id = find_agent(&mut db, chat, session.user_id).await?;
    let (kind, sealed): (String, Vec<u8>) = sqlx::query_as(
        "SELECT u.agent, a.state FROM agents a JOIN users u ON u.id = a.user_id WHERE u.id = $1",
    )
    .bind(user_id)
    .fetch_one(&mut *db)
    .await?;
    let mut reminders = state::reminders(&app.secret, user_id, &sealed)?;
    reminders.sort_by_key(|reminder| reminder.at);
    let calendars = sqlx::query_as(
        "SELECT u.id, u.name FROM agent_calendars c JOIN users u ON u.id = c.user_id
         WHERE c.agent_id = $1 ORDER BY c.created_at",
    )
    .bind(user_id)
    .fetch_all(&mut *db)
    .await?;
    Ok(Json(Status {
        user_id,
        kind: kinds::find(&kind).ok_or_else(no_agent)?,
        calendar: app.agents.google.is_some(),
        calendars,
        reminders,
    }))
}

#[derive(Deserialize)]
pub struct NewAgent {
    kind: String,
}

/// Coloca um agente no grupo. Repetir o pedido não coloca outro.
pub async fn add(
    Extract(app): Extract<App>,
    session: Session,
    Path(chat): Path<Uuid>,
    Json(body): Json<NewAgent>,
) -> Result<Json<chats::Chat>> {
    if app.agents.mind.is_none() {
        return Err(Error::conflict(
            "agents_off",
            "Os agentes de IA ainda não estão disponíveis.",
        ));
    }
    let kind = kinds::find(&body.kind)
        .ok_or_else(|| Error::not_found("agent_unknown", "Esse agente não existe."))?;
    let mut tx = app.db.begin().await?;
    chats::lock_group(&mut tx, chat, &session, true).await?;
    guardian::check_ready(&mut tx, session.user_id).await?;
    let current: Option<String> = sqlx::query_scalar(
        "SELECT u.agent FROM agents a JOIN users u ON u.id = a.user_id WHERE a.chat_id = $1",
    )
    .bind(chat)
    .fetch_optional(&mut *tx)
    .await?;
    if let Some(current) = current {
        if current == kind.id {
            let chat = chats::load_chat(&mut tx, session.user_id, chat).await?;
            return Ok(Json(chat));
        }
        return Err(Error::conflict(
            "agent_exists",
            "Este grupo já tem um agente. Remova-o para colocar outro.",
        ));
    }
    if guardian::others_protect(&mut tx, chat, session.user_id).await? {
        return Err(Error::conflict(
            "agent_guardian",
            "Há um adolescente com guardião neste grupo. Só o guardião dele pode colocar um agente aqui.",
        ));
    }
    create(&mut tx, &app.secret, chat, kind).await?;
    let changed = chats::load_chat(&mut tx, session.user_id, chat).await?;
    let others = chats::others(&mut *tx, chat, session.user_id).await?;
    tx.commit().await?;
    app.hub.send_all(&others, &Event::Members { chat_id: chat });
    Ok(Json(changed))
}

async fn create(db: &mut PgConnection, secret: &str, chat: Uuid, kind: &Kind) -> Result<()> {
    let user: Uuid =
        sqlx::query_scalar("INSERT INTO users (name, agent) VALUES ($1, $2) RETURNING id")
            .bind(kind.full_name())
            .bind(kind.id)
            .fetch_one(&mut *db)
            .await?;
    // Ninguém conhece o código desta sessão, e o uso dela não conta como o de uma pessoa.
    let session: Uuid = sqlx::query_scalar(
        "INSERT INTO sessions (user_id, token_hash, device, last_used_at)
         VALUES ($1, $2, 'agente', 'epoch') RETURNING id",
    )
    .bind(user)
    .bind(hash_token(&hex::encode(rand::random::<[u8; 32]>())))
    .fetch_one(&mut *db)
    .await?;
    let now = clock::now();
    let memory = Memory {
        morning_at: clock::next_morning(now),
        ..Default::default()
    };
    let device = Device::create(user.to_string(), session.to_string())?;
    let mut state = State::new(device, memory);
    publish_keys(db, session, &mut state, now).await?;
    let sealed = state.sealed(secret, user)?;
    if chats::insert_members(&mut *db, chat, &[user]).await? > 0 {
        chats::expire_groups(&mut *db, &[chat]).await?;
    }
    sqlx::query(
        "INSERT INTO agents (user_id, chat_id, session_id, state, wake_at)
         VALUES ($1, $2, $3, $4, $5)",
    )
    .bind(user)
    .bind(chat)
    .bind(session)
    .bind(sealed)
    .bind(now + INTRODUCTION_DELAY)
    .execute(db)
    .await?;
    Ok(())
}

/// Troca os pacotes de chaves do agente. Quem chama grava o estado na mesma transação.
async fn publish_keys(
    db: &mut PgConnection,
    session: Uuid,
    state: &mut State,
    now: i64,
) -> Result<()> {
    let packages = state.device.key_packages(PACKAGES)?;
    let last_resort = state.device.last_resort_key_package()?;
    keys::store(db, session, packages, last_resort).await?;
    state.memory.keys_at = now;
    Ok(())
}

/// Depois que alguém sai do grupo: esquece o agente que saiu e a agenda de quem saiu.
pub async fn forget_departed(db: &mut PgConnection, chat: Uuid) -> Result<()> {
    for query in [
        "DELETE FROM agents a WHERE chat_id = $1 AND NOT EXISTS (
             SELECT 1 FROM chat_members m WHERE m.chat_id = a.chat_id AND m.user_id = a.user_id)",
        "DELETE FROM agent_calendars c USING agents a WHERE a.user_id = c.agent_id AND a.chat_id = $1
         AND NOT EXISTS (
             SELECT 1 FROM chat_members m WHERE m.chat_id = a.chat_id AND m.user_id = c.user_id)",
    ] {
        sqlx::query(query).bind(chat).execute(&mut *db).await?;
    }
    // Acorda, para esquecer logo o que a pessoa escreveu.
    sqlx::query("UPDATE agents SET wake_at = 0 WHERE chat_id = $1")
        .bind(chat)
        .execute(db)
        .await?;
    Ok(())
}

/// Agentes que já saíram e não têm mais nada esperando entrega.
pub async fn delete_expired(db: &PgPool) -> sqlx::Result<()> {
    sqlx::query(
        "DELETE FROM users u WHERE agent IS NOT NULL
         AND NOT EXISTS (SELECT 1 FROM chat_members m WHERE m.user_id = u.id)
         AND NOT EXISTS (SELECT 1 FROM envelopes e WHERE e.sender_id = u.id)",
    )
    .execute(db)
    .await?;
    calendar::delete_expired(db).await
}
