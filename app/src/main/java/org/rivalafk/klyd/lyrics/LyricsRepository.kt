/*
 * Copyright (c) 2026 Klyd Project
 * LyricsRepository.kt is part of Klyd.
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

package org.rivalafk.klyd.lyrics

import android.text.Html
import java.net.URLEncoder
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber as L

/** A single lyric line. [startMs] is null for unsynchronized (plain text) lyrics. */
data class LyricLine(val startMs: Long?, val text: String)

/** Lyrics returned by [LyricsRepository], including where they came from. */
data class LyricsResult(
    val source: String,
    val synced: Boolean,
    val lines: List<LyricLine>,
) {
    val plainText: String
        get() = lines.joinToString("\n") { it.text }
}

/**
 * Fetches lyrics from LRCLIB first (it has real LRC timings) and falls back to Genius for plain
 * text. Both services are public and need no API key.
 */
object LyricsRepository {
    private const val USER_AGENT = "Klyd/1.4 (https://github.com/rival-afk/klyd)"
    private val client =
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
    private val cache = Collections.synchronizedMap(HashMap<String, LyricsResult?>())

    suspend fun fetch(
        title: String,
        artist: String,
        durationMs: Long,
    ): LyricsResult? =
        withContext(Dispatchers.IO) {
            val key = cacheKey(title, artist, durationMs)
            if (cache.containsKey(key)) {
                return@withContext cache[key]
            }
            val result =
                fetchLrclib(title, artist, durationMs)
                    ?: fetchGenius(title, artist)
                    ?: fetchLyricsOvh(title, artist)
            if (result != null) cache[key] = result else cache.remove(key)
            result
        }

    fun invalidate(
        title: String,
        artist: String,
        durationMs: Long,
    ) {
        cache.remove(cacheKey(title, artist, durationMs))
    }

    /** The lyrics that are already cached for this track, or null if none were found. */
    fun cached(
        title: String,
        artist: String,
        durationMs: Long,
    ): LyricsResult? = cache[cacheKey(title, artist, durationMs)]

    /** Whether [fetch] would resolve immediately, including a cached "not found" result. */
    fun isCached(
        title: String,
        artist: String,
        durationMs: Long,
    ): Boolean = cache.containsKey(cacheKey(title, artist, durationMs))

    private fun cacheKey(title: String, artist: String, durationMs: Long) =
        "$title\u0000$artist\u0000$durationMs"

    // --- LRCLIB ---------------------------------------------------------------------------

    private fun fetchLrclib(title: String, artist: String, durationMs: Long): LyricsResult? {
        val durationSec = (durationMs / 1000).takeIf { it > 0 }
        val searchTitle = searchableTitle(title)
        val searchArtist = primaryArtist(artist)
        val exactParams =
            buildList {
                add("track_name=${encode(title)}")
                if (searchArtist.isNotBlank()) add("artist_name=${encode(searchArtist)}")
                if (durationSec != null) add("duration=$durationSec")
            }
        val exact = getJson("https://lrclib.net/api/get?${exactParams.joinToString("&")}")

        val candidates = mutableListOf<JSONObject>()
        if (exact != null) candidates += exact
        if (candidates.none { !it.optString("syncedLyrics").isNullOrBlank() }) {
            val queries =
                buildList {
                    if (searchTitle.isNotBlank()) add("track_name=${encode(searchTitle)}")
                    if (searchArtist.isNotBlank()) add("artist_name=${encode(searchArtist)}")
                }
            val array =
                if (queries.isEmpty()) {
                    null
                } else {
                    getJsonArray("https://lrclib.net/api/search?${queries.joinToString("&")}")
                }
            if (array != null) {
                for (i in 0 until array.length()) {
                    val candidate = array.optJSONObject(i) ?: continue
                    if (candidateMatches(candidate, title)) {
                        candidates += candidate
                    }
                }
            }
        }

        val best =
            candidates
                .filter {
                    !it.optString("plainLyrics").isNullOrBlank() ||
                        !it.optString("syncedLyrics").isNullOrBlank()
                }
                .maxByOrNull { candidateScore(it, title, artist, durationSec) }
                ?: return null
        if (best.optBoolean("instrumental", false)) {
            return null
        }

        val syncedRaw = best.optString("syncedLyrics")
        if (!syncedRaw.isNullOrBlank()) {
            val parsed = parseLrc(syncedRaw)
            if (parsed.isNotEmpty()) {
                return LyricsResult("LRCLIB", true, parsed)
            }
        }
        val plainRaw = best.optString("plainLyrics")
        if (!plainRaw.isNullOrBlank()) {
            val lines = parsePlain(plainRaw)
            if (lines.isNotEmpty()) {
                return LyricsResult("LRCLIB", false, lines)
            }
        }
        return null
    }

