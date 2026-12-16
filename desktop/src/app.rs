use eframe::egui;
use crate::audio::{AudioCmd, AudioEvent, AudioHandle};
use crate::config::{self, Config, RepeatMode, SortMode};
use crate::db::{ArtistRow, Db, PlaylistStatRow, ReactionStatRow, StatsRow, Totals};
use crate::library::{self, ScanEvent, ScanHandle};
use crate::lyrics::{self, LyricLine, Lyrics};
use crate::model::{fmt_long, fmt_time, Queue, Scope, ScopeState, Track};
use crate::stats;
use crate::stretch::Rate;
use crate::ui::{
    icons::{self, Icon},
    theme::{self, Palette},
    widgets,
};
use chrono::Datelike;
use crossbeam_channel::{unbounded, Receiver, Sender};
use egui::{
    pos2, vec2, Align, Align2, Color32, CornerRadius, Key, Layout, Rect, RichText,
    Sense, Stroke, TextureHandle, Ui, UiBuilder,
};
use std::cell::RefCell;
use std::collections::{BTreeMap, HashMap};
use std::path::PathBuf;
use std::time::{Duration, Instant};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum View {
    Library,
    NowPlaying,
    Queue,
    Stats,
    Settings,
}

impl View {
    fn label(self) -> &'static str {
        match self {
            Self::Library => "Библиотека",
            Self::NowPlaying => "Сейчас играет",
            Self::Queue => "Очередь",
            Self::Stats => "Статистика",
            Self::Settings => "Настройки",
        }
    }

    fn icon(self) -> Icon {
        match self {
            Self::Library => Icon::Home,
            Self::NowPlaying => Icon::Note,
            Self::Queue => Icon::Queue,
            Self::Stats => Icon::Stats,
            Self::Settings => Icon::Settings,
        }
    }
}

#[derive(Clone, Debug)]
enum AppEvent {
    Lyrics {
        key: String,
        result: Result<Option<Lyrics>, String>,
    },
    Stats {
        at: i64,
        result: Result<(), String>,
    },
}

#[derive(Clone, Debug)]
enum Action {
    View(View),
    Scope(ScopeState),
    Select(String),
    Play(String),
    PlayIndex(usize),
    Toggle,
    Next,
    Prev,
    Seek(u64),
    SeekRelative(i64),
    React(String, i8),
    QueueMove(usize, isize),
    QueueRemove(usize),
    QueueClear,
    Refresh,
    Scan,
    ToggleLyrics,
    StatsNow,
}

#[derive(Clone, Debug)]
struct Toast {
    text: String,
    error: bool,
    until: Instant,
}

#[derive(Clone, Debug)]
struct ListenState {
    key: String,
    start_pos_ms: u64,
}

#[derive(Clone, Debug, Default)]
struct LyricsState {
    key: Option<String>,
    lyrics: Option<Lyrics>,
    lines: Vec<LyricLine>,
    loading: bool,
    error: Option<String>,
    current: Option<usize>,
    scroll_to: Option<usize>,
}

impl LyricsState {
    fn available(&self) -> bool {
        !self.lines.is_empty()
    }
}

#[derive(Clone, Debug)]
struct StatsData {
    year: i64,
    years: Vec<i64>,
    totals: Totals,
    tracks: Vec<StatsRow>,
    artists: Vec<ArtistRow>,
    playlists: Vec<PlaylistStatRow>,
    reactions: Vec<ReactionStatRow>,
    likes: u64,
    dislikes: u64,
}

pub struct KlydApp {
    cfg: Config,
    db: Db,
    tracks: Vec<Track>,
    index: HashMap<String, usize>,
    reactions: HashMap<String, i8>,
    covers: RefCell<HashMap<String, Option<TextureHandle>>>,
    accents: RefCell<HashMap<String, Color32>>,
    audio: AudioHandle,
    queue: Queue,
    scope: ScopeState,
    view: View,
    search: String,
    selected: Option<String>,
    current: Option<String>,
    position_ms: u64,
    duration_ms: u64,
    playing: bool,
    scan: Option<ScanHandle>,
    scan_progress: Option<(usize, usize, String)>,
    scan_errors: usize,
    lyrics: LyricsState,
    listen: Option<ListenState>,
    stats_uploading: bool,
    stats_last_error: Option<String>,
    stats_retry_at: Option<Instant>,
    stats_data: Option<StatsData>,
    stats_dirty: bool,
    last_stats_check: Instant,
    last_save: Instant,
    cfg_dirty: bool,
    toasts: Vec<Toast>,
    tx: Sender<AppEvent>,
    rx: Receiver<AppEvent>,
    ctx: egui::Context,
    startup_warning: Option<String>,
    music_dir_edit: String,
    consent_open: bool,
}

impl KlydApp {
    pub fn new(
        cc: &eframe::CreationContext<'_>,
        cfg: Config,
        startup_warning: Option<String>,
    ) -> Self {
        theme::install(&cc.egui_ctx);
        theme::apply(&cc.egui_ctx, cfg.theme_dark);
        let _ = config::ensure_dirs();
        let db = Db::open(&config::db_path()).expect("cannot open Klyd database");
        let tracks = db.load_tracks().unwrap_or_default();
        let reactions = db.reactions().unwrap_or_default();
        let mut index = HashMap::new();
        for (i, track) in tracks.iter().enumerate() {
            index.insert(track.key.clone(), i);
        }
        let (tx, rx) = unbounded();
        let audio = AudioHandle::spawn(cfg.volume, cfg.eq.clone(), cfg.loudness.clone());
        audio.send(AudioCmd::SetRate(Rate {
            speed: cfg.speed,
            pitch_semitones: cfg.pitch_semitones,
        }));
        let music_dir_edit = cfg.music_dir().display().to_string();
        let consent_open = !cfg.stats_consent_asked;
        let mut app = Self {
            cfg,
            db,
            tracks,
            index,
            reactions,
            covers: RefCell::new(HashMap::new()),
            accents: RefCell::new(HashMap::new()),
            audio,
            queue: Queue::default(),
            scope: ScopeState::all(),
            view: View::Library,
            search: String::new(),
            selected: None,
            current: None,
            position_ms: 0,
            duration_ms: 0,
            playing: false,
            scan: None,
            scan_progress: None,
            scan_errors: 0,
            lyrics: LyricsState::default(),
            listen: None,
            stats_uploading: false,
            stats_last_error: None,
            stats_retry_at: None,
            stats_data: None,
            stats_dirty: true,
            last_stats_check: Instant::now() - Duration::from_secs(120),
            last_save: Instant::now(),
            cfg_dirty: false,
            toasts: Vec::new(),
            tx,
            rx,
            ctx: cc.egui_ctx.clone(),
            startup_warning,
            music_dir_edit,
            consent_open,
        };
        app.queue.repeat = app.cfg.repeat;
        app.queue.shuffle = app.cfg.shuffle;
        if app.cfg.scan_on_start || app.tracks.is_empty() {
            app.start_scan();
        }
        if let Some(key) = app.cfg.last_track.clone() {
            if app.index.contains_key(&key) {
                app.current = Some(key.clone());
                if let Some(track) = app.track_by_key(&key).cloned() {
                    app.duration_ms = track.duration_ms;
                    app.position_ms = app.cfg.last_position_ms.min(track.duration_ms);
                    app.audio.send(AudioCmd::Play {
                        path: track.path.clone(),
                        start_ms: app.position_ms,
                        duration_ms: track.duration_ms,
                    });
                    app.audio.send(AudioCmd::Pause);
                    app.load_lyrics_for(&track);
                }
            }
        }
        if let Some(warning) = app.startup_warning.clone() {
            app.toast(warning, true);
        }
        app
    }

    fn palette(&self) -> Palette {
        theme::palette(self.cfg.theme_dark)
    }

    fn track_by_key(&self, key: &str) -> Option<&Track> {
        self.index.get(key).and_then(|i| self.tracks.get(*i))
    }

    fn current_track(&self) -> Option<Track> {
        self.current
            .as_deref()
            .and_then(|key| self.track_by_key(key))
            .cloned()
    }

    fn toast(&mut self, text: impl Into<String>, error: bool) {
        self.toasts.push(Toast {
            text: text.into(),
            error,
            until: Instant::now() + Duration::from_secs(if error { 6 } else { 4 }),
        });
        if self.toasts.len() > 4 {
            self.toasts.remove(0);
        }
    }

    fn visible_indices(&self) -> Vec<usize> {
        let query = self.search.trim().to_lowercase();
        let mut indices: Vec<usize> = self
            .tracks
            .iter()
            .enumerate()
            .filter(|(_, track)| {
                let reaction = self.reactions.get(&track.key).copied().unwrap_or(0);
                if !self.scope.contains(track, reaction) {
                    return false;
                }
                if query.is_empty() {
                    return true;
                }
                track.title.to_lowercase().contains(&query)
                    || track.artist.to_lowercase().contains(&query)
                    || track.album.to_lowercase().contains(&query)
                    || track.playlist.to_lowercase().contains(&query)
            })
            .map(|(i, _)| i)
            .collect();

        indices.sort_by(|a, b| {
            let a = &self.tracks[*a];
            let b = &self.tracks[*b];
            match self.cfg.sort {
                SortMode::Artist => a
                    .artist
                    .to_lowercase()
                    .cmp(&b.artist.to_lowercase())
                    .then_with(|| a.album.to_lowercase().cmp(&b.album.to_lowercase()))
                    .then_with(|| a.disc_no.cmp(&b.disc_no))
                    .then_with(|| a.track_no.cmp(&b.track_no))
                    .then_with(|| a.title.to_lowercase().cmp(&b.title.to_lowercase())),
                SortMode::Title => a.title.to_lowercase().cmp(&b.title.to_lowercase()),
                SortMode::Album => a
                    .album
                    .to_lowercase()
                    .cmp(&b.album.to_lowercase())
                    .then_with(|| a.disc_no.cmp(&b.disc_no))
                    .then_with(|| a.track_no.cmp(&b.track_no))
                    .then_with(|| a.title.to_lowercase().cmp(&b.title.to_lowercase())),
                SortMode::Added => b.added_at.cmp(&a.added_at),
                SortMode::Duration => b.duration_ms.cmp(&a.duration_ms),
            }
        });
        indices
    }

    fn playlists(&self) -> BTreeMap<String, usize> {
        let mut map = BTreeMap::new();
        for track in &self.tracks {
            *map.entry(track.playlist.clone()).or_insert(0) += 1;
        }
        map
    }

    fn cover_texture(&self, track: &Track) -> Option<TextureHandle> {
        if let Some(cached) = self.covers.borrow().get(&track.key).cloned() {
            return cached;
        }
        let loaded = track
            .cover
            .as_deref()
            .and_then(|path| load_cover(&self.ctx, path));
        if let Some((_, accent)) = &loaded {
            self.accents
                .borrow_mut()
                .insert(track.key.clone(), *accent);
        }
        let handle = loaded.map(|(texture, _)| texture);
        self.covers
            .borrow_mut()
            .insert(track.key.clone(), handle.clone());
        handle
    }

