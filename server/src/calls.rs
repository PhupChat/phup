//! Credenciais temporárias do serviço que liga os aparelhos em uma chamada (TURN).
//!
//! O som e a imagem passam pelo TURN já cifrados entre os aparelhos. O serviço vê os endereços
//! IP, o horário e a duração, mas não vê nem ouve nada.

use std::{
    net::SocketAddr,
    time::{Duration, SystemTime, UNIX_EPOCH},
};

use anyhow::{Context, bail};
use axum::{Json, extract::State};
use base64::{Engine, engine::general_purpose::STANDARD};
use hmac::{Hmac, Mac};
use serde::Serialize;
use sha1::Sha1;
use sha2::Sha256;
use tokio::{
    net::{UdpSocket, lookup_host},
    time::timeout,
};
use uuid::Uuid;

use crate::{
    App,
    auth::Session,
    error::{Error, Result},
};

/// Uma chamada não passa disso: o TURN recusa renovar com a credencial vencida.
const LIFETIME: Duration = Duration::from_secs(12 * 60 * 60);

#[derive(Clone)]
pub struct Turn {
    pub host: String,
    /// O mesmo `static-auth-secret` do coturn.
    pub secret: String,
}

#[derive(Serialize)]
pub struct Relay {
    urls: Vec<String>,
    username: String,
    password: String,
    expires_in: u64,
}

impl Turn {
    /// Formato do coturn com `use-auth-secret`: o nome leva a validade, e a senha o assina.
    pub fn relay(&self, user: Uuid, now: SystemTime) -> Result<Relay> {
        let expires = (now + LIFETIME).duration_since(UNIX_EPOCH)?.as_secs();
        let username = format!("{expires}:{}", self.alias(user)?);
        let mut mac = Hmac::<Sha1>::new_from_slice(self.secret.as_bytes())?;
        mac.update(username.as_bytes());
        let host = &self.host;
        Ok(Relay {
            urls: vec![
                format!("stun:{host}:3478"),
                format!("turn:{host}:3478?transport=udp"),
                format!("turn:{host}:3478?transport=tcp"),
            ],
            password: STANDARD.encode(mac.finalize().into_bytes()),
            username,
            expires_in: LIFETIME.as_secs(),
        })
    }

    /// Se o coturn responde. Ele fica fora do servidor, e sem isto uma queda só apareceria nas chamadas.
    pub async fn probe(&self) -> anyhow::Result<()> {
        let mut addresses = lookup_host((self.host.as_str(), 3478)).await?;
        let address = addresses.find(SocketAddr::is_ipv4);
        ask(address.context("o TURN_HOST não tem um endereço IPv4")?).await
    }

    /// Sempre o mesmo por pessoa, para o limite do coturn valer, mas sem revelar a conta no log.
    fn alias(&self, user: Uuid) -> Result<String> {
        let mut mac = Hmac::<Sha256>::new_from_slice(self.secret.as_bytes())?;
        mac.update(b"apelido");
        mac.update(user.as_bytes());
        Ok(hex::encode(&mac.finalize().into_bytes()[..8]))
    }
}

/// Um pedido STUN (RFC 8489) sem conta, que só pergunta o próprio endereço.
async fn ask(address: SocketAddr) -> anyhow::Result<()> {
    let socket = UdpSocket::bind("0.0.0.0:0").await?;
    socket.connect(address).await?;
    let mut request = [0; 20];
    request[1] = 1;
    request[4..8].copy_from_slice(&[0x21, 0x12, 0xa4, 0x42]);
    rand::fill(&mut request[8..]);
    let mut answer = [0; 512];
    // Um pacote pode se perder sem nada estar errado.
    for _ in 0..3 {
        socket.send(&request).await?;
        if let Ok(size) = timeout(Duration::from_secs(1), socket.recv(&mut answer)).await {
            let size = size?;
            if size >= 20 && answer[..2] == [1, 1] && answer[4..20] == request[4..] {
                return Ok(());
            }
        }
    }
    bail!("nenhuma resposta em 3 segundos")
}

pub async fn relay(State(app): State<App>, session: Session) -> Result<Json<Relay>> {
    let turn = app
        .turn
        .as_ref()
        .ok_or_else(|| Error::not_found("calls_off", "As chamadas estão desligadas."))?;
    Ok(Json(turn.relay(session.user_id, SystemTime::now())?))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn percebe_se_o_coturn_responde() {
        let server = UdpSocket::bind("127.0.0.1:0").await.unwrap();
        let address = server.local_addr().unwrap();
        let answer = async {
            let mut packet = [0; 20];
            let (size, from) = server.recv_from(&mut packet).await.unwrap();
            assert_eq!((size, &packet[..4]), (20, &[0, 1, 0, 0][..]));
            packet[0] = 1;
            server.send_to(&packet, from).await.unwrap();
        };
        let (asked, ()) = tokio::join!(ask(address), answer);
        asked.unwrap();
        drop(server);
        assert!(ask(address).await.is_err());
    }
}
