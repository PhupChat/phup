//! Idade, lida de um documento, e a selfie que mostra que ele é da própria pessoa.
//!
//! As fotos só passam por aqui a caminho da conferência, em [`crate::didit`]: não são gravadas
//! nem vão para o log. Da resposta, fica só a data de nascimento.

use axum::{Json, extract::State, http::StatusCode};
use serde::Deserialize;
use sqlx::{PgConnection, PgPool};
use uuid::Uuid;

use crate::{
    App,
    auth::Session,
    error::{Error, Result},
    hub::Event,
    keys::Blob,
    monitor,
};

/// Uma foto de celular reduzida fica bem abaixo disso.
const MAX_IMAGE: usize = 5 * 1024 * 1024;
/// As três fotos em base64, com folga.
pub const MAX_BODY: usize = 21 * 1024 * 1024;
const CHECKS_PER_DAY: i64 = 5;
/// Idade mínima dos termos de uso.
const MIN_YEARS: i32 = 13;
/// Prazo de uma conta nova para confirmar a idade.
pub const HOURS: i32 = 72;
/// Prazo de quem já usava o Phup quando a leitura foi ligada.
const DAYS_FOR_OLD: i32 = 30;

/// As fotos de um pedido. Vivem só na memória, até a resposta.
pub struct Photos {
    pub front: Vec<u8>,
    pub back: Option<Vec<u8>>,
    pub selfie: Vec<u8>,
}

/// O que interessa da conferência. Nome, número, fotos e semelhança do rosto são descartados.
#[derive(Debug, PartialEq)]
pub enum Reading {
    /// Data de nascimento, no formato AAAA-MM-DD.
    Accepted(String),
    Refused(Refusal),
}

/// Por que a conferência recusou, sem depender de quem lê o documento.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Refusal {
    Expired,
    /// Uma tela, cópia ou impressão.
    NotOriginal,
    Unreadable,
    /// O lado com a foto não veio, ou o rosto nela não aparece.
    NoPortrait,
    Document,
    NoFace,
    ManyFaces,
    /// Uma foto de outra foto, de uma tela ou de uma máscara.
    NotLive,
    /// O rosto da selfie não é o do documento.
    OtherPerson,
}

pub fn is_date(text: &str) -> bool {
    text.len() == 10
        && text.bytes().enumerate().all(|(i, b)| match i {
            4 | 7 => b == b'-',
            _ => b.is_ascii_digit(),
        })
}

/// O tipo e a extensão, se for uma foto que aceitamos.
pub fn kind(data: &[u8]) -> Option<(&'static str, &'static str)> {
    if data.starts_with(b"\xFF\xD8\xFF") {
        Some(("image/jpeg", "jpg"))
    } else if data.starts_with(b"\x89PNG\r\n\x1a\n") {
        Some(("image/png", "png"))
    } else {
        None
    }
}

fn refusal(why: Refusal) -> Error {
    let (code, text) = match why {
        Refusal::Expired => (
            "document_expired",
            "Este documento está vencido. Envie outro que esteja válido.",
        ),
        Refusal::NotOriginal => (
            "document_not_original",
            "Fotografe o documento original, não uma tela, cópia ou impressão.",
        ),
        Refusal::Unreadable => (
            "document_unreadable",
            "Não conseguimos ler o documento. Tire outra foto, com boa luz e os quatro cantos aparecendo.",
        ),
        Refusal::NoPortrait => (
            "document_no_portrait",
            "Não achamos o seu rosto no documento. Mande também o lado que tem a sua foto, sem reflexo.",
        ),
        Refusal::Document => (
            "document_refused",
            "Não conseguimos confirmar este documento. Tente outra foto ou outro documento.",
        ),
        Refusal::NoFace => (
            "selfie_no_face",
            "Não achamos o seu rosto na selfie. Tire outra, de frente e em um lugar claro.",
        ),
        Refusal::ManyFaces => (
            "selfie_many_faces",
            "Só você pode aparecer na selfie. Tire outra, sem mais ninguém.",
        ),
        Refusal::NotLive => (
            "selfie_not_live",
            "Não conseguimos confirmar a selfie. Tire outra na hora, de frente, em um lugar claro e sem óculos escuros.",
        ),
        Refusal::OtherPerson => (
            "selfie_mismatch",
            "O rosto da selfie não parece o do documento. Tire outra selfie ou use um documento com uma foto mais recente.",
        ),
    };
    Error::invalid(code, text)
}