    private fun candidateMatches(candidate: JSONObject, title: String): Boolean {
        val wantedTitle = normalize(searchableTitle(title))
        if (wantedTitle.isEmpty()) return true
        val candidateTitle = normalize(candidate.optString("trackName"))
        return candidateTitle.isNotEmpty() &&
            (candidateTitle.contains(wantedTitle) || wantedTitle.contains(candidateTitle))
    }

    private fun candidateScore(
        candidate: JSONObject,
        title: String,
        artist: String,
        durationSec: Long?,
    ): Int {
        var score = 0
        if (!candidate.optString("syncedLyrics").isNullOrBlank()) score += 100
        val candidateTitle = normalize(candidate.optString("trackName"))
        val candidateArtist = normalize(candidate.optString("artistName"))
        val wantedTitle = normalize(searchableTitle(title))
        val wantedArtist = normalize(primaryArtist(artist))
        if (candidateTitle == wantedTitle) score += 40
        else if (candidateTitle.contains(wantedTitle) || wantedTitle.contains(candidateTitle)) {
            score += 20
        }
        if (candidateArtist == wantedArtist) score += 30
        else if (candidateArtist.contains(wantedArtist) || wantedArtist.contains(candidateArtist)) {
            score += 15
        }
        val candidateDuration = candidate.optDouble("duration", -1.0)
        if (durationSec != null && candidateDuration > 0) {
            val diff = abs(candidateDuration - durationSec)
            score += when {
                diff <= 2 -> 30
                diff <= 5 -> 20
                diff <= 10 -> 10
                diff <= 30 -> 3
                else -> 0
            }
        }
        return score
    }

    // --- Genius ---------------------------------------------------------------------------

    private fun fetchGenius(title: String, artist: String): LyricsResult? {
        val queryTitle = searchableTitle(title)
        val queryArtist = primaryArtist(artist)
        val query = encode(if (queryArtist.isBlank()) queryTitle else "$queryTitle $queryArtist")
        val search = getJson("https://genius.com/api/search/multi?q=$query") ?: return null
        val sections = search.optJSONObject("response")?.optJSONArray("sections") ?: return null

        var bestUrl: String? = null
        var bestScore = Int.MIN_VALUE
        for (i in 0 until sections.length()) {
            val section = sections.optJSONObject(i) ?: continue
            val sectionType = section.optString("type")
            if (sectionType != "song" && sectionType != "top_hit") continue
            val hits = section.optJSONArray("hits") ?: continue
            for (j in 0 until hits.length()) {
                val result = hits.optJSONObject(j)?.optJSONObject("result") ?: continue
                val url = result.optString("url")
                if (url.isBlank()) continue
                val score = geniusScore(result, title, artist)
                if (score > bestScore) {
                    bestScore = score
                    bestUrl = url
                }
            }
        }
        val url = bestUrl ?: return null
        if (bestScore <= 0) return null
        val html = getText(url) ?: return null
        val lyrics = extractGeniusLyrics(html) ?: return null
        val lines = parsePlain(lyrics)
        if (lines.isEmpty()) return null
        return LyricsResult("Genius", false, lines)
    }

    /**
     * Last-resort plain-text provider. It is not synchronized, but it keeps lyric search useful
     * for tracks that LRCLIB does not index and that Genius cannot serve.
     */
    private fun fetchLyricsOvh(title: String, artist: String): LyricsResult? {
        val song = searchableTitle(title)
        val singer = primaryArtist(artist)
        if (song.isBlank() || singer.isBlank()) return null
        val json = getJson("https://api.lyrics.ovh/v1/${encode(singer)}/${encode(song)}") ?: return null
        val raw = json.optString("lyrics")
        if (raw.isBlank()) return null
        val lines = parsePlain(raw)
        if (lines.isEmpty()) return null
        return LyricsResult("Lyrics.ovh", false, lines)
    }

    private fun geniusScore(result: JSONObject, title: String, artist: String): Int {
        var score = 0
        val resultTitle = normalize(result.optString("title"))
        val resultArtist = normalize(result.optString("artist_names"))
        val wantedTitle = normalize(searchableTitle(title))
        val wantedArtist = normalize(primaryArtist(artist))
        if (resultTitle == wantedTitle) score += 40
        else if (resultTitle.contains(wantedTitle) || wantedTitle.contains(resultTitle)) score += 20
        if (resultArtist.contains(wantedArtist) || wantedArtist.contains(resultArtist)) score += 30
        if (result.optString("url").contains("/lyrics/")) score += 5
        return score
    }

