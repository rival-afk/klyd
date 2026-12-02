package com.rivalafk.klyd;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/** Application-scoped playback controller (MediaPlayer + PlaybackParams). */
public final class PlayerController {
    public interface Listener {
        default void onTrackChanged(Track track) {}
        default void onStateChanged(boolean playing) {}
        default void onProgress(int position, int duration) {}
        default void onParamsChanged(float speed, float pitch) {}
        default void onModesChanged(boolean shuffle, boolean repeat, boolean lockPitch) {}
        default void onFavoritesChanged() {}
        default void onError(String message) {}
    }

    private static final PlayerController INSTANCE = new PlayerController();
    public static PlayerController get() { return INSTANCE; }

    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Random random = new Random();
    private final Set<Long> favorites = new HashSet<>();
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (player != null && prepared) {
                notifyProgress();
                main.postDelayed(this, 250);
            }
        }
    };

    private Context app;
    private MediaPlayer player;
    private List<Track> queue = new ArrayList<>();
    private int index = -1;
    private boolean prepared;
    private float speed = 1f;
    private float pitch = 0f;       // semitones
    private boolean shuffle;
    private boolean repeat;
    private boolean lockPitch;

    private PlayerController() {}

    public void attach(Context context) {
        if (app == null) app = context.getApplicationContext();
    }

    public void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) listeners.add(l);
    }

    public void removeListener(Listener l) { listeners.remove(l); }

    public void setQueue(List<Track> tracks) {
        queue = tracks == null ? new ArrayList<>() : new ArrayList<>(tracks);
        if (index >= queue.size()) index = queue.isEmpty() ? -1 : 0;
    }

    public List<Track> getQueue() { return Collections.unmodifiableList(queue); }

    public int getIndex() { return index; }

    public Track current() {
        return (index >= 0 && index < queue.size()) ? queue.get(index) : null;
    }

    public boolean isPlaying() { return player != null && prepared && player.isPlaying(); }

    public float getSpeed() { return speed; }
    public float getPitch() { return pitch; }
    public boolean isShuffle() { return shuffle; }
    public boolean isRepeat() { return repeat; }
    public boolean isPitchLocked() { return lockPitch; }

    public boolean isFavorite(Track t) { return t != null && favorites.contains(t.id); }

    public void toggleFavorite(Track t) {
        if (t == null) return;
        if (!favorites.remove(t.id)) favorites.add(t.id);
        for (Listener l : listeners) l.onFavoritesChanged();
    }

    public int position() {
        try { return player != null && prepared ? player.getCurrentPosition() : 0; }
        catch (Exception e) { return 0; }
    }

    public int duration() {
        try { return player != null && prepared ? player.getDuration() : 0; }
        catch (Exception e) { return 0; }
    }

    public void playAt(int i) {
        if (i < 0 || i >= queue.size()) return;
        if (app == null) return;
        index = i;
        releasePlayer();
        prepared = false;
        Track t = current();
        for (Listener l : listeners) l.onTrackChanged(t);
        for (Listener l : listeners) l.onStateChanged(false);

        try {
            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            player.setOnPreparedListener(mp -> {
                prepared = true;
                applyParams();
                try { mp.start(); } catch (Exception ignored) {}
                main.removeCallbacks(ticker);
                main.post(ticker);
                for (Listener l : listeners) l.onStateChanged(true);
            });
            player.setOnCompletionListener(mp -> next(true));
            player.setOnErrorListener((mp, what, extra) -> {
                for (Listener l : listeners) l.onError("Can't play this file");
                return true;
            });
            player.setDataSource(app, t.uri());
            player.prepareAsync();
        } catch (Exception e) {
            for (Listener l : listeners) l.onError("Can't open this file");
        }
    }

    public void toggle() {
        if (player == null || !prepared) {
            if (!queue.isEmpty()) playAt(index < 0 ? 0 : index);
            return;
        }
        try {
            if (player.isPlaying()) {
                player.pause();
                main.removeCallbacks(ticker);
                for (Listener l : listeners) l.onStateChanged(false);
            } else {
                player.start();
                main.removeCallbacks(ticker);
                main.post(ticker);
                for (Listener l : listeners) l.onStateChanged(true);
            }
        } catch (Exception ignored) {}
    }

    public void next(boolean fromCompletion) {
        if (queue.isEmpty()) return;
        int next;
        if (shuffle && queue.size() > 1) {
            do { next = random.nextInt(queue.size()); } while (next == index);
        } else {
            next = index + 1;
            if (next >= queue.size()) {
                if (!repeat && fromCompletion) {
                    pause();
                    return;
                }
                next = 0;
            }
        }
        playAt(next);
    }

    public void previous() {
        if (queue.isEmpty()) return;
        if (position() > 3000) { seekTo(0); return; }
        int prev = index - 1;
        if (prev < 0) prev = repeat ? queue.size() - 1 : 0;
        playAt(prev);
    }

    public void seekTo(int ms) {
        if (player == null || !prepared) return;
        try {
            player.seekTo(Math.max(0, Math.min(ms, duration())));
            notifyProgress();
        } catch (Exception ignored) {}
    }

    public void setSpeed(float value) {
        speed = Math.max(0.25f, Math.min(2.5f, value));
        applyParams();
        for (Listener l : listeners) l.onParamsChanged(speed, pitch);
    }

    public void setPitch(float semitones) {
        pitch = Math.max(-12f, Math.min(12f, semitones));
        applyParams();
        for (Listener l : listeners) l.onParamsChanged(speed, pitch);
    }

    public void setShuffle(boolean v) {
        shuffle = v;
        for (Listener l : listeners) l.onModesChanged(shuffle, repeat, lockPitch);
    }

    public void setRepeat(boolean v) {
        repeat = v;
        for (Listener l : listeners) l.onModesChanged(shuffle, repeat, lockPitch);
    }

    public void setPitchLock(boolean v) {
        lockPitch = v;
        if (v) setPitch(0f);
        for (Listener l : listeners) l.onModesChanged(shuffle, repeat, lockPitch);
    }

    public void resetParams() {
        speed = 1f;
        pitch = 0f;
        lockPitch = false;
        applyParams();
        for (Listener l : listeners) l.onParamsChanged(speed, pitch);
        for (Listener l : listeners) l.onModesChanged(shuffle, repeat, lockPitch);
    }

    private void applyParams() {
        if (player == null || !prepared) return;
        try {
            PlaybackParams p = new PlaybackParams();
            p.setSpeed(speed);
            p.setPitch(lockPitch ? 1f : (float) Math.pow(2.0, pitch / 12.0));
            player.setPlaybackParams(p);
        } catch (Exception ignored) {}
    }

    private void pause() {
        if (player != null && prepared) {
            try { player.pause(); } catch (Exception ignored) {}
        }
        main.removeCallbacks(ticker);
        for (Listener l : listeners) l.onStateChanged(false);
    }

    public void release() {
        pause();
        releasePlayer();
    }

    private void releasePlayer() {
        main.removeCallbacks(ticker);
        if (player != null) {
            try { player.reset(); } catch (Exception ignored) {}
            try { player.release(); } catch (Exception ignored) {}
            player = null;
        }
        prepared = false;
    }

    private void notifyProgress() {
        int pos = position(), dur = duration();
        for (Listener l : listeners) l.onProgress(pos, dur);
    }
}
