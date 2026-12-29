//! O que a tela de monitoria mostra.

use std::collections::BTreeMap;

use axum::{
    Json,
    extract::{Query, State},
};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use sqlx::FromRow;

use super::{LIMITS, Outcome, Service, now};
use crate::{App, admin::Admin, error::Result, push::Pusher};

/// Falhas seguidas para um serviço ser dado como parado.
const DOWN: u32 = 3;
/// Mais que isto entre duas anotações é o servidor, ou o banco, fora do ar.
const GAP: f64 = 3.0 * 60.0;

#[derive(Clone, Copy, Default, Deserialize)]
#[serde(rename_all = "snake_case")]
enum Period {
    Hour,
    #[default]
    Day,
    Week,
    Month,
}

impl Period {
    /// A duração e a distância entre os pontos dos gráficos, em segundos.
    fn seconds(self) -> (i64, i64) {
        match self {
            Self::Hour => (60 * 60, 5 * 60),
            Self::Day => (24 * 60 * 60, 30 * 60),
            Self::Week => (7 * 24 * 60 * 60, 3 * 60 * 60),
            Self::Month => (30 * 24 * 60 * 60, 12 * 60 * 60),
        }
    }
}

#[derive(Deserialize)]
pub struct Filter {
    #[serde(default)]
    period: Period,
}

/// Somas de pedidos, com a duração em faixas.
#[derive(Default)]
struct Sum {
    total: i64,
    refused: i64,
    failed: i64,
    speeds: [i64; LIMITS.len() + 1],
}

impl Sum {
    fn add(&mut self, outcome: i16, speed: i16, total: i64) {
        self.total += total;
        if outcome == Outcome::Refused as i16 {
            self.refused += total;
        } else if outcome == Outcome::Failed as i16 {
            self.failed += total;
        }
        if let Some(sum) = self.speeds.get_mut(speed as usize) {
            *sum += total;
        }
    }

    /// O limite de cima da faixa em que está o pedido que é mais lento que `share` dos outros.
    fn quantile(&self, share: f64) -> Option<u32> {
        let wanted = (self.total as f64 * share).ceil() as i64;
        let mut seen = 0;
        let at = self.speeds.iter().position(|count| {
            seen += count;
            seen >= wanted && seen > 0
        })?;
        // Acima da última faixa não há limite: o painel escreve "mais de 1 min".
        Some(LIMITS.get(at).copied().unwrap_or(u32::MAX))
    }

    fn describe(&self) -> Value {
        json!({
            "total": self.total,
            "refused": self.refused,
            "failed": self.failed,
            "typical": self.quantile(0.5),
            "slow": self.quantile(0.95),
        })
    }
}

fn described(name: &str, sum: &Sum) -> Value {
    let mut value = sum.describe();
    value["name"] = name.into();
    value
}

/// O que pede atenção agora. O texto de cada um está no painel.
#[derive(Serialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum Alert {
    Disk { percent: i64 },
    Memory { percent: i64 },
    Cpu { percent: i64 },
    Database { ms: i64 },
    Requests { failed: i64, total: i64 },
    Service { name: Service, failures: u32 },
}

pub async fn alerts(app: &App) -> Result<Vec<Alert>> {
    app.monitor.save(&app.db).await?;
    let mut alerts = vec![];
    // Um pico passa sozinho: vale a média dos últimos 10 minutos.
    let (disk, memory, cpu, database): (Option<f64>, Option<f64>, Option<f64>, Option<f64>) =
        sqlx::query_as(
            "SELECT avg(disk_used * 100.0 / nullif(disk_total, 0))::float8,
                    avg(memory_used * 100.0 / nullif(memory_total, 0))::float8,
                    avg(cpu)::float8, avg(db_ms)::float8
             FROM monitor_samples WHERE at > now() - interval '10 minutes'",
        )
        .fetch_one(&app.db)
        .await?;
    let above = |value: Option<f64>, limit: f64| value.filter(|v| *v >= limit).map(|v| v as i64);
    if let Some(percent) = above(disk, 85.0) {
        alerts.push(Alert::Disk { percent });
    }
    if let Some(percent) = above(memory, 92.0) {
        alerts.push(Alert::Memory { percent });
    }
    if let Some(percent) = above(cpu, 90.0) {
        alerts.push(Alert::Cpu { percent });
    }
    if let Some(ms) = above(database, 500.0) {
        alerts.push(Alert::Database { ms });
    }
    let (failed, total): (i64, i64) = sqlx::query_as(
        "SELECT coalesce(sum(total) FILTER (WHERE outcome = $1), 0)::int8, coalesce(sum(total), 0)::int8
         FROM monitor_calls WHERE kind = 'route' AND slot > now() - interval '15 minutes'",
    )
    .bind(Outcome::Failed as i16)
    .fetch_one(&app.db)
    .await?;
    if failed >= 5 && failed * 50 >= total {
        alerts.push(Alert::Requests { failed, total });
    }
    for name in Service::ALL {
        let failures = app.monitor.failures(name);
        if failures >= DOWN {
            alerts.push(Alert::Service { name, failures });
        }
    }
    Ok(alerts)
}

