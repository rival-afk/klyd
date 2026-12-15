use crate::model::Track;
use anyhow::{anyhow, Result};
use serde::{Deserialize, Serialize};
use std::time::Duration;

#[derive(Clone, Debug, Default, Serialize, Deserialize, PartialEq, Eq)]
pub struct Lyrics {
    pub synced: Option<String>,
    pub plain: Option<String>,
}

impl Lyrics {
    pub fn is_empty(&self) -> bool {
        self.synced.as_deref().unwrap_or("").trim().is_empty()
            && self.plain.as_deref().unwrap_or("").trim().is_empty()
    }

    pub fn lines(&self) -> Vec<LyricLine> {
        if let Some(synced) = self.synced.as_deref() {
            let parsed = parse_lrc(synced);
            if !parsed.is_empty() {
                return parsed;
            }
        }
        self.plain
            .as_deref()
            .unwrap_or("")
            .lines()
            .map(|line| LyricLine {
                time_ms: None,
                text: line.trim_end().to_string(),
            })
            .collect()
    }

    pub fn has_timestamps(&self) -> bool {
        self.lines().iter().any(|l| l.time_ms.is_some())
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct LyricLine {
    pub time_ms: Option<u64>,
    pub text: String,
}

pub fn parse_lrc(text: &str) -> Vec<LyricLine> {
    let mut out = Vec::new();
    for raw in text.lines() {
        let mut rest = raw.trim_start();
        let mut times = Vec::new();
        while let Some(stripped) = rest.strip_prefix('[') {
            let Some(end) = stripped.find(']') else {
                break;
            };
            let tag = &stripped[..end];
            if let Some(ms) = parse_timestamp(tag) {
                times.push(ms);
                rest = &stripped[end + 1..];
            } else {
                break;
            }
        }
        if times.is_empty() {
            continue;
        }
        let line = rest.trim();
        for time in times {
            out.push(LyricLine {
                time_ms: Some(time),
                text: line.to_string(),
            });
        }
    }
    out.sort_by_key(|l| l.time_ms.unwrap_or(0));
    out
}

fn parse_timestamp(tag: &str) -> Option<u64> {
    let parts: Vec<&str> = tag.split(':').collect();
    let (hours, minutes, seconds) = match parts.as_slice() {
        [m, s] => (0u64, m.parse::<u64>().ok()?, s),
        [h, m, s] => (h.parse::<u64>().ok()?, m.parse::<u64>().ok()?, s),
        _ => return None,
    };
    let seconds = seconds.replace(',', ".");
    let sec: f64 = seconds.parse().ok()?;
    if !sec.is_finite() || sec < 0.0 {
        return None;
    }
    Some(hours * 3_600_000 + minutes * 60_000 + (sec * 1000.0) as u64)
}

pub fn current_line(lines: &[LyricLine], position_ms: u64) -> Option<usize> {
    let mut current = None;
    for (i, line) in lines.iter().enumerate() {
        match line.time_ms {
            Some(t) if t <= position_ms + 120 => current = Some(i),
            Some(_) => break,
            None => return None,
        }
    }
    current
}

pub fn fetch(track: &Track) -> Result<Option<Lyrics>> {
    let agent = ureq::Agent::config_builder()
        .timeout_global(Some(Duration::from_secs(12)))
        .user_agent("Klyd/0.1.0 (+https://github.com/rival-afk/klyd)")
        .build()
        .new_agent();

    let duration = track.duration_ms / 1000;
    let mut get = agent
        .get("https://lrclib.net/api/get")
        .query("track_name", &track.title)
        .query("artist_name", track.display_artist());
    if !track.album.trim().is_empty() {
        get = get.query("album_name", &track.album);
    }
    if duration > 0 {
        get = get.query("duration", &duration.to_string());
    }

    match get.call() {
        Ok(response) => {
            let body = response
                .into_body()
                .read_to_string()
                .map_err(|e| anyhow!("LRCLIB: {e}"))?;
            Ok(parse_response(&body))
        }
        Err(ureq::Error::StatusCode(404)) => search(track, &agent),
        Err(ureq::Error::StatusCode(code)) => {
            Err(anyhow!("LRCLIB вернул HTTP {code}"))
        }
        Err(err) => Err(anyhow!("LRCLIB: {err}")),
    }
}

fn search(track: &Track, agent: &ureq::Agent) -> Result<Option<Lyrics>> {
    let response = agent
        .get("https://lrclib.net/api/search")
        .query("track_name", &track.title)
        .query("artist_name", track.display_artist())
        .call();
    let response = match response {
        Ok(r) => r,
        Err(ureq::Error::StatusCode(404)) => return Ok(None),
        Err(err) => return Err(anyhow!("LRCLIB search: {err}")),
    };
    let body = response
        .into_body()
        .read_to_string()
        .map_err(|e| anyhow!("LRCLIB search: {e}"))?;
    let value: serde_json::Value = serde_json::from_str(&body)?;
    let Some(items) = value.as_array() else {
        return Ok(None);
    };
    let target = track.duration_ms as i64 / 1000;
    let mut best: Option<(i64, Lyrics)> = None;
    for item in items {
        let lyrics = match lyrics_from_value(item) {
            Some(l) => l,
            None => continue,
        };
        let dur = item
            .get("duration")
            .and_then(|v| v.as_f64())
            .map(|v| v.round() as i64)
            .unwrap_or(target);
        let diff = (dur - target).abs();
        if best.as_ref().map(|(d, _)| diff < *d).unwrap_or(true) {
            best = Some((diff, lyrics));
        }
    }
    Ok(best.map(|(_, l)| l))
}

fn parse_response(body: &str) -> Option<Lyrics> {
    let value: serde_json::Value = serde_json::from_str(body).ok()?;
    lyrics_from_value(&value)
}

fn lyrics_from_value(value: &serde_json::Value) -> Option<Lyrics> {
    if value
        .get("instrumental")
        .and_then(|v| v.as_bool())
        .unwrap_or(false)
    {
        return None;
    }
    let synced = clean(value.get("syncedLyrics").and_then(|v| v.as_str()));
    let plain = clean(value.get("plainLyrics").and_then(|v| v.as_str()));
    if synced.is_none() && plain.is_none() {
        None
    } else {
        Some(Lyrics { synced, plain })
    }
}

fn clean(value: Option<&str>) -> Option<String> {
    let value = value?.trim();
    if value.is_empty() {
        None
    } else {
        Some(value.to_string())
    }
}
