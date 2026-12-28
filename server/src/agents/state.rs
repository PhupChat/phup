//! O que um agente lembra. Fica cifrado no banco: as chaves das conversas estão aqui dentro.

use anyhow::{Context, anyhow};
use chacha20poly1305::{
    ChaCha20Poly1305, KeyInit,
    aead::{Aead, AeadCore, OsRng, Payload},
};
use hmac::{Hmac, Mac};
use phup_crypto::{Change, Device};
use serde::{Deserialize, Serialize};
use sha2::Sha256;
use uuid::Uuid;

use super::{style::Style, web::Spot};
use crate::keys::Blob;

const NONCE: usize = 12;
const MAX_HISTORY: usize = 80;
const HISTORY_MS: i64 = 7 * 24 * 60 * 60 * 1000;
/// O grupo de criptografia atual e o anterior, de onde ainda podem chegar mensagens.
const MAX_GROUPS: usize = 2;

/// Cifra com uma chave tirada de `PHUP_SECRET`. O `owner` impede que uma linha do banco sirva no lugar de outra.
pub fn seal(secret: &str, owner: &str, plain: &[u8]) -> anyhow::Result<Vec<u8>> {
    let nonce = ChaCha20Poly1305::generate_nonce(&mut OsRng);
    let payload = Payload {
        msg: plain,
        aad: owner.as_bytes(),
    };
    let sealed = cipher(secret)
        .encrypt(&nonce, payload)
        .map_err(|_| anyhow!("não foi possível cifrar"))?;
    Ok([nonce.as_slice(), &sealed].concat())
}

pub fn unseal(secret: &str, owner: &str, sealed: &[u8]) -> anyhow::Result<Vec<u8>> {
    let (nonce, msg) = sealed
        .split_at_checked(NONCE)
        .context("conteúdo cifrado curto demais")?;
    let payload = Payload {
        msg,
        aad: owner.as_bytes(),
    };
    cipher(secret)
        .decrypt(nonce.into(), payload)
        .map_err(|_| anyhow!("conteúdo cifrado inválido: o PHUP_SECRET mudou?"))
}

fn cipher(secret: &str) -> ChaCha20Poly1305 {
    let mut mac =
        <Hmac<Sha256> as Mac>::new_from_slice(secret.as_bytes()).expect("qualquer tamanho");
    mac.update(b"phup/agentes");
    ChaCha20Poly1305::new(&mac.finalize().into_bytes())
}

/// Uma mensagem do grupo, como o agente a lê.
#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct Said {
    pub id: String,
    pub who: Uuid,
    pub name: String,
    pub at: i64,
    pub text: String,
    /// O id da mensagem a que esta responde.
    #[serde(default)]
    pub reply: Option<String>,
    #[serde(default)]
    pub photo: Option<Photo>,
}