fn is_configured(app: &App, service: Service) -> bool {
    match service {
        Service::Mail => true,
        Service::Firebase => matches!(&app.pusher, Pusher::On { fcm: Some(_), .. }),
        Service::Apple => matches!(&app.pusher, Pusher::On { apns: Some(_), .. }),
        Service::Turn => app.turn.is_some(),
        Service::Documents => app.documents.is_some(),
        Service::Model | Service::Rates => app.agents.mind.is_some(),
        Service::PlayStore => app.stores.play.is_some(),
        Service::AppStore => app.stores.apple.is_some(),
        Service::Search => app.agents.mind.is_some() && app.agents.web.is_some(),
        Service::Calendar => app.agents.mind.is_some() && app.agents.google.is_some(),
    }
}

#[derive(Default, FromRow, Serialize)]
struct Sample {
    #[serde(skip)]
    at: i64,
    online: Option<i32>,
    db_ms: Option<f64>,
    cpu: Option<f64>,
    memory: Option<f64>,
}

#[derive(FromRow, Serialize)]
struct Latest {
    online: i32,
    db_ms: f32,
    db_busy: i32,
    cpu: Option<f32>,
    memory_used: Option<i64>,
    memory_total: Option<i64>,
    process_memory: Option<i64>,
    disk_used: Option<i64>,
    disk_total: Option<i64>,
}

#[derive(FromRow, Serialize)]
struct ProblemRow {
    id: String,
    level: String,
    source: String,
    place: String,
    message: String,
    total: i64,
    first_at: i64,
    last_at: i64,
}

