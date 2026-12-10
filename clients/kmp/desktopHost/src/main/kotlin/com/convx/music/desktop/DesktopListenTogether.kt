package com.convx.music.desktop

import com.convx.music.listentogether.ApproveJoinPayload
import com.convx.music.listentogether.CreateRoomPayload
import com.convx.music.listentogether.ErrorPayload
import com.convx.music.listentogether.HostChangedPayload
import com.convx.music.listentogether.JoinApprovedPayload
import com.convx.music.listentogether.JoinRejectedPayload
import com.convx.music.listentogether.JoinRequestPayload
import com.convx.music.listentogether.JoinRoomPayload
import com.convx.music.listentogether.KickedPayload
import com.convx.music.listentogether.ListenTogetherServers
import com.convx.music.listentogether.MessageTypes
import com.convx.music.listentogether.PlaybackActionPayload
import com.convx.music.listentogether.PlaybackActions
import com.convx.music.listentogether.PongPayload
import com.convx.music.listentogether.ReconnectPayload
import com.convx.music.listentogether.ReconnectedPayload
import com.convx.music.listentogether.RejectJoinPayload
import com.convx.music.listentogether.RoomClosedPayload
import com.convx.music.listentogether.RoomCreatedPayload
import com.convx.music.listentogether.RoomState
import com.convx.music.listentogether.ServerClock
import com.convx.music.listentogether.SyncStatePayload
import com.convx.music.listentogether.TrackInfo
import com.convx.music.listentogether.UserInfo
import com.convx.music.listentogether.UserJoinedPayload
import com.convx.music.listentogether.UserLeftPayload
import com.convx.music.playback.PlaybackController
import com.convx.music.playback.PlaybackPhase
import com.convx.music.playback.PlaybackRequestTrack
import com.convx.music.playback.PlaybackSnapshot
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.future.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

enum class ListenTogetherPhase { IDLE, CONNECTING, WAITING_APPROVAL, IN_ROOM, RECONNECTING }

data class ListenTogetherState(
    val phase: ListenTogetherPhase = ListenTogetherPhase.IDLE,
    val roomCode: String? = null,
    val userId: String? = null,
    val isHost: Boolean = false,
    val users: List<UserInfo> = emptyList(),
    val requests: List<JoinRequestPayload> = emptyList(),
    val message: String? = null,
    val serverUrl: String = ListenTogetherServers.defaultServerUrl,
)

/** What the room says is playing, stamped with the server time it was true at. */
private data class RoomPlayback(val track: TrackInfo?, val isPlaying: Boolean, val positionMs: Long, val stampedAt: Long)

/**
 * "Escuchar juntos" on Windows, compatible with the Android app's rooms (same JSON protocol and server).
 * The host's player is the source of truth: its track changes, play/pause and seeks are sent to the room;
 * guests play the same YouTube Music track and keep their position within a couple of seconds of the
 * room's, using the server's clock (not this PC's) to know how far the song has moved since.
 */
