//! A Play Store, pela Google Play Developer API.

use std::time::Duration;

use chrono::Utc;
use serde::Deserialize;

use super::{Found, PACKAGE, Release, Review, Reviews, Stage, Track, read};
use crate::google::Account;

const HOST: &str = "https://androidpublisher.googleapis.com";
const SCOPE: &str = "https://www.googleapis.com/auth/androidpublisher";
/// O Google entrega as avaliações da última semana. Um dia a menos evita a beirada.
const WINDOW: i64 = 6 * 24 * 60 * 60;
const MAX_PAGES: usize = 10;

pub struct PlayStore {
    http: reqwest::Client,
    base: String,
    account: Account,
}

#[derive(Deserialize)]
struct Releases {
    #[serde(default)]
    releases: Vec<Summary>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Summary {
    #[serde(default)]
    release_name: String,
    #[serde(default)]
    release_lifecycle_state: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Page {
    #[serde(default)]
    reviews: Vec<Written>,
    token_pagination: Option<Next>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Next {
    next_page_token: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Written {
    review_id: String,
    #[serde(default)]
    comments: Vec<Comment>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Comment {
    user_comment: Option<UserComment>,
    developer_comment: Option<serde::de::IgnoredAny>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct UserComment {
    #[serde(default)]
    text: String,
    star_rating: i16,
    last_modified: Timestamp,
    app_version_name: Option<String>,
}

#[derive(Deserialize)]
struct Timestamp {
    /// Um número grande, que o Google manda como texto.
    seconds: String,
}

impl PlayStore {
    /// Usa a mesma conta de serviço dos avisos, convidada no Play Console.
    pub fn new(account: &str) -> anyhow::Result<Self> {
        Self::with_base(account, HOST)
    }

    pub fn with_base(account: &str, base: &str) -> anyhow::Result<Self> {
        Ok(Self {
            http: reqwest::Client::builder()
                .timeout(Duration::from_secs(20))
                .build()?,
            base: base.into(),
            account: Account::new(account, SCOPE)?,
        })
    }

    pub(super) fn email(&self) -> &str {
        &self.account.email
    }

    pub(super) async fn fetch(&self) -> anyhow::Result<Found> {
        let token = self.account.access_token(&self.http).await?;
        let mut found = Found::default();
        let mut releases = vec![];
        let mut refused = false;
        for (track, name) in [
            (Track::Production, "production"),
            (Track::Testing, "internal"),
        ] {
            let request = self.http.get(self.url(&format!("tracks/{name}/releases")));
            let answer = read("o Google Play", request.bearer_auth(&token)).await?;
            match found.keep::<Releases>(answer) {
                Some(answer) => releases.extend(answer.releases.into_iter().map(|release| {
                    Release::new(
                        track,
                        release.release_name,
                        stage(&release.release_lifecycle_state),
                    )
                })),
                None => refused = true,
            }
        }
        found.releases = (!refused).then_some(releases);
        let reviews = self.reviews(&token).await?;
        found.reviews = found.keep(reviews);
        Ok(found)
    }

    fn url(&self, path: &str) -> String {
        format!(
            "{}/androidpublisher/v3/applications/{PACKAGE}/{path}",
            self.base
        )
    }

    async fn reviews(&self, token: &str) -> anyhow::Result<Result<Reviews, String>> {
        let mut list = vec![];
        let mut next: Option<String> = None;
        for _ in 0..MAX_PAGES {
            let mut request = self
                .http
                .get(self.url("reviews"))
                .query(&[("maxResults", "100")])
                .bearer_auth(token);
            if let Some(next) = &next {
                request = request.query(&[("token", next)]);
            }
            let page: Page = match read("o Google Play", request).await? {
                Ok(page) => page,
                Err(why) => return Ok(Err(why)),
            };
            list.extend(page.reviews.into_iter().filter_map(review));
            next = page.token_pagination.and_then(|page| page.next_page_token);
            if next.is_none() {
                break;
            }
        }
        let now = Utc::now().timestamp();
        Ok(Ok(Reviews {
            list,
            // Se ainda há páginas, a ausência de uma avaliação não quer dizer nada.
            complete_since: if next.is_none() {
                now - WINDOW
            } else {
                i64::from(u32::MAX)
            },
        }))
    }
}

fn review(written: Written) -> Option<Review> {
    let replied = written
        .comments
        .iter()
        .any(|comment| comment.developer_comment.is_some());
    let comment = written.comments.into_iter().find_map(|c| c.user_comment)?;
    Some(Review {
        id: written.review_id,
        rating: comment.star_rating,
        title: None,
        body: comment.text.trim().into(),
        version: comment.app_version_name,
        replied,
        written_at: comment.last_modified.seconds.parse().ok()?,
    })
}

fn stage(state: &str) -> Stage {
    match state.trim_start_matches("RELEASE_LIFECYCLE_STATE_") {
        "DRAFT" => Stage::Draft,
        "NOT_SENT_FOR_REVIEW" => Stage::NotSent,
        "IN_REVIEW" => Stage::Review,
        "APPROVED_NOT_PUBLISHED" => Stage::Approved,
        "NOT_APPROVED" => Stage::Rejected,
        "PUBLISHED" => Stage::Live,
        _ => Stage::Unknown,
    }
}
