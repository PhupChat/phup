//! Testa a chave e o modelo dos agentes de IA, sem banco e sem guardar nada:
//!
//! ```sh
//! VULTR_INFERENCE_KEY=... cargo run --example agente              # lista os modelos
//! VULTR_INFERENCE_KEY=... cargo run --example agente -- <modelo>  # testa um deles
//! ```
//!
//! Um modelo serve se ele chama a ferramenta: é assim que o agente decide falar ou ficar quieto.

use anyhow::Context;
use phup_server::agents::mind::{self, Mind, tool};
use serde_json::json;

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    let key = std::env::var("VULTR_INFERENCE_KEY").context("defina VULTR_INFERENCE_KEY")?;
    let url = std::env::var("AGENT_URL").unwrap_or(mind::URL.into());
    let model = std::env::args().nth(1);
    let mind = Mind::new(url, key, model.clone().unwrap_or_default(), 1)?;
    if model.is_none() {
        for model in mind.models().await? {
            println!("{model}");
        }
        return Ok(());
    }
    let text = json!({ "texto": { "type": "string" } });
    let tools = [tool(
        "falar",
        "Manda uma mensagem no grupo.",
        text,
        &["texto"],
    )];
    let messages = [
        json!({ "role": "system", "content": "Você participa de um grupo de conversa. Só fala com a ferramenta falar." }),
        json!({ "role": "user", "content": "Ana disse: agente, quanto é 120 dividido por 4 pessoas?" }),
    ];
    let reply = mind.ask(&messages, &tools).await?;
    match reply.tool_calls.unwrap_or_default().first() {
        Some(call) => println!("serve: {} {}", call.function.name, call.function.arguments),
        None => println!("não serve: respondeu sem a ferramenta: {:?}", reply.content),
    }
    Ok(())
}
