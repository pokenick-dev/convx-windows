package com.convx.music.desktop

import com.convx.music.playback.PlaybackPhase
import com.convx.music.playback.PlaybackSnapshot
import com.convx.music.playback.PlaybackTrackSnapshot
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.EOFException
import java.io.File
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Discord's local IPC protocol, Last.fm's signed API and the scrobble rules, without the real services. */
class IntegrationsTest {
    private val dir: File = Files.createTempDirectory("convx-integrations").toFile()
    private val closing = mutableListOf<AutoCloseable>()

    @AfterTest
    fun tearDown() {
        closing.reversed().forEach { runCatching { it.close() } }
        dir.deleteRecursively()
    }

    // ---- Discord ---------------------------------------------------------------------------------

    /** Plays Discord's side: answers the handshake with READY and every command with its echo. */
    private class FakeDiscord(var refuse: Boolean = false, var pingFirst: Boolean = false) : DiscordConnection {
        val sent = CopyOnWriteArrayList<Pair<Int, String>>()
        private val replies = LinkedBlockingQueue<Pair<Int, String>>()
        var closed = false
        var breakOnNextWrite = false
        override fun write(opcode: Int, payload: String) {
            if (closed) throw EOFException("closed")
            if (breakOnNextWrite) { closed = true; throw EOFException("pipe broken") }
            sent += opcode to payload
            when (opcode) {
                DiscordIpcClient.OP_HANDSHAKE -> replies += if (refuse) DiscordIpcClient.OP_CLOSE to """{"code":4000,"message":"Invalid Client ID"}"""
                    else DiscordIpcClient.OP_FRAME to """{"cmd":"DISPATCH","evt":"READY","data":{"v":1}}"""
                DiscordIpcClient.OP_FRAME -> {
                    if (pingFirst) replies += DiscordIpcClient.OP_PING to """{"n":1}"""
                    val nonce = Json.parseToJsonElement(payload).jsonObject["nonce"]!!.jsonPrimitive.content
                    replies += DiscordIpcClient.OP_FRAME to """{"cmd":"SET_ACTIVITY","nonce":"$nonce","evt":null,"data":{}}"""
                }
            }
        }
        override fun read(): Pair<Int, String> = replies.poll(2, java.util.concurrent.TimeUnit.SECONDS) ?: throw EOFException("no reply")
        override fun close() { closed = true }
        fun commands() = sent.filter { it.first == DiscordIpcClient.OP_FRAME }.map { Json.parseToJsonElement(it.second).jsonObject }
    }

    private val song = DiscordActivity("Tití Me Preguntó", "Bad Bunny", "https://lh3.googleusercontent.com/abc=w544", 1_000_000, 1_243_000, "https://music.youtube.com/watch?v=Cr8K88UcO5s")

    @Test
    fun discordGetsAListeningStatusWithTimesCoverAndAButton() {
        val pipe = FakeDiscord()
        val client = DiscordIpcClient(clientId = "123", connect = { pipe }, pid = 42)
        assertTrue(client.setActivity(song))

        val handshake = Json.parseToJsonElement(pipe.sent.first().second).jsonObject
        assertEquals(DiscordIpcClient.OP_HANDSHAKE, pipe.sent.first().first)
        assertEquals("123", handshake.stringAt("client_id"))
        val command = pipe.commands().single()
        assertEquals("SET_ACTIVITY", command.stringAt("cmd"))
        assertEquals(42, command["args"]!!.jsonObject["pid"]!!.jsonPrimitive.int)
        val activity = command["args"]!!.jsonObject["activity"]!!.jsonObject
        assertEquals(2, activity["type"]!!.jsonPrimitive.int, "Escuchando")
        assertEquals("Tití Me Preguntó", activity.stringAt("details"))
        assertEquals("Bad Bunny", activity.stringAt("state"))
        assertEquals(1_000_000, activity["timestamps"]!!.jsonObject["start"]!!.jsonPrimitive.long)
        assertEquals(1_243_000, activity["timestamps"]!!.jsonObject["end"]!!.jsonPrimitive.long)
        assertEquals("https://lh3.googleusercontent.com/abc=w544", activity.stringAt("assets", "large_image"))
        val button = activity.arrayAt("buttons")!!.single().jsonObject
        assertEquals("Escuchar en YouTube Music", button.stringAt("label"))
        assertEquals("https://music.youtube.com/watch?v=Cr8K88UcO5s", button.stringAt("url"))

        // Clearing sends the command without an activity, over the same connection.
        assertTrue(client.setActivity(null))
        assertNull(pipe.commands().last()["args"]!!.jsonObject["activity"])
        assertEquals(1, pipe.sent.count { it.first == DiscordIpcClient.OP_HANDSHAKE })
    }

