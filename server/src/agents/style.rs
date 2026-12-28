//! Transforma o Markdown simples que os modelos escrevem em um texto limpo e nas partes com destaque.
//!
//! O texto limpo se lê bem em qualquer versão do app, nas notificações, na busca e nas citações. Só quem
//! mostra a mensagem usa os destaques.

use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Look {
    Bold,
    Italic,
    /// Uma linha de lista, que começa com "• " ou com "1. ".
    Item,
}

/// Um trecho do texto, em unidades UTF-16, que é como o app e o navegador contam as letras.
#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
pub struct Style {
    pub look: Look,
    pub start: usize,
    pub end: usize,
}

#[derive(Default)]
struct Page {
    text: String,
    length: usize,
    styles: Vec<Style>,
}

impl Page {
    fn push(&mut self, c: char) {
        self.text.push(c);
        self.length += c.len_utf16();
    }

    fn write(&mut self, text: &str) {
        text.chars().for_each(|c| self.push(c));
    }

    fn styled(&mut self, look: Look, write: impl FnOnce(&mut Self)) {
        let start = self.length;
        write(self);
        if self.length > start {
            let end = self.length;
            self.styles.push(Style { look, start, end });
        }
    }

    fn line(&mut self, line: &str) {
        let line = line.trim();
        let line = line.strip_prefix("> ").unwrap_or(line);
        if let Some(title) = title(line) {
            // O destaque já é da linha inteira.
            let title: Vec<_> = title.replace("**", "").chars().collect();
            self.styled(Look::Bold, |page| page.inline(&title));
        } else if let Some((marker, item)) = item(line) {
            let item: Vec<_> = item.chars().collect();
            self.styled(Look::Item, |page| {
                page.write(&marker);
                page.inline(&item);
            });
        } else {
            self.inline(&line.chars().collect::<Vec<_>>());
        }
    }

    fn inline(&mut self, text: &[char]) {
        let mut at = 0;
        while at < text.len() {
            let rest = &text[at..];
            if starts(rest, "https://") || starts(rest, "http://") {
                // Um endereço pode ter "_" e "~", que ali não são destaque.
                let end = rest
                    .iter()
                    .position(|c| c.is_whitespace() || "*)]".contains(*c));
                let end = end.unwrap_or(rest.len());
                rest[..end].iter().for_each(|c| self.push(*c));
                at += end;
            } else if let Some((label, url, length)) = link(rest) {
                if label != url {
                    self.inline(label);
                    self.write(": ");
                }
                url.iter().for_each(|c| self.push(*c));
                at += length;
            } else if let Some((look, size, inner)) = marked(text, at) {
                match look {
                    Some(look) => self.styled(look, |page| page.inline(inner)),
                    None => inner.iter().for_each(|c| self.push(*c)),
                }
                at += inner.len() + 2 * size;
            } else {
                self.push(text[at]);
                at += 1;
            }
        }
    }
}

pub fn read(markdown: &str) -> (String, Vec<Style>) {
    let mut page = Page::default();
    let mut blank = false;
    for line in markdown.lines() {
        let line = line.trim();
        let rule = line.len() >= 3
            && ["-", "*", "_"]
                .iter()
                .any(|c| line.replace(c, "").is_empty());
        if line.is_empty() || rule || line.starts_with("```") {
            blank |= line.is_empty() || rule;
            continue;
        }
        if page.length > 0 {
            page.write(if blank { "\n\n" } else { "\n" });
        }
        blank = false;
        page.line(line);
    }
    (page.text, page.styles)
}

fn starts(text: &[char], prefix: &str) -> bool {
    let mut text = text.iter();
    prefix.chars().all(|c| text.next() == Some(&c))
}

fn title(line: &str) -> Option<&str> {
    let title = line.trim_start_matches('#');
    let level = line.len() - title.len();
    (1..=6).contains(&level).then_some(title)?.strip_prefix(' ')
}

/// O começo da linha de lista, já como vai aparecer, e o resto dela.
fn item(line: &str) -> Option<(String, &str)> {
    for bullet in ["- ", "* ", "+ ", "• ", "– "] {
        if let Some(item) = line.strip_prefix(bullet) {
            return Some(("• ".into(), item.trim_start()));
        }
    }
    let digits = line.bytes().take_while(u8::is_ascii_digit).count();
    let rest = &line[digits..];
    let item = rest.strip_prefix(". ").or(rest.strip_prefix(") "))?;
    // "2026. Que ano!" não é uma lista.
    (1..=2)
        .contains(&digits)
        .then(|| (format!("{}. ", &line[..digits]), item.trim_start()))
}

