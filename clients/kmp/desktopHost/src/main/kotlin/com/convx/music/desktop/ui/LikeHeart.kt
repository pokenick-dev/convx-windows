package com.convx.music.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.convx.music.catalog.CatalogId
import com.convx.music.catalog.presentation.CatalogLibraryActionStateHolder

/**
 * The one "Me gusta" source for every heart in the app (rows, player bar, full player, context menu).
 * Hearts observe [CatalogLibraryActionStateHolder.state], so a press — applied optimistically by the
 * holder — shows at once everywhere the same track appears.
 */
class Likes(
    val holder: CatalogLibraryActionStateHolder,
    private val isSignedIn: () -> Boolean,
    private val onSignInRequested: () -> Unit,
    /** Library state the catalog reported for tracks that were queued (playback requests do not carry it). */
    private val known: Map<String, Boolean?>,
) {
    fun fallback(id: CatalogId, reported: Boolean? = null): Boolean? = reported ?: known[id.value]

    fun toggle(id: CatalogId, reported: Boolean? = null) {
        if (!isSignedIn()) {
            onSignInRequested()
            return
        }
        val fallback = fallback(id, reported)
        holder.setSaved(id, fallback, !holder.isSaved(id, fallback))
    }
}

val LocalLikes = staticCompositionLocalOf<Likes?> { null }

/** Whether [id] is liked, recomposing the caller when that changes. */
@Composable
fun rememberIsLiked(id: CatalogId, reported: Boolean? = null): Boolean {
    val likes = LocalLikes.current ?: return reported ?: false
    val state by likes.holder.state.collectAsState()
    return state.savedOverrides[id] ?: likes.fallback(id, reported) ?: false
}

/** The heart button used everywhere a track can be liked. */
@Composable
fun LikeHeart(
    id: CatalogId,
    reported: Boolean? = null,
    modifier: Modifier = Modifier,
    size: Dp = 30.dp,
    iconSize: Dp = 14.dp,
    likedTint: Color = Cx.Accent,
    idleTint: Color = Cx.Accent,
) {
    val likes = LocalLikes.current ?: return
    val liked = rememberIsLiked(id, reported)
    IconButton(
        if (liked) "heart.fill" else "heart",
        { likes.toggle(id, reported) },
        modifier = modifier,
        size = size,
        iconSize = iconSize,
        tint = if (liked) likedTint else idleTint,
    )
}
