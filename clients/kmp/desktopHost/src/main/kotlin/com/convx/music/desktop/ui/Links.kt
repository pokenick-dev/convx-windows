package com.convx.music.desktop.ui

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import com.convx.music.catalog.CatalogArtist
import com.convx.music.catalog.CatalogEntry

/** A name that may lead somewhere (an artist, an album); null [onClick] renders plain text. */
data class NameLink(val name: String, val onClick: (() -> Unit)?)

/**
 * Comma-separated names where each linked one underlines on hover and opens on click, e.g. the artists
 * of a track. Used by rows, the player bar and anywhere a track's artists are shown.
 */
@Composable
fun LinkedNames(
    names: List<NameLink>,
    modifier: Modifier = Modifier,
    size: TextUnit = 12.sp,
    color: Color = Cx.SecondaryLabel,
    hoverColor: Color = Cx.Label,
    maxLines: Int = 1,
) {
    val text = buildAnnotatedString {
        names.forEachIndexed { index, link ->
            if (index > 0) append(", ")
            val onClick = link.onClick
            if (onClick == null) {
                append(link.name)
            } else {
                withLink(
                    LinkAnnotation.Clickable(
                        tag = "name-$index",
                        styles = TextLinkStyles(
                            hoveredStyle = SpanStyle(color = hoverColor, textDecoration = TextDecoration.Underline),
                        ),
                    ) { onClick() },
                ) { append(link.name) }
            }
        }
    }
    BasicText(
        text = text,
        modifier = modifier,
        style = cxStyle(size, color = color),
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

/** The artists of a track as links to their pages (artists without an id stay plain text). */
fun artistLinks(artists: List<CatalogArtist>, openEntry: (CatalogEntry) -> Unit): List<NameLink> =
    artists.map { artist ->
        NameLink(artist.name, artist.id?.let { id -> { openEntry(CatalogEntry.Artist(id, artist.name, emptyList(), null)) } })
    }
