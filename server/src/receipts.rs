//! Quem recebeu e leu cada mensagem, e a escolha de não mostrar isso.

use axum::{
    Json,
    extract::{Path, State},
    http::StatusCode,
};
use serde::{Deserialize, Serialize};
use sqlx::{PgConnection, PgPool};
use uuid::Uuid;

use crate::{App, auth::Session, chats, error::Result};

#[derive(Serialize, Deserialize, sqlx::FromRow)]
pub struct Privacy {
    /// Desligada, a pessoa não conta que leu nem vê quem leu.
    read_receipts: bool,
}

pub async fn privacy(State(app): State<App>, session: Session) -> Result<Json<Privacy>> {
    let privacy = sqlx::query_as("SELECT read_receipts FROM users WHERE id = $1")
        .bind(session.user_id)
        .fetch_one(&app.db)
        .await?;
    Ok(Json(privacy))
}

pub async fn set_privacy(
    State(app): State<App>,
    session: Session,
    Json(body): Json<Privacy>,
) -> Result<StatusCode> {
    sqlx::query("UPDATE users SET read_receipts = $2 WHERE id = $1")
        .bind(session.user_id)
        .bind(body.read_receipts)
        .execute(&app.db)
        .await?;
    Ok(StatusCode::NO_CONTENT)
}

/// Anota a hora em que a pessoa avançou de `after` até `until`.
pub async fn record(
    db: &mut PgConnection,
    chat: Uuid,
    user: Uuid,
    read: bool,
    after: i64,
    until: i64,
) -> Result<()> {
    if until > after {
        sqlx::query(
            "INSERT INTO receipts (chat_id, user_id, read, after_id, message_id)
             VALUES ($1, $2, $3, $4, $5)",
        )
        .bind(chat)
        .bind(user)
        .bind(read)
        .bind(after)
        .bind(until)
        .execute(db)
        .await?;
    }
    Ok(())
}

/// Até onde uma mensagem chegou para uma pessoa. As horas são milissegundos desde 1970, e
/// faltam no que é antigo demais.
#[derive(Serialize, sqlx::FromRow)]
pub struct Reach {
    user_id: Uuid,
    delivered: bool,
    delivered_at: Option<i64>,
    read: bool,
    read_at: Option<i64>,
}

/// Só quem já estava na conversa quando a mensagem saiu. Quem desligou a confirmação aparece
/// como quem ainda não leu, sem nada que diga por quê.
pub async fn list(
    State(app): State<App>,
    session: Session,
    Path((chat, message)): Path<(Uuid, i64)>,
) -> Result<Json<Vec<Reach>>> {
    chats::others(&app.db, chat, session.user_id).await?;
    let people = sqlx::query_as(
        "SELECT m.user_id, m.delivered_id >= $3 AS delivered,
                (extract(epoch FROM d.created_at) * 1000)::bigint AS delivered_at,
                me.read_receipts AND m.read_id >= $3 AS read,
                CASE WHEN me.read_receipts
                    THEN (extract(epoch FROM r.created_at) * 1000)::bigint END AS read_at
         FROM chat_members m
         JOIN users me ON me.id = $2
         LEFT JOIN receipts d ON d.chat_id = m.chat_id AND d.user_id = m.user_id
             AND NOT d.read AND d.after_id < $3 AND d.message_id >= $3
         LEFT JOIN receipts r ON r.chat_id = m.chat_id AND r.user_id = m.user_id
             AND r.read AND r.after_id < $3 AND r.message_id >= $3
         WHERE m.chat_id = $1 AND m.user_id <> $2 AND m.joined_id < $3
         ORDER BY m.joined_at, m.user_id",
    )
    .bind(chat)
    .bind(session.user_id)
    .bind(message)
    .fetch_all(&app.db)
    .await?;
    Ok(Json(people))
}

pub async fn delete_expired(db: &PgPool) -> sqlx::Result<u64> {
    let result = sqlx::query("DELETE FROM receipts WHERE created_at < now() - interval '30 days'")
        .execute(db)
        .await?;
    Ok(result.rows_affected())
}
