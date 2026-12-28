//! O modelo de linguagem, por uma API no formato da OpenAI. Hoje, a Vultr Serverless Inference.

use std::time::Duration;

use anyhow::{Context, bail};
use reqwest::StatusCode;
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};

pub const URL: &str = "https://api.vultrinference.com/v1";
const MAX_TOKENS: u32 = 4000;

#[derive(Clone)]
pub struct Mind {
    http: reqwest::Client,
    url: String,
    key: String,
    model: String,
    /// Quantos pedidos o agente de cada grupo pode fazer por dia.
    pub daily_calls: u32,
}

#[derive(Debug, Default, Deserialize)]
pub struct Reply {
    #[serde(default)]
    pub content: Option<String>,
    #[serde(default)]
    pub tool_calls: Option<Vec<ToolCall>>,
}

#[derive(Debug, Deserialize, Serialize)]
pub struct ToolCall {
    pub id: String,
    #[serde(rename = "type", default = "function")]
    pub kind: String,
    pub function: Function,
}

fn function() -> String {
    "function".into()
}

#[derive(Debug, Deserialize, Serialize)]
pub struct Function {
    pub name: String,
    /// JSON dentro de um texto, como a API manda.
    pub arguments: String,
}

#[derive(Deserialize)]
struct Answer {
    choices: Vec<Choice>,
}

#[derive(Deserialize)]
struct Choice {
    message: Reply,
}

/// O modelo recusou o pedido ou falhou. A resposta pode repetir a conversa, que não pode ir para o log.
#[derive(Debug)]
pub struct Refused(pub StatusCode);

impl std::fmt::Display for Refused {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "o modelo respondeu {}", self.0)
    }
}

impl std::error::Error for Refused {}

impl Refused {
    /// Chave errada, sem crédito ou pedidos demais: tirar as fotos do pedido não ajudaria.
    pub fn is_about_account(&self) -> bool {
        matches!(self.0.as_u16(), 401 | 402 | 403 | 429)
    }
}

impl Mind {
    pub fn new(url: String, key: String, model: String, daily_calls: u32) -> anyhow::Result<Self> {
        Ok(Self {
            http: reqwest::Client::builder()
                .timeout(Duration::from_secs(90))
                .build()?,
            url,
            key,
            model,
            daily_calls,
        })
    }

    pub async fn ask(&self, messages: &[Value], tools: &[Value]) -> anyhow::Result<Reply> {
        let response = self
            .http
            .post(format!("{}/chat/completions", self.url))
            .bearer_auth(&self.key)
            .json(&json!({
                "model": self.model,
                "messages": messages,
                "tools": tools,
                "tool_choice": "auto",
                "max_tokens": MAX_TOKENS,
            }))
            .send()
            .await?;
        let status = response.status();
        if !status.is_success() {
            bail!(Refused(status));
        }
        let answer: Answer = response.json().await?;
        let choice = answer.choices.into_iter().next();
        Ok(choice.context("o modelo não respondeu nada")?.message)
    }

    /// Os modelos que a chave pode usar.
    pub async fn models(&self) -> anyhow::Result<Vec<String>> {
        #[derive(Deserialize)]
        struct Model {
            id: String,
        }
        #[derive(Deserialize)]
        struct Models {
            data: Vec<Model>,
        }
        let response = self
            .http
            .get(format!("{}/models", self.url))
            .bearer_auth(&self.key)
            .send()
            .await?
            .error_for_status()?;
        let models: Models = response.json().await?;
        Ok(models.data.into_iter().map(|model| model.id).collect())
    }
}

/// Um texto seguido de imagens, no formato da OpenAI. Cada imagem é um endereço `data:`.
pub fn with_images(text: &str, images: &[String]) -> Value {
    if images.is_empty() {
        return json!(text);
    }
    let images = images
        .iter()
        .map(|url| json!({ "type": "image_url", "image_url": { "url": url } }));
    std::iter::once(json!({ "type": "text", "text": text }))
        .chain(images)
        .collect()
}

/// Alguns modelos escrevem o raciocínio junto com a resposta.
pub fn without_reasoning(text: &str) -> &str {
    text.rsplit_once("</think>")
        .map_or(text, |(_, answer)| answer)
        .trim()
}

pub fn tool(name: &str, description: &str, properties: Value, required: &[&str]) -> Value {
    json!({
        "type": "function",
        "function": {
            "name": name,
            "description": description,
            "parameters": { "type": "object", "properties": properties, "required": required },
        },
    })
}
