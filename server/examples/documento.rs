//! Testa a leitura de um documento e a comparação com a selfie, sem banco e sem guardar nada:
//!
//! ```sh
//! DIDIT_API_KEY=... cargo run --example documento -- selfie.jpg frente.jpg [verso.jpg]
//! ```
//!
//! Mostra só se o documento foi aceito e a data de nascimento, ou o motivo da recusa.

use anyhow::Context;
use phup_server::{
    age::Photos,
    didit::{Reader, URL},
};

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    let key = std::env::var("DIDIT_API_KEY").context("defina a variável DIDIT_API_KEY")?;
    let mut photos = std::env::args().skip(1).map(std::fs::read);
    let selfie = photos.next().context("diga o arquivo da selfie")??;
    let front = photos.next().context("diga o arquivo da frente")??;
    let back = photos.next().transpose()?;
    let photos = Photos {
        front,
        back,
        selfie,
    };
    println!("{:?}", Reader::new(URL.into(), key)?.read(photos).await?);
    Ok(())
}