    fn accent_for(&self, track: &Track) -> Color32 {
        let _ = self.cover_texture(track);
        self.accents
            .borrow()
            .get(&track.key)
            .copied()
            .unwrap_or(self.palette().text)
    }

    fn start_scan(&mut self) {
        if self.scan.is_some() {
            return;
        }
        let root = self.cfg.music_dir();
        if !root.is_dir() {
            self.toast(
                format!("Папка не найдена: {}", root.display()),
                true,
            );
            return;
        }
        let existing = self
            .tracks
            .iter()
            .map(|t| (t.key.clone(), t.added_at))
            .collect();
        self.scan = Some(library::spawn(root, config::covers_dir(), existing));
        self.scan_progress = Some((0, 0, String::new()));
        self.scan_errors = 0;
    }

    fn poll(&mut self) {
        if let Some(scan) = &self.scan {
            for event in scan.drain() {
                match event {
                    ScanEvent::Progress {
                        done,
                        total,
                        current,
                    } => {
                        self.scan_progress = Some((done, total, current));
                    }
                    ScanEvent::Finished(result) => {
                        let count = result.tracks.len();
                        self.scan_errors = result.errors.len();
                        self.tracks = result.tracks;
                        self.index.clear();
                        for (i, track) in self.tracks.iter().enumerate() {
                            self.index.insert(track.key.clone(), i);
                        }
                        if let Err(err) = self.db.replace_tracks(&self.tracks) {
                            self.toast(format!("Не удалось сохранить библиотеку: {err}"), true);
                        }
                        let _ = self.db.prune_reactions();
                        self.reactions.retain(|key, _| self.index.contains_key(key));
                        self.covers.borrow_mut().clear();
                        self.accents.borrow_mut().clear();
                        self.scan = None;
                        self.scan_progress = None;
                        self.queue
                            .items
                            .retain(|key| self.index.contains_key(key));
                        if self.queue.index >= self.queue.items.len() {
                            self.queue.index = self.queue.items.len().saturating_sub(1);
                        }
                        if let Some(current) = self.current.clone() {
                            if !self.index.contains_key(&current) {
                                self.stop();
                            }
                        }
                        self.stats_dirty = true;
                        let suffix = if self.scan_errors > 0 {
                            format!(", пропущено файлов: {}", self.scan_errors)
                        } else {
                            String::new()
                        };
                        self.toast(
                            format!("Библиотека обновлена: {count} треков{suffix}"),
                            false,
                        );
                    }
                }
            }
        }

        for event in self.audio.drain() {
            match event {
                AudioEvent::TrackEnded => self.on_track_ended(),
                AudioEvent::Prepared { duration_ms, .. } => {
                    if duration_ms > 0 {
                        self.duration_ms = duration_ms;
                    }
                }
                AudioEvent::Error(message) => {
                    crate::logging::report("audio", &message, "");
                    self.toast(message, true);
                }
                AudioEvent::DeviceError(message) => {
                    crate::logging::report("audio-device", &message, "");
                    self.toast(
                        format!("Аудиоустройство недоступно: {message}"),
                        true,
                    );
                }
            }
        }

        while let Ok(event) = self.rx.try_recv() {
            match event {
                AppEvent::Lyrics { key, result } => {
                    if self.lyrics.key.as_deref() != Some(key.as_str()) {
                        continue;
                    }
                    self.lyrics.loading = false;
                    match result {
                        Ok(Some(lyrics)) => {
                            if let Err(err) = self.db.lyrics_put(&key, Some(&lyrics)) {
                                crate::logging::report(
                                    "lyrics-db",
                                    &err.to_string(),
                                    "",
                                );
                            }
                            self.lyrics.lines = lyrics.lines();
                            self.lyrics.lyrics = Some(lyrics);
                            self.lyrics.error = None;
                            self.lyrics.current = None;
                            self.lyrics.scroll_to = Some(0);
                        }
                        Ok(None) => {
                            let _ = self.db.lyrics_put(&key, None);
                            self.lyrics.lines.clear();
                            self.lyrics.lyrics = None;
                            self.lyrics.error = None;
                        }
                        Err(err) => {
                            self.lyrics.error = Some(err.clone());
                            crate::logging::report("lyrics", &err, "");
                        }
                    }
                }
                AppEvent::Stats { at, result } => {
                    self.stats_uploading = false;
                    match result {
                        Ok(()) => {
                            self.cfg.last_stats_upload = at;
                            self.stats_last_error = None;
                            self.stats_retry_at = None;
                            self.cfg_dirty = true;
                            let _ = self.cfg.save();
                            self.toast("Статистика отправлена", false);
                        }
                        Err(err) => {
                            self.stats_last_error = Some(err.clone());
                            self.stats_retry_at =
                                Some(Instant::now() + Duration::from_secs(6 * 3600));
                            crate::logging::report("stats", &err, "");
                        }
                    }
                }
            }
        }

        let snapshot = self.audio.snapshot();
        if snapshot.duration_ms > 0 {
            self.duration_ms = snapshot.duration_ms;
        }
        if let Some(current) = &self.current {
            if snapshot
                .path
                .as_deref()
                .map(|p| p.to_string_lossy() == current.as_str())
                .unwrap_or(false)
            {
                self.position_ms = snapshot.position_ms.min(self.duration_ms.max(1));
                self.playing = snapshot.playing;
            } else if snapshot.path.is_none() && snapshot.position_ms == 0 {
                self.playing = false;
            }
        } else {
            self.playing = snapshot.playing;
        }

        if !self.lyrics.lines.is_empty() {
            let current = lyrics::current_line(&self.lyrics.lines, self.position_ms);
            if current != self.lyrics.current {
                self.lyrics.current = current;
                self.lyrics.scroll_to = current;
            }
        }
    }

    fn maybe_save(&mut self) {
        if self.cfg_dirty && self.last_save.elapsed() >= Duration::from_secs(2) {
            if let Err(err) = self.cfg.save() {
                crate::logging::report("config", &err.to_string(), "");
            }
            self.cfg_dirty = false;
            self.last_save = Instant::now();
        }
    }

    fn stats_due(&mut self) {
        if self.stats_uploading {
            return;
        }
        if self.last_stats_check.elapsed() < Duration::from_secs(60) {
            return;
        }
        self.last_stats_check = Instant::now();
        if !self.cfg.stats_due(chrono::Utc::now().timestamp()) {
            return;
        }
        if let Some(retry) = self.stats_retry_at {
            if Instant::now() < retry {
                return;
            }
        }
        self.upload_stats();
    }

    fn upload_stats(&mut self) {
        if self.stats_uploading {
            return;
        }
        if !self.cfg.stats_enabled || !self.cfg.stats_consent_asked {
            self.toast(
                "Сначала разрешите отправку статистики в настройках",
                true,
            );
            return;
        }
        let payload = match stats::build_payload(&self.cfg, &self.db, &self.tracks, &self.reactions)
        {
            Ok(payload) => payload,
            Err(err) => {
                self.stats_last_error = Some(err.to_string());
                return;
            }
        };
        let url = self.cfg.stats_url().to_string();
        let tx = self.tx.clone();
        self.stats_uploading = true;
        let ctx = self.ctx.clone();
        std::thread::Builder::new()
            .name("klyd-stats-upload".to_string())
            .spawn(move || {
                let result = stats::upload(&url, &payload);
                let at = chrono::Utc::now().timestamp();
                let _ = tx.send(AppEvent::Stats { at, result });
                ctx.request_repaint();
            })
            .ok();
    }

    fn play_key(&mut self, key: &str, start_ms: u64) {
        let Some(track) = self.track_by_key(key).cloned() else {
            return;
        };
        self.finish_listen(false);
        self.current = Some(key.to_string());
        self.selected = Some(key.to_string());
        self.position_ms = start_ms.min(track.duration_ms);
        self.duration_ms = track.duration_ms;
        self.playing = true;
        self.audio.send(AudioCmd::Play {
            path: track.path.clone(),
            start_ms: self.position_ms,
            duration_ms: track.duration_ms,
        });
        self.listen = Some(ListenState {
            key: key.to_string(),
            start_pos_ms: self.position_ms,
        });
        self.cfg.last_track = Some(key.to_string());
        self.cfg.last_position_ms = self.position_ms;
        self.cfg_dirty = true;
        self.load_lyrics_for(&track);
    }

    fn play_in_scope(&mut self, key: &str) {
        let visible = self.visible_indices();
        let keys: Vec<String> = visible
            .iter()
            .filter_map(|i| self.tracks.get(*i).map(|t| t.key.clone()))
            .collect();
        if let Some(position) = keys.iter().position(|k| k == key) {
            self.queue.set(keys, position);
        }
        self.play_key(key, 0);
    }

    fn play_queue_index(&mut self, index: usize) {
        if let Some(key) = self.queue.items.get(index).cloned() {
            if self.queue.index != index {
                self.queue.push_history();
            }
            self.queue.index = index;
            self.play_key(&key, 0);
        }
    }

    fn toggle_play(&mut self) {
        if self.current.is_none() {
            if let Some(first) = self.visible_indices().first().copied() {
                if let Some(key) = self.tracks.get(first).map(|t| t.key.clone()) {
                    self.play_in_scope(&key);
                }
            }
            return;
        }
        if self.playing {
            self.finish_listen(false);
            self.audio.send(AudioCmd::Pause);
            self.playing = false;
        } else {
            if self.duration_ms > 0 && self.position_ms.saturating_add(300) >= self.duration_ms {
                if let Some(key) = self.current.clone() {
                    self.play_key(&key, 0);
                }
                return;
            }
            let snapshot = self.audio.snapshot();
            if snapshot.path.is_none() && !snapshot.playing {
                if let Some(key) = self.current.clone() {
                    self.play_key(&key, 0);
                }
                return;
            }
            self.audio.send(AudioCmd::Resume);
            if self.listen.is_none() {
                if let Some(key) = self.current.clone() {
                    self.listen = Some(ListenState {
                        key,
                        start_pos_ms: self.position_ms,
                    });
                }
            }
            self.playing = true;
        }
    }

    fn next(&mut self) {
        self.finish_listen(false);
        match self.queue.next_index(false) {
            Some(index) => self.play_queue_index(index),
            None => self.stop(),
        }
    }

    fn prev(&mut self) {
        self.finish_listen(false);
        match self.queue.prev_index() {
            Some(index) => self.play_queue_index(index),
            None => {
                if let Some(current) = self.current.clone() {
                    self.play_key(&current, 0);
                }
            }
        }
    }

    fn on_track_ended(&mut self) {
        self.finish_listen(true);
        if self.queue.repeat == RepeatMode::One {
            if let Some(key) = self.current.clone() {
                self.play_key(&key, 0);
            }
            return;
        }
        match self.queue.next_index(true) {
            Some(index) => self.play_queue_index(index),
            None => {
                self.playing = false;
                self.position_ms = self.duration_ms;
            }
        }
    }

    fn stop(&mut self) {
        self.finish_listen(false);
        self.audio.send(AudioCmd::Stop);
        self.playing = false;
        self.position_ms = 0;
        self.listen = None;
    }

