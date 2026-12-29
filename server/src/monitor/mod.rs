//! Monitoria do próprio servidor, sem nenhum serviço de fora.
//!
//! Só há somas: quantos pedidos cada rota atendeu, em quanto tempo e quantos falharam. Uma rota
//! aparece pelo molde (`/v1/chats/{id}/messages`), nunca pelo endereço pedido, e as mensagens de erro
//! passam por [`scrub`]. Nada diz de quem foi um pedido.

mod machine;
mod page;
mod scrub;

use std::{
    collections::{BTreeMap, HashMap},
    fmt::{Debug, Write},
    future::Future,
    mem,
    sync::{Arc, Mutex},
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};

use axum::{
    extract::{MatchedPath, Request, State},
    http::{Method, StatusCode},
    middleware::Next,
    response::Response,
};
use serde::Serialize;
use sha2::{Digest, Sha256};
use sqlx::PgPool;
use tokio::time::MissedTickBehavior;
use tracing::{
    Event, Level, Subscriber,
    field::{Field, Visit},
};
use tracing_subscriber::layer::{Context, Layer};

use crate::App;
pub use page::{alerts, page};

/// Quanto tempo cada soma cobre.
const SLOT: u64 = 5 * 60;
const EVERY: Duration = Duration::from_secs(60);
/// Até quantos milissegundos vai cada faixa de duração. Depois da última, há mais uma, sem fim.
/// Mudar a lista estraga o que já está no banco.
const LIMITS: [u32; 24] = [
    1, 2, 3, 5, 7, 10, 15, 20, 30, 50, 70, 100, 150, 200, 300, 500, 700, 1_000, 2_000, 5_000,
    10_000, 20_000, 30_000, 60_000,
];
/// Problemas diferentes à espera de ir para o banco. Passando disso, só contam os já conhecidos.
const MAX_PROBLEMS: usize = 200;

tokio::task_local! {
    /// A rota que está sendo atendida, para um erro dizer onde aconteceu.
    static PLACE: String;
}

#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
enum Outcome {
    Done = 0,
    /// Quem pediu errou, não podia ou desistiu.
    Refused = 1,
    /// A culpa é do servidor ou do serviço de fora.
    Failed = 2,
}

/// O que o servidor usa fora dele.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, PartialOrd, Ord, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Service {
    Mail,
    Firebase,
    Apple,
    Turn,
    Documents,
    Model,
    Search,
    Calendar,
    Rates,
    PlayStore,
    AppStore,
}

impl Service {
    const ALL: [Self; 11] = [
        Self::Mail,
        Self::Firebase,
        Self::Apple,
        Self::Turn,
        Self::Documents,
        Self::Model,
        Self::Search,
        Self::Calendar,
        Self::Rates,
        Self::PlayStore,
        Self::AppStore,
    ];

    /// Como fica no banco. O mesmo nome que vai para o painel.
    fn name(self) -> &'static str {
        match self {
            Self::Mail => "mail",
            Self::Firebase => "firebase",
            Self::Apple => "apple",
            Self::Turn => "turn",
            Self::Documents => "documents",
            Self::Model => "model",
            Self::Search => "search",
            Self::Calendar => "calendar",
            Self::Rates => "rates",
            Self::PlayStore => "play_store",
            Self::AppStore => "app_store",
        }
    }
}

#[derive(Clone, PartialEq, Eq, PartialOrd, Ord)]
struct Call {
    slot: u64,
    kind: &'static str,
    name: String,
    outcome: Outcome,
    speed: usize,
}

#[derive(Clone, PartialEq, Eq, PartialOrd, Ord)]
struct Problem {
    level: &'static str,
    source: String,
    place: String,
    message: String,
}

#[derive(Clone, Copy)]
struct Seen {
    total: i64,
    first: f64,
    last: f64,
}

/// O que ainda não foi para o banco. A ordem dos mapas é a da gravação.
#[derive(Default)]
struct Pending {
    calls: BTreeMap<Call, i64>,
    problems: BTreeMap<Problem, Seen>,
}

impl Pending {
    fn add_problem(&mut self, problem: Problem, seen: Seen) {
        if let Some(known) = self.problems.get_mut(&problem) {
            known.total += seen.total;
            known.first = known.first.min(seen.first);
            known.last = known.last.max(seen.last);
        } else if self.problems.len() < MAX_PROBLEMS {
            self.problems.insert(problem, seen);
        }
    }
}

#[derive(Clone, Default)]
pub struct Monitor {
    pending: Arc<Mutex<Pending>>,
    /// Quantas vezes seguidas cada serviço falhou.
    failing: Arc<Mutex<HashMap<Service, u32>>>,
    /// Uma gravação por vez.
    saving: Arc<tokio::sync::Mutex<()>>,
}

fn now() -> Duration {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
}

