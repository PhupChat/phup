//! Google Agenda: cada pessoa liga a sua ao agente do grupo, só para leitura.
//!
//! A ida ao Google começa no app e termina em uma página, que volta ao app com um bilhete. Só
//! quem começou pode usar o bilhete: assim, ninguém liga a agenda de outra pessoa ao seu grupo
//! mandando a ela um link.

use std::time::Duration;

use anyhow::{Context, bail};
use axum::{
    Json,
    extract::{Path, Query, State},
    http::{StatusCode, header},
    response::{IntoResponse, Response},
};
use serde::{Deserialize, Serialize};
use sqlx::PgPool;
use uuid::Uuid;

use super::{clock, find_agent, state};
use crate::{
    App,
    auth::{Session, hash_token},
    error::{Error, Result},
    guardian, monitor,
};

const SCOPE: &str = "https://www.googleapis.com/auth/calendar.events.readonly";
const MAX_EVENTS: usize = 40;

#[derive(Clone)]
pub struct Google {
    http: reqwest::Client,
    pub client_id: String,
    pub client_secret: String,
    /// Para onde o Google devolve a pessoa.
    pub redirect: String,
    pub sign_in: String,
    /// Onde ficam `/token` e `/revoke`.
    pub accounts: String,
    pub calendar: String,
}

#[derive(Deserialize)]
struct Tokens {
    access_token: String,
    refresh_token: Option<String>,
    #[serde(default)]
    scope: String,
}

/// Um compromisso, sem descrição nem convidados.
#[derive(Clone, Debug)]
pub struct Appointment {
    pub id: String,
    pub owner: String,
    pub start: i64,
    pub text: String,
}

#[derive(Deserialize)]
struct Events {
    #[serde(default)]
    items: Vec<Event>,
}

#[derive(Deserialize)]
struct Event {
    id: String,
    status: Option<String>,
    summary: Option<String>,
    location: Option<String>,
    visibility: Option<String>,
    start: Option<Moment>,
    end: Option<Moment>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Moment {
    /// Só a data, em compromissos do dia inteiro.
    date: Option<String>,
    date_time: Option<String>,
}

impl Moment {
    fn at(&self) -> Option<i64> {
        match (&self.date_time, &self.date) {
            (Some(time), _) => clock::parse_instant(time),
            (None, Some(date)) => clock::parse_day(date),
            _ => None,
        }
    }
}

impl Event {
    fn read(self, owner: &str) -> Option<Appointment> {
        if self.status.as_deref() == Some("cancelled") {
            return None;
        }
        let start = self.start.as_ref()?;
        let from = start.at()?;
        let mut text = if start.date_time.is_none() {
            format!("{} (dia inteiro)", clock::describe_day(from))
        } else {
            match self.end.as_ref().and_then(Moment::at) {
                Some(to) => format!("{} até {}", clock::describe(from), clock::describe(to)),
                None => clock::describe(from),
            }
        };
        // O que a pessoa marcou como particular aparece só como tempo ocupado.
        if matches!(self.visibility.as_deref(), Some("private" | "confidential")) {
            text.push_str(": ocupado");
        } else {
            text.push_str(": ");
            text.push_str(self.summary.as_deref().unwrap_or("sem título"));
            if let Some(place) = &self.location {
                text.push_str(&format!(" ({place})"));
            }
        }
        Some(Appointment {
            id: self.id,
            owner: owner.into(),
            start: from,
            text,
        })
    }
}

impl Google {
    pub fn new(client_id: String, client_secret: String, site: &str) -> anyhow::Result<Self> {
        Ok(Self {
            http: reqwest::Client::builder()
                .timeout(Duration::from_secs(20))
                .build()?,
            client_id,
            client_secret,
            redirect: format!("{site}/agenda"),
            sign_in: "https://accounts.google.com/o/oauth2/v2/auth".into(),
            accounts: "https://oauth2.googleapis.com".into(),
            calendar: "https://www.googleapis.com/calendar/v3".into(),
        })
    }

