use crate::model::Track;
use crossbeam_channel::{unbounded, Receiver};
use lofty::file::{AudioFile, TaggedFileExt};
use lofty::prelude::Accessor;
use lofty::tag::ItemKey;
use std::collections::{HashMap, HashSet};
use std::hash::{Hash, Hasher};
use std::path::{Path, PathBuf};
use std::time::{Instant, UNIX_EPOCH};
use walkdir::WalkDir;

const AUDIO_EXTENSIONS: &[&str] = &[
    "mp3", "flac", "ogg", "oga", "opus", "wav", "m4a", "aac", "mp4", "m4b",
];

#[derive(Clone, Debug)]
pub enum ScanEvent {
    Progress {
        done: usize,
        total: usize,
        current: String,
    },
    Finished(ScanResult),
}

#[derive(Clone, Debug, Default)]
pub struct ScanResult {
    pub tracks: Vec<Track>,
    pub errors: Vec<String>,
}

pub struct ScanHandle {
    events: Receiver<ScanEvent>,
}

impl ScanHandle {
    pub fn drain(&self) -> Vec<ScanEvent> {
        let mut out = Vec::new();
        while let Ok(event) = self.events.try_recv() {
            out.push(event);
        }
        out
    }
}

pub fn spawn(
    root: PathBuf,
    covers_dir: PathBuf,
    existing: HashMap<String, i64>,
) -> ScanHandle {
    let (tx, rx) = unbounded();
    std::thread::Builder::new()
        .name("klyd-scan".to_string())
        .spawn(move || {
            let result = scan(&root, &covers_dir, &existing, &tx);
            let _ = tx.send(ScanEvent::Finished(result));
        })
        .expect("cannot spawn scanner");
    ScanHandle { events: rx }
}

fn scan(
    root: &Path,
    covers_dir: &Path,
    existing: &HashMap<String, i64>,
    tx: &crossbeam_channel::Sender<ScanEvent>,
) -> ScanResult {
    let mut result = ScanResult::default();
    let _ = std::fs::create_dir_all(covers_dir);

    let mut files = Vec::new();
    for entry in WalkDir::new(root).follow_links(false) {
        let Ok(entry) = entry else {
            continue;
        };
        if !entry.file_type().is_file() {
            continue;
        }
        let path = entry.path();
        let ext = path
            .extension()
            .and_then(|e| e.to_str())
            .map(|e| e.to_ascii_lowercase())
            .unwrap_or_default();
        if AUDIO_EXTENSIONS.contains(&ext.as_str()) {
            files.push(path.to_path_buf());
        }
    }
    files.sort();

    let total = files.len();
    let now = chrono::Utc::now().timestamp();
    let mut folder_covers: HashMap<PathBuf, Option<PathBuf>> = HashMap::new();
    let mut seen = HashSet::new();
    let mut last_progress = Instant::now();

    for (done, path) in files.iter().enumerate() {
        let key = path.to_string_lossy().into_owned();
        if !seen.insert(key.clone()) {
            continue;
        }
        if done % 4 == 0 || last_progress.elapsed().as_millis() > 80 {
            last_progress = Instant::now();
            let _ = tx.send(ScanEvent::Progress {
                done,
                total,
                current: path
                    .file_name()
                    .map(|n| n.to_string_lossy().into_owned())
                    .unwrap_or_default(),
            });
        }

        match read_track(path, root, covers_dir, existing, &mut folder_covers, now) {
            Ok(track) => result.tracks.push(track),
            Err(err) => {
                if result.errors.len() < 100 {
                    result.errors.push(format!(
                        "{}: {err}",
                        path.file_name()
                            .map(|n| n.to_string_lossy().into_owned())
                            .unwrap_or_else(|| path.display().to_string())
                    ));
                }
            }
        }
    }

    let _ = tx.send(ScanEvent::Progress {
        done: total,
        total,
        current: String::new(),
    });
    result
}

