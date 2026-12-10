package com.convx.music.desktop

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * A windowless Chromium (Edge ships with Windows) with a throwaway profile, driven over the DevTools
 * Protocol through one page. Used as a real JavaScript engine by BotGuard and the stream signature solver.
 */
internal class HeadlessChromium private constructor(
    private val process: Process,
    private val profile: Path,
    val page: CdpConnection,
) {
    /** Stops the browser and removes its profile once its files are released. */
    fun close() {
        page.close()
        shutDown(process, profile)
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val http: HttpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
        private const val PROFILE_PREFIX = "convx-botguard-"
        private const val BROWSER_TIMEOUT_MS = 20_000L

        suspend fun launch(userAgent: String): HeadlessChromium {
            val executable = installedChromiumBrowsers().firstOrNull()?.second
                ?: error("No Chromium browser (Edge/Chrome) is installed")
            val port = ServerSocket(0).use { it.localPort }
            deleteStaleProfiles()
            val profile = Files.createTempDirectory(PROFILE_PREFIX)
            val process = withContext(Dispatchers.IO) {
                ProcessBuilder(
                    executable,
                    "--headless=new",
                    "--remote-debugging-port=$port",
                    "--remote-allow-origins=http://127.0.0.1:$port",
                    "--user-data-dir=${profile.toAbsolutePath()}",
                    "--no-first-run",
                    "--no-default-browser-check",
                    "--disable-extensions",
                    "--disable-sync",
                    "--mute-audio",
                    "--disable-blink-features=AutomationControlled",
                    "--user-agent=$userAgent",
                    "about:blank",
                ).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            }
            try {
                val pageSocket = withTimeout(BROWSER_TIMEOUT_MS) { awaitPageSocket(port) }
                return HeadlessChromium(process, profile, CdpConnection.open(pageSocket))
            } catch (error: Throwable) {
                shutDown(process, profile)
                throw error
            }
        }

        private fun shutDown(process: Process, profile: Path) {
            val tree = process.descendants().toList() + process.toHandle()
            tree.forEach { it.destroy() }
            tree.forEach { runCatching { it.onExit().get(3, TimeUnit.SECONDS) } }
            tree.filter { it.isAlive }.forEach { it.destroyForcibly() }
            runCatching { profile.toFile().deleteRecursively() }
        }

        /** Profiles left behind by a session that could not clean up (e.g. the app was killed). */
        private fun deleteStaleProfiles() {
            val temp = File(System.getProperty("java.io.tmpdir"))
            temp.listFiles { file -> file.isDirectory && file.name.startsWith(PROFILE_PREFIX) }
                ?.forEach { runCatching { it.deleteRecursively() } }
        }

        private suspend fun awaitPageSocket(port: Int): String {
            while (true) {
                val targets = runCatching { get("http://127.0.0.1:$port/json/list") }.getOrNull()
                val socket = targets?.let { runCatching { json.parseToJsonElement(it).jsonArray }.getOrNull() }
                    ?.mapNotNull { it as? JsonObject }
                    ?.firstOrNull { (it["type"] as? JsonPrimitive)?.contentOrNull == "page" }
                    ?.let { (it["webSocketDebuggerUrl"] as? JsonPrimitive)?.contentOrNull }
                if (socket != null) return socket
                delay(200)
            }
        }

        private suspend fun get(url: String): String = withContext(Dispatchers.IO) {
            val response = http.send(
                HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3)).GET().build(),
                HttpResponse.BodyHandlers.ofString(),
            )
            check(response.statusCode() == 200) { "DevTools HTTP ${response.statusCode()}" }
            response.body()
        }
    }
}

/** A long-lived DevTools Protocol connection to one page: request/response by id, plus Fetch events. */
internal class CdpConnection private constructor() {
    private val json = Json { ignoreUnknownKeys = true }
    private val nextId = AtomicInteger(0)
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<JsonObject>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var requestPaused: (suspend (requestId: String, url: String) -> Unit)? = null
    private lateinit var socket: WebSocket