    fn sign_in_url(&self, state: &str) -> anyhow::Result<String> {
        let params = [
            ("client_id", self.client_id.as_str()),
            ("redirect_uri", &self.redirect),
            ("response_type", "code"),
            ("scope", SCOPE),
            ("access_type", "offline"),
            // Sem isto, o Google só manda a chave duradoura na primeira vez.
            ("prompt", "consent"),
            ("state", state),
        ];
        Ok(reqwest::Url::parse_with_params(&self.sign_in, params)?.into())
    }

    async fn tokens(&self, params: &[(&str, &str)]) -> anyhow::Result<Tokens> {
        let mut form = vec![
            ("client_id", self.client_id.as_str()),
            ("client_secret", &self.client_secret),
        ];
        form.extend(params);
        let response = self
            .http
            .post(format!("{}/token", self.accounts))
            .form(&form)
            .send()
            .await?;
        if !response.status().is_success() {
            bail!("o Google recusou o acesso: {}", response.status());
        }
        Ok(response.json().await?)
    }

    /// Troca o código da volta pela chave duradoura.
    async fn exchange(&self, code: &str) -> anyhow::Result<String> {
        let tokens = self
            .tokens(&[
                ("grant_type", "authorization_code"),
                ("code", code),
                ("redirect_uri", &self.redirect),
            ])
            .await?;
        // A pessoa pode desmarcar a agenda na tela do Google e continuar mesmo assim.
        if !tokens.scope.split(' ').any(|scope| scope == SCOPE) {
            bail!("a pessoa não liberou a agenda");
        }
        tokens
            .refresh_token
            .context("o Google não mandou a chave duradoura")
    }

    async fn revoke(&self, token: &str) -> anyhow::Result<()> {
        self.http
            .post(format!("{}/revoke", self.accounts))
            .form(&[("token", token)])
            .send()
            .await?
            .error_for_status()?;
        Ok(())
    }

