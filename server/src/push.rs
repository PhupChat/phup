//! Acorda o aparelho: pelo Firebase Cloud Messaging no Android, pelo APNs no iPhone.
//!
//! O aviso não leva texto, nome nem conversa: o app busca o envelope cifrado aqui e o abre
//! no próprio aparelho. O Google fica sabendo só que chegou algo, e quando. A Apple sabe também
//! se é uma chamada, porque o iPhone fechado só toca com um aviso próprio para isso.

use std::{
    sync::{Arc, Mutex},
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};

use anyhow::{Context, bail};
use axum::{Json, extract::State, http::StatusCode};
use base64::{Engine, engine::general_purpose::STANDARD};
use jsonwebtoken::{Algorithm, EncodingKey, Header};
use serde::Deserialize;
use serde_json::json;
use uuid::Uuid;

use crate::{
    App,
    auth::Session,
    error::{Error, Result},
    monitor,
};

const FCM: &str = "https://fcm.googleapis.com";
const SCOPE: &str = "https://www.googleapis.com/auth/firebase.messaging";
const APNS: &str = "https://api.push.apple.com";
/// Marca, no banco, os endereços que são da Apple.
const APNS_PREFIX: &str = "apns:";
/// O mesmo, para os que só recebem chamadas.
const VOIP_PREFIX: &str = "voip:";
/// Quem liga desiste depois disso, e um aviso atrasado tocaria à toa.
const RINGING: Duration = Duration::from_secs(45);
/// A Apple recusa um acesso com mais de uma hora, e também quem o troca a cada 20 minutos.
const APNS_ACCESS: Duration = Duration::from_secs(45 * 60);

#[derive(Clone)]
pub enum Pusher {
    Off,
    On {
        fcm: Option<Arc<Fcm>>,
        apns: Option<Arc<Apns>>,
    },
    /// Usado nos testes: guarda os endereços avisados.
    Memory(Arc<Mutex<Vec<String>>>),
}

#[derive(Debug, PartialEq)]
pub enum Outcome {
    Sent,
    /// O app foi desinstalado ou trocou de endereço.
    Gone,
}

#[derive(Deserialize)]
struct Account {
    project_id: String,
    client_email: String,
    private_key: String,
    token_uri: String,
}

pub struct Fcm {
    http: reqwest::Client,
    base: String,
    account: Account,
    key: EncodingKey,
    access: tokio::sync::Mutex<Option<(String, Instant)>>,
}

#[derive(Deserialize)]
struct Access {
    access_token: String,
    expires_in: u64,
}

impl Fcm {
    pub fn new(account: &str) -> anyhow::Result<Self> {
        Self::with_base(account, FCM)
    }

    pub fn with_base(account: &str, base: &str) -> anyhow::Result<Self> {
        // Em base64, o JSON atravessa painéis e arquivos .env sem se estragar.
        let decoded = STANDARD.decode(account.trim()).ok();
        let account = match &decoded {
            Some(bytes) => std::str::from_utf8(bytes).unwrap_or_default(),
            None => account,
        };
        // O erro não pode citar o conteúdo, que é secreto e iria para o log.
        let account: Account = serde_json::from_str(account).map_err(|_| {
            anyhow::anyhow!("FCM_SERVICE_ACCOUNT não é uma conta de serviço do Firebase")
        })?;
        let key = EncodingKey::from_rsa_pem(account.private_key.as_bytes())
            .map_err(|_| anyhow::anyhow!("a private_key de FCM_SERVICE_ACCOUNT é inválida"))?;
        Ok(Self {
            http: reqwest::Client::builder()
                .timeout(Duration::from_secs(15))
                .build()?,
            base: base.into(),
            account,
            key,
            access: Default::default(),
        })
    }

