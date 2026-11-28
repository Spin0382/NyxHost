package com.serverbox.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.serverbox.ui.theme.NyxMotion

private val ThumbBox = 20.dp
private val StopRadius = 2.dp
private const val Steps = 14
private const val MinMemory = 256f
private const val MaxMemory = 4096f

/**
 * Memory slider with the Expressive cues that fit the 1.2.1 stack: stop indicators on the
 * track, a track that thickens and a thumb that grows on press. The interactive part is still
 * Material's Slider (gestures, keyboard and semantics); only its thumb and track are drawn here.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun AnimatedMemorySlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale = NyxMotion.durationScale()

    val thumbRadius by animateDpAsState(
        targetValue = if (pressed) 14.dp else 10.dp,
        animationSpec = memorySpec(scale),
        label = "MemoryThumbRadius",
    )
    val haloAlpha by animateFloatAsState(
        targetValue = if (pressed) 0.18f else 0f,
        animationSpec = memorySpec(scale),
        label = "MemoryThumbHalo",
    )
    val trackHeight by animateDpAsState(
        targetValue = if (pressed) 6.dp else 4.dp,
        animationSpec = memorySpec(scale),
        label = "MemoryTrackHeight",
    )

    val colors = SliderDefaults.colors(
        thumbColor = Color.Transparent,
        activeTrackColor = Color.Transparent,
        inactiveTrackColor = Color.Transparent,
        disabledThumbColor = Color.Transparent,
        disabledActiveTrackColor = Color.Transparent,
        disabledInactiveTrackColor = Color.Transparent,
    )
    val active = MaterialTheme.colorScheme.primary
    val inactive = MaterialTheme.colorScheme.surfaceContainerHighest
    val stop = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)

    Slider(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        valueRange = MinMemory..MaxMemory,
        steps = Steps,
        interactionSource = interactionSource,
        colors = colors,
        thumb = { _ ->
            Box(Modifier.requiredSize(ThumbBox), contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(36.dp)) {
                    if (haloAlpha > 0f) {
                        drawCircle(
                            color = active.copy(alpha = haloAlpha),
                            radius = 18.dp.toPx(),
                            center = center,
                        )
                    }
                    drawCircle(color = active, radius = thumbRadius.toPx(), center = center)
                }
            }
        },
        track = { state ->
            val fraction = ((state.value - MinMemory) / (MaxMemory - MinMemory)).coerceIn(0f, 1f)
            Canvas(Modifier.fillMaxWidth().height(trackHeight)) {
                val w = size.width
                val h = size.height
                val radius = CornerRadius(h / 2)
                drawRoundRect(color = inactive, size = Size(w, h), cornerRadius = radius)
                val activeWidth = w * fraction
                if (activeWidth > 0f) {
                    drawRoundRect(
                        color = active,
                        size = Size(activeWidth, h),
                        cornerRadius = radius,
                    )
                }
                for (step in 1 until Steps + 1) {
                    drawCircle(
                        color = stop,
                        radius = StopRadius.toPx(),
                        center = Offset(w * step / (Steps + 1f), h / 2),
                    )
                }
            }
        },
    )
}

private fun <T> memorySpec(scale: Float) = tween<T>(
    durationMillis = NyxMotion.scaled(NyxMotion.DurationShort, scale),
    easing = NyxMotion.EmphasizedDecelerate,
)