    async fn read(
        &self,
        token: &str,
        owner: &str,
        from: i64,
        to: i64,
    ) -> anyhow::Result<Vec<Appointment>> {
        let access = self
            .tokens(&[("grant_type", "refresh_token"), ("refresh_token", token)])
            .await?
            .access_token;
        let events: Events = self
            .http
            .get(format!("{}/calendars/primary/events", self.calendar))
            .bearer_auth(access)
            .query(&[
                ("timeMin", clock::rfc3339(from)),
                ("timeMax", clock::rfc3339(to)),
                ("singleEvents", "true".into()),
                ("orderBy", "startTime".into()),
                ("maxResults", MAX_EVENTS.to_string()),
            ])
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Ok(events
            .items
            .into_iter()
            .filter_map(|event| event.read(owner))
            .collect())
    }
}

fn owner_of(agent: Uuid, user: Uuid) -> String {
    format!("agenda/{agent}/{user}")
}

/// Os compromissos de todas as agendas ligadas ao agente e os nomes das que não abriram.
pub async fn appointments(
    app: &App,
    agent: Uuid,
    from: i64,
    to: i64,
) -> anyhow::Result<(Vec<Appointment>, Vec<String>)> {
    let Some(google) = &app.agents.google else {
        return Ok(Default::default());
    };
    let calendars: Vec<(Uuid, String, Vec<u8>)> = sqlx::query_as(
        "SELECT u.id, coalesce(u.name, ''), c.token
         FROM agent_calendars c JOIN users u ON u.id = c.user_id WHERE c.agent_id = $1",
    )
    .bind(agent)
    .fetch_all(&app.db)
    .await?;
    let (mut found, mut failed) = (vec![], vec![]);
    for (user, name, sealed) in calendars {
        let token = state::unseal(&app.secret, &owner_of(agent, user), &sealed)?;
        let read = google.read(std::str::from_utf8(&token)?, &name, from, to);
        match app.monitor.watch(monitor::Service::Calendar, read).await {
            Ok(events) => found.extend(events),
            Err(error) => {
                tracing::warn!("uma agenda não abriu: {error}");
                failed.push(name);
            }
        }
    }
    found.sort_by_key(|event| event.start);
    Ok((found, failed))
}

// As rotas do app

fn unavailable() -> Error {
    Error::conflict(
        "calendar_off",
        "A ligação com o Google Agenda ainda não está disponível.",
    )
}

#[derive(Serialize)]
pub struct Link {
    url: String,
}

/// Começa a ligação: o endereço do Google que o app abre no navegador.
pub async fn start(
    State(app): State<App>,
    session: Session,
    Path(chat): Path<Uuid>,
) -> Result<Json<Link>> {
    let google = app.agents.google.as_ref().ok_or_else(unavailable)?;
    let mut db = app.db.acquire().await?;
    let agent = find_agent(&mut db, chat, session.user_id).await?;
    if guardian::is_protected(&mut db, session.user_id).await? {
        return Err(Error::conflict(
            "calendar_minor",
            "Contas com guardião não podem ligar a agenda a um agente.",
        ));
    }
    sqlx::query("DELETE FROM agent_tickets WHERE user_id = $1 OR expires_at < now()")
        .bind(session.user_id)
        .execute(&mut *db)
        .await?;
    let ticket = new_ticket();
    sqlx::query("INSERT INTO agent_tickets (hash, agent_id, user_id) VALUES ($1, $2, $3)")
        .bind(hash_token(&ticket))
        .bind(agent)
        .bind(session.user_id)
        .execute(&mut *db)
        .await?;
    let url = google.sign_in_url(&ticket)?;
    Ok(Json(Link { url }))
}

fn new_ticket() -> String {
    hex::encode(rand::random::<[u8; 32]>())
}

#[derive(Deserialize)]
pub struct Return {
    #[serde(default)]
    state: String,
    code: Option<String>,
}

/// A página para onde o Google devolve a pessoa.
pub async fn returned(State(app): State<App>, Query(query): Query<Return>) -> Response {
    let (status, page) = match redeem(&app, &query).await {
        Ok(Some(ticket)) => (
            StatusCode::OK,
            include_str!("../../web/agenda.html").replace("{bilhete}", &ticket),
        ),
        other => {
            if let Err(error) = other {
                tracing::warn!("a ligação de uma agenda falhou: {error}");
            }
            (
                StatusCode::BAD_REQUEST,
                include_str!("../../web/agenda-falhou.html").to_owned(),
            )
        }
    };
    let private = [(header::CACHE_CONTROL, "no-store")];
    (status, private, crate::web::html(page)).into_response()
}

async fn redeem(app: &App, query: &Return) -> anyhow::Result<Option<String>> {
    let (Some(google), Some(code)) = (&app.agents.google, &query.code) else {
        return Ok(None);
    };
    // O bilhete da ida vale uma vez. O da volta é outro, que só esta página conhece.
    let started: Option<(Uuid, Uuid)> = sqlx::query_as(
        "DELETE FROM agent_tickets WHERE hash = $1 AND token IS NULL AND expires_at > now()
         RETURNING agent_id, user_id",
    )
    .bind(hash_token(&query.state))
    .fetch_optional(&app.db)
    .await?;
    let Some((agent, user)) = started else {
        return Ok(None);
    };
    let token = google.exchange(code).await?;
    let sealed = state::seal(&app.secret, &owner_of(agent, user), token.as_bytes())?;
    let ticket = new_ticket();
    sqlx::query(
        "INSERT INTO agent_tickets (hash, agent_id, user_id, token) VALUES ($1, $2, $3, $4)",
    )
    .bind(hash_token(&ticket))
    .bind(agent)
    .bind(user)
    .bind(sealed)
    .execute(&app.db)
    .await?;
    Ok(Some(ticket))
}

#[derive(Deserialize)]
pub struct Ticket {
    ticket: String,
}

#[derive(Serialize)]
pub struct Connected {
    chat_id: Uuid,
}

/// Termina a ligação. Só vale para quem começou.
pub async fn finish(
    State(app): State<App>,
    session: Session,
    Json(body): Json<Ticket>,
) -> Result<Json<Connected>> {
    let mut tx = app.db.begin().await?;
    let expired = || {
        Error::not_found(
            "ticket_expired",
            "Essa ligação venceu ou é de outra conta. Comece de novo pelo grupo.",
        )
    };
    let (agent, token): (Uuid, Vec<u8>) = sqlx::query_as(
        "DELETE FROM agent_tickets
         WHERE hash = $1 AND user_id = $2 AND token IS NOT NULL AND expires_at > now()
         RETURNING agent_id, token",
    )
    .bind(hash_token(&body.ticket))
    .bind(session.user_id)
    .fetch_optional(&mut *tx)
    .await?
    .ok_or_else(expired)?;
    // A pessoa pode ter saído do grupo no meio.
    let chat_id: Uuid = sqlx::query_scalar(
        "SELECT a.chat_id FROM agents a JOIN chat_members m ON m.chat_id = a.chat_id
         WHERE a.user_id = $1 AND m.user_id = $2 FOR SHARE OF m",
    )
    .bind(agent)
    .bind(session.user_id)
    .fetch_optional(&mut *tx)
    .await?
    .ok_or_else(expired)?;
    sqlx::query(
        "INSERT INTO agent_calendars (agent_id, user_id, token) VALUES ($1, $2, $3)
         ON CONFLICT (agent_id, user_id) DO UPDATE SET token = excluded.token, created_at = now()",
    )
    .bind(agent)
    .bind(session.user_id)
    .bind(token)
    .execute(&mut *tx)
    .await?;
    tx.commit().await?;
    Ok(Json(Connected { chat_id }))
}

pub async fn disconnect(
    State(app): State<App>,
    session: Session,
    Path(chat): Path<Uuid>,
) -> Result<StatusCode> {
    let mut tx = app.db.begin().await?;
    let agent = find_agent(&mut tx, chat, session.user_id).await?;
    let token: Option<Vec<u8>> = sqlx::query_scalar(
        "DELETE FROM agent_calendars WHERE agent_id = $1 AND user_id = $2 RETURNING token",
    )
    .bind(agent)
    .bind(session.user_id)
    .fetch_optional(&mut *tx)
    .await?;
    // No Google, a autorização é uma só para todos os grupos da pessoa.
    let elsewhere: bool =
        sqlx::query_scalar("SELECT EXISTS (SELECT 1 FROM agent_calendars WHERE user_id = $1)")
            .bind(session.user_id)
            .fetch_one(&mut *tx)
            .await?;
    tx.commit().await?;
    if let (Some(sealed), false, Some(google)) = (token, elsewhere, &app.agents.google) {
        let token = state::unseal(&app.secret, &owner_of(agent, session.user_id), &sealed)?;
        if let Err(error) = google.revoke(std::str::from_utf8(&token)?).await {
            tracing::warn!("o Google não desfez a autorização de uma agenda: {error}");
        }
    }
    Ok(StatusCode::NO_CONTENT)
}

pub async fn delete_expired(db: &PgPool) -> sqlx::Result<()> {
    sqlx::query("DELETE FROM agent_tickets WHERE expires_at < now()")
        .execute(db)
        .await?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn read(event: serde_json::Value) -> Option<String> {
        let event: Event = serde_json::from_value(event).unwrap();
        event.read("Ana").map(|event| event.text)
    }

    #[test]
    fn mostra_so_o_necessario_de_cada_compromisso() {
        let start = serde_json::json!({ "dateTime": "2026-12-28T17:00:00Z" });
        let end = serde_json::json!({ "dateTime": "2026-12-28T15:00:00-03:00" });
        assert_eq!(
            read(serde_json::json!({
                "id": "1", "summary": "Dentista", "location": "Rua A", "start": start, "end": end,
                "description": "segredo",
            }))
            .unwrap(),
            "seg 28/12/2026 14:00 até seg 28/12/2026 15:00: Dentista (Rua A)"
        );
        let private = read(serde_json::json!({
            "id": "1", "summary": "Exame", "visibility": "private", "location": "Clínica",
            "start": { "date": "2026-12-26" },
        }));
        assert_eq!(private.unwrap(), "sáb 26/12/2026 (dia inteiro): ocupado");
        assert_eq!(
            read(serde_json::json!({ "id": "1", "status": "cancelled", "start": start })),
            None
        );
    }
}
