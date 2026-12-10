package com.convx.music.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.convx.music.catalog.CatalogAlbumReference
import com.convx.music.catalog.CatalogArtist
import com.convx.music.catalog.CatalogEntry
import com.convx.music.catalog.CatalogId
import com.convx.music.catalog.CatalogSection
import com.convx.music.catalog.presentation.CatalogScreenState
import com.convx.music.desktop.ArtistStat
import com.convx.music.desktop.DesktopPlayStats
import com.convx.music.desktop.SongStat
import com.convx.music.desktop.StatsPeriod
import com.convx.music.desktop.summarize

/** "Estadísticas": what was listened to on this PC, by period. */
@Composable
internal fun StatsPage(
    stats: DesktopPlayStats,
    actions: BrowserActions,
    onArtist: (String) -> Unit,
    playingTrackId: String?,
    bottomInset: Dp,
    modifier: Modifier = Modifier,
) {
    val listens by stats.listens.collectAsState()
    var period by remember { mutableStateOf(StatsPeriod.MONTH) }
    var clearing by remember { mutableStateOf(false) }
    val summary = remember(listens, period) { summarize(listens, period) }
    val songs = remember(summary) { summary.songs.take(50).map { it.toCatalogTrack() } }

    CatalogPage(
        state = CatalogScreenState(
            sections = if (songs.isEmpty()) emptyList() else listOf(CatalogSection("stats-songs", "Canciones más escuchadas", songs)),
            pageTitle = "Estadísticas",
        ),
        mode = PageMode.LIBRARY,
        title = "Estadísticas",
        actions = actions,
        playingTrackId = playingTrackId,
        bottomInset = bottomInset,
        modifier = modifier,
        headerExtra = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                CxText("Lo que escuchas en este equipo. Se guarda solo aquí.", size = 13.sp, color = Cx.SecondaryLabel)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatsPeriod.entries.forEach { option ->
                        PeriodChip(option.label, option == period) { period = option }
                    }
                }
                if (summary.plays > 0) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        StatCard("Tiempo escuchado", listeningTime(summary.totalMs))
                        StatCard("Reproducciones", summary.plays.toString())
                        StatCard("Canciones distintas", summary.songs.size.toString())
                        StatCard("Artistas", summary.artists.size.toString())
                        StatCard("Días con música", summary.days.toString())
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PillButton("Reproducir las más escuchadas", "play.fill", { actions.playTracks(songs, 0, false) }, filled = true)
                        PillButton("Aleatorio", "shuffle", { actions.playTracks(songs, songs.indices.random(), true) }, filled = false)
                        PillButton("Borrar estadísticas", "trash", { clearing = true }, filled = false)
                    }
                    CxText("Artistas más escuchados", size = 22.sp, weight = FontWeight.Bold)
                    ArtistList(summary.artists.take(10), onArtist)
                    CxText("Canciones más escuchadas", size = 22.sp, weight = FontWeight.Bold)
                }
            }
        },
        emptyContent = {
            Box(Modifier.fillMaxWidth().padding(top = 40.dp), contentAlignment = Alignment.Center) {
                CxText(
                    if (listens.isEmpty()) "Todavía no hay escuchas. Una canción cuenta a partir de 30 segundos."
                    else "No escuchaste nada en este periodo.",
                    size = 14.sp,
                    color = Cx.SecondaryLabel,
                )
            }
        },
    )

    if (clearing) {
        ConfirmDialog(
            title = "¿Borrar las estadísticas?",
            message = "Se borra el registro de escuchas de este equipo. No afecta a tu historial de YouTube Music.",
            confirmLabel = "Borrar",
            onConfirm = { stats.clear(); clearing = false },
            onDismiss = { clearing = false },
        )
    }
}

@Composable
private fun PeriodChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        Modifier.clip(shape).background(if (selected) Cx.Accent else Cx.CardSecondary, shape)
            .cxClickable(shape = shape, onClick = onClick).padding(horizontal = 14.dp, vertical = 7.dp),
    ) {
        CxText(label, size = 13.sp, weight = FontWeight.SemiBold)
    }
}

@Composable
private fun StatCard(label: String, value: String) {
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.width(150.dp).clip(shape).background(Cx.Card, shape).padding(horizontal = 14.dp, vertical = 12.dp)) {
        CxText(value, size = 22.sp, weight = FontWeight.Bold)
        CxText(label, size = 12.sp, color = Cx.SecondaryLabel)
    }
}

@Composable
private fun ArtistList(artists: List<ArtistStat>, onArtist: (String) -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.widthIn(max = 760.dp).fillMaxWidth().clip(shape).background(Cx.Card, shape).padding(vertical = 4.dp)) {
        artists.forEachIndexed { index, artist ->
            Row(
                Modifier.fillMaxWidth().cxClickable { onArtist(artist.name) }.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CxText("${index + 1}", size = 13.sp, color = Cx.SecondaryLabel, modifier = Modifier.width(26.dp))
                Box(Modifier.size(36.dp).clip(CircleShape).background(Cx.Fill), contentAlignment = Alignment.Center) {
                    if (artist.artwork != null) AsyncImage(artist.artwork, null, Modifier.size(36.dp).clip(CircleShape))
                    else SfIcon("music.microphone", 14.dp, Cx.SecondaryLabel)
                }
                Spacer(Modifier.width(12.dp))
                CxText(artist.name, size = 14.sp, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                CxText("${plays(artist.plays)} · ${listeningTime(artist.ms)}", size = 12.sp, color = Cx.SecondaryLabel)
            }
        }
    }
}

private fun plays(count: Int) = if (count == 1) "1 reproducción" else "$count reproducciones"

/** "3 h 05 min", "12 min", "45 s". */
internal fun listeningTime(ms: Long): String {
    val minutes = ms / 60_000
    return when {
        minutes >= 60 -> "${minutes / 60} h ${"%02d".format(minutes % 60)} min"
        minutes >= 1 -> "$minutes min"
        else -> "${ms / 1000} s"
    }
}

/** A ranked song as a playable track; the album column shows how often it played. */
private fun SongStat.toCatalogTrack() = CatalogEntry.Track(
    id = CatalogId(listen.provider, listen.id),
    title = listen.title,
    artworkUrls = listOfNotNull(listen.artwork),
    artists = listen.artists.map { CatalogArtist(null, it) },
    album = CatalogAlbumReference(null, plays(plays)),
    durationMillis = null,
    isExplicit = false,
    isVideo = false,
    isPlayable = true,
)
