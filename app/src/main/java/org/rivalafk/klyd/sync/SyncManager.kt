/*
 * Copyright (c) 2026 Klyd Project
 * SyncManager.kt is part of Klyd.
 *
 * The sync relay on the VPS forwards presence and sync frames between devices of the same
 * account in memory. Library manifests and audio bytes pass through the relay but are never
 * stored there. Audio bytes are sent as WebSocket binary frames over the same connection.
 */

package org.rivalafk.klyd.sync

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber as L

/** Library synchronisation relayed through the VPS without server-side storage. */
object SyncManager {
    private const val SIGNAL_URL = "wss://nolejje.rival-afk.com:8443/klyd/ws"
    private const val PREFS = "klyd_sync"
    private const val CHUNK_SIZE = 8192
    private const val MAX_SEND_QUEUE_BYTES = 1L * 1024 * 1024
    private const val MAX_INCOMING_BYTES = 256L * 1024 * 1024
    private const val RECONNECT_MIN_MS = 2_000L
    private const val RECONNECT_MAX_MS = 60_000L

    data class Peer(val id: String, val name: String, val state: JSONObject)
    data class State(
        val message: String = "Не подключено",
        val peers: List<Peer> = emptyList(),
        val active: Boolean = false,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val client: OkHttpClient =
        OkHttpClient.Builder()
            .retryOnConnectionFailure(true)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()

    private var appContext: Context? = null
    private var deviceId: String = ""
    private var deviceName: String = "Klyd"
    private var stateProvider: (() -> JSONObject)? = null
    @Volatile private var localState: JSONObject = JSONObject()

    @Volatile private var sessionCookie: String = ""
    @Volatile private var authFailed: Boolean = false
    @Volatile private var socket: WebSocket? = null
    @Volatile private var connected: Boolean = false

    @Volatile private var userInitiated = false
    @Volatile private var outgoingStarted = false
    @Volatile private var sendingFiles = false
    @Volatile private var targetId: String = ""

    @Volatile private var incomingName: String = ""
    @Volatile private var incomingPlaylist: String = ""
    @Volatile private var incomingBytes: MutableList<ByteArray>? = null
    @Volatile private var incomingSize: Long = 0

    private val requestedNames: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile private var pendingWrites: Job? = null
    private var reconnectJob: Job? = null
    private var reconnectDelay = RECONNECT_MIN_MS

    fun init(context: Context) {
        if (appContext != null) return
        appContext = context.applicationContext
        val ctx = appContext!!
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        deviceId =
            prefs.getString("deviceId", null)
                ?: UUID.randomUUID().toString().also {
                    prefs.edit().putString("deviceId", it).apply()
                }
        deviceName = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".take(80)
    }

    /** Supplies a freshly built `{updatedAt, files}` snapshot from the local library. */
    fun setLibraryStateProvider(provider: () -> JSONObject) {
        stateProvider = provider
    }

    /**
     * Keep a passive relay connection for the signed-in account. Pass null when logged out.
     * Passive connections never start a sync on their own; they only answer a peer request.
     */
    fun setSession(cookie: String?) {
        if (cookie.isNullOrBlank()) {
            stop()
            return
        }
        synchronized(this) {
            if (cookie == sessionCookie && !authFailed) {
                val waiting = socket != null || reconnectJob?.isActive == true
                if (waiting) {
                    if (connected) scope.launch { publishState() }
                    return
                }
            }
            sessionCookie = cookie
            authFailed = false
            reconnectJob?.cancel()
            reconnectJob = null
            reconnectDelay = RECONNECT_MIN_MS
            socket?.cancel()
            socket = null
            connected = false
            userInitiated = false
            resetTransfer()
            _state.update { it.copy(message = "Подключение…", active = false) }
        }
        ensureConnected()
    }

    fun stop() {
        synchronized(this) {
            sessionCookie = ""
            authFailed = false
            reconnectJob?.cancel()
            reconnectJob = null
            socket?.cancel()
            socket = null
            connected = false
            userInitiated = false
            resetTransfer()
        }
        _state.value = State()
    }

    /** User pressed "Synchronize": refresh presence and talk to the newest online peer. */
    fun requestSync() {
        if (sessionCookie.isBlank()) {
            _state.update { it.copy(message = "Войдите в аккаунт", active = false) }
            return
        }
        if (authFailed) {
            _state.update { it.copy(message = "Требуется вход", active = false) }
            return
        }
        userInitiated = true
        outgoingStarted = false
        sendingFiles = false
        targetId = ""
        requestedNames.clear()
        resetIncoming()
        _state.update { it.copy(message = "Поиск устройств…", active = true) }
        val ws = socket
        if (connected && ws != null) {
            scope.launch {
                val st = currentLocalState()
                localState = st
                sendState(ws, st)
            }
        } else {
            ensureConnected()
        }
    }

    /** Called after the library or its playlists changed, so peers see the new revision. */
    fun onLibraryChanged() {
        scope.launch {
            val st = currentLocalState()
            localState = st
            val ws = socket
            if (connected && ws != null) {
                sendState(ws, st)
            }
        }
    }

    @Synchronized
    private fun ensureConnected() {
        val cookie = sessionCookie
        if (cookie.isBlank() || authFailed || socket != null || appContext == null) return
        val request =
            Request.Builder()
                .url("$SIGNAL_URL?deviceId=${encode(deviceId)}&name=${encode(deviceName)}")
                .header("Cookie", cookie)
                .build()
        socket =
            client.newWebSocket(
                request,
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        synchronized(this@SyncManager) {
                            if (socket !== webSocket) return
                            connected = true
                            authFailed = false
                            reconnectDelay = RECONNECT_MIN_MS
                        }
                        L.d("Klyd sync relay connected")
                        scope.launch {
                            if (socket !== webSocket) return@launch
                            val st = currentLocalState()
                            localState = st
                            // Also covers requestSync() pressed while the socket was connecting.
                            sendState(webSocket, st)
                        }
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (socket !== webSocket) return
                        try {
                            handleMessage(JSONObject(text))
                        } catch (e: Exception) {
                            L.e(e, "Bad sync message")
                        }
                    }

                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                        if (socket !== webSocket) return
                        handleBinary(bytes.toByteArray())
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason)
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        if (socket !== webSocket) return
                        handleDisconnect(code == 4001)
                        if (code == 4001) authFailed = true
                        if (_state.value.active) {
                            _state.update {
                                it.copy(
                                    message =
                                        if (code == 4001) "Требуется вход"
                                        else "Синхронизация остановлена",
                                    active = false,
                                )
                            }
                        }
                        if (code != 4001) scheduleReconnect()
                    }

