package com.convx.music.desktop

import com.music.innertube.InnertubeWebPoTokenProvider
import com.music.innertube.InnertubeWebPoTokens
import kotlinx.coroutines.CancellationException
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Base64

/**
 * Desktop implementation of the BotGuard (web PO token) contract used by the shared resolver.
 *
 * Android and iOS run `po_token.html` in a WebView; on Windows the same page runs in a headless
 * Chromium (Edge ships with Windows) driven over the DevTools Protocol. The page is served at a
 * youtube.com URL through request interception, like Android's `loadDataWithBaseURL`, and every other
 * network request from the page is blocked: Kotlin performs the two BotGuard HTTP calls itself.
 *
 * The browser starts on first use, is reused while its integrity token is valid, and shuts down after
 * a few idle minutes so it does not hold memory while nothing is being resolved.
 */
internal class DesktopWebPoTokenProvider : InnertubeWebPoTokenProvider {
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var session: BotGuardSession? = null
    private var idleClose: Job? = null

    init {
        Runtime.getRuntime().addShutdownHook(Thread { session?.close() })
    }

    override suspend fun generate(videoId: String, visitorData: String): InnertubeWebPoTokens? {
        if (videoId.isBlank() || visitorData.isBlank()) return null
        return mutex.withLock {
            idleClose?.cancel()
            try {
                var active = session
                if (active == null || active.visitorData != visitorData || active.isExpired) {
                    active?.close()
                    session = null
                    active = BotGuardSession.start(visitorData)
                    session = active
                }
                val streaming = active.streamingToken ?: active.mint(visitorData).also { active.streamingToken = it }
                val player = active.mint(videoId)
                InnertubeWebPoTokens(playerRequest = player, streamingData = streaming)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                System.err.println("[potoken] generation failed: $error")
                session?.close()
                session = null
                null
            } finally {
                scheduleIdleClose()
            }
        }
    }

    private fun scheduleIdleClose() {
        idleClose = scope.launch {
            delay(IDLE_SHUTDOWN_MS)
            mutex.withLock {
                session?.close()
                session = null
            }
        }
    }

    fun close() {
        idleClose?.cancel()
        session?.close()
        session = null
        scope.cancel()
    }

    private companion object {
        const val IDLE_SHUTDOWN_MS = 5 * 60_000L
    }
}

