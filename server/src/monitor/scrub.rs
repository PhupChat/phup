//! Tira de uma mensagem de erro o que pode ser de alguém, antes de ela ser guardada.
//!
//! Na dúvida, o trecho sai: endereços de e-mail, números longos, chaves, o caminho dos endereços da
//! internet e o que vem entre aspas, menos os nomes que são do próprio código ou do banco.

const HIDDEN: &str = "…";
const MAX: usize = 500;
/// O texto entre aspas logo depois de uma destas palavras é um nome técnico.
const TECHNICAL: [&str; 9] = [
    "column",
    "constraint",
    "field",
    "function",
    "index",
    "reason",
    "relation",
    "status",
    "table",
];

pub fn scrub(text: &str) -> String {
    let text = text.split("Stack backtrace:").next().unwrap_or_default();
    let mut clean = String::new();
    let mut last = "";
    let mut rest = text.trim();
    while let Some(first) = rest.chars().next() {
        if first.is_whitespace() {
            rest = rest.trim_start();
            clean.push(' ');
        } else if first == '"' || first == '`' {
            let inside = &rest[1..];
            let end = closing(inside, first);
            let quoted = &inside[..end.unwrap_or(inside.len())];
            rest = end.map_or("", |end| &inside[end + 1..]);
            let known = TECHNICAL.contains(&quoted) || TECHNICAL.contains(&last);
            let shown = known && is_name(quoted);
            last = if shown { quoted } else { "" };
            clean.push(first);
            clean.push_str(if shown { quoted } else { HIDDEN });
            clean.push(first);
        } else {
            let end = rest
                .find(|c: char| c.is_whitespace() || c == '"' || c == '`')
                .unwrap_or(rest.len());
            let word = &rest[..end];
            rest = &rest[end..];
            // A pontuação entre o nome de um campo e o valor não conta.
            if word.contains(char::is_alphanumeric) {
                last = word.trim_matches(|c: char| !c.is_alphanumeric());
            }
            push_word(&mut clean, word);
        }
        if clean.len() > 4 * MAX {
            break;
        }
    }
    clean.chars().take(MAX).collect()
}

fn closing(text: &str, quote: char) -> Option<usize> {
    let mut escaped = false;
    text.char_indices().find_map(|(at, c)| {
        let ends = c == quote && !escaped;
        escaped = c == '\\' && !escaped;
        ends.then_some(at)
    })
}

fn is_name(text: &str) -> bool {
    text.len() <= 64
        && text.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_')
        && !is_key(text)
}

/// Números longos e sequências sem fim: identificadores, telefones, chaves, endereços IP.
fn is_key(word: &str) -> bool {
    word.bytes().filter(u8::is_ascii_digit).count() >= 5
        || word
            .split(|c: char| !c.is_alphanumeric())
            .any(|part| part.len() >= 24)
}

fn push_word(clean: &mut String, word: &str) {
    if let Some(scheme) = word.find("://") {
        let after = &word[scheme + 3..];
        let host = after.split(['/', '?', '#', ')']).next().unwrap_or_default();
        if !host.contains('@') && !is_key(host) && !word[..scheme].contains('@') {
            clean.push_str(&word[..scheme + 3 + host.len()]);
            if host.len() < after.len() {
                clean.push('/');
                clean.push_str(HIDDEN);
            }
            return;
        }
    }
    // O lugar de uma quebra no código: `src/hub.rs:118:9`.
    let ours = word.starts_with("src/") && word.contains(".rs:");
    clean.push_str(if word.contains('@') || is_key(word) && !ours {
        HIDDEN
    } else {
        word
    });
}

#[cfg(test)]
mod tests {
    use super::scrub;

    #[test]
    fn tira_o_que_pode_ser_de_alguem() {
        for (text, clean) in [
            (
                "falha ao enviar o código: permanent error (550): 5.1.1 <ana@exemplo.com>: não existe",
                "falha ao enviar o código: permanent error (550): 5.1.1 … não existe",
            ),
            (
                "error sending request for url (https://api.push.apple.com/3/device/abc123?x=1)",
                "error sending request for url (https://api.push.apple.com/…",
            ),
            (
                "invalid type: string \"Ana \\\"Lu\\\" Maria\", expected a map",
                "invalid type: string \"…\", expected a map",
            ),
            (
                "a denúncia 0b8f4c1e-7a55-4a0e-9d1b-2f6f0a3f8c11 falhou para 11987654321",
                "a denúncia … falhou para …",
            ),
            ("pedido de 203.0.113.94:5432", "pedido de …"),
            (
                "detail: Some(\"Key (name)=(Ana) exists\")",
                "detail: Some(\"…\")",
            ),
            ("aspas \"sem fim Ana", "aspas \"…\""),
        ] {
            assert_eq!(scrub(text), clean);
        }
    }

    #[test]
    fn mantem_o_que_ajuda_a_consertar() {
        for text in [
            "relation \"envelopes\" does not exist",
            "duplicate key value violates unique constraint \"users_username_key\"",
            "a Apple respondeu 403: {\"reason\":\"BadDeviceToken\"}",
            "missing field `status` at line 1 column 20",
            "panicked at src/agents/worker.rs:1182:24:",
            "Connection refused (os error 111)",
        ] {
            assert_eq!(scrub(text), text);
        }
    }

    #[test]
    fn junta_as_linhas_e_corta_o_excesso() {
        assert_eq!(
            scrub("sem banco\n\nCaused by:\n    pool timed out\n\nStack backtrace:\n 0: x"),
            "sem banco Caused by: pool timed out"
        );
        assert_eq!(scrub(&"não ".repeat(1000)).chars().count(), 500);
    }
}
