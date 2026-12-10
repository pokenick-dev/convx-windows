package com.convx.music.desktop

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Sign-in with a browser that ignores the page it was given (Opera GX opened only an empty window): Convx
 * must open the Google sign-in itself through DevTools. Uses the installed Edge, headless, with its own
 * throwaway profile.
 */
class BrowserSignInTest {
    @Test
    fun opensTheSignInPageWhenTheBrowserDidNot() {
        if (installedChromiumBrowsers().isEmpty()) return
        System.setProperty("convx.signin.forceDevtoolsNavigation", "true")
        System.setProperty("convx.signin.headless", "true")
        val profile = Files.createTempDirectory("convx-signin-test")
        val signIn = BrowserSignIn(profile)
        val statuses = mutableListOf<String>()
        val job = CoroutineScope(Dispatchers.IO).launch { runCatching { signIn.signIn { statuses += it } } }
        try {
            val http = HttpClient.newHttpClient()
            val deadline = System.currentTimeMillis() + 30_000
            var urls = emptyList<String>()
            while (System.currentTimeMillis() < deadline) {
                val port = signIn.devToolsPort
                if (port != 0) {
                    urls = runCatching {
                        val body = http.send(
                            HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/json/list")).build(),
                            HttpResponse.BodyHandlers.ofString(),
                        ).body()
                        Regex("\"url\"\\s*:\\s*\"([^\"]+)\"").findAll(body).map { it.groupValues[1] }.toList()
                    }.getOrDefault(urls)
                    if (urls.any { it.startsWith("https://accounts.google.com") }) break
                }
                Thread.sleep(250)
            }
            assertTrue(urls.any { it.startsWith("https://accounts.google.com") }, "sign-in page never opened; tabs: $urls, status: $statuses")
            assertEquals("Inicia sesión con tu cuenta de Google en la ventana de ${signIn.browserName}.", statuses.last())
        } finally {
            runBlocking { job.cancelAndJoin() }
            signIn.close()
            System.clearProperty("convx.signin.forceDevtoolsNavigation")
            System.clearProperty("convx.signin.headless")
            Thread.sleep(1_000)
            profile.toFile().deleteRecursively()
        }
    }

    @Test
    fun operaVersionFoldersCompareByNumber() {
        assertTrue(compareVersions("117.0.5408.197", "99.0.4788.77") > 0)
        assertTrue(compareVersions("117.0.5408.197", "117.0.5408.47") > 0)
        assertEquals(0, compareVersions("1.2", "1.2.0"))
    }
}
