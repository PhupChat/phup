//! Páginas públicas: site de apresentação, política, termos, segurança infantil e exclusão de conta.

use axum::{
    extract::Path,
    http::{HeaderName, header},
    response::{IntoResponse, Response},
};

use crate::{
    error::Error,
    users::{normalize_username, valid_username},
};

type Page<B> = ([(HeaderName, &'static str); 4], B);

fn page<B>(kind: &'static str, body: B) -> Page<B> {
    let headers = [
        (header::CONTENT_TYPE, kind),
        (
            header::CONTENT_SECURITY_POLICY,
            "default-src 'none'; style-src 'self'; script-src 'self'; img-src 'self'; \
             font-src 'self'; connect-src 'self'; form-action 'none'; base-uri 'none'; \
             frame-ancestors 'none'",
        ),
        (header::X_CONTENT_TYPE_OPTIONS, "nosniff"),
        (header::REFERRER_POLICY, "no-referrer"),
    ];
    (headers, body)
}

const HTML: &str = "text/html; charset=utf-8";

/// Uma página que não vem pronta de um arquivo.
pub fn html(body: String) -> impl IntoResponse {
    page(HTML, body)
}

pub async fn home() -> impl IntoResponse {
    page(HTML, include_str!("../web/inicio.html"))
}
/// O estilo, as imagens e as fontes do site de apresentação.
pub async fn asset(Path(file): Path<String>) -> Response {
    macro_rules! files {
        ($($name:literal => $kind:literal),* $(,)?) => {
            match file.as_str() {
                $($name => ($kind, include_bytes!(concat!("../web/site/", $name)).as_slice()),)*
                _ => return Error::not_found("page_not_found", "Este endereço não existe.").into_response(),
            }
        };
    }
    let (kind, body) = files! {
        "site.css" => "text/css; charset=utf-8",
        "mascote.svg" => "image/svg+xml",
        "qr.svg" => "image/svg+xml",
        "icone.png" => "image/png",
        "compartilhar.jpg" => "image/jpeg",
        "home.webp" => "image/webp",
        "conversa.webp" => "image/webp",
        "chamada.webp" => "image/webp",
        "momentos.webp" => "image/webp",
        "grupo.webp" => "image/webp",
        "cores.webp" => "image/webp",
        "gabarito_700.woff2" => "font/woff2",
        "figtree_400.woff2" => "font/woff2",
        "figtree_600.woff2" => "font/woff2",
    };
    // Os nomes não mudam entre versões, então o navegador guarda por pouco tempo.
    let cache = [(header::CACHE_CONTROL, "public, max-age=3600")];
    (cache, page(kind, body)).into_response()
}
/// Onde o QR code de uma pessoa leva quem o lê com a câmera do celular. Não conta se o usuário existe.
pub async fn person(Path(username): Path<String>) -> Response {
    let username = normalize_username(&username);
    if !valid_username(&username) {
        return Error::not_found("page_not_found", "Este endereço não existe.").into_response();
    }
    let body = include_str!("../web/pessoa.html").replace("{usuario}", &username);
    page(HTML, body).into_response()
}
pub async fn privacy() -> impl IntoResponse {
    page(HTML, include_str!("../web/privacidade.html"))
}
pub async fn terms() -> impl IntoResponse {
    page(HTML, include_str!("../web/termos.html"))
}
pub async fn child_safety() -> impl IntoResponse {
    page(HTML, include_str!("../web/seguranca-infantil.html"))
}
pub async fn delete_account() -> impl IntoResponse {
    page(HTML, include_str!("../web/excluir-conta.html"))
}
pub async fn delete_script() -> impl IntoResponse {
    page(
        "text/javascript; charset=utf-8",
        include_str!("../web/excluir-conta.js"),
    )
}
pub async fn style() -> impl IntoResponse {
    page("text/css; charset=utf-8", include_str!("../web/estilo.css"))
}
