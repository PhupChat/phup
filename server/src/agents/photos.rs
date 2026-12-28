//! As fotos do grupo que o agente mostra ao modelo.

use aes_gcm::{
    Aes256Gcm, KeyInit,
    aead::{Aead, Payload},
};
use base64::{Engine, engine::general_purpose::STANDARD};
use uuid::Uuid;

use super::state::Photo;
use crate::App;

const NONCE: usize = 12;

/// A foto pronta para o modelo, como um endereço `data:`. `None` se ela já saiu do servidor ou não abre.
pub async fn open(app: &App, chat: Uuid, photo: &Photo) -> sqlx::Result<Option<String>> {
    let sealed: Option<Vec<u8>> =
        sqlx::query_scalar("SELECT data FROM files WHERE id = $1 AND chat_id = $2")
            .bind(photo.id)
            .bind(chat)
            .fetch_optional(&app.db)
            .await?;
    let plain = sealed.and_then(|sealed| unseal(&sealed, photo));
    Ok(plain.and_then(|plain| {
        let kind = format(&plain)?;
        Some(format!("data:{kind};base64,{}", STANDARD.encode(plain)))
    }))
}

/// O mesmo formato do `FileCipher` do app: AES-256-GCM, com o nonce na frente e o id do arquivo como contexto.
fn unseal(sealed: &[u8], photo: &Photo) -> Option<Vec<u8>> {
    let (nonce, msg) = sealed.split_first_chunk::<NONCE>()?;
    let cipher = Aes256Gcm::new_from_slice(&STANDARD.decode(&photo.key).ok()?).ok()?;
    let id = photo.id.to_string();
    let payload = Payload {
        msg,
        aad: id.as_bytes(),
    };
    cipher.decrypt(&(*nonce).into(), payload).ok()
}

fn format(picture: &[u8]) -> Option<&'static str> {
    match picture {
        [0xFF, 0xD8, 0xFF, ..] => Some("image/jpeg"),
        [0x89, b'P', b'N', b'G', ..] => Some("image/png"),
        _ => None,
    }
}
