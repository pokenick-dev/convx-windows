package com.convx.music.desktop.ui

import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.convx.music.catalog.CatalogEntry
import com.convx.storage.domain.NetworkEntry
import com.convx.storage.domain.NetworkLibrary
import com.convx.storage.domain.NetworkLibraryRepository
import com.convx.storage.domain.NetworkServer
import com.convx.storage.domain.StorageError
import com.convx.storage.domain.StorageException
import com.convx.storage.presentation.NETWORK_MUSIC_PROVIDER
import com.convx.storage.presentation.NetworkLibraryStateHolder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A server in memory: "Discos/" with one song, and one song at the top. */
private class FakeLibrary(initial: List<NetworkServer> = emptyList()) : NetworkLibraryRepository {
    override val servers = MutableStateFlow(initial)
    var testFailure: StorageError? = null
    val browsed = mutableListOf<String>()
    override suspend fun loadServers() = servers.value
    override suspend fun save(server: NetworkServer) { servers.value = servers.value.filter { it.id != server.id } + server }
    override suspend fun delete(id: String) { servers.value = servers.value.filter { it.id != id } }
    override suspend fun test(server: NetworkServer) { testFailure?.let { throw StorageException(it) } }
    override suspend fun browse(id: String, folder: String): List<NetworkEntry> {
        browsed += folder
        return if (folder == "") listOf(NetworkEntry("Discos", "Discos", true), NetworkEntry("Ana - Arriba.mp3", "Ana - Arriba.mp3", false, 10))
        else listOf(NetworkEntry("Discos/Abajo.flac", "Abajo.flac", false, 10))
    }
    override suspend fun scan(id: String, maxTracks: Int) = NetworkLibrary(emptyList())
    override suspend fun readArtwork(uri: String, maxBytes: Int) = ByteArray(0)
}

@OptIn(ExperimentalTestApi::class)
class NetworkMusicUiTest {
    private var played: List<CatalogEntry.Track> = emptyList()
    private val actions = BrowserActions(
        openEntry = {}, playTracks = { t, _, _ -> played = t }, enqueue = {}, isSaved = { false },
        isPending = { false }, setSaved = { _, _ -> }, addToPlaylist = {}, loadMore = {}, goBack = {},
        selectHomeFilter = {}, selectSearchFilter = {}, retry = {},
    )

    private fun ComposeUiTest.show(library: FakeLibrary) = setContent {
        val scope = rememberCoroutineScope()
        val holder = remember { NetworkLibraryStateHolder(library, scope) }
        ConvxDesktopTheme { NetworkMusicPage(holder, actions, playingTrackId = null, bottomInset = 0.dp) }
    }

    @Test
    fun anSmbShareIsAddedBrowsedAndPlayed() = runComposeUiTest {
        val library = FakeLibrary()
        show(library)
        waitForIdle()
        onNodeWithText("Todavía no hay servidores", substring = true).assertExists()

        onNodeWithText("Añadir servidor").performClick()
        onNodeWithText("SMB (carpeta compartida)").assertExists()
        onNodeWithTag("field:Nombre").performTextInput("NAS de casa")
        onNodeWithTag("field:Dirección").performTextInput("\\\\nas\\Música\\Rock")
        onNodeWithTag("field:Usuario").performTextInput("ana")
        onNodeWithTag("field:Contraseña").performTextInput("secreta")
        onNodeWithTag("field:Dominio").assertExists()
        onNodeWithText("Guardar").performClick()
        waitForIdle()

        val saved = library.servers.value.single() as NetworkServer.Smb
        assertEquals(listOf("NAS de casa", "nas", "Música", "Rock", "ana", "secreta"),
            listOf(saved.name, saved.host, saved.share, saved.folder, saved.credentials.username, saved.credentials.password))
        onAllNodesWithText("Añadir servidor").assertCountEquals(1) // the dialog closed; only the page button is left

        // The new server opens by itself: its sub-folder and its song.
        waitUntil(timeoutMillis = 3_000) { onAllNodesWithText("Arriba").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Discos").assertExists()
        onNodeWithText("Ana", substring = false).assertExists()
        onNodeWithText("Discos").performClick()
        waitUntil(timeoutMillis = 3_000) { onAllNodesWithText("Abajo").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("1 canción en «NAS de casa / Discos»", substring = true).assertExists()
        onNodeWithText("Carpeta anterior").performClick()
        waitUntil(timeoutMillis = 3_000) { onAllNodesWithText("Arriba").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(listOf("", "Discos", ""), library.browsed)

        onNodeWithText("Reproducir").performClick()
        assertEquals(listOf("Arriba"), played.map { it.title })
        assertEquals(NETWORK_MUSIC_PROVIDER, played.single().id.providerId)
        assertTrue(played.single().id.value.startsWith("convx-network://${saved.id}/"), played.single().id.value)
    }

    @Test
    fun badAddressesAndFailedLoginsAreExplainedInSpanish() = runComposeUiTest {
        val library = FakeLibrary().apply { testFailure = StorageError.AUTHENTICATION }
        show(library)
        waitForIdle()
        onNodeWithText("Añadir servidor").performClick()
        onNodeWithTag("field:Dirección").performTextInput("//ana:clave@nas/Música")
        onNodeWithText("Guardar").performClick()
        onNodeWithText("Escribe el usuario y la contraseña en sus campos", substring = true).assertExists()
        assertTrue(library.servers.value.isEmpty(), "nothing saved")

        onNodeWithText("Cancelar").performClick()
        onNodeWithText("Añadir servidor").performClick()
        onNodeWithTag("field:Dirección").performTextInput("\\\\nas\\Música")
        onNodeWithText("Probar conexión").performClick()
        waitUntil(timeoutMillis = 3_000) { onAllNodesWithText("No se pudo iniciar sesión", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(library.servers.value.isEmpty(), "testing doesn't save")
    }

    @Test
    fun aServerIsEditedAndRemoved() = runComposeUiTest {
        val server = NetworkServer.create(com.convx.storage.domain.NetworkProtocol.SMB, "Viejo", "\\\\nas\\Música", com.convx.storage.domain.SourceCredentials("ana", "pw"))
        val library = FakeLibrary(listOf(server))
        show(library)
        waitUntil(timeoutMillis = 3_000) { onAllNodesWithText("Arriba").fetchSemanticsNodes().isNotEmpty() }

        onNodeWithText("Editar").performClick()
        onNodeWithText("Editar servidor").assertExists()
        onNodeWithTag("field:Nombre").performTextReplacement("Viejo NAS")
        onNodeWithText("Guardar").performClick()
        waitForIdle()
        assertEquals(listOf("Viejo NAS" to server.id), library.servers.value.map { it.name to it.id }, "same server, new name")
        assertEquals("pw", library.servers.value.single().credentials.password, "password kept")

        onNodeWithText("Quitar").performClick()
        onNodeWithText("¿Quitar «Viejo NAS»?").assertExists()
        onAllNodesWithText("Quitar")[1].performClick()
        waitForIdle()
        assertTrue(library.servers.value.isEmpty())
        onNodeWithText("Todavía no hay servidores", substring = true).assertExists()
    }
}