    fn finish_listen(&mut self, ended: bool) {
        let Some(listen) = self.listen.take() else {
            return;
        };
        let snapshot = self.audio.snapshot();
        let position = if ended {
            self.duration_ms.max(snapshot.position_ms)
        } else {
            snapshot.position_ms.max(self.position_ms)
        };
        let seconds = position.saturating_sub(listen.start_pos_ms) / 1000;
        let plays = if ended || seconds >= 10 { 1 } else { 0 };
        if let Some(track) = self.track_by_key(&listen.key).cloned() {
            if seconds > 0 || plays > 0 {
                let year = chrono::Utc::now().year() as i64;
                if let Err(err) = self.db.record_stats(&track, year, seconds, plays) {
                    crate::logging::report("stats-record", &err.to_string(), "");
                }
                self.stats_dirty = true;
            }
        }
        self.cfg.last_position_ms = if ended { 0 } else { position };
        self.cfg_dirty = true;
    }

    fn load_lyrics_for(&mut self, track: &Track) {
        if self.lyrics.key.as_deref() == Some(track.key.as_str()) {
            return;
        }
        self.lyrics = LyricsState {
            key: Some(track.key.clone()),
            ..Default::default()
        };
        let now = chrono::Utc::now().timestamp();
        match self.db.lyrics_get(&track.key) {
            Ok(Some(stored)) => {
                if now - stored.fetched_at < 7 * 24 * 3600 {
                    let lyrics = Lyrics {
                        synced: stored.synced,
                        plain: stored.plain,
                    };
                    if stored.found && !lyrics.is_empty() {
                        self.lyrics.lines = lyrics.lines();
                        self.lyrics.lyrics = Some(lyrics);
                        self.lyrics.scroll_to = Some(0);
                    }
                    return;
                }
            }
            Ok(None) => {}
            Err(err) => {
                crate::logging::report("lyrics-db", &err.to_string(), "");
            }
        }

        self.lyrics.loading = true;
        let track = track.clone();
        let key = track.key.clone();
        let tx = self.tx.clone();
        let ctx = self.ctx.clone();
        std::thread::Builder::new()
            .name("klyd-lyrics".to_string())
            .spawn(move || {
                let result = lyrics::fetch(&track).map_err(|e| e.to_string());
                let _ = tx.send(AppEvent::Lyrics { key, result });
                ctx.request_repaint();
            })
            .ok();
    }

    fn set_scope(&mut self, scope: ScopeState) {
        self.scope = scope;
        self.search.clear();
        self.view = View::Library;
    }

    fn set_reaction(&mut self, key: &str, value: i8) {
        let current = self.reactions.get(key).copied().unwrap_or(0);
        let next = if current == value { 0 } else { value };
        if next == 0 {
            self.reactions.remove(key);
        } else {
            self.reactions.insert(key.to_string(), next);
        }
        if let Err(err) = self.db.set_reaction(key, next) {
            crate::logging::report("reaction", &err.to_string(), "");
        }
        self.stats_dirty = true;
    }

    fn apply(&mut self, actions: Vec<Action>) {
        for action in actions {
            match action {
                Action::View(view) => {
                    self.view = view;
                    if view == View::Stats {
                        self.stats_dirty = true;
                    }
                }
                Action::Scope(scope) => self.set_scope(scope),
                Action::Select(key) => self.selected = Some(key),
                Action::Play(key) => self.play_in_scope(&key),
                Action::PlayIndex(index) => self.play_queue_index(index),
                Action::Toggle => self.toggle_play(),
                Action::Next => self.next(),
                Action::Prev => self.prev(),
                Action::Seek(ms) => {
                    self.audio.send(AudioCmd::Seek(ms));
                    self.position_ms = ms;
                }
                Action::SeekRelative(delta) => {
                    let target = (self.position_ms as i64 + delta)
                        .clamp(0, self.duration_ms as i64)
                        as u64;
                    self.audio.send(AudioCmd::Seek(target));
                    self.position_ms = target;
                }
                Action::React(key, value) => self.set_reaction(&key, value),
                Action::QueueMove(index, delta) => {
                    let to = (index as isize + delta).clamp(0, self.queue.items.len() as isize - 1)
                        as usize;
                    self.queue.move_item(index, to);
                }
                Action::QueueRemove(index) => self.queue.remove_at(index),
                Action::QueueClear => {
                    self.queue.items.clear();
                    self.queue.index = 0;
                }
                Action::Refresh => self.start_scan(),
                Action::Scan => {
                    let path = self.music_dir_edit.trim();
                    if !path.is_empty() {
                        self.cfg.music_dir = Some(PathBuf::from(path));
                        self.cfg_dirty = true;
                    }
                    self.start_scan();
                }
                Action::ToggleLyrics => {
                    self.cfg.lyrics_open = !self.cfg.lyrics_open;
                    self.cfg_dirty = true;
                }
                Action::StatsNow => self.upload_stats(),
            }
        }
    }

    fn refresh_stats(&mut self) {
        let years = self.db.stats_years().unwrap_or_default();
        let current_year = chrono::Utc::now().year() as i64;
        let year = self
            .stats_data
            .as_ref()
            .map(|d| d.year)
            .filter(|y| years.contains(y))
            .or_else(|| years.first().copied())
            .unwrap_or(current_year);
        let totals = self.db.totals(year).unwrap_or_default();
        let tracks = self.db.stats_rows(year).unwrap_or_default();
        let artists = self.db.artist_rows(year).unwrap_or_default();
        let playlists = self.db.top_playlists(year).unwrap_or_default();
        let reactions = self.db.reaction_stats().unwrap_or_default();
        let (likes, dislikes) = self.db.reaction_totals().unwrap_or((0, 0));
        self.stats_data = Some(StatsData {
            year,
            years,
            totals,
            tracks,
            artists,
            playlists,
            reactions,
            likes,
            dislikes,
        });
        self.stats_dirty = false;
    }

    fn ensure_stats(&mut self) -> &StatsData {
        if self.stats_dirty || self.stats_data.is_none() {
            self.refresh_stats();
        }
        self.stats_data.as_ref().expect("stats refreshed")
    }

    // -----------------------------------------------------------------------
    // UI

    fn sidebar(&mut self, ui: &mut Ui, p: Palette) -> Vec<Action> {
        let mut actions = Vec::new();
        ui.horizontal(|ui| {
            ui.label(
                RichText::new("KLYD")
                    .font(theme::semibold(22.0))
                    .color(p.text),
            );
            ui.add_space(2.0);
            ui.label(
                RichText::new("desktop")
                    .font(theme::regular(11.0))
                    .color(p.faint),
            );
        });
        ui.add_space(2.0);
        ui.label(
            RichText::new("локальный плеер")
                .font(theme::regular(12.0))
                .color(p.muted),
        );
        ui.add_space(18.0);

        for view in [
            View::Library,
            View::NowPlaying,
            View::Queue,
            View::Stats,
            View::Settings,
        ] {
            if nav_row(ui, view.icon(), view.label(), self.view == view, p).clicked() {
                actions.push(Action::View(view));
            }
        }

        ui.add_space(16.0);
        widgets::section_label(ui, "Коллекции", p);
        if collection_row(
            ui,
            Icon::Heart,
            "Любимые",
            self.reactions
                .iter()
                .filter(|(key, value)| **value > 0 && self.index.contains_key(*key))
                .count(),
            self.scope.scope == Scope::Favorites,
            p,
        )
        .clicked()
        {
            actions.push(Action::Scope(ScopeState::favorites()));
        }
        if collection_row(
            ui,
            Icon::HeartOff,
            "Не любимые",
            self.reactions
                .iter()
                .filter(|(key, value)| **value < 0 && self.index.contains_key(*key))
                .count(),
            self.scope.scope == Scope::Dislikes,
            p,
        )
        .clicked()
        {
            actions.push(Action::Scope(ScopeState::dislikes()));
        }

        ui.add_space(12.0);
        widgets::section_label(ui, "Плейлисты", p);
        let playlists = self.playlists();
        let max_height = (ui.available_height() - 12.0).max(80.0);
        egui::ScrollArea::vertical()
            .max_height(max_height)
            .auto_shrink([false, true])
            .show(ui, |ui| {
                if playlists.is_empty() {
                    ui.label(
                        RichText::new("Папки появятся после сканирования")
                            .font(theme::regular(11.5))
                            .color(p.faint),
                    );
                }
                for (name, count) in &playlists {
                    let selected = self.scope.scope == Scope::Playlist
                        && self.scope.playlist.as_deref() == Some(name.as_str());
                    if playlist_row(ui, name, *count, selected, p).clicked() {
                        actions.push(Action::Scope(ScopeState::playlist(name.clone())));
                    }
                }
            });
        actions
    }

