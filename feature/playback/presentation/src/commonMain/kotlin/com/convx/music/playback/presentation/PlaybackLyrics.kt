package com.convx.music.playback.presentation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.blur
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.convx.music.lyrics.LyricsDocument
import com.convx.music.lyrics.bitchord.LyricAlignment
import com.convx.music.lyrics.bitchord.LyricLine
import kotlinx.coroutines.flow.first
import kotlin.math.floor

/** Labels shown by [PlaybackLyrics]; hosts pass their own language. */
data class LyricsStrings(
    val unavailable: String = "Lyrics are unavailable for this song.",
    val backToCurrentLine: String = "Back to current line",
    val refresh: String = "Search lyrics again",
)

/**
 * Shared timed text: real word/syllable sweeps, duet alignment, seek, and interruptible following.
 * The best provider is chosen automatically; the only control is a discreet refresh icon on hover.
 */
@Composable
fun PlaybackLyrics(
    stateHolder: LyricsStateHolder,
    positionMs: () -> Long,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    textColor: Color = Color.White,
    fontSize: Float = 30f,
    animationsEnabled: Boolean = true,
    inactiveBlur: Float = 0f,
    offsetMs: Long = 0L,
    strings: LyricsStrings = LyricsStrings(),
) {
    val state by stateHolder.state.collectAsState()
    val hoverSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val hovered by hoverSource.collectIsHoveredAsState()
    Box(modifier.hoverable(hoverSource)) {
        // Fade between the skeleton, the lyrics, and the empty/error message instead of swapping abruptly.
        val content: Any = state.document ?: if (state.query == null || state.isLoading) LyricsLoading else LyricsEmpty
        androidx.compose.animation.Crossfade(
            targetState = content,
            animationSpec = tween(320),
            modifier = Modifier.fillMaxSize(),
            label = "lyrics-content",
        ) { shown ->
            when (shown) {
                is LyricsDocument -> TimedLyrics(
                    document = shown,
                    positionMs = positionMs,
                    onSeek = { onSeek(lyricSeekPosition(it, offsetMs)) },
                    modifier = Modifier.fillMaxSize(),
                    textColor = textColor,
                    fontSize = fontSize,
                    animationsEnabled = animationsEnabled,
                    inactiveBlur = inactiveBlur,
                    backToCurrentLine = strings.backToCurrentLine,
                )
                LyricsLoading -> LyricsSkeleton(textColor, fontSize, animationsEnabled, Modifier.fillMaxSize())
                else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    BasicText(
                        state.message ?: strings.unavailable,
                        style = TextStyle(color = textColor.copy(alpha = 0.6f), fontSize = 16.sp),
                    )
                }
            }
        }
        val refreshAlpha by animateFloatAsState(if (hovered && !state.isLoading && state.query != null) 1f else 0f, tween(200))
        LyricsIcon(
            "arrow.clockwise",
            strings.refresh,
            textColor.copy(alpha = 0.7f),
            enabled = refreshAlpha > 0.5f,
            onClick = stateHolder::retry,
            // Top centre, over the faded top edge of the list, so it never covers a readable line.
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 4.dp).graphicsLayer { alpha = refreshAlpha },
        )
    }
}

/** Small round icon button; an unknown symbol name draws nothing instead of failing. */
@Composable
private fun LyricsIcon(
    symbolName: String,
    description: String,
    tint: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val symbol = remember(symbolName) { com.composables.sfsymbols.SfSymbol.named(symbolName) }
    Box(
        modifier.size(34.dp)
            .clip(androidx.compose.foundation.shape.CircleShape)
            .background(tint.copy(alpha = 0.08f))
            .semantics { contentDescription = description; role = Role.Button }
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (symbol != null) {
            com.composables.sfsymbols.SfSymbolIcon(
                symbol = symbol,
                modifier = Modifier.size(15.dp),
                size = 15.dp,
                weight = com.composables.sfsymbols.SfWeight.Semibold,
                mode = com.composables.sfsymbols.SfRenderingMode.Monochrome,
                tint = tint,
                contentDescription = null,
            )
        }
    }
}

