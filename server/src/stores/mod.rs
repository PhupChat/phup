//! O que a Play Store e a App Store dizem do app: versões, revisão e avaliações.
//!
//! O servidor só lê. Publicar, responder e declarar continuam nos sites das lojas.

mod apple;
mod play;

use std::time::{Duration, Instant};

use axum::{Json, extract::State};
use chrono::Utc;
use reqwest::{RequestBuilder, StatusCode};
use serde::{Deserialize, Serialize, de::DeserializeOwned};
use serde_json::{Value, json};
use sqlx::{FromRow, PgPool};

pub use apple::{AppStore, AppleKey};
pub use play::PlayStore;

use crate::{App, admin::Admin, error::Result, monitor::Service};

const PACKAGE: &str = "br.com.kobbo.phup";
const EVERY: Duration = Duration::from_secs(15 * 60);
/// O botão do painel não consulta de novo antes disso.
const REST: Duration = Duration::from_secs(60);
const MAX_DETAIL: usize = 300;

#[derive(Default)]
pub struct Stores {
    pub play: Option<PlayStore>,
    pub apple: Option<AppStore>,
    /// Uma consulta por vez, e quando foi a última.
    last: tokio::sync::Mutex<Option<Instant>>,
}

/// Em que pé está uma versão, com as mesmas palavras para as duas lojas.
#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
enum Stage {
    Draft,
    NotSent,
    Waiting,
    Review,
    Rejected,
    Withdrawn,
    /// Aprovada, mas só sai quando alguém liberar.
    Approved,
    Processing,
    Live,
    /// A loja criou um estado que ainda não conhecemos.
    Unknown,
}

#[derive(Clone, Copy, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
enum Track {
    Production,
    Testing,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
struct Release {
    track: Track,
    name: String,
    stage: Stage,
    /// Quando a mudança foi vista aqui. As lojas não dizem, então a primeira consulta não sabe.
    since: Option<i64>,
}

impl Release {
    fn new(track: Track, name: String, stage: Stage) -> Self {
        Self {
            track,
            name,
            stage,
            since: None,
        }
    }