    fn player_bar(&mut self, ui: &mut Ui, p: Palette) -> Vec<Action> {
        let mut actions = Vec::new();
        let width = ui.available_width();
        let compact = width < 860.0;
        let left_width = (width * 0.30).clamp(200.0, 320.0);
        let right_width = if compact {
            76.0
        } else {
            (width * 0.25).clamp(180.0, 300.0)
        };
        let center_width = (width - left_width - right_width - 40.0).max(180.0);

        ui.horizontal(|ui| {
            ui.allocate_ui_with_layout(
                vec2(left_width, 56.0),
                Layout::left_to_right(Align::Center),
                |ui| {
                    if let Some(track) = self.current_track() {
                        let texture = self.cover_texture(&track);
                        widgets::cover(ui, texture.as_ref(), 48.0, 8.0, p);
                        ui.add_space(4.0);
                        ui.vertical(|ui| {
                            if ui
                                .add(
                                    egui::Label::new(
                                        RichText::new(&track.title)
                                            .font(theme::semibold(13.5))
                                            .color(p.text),
                                    )
                                    .truncate()
                                    .sense(Sense::click()),
                                )
                                .clicked()
                            {
                                actions.push(Action::View(View::NowPlaying));
                            }
                            ui.add(
                                egui::Label::new(
                                    RichText::new(track.display_artist())
                                        .font(theme::regular(11.5))
                                        .color(p.muted),
                                )
                                .truncate(),
                            );
                        });
                    } else {
                        let (rect, _) = ui.allocate_exact_size(vec2(48.0, 48.0), Sense::hover());
                        ui.painter()
                            .rect_filled(rect, CornerRadius::same(8), p.elevated);
                        icons::paint(
                            ui.painter(),
                            Rect::from_center_size(rect.center(), vec2(20.0, 20.0)),
                            Icon::Note,
                            p.faint,
                            false,
                        );
                        ui.label(
                            RichText::new("Ничего не играет")
                                .font(theme::regular(12.5))
                                .color(p.muted),
                        );
                    }
                },
            );

            ui.add_space(8.0);
            ui.allocate_ui_with_layout(
                vec2(center_width, 56.0),
                Layout::top_down(Align::Center),
                |ui| {
                    ui.horizontal(|ui| {
                        let controls_width = 34.0 + 42.0 + 34.0 + 20.0;
                        ui.add_space(((center_width - controls_width) * 0.5).max(0.0));
                        if widgets::icon_button(ui, Icon::Prev, 34.0, p.text, false).clicked() {
                            actions.push(Action::Prev);
                        }
                        if widgets::play_button(ui, self.playing, 42.0, p).clicked() {
                            actions.push(Action::Toggle);
                        }
                        if widgets::icon_button(ui, Icon::Next, 34.0, p.text, false).clicked() {
                            actions.push(Action::Next);
                        }
                    });
                    ui.horizontal(|ui| {
                        let time_width = if compact { 0.0 } else { 38.0 };
                        if !compact {
                            ui.add_sized(
                                vec2(time_width, 14.0),
                                egui::Label::new(
                                    RichText::new(fmt_time(self.position_ms))
                                        .font(theme::regular(10.5))
                                        .color(p.muted),
                                ),
                            );
                        }
                        let progress_width =
                            (center_width - time_width * 2.0 - 16.0).max(80.0);
                        ui.allocate_ui_with_layout(
                            vec2(progress_width, 18.0),
                            Layout::left_to_right(Align::Center),
                            |ui| {
                                if let Some(seek) = widgets::progress(
                                    ui,
                                    self.position_ms,
                                    self.duration_ms,
                                    p,
                                ) {
                                    actions.push(Action::Seek(seek));
                                }
                            },
                        );
                        if !compact {
                            ui.add_sized(
                                vec2(time_width, 14.0),
                                egui::Label::new(
                                    RichText::new(fmt_time(self.duration_ms))
                                        .font(theme::regular(10.5))
                                        .color(p.muted),
                                ),
                            );
                        }
                    });
                },
            );

            ui.add_space(8.0);
            ui.allocate_ui_with_layout(
                vec2(right_width, 48.0),
                Layout::right_to_left(Align::Center),
                |ui| {
                    if widgets::accent_icon_button(ui, Icon::Queue, 34.0, p.text, false, p)
                        .clicked()
                    {
                        actions.push(Action::View(View::Queue));
                    }
                    let lyrics_enabled = self.lyrics.available();
                    let lyrics_color = if lyrics_enabled { p.text } else { p.faint };
                    if widgets::accent_icon_button(
                        ui,
                        Icon::Lyrics,
                        34.0,
                        lyrics_color,
                        false,
                        p,
                    )
                    .clicked()
                        && lyrics_enabled
                    {
                        actions.push(Action::ToggleLyrics);
                    }
                    if !compact {
                        let mut volume = self.cfg.volume;
                        if ui
                            .add_sized(
                                vec2((right_width * 0.42).clamp(64.0, 110.0), 18.0),
                                egui::Slider::new(&mut volume, 0.0..=1.0)
                                    .show_value(false)
                                    .trailing_fill(true),
                            )
                            .changed()
                        {
                            self.cfg.volume = volume;
                            self.audio.send(AudioCmd::SetVolume(volume));
                            self.cfg_dirty = true;
                        }
                        if widgets::icon_button(ui, Icon::Volume, 30.0, p.muted, false).clicked()
                        {
                            let muted = self.cfg.volume > 0.001;
                            self.cfg.volume = if muted { 0.0 } else { 0.8 };
                            self.audio.send(AudioCmd::SetVolume(self.cfg.volume));
                            self.cfg_dirty = true;
                        }
                    }
                },
            );
        });
        actions
    }

    fn central(&mut self, ui: &mut Ui, p: Palette) -> Vec<Action> {
        match self.view {
            View::Library => self.library_view(ui, p),
            View::NowPlaying => self.now_playing_view(ui, p),
            View::Queue => self.queue_view(ui, p),
            View::Stats => self.stats_view(ui, p),
            View::Settings => self.settings_view(ui, p),
        }
    }