@Composable
private fun TimedLyrics(
    document: LyricsDocument,
    positionMs: () -> Long,
    onSeek: (Long) -> Unit,
    modifier: Modifier,
    textColor: Color,
    fontSize: Float,
    animationsEnabled: Boolean,
    inactiveBlur: Float,
    backToCurrentLine: String,
) {
    val listState = rememberLazyListState()
    var following by remember { mutableStateOf(true) }
    // Bumped on every manual scroll so the auto-resume countdown restarts while the user keeps reading.
    var lastManualScroll by remember { mutableLongStateOf(0L) }
    val dragged by listState.interactionSource.collectIsDraggedAsState()
    val active by remember(document, positionMs) {
        derivedStateOf { document.lines.indexOfLast { it.timeMs <= positionMs() }.coerceAtLeast(0) }
    }
    // A new stanza starts after an empty line or a pause; stanzas render as separated blocks.
    val stanzas = remember(document) { stanzaIndices(document.lines) }
    // Where the sung line is relative to what the user is reading: above the viewport's anchor
    // (a third from the top, where following places it) or below it. Drives the resume arrow.
    val activeIsAbove by remember(listState) {
        derivedStateOf {
            val info = listState.layoutInfo
            val anchor = info.viewportStartOffset + (info.viewportEndOffset - info.viewportStartOffset) / 3
            val item = info.visibleItemsInfo.firstOrNull { it.index == active }
            if (item != null) item.offset + item.size / 2 < anchor else active < listState.firstVisibleItemIndex
        }
    }
    LaunchedEffect(dragged) { if (dragged) { following = false; lastManualScroll++ } }
    LaunchedEffect(following, lastManualScroll) {
        if (!following && document.isSynced) {
            kotlinx.coroutines.delay(AUTO_RESUME_MS)
            following = true
        }
    }
    LaunchedEffect(active, following) {
        if (!following || !document.isSynced) return@LaunchedEffect
        snapshotFlow { listState.layoutInfo.totalItemsCount }.first { it > active }
        val viewport = listState.layoutInfo.viewportEndOffset - listState.layoutInfo.viewportStartOffset
        val visible = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == active }
        if (!animationsEnabled || visible == null) listState.scrollToItem(active, -viewport / 3)
        else listState.animateScrollBy(visible.offset - viewport / 3f, tween(550, easing = androidx.compose.animation.core.CubicBezierEasing(0.75f, 0f, 0.25f, 1f)))
    }
    Box(modifier) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize()
                // Soft top/bottom edges instead of lines cut in half by the panel bounds.
                .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(
                        androidx.compose.ui.graphics.Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.12f to Color.Black,
                            0.82f to Color.Black,
                            1f to Color.Transparent,
                        ),
                        blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
                    )
                }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Scroll) {
                            following = false
                            lastManualScroll++
                        }
                    }
                },
            contentPadding = PaddingValues(top = 80.dp, bottom = 160.dp),
            // Proportional to the text: ~0.85x the font between lines, and a clearly larger gap between stanzas.
            verticalArrangement = Arrangement.spacedBy((fontSize * LINE_GAP_RATIO).dp),
        ) {
            itemsIndexed(document.lines, key = { index, line -> "$index:${line.timeMs}" }) { index, line ->
                if (line.isGap) return@itemsIndexed
                val isActive = index == active || !document.isSynced
                val emphasis = when {
                    isActive -> LineEmphasis.Active
                    stanzas[index] == stanzas.getOrElse(active) { -1 } -> LineEmphasis.SameStanza
                    else -> LineEmphasis.Distant
                }
                val startsStanza = index > 0 && stanzas[index] != stanzas[index - 1]
                TimedLine(line, positionMs, isActive, textColor, fontSize, animationsEnabled, inactiveBlur,
                    Modifier.fillMaxWidth()
                        .padding(top = if (startsStanza) (fontSize * STANZA_GAP_RATIO).dp else 0.dp)
                        .then(if (document.isSynced) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
                        .clickable(
                            interactionSource = null,
                            indication = null,
                            enabled = document.isSynced,
                            role = Role.Button,
                        ) {
                            onSeek(line.timeMs.coerceAtLeast(0L)); following = true
                        },
                    emphasis = if (document.isSynced) emphasis else LineEmphasis.Active)
                line.background?.let { background ->
                    TimedLine(background, positionMs, index == active, textColor, fontSize * 0.65f, animationsEnabled, inactiveBlur, Modifier.fillMaxWidth().padding(top = 8.dp))
                }
            }
        }
        AnimatedVisibility(
            visible = !following && document.isSynced,
            enter = androidx.compose.animation.fadeIn(tween(200)) + androidx.compose.animation.slideInVertically(tween(260)) { it },
            exit = androidx.compose.animation.fadeOut(tween(200)) + androidx.compose.animation.slideOutVertically(tween(220)) { it },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp),
        ) {
            ResumeFollowingPill(backToCurrentLine, textColor, pointsUp = activeIsAbove) { following = true }
        }
    }
}