/// Onde está uma foto e a chave que a abre. A foto em si não fica na memória do agente.
#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct Photo {
    pub id: Uuid,
    /// Em base64, como veio na mensagem.
    pub key: String,
    /// O modelo já a viu.
    pub seen: bool,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct Reminder {
    pub id: u32,
    pub at: i64,
    pub text: String,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct Note {
    pub id: u32,
    pub text: String,
}

/// O grupo de criptografia de uma geração da conversa.
#[derive(Debug, Deserialize, Serialize)]
pub struct Generation {
    pub number: i32,
    pub id: String,
}

/// Algo dito que ainda não saiu. O id não muda entre tentativas, para nunca sair duas vezes.
#[derive(Clone, Debug, Deserialize, Serialize)]
pub struct Outgoing {
    pub id: Uuid,
    pub at: i64,
    pub text: String,
    #[serde(default)]
    pub styles: Vec<Style>,
    pub reply: Option<Said>,
    /// Respostas prontas, que o app mostra em botões.
    #[serde(default)]
    pub suggestions: Vec<String>,
    /// Um lugar para mostrar no mapa.
    #[serde(default)]
    pub spot: Option<Spot>,
}

/// A conversa nova em que o agente ainda não pensou.
#[derive(Clone, Copy, Debug, Deserialize, Serialize)]
pub struct Pending {
    pub since: i64,
    pub think_at: i64,
    /// Alguém falou com o agente.
    pub called: bool,
    /// Alguém escreveu logo depois de uma fala do agente.
    pub answering: bool,
    pub letters: usize,
    pub failures: u32,
}

#[derive(Default, Deserialize, Serialize)]
pub struct Memory {
    pub introduced: bool,
    /// O grupo já sabe que ele vê fotos. Antes disso, nenhuma é aberta.
    #[serde(default)]
    pub told_photos: bool,
    /// O grupo já sabe que ele pesquisa na internet. Antes disso, ele não pesquisa.
    #[serde(default)]
    pub told_web: bool,
    /// Último envelope já lido.
    pub synced: i64,
    pub title: String,
    pub title_at: i64,
    pub groups: Vec<Generation>,
    pub history: Vec<Said>,
    pub notes: Vec<Note>,
    pub reminders: Vec<Reminder>,
    pub last_number: u32,
    pub outbox: Vec<Outgoing>,
    pub pending: Option<Pending>,
    /// O dia dos contadores abaixo, em Brasília.
    pub day: String,
    /// Pedidos feitos ao modelo no dia.
    pub calls: u32,
    /// Pesquisas feitas no dia.
    #[serde(default)]
    pub searches: u32,
    /// Buscas de lugares feitas no dia.
    #[serde(default)]
    pub lookups: u32,
    /// Vezes em que falou no dia sem ninguém chamar.
    pub volunteered: u32,
    /// Já avisou hoje que chegou ao limite.
    pub warned: bool,
    /// Próxima olhada da manhã e próxima conferida nas agendas.
    pub morning_at: i64,
    pub calendar_at: i64,
    /// Compromissos de que já tratou, para não repetir.
    pub told: Vec<String>,
    pub keys_at: i64,
}

#[derive(Deserialize, Serialize)]
struct Stored {
    keys: Vec<(Blob, Blob)>,
    memory: Memory,
}

/// Só os lembretes, sem abrir as chaves.
pub fn reminders(secret: &str, agent: Uuid, sealed: &[u8]) -> anyhow::Result<Vec<Reminder>> {
    let stored: Stored = serde_json::from_slice(&unseal(secret, &agent.to_string(), sealed)?)?;
    Ok(stored.memory.reminders)
}

/// As chaves e a memória, sempre gravadas juntas.
pub struct State {
    pub device: Device,
    keys: std::collections::HashMap<Vec<u8>, Vec<u8>>,
    pub memory: Memory,
}

impl State {
    pub fn new(device: Device, memory: Memory) -> Self {
        Self {
            device,
            keys: Default::default(),
            memory,
        }
    }

    pub fn open(secret: &str, agent: Uuid, sealed: &[u8]) -> anyhow::Result<Self> {
        let stored: Stored = serde_json::from_slice(&unseal(secret, &agent.to_string(), sealed)?)?;
        let keys: std::collections::HashMap<_, _> =
            stored.keys.into_iter().map(|(k, v)| (k.0, v.0)).collect();
        let entries = keys.iter().map(|(key, value)| Change {
            key: key.clone(),
            value: Some(value.clone()),
        });
        Ok(Self {
            device: Device::load(entries.collect())?,
            keys,
            memory: stored.memory,
        })
    }

    pub fn sealed(&mut self, secret: &str, agent: Uuid) -> anyhow::Result<Vec<u8>> {
        for change in self.device.take_changes()? {
            match change.value {
                Some(value) => self.keys.insert(change.key, value),
                None => self.keys.remove(&change.key),
            };
        }
        let keys = self
            .keys
            .iter()
            .map(|(k, v)| (Blob(k.clone()), Blob(v.clone())));
        let plain = serde_json::to_vec(&StoredRef {
            keys: keys.collect(),
            memory: &self.memory,
        })?;
        seal(secret, &agent.to_string(), &plain)
    }

    /// Passa a usar o grupo de uma geração nova e esquece os que já não servem.
    pub fn enter(&mut self, number: i32, id: String) {
        let groups = &mut self.memory.groups;
        groups.retain(|g| g.number != number);
        groups.push(Generation { number, id });
        while groups.len() > MAX_GROUPS {
            let old = groups.remove(0);
            if let Err(error) = self.device.delete_group(old.id) {
                tracing::warn!("grupo antigo de um agente não foi apagado: {error}");
            }
        }
    }

    pub fn group(&self, number: i32) -> Option<String> {
        let found = self.memory.groups.iter().find(|g| g.number == number);
        found.map(|g| g.id.clone())
    }
}

#[derive(Serialize)]
struct StoredRef<'a> {
    keys: Vec<(Blob, Blob)>,
    memory: &'a Memory,
}

impl Memory {
    pub fn next_number(&mut self) -> u32 {
        self.last_number += 1;
        self.last_number
    }

    /// Só a conversa recente fica, e só de quem continua no grupo.
    pub fn prune(&mut self, now: i64, members: &[Uuid]) {
        self.history
            .retain(|said| said.at > now - HISTORY_MS && members.contains(&said.who));
        let extra = self.history.len().saturating_sub(MAX_HISTORY);
        self.history.drain(..extra);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn so_abre_com_a_mesma_chave_e_o_mesmo_dono() {
        let sealed = seal("segredo", "ana", b"oi").unwrap();
        assert_eq!(unseal("segredo", "ana", &sealed).unwrap(), b"oi");
        assert!(unseal("outro", "ana", &sealed).is_err());
        assert!(unseal("segredo", "beto", &sealed).is_err());
        assert!(unseal("segredo", "ana", &sealed[..5]).is_err());
    }

    #[test]
    fn as_chaves_sobrevivem_ao_banco() {
        let agent = Uuid::new_v4();
        let device = Device::create(agent.to_string(), "aparelho".into()).unwrap();
        let mut state = State::new(device, Memory::default());
        let sealed = state.sealed("segredo", agent).unwrap();
        let mut state = State::open("segredo", agent, &sealed).unwrap();
        state.device.key_packages(1).unwrap();
        let sealed = state.sealed("segredo", agent).unwrap();
        assert!(State::open("segredo", agent, &sealed).is_ok());
    }
}
