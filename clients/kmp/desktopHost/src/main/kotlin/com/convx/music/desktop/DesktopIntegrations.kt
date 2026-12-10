package com.convx.music.desktop

import com.convx.music.playback.PlaybackSnapshot
import com.convx.music.playback.PlaybackTrackSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Executors

// ------------------------------------------------------------------------------------------------
// Saved choices (the Last.fm session key is a secret: the whole file is DPAPI-encrypted)
// ------------------------------------------------------------------------------------------------

@Serializable
internal data class IntegrationSettings(
    val discordEnabled: Boolean = false,
    val lastFmUser: String? = null,
    val lastFmSessionKey: String? = null,
    val scrobbleEnabled: Boolean = true,
)

internal class IntegrationSettingsStore(path: Path = DesktopPaths.dataDirectory.resolve("integrations.bin")) {
    private val file = DesktopSecureSessionStore(path)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    fun load(): IntegrationSettings = runBlocking {
        file.read()?.let { runCatching { json.decodeFromString(IntegrationSettings.serializer(), it) }.getOrNull() } ?: IntegrationSettings()
    }
    suspend fun save(settings: IntegrationSettings) = file.write(json.encodeToString(IntegrationSettings.serializer(), settings))
}

// ------------------------------------------------------------------------------------------------
// Discord: the desktop client's local IPC (named pipe discord-ipc-N), no token involved
// ------------------------------------------------------------------------------------------------

/** One framed connection to Discord: little-endian opcode and length, then JSON. */
internal interface DiscordConnection : Closeable {
    fun write(opcode: Int, payload: String)
    fun read(): Pair<Int, String>
}

internal class PipeConnection(private val pipe: RandomAccessFile) : DiscordConnection {
    override fun write(opcode: Int, payload: String) {
        val body = payload.toByteArray(Charsets.UTF_8)
        val frame = ByteBuffer.allocate(8 + body.size).order(ByteOrder.LITTLE_ENDIAN).putInt(opcode).putInt(body.size).put(body)
        pipe.write(frame.array())
    }

    override fun read(): Pair<Int, String> {
        val header = ByteArray(8).also { pipe.readFully(it) }
        val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val opcode = buffer.int
        val length = buffer.int
        if (length !in 0..1_000_000) throw IOException("bad Discord frame ($length bytes)")
        return opcode to ByteArray(length).also { pipe.readFully(it) }.toString(Charsets.UTF_8)
    }

    override fun close() = pipe.close()

    companion object {
        /** The first of discord-ipc-0…9 that answers; null when Discord isn't running. */
        fun open(): PipeConnection? = (0..9).firstNotNullOfOrNull { index ->
            runCatching { PipeConnection(RandomAccessFile("\\\\.\\pipe\\discord-ipc-$index", "rw")) }.getOrNull()
        }
    }
}

/** What Discord shows under the user's name while a song plays. */
internal data class DiscordActivity(
    val title: String,
    val artists: String,
    val artworkUrl: String?,
    val startEpochMs: Long,
    val endEpochMs: Long?,
    val link: String?,
)

/**
 * Talks to the Discord app on this PC. Calls are blocking and must come from one thread: Windows named
 * pipes opened by Java don't allow a read and a write at the same time, so every command waits for its reply.
 */
