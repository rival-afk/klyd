package com.rivalafk.klyd;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.provider.MediaStore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Reads audio indexed under /storage/emulated/0/Music from MediaStore. */
public final class MusicRepository {
    public static final String MUSIC_DIR = "/storage/emulated/0/Music";

    private static final String[] PROJECTION = {
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.YEAR,
            MediaStore.Audio.Media.DATE_ADDED
    };

    private MusicRepository() {}

    public static List<Track> load(Context context) {
        List<Track> tracks = new ArrayList<>();
        ContentResolver resolver = context.getContentResolver();
        String selection = MediaStore.Audio.Media.IS_MUSIC + " != 0"
                + " AND " + MediaStore.Audio.Media.TITLE + " != ''"
                + " AND " + MediaStore.Audio.Media.DATA + " LIKE ?";
        String[] args = {MUSIC_DIR + "/%"};
        String sort = MediaStore.Audio.Media.TITLE + " COLLATE NOCASE ASC";

        try (Cursor c = resolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                PROJECTION, selection, args, sort)) {
            if (c == null) return tracks;
            int iId = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID);
            int iAlbumId = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID);
            int iTitle = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE);
            int iArtist = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST);
            int iAlbum = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM);
            int iData = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA);
            int iDuration = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION);
            int iYear = c.getColumnIndexOrThrow(MediaStore.Audio.Media.YEAR);
            int iAdded = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED);

            while (c.moveToNext()) {
                String path = c.getString(iData);
                if (path == null || !path.startsWith(MUSIC_DIR + "/")) continue;
                String title = nonEmpty(c.getString(iTitle), fileName(path));
                String artist = nonEmpty(c.getString(iArtist), "<unknown artist>");
                String album = nonEmpty(c.getString(iAlbum), "<unknown album>");
                tracks.add(new Track(
                        c.getLong(iId),
                        c.getLong(iAlbumId),
                        title, artist, album, path,
                        c.getLong(iDuration),
                        c.getInt(iYear),
                        c.getLong(iAdded)
                ));
            }
        } catch (Exception ignored) {
            return Collections.emptyList();
        }
        return tracks;
    }

    private static String nonEmpty(String s, String fallback) {
        return (s == null || s.trim().isEmpty() || "<unknown>".equals(s)) ? fallback : s;
    }

    private static String fileName(String path) {
        int slash = path.lastIndexOf('/');
        String name = slash < 0 ? path : path.substring(slash + 1);
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