    private fun extractGeniusLyrics(html: String): String? {
        val marker = "data-lyrics-container=\"true\""
        val pieces = mutableListOf<String>()
        var searchFrom = 0
        while (true) {
            val markerIndex = html.indexOf(marker, searchFrom)
            if (markerIndex < 0) break
            val contentStart = html.indexOf('>', markerIndex) + 1
            if (contentStart <= 0) break
            val contentEnd = findDivEnd(html, contentStart)
            if (contentEnd < 0) break
            pieces += html.substring(contentStart, contentEnd)
            searchFrom = contentEnd + 6
        }
        if (pieces.isEmpty()) return null
        val withBreaks =
            pieces
                .joinToString("\n")
                .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
                .replace(Regex("</p\\s*>", RegexOption.IGNORE_CASE), "\n")
                .replace(Regex("<[^>]+>"), "")
        val text = Html.fromHtml(withBreaks, Html.FROM_HTML_MODE_LEGACY).toString()
        return text.lines().joinToString("\n") { it.trim() }.trim()
    }

    /** Finds the matching `</div>` for a container whose content starts at [start]. */
    private fun findDivEnd(html: String, start: Int): Int {
        var depth = 1
        var index = start
        while (index < html.length) {
            val open = html.indexOf("<div", index)
            val close = html.indexOf("</div>", index)
            if (close < 0) return -1
            if (open in 0 until close) {
                depth++
                index = open + 4
            } else {
                depth--
                if (depth == 0) return close
                index = close + 6
            }
        }
        return -1
    }

    // --- Parsing --------------------------------------------------------------------------

    private val lrcTime = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")

    private fun parseLrc(raw: String): List<LyricLine> {
        val lines = mutableListOf<LyricLine>()
        for (rawLine in raw.lineSequence()) {
            val matches = lrcTime.findAll(rawLine).toList()
            if (matches.isEmpty()) continue
            val text = rawLine.substring(matches.last().range.last + 1).trim()
            if (text.isEmpty()) continue
            for (match in matches) {
                val minutes = match.groupValues[1].toLongOrNull() ?: continue
                val seconds = match.groupValues[2].toLongOrNull() ?: continue
                val fractionRaw = match.groupValues[3]
                val fraction =
                    if (fractionRaw.isEmpty()) {
                        0L
                    } else {
                        when (fractionRaw.length) {
                            1 -> fractionRaw.toLong() * 100
                            2 -> fractionRaw.toLong() * 10
                            else -> fractionRaw.take(3).toLong()
                        }
                    }
                lines +=
                    LyricLine(
                        startMs = minutes * 60_000L + seconds * 1_000L + fraction,
                        text = text,
                    )
            }
        }
        return lines.sortedBy { it.startMs ?: Long.MAX_VALUE }
    }

    private fun parsePlain(raw: String): List<LyricLine> =
        raw.lines()
            .map(String::trim)
            .filter { it.isNotEmpty() }
            .map { LyricLine(null, it) }

    /** A search-friendly title: strips bracketed suffixes such as "(sped up)" or export tags. */
    private fun searchableTitle(title: String): String {
        val cleaned = cleanTitle(title)
        val withoutBrackets =
            cleaned.replace(Regex("""\s*[\(\[][^)\]]*[)\)]"""), " ").trim()
        return withoutBrackets.ifBlank { cleaned }
    }

    /** Artist name used for text search; never an Android placeholder. */
    private fun primaryArtist(artist: String): String {
        val first =
            artist
                .substringBefore(',')
                .substringBefore('&')
                .split(Regex("(?i)\\s+(feat|ft)\\b"), limit = 2)
                .firstOrNull()
                .orEmpty()
                .trim()
        return first.takeUnless { it.isBlank() || it.equals("<unknown>", true) }.orEmpty()
    }

    private fun cleanTitle(title: String): String =
        title
            .replace(Regex("""\s*[\(\[](feat|ft|with)\.[^)\]]*[\)\]]""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*[\(\[](official|lyrics?|audio|video|remaster(ed)?)[^)\]]*[\)\]]""", RegexOption.IGNORE_CASE), "")
            .trim()

    private fun normalize(value: String): String =
        value
            .lowercase()
            .replace(Regex("""[^\p{L}\p{N}]+"""), " ")
            .trim()

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun getJson(url: String): JSONObject? = execute(url)?.let { runCatching { JSONObject(it) }.getOrNull() }

    private fun getJsonArray(url: String): JSONArray? =
        execute(url)?.let { runCatching { JSONArray(it) }.getOrNull() }

    private fun getText(url: String): String? = execute(url)

    private fun execute(url: String): String? {
        val request =
            Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json, text/html;q=0.9, */*;q=0.8")
                .build()
        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    L.d("Lyrics request failed: ${response.code} $url")
                    return null
                }
                response.body?.string()
            }
        } catch (e: Exception) {
            L.w(e, "Lyrics request failed: $url")
            null
        }
    }
}
