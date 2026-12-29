//! A App Store, pela App Store Connect API, e a nota pública, pela busca da própria loja.

use std::time::Duration;

use anyhow::Context;
use chrono::{DateTime, Utc};
use jsonwebtoken::{Algorithm, EncodingKey, Header};
use serde::Deserialize;
use serde_json::{Value, json};

use super::{Found, PACKAGE, Release, Review, Reviews, Stage, Track, read};
use crate::push::apple_key;

const API: &str = "https://api.appstoreconnect.apple.com";
const LOOKUP: &str = "https://itunes.apple.com";
/// O Phup na App Store Connect.
const APP_ID: &str = "6852448110";
/// A Apple recusa um acesso de mais de 20 minutos. Este só precisa durar uma consulta.
const ACCESS: i64 = 5 * 60;
const MAX_REVIEWS: usize = 200;

pub struct AppleKey {
    /// Conteúdo do arquivo .p8, em base64 ou direto.
    pub key: String,
    pub key_id: String,
    pub issuer: String,
}

pub struct AppStore {
    http: reqwest::Client,
    api: String,
    lookup: String,
    key_id: String,
    issuer: String,
    key: EncodingKey,
}

/// O formato JSON:API, igual em todas as respostas.
#[derive(Deserialize)]
struct Answer {
    data: Vec<Item>,
    #[serde(default)]
    included: Vec<Item>,
}

#[derive(Deserialize)]
struct Item {
    id: String,
    #[serde(default)]
    attributes: Value,
    #[serde(default)]
    relationships: Value,
}

impl Item {
    fn text(&self, name: &str) -> &str {
        self.attributes[name].as_str().unwrap_or_default()
    }

    /// O item ligado a este, se a resposta o trouxe.
    fn linked<'a>(&self, name: &str, included: &'a [Item]) -> Option<&'a Item> {
        let id = self.relationships[name]["data"]["id"].as_str()?;
        included.iter().find(|item| item.id == id)
    }
}

impl AppStore {
    pub fn new(config: AppleKey) -> anyhow::Result<Self> {
        Self::with_base(config, API, LOOKUP)
    }

    pub fn with_base(config: AppleKey, api: &str, lookup: &str) -> anyhow::Result<Self> {
        Ok(Self {
            http: reqwest::Client::builder()
                .timeout(Duration::from_secs(20))
                .build()?,
            api: api.into(),
            lookup: lookup.into(),
            key: apple_key(&config.key).context("APPSTORE_KEY não é uma chave .p8 da Apple")?,
            key_id: config.key_id.trim().into(),
            issuer: config.issuer.trim().into(),
        })
    }

    fn access(&self) -> anyhow::Result<String> {
        let mut header = Header::new(Algorithm::ES256);
        header.kid = Some(self.key_id.clone());
        let now = Utc::now().timestamp();
        let claims = json!({
            "iss": self.issuer,
            "iat": now,
            "exp": now + ACCESS,
            "aud": "appstoreconnect-v1",
        });
        Ok(jsonwebtoken::encode(&header, &claims, &self.key)?)
    }

    pub(super) async fn fetch(&self) -> anyhow::Result<Found> {
        let token = self.access()?;
        let get = async |path: String, query: &[(&str, &str)]| {
            let request = self.http.get(format!("{}/v1/{path}", self.api));
            read::<Answer>("a App Store", request.query(query).bearer_auth(&token)).await
        };
        let mut found = Found::default();
        let versions = get(
            format!("apps/{APP_ID}/appStoreVersions"),
            &[("limit", "10"), ("include", "build")],
        )
        .await?;
        let builds = get(
            "builds".into(),
            &[
                ("filter[app]", APP_ID),
                ("sort", "-uploadedDate"),
                ("limit", "2"),
                ("include", "preReleaseVersion"),
            ],
        )
        .await?;
        let versions = found.keep(versions);
        let builds = found.keep(builds);
        found.releases = versions.zip(builds).map(|(versions, builds)| {
            let mut releases = store_versions(&versions);
            releases.extend(builds.data.iter().map(|build| test_build(build, &builds)));
            releases
        });
        let reviews = get(
            format!("apps/{APP_ID}/customerReviews"),
            &[
                ("sort", "-createdDate"),
                ("limit", "200"),
                ("include", "response"),
            ],
        )
        .await?;
        found.reviews = found.keep(reviews).map(reviews_from);
        // É só um complemento: sem ela, vale a última nota conhecida.
        found.rating = self.rating().await.unwrap_or_default();
        Ok(found)
    }