impl Monitor {
    fn count(&self, kind: &'static str, name: String, outcome: Outcome, took: Duration) {
        let took = took.as_millis();
        let call = Call {
            slot: now().as_secs() / SLOT * SLOT,
            kind,
            name,
            outcome,
            speed: LIMITS.partition_point(|limit| u128::from(*limit) < took),
        };
        *self.pending.lock().unwrap().calls.entry(call).or_default() += 1;
    }

    /// Mede um pedido a um serviço de fora. O resultado passa intacto.
    pub async fn watch<T, E>(
        &self,
        service: Service,
        call: impl Future<Output = Result<T, E>>,
    ) -> Result<T, E> {
        let start = Instant::now();
        let result = call.await;
        let outcome = if result.is_ok() {
            Outcome::Done
        } else {
            Outcome::Failed
        };
        self.count("service", service.name().into(), outcome, start.elapsed());
        let mut failing = self.failing.lock().unwrap();
        if result.is_ok() {
            failing.remove(&service);
        } else {
            *failing.entry(service).or_default() += 1;
        }
        result
    }

    /// Quantas vezes seguidas o serviço falhou até agora.
    pub fn failures(&self, service: Service) -> u32 {
        let failing = self.failing.lock().unwrap();
        failing.get(&service).copied().unwrap_or_default()
    }

    /// Mede algo que alguém pediu ao servidor. `status` diz como acabou.
    pub async fn serve<T>(
        &self,
        name: String,
        work: impl Future<Output = T>,
        status: impl FnOnce(&T) -> StatusCode,
    ) -> T {
        let mut request = Serving {
            monitor: self,
            name: name.clone(),
            start: Instant::now(),
            outcome: None,
        };
        let result = PLACE.scope(name, work).await;
        let status = status(&result);
        request.outcome = Some(if status.is_server_error() {
            Outcome::Failed
        } else if status.is_client_error() {
            Outcome::Refused
        } else {
            Outcome::Done
        });
        result
    }

    /// Leva para o banco o que foi somado. Se ele não responder, nada se perde.
    pub async fn save(&self, db: &PgPool) -> sqlx::Result<()> {
        let _turn = self.saving.lock().await;
        let taken = mem::take(&mut *self.pending.lock().unwrap());
        let saved = write(db, &taken).await;
        if saved.is_err() {
            let mut pending = self.pending.lock().unwrap();
            for (call, total) in taken.calls {
                *pending.calls.entry(call).or_default() += total;
            }
            for (problem, seen) in taken.problems {
                pending.add_problem(problem, seen);
            }
        }
        saved
    }
}

/// Um pedido em andamento. Conta também o que não chega ao fim, porque quem pediu cansou de esperar
/// ou porque o servidor quebrou no meio.
struct Serving<'a> {
    monitor: &'a Monitor,
    name: String,
    start: Instant,
    outcome: Option<Outcome>,
}

impl Drop for Serving<'_> {
    fn drop(&mut self) {
        let outcome = self.outcome.unwrap_or(if std::thread::panicking() {
            Outcome::Failed
        } else {
            Outcome::Refused
        });
        let name = mem::take(&mut self.name);
        self.monitor
            .count("route", name, outcome, self.start.elapsed());
    }
}

/// Mede cada pedido HTTP.
pub async fn track(State(monitor): State<Monitor>, request: Request, next: Next) -> Response {
    // Sem rota, o endereço é de quem pediu: não pode virar nome.
    let path = request.extensions().get::<MatchedPath>();
    let path = path.map_or("endereço que não existe", MatchedPath::as_str);
    // O Docker e o Traefik perguntam o tempo todo, e isso esconderia os pedidos das pessoas.
    if path == "/health" {
        return next.run(request).await;
    }
    let method = match *request.method() {
        Method::GET | Method::HEAD => "GET",
        Method::POST => "POST",
        Method::PUT => "PUT",
        Method::DELETE => "DELETE",
        _ => "OUTRO",
    };
    let name = format!("{method} {path}");
    monitor
        .serve(name, next.run(request), Response::status)
        .await
}

/// Cada aviso e cada erro do log também vira uma linha no painel.
impl<S: Subscriber> Layer<S> for Monitor {
    fn on_event(&self, event: &Event<'_>, _: Context<'_, S>) {
        let level = match *event.metadata().level() {
            Level::ERROR => "error",
            Level::WARN => "warn",
            _ => return,
        };
        let mut text = Text::default();
        event.record(&mut text);
        let problem = Problem {
            level,
            source: event.metadata().target().into(),
            place: PLACE.try_with(String::clone).unwrap_or_default(),
            message: scrub::scrub(&text.0),
        };
        let at = now().as_secs_f64();
        let seen = Seen {
            total: 1,
            first: at,
            last: at,
        };
        self.pending.lock().unwrap().add_problem(problem, seen);
    }
}

#[derive(Default)]
struct Text(String);

impl Visit for Text {
    fn record_debug(&mut self, field: &Field, value: &dyn Debug) {
        // `summary` é o começo do SQL, nos avisos de consulta lenta. Os valores não fazem parte dele.
        let written = match field.name() {
            "message" => write!(self.0, "{value:?} "),
            "summary" => write!(self.0, "{} ", format!("{value:?}").trim_matches('"')),
            _ => Ok(()),
        };
        written.expect("escrever em um texto não falha");
    }
}

