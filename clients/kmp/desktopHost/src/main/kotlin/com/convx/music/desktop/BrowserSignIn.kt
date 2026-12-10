package com.convx.music.desktop

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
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
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

internal class SignInWindowClosedException : Exception("Ventana de inicio de sesión cerrada.")

internal data class BrowserSignInCredentials(
    val cookie: String,
    val visitorData: String,
    val dataSyncId: String?,
)

/**
 * Opens the user's Chromium browser (default browser when compatible, otherwise Edge) with a
 * Convx-only profile on the Google sign-in page, then reads that profile's YouTube session through
 * the local DevTools port once sign-in finishes. The user's normal browser profile is never touched.
 */
internal class BrowserSignIn {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()
    private val json = Json { ignoreUnknownKeys = true }
    @Volatile private var process: Process? = null

    var browserName: String = "el navegador"
        private set

    suspend fun signIn(onStatus: (String) -> Unit): BrowserSignInCredentials {
        val candidates = browserCandidates()
        if (candidates.isEmpty()) error("No se encontró Edge, Chrome ni otro navegador compatible.")
        var lastError: Throwable? = null
        for (browser in candidates) {
            val port = ServerSocket(0).use { it.localPort }
            try {
                browserName = browser.name
                onStatus("Abriendo ${browser.name}…")
                launch(browser, port)
                withTimeout(DEVTOOLS_STARTUP_TIMEOUT_MS) { awaitDevTools(port) }
                onStatus("Inicia sesión con tu cuenta de Google en la ventana de ${browser.name}.")
                return awaitSession(port)
            } catch (cancellation: CancellationException) {
                if (cancellation is kotlinx.coroutines.TimeoutCancellationException) {
                    lastError = cancellation
                    close()
                    continue
                }
                close()
                throw cancellation
            } catch (error: Exception) {
                close()
                throw error
            }
        }
        throw IllegalStateException("No se pudo controlar el navegador.", lastError)
    }

    fun close() {
        process?.let { running ->
            runCatching { running.toHandle().descendants().forEach { it.destroy() } }
            running.destroy()
        }
        process = null
    }

    /** Forgets the Google session kept in the Convx sign-in profile (used on sign-out). */
    fun clearProfile() {
        close()
        runCatching { profileDirectory.toFile().deleteRecursively() }
    }

    private fun launch(browser: Browser, port: Int) {
        Files.createDirectories(profileDirectory)
        process = ProcessBuilder(
            browser.executable,
            "--remote-debugging-port=$port",
            "--remote-allow-origins=http://127.0.0.1:$port",
            "--user-data-dir=${profileDirectory.toAbsolutePath()}",
            "--no-first-run",
            "--no-default-browser-check",
            "--disable-features=msEdgeSignInCTA,EdgeSignInCTA",
            "--window-size=520,760",
            "--app=$LOGIN_URL",
        ).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
    }

    private suspend fun awaitDevTools(port: Int) {
        while (true) {
            if (runCatching { get("http://127.0.0.1:$port/json/version") }.isSuccess) return
            delay(300)
        }
    }

    private suspend fun awaitSession(port: Int): BrowserSignInCredentials {
        var missingSince = 0L
        while (true) {
            delay(POLL_MS)
            val version = runCatching { get("http://127.0.0.1:$port/json/version") }.getOrNull()
            if (version == null) {
                // The user closed the window.
                if (missingSince == 0L) missingSince = System.currentTimeMillis()
                if (System.currentTimeMillis() - missingSince > 3_000L) {
                    throw SignInWindowClosedException()
                }
                continue
            }
            missingSince = 0L
            val browserSocket = json.parseToJsonElement(version).jsonObject["webSocketDebuggerUrl"]
                ?.jsonPrimitive?.contentOrNull ?: continue
            val cookies = runCatching {
                cdp(browserSocket, "Storage.getCookies")["cookies"]?.jsonArray.orEmptyArray()
            }.getOrNull() ?: continue
            val youtubeCookies = cookies.mapNotNull { it as? JsonObject }
                .filter { cookie ->
                    val domain = cookie.string("domain").orEmpty().trimStart('.')
                    domain == "youtube.com" || domain.endsWith(".youtube.com")
                }
            val names = youtubeCookies.mapNotNull { it.string("name") }.toSet()
            if ("SAPISID" !in names || "__Secure-3PAPISID" !in names) continue
            val cookieHeader = youtubeCookies
                .distinctBy { it.string("name") }
                .joinToString("; ") { "${it.string("name")}=${it.string("value")}" }

            val (visitorData, dataSyncId) = readPageConfig(port)
            if (visitorData.isNullOrBlank()) continue
            close()
            return BrowserSignInCredentials(cookieHeader, visitorData, dataSyncId)
        }
    }

