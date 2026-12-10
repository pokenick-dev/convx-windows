package com.convx.music.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.convx.music.catalog.CatalogAlbumReference
import com.convx.music.catalog.CatalogArtist
import com.convx.music.catalog.CatalogEntry
import com.convx.music.catalog.CatalogId
import com.convx.music.catalog.CatalogSection
import com.convx.music.catalog.presentation.CatalogScreenState
import com.convx.storage.domain.NetworkProtocol
import com.convx.storage.domain.NetworkServer
import com.convx.storage.domain.NetworkTrack
import com.convx.storage.domain.RemotePath
import com.convx.storage.domain.SourceCredentials
import com.convx.storage.presentation.NETWORK_MUSIC_PROVIDER
import com.convx.storage.presentation.NetworkLibraryStateHolder

/**
 * "Música en red": SMB shares and WebDAV folders. Pick a server, walk its folders (or scan it whole) and
 * play the files with the same rows, menus and player as everything else.
 */
@Composable
internal fun NetworkMusicPage(
    holder: NetworkLibraryStateHolder,
    actions: BrowserActions,
    playingTrackId: String?,
    bottomInset: Dp,
    modifier: Modifier = Modifier,
) {
    val state by holder.state.collectAsState()
    LaunchedEffect(holder) { if (!holder.state.value.ready) holder.load() }
    var editing by remember { mutableStateOf<ServerDraft?>(null) }
    var removing by remember { mutableStateOf<NetworkServer?>(null) }
    val selected = state.sources.firstOrNull { it.id == state.selectedId }
    // Open the first server by itself (also right after adding the first one or removing the open one).
    LaunchedEffect(state.ready, state.selectedId, state.sources.map { it.id }) {
        if (state.ready && state.selectedId == null) state.sources.firstOrNull()?.let { holder.browse(it.id) }
    }
    val entries = remember(state.tracks) { state.tracks.map { it.toCatalogTrack() } }
    val folders = state.entries.filter { it.directory }

    CatalogPage(
        state = CatalogScreenState(
            sections = if (entries.isEmpty()) emptyList() else listOf(CatalogSection("network-tracks", "", entries)),
            pageTitle = "Música en red",
        ),
        mode = PageMode.LIBRARY,
        title = "Música en red",
        actions = actions,
        playingTrackId = playingTrackId,
        bottomInset = bottomInset,
        modifier = modifier,
        headerExtra = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                CxText(
                    when {
                        state.busy -> "Conectando…"
                        state.sources.isEmpty() -> "Añade un servidor SMB (carpeta compartida) o WebDAV con tu música"
                        selected == null -> "Elige un servidor"
                        state.truncated -> "${songCount(state.tracks.size)} (se alcanzó el límite del escaneo)"
                        else -> "${songCount(state.tracks.size)} en «${(listOf(selected.name) + state.folder.split('/').filter(String::isNotBlank)).joinToString(" / ")}»"
                    },
                    size = 13.sp,
                    color = Cx.SecondaryLabel,
                )
                if (state.sources.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.sources.forEach { source ->
                            ServerChip(source, source.id == state.selectedId) { holder.browse(source.id) }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (entries.isNotEmpty()) {
                        PillButton("Reproducir", "play.fill", { actions.playTracks(entries, 0, false) }, filled = true)
                        PillButton("Aleatorio", "shuffle", { actions.playTracks(entries, entries.indices.random(), true) }, filled = false)
                    }
                    PillButton("Añadir servidor", "plus", { editing = ServerDraft() }, filled = entries.isEmpty() && state.sources.isEmpty())
                    if (selected != null) {
                        PillButton("Escanear todo", "arrow.clockwise", { holder.scan(selected.id) }, filled = false, enabled = !state.busy)
                        PillButton("Editar", "pencil", { editing = ServerDraft.of(selected) }, filled = false)
                        PillButton("Quitar", "trash", { removing = selected }, filled = false)
                    }
                }
                if (selected != null && (state.folder.isNotBlank() || folders.isNotEmpty())) {
                    FolderList(
                        folder = state.folder,
                        folders = folders.map { it.name to it.path },
                        onUp = { holder.browse(selected.id, RemotePath.parent(state.folder)) },
                        onOpen = { path -> holder.browse(selected.id, path) },
                    )
                }
                if (editing == null) state.message?.let { NetworkMessage(it) }
            }
        },
        emptyContent = {
            Box(Modifier.fillMaxWidth().padding(top = 40.dp), contentAlignment = Alignment.Center) {
                CxText(
                    when {
                        state.busy -> "Conectando…"
                        state.sources.isEmpty() -> "Todavía no hay servidores. Pulsa «Añadir servidor»."
                        selected == null -> "Elige un servidor de la lista."
                        else -> "No hay archivos de audio en esta carpeta."
                    },
                    size = 14.sp,
                    color = Cx.SecondaryLabel,
                )
            }
        },
    )

    editing?.let { draft ->
        ServerDialog(
            draft = draft,
            busy = state.busy,
            message = state.message,
            onTest = { server -> holder.test(server) },
            onSave = { protocol, name, address, credentials ->
                holder.save(protocol, name, address, credentials, draft.id) { editing = null }
            },
            onDismiss = { editing = null },
        )
    }
    removing?.let { server ->
        ConfirmDialog(
            title = "¿Quitar «${server.name}»?",
            message = "Se olvidan su dirección y su contraseña en este equipo. Los archivos del servidor no se tocan.",
            confirmLabel = "Quitar",
            onConfirm = { holder.remove(server.id); removing = null },
            onDismiss = { removing = null },
        )
    }
}

