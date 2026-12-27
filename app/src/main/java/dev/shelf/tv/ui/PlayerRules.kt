@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.shelf.tv.ui

import androidx.compose.ui.input.key.Key
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.SeekParameters
import dev.shelf.tv.plex.PlexHttpException
import dev.shelf.tv.plex.PlexMarker
import kotlin.math.abs

// The player's decisions as pure functions (PlayerScreen asks them, one function per rule): no player, no screen, so they are unit tested.

// ---------------------------------------------------------------- seeks

/** A skip's pill leaves this long before the end of what it skips: a skip that lands this early still never meets its own pill. */
internal const val SKIP_EARLY_MS = 1_000L

/**
 * Where a direct play seek may land around its target. Media3 takes the keyframe nearest the target inside the window; with
 * none in it, exactly the window's start (SeekParameters.resolveSeekPositionUs), so the window's start must be a good place too.
 */
internal enum class SeekMode(val params: SeekParameters) {
    /** The keyframe nearest the target, however far: the +- keys and scrubbing. */
    NEAREST(SeekParameters.CLOSEST_SYNC),
    /** Skip Intro, Skip Credits: never so early that the pill shows again, never far into what follows. */
    SKIP(SeekParameters(SKIP_EARLY_MS * 1000, 4_000_000)),
    /** The small step back after a long pause: never past the target, and not a whole keyframe distance back. */
    BACK(SeekParameters(5_000_000, 0)),
}

/** The Skip Intro pill: inside [intro], until shortly before its end, and never again once it was skipped in this episode. */
internal fun showsSkipIntro(positionMs: Long, intro: PlexMarker?, skipped: Boolean): Boolean =
    intro != null && !skipped && positionMs in intro.startTimeOffset until intro.endTimeOffset - SKIP_EARLY_MS

// ---------------------------------------------------------------- credits

/** Credits ending this close to the file's end last to the end: nothing worth seeing follows them. */
private const val CREDITS_TAIL_MS = 15_000L

/** Without credits to go by, the last stretch of an episode in which the next one is offered. */
private const val LAST_STRETCH_MS = 30_000L

private fun creditsOf(markers: List<PlexMarker>) = markers.filter { m -> m.type == "credits" && m.endTimeOffset > m.startTimeOffset }

/** Where credits [m] end: at the end of the file when hardly anything follows them. */
internal fun creditsEndMs(m: PlexMarker, durationMs: Long): Long =
    if (durationMs > 0 && m.endTimeOffset >= durationMs - CREDITS_TAIL_MS) durationMs else m.endTimeOffset

/** The final credits: the marker the server calls final, else the last one if it lasts to the end of the file. */
internal fun finalCredits(markers: List<PlexMarker>, durationMs: Long): PlexMarker? {
    val credits = creditsOf(markers)
    return credits.lastOrNull { m -> m.isFinal }
        ?: credits.maxByOrNull { m -> m.startTimeOffset }?.takeIf { m -> durationMs > 0 && creditsEndMs(m, durationMs) == durationMs }
}

/** What the player offers at the end of a title (or in credits in the middle of it). */
internal sealed interface EndOffer {
    data object None : EndOffer
    /** "Skip Credits": to [toMs], the end of the credits or of the file. */
    data class SkipCredits(val toMs: Long) : EndOffer
    /** "Next Episode"; [counts]: it starts by itself after the countdown. */
    data class NextEpisode(val counts: Boolean) : EndOffer
}

/**
 * The offer at [positionMs]. Only what the server's credits markers say is skipped or cut: the countdown runs in final credits
 * with nothing after them; an episode without credits offers the next one in its last stretch and lets its end come.
 */
internal fun endOffer(positionMs: Long, durationMs: Long, markers: List<PlexMarker>, isEpisode: Boolean, hasNext: Boolean): EndOffer {
    val next = isEpisode && hasNext
    val credits = creditsOf(markers).firstOrNull { m -> positionMs >= m.startTimeOffset && positionMs < creditsEndMs(m, durationMs) }
    if (credits != null) {
        val end = creditsEndMs(credits, durationMs)
        if (next && credits == finalCredits(markers, durationMs)) return EndOffer.NextEpisode(counts = end == durationMs)
        return if (positionMs < end - SKIP_EARLY_MS) EndOffer.SkipCredits(end) else EndOffer.None
    }
    if (next && durationMs > 0 && positionMs > durationMs - LAST_STRETCH_MS) return EndOffer.NextEpisode(counts = false)
    return EndOffer.None
}

/** Watched to the end as far as anyone cares: inside the final credits, or at least 90 percent of it. */
internal fun finished(positionMs: Long, durationMs: Long, markers: List<PlexMarker>): Boolean {
    val credits = finalCredits(markers, durationMs)
    if (credits != null && positionMs >= credits.startTimeOffset && positionMs < creditsEndMs(credits, durationMs)) return true
    return durationMs > 0 && positionMs >= durationMs / 10 * 9
}