class DesktopListenTogether(
    private val controller: PlaybackController,
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build(),
    private val playerDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val now: () -> Long = System::currentTimeMillis,
    private val pingIntervalMs: Long = 15_000,
) : AutoCloseable {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }
    @OptIn(ExperimentalCoroutinesApi::class)
    private val serial = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + serial)
    private val mutableState = MutableStateFlow(ListenTogetherState(serverUrl = System.getProperty("convx.listenTogether.server") ?: ListenTogetherServers.defaultServerUrl))
    val state: StateFlow<ListenTogetherState> = mutableState.asStateFlow()
    private val clock = ServerClock()

    private var socket: WebSocket? = null
    private var sessionToken: String? = null
    private var pingJob: Job? = null
    private var leaving = false
    private var room: RoomPlayback? = null
    private var lastCorrectionAt = 0L
    private var bufferReadySent: String? = null

    // What the host last told the room.
    private var sentTrackKey: String? = null
    private var sentPlaying: Boolean? = null
    private var sentPosition = 0L
    private var sentAt = 0L

    fun setServer(url: String) = mutableState.update { it.copy(serverUrl = url.trim().trimEnd('/')) }

    /** Opens a new room with this PC as host. */
    fun create(username: String) = scope.launch {
        if (!startConnecting()) return@launch
        try {
            val base = mutableState.value.serverUrl
            val code = allocateRoom(base)
            open(base, code)
            send(MessageTypes.CREATE_ROOM, CreateRoomPayload.serializer(), CreateRoomPayload(username.ifBlank { defaultName() }))
        } catch (error: Exception) {
            System.err.println("[together] create failed: $error")
            fail("No se pudo crear la sala. Comprueba tu conexión.")
        }
    }

    /** Asks the host of [code] to let us in. */
    fun join(code: String, username: String) = scope.launch {
        val roomCode = code.trim().uppercase()
        if (!roomCode.matches(Regex("[A-Z0-9]{4,12}"))) {
            mutableState.update { it.copy(message = "El código de sala son de 4 a 12 letras o números.") }
            return@launch
        }
        if (!startConnecting()) return@launch
        try {
            open(mutableState.value.serverUrl, roomCode)
            mutableState.update { it.copy(phase = ListenTogetherPhase.WAITING_APPROVAL, roomCode = roomCode, message = "Esperando a que el anfitrión te acepte…") }
            send(MessageTypes.JOIN_ROOM, JoinRoomPayload.serializer(), JoinRoomPayload(roomCode, username.ifBlank { defaultName() }))
        } catch (error: Exception) {
            val handshake = generateSequence<Throwable>(error) { it.cause }.filterIsInstance<java.net.http.WebSocketHandshakeException>().firstOrNull()
            fail(
                if (handshake?.response?.statusCode() == 404) "La sala $roomCode no existe o ya se cerró."
                else "No se pudo conectar con la sala. Comprueba tu conexión."
            )
        }
    }

    fun approve(userId: String) = scope.launch {
        send(MessageTypes.APPROVE_JOIN, ApproveJoinPayload.serializer(), ApproveJoinPayload(userId))
        mutableState.update { s -> s.copy(requests = s.requests.filter { it.userId != userId }) }
    }

    fun reject(userId: String) = scope.launch {
        send(MessageTypes.REJECT_JOIN, RejectJoinPayload.serializer(), RejectJoinPayload(userId, "El anfitrión no te aceptó"))
        mutableState.update { s -> s.copy(requests = s.requests.filter { it.userId != userId }) }
    }

    fun leave() = scope.launch {
        leaving = true
        runCatching { sendRaw(MessageTypes.LEAVE_ROOM, null) }
        disconnect()
        mutableState.update { ListenTogetherState(serverUrl = it.serverUrl) }
    }

    // ---- Playback in both directions ------------------------------------------------------------

    /** Feed every playback snapshot: the host reports changes, guests stay in step with the room. */
    fun onPlayback(snapshot: PlaybackSnapshot) {
        scope.launch {
            val s = mutableState.value
            if (s.phase != ListenTogetherPhase.IN_ROOM) return@launch
            if (s.isHost) report(snapshot) else follow(snapshot)
        }
    }

    private fun report(snapshot: PlaybackSnapshot) {
        val track = snapshot.track ?: return
        if (track.providerId != "youtube_music") {
            if (sentTrackKey != "other|${track.id}") {
                sentTrackKey = "other|${track.id}"
                mutableState.update { it.copy(message = "Esta canción no es de YouTube Music: los demás no pueden oírla.") }
            }
            return
        }
        val key = "${track.id}|${snapshot.mediaItemIndex}"
        val t = now()
        if (key != sentTrackKey) {
            sentTrackKey = key
            val info = TrackInfo(track.id, track.title, track.artists.joinToString(", "), null, snapshot.durationMs ?: 0, track.artworkUrl)
            action(PlaybackActionPayload(PlaybackActions.CHANGE_TRACK, trackId = track.id, position = snapshot.positionMs, trackInfo = info))
            mutableState.update { it.copy(message = null) }
            sentPosition = snapshot.positionMs; sentAt = t
            sentPlaying = null
        }
        if (snapshot.phase != PlaybackPhase.READY && snapshot.phase != PlaybackPhase.ENDED) return
        if (snapshot.isPlaying != sentPlaying) {
            sentPlaying = snapshot.isPlaying
            action(PlaybackActionPayload(if (snapshot.isPlaying) PlaybackActions.PLAY else PlaybackActions.PAUSE, position = snapshot.positionMs))
            sentPosition = snapshot.positionMs; sentAt = t
            return
        }
        val expected = if (snapshot.isPlaying) sentPosition + (t - sentAt) else sentPosition
        if (kotlin.math.abs(snapshot.positionMs - expected) > SEEK_DETECT_MS) {
            action(PlaybackActionPayload(PlaybackActions.SEEK, position = snapshot.positionMs))
            sentPosition = snapshot.positionMs; sentAt = t
        } else if (snapshot.isPlaying) {
            sentPosition = snapshot.positionMs; sentAt = t
        }
    }

    private suspend fun follow(snapshot: PlaybackSnapshot) {
        val target = room ?: return
        val track = target.track ?: return
        val playing = snapshot.track
        if (playing?.id != track.id) return
        if (snapshot.phase == PlaybackPhase.READY && bufferReadySent != track.id) {
            bufferReadySent = track.id
            sendRaw(MessageTypes.BUFFER_READY, buildJsonObject { put("track_id", track.id) })
        }
        if (snapshot.phase != PlaybackPhase.READY) return
        val t = now()
        if (t - lastCorrectionAt < CORRECTION_COOLDOWN_MS) return
        if (snapshot.isPlaying != target.isPlaying) {
            lastCorrectionAt = t
            onPlayer { if (target.isPlaying) controller.play() else controller.pause() }
            return
        }
        val expected = expectedPosition(target)
        if (kotlin.math.abs(snapshot.positionMs - expected) > DRIFT_TOLERANCE_MS) {
            lastCorrectionAt = t
            System.err.println("[together] resync ${snapshot.positionMs} -> $expected")
            onPlayer { controller.seekTo(expected) }
        }
    }

    private fun expectedPosition(target: RoomPlayback): Long {
        val elapsed = if (target.isPlaying) clock.elapsedSince(target.stampedAt, now()) else 0
        val end = target.track?.duration?.takeIf { it > 0 } ?: Long.MAX_VALUE
        return (target.positionMs + elapsed).coerceIn(0, end)
    }

    /** A guest gets the room's track (on join, or when the host changes it). */
    private suspend fun playRoomTrack(target: RoomPlayback) {
        room = target
        val track = target.track ?: return
        bufferReadySent = null
        lastCorrectionAt = now()
        val request = PlaybackRequestTrack("youtube_music", track.id, track.title, listOf(track.artist), track.duration.takeIf { it > 0 }, track.thumbnail)
        val start = expectedPosition(target)
        onPlayer {
            controller.playQueue(listOf(request), 0)
            if (start > 1_000) controller.seekTo(start)
            if (!target.isPlaying) controller.pause()
        }
    }

    private suspend fun onPlayer(block: () -> Unit) = withContext(playerDispatcher) { block() }

    // ---- Messages from the room -----------------------------------------------------------------

    private suspend fun handle(text: String) {
        val received = now()
        val message = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        val type = message["type"]?.jsonPrimitive?.content ?: return
        val payload = message["payload"]
        when (type) {
            MessageTypes.PONG -> decode(payload, PongPayload.serializer())?.serverTime?.let { clock.observe(it, received) }
            MessageTypes.ROOM_CREATED -> decode(payload, RoomCreatedPayload.serializer())?.let { created ->
                sessionToken = created.sessionToken
                enterRoom(created.roomCode, created.userId, created.state, host = true)
                // Whatever is already playing becomes the room's song.
                sentTrackKey = null; sentPlaying = null
                report(controller.playbackSnapshot.value)
            }
            MessageTypes.JOIN_REQUEST -> decode(payload, JoinRequestPayload.serializer())?.let { request ->
                mutableState.update { s -> s.copy(requests = s.requests.filter { it.userId != request.userId } + request) }
            }
            MessageTypes.JOIN_APPROVED -> decode(payload, JoinApprovedPayload.serializer())?.let { approved ->
                sessionToken = approved.sessionToken
                enterRoom(approved.roomCode, approved.userId, approved.state, host = false)
                startFollowing(approved.state)
            }
            MessageTypes.RECONNECTED -> decode(payload, ReconnectedPayload.serializer())?.let { back ->
                enterRoom(back.roomCode, back.userId, back.state, host = back.isHost)
                if (back.isHost) { sentTrackKey = null; sentPlaying = null; report(controller.playbackSnapshot.value) }
                else startFollowing(back.state)
            }
            MessageTypes.JOIN_REJECTED -> {
                val reason = decode(payload, JoinRejectedPayload.serializer())?.reason
                leaving = true
                disconnect()
                mutableState.update { ListenTogetherState(serverUrl = it.serverUrl, message = "No entraste en la sala: ${localizeReason(reason)}") }
            }
            MessageTypes.USER_JOINED -> decode(payload, UserJoinedPayload.serializer())?.let { joined ->
                mutableState.update { s -> s.copy(users = s.users.filter { it.userId != joined.userId } + UserInfo(joined.userId, joined.username, false)) }
                // A newcomer lands where the room is: the host repeats the current state.
                if (mutableState.value.isHost) { sentPlaying = null; report(controller.playbackSnapshot.value) }
            }
            MessageTypes.USER_LEFT -> decode(payload, UserLeftPayload.serializer())?.let { left ->
                mutableState.update { s -> s.copy(users = s.users.filter { it.userId != left.userId }) }
            }
            MessageTypes.USER_DISCONNECTED, MessageTypes.USER_RECONNECTED -> decode(payload, UserLeftPayload.serializer())?.let { who ->
                val connected = type == MessageTypes.USER_RECONNECTED
                mutableState.update { s -> s.copy(users = s.users.map { if (it.userId == who.userId) it.copy(isConnected = connected) else it }) }
            }
            MessageTypes.HOST_CHANGED -> decode(payload, HostChangedPayload.serializer())?.let { changed ->
                val me = mutableState.value.userId
                mutableState.update { s ->
                    s.copy(isHost = changed.newHostId == me, users = s.users.map { it.copy(isHost = it.userId == changed.newHostId) },
                        message = if (changed.newHostId == me) "Ahora eres el anfitrión" else "${changed.newHostName} es el nuevo anfitrión")
                }
                if (changed.newHostId == me) { sentTrackKey = null; sentPlaying = null; report(controller.playbackSnapshot.value) }
            }
            MessageTypes.SYNC_PLAYBACK -> decode(payload, PlaybackActionPayload.serializer())?.let { action ->
                action.serverTime?.let { clock.observe(it, received) }
                if (action.fromUserId == mutableState.value.userId || mutableState.value.isHost) return
                applyRemote(action)
            }
            MessageTypes.SYNC_STATE -> decode(payload, SyncStatePayload.serializer())?.let { sync ->
                if (mutableState.value.isHost) return
                val target = RoomPlayback(sync.currentTrack, sync.isPlaying, sync.position, sync.lastUpdate)
                if (sync.currentTrack?.id != room?.track?.id) playRoomTrack(target) else room = target
            }
            MessageTypes.KICKED -> {
                val reason = decode(payload, KickedPayload.serializer())?.reason
                leaving = true; disconnect()
                mutableState.update { ListenTogetherState(serverUrl = it.serverUrl, message = "Te sacaron de la sala: ${localizeReason(reason)}") }
            }
            MessageTypes.ROOM_CLOSED -> {
                val reason = decode(payload, RoomClosedPayload.serializer())?.reason
                leaving = true; disconnect()
                mutableState.update { ListenTogetherState(serverUrl = it.serverUrl, message = "La sala se cerró: ${localizeReason(reason)}") }
            }
            MessageTypes.ERROR -> decode(payload, ErrorPayload.serializer())?.let { error ->
                System.err.println("[together] server error ${error.code}: ${error.message}")
                if (mutableState.value.phase == ListenTogetherPhase.WAITING_APPROVAL || mutableState.value.phase == ListenTogetherPhase.CONNECTING) {
                    leaving = true; disconnect()
                    mutableState.update { ListenTogetherState(serverUrl = it.serverUrl, message = "La sala no existe o ya se cerró.") }
                }
            }
        }
    }

    private suspend fun applyRemote(action: PlaybackActionPayload) {
        val stamp = action.serverTime ?: now()
        val current = room ?: RoomPlayback(null, false, 0, stamp)
        when (action.action) {
            PlaybackActions.CHANGE_TRACK, PlaybackActions.SKIP_NEXT, PlaybackActions.SKIP_PREV -> {
                val track = action.trackInfo ?: return
                playRoomTrack(RoomPlayback(track, current.isPlaying, action.position ?: 0, stamp))
            }
            PlaybackActions.PLAY -> {
                room = current.copy(isPlaying = true, positionMs = action.position ?: expectedPosition(current), stampedAt = stamp)
                lastCorrectionAt = 0
                onPlayer { controller.play() }
            }
            PlaybackActions.PAUSE -> {
                val at = action.position ?: expectedPosition(current)
                room = current.copy(isPlaying = false, positionMs = at, stampedAt = stamp)
                lastCorrectionAt = now()
                onPlayer { controller.pause(); controller.seekTo(at) }
            }
            PlaybackActions.SEEK -> {
                val at = action.position ?: return
                room = current.copy(positionMs = at, stampedAt = stamp)
                lastCorrectionAt = now()
                onPlayer { controller.seekTo(at) }
            }
        }
    }

    private suspend fun startFollowing(state: RoomState) {
        playRoomTrack(RoomPlayback(state.currentTrack, state.isPlaying, state.position, state.lastUpdate))
    }

    private fun enterRoom(code: String, userId: String, state: RoomState?, host: Boolean) {
        mutableState.update { s ->
            s.copy(
                phase = ListenTogetherPhase.IN_ROOM, roomCode = code, userId = userId, isHost = host,
                users = state?.users ?: listOf(UserInfo(userId, defaultName(), true)),
                message = if (host) "Comparte el código $code para que se unan" else "Estás en la sala $code",
            )
        }
    }

    // ---- Socket ----------------------------------------------------------------------------------

    private fun startConnecting(): Boolean {
        if (mutableState.value.phase != ListenTogetherPhase.IDLE) return false
        leaving = false
        room = null; sentTrackKey = null; sentPlaying = null
        clock.reset()
        mutableState.update { it.copy(phase = ListenTogetherPhase.CONNECTING, message = "Conectando…", requests = emptyList()) }
        return true
    }

    private suspend fun allocateRoom(base: String): String {
        val httpBase = base.replaceFirst(Regex("^ws", RegexOption.IGNORE_CASE), "http")
        val request = HttpRequest.newBuilder(URI("$httpBase/api/rooms")).timeout(Duration.ofSeconds(15))
            .POST(HttpRequest.BodyPublishers.noBody()).build()
        val response = http.sendAsync(request, HttpResponse.BodyHandlers.ofString()).await()
        val code = runCatching { json.parseToJsonElement(response.body()).jsonObject["room_code"]?.jsonPrimitive?.content }.getOrNull()
        return code ?: throw IllegalStateException("el servidor respondió ${response.statusCode()}")
    }

    private suspend fun open(base: String, code: String) {
        val uri = URI("$base/room/$code")
        socket = http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10)).buildAsync(uri, Listener()).await()
        pingJob?.cancel()
        pingJob = scope.launch {
            while (isActive) {
                runCatching { sendRaw(MessageTypes.PING, null) }
                delay(pingIntervalMs)
            }
        }
    }

    private inner class Listener : WebSocket.Listener {
        private val buffer = StringBuilder()
        override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
            buffer.append(data)
            if (last) {
                val text = buffer.toString()
                buffer.setLength(0)
                scope.launch { runCatching { handle(text) }.onFailure { System.err.println("[together] ${it.message}") } }
            }
            webSocket.request(1)
            return null
        }
        override fun onClose(webSocket: WebSocket, statusCode: Int, reason: String?): CompletionStage<*>? {
            scope.launch { socketLost(webSocket) }
            return CompletableFuture.completedFuture(null)
        }
        override fun onError(webSocket: WebSocket, error: Throwable) {
            System.err.println("[together] socket error: ${error.message}")
            scope.launch { socketLost(webSocket) }
        }
    }

    /** Dropped connection: in a room we come back with our session token, up to a minute. */
    private suspend fun socketLost(lost: WebSocket) {
        if (lost !== socket || leaving) return
        socket = null
        pingJob?.cancel()
        val token = sessionToken
        val code = mutableState.value.roomCode
        if (mutableState.value.phase != ListenTogetherPhase.IN_ROOM || token == null || code == null) {
            fail("Se perdió la conexión con la sala.")
            return
        }
        mutableState.update { it.copy(phase = ListenTogetherPhase.RECONNECTING, message = "Reconectando…") }
        for (attempt in 1..6) {
            delay(1_000L * attempt)
            if (leaving) return
            try {
                open(mutableState.value.serverUrl, code)
                sendRaw(MessageTypes.RECONNECT, json.encodeToJsonElement(ReconnectPayload.serializer(), ReconnectPayload(token)))
                return
            } catch (error: Exception) {
                System.err.println("[together] reconnect $attempt failed: ${error.message}")
            }
        }
        fail("Se perdió la conexión con la sala.")
    }

    private fun <T> send(type: String, serializer: KSerializer<T>, payload: T) = sendRaw(type, json.encodeToJsonElement(serializer, payload))

    private fun action(payload: PlaybackActionPayload) {
        runCatching { send(MessageTypes.PLAYBACK_ACTION, PlaybackActionPayload.serializer(), payload) }
            .onFailure { System.err.println("[together] could not send ${payload.action}: ${it.message}") }
    }

    private fun sendRaw(type: String, payload: JsonElement?) {
        val active = socket ?: return
        val message = buildJsonObject {
            put("type", type)
            if (payload != null) put("payload", payload)
        }
        active.sendText(message.toString(), true).join()
    }

    private fun <T> decode(payload: JsonElement?, serializer: KSerializer<T>): T? =
        payload?.let { runCatching { json.decodeFromJsonElement(serializer, it) }.onFailure { e -> System.err.println("[together] bad payload: ${e.message}") }.getOrNull() }

    private fun disconnect() {
        pingJob?.cancel()
        val closing = socket
        socket = null
        sessionToken = null
        room = null
        runCatching { closing?.sendClose(WebSocket.NORMAL_CLOSURE, "bye") }
        runCatching { closing?.abort() }
    }

    private fun fail(message: String) {
        leaving = true
        disconnect()
        mutableState.update { ListenTogetherState(serverUrl = it.serverUrl, message = message) }
    }

    override fun close() {
        leaving = true
        runCatching { sendRaw(MessageTypes.LEAVE_ROOM, null) }
        disconnect()
        scope.cancel()
    }

    companion object {
        private const val SEEK_DETECT_MS = 2_500L
        private const val DRIFT_TOLERANCE_MS = 1_500L
        private const val CORRECTION_COOLDOWN_MS = 4_000L
        fun defaultName(): String = System.getProperty("user.name").orEmpty().ifBlank { "Convx" }
    }
}

private fun localizeReason(reason: String?): String = when (reason) {
    null, "" -> "sin motivo"
    "Room is full" -> "la sala está llena"
    "Session expired" -> "la sesión caducó"
    "Removed by host" -> "el anfitrión te quitó"
    "Session ended" -> "terminó el tiempo de la sala"
    else -> reason
}