/** What the add/edit dialog starts from; [id] is null for a new server. */
internal data class ServerDraft(
    val id: String? = null,
    val protocol: NetworkProtocol = NetworkProtocol.SMB,
    val name: String = "",
    val address: String = "",
    val username: String = "",
    val password: String = "",
    val domain: String = "",
) {
    companion object {
        fun of(server: NetworkServer) = ServerDraft(
            id = server.id,
            protocol = server.protocol,
            name = server.name,
            address = when (server) {
                is NetworkServer.Smb -> "\\\\${server.host}${if (server.port == 445) "" else ":${server.port}"}\\${server.share}" +
                    (if (server.folder.isBlank()) "" else "\\" + server.folder.replace('/', '\\'))
                is NetworkServer.WebDav -> server.address
            },
            username = server.credentials.username,
            password = server.credentials.password,
            domain = server.credentials.domain,
        )
    }
}

@Composable
internal fun ServerDialog(
    draft: ServerDraft,
    busy: Boolean,
    message: String?,
    onTest: (NetworkServer) -> Unit,
    onSave: (NetworkProtocol, String, String, SourceCredentials) -> Unit,
    onDismiss: () -> Unit,
) {
    var protocol by remember { mutableStateOf(draft.protocol) }
    var name by remember { mutableStateOf(draft.name) }
    var address by remember { mutableStateOf(draft.address) }
    var username by remember { mutableStateOf(draft.username) }
    var password by remember { mutableStateOf(draft.password) }
    var domain by remember { mutableStateOf(draft.domain) }
    var formError by remember { mutableStateOf<String?>(null) }
    fun credentials() = SourceCredentials(username.trim(), password, if (protocol == NetworkProtocol.SMB) domain.trim() else "")
    fun build(): NetworkServer? = try {
        NetworkServer.create(protocol, name.ifBlank { "Servidor" }, address, credentials()).also { formError = null }
    } catch (error: IllegalArgumentException) {
        formError = localizeNetworkMessage(error.message.orEmpty())
        null
    }

    DialogCard(onDismiss) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CxText(if (draft.id == null) "Añadir servidor" else "Editar servidor", size = 18.sp, weight = FontWeight.Bold, modifier = Modifier.weight(1f))
            IconButton("xmark", onDismiss, size = 30.dp, iconSize = 12.dp, tint = Cx.SecondaryLabel)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            CxText("Tipo", size = 13.sp, color = Cx.SecondaryLabel, modifier = Modifier.width(110.dp))
            CxSelect(
                options = listOf(NetworkProtocol.SMB to "SMB (carpeta compartida)", NetworkProtocol.WEBDAV to "WebDAV"),
                selected = protocol,
                onSelect = { protocol = it },
            )
        }
        FormField("Nombre", name, { name = it }, placeholder = "Mi NAS")
        FormField(
            "Dirección",
            address,
            { address = it },
            placeholder = if (protocol == NetworkProtocol.SMB) "\\\\servidor\\Música" else "https://servidor/remote.php/dav/files/yo/Música",
        )
        FormField("Usuario", username, { username = it }, placeholder = "Opcional")
        FormField("Contraseña", password, { password = it }, placeholder = "Opcional", secret = true)
        if (protocol == NetworkProtocol.SMB) FormField("Dominio", domain, { domain = it }, placeholder = "Opcional")
        formError?.let { CxText(it, size = 13.sp, color = Cx.Accent, maxLines = 3) } ?: message?.let { NetworkMessage(it) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
            PillButton(if (busy) "Probando…" else "Probar conexión", null, { build()?.let(onTest) }, filled = false, enabled = !busy && address.isNotBlank())
            PillButton("Cancelar", null, onDismiss, filled = false)
            PillButton("Guardar", null, {
                if (build() != null) onSave(protocol, name.ifBlank { "Servidor" }, address, credentials())
            }, filled = true, enabled = !busy && address.isNotBlank())
        }
    }
}