// ---------------------------------------------------------------- the next episode by itself

/** The countdown to the next episode, and how often it is looked at. */
internal const val COUNTDOWN_MS = 10_000L
internal const val COUNTDOWN_TICK_MS = 250L

/** What is left of the countdown after a tick: only a film that [runs] (playing, on screen, its pill in sight) counts it down. */
internal fun countdownLeft(leftMs: Long, tickMs: Long, runs: Boolean): Long = if (runs) (leftMs - tickMs).coerceAtLeast(0) else leftMs

/** The number the pill shows. */
internal fun countdownNumber(leftMs: Long): Int = ((leftMs + 999) / 1000).toInt()

/** This many episodes in a row started by themselves with nobody pressing a key: the next one asks first. */
private const val EPISODES_UNASKED = 3

internal fun asksStillWatching(autoSwitches: Int): Boolean = autoSwitches >= EPISODES_UNASKED

/**
 * What a lookup at the server has brought: [Known] is its answer (null: there is none), [Failed] that it could not be asked.
 * The two are never the same: a next episode that could not be looked up is not a last episode.
 */
internal sealed interface Found<out T> {
    data object Asking : Found<Nothing>
    data object Failed : Found<Nothing>
    data class Known<T>(val value: T?) : Found<T>
}

/** The answer of [ask]; a refusal ("no such season") is an answer too: there is none. */
internal suspend fun <T> found(ask: suspend () -> T?): Found<T> = try {
    Found.Known(ask())
} catch (e: Exception) {
    when (requestFailure(e)) {
        RequestFailure.CANCELLED -> throw e
        RequestFailure.NO_ANSWER -> Found.Failed
        RequestFailure.REFUSED -> Found.Known(null)
    }
}

/** What the end of the file does. */
internal enum class EndStep { STAY, LEAVE, LOOK_UP, ASK, NEXT }

/**
 * Paused: nothing. The next episode not known: it is looked up first. None: out. Else the next one, unless nobody seems to be
 * watching ([asksStillWatching]).
 */
internal fun endStep(wantsPlay: Boolean, next: Found<*>, autoSwitches: Int): EndStep = when {
    !wantsPlay -> EndStep.STAY
    next !is Found.Known -> EndStep.LOOK_UP
    next.value == null -> EndStep.LEAVE
    asksStillWatching(autoSwitches) -> EndStep.ASK
    else -> EndStep.NEXT
}

// ---------------------------------------------------------------- the start

/** Where a title starts: "from the beginning" is asked for once, for the [first] start; its saved position counts ever after (Next, then Previous). */
internal fun startPosition(fromStart: Boolean, first: Boolean, savedMs: Long?): Long = if (fromStart && first) 0L else savedMs ?: 0L

/** Whether a title still loading will wait paused after media key [key] ([was] before it). */
internal fun startPausedAfter(key: Key, was: Boolean): Boolean = when (key) {
    Key.MediaPause -> true
    Key.MediaPlay -> false
    Key.MediaPlayPause -> !was
    else -> was
}

// ---------------------------------------------------------------- keys

/** Whether the film is meant to play: the player's own wish, or the one kept for a stream still loading. Never "is it moving now". */
internal fun wantsPlay(playWhenReady: Boolean, resumeAfterLoad: Boolean): Boolean = playWhenReady || resumeAfterLoad

/** True for the second half of a quick double OK: the first one ([actedAtMs]) already did something, so this one does nothing. */
internal fun quickSecondOk(nowMs: Long, actedAtMs: Long): Boolean = nowMs - actedAtMs < DOUBLE_PRESS_MS

/** A press of the seek keys moves this far. */
internal const val SCRUB_TAP_MS = 10_000L

/** A gap between two repeats counts as this at most: a stalled frame must not make a held key jump. */
private const val SCRUB_GAP_MS = 100L
private const val SCRUB_START_SPEED = 60.0
private const val SCRUB_RAMP_MS = 3_000.0
/** A held key crosses the whole title in this many seconds at full speed. */
private const val SCRUB_CROSS_S = 20.0
/** A held key stops here before the end: only a tap goes nearer, so holding never ends the film. */
private const val SCRUB_END_GAP_MS = 30_000L

/** How fast a seek key held for [heldMs] moves, in seconds of film per second. */
internal fun scrubSpeed(heldMs: Long, durationMs: Long): Double {
    val top = maxOf(120.0, durationMs / 1000.0 / SCRUB_CROSS_S)
    return SCRUB_START_SPEED + (top - SCRUB_START_SPEED) * (heldMs / SCRUB_RAMP_MS).coerceIn(0.0, 1.0)
}

