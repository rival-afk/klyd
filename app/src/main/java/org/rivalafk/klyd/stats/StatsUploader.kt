/*
 * Copyright (c) 2026 Klyd Project
 * StatsUploader.kt is part of Klyd.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.rivalafk.klyd.stats

import android.content.Context
import android.os.Build
import androidx.preference.PreferenceManager
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.rivalafk.klyd.BuildConfig
import org.rivalafk.klyd.R
import org.rivalafk.klyd.music.ListeningStats
import timber.log.Timber as L

/**
 * Optional weekly anonymous listening snapshot.
 *
 * The payload contains only aggregate counts and top rows already visible in
 * the in-app statistics screen. It never contains file paths, account data or
 * raw audio. The device id is a random UUID stored in the app preferences, not
 * the Android id or a hardware serial.
 */
object StatsUploader {
    private const val ENDPOINT = "https://nolejje.rival-afk.com:8443/klyd/stats"
    private const val INTERVAL_SECONDS = 7L * 24L * 60L * 60L
    private const val KEY_DEVICE_ID = "klyd_stats_device_id"
    private const val KEY_LAST_UPLOAD = "klyd_stats_last_upload"
    private const val KEY_CONSENT_ASKED = "klyd_stats_consent_asked"

    @Volatile private var uploading = false

    fun maybeUpload(context: Context) {
        if (uploading) return
        val app = context.applicationContext
        val prefs = PreferenceManager.getDefaultSharedPreferences(app)
        if (!prefs.getBoolean(app.getString(R.string.set_key_stats_upload), false)) return
        if (!prefs.getBoolean(KEY_CONSENT_ASKED, false)) {
            prefs.edit().putBoolean(KEY_CONSENT_ASKED, true).apply()
            return
        }
        val now = System.currentTimeMillis() / 1000L
        val last = prefs.getLong(KEY_LAST_UPLOAD, 0L)
        if (last > 0L && now - last < INTERVAL_SECONDS) return

        val deviceId =
            prefs.getString(KEY_DEVICE_ID, null)
                ?: UUID.randomUUID().toString().also {
                    prefs.edit().putString(KEY_DEVICE_ID, it).apply()
                }
        val payload =
            try {
                buildPayload(app, deviceId)
            } catch (err: Exception) {
                L.w(err, "Could not build anonymous stats payload")
                return
            }

        uploading = true
        Thread({
            try {
                upload(payload)
                prefs.edit().putLong(KEY_LAST_UPLOAD, now).apply()
                L.d("Anonymous statistics uploaded")
            } catch (err: Exception) {
                L.w(err, "Anonymous statistics upload failed")
            } finally {
                uploading = false
            }
        }, "klyd-stats-upload").start()
    }

    private fun buildPayload(context: Context, deviceId: String): JSONObject {
        val entries = ListeningStats.entries()
        val now = isoNow()
        val byYear = entries.groupBy { it.year }
        val byTrack = entries.groupBy { it.uid }

        val years = JSONArray()
        var totalSeconds = 0L
        var totalPlays = 0L
        for ((year, rows) in byYear.toSortedMap()) {
            val yearSeconds = rows.sumOf { it.listenedMs } / 1000L
            val yearPlays = rows.sumOf { it.plays }
            totalSeconds += yearSeconds
            totalPlays += yearPlays

            val trackAgg = LinkedHashMap<String, JSONObject>()
            val artistAgg = LinkedHashMap<String, LongArray>()
            val playlistAgg = LinkedHashMap<String, LongArray>()
            for (row in rows) {
                val key = row.uid
                val track =
                    trackAgg.getOrPut(key) {
                        JSONObject()
                            .put("title", row.title)
                            .put("artist", row.artists)
                            .put("playlist", row.playlist)
                            .put("seconds", 0L)
                            .put("plays", 0L)
                    }
                track.put("seconds", track.getLong("seconds") + row.listenedMs / 1000L)
                track.put("plays", track.getLong("plays") + row.plays)

                val artist = row.artists.ifBlank { "Unknown" }
                val artistTotals = artistAgg.getOrPut(artist) { LongArray(2) }
                artistTotals[0] += row.listenedMs / 1000L
                artistTotals[1] += row.plays

                val playlist = row.playlist.ifBlank { "Unknown" }
                val playlistTotals = playlistAgg.getOrPut(playlist) { LongArray(2) }
                playlistTotals[0] += row.listenedMs / 1000L
                playlistTotals[1] += row.plays
            }

            val artists = JSONArray()
            artistAgg.entries
                .sortedByDescending { it.value[0] }
                .forEach { (artist, totals) ->
                    artists.put(
                        JSONObject()
                            .put("artist", artist)
                            .put("seconds", totals[0])
                            .put("plays", totals[1]),
                    )
                }
            val playlists = JSONArray()
            playlistAgg.entries
                .sortedByDescending { it.value[0] }
                .forEach { (playlist, totals) ->
                    playlists.put(
                        JSONObject()
                            .put("playlist", playlist)
                            .put("seconds", totals[0])
                            .put("plays", totals[1]),
                    )
                }

            years.put(
                JSONObject()
                    .put("year", year)
                    .put(
                        "totals",
                        JSONObject().put("seconds", yearSeconds).put("plays", yearPlays),
                    )
                    .put("tracks", JSONArray(trackAgg.values.toList()))
                    .put("artists", artists)
                    .put("playlists", playlists),
            )
        }

        val distinctTracks = byTrack.size
        val playlistNames =
            entries.map { it.playlist }.filter { it.isNotBlank() }.toSet().size
        val librarySeconds =
            byTrack.values.sumOf { rows ->
                rows.maxOfOrNull { it.durationMs }?.div(1000L) ?: 0L
            }

        return JSONObject()
            .put("type", "stats")
            .put("level", "info")
            .put("project", "klyd")
            .put("timestamp", now)
            .put("app_version", BuildConfig.VERSION_NAME)
            .put("version_code", BuildConfig.VERSION_CODE.toString())
            .put("package", BuildConfig.APPLICATION_ID)
            .put("debug", BuildConfig.DEBUG)
            .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
            .put("os", "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            .put("platform", "android")
            .put("device_id", deviceId)
            .put(
                "stats",
                JSONObject()
                    .put("generated_at", now)
                    .put("period_days", 7)
                    .put(
                        "library",
                        JSONObject()
                            .put("tracks", distinctTracks)
                            .put("playlists", playlistNames)
                            .put("total_seconds", librarySeconds)
                            .put("liked_tracks", 0)
                            .put("disliked_tracks", 0),
                    )
                    .put(
                        "all_time",
                        JSONObject()
                            .put("seconds", totalSeconds)
                            .put("plays", totalPlays)
                            .put("likes", 0)
                            .put("dislikes", 0),
                    )
                    .put("years", years),
            )
    }

    private fun upload(payload: JSONObject) {
        val client =
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build()
        val body =
            payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val request =
            Request.Builder()
                .url(ENDPOINT)
                .header("User-Agent", "Klyd/${BuildConfig.VERSION_NAME} (Android)")
                .post(body)
                .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("stats endpoint returned HTTP ${response.code}")
            }
        }
    }

    private fun isoNow(): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())
}
