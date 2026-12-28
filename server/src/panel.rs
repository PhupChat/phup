//! As páginas do painel de administração e do Phup no navegador, lidas uma vez ao iniciar.

use std::{collections::HashMap, fs, io, path::Path as Dir};

use axum::{
    body::Bytes,
    extract::{Path, State},
    http::{
        StatusCode,
        header::{
            CACHE_CONTROL, CONTENT_SECURITY_POLICY, CONTENT_TYPE, REFERRER_POLICY,
            X_CONTENT_TYPE_OPTIONS,
        },
    },
    response::{IntoResponse, Response},
};

use crate::App;

/// Nome do arquivo e conteúdo. Só o que está aqui é servido, então nenhum endereço alcança o resto do disco.
#[derive(Default)]
pub struct Panel(HashMap<String, Bytes>);

impl Panel {
    pub fn load(dir: impl AsRef<Dir>) -> io::Result<Self> {
        fn walk(dir: &Dir, prefix: &str, files: &mut HashMap<String, Bytes>) -> io::Result<()> {
            for entry in fs::read_dir(dir)? {
                let entry = entry?;
                let name = format!("{prefix}{}", entry.file_name().to_string_lossy());
                if entry.file_type()?.is_dir() {
                    walk(&entry.path(), &format!("{name}/"), files)?;
                } else {
                    files.insert(name, fs::read(entry.path())?.into());
                }
            }
            Ok(())
        }
        let mut files = HashMap::new();
        walk(dir.as_ref(), "", &mut files)?;
        Ok(Self(files))
    }
}

const POLICY: &str = "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; \
    img-src 'self' data:; font-src 'self'; connect-src 'self'; form-action 'self'; \
    base-uri 'none'; frame-ancestors 'none'";

/// O Phup no navegador monta fotos, áudios e vídeos na própria página (`blob:`), e os GIFs da busca
/// vêm direto do Klipy, como no app.
const BROWSER_POLICY: &str = "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; \
    img-src 'self' data: blob: https://*.klipy.com; media-src blob:; font-src 'self'; \
    connect-src 'self'; manifest-src 'self'; form-action 'none'; base-uri 'none'; frame-ancestors 'none'";

pub async fn home(State(app): State<App>) -> Response {
    send(&app.panel, POLICY, "index.html")
}

pub async fn file(State(app): State<App>, Path(path): Path<String>) -> Response {
    // As telas do painel têm endereço próprio, mas são todas a mesma página.
    let known = app.panel.0.contains_key(&path) || path.starts_with("assets/");
    send(&app.panel, POLICY, if known { &path } else { "index.html" })
}

pub async fn browser(State(app): State<App>) -> Response {
    send(&app.site, BROWSER_POLICY, "index.html")
}

pub async fn browser_file(State(app): State<App>, Path(path): Path<String>) -> Response {
    send(&app.site, BROWSER_POLICY, &path)
}

fn send(pages: &Panel, policy: &'static str, name: &str) -> Response {
    let Some(body) = pages.0.get(name) else {
        return StatusCode::NOT_FOUND.into_response();
    };
    let kind = match name.rsplit('.').next() {
        Some("html") => "text/html; charset=utf-8",
        Some("js") => "text/javascript; charset=utf-8",
        Some("css") => "text/css; charset=utf-8",
        Some("svg") => "image/svg+xml",
        Some("woff2") => "font/woff2",
        Some("png") => "image/png",
        _ => "application/octet-stream",
    };
    // Os nomes em assets/ mudam junto com o conteúdo.
    let cache = if name.starts_with("assets/") {
        "public, max-age=31536000, immutable"
    } else {
        "no-cache"
    };
    let headers = [
        (CONTENT_TYPE, kind),
        (CACHE_CONTROL, cache),
        (CONTENT_SECURITY_POLICY, policy),
        (X_CONTENT_TYPE_OPTIONS, "nosniff"),
        (REFERRER_POLICY, "no-referrer"),
    ];
    (headers, [("x-robots-tag", "noindex")], body.clone()).into_response()
}