internal class DiscordIpcClient(
    private val clientId: String = DISCORD_APPLICATION_ID,
    private val connect: () -> DiscordConnection? = { PipeConnection.open() },
    private val pid: Long = ProcessHandle.current().pid(),
) : Closeable {
    private var connection: DiscordConnection? = null
    val isConnected get() = connection != null

    /** Opens the pipe and says hello; false when Discord isn't running or refuses us. */
    fun ensureConnected(): Boolean {
        if (connection != null) return true
        val opened = connect() ?: return false
        return try {
            opened.write(OP_HANDSHAKE, buildJsonObject { put("v", 1); put("client_id", clientId) }.toString())
            val (opcode, reply) = readReply(opened)
            val event = runCatching { Json.parseToJsonElement(reply).jsonObject["evt"]?.jsonPrimitive?.contentOrNull }.getOrNull()
            if (opcode != OP_FRAME || event != "READY") throw IOException("Discord refused the handshake: $reply")
            connection = opened
            System.err.println("[discord] connected")
            true
        } catch (error: Exception) {
            System.err.println("[discord] ${error.message}")
            runCatching { opened.close() }
            false
        }
    }

    /** Shows [activity], or clears the status with null. False when it couldn't be delivered. */
    fun setActivity(activity: DiscordActivity?): Boolean {
        if (!ensureConnected()) return false
        val active = connection ?: return false
        return try {
            val command = buildJsonObject {
                put("cmd", "SET_ACTIVITY")
                put("nonce", UUID.randomUUID().toString())
                put("args", buildJsonObject {
                    put("pid", pid)
                    activity?.let { put("activity", it.toJson()) }
                })
            }
            active.write(OP_FRAME, command.toString())
            val (_, reply) = readReply(active)
            val parsed = Json.parseToJsonElement(reply).jsonObject
            if (parsed["evt"]?.jsonPrimitive?.contentOrNull == "ERROR") {
                System.err.println("[discord] activity refused: ${parsed["data"]}")
            } else {
                System.err.println(if (activity == null) "[discord] status cleared" else "[discord] status shown: ${activity.title}")
            }
            true
        } catch (error: Exception) {
            System.err.println("[discord] connection lost: ${error.message}")
            disconnect()
            false
        }
    }

    fun disconnect() {
        runCatching { connection?.close() }
        connection = null
    }

    override fun close() {
        if (connection != null) runCatching { connection?.write(OP_CLOSE, "{}") }
        disconnect()
    }

    /** Next real reply; Discord's pings are answered on the way. */
    private fun readReply(connection: DiscordConnection): Pair<Int, String> {
        while (true) {
            val (opcode, payload) = connection.read()
            when (opcode) {
                OP_PING -> connection.write(OP_PONG, payload)
                OP_CLOSE -> throw EOFException("Discord closed the connection: $payload")
                else -> return opcode to payload
            }
        }
    }

    companion object {
        const val DISCORD_APPLICATION_ID = "1411019391843172514"
        const val OP_HANDSHAKE = 0
        const val OP_FRAME = 1
        const val OP_CLOSE = 2
        const val OP_PING = 3
        const val OP_PONG = 4
    }
}

internal fun DiscordActivity.toJson(): JsonObject = buildJsonObject {
    put("type", 2) // "Escuchando"
    put("details", discordText(title))
    put("state", discordText(artists.ifBlank { "Convx" }))
    put("timestamps", buildJsonObject {
        put("start", startEpochMs)
        endEpochMs?.let { put("end", it) }
    })
    put("assets", buildJsonObject {
        artworkUrl?.takeIf { (it.startsWith("https://") || it.startsWith("http://")) && it.length <= 256 }?.let { put("large_image", it) }
        put("large_text", discordText(title))
    })
    link?.let {
        put("buttons", buildJsonArray {
            add(buildJsonObject { put("label", "Escuchar en YouTube Music"); put("url", it) })
        })
    }
}

/** Discord wants 2–128 characters. */
private fun discordText(text: String): String = text.trim().padEnd(2, '⠀').take(128)

// ------------------------------------------------------------------------------------------------
// Last.fm: web API with signed calls (keys come with the build, the session from the user's approval)
// ------------------------------------------------------------------------------------------------

internal class LastFmException(val code: Int, message: String) : IOException(message)

