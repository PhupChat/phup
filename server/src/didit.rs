//! Leitura do documento e comparação com a selfie, pela Didit.
//!
//! É o único lugar que conhece a Didit: outro serviço só precisa de um `read` igual ao daqui.
//! Cada chamada pede para as fotos e o resultado não ficarem guardados lá.

use std::time::Duration;

use anyhow::{Context, anyhow, bail};
use axum::http::StatusCode;
use base64::{Engine, engine::general_purpose::STANDARD};
use reqwest::multipart::{Form, Part};
use serde::{Deserialize, de::DeserializeOwned};

use crate::age::{Photos, Reading, Refusal, is_date, kind};

pub const URL: &str = "https://verification.didit.me";

#[derive(Clone)]
pub struct Reader {
    http: reqwest::Client,
    url: String,
    key: String,
}

#[derive(Deserialize)]
struct DocumentAnswer {
    id_verification: Document,
}

#[derive(Deserialize)]
struct Document {
    status: String,
    date_of_birth: Option<String>,
    first_name: Option<String>,
    last_name: Option<String>,
    full_name: Option<String>,
    /// O rosto recortado do documento, em base64.
    portrait_image: Option<String>,
    #[serde(default)]
    warnings: Vec<Warning>,
}

#[derive(Deserialize)]
struct LivenessAnswer {
    liveness: Face,
}

#[derive(Deserialize)]
struct MatchAnswer {
    face_match: Face,
}

#[derive(Deserialize)]
struct Face {
    status: String,
    #[serde(default)]
    warnings: Vec<Warning>,
}

#[derive(Deserialize)]
struct Warning {
    risk: String,
    log_type: Option<String>,
}

fn has(warnings: &[Warning], codes: &[&str]) -> bool {
    warnings.iter().any(|w| codes.contains(&w.risk.as_str()))
}

impl Reader {
    pub fn new(url: String, key: String) -> anyhow::Result<Self> {
        Ok(Self {
            http: reqwest::Client::builder().build()?,
            url,
            key,
        })
    }

    /// A selfie vem primeiro, porque conferi-la custa menos que ler o documento.
    pub async fn read(&self, photos: Photos) -> anyhow::Result<Reading> {
        if let Some(why) = self.check_selfie(&photos.selfie).await? {
            return Ok(Reading::Refused(why));
        }
        let (birth, portrait) = match self.read_document(photos.front, photos.back).await? {
            Ok(read) => read,
            Err(why) => return Ok(Reading::Refused(why)),
        };
        Ok(match self.compare(photos.selfie, portrait).await? {
            Some(why) => Reading::Refused(why),
            None => Reading::Accepted(birth),
        })
    }

    /// Se a selfie é de uma pessoa ali na hora, e só dela.
    async fn check_selfie(&self, selfie: &[u8]) -> anyhow::Result<Option<Refusal>> {
        let form = Form::new().part("user_image", image(selfie.to_vec())?);
        let LivenessAnswer { liveness } = self
            .post("passive-liveness", form, 20)
            .await?
            .map_err(|text| anyhow!("a Didit recusou a selfie: {text}"))?;
        // Duas pessoas na foto são só um aviso para a Didit, mas não dá para saber quem é o dono.
        Ok(if has(&liveness.warnings, &["MULTIPLE_FACES_DETECTED"]) {
            Some(Refusal::ManyFaces)
        } else if liveness.status == "Approved" {
            None
        } else if has(&liveness.warnings, &["NO_FACE_DETECTED"]) {
            Some(Refusal::NoFace)
        } else {
            Some(Refusal::NotLive)
        })
    }

