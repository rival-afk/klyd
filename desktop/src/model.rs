use crate::config::RepeatMode;
use rand::Rng;
use std::path::PathBuf;

#[derive(Clone, Debug)]
pub struct Track {
    pub path: PathBuf,
    pub key: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub album_artist: String,
    pub genre: String,
    pub year: Option<i32>,
    pub track_no: Option<u32>,
    pub disc_no: Option<u32>,
    pub duration_ms: u64,
    pub playlist: String,
    pub cover: Option<PathBuf>,
    pub mtime: i64,
    pub size: u64,
    pub added_at: i64,
}

impl Track {
    pub fn duration(&self) -> std::time::Duration {
        std::time::Duration::from_millis(self.duration_ms)
    }

    pub fn display_artist(&self) -> &str {
        if self.artist.trim().is_empty() {
            "Неизвестный исполнитель"
        } else {
            &self.artist
        }
    }

    pub fn display_album(&self) -> &str {
        if self.album.trim().is_empty() {
            "Без альбома"
        } else {
            &self.album
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Scope {
    All,
    Playlist,
    Favorites,
    Dislikes,
}

#[derive(Clone, Debug)]
pub struct ScopeState {
    pub scope: Scope,
    pub playlist: Option<String>,
}

impl ScopeState {
    pub fn all() -> Self {
        Self {
            scope: Scope::All,
            playlist: None,
        }
    }

    pub fn playlist(name: impl Into<String>) -> Self {
        Self {
            scope: Scope::Playlist,
            playlist: Some(name.into()),
        }
    }

    pub fn favorites() -> Self {
        Self {
            scope: Scope::Favorites,
            playlist: None,
        }
    }

    pub fn dislikes() -> Self {
        Self {
            scope: Scope::Dislikes,
            playlist: None,
        }
    }

    pub fn title(&self) -> String {
        match self.scope {
            Scope::All => "Библиотека".to_string(),
            Scope::Playlist => self
                .playlist
                .clone()
                .unwrap_or_else(|| "Плейлист".to_string()),
            Scope::Favorites => "Любимые".to_string(),
            Scope::Dislikes => "Не любимые".to_string(),
        }
    }

    pub fn subtitle(&self) -> &'static str {
        match self.scope {
            Scope::All => "Все треки в музыкальной папке",
            Scope::Playlist => "Папка-плейлист",
            Scope::Favorites => "Виртуальный плейлист по лайкам",
            Scope::Dislikes => "Виртуальный плейлист по дизлайкам",
        }
    }

    pub fn contains(&self, track: &Track, reaction: i8) -> bool {
        match self.scope {
            Scope::All => true,
            Scope::Playlist => self.playlist.as_deref() == Some(track.playlist.as_str()),
            Scope::Favorites => reaction > 0,
            Scope::Dislikes => reaction < 0,
        }
    }
}

#[derive(Clone, Debug, Default)]
pub struct Queue {
    pub items: Vec<String>,
    pub index: usize,
    pub repeat: RepeatMode,
    pub shuffle: bool,
    pub history: Vec<usize>,
}

impl Queue {
    pub fn is_empty(&self) -> bool {
        self.items.is_empty()
    }

    pub fn len(&self) -> usize {
        self.items.len()
    }

    pub fn set(&mut self, items: Vec<String>, start: usize) {
        self.items = items;
        self.index = if self.items.is_empty() {
            0
        } else {
            start.min(self.items.len() - 1)
        };
        self.history.clear();
    }

    pub fn current(&self) -> Option<&str> {
        self.items.get(self.index).map(String::as_str)
    }

    pub fn push_history(&mut self) {
        if !self.items.is_empty() && self.history.last().copied() != Some(self.index) {
            self.history.push(self.index);
            if self.history.len() > 512 {
                self.history.remove(0);
            }
        }
    }

    /// Returns the next index, or `None` when the queue should stop.
    pub fn next_index(&mut self, auto: bool) -> Option<usize> {
        if self.items.is_empty() {
            return None;
        }
        if auto && self.repeat == RepeatMode::One {
            return Some(self.index);
        }
        if self.shuffle && self.items.len() > 1 {
            let mut rng = rand::rng();
            let mut next = rng.random_range(0..self.items.len());
            if next == self.index {
                next = (next + 1) % self.items.len();
            }
            return Some(next);
        }
        if self.index + 1 < self.items.len() {
            Some(self.index + 1)
        } else if self.repeat == RepeatMode::All {
            Some(0)
        } else {
            None
        }
    }

    pub fn prev_index(&mut self) -> Option<usize> {
        if self.items.is_empty() {
            return None;
        }
        if let Some(prev) = self.history.pop() {
            return Some(prev);
        }
        if self.index > 0 {
            Some(self.index - 1)
        } else if self.repeat == RepeatMode::All {
            Some(self.items.len() - 1)
        } else {
            None
        }
    }

    pub fn remove_at(&mut self, at: usize) {
        if at >= self.items.len() {
            return;
        }
        self.items.remove(at);
        if at < self.index {
            self.index = self.index.saturating_sub(1);
        } else if self.index >= self.items.len() {
            self.index = self.items.len().saturating_sub(1);
        }
        self.history.retain(|i| *i < self.items.len());
    }

    pub fn move_item(&mut self, from: usize, to: usize) {
        if from >= self.items.len() || to >= self.items.len() || from == to {
            return;
        }
        let item = self.items.remove(from);
        self.items.insert(to, item);
        if self.index == from {
            self.index = to;
        } else if from < self.index && to >= self.index {
            self.index -= 1;
        } else if from > self.index && to <= self.index {
            self.index += 1;
        }
    }
}

pub fn fmt_time(ms: u64) -> String {
    let total = ms / 1000;
    let minutes = total / 60;
    let seconds = total % 60;
    if minutes >= 60 {
        let hours = minutes / 60;
        format!("{hours}:{:02}:{seconds:02}", minutes % 60)
    } else {
        format!("{minutes}:{seconds:02}")
    }
}

pub fn fmt_long(seconds: u64) -> String {
    let hours = seconds / 3600;
    let minutes = (seconds % 3600) / 60;
    if hours > 0 {
        format!("{hours} ч {minutes} мин")
    } else if minutes > 0 {
        format!("{minutes} мин")
    } else {
        format!("{seconds} с")
    }
}