    @Test
    fun localFilesHaveNoButtonOrPictureAndShortTextsArePadded() {
        val activity = DiscordActivity("A", "", "file:///C:/cover.jpg", 0, null, null).toJson()
        assertEquals(2, activity.stringAt("details")!!.length, "Discord needs at least two characters")
        assertEquals("Convx", activity.stringAt("state"))
        assertNull(activity.stringAt("assets", "large_image"), "only web images can be shown")
        assertNull(activity["buttons"])
        assertNull(activity["timestamps"]!!.jsonObject["end"])
        assertEquals(128, DiscordActivity("x".repeat(300), "y", null, 0, null, null).toJson().stringAt("details")!!.length)
    }

    @Test
    fun pingsAreAnsweredAndALostPipeIsReopenedNextTime() {
        val first = FakeDiscord(pingFirst = true)
        val second = FakeDiscord()
        var opened = 0
        val client = DiscordIpcClient(clientId = "123", connect = { opened++; if (opened == 1) first else second })
        assertTrue(client.setActivity(song))
        assertTrue(first.sent.any { it.first == DiscordIpcClient.OP_PONG }, "ping answered with pong")

        first.breakOnNextWrite = true // Discord was closed
        assertFalse(client.setActivity(song))
        assertFalse(client.isConnected)
        assertTrue(client.setActivity(song), "Discord is back")
        assertEquals(2, opened)
        assertEquals(1, second.commands().size)
    }

    @Test
    fun withoutDiscordOrWhenRefusedNothingBreaks() {
        assertFalse(DiscordIpcClient(connect = { null }).setActivity(song))
        val refused = FakeDiscord(refuse = true)
        val client = DiscordIpcClient(connect = { refused })
        assertFalse(client.setActivity(song))
        assertTrue(refused.closed)
        assertTrue(refused.commands().isEmpty())
    }

    @Test
    fun theAppShowsWhatPlaysAndClearsItOnPauseOrWhenTurnedOff() {
        val pipe = FakeDiscord()
        var clock = 10_000_000L
        val integrations = DesktopIntegrations(
            store = IntegrationSettingsStore(dir.toPath().resolve("integrations.bin")),
            discord = DiscordIpcClient(connect = { pipe }),
            lastFm = LastFmApi("", ""),
            now = { clock },
        ).also { closing += it }
        integrations.onPlayback(snapshot("a", playing = true, position = 5_000))
        Thread.sleep(300)
        assertTrue(pipe.commands().isEmpty(), "off by default")

        integrations.setDiscordEnabled(true)
        waitFor("status shown") { pipe.commands().size == 1 }
        val shown = pipe.commands().single()["args"]!!.jsonObject["activity"]!!.jsonObject
        assertEquals("Canción a", shown.stringAt("details"))
        assertEquals(clock - 5_000, shown["timestamps"]!!.jsonObject["start"]!!.jsonPrimitive.long)
        waitFor("connected state") { integrations.state.value.discordConnected }

        // Ordinary position ticks don't resend; a seek or another song does.
        clock += 1_000; integrations.onPlayback(snapshot("a", playing = true, position = 6_000))
        Thread.sleep(200); assertEquals(1, pipe.commands().size)
        clock += 1_000; integrations.onPlayback(snapshot("a", playing = true, position = 60_000))
        waitFor("seek updates the times") { pipe.commands().size == 2 }
        integrations.onPlayback(snapshot("b", playing = true, position = 0))
        waitFor("next song") { pipe.commands().size == 3 }
        assertEquals("Canción b", pipe.commands().last()["args"]!!.jsonObject["activity"]!!.jsonObject.stringAt("details"))

        integrations.onPlayback(snapshot("b", playing = false, position = 100))
        waitFor("pause clears") { pipe.commands().size == 4 }
        assertNull(pipe.commands().last()["args"]!!.jsonObject["activity"])

        integrations.onPlayback(snapshot("b", playing = true, position = 100))
        waitFor("resumed") { pipe.commands().size == 5 }
        integrations.setDiscordEnabled(false)
        waitFor("turned off clears and disconnects") { pipe.closed }
        assertNull(pipe.commands().last()["args"]!!.jsonObject["activity"])
        waitFor("shown as disconnected") { !integrations.state.value.discordConnected }

        // The choice is remembered.
        waitFor("saved as off") { !IntegrationSettingsStore(dir.toPath().resolve("integrations.bin")).load().discordEnabled }
    }