    fn header(&mut self, ui: &mut Ui, p: Palette, title: &str, subtitle: &str) -> Vec<Action> {
        let mut actions = Vec::new();
        ui.horizontal(|ui| {
            ui.vertical(|ui| {
                ui.label(
                    RichText::new(title)
                        .font(theme::semibold(24.0))
                        .color(p.text),
                );
                ui.label(
                    RichText::new(subtitle)
                        .font(theme::regular(12.0))
                        .color(p.muted),
                );
            });
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                if widgets::icon_button(ui, Icon::Refresh, 32.0, p.muted, false)
                    .on_hover_text("Пересканировать библиотеку")
                    .clicked()
                {
                    actions.push(Action::Refresh);
                }
            });
        });
        actions
    }

    fn library_view(&mut self, ui: &mut Ui, p: Palette) -> Vec<Action> {
        let mut actions = self.header(
            ui,
            p,
            &self.scope.title(),
            self.scope.subtitle(),
        );
        let visible = self.visible_indices();
        let full_width = ui.available_width();

        if self.tracks.is_empty() {
            ui.add_space(12.0);
            widgets::card(ui, p, |ui| {
                ui.label(
                    RichText::new("Папка с музыкой")
                        .font(theme::semibold(14.0))
                        .color(p.text),
                );
                ui.add_space(4.0);
                ui.label(
                    RichText::new("Klyd читает файлы с диска и не меняет их. Папки верхнего уровня становятся плейлистами.")
                        .font(theme::regular(12.0))
                        .color(p.muted),
                );
                ui.add_space(8.0);
                ui.horizontal(|ui| {
                    ui.add(
                        egui::TextEdit::singleline(&mut self.music_dir_edit)
                            .desired_width((ui.available_width() - 140.0).max(200.0))
                            .hint_text("D:\\Music"),
                    );
                    if widgets::chip(ui, "Сканировать", false, true, p).clicked() {
                        actions.push(Action::Scan);
                    }
                });
            });
            if let Some((done, total, current)) = &self.scan_progress {
                ui.add_space(10.0);
                ui.label(
                    RichText::new(format!(
                        "Сканирование: {done}/{total} {}",
                        current
                    ))
                    .font(theme::regular(12.0))
                    .color(p.muted),
                );
            }
            return actions;
        }

        ui.add_space(10.0);
        ui.horizontal(|ui| {
            let search_width = (full_width * 0.42).clamp(180.0, 360.0);
            ui.add(
                egui::TextEdit::singleline(&mut self.search)
                    .desired_width(search_width)
                    .hint_text("Поиск по библиотеке"),
            );
            ui.add_space(4.0);
            egui::ComboBox::from_id_salt("sort_mode")
                .selected_text(self.cfg.sort.label())
                .width(150.0)
                .show_ui(ui, |ui| {
                    for mode in SortMode::all() {
                        if ui
                            .selectable_label(self.cfg.sort == mode, mode.label())
                            .clicked()
                        {
                            self.cfg.sort = mode;
                            self.cfg_dirty = true;
                        }
                    }
                });
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                ui.label(
                    RichText::new(format!("{} треков", visible.len()))
                        .font(theme::regular(11.5))
                        .color(p.muted),
                );
            });
        });
        if let Some((done, total, current)) = &self.scan_progress {
            ui.add_space(4.0);
            ui.label(
                RichText::new(format!("Сканирование: {done}/{total} {current}"))
                    .font(theme::regular(11.0))
                    .color(p.muted),
            );
        }
        ui.add_space(6.0);
        widgets::divider(ui, p);

        let show_album = full_width > 760.0;
        let row_height = 58.0;
        let list_height = (ui.available_height() - 8.0).max(80.0);
        egui::ScrollArea::vertical()
            .max_height(list_height)
            .auto_shrink([false, false])
            .show_rows(ui, row_height, visible.len(), |ui, range| {
                for row in range {
                    let Some(index) = visible.get(row).copied() else {
                        continue;
                    };
                    let Some(track) = self.tracks.get(index) else {
                        continue;
                    };
                    let key = track.key.clone();
                    let title = track.title.clone();
                    let artist = track.display_artist().to_string();
                    let album = track.display_album().to_string();
                    let duration = track.duration_ms;
                    let reaction = self.reactions.get(&key).copied().unwrap_or(0);
                    let texture = self.cover_texture(track);
                    let is_current = self.current.as_deref() == Some(key.as_str());
                    let is_selected = self.selected.as_deref() == Some(key.as_str());

                    let row_width = ui.available_width();
                    let (rect, row_response) = ui.allocate_exact_size(
                        vec2(row_width, row_height - 2.0),
                        Sense::click(),
                    );
                    if is_selected || row_response.hovered() {
                        ui.painter().rect_filled(
                            rect,
                            CornerRadius::same(10),
                            if is_selected {
                                p.elevated
                            } else {
                                p.hover.gamma_multiply(0.55)
                            },
                        );
                    }
                    let cover_rect = Rect::from_min_size(
                        pos2(rect.left() + 8.0, rect.center().y - 20.0),
                        vec2(40.0, 40.0),
                    );
                    if let Some(texture) = &texture {
                        ui.painter().image(
                            texture.id(),
                            cover_rect,
                            Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 1.0)),
                            Color32::WHITE,
                        );
                    } else {
                        ui.painter().rect_filled(
                            cover_rect,
                            CornerRadius::same(8),
                            p.elevated,
                        );
                        icons::paint(
                            ui.painter(),
                            Rect::from_center_size(cover_rect.center(), vec2(18.0, 18.0)),
                            Icon::Note,
                            p.faint,
                            false,
                        );
                    }

                    let text_left = cover_rect.right() + 12.0;
                    let right_block = 128.0;
                    let text_width = (rect.right() - right_block - text_left).max(80.0);
                    let text_rect = Rect::from_min_max(
                        pos2(text_left, rect.top() + 8.0),
                        pos2(text_left + text_width, rect.bottom() - 8.0),
                    );
                    ui.scope_builder(
                        UiBuilder::new()
                            .max_rect(text_rect)
                            .layout(Layout::top_down(Align::Min)),
                        |ui| {
                            ui.add(
                                egui::Label::new(
                                    RichText::new(&title)
                                        .font(theme::semibold(13.5))
                                        .color(p.text),
                                )
                                .truncate(),
                            );
                            ui.label(
                                RichText::new(format!("{artist}  ·  {album}"))
                                    .font(theme::regular(11.5))
                                    .color(p.muted),
                            );
                        },
                    );

                    if show_album {
                        let album_rect = Rect::from_min_max(
                            pos2(rect.left() + row_width * 0.55, rect.top() + 8.0),
                            pos2(rect.right() - right_block - 20.0, rect.bottom() - 8.0),
                        );
                        if album_rect.width() > 80.0 {
                            ui.scope_builder(
                                UiBuilder::new()
                                    .max_rect(album_rect)
                                    .layout(Layout::top_down(Align::Min)),
                                |ui| {
                                    ui.add(
                                        egui::Label::new(
                                            RichText::new(&album)
                                                .font(theme::regular(11.5))
                                                .color(p.muted),
                                        )
                                        .truncate(),
                                    );
                                    ui.label(
                                        RichText::new(&track.playlist)
                                            .font(theme::regular(10.5))
                                            .color(p.faint),
                                    );
                                },
                            );
                        }
                    }

                    let heart_rect = Rect::from_center_size(
                        pos2(rect.right() - 108.0, rect.center().y),
                        vec2(28.0, 28.0),
                    );
                    let dislike_rect = Rect::from_center_size(
                        pos2(rect.right() - 76.0, rect.center().y),
                        vec2(28.0, 28.0),
                    );
                    let heart_color = if reaction > 0 {
                        self.accent_for(track)
                    } else {
                        p.faint
                    };
                    let heart = icon_at(
                        ui,
                        heart_rect,
                        ("heart", &key),
                        Icon::Heart,
                        heart_color,
                        reaction > 0,
                    );
                    let dislike = icon_at(
                        ui,
                        dislike_rect,
                        ("dislike", &key),
                        Icon::HeartOff,
                        if reaction < 0 { p.text } else { p.faint },
                        false,
                    );

                    ui.painter().text(
                        pos2(rect.right() - 16.0, rect.center().y),
                        Align2::RIGHT_CENTER,
                        fmt_time(duration),
                        theme::regular(11.5),
                        p.muted,
                    );

                    if heart.clicked() {
                        actions.push(Action::React(key.clone(), 1));
                    } else if dislike.clicked() {
                        actions.push(Action::React(key.clone(), -1));
                    } else if row_response.double_clicked() {
                        actions.push(Action::Play(key.clone()));
                    } else if row_response.clicked() {
                        actions.push(Action::Select(key.clone()));
                    }
                }
            });
        actions
    }

    fn now_playing_view(&mut self, ui: &mut Ui, p: Palette) -> Vec<Action> {
        let mut actions = Vec::new();
        let Some(track) = self.current_track() else {
            widgets::empty_state(
                ui,
                Icon::Note,
                "Ничего не играет",
                "Выберите трек в библиотеке",
                p,
            );
            return actions;
        };
        let width = ui.available_width();
        let height = ui.available_height();
        let wide = width > 780.0;
        let cover_side = if wide {
            (height * 0.46).clamp(190.0, 340.0).min(width * 0.40)
        } else {
            (height * 0.36).clamp(160.0, 260.0).min(width * 0.48)
        };
        let texture = self.cover_texture(&track);
        let accent = self.accent_for(&track);
        let reaction = self.reactions.get(&track.key).copied().unwrap_or(0);

        ui.add_space(4.0);
        if wide {
            ui.horizontal(|ui| {
                widgets::cover(ui, texture.as_ref(), cover_side, 16.0, p);
                ui.add_space(28.0);
                ui.vertical(|ui| {
                    ui.label(
                        RichText::new(&track.title)
                            .font(theme::semibold(28.0))
                            .color(p.text),
                    );
                    ui.add_space(2.0);
                    ui.label(
                        RichText::new(track.display_artist())
                            .font(theme::regular(15.0))
                            .color(p.muted),
                    );
                    ui.add_space(2.0);
                    ui.label(
                        RichText::new(format!(
                            "{}  ·  {}",
                            track.display_album(),
                            track.playlist
                        ))
                        .font(theme::regular(12.0))
                        .color(p.faint),
                    );
                    ui.add_space(12.0);
                    self.now_playing_controls(ui, p, &track, reaction, accent, &mut actions);
                });
            });
        } else {
            ui.vertical_centered(|ui| {
                widgets::cover(ui, texture.as_ref(), cover_side, 16.0, p);
                ui.add_space(14.0);
                ui.label(
                    RichText::new(&track.title)
                        .font(theme::semibold(23.0))
                        .color(p.text),
                );
                ui.label(
                    RichText::new(track.display_artist())
                        .font(theme::regular(13.5))
                        .color(p.muted),
                );
                ui.label(
                    RichText::new(format!(
                        "{}  ·  {}",
                        track.display_album(),
                        track.playlist
                    ))
                    .font(theme::regular(11.5))
                    .color(p.faint),
                );
                ui.add_space(12.0);
                self.now_playing_controls(ui, p, &track, reaction, accent, &mut actions);
            });
        }
        actions
    }

    fn now_playing_controls(
        &mut self,
        ui: &mut Ui,
        p: Palette,
        track: &Track,
        reaction: i8,
        accent: Color32,
        actions: &mut Vec<Action>,
    ) {
        ui.horizontal(|ui| {
            if widgets::icon_button(
                ui,
                Icon::Heart,
                36.0,
                if reaction > 0 { accent } else { p.muted },
                reaction > 0,
            )
            .clicked()
            {
                actions.push(Action::React(track.key.clone(), 1));
            }
            if widgets::icon_button(
                ui,
                Icon::HeartOff,
                36.0,
                if reaction < 0 { p.text } else { p.muted },
                false,
            )
            .clicked()
            {
                actions.push(Action::React(track.key.clone(), -1));
            }
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                let repeat_icon = match self.queue.repeat {
                    RepeatMode::One => Icon::RepeatOne,
                    _ => Icon::Repeat,
                };
                if widgets::icon_button(
                    ui,
                    repeat_icon,
                    34.0,
                    if self.queue.repeat != RepeatMode::Off {
                        p.text
                    } else {
                        p.faint
                    },
                    false,
                )
                .on_hover_text(self.queue.repeat.label())
                .clicked()
                {
                    self.queue.repeat = self.queue.repeat.next();
                    self.cfg.repeat = self.queue.repeat;
                    self.cfg_dirty = true;
                }
                if widgets::icon_button(
                    ui,
                    Icon::Shuffle,
                    34.0,
                    if self.queue.shuffle { p.text } else { p.faint },
                    false,
                )
                .clicked()
                {
                    self.queue.shuffle = !self.queue.shuffle;
                    self.cfg.shuffle = self.queue.shuffle;
                    self.cfg_dirty = true;
                }
            });
        });
        ui.add_space(6.0);
        ui.horizontal(|ui| {
            let controls_width = 40.0 + 64.0 + 40.0 + 20.0;
            ui.add_space(((ui.available_width() - controls_width) * 0.5).max(0.0));
            if widgets::icon_button(ui, Icon::Prev, 40.0, p.text, false).clicked() {
                actions.push(Action::Prev);
            }
            if widgets::play_button(ui, self.playing, 64.0, p).clicked() {
                actions.push(Action::Toggle);
            }
            if widgets::icon_button(ui, Icon::Next, 40.0, p.text, false).clicked() {
                actions.push(Action::Next);
            }
        });
        ui.add_space(6.0);
        ui.horizontal_wrapped(|ui| {
            let lyrics_enabled = self.lyrics.available();
            if widgets::chip(
                ui,
                "Текст",
                self.cfg.lyrics_open,
                lyrics_enabled,
                p,
            )
            .clicked()
                && lyrics_enabled
            {
                actions.push(Action::ToggleLyrics);
            }
            if widgets::chip(ui, "Очередь", false, true, p).clicked() {
                actions.push(Action::View(View::Queue));
            }
            if widgets::chip(ui, "Эквалайзер", false, true, p).clicked() {
                actions.push(Action::View(View::Settings));
            }
            if widgets::chip(ui, "Статистика", false, true, p).clicked() {
                actions.push(Action::View(View::Stats));
            }
        });
        ui.add_space(8.0);
        if let Some(seek) = widgets::progress(ui, self.position_ms, self.duration_ms, p) {
            actions.push(Action::Seek(seek));
        }
        ui.horizontal(|ui| {
            ui.label(
                RichText::new(fmt_time(self.position_ms))
                    .font(theme::regular(11.0))
                    .color(p.muted),
            );
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                ui.label(
                    RichText::new(fmt_time(self.duration_ms))
                        .font(theme::regular(11.0))
                        .color(p.muted),
                );
            });
        });
    }

    fn queue_view(&mut self, ui: &mut Ui, p: Palette) -> Vec<Action> {
        let mut actions = self.header(ui, p, "Очередь", "Порядок воспроизведения");
        ui.add_space(8.0);
        ui.horizontal(|ui| {
            ui.label(
                RichText::new(format!("{} треков", self.queue.items.len()))
                    .font(theme::regular(12.0))
                    .color(p.muted),
            );
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                if widgets::chip(ui, "Очистить", false, !self.queue.is_empty(), p).clicked() {
                    actions.push(Action::QueueClear);
                }
            });
        });
        ui.add_space(6.0);
        widgets::divider(ui, p);
        if self.queue.is_empty() {
            widgets::empty_state(
                ui,
                Icon::Queue,
                "Очередь пуста",
                "Запустите трек, чтобы собрать очередь",
                p,
            );
            return actions;
        }
        let height = (ui.available_height() - 8.0).max(80.0);
        egui::ScrollArea::vertical()
            .max_height(height)
            .auto_shrink([false, false])
            .show_rows(ui, 52.0, self.queue.items.len(), |ui, range| {
                for row in range {
                    let Some(key) = self.queue.items.get(row).cloned() else {
                        continue;
                    };
                    let Some(track) = self.track_by_key(&key).cloned() else {
                        continue;
                    };
                    let is_current = self.current.as_deref() == Some(key.as_str());
                    let (rect, response) =
                        ui.allocate_exact_size(vec2(ui.available_width(), 50.0), Sense::click());
                    if is_current || response.hovered() {
                        ui.painter().rect_filled(
                            rect,
                            CornerRadius::same(9),
                            if is_current { p.elevated } else { p.hover.gamma_multiply(0.55) },
                        );
                    }
                    let cover_rect = Rect::from_min_size(
                        pos2(rect.left() + 8.0, rect.center().y - 17.0),
                        vec2(34.0, 34.0),
                    );
                    if let Some(texture) = self.cover_texture(&track) {
                        ui.painter().image(
                            texture.id(),
                            cover_rect,
                            Rect::from_min_max(pos2(0.0, 0.0), pos2(1.0, 1.0)),
                            Color32::WHITE,
                        );
                    } else {
                        ui.painter().rect_filled(
                            cover_rect,
                            CornerRadius::same(7),
                            p.elevated,
                        );
                        icons::paint(
                            ui.painter(),
                            Rect::from_center_size(cover_rect.center(), vec2(16.0, 16.0)),
                            Icon::Note,
                            p.faint,
                            false,
                        );
                    }
                    let text_rect = Rect::from_min_max(
                        pos2(cover_rect.right() + 12.0, rect.top() + 7.0),
                        pos2(rect.right() - 232.0, rect.bottom() - 7.0),
                    );
                    ui.scope_builder(
                        UiBuilder::new()
                            .max_rect(text_rect)
                            .layout(Layout::top_down(Align::Min)),
                        |ui| {
                            ui.add(
                                egui::Label::new(
                                    RichText::new(&track.title)
                                        .font(theme::semibold(13.0))
                                        .color(p.text),
                                )
                                .truncate(),
                            );
                            ui.add(
                                egui::Label::new(
                                    RichText::new(track.display_artist())
                                        .font(theme::regular(11.0))
                                        .color(p.muted),
                                )
                                .truncate(),
                            );
                        },
                    );
                    let up = icon_at(
                        ui,
                        Rect::from_center_size(
                            pos2(rect.right() - 142.0, rect.center().y),
                            vec2(26.0, 26.0),
                        ),
                        ("q-up", row),
                        Icon::ChevronUp,
                        p.faint,
                        false,
                    );
                    let down = icon_at(
                        ui,
                        Rect::from_center_size(
                            pos2(rect.right() - 112.0, rect.center().y),
                            vec2(26.0, 26.0),
                        ),
                        ("q-down", row),
                        Icon::ChevronDown,
                        p.faint,
                        false,
                    );
                    let remove = icon_at(
                        ui,
                        Rect::from_center_size(
                            pos2(rect.right() - 76.0, rect.center().y),
                            vec2(26.0, 26.0),
                        ),
                        ("q-remove", row),
                        Icon::Close,
                        p.faint,
                        false,
                    );
                    ui.painter().text(
                        pos2(rect.right() - 18.0, rect.center().y),
                        Align2::RIGHT_CENTER,
                        fmt_time(track.duration_ms),
                        theme::regular(11.0),
                        p.muted,
                    );
                    if up.clicked() {
                        actions.push(Action::QueueMove(row, -1));
                    } else if down.clicked() {
                        actions.push(Action::QueueMove(row, 1));
                    } else if remove.clicked() {
                        actions.push(Action::QueueRemove(row));
                    } else if response.clicked() {
                        actions.push(Action::PlayIndex(row));
                    }
                }
            });
        actions
    }

    fn stats_view(&mut self, ui: &mut Ui, p: Palette) -> Vec<Action> {
        let actions = self.header(ui, p, "Статистика", "Прослушивания по годам");
        let data = self.ensure_stats().clone();
        ui.add_space(8.0);
        ui.horizontal_wrapped(|ui| {
            for year in &data.years {
                if widgets::chip(ui, &year.to_string(), *year == data.year, true, p).clicked() {
                    if let Some(snapshot) = &mut self.stats_data {
                        snapshot.year = *year;
                    }
                    self.stats_dirty = true;
                }
            }
            if data.years.is_empty() {
                ui.label(
                    RichText::new("Пока нет прослушиваний")
                        .font(theme::regular(12.0))
                        .color(p.muted),
                );
            }
        });
        ui.add_space(10.0);

        let card_width = ((ui.available_width() - 24.0) / 3.0).clamp(140.0, 240.0);
        ui.horizontal_wrapped(|ui| {
            stat_card(ui, card_width, "Время", &fmt_long(data.totals.seconds), p);
            stat_card(ui, card_width, "Прослушивания", &data.totals.plays.to_string(), p);
            stat_card(
                ui,
                card_width,
                "Реакции",
                &format!("{} / {}", data.likes, data.dislikes),
                p,
            );
        });
        ui.add_space(12.0);

        egui::ScrollArea::vertical()
            .auto_shrink([false, false])
            .max_height((ui.available_height() - 8.0).max(120.0))
            .show(ui, |ui| {
                ui.columns(2, |columns| {
                    columns[0].label(
                        RichText::new("Треки")
                            .font(theme::semibold(14.0))
                            .color(p.text),
                    );
                    columns[0].add_space(6.0);
                    if data.tracks.is_empty() {
                        columns[0].label(
                            RichText::new("Нет данных")
                                .font(theme::regular(12.0))
                                .color(p.faint),
                        );
                    }
                    for row in data.tracks.iter().take(25) {
                        columns[0].horizontal(|ui| {
                            ui.add(
                                egui::Label::new(
                                    RichText::new(&row.title)
                                        .font(theme::regular(12.5))
                                        .color(p.text),
                                )
                                .truncate(),
                            );
                            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                                ui.label(
                                    RichText::new(format!("{} · {}", fmt_long(row.seconds), row.plays))
                                        .font(theme::regular(11.0))
                                        .color(p.muted),
                                );
                            });
                        });
                    }

                    columns[1].label(
                        RichText::new("Исполнители")
                            .font(theme::semibold(14.0))
                            .color(p.text),
                    );
                    columns[1].add_space(6.0);
                    if data.artists.is_empty() {
                        columns[1].label(
                            RichText::new("Нет данных")
                                .font(theme::regular(12.0))
                                .color(p.faint),
                        );
                    }
                    for row in data.artists.iter().take(25) {
                        columns[1].horizontal(|ui| {
                            ui.add(
                                egui::Label::new(
                                    RichText::new(&row.artist)
                                        .font(theme::regular(12.5))
                                        .color(p.text),
                                )
                                .truncate(),
                            );
                            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                                ui.label(
                                    RichText::new(format!("{} · {}", fmt_long(row.seconds), row.plays))
                                        .font(theme::regular(11.0))
                                        .color(p.muted),
                                );
                            });
                        });
                    }
                });

                ui.add_space(16.0);
                ui.label(
                    RichText::new("Плейлисты")
                        .font(theme::semibold(14.0))
                        .color(p.text),
                );
                ui.add_space(4.0);
                for row in &data.playlists {
                    widgets::key_value(
                        ui,
                        &row.playlist,
                        &format!("{} · {}", fmt_long(row.seconds), row.plays),
                        p,
                    );
                }
                if data.reactions.is_empty() {
                    ui.add_space(8.0);
                } else {
                    ui.add_space(12.0);
                    ui.label(
                        RichText::new("Реакции по плейлистам")
                            .font(theme::semibold(14.0))
                            .color(p.text),
                    );
                    for row in &data.reactions {
                        widgets::key_value(
                            ui,
                            &row.playlist,
                            &format!("{} / {}", row.likes, row.dislikes),
                            p,
                        );
                    }
                }
            });
        actions
    }

    fn settings_view(&mut self, ui: &mut Ui, p: Palette) -> Vec<Action> {
        let mut actions = self.header(ui, p, "Настройки", "Библиотека, звук и данные");
        egui::ScrollArea::vertical()
            .auto_shrink([false, false])
            .show(ui, |ui| {
                ui.add_space(6.0);
                widgets::card(ui, p, |ui| {
                    ui.label(
                        RichText::new("Библиотека")
                            .font(theme::semibold(14.0))
                            .color(p.text),
                    );
                    ui.add_space(6.0);
                    ui.horizontal(|ui| {
                        let response = ui.add(
                            egui::TextEdit::singleline(&mut self.music_dir_edit)
                                .desired_width((ui.available_width() - 160.0).max(200.0))
                                .hint_text("D:\\Music"),
                        );
                        if response.changed() {
                            if self.music_dir_edit.trim().is_empty() {
                                self.cfg.music_dir = None;
                            } else {
                                self.cfg.music_dir = Some(PathBuf::from(self.music_dir_edit.trim()));
                            }
                            self.cfg_dirty = true;
                        }
                        if widgets::chip(ui, "Сканировать", false, true, p).clicked() {
                            actions.push(Action::Scan);
                        }
                    });
                    ui.add_space(4.0);
                    if ui
                        .checkbox(&mut self.cfg.scan_on_start, "Сканировать при запуске")
                        .changed()
                    {
                        self.cfg_dirty = true;
                    }
                    if ui
                        .checkbox(&mut self.cfg.theme_dark, "Тёмная тема")
                        .changed()
                    {
                        theme::apply(ui.ctx(), self.cfg.theme_dark);
                        self.cfg_dirty = true;
                    }
                    if ui
                        .checkbox(&mut self.cfg.logging, "Отправлять отчёты об ошибках")
                        .changed()
                    {
                        crate::logging::set_enabled(self.cfg.logging);
                        self.cfg_dirty = true;
                    }
                });
                ui.add_space(10.0);

                widgets::card(ui, p, |ui| {
                    ui.label(
                        RichText::new("Воспроизведение")
                            .font(theme::semibold(14.0))
                            .color(p.text),
                    );
                    ui.add_space(4.0);
                    let mut volume = self.cfg.volume;
                    if ui
                        .add(
                            egui::Slider::new(&mut volume, 0.0..=1.0)
                                .text("Громкость")
                                .show_value(false),
                        )
                        .changed()
                    {
                        self.cfg.volume = volume;
                        self.audio.send(AudioCmd::SetVolume(volume));
                        self.cfg_dirty = true;
                    }
                    let mut speed = self.cfg.speed;
                    let mut pitch = self.cfg.pitch_semitones;
                    let speed_changed = ui
                        .add(
                            egui::Slider::new(&mut speed, 0.10..=1.90)
                                .text("Скорость")
                                .step_by(0.05),
                        )
                        .changed();
                    let pitch_changed = ui
                        .add(
                            egui::Slider::new(&mut pitch, -12.0..=12.0)
                                .text("Тон")
                                .suffix(" полутона")
                                .step_by(0.1),
                        )
                        .changed();
                    if speed_changed || pitch_changed {
                        self.cfg.speed = speed;
                        self.cfg.pitch_semitones = pitch;
                        self.audio.send(AudioCmd::SetRate(Rate {
                            speed,
                            pitch_semitones: pitch,
                        }));
                        self.cfg_dirty = true;
                    }
                    egui::ComboBox::from_id_salt("repeat_mode")
                        .selected_text(self.cfg.repeat.label())
                        .show_ui(ui, |ui| {
                            for mode in [RepeatMode::Off, RepeatMode::All, RepeatMode::One] {
                                if ui
                                    .selectable_label(self.cfg.repeat == mode, mode.label())
                                    .clicked()
                                {
                                    self.cfg.repeat = mode;
                                    self.queue.repeat = mode;
                                    self.cfg_dirty = true;
                                }
                            }
                        });
                    ui.checkbox(&mut self.cfg.shuffle, "Перемешать");
                    if self.cfg.shuffle != self.queue.shuffle {
                        self.queue.shuffle = self.cfg.shuffle;
                    }
                });
                ui.add_space(10.0);

                self.loudness_card(ui, p);
                ui.add_space(10.0);

                self.eq_card(ui, p);
                ui.add_space(10.0);

                widgets::card(ui, p, |ui| {
                    ui.label(
                        RichText::new("Статистика")
                            .font(theme::semibold(14.0))
                            .color(p.text),
                    );
                    ui.add_space(4.0);
                    let stats_changed = ui
                        .checkbox(
                            &mut self.cfg.stats_enabled,
                            "Отправлять статистику раз в 7 дней",
                        )
                        .changed();
                    if stats_changed {
                        self.cfg.stats_consent_asked = true;
                        self.cfg_dirty = true;
                        if self.cfg.stats_enabled {
                            self.last_stats_check = Instant::now() - Duration::from_secs(120);
                        }
                    }
                    let consent = if !self.cfg.stats_consent_asked {
                        "не запрошено"
                    } else if self.cfg.stats_enabled {
                        "разрешено"
                    } else {
                        "запрещено"
                    };
                    widgets::key_value(ui, "Согласие", consent, p);
                    if widgets::chip(ui, "Изменить согласие", false, true, p).clicked() {
                        self.consent_open = true;
                    }
                    ui.add_space(4.0);
                    let mut url = self.cfg.stats_url.clone();
                    if ui
                        .add(
                            egui::TextEdit::singleline(&mut url)
                                .desired_width(f32::INFINITY)
                                .hint_text(config::STATS_URL),
                        )
                        .changed()
                    {
                        self.cfg.stats_url = url;
                        self.cfg_dirty = true;
                    }
                    ui.add_space(4.0);
                    let last = if self.cfg.last_stats_upload > 0 {
                        chrono::DateTime::from_timestamp(self.cfg.last_stats_upload, 0)
                            .map(|d| d.format("%d.%m.%Y %H:%M").to_string())
                            .unwrap_or_else(|| "—".to_string())
                    } else {
                        "ещё не отправлялась".to_string()
                    };
                    widgets::key_value(ui, "Последняя отправка", &last, p);
                    widgets::key_value(ui, "Устройство", &self.cfg.device_id, p);
                    if let Some(error) = &self.stats_last_error {
                        ui.label(
                            RichText::new(format!("Ошибка: {error}"))
                                .font(theme::regular(11.5))
                                .color(p.danger),
                        );
                    }
                    ui.add_space(4.0);
                    ui.horizontal(|ui| {
                        if widgets::chip(
                            ui,
                            if self.stats_uploading {
                                "Отправка…"
                            } else {
                                "Отправить сейчас"
                            },
                            false,
                            !self.stats_uploading,
                            p,
                        )
                        .clicked()
                        {
                            actions.push(Action::StatsNow);
                        }
                        if widgets::chip(ui, "Открыть папку данных", false, true, p).clicked() {
                            open_path(&config::data_dir());
                        }
                    });
                });
                ui.add_space(10.0);

                widgets::card(ui, p, |ui| {
                    ui.label(
                        RichText::new("О приложении")
                            .font(theme::semibold(14.0))
                            .color(p.text),
                    );
                    widgets::key_value(ui, "Версия", env!("CARGO_PKG_VERSION"), p);
                    widgets::key_value(ui, "Платформа", std::env::consts::OS, p);
                    widgets::key_value(ui, "База", &config::db_path().display().to_string(), p);
                    if widgets::chip(ui, "Скопировать ID устройства", false, true, p).clicked() {
                        ui.ctx().copy_text(self.cfg.device_id.clone());
                    }
                });
                ui.add_space(20.0);
            });
        actions
    }

    fn loudness_card(&mut self, ui: &mut Ui, p: Palette) {
        let before = self.cfg.loudness.clone();
        widgets::card(ui, p, |ui| {
            ui.horizontal(|ui| {
                ui.label(
                    RichText::new("Выравнивание громкости")
                        .font(theme::semibold(14.0))
                        .color(p.text),
                );
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    ui.checkbox(&mut self.cfg.loudness.enabled, "Включено");
                });
            });
            ui.add_space(4.0);
            ui.add_enabled_ui(self.cfg.loudness.enabled, |ui| {
                ui.add(
                    egui::Slider::new(&mut self.cfg.loudness.target_lufs, -14.0..=-8.0)
                        .text("Цель")
                        .suffix(" LUFS")
                        .step_by(0.5),
                );
                ui.label(
                    RichText::new(
                        "Не как в Spotify: цель -10 LUFS, срез не больше 6 дБ, \
                         а тихие треки поднимаются только на доступный запас по пикам.",
                    )
                    .small()
                    .color(p.muted),
                );
            });
        });
        if self.cfg.loudness != before {
            self.audio.send(AudioCmd::SetLoudness(self.cfg.loudness.clone()));
            self.cfg_dirty = true;
        }
    }

    fn eq_card(&mut self, ui: &mut Ui, p: Palette) {
        let before = self.cfg.eq.clone();
        widgets::card(ui, p, |ui| {
            ui.horizontal(|ui| {
                ui.label(
                    RichText::new("Эквалайзер")
                        .font(theme::semibold(14.0))
                        .color(p.text),
                );
                ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                    ui.checkbox(&mut self.cfg.eq.enabled, "Включён");
                });
            });
            ui.add_space(4.0);
            ui.add_enabled_ui(self.cfg.eq.enabled, |ui| {
                ui.add(
                    egui::Slider::new(&mut self.cfg.eq.preamp_db, -15.0..=15.0)
                        .text("Предусиление")
                        .suffix(" дБ"),
                );
                ui.add(
                    egui::Slider::new(&mut self.cfg.eq.bass_db, -15.0..=15.0)
                        .text("Низкие")
                        .suffix(" дБ"),
                );
                ui.add(
                    egui::Slider::new(&mut self.cfg.eq.treble_db, -15.0..=15.0)
                        .text("Высокие")
                        .suffix(" дБ"),
                );
                ui.add_space(4.0);
                let labels = ["60", "150", "400", "1k", "2k", "4k", "8k", "16k"];
                for (index, label) in labels.iter().enumerate() {
                    ui.add(
                        egui::Slider::new(&mut self.cfg.eq.bands_db[index], -15.0..=15.0)
                            .text(format!("{label} Гц"))
                            .show_value(true),
                    );
                }
            });
        });
        if self.cfg.eq != before {
            self.audio.send(AudioCmd::SetEq(self.cfg.eq.clone()));
            self.cfg_dirty = true;
        }
    }

    fn lyrics_panel(&mut self, ui: &mut Ui, p: Palette) -> Vec<Action> {
        let mut actions = Vec::new();
        ui.horizontal(|ui| {
            ui.label(
                RichText::new("Текст")
                    .font(theme::semibold(16.0))
                    .color(p.text),
            );
            ui.with_layout(Layout::right_to_left(Align::Center), |ui| {
                if widgets::icon_button(ui, Icon::Close, 28.0, p.muted, false).clicked() {
                    actions.push(Action::ToggleLyrics);
                }
            });
        });
        ui.add_space(6.0);
        widgets::divider(ui, p);
        ui.add_space(8.0);

        if self.lyrics.loading {
            ui.horizontal(|ui| {
                ui.spinner();
                ui.label(
                    RichText::new("Ищем текст…")
                        .font(theme::regular(12.5))
                        .color(p.muted),
                );
            });
            return actions;
        }

        if !self.lyrics.available() {
            ui.label(
                RichText::new("Текст не найден")
                    .font(theme::semibold(14.0))
                    .color(p.text),
            );
            ui.add_space(4.0);
            ui.label(
                RichText::new("Можно попробовать найти снова.")
                    .font(theme::regular(12.0))
                    .color(p.muted),
            );
            if let Some(error) = &self.lyrics.error {
                ui.add_space(4.0);
                ui.label(
                    RichText::new(error)
                        .font(theme::regular(11.0))
                        .color(p.danger),
                );
            }
            ui.add_space(8.0);
            if widgets::chip(ui, "Найти снова", false, true, p).clicked() {
                if let Some(track) = self.current_track() {
                    self.lyrics.key = None;
                    self.load_lyrics_for(&track);
                }
            }
            return actions;
        }

        let current = self.lyrics.current;
        let scroll_to = self.lyrics.scroll_to.take();
        egui::ScrollArea::vertical()
            .auto_shrink([false, false])
            .show(ui, |ui| {
                for (index, line) in self.lyrics.lines.iter().enumerate() {
                    let is_current = current == Some(index);
                    let color = if is_current {
                        p.text
                    } else if line.time_ms.is_some() {
                        p.muted
                    } else {
                        p.muted
                    };
                    let text = if line.text.trim().is_empty() {
                        " ".to_string()
                    } else {
                        line.text.clone()
                    };
                    let response = ui.add(
                        egui::Label::new(
                            RichText::new(text)
                                .font(if is_current {
                                    theme::semibold(15.0)
                                } else {
                                    theme::regular(13.5)
                                })
                                .color(color),
                        )
                        .wrap(),
                    );
                    if is_current {
                        ui.painter().rect_filled(
                            Rect::from_min_size(
                                pos2(response.rect.left() - 9.0, response.rect.top() + 2.0),
                                vec2(3.0, (response.rect.height() - 4.0).max(3.0)),
                            ),
                            CornerRadius::same(2),
                            p.text,
                        );
                    }
                    if scroll_to == Some(index) {
                        response.scroll_to_me(Some(Align::Center));
                    }
                }
            });
        actions
    }
    fn consent_window(&mut self, ctx: &egui::Context) {
        if !self.consent_open {
            return;
        }
        let p = self.palette();
        let mut allow = false;
        let mut deny = false;
        egui::Window::new("Помочь улучшить Klyd?")
            .id(egui::Id::new("stats_consent"))
            .anchor(Align2::CENTER_CENTER, vec2(0.0, 0.0))
            .collapsible(false)
            .resizable(false)
            .movable(false)
            .default_width(460.0)
            .frame(
                egui::Frame::new()
                    .fill(p.panel)
                    .stroke(Stroke::new(1.0, p.border))
                    .corner_radius(14)
                    .inner_margin(egui::Margin::symmetric(20, 18)),
            )
            .show(ctx, |ui| {
                ui.set_max_width(460.0);
                ui.label(
                    RichText::new("Разрешить отправлять обезличенную статистику?")
                        .font(theme::semibold(16.0))
                        .color(p.text),
                );
                ui.add_space(8.0);
                ui.label(
                    RichText::new(
                        "Раз в 7 дней Klyd может отправлять на сервер названия треков, \
                         исполнителей, названия плейлистов, время прослушивания и случайный \
                         идентификатор устройства. Это помогает улучшать рекомендации.\n\n\
                         Аккаунт, пароль, история входов и пути к файлам не отправляются. \
                         Отправку можно выключить в любой момент в настройках.",
                    )
                    .font(theme::regular(12.0))
                    .color(p.muted),
                );
                ui.add_space(14.0);
                ui.horizontal(|ui| {
                    if widgets::chip(ui, "Разрешить", false, true, p).clicked() {
                        allow = true;
                    }
                    if widgets::chip(ui, "Не отправлять", false, true, p).clicked() {
                        deny = true;
                    }
                });
            });

        if allow {
            self.cfg.stats_enabled = true;
            self.cfg.stats_consent_asked = true;
            self.consent_open = false;
            self.cfg_dirty = true;
            let _ = self.cfg.save();
            self.last_stats_check = Instant::now() - Duration::from_secs(120);
            self.toast("Спасибо! Статистика поможет улучшить Klyd.", false);
        } else if deny {
            self.cfg.stats_enabled = false;
            self.cfg.stats_consent_asked = true;
            self.consent_open = false;
            self.cfg_dirty = true;
            let _ = self.cfg.save();
            self.toast("Отправка статистики отключена.", false);
        }
    }
}

