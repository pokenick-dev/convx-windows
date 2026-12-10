package com.convx.music.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.sfsymbols.SfWeight
import com.convx.music.playback.PlaybackSettings
import com.convx.music.playback.presentation.PlaybackEqualizerPreset
import com.convx.music.playback.presentation.PlaybackSettingsStateHolder

private const val MAX_GAIN_DB = 12f

/** Equalizer card: on/off, presets and the ten bands as vertical sliders (double-click resets a band). */
@Composable
fun EqualizerDialog(settings: PlaybackSettings, holder: PlaybackSettingsStateHolder, onDismiss: () -> Unit) {
    val bands = settings.equalizerProfile.bands.ifEmpty { PlaybackEqualizerPreset.FLAT.profile().bands }
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        contentAlignment = Alignment.Center,
    ) {
        val shape = RoundedCornerShape(16.dp)
        Column(
            Modifier.width(620.dp)
                .shadow(24.dp, shape).clip(shape).background(Cx.Card, shape)
                .border(0.5.dp, Color.White.copy(alpha = 0.1f), shape)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(Cx.Accent.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                    SfIcon("slider.vertical.3", 16.dp, Cx.Accent, SfWeight.Bold)
                }
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    CxText("Ecualizador", size = 18.sp, weight = FontWeight.Bold)
                    CxText("Ajusta graves, medios y agudos", size = 13.sp, color = Cx.SecondaryLabel)
                }
                CxSwitch(settings.equalizerEnabled, holder::setEqualizerEnabled)
                Box(Modifier.width(8.dp))
                IconButton("xmark", onDismiss, size = 30.dp, iconSize = 12.dp, tint = Cx.SecondaryLabel)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PlaybackEqualizerPreset.entries.forEach { preset ->
                    ScopePill(presetName(preset), settings.equalizerEnabled && preset.matches(settings.equalizerProfile)) {
                        holder.setEqualizerPreset(preset)
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().height(220.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                bands.forEachIndexed { index, band ->
                    BandSlider(
                        gainDb = band.gain.toFloat(),
                        label = frequencyLabel(band.frequency),
                        enabled = settings.equalizerEnabled,
                        onChange = { holder.setEqualizerBandGain(index, it.toDouble()) },
                    )
                }
            }
        }
    }
}

@Composable
private fun BandSlider(gainDb: Float, label: String, enabled: Boolean, onChange: (Float) -> Unit) {
    var dragGain by remember { mutableFloatStateOf(gainDb) }
    var dragging by remember { mutableFloatStateOf(0f) }
    val shown = if (dragging != 0f) dragGain else gainDb
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        CxText((if (shown > 0) "+" else "") + "%.0f".format(shown), size = 11.sp, color = if (enabled) Cx.Label else Cx.TertiaryLabel)
        val accent = if (enabled) Cx.Accent else Cx.TertiaryLabel
        Canvas(
            Modifier.width(40.dp).height(160.dp)
                .pointerHoverIcon(PointerIcon.Hand)
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = { onChange(0f) })
                }
                .pointerInput(Unit) {
                    fun gainAt(y: Float) = ((0.5f - y / size.height) * 2f * MAX_GAIN_DB).coerceIn(-MAX_GAIN_DB, MAX_GAIN_DB)
                    detectVerticalDragGestures(
                        onDragStart = { offset -> dragging = 1f; dragGain = gainAt(offset.y) },
                        onDragEnd = { dragging = 0f; onChange(Math.round(dragGain).toFloat()) },
                        onDragCancel = { dragging = 0f },
                    ) { change, _ ->
                        change.consume()
                        dragGain = gainAt(change.position.y)
                    }
                },
        ) {
            val trackWidth = 4.dp.toPx()
            val x = size.width / 2
            val center = size.height / 2
            val y = center - (shown / MAX_GAIN_DB) * center
            drawRoundRect(Color.White.copy(alpha = 0.12f), Offset(x - trackWidth / 2, 0f), Size(trackWidth, size.height), CornerRadius(trackWidth))
            val top = minOf(center, y)
            drawRoundRect(accent, Offset(x - trackWidth / 2, top), Size(trackWidth, kotlin.math.abs(y - center)), CornerRadius(trackWidth))
            drawLine(Color.White.copy(alpha = 0.25f), Offset(x - 8.dp.toPx(), center), Offset(x + 8.dp.toPx(), center), 1.dp.toPx())
            drawCircle(Color.White, 8.dp.toPx(), Offset(x, y))
        }
        CxText(label, size = 11.sp, color = Cx.SecondaryLabel)
    }
}

private fun presetName(preset: PlaybackEqualizerPreset) = when (preset) {
    PlaybackEqualizerPreset.FLAT -> "Plano"
    PlaybackEqualizerPreset.BASS_BOOST -> "Graves"
    PlaybackEqualizerPreset.VOCAL -> "Voces"
    PlaybackEqualizerPreset.TREBLE -> "Agudos"
}

private fun frequencyLabel(hz: Double) = if (hz >= 1_000) "${(hz / 1_000).let { if (it % 1.0 == 0.0) it.toInt().toString() else it.toString() }}k" else hz.toInt().toString()