    async fn access_token(&self) -> anyhow::Result<String> {
        let mut cached = self.access.lock().await;
        if let Some((token, expires)) = &*cached
            && *expires > Instant::now()
        {
            return Ok(token.clone());
        }
        let now = SystemTime::now().duration_since(UNIX_EPOCH)?.as_secs();
        let claims = json!({
            "iss": self.account.client_email,
            "scope": SCOPE,
            "aud": self.account.token_uri,
            "iat": now,
            "exp": now + 3600,
        });
        let assertion = jsonwebtoken::encode(&Header::new(Algorithm::RS256), &claims, &self.key)?;
        let access: Access = self
            .http
            .post(&self.account.token_uri)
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

    /// `kind` diz por quê: `wake` busca mensagens, e `browser` atende um navegador.
    async fn wake(&self, token: &str, kind: &str) -> anyhow::Result<Outcome> {
        let url = format!(
            "{}/v1/projects/{}/messages:send",
            self.base, self.account.project_id
        );
        let body = json!({ "message": {
            "token": token,
            "data": { "type": kind },
            "android": { "priority": "HIGH" },
        }});
        let response = self
            .http
            .post(url)
            .bearer_auth(self.access_token().await?)
            .json(&body)
            .send()
            .await?;
        match response.status().as_u16() {
            200 => Ok(Outcome::Sent),
            404 => Ok(Outcome::Gone),
            status => {
                if status == 401 {
                    *self.access.lock().await = None;
                }
                bail!(
                    "o Firebase respondeu {status}: {}",
                    response.text().await.unwrap_or_default()
                )
            }
        }
    }
}

/// A chave de avisos da conta de desenvolvedor da Apple.
pub struct ApnsKey {
    /// Conteúdo do arquivo .p8, em base64 ou direto.
    pub key: String,
    pub key_id: String,
    pub team_id: String,
    /// O identificador do app na App Store.
    pub topic: String,
}

pub struct Apns {
    http: reqwest::Client,
    base: String,
    config: ApnsKey,
    key: EncodingKey,
    access: tokio::sync::Mutex<Option<(String, Instant)>>,
}

impl Apns {
    pub fn new(config: ApnsKey) -> anyhow::Result<Self> {
        Self::with_base(config, APNS)
    }

    pub fn with_base(config: ApnsKey, base: &str) -> anyhow::Result<Self> {
        let pem = match STANDARD.decode(config.key.trim()) {
            Ok(bytes) => bytes,
            Err(_) => config.key.clone().into_bytes(),
        };
        // O erro não pode citar o conteúdo, que é secreto e iria para o log.
        let key = EncodingKey::from_ec_pem(&pem)
            .map_err(|_| anyhow::anyhow!("APNS_KEY não é uma chave .p8 da Apple"))?;
        Ok(Self {
            http: reqwest::Client::builder()
                .timeout(Duration::from_secs(15))
                // A Apple só fala HTTP/2.
                .http2_prior_knowledge()
                .build()?,
            base: base.into(),
            config,
            key,
            access: Default::default(),
        })
    }

    async fn access_token(&self) -> anyhow::Result<String> {
        let mut cached = self.access.lock().await;
        if let Some((token, expires)) = &*cached
            && *expires > Instant::now()
        {
            return Ok(token.clone());
        }
        let mut header = Header::new(Algorithm::ES256);
        header.kid = Some(self.config.key_id.clone());
        let now = SystemTime::now().duration_since(UNIX_EPOCH)?.as_secs();
        let claims = json!({ "iss": self.config.team_id, "iat": now });
        let token = jsonwebtoken::encode(&header, &claims, &self.key)?;
        *cached = Some((token.clone(), Instant::now() + APNS_ACCESS));
        Ok(token)
    }

    async fn wake(&self, token: &str) -> anyhow::Result<Outcome> {
        // O iPhone só acorda o app se houver algo para mostrar. O texto é sempre este, e o
        // próprio aparelho o troca pela mensagem depois de abri-la.
        let body = json!({ "aps": {
            "alert": { "title": "Phup", "body": "Nova mensagem" },
            "sound": "default",
            "mutable-content": 1,
            "content-available": 1,
        }});
        let request = self
            .http
            .post(format!("{}/3/device/{token}", self.base))
            .header("apns-topic", &self.config.topic)
            .header("apns-push-type", "alert")
            .json(&body);
        self.send(request).await
    }

    /// Faz o iPhone tocar. Quem está ligando, o app descobre ao abrir o envelope.
    async fn ring(&self, token: &str) -> anyhow::Result<Outcome> {
        let until = SystemTime::now().duration_since(UNIX_EPOCH)? + RINGING;
        let request = self
            .http
            .post(format!("{}/3/device/{token}", self.base))
            .header("apns-topic", format!("{}.voip", self.config.topic))
            .header("apns-push-type", "voip")
            .header("apns-expiration", until.as_secs())
            .json(&json!({ "aps": {} }));
        self.send(request).await
    }

