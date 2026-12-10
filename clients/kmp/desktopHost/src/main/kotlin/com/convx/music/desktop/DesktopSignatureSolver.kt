package com.convx.music.desktop

import com.music.innertube.SolvedChallenges
import com.music.innertube.StreamChallengeSolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * Solves YouTube's stream URL challenges (cipher signature and `n`) with yt-dlp's ejs solver running in a
 * headless Chromium page: the solver parses the current player JavaScript and calls its own URL-transform
 * function, which keeps working where pattern-based extraction (NewPipe) no longer finds it.
 *
 * The player is downloaded and prepared once per player version; solving then takes milliseconds.
 * The browser is started on first use and closed after a few idle minutes.
 */
internal class DesktopSignatureSolver : StreamChallengeSolver {
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()
    private var browser: HeadlessChromium? = null
    private var preparedPlayerId: String? = null
    private var playerCheckedAtMillis = 0L
    private var cachedSignatureTimestamp: Int? = null
    private var idleClose: Job? = null

    init {
        Runtime.getRuntime().addShutdownHook(Thread { browser?.close() })
    }

    override suspend fun signatureTimestamp(): Int? = mutex.withLock {
        currentPlayerId()?.let { id ->
            if (id != preparedPlayerId || cachedSignatureTimestamp == null) {
                cachedSignatureTimestamp = SIGNATURE_TIMESTAMP.find(download(playerUrl(id)))?.groupValues?.get(1)?.toIntOrNull()
            }
        }
        cachedSignatureTimestamp
    }

    override suspend fun solve(signature: String?, n: String?): SolvedChallenges? = mutex.withLock {
        idleClose?.cancel()
        try {
            val page = preparedPage() ?: return@withLock null
            val raw = page.evaluate(
                "window.__convxCall({ cmd: 'solve', sig: ${jsString(signature)}, n: ${jsString(n)} })",
                timeoutMs = SOLVE_TIMEOUT_MS,
            )
            val result = Json.parseToJsonElement(raw).jsonObject
            fun field(name: String) = (result[name] as? JsonPrimitive)?.contentOrNull
            field("sigError")?.let { System.err.println("[solver] sig: ${it.take(200)}") }
            field("nError")?.let { System.err.println("[solver] n: ${it.take(200)}") }
            SolvedChallenges(signature = field("sig"), n = field("n"))
        } finally {
            scheduleIdleClose()
        }
    }

    /** The browser page with the solvers for the current player, preparing it when the player changed. */
    private suspend fun preparedPage(): CdpConnection? {
        val playerId = currentPlayerId() ?: return null
        val active = browser ?: HeadlessChromium.launch(USER_AGENT).also {
            browser = it
            preparedPlayerId = null
            it.page.evaluate(workerBootstrap(), timeoutMs = SETUP_TIMEOUT_MS)
        }
        if (preparedPlayerId != playerId) {
            val started = System.currentTimeMillis()
            val player = download(playerUrl(playerId))
            cachedSignatureTimestamp = SIGNATURE_TIMESTAMP.find(player)?.groupValues?.get(1)?.toIntOrNull()
            val found = active.page.evaluate(
                "window.__convxCall({ cmd: 'prepare', player: ${jsString(player)} })",
                timeoutMs = SETUP_TIMEOUT_MS,
            )
            System.err.println("[solver] player $playerId prepared in ${System.currentTimeMillis() - started}ms: $found")
            check(found.contains("sig")) { "Could not find the signature function in player $playerId" }
            preparedPlayerId = playerId
        }
        return active.page
    }

