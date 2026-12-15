use crate::config::Config;
use crate::db::Db;
use crate::model::Track;
use anyhow::Result;
use chrono::{SecondsFormat, Utc};
use serde_json::{json, Value};
use std::collections::{BTreeSet, HashMap};
use std::time::Duration;

/// Builds the full weekly snapshot. The payload intentionally contains every
/// stored row, not just a top-N excerpt.
pub fn build_payload(
    cfg: &Config,
    db: &Db,
    tracks: &[Track],
    reactions: &HashMap<String, i8>,
) -> Result<Value> {
    let years = db.stats_years().unwrap_or_default();
    let mut year_rows = Vec::new();
    let mut all_seconds = 0u64;
    let mut all_plays = 0u64;

    for year in &years {
        let totals = db.totals(*year).unwrap_or_default();
        all_seconds = all_seconds.saturating_add(totals.seconds);
        all_plays = all_plays.saturating_add(totals.plays);
        let tracks = db.stats_rows(*year).unwrap_or_default();
        let artists = db.artist_rows(*year).unwrap_or_default();
        let playlists = db.top_playlists(*year).unwrap_or_default();
        year_rows.push(json!({
            "year": year,
            "totals": {
                "seconds": totals.seconds,
                "plays": totals.plays,
            },
            "tracks": tracks.iter().map(|row| json!({
                "title": row.title,
                "artist": row.artist,
                "playlist": row.playlist,
                "seconds": row.seconds,
                "plays": row.plays,
            })).collect::<Vec<_>>(),
            "artists": artists.iter().map(|row| json!({
                "artist": row.artist,
                "seconds": row.seconds,
                "plays": row.plays,
            })).collect::<Vec<_>>(),
            "playlists": playlists.iter().map(|row| json!({
                "playlist": row.playlist,
                "seconds": row.seconds,
                "plays": row.plays,
            })).collect::<Vec<_>>(),
        }));
    }

    let playlists: BTreeSet<&str> = tracks.iter().map(|t| t.playlist.as_str()).collect();
    let library_seconds = tracks
        .iter()
        .map(|t| t.duration_ms / 1000)
        .sum::<u64>();
    let (likes, dislikes) = db.reaction_totals().unwrap_or((0, 0));
    let reaction_rows = db.reaction_stats().unwrap_or_default();

    let reaction_values: HashMap<&str, i8> = reactions
        .iter()
        .map(|(path, value)| (path.as_str(), *value))
        .collect();
    let liked_tracks = tracks
        .iter()
        .filter(|t| reaction_values.get(t.key.as_str()).copied().unwrap_or(0) > 0)
        .count();
    let disliked_tracks = tracks
        .iter()
        .filter(|t| reaction_values.get(t.key.as_str()).copied().unwrap_or(0) < 0)
        .count();

    let generated = Utc::now().to_rfc3339_opts(SecondsFormat::Millis, true);
    let payload = json!({
        "type": "stats",
        "level": "info",
        "project": "klyd",
        "timestamp": generated.clone(),
        "app_version": env!("CARGO_PKG_VERSION"),
        "version_code": "1",
        "package": "org.rivalafk.klyd.desktop",
        "debug": cfg!(debug_assertions),
        "device": "Windows PC",
        "os": os_info::get().to_string(),
        "platform": std::env::consts::OS,
        "device_id": cfg.device_id.clone(),
        "stats": {
            "generated_at": generated,
            "period_days": 7,
            "library": {
                "tracks": tracks.len(),
                "playlists": playlists.len(),
                "total_seconds": library_seconds,
                "liked_tracks": liked_tracks,
                "disliked_tracks": disliked_tracks,
            },
            "all_time": {
                "seconds": all_seconds,
                "plays": all_plays,
                "likes": likes,
                "dislikes": dislikes,
            },
            "years": year_rows,
            "reactions_by_playlist": reaction_rows.iter().map(|row| json!({
                "playlist": row.playlist,
                "likes": row.likes,
                "dislikes": row.dislikes,
            })).collect::<Vec<_>>(),
        },
    });
    Ok(payload)
}

pub fn upload(url: &str, payload: &Value) -> Result<(), String> {
    let agent = ureq::Agent::config_builder()
        .timeout_global(Some(Duration::from_secs(30)))
        .user_agent(format!("Klyd/{} (Windows)", env!("CARGO_PKG_VERSION")))
        .build()
        .new_agent();
    let response = agent
        .post(url)
        .header("Content-Type", "application/json; charset=utf-8")
        .send_json(payload)
        .map_err(|err| match err {
            ureq::Error::StatusCode(code) => format!("HTTP {code}"),
            other => other.to_string(),
        })?;
    if response.status().is_success() {
        Ok(())
    } else {
        Err(format!("HTTP {}", response.status()))
    }
}
