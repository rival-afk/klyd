/*
 * Copyright (c) 2026 Klyd Project
 * AccountManager.kt is part of Klyd.
 */

package org.rivalafk.klyd.account

import android.content.Context
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONObject
import timber.log.Timber as L

/** Optional rival account, backed by auth.rival-afk.com's web session API. */
object AccountManager {
    const val AUTH_BASE = "https://auth.rival-afk.com"

    data class User(val name: String, val cookie: String)

    private const val PREFS = "klyd_account"
    private const val KEY_COOKIE = "cookie"
    private const val KEY_NAME = "name"

    private var appContext: Context? = null
    private val _user = MutableStateFlow<User?>(null)
    val user: StateFlow<User?> = _user.asStateFlow()

    fun init(context: Context) {
        appContext = context.applicationContext
        val ctx = appContext ?: return
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val cookie = prefs.getString(KEY_COOKIE, null)
        val name = prefs.getString(KEY_NAME, null)
        if (!cookie.isNullOrBlank() && !name.isNullOrBlank()) {
            _user.value = User(name, cookie)
        }
    }

    /** Returns the signed-in user, or null with an error message. */
    suspend fun login(username: String, password: String): Result<User> =
        withContext(Dispatchers.IO) {
            try {
                val body =
                    JSONObject()
                        .put("username", username.trim().lowercase())
                        .put("password", password)
                        .toString()
                val cookie = post("$AUTH_BASE/v1/web/passlogin", body)
                if (cookie.isNullOrBlank()) {
                    return@withContext Result.failure(IOException("Не удалось войти"))
                }
                val me = get("$AUTH_BASE/v1/web/me", cookie)
                val json = JSONObject(me)
                val name =
                    listOf("username", "user", "login", "name")
                        .firstNotNullOfOrNull { json.optString(it).takeIf { v -> v.isNotBlank() } }
                        ?: username.trim().lowercase()
                val result = User(name, cookie)
                save(result)
                _user.value = result
                Result.success(result)
            } catch (e: Exception) {
                L.e(e, "rival account login failed")
                Result.failure(e)
            }
        }

    fun logout() {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_COOKIE)
            .remove(KEY_NAME)
            .apply()
        _user.value = null
    }

    suspend fun refresh() {
        val current = _user.value ?: return
        withContext(Dispatchers.IO) {
            try {
                val json = JSONObject(get("$AUTH_BASE/v1/web/me", current.cookie))
                val name =
                    listOf("username", "user", "login", "name")
                        .firstNotNullOfOrNull { json.optString(it).takeIf { v -> v.isNotBlank() } }
                        ?: current.name
                _user.update { User(name, current.cookie) }
            } catch (_: Exception) {
                // Keep the cached account when the auth service is unreachable.
            }
        }
    }

    private fun save(user: User) {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_COOKIE, user.cookie)
            .putString(KEY_NAME, user.name)
            .apply()
    }

    private fun post(url: String, body: String): String? {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        connection.doOutput = true
        try {
            connection.outputStream.use { it.write(body.toByteArray()) }
            if (connection.responseCode !in 200..299) return null
            return connection.headerFields["Set-Cookie"]
                ?.joinToString("; ") { it.substringBefore(";") }
                ?.ifBlank { null }
        } finally {
            connection.disconnect()
        }
    }

    private fun get(url: String, cookie: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        connection.setRequestProperty("Cookie", cookie)
        try {
            if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}")
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    fun encode(value: String) = URLEncoder.encode(value, "UTF-8")!!
}