@Composable
private fun FormField(label: String, value: String, onChange: (String) -> Unit, placeholder: String, secret: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CxText(label, size = 13.sp, color = Cx.SecondaryLabel, modifier = Modifier.width(110.dp))
        val shape = RoundedCornerShape(10.dp)
        Box(
            Modifier.weight(1f).height(36.dp).clip(shape).background(Cx.Fill, shape).padding(horizontal = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) CxText(placeholder, size = 13.sp, color = Cx.TertiaryLabel)
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                textStyle = cxStyle(13.sp),
                cursorBrush = SolidColor(Cx.Accent),
                visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
                modifier = Modifier.fillMaxWidth().testTag("field:$label"),
            )
        }
    }
}

@Composable
private fun ServerChip(server: NetworkServer, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Row(
        Modifier.clip(shape).background(if (selected) Cx.Accent else Cx.CardSecondary, shape)
            .cxClickable(shape = shape, onClick = onClick).padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SfIcon(if (server.protocol == NetworkProtocol.SMB) "externaldrive.connected.to.line.below" else "globe", 12.dp, if (selected) androidx.compose.ui.graphics.Color.White else Cx.SecondaryLabel)
        Spacer(Modifier.width(6.dp))
        CxText(server.name, size = 12.sp, weight = FontWeight.SemiBold, modifier = Modifier.widthIn(max = 220.dp))
    }
}

@Composable
private fun FolderList(folder: String, folders: List<Pair<String, String>>, onUp: () -> Unit, onOpen: (String) -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().clip(shape).background(Cx.Card, shape)) {
        if (folder.isNotBlank()) FolderRow("arrow.turn.left.up", "Carpeta anterior", onUp)
        folders.forEach { (name, path) -> FolderRow("folder.fill", name) { onOpen(path) } }
    }
}

@Composable
private fun FolderRow(icon: String, label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().cxClickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SfIcon(icon, 14.dp, Cx.Accent)
        Spacer(Modifier.width(10.dp))
        CxText(label, size = 13.sp, modifier = Modifier.weight(1f))
        SfIcon("chevron.right", 10.dp, Cx.TertiaryLabel)
    }
}

private fun songCount(count: Int) = if (count == 1) "1 canción" else "$count canciones"

/** Good news in green, problems in the accent colour. */
@Composable
private fun NetworkMessage(raw: String) {
    val ok = raw in setOf("Connected", "Source saved", "Source removed")
    CxText(localizeNetworkMessage(raw), size = 13.sp, color = if (ok) Cx.Success else Cx.Accent, maxLines = 3)
}

/** A file on a server as a catalog track (provider "network_music", id = its convx-network address). */
internal fun NetworkTrack.toCatalogTrack() = CatalogEntry.Track(
    id = CatalogId(NETWORK_MUSIC_PROVIDER, id),
    title = title,
    artworkUrls = listOfNotNull(artwork),
    artists = listOf(CatalogArtist(null, artist.orEmpty())),
    album = album?.let { CatalogAlbumReference(null, it) },
    durationMillis = null,
    isExplicit = false,
    isVideo = false,
    isPlayable = true,
)

/** The shared module's messages (and the server-form checks) in Spanish. */
internal fun localizeNetworkMessage(message: String): String = when (message) {
    "Source saved" -> "Servidor guardado"
    "Source removed" -> "Servidor quitado"
    "Connected" -> "Conexión correcta"
    "Login failed. Check the username, password and domain." -> "No se pudo iniciar sesión. Revisa el usuario y la contraseña."
    "Could not access saved credentials. Your saved sources have been preserved." ->
        "No se pudieron leer las contraseñas guardadas. Tus servidores se conservan."
    "This source or file is no longer available." -> "Ese servidor o archivo ya no está disponible."
    "The source response exceeds the supported size." -> "La respuesta del servidor es demasiado grande."
    "The server returned an unsupported response." -> "El servidor devolvió una respuesta no compatible (¿es una carpeta WebDAV?)."
    "Check the server address and share or folder." -> "Revisa la dirección del servidor y la carpeta compartida."
    "Check the source name, address and login fields." -> "Revisa el nombre, la dirección y los datos de acceso."
    "Could not connect to this source. Check the server and network connection." ->
        "No se pudo conectar. Comprueba el servidor y la conexión de red."
    "Enter a server name" -> "Escribe un nombre para el servidor."
    "Enter an HTTP or HTTPS folder URL", "Enter a server folder URL" -> "Escribe la dirección de la carpeta (https://…)."
    "Enter an SMB server and share", "Enter the share name" -> "Escribe el servidor y la carpeta compartida (\\\\servidor\\carpeta)."
    "Invalid server port" -> "El puerto del servidor no es válido."
    "Enter credentials in the login fields" -> "Escribe el usuario y la contraseña en sus campos, no en la dirección."
    else -> message
}