/** Floating capsule shown while the user reads elsewhere; following also resumes on its own. */
@Composable
private fun ResumeFollowingPill(label: String, textColor: Color, pointsUp: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    // One arrow that turns toward the sung line, rather than swapping icons abruptly.
    val arrowRotation by animateFloatAsState(if (pointsUp) 180f else 0f, spring(dampingRatio = 0.8f, stiffness = 400f))
    Row(
        Modifier.clip(shape)
            .background(Color(0xFF2C2C30), shape)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val symbol = remember { com.composables.sfsymbols.SfSymbol.named("arrow.down") }
        if (symbol != null) {
            com.composables.sfsymbols.SfSymbolIcon(
                symbol = symbol,
                modifier = Modifier.size(13.dp).graphicsLayer { rotationZ = arrowRotation },
                size = 13.dp,
                weight = com.composables.sfsymbols.SfWeight.Bold,
                mode = com.composables.sfsymbols.SfRenderingMode.Monochrome,
                tint = textColor,
                contentDescription = null,
            )
        }
        BasicText(label, style = TextStyle(color = textColor, fontSize = 13.sp, fontWeight = FontWeight.SemiBold))
    }
}

private const val AUTO_RESUME_MS = 4_000L
private const val LINE_GAP_RATIO = 0.85f
private const val STANZA_GAP_RATIO = 1.1f

@Composable
private fun TimedLine(
    line: LyricLine,
    positionMs: () -> Long,
    active: Boolean,
    textColor: Color,
    fontSize: Float,
    animationsEnabled: Boolean,
    inactiveBlur: Float,
    modifier: Modifier,
    emphasis: LineEmphasis = if (active) LineEmphasis.Active else LineEmphasis.Distant,
) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val highlightPath = remember { Path() }
    val motion = if (animationsEnabled) spring<Float>(dampingRatio = 0.85f, stiffness = 180f) else tween(0)
    val alpha by animateFloatAsState(emphasis.alpha, motion)
    val scale by animateFloatAsState(emphasis.scale, motion)
    val origin = if (line.alignment == LyricAlignment.End) TransformOrigin(1f, 0.5f) else TransformOrigin(0f, 0.5f)
    BasicText(
        line.text,
        modifier.graphicsLayer { this.alpha = alpha; scaleX = scale; scaleY = scale; transformOrigin = origin }
            .then(if (emphasis == LineEmphasis.Distant && inactiveBlur > 0f) Modifier.blur(inactiveBlur.dp) else Modifier)
            .drawWithContent {
                drawContent()
                val measured = layout
                if (active && measured != null && line.words.isNotEmpty()) {
                    val now = positionMs()
                    highlightPath.reset()
                    line.words.forEachIndexed { index, word ->
                        val span = line.wordSpans.getOrNull(index) ?: return@forEachIndexed
                        val count = word.charsSungAt(now).coerceIn(0f, word.text.length.toFloat())
                        val whole = floor(count).toInt()
                        for (character in 0 until minOf(whole + 1, word.text.length)) {
                            val fraction = if (character < whole) 1f else count - whole
                            val offset = span.first + character
                            if (fraction <= 0f || offset !in line.text.indices) continue
                            val bounds = measured.getBoundingBox(offset)
                            val rtl = measured.getBidiRunDirection(offset) == androidx.compose.ui.text.style.ResolvedTextDirection.Rtl
                            highlightPath.addRect(Rect(
                                if (rtl) bounds.right - bounds.width * fraction else bounds.left,
                                bounds.top,
                                if (rtl) bounds.right else bounds.left + bounds.width * fraction,
                                bounds.bottom,
                            ))
                        }
                    }
                    clipPath(highlightPath) { drawText(measured, color = textColor) }
                }
            },
        style = TextStyle(
            color = textColor.copy(alpha = if (active && line.words.isNotEmpty()) 0.38f else 1f),
            fontSize = fontSize.sp,
            lineHeight = (fontSize * 1.32f).sp,
            fontWeight = FontWeight.Bold,
            textAlign = if (line.alignment == LyricAlignment.End) androidx.compose.ui.text.style.TextAlign.End else androidx.compose.ui.text.style.TextAlign.Start,
        ),
        onTextLayout = { layout = it },
    )
}

