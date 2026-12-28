//! Testa a chave e o modelo dos agentes de IA, sem banco e sem guardar nada:
//!
//! ```sh
//! VULTR_INFERENCE_KEY=... cargo run --example agente              # lista os modelos
//! VULTR_INFERENCE_KEY=... cargo run --example agente -- <modelo>  # testa um deles
//! ```
//!
//! Um modelo serve se ele chama a ferramenta: é assim que o agente decide falar ou ficar quieto.
//! Para ver as fotos do grupo, ele também precisa enxergar.

use anyhow::Context;
use phup_server::agents::mind::{self, Mind, tool};
use serde_json::json;

/// Um quadrado vermelho.
const RED: &str = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAEAAAABACAIAAAAlC+aJAAAAS0lEQVR42u3PQQkAAAgAsetfWiP4FgYrsKZeS0BAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEDgsqnc8OJg6Ln3AAAAAElFTkSuQmCC";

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
    let question = "De que cor é a imagem? Responda só com a cor.";
    let messages =
        [json!({ "role": "user", "content": mind::with_images(question, &[RED.into()]) })];
    match mind.ask(&messages, &tools).await {
        Ok(reply) => {
            let called = reply.tool_calls.unwrap_or_default();
            let called = called.first().map(|call| call.function.arguments.clone());
            let answer = called.or(reply.content).unwrap_or_default();
            if answer.to_lowercase().contains("vermelh") {
                println!("vê fotos");
            } else {
                println!("não vê fotos: disse {answer:?} de um quadrado vermelho");
            }
        }
        Err(error) => println!("não vê fotos: {error}"),
    }
    Ok(())
}
