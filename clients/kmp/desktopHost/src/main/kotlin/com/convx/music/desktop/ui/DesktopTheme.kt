package com.convx.music.desktop.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.sfsymbols.SfRenderingMode
import com.composables.sfsymbols.SfSymbol
import com.composables.sfsymbols.SfSymbolIcon
import com.composables.sfsymbols.SfWeight
import com.convx.music.designsystem.ConvxDesignTokens
import com.convx.music.designsystem.convxFontFamily
import com.convx.music.designsystem.convxWordmarkFontFamily
import com.convx.music.ui.ios.foundation.ProvideIosTheme
import com.convx.music.ui.ios.foundation.darkIosColors
import com.convx.music.ui.ios.foundation.iosTypography

/** Palette of the Android client's Apple Music style (dark), reused as-is on Windows. */
object Cx {
    val Accent = ConvxDesignTokens.Colors.AccentRed
    val Background = ConvxDesignTokens.Colors.Background
    val Elevated = ConvxDesignTokens.Colors.BackgroundElevated
    val Card = ConvxDesignTokens.Colors.Card
    val CardSecondary = ConvxDesignTokens.Colors.CardSecondary
    val SidePanel = Color(0xFF0A0A0A)
    val Puck = Color(0xFF333333)
    val Label = Color.White
    val SecondaryLabel = Color(0xFF8E8E93)
    val TertiaryLabel = Color(0xFF636366)
    val Separator = Color.White.copy(alpha = 0.08f)
    val Hover = Color.White.copy(alpha = 0.06f)
    val Pressed = Color.White.copy(alpha = 0.10f)
    val Fill = Color.White.copy(alpha = 0.08f)
    val Success = Color(0xFF30D158)
}

val LocalCxFont = staticCompositionLocalOf<FontFamily> { FontFamily.Default }
val LocalCxWordmark = staticCompositionLocalOf<FontFamily> { FontFamily.Default }

@Composable
fun ConvxDesktopTheme(content: @Composable () -> Unit) {
    val font = convxFontFamily()
    val wordmark = convxWordmarkFontFamily()
    ProvideIosTheme(colors = darkIosColors(), typography = iosTypography(font)) {
        CompositionLocalProvider(LocalCxFont provides font, LocalCxWordmark provides wordmark, content = content)
    }
}

@Composable
fun cxStyle(
    size: TextUnit,
    weight: FontWeight = FontWeight.Normal,
    color: Color = Cx.Label,
    lineHeight: TextUnit = TextUnit.Unspecified,
    letterSpacing: TextUnit = TextUnit.Unspecified,
) = TextStyle(
    fontFamily = LocalCxFont.current,
    fontSize = size,
    fontWeight = weight,
    color = color,
    lineHeight = lineHeight,
    letterSpacing = letterSpacing,
)

@Composable
fun CxText(
    text: String,
    modifier: Modifier = Modifier,
    size: TextUnit = 15.sp,
    weight: FontWeight = FontWeight.Normal,
    color: Color = Cx.Label,
    maxLines: Int = 1,
    lineHeight: TextUnit = TextUnit.Unspecified,
    letterSpacing: TextUnit = TextUnit.Unspecified,
) {
    BasicText(
        text = text,
        modifier = modifier,
        style = cxStyle(size, weight, color, lineHeight, letterSpacing),
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

/** SF Symbol drawn through the same library the Android/iOS player uses; unknown names draw nothing. */
@Composable
fun SfIcon(
    name: String,
    size: Dp = 18.dp,
    tint: Color = Cx.Label,
    weight: SfWeight = SfWeight.Medium,
    modifier: Modifier = Modifier,
) {
    val symbol = remember(name) { SfSymbol.named(name) }
    if (symbol == null) {
        Spacer(modifier.size(size))
        return
    }
    SfSymbolIcon(
        symbol = symbol,
        modifier = modifier.size(size),
        size = size,
        weight = weight,
        mode = SfRenderingMode.Monochrome,
        tint = tint,
        contentDescription = null,
    )
}

/** Clickable with the hand cursor and a hover tint, as Windows users expect from interactive rows. */
@Composable
fun Modifier.cxClickable(
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(8.dp),
    hoverColor: Color = Cx.Hover,
    onClick: () -> Unit,
): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val background by animateColorAsState(if (hovered && enabled) hoverColor else Color.Transparent)
    return this
        .clip(shape)
        .background(background, shape)
        .hoverable(interaction, enabled)
        .then(if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand) else Modifier)
        .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick)
}

@Composable
fun IconButton(
    icon: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    iconSize: Dp = 18.dp,
    tint: Color = Cx.Label,
    enabled: Boolean = true,
    weight: SfWeight = SfWeight.Semibold,
) {
    Box(
        modifier = modifier.size(size).cxClickable(enabled = enabled, shape = CircleShape, onClick = onClick)
            .then(androidx.compose.ui.Modifier.testTag("icon:$icon")),
        contentAlignment = Alignment.Center,
    ) {
        SfIcon(icon, iconSize, if (enabled) tint else tint.copy(alpha = 0.3f), weight)
    }
}

/** The capsule action buttons of the original detail headers ("Play" filled, "Shuffle" tonal). */
@Composable
fun PillButton(
    label: String,
    icon: String?,
    onClick: () -> Unit,
    filled: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .background(if (filled) Cx.Accent else Cx.CardSecondary, shape)
            .cxClickable(enabled = enabled, shape = shape, hoverColor = Color.White.copy(alpha = 0.10f), onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            SfIcon(icon, 14.dp, if (filled) Color.White else Cx.Accent, SfWeight.Bold)
            Spacer(Modifier.width(8.dp))
        }
        CxText(label, size = 14.sp, weight = FontWeight.SemiBold, color = if (filled) Color.White else Cx.Accent)
    }
}

/** Scope pill from the original search screen: label fill when idle, accent with white when selected. */
@Composable
fun ScopePill(label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(if (selected) Cx.Accent else Cx.CardSecondary, shape)
            .cxClickable(shape = shape, hoverColor = Color.White.copy(alpha = 0.08f), onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    ) {
        CxText(label, size = 13.sp, weight = FontWeight.SemiBold, color = Color.White)
    }
}

fun formatDuration(milliseconds: Long?): String {
    if (milliseconds == null || milliseconds <= 0) return ""
    val totalSeconds = milliseconds / 1_000L
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = (totalSeconds % 60).toString().padStart(2, '0')
    return if (hours > 0) "$hours:${minutes.toString().padStart(2, '0')}:$seconds" else "$minutes:$seconds"
}
