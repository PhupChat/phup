//! Pesquisa na internet e busca de lugares, pela Brave Search API. Cada pedido já traz os trechos das páginas, então o agente
//! nunca abre um endereço por conta própria.

use std::{collections::HashMap, time::Duration};

use serde::{Deserialize, Serialize, de::DeserializeOwned};
use serde_json::{Value, json};

pub const URL: &str = "https://api.search.brave.com";

const MAX_PAGES: &str = "6";
/// O bastante para responder sem encher o pedido ao modelo.
const MAX_TOKENS: &str = "4096";
/// Os limites da Brave para o texto da busca.
const MAX_QUERY: usize = 600;
const MAX_WORDS: usize = 75;
const MAX_SPOTS: usize = 6;
const MAX_NAME: usize = 100;
const MAX_ADDRESS: usize = 200;

#[derive(Clone)]
pub struct Web {
    pub url: String,
    pub key: String,
    /// Quantas pesquisas o agente de cada grupo pode fazer por dia, e quantas buscas de lugares.
    pub daily: u32,
}

#[derive(Deserialize)]
struct Answer {
    #[serde(default)]
    grounding: Grounding,
    #[serde(default)]
    sources: HashMap<String, Source>,
}

#[derive(Default, Deserialize)]
struct Grounding {
    #[serde(default)]
    generic: Vec<Page>,
}

#[derive(Deserialize)]
struct Page {
    url: String,
    #[serde(default)]
    title: String,
    #[serde(default)]
    snippets: Vec<String>,
}

#[derive(Deserialize)]
struct Source {
    /// A data da página em quatro formatos. O segundo é como 2026-12-28.
    age: Option<Vec<Option<String>>>,
}

/// Um lugar no mapa.
#[derive(Clone, Debug, Deserialize, PartialEq, Serialize)]
pub struct Spot {
    pub name: String,
    pub address: String,
    pub latitude: f64,
    pub longitude: f64,
}

impl Spot {
    fn read(found: &Value) -> Option<Self> {
        let text = |value: &Value, max| -> String {
            let words: Vec<_> = value
                .as_str()
                .unwrap_or_default()
                .split_whitespace()
                .collect();
            words.join(" ").chars().take(max).collect()
        };
        let name = [&found["title"], &found["name"]];
        let name = name.into_iter().find(|name| name.is_string())?;
        let point = &found["coordinates"];
        let spot = Self {
            name: text(name, MAX_NAME),
            address: text(&found["postal_address"]["displayAddress"], MAX_ADDRESS),
            latitude: point[0].as_f64()?,
            longitude: point[1].as_f64()?,
        };
        let real = spot.latitude.abs() <= 90.0 && spot.longitude.abs() <= 180.0;
        (real && !spot.name.is_empty()).then_some(spot)
    }
}

impl Web {
    /// Os trechos encontrados, uma página por linha.
    pub async fn search(&self, http: &reqwest::Client, query: &str) -> anyhow::Result<String> {
        let query = tidy(query);
        let options = [
            ("q", query.as_str()),
            ("country", "BR"),
            ("search_lang", "pt-br"),
            ("safesearch", "strict"),
            ("maximum_number_of_urls", MAX_PAGES),
            ("maximum_number_of_tokens", MAX_TOKENS),
        ];
        let answer: Answer = self.ask(http, "llm/context", &options).await?;
        let pages = answer.grounding.generic.iter().map(|page| {
            let age = answer.sources.get(&page.url).and_then(|s| s.age.as_ref());
            let date = age.and_then(|age| age.get(1)?.as_deref());
            json!({
                "titulo": page.title, "endereco": page.url, "data": date, "trechos": page.snippets,
            })
            .to_string()
        });
        let pages: Vec<_> = pages.collect();
        Ok(if pages.is_empty() {
            "Nada encontrado.".into()
        } else {
            pages.join("\n")
        })
    }

    /// Os lugares com esse nome ou endereço, os mais prováveis primeiro. `near` é uma cidade.
    pub async fn spots(
        &self,
        http: &reqwest::Client,
        query: &str,
        near: &str,
    ) -> anyhow::Result<Vec<Spot>> {
        let (query, near) = (tidy(query), tidy(near));
        let mut options = vec![
            ("q", query.as_str()),
            ("country", "BR"),
            ("search_lang", "pt-br"),
            ("safesearch", "strict"),
            ("count", "10"),
        ];
        if !near.is_empty() {
            options.push(("location", &near));
        }
        let found: Value = self.ask(http, "local/place_search", &options).await?;
        // Os estabelecimentos vêm em uma lista, e o resto do mapa, em outras.
        let lists = [
            "results",
            "addresses",
            "streets",
            "neighborhoods",
            "cities",
            "regions",
            "countries",
        ];
        let all = lists.iter().map(|list| found[list].as_array());
        let all = all.flat_map(|list| list.into_iter().flatten().take(MAX_SPOTS));
        Ok(all.filter_map(Spot::read).take(2 * MAX_SPOTS).collect())
    }

    async fn ask<T: DeserializeOwned>(
        &self,
        http: &reqwest::Client,
        path: &str,
        options: &[(&str, &str)],
    ) -> reqwest::Result<T> {
        let answer = async {
            http.get(format!("{}/res/v1/{path}", self.url))
                .header("X-Subscription-Token", &self.key)
                .query(options)
                .timeout(Duration::from_secs(20))
                .send()
                .await?
                .error_for_status()?
                .json()
                .await
        };
        // O endereço do pedido leva o que foi pesquisado, que não pode ir para o log.
        answer.await.map_err(reqwest::Error::without_url)
    }
}

fn tidy(query: &str) -> String {
    let words: Vec<_> = query.split_whitespace().take(MAX_WORDS).collect();
    words.join(" ").chars().take(MAX_QUERY).collect()
}
