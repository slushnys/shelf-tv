package dev.shelf.tv.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/**
 * Focus light: when a tile gains focus, one soft band of light glides across it once and
 * fades. Nothing animates while focus rests, so the screen stays still and cheap to draw.
 */
class Tilt(val sweep: State<Float>)

@Composable
fun rememberTilt(focused: Boolean): Tilt {
    val sweep = remember { Animatable(1f) }
    LaunchedEffect(focused) {
        if (focused) {
            sweep.snapTo(0f)
            sweep.animateTo(1f, tween(900, easing = FastOutSlowInEasing))
        } else sweep.snapTo(1f)
    }
    return remember { Tilt(sweep.asState()) }
}

/** Kept for call sites; no idle motion any more (it read as jitter on TV panels). */
@Suppress("UNUSED_PARAMETER")
fun Modifier.tilt(t: Tilt, degrees: Float = 0f): Modifier = this

fun Modifier.sheen(t: Tilt): Modifier = drawWithContent {
    drawContent()
    val p = t.sweep.value
    if (p >= 1f) return@drawWithContent
    val x = -size.width * 0.6f + p * size.width * 2.2f
    val alpha = 0.22f * (1f - p)
    drawRect(
        Brush.linearGradient(
            listOf(Color.Transparent, Color.White.copy(alpha = alpha), Color.Transparent),
            start = Offset(x, 0f),
            end = Offset(x + size.width * 0.5f, size.height),
        )
    )
}