    /// Nada anda sem alguém agir. As de teste ficam de fora.
    fn needs_attention(&self) -> bool {
        self.track == Track::Production
            && matches!(
                self.stage,
                Stage::NotSent | Stage::Rejected | Stage::Approved
            )
    }
}

struct Review {
    id: String,
    rating: i16,
    title: Option<String>,
    body: String,
    version: Option<String>,
    replied: bool,
    /// Em segundos, como o Google manda.
    written_at: i64,
}

struct Reviews {
    list: Vec<Review>,
    /// Daqui em diante, a lista está completa: o que não veio foi apagado na loja.
    complete_since: i64,
}

/// O que deu para ler. Uma parte pode vir sem a outra, porque cada uma pede a sua permissão.
#[derive(Default)]
struct Found {
    releases: Option<Vec<Release>>,
    reviews: Option<Reviews>,
    rating: Option<(f32, i64)>,
    /// O que a loja respondeu ao recusar o acesso.
    refused: Option<String>,
}

impl Found {
    /// Separa o que veio do motivo de não ter vindo.
    fn keep<T>(&mut self, answer: std::result::Result<T, String>) -> Option<T> {
        answer.map_err(|why| self.refused = Some(why)).ok()
    }
}

/// O erro de dentro é a recusa da loja: falta uma permissão, e insistir não resolve.
async fn read<T: DeserializeOwned>(
    store: &str,
    request: RequestBuilder,
) -> anyhow::Result<std::result::Result<T, String>> {
    let response = request.send().await?;
    let status = response.status();
    if status.is_success() {
        return Ok(Ok(response.json().await?));
    }
    let answer: Value = response.json().await.unwrap_or_default();
    let why = answer["error"]["message"]
        .as_str()
        .or(answer["errors"][0]["detail"].as_str())
        .unwrap_or("sem explicação");
    let why: String = why.chars().take(MAX_DETAIL).collect();
    match status {
        StatusCode::UNAUTHORIZED | StatusCode::FORBIDDEN | StatusCode::NOT_FOUND => {
            Ok(Err(format!("{status}: {why}")))
        }
        _ => anyhow::bail!("{store} respondeu {status}: {why}"),
    }
}

/// Consulta as lojas de tempos em tempos.
pub async fn run(app: App) {
    let mut timer = tokio::time::interval(EVERY);
    loop {
        timer.tick().await;
        if let Err(error) = refresh(&app).await {
            tracing::warn!("falha ao gravar o que as lojas disseram: {error:?}");
        }
    }
}

async fn refresh(app: &App) -> anyhow::Result<()> {
    let mut last = app.stores.last.lock().await;
    if last.is_some_and(|last| last.elapsed() < REST) {
        return Ok(());
    }
    let play = async {
        let Some(play) = &app.stores.play else {
            return Ok(());
        };
        let found = app.monitor.watch(Service::PlayStore, play.fetch()).await;
        save(&app.db, "play", found).await
    };
    let apple = async {
        let Some(apple) = &app.stores.apple else {
            return Ok(());
        };
        let found = app.monitor.watch(Service::AppStore, apple.fetch()).await;
        save(&app.db, "apple", found).await
    };
    // Uma loja com defeito não impede a outra.
    let (play, apple) = tokio::join!(play, apple);
    *last = Some(Instant::now());
    play.and(apple)
}

async fn save(db: &PgPool, store: &str, found: anyhow::Result<Found>) -> anyhow::Result<()> {
    let found = match found {
        Ok(found) => found,
        Err(error) => {
            tracing::warn!("falha ao consultar a loja ({store}): {error:?}");
            // O que já se sabia continua valendo, com a data em que foi visto.
            sqlx::query(
                "INSERT INTO store_status (store, problem) VALUES ($1, 'failed')
                 ON CONFLICT (store) DO UPDATE SET problem = 'failed', detail = NULL",
            )
            .bind(store)
            .execute(db)
            .await?;
            return Ok(());
        }
    };
    let mut tx = db.begin().await?;
    let known: Option<(Value, bool)> = sqlx::query_as(
        "SELECT releases, checked_at IS NOT NULL FROM store_status WHERE store = $1 FOR UPDATE",
    )
    .bind(store)
    .fetch_optional(&mut *tx)
    .await?;
    let (known, seen_before) = match known {
        Some((releases, seen)) => (serde_json::from_value(releases).unwrap_or_default(), seen),
        None => (vec![], false),
    };
    let complete = found.refused.is_none();
    let releases = match found.releases {
        Some(new) => date(new, &known, seen_before),
        None => known,
    };
    sqlx::query(
        "INSERT INTO store_status (store, releases, rating, ratings, problem, detail, checked_at)
         VALUES ($1, $2, $3, $4, $5, $6, CASE WHEN $7 THEN now() END)
         ON CONFLICT (store) DO UPDATE SET releases = excluded.releases,
             rating = coalesce(excluded.rating, store_status.rating),
             ratings = coalesce(excluded.ratings, store_status.ratings),
             problem = excluded.problem, detail = excluded.detail,
             checked_at = coalesce(excluded.checked_at, store_status.checked_at)",
    )
    .bind(store)
    .bind(serde_json::to_value(&releases)?)
    .bind(found.rating.map(|(rating, _)| rating))
    .bind(found.rating.map(|(_, total)| total))
    .bind((!complete).then_some("refused"))
    .bind(&found.refused)
    .bind(complete)
    .execute(&mut *tx)
    .await?;
    if let Some(reviews) = found.reviews {
        let ids: Vec<&str> = reviews.list.iter().map(|r| r.id.as_str()).collect();
        sqlx::query(
            "DELETE FROM store_reviews WHERE store = $1 AND id <> ALL($2)
                 AND written_at >= to_timestamp($3::float8)",
        )
        .bind(store)
        .bind(&ids)
        .bind(reviews.complete_since as f64)
        .execute(&mut *tx)
        .await?;
        for review in &reviews.list {
            sqlx::query(
                "INSERT INTO store_reviews (store, id, rating, title, body, version, replied, written_at)
                 VALUES ($1, $2, $3, $4, $5, $6, $7, to_timestamp($8::float8))
                 ON CONFLICT (store, id) DO UPDATE SET rating = excluded.rating,
                     title = excluded.title, body = excluded.body, version = excluded.version,
                     replied = excluded.replied, written_at = excluded.written_at",
            )
            .bind(store)
            .bind(&review.id)
            .bind(review.rating)
            .bind(&review.title)
            .bind(&review.body)
            .bind(&review.version)
            .bind(review.replied)
            .bind(review.written_at as f64)
            .execute(&mut *tx)
            .await?;
        }
    }
    tx.commit().await?;
    Ok(())
}

/// Anota quando cada versão chegou ao estado em que está.
fn date(mut new: Vec<Release>, known: &[Release], seen_before: bool) -> Vec<Release> {
    let now = seen_before.then(|| Utc::now().timestamp_millis());
    for release in &mut new {
        let same = known.iter().find(|old| {
            (old.track, &old.name, old.stage) == (release.track, &release.name, release.stage)
        });
        release.since = same.map_or(now, |old| old.since);
    }
    new
}

pub async fn delete_expired(db: &PgPool) -> sqlx::Result<()> {
    sqlx::query("DELETE FROM store_reviews WHERE written_at < now() - interval '1 year'")
        .execute(db)
        .await?;
    Ok(())
}

#[derive(FromRow)]
struct Status {
    store: String,
    releases: Value,
    rating: Option<f32>,
    ratings: Option<i64>,
    checked_at: Option<i64>,
    problem: Option<String>,
    detail: Option<String>,
}

async fn statuses(db: &PgPool) -> sqlx::Result<Vec<Status>> {
    sqlx::query_as(
        "SELECT store, releases, rating, ratings, problem, detail,
                (extract(epoch FROM checked_at) * 1000)::int8 AS checked_at FROM store_status",
    )
    .fetch_all(db)
    .await
}

impl Stores {
    pub fn new(play: Option<PlayStore>, apple: Option<AppStore>) -> Self {
        Self {
            play,
            apple,
            last: Default::default(),
        }
    }

