package com.rivalafk.klyd;

import android.content.ContentUris;
import android.net.Uri;
import android.provider.MediaStore;

/** One audio row from MediaStore. */
public final class Track {
    public final long id;
    public final long albumId;
    public final String title;
    public final String artist;
    public final String album;
    public final String path;
    public final long durationMs;
    public final int year;
    public final long dateAdded;

    public Track(long id, long albumId, String title, String artist, String album,
                 String path, long durationMs, int year, long dateAdded) {
        this.id = id;
        this.albumId = albumId;
        this.title = title;
        this.artist = artist;
        this.album = album;
        this.path = path;
        this.durationMs = durationMs;
        this.year = year;
        this.dateAdded = dateAdded;
    }

    public Uri uri() {
        return ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id);
    }

    public String durationText() {
        return time(durationMs);
    }

    public static String time(long ms) {
        if (ms < 0) ms = 0;
        long total = ms / 1000;
        long h = total / 3600;
        long m = (total % 3600) / 60;
        long s = total % 60;
        if (h > 0) return String.format("%d:%02d:%02d", h, m, s);
        return String.format("%d:%02d", m, s);
    }
}
