use crate::lyrics::Lyrics;
use crate::model::Track;
use anyhow::{Context, Result};
use rusqlite::{params, Connection, OptionalExtension};
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::time::Duration;

pub struct Db {
    conn: Connection,
}

#[derive(Clone, Debug)]
pub struct StatsRow {
    pub title: String,
    pub artist: String,
    pub playlist: String,
    pub seconds: u64,
    pub plays: u64,
}

#[derive(Clone, Debug)]
pub struct ArtistRow {
    pub artist: String,
    pub seconds: u64,
    pub plays: u64,
}

#[derive(Clone, Debug)]
pub struct PlaylistStatRow {
    pub playlist: String,
    pub seconds: u64,
    pub plays: u64,
}

#[derive(Clone, Debug)]
pub struct ReactionStatRow {
    pub playlist: String,
    pub likes: u64,
    pub dislikes: u64,
}

#[derive(Clone, Debug, Default)]
pub struct Totals {
    pub seconds: u64,
    pub plays: u64,
}

impl Db {
    pub fn open(path: &Path) -> Result<Self> {
        if let Some(parent) = path.parent() {
            std::fs::create_dir_all(parent)
                .with_context(|| format!("не удалось создать {}", parent.display()))?;
        }
        let conn = Connection::open(path)
            .with_context(|| format!("не удалось открыть базу {}", path.display()))?;
        conn.busy_timeout(Duration::from_secs(5))?;
        conn.execute_batch(
            "PRAGMA journal_mode=WAL;
             PRAGMA synchronous=NORMAL;
             PRAGMA foreign_keys=ON;",
        )?;
        let db = Self { conn };
        db.migrate()?;
        Ok(db)
    }

