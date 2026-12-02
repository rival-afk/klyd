package com.rivalafk.klyd;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.ContextCompat;

/** YouTube-Music-like player: art on top, transport below, draggable tempo panel. */
public final class PlayerActivity extends Activity implements PlayerController.Listener {
    private PlayerController player;

    private View root, ambient, scrim, sheet, sheetHandle;
    private SquareFrameLayout artFrame;
    private ImageView art, favorite, sheetArrow;
    private TextView title, artist, timeCurrent, timeTotal;
    private TextView speedValue, pitchValue, sheetSummary;
    private ImageButton play, shuffle, repeat;
    private SeekBar seek, speedSeek, pitchSeek;
    private Switch pitchLock;

    private int collapsedY;
    private boolean sheetOpen;
    private boolean seeking;
    private boolean favoriteOn;
    private float dragStartRawY, dragStartTranslation;
    private boolean dragging;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        player = PlayerController.get();
        player.attach(this);
        setContentView(R.layout.activity_player);

        root = findViewById(R.id.player_root);
        ambient = findViewById(R.id.ambient);
        scrim = findViewById(R.id.scrim);
        sheet = findViewById(R.id.sheet);
        sheetHandle = findViewById(R.id.sheet_handle);
        artFrame = findViewById(R.id.art_frame);
        art = findViewById(R.id.player_art);
        title = findViewById(R.id.player_title);
        artist = findViewById(R.id.player_artist);
        timeCurrent = findViewById(R.id.time_current);
        timeTotal = findViewById(R.id.time_total);
        speedValue = findViewById(R.id.speed_value);
        pitchValue = findViewById(R.id.pitch_value);
        sheetSummary = findViewById(R.id.sheet_summary);
        sheetArrow = findViewById(R.id.sheet_arrow);
        play = findViewById(R.id.play_pause);
        shuffle = findViewById(R.id.shuffle);
        repeat = findViewById(R.id.repeat);
        favorite = findViewById(R.id.favorite);
        seek = findViewById(R.id.seek);
        speedSeek = findViewById(R.id.speed_seek);
        pitchSeek = findViewById(R.id.pitch_seek);
        pitchLock = findViewById(R.id.pitch_lock);

        ViewUtils.round(art, 18f);

        speedSeek.setMin(25);
        speedSeek.setMax(250);
        pitchSeek.setMin(-12);
        pitchSeek.setMax(12);

        root.post(() -> {
            int h = root.getHeight();
            ViewGroup.LayoutParams ap = ambient.getLayoutParams();
            ap.height = (int) (h * 0.60f);
            ambient.setLayoutParams(ap);
            artFrame.setMaxSizePx((int) (h * 0.42f));
            collapsedY = Math.max(0, sheet.getHeight() - Math.round(ViewUtils.dp(this, 52)));
            sheet.setTranslationY(collapsedY);
        });