    /**
     * Starts a Web Worker holding ejs. The player must run without a DOM, as in Deno/Node where ejs is
     * meant to run: in the page itself it takes browser code paths, fails, and can even navigate the page.
     * The worker drops XMLHttpRequest and location so ejs installs the same stubs it uses there.
     */
    private fun workerBootstrap(): String {
        val workerSource = buildString {
            append("try { delete self.XMLHttpRequest; } catch (e) {}\n")
            append("Object.defineProperty(self, 'location', { value: undefined, writable: true, configurable: true });\n")
            append(resource("/ejs/yt.solver.lib.min.js")).append("\n")
            append("var meriyah = lib.meriyah, astring = lib.astring;\n")
            append(resource("/ejs/yt.solver.core.js")).append("\n")
            append(
                """
                var solvers = null;
                self.onmessage = function (event) {
                  var m = event.data;
                  try {
                    if (m.cmd === 'prepare') {
                      var out = jsc({ type: 'player', player: m.player, requests: [], output_preprocessed: true });
                      var found = { n: null, sig: null };
                      Function('_result', out.preprocessed_player)(found);
                      solvers = found;
                      self.postMessage({ id: m.id, value: (found.sig ? 'sig ' : '') + (found.n ? 'n' : '') });
                    } else {
                      var result = {};
                      try { result.sig = m.sig == null ? null : solvers.sig(m.sig); } catch (e) { result.sigError = String(e); }
                      try { result.n = m.n == null ? null : solvers.n(m.n); } catch (e) { result.nError = String(e); }
                      self.postMessage({ id: m.id, value: JSON.stringify(result) });
                    }
                  } catch (e) {
                    self.postMessage({ id: m.id, error: String(e && e.stack || e) });
                  }
                };
                """.trimIndent(),
            )
        }
        return """(function(){
            var url = URL.createObjectURL(new Blob([${jsString(workerSource)}], { type: 'text/javascript' }));
            var worker = new Worker(url);
            var pending = {};
            var nextId = 0;
            worker.onmessage = function (event) {
              var p = pending[event.data.id];
              if (!p) return;
              delete pending[event.data.id];
              if (event.data.error) p.reject(new Error(event.data.error)); else p.resolve(event.data.value);
            };
            worker.onerror = function (event) {
              Object.keys(pending).forEach(function (id) { pending[id].reject(new Error('worker: ' + event.message)); delete pending[id]; });
            };
            window.__convxCall = function (message) {
              return new Promise(function (resolve, reject) {
                var id = ++nextId;
                pending[id] = { resolve: resolve, reject: reject };
                message.id = id;
                worker.postMessage(message);
              });
            };
            return 'ok';
        })()"""
    }

    /** The current player version, read from the iframe API at most every [PLAYER_CHECK_INTERVAL_MS]. */
    private suspend fun currentPlayerId(): String? {
        val now = System.currentTimeMillis()
        if (preparedPlayerId != null && now - playerCheckedAtMillis < PLAYER_CHECK_INTERVAL_MS) return preparedPlayerId
        val id = PLAYER_ID.find(download(IFRAME_API_URL))?.groupValues?.get(1)
        playerCheckedAtMillis = now
        return id ?: preparedPlayerId
    }

    private fun scheduleIdleClose() {
        idleClose = scope.launch {
            delay(IDLE_SHUTDOWN_MS)
            mutex.withLock {
                browser?.close()
                browser = null
                preparedPlayerId = null
            }
        }
    }

    fun close() {
        idleClose?.cancel()
        browser?.close()
        browser = null
        scope.cancel()
    }

    private suspend fun download(url: String): String = withContext(Dispatchers.IO) {
        val response = http.send(
            HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("User-Agent", USER_AGENT)
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        check(response.statusCode() == 200) { "HTTP ${response.statusCode()} for $url" }
        response.body()
    }

    private fun resource(path: String): String =
        DesktopSignatureSolver::class.java.getResourceAsStream(path)?.use { it.readBytes().decodeToString() }
            ?: error("$path is missing from the app resources")

    private fun jsString(value: String?): String = if (value == null) "null" else JsonPrimitive(value).toString()

    // The "tv" variant, yt-dlp's default for ejs: the main desktop variant fails while being prepared.
    private fun playerUrl(id: String) = "https://www.youtube.com/s/player/$id/tv-player-ias.vflset/tv-player-ias.js"

    private companion object {
        const val IFRAME_API_URL = "https://www.youtube.com/iframe_api"
        val PLAYER_ID = Regex("""\\?/s\\?/player\\?/([0-9a-zA-Z_-]+)\\?/""")
        val SIGNATURE_TIMESTAMP = Regex("""(?:signatureTimestamp|sts)\s*[=:]\s*(\d{5})""")
        const val PLAYER_CHECK_INTERVAL_MS = 30 * 60_000L
        const val IDLE_SHUTDOWN_MS = 5 * 60_000L
        const val SETUP_TIMEOUT_MS = 60_000L
        const val SOLVE_TIMEOUT_MS = 15_000L
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    }
}
