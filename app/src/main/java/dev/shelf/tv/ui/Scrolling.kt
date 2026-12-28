@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package dev.shelf.tv.ui

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.tween
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.gestures.BringIntoViewSpec

/**
 * Like runCatching for loads in effects, but a cancelled effect stays cancelled (no bogus error/empty result).
 * Failures are logged, so a screen that comes up empty says why in logcat. [failed] is told which one.
 */
suspend fun <T> loadOrNull(failed: (Exception) -> Unit = {}, block: suspend () -> T): T? = try {
    block()
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (e: Exception) {
    android.util.Log.w("Shelf", "load failed: $e")
    failed(e)
    null
}

/** Apple-like ease: quick start, long soft landing. */
val Glide = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

/**
 * Scroll motion: a critically damped spring (no overshoot) instead of a tween. Key repeats keep
 * retargeting the scroll while it runs; a spring carries the current velocity into the new target,
 * a tween restarts from zero speed each time, which showed as a speed jerk per repeat.
 * Stiffness is picked for about the settle time of the old 380-420 ms Glide tweens.
 *
 * BringIntoViewSpec.scrollAnimationSpec is deprecated ("no longer supported") but Compose 1.13 still
 * reads it in ContentInViewNode, and nothing replaces it: the overrides below suppress the warning.
 * If a later Compose ignores it, focus scrolling falls back to the default spring.
 */
private fun glideSpring(stiffness: Float) = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = stiffness)

/** List items moving to a new slot (reorders, sort changes): calm, never overshooting. */
val ItemSlide = spring<IntOffset>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 300f, visibilityThreshold = IntOffset.VisibilityThreshold)

/** Items appearing/leaving a list. */
val ItemFadeIn: FiniteAnimationSpec<Float> = tween(320, easing = Glide)
val ItemFadeOut: FiniteAnimationSpec<Float> = tween(200, easing = Glide)

/**
 * Vertical lists under a fixed header: the focused row settles at the top of the list area
 * ([headroomPx] leaves its title visible), so each Down/Up moves exactly one row, smoothly.
 */
fun rowSnap(headroomPx: Float) = object : BringIntoViewSpec {
    @Suppress("OVERRIDE_DEPRECATION")
    override val scrollAnimationSpec: AnimationSpec<Float> = glideSpring(260f)
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = offset - headroomPx
}

/** [rowSnap] for a list with a place of its own to scroll to (Home, see [homeScroll]): [distance] by the focused tile's offset. */
fun homeSnap(distance: (Float) -> Float) = object : BringIntoViewSpec {
    @Suppress("OVERRIDE_DEPRECATION")
    override val scrollAnimationSpec: AnimationSpec<Float> = glideSpring(260f)
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = distance(offset)
}

@androidx.compose.runtime.Composable
fun rememberRowSnap(headroom: androidx.compose.ui.unit.Dp): BringIntoViewSpec {
    val px = with(androidx.compose.ui.platform.LocalDensity.current) { headroom.toPx() }
    return androidx.compose.runtime.remember(px) { rowSnap(px) }
}

val EdgeGlideSpring: AnimationSpec<Float> = glideSpring(300f)

/**
 * Horizontal rows: focus walks freely across what's visible; the row glides only when the
 * focused tile would get within one "lead" of the edge, so the next tile is always peeking.
 */
val EdgeGlide = object : BringIntoViewSpec {
    @Suppress("OVERRIDE_DEPRECATION")
    override val scrollAnimationSpec: AnimationSpec<Float> = EdgeGlideSpring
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
    @Suppress("OVERRIDE_DEPRECATION")
    override val scrollAnimationSpec: AnimationSpec<Float> = glideSpring(300f)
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
