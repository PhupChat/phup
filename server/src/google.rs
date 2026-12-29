//! O acesso às APIs do Google com uma conta de serviço.

use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use anyhow::Context;
use base64::{Engine, engine::general_purpose::STANDARD};
use jsonwebtoken::{Algorithm, EncodingKey, Header};
use serde::Deserialize;
use serde_json::json;

#[derive(Deserialize)]
struct File {
    project_id: String,
    client_email: String,
    private_key: String,
    token_uri: String,
}

pub struct Account {
    pub project_id: String,
    pub email: String,
    token_uri: String,
    scope: &'static str,
    key: EncodingKey,
    access: tokio::sync::Mutex<Option<(String, Instant)>>,
}

#[derive(Deserialize)]
struct Access {
    access_token: String,
    expires_in: u64,
}

impl Account {
    /// `file` é o JSON da conta, em base64 ou direto.
    pub fn new(file: &str, scope: &'static str) -> anyhow::Result<Self> {
        // Em base64, o JSON atravessa painéis e arquivos .env sem se estragar.
        let decoded = STANDARD.decode(file.trim()).ok();
        let file = match &decoded {
            Some(bytes) => std::str::from_utf8(bytes).unwrap_or_default(),
            None => file,
        };
        // O erro não pode citar o conteúdo, que é secreto e iria para o log.
        let file: File = serde_json::from_str(file).map_err(|_| {
            anyhow::anyhow!("FCM_SERVICE_ACCOUNT não é uma conta de serviço do Firebase")
        })?;
        let key = EncodingKey::from_rsa_pem(file.private_key.as_bytes())
            .map_err(|_| anyhow::anyhow!("a private_key de FCM_SERVICE_ACCOUNT é inválida"))?;
        Ok(Self {
            project_id: file.project_id,
            email: file.client_email,
            token_uri: file.token_uri,
            scope,
            key,
            access: Default::default(),
        })
    }

    pub async fn access_token(&self, http: &reqwest::Client) -> anyhow::Result<String> {
        let mut cached = self.access.lock().await;
        if let Some((token, expires)) = &*cached
            && *expires > Instant::now()
        {
            return Ok(token.clone());
        }
        let now = SystemTime::now().duration_since(UNIX_EPOCH)?.as_secs();
        let claims = json!({
            "iss": self.email,
            "scope": self.scope,
            "aud": self.token_uri,
            "iat": now,
            "exp": now + 3600,
        });
        let assertion = jsonwebtoken::encode(&Header::new(Algorithm::RS256), &claims, &self.key)?;
        let access: Access = http
            .post(&self.token_uri)
            .form(&[
                ("grant_type", "urn:ietf:params:oauth:grant-type:jwt-bearer"),
                ("assertion", &assertion),
            ])
            .send()
            .await?
            .error_for_status()
            .context("o Google recusou a conta de serviço")?
            .json()
            .await?;
        let expires = Instant::now() + Duration::from_secs(access.expires_in.saturating_sub(60));
        *cached = Some((access.access_token.clone(), expires));
        Ok(access.access_token)
    }

    /// O próximo pedido busca um acesso novo.
    pub async fn forget(&self) {
        *self.access.lock().await = None;
    }
}