/** How strongly a line is drawn: the sung line, its stanza neighbours, everything else. */
private enum class LineEmphasis(val alpha: Float, val scale: Float) {
    Active(1f, 1f),
    SameStanza(0.5f, 0.9f),
    Distant(0.22f, 0.86f),
}

private const val STANZA_PAUSE_MS = 3_000L
private const val UNTIMED_STANZA_GAP_MS = 8_000L

/** Stanza number per line: a new one starts after an empty line or a pause longer than [STANZA_PAUSE_MS]. */
private fun stanzaIndices(lines: List<LyricLine>): IntArray {
    val result = IntArray(lines.size)
    var stanza = 0
    for (index in lines.indices) {
        if (index > 0) {
            val previous = lines[index - 1]
            // Only a known end can tell a pause apart from a long line.
            val previousEnd = previous.words.lastOrNull()?.endMs ?: previous.sungUntilMs
            val paused = if (previousEnd != null) lines[index].timeMs - previousEnd > STANZA_PAUSE_MS
                else lines[index].timeMs - previous.timeMs > UNTIMED_STANZA_GAP_MS
            if (previous.isGap || paused) stanza++
        }
        result[index] = stanza
    }
    return result
}

private object LyricsLoading
private object LyricsEmpty

/** Placeholder lines shaped like lyrics that gently pulse while providers are searched. */
@Composable
private fun LyricsSkeleton(textColor: Color, fontSize: Float, animationsEnabled: Boolean, modifier: Modifier) {
    val pulse = if (animationsEnabled) {
        val transition = androidx.compose.animation.core.rememberInfiniteTransition(label = "lyrics-skeleton")
        transition.animateFloat(
            initialValue = 0.06f,
            targetValue = 0.14f,
            animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                androidx.compose.animation.core.tween(900),
                androidx.compose.animation.core.RepeatMode.Reverse,
            ),
            label = "lyrics-skeleton-alpha",
        ).value
    } else {
        0.1f
    }
    val lineHeight = (fontSize * 0.9f).dp
    Column(modifier.padding(top = 80.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        SKELETON_WIDTHS.forEachIndexed { index, width ->
            if (index == 4) androidx.compose.foundation.layout.Spacer(Modifier.height(14.dp))
            Box(
                Modifier.fillMaxWidth(width).height(lineHeight)
                    .background(textColor.copy(alpha = pulse), RoundedCornerShape(lineHeight / 3)),
            )
        }
    }
}

private val SKELETON_WIDTHS = listOf(0.82f, 0.64f, 0.74f, 0.5f, 0.78f, 0.58f, 0.7f)
