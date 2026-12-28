//! Memória, processador e disco, lidos do Linux. Dentro de um contêiner, os números são os da
//! máquina inteira, menos o da memória do próprio servidor. Em outros sistemas, ficam vazios.

use std::fs;

#[derive(Default)]
pub struct Reading {
    /// De 0 a 100, desde a leitura anterior.
    pub cpu: Option<f32>,
    /// Usada e total, em bytes.
    pub memory: Option<(i64, i64)>,
    pub process: Option<i64>,
    pub disk: Option<(i64, i64)>,
}

/// Guarda a leitura anterior do processador: o Linux só dá o total desde que a máquina ligou.
#[derive(Default)]
pub struct Machine {
    last: Option<(u64, u64)>,
}

impl Machine {
    pub fn read(&mut self) -> Reading {
        let now = cpu();
        let cpu = self.last.zip(now).and_then(|(before, now)| {
            let total = now.1.checked_sub(before.1).filter(|total| *total > 0)?;
            Some(now.0.saturating_sub(before.0) as f32 * 100.0 / total as f32)
        });
        self.last = now;
        Reading {
            cpu,
            memory: kilobytes("/proc/meminfo", "MemTotal:")
                .zip(kilobytes("/proc/meminfo", "MemAvailable:"))
                .map(|(total, free)| (total - free, total)),
            process: kilobytes("/proc/self/status", "VmRSS:"),
            disk: disk(),
        }
    }
}

/// Tempo ocupado e tempo total.
fn cpu() -> Option<(u64, u64)> {
    let text = fs::read_to_string("/proc/stat").ok()?;
    let times: Vec<u64> = text
        .lines()
        .next()?
        .split_whitespace()
        .skip(1)
        // Os dois últimos, de máquinas virtuais, já estão somados nos primeiros.
        .take(8)
        .map_while(|time| time.parse().ok())
        .collect();
    let total: u64 = times.iter().sum();
    // Parado, e parado esperando o disco.
    let idle = times.get(3)? + times.get(4)?;
    Some((total - idle, total))
}

fn kilobytes(file: &str, name: &str) -> Option<i64> {
    let text = fs::read_to_string(file).ok()?;
    let line = text.lines().find_map(|line| line.strip_prefix(name))?;
    let value: i64 = line.split_whitespace().next()?.parse().ok()?;
    Some(value * 1024)
}

/// O disco onde o contêiner está, que é o mesmo dos volumes em uma instalação comum do Docker.
#[cfg(unix)]
fn disk() -> Option<(i64, i64)> {
    let disk = rustix::fs::statvfs("/").ok()?;
    // Como o `df`: a reserva do sistema não conta como livre nem como usada.
    let used = (disk.f_blocks - disk.f_bfree) * disk.f_frsize;
    let free = disk.f_bavail * disk.f_frsize;
    Some((used as i64, (used + free) as i64))
}

#[cfg(not(unix))]
fn disk() -> Option<(i64, i64)> {
    None
}