#[derive(Deserialize)]
pub struct Body {
    front: Blob,
    back: Option<Blob>,
    /// Só falta nos apps de antes da selfie.
    selfie: Option<Blob>,
}

pub async fn check(
    State(app): State<App>,
    session: Session,
    Json(body): Json<Body>,
) -> Result<StatusCode> {
    let reader = app.documents.as_ref().ok_or_else(|| {
        Error::not_found("documents_off", "A leitura de documentos não está ligada.")
    })?;
    let selfie = body.selfie.ok_or_else(|| {
        Error::invalid(
            "selfie_required",
            "Agora também pedimos uma selfie. Atualize o Phup e tente de novo.",
        )
    })?;
    if [Some(&body.front), body.back.as_ref(), Some(&selfie)]
        .into_iter()
        .flatten()
        .any(|photo| photo.0.len() > MAX_IMAGE || kind(&photo.0).is_none())
    {
        return Err(Error::invalid(
            "document_invalid",
            "Envie fotos em JPEG ou PNG, de até 5 MB.",
        ));
    }
    let photos = Photos {
        front: body.front.0,
        back: body.back.map(|b| b.0),
        selfie: selfie.0,
    };
    let attempt = start(&app, session.user_id).await?;
    let reading = match app
        .monitor
        .watch(monitor::Service::Documents, reader.read(photos))
        .await
    {
        Ok(reading) => reading,
        Err(error) => {
            // A falha não é da pessoa, então não conta como tentativa.
            sqlx::query("DELETE FROM document_checks WHERE id = $1")
                .bind(attempt)
                .execute(&app.db)
                .await?;
            tracing::error!("falha ao conferir um documento: {error:?}");
            return Err(Error::Client(
                StatusCode::BAD_GATEWAY,
                "documents_failed",
                "Não conseguimos conferir as fotos agora. Tente de novo em alguns minutos.",
            ));
        }
    };
    let birth = match reading {
        Reading::Accepted(birth) => birth,
        Reading::Refused(why) => return Err(refusal(why)),
    };
    let saved = sqlx::query(
        "UPDATE users SET birth_date = $2::text::date, birth_checked_at = now()
         WHERE id = $1 AND birth_date IS NULL
           AND $2::text::date <= current_date - make_interval(years => $3)",
    )
    .bind(session.user_id)
    .bind(birth)
    .bind(MIN_YEARS)
    .execute(&app.db)
    .await?
    .rows_affected();
    if saved == 0 {
        return Err(Error::conflict(
            "too_young",
            "O Phup é para quem tem 13 anos ou mais.",
        ));
    }
    app.hub.send(session.user_id, &Event::Guardian);
    Ok(StatusCode::NO_CONTENT)
}

/// Registra a tentativa antes de ler, para o limite valer com pedidos simultâneos.
async fn start(app: &App, user: Uuid) -> Result<Uuid> {
    let mut tx = app.db.begin().await?;
    let verified: bool = sqlx::query_scalar(
        "SELECT birth_date IS NOT NULL FROM users WHERE id = $1 FOR NO KEY UPDATE",
    )
    .bind(user)
    .fetch_one(&mut *tx)
    .await?;
    if verified {
        return Err(Error::conflict(
            "already_verified",
            "Sua idade já foi confirmada.",
        ));
    }
    let recent: i64 = sqlx::query_scalar(
        "SELECT count(*) FROM document_checks
         WHERE user_id = $1 AND created_at > now() - interval '1 day'",
    )
    .bind(user)
    .fetch_one(&mut *tx)
    .await?;
    if recent >= CHECKS_PER_DAY {
        return Err(Error::too_many(
            "documents_limit",
            "Muitas tentativas hoje. Tente de novo amanhã.",
        ));
    }
    let id = sqlx::query_scalar("INSERT INTO document_checks (user_id) VALUES ($1) RETURNING id")
        .bind(user)
        .fetch_one(&mut *tx)
        .await?;
    tx.commit().await?;
    Ok(id)
}

