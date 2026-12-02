package dev.shelf.tv.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate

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

fun Modifier.sheen(t: Tilt): Modifier = drawWithCache {
    // One band-shaped brush per tile size; the sweep only translates it and scales its alpha,
    // so the 900 ms glide allocates nothing per frame.
    val band = Brush.linearGradient(
        listOf(Color.Transparent, Color.White, Color.Transparent),
        start = Offset.Zero,
        end = Offset(size.width * 0.5f, size.height),
    )
    onDrawWithContent {
        drawContent()
        val p = t.sweep.value
        if (p >= 1f) return@onDrawWithContent
        val x = -size.width * 0.6f + p * size.width * 2.2f
        translate(left = x) {
            drawRect(band, topLeft = Offset(-x, 0f), size = size, alpha = 0.22f * (1f - p))
        }
    }
}
