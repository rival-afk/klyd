use anyhow::{Context, Result};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::fs;
use std::path::{Path, PathBuf};

pub const STATS_URL: &str = "https://nolejje.rival-afk.com:8443/klyd/stats";
pub const STATS_INTERVAL_SECS: i64 = 7 * 24 * 60 * 60;

#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(default)]
pub struct Config {
    pub music_dir: Option<PathBuf>,
    pub theme_dark: bool,
    pub volume: f32,
    /// Playback tempo factor: 1.0 = original length, 0.5 = half speed.
    pub speed: f32,
    /// Independent pitch shift in semitones, -12..=12.
    pub pitch_semitones: f32,
    pub repeat: RepeatMode,
    pub shuffle: bool,
    pub eq: EqSettings,
    pub loudness: LoudnessSettings,
    pub logging: bool,
    pub scan_on_start: bool,
    pub last_track: Option<String>,
    pub last_position_ms: u64,
    pub lyrics_open: bool,
    pub sort: SortMode,
    pub device_id: String,
    pub last_stats_upload: i64,
    pub stats_url: String,
    pub stats_enabled: bool,
    /// Whether the user has explicitly answered the anonymous-statistics question.
    pub stats_consent_asked: bool,
}

impl Default for Config {
    fn default() -> Self {
        Self {
            music_dir: None,
            theme_dark: true,
            volume: 0.8,
            speed: 1.0,
            pitch_semitones: 0.0,
            repeat: RepeatMode::Off,
            shuffle: false,
            eq: EqSettings::default(),
            loudness: LoudnessSettings::default(),
            logging: true,
            scan_on_start: true,
            last_track: None,
            last_position_ms: 0,
            lyrics_open: false,
            sort: SortMode::Artist,
            device_id: new_device_id(),
            last_stats_upload: 0,
            stats_url: STATS_URL.to_string(),
            stats_enabled: false,
            stats_consent_asked: false,
        }
    }
}

pub fn new_device_id() -> String {
    format!(
        "{:016x}{:016x}",
        rand::random::<u64>(),
        rand::random::<u64>()
    )
}

impl Config {
    pub fn stats_url(&self) -> &str {
        if self.stats_url.trim().is_empty() {
            STATS_URL
        } else {
            &self.stats_url
        }
    }

    pub fn stats_due(&self, now: i64) -> bool {
        self.stats_enabled
            && self.stats_consent_asked
            && (self.last_stats_upload <= 0
                || now.saturating_sub(self.last_stats_upload) >= STATS_INTERVAL_SECS)
    }
}

impl Config {
    pub fn dir() -> PathBuf {
        dirs::config_dir()
            .unwrap_or_else(|| PathBuf::from("."))
            .join("Klyd")
    }

    pub fn path() -> PathBuf {
        Self::dir().join("config.json")
    }

    pub fn load() -> (Self, Option<String>) {
        let path = Self::path();
        match fs::read_to_string(&path) {
            Ok(text) => match serde_json::from_str::<Self>(&text) {
                Ok(cfg) => (cfg, None),
                Err(err) => (
                    Self::default(),
                    Some(format!("Не удалось прочитать {}: {err}", path.display())),
                ),
            },
            Err(err) if err.kind() == std::io::ErrorKind::NotFound => (Self::default(), None),
            Err(err) => (
                Self::default(),
                Some(format!("Не удалось открыть {}: {err}", path.display())),
            ),
        }
    }

    pub fn save(&self) -> Result<()> {
        let dir = Self::dir();
        fs::create_dir_all(&dir)
            .with_context(|| format!("не удалось создать {}", dir.display()))?;
        let path = dir.join("config.json");
        let tmp = dir.join("config.json.tmp");
        let text = serde_json::to_string_pretty(self)?;
        fs::write(&tmp, text).with_context(|| format!("не удалось записать {}", tmp.display()))?;
        fs::rename(&tmp, &path).with_context(|| format!("не удалось заменить {}", path.display()))?;
        Ok(())
    }

    pub fn music_dir(&self) -> PathBuf {
        self.music_dir
            .clone()
            .filter(|p| !p.as_os_str().is_empty())
            .or_else(default_music_dir)
            .unwrap_or_else(|| PathBuf::from("."))
    }
}

pub fn default_music_dir() -> Option<PathBuf> {
    dirs::audio_dir().or_else(|| {
        dirs::home_dir().map(|home| home.join("Music"))
    })
}

pub fn data_dir() -> PathBuf {
    dirs::data_local_dir()
        .unwrap_or_else(|| PathBuf::from("."))
        .join("Klyd")
}

pub fn db_path() -> PathBuf {
    data_dir().join("klyd.db")
}

pub fn covers_dir() -> PathBuf {
    data_dir().join("covers")
}

#[derive(Clone, Copy, Debug, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum RepeatMode {
    #[default]
    Off,
    All,
    One,
}

