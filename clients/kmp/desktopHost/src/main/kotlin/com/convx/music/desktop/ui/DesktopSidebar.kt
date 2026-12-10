package com.convx.music.desktop.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.sfsymbols.SfWeight
import com.convx.music.catalog.CatalogEntry
import com.convx.music.catalog.presentation.RemoteArtwork

enum class Destination(val title: String, val icon: String, val requiresAccount: Boolean = false) {
    HOME("Inicio", "house.fill"),
    EXPLORE("Novedades", "square.grid.2x2.fill"),
    CHARTS("Listas", "chart.bar.fill"),
    RADIO("Radio", "dot.radiowaves.left.and.right"),
    SEARCH("Buscar", "magnifyingglass"),
    RECENT("Recientes", "clock", requiresAccount = true),
    SONGS("Canciones", "music.note", requiresAccount = true),
    ALBUMS("Álbumes", "square.stack", requiresAccount = true),
    ARTISTS("Artistas", "music.microphone", requiresAccount = true),
    PLAYLISTS("Playlists", "music.note.list", requiresAccount = true),
    HISTORY("Historial", "clock.fill", requiresAccount = true),
    LOCAL("Música local", "desktopcomputer"),
    NETWORK("Música en red", "network"),
    DOWNLOADS("Descargas", "arrow.down.circle"),
    TOGETHER("Escuchar juntos", "person.2.fill"),
    STATS("Estadísticas", "chart.bar.fill"),
    MODULES("Módulos", "puzzlepiece.extension"),
    SETTINGS("Ajustes", "gearshape.fill"),
}

private val TopTabs = listOf(Destination.HOME, Destination.EXPLORE, Destination.CHARTS, Destination.RADIO)
private val LibraryLinks = listOf(Destination.RECENT, Destination.SONGS, Destination.ALBUMS, Destination.ARTISTS, Destination.PLAYLISTS, Destination.HISTORY, Destination.LOCAL, Destination.NETWORK, Destination.DOWNLOADS)

val SidebarWidth = 264.dp
private val TabHeight = 40.dp

@Composable
fun DesktopSidebar(
    selected: Destination,
    selectedPlaylistId: String?,
    onSelect: (Destination) -> Unit,
    query: String,
    onQueryChange: (String) -> Unit,
    onQuerySubmit: () -> Unit,
    searchFocus: FocusRequester,
    playlists: List<CatalogEntry.Playlist>,
    onOpenPlaylist: (CatalogEntry.Playlist) -> Unit,
    accountName: String?,
    accountStatus: String,
    accountActionLabel: String,
    accountActionEnabled: Boolean,
    onAccountAction: () -> Unit,
    modifier: Modifier = Modifier,
    /** Shown at the right of the wordmark (the update button). */
    headerExtra: @Composable () -> Unit = {},
) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier
            .width(SidebarWidth)
            .fillMaxHeight()
            .shadow(10.dp, shape)
            .clip(shape)
            .background(Cx.SidePanel, shape)
            .border(0.5.dp, Color.White.copy(alpha = 0.07f), shape),
    ) {
        // Wordmark
        Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 16.dp, top = 18.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(26.dp).clip(RoundedCornerShape(7.dp)).background(Cx.Accent), contentAlignment = Alignment.Center) {
                SfIcon("music.note", 14.dp, Color.White, SfWeight.Bold)
            }
            Spacer(Modifier.width(10.dp))
            androidx.compose.foundation.text.BasicText(
                "Convx",
                style = cxStyle(22.sp, FontWeight.SemiBold).copy(fontFamily = LocalCxWordmark.current),
            )
            Spacer(Modifier.weight(1f))
            headerExtra()
        }

        SearchField(
            query = query,
            onQueryChange = onQueryChange,
            onSubmit = onQuerySubmit,
            focusRequester = searchFocus,
            onFocused = { if (selected != Destination.SEARCH) onSelect(Destination.SEARCH) },
            modifier = Modifier.padding(horizontal = 14.dp).padding(bottom = 10.dp),
        )

        // Primary tabs with the sliding puck of the phone/tablet nav bar.
        val tabIndex = TopTabs.indexOf(selected).takeIf { selectedPlaylistId == null } ?: -1
        val puckOffset by animateDpAsState(
            targetValue = TabHeight * tabIndex.coerceAtLeast(0),
            animationSpec = spring(dampingRatio = 0.72f, stiffness = 420f),
        )
        Box(Modifier.padding(horizontal = 10.dp)) {
            if (tabIndex >= 0) {
                Box(
                    Modifier.offset(y = puckOffset).fillMaxWidth().height(TabHeight)
                        .clip(RoundedCornerShape(50)).background(Cx.Puck.copy(alpha = 0.8f)),
                )
            }
            Column {
                TopTabs.forEach { destination ->
                    SidebarRow(
                        label = destination.title,
                        icon = destination.icon,
                        selected = destination == selected && selectedPlaylistId == null,
                        pill = true,
                        onClick = { onSelect(destination) },
                    )
                }
            }
        }

        val listScroll = rememberScrollState()
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(listScroll).padding(horizontal = 10.dp),
        ) {
            SidebarHeading("Biblioteca")
            LibraryLinks.forEach { destination ->
                SidebarRow(destination.title, destination.icon, destination == selected && selectedPlaylistId == null, onClick = { onSelect(destination) })
            }
            if (playlists.isNotEmpty()) {
                SidebarHeading("Playlists")
                playlists.forEach { playlist ->
                    SidebarRow(
                        label = playlist.title,
                        icon = "music.note.list",
                        artworkUrl = playlist.artworkUrls.firstOrNull(),
                        selected = playlist.id.value == selectedPlaylistId,
                        onClick = { onOpenPlaylist(playlist) },
                    )
                }
            }
            SidebarHeading("Más")
            SidebarRow(Destination.TOGETHER.title, Destination.TOGETHER.icon, selected == Destination.TOGETHER, onClick = { onSelect(Destination.TOGETHER) })
            SidebarRow(Destination.STATS.title, Destination.STATS.icon, selected == Destination.STATS, onClick = { onSelect(Destination.STATS) })
            SidebarRow(Destination.MODULES.title, Destination.MODULES.icon, selected == Destination.MODULES, onClick = { onSelect(Destination.MODULES) })
            SidebarRow(Destination.SETTINGS.title, Destination.SETTINGS.icon, selected == Destination.SETTINGS, onClick = { onSelect(Destination.SETTINGS) })
            Spacer(Modifier.height(12.dp))
        }
        // Once the list scrolls, its top edge fades out instead of cutting text off under the tabs.
        if (listScroll.value > 0) {
            Box(
                Modifier.fillMaxWidth().height(24.dp)
                    .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Cx.SidePanel, Cx.SidePanel.copy(alpha = 0f)))),
            )
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(Cx.Separator))
        }
        }

        Box(Modifier.fillMaxWidth().height(0.5.dp).background(Cx.Separator))
        AccountFooter(accountName, accountStatus, accountActionLabel, accountActionEnabled, onAccountAction)
    }
}