    /// A data de nascimento e o rosto do documento.
    async fn read_document(
        &self,
        front: Vec<u8>,
        back: Option<Vec<u8>>,
    ) -> anyhow::Result<Result<(String, Vec<u8>), Refusal>> {
        let mut form = Form::new()
            .text("perform_document_liveness", "true")
            .part("front_image", image(front)?);
        if let Some(back) = back {
            form = form.part("back_image", image(back)?);
        }
        let document = match self.post("id-verification", form, 60).await? {
            Ok(DocumentAnswer { id_verification }) => id_verification,
            Err(text) if text.contains("COULD_NOT_RECOGNIZE_DOCUMENT") => {
                return Ok(Err(Refusal::Unreadable));
            }
            Err(text) => bail!("a Didit recusou o pedido: {text}"),
        };
        // No sandbox, qualquer foto é aprovada como um adulto fictício.
        if [
            &document.first_name,
            &document.last_name,
            &document.full_name,
        ]
        .into_iter()
        .flatten()
        .any(|name| name.to_lowercase().contains("sandbox"))
        {
            bail!("DIDIT_API_KEY é do sandbox, que aprova qualquer documento: use a de produção");
        }
        if document.status != "Approved" {
            return Ok(Err(why_refused(document.warnings)));
        }
        let birth = document
            .date_of_birth
            .filter(|date| is_date(date))
            .ok_or_else(|| anyhow!("documento aprovado sem data de nascimento"))?;
        let Some(portrait) = document.portrait_image else {
            return Ok(Err(Refusal::NoPortrait));
        };
        let portrait = STANDARD
            .decode(portrait)
            .context("o rosto do documento não veio em base64")?;
        Ok(Ok((birth, portrait)))
    }

    /// Se o rosto é o mesmo. O limite é o da Didit, que é folgado: a foto pode ter anos.
    async fn compare(&self, selfie: Vec<u8>, portrait: Vec<u8>) -> anyhow::Result<Option<Refusal>> {
        let form = Form::new()
            .part("user_image", image(selfie)?)
            .part("ref_image", image(portrait)?);
        let MatchAnswer { face_match } = self
            .post("face-match", form, 20)
            .await?
            .map_err(|text| anyhow!("a Didit recusou a comparação: {text}"))?;
        Ok(if face_match.status == "Approved" {
            None
        } else if has(&face_match.warnings, &["NO_REFERENCE_IMAGE"]) {
            Some(Refusal::NoPortrait)
        } else {
            Some(Refusal::OtherPerson)
        })
    }

    /// O erro de dentro é o motivo que a Didit deu para recusar o pedido, sem dados da pessoa.
    async fn post<T: DeserializeOwned>(
        &self,
        path: &str,
        form: Form,
        seconds: u64,
    ) -> anyhow::Result<Result<T, String>> {
        let response = self
            .http
            .post(format!("{}/v3/{path}/", self.url))
            .timeout(Duration::from_secs(seconds))
            .header("x-api-key", &self.key)
            // Sem isto, a Didit guarda as fotos.
            .multipart(form.text("save_api_request", "false"))
            .send()
            .await?;
        let status = response.status();
        if status == StatusCode::BAD_REQUEST {
            return Ok(Err(response.text().await?));
        }
        if !status.is_success() {
            bail!("a Didit respondeu {status} em {path}: confira a chave e o crédito");
        }
        let answer = response.json().await;
        Ok(Ok(answer.context("resposta inesperada da Didit")?))
    }
}

fn why_refused(mut warnings: Vec<Warning>) -> Refusal {
    // Os outros avisos não recusam o documento.
    warnings.retain(|w| w.log_type.as_deref().is_none_or(|kind| kind == "error"));
    if has(&warnings, &["DOCUMENT_EXPIRED"]) {
        Refusal::Expired
    } else if has(
        &warnings,
        &[
            "SCREEN_CAPTURE_DETECTED",
            "PRINTED_COPY_DETECTED",
            "PUBLIC_DOCUMENT_IMAGE_DETECTED",
        ],
    ) {
        Refusal::NotOriginal
    } else if has(
        &warnings,
        &[
            "COULD_NOT_RECOGNIZE_DOCUMENT",
            "NAME_NOT_DETECTED",
            "DATE_OF_BIRTH_NOT_DETECTED",
            "DOCUMENT_NUMBER_NOT_DETECTED",
            "CRITICAL_FIELD_OCCLUSION_DETECTED",
        ],
    ) {
        Refusal::Unreadable
    } else {
        Refusal::Document
    }
}

fn image(data: Vec<u8>) -> anyhow::Result<Part> {
    let (mime, extension) = kind(&data).context("a foto precisa ser JPEG ou PNG")?;
    Ok(Part::bytes(data)
        .file_name(format!("foto.{extension}"))
        .mime_str(mime)?)
}