impl RepeatMode {
    pub fn next(self) -> Self {
        match self {
            Self::Off => Self::All,
            Self::All => Self::One,
            Self::One => Self::Off,
        }
    }

    pub fn label(self) -> &'static str {
        match self {
            Self::Off => "Повтор выключен",
            Self::All => "Повтор плейлиста",
            Self::One => "Повтор трека",
        }
    }
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
#[serde(default)]
pub struct EqSettings {
    pub enabled: bool,
    pub preamp_db: f32,
    pub bass_db: f32,
    pub treble_db: f32,
    pub bands_db: [f32; 8],
}

impl Default for EqSettings {
    fn default() -> Self {
        Self {
            enabled: false,
            preamp_db: 0.0,
            bass_db: 0.0,
            treble_db: 0.0,
            bands_db: [0.0; 8],
        }
    }
}

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
#[serde(default)]
pub struct LoudnessSettings {
    pub enabled: bool,
    pub target_lufs: f32,
}

impl Default for LoudnessSettings {
    fn default() -> Self {
        Self {
            enabled: true,
            target_lufs: -10.0,
        }
    }
}

#[derive(Clone, Copy, Debug, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum SortMode {
    Artist,
    Title,
    Album,
    Added,
    Duration,
}

impl SortMode {
    pub fn label(self) -> &'static str {
        match self {
            Self::Artist => "Исполнитель",
            Self::Title => "Название",
            Self::Album => "Альбом",
            Self::Added => "Добавлено",
            Self::Duration => "Длительность",
        }
    }

    pub fn all() -> [Self; 5] {
        [
            Self::Artist,
            Self::Title,
            Self::Album,
            Self::Added,
            Self::Duration,
        ]
    }
}

pub fn ensure_dirs() -> Result<()> {
    for dir in [data_dir(), covers_dir(), Config::dir()] {
        fs::create_dir_all(&dir)
            .with_context(|| format!("не удалось создать {}", dir.display()))?;
    }
    Ok(())
}

/// Reads the hand-off file written by the Windows installer. The installer is
/// the only component that knows the selected music directory and the answer
/// to the anonymous-statistics question, and it must not overwrite a config
/// the user later edits. The file is consumed once.
pub fn apply_installer_settings(cfg: &mut Config) -> (bool, Option<String>) {
    let Some(path) = find_installer_ini() else {
        return (false, None);
    };
    let text = match fs::read_to_string(&path) {
        Ok(text) => text,
        Err(err) => {
            return (
                false,
                Some(format!("Не удалось прочитать {}: {err}", path.display())),
            )
        }
    };
    let values = parse_installer_ini(&text);
    let mut applied = false;

    if let Some(dir) = values.get("music_dir") {
        let dir = dir.trim().trim_matches('"');
        if !dir.is_empty() {
            cfg.music_dir = Some(PathBuf::from(dir));
            let _ = fs::create_dir_all(cfg.music_dir());
            applied = true;
        }
    }
    if let Some(value) = values.get("stats_consent") {
        cfg.stats_enabled = truthy(value);
        cfg.stats_consent_asked = true;
        applied = true;
    }
    if let Some(value) = values.get("stats_consent_asked") {
        cfg.stats_consent_asked = truthy(value);
        applied = true;
    }

    // Rename instead of delete: if the app cannot delete a file in Program
    // Files, it still must not apply the same installer answer again on every
    // launch. The marker name is deliberately not read back.
    let marker = path.with_extension("ini.applied");
    let _ = fs::rename(&path, marker);
    (applied, None)
}

fn find_installer_ini() -> Option<PathBuf> {
    if let Ok(exe) = std::env::current_exe() {
        if let Some(dir) = exe.parent() {
            let path = dir.join("installer.ini");
            if path.is_file() {
                return Some(path);
            }
        }
    }
    let path = std::env::current_dir().ok()?.join("installer.ini");
    path.is_file().then_some(path)
}

fn parse_installer_ini(text: &str) -> HashMap<String, String> {
    let mut values = HashMap::new();
    let mut in_install = false;
    for line in text.lines() {
        let line = line.trim();
        if line.is_empty() || line.starts_with(';') || line.starts_with('#') {
            continue;
        }
        if line.starts_with('[') && line.ends_with(']') {
            in_install = line[1..line.len() - 1].trim().eq_ignore_ascii_case("install");
            continue;
        }
        if !in_install {
            continue;
        }
        if let Some((key, value)) = line.split_once('=') {
            values.insert(
                key.trim().to_ascii_lowercase(),
                value.trim().trim_matches('"').to_string(),
            );
        }
    }
    values
}

fn truthy(value: &str) -> bool {
    matches!(
        value.trim().to_ascii_lowercase().as_str(),
        "1" | "true" | "yes" | "on"
    )
}

pub fn same_path(a: &Path, b: &Path) -> bool {
    if a == b {
        return true;
    }
    match (fs::canonicalize(a), fs::canonicalize(b)) {
        (Ok(a), Ok(b)) => a == b,
        _ => false,
    }
}