internal class LastFmApi(
    val apiKey: String,
    private val secret: String,
    private val baseUrl: String = "https://ws.audioscrobbler.com/2.0/",
    private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build(),
) {
    val isConfigured get() = apiKey.isNotBlank() && secret.isNotBlank()

    fun authUrl(token: String) = "https://www.last.fm/api/auth/?api_key=$apiKey&token=$token"

    suspend fun getToken(): String = call("auth.getToken", signed = true)["token"]!!.jsonPrimitive.content

    /** The user's name and session key once they approved [token] in the browser (error 14 = not yet). */
    suspend fun getSession(token: String): Pair<String, String> {
        val session = call("auth.getSession", mapOf("token" to token), signed = true)["session"]!!.jsonObject
        return session["name"]!!.jsonPrimitive.content to session["key"]!!.jsonPrimitive.content
    }

    suspend fun updateNowPlaying(sessionKey: String, artist: String, track: String, album: String?, durationS: Int?) {
        call("track.updateNowPlaying", buildMap {
            put("artist", artist); put("track", track)
            album?.let { put("album", it) }
            durationS?.let { put("duration", it.toString()) }
        }, signed = true, sessionKey = sessionKey)
    }

    suspend fun scrobble(sessionKey: String, scrobble: Scrobble) {
        call("track.scrobble", buildMap {
            put("artist[0]", scrobble.artist); put("track[0]", scrobble.title)
            put("timestamp[0]", scrobble.startedAtEpochS.toString())
            scrobble.album?.let { put("album[0]", it) }
            scrobble.durationS?.let { put("duration[0]", it.toString()) }
        }, signed = true, sessionKey = sessionKey)
    }

    private suspend fun call(method: String, extra: Map<String, String> = emptyMap(), signed: Boolean, sessionKey: String? = null): JsonObject =
        withContext(Dispatchers.IO) {
            val params = sortedMapOf("method" to method, "api_key" to apiKey).apply {
                sessionKey?.let { put("sk", it) }
                putAll(extra)
            }
            if (signed) params["api_sig"] = signature(params)
            params["format"] = "json"
            val body = params.entries.joinToString("&") { (k, v) -> enc(k) + "=" + enc(v) }
            val request = HttpRequest.newBuilder(URI(baseUrl)).timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("User-Agent", "Convx-Windows")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build()
            val response = http.send(request, HttpResponse.BodyHandlers.ofString())
            val parsed = runCatching { Json.parseToJsonElement(response.body()).jsonObject }.getOrNull()
                ?: throw IOException("Last.fm answered HTTP ${response.statusCode()}")
            parsed["error"]?.let { throw LastFmException(it.jsonPrimitive.int, parsed["message"]?.jsonPrimitive?.contentOrNull.orEmpty()) }
            parsed
        }

    /** md5 of every parameter (sorted, name then value) followed by the secret. */
    internal fun signature(params: Map<String, String>): String {
        val text = params.toSortedMap().entries.joinToString("") { it.key + it.value } + secret
        return MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    private fun enc(value: String) = URLEncoder.encode(value, Charsets.UTF_8)

    companion object {
        /** Keys from -Dconvx.lastfm.key/-Dconvx.lastfm.secret or LASTFM_API_KEY/LASTFM_SECRET. */
        /** Keys from a system property, the environment, or the `lastfm.properties` packaged at build time. */
        fun fromEnvironment(): LastFmApi {
            val packaged = java.util.Properties().apply {
                LastFmApi::class.java.getResourceAsStream("/lastfm.properties")?.use { load(it) }
            }
            return LastFmApi(
                System.getProperty("convx.lastfm.key") ?: System.getenv("LASTFM_API_KEY") ?: packaged.getProperty("key").orEmpty(),
                System.getProperty("convx.lastfm.secret") ?: System.getenv("LASTFM_SECRET") ?: packaged.getProperty("secret").orEmpty(),
            )
        }
    }
}

internal data class Scrobble(val artist: String, val title: String, val album: String?, val durationS: Int?, val startedAtEpochS: Long)

/**
 * Last.fm's rule: a song counts once it has played for half its length or 4 minutes, whichever comes
 * first, and only songs longer than 30 seconds count. Played time is summed from the position moving
 * forward while playing, so seeking ahead doesn't count as listening.
 */
internal class ScrobbleTracker(private val now: () -> Long = System::currentTimeMillis) {
    private var trackKey: String? = null
    private var playedMs = 0L
    private var lastPosition = 0L
    private var startedAt = 0L
    private var done = false

    /** Returns (now-playing track to announce, finished scrobble) for this snapshot. */
    fun onSnapshot(snapshot: PlaybackSnapshot): Pair<PlaybackTrackSnapshot?, Scrobble?> {
        val track = snapshot.track ?: return null to null
        val key = "${track.providerId}|${track.id}|${snapshot.mediaItemIndex}"
        var announce: PlaybackTrackSnapshot? = null
        if (key != trackKey) {
            trackKey = key; playedMs = 0; lastPosition = snapshot.positionMs; startedAt = now(); done = false
            if (snapshot.isPlaying) announce = track
        } else if (snapshot.positionMs < lastPosition - 2_000 && snapshot.positionMs < 3_000 && done) {
            // The same song started over (repeat one): it can count again.
            playedMs = 0; startedAt = now(); done = false
            if (snapshot.isPlaying) announce = track
        }
        val delta = snapshot.positionMs - lastPosition
        if (snapshot.isPlaying && delta in 1..3_000) playedMs += delta
        lastPosition = snapshot.positionMs
        val duration = snapshot.durationMs ?: return announce to null
        if (done || duration <= 30_000 || track.artists.isEmpty()) return announce to null
        if (playedMs >= minOf(duration / 2, 240_000L)) {
            done = true
            return announce to Scrobble(track.artists.joinToString(", "), track.title, null, (duration / 1000).toInt(), startedAt / 1000)
        }
        return announce to null
    }
}

// ------------------------------------------------------------------------------------------------
// The facade the app uses: follows playback and keeps Discord and Last.fm in step
// ------------------------------------------------------------------------------------------------

internal data class IntegrationsState(
    val settings: IntegrationSettings = IntegrationSettings(),
    val discordConnected: Boolean = false,
    val lastFmConfigured: Boolean = false,
    val lastFmWaiting: Boolean = false,
    val lastFmMessage: String? = null,
    val scrobbled: Int = 0,
)

class DesktopIntegrations internal constructor(
    private val store: IntegrationSettingsStore = IntegrationSettingsStore(),
    private val discord: DiscordIpcClient = DiscordIpcClient(),
    private val lastFm: LastFmApi = LastFmApi.fromEnvironment(),
    private val openBrowser: (String) -> Unit = { url -> runCatching { java.awt.Desktop.getDesktop().browse(URI(url)) } },
    private val now: () -> Long = System::currentTimeMillis,
    private val authPollMs: Long = 3_000,
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val discordThread = Executors.newSingleThreadExecutor { Thread(it, "convx-discord").apply { isDaemon = true } }
    private val mutableState = MutableStateFlow(IntegrationsState(settings = store.load(), lastFmConfigured = lastFm.isConfigured))
    internal val state: StateFlow<IntegrationsState> = mutableState.asStateFlow()
    private val tracker = ScrobbleTracker(now)
    private var lastSnapshot: PlaybackSnapshot? = null
    private var shown: DiscordActivity? = null
    private var lastDiscordAttempt = 0L
    private var authJob: Job? = null
    private val pending = ArrayDeque<Scrobble>()
    // Last.fm calls go out one at a time and in order ("now playing" before that song's scrobble).
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val lastFmOrder = Dispatchers.Default.limitedParallelism(1)
    private val lastFmLock = kotlinx.coroutines.sync.Mutex()

    /** Feed every playback snapshot here. */
    fun onPlayback(snapshot: PlaybackSnapshot) {
        lastSnapshot = snapshot
        updateDiscord(snapshot)
        val settings = mutableState.value.settings
        val (announce, scrobble) = tracker.onSnapshot(snapshot)
        val session = settings.lastFmSessionKey?.takeIf { lastFm.isConfigured && settings.scrobbleEnabled } ?: return
        announce?.let { track ->
            scope.launch(lastFmOrder) {
                lastFmLock.lock()
                try { runCatching { lastFm.updateNowPlaying(session, track.artists.joinToString(", "), track.title, null, snapshot.durationMs?.let { (it / 1000).toInt() }) }
                    .onFailure { System.err.println("[lastfm] now playing: ${it.message}") } } finally { lastFmLock.unlock() }
            }
        }
        scrobble?.let { item ->
            synchronized(pending) { pending.addLast(item) }
            scope.launch(lastFmOrder) {
                lastFmLock.lock()
                try { flushScrobbles(session) } finally { lastFmLock.unlock() }
            }
        }
    }

    private suspend fun flushScrobbles(session: String) {
        while (true) {
            val next = synchronized(pending) { pending.firstOrNull() } ?: return
            try {
                lastFm.scrobble(session, next)
                synchronized(pending) { pending.removeFirstOrNull() }
                mutableState.update { it.copy(scrobbled = it.scrobbled + 1) }
                System.err.println("[lastfm] scrobbled ${next.title}")
            } catch (error: LastFmException) {
                // 9 = the session was revoked: forget it; other API errors drop just this scrobble.
                synchronized(pending) { pending.removeFirstOrNull() }
                if (error.code == 9) disconnectLastFm("Last.fm cerró la sesión. Vuelve a conectar.")
                return
            } catch (error: Exception) {
                System.err.println("[lastfm] will retry: ${error.message}") // offline: kept for the next one
                return
            }
        }
    }

    // ---- Discord -------------------------------------------------------------------------------

    fun setDiscordEnabled(enabled: Boolean) {
        saveSettings { it.copy(discordEnabled = enabled) }
        shown = null
        lastDiscordAttempt = 0
        if (enabled) lastSnapshot?.let(::updateDiscord)
        else discordThread.execute {
            if (discord.isConnected) discord.setActivity(null)
            discord.close()
            mutableState.update { it.copy(discordConnected = false) }
        }
    }

    private fun updateDiscord(snapshot: PlaybackSnapshot) {
        if (!mutableState.value.settings.discordEnabled) return
        val wanted = snapshot.toActivity()
        val previous = shown
        val same = previous == wanted || (previous != null && wanted != null && previous.copy(startEpochMs = 0, endEpochMs = null) ==
            wanted.copy(startEpochMs = 0, endEpochMs = null) && kotlin.math.abs(previous.startEpochMs - wanted.startEpochMs) < 3_000)
        if (same && (discord.isConnected || now() - lastDiscordAttempt < 15_000)) return
        shown = wanted
        lastDiscordAttempt = now()
        discordThread.execute {
            val delivered = discord.setActivity(wanted)
            if (!delivered) shown = null // try again on a later snapshot (throttled)
            mutableState.update { it.copy(discordConnected = discord.isConnected) }
        }
    }

    private fun PlaybackSnapshot.toActivity(): DiscordActivity? {
        val track = track ?: return null
        if (!isPlaying) return null
        val start = now() - positionMs
        return DiscordActivity(
            title = track.title,
            artists = track.artists.joinToString(", "),
            artworkUrl = track.artworkUrl,
            startEpochMs = start,
            endEpochMs = durationMs?.takeIf { it > 0 }?.let { start + it },
            link = if (track.providerId == "youtube_music") "https://music.youtube.com/watch?v=${track.id}" else null,
        )
    }

    // ---- Last.fm -------------------------------------------------------------------------------

    /** Opens Last.fm in the browser and waits (up to 5 minutes) for the user to approve Convx. */
    fun connectLastFm() {
        if (!lastFm.isConfigured) return
        authJob?.cancel()
        authJob = scope.launch {
            mutableState.update { it.copy(lastFmWaiting = true, lastFmMessage = null) }
            try {
                val token = lastFm.getToken()
                openBrowser(lastFm.authUrl(token))
                val deadline = now() + 5 * 60_000
                while (now() < deadline) {
                    delay(authPollMs)
                    try {
                        val (name, key) = lastFm.getSession(token)
                        saveSettings { it.copy(lastFmUser = name, lastFmSessionKey = key) }
                        mutableState.update { it.copy(lastFmWaiting = false, lastFmMessage = "Conectado como $name") }
                        return@launch
                    } catch (pendingApproval: LastFmException) {
                        if (pendingApproval.code != 14) throw pendingApproval
                    }
                }
                mutableState.update { it.copy(lastFmWaiting = false, lastFmMessage = "No llegó la autorización. Inténtalo de nuevo.") }
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                mutableState.update { it.copy(lastFmWaiting = false, lastFmMessage = "No se pudo conectar con Last.fm.") }
            }
        }
    }

    fun cancelLastFm() {
        authJob?.cancel()
        mutableState.update { it.copy(lastFmWaiting = false) }
    }

    fun disconnectLastFm(message: String? = null) {
        // Message first: whoever sees the session gone also sees why.
        mutableState.update { it.copy(lastFmMessage = message) }
        saveSettings { it.copy(lastFmUser = null, lastFmSessionKey = null) }
    }

    fun setScrobbleEnabled(enabled: Boolean) = saveSettings { it.copy(scrobbleEnabled = enabled) }

    private fun saveSettings(change: (IntegrationSettings) -> IntegrationSettings) {
        val updated = change(mutableState.value.settings)
        mutableState.update { it.copy(settings = updated) }
        scope.launch { runCatching { store.save(updated) } }
    }

    override fun close() {
        authJob?.cancel()
        discordThread.execute { if (discord.isConnected) discord.setActivity(null); discord.close() }
        discordThread.shutdown()
        runCatching { discordThread.awaitTermination(2, java.util.concurrent.TimeUnit.SECONDS) }
        scope.cancel()
    }
}

/** Used by tests that want the JSON Discord receives. */
internal fun JsonObject.stringAt(vararg path: String): String? {
    var current: JsonObject = this
    path.dropLast(1).forEach { current = current[it] as? JsonObject ?: return null }
    return (current[path.last()] as? JsonPrimitive)?.contentOrNull
}

internal fun JsonObject.arrayAt(name: String): JsonArray? = this[name] as? JsonArray
