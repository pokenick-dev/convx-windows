package com.convx.music.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Horizontal shelf for desktop: besides Shift+wheel it scrolls by dragging with the mouse (with fling),
 * a drag never counts as a click on the card under it, and hovering shows ‹ › page arrows.
 */
@Composable
fun CxCarousel(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    showArrows: Boolean = true,
    arrowInset: Dp = 8.dp,
    state: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val fling = ScrollableDefaults.flingBehavior()
    val hoverSource = remember { MutableInteractionSource() }
    val hovered by hoverSource.collectIsHoveredAsState()
    Box(modifier.hoverable(hoverSource)) {
        LazyRow(
            state = state,
            contentPadding = contentPadding,
            horizontalArrangement = horizontalArrangement,
            modifier = Modifier.dragToScroll(state, fling, scope),
            content = content,
        )
        if (showArrows) {
            CarouselArrow(
                visible = hovered && state.canScrollBackward,
                icon = "chevron.left",
                modifier = Modifier.align(Alignment.CenterStart).padding(start = arrowInset),
            ) { scope.launch { state.animateScrollBy(-pageWidth(state), tween(420)) } }
            CarouselArrow(
                visible = hovered && state.canScrollForward,
                icon = "chevron.right",
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = arrowInset),
            ) { scope.launch { state.animateScrollBy(pageWidth(state), tween(420)) } }
        }
    }
}

/** Mouse drag scrolls the row; the drag consumes the pointer, so the card under it is not clicked. */
private fun Modifier.dragToScroll(state: LazyListState, fling: FlingBehavior, scope: CoroutineScope): Modifier =
    pointerInput(state) {
        val tracker = VelocityTracker()
        detectHorizontalDragGestures(
            onDragStart = { tracker.resetTracking() },
            onDragEnd = {
                val velocity = tracker.calculateVelocity().x
                scope.launch { state.scroll { with(fling) { performFling(-velocity) } } }
            },
            onDragCancel = { tracker.resetTracking() },
        ) { change, dragAmount ->
            change.consume()
            tracker.addPosition(change.uptimeMillis, change.position)
            state.dispatchRawDelta(-dragAmount)
        }
    }

/** Most of the visible width, so a page step keeps one item of context. */
private fun pageWidth(state: LazyListState): Float {
    val info = state.layoutInfo
    return (info.viewportEndOffset - info.viewportStartOffset) * 0.85f
}

@Composable
private fun CarouselArrow(visible: Boolean, icon: String, modifier: Modifier, onClick: () -> Unit) {
    AnimatedVisibility(visible, modifier = modifier, enter = fadeIn(tween(150)), exit = fadeOut(tween(150))) {
        Box(
            Modifier.size(36.dp)
                .shadow(10.dp, CircleShape)
                .clip(CircleShape)
                .background(Color(0xF02C2C2E))
                .border(0.5.dp, Color.White.copy(alpha = 0.12f), CircleShape)
                .cxClickable(shape = CircleShape, hoverColor = Color.White.copy(alpha = 0.08f), onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            SfIcon(icon, 14.dp, Cx.Label)
        }
    }
}
