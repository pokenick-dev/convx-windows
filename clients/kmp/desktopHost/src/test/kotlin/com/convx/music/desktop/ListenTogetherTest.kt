package com.convx.music.desktop

import com.convx.music.playback.PlaybackPhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assume.assumeTrue
import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Two Convx windows in one room of the real Listen Together server (the Cloudflare Worker run locally
 * with `wrangler dev`): the host's player drives, the guest's FFmpeg player follows. Runs only with
 * -PlistenTogether=ws://127.0.0.1:8787 (the server must be up).
 */
class ListenTogetherTest {
    private val server = System.getProperty("convx.test.listenTogether").orEmpty()
    private val dir: File = Files.createTempDirectory("convx-together").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val closing = mutableListOf<() -> Unit>()

    @AfterTest
    fun tearDown() {
        closing.reversed().forEach { runCatching { it() } }
        scope.cancel()
        dir.deleteRecursively()
    }

    private fun player(files: Map<String, File>): Pair<DesktopPlaybackController, DesktopListenTogether> {
        val controller = onEdt { DesktopPlaybackController(FileResolver(files), MemorySettings(), MemoryCheckpoints()) }
        val together = DesktopListenTogether(controller, pingIntervalMs = 2_000).apply { setServer(server) }
        scope.launch { controller.playbackSnapshot.collect(together::onPlayback) }
        closing += { together.close() }
        closing += { onEdt { controller.release() } }
        return controller to together
    }

    @Test
    fun aGuestHearsWhatTheHostPlaysAndFollowsSeeksPausesAndTrackChanges() {
        assumeTrue("needs -PlistenTogether=<ws url>", server.isNotBlank())
        val files = mapOf("vidA" to writeWav(File(dir, "a.wav"), 60_000L to true), "vidB" to writeWav(File(dir, "b.wav"), 60_000L to true))
        val (hostPlayer, host) = player(files)
        val (guestPlayer, guest) = player(files)

        onEdt { hostPlayer.playQueue(listOf(request("vidA"), request("vidB")), 0) }
        waitFor("host playing") { hostPlayer.playbackSnapshot.value.isPlaying }
        host.create("Anfitrión")
        waitFor("room open", timeoutMs = 10_000) { host.state.value.phase == ListenTogetherPhase.IN_ROOM }
        val code = host.state.value.roomCode!!
        assertTrue(host.state.value.isHost)

        guest.join(code, "Invitada")
        waitFor("host sees the request", timeoutMs = 10_000) { host.state.value.requests.any { it.username == "Invitada" } }
        assertEquals(ListenTogetherPhase.WAITING_APPROVAL, guest.state.value.phase)
        host.approve(host.state.value.requests.single().userId)
        waitFor("guest in", timeoutMs = 10_000) { guest.state.value.phase == ListenTogetherPhase.IN_ROOM }
        assertEquals(code, guest.state.value.roomCode)
        waitFor("both listed", timeoutMs = 5_000) { host.state.value.users.size == 2 }

        // The guest plays the host's song, at the host's position.
        fun gap() = abs(hostPlayer.playbackSnapshot.value.positionMs - guestPlayer.playbackSnapshot.value.positionMs)
        waitFor("guest on vidA in step", timeoutMs = 15_000) {
            guestPlayer.playbackSnapshot.value.let { it.track?.id == "vidA" && it.isPlaying && it.phase == PlaybackPhase.READY } && gap() < 1_500
        }

        // The host jumps ahead: the guest follows.
        onEdt { hostPlayer.seekTo(40_000) }
        waitFor("guest followed the seek", timeoutMs = 10_000) { guestPlayer.playbackSnapshot.value.positionMs in 39_000..45_000 && gap() < 1_500 }

        // Pause and play.
        onEdt { hostPlayer.pause() }
        waitFor("guest paused", timeoutMs = 10_000) { !guestPlayer.playbackSnapshot.value.isPlaying }
        Thread.sleep(1_500)
        assertTrue(gap() < 1_500, "paused at the same place: ${gap()} ms apart")
        onEdt { hostPlayer.play() }
        waitFor("guest playing again", timeoutMs = 10_000) { guestPlayer.playbackSnapshot.value.isPlaying && gap() < 1_500 }

        // Next song.
        onEdt { hostPlayer.requestSkip(true) }
        waitFor("guest on vidB", timeoutMs = 15_000) {
            guestPlayer.playbackSnapshot.value.let { it.track?.id == "vidB" && it.isPlaying } && gap() < 1_500
        }

        // The host leaves: the guest becomes host and the room goes on.
        host.leave()
        waitFor("guest promoted", timeoutMs = 10_000) { guest.state.value.isHost }
        assertEquals(ListenTogetherPhase.IDLE, host.state.value.phase)
        assertTrue(guestPlayer.playbackSnapshot.value.isPlaying, "music didn't stop")
    }

    @Test
    fun aRejectedGuestIsToldAndAWrongCodeFailsCleanly() {
        assumeTrue("needs -PlistenTogether=<ws url>", server.isNotBlank())
        val (_, host) = player(emptyMap())
        val (_, guest) = player(emptyMap())
        host.create("Anfitrión")
        waitFor("room open", timeoutMs = 10_000) { host.state.value.phase == ListenTogetherPhase.IN_ROOM }
        guest.join(host.state.value.roomCode!!, "Invitado")
        waitFor("request", timeoutMs = 10_000) { host.state.value.requests.isNotEmpty() }
        host.reject(host.state.value.requests.single().userId)
        waitFor("guest told", timeoutMs = 10_000) { guest.state.value.phase == ListenTogetherPhase.IDLE }
        assertEquals("No entraste en la sala: El anfitrión no te aceptó", guest.state.value.message)

        guest.join("ZZZZ99", "Invitado")
        waitFor("unknown room", timeoutMs = 10_000) { guest.state.value.message == "La sala ZZZZ99 no existe o ya se cerró." }
        assertEquals(ListenTogetherPhase.IDLE, guest.state.value.phase)

        guest.join("x", "Invitado")
        waitFor("bad code") { guest.state.value.message == "El código de sala son de 4 a 12 letras o números." }
    }
}