    /// A nota que aparece na loja brasileira. A App Store Connect API não a informa.
    async fn rating(&self) -> anyhow::Result<Option<(f32, i64)>> {
        let answer = self
            .http
            .get(format!("{}/lookup", self.lookup))
            .query(&[("bundleId", PACKAGE), ("country", "br")])
            .send()
            .await?
            .error_for_status()?
            .text()
            .await?;
        // A resposta vem como texto/javascript.
        let answer: Value = serde_json::from_str(&answer)?;
        let app = &answer["results"][0];
        Ok(app["averageUserRating"]
            .as_f64()
            .zip(app["userRatingCount"].as_i64())
            .filter(|(_, total)| *total > 0)
            .map(|(rating, total)| (rating as f32, total)))
    }
}

/// A que está no ar e a que está a caminho. As trocadas por outra não interessam mais.
fn store_versions(versions: &Answer) -> Vec<Release> {
    versions
        .data
        .iter()
        .filter(|version| version.text("appVersionState") != "REPLACED_WITH_NEW_VERSION")
        .map(|version| {
            let build = version.linked("build", &versions.included);
            let name = name(version.text("versionString"), build);
            Release::new(
                Track::Production,
                name,
                stage(version.text("appVersionState")),
            )
        })
        .collect()
}

fn test_build(build: &Item, builds: &Answer) -> Release {
    let version = build.linked("preReleaseVersion", &builds.included);
    let stage = match build.text("processingState") {
        "PROCESSING" => Stage::Processing,
        "FAILED" | "INVALID" => Stage::Rejected,
        "VALID" => Stage::Live,
        _ => Stage::Unknown,
    };
    let version = version.map_or("", |version| version.text("version"));
    Release::new(Track::Testing, name(version, Some(build)), stage)
}

/// "1.4.0 (82.2)", como na App Store Connect.
fn name(version: &str, build: Option<&Item>) -> String {
    match build.map(|build| build.text("version")) {
        Some(build) if !version.is_empty() => format!("{version} ({build})"),
        Some(build) => build.into(),
        None => version.into(),
    }
}

fn reviews_from(answer: Answer) -> Reviews {
    let full = answer.data.len() >= MAX_REVIEWS;
    let list: Vec<Review> = answer
        .data
        .into_iter()
        .filter_map(|item| {
            Some(Review {
                rating: item.attributes["rating"].as_i64()? as i16,
                title: Some(item.text("title").trim().to_owned()).filter(|t| !t.is_empty()),
                body: item.text("body").trim().into(),
                version: None,
                replied: item.relationships["response"]["data"].is_object(),
                written_at: DateTime::parse_from_rfc3339(item.text("createdDate"))
                    .ok()?
                    .timestamp(),
                id: item.id,
            })
        })
        .collect();
    let oldest = list.iter().map(|review| review.written_at).min();
    Reviews {
        complete_since: oldest.filter(|_| full).unwrap_or_default(),
        list,
    }
}

fn stage(state: &str) -> Stage {
    match state {
        "PREPARE_FOR_SUBMISSION" => Stage::Draft,
        "READY_FOR_REVIEW" => Stage::NotSent,
        "WAITING_FOR_REVIEW" => Stage::Waiting,
        "IN_REVIEW" => Stage::Review,
        "REJECTED" | "METADATA_REJECTED" | "INVALID_BINARY" => Stage::Rejected,
        "DEVELOPER_REJECTED" => Stage::Withdrawn,
        // Na "Accepted", outro item do mesmo envio foi recusado e espera uma decisão.
        "PENDING_DEVELOPER_RELEASE" | "ACCEPTED" => Stage::Approved,
        "PENDING_APPLE_RELEASE"
        | "WAITING_FOR_EXPORT_COMPLIANCE"
        | "PROCESSING_FOR_DISTRIBUTION" => Stage::Processing,
        "READY_FOR_DISTRIBUTION" => Stage::Live,
        _ => Stage::Unknown,
    }
}
