//! Pesquisa na internet, pela Brave Search API. Cada pedido já traz os trechos das páginas, então o agente
//! nunca abre um endereço por conta própria.

use std::{collections::HashMap, time::Duration};

use serde::Deserialize;
use serde_json::json;

pub const URL: &str = "https://api.search.brave.com";

const MAX_PAGES: u32 = 6;
/// O bastante para responder sem encher o pedido ao modelo.
const MAX_TOKENS: u32 = 4096;
/// Os limites da Brave para o texto da busca.
const MAX_QUERY: usize = 600;
const MAX_WORDS: usize = 75;

#[derive(Clone)]
pub struct Web {
    pub url: String,
    pub key: String,
    /// Quantas pesquisas o agente de cada grupo pode fazer por dia.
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

impl Web {
    /// Os trechos encontrados, uma página por linha.
    pub async fn search(&self, http: &reqwest::Client, query: &str) -> anyhow::Result<String> {
        let words: Vec<_> = query.split_whitespace().take(MAX_WORDS).collect();
        let query: String = words.join(" ").chars().take(MAX_QUERY).collect();
        let answer = self.ask(http, &query).await;
        // O endereço do pedido leva o que foi pesquisado, que não pode ir para o log.
        let answer = answer.map_err(reqwest::Error::without_url)?;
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

    async fn ask(&self, http: &reqwest::Client, query: &str) -> reqwest::Result<Answer> {
        http.get(format!("{}/res/v1/llm/context", self.url))
            .header("X-Subscription-Token", &self.key)
            .query(&[
                ("q", query),
                ("country", "BR"),
                ("search_lang", "pt-br"),
                ("safesearch", "strict"),
            ])
            .query(&[
                ("maximum_number_of_urls", MAX_PAGES),
                ("maximum_number_of_tokens", MAX_TOKENS),
            ])
            .timeout(Duration::from_secs(20))
            .send()
            .await?
            .error_for_status()?
            .json()
            .await
    }
}