    fn has(&self, store: &str) -> bool {
        match store {
            "play" => self.play.is_some(),
            _ => self.apple.is_some(),
        }
    }
}

/// Quantas versões esperam por alguém.
pub async fn attention(app: &App) -> Result<usize> {
    let statuses = statuses(&app.db).await?;
    let releases = statuses
        .into_iter()
        .filter(|status| app.stores.has(&status.store))
        .flat_map(|s| serde_json::from_value::<Vec<Release>>(s.releases).unwrap_or_default());
    Ok(releases.filter(Release::needs_attention).count())
}

#[derive(FromRow, Serialize)]
struct ReviewRow {
    store: String,
    id: String,
    rating: i16,
    title: Option<String>,
    body: String,
    version: Option<String>,
    replied: bool,
    written_at: i64,
}

pub async fn page(State(app): State<App>, _: Admin) -> Result<Json<Value>> {
    let known = statuses(&app.db).await?;
    let describe = |store: &str| {
        let status = known.iter().find(|status| status.store == store);
        json!({
            "store": store,
            "configured": app.stores.has(store),
            "releases": status.map_or(json!([]), |s| s.releases.clone()),
            "rating": status.and_then(|s| s.rating),
            "ratings": status.and_then(|s| s.ratings),
            "checked_at": status.and_then(|s| s.checked_at),
            "problem": status.and_then(|s| s.problem.as_deref()),
            "detail": status.and_then(|s| s.detail.as_deref()),
        })
    };
    let reviews: Vec<ReviewRow> = sqlx::query_as(
        "SELECT store, id, rating, title, body, version, replied,
                (extract(epoch FROM written_at) * 1000)::int8 AS written_at
         FROM store_reviews WHERE written_at > now() - interval '1 year'
         ORDER BY store_reviews.written_at DESC, id LIMIT 200",
    )
    .fetch_all(&app.db)
    .await?;
    Ok(Json(json!({
        "stores": [describe("play"), describe("apple")],
        "reviews": reviews,
        // Para convidar no Play Console. O e-mail não é segredo; a chave dele é.
        "play_account": app.stores.play.as_ref().map(PlayStore::email),
    })))
}

pub async fn refresh_now(state: State<App>, admin: Admin) -> Result<Json<Value>> {
    refresh(&state.0).await?;
    page(state, admin).await
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_data_so_muda_com_o_estado() {
        let release = |stage| Release::new(Track::Production, "82.2".into(), stage);
        // Na primeira consulta, não dá para saber desde quando.
        let first = date(vec![release(Stage::Waiting)], &[], false);
        assert_eq!(first[0].since, None);
        let same = date(vec![release(Stage::Waiting)], &first, true);
        assert_eq!(same[0].since, None);
        let moved = date(vec![release(Stage::Review)], &same, true);
        assert!(moved[0].since.is_some());
        assert_eq!(date(vec![release(Stage::Review)], &moved, true), moved);
    }
}