    /** Reads VISITOR_DATA / DATASYNC_ID from the YouTube Music tab once the sign-in redirect lands there. */
    private suspend fun readPageConfig(port: Int): Pair<String?, String?> {
        val targets = runCatching { json.parseToJsonElement(get("http://127.0.0.1:$port/json/list")).jsonArray }
            .getOrNull() ?: return null to null
        val page = targets.mapNotNull { it as? JsonObject }.firstOrNull {
            it.string("type") == "page" && it.string("url").orEmpty().startsWith("https://music.youtube.com")
        } ?: return null to null
        val socket = page.string("webSocketDebuggerUrl") ?: return null to null
        val result = runCatching {
            cdp(socket, "Runtime.evaluate", buildJsonObject {
                put("expression", CONFIG_SCRIPT)
                put("returnByValue", true)
            })
        }.getOrNull() ?: return null to null
        val value = result["result"]?.jsonObject?.string("value") ?: return null to null
        val fields = runCatching { json.parseToJsonElement(value).jsonArray }.getOrNull() ?: return null to null
        val visitorData = fields.getOrNull(0)?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank)
        val dataSyncId = fields.getOrNull(1)?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank)
        return visitorData to dataSyncId
    }

    private suspend fun get(url: String): String = withContext(Dispatchers.IO) {
        val response = http.send(
            HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3)).GET().build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        check(response.statusCode() == 200) { "DevTools HTTP ${response.statusCode()}" }
        response.body()
    }

    /** One DevTools Protocol request over a short-lived WebSocket. */
    private suspend fun cdp(socketUrl: String, method: String, params: JsonObject = JsonObject(emptyMap())): JsonObject {
        val reply = CompletableFuture<String>()
        val buffer = StringBuilder()
        val socket = http.newWebSocketBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .buildAsync(URI.create(socketUrl), object : WebSocket.Listener {
                override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
                    buffer.append(data)
                    if (last) {
                        val message = buffer.toString()
                        buffer.clear()
                        if (message.contains("\"id\":1,") || message.contains("\"id\":1}")) reply.complete(message)
                    }
                    webSocket.request(1)
                    return null
                }

                override fun onError(webSocket: WebSocket, error: Throwable) {
                    reply.completeExceptionally(error)
                }
            }).await()
        try {
            val request = buildJsonObject {
                put("id", 1)
                put("method", method)
                put("params", params)
            }
            socket.sendText(request.toString(), true).await()
            val message = withTimeout(5_000L) { reply.await() }
            val parsed = json.parseToJsonElement(message).jsonObject
            parsed["error"]?.let { error("DevTools: $it") }
            return parsed["result"]?.jsonObject ?: JsonObject(emptyMap())
        } finally {
            runCatching { socket.sendClose(WebSocket.NORMAL_CLOSURE, "").await() }
            socket.abort()
        }
    }

    private data class Browser(val name: String, val executable: String)

    private fun browserCandidates(): List<Browser> {
        val result = mutableListOf<Browser>()
        defaultBrowser()?.let(result::add)
        knownBrowsers().forEach { browser -> if (result.none { it.executable.equals(browser.executable, true) }) result += browser }
        return result
    }

    /** The default browser, when it is Chromium-based (it must accept DevTools flags). */
    private fun defaultBrowser(): Browser? = runCatching {
        val progId = Advapi32Util.registryGetStringValue(
            WinReg.HKEY_CURRENT_USER,
            "Software\\Microsoft\\Windows\\Shell\\Associations\\UrlAssociations\\https\\UserChoice",
            "ProgId",
        )
        val command = Advapi32Util.registryGetStringValue(WinReg.HKEY_CLASSES_ROOT, "$progId\\shell\\open\\command", "")
        val executable = Regex("^\"([^\"]+)\"|^(\\S+)").find(command.trim())?.let { match ->
            match.groupValues[1].ifEmpty { match.groupValues[2] }
        } ?: return null
        val file = File(executable)
        if (!file.isFile) return null
        val name = when (file.name.lowercase()) {
            "msedge.exe" -> "Microsoft Edge"
            "chrome.exe" -> "Google Chrome"
            "brave.exe" -> "Brave"
            "vivaldi.exe" -> "Vivaldi"
            "opera.exe", "launcher.exe" -> if (executable.contains("opera", true)) "Opera" else return null
            else -> return null
        }
        // Opera's launcher re-spawns itself; use the real browser binary next to it when present.
        val resolved = if (file.name.equals("launcher.exe", true)) {
            file.parentFile.listFiles()?.filter { it.isDirectory }?.sortedDescending()
                ?.map { File(it, "opera.exe") }?.firstOrNull { it.isFile }?.absolutePath ?: executable
        } else executable
        Browser(name, resolved)
    }.getOrNull()

    private fun knownBrowsers(): List<Browser> =
        installedChromiumBrowsers().map { (name, executable) -> Browser(name, executable) }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonArray?.orEmptyArray(): JsonArray = this ?: JsonArray(emptyList())

    companion object {
        private val profileDirectory: Path = DesktopPaths.dataDirectory.resolve("signin-profile")
        private const val POLL_MS = 1_500L
        private const val DEVTOOLS_STARTUP_TIMEOUT_MS = 20_000L
        private const val LOGIN_URL = "https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fmusic.youtube.com"
        private const val CONFIG_SCRIPT =
            "(function(){var c=(window.yt&&window.yt.config_)||{};return JSON.stringify([c.VISITOR_DATA||'',c.DATASYNC_ID||'']);})()"
    }
}

/** Chromium browsers at their standard install paths (Edge first: it ships with Windows), as name to executable. */
internal fun installedChromiumBrowsers(): List<Pair<String, String>> {
    val programFiles = System.getenv("ProgramFiles") ?: "C:\\Program Files"
    val programFilesX86 = System.getenv("ProgramFiles(x86)") ?: "C:\\Program Files (x86)"
    val localAppData = System.getenv("LOCALAPPDATA").orEmpty()
    return listOf(
        "Microsoft Edge" to "$programFilesX86\\Microsoft\\Edge\\Application\\msedge.exe",
        "Microsoft Edge" to "$programFiles\\Microsoft\\Edge\\Application\\msedge.exe",
        "Google Chrome" to "$programFiles\\Google\\Chrome\\Application\\chrome.exe",
        "Google Chrome" to "$localAppData\\Google\\Chrome\\Application\\chrome.exe",
        "Brave" to "$programFiles\\BraveSoftware\\Brave-Browser\\Application\\brave.exe",
    ).filter { File(it.second).isFile }
}
