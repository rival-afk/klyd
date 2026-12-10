/*
 * Copyright (c) 2026 Klyd Project
 * YtdManager.kt is part of Klyd.
 */

package org.rivalafk.klyd.download

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber as L

/**
 * Native Kotlin YouTube audio downloader backed by yt-dlp.
 *
 * yt-dlp (and its Python runtime) ship inside the APK. On every app start the binary is checked
 * against the latest stable yt-dlp release and updated in place, so YouTube changes do not require
 * a new Klyd release. Downloads are written into `Music/Klyd` through MediaStore and therefore
 * appear in Klyd's folder playlists after the next library index.
 */
object YtdManager {
    data class Entry(
        val url: String,
        val title: String,
        val status: String,
        val progress: Int,
        val error: String? = null,
        val playlist: String = "",
    )

    data class State(
        val version: String = "—",
        val updating: Boolean = false,
        val message: String = "",
    )

    private const val PREFS = "klyd_ytd"
    private const val KEY_ENTRIES = "entries"
    private const val KEY_LAST_UPDATE = "last_update"
    private const val UPDATE_INTERVAL_MS = 24L * 60 * 60 * 1000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var appContext: Context? = null
    private var initialized = false
    private var ready = false

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    /** Must be called from [android.app.Application.onCreate]. */
    fun init(context: Context) {
        if (initialized) return
        initialized = true
        appContext = context.applicationContext
        loadEntries()
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    // FFmpeg ships as a zipped runtime; it must be unpacked before yt-dlp runs
                    // audio post-processing, otherwise --extract-audio fails.
                    FFmpeg.getInstance().init(appContext!!)
                    YoutubeDL.getInstance().init(appContext!!)
                }
                ready = true
                _state.update {
                    it.copy(
                        version = YoutubeDL.getInstance().versionName(appContext) ?: "—",
                        message = "yt-dlp готов",
                    )
                }
                autoUpdate()
            } catch (e: Exception) {
                L.e(e, "Failed to initialize yt-dlp")
                _state.update { it.copy(message = "Ошибка запуска yt-dlp: ${e.message}") }
            }
        }
    }

    /** Check GitHub for a newer yt-dlp build; at most once a day unless forced. */
    fun autoUpdate(force: Boolean = false) {
        val ctx = appContext ?: return
        scope.launch {
            if (!ready) return@launch
            val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            if (
                !force &&
                now - prefs.getLong(KEY_LAST_UPDATE, 0L) < UPDATE_INTERVAL_MS
            ) {
                return@launch
            }
            _state.update { it.copy(updating = true, message = "Проверка обновлений yt-dlp…") }
            try {
                val status =
                    withContext(Dispatchers.IO) {
                        YoutubeDL.getInstance()
                            .updateYoutubeDL(ctx, YoutubeDL.UpdateChannel.STABLE)
                    }
                prefs.edit().putLong(KEY_LAST_UPDATE, now).apply()
                val version = YoutubeDL.getInstance().versionName(ctx) ?: "—"
                _state.update {
                    it.copy(
                        updating = false,
                        version = version,
                        message =
                            if (status == YoutubeDL.UpdateStatus.DONE) {
                                "yt-dlp обновлён: $version"
                            } else {
                                "yt-dlp актуален: $version"
                            },
                    )
                }
            } catch (e: Exception) {
                L.e(e, "yt-dlp update failed")
                _state.update {
                    it.copy(updating = false, message = "Не удалось обновить yt-dlp: ${e.message}")
                }
            }
        }
    }

    fun download(url: String, playlist: String) {
        val ctx = appContext ?: return
        val folder = sanitizeFolder(playlist)
        val entry =
            Entry(
                url = url,
                title = shortTitle(url),
                status = "В очереди",
                progress = 0,
                playlist = folder,
            )
        upsert(entry)
        scope.launch {
            if (!ready) {
                upsert(entry.copy(status = "Ошибка", error = "yt-dlp ещё не запущен"))
                return@launch
            }
            upsert(entry.copy(status = "Загрузка…", progress = 1))
            try {
                val workDir = File(ctx.filesDir, "ytd-tmp").apply { mkdirs() }
                workDir.listFiles()?.forEach { it.delete() }
                val output = File(workDir, "%(title)s.%(ext)s")
                val request =
                    YoutubeDLRequest(url)
                        .addOption("--extract-audio")
                        .addOption("--audio-format", "mp3")
                        .addOption("--audio-quality", "192K")
                        .addOption("--embed-thumbnail")
                        .addOption("--add-metadata")
                        .addOption("--no-playlist")
                        .addOption("--no-mtime")
                        .addOption("-o", output.absolutePath)
                YoutubeDL.getInstance().execute(request, url) { _, _, line ->
                    if (line.contains("Download") || line.contains("Extract")) {
                        upsert(entry.copy(status = "Загружается…", progress = 45))
                    }
                }
                val file =
                    workDir
                        .listFiles()
                        ?.filter { it.isFile && it.extension.equals("mp3", true) }
                        ?.maxByOrNull { it.lastModified() }
                        ?: throw IllegalStateException("yt-dlp не создал аудиофайл")
                val name = file.nameWithoutExtension.replace(illegalChars, "_").take(120) + ".mp3"
                val values =
                    ContentValues().apply {
                        put(MediaStore.Audio.Media.DISPLAY_NAME, name)
                        put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg")
                        put(
                            MediaStore.Audio.Media.RELATIVE_PATH,
                            "${Environment.DIRECTORY_MUSIC}/$folder",
                        )
                        put(MediaStore.Audio.Media.IS_PENDING, 1)
                    }
                val uri =
                    ctx.contentResolver.insert(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        values,
                    ) ?: throw IllegalStateException("Не удалось создать запись MediaStore")
                try {
                    ctx.contentResolver.openOutputStream(uri)?.use { out ->
                        file.inputStream().use { input -> input.copyTo(out) }
                    } ?: throw IllegalStateException("Не удалось записать файл")
                } finally {
                    val done = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
                    ctx.contentResolver.update(uri, done, null, null)
                }
                file.delete()
                upsert(entry.copy(status = "Готово", progress = 100, title = name))
            } catch (e: Exception) {
                L.e(e, "yt-dlp download failed")
                upsert(entry.copy(status = "Ошибка", error = friendlyError(e)))
            }
        }
    }

    fun remove(url: String) {
        _entries.update { current -> current.filterNot { it.url == url } }
        persist()
    }

    private fun upsert(entry: Entry) {
        _entries.update { current ->
            (current.filterNot { it.url == entry.url } + entry).sortedBy { it.url }
        }
        persist()
    }

    private fun loadEntries() {
        val ctx = appContext ?: return
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ENTRIES, "[]")
        try {
            val array = JSONArray(raw)
            _entries.value =
                (0 until array.length()).map { i ->
                    val obj = array.getJSONObject(i)
                    Entry(
                        url = obj.optString("url"),
                        title = obj.optString("title"),
                        status = obj.optString("status", "В очереди"),
                        progress = obj.optInt("progress"),
                        error = obj.optString("error").ifBlank { null },
                        playlist = obj.optString("playlist"),
                    )
                }
        } catch (_: Exception) {
            _entries.value = emptyList()
        }
    }

    private fun persist() {
        val ctx = appContext ?: return
        val array =
            JSONArray().apply {
                _entries.value.forEach { entry ->
                    put(
                        JSONObject().apply {
                            put("url", entry.url)
                            put("title", entry.title)
                            put("status", entry.status)
                            put("progress", entry.progress)
                            put("error", entry.error.orEmpty())
                            put("playlist", entry.playlist)
                        },
                    )
                }
            }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ENTRIES, array.toString())
            .apply()
    }

    private fun sanitizeFolder(name: String): String {
        val clean = name.replace(illegalChars, "_").trim().trim('.').take(80)
        return clean.ifBlank { "Загрузки" }
    }

    private fun shortTitle(url: String) =
        url
            .substringAfter("watch?v=")
            .substringBefore("&")
            .ifBlank { url.substringAfterLast('/') }
            .take(80)

    private fun friendlyError(e: Exception): String {
        val text = e.message.orEmpty()
        return when {
            text.contains("ffmpeg", true) -> "не удалось подготовить аудио"
            text.contains("403", true) || text.contains("Unsupported URL", true) ->
                "ссылка недоступна"
            text.contains("404", true) -> "видео не найдено"
            text.contains("network", true) || text.contains("Unable to download", true) ->
                "проверьте соединение"
            else -> "попробуйте другую ссылку"
        }
    }

    private val illegalChars = Regex("[/\\\\:*?\"<>|]")
}