    // ---- Last.fm ---------------------------------------------------------------------------------

    /** Last.fm's API endpoint: checks every signature and records the calls. */
    private inner class FakeLastFm(private val secret: String = "s3cret") {
        val calls = CopyOnWriteArrayList<Map<String, String>>()
        var approvedAfter = 2 // getSession answers "not yet authorised" this many times
        var revoked = false
        val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/2.0/") { exchange ->
                val form = exchange.requestBody.readBytes().toString(Charsets.UTF_8).split('&').associate {
                    URLDecoder.decode(it.substringBefore('='), Charsets.UTF_8) to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8)
                }
                calls += form
                val signed = form - "api_sig" - "format"
                val expected = LastFmApi("k", secret).signature(signed)
                val body = when {
                    form["api_sig"] != expected -> """{"error":13,"message":"Invalid method signature supplied"}"""
                    form["method"] == "auth.getToken" -> """{"token":"tok123"}"""
                    form["method"] == "auth.getSession" ->
                        if (approvedAfter-- > 0) """{"error":14,"message":"This token has not been authorized"}"""
                        else """{"session":{"name":"oyente","key":"sk-777","subscriber":0}}"""
                    revoked -> """{"error":9,"message":"Invalid session key - Please re-authenticate"}"""
                    form["method"] == "track.updateNowPlaying" -> """{"nowplaying":{}}"""
                    form["method"] == "track.scrobble" -> """{"scrobbles":{"@attr":{"accepted":1,"ignored":0}}}"""
                    else -> """{"error":3,"message":"Invalid Method"}"""
                }.toByteArray()
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            start()
        }
        val api = LastFmApi("k", secret, baseUrl = "http://127.0.0.1:${server.address.port}/2.0/")
        fun methods() = calls.map { it["method"] }
    }

    @Test
    fun signaturesFollowLastFmsRecipe() {
        // md5("api_keyxxmethodauth.getSessiontokenyy" + "secret")
        val api = LastFmApi("xx", "secret")
        val expected = java.security.MessageDigest.getInstance("MD5").digest("api_keyxxmethodauth.getSessiontokenyysecret".toByteArray())
            .joinToString("") { "%02x".format(it) }
        assertEquals(expected, api.signature(mapOf("method" to "auth.getSession", "token" to "yy", "api_key" to "xx")))
    }

    @Test
    fun connectingOpensTheBrowserWaitsForApprovalAndRemembersTheSession() {
        val lastFm = FakeLastFm().also { closing += AutoCloseable { it.server.stop(0) } }
        val opened = CopyOnWriteArrayList<String>()
        val file = dir.toPath().resolve("integrations.bin")
        val integrations = DesktopIntegrations(IntegrationSettingsStore(file), DiscordIpcClient(connect = { null }), lastFm.api, opened::add, authPollMs = 50)
            .also { closing += it }
        assertTrue(integrations.state.value.lastFmConfigured)
        integrations.connectLastFm()
        waitFor("approved") { integrations.state.value.settings.lastFmUser == "oyente" }
        assertEquals(listOf("https://www.last.fm/api/auth/?api_key=k&token=tok123"), opened)
        assertEquals(listOf("auth.getToken", "auth.getSession", "auth.getSession", "auth.getSession"), lastFm.methods())
        assertFalse(integrations.state.value.lastFmWaiting)

        // Saved encrypted: the session key isn't readable in the file, and comes back next time.
        waitFor("saved") { IntegrationSettingsStore(file).load().lastFmSessionKey == "sk-777" }
        assertFalse("sk-777" in Files.readAllBytes(file).toString(Charsets.ISO_8859_1))

        integrations.disconnectLastFm()
        waitFor("forgotten") { IntegrationSettingsStore(file).load().lastFmSessionKey == null }
    }

    @Test
    fun aSongIsAnnouncedThenScrobbledOnceAfterHalfItsLength() {
        val lastFm = FakeLastFm().also { closing += AutoCloseable { it.server.stop(0) } }
        val file = dir.toPath().resolve("integrations.bin")
        runBlocking { IntegrationSettingsStore(file).save(IntegrationSettings(lastFmUser = "oyente", lastFmSessionKey = "sk-777")) }
        var clock = 1_700_000_000_000L
        val integrations = DesktopIntegrations(IntegrationSettingsStore(file), DiscordIpcClient(connect = { null }), lastFm.api, {}, now = { clock })
            .also { closing += it }

        // A 3-minute song played second by second: announced at once, scrobbled at 1:30, never again.
        for (second in 0..120) {
            integrations.onPlayback(snapshot("a", playing = true, position = second * 1_000L, duration = 180_000))
            clock += 1_000
        }
        waitFor("scrobbled") { lastFm.methods().count { it == "track.scrobble" } == 1 }
        Thread.sleep(200)
        assertEquals(listOf("track.updateNowPlaying", "track.scrobble"), lastFm.methods())
        val scrobble = lastFm.calls.last()
        assertEquals("Artista a", scrobble["artist[0]"])
        assertEquals("Canción a", scrobble["track[0]"])
        assertEquals("sk-777", scrobble["sk"])
        assertEquals("180", scrobble["duration[0]"])
        assertEquals((1_700_000_000_000L / 1000).toString(), scrobble["timestamp[0]"], "when the song started")
        assertEquals(1, integrations.state.value.scrobbled)

        // With sending switched off nothing goes out.
        integrations.setScrobbleEnabled(false)
        for (second in 0..120) integrations.onPlayback(snapshot("b", playing = true, position = second * 1_000L, duration = 180_000))
        Thread.sleep(300)
        assertEquals(2, lastFm.calls.size)
    }

    @Test
    fun aRevokedSessionIsForgotten() {
        val lastFm = FakeLastFm().apply { revoked = true }.also { closing += AutoCloseable { it.server.stop(0) } }
        val file = dir.toPath().resolve("integrations.bin")
        runBlocking { IntegrationSettingsStore(file).save(IntegrationSettings(lastFmUser = "oyente", lastFmSessionKey = "viejo")) }
        val integrations = DesktopIntegrations(IntegrationSettingsStore(file), DiscordIpcClient(connect = { null }), lastFm.api, {})
            .also { closing += it }
        for (second in 0..40) integrations.onPlayback(snapshot("a", playing = true, position = second * 1_000L, duration = 60_000))
        waitFor("session dropped") { integrations.state.value.settings.lastFmSessionKey == null }
        assertEquals("Last.fm cerró la sesión. Vuelve a conectar.", integrations.state.value.lastFmMessage)
    }

    @Test
    fun scrobbleRules() {
        fun run(duration: Long, positions: List<Long>, playing: Boolean = true): Int {
            val tracker = ScrobbleTracker { 0 }
            return positions.count { tracker.onSnapshot(snapshot("x", playing, it, duration)).second != null }
        }
        val everySecond = (0L..400_000L step 1_000L).toList()
        assertEquals(0, run(30_000, everySecond), "30 s or shorter never counts")
        assertEquals(1, run(31_000, everySecond))
        assertEquals(1, run(600_000, everySecond.take(241)), "long songs count at 4 minutes")
        assertEquals(0, run(600_000, everySecond.take(239)))
        assertEquals(0, run(180_000, everySecond, playing = false), "paused time doesn't count")
        // Jumping to near the end isn't listening.
        assertEquals(0, run(180_000, listOf(0L, 1_000L, 170_000L, 171_000L, 172_000L, 179_000L)))

        // Repeat one: the same song started over counts again.
        val tracker = ScrobbleTracker { 0 }
        var counted = 0
        repeat(2) { for (p in 0L..100_000L step 1_000L) if (tracker.onSnapshot(snapshot("r", true, p, 100_000)).second != null) counted++ }
        assertEquals(2, counted)
    }

    private fun snapshot(id: String, playing: Boolean, position: Long, duration: Long? = 200_000) = PlaybackSnapshot.EMPTY.copy(
        track = PlaybackTrackSnapshot(id, "Canción $id", listOf("Artista $id"), artworkUrl = "https://img/$id.jpg"),
        phase = PlaybackPhase.READY, playWhenReady = playing, isPlaying = playing, positionMs = position, durationMs = duration,
        mediaItemIndex = 0, mediaItemCount = 1,
    )
}
