@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package dev.shelf.tv.ui

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.BringIntoViewSpec

/** Like runCatching for loads in effects, but a cancelled effect stays cancelled (no bogus error/empty result). */
suspend fun <T> loadOrNull(block: suspend () -> T): T? = try {
    block()
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (e: Exception) {
    null
}

/** Apple-like ease: quick start, long soft landing. */
val Glide = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

/**
 * Vertical lists under a fixed header: the focused row settles at the top of the list area
 * ([headroomPx] leaves its title visible), so each Down/Up moves exactly one row, smoothly.
 */
fun rowSnap(headroomPx: Float) = object : BringIntoViewSpec {
    override val scrollAnimationSpec: AnimationSpec<Float> = tween(420, easing = Glide)
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = offset - headroomPx
}

@androidx.compose.runtime.Composable
fun rememberRowSnap(headroom: androidx.compose.ui.unit.Dp): BringIntoViewSpec {
    val px = with(androidx.compose.ui.platform.LocalDensity.current) { headroom.toPx() }
    return androidx.compose.runtime.remember(px) { rowSnap(px) }
}

/**
 * Horizontal rows: focus walks freely across what's visible; the row glides only when the
 * focused tile would get within one "lead" of the edge, so the next tile is always peeking.
 */
val EdgeGlide = object : BringIntoViewSpec {
    override val scrollAnimationSpec: AnimationSpec<Float> = tween(380, easing = Glide)
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val lead = size * 0.6f
        val end = offset + size
        return when {
            offset < lead -> offset - lead // clamped at the row's start by the list itself
            end > containerSize - lead -> end - (containerSize - lead)
            else -> 0f
        }
    }
}

/** Kept for screens that just need "scroll only if off-screen" (detail, search). */
val CalmScroll = object : BringIntoViewSpec {
    override val scrollAnimationSpec: AnimationSpec<Float> = tween(380, easing = Glide)
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val margin = 48f
        val end = offset + size
        return when {
            offset >= 0f && end <= containerSize -> 0f
            size + 2 * margin > containerSize -> offset - margin
            offset < 0f -> offset - margin
            else -> end - containerSize + margin
        }
    }
}