/// Ao iniciar, dá um prazo a quem já tinha conta. Com a leitura desligada, ninguém consegue
/// confirmar a idade, então ninguém tem prazo.
pub async fn set_deadlines(db: &PgPool, on: bool, review: Option<&str>) -> sqlx::Result<()> {
    if on {
        sqlx::query(
            "UPDATE users SET verify_by = now() + make_interval(days => $1)
             WHERE verify_by IS NULL AND email IS NOT NULL AND email IS DISTINCT FROM $2",
        )
        .bind(DAYS_FOR_OLD)
        .bind(review)
        .execute(db)
        .await?;
    } else {
        sqlx::query("UPDATE users SET verify_by = NULL WHERE verify_by IS NOT NULL")
            .execute(db)
            .await?;
    }
    Ok(())
}

/// Depois do prazo, quem não confirmou a idade ainda lê, mas não conversa.
pub async fn check_deadline(db: &mut PgConnection, user: Uuid) -> Result<()> {
    let late: bool = sqlx::query_scalar(
        "SELECT birth_date IS NULL AND coalesce(verify_by <= now(), false) FROM users WHERE id = $1",
    )
    .bind(user)
    .fetch_one(db)
    .await?;
    if late {
        return Err(Error::conflict(
            "age_required",
            "O prazo para confirmar a sua idade acabou. Atualize o Phup e envie o documento e a selfie em Você, Idade e guardião.",
        ));
    }
    Ok(())
}

/// Correção feita pela equipe, quando a leitura errou. Sem data, a pessoa pode mandar outro
/// documento, já com novas tentativas. Devolve quem perdeu o guardião.
pub async fn correct(db: &mut PgConnection, user: Uuid, birth: Option<&str>) -> Result<Vec<Uuid>> {
    let invalid = || Error::invalid("birth_invalid", "Essa data não existe.");
    if birth.is_some_and(|date| !is_date(date)) {
        return Err(invalid());
    }
    let adult: bool = match birth {
        None => false,
        Some(date) => {
            let (allowed, adult): (bool, bool) = sqlx::query_as(
                "SELECT d <= current_date - make_interval(years => $2)
                            AND d > current_date - interval '120 years',
                        d <= current_date - interval '18 years'
                 FROM (SELECT $1::text::date AS d) birth",
            )
            .bind(date)
            .bind(MIN_YEARS)
            .fetch_one(&mut *db)
            .await
            .map_err(|error| match error {
                sqlx::Error::Database(_) => invalid(), // como 30 de fevereiro
                other => other.into(),
            })?;
            if !allowed {
                return Err(Error::invalid(
                    "birth_out_of_range",
                    "O Phup é para quem tem 13 anos ou mais. Confira a data.",
                ));
            }
            adult
        }
    };
    sqlx::query(
        "UPDATE users SET birth_date = $2::text::date,
             birth_checked_at = CASE WHEN $2 IS NOT NULL THEN now() END,
             verify_by = CASE WHEN verify_by IS NOT NULL THEN now() + make_interval(hours => $3) END
         WHERE id = $1",
    )
    .bind(user)
    .bind(birth)
    .bind(HOURS)
    .execute(&mut *db)
    .await?;
    sqlx::query("DELETE FROM document_checks WHERE user_id = $1")
        .bind(user)
        .execute(&mut *db)
        .await?;
    if adult {
        return Ok(vec![]);
    }
    // Só um adulto confirmado pode seguir como guardião.
    Ok(sqlx::query_scalar(
        "UPDATE users SET guardian_id = NULL, guardian_since = NULL
         WHERE guardian_id = $1 RETURNING id",
    )
    .bind(user)
    .fetch_all(db)
    .await?)
}

/// As tentativas só servem para o limite do dia.
pub async fn delete_expired(db: &PgPool) -> sqlx::Result<u64> {
    let result =
        sqlx::query("DELETE FROM document_checks WHERE created_at < now() - interval '1 day'")
            .execute(db)
            .await?;
    Ok(result.rows_affected())
}