    async fn send(&self, request: reqwest::RequestBuilder) -> anyhow::Result<Outcome> {
        let response = request
            .bearer_auth(self.access_token().await?)
            .header("apns-priority", "10")
            .send()
            .await?;
        let status = response.status().as_u16();
        if status == 200 {
            return Ok(Outcome::Sent);
        }
        let reason = response.text().await.unwrap_or_default();
        if status == 410 || reason.contains("\"BadDeviceToken\"") {
            return Ok(Outcome::Gone);
        }
        if reason.contains("\"ExpiredProviderToken\"") {
            *self.access.lock().await = None;
        }
        bail!("a Apple respondeu {status}: {reason}")
    }
}

impl Pusher {
    pub fn new(fcm: Option<Fcm>, apns: Option<Apns>) -> Self {
        if fcm.is_none() && apns.is_none() {
            return Self::Off;
        }
        Self::On {
            fcm: fcm.map(Arc::new),
            apns: apns.map(Arc::new),
        }
    }

    pub async fn wake(&self, token: &str) -> anyhow::Result<Outcome> {
        match self {
            Self::Off => Ok(Outcome::Sent),
            Self::On { fcm, apns } => {
                if let Some(token) = token.strip_prefix(VOIP_PREFIX) {
                    match apns {
                        Some(apns) => apns.ring(token).await,
                        None => Ok(Outcome::Sent),
                    }
                } else if let Some(token) = token.strip_prefix(APNS_PREFIX) {
                    match apns {
                        Some(apns) => apns.wake(token).await,
                        None => Ok(Outcome::Sent),
                    }
                } else {
                    match fcm {
                        Some(fcm) => fcm.wake(token, "wake").await,
                        None => Ok(Outcome::Sent),
                    }
                }
            }
            Self::Memory(sent) => {
                sent.lock().unwrap().push(token.into());
                Ok(Outcome::Sent)
            }
        }
    }
}

impl Pusher {
    /// Chama o app porque um navegador precisa dele. Só no Android: no iPhone, todo aviso aparece
    /// na tela, e este não traz mensagem nenhuma.
    async fn call_for_browser(&self, token: &str) -> anyhow::Result<Outcome> {
        if token.starts_with(APNS_PREFIX) {
            return Ok(Outcome::Sent);
        }
        match self {
            Self::On { fcm: Some(fcm), .. } => fcm.wake(token, "browser").await,
            Self::Memory(sent) => {
                sent.lock().unwrap().push(format!("navegador:{token}"));
                Ok(Outcome::Sent)
            }
            _ => Ok(Outcome::Sent),
        }
    }
}

#[derive(Default, Deserialize)]
#[serde(rename_all = "lowercase")]
enum Service {
    #[default]
    Fcm,
    Apns,
    /// O endereço do iPhone que só recebe chamadas.
    Voip,
}

#[derive(Deserialize)]
pub struct Registration {
    token: String,
    /// Os apps de Android não mandam este campo.
    #[serde(default)]
    service: Service,
}

impl Registration {
    /// O endereço como fica no banco.
    fn address(self) -> Result<String> {
        let valid = match self.service {
            Service::Fcm => {
                (1..=4096).contains(&self.token.len())
                    && self.token.is_ascii()
                    && !self.token.starts_with(APNS_PREFIX)
                    && !self.token.starts_with(VOIP_PREFIX)
            }
            // Ele entra no caminho do pedido à Apple.
            Service::Apns | Service::Voip => {
                (1..=200).contains(&self.token.len())
                    && self.token.bytes().all(|b| b.is_ascii_hexdigit())
            }
        };
        if !valid {
            return Err(Error::invalid("push_invalid", "Endereço inválido."));
        }
        Ok(match self.service {
            Service::Fcm => self.token,
            Service::Apns => format!("{APNS_PREFIX}{}", self.token.to_ascii_lowercase()),
            Service::Voip => format!("{VOIP_PREFIX}{}", self.token.to_ascii_lowercase()),
        })
    }
}

pub async fn register(
    State(app): State<App>,
    session: Session,
    Json(body): Json<Registration>,
) -> Result<StatusCode> {
    let calls = matches!(body.service, Service::Voip);
    let token = body.address()?;
    let (clear, set) = if calls {
        (
            "UPDATE sessions SET call_token = NULL WHERE call_token = $1 AND id <> $2",
            "UPDATE sessions SET call_token = $1 WHERE id = $2",
        )
    } else {
        (
            "UPDATE sessions SET push_token = NULL WHERE push_token = $1 AND id <> $2",
            "UPDATE sessions SET push_token = $1 WHERE id = $2",
        )
    };
    let mut tx = app.db.begin().await?;
    // Se outra conta usava este mesmo aparelho, os avisos dela não vêm mais para cá.
    sqlx::query(clear)
        .bind(&token)
        .bind(session.id)
        .execute(&mut *tx)
        .await?;
    sqlx::query(set)
        .bind(&token)
        .bind(session.id)
        .execute(&mut *tx)
        .await?;
    tx.commit().await?;
    Ok(StatusCode::NO_CONTENT)
}

/// Avisa em segundo plano, se o envelope ainda não chegou ao aparelho. Com `call`, ele toca.
pub fn notify(app: &App, user: Uuid, envelope: i64, call: bool) {
    if matches!(app.pusher, Pusher::Off) {
        return;
    }
    let app = app.clone();
    tokio::spawn(async move {
        // Uma conexão aberta pode estar morta sem o servidor saber: dá um tempo para o recibo.
        if app.hub.is_online(user) {
            tokio::time::sleep(app.push_grace).await;
        }
        if let Err(error) = wake_user(&app, user, envelope, call).await {
            tracing::warn!("falha ao avisar um aparelho: {error:?}");
        }
    });
}

async fn wake_user(app: &App, user: Uuid, envelope: i64, call: bool) -> anyhow::Result<()> {
    let token: Option<String> = sqlx::query_scalar(
        "SELECT coalesce(CASE WHEN $3 THEN s.call_token END, s.push_token) FROM envelopes e
         JOIN chat_members m ON m.chat_id = e.chat_id AND m.user_id = $1
         JOIN sessions s ON s.user_id = m.user_id
         WHERE e.id = $2
           AND coalesce(CASE WHEN $3 THEN s.call_token END, s.push_token) IS NOT NULL
           AND greatest(m.delivered_id, m.skipped_id) < e.id",
    )
    .bind(user)
    .bind(envelope)
    .bind(call)
    .fetch_optional(&app.db)
    .await?;
    match token {
        Some(token) => wake_device(app, &token).await,
        None => Ok(()),
    }
}

/// Chama, em segundo plano, o celular a que um navegador está ligado.
pub fn call_for_browser(app: &App, session: Uuid) {
    let app = app.clone();
    tokio::spawn(async move {
        let called = async {
            let token: Option<String> =
                sqlx::query_scalar("SELECT push_token FROM sessions WHERE id = $1")
                    .bind(session)
                    .fetch_optional(&app.db)
                    .await?
                    .flatten();
            let Some(token) = token else { return Ok(()) };
            let outcome = app
                .monitor
                .watch(service_of(&token), app.pusher.call_for_browser(&token))
                .await?;
            forget_if_gone(&app, &token, outcome).await
        };
        if let Err(error) = called.await {
            tracing::warn!("falha ao chamar o celular de um navegador: {error:?}");
        }
    });
}

/// Por onde o aviso sai.
fn service_of(token: &str) -> monitor::Service {
    if token.starts_with(APNS_PREFIX) || token.starts_with(VOIP_PREFIX) {
        monitor::Service::Apple
    } else {
        monitor::Service::Firebase
    }
}

async fn wake_device(app: &App, token: &str) -> anyhow::Result<()> {
    let outcome = app
        .monitor
        .watch(service_of(token), app.pusher.wake(token))
        .await?;
    forget_if_gone(app, token, outcome).await
}

async fn forget_if_gone(app: &App, token: &str, outcome: Outcome) -> anyhow::Result<()> {
    if outcome == Outcome::Gone {
        // Os dois tipos de endereço têm começos diferentes: só um dos campos bate.
        sqlx::query(
            "UPDATE sessions SET push_token = nullif(push_token, $1),
                    call_token = nullif(call_token, $1)
             WHERE push_token = $1 OR call_token = $1",
        )
        .bind(token)
        .execute(&app.db)
        .await?;
    }
    Ok(())
}

/// Avisa em segundo plano que há um pedido a aprovar. Com o app aberto, ele ignora este aviso.
pub fn notify_guardian(app: &App, user: Uuid) {
    if matches!(app.pusher, Pusher::Off) {
        return;
    }
    let app = app.clone();
    tokio::spawn(async move {
        if let Err(error) = wake_guardian(&app, user).await {
            tracing::warn!("falha ao avisar um guardião: {error:?}");
        }
    });
}

async fn wake_guardian(app: &App, user: Uuid) -> anyhow::Result<()> {
    let token: Option<String> = sqlx::query_scalar(
        "SELECT push_token FROM sessions WHERE user_id = $1 AND push_token IS NOT NULL",
    )
    .bind(user)
    .fetch_optional(&app.db)
    .await?;
    match token {
        Some(token) => wake_device(app, &token).await,
        None => Ok(()),
    }
}