pub async fn page(
    State(app): State<App>,
    _: Admin,
    Query(filter): Query<Filter>,
) -> Result<Json<Value>> {
    let (length, step) = filter.period.seconds();
    let now = now().as_secs() as i64;
    let start = now / step * step - length + step;
    // Também grava o que estava na memória: a tela mostra até o último pedido.
    let alerts = alerts(&app).await?;

    let rows: Vec<(String, String, i64, i16, i16, i64)> = sqlx::query_as(
        "SELECT kind, name, extract(epoch FROM slot)::int8 / $2 * $2 AS point, outcome, speed,
                sum(total)::int8
         FROM monitor_calls WHERE slot >= to_timestamp($1::float8)
         GROUP BY kind, name, point, outcome, speed",
    )
    .bind(start as f64)
    .bind(step)
    .fetch_all(&app.db)
    .await?;
    let mut all = Sum::default();
    let mut points: BTreeMap<i64, Sum> = BTreeMap::new();
    let mut routes: BTreeMap<&str, Sum> = BTreeMap::new();
    let mut services: BTreeMap<&str, Sum> = BTreeMap::new();
    for (kind, name, point, outcome, speed, total) in &rows {
        let sum = if kind == "service" {
            services.entry(name).or_default()
        } else {
            all.add(*outcome, *speed, *total);
            points
                .entry(*point)
                .or_default()
                .add(*outcome, *speed, *total);
            routes.entry(name).or_default()
        };
        sum.add(*outcome, *speed, *total);
    }

    let samples: Vec<Sample> = sqlx::query_as(
        "SELECT extract(epoch FROM at)::int8 / $2 * $2 AS at, max(online) AS online,
                avg(db_ms)::float8 AS db_ms, avg(cpu)::float8 AS cpu,
                avg(memory_used * 100.0 / nullif(memory_total, 0))::float8 AS memory
         FROM monitor_samples WHERE at >= to_timestamp($1::float8) GROUP BY 1",
    )
    .bind(start as f64)
    .bind(step)
    .fetch_all(&app.db)
    .await?;
    let mut samples: BTreeMap<i64, Sample> = samples.into_iter().map(|s| (s.at, s)).collect();

    let since: Option<f64> =
        sqlx::query_scalar("SELECT extract(epoch FROM min(at))::float8 FROM monitor_samples")
            .fetch_one(&app.db)
            .await?;
    // Antes da primeira anotação não há dados, o que é diferente de não haver pedidos.
    let begin = since.map_or(now, |since| since as i64).max(start);
    let series: Vec<Value> = (begin / step * step..=now)
        .step_by(step as usize)
        .map(|at| {
            let sum = points.remove(&at).unwrap_or_default();
            let sample = samples.remove(&at).unwrap_or_default();
            json!({
                "at": at * 1000,
                "total": sum.total,
                "failed": sum.failed,
                "slow": sum.quantile(0.95),
                "sample": sample,
            })
        })
        .collect();

    // Fora do ar: o intervalo entre duas anotações, sem o que passou antes do período.
    let gaps: Vec<(f64, f64)> = sqlx::query_as(
        "SELECT extract(epoch FROM before)::float8, extract(epoch FROM at)::float8
         FROM (SELECT at, lag(at) OVER (ORDER BY at) AS before FROM monitor_samples) s
         WHERE at >= to_timestamp($1::float8)
           AND extract(epoch FROM at - before) > $2 ORDER BY at DESC",
    )
    .bind(begin as f64)
    .bind(GAP)
    .fetch_all(&app.db)
    .await?;
    let down: f64 = gaps
        .iter()
        .map(|(from, to)| to - from.max(begin as f64))
        .sum();
    let observed = (now - begin) as f64;
    let available = (observed > 0.0).then(|| (100.0 * (1.0 - down / observed)).clamp(0.0, 100.0));

    let latest: Option<Latest> = sqlx::query_as(
        "SELECT online, db_ms, db_busy, cpu, memory_used, memory_total, process_memory,
                disk_used, disk_total FROM monitor_samples ORDER BY at DESC LIMIT 1",
    )
    .fetch_optional(&app.db)
    .await?;
    let problems: Vec<ProblemRow> = sqlx::query_as(
        "SELECT id, level, source, place, message, total,
                (extract(epoch FROM first_at) * 1000)::int8 AS first_at,
                (extract(epoch FROM last_at) * 1000)::int8 AS last_at
         FROM monitor_problems WHERE last_at >= to_timestamp($1::float8)
         ORDER BY last_at DESC LIMIT 100",
    )
    .bind(start as f64)
    .fetch_all(&app.db)
    .await?;

    let services: Vec<Value> = Service::ALL
        .into_iter()
        .filter(|service| is_configured(&app, *service))
        .map(|service| {
            let none = Sum::default();
            let sum = services.get(service.name()).unwrap_or(&none);
            let mut value = described(service.name(), sum);
            value["down"] = (app.monitor.failures(service) >= DOWN).into();
            value
        })
        .collect();
    let mut routes: Vec<_> = routes.into_iter().collect();
    routes.sort_by_key(|(_, sum)| std::cmp::Reverse((sum.failed, sum.total)));
    let gap = |(from, to): &(f64, f64)| json!({ "from": from * 1000.0, "to": to * 1000.0 });
    Ok(Json(json!({
        "since": since.map(|since| since * 1000.0),
        "step": step,
        "uptime": app.started.elapsed().as_secs(),
        "available": available,
        "alerts": alerts,
        "latest": latest,
        "requests": all.describe(),
        "series": series,
        "routes": routes.iter().map(|(name, sum)| described(name, sum)).collect::<Vec<_>>(),
        "services": services,
        "gaps": gaps.iter().map(gap).collect::<Vec<_>>(),
        "problems": problems,
    })))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_duracao_vem_do_limite_da_faixa() {
        let mut sum = Sum::default();
        assert_eq!(sum.quantile(0.95), None);
        // 90 pedidos de até 1 ms e 10 de até 100 ms.
        sum.add(0, 0, 90);
        sum.add(2, 11, 10);
        assert_eq!((sum.total, sum.failed), (100, 10));
        assert_eq!(sum.quantile(0.5), Some(1));
        assert_eq!(sum.quantile(0.95), Some(100));
        sum.add(0, LIMITS.len() as i16, 1000);
        assert_eq!(sum.quantile(0.5), Some(u32::MAX));
    }
}