        findViewById(R.id.player_back).setOnClickListener(v -> finish());
        findViewById(R.id.player_more).setOnClickListener(v -> {
            Track t = player.current();
            if (t != null) Toast.makeText(this, t.path, Toast.LENGTH_LONG).show();
        });
        favorite.setOnClickListener(v -> {
            favoriteOn = !favoriteOn;
            favorite.setImageResource(favoriteOn ? R.drawable.ic_heart_filled : R.drawable.ic_heart);
            favorite.setColorFilter(ContextCompat.getColor(this,
                    favoriteOn ? R.color.accent : R.color.text_2));
        });
        play.setOnClickListener(v -> player.toggle());
        findViewById(R.id.prev).setOnClickListener(v -> player.previous());
        findViewById(R.id.next).setOnClickListener(v -> player.next(false));
        shuffle.setOnClickListener(v -> player.setShuffle(!player.isShuffle()));
        repeat.setOnClickListener(v -> player.setRepeat(!player.isRepeat()));
        findViewById(R.id.reset_params).setOnClickListener(v -> player.resetParams());
        pitchLock.setOnCheckedChangeListener((v, checked) -> player.setPitchLock(checked));

        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) timeCurrent.setText(Track.time((long) (p / 1000f * player.duration())));
            }
            @Override public void onStartTrackingTouch(SeekBar s) { seeking = true; }
            @Override public void onStopTrackingTouch(SeekBar s) {
                seeking = false;
                player.seekTo((int) (s.getProgress() / 1000f * player.duration()));
            }
        });
        speedSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) player.setSpeed(p / 100f);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        pitchSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (fromUser) player.setPitch(p);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });

        sheetHandle.setOnTouchListener(this::onSheetTouch);
        scrim.setOnClickListener(v -> animateSheet(false));

        syncAll();
    }

    @Override
    protected void onResume() {
        super.onResume();
        player.addListener(this);
        syncAll();
    }

    @Override
    protected void onPause() {
        player.removeListener(this);
        super.onPause();
    }

    private boolean onSheetTouch(View v, MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dragStartRawY = ev.getRawY();
                dragStartTranslation = sheet.getTranslationY();
                dragging = false;
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dy = ev.getRawY() - dragStartRawY;
                if (Math.abs(dy) > 6f) dragging = true;
                float next = clamp(dragStartTranslation + dy, 0f, collapsedY);
                sheet.setTranslationY(next);
                scrim.setAlpha(collapsedY > 0 ? (collapsedY - next) / collapsedY : 0f);
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (!dragging) animateSheet(!sheetOpen);
                else animateSheet(sheet.getTranslationY() < collapsedY * 0.5f);
                return true;
            default:
                return false;
        }
    }

    private void toggleSheet() { animateSheet(!sheetOpen); }

    private void animateSheet(boolean open) {
        float from = sheet.getTranslationY();
        float to = open ? 0f : collapsedY;
        if (open) scrim.setVisibility(View.VISIBLE);
        ValueAnimator anim = ValueAnimator.ofFloat(from, to);
        anim.addUpdateListener(a -> {
            float value = (float) a.getAnimatedValue();
            sheet.setTranslationY(value);
            scrim.setAlpha(collapsedY > 0 ? (collapsedY - value) / collapsedY : 0f);
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                sheetOpen = open;
                sheetArrow.setRotation(open ? 180f : 0f);
                if (!open) scrim.setVisibility(View.GONE);
            }
        });
        anim.setDuration(240).start();
    }

    private static float clamp(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }

    private void syncAll() {
        Track t = player.current();
        if (t == null) { finish(); return; }
        onTrackChanged(t);
        onStateChanged(player.isPlaying());
        onProgress(player.position(), player.duration());
        onParamsChanged(player.getSpeed(), player.getPitch());
        onModesChanged(player.isShuffle(), player.isRepeat(), player.isPitchLocked());
    }

    @Override
    public void onTrackChanged(Track track) {
        runOnUiThread(() -> {
            title.setText(track.title);
            artist.setText(track.artist);
            timeTotal.setText(track.durationText());
            timeCurrent.setText("0:00");
            seek.setProgress(0);
            favoriteOn = false;
            favorite.setImageResource(R.drawable.ic_heart);
            favorite.setColorFilter(ContextCompat.getColor(this, R.color.text_2));
            ArtworkLoader.loadInto(art, track, 720, this::applyAmbient);
        });
    }

    private void applyAmbient(Bitmap bitmap) {
        int color = ArtworkLoader.dominantColor(bitmap, 0xFF5E6AD2);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{
                        ViewUtils.withAlpha(color, 0x55),
                        ViewUtils.withAlpha(color, 0x14),
                        0x00FFFFFF
                });
        ambient.setBackground(g);
    }

    @Override
    public void onStateChanged(boolean playing) {
        runOnUiThread(() -> play.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play));
    }

    @Override
    public void onProgress(int position, int duration) {
        runOnUiThread(() -> {
            if (!seeking) {
                seek.setProgress(duration > 0 ? (int) (1000L * position / duration) : 0);
                timeCurrent.setText(Track.time(position));
            }
        });
    }

    @Override
    public void onParamsChanged(float speed, float pitch) {
        runOnUiThread(() -> {
            speedValue.setText(String.format(java.util.Locale.getDefault(), "%.2f×", speed));
            pitchValue.setText((pitch > 0 ? "+" : "") + String.format("%.0f st", pitch));
            sheetSummary.setText(String.format(java.util.Locale.getDefault(),
                    "%.2f× · %s%.0f st", speed, pitch > 0 ? "+" : "", pitch));
            speedSeek.setProgress(Math.round(speed * 100));
            pitchSeek.setProgress(Math.round(pitch));
        });
    }

    @Override
    public void onModesChanged(boolean shuffleOn, boolean repeatOn, boolean lockPitch) {
        runOnUiThread(() -> {
            int on = ContextCompat.getColor(this, R.color.accent);
            int off = ContextCompat.getColor(this, R.color.text_2);
            shuffle.setColorFilter(shuffleOn ? on : off);
            repeat.setColorFilter(repeatOn ? on : off);
            repeat.setImageResource(player.isRepeat() ? R.drawable.ic_repeat_one : R.drawable.ic_repeat);
            pitchLock.setChecked(lockPitch);
            pitchSeek.setEnabled(!lockPitch);
            pitchValue.setTextColor(lockPitch ? off : on);
        });
    }

    @Override
    public void onError(String message) {
        runOnUiThread(() -> Toast.makeText(this, message, Toast.LENGTH_SHORT).show());
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (sheetOpen) animateSheet(false);
        else super.onBackPressed();
    }
}
