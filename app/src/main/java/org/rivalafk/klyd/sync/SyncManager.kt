/*
 * Copyright (c) 2026 Klyd Project
 * SyncManager.kt is part of Klyd.
 *
 * The signalling server only relays the JSON below and WebRTC SDP/ICE. Audio bytes travel directly
 * between devices over a WebRTC DataChannel; no music is uploaded to or stored on the server.
 */

package org.rivalafk.klyd.sync

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SessionDescription
import timber.log.Timber as L

/** Device-to-device library synchronisation with server-side orchestration only. */
object SyncManager {
    private const val SIGNAL_URL = "ws://46.183.21.121:8791/ws"
    private const val PREFS = "klyd_sync"

    data class Peer(val id: String, val name: String, val state: JSONObject)
    data class State(
        val message: String = "Не подключено",
        val peers: List<Peer> = emptyList(),
        val active: Boolean = false,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var appContext: Context? = null
    private var cookie: String = ""
    private var deviceId: String = ""
    private var deviceName: String = "Klyd"
    private var localState: JSONObject = JSONObject()
    private var socket: WebSocket? = null
    private var factory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var dataChannel: DataChannel? = null
    private var targetId: String = ""
    private var initiator = false
    private var pendingIce = mutableListOf<IceCandidate>()

    fun init(context: Context) {
        if (appContext != null) return
        appContext = context.applicationContext
        val ctx = appContext!!
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        deviceId = prefs.getString("deviceId", null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString("deviceId", it).apply()
        }
        deviceName = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".take(80)
    }

    /** Connect, discover peers and start synchronisation with the most recent device. */
    fun start(authCookie: String, libraryState: JSONObject) {
        init(appContext ?: return)
        cookie = authCookie
        localState = libraryState
        shutdownPeer()
        _state.update { it.copy(message = "Поиск устройств…", active = true) }
        val request =
            Request.Builder()
                .url(
                    "$SIGNAL_URL?deviceId=${encode(deviceId)}&name=${encode(deviceName)}" +
                        "&state=${encode(libraryState.toString())}",
                )
                .header("Cookie", authCookie)
                .build()
        socket?.cancel()
        socket =
            OkHttpClient.Builder()
                .retryOnConnectionFailure(true)
                .build()
                .newWebSocket(
                    request,
                    object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            L.d("Klyd sync signalling connected")
                        }

                        override fun onMessage(webSocket: WebSocket, text: String) {
                            try {
                                handleMessage(JSONObject(text))
                            } catch (e: Exception) {
                                L.e(e, "Bad sync signal")
                            }
                        }

                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            L.e(t, "Sync signalling failed")
                            _state.update {
                                it.copy(message = "Синхронизация недоступна", active = false)
                            }
                        }

                        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                            _state.update { it.copy(active = false) }
                        }
                    },
                )
    }

    fun stop() {
        socket?.cancel()
        socket = null
        shutdownPeer()
        _state.update { State() }
    }

    private fun handleMessage(message: JSONObject) {
        when (message.optString("type")) {
            "peers" -> {
                val peers = mutableListOf<Peer>()
                val array = message.optJSONArray("peers") ?: JSONArray()
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    val id = obj.optString("deviceId")
                    if (id == deviceId) continue
                    peers.add(Peer(id, obj.optString("name", "Устройство"), obj.optJSONObject("state") ?: JSONObject()))
                }
                _state.update { it.copy(peers = peers) }
                if (peers.isEmpty()) {
                    _state.update { it.copy(message = "Других устройств нет", active = false) }
                    return
                }
                val newest = peers.maxByOrNull { it.state.optLong("updatedAt", 0) } ?: return
                val mine = localState.optLong("updatedAt", 0)
                val theirs = newest.state.optLong("updatedAt", 0)
                if (mine == theirs) {
                    _state.update { it.copy(message = "Библиотеки одинаковы", active = false) }
                    return
                }
                targetId = newest.id
                if (mine > theirs) {
                    initiator = true
                    _state.update { it.copy(message = "Передаю изменения…", active = true) }
                    createOffer()
                } else {
                    initiator = false
                    _state.update { it.copy(message = "Запрашиваю изменения…", active = true) }
                    send(messageOf("sync-request", newest.id))
                }
            }
            "sync-request" -> {
                val from = message.optString("from")
                if (from.isBlank()) return
                targetId = from
                initiator = true
                _state.update { it.copy(message = "Передаю изменения…", active = true) }
                createOffer()
            }
            "offer" -> handleOffer(message)
            "answer" -> {
                val sdp = message.optString("sdp")
                if (sdp.isBlank()) return
                peerConnection?.setRemoteDescription(
                    object : SimpleSdpObserver() {
                        override fun onSetSuccess() {
                            pendingIce.forEach { peerConnection?.addIceCandidate(it) }
                            pendingIce.clear()
                        }
                    },
                    SessionDescription(SessionDescription.Type.ANSWER, sdp),
                )
            }
            "ice" -> {
                val candidate =
                    IceCandidate(
                        message.optString("sdpMid", ""),
                        message.optInt("sdpMLineIndex", 0),
                        message.optString("candidate"),
                    )
                if (peerConnection?.remoteDescription == null) pendingIce.add(candidate)
                else peerConnection?.addIceCandidate(candidate)
            }
        }
    }

    private fun ensureFactory() {
        if (factory != null) return
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(appContext!!).createInitializationOptions(),
        )
        factory = PeerConnectionFactory.builder().createPeerConnectionFactory()
    }

    private fun createPeerConnection(): PeerConnection? {
        ensureFactory()
        shutdownPeer()
        val servers =
            listOf(
                PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
            )
        val pc =
            factory?.createPeerConnection(
                servers,
                object : PeerConnection.Observer {
                    override fun onSignalingChange(state: PeerConnection.SignalingState?) = Unit
                    override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                        if (state == PeerConnection.IceConnectionState.DISCONNECTED ||
                            state == PeerConnection.IceConnectionState.FAILED
                        ) {
                            shutdownPeer()
                        }
                    }
                    override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
                    override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) = Unit
                    override fun onIceCandidate(candidate: IceCandidate) {
                        val msg = messageOf("ice", targetId)
                        msg.put("sdpMid", candidate.sdpMid)
                        msg.put("sdpMLineIndex", candidate.sdpMLineIndex)
                        msg.put("candidate", candidate.sdp)
                        send(msg)
                    }
                    override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
                    override fun onAddStream(stream: org.webrtc.MediaStream?) = Unit
                    override fun onRemoveStream(stream: org.webrtc.MediaStream?) = Unit
                    override fun onDataChannel(channel: DataChannel) {
                        dataChannel = channel
                        channel.registerObserver(channelObserver)
                    }
                    override fun onRenegotiationNeeded() = Unit
                    override fun onAddTrack(receiver: org.webrtc.RtpReceiver?, streams: Array<out org.webrtc.MediaStream>?) = Unit
                },
            )
        peerConnection = pc
        return pc
    }

    private fun createOffer() {
        val pc = createPeerConnection() ?: return
        val channel = pc.createDataChannel("klyd", DataChannel.Init())!!
        dataChannel = channel
        channel.registerObserver(channelObserver)
        pc.createOffer(
            object : SimpleSdpObserver() {
                override fun onCreateSuccess(sdp: SessionDescription) {
                    pc.setLocalDescription(object : SimpleSdpObserver() {}, sdp)
                    val msg = messageOf("offer", targetId)
                    msg.put("sdp", sdp.description)
                    send(msg)
                }
            },
            MediaConstraints(),
        )
    }

    private fun handleOffer(message: JSONObject) {
        val sdp = message.optString("sdp")
        if (sdp.isBlank()) return
        targetId = message.optString("from")
        val pc = createPeerConnection() ?: return
        pc.setRemoteDescription(
            object : SimpleSdpObserver() {
                override fun onSetSuccess() {
                    pendingIce.forEach { pc.addIceCandidate(it) }
                    pendingIce.clear()
                    pc.createAnswer(
                        object : SimpleSdpObserver() {
                            override fun onCreateSuccess(answer: SessionDescription) {
                                pc.setLocalDescription(object : SimpleSdpObserver() {}, answer)
                                val msg = messageOf("answer", targetId)
                                msg.put("sdp", answer.description)
                                send(msg)
                            }
                        },
                        MediaConstraints(),
                    )
                }
            },
            SessionDescription(SessionDescription.Type.OFFER, sdp),
        )
    }

    private val channelObserver =
        object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) = Unit
            override fun onStateChange() {
                if (dataChannel?.state() != DataChannel.State.OPEN) return
                if (initiator) {
                    val msg = JSONObject().put("type", "manifest")
                    val files = localState.optJSONArray("files") ?: JSONArray()
                    msg.put("files", files)
                    sendText(msg.toString())
                }
            }
            override fun onMessage(buffer: DataChannel.Buffer) {
                val bytes = ByteArray(buffer.data.remaining())
                buffer.data.get(bytes)
                handleData(bytes)
            }
        }

    private fun handleData(bytes: ByteArray) {
        val text = String(bytes, Charsets.UTF_8)
        if (text.startsWith("{")) {
            val json = try { JSONObject(text) } catch (_: Exception) { return }
            when (json.optString("type")) {
                "manifest" -> {
                    val mine = HashSet<String>()
                    val localFiles = localState.optJSONArray("files") ?: JSONArray()
                    for (i in 0 until localFiles.length()) {
                        mine.add(localFiles.getJSONObject(i).optString("name"))
                    }
                    val wanted = JSONArray()
                    val remote = json.optJSONArray("files") ?: JSONArray()
                    for (i in 0 until remote.length()) {
                        val file = remote.getJSONObject(i)
                        if (file.optString("name") !in mine) wanted.put(file)
                    }
                    val request = JSONObject().put("type", "request").put("files", wanted)
                    sendText(request.toString())
                }
                "request" -> scope.launch { sendFiles(json.optJSONArray("files") ?: JSONArray()) }
                "file-start" -> {
                    incomingName = json.optString("name")
                    incomingPlaylist = json.optString("playlist")
                    incomingBytes = mutableListOf()
                }
                "file-end" -> scope.launch { finishIncoming() }
            }
        } else if (incomingBytes != null) {
            incomingBytes!!.add(bytes)
        }
    }

    private var incomingName: String = ""
    private var incomingPlaylist: String = ""
    private var incomingBytes: MutableList<ByteArray>? = null

    private suspend fun sendFiles(files: JSONArray) = withContext(Dispatchers.IO) {
        val ctx = appContext ?: return@withContext
        for (i in 0 until files.length()) {
            val file = files.getJSONObject(i)
            val name = file.optString("name")
            val playlist = file.optString("playlist")
            val uri =
                ctx.contentResolver.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Audio.Media._ID),
                    "${MediaStore.Audio.Media.DISPLAY_NAME}=?",
                    arrayOf(name),
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI.buildUpon()
                            .appendEncodedPath(cursor.getLong(0).toString())
                            .build()
                    } else null
                } ?: continue
            val start = JSONObject().put("type", "file-start").put("name", name).put("playlist", playlist)
            sendText(start.toString())
            ctx.contentResolver.openInputStream(uri)?.use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    sendBinary(buffer.copyOf(read))
                }
            }
            sendText("""{"type":"file-end"}""")
        }
        _state.update { it.copy(message = "Готово", active = false) }
    }

    private fun finishIncoming() = runBlockingCompat {
        val ctx = appContext ?: return@runBlockingCompat
        val data = incomingBytes ?: return@runBlockingCompat
        val safeFolder = incomingPlaylist.replace(Regex("[/\\\\:*?\"<>|]"), "_").take(80)
        val values =
            ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, incomingName)
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg")
                put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/$safeFolder")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
        val uri = ctx.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
        if (uri != null) {
            ctx.contentResolver.openOutputStream(uri)?.use { out -> data.forEach { out.write(it) } }
            val done = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
            ctx.contentResolver.update(uri, done, null, null)
        }
        incomingBytes = null
        _state.update { it.copy(message = "Файл получен", active = false) }
    }

    private fun sendText(text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        sendBinary(bytes)
    }

    @Synchronized
    private fun sendBinary(bytes: ByteArray) {
        val channel = dataChannel ?: return
        if (channel.state() != DataChannel.State.OPEN) return
        channel.send(DataChannel.Buffer(java.nio.ByteBuffer.wrap(bytes), false))
    }

    private fun messageOf(type: String, target: String) =
        JSONObject().put("type", type).put("target", target)

    private fun send(message: JSONObject) {
        socket?.send(message.toString())
    }

    private fun shutdownPeer() {
        dataChannel?.dispose()
        dataChannel = null
        peerConnection?.close()
        peerConnection = null
        pendingIce.clear()
        incomingBytes = null
    }

    private fun encode(value: String) = java.net.URLEncoder.encode(value, "UTF-8")

    private open class SimpleSdpObserver : PeerConnection.SdpObserver {
        override fun onCreateSuccess(sdp: SessionDescription?) = Unit
        override fun onSetSuccess() = Unit
        override fun onCreateFailure(error: String?) = Unit
        override fun onSetFailure(error: String?) = Unit
    }

    // Avoids a blocking call on the signalling thread while still running file IO off-main.
    private fun runBlockingCompat(block: () -> Unit) = scope.launch(Dispatchers.IO) { block() }
}