fn read_track(
    path: &Path,
    root: &Path,
    covers_dir: &Path,
    existing: &HashMap<String, i64>,
    folder_covers: &mut HashMap<PathBuf, Option<PathBuf>>,
    now: i64,
) -> anyhow::Result<Track> {
    let meta = std::fs::metadata(path)?;
    let mtime = meta
        .modified()
        .ok()
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_secs() as i64)
        .unwrap_or_else(|| now);
    let size = meta.len();
    let key = path.to_string_lossy().into_owned();

    let mut title = String::new();
    let mut artist = String::new();
    let mut album = String::new();
    let mut album_artist = String::new();
    let mut genre = String::new();
    let mut year = None;
    let mut track_no = None;
    let mut disc_no = None;
    let mut duration_ms = 0u64;
    let mut embedded: Option<Vec<u8>> = None;

    if let Ok(tagged) = lofty::read_from_path(path) {
        let duration = tagged.properties().duration();
        duration_ms = (duration.as_secs_f64() * 1000.0).round() as u64;
        if let Some(tag) = tagged.primary_tag().or_else(|| tagged.first_tag()) {
            title = tag.title().map(|s| s.to_string()).unwrap_or_default();
            artist = tag.artist().map(|s| s.to_string()).unwrap_or_default();
            album = tag.album().map(|s| s.to_string()).unwrap_or_default();
            album_artist = tag
                .get_string(ItemKey::AlbumArtist)
                .unwrap_or_default()
                .to_string();
            genre = tag.genre().map(|s| s.to_string()).unwrap_or_default();
            year = tag.date().map(|d| d.year as i32);
            track_no = tag.track();
            disc_no = tag.disk();
            if embedded.is_none() {
                let pictures = tag.pictures();
                let picture = pictures
                    .iter()
                    .find(|p| p.pic_type() == lofty::picture::PictureType::CoverFront)
                    .or_else(|| pictures.first());
                if let Some(picture) = picture {
                    if !picture.data().is_empty() {
                        embedded = Some(picture.data().to_vec());
                    }
                }
            }
        }
    }

    if title.trim().is_empty() {
        title = path
            .file_stem()
            .map(|s| s.to_string_lossy().into_owned())
            .unwrap_or_else(|| "Без названия".to_string());
    }

    let playlist = playlist_for(path, root);

    let cover = folder_cover(path, folder_covers).or_else(|| {
        embedded.and_then(|bytes| write_cover(covers_dir, &key, mtime, size, &bytes))
    });

    Ok(Track {
        path: path.to_path_buf(),
        key: key.clone(),
        title,
        artist,
        album,
        album_artist,
        genre,
        year,
        track_no,
        disc_no,
        duration_ms,
        playlist,
        cover,
        mtime,
        size,
        added_at: existing.get(&key).copied().unwrap_or(now),
    })
}

fn playlist_for(path: &Path, root: &Path) -> String {
    let relative = path.strip_prefix(root).unwrap_or(path);
    let mut components = relative.components();
    match (components.next(), components.next()) {
        (Some(first), Some(_)) => first.as_os_str().to_string_lossy().into_owned(),
        _ => "Корень".to_string(),
    }
}

fn folder_cover(
    path: &Path,
    cache: &mut HashMap<PathBuf, Option<PathBuf>>,
) -> Option<PathBuf> {
    let parent = path.parent()?.to_path_buf();
    if let Some(found) = cache.get(&parent) {
        return found.clone();
    }
    let mut found = None;
    if let Ok(entries) = std::fs::read_dir(&parent) {
        let mut candidates = Vec::new();
        for entry in entries.flatten() {
            let p = entry.path();
            if !p.is_file() {
                continue;
            }
            let ext = p
                .extension()
                .and_then(|e| e.to_str())
                .map(|e| e.to_ascii_lowercase())
                .unwrap_or_default();
            if !matches!(ext.as_str(), "jpg" | "jpeg" | "png" | "webp") {
                continue;
            }
            let stem = p
                .file_stem()
                .and_then(|s| s.to_str())
                .map(|s| s.to_ascii_lowercase())
                .unwrap_or_default();
            let score = match stem.as_str() {
                "cover" | "folder" | "front" => 0,
                "album" | "albumart" | "artwork" => 1,
                _ => 2,
            };
            candidates.push((score, p));
        }
        candidates.sort_by_key(|(score, _)| *score);
        found = candidates.into_iter().next().map(|(_, p)| p);
    }
    cache.insert(parent, found.clone());
    found
}

fn write_cover(
    covers_dir: &Path,
    key: &str,
    mtime: i64,
    size: u64,
    bytes: &[u8],
) -> Option<PathBuf> {
    let mut hasher = std::collections::hash_map::DefaultHasher::new();
    key.hash(&mut hasher);
    mtime.hash(&mut hasher);
    size.hash(&mut hasher);
    let name = format!("{:016x}.img", hasher.finish());
    let path = covers_dir.join(name);
    if !path.exists() {
        std::fs::write(&path, bytes).ok()?;
    }
    Some(path)
}
