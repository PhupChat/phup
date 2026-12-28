//! As horas dos agentes. Todos seguem Brasília, que não tem horário de verão desde 2019.

use chrono::{DateTime, Datelike, Days, FixedOffset, NaiveDateTime, NaiveTime, TimeZone, Timelike};

pub const MINUTE: i64 = 60 * 1000;
pub const HOUR: i64 = 60 * MINUTE;
pub const DAY: i64 = 24 * HOUR;

/// Fora destas horas, o agente não puxa conversa sozinho.
const WAKES: u32 = 7;
const SLEEPS: u32 = 22;
const MORNING: u32 = 8;

fn zone() -> FixedOffset {
    FixedOffset::west_opt(3 * 60 * 60).expect("fuso válido")
}

pub fn now() -> i64 {
    chrono::Utc::now().timestamp_millis()
}

fn local(at: i64) -> DateTime<FixedOffset> {
    zone()
        .timestamp_millis_opt(at)
        .single()
        .unwrap_or_else(|| zone().timestamp_nanos(0))
}

const WEEKDAYS: [&str; 7] = ["seg", "ter", "qua", "qui", "sex", "sáb", "dom"];

/// "sáb 26/12/2026"
pub fn describe_day(at: i64) -> String {
    let time = local(at);
    let weekday = WEEKDAYS[time.weekday().num_days_from_monday() as usize];
    format!("{weekday} {}", time.format("%d/%m/%Y"))
}

/// "sáb 26/12/2026 21:05"
pub fn describe(at: i64) -> String {
    format!("{} {}", describe_day(at), local(at).format("%H:%M"))
}

pub fn day(at: i64) -> String {
    local(at).format("%Y-%m-%d").to_string()
}

pub fn awake(at: i64) -> bool {
    (WAKES..SLEEPS).contains(&local(at).hour())
}

/// As próximas 8 horas da manhã.
pub fn next_morning(at: i64) -> i64 {
    let time = local(at);
    let morning = NaiveTime::from_hms_opt(MORNING, 0, 0).expect("hora válida");
    let mut date = time.date_naive();
    if time.time() >= morning {
        date = date + Days::new(1);
    }
    millis(date.and_time(morning))
}

fn millis(local: NaiveDateTime) -> i64 {
    // Um deslocamento fixo nunca tem horas repetidas nem puladas.
    zone()
        .from_local_datetime(&local)
        .single()
        .map_or(0, |time| time.timestamp_millis())
}

/// Lê "2026-12-31T18:30", com ou sem segundos.
pub fn parse_local(text: &str) -> Option<i64> {
    let text = text.trim().replace(' ', "T");
    ["%Y-%m-%dT%H:%M", "%Y-%m-%dT%H:%M:%S"]
        .iter()
        .find_map(|format| NaiveDateTime::parse_from_str(&text, format).ok())
        .map(millis)
}

/// O começo de um dia escrito como "2026-12-31".
pub fn parse_day(text: &str) -> Option<i64> {
    parse_local(&format!("{}T00:00", text.trim()))
}

pub fn parse_instant(text: &str) -> Option<i64> {
    let time = DateTime::parse_from_rfc3339(text).ok()?;
    Some(time.timestamp_millis())
}

pub fn rfc3339(at: i64) -> String {
    local(at).to_rfc3339()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn segue_brasilia() {
        let at = parse_local("2026-12-26T21:05").unwrap();
        assert_eq!(parse_instant("2026-12-27T00:05:00Z"), Some(at));
        assert_eq!(describe(at), "sáb 26/12/2026 21:05");
        assert_eq!(day(at), "2026-12-26");
        assert!(awake(at));
        assert!(!awake(at + HOUR));
        assert_eq!(describe(next_morning(at)), "dom 27/12/2026 08:00");
        let dawn = parse_local("2026-12-26 07:59").unwrap();
        assert_eq!(describe(next_morning(dawn)), "sáb 26/12/2026 08:00");
        assert_eq!(parse_local("amanhã"), None);
    }
}
