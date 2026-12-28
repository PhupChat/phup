//! O modelo de linguagem, por uma API no formato da OpenAI. Hoje, a Vultr Serverless Inference.

use std::time::Duration;

use anyhow::{Context, bail};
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
            // A resposta de erro pode repetir a conversa, que não pode ir para o log.
            bail!("o modelo respondeu {status}");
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
