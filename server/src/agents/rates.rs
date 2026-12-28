//! Dólar, Selic e inflação, da API pública do Banco Central.

use std::time::Duration;

use anyhow::Context;
use serde::Deserialize;

pub const URL: &str = "https://api.bcb.gov.br";

const SERIES: [(u32, &str); 3] = [
    (1, "Dólar comercial, venda, em reais"),
    (432, "Meta da taxa Selic, em % ao ano"),
    (433, "IPCA do mês, em %"),
];

#[derive(Deserialize)]
struct Point {
    data: String,
    valor: String,
}

pub async fn latest(http: &reqwest::Client, url: &str) -> anyhow::Result<String> {
    let mut lines = vec![];
    for (series, name) in SERIES {
        let points: Vec<Point> = http
            .get(format!(
                "{url}/dados/serie/bcdata.sgs.{series}/dados/ultimos/1?formato=json"
            ))
            .timeout(Duration::from_secs(15))
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        let point = points.first().context("série sem valores")?;
        lines.push(format!("{name}: {} ({})", point.valor, point.data));
    }
    lines.push("Fonte: Banco Central do Brasil.".into());
    Ok(lines.join("\n"))
}
