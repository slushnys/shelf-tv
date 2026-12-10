package dev.shelf.tv.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer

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

/** Mid-fade: ModulateAlpha (no full-screen offscreen buffer). At 0 or 1: a plain layer, which the GPU skips / draws as is. */
fun GraphicsLayerScope.fadeWithoutBuffer(a: Float) {
    alpha = a
    compositingStrategy = if (a > 0f && a < 1f) CompositingStrategy.ModulateAlpha else CompositingStrategy.Auto
}

/**
 * AnimatedVisibility whose fade is a ModulateAlpha one: the default fadeIn/fadeOut render the content
 * into an offscreen buffer every frame while 0 < alpha < 1. Defaults are the specs those fades use.
 * [enter] carries any motion other than the fade (a slide); leaving is the fade alone. The content stays
 * composed until the fade-out has finished: AnimatedVisibility waits for its child transition's animations.
 * Mid-fade, overlapping content (text on a plate) shows through itself instead of fading as one picture.
 */
@Composable
fun FadeVisibility(
    visible: Boolean,
    modifier: Modifier = Modifier,
    enter: EnterTransition = EnterTransition.None,
    fadeIn: FiniteAnimationSpec<Float> = spring(stiffness = Spring.StiffnessMediumLow),
    fadeOut: FiniteAnimationSpec<Float> = spring(stiffness = Spring.StiffnessMediumLow),
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(visible, modifier, enter = enter, exit = ExitTransition.None) {
        val alpha = transition.animateFloat(
            transitionSpec = { if (targetState == EnterExitState.Visible) fadeIn else fadeOut },
            label = "fade",
        ) { if (it == EnterExitState.Visible) 1f else 0f }
        Box(Modifier.graphicsLayer { fadeWithoutBuffer(alpha.value) }) { content() }
    }
}

/**
 * Keys that arrived with the latest change of a list (nothing for the first list). Only for the
 * moment after the change: items composed later, by scrolling, are not "added" and must not fade in.
 */
class AddedKeys {
    var keys: Set<Any> = emptySet()
}

@Composable
fun <T> rememberAddedKeys(items: List<T>, key: (T) -> Any): AddedKeys {
    val added = remember { AddedKeys() }
    val seen = remember { arrayOfNulls<Set<Any>>(1) }
    remember(items) {
        val now = items.mapTo(HashSet()) { key(it) }
        val before = seen[0]
        seen[0] = now
        added.keys = if (before == null) emptySet() else now - before
        now // remember must return a value (lint): the work above is the point
    }
    // The items that are on screen compose within the frame of the change.
    LaunchedEffect(items) {
        androidx.compose.runtime.withFrameNanos { }
        androidx.compose.runtime.withFrameNanos { }
        added.keys = emptySet()
    }
    return added
}

/**
 * The fade-in of a list item that was just added, without an offscreen buffer (animateItem's own fade
 * has no compositing control). Pair with animateItem(fadeInSpec = null, ...). Decided once, when the item first composes.
 */
@Composable
fun Modifier.fadeInIfAdded(added: AddedKeys, key: Any, spec: FiniteAnimationSpec<Float> = ItemFadeIn): Modifier {
    val isNew = remember { key in added.keys }
    if (!isNew) return this
    val a = remember { Animatable(0f) }
    LaunchedEffect(Unit) { a.animateTo(1f, spec) }
    return this.graphicsLayer { fadeWithoutBuffer(a.value) }
}