                    override fun onFailure(
                        webSocket: WebSocket,
                        t: Throwable,
                        response: Response?,
                    ) {
                        if (socket !== webSocket) return
                        L.e(t, "Sync relay failed")
                        handleDisconnect(false)
                        if (_state.value.active) {
                            _state.update {
                                it.copy(message = "Синхронизация недоступна", active = false)
                            }
                        }
                        scheduleReconnect()
                    }
                },
            )
    }

    private fun handleDisconnect(authError: Boolean) {
        synchronized(this) {
            socket = null
            connected = false
            userInitiated = false
            if (authError) authFailed = true
            resetTransfer()
        }
    }

    private fun scheduleReconnect() {
        if (sessionCookie.isBlank() || authFailed) return
        synchronized(this) {
            if (reconnectJob?.isActive == true) return
            val delayMs = reconnectDelay
            reconnectDelay = (reconnectDelay * 2).coerceAtMost(RECONNECT_MAX_MS)
            reconnectJob =
                scope.launch {
                    delay(delayMs)
                    if (sessionCookie.isNotBlank() && !authFailed && socket == null) {
                        ensureConnected()
                    }
                }
        }
    }

    private fun publishState() {
        val st = currentLocalState()
        localState = st
        val ws = socket ?: return
        if (connected) sendState(ws, st)
    }

    private fun sendState(webSocket: WebSocket, st: JSONObject) {
        // Presence only carries the revision timestamp; the manifest is sent after a peer responds.
        val presence = JSONObject().put("updatedAt", st.optLong("updatedAt", 0))
        val message = JSONObject().put("type", "state").put("state", presence)
        if (!webSocket.send(message.toString())) {
            L.w("Sync: failed to send state")
        }
    }

    private fun handleMessage(message: JSONObject) {
        when (message.optString("type")) {
            "peers" -> handlePeers(message)
            "sync-request" -> handleSyncRequest(message)
            "manifest" -> handleManifest(message)
            "request" -> handleRequest(message)
            "file-start" -> handleFileStart(message)
            "file-end" -> handleFileEnd(message)
            "sync-done" -> handleSyncDone(message)
            "sync-error" -> handleError(message)
            "error" -> handleError(message)
        }
    }

    private fun handlePeers(message: JSONObject) {
        val peers = mutableListOf<Peer>()
        val array = message.optJSONArray("peers") ?: JSONArray()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optString("deviceId")
            if (id.isBlank() || id == deviceId) continue
            peers.add(
                Peer(
                    id,
                    obj.optString("name", "Устройство"),
                    obj.optJSONObject("state") ?: JSONObject(),
                ),
            )
        }
        _state.update { it.copy(peers = peers) }
        if (!userInitiated) return
        if (peers.isEmpty()) {
            userInitiated = false
            _state.update { it.copy(message = "Других устройств нет", active = false) }
            return
        }
        val newest = peers.maxByOrNull { it.state.optLong("updatedAt", 0) } ?: return
        val mine = localState.optLong("updatedAt", 0)
        val theirs = newest.state.optLong("updatedAt", 0)
        userInitiated = false
        if (mine == theirs) {
            _state.update { it.copy(message = "Библиотеки одинаковы", active = false) }
            return
        }
        targetId = newest.id
        if (mine > theirs) {
            startOutgoing(newest.id)
        } else {
            _state.update { it.copy(message = "Запрашиваю изменения…", active = true) }
            sendJson(JSONObject().put("type", "sync-request").put("target", newest.id))
        }
    }

    private fun handleSyncRequest(message: JSONObject) {
        val from = message.optString("from")
        if (from.isBlank()) return
        if (outgoingStarted && targetId == from) return
        startOutgoing(from)
    }

    private fun startOutgoing(target: String) {
        if (outgoingStarted && targetId == target) return
        targetId = target
        outgoingStarted = true
        sendingFiles = false
        requestedNames.clear()
        resetIncoming()
        _state.update { it.copy(message = "Передаю изменения…", active = true) }
        scope.launch {
            val st = currentLocalState()
            localState = st
            val files = st.optJSONArray("files") ?: JSONArray()
            val outgoing = JSONArray()
            for (i in 0 until files.length()) {
                val file = files.optJSONObject(i) ?: continue
                outgoing.put(
                    JSONObject()
                        .put("name", file.optString("name"))
                        .put("playlist", file.optString("playlist", "Music")),
                )
            }
            val manifest =
                JSONObject().put("type", "manifest").put("target", target).put("files", outgoing)
            if (!sendJson(manifest)) {
                _state.update { it.copy(message = "Синхронизация недоступна", active = false) }
                outgoingStarted = false
                targetId = ""
            }
        }
    }

    private fun handleManifest(message: JSONObject) {
        val from = message.optString("from")
        if (from.isBlank()) return
        targetId = from
        outgoingStarted = false
        _state.update { it.copy(message = "Получаю изменения…", active = true) }
        val local = currentLocalState()
        localState = local
        val mine = HashSet<String>()
        val localFiles = local.optJSONArray("files") ?: JSONArray()
        for (i in 0 until localFiles.length()) {
            val file = localFiles.optJSONObject(i) ?: continue
            mine.add(file.optString("name"))
        }
        val wanted = JSONArray()
        val remote = message.optJSONArray("files") ?: JSONArray()
        for (i in 0 until remote.length()) {
            val file = remote.optJSONObject(i) ?: continue
            val name = file.optString("name")
            if (name.isBlank() || name in mine || !requestedNames.add(name)) continue
            wanted.put(
                JSONObject()
                    .put("name", name)
                    .put("playlist", file.optString("playlist", "Music")),
            )
        }
        val request =
            JSONObject().put("type", "request").put("target", from).put("files", wanted)
        if (!sendJson(request)) {
            _state.update { it.copy(message = "Синхронизация недоступна", active = false) }
            targetId = ""
        }
    }

    private fun handleRequest(message: JSONObject) {
        val from = message.optString("from")
        if (from.isBlank()) return
        if (targetId.isNotBlank() && targetId != from) return
        if (sendingFiles) return
        targetId = from
        sendingFiles = true
        outgoingStarted = true
        val files = message.optJSONArray("files") ?: JSONArray()
        _state.update { it.copy(message = "Передаю файлы…", active = true) }
        scope.launch {
            var ok = true
            try {
                sendFiles(from, files)
            } catch (e: Exception) {
                L.e(e, "Sync send failed")
                ok = false
            }
            if (ok) {
                sendJson(messageOf("sync-done", from))
                _state.update { it.copy(message = "Готово", active = false) }
            } else {
                sendJson(
                    JSONObject()
                        .put("type", "sync-error")
                        .put("target", from)
                        .put("message", "send failed"),
                )
                _state.update { it.copy(message = "Ошибка синхронизации", active = false) }
            }
            sendingFiles = false
            outgoingStarted = false
            targetId = ""
            requestedNames.clear()
        }
    }

    private suspend fun sendFiles(target: String, files: JSONArray) =
        withContext(Dispatchers.IO) {
            val ctx = appContext ?: throw IOException("no context")
            val current = currentLocalState()
            localState = current
            val byKey = HashMap<String, String>()
            val currentFiles = current.optJSONArray("files") ?: JSONArray()
            for (i in 0 until currentFiles.length()) {
                val file = currentFiles.optJSONObject(i) ?: continue
                val name = file.optString("name")
                val playlist = file.optString("playlist", "Music")
                val uri = file.optString("uri")
                if (name.isNotBlank() && uri.isNotBlank()) {
                    byKey["$playlist\u0000$name"] = uri
                }
            }
            for (i in 0 until files.length()) {
                val file = files.optJSONObject(i) ?: continue
                val name = file.optString("name")
                val playlist = file.optString("playlist", "Music")
                if (name.isBlank()) continue
                val uriString = byKey["$playlist\u0000$name"] ?: byKey["Music\u0000$name"]
                val uri =
                    uriString?.let { Uri.parse(it) }
                        ?: findMediaStoreUri(ctx, name)
                        ?: continue
                val start =
                    messageOf("file-start", target)
                        .put("name", name)
                        .put("playlist", playlist)
                if (!sendJson(start)) throw IOException("socket closed")
                ctx.contentResolver.openInputStream(uri)?.use { input ->
                    val buffer = ByteArray(CHUNK_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        if (!sendBinaryBlocking(buffer.copyOf(read))) {
                            throw IOException("socket closed")
                        }
                    }
                } ?: throw IOException("cannot open $name")
                if (!sendJson(messageOf("file-end", target))) {
                    throw IOException("socket closed")
                }
            }
        }

    private fun findMediaStoreUri(ctx: Context, name: String): Uri? =
        ctx.contentResolver
            .query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Audio.Media._ID),
                "${MediaStore.Audio.Media.DISPLAY_NAME}=?",
                arrayOf(name),
                null,
            )
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                        .buildUpon()
                        .appendEncodedPath(cursor.getLong(0).toString())
                        .build()
                } else {
                    null
                }
            }

    private fun sendBinaryBlocking(bytes: ByteArray): Boolean {
        val deadline = System.currentTimeMillis() + 120_000
        while (true) {
            val ws = socket
            if (ws == null || !connected) return false
            if (ws.queueSize() > MAX_SEND_QUEUE_BYTES) {
                if (System.currentTimeMillis() > deadline) return false
                Thread.sleep(5)
                continue
            }
            return ws.send(bytes.toByteString())
        }
    }

    private fun handleFileStart(message: JSONObject) {
        val from = message.optString("from")
        if (from.isBlank()) return
        if (targetId.isNotBlank() && targetId != from) return
        targetId = from
        incomingName = message.optString("name")
        incomingPlaylist = message.optString("playlist", "Music")
        incomingBytes = mutableListOf()
        incomingSize = 0
        _state.update { it.copy(message = "Получаю файлы…", active = true) }
    }

    private fun handleBinary(bytes: ByteArray) {
        val data = incomingBytes ?: return
        if (bytes.size < 2) return
        val length = ((bytes[0].toInt() and 0xff) shl 8) or (bytes[1].toInt() and 0xff)
        if (bytes.size < 2 + length) return
        val sender = String(bytes, 2, length, Charsets.UTF_8)
        if (targetId.isNotBlank() && sender != targetId) {
            L.w("Sync: binary from unexpected peer $sender")
            return
        }
        val payload = bytes.copyOfRange(2 + length, bytes.size)
        incomingSize += payload.size
        if (incomingSize > MAX_INCOMING_BYTES) {
            L.w("Sync: incoming file too large, dropping ${incomingName}")
            incomingBytes = null
            incomingSize = 0
            return
        }
        data.add(payload)
    }

    private fun handleFileEnd(message: JSONObject) {
        val from = message.optString("from")
        if (targetId.isNotBlank() && from.isNotBlank() && targetId != from) return
        val data = incomingBytes ?: return
        val name = incomingName
        val playlist = incomingPlaylist
        incomingBytes = null
        incomingName = ""
        incomingPlaylist = ""
        incomingSize = 0
        val previous = pendingWrites
        pendingWrites =
            scope.launch(Dispatchers.IO) {
                previous?.join()
                writeIncoming(name, playlist, data)
            }
    }

    private suspend fun writeIncoming(
        name: String,
        playlist: String,
        data: List<ByteArray>,
    ) = withContext(Dispatchers.IO) {
        val ctx = appContext ?: return@withContext
        if (name.isBlank()) return@withContext
        val safeFolder =
            playlist.replace(Regex("[/\\\\:*?\"<>|]"), "_").take(80).ifBlank { "Music" }
        val extension = name.substringAfterLast('.', "").lowercase()
        val mime =
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "audio/mpeg"
        val values =
            ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, name)
                put(MediaStore.Audio.Media.MIME_TYPE, mime)
                put(MediaStore.Audio.Media.IS_MUSIC, 1)
                put(
                    MediaStore.Audio.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_MUSIC}/$safeFolder",
                )
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
        val uri = ctx.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
        if (uri == null) {
            L.w("Sync: could not create media entry for $name")
            return@withContext
        }
        try {
            ctx.contentResolver.openOutputStream(uri)?.use { out ->
                data.forEach { out.write(it) }
            } ?: throw IOException("no output stream")
            val done = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
            ctx.contentResolver.update(uri, done, null, null)
        } catch (e: Exception) {
            L.e(e, "Sync: writing $name failed")
            ctx.contentResolver.delete(uri, null, null)
        }
    }

    private fun handleSyncDone(message: JSONObject) {
        val from = message.optString("from")
        if (targetId.isNotBlank() && from.isNotBlank() && targetId != from) return
        val pending = pendingWrites
        scope.launch(Dispatchers.IO) {
            pending?.join()
            userInitiated = false
            outgoingStarted = false
            sendingFiles = false
            targetId = ""
            requestedNames.clear()
            _state.update { it.copy(message = "Готово", active = false) }
        }
    }

    private fun handleError(message: JSONObject) {
        val from = message.optString("from")
        if (
            message.optString("type") == "sync-error" &&
                targetId.isNotBlank() &&
                from.isNotBlank() &&
                from != targetId
        ) {
            return
        }
        val text = message.optString("message")
        L.w("Sync error: $text")
        val display =
            when (text) {
                "auth required" -> "Требуется вход"
                "peer offline" -> "Устройство не в сети"
                "peer disconnected", "sender disconnected" -> "Синхронизация прервана"
                else -> text.ifBlank { "Ошибка синхронизации" }
            }
        if (_state.value.active) {
            _state.update { it.copy(message = display, active = false) }
        }
        userInitiated = false
        resetTransfer()
    }

    private fun currentLocalState(): JSONObject {
        val provider = stateProvider
        if (provider != null) {
            try {
                return provider()
            } catch (e: Exception) {
                L.e(e, "Sync state provider failed")
            }
        }
        return localState
    }

    private fun resetIncoming() {
        incomingName = ""
        incomingPlaylist = ""
        incomingBytes = null
        incomingSize = 0
    }

    private fun resetTransfer() {
        resetIncoming()
        sendingFiles = false
        outgoingStarted = false
        targetId = ""
        requestedNames.clear()
    }

    private fun messageOf(type: String, target: String) =
        JSONObject().put("type", type).put("target", target)

    private fun sendJson(message: JSONObject): Boolean {
        val ws = socket ?: return false
        if (!connected) return false
        return ws.send(message.toString())
    }

    private fun encode(value: String) = java.net.URLEncoder.encode(value, "UTF-8")
}