impl eframe::App for KlydApp {
    fn logic(&mut self, ctx: &egui::Context, _frame: &mut eframe::Frame) {
        self.poll();
        self.maybe_save();
        self.stats_due();
        self.toasts.retain(|toast| toast.until > Instant::now());
        let active = self.playing || self.scan.is_some() || self.lyrics.loading;
        ctx.request_repaint_after(if active {
            Duration::from_millis(120)
        } else {
            Duration::from_millis(500)
        });
    }

    fn ui(&mut self, ui: &mut egui::Ui, _frame: &mut eframe::Frame) {
        let p = self.palette();
        let ctx = ui.ctx().clone();
        let window_w = ui.max_rect().width();
        let window_h = ui.max_rect().height();

        if !ctx.egui_wants_keyboard_input() {
            if ctx.input(|i| i.key_pressed(Key::Space)) {
                self.toggle_play();
            }
            if ctx.input(|i| i.key_pressed(Key::ArrowRight)) {
                self.apply(vec![Action::SeekRelative(5_000)]);
            }
            if ctx.input(|i| i.key_pressed(Key::ArrowLeft)) {
                self.apply(vec![Action::SeekRelative(-5_000)]);
            }
        }

        egui::Panel::bottom("player_bar")
            .exact_size(if window_h < 640.0 { 78.0 } else { 92.0 })
            .resizable(false)
            .show_separator_line(false)
            .frame(
                egui::Frame::new()
                    .fill(p.panel)
                    .inner_margin(egui::Margin::symmetric(16, 10)),
            )
            .show(ui, |ui| {
                let actions = self.player_bar(ui, p);
                self.apply(actions);
            });

        let sidebar_width = (window_w * 0.18).clamp(188.0, 240.0);
        egui::Panel::left("sidebar")
            .exact_size(sidebar_width)
            .resizable(false)
            .show_separator_line(false)
            .frame(
                egui::Frame::new()
                    .fill(p.panel)
                    .inner_margin(egui::Margin::symmetric(14, 16)),
            )
            .show(ui, |ui| {
                let actions = self.sidebar(ui, p);
                self.apply(actions);
            });

        let show_lyrics_panel =
            self.cfg.lyrics_open && window_w >= 1120.0 && window_h >= 560.0;
        if show_lyrics_panel {
            egui::Panel::right("lyrics_panel")
                .exact_size((window_w * 0.27).clamp(280.0, 380.0))
                .resizable(false)
                .show_separator_line(false)
                .frame(
                    egui::Frame::new()
                        .fill(p.panel)
                        .inner_margin(egui::Margin::symmetric(16, 16)),
                )
                .show(ui, |ui| {
                    let actions = self.lyrics_panel(ui, p);
                    self.apply(actions);
                });
        }

        egui::CentralPanel::default()
            .frame(
                egui::Frame::new()
                    .fill(p.bg)
                    .inner_margin(egui::Margin::symmetric(22, 18)),
            )
            .show(ui, |ui| {
                let actions = self.central(ui, p);
                self.apply(actions);
            });

        if self.cfg.lyrics_open && !show_lyrics_panel {
            egui::Window::new("Текст")
                .id(egui::Id::new("lyrics_window"))
                .collapsible(false)
                .resizable(true)
                .default_size([360.0, 460.0])
                .anchor(Align2::CENTER_CENTER, vec2(0.0, 0.0))
                .frame(
                    egui::Frame::new()
                        .fill(p.panel)
                        .stroke(Stroke::new(1.0, p.border))
                        .corner_radius(14)
                        .inner_margin(egui::Margin::symmetric(16, 14)),
                )
                .show(&ctx, |ui| {
                    let actions = self.lyrics_panel(ui, p);
                    self.apply(actions);
                });
        }

        self.consent_window(&ctx);

        if !self.toasts.is_empty() {
            egui::Area::new(egui::Id::new("toasts"))
                .anchor(Align2::RIGHT_BOTTOM, vec2(-18.0, -104.0))
                .order(egui::Order::Foreground)
                .show(&ctx, |ui| {
                    for toast in self.toasts.iter().rev() {
                        egui::Frame::new()
                            .fill(p.elevated)
                            .stroke(Stroke::new(
                                1.0,
                                if toast.error { p.danger } else { p.border },
                            ))
                            .corner_radius(10)
                            .inner_margin(egui::Margin::symmetric(12, 8))
                            .show(ui, |ui| {
                                ui.label(
                                    RichText::new(&toast.text)
                                        .font(theme::regular(12.5))
                                        .color(if toast.error { p.danger } else { p.text }),
                                );
                            });
                        ui.add_space(6.0);
                    }
                });
        }
    }