/**
 * Where a seek key takes the scrub from [fromMs], in direction [dir] (-1, 1): [SCRUB_TAP_MS] for the press itself
 * ([repeat] 0); held, by the time it was held ([heldMs]) and the time since the last step ([gapMs]), not by counting repeats.
 */
internal fun scrubTo(fromMs: Long, dir: Int, repeat: Int, heldMs: Long, gapMs: Long, durationMs: Long): Long {
    val end = durationMs.coerceAtLeast(0)
    if (repeat == 0) return (fromMs + dir * SCRUB_TAP_MS).coerceIn(0, end)
    val to = fromMs + dir * (scrubSpeed(heldMs, durationMs) * gapMs.coerceIn(0, SCRUB_GAP_MS)).toLong()
    // Already nearer the end (a tap went there): holding on stays, it does not go back.
    return if (dir > 0) to.coerceAtMost(maxOf(fromMs, end - SCRUB_END_GAP_MS)).coerceIn(0, end) else to.coerceIn(0, end)
}

/** The clock time shown as the film's end: the last one ([shownMs]) until [nowEndsMs] is really another, so position ticks never flicker it. */
internal fun steadyEnd(shownMs: Long, nowEndsMs: Long): Long = if (abs(nowEndsMs - shownMs) > 5_000) nowEndsMs else shownMs

// ---------------------------------------------------------------- failures

/** What a request that threw means. */
internal enum class RequestFailure {
    /** Its caller is gone: nothing. */
    CANCELLED,
    /** The server was not reached, or could not answer now (5xx, 408, 429): nothing is decided, it is asked again. */
    NO_ANSWER,
    /** The server answered, and the answer is no (or nothing Shelf can read): asking again brings the same. */
    REFUSED,
}

/** An HTTP status that is no answer to the question: the server is in trouble, or wants to be asked later. */
internal fun isNoAnswerStatus(status: Int): Boolean = status >= 500 || status == 408 || status == 429

/** The one place that tells a failure of the network or the server from its refusal: only a refusal may change how a title plays. */
internal fun requestFailure(e: Throwable): RequestFailure = when {
    e is kotlinx.coroutines.CancellationException -> RequestFailure.CANCELLED
    e is PlexHttpException -> if (isNoAnswerStatus(e.code)) RequestFailure.NO_ANSWER else RequestFailure.REFUSED
    e is java.io.IOException -> RequestFailure.NO_ANSWER
    else -> RequestFailure.REFUSED
}

/** How often a stream is asked for again before the error shows. */
internal const val NET_TRIES = 4

/**
 * The server answers again: whether what failed is tried again without a key. Once ([tried]), only what failed for want of an
 * answer, and only for a film meant to play, on screen.
 */
internal fun triesByItself(offline: Boolean, wantsPlay: Boolean, onScreen: Boolean, tried: Boolean): Boolean = offline && wantsPlay && onScreen && !tried

private const val AGAIN = "Press OK to try again."

/** What the screen says about playback that broke off: what the server answered ([status]), or that it was not reached. No error codes (the log has them). */
internal fun playbackFailureText(errorCode: Int, status: Int?): String = when {
    status != null -> statusText(status)
    errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED || errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
        errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED -> "Can't reach the server. $AGAIN"
    errorCode in 2000..2999 -> "The server's answer could not be read. $AGAIN"
    else -> "The TV can't play this file. $AGAIN"
}

/** What the screen says when a title's metadata did not load: [e] is why, null when the server answered without the title. */
internal fun loadFailureText(e: Throwable?): String = when (e) {
    null -> "The server doesn't have this title. $AGAIN"
    is PlexHttpException -> statusText(e.code)
    is java.io.IOException -> "Can't reach the server. $AGAIN"
    else -> "Couldn't load this title. $AGAIN"
}

/** The end of an episode whose next one could not be looked up. */
internal const val NEXT_UNKNOWN_TEXT = "Can't reach the server to find the next episode. $AGAIN"

private fun statusText(status: Int): String = when {
    status == 404 || status == 410 -> "The server can't find this title. $AGAIN"
    isRefusalStatus(status) -> "The server refused to play this. $AGAIN"
    else -> "The server has a problem. $AGAIN"
}

/**
 * What Home, Settings and the sign-in screens say when [who] ("Plex", "plex.tv", "Jellyfin") could not be asked. [check]: what
 * to look at when nothing answered. The log has the status and the exception (safeError), the screen never does.
 */
internal fun connectFailureText(who: String, e: Throwable, check: String = "Check the network."): String = when {
    e is PlexHttpException -> if (isNoAnswerStatus(e.code)) "$who has a problem. Try again in a moment." else "$who refused the request. Try again later."
    e is java.io.IOException -> "Can't reach $who. $check"
    else -> "$who sent an answer Shelf cannot read. Try again later."
}