/** One headless browser running the BotGuard page, with its token minter ready. */
private class BotGuardSession private constructor(
    val visitorData: String,
    private val browser: HeadlessChromium,
) {
    private val page: CdpConnection get() = browser.page
    var streamingToken: String? = null
    private var expiresAtMillis = Long.MAX_VALUE

    val isExpired: Boolean get() = System.currentTimeMillis() >= expiresAtMillis

    /** Runs the minter inside the page; returns the token bytes as URL-safe Base64 (as Android does). */
    suspend fun mint(identifier: String): String {
        val bytes = identifier.encodeToByteArray().joinToString(",") { (it.toInt() and 0xff).toString() }
        val joined = page.evaluate(
            "obtainPoToken(new Uint8Array([$bytes])).then(function(t){return Array.from(t).join(',');})",
            timeoutMs = TOKEN_TIMEOUT_MS,
        )
        val raw = joined.split(',').map { it.trim().toInt().also { value -> require(value in 0..255) }.toByte() }.toByteArray()
        return Base64.getUrlEncoder().encodeToString(raw)
    }

    private suspend fun initialize() {
        page.waitFor("typeof obtainPoToken === 'function' && typeof runBotGuard === 'function'", PAGE_TIMEOUT_MS)
        val challenge = parseChallengeData(requestBotGuard(CREATE_URL, "[ \"$REQUEST_KEY\" ]"))
        val botguardResponse = page.evaluate(
            "runBotGuard($challenge).then(function(r){window.webPoSignalOutput=r.webPoSignalOutput;return r.botguardResponse;})",
            timeoutMs = INITIALIZATION_TIMEOUT_MS,
        )
        val (integrityToken, lifetimeSeconds) = parseIntegrityTokenData(
            requestBotGuard(GENERATE_IT_URL, "[ \"$REQUEST_KEY\", ${JsonPrimitive(botguardResponse)} ]"),
        )
        expiresAtMillis = System.currentTimeMillis() +
            (lifetimeSeconds - TOKEN_EXPIRY_SAFETY_SECONDS).coerceAtLeast(MIN_TOKEN_LIFETIME_SECONDS) * 1_000L
        page.evaluate(
            "createPoTokenMinter(window.webPoSignalOutput, $integrityToken).then(function(){return 'ok';})",
            timeoutMs = INITIALIZATION_TIMEOUT_MS,
        )
    }

    fun close() {
        browser.close()
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()

        suspend fun start(visitorData: String): BotGuardSession {
            val html = BotGuardSession::class.java.getResourceAsStream("/po_token.html")
                ?.use { it.readBytes() } ?: error("po_token.html is missing from the app resources")
            val browser = HeadlessChromium.launch(USER_AGENT)
            try {
                val page = browser.page
                page.onRequestPaused { requestId, url ->
                    if (url == PAGE_URL) {
                        page.send("Fetch.fulfillRequest", buildJsonObject {
                            put("requestId", requestId)
                            put("responseCode", 200)
                            put("responseHeaders", buildJsonArray {
                                add(buildJsonObject { put("name", "Content-Type"); put("value", "text/html; charset=utf-8") })
                            })
                            put("body", Base64.getEncoder().encodeToString(html))
                        })
                    } else {
                        // The page needs no network: BotGuard's interpreter arrives inline from Kotlin.
                        page.send("Fetch.failRequest", buildJsonObject {
                            put("requestId", requestId)
                            put("errorReason", "BlockedByClient")
                        })
                    }
                }
                page.call("Fetch.enable", buildJsonObject {
                    put("patterns", buildJsonArray { add(buildJsonObject { put("urlPattern", "*") }) })
                })
                page.call("Page.navigate", buildJsonObject { put("url", PAGE_URL) })
                return BotGuardSession(visitorData, browser).also { it.initialize() }
            } catch (error: Throwable) {
                browser.close()
                throw error
            }
        }

        private suspend fun requestBotGuard(url: String, body: String): String = withContext(Dispatchers.IO) {
            val response = http.send(
                HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(20))
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json+protobuf")
                    .header("x-goog-api-key", GOOGLE_API_KEY)
                    .header("x-user-agent", "grpc-web-javascript/0.1")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
            check(response.statusCode() == 200) { "BotGuard request returned HTTP ${response.statusCode()}" }
            response.body()
        }

        private fun parseChallengeData(raw: String): String {
            val scrambled = json.parseToJsonElement(raw).jsonArray
            val challenge = if (scrambled.size > 1 && (scrambled[1] as? JsonPrimitive)?.isString == true) {
                json.parseToJsonElement(descramble(scrambled[1].jsonPrimitive.content)).jsonArray
            } else {
                scrambled[0].jsonArray
            }
            val safeScript = (challenge[1] as? JsonArray)?.firstOrNull { (it as? JsonPrimitive)?.isString == true } ?: JsonNull
            val trustedResourceUrl = (challenge[2] as? JsonArray)?.firstOrNull { (it as? JsonPrimitive)?.isString == true } ?: JsonNull
            return JsonObject(
                mapOf(
                    "messageId" to challenge[0],
                    "interpreterJavascript" to JsonObject(
                        mapOf(
                            "privateDoNotAccessOrElseSafeScriptWrappedValue" to safeScript,
                            "privateDoNotAccessOrElseTrustedResourceUrlWrappedValue" to trustedResourceUrl,
                        ),
                    ),
                    "interpreterHash" to challenge[3],
                    "program" to challenge[4],
                    "globalName" to challenge[5],
                    "clientExperimentsStateBlob" to challenge[7],
                ),
            ).toString()
        }

        private fun parseIntegrityTokenData(raw: String): Pair<String, Long> {
            val fields = json.parseToJsonElement(raw).jsonArray
            val bytes = Base64.getDecoder().decode(normalizeBase64(fields[0].jsonPrimitive.content))
            val jsBytes = "new Uint8Array([" + bytes.joinToString(",") { (it.toInt() and 0xff).toString() } + "])"
            return jsBytes to fields[1].jsonPrimitive.long
        }

        private fun descramble(value: String): String =
            Base64.getDecoder().decode(normalizeBase64(value)).map { (it + 97).toByte() }.toByteArray().decodeToString()

        private fun normalizeBase64(value: String) = value.replace('-', '+').replace('_', '/').replace('.', '=')

        private const val PAGE_URL = "https://www.youtube.com/convx-botguard"
        private const val PAGE_TIMEOUT_MS = 15_000L
        private const val INITIALIZATION_TIMEOUT_MS = 60_000L
        private const val TOKEN_TIMEOUT_MS = 30_000L
        private const val TOKEN_EXPIRY_SAFETY_SECONDS = 10 * 60L
        private const val MIN_TOKEN_LIFETIME_SECONDS = 60L
        private const val REQUEST_KEY = "O43z0dpjhgX20SCx4KAo"
        private const val GOOGLE_API_KEY = "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val CREATE_URL = "https://www.youtube.com/api/jnn/v1/Create"
        private const val GENERATE_IT_URL = "https://www.youtube.com/api/jnn/v1/GenerateIT"
    }
}