    fn save(&mut self, _storage: &mut dyn eframe::Storage) {
        let _ = self.cfg.save();
    }

    fn on_exit(&mut self, _gl: Option<&eframe::glow::Context>) {
        self.finish_listen(false);
        let _ = self.cfg.save();
        self.audio.send(AudioCmd::Shutdown);
    }
}

fn nav_row(ui: &mut Ui, icon: Icon, label: &str, selected: bool, p: Palette) -> egui::Response {
    let (rect, response) = ui.allocate_exact_size(vec2(ui.available_width(), 36.0), Sense::click());
    let fill = if selected {
        p.elevated
    } else if response.hovered() {
        p.hover.gamma_multiply(0.6)
    } else {
        Color32::TRANSPARENT
    };
    if fill != Color32::TRANSPARENT {
        ui.painter().rect_filled(rect, CornerRadius::same(9), fill);
    }
    let color = if selected { p.text } else { p.muted };
    icons::paint(
        ui.painter(),
        Rect::from_center_size(pos2(rect.left() + 20.0, rect.center().y), vec2(17.0, 17.0)),
        icon,
        color,
        false,
    );
    ui.painter().text(
        pos2(rect.left() + 38.0, rect.center().y),
        Align2::LEFT_CENTER,
        label,
        if selected {
            theme::semibold(13.0)
        } else {
            theme::regular(13.0)
        },
        color,
    );
    response
}

