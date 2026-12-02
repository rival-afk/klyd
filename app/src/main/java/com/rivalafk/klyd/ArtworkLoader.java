package com.rivalafk.klyd;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.media.MediaMetadataRetriever;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Loads embedded / sibling cover art, with a generated Linear-style fallback. */
public final class ArtworkLoader {
    public interface Callback {
        void onBitmap(Bitmap bitmap);
    }

    private static final ExecutorService POOL = Executors.newFixedThreadPool(4);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final LruCache<String, Bitmap> CACHE = new LruCache<>(48);

    private static final String[] COVER_NAMES = {
            "cover.jpg", "cover.jpeg", "cover.png", "folder.jpg", "folder.png",
            "album.jpg", "album.png", "front.jpg", "art.jpg"
    };

    private ArtworkLoader() {}

    private static String key(Track t) {
        return t.albumId > 0 ? "a" + t.albumId : "t" + t.id;
    }

    public static void loadInto(ImageView view, Track track, int size) {
        loadInto(view, track, size, null);
    }

    public static void loadInto(ImageView view, Track track, int size, Callback callback) {
        if (track == null || view == null) return;
        final String tag = track.id + ":" + size;
        view.setTag(tag);
        view.setImageResource(R.drawable.bg_card_soft);

        Bitmap cached = CACHE.get(key(track));
        if (cached != null) {
            view.setImageBitmap(cached);
            if (callback != null) callback.onBitmap(cached);
            return;
        }

        POOL.execute(() -> {
            Bitmap bitmap = loadBlocking(view.getContext().getApplicationContext(), track, size);
            MAIN.post(() -> {
                if (!tag.equals(view.getTag())) return;
                view.setImageBitmap(bitmap);
                if (callback != null) callback.onBitmap(bitmap);
            });
        });
    }

    private static Bitmap loadBlocking(Context ctx, Track track, int size) {
        Bitmap art = null;
        try (MediaMetadataRetriever retriever = new MediaMetadataRetriever()) {
            retriever.setDataSource(ctx, track.uri());
            byte[] bytes = retriever.getEmbeddedPicture();
            if (bytes != null && bytes.length > 0) {
                art = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            }
        } catch (Exception ignored) {
        }

        if (art == null) {
            File dir = new File(track.path).getParentFile();
            if (dir != null) {
                for (String name : COVER_NAMES) {
                    File f = new File(dir, name);
                    if (f.isFile()) {
                        art = BitmapFactory.decodeFile(f.getAbsolutePath());
                        if (art != null) break;
                    }
                }
            }
        }

        if (art == null) art = placeholder(track, size);
        else art = centerCrop(art, size, size);

        CACHE.put(key(track), art);
        return art;
    }

    private static Bitmap centerCrop(Bitmap src, int w, int h) {
        float scale = Math.max((float) w / src.getWidth(), (float) h / src.getHeight());
        int sw = Math.round(w / scale);
        int sh = Math.round(h / scale);
        int x = (src.getWidth() - sw) / 2;
        int y = (src.getHeight() - sh) / 2;
        Bitmap out = Bitmap.createBitmap(src, x, y, sw, sh);
        return Bitmap.createScaledBitmap(out, w, h, true);
    }

    private static Bitmap placeholder(Track track, int size) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        int hash = Math.abs((track.title + track.artist).hashCode());
        int hueTint = 0x1B2040 + (hash % 5) * 0x05060C;

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, size, size,
                0xFF16161E, hueTint | 0xFF000000, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, size, size, p);

        p.setShader(null);
        p.setColor(0x14FFFFFF);
        float r = size * 0.34f;
        c.drawCircle(size * 0.72f, size * 0.28f, r, p);
        p.setColor(0x0CFFFFFF);
        c.drawCircle(size * 0.18f, size * 0.82f, r * 1.3f, p);

        String letter = track.title.isEmpty() ? "?" : track.title.substring(0, 1).toUpperCase();
        p.setColor(0x6E808CF6);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        p.setTextSize(size * 0.44f);
        Paint.FontMetrics fm = p.getFontMetrics();
        c.drawText(letter, size / 2f,
                size / 2f - (fm.ascent + fm.descent) / 2f, p);
        return b;
    }

    /** Extracts a soft ambient tint from cover art. */
    public static int dominantColor(Bitmap b, int fallback) {
        if (b == null) return fallback;
        int samples = 0, r = 0, g = 0, bl = 0;
        int step = Math.max(1, Math.min(b.getWidth(), b.getHeight()) / 12);
        for (int y = 0; y < b.getHeight(); y += step) {
            for (int x = 0; x < b.getWidth(); x += step) {
                int px = b.getPixel(x, y);
                int a = (px >> 24) & 0xFF;
                if (a < 128) continue;
                r += (px >> 16) & 0xFF;
                g += (px >> 8) & 0xFF;
                bl += px & 0xFF;
                samples++;
            }
        }
        if (samples == 0) return fallback;
        r /= samples; g /= samples; bl /= samples;
        int max = Math.max(r, Math.max(g, bl));
        int min = Math.min(r, Math.min(g, bl));
        if (max - min < 24) return fallback;
        float sat = 1.35f;
        r = clamp(Math.round(128 + (r - 128) * sat));
        g = clamp(Math.round(128 + (g - 128) * sat));
        bl = clamp(Math.round(128 + (bl - 128) * sat));
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    private static int clamp(int v) {
        return Math.max(0, Math.min(255, v));
    }
}