async fn write(db: &PgPool, pending: &Pending) -> sqlx::Result<()> {
    let mut tx = db.begin().await?;
    if !pending.calls.is_empty() {
        let calls = || pending.calls.keys();
        sqlx::query(
            "INSERT INTO monitor_calls (slot, kind, name, outcome, speed, total)
             SELECT to_timestamp(slot), kind, name, outcome, speed, total
             FROM unnest($1::float8[], $2::text[], $3::text[], $4::int2[], $5::int2[], $6::int8[])
                 AS new (slot, kind, name, outcome, speed, total)
             ON CONFLICT (slot, kind, name, outcome, speed)
                 DO UPDATE SET total = monitor_calls.total + excluded.total",
        )
        .bind(calls().map(|c| c.slot as f64).collect::<Vec<_>>())
        .bind(calls().map(|c| c.kind).collect::<Vec<_>>())
        .bind(calls().map(|c| c.name.as_str()).collect::<Vec<_>>())
        .bind(calls().map(|c| c.outcome as i16).collect::<Vec<_>>())
        .bind(calls().map(|c| c.speed as i16).collect::<Vec<_>>())
        .bind(pending.calls.values().copied().collect::<Vec<_>>())
        .execute(&mut *tx)
        .await?;
    }
    for (problem, seen) in &pending.problems {
        let Problem {
            level,
            source,
            place,
            message,
        } = problem;
        let id = Sha256::digest(format!("{level}\n{source}\n{place}\n{message}"));
        sqlx::query(
            "INSERT INTO monitor_problems (id, level, source, place, message, total, first_at, last_at)
             VALUES ($1, $2, $3, $4, $5, $6, to_timestamp($7), to_timestamp($8))
             ON CONFLICT (id) DO UPDATE SET total = monitor_problems.total + excluded.total,
                 last_at = greatest(monitor_problems.last_at, excluded.last_at)",
        )
        .bind(hex::encode(&id[..16]))
        .bind(level)
        .bind(source)
        .bind(place)
        .bind(message)
        .bind(seen.total)
        .bind(seen.first)
        .bind(seen.last)
        .execute(&mut *tx)
        .await?;
    }
    tx.commit().await
}

/// A cada minuto, grava o que foi somado e anota como a máquina está.
pub async fn run(app: App) {
    let mut machine = machine::Machine::default();
    let mut timer = tokio::time::interval(EVERY);
    timer.set_missed_tick_behavior(MissedTickBehavior::Delay);
    loop {
        timer.tick().await;
        if let Err(error) = sample(&app, machine.read()).await {
            tracing::warn!("falha ao anotar como a máquina está: {error:?}");
        }
        if let Some(turn) = &app.turn
            && let Err(error) = app.monitor.watch(Service::Turn, turn.probe()).await
            // Uma vez por queda: a contagem de falhas já mostra quanto ela dura.
            && app.monitor.failures(Service::Turn) == 1
        {
            tracing::warn!("o coturn não respondeu: {error:?}");
        }
        if let Err(error) = app.monitor.save(&app.db).await {
            tracing::warn!("falha ao gravar a monitoria: {error:?}");
        }
    }
}

async fn sample(app: &App, machine: machine::Reading) -> sqlx::Result<()> {
    let start = Instant::now();
    sqlx::query("SELECT 1").execute(&app.db).await?;
    let took = start.elapsed().as_secs_f32() * 1000.0;
    let busy = app.db.size() as usize - app.db.num_idle().min(app.db.size() as usize);
    sqlx::query(
        "INSERT INTO monitor_samples (online, db_ms, db_busy, cpu, memory_used, memory_total,
             process_memory, disk_used, disk_total) VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9)",
    )
    .bind(app.hub.online() as i32)
    .bind(took)
    .bind(busy as i32)
    .bind(machine.cpu)
    .bind(machine.memory.map(|(used, _)| used))
    .bind(machine.memory.map(|(_, total)| total))
    .bind(machine.process)
    .bind(machine.disk.map(|(used, _)| used))
    .bind(machine.disk.map(|(_, total)| total))
    .execute(&app.db)
    .await?;
    Ok(())
}

pub async fn delete_expired(db: &PgPool) -> sqlx::Result<()> {
    for query in [
        "DELETE FROM monitor_calls WHERE slot < now() - interval '30 days'",
        "DELETE FROM monitor_samples WHERE at < now() - interval '30 days'",
        "DELETE FROM monitor_problems WHERE last_at < now() - interval '30 days'",
        "DELETE FROM monitor_problems WHERE id IN
             (SELECT id FROM monitor_problems ORDER BY last_at DESC OFFSET 1000)",
    ] {
        sqlx::query(query).execute(db).await?;
    }
    Ok(())
}