@Composable
private fun SidebarHeading(title: String) {
    CxText(
        title,
        size = 13.sp,
        weight = FontWeight.SemiBold,
        color = Cx.SecondaryLabel,
        modifier = Modifier.padding(start = 14.dp, top = 22.dp, bottom = 6.dp),
    )
}

@Composable
private fun SidebarRow(
    label: String,
    icon: String,
    selected: Boolean,
    onClick: () -> Unit,
    pill: Boolean = false,
    artworkUrl: String? = null,
    height: Dp = TabHeight,
) {
    val shape = RoundedCornerShape(if (pill) 50 else 10)
    Row(
        Modifier.fillMaxWidth().height(height)
            .then(if (selected && !pill) Modifier.clip(shape).background(Cx.Puck.copy(alpha = 0.8f)) else Modifier)
            .cxClickable(shape = shape, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) {
            if (artworkUrl != null) {
                Box(Modifier.size(24.dp).clip(RoundedCornerShape(5.dp)).background(Cx.CardSecondary)) {
                    RemoteArtwork(artworkUrl, Modifier.fillMaxWidth().fillMaxHeight())
                }
            } else {
                SfIcon(icon, 17.dp, if (selected) Cx.Accent else Cx.Accent.copy(alpha = 0.9f))
            }
        }
        Spacer(Modifier.width(12.dp))
        CxText(
            label,
            size = 15.sp,
            weight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) Cx.Label else Cx.Label.copy(alpha = 0.88f),
            letterSpacing = (-0.2).sp,
        )
    }
}

@Composable
private fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    focusRequester: FocusRequester,
    onFocused: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier
            .fillMaxWidth()
            .height(36.dp)
            .clip(shape)
            .background(Color.White.copy(alpha = if (focused) 0.12f else 0.08f), shape)
            .border(1.dp, if (focused) Cx.Accent.copy(alpha = 0.8f) else Color.Transparent, shape)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SfIcon("magnifyingglass", 14.dp, Cx.SecondaryLabel, SfWeight.Semibold)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) CxText("Buscar", size = 14.sp, color = Cx.SecondaryLabel)
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = cxStyle(14.sp, color = Cx.Label),
                cursorBrush = SolidColor(Cx.Accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                modifier = Modifier.fillMaxWidth()
                    .focusRequester(focusRequester)
                    .onFocusChanged { state ->
                        if (state.isFocused && !focused) onFocused()
                        focused = state.isFocused
                    }
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown && (event.key == Key.Enter || event.key == Key.NumPadEnter)) {
                            onSubmit(); true
                        } else if (event.type == KeyEventType.KeyDown && event.key == Key.Escape && query.isNotEmpty()) {
                            onQueryChange(""); true
                        } else false
                    },
            )
        }
        if (query.isNotEmpty()) {
            IconButton("xmark.circle.fill", { onQueryChange("") }, size = 22.dp, iconSize = 13.dp, tint = Cx.SecondaryLabel)
        }
    }
}

@Composable
private fun AccountFooter(
    name: String?,
    status: String,
    actionLabel: String,
    actionEnabled: Boolean,
    onAction: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(34.dp).clip(CircleShape).background(if (name != null) Cx.Accent else Cx.CardSecondary),
            contentAlignment = Alignment.Center,
        ) {
            if (name != null) CxText(name.take(1).uppercase(), size = 15.sp, weight = FontWeight.Bold, color = Color.White)
            else SfIcon("person.fill", 15.dp, Cx.SecondaryLabel)
        }
        Column(Modifier.weight(1f).padding(start = 10.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            CxText(name ?: "Invitado", size = 13.sp, weight = FontWeight.SemiBold)
            CxText(status, size = 11.sp, color = Cx.SecondaryLabel)
        }
        val shape = RoundedCornerShape(50)
        Box(
            Modifier.clip(shape)
                .background(if (name == null && actionEnabled) Cx.Accent else Cx.CardSecondary, shape)
                .cxClickable(enabled = actionEnabled, shape = shape, hoverColor = Color.White.copy(alpha = 0.1f), onClick = onAction)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            CxText(actionLabel, size = 12.sp, weight = FontWeight.SemiBold, color = if (actionEnabled) Color.White else Cx.SecondaryLabel)
        }
    }
}