/// `[nome](endereço)`, e quanto isso ocupa.
fn link(text: &[char]) -> Option<(&[char], &[char], usize)> {
    if text.first() != Some(&'[') {
        return None;
    }
    let close = text.iter().position(|c| *c == ']')?;
    let url = text[close + 1..].strip_prefix(&['('])?;
    let end = url.iter().position(|c| *c == ')')?;
    let url = &url[..end];
    let safe = starts(url, "https://") || starts(url, "http://");
    let good = safe && !url.iter().any(|c| c.is_whitespace()) && close > 1;
    good.then_some((&text[1..close], url, close + end + 3))
}

/// Um trecho entre marcas que começa em `at`: o destaque, o tamanho da marca e o que está dentro.
fn marked(text: &[char], at: usize) -> Option<(Option<Look>, usize, &[char])> {
    const MARKS: [(&str, Option<Look>); 5] = [
        ("**", Some(Look::Bold)),
        ("__", Some(Look::Bold)),
        ("*", Some(Look::Italic)),
        ("_", Some(Look::Italic)),
        ("`", None),
    ];
    let inside_word = |c: Option<&char>| c.is_some_and(|c| c.is_alphanumeric());
    let rest = &text[at..];
    let (mark, look) = MARKS.into_iter().find(|(mark, _)| starts(rest, mark))?;
    let size = mark.len();
    let inner = &rest[size..];
    let before = at.checked_sub(1).and_then(|before| text.get(before));
    // "2 * 3 * 4" e "nome_do_arquivo" ficam como estão.
    if inside_word(before) || inner.first().is_none_or(|c| c.is_whitespace()) {
        return None;
    }
    let sign = mark.chars().next()?;
    let end = (1..inner.len()).find(|&end| {
        let after = &inner[end..];
        let alone =
            size == 2 || look.is_none() || (after.get(1) != Some(&sign) && inner[end - 1] != sign);
        starts(after, mark)
            && alone
            && !inner[end - 1].is_whitespace()
            && !inside_word(after.get(size))
    })?;
    Some((look, size, &inner[..end]))
}

#[cfg(test)]
mod tests {
    use super::*;

    /// O texto limpo e o que cada destaque cobre.
    fn shown(markdown: &str) -> (String, Vec<(Look, String)>) {
        let (text, styles) = read(markdown);
        let units: Vec<_> = text.encode_utf16().collect();
        let styles = styles.iter().map(|style| {
            let part = String::from_utf16(&units[style.start..style.end]).unwrap();
            (style.look, part)
        });
        let styles = styles.collect();
        (text, styles)
    }

    #[test]
    fn le_listas_e_destaques() {
        let (text, styles) = shown(
            "## Roteiro 🏖️\n\n\nLevem **protetor** e *água*:\n- **Praia**, 9h\n* Almoço\n1) Voltar\n---\nFim",
        );
        assert_eq!(
            text,
            "Roteiro 🏖️\n\nLevem protetor e água:\n• Praia, 9h\n• Almoço\n1. Voltar\n\nFim"
        );
        let expected = [
            (Look::Bold, "Roteiro 🏖️"),
            (Look::Bold, "protetor"),
            (Look::Italic, "água"),
            (Look::Bold, "Praia"),
            (Look::Item, "• Praia, 9h"),
            (Look::Item, "• Almoço"),
            (Look::Item, "1. Voltar"),
        ];
        assert_eq!(styles, expected.map(|(look, part)| (look, part.to_owned())));
    }

    #[test]
    fn deixa_em_paz_o_que_nao_e_destaque() {
        for text in [
            "2 * 3 * 4 = 24",
            "nome_do_arquivo_novo",
            "https://exemplo.com/a_b_c?d=*",
            "custa R$ 10* e *",
            "2026. Que ano!",
            "a ** b ** c",
            "-5 graus",
            "[sem endereço] (oi)",
            "* *",
            "**",
        ] {
            let (clean, styles) = read(text);
            let clean = clean.replace("• ", "* ");
            assert_eq!(clean, text);
            assert!(
                styles.iter().all(|style| style.look == Look::Item),
                "{text}"
            );
        }
    }

    #[test]
    fn mostra_os_enderecos() {
        let (text, styles) = shown(
            "**https://a.com/x_y_z** e [Site **bom**](https://b.com/a_b_c), `código`, [https://c.com](https://c.com)",
        );
        assert_eq!(
            text,
            "https://a.com/x_y_z e Site bom: https://b.com/a_b_c, código, https://c.com"
        );
        assert_eq!(styles[0], (Look::Bold, "https://a.com/x_y_z".to_owned()));
        assert_eq!(styles[1], (Look::Bold, "bom".to_owned()));
    }

    #[test]
    fn aguenta_marcas_demais() {
        let text = "*_".repeat(1_000);
        read(&text);
        read(&"[".repeat(2_000));
    }
}
