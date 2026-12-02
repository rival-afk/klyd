package com.rivalafk.klyd;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity implements PlayerController.Listener {
    private static final int REQ_AUDIO = 42;
    private static final String PREFS = "klyd";
    private static final String TAB = "tab";

    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private RecyclerView list;
    private TrackAdapter adapter;
    private EditText search;
    private View searchRow;
    private View empty;
    private View mini;
    private ImageView miniArt;
    private TextView miniTitle, miniArtist;
    private ImageButton miniPlay;

    private final LinearLayout[] tabs = new LinearLayout[3];
    private final View[] tabLines = new View[3];
    private final LinearLayout[] navItems = new LinearLayout[3];
    private final View[] navLines = new View[3];

    private List<Track> all = new ArrayList<>();
    private int tab = 0;
    private int navMode = 0;
    private String query = "";
    private SharedPreferences prefs;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PlayerController.get().attach(this);
        setContentView(R.layout.activity_main);

        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        tab = prefs.getInt(TAB, 0);

        list = findViewById(R.id.track_list);
        search = findViewById(R.id.search_field);
        searchRow = findViewById(R.id.search_row);
        empty = findViewById(R.id.empty_state);
        mini = findViewById(R.id.mini_player);
        miniArt = findViewById(R.id.mini_art);
        miniTitle = findViewById(R.id.mini_title);
        miniArtist = findViewById(R.id.mini_artist);
        miniPlay = findViewById(R.id.mini_play);

        tabs[0] = findViewById(R.id.tab_tracks);
        tabs[1] = findViewById(R.id.tab_albums);
        tabs[2] = findViewById(R.id.tab_playlists);
        tabLines[0] = findViewById(R.id.tab_tracks_line);
        tabLines[1] = findViewById(R.id.tab_albums_line);
        tabLines[2] = findViewById(R.id.tab_playlists_line);
        navItems[0] = findViewById(R.id.nav_home);
        navItems[1] = findViewById(R.id.nav_queue);
        navItems[2] = findViewById(R.id.nav_favorites);
        navLines[0] = findViewById(R.id.nav_home_line);
        navLines[1] = findViewById(R.id.nav_queue_line);
        navLines[2] = findViewById(R.id.nav_favorites_line);

        ViewUtils.round(miniArt, 8f);
        adapter = new TrackAdapter(this::openPlayer);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setAdapter(adapter);
        list.setItemViewCacheSize(12);

        for (int i = 0; i < 3; i++) {
            final int index = i;
            tabs[i].setOnClickListener(v -> switchTab(index));
            navItems[i].setOnClickListener(v -> switchNav(index));
        }
        findViewById(R.id.search_button).setOnClickListener(v -> {
            searchRow.setVisibility(searchRow.getVisibility() == View.VISIBLE
                    ? View.GONE : View.VISIBLE);
            if (searchRow.getVisibility() == View.VISIBLE) search.requestFocus();
        });
        findViewById(R.id.settings_button).setOnClickListener(v ->
                startActivity(new Intent(this, SettingsActivity.class)));
        findViewById(R.id.grant_button).setOnClickListener(v -> requestAudio());
        mini.setOnClickListener(v -> openPlayer(PlayerController.get().getIndex()));
        miniPlay.setOnClickListener(v -> PlayerController.get().toggle());

        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                query = s.toString().trim().toLowerCase(Locale.ROOT);
                render();
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        switchTabUI();
        switchNavUI();
        if (hasPermission()) loadLibrary();
        else requestAudio();
    }

    @Override
    protected void onResume() {
        super.onResume();
        PlayerController.get().addListener(this);
        updateMini();
        render();
    }

    @Override
    protected void onPause() {
        PlayerController.get().removeListener(this);
        super.onPause();
    }

    private boolean hasPermission() {
        String perm = Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.READ_MEDIA_AUDIO
                : Manifest.permission.READ_EXTERNAL_STORAGE;
        return ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestAudio() {
        String perm = Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.READ_MEDIA_AUDIO
                : Manifest.permission.READ_EXTERNAL_STORAGE;
        ActivityCompat.requestPermissions(this, new String[]{perm}, REQ_AUDIO);
    }

    @Override
    public void onRequestPermissionsResult(int code, @NonNull String[] perms, @NonNull int[] result) {
        super.onRequestPermissionsResult(code, perms, result);
        if (code == REQ_AUDIO) {
            if (result.length > 0 && result[0] == PackageManager.PERMISSION_GRANTED) loadLibrary();
            else Toast.makeText(this, "Нужен доступ к аудио из /storage/emulated/0/Music",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void loadLibrary() {
        io.execute(() -> {
            List<Track> tracks = MusicRepository.load(this);
            runOnUiThread(() -> {
                all = tracks;
                PlayerController.get().setQueue(all);
                render();
            });
        });
    }

    private void switchTab(int value) {
        tab = value;
        prefs.edit().putInt(TAB, value).apply();
        switchTabUI();
        render();
    }

    private void switchTabUI() {
        for (int i = 0; i < 3; i++) {
            TextView label = (TextView) ((LinearLayout) tabs[i]).getChildAt(0);
            label.setTextColor(ContextCompat.getColor(this,
                    i == tab ? R.color.text : R.color.text_3));
            tabLines[i].setVisibility(i == tab ? View.VISIBLE : View.INVISIBLE);
        }
    }

    private void switchNav(int value) {
        if (value == 1) {
            openPlayer(PlayerController.get().getIndex());
            return;
        }
        navMode = value;
        switchNavUI();
        render();
    }

    private void switchNavUI() {
        for (int i = 0; i < 3; i++) {
            navLines[i].setVisibility(i == navMode ? View.VISIBLE : View.INVISIBLE);
        }
    }

    private void render() {
        List<TrackAdapter.Row> rows = new ArrayList<>();
        if (tab == 0) {
            for (int i = 0; i < all.size(); i++) {
                Track t = all.get(i);
                if (!matches(t) || !inNav(t)) continue;
                rows.add(new TrackAdapter.Row(t, i, t.artist));
            }
        } else if (tab == 1) {
            Map<String, Integer> seen = new LinkedHashMap<>();
            for (int i = 0; i < all.size(); i++) {
                Track t = all.get(i);
                if (!matches(t) || !inNav(t)) continue;
                seen.putIfAbsent(t.album + "|" + t.artist, i);
            }
            for (Map.Entry<String, Integer> e : seen.entrySet()) {
                Track t = all.get(e.getValue());
                rows.add(new TrackAdapter.Row(t, e.getValue(), t.artist));
            }
        } else {
            Map<String, Integer> seen = new LinkedHashMap<>();
            for (int i = 0; i < all.size(); i++) {
                Track t = all.get(i);
                if (!matches(t) || !inNav(t)) continue;
                seen.putIfAbsent(t.artist, i);
            }
            for (Map.Entry<String, Integer> e : seen.entrySet()) {
                Track t = all.get(e.getValue());
                rows.add(new TrackAdapter.Row(t, e.getValue(), t.artist));
            }
        }
        adapter.submit(rows);
        empty.setVisibility(rows.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private boolean inNav(Track t) {
        return navMode != 2 || PlayerController.get().isFavorite(t);
    }

    private boolean matches(Track t) {
        if (query.isEmpty()) return true;
        return t.title.toLowerCase(Locale.ROOT).contains(query)
                || t.artist.toLowerCase(Locale.ROOT).contains(query)
                || t.album.toLowerCase(Locale.ROOT).contains(query);
    }

    private void openPlayer(int index) {
        if (index < 0 || index >= all.size()) return;
        PlayerController.get().setQueue(all);
        PlayerController.get().playAt(index);
        startActivity(new Intent(this, PlayerActivity.class));
    }

    private void updateMini() {
        Track t = PlayerController.get().current();
        mini.setVisibility(t == null ? View.GONE : View.VISIBLE);
        if (t == null) return;
        miniTitle.setText(t.title);
        miniArtist.setText(t.artist);
        miniPlay.setImageResource(PlayerController.get().isPlaying()
                ? R.drawable.ic_pause : R.drawable.ic_play);
        ArtworkLoader.loadInto(miniArt, t, 96);
    }

    @Override public void onTrackChanged(Track track) { runOnUiThread(() -> { updateMini(); render(); }); }
    @Override public void onStateChanged(boolean playing) { runOnUiThread(() -> { updateMini(); render(); }); }
    @Override public void onFavoritesChanged() { runOnUiThread(this::render); }
    @Override public void onError(String message) {
        runOnUiThread(() -> Toast.makeText(this, message, Toast.LENGTH_SHORT).show());
    }
}