fn collection_row(
    ui: &mut Ui,
    icon: Icon,
    label: &str,
    count: usize,
    selected: bool,
    p: Palette,
) -> egui::Response {
    let (rect, response) = ui.allocate_exact_size(vec2(ui.available_width(), 32.0), Sense::click());
    if selected || response.hovered() {
        ui.painter().rect_filled(
            rect,
            CornerRadius::same(8),
            if selected { p.elevated } else { p.hover.gamma_multiply(0.55) },
        );
    }
    icons::paint(
        ui.painter(),
        Rect::from_center_size(pos2(rect.left() + 18.0, rect.center().y), vec2(15.0, 15.0)),
        icon,
        if selected { p.text } else { p.muted },
        false,
    );
    ui.painter().text(
        pos2(rect.left() + 34.0, rect.center().y),
        Align2::LEFT_CENTER,
        label,
        theme::regular(12.5),
        if selected { p.text } else { p.muted },
    );
    ui.painter().text(
        pos2(rect.right() - 8.0, rect.center().y),
        Align2::RIGHT_CENTER,
        count.to_string(),
        theme::regular(11.0),
        p.faint,
    );
    response
}

fn playlist_row(
    ui: &mut Ui,
    name: &str,
    count: usize,
    selected: bool,
    p: Palette,
) -> egui::Response {
    let (rect, response) = ui.allocate_exact_size(vec2(ui.available_width(), 30.0), Sense::click());
    if selected || response.hovered() {
        ui.painter().rect_filled(
            rect,
            CornerRadius::same(8),
            if selected { p.elevated } else { p.hover.gamma_multiply(0.55) },
        );
    }
    ui.painter().text(
        pos2(rect.left() + 8.0, rect.center().y),
        Align2::LEFT_CENTER,
        name,
        theme::regular(12.0),
        if selected { p.text } else { p.muted },
    );
    ui.painter().text(
        pos2(rect.right() - 8.0, rect.center().y),
        Align2::RIGHT_CENTER,
        count.to_string(),
        theme::regular(10.5),
        p.faint,
    );
    response
}

fn icon_at(
    ui: &mut Ui,
    rect: Rect,
    id: impl std::hash::Hash + std::fmt::Debug,
    icon: Icon,
    color: Color32,
    filled: bool,
) -> egui::Response {
    let response = ui.interact(rect, ui.scope_id().with(id), Sense::click());
    if response.hovered() {
        ui.painter().circle_filled(
            rect.center(),
            rect.width() * 0.45,
            ui.visuals().widgets.hovered.bg_fill,
        );
    }
    icons::paint(
        ui.painter(),
        Rect::from_center_size(rect.center(), vec2(rect.width() * 0.62, rect.height() * 0.62)),
        icon,
        if response.hovered() {
            ui.visuals().strong_text_color()
        } else {
            color
        },
        filled,
    );
    response
}

fn stat_card(ui: &mut Ui, width: f32, label: &str, value: &str, p: Palette) {
    egui::Frame::new()
        .fill(p.elevated)
        .stroke(Stroke::new(1.0, p.border))
        .corner_radius(12)
        .inner_margin(egui::Margin::symmetric(14, 12))
        .show(ui, |ui| {
            ui.set_min_width(width - 30.0);
            ui.label(
                RichText::new(label)
                    .font(theme::regular(11.5))
                    .color(p.muted),
            );
            ui.add_space(2.0);
            ui.label(
                RichText::new(value)
                    .font(theme::semibold(20.0))
                    .color(p.text),
            );
        });
}

fn load_cover(ctx: &egui::Context, path: &std::path::Path) -> Option<(TextureHandle, Color32)> {
    let image = image::open(path).ok()?;
    let image = image.thumbnail(512, 512);
    let rgba = image.to_rgba8();
    let (width, height) = rgba.dimensions();
    if width == 0 || height == 0 {
        return None;
    }
    let pixels = rgba.as_raw();
    let accent = average_accent(pixels);
    let color_image =
        egui::ColorImage::from_rgba_unmultiplied([width as usize, height as usize], pixels);
    let name = format!("cover:{}", path.display());
    let texture = ctx.load_texture(name, color_image, egui::TextureOptions::LINEAR);
    Some((texture, accent))
}

fn average_accent(pixels: &[u8]) -> Color32 {
    let mut r = 0u64;
    let mut g = 0u64;
    let mut b = 0u64;
    let mut n = 0u64;
    for chunk in pixels.chunks_exact(4).step_by(17) {
        if chunk[3] < 128 {
            continue;
        }
        r += chunk[0] as u64;
        g += chunk[1] as u64;
        b += chunk[2] as u64;
        n += 1;
    }
    if n == 0 {
        return Color32::from_rgb(220, 220, 224);
    }
    let mut r = (r / n) as f32;
    let mut g = (g / n) as f32;
    let mut b = (b / n) as f32;
    let max = r.max(g).max(b).max(1.0);
    if max < 90.0 {
        let factor = 140.0 / max;
        r = (r * factor).min(230.0);
        g = (g * factor).min(230.0);
        b = (b * factor).min(230.0);
    }
    let gray = (r + g + b) / 3.0;
    r = (gray + (r - gray) * 1.25).clamp(0.0, 255.0);
    g = (gray + (g - gray) * 1.25).clamp(0.0, 255.0);
    b = (gray + (b - gray) * 1.25).clamp(0.0, 255.0);
    Color32::from_rgb(r as u8, g as u8, b as u8)
}

fn open_path(path: &std::path::Path) {
    #[cfg(target_os = "windows")]
    {
        let _ = std::process::Command::new("explorer").arg(path).spawn();
    }
    #[cfg(not(target_os = "windows"))]
    {
        let _ = std::process::Command::new("xdg-open").arg(path).spawn();
    }
}
