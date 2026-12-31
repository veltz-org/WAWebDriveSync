package com.veltz_org.wadrivesync.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.veltz_org.wadrivesync.data.model.AppearanceConfig
import com.veltz_org.wadrivesync.data.model.AppearanceContrastGuard
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

private val HUE_RING_COLORS = listOf(
    Color(0xFFFF0000),
    Color(0xFFFFFF00),
    Color(0xFF00FF00),
    Color(0xFF00FFFF),
    Color(0xFF0000FF),
    Color(0xFFFF00FF),
    Color(0xFFFF0000)
)

/**
 * Interactive HSV circular Color Wheel with dedicated Saturation and Brightness sliders.
 * Consumes pointer drag events while interacting inside the wheel so LazyColumn scrolling
 * does not interfere with color picking.
 */
@Composable
fun InteractiveColorWheelPicker(
    hueDeg: Float,
    saturation: Float,
    value: Float,
    onHsvChange: (hueDeg: Float, saturation: Float, value: Float) -> Unit,
    modifier: Modifier = Modifier,
    wheelSize: Dp = 192.dp
) {
    val latestValue by rememberUpdatedState(value.coerceIn(0f, 1f))
    val latestOnChange by rememberUpdatedState(onHsvChange)

    val pureHueHex = AppearanceContrastGuard.hsvToHex(hueDeg, 1f, latestValue)
    val neutralSatHex = AppearanceContrastGuard.hsvToHex(hueDeg, 0f, latestValue)
    val fullBrightHex = AppearanceContrastGuard.hsvToHex(hueDeg, saturation, 1f)
    val neutralSatColor = Color(AppearanceConfig.parseCustomAccentArgb(neutralSatHex) ?: 0xFFFFFFFFL)
    val pureHueColor = Color(AppearanceConfig.parseCustomAccentArgb(pureHueHex) ?: 0xFF1A73E8L)
    val fullBrightColor = Color(AppearanceConfig.parseCustomAccentArgb(fullBrightHex) ?: 0xFF1A73E8L)
    val selectedColor = Color(
        AppearanceConfig.parseCustomAccentArgb(
            AppearanceContrastGuard.hsvToHex(hueDeg, saturation, latestValue)
        ) ?: 0xFF1A73E8L
    )

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(wheelSize)
                .clip(CircleShape)
        ) {
            Canvas(
                modifier = Modifier
                    .size(wheelSize)
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            down.consume()

                            fun emitFromPosition(pos: Offset) {
                                val cx = size.width / 2f
                                val cy = size.height / 2f
                                val maxR = min(cx, cy).coerceAtLeast(1f)
                                val dx = pos.x - cx
                                val dy = pos.y - cy
                                val dist = hypot(dx, dy).coerceIn(0f, maxR)
                                var angle = (atan2(dy.toDouble(), dx.toDouble()) * 180.0 / PI).toFloat()
                                if (angle < 0f) angle += 360f
                                val nextSat = (dist / maxR).coerceIn(0f, 1f)
                                latestOnChange(angle, nextSat, latestValue)
                            }

                            emitFromPosition(down.position)
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id }
                                if (change == null || !change.pressed) break
                                change.consume()
                                emitFromPosition(change.position)
                            }
                        }
                    }
            ) {
                val radius = size.minDimension / 2f
                val center = Offset(size.width / 2f, size.height / 2f)

                drawCircle(
                    brush = Brush.sweepGradient(HUE_RING_COLORS, center = center),
                    radius = radius,
                    center = center
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color.White, Color.White.copy(alpha = 0f)),
                        center = center,
                        radius = radius
                    ),
                    radius = radius,
                    center = center
                )
                val darkness = (1f - latestValue).coerceIn(0f, 0.94f)
                if (darkness > 0.01f) {
                    drawCircle(
                        color = Color.Black.copy(alpha = darkness),
                        radius = radius,
                        center = center
                    )
                }

                val angleRad = Math.toRadians(hueDeg.toDouble())
                val thumbDist = (saturation.coerceIn(0f, 1f) * radius).coerceIn(0f, radius - 4f)
                val thumbPos = Offset(
                    x = center.x + (thumbDist * cos(angleRad)).toFloat(),
                    y = center.y + (thumbDist * sin(angleRad)).toFloat()
                )
                drawCircle(
                    color = Color.Black.copy(alpha = 0.55f),
                    radius = 12.dp.toPx(),
                    center = thumbPos,
                    style = Stroke(width = 3.dp.toPx())
                )
                drawCircle(
                    color = Color.White,
                    radius = 10.dp.toPx(),
                    center = thumbPos,
                    style = Stroke(width = 2.4.dp.toPx())
                )
                drawCircle(
                    color = selectedColor,
                    radius = 7.5.dp.toPx(),
                    center = thumbPos
                )
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ColorGradientSliderRow(
                label = "Saturation",
                percentText = "${(saturation * 100f).toInt()}%",
                value = saturation.coerceIn(0f, 1f),
                startColor = neutralSatColor,
                endColor = pureHueColor,
                thumbColor = selectedColor,
                onValueChange = { nextSat -> onHsvChange(hueDeg, nextSat, latestValue) }
            )
            ColorGradientSliderRow(
                label = "Brightness",
                percentText = "${(value * 100f).toInt()}%",
                value = value.coerceIn(0f, 1f),
                startColor = Color.Black,
                endColor = fullBrightColor,
                thumbColor = selectedColor,
                onValueChange = { nextVal -> onHsvChange(hueDeg, saturation, nextVal) }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ColorGradientSliderRow(
    label: String,
    percentText: String,
    value: Float,
    startColor: Color,
    endColor: Color,
    thumbColor: Color,
    onValueChange: (Float) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = percentText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .height(10.dp)
                    .clip(AppDesignTokens.PillShape)
                    .background(Brush.horizontalGradient(listOf(startColor, endColor)))
            )
            Slider(
                value = value.coerceIn(0f, 1f),
                onValueChange = onValueChange,
                valueRange = 0f..1f,
                colors = SliderDefaults.colors(
                    thumbColor = thumbColor,
                    activeTrackColor = Color.Transparent,
                    inactiveTrackColor = Color.Transparent
                ),
                thumb = {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(Color.White, CircleShape)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(16.dp)
                                .clip(CircleShape)
                                .background(thumbColor, CircleShape)
                        )
                    }
                },
                track = {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(10.dp)
                    )
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