    fn migrate(&self) -> Result<()> {
        self.conn.execute_batch(
            "CREATE TABLE IF NOT EXISTS tracks(
                path TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                artist TEXT NOT NULL,
                album TEXT NOT NULL,
                album_artist TEXT NOT NULL,
                genre TEXT NOT NULL,
                year INTEGER,
                track_no INTEGER,
                disc_no INTEGER,
                duration_ms INTEGER NOT NULL,
                playlist TEXT NOT NULL,
                cover_path TEXT,
                file_mtime INTEGER NOT NULL,
                file_size INTEGER NOT NULL,
                added_at INTEGER NOT NULL
             );
             CREATE INDEX IF NOT EXISTS tracks_playlist ON tracks(playlist);

             CREATE TABLE IF NOT EXISTS reactions(
                path TEXT PRIMARY KEY,
                value INTEGER NOT NULL
             );

             CREATE TABLE IF NOT EXISTS stats(
                path TEXT NOT NULL,
                play_year INTEGER NOT NULL,
                title TEXT NOT NULL,
                artist TEXT NOT NULL,
                playlist TEXT NOT NULL,
                seconds INTEGER NOT NULL DEFAULT 0,
                plays INTEGER NOT NULL DEFAULT 0,
                last_played INTEGER,
                PRIMARY KEY(path, play_year)
             );
             CREATE INDEX IF NOT EXISTS stats_year ON stats(play_year);

             CREATE TABLE IF NOT EXISTS lyrics(
                path TEXT PRIMARY KEY,
                found INTEGER NOT NULL,
                synced TEXT,
                plain TEXT,
                fetched_at INTEGER NOT NULL
             );

             PRAGMA user_version=1;",
        )?;
        Ok(())
    }

    pub fn load_tracks(&self) -> Result<Vec<Track>> {
        let mut stmt = self.conn.prepare(
            "SELECT path,title,artist,album,album_artist,genre,year,track_no,disc_no,
                    duration_ms,playlist,cover_path,file_mtime,file_size,added_at
             FROM tracks",
        )?;
        let rows = stmt.query_map([], |row| {
            let path: String = row.get(0)?;
            let cover: Option<String> = row.get(11)?;
            Ok(Track {
                key: path.clone(),
                path: PathBuf::from(path),
                title: row.get(1)?,
                artist: row.get(2)?,
                album: row.get(3)?,
                album_artist: row.get(4)?,
                genre: row.get(5)?,
                year: row.get::<_, Option<i64>>(6)?.map(|v| v as i32),
                track_no: row.get::<_, Option<i64>>(7)?.map(|v| v as u32),
                disc_no: row.get::<_, Option<i64>>(8)?.map(|v| v as u32),
                duration_ms: row.get::<_, i64>(9)?.max(0) as u64,
                playlist: row.get(10)?,
                cover: cover.map(PathBuf::from),
                mtime: row.get(12)?,
                size: row.get::<_, i64>(13)?.max(0) as u64,
                added_at: row.get(14)?,
            })
        })?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    pub fn replace_tracks(&mut self, tracks: &[Track]) -> Result<()> {
        let tx = self.conn.transaction()?;
        tx.execute("DELETE FROM tracks", [])?;
        {
            let mut stmt = tx.prepare(
                "INSERT INTO tracks(
                    path,title,artist,album,album_artist,genre,year,track_no,disc_no,
                    duration_ms,playlist,cover_path,file_mtime,file_size,added_at
                 ) VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15)",
            )?;
            for t in tracks {
                stmt.execute(params![
                    t.key,
                    t.title,
                    t.artist,
                    t.album,
                    t.album_artist,
                    t.genre,
                    t.year.map(|v| v as i64),
                    t.track_no.map(|v| v as i64),
                    t.disc_no.map(|v| v as i64),
                    t.duration_ms as i64,
                    t.playlist,
                    t.cover.as_ref().map(|p| p.to_string_lossy().into_owned()),
                    t.mtime,
                    t.size as i64,
                    t.added_at,
                ])?;
            }
        }
        tx.commit()?;
        Ok(())
    }

    pub fn prune_reactions(&self) -> Result<()> {
        self.conn.execute(
            "DELETE FROM reactions WHERE path NOT IN (SELECT path FROM tracks)",
            [],
        )?;
        Ok(())
    }

    pub fn reactions(&self) -> Result<HashMap<String, i8>> {
        let mut stmt = self.conn.prepare("SELECT path,value FROM reactions")?;
        let rows = stmt.query_map([], |row| {
            Ok((row.get::<_, String>(0)?, row.get::<_, i64>(1)? as i8))
        })?;
        let mut out = HashMap::new();
        for row in rows {
            let (path, value) = row?;
            out.insert(path, value);
        }
        Ok(out)
    }

    pub fn set_reaction(&self, path: &str, value: i8) -> Result<()> {
        if value == 0 {
            self.conn
                .execute("DELETE FROM reactions WHERE path=?1", [path])?;
        } else {
            self.conn.execute(
                "INSERT INTO reactions(path,value) VALUES (?1,?2)
                 ON CONFLICT(path) DO UPDATE SET value=excluded.value",
                params![path, value as i64],
            )?;
        }
        Ok(())
    }

    pub fn record_stats(
        &self,
        track: &Track,
        year: i64,
        seconds: u64,
        plays: u64,
    ) -> Result<()> {
        if seconds == 0 && plays == 0 {
            return Ok(());
        }
        let now = chrono::Utc::now().timestamp();
        self.conn.execute(
            "INSERT INTO stats(path,play_year,title,artist,playlist,seconds,plays,last_played)
             VALUES (?1,?2,?3,?4,?5,?6,?7,?8)
             ON CONFLICT(path,play_year) DO UPDATE SET
                seconds=stats.seconds+excluded.seconds,
                plays=stats.plays+excluded.plays,
                last_played=excluded.last_played,
                title=excluded.title,
                artist=excluded.artist,
                playlist=excluded.playlist",
            params![
                track.key,
                year,
                track.title,
                track.display_artist(),
                track.playlist,
                seconds as i64,
                plays as i64,
                now
            ],
        )?;
        Ok(())
    }

    pub fn stats_years(&self) -> Result<Vec<i64>> {
        let mut stmt = self
            .conn
            .prepare("SELECT DISTINCT play_year FROM stats ORDER BY play_year DESC")?;
        let rows = stmt.query_map([], |row| row.get::<_, i64>(0))?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    pub fn totals(&self, year: i64) -> Result<Totals> {
        let mut stmt = self.conn.prepare(
            "SELECT COALESCE(SUM(seconds),0), COALESCE(SUM(plays),0) FROM stats WHERE play_year=?1",
        )?;
        let row = stmt.query_row([year], |row| {
            Ok(Totals {
                seconds: row.get::<_, i64>(0)?.max(0) as u64,
                plays: row.get::<_, i64>(1)?.max(0) as u64,
            })
        })?;
        Ok(row)
    }

    pub fn stats_rows(&self, year: i64) -> Result<Vec<StatsRow>> {
        let mut stmt = self.conn.prepare(
            "SELECT title,artist,playlist,seconds,plays FROM stats
             WHERE play_year=?1
             ORDER BY seconds DESC, plays DESC",
        )?;
        let rows = stmt.query_map([year], |row| {
            Ok(StatsRow {
                title: row.get(0)?,
                artist: row.get(1)?,
                playlist: row.get(2)?,
                seconds: row.get::<_, i64>(3)?.max(0) as u64,
                plays: row.get::<_, i64>(4)?.max(0) as u64,
            })
        })?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    pub fn top_tracks(&self, year: i64, limit: usize) -> Result<Vec<StatsRow>> {
        let mut rows = self.stats_rows(year)?;
        rows.truncate(limit);
        Ok(rows)
    }

    pub fn artist_rows(&self, year: i64) -> Result<Vec<ArtistRow>> {
        let mut stmt = self.conn.prepare(
            "SELECT artist,SUM(seconds),SUM(plays) FROM stats
             WHERE play_year=?1
             GROUP BY artist
             ORDER BY SUM(seconds) DESC",
        )?;
        let rows = stmt.query_map([year], |row| {
            Ok(ArtistRow {
                artist: row.get(0)?,
                seconds: row.get::<_, i64>(1)?.max(0) as u64,
                plays: row.get::<_, i64>(2)?.max(0) as u64,
            })
        })?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    pub fn top_artists(&self, year: i64, limit: usize) -> Result<Vec<ArtistRow>> {
        let mut rows = self.artist_rows(year)?;
        rows.truncate(limit);
        Ok(rows)
    }

    pub fn top_playlists(&self, year: i64) -> Result<Vec<PlaylistStatRow>> {
        let mut stmt = self.conn.prepare(
            "SELECT playlist,SUM(seconds),SUM(plays) FROM stats
             WHERE play_year=?1
             GROUP BY playlist
             ORDER BY SUM(seconds) DESC",
        )?;
        let rows = stmt.query_map([year], |row| {
            Ok(PlaylistStatRow {
                playlist: row.get(0)?,
                seconds: row.get::<_, i64>(1)?.max(0) as u64,
                plays: row.get::<_, i64>(2)?.max(0) as u64,
            })
        })?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    pub fn reaction_stats(&self) -> Result<Vec<ReactionStatRow>> {
        let mut stmt = self.conn.prepare(
            "SELECT COALESCE(t.playlist,'Без плейлиста'),
                    SUM(CASE WHEN r.value>0 THEN 1 ELSE 0 END),
                    SUM(CASE WHEN r.value<0 THEN 1 ELSE 0 END)
             FROM reactions r
             LEFT JOIN tracks t ON t.path=r.path
             GROUP BY t.playlist
             ORDER BY t.playlist",
        )?;
        let rows = stmt.query_map([], |row| {
            Ok(ReactionStatRow {
                playlist: row.get(0)?,
                likes: row.get::<_, i64>(1)?.max(0) as u64,
                dislikes: row.get::<_, i64>(2)?.max(0) as u64,
            })
        })?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    pub fn reaction_totals(&self) -> Result<(u64, u64)> {
        let likes: i64 = self
            .conn
            .query_row("SELECT COUNT(*) FROM reactions WHERE value>0", [], |r| r.get(0))?;
        let dislikes: i64 = self.conn.query_row(
            "SELECT COUNT(*) FROM reactions WHERE value<0",
            [],
            |r| r.get(0),
        )?;
        Ok((likes.max(0) as u64, dislikes.max(0) as u64))
    }

    pub fn lyrics_get(&self, path: &str) -> Result<Option<StoredLyrics>> {
        let row = self
            .conn
            .query_row(
                "SELECT found,synced,plain,fetched_at FROM lyrics WHERE path=?1",
                [path],
                |row| {
                    Ok(StoredLyrics {
                        found: row.get::<_, i64>(0)? != 0,
                        synced: row.get(1)?,
                        plain: row.get(2)?,
                        fetched_at: row.get(3)?,
                    })
                },
            )
            .optional()?;
        Ok(row)
    }

    pub fn lyrics_put(&self, path: &str, lyrics: Option<&Lyrics>) -> Result<()> {
        let now = chrono::Utc::now().timestamp();
        match lyrics {
            Some(l) => self.conn.execute(
                "INSERT INTO lyrics(path,found,synced,plain,fetched_at) VALUES (?1,1,?2,?3,?4)
                 ON CONFLICT(path) DO UPDATE SET found=1,synced=excluded.synced,
                    plain=excluded.plain,fetched_at=excluded.fetched_at",
                params![path, l.synced, l.plain, now],
            )?,
            None => self.conn.execute(
                "INSERT INTO lyrics(path,found,synced,plain,fetched_at) VALUES (?1,0,NULL,NULL,?2)
                 ON CONFLICT(path) DO UPDATE SET found=0,synced=NULL,plain=NULL,
                    fetched_at=excluded.fetched_at",
                params![path, now],
            )?,
        };
        Ok(())
    }

    pub fn lyrics_clear(&self, path: &str) -> Result<()> {
        self.conn
            .execute("DELETE FROM lyrics WHERE path=?1", [path])?;
        Ok(())
    }
}

#[derive(Clone, Debug)]
pub struct StoredLyrics {
    pub found: bool,
    pub synced: Option<String>,
    pub plain: Option<String>,
    pub fetched_at: i64,
}