    fun onRequestPaused(handler: suspend (requestId: String, url: String) -> Unit) {
        requestPaused = handler
    }

    /** Sends a command and waits for its result; DevTools errors become exceptions. */
    suspend fun call(method: String, params: JsonObject = JsonObject(emptyMap()), timeoutMs: Long = 10_000L): JsonObject {
        val id = nextId.incrementAndGet()
        val reply = CompletableDeferred<JsonObject>()
        pending[id] = reply
        try {
            socket.sendText(buildJsonObject { put("id", id); put("method", method); put("params", params) }.toString(), true).await()
            val message = withTimeout(timeoutMs) { reply.await() }
            message["error"]?.let { error("DevTools $method: $it") }
            return message["result"]?.jsonObject ?: JsonObject(emptyMap())
        } finally {
            pending.remove(id)
        }
    }

    /** Fire-and-forget command (used from the event handler, which must not block the socket). */
    suspend fun send(method: String, params: JsonObject) {
        runCatching { call(method, params) }
    }

    /** Evaluates JavaScript, awaiting a returned promise, and returns its value as a string. */
    suspend fun evaluate(expression: String, timeoutMs: Long): String {
        val result = call(
            "Runtime.evaluate",
            buildJsonObject {
                put("expression", expression)
                put("awaitPromise", true)
                put("returnByValue", true)
            },
            timeoutMs,
        )
        result["exceptionDetails"]?.jsonObject?.let { details ->
            val description = details["exception"]?.jsonObject?.get("description")?.jsonPrimitive?.contentOrNull
                ?: details["exception"]?.jsonObject?.get("value")?.jsonPrimitive?.contentOrNull
                ?: details["text"]?.jsonPrimitive?.contentOrNull
            error("JavaScript failed: ${description?.take(300)}")
        }
        val value = result["result"]?.jsonObject?.get("value")
        return (value as? JsonPrimitive)?.contentOrNull ?: value.toString()
    }

    suspend fun waitFor(condition: String, timeoutMs: Long) {
        withTimeout(timeoutMs) {
            while (true) {
                val ready = runCatching { evaluate("Boolean($condition)", 3_000L) }.getOrNull()
                if (ready == "true") return@withTimeout
                delay(150)
            }
        }
    }

    fun close() {
        scope.cancel()
        if (::socket.isInitialized) runCatching { socket.abort() }
        pending.values.forEach { it.cancel() }
    }

    private fun dispatch(message: String) {
        val parsed = runCatching { json.parseToJsonElement(message).jsonObject }.getOrNull() ?: return
        val id = (parsed["id"] as? JsonPrimitive)?.int
        if (id != null) {
            pending[id]?.complete(parsed)
            return
        }
        if ((parsed["method"] as? JsonPrimitive)?.contentOrNull == "Fetch.requestPaused") {
            val params = parsed["params"]?.jsonObject ?: return
            val requestId = params["requestId"]?.jsonPrimitive?.contentOrNull ?: return
            val url = params["request"]?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull.orEmpty()
            val handler = requestPaused ?: return
            scope.launch { handler(requestId, url) }
        }
    }

    companion object {
        suspend fun open(socketUrl: String): CdpConnection {
            val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
            val connection = CdpConnection()
            val buffer = StringBuilder()
            connection.socket = http.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .buildAsync(URI.create(socketUrl), object : WebSocket.Listener {
                    override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                        buffer.append(data)
                        if (last) {
                            val message = buffer.toString()
                            buffer.clear()
                            connection.dispatch(message)
                        }
                        webSocket.request(1)
                        return null
                    }

                    override fun onError(webSocket: WebSocket, error: Throwable) {
                        connection.pending.values.forEach { it.completeExceptionally(error) }
                    }
                }).await()
            return connection
        }
    }
}
