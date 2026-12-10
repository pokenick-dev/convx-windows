package com.convx.music.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Remote control for the smoke test (`scripts/smoke.ps1`). Off unless the CONVX_SMOKE_DIR environment variable
 * names a folder; then the app runs the commands appended to `<dir>/commands.txt` (one per line, "name argument")
 * and writes what it is doing to `<dir>/state.json` twice a second. Parts of the app register the commands they
 * handle and the values they report, so each command goes through the same code as the real click or key.
 *
 * Values are read from live state (flows, snapshot state), never from a composition: a hidden window stops
 * recomposing, and the smoke test must see what really happens then.
 */
internal object DesktopSmoke {
    val directory: Path? = System.getenv("CONVX_SMOKE_DIR")?.takeIf(String::isNotBlank)?.let { Path.of(it) }
    val enabled: Boolean get() = directory != null

    private val handlers = ConcurrentHashMap<String, (String) -> Unit>()
    private val reporters = ConcurrentHashMap<String, () -> Any?>()
    private val counters = ConcurrentHashMap<String, AtomicInteger>()
    /** One line per command read: "ok name", "error name: message" or "unknown name". */
    private val results = CopyOnWriteArrayList<String>()
    @Volatile private var started = false

    /** Registers a command; closing the result removes it (the part of the app that handles it went away). */
    fun handle(name: String, handler: (argument: String) -> Unit): AutoCloseable {
        handlers[name] = handler
        return AutoCloseable { handlers.remove(name, handler) }
    }

    fun report(key: String, value: () -> Any?): AutoCloseable {
        reporters[key] = value
        return AutoCloseable { reporters.remove(key, value) }
    }

    fun count(key: String) {
        if (enabled) counters.computeIfAbsent(key) { AtomicInteger() }.incrementAndGet()
    }

    fun start() {
        val dir = directory ?: return
        if (started) return
        started = true
        Files.createDirectories(dir)
        val commands = dir.resolve("commands.txt")
        val state = dir.resolve("state.json")
        Thread({
            var read = 0
            while (true) {
                runCatching {
                    val lines = if (Files.exists(commands)) Files.readAllLines(commands) else emptyList()
                    // Only whole lines: the script may be writing the last one.
                    val complete = if (Files.exists(commands) && !Files.readString(commands).endsWith("\n")) lines.dropLast(1) else lines
                    while (read < complete.size) {
                        val line = complete[read++].trim()
                        if (line.isNotEmpty()) run(line)
                    }
                    val snapshot = onEdt { reporters.entries.associate { (key, value) -> key to runCatching(value).getOrElse { "error: $it" } } }
                    val json = JsonObject(
                        snapshot.mapValues { toJson(it.value) } + mapOf(
                            "pid" to JsonPrimitive(ProcessHandle.current().pid()),
                            "version" to JsonPrimitive(System.getProperty("jpackage.app-version") ?: "desarrollo"),
                            "counters" to JsonObject(counters.mapValues { JsonPrimitive(it.value.get()) }),
                            "commands" to JsonArray(results.map(::JsonPrimitive)),
                        ),
                    )
                    val temporary = dir.resolve("state.json.tmp")
                    Files.writeString(temporary, json.toString())
                    Files.move(temporary, state, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                }.onFailure { System.err.println("[smoke] $it") }
                Thread.sleep(500)
            }
        }, "convx-smoke").apply { isDaemon = true }.start()
        System.err.println("[smoke] control on: $dir")
    }

    private fun run(line: String) {
        val name = line.substringBefore(' ')
        val argument = line.substringAfter(' ', "").trim()
        val handler = handlers[name]
        if (handler == null) {
            results += "unknown $name"
            return
        }
        val outcome = runCatching { onEdt { handler(argument) } }
        results += outcome.fold({ "ok $name" }, { "error $name: ${it.message ?: it}" })
        System.err.println("[smoke] ${results.last()}")
    }

    private fun <T> onEdt(block: () -> T): T {
        if (java.awt.EventQueue.isDispatchThread()) return block()
        var result: Result<T>? = null
        java.awt.EventQueue.invokeAndWait { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun toJson(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is Map<*, *> -> JsonObject(value.entries.associate { it.key.toString() to toJson(it.value) })
        is Iterable<*> -> JsonArray(value.map(::toJson))
        else -> JsonPrimitive(value.toString())
    }
}

/** A smoke command handled while this composable is shown; no-op when the smoke control is off. */
@Composable
internal fun SmokeCommand(name: String, handler: (argument: String) -> Unit) {
    if (!DesktopSmoke.enabled) return
    val current by rememberUpdatedState(handler)
    DisposableEffect(name) {
        val registration = DesktopSmoke.handle(name) { current(it) }
        onDispose { registration.close() }
    }
}

/** A value the smoke test reads; [value] must read live state (it runs outside composition). */
@Composable
internal fun SmokeReport(key: String, value: () -> Any?) {
    if (!DesktopSmoke.enabled) return
    val current by rememberUpdatedState(value)
    DisposableEffect(key) {
        val registration = DesktopSmoke.report(key) { current() }
        onDispose { registration.close() }
    }
}

/** Counts artwork loads by scheme ("artwork.ok.file", "artwork.error.http", …): did Coil really show the covers? */
internal object SmokeArtworkListener : coil3.EventListener() {
    override fun onSuccess(request: coil3.request.ImageRequest, result: coil3.request.SuccessResult) {
        DesktopSmoke.count("artwork.ok.${scheme(request.data)}")
    }

    override fun onError(request: coil3.request.ImageRequest, result: coil3.request.ErrorResult) {
        DesktopSmoke.count("artwork.error.${scheme(request.data)}")
        System.err.println("[smoke] artwork failed: ${request.data} (${result.throwable})")
    }

    private fun scheme(data: Any): String = data.toString().substringBefore(':').takeIf { it.length in 2..12 } ?: "other"
}
