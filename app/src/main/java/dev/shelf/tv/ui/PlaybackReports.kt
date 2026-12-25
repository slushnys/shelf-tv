package dev.shelf.tv.ui

import android.util.Log
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexServer
import dev.shelf.tv.server.MediaClient
import dev.shelf.tv.server.isJellyfin
import dev.shelf.tv.server.safeError
import kotlin.math.abs

private const val TAG = "ShelfPlayer"

/** One playback report to the server ([state]: playing, paused, stopped); [seq] orders them all. */
data class PlaybackReport(val seq: Long, val item: PlexItem, val state: String, val atMs: Long, val durationMs: Long, val stream: String? = null)

/**
 * The report still owed for a title after [report] was sent, [settled] (the server took it, or refused it for good) or not:
 * the newest that did not get through. [settledSeq]: the newest settled one before it. An answer that comes late never brings
 * an older position back, nor forgets a newer one.
 */
internal fun owedAfter(owed: PlaybackReport?, settledSeq: Long, report: PlaybackReport, settled: Boolean): PlaybackReport? = when {
    settled -> owed?.takeIf { o -> o.seq > report.seq }
    report.seq < settledSeq -> owed
    else -> if (owed != null && owed.seq > report.seq) owed else report
}

/** True for an owed report to send by itself: while a film plays, its next report is seconds away and newer. */
internal fun sendsLate(owed: PlaybackReport): Boolean = owed.state != "playing"

/** [item] as it stands with the report still [owed] for it: the server's own answer is from before that. */
internal fun withOwed(item: PlexItem, owed: PlaybackReport?): PlexItem = when {
    owed == null || !sendsLate(owed) -> item
    finished(owed.atMs, owed.durationMs, item.markers) -> item.copy(viewOffset = null)
    else -> item.copy(viewOffset = owed.atMs)
}

/** True when a paused film stands elsewhere than its last report said (a seek while paused): the server is told. */
internal fun movedSinceReport(reportedMs: Long, nowMs: Long): Boolean = abs(nowMs - reportedMs) > 1_000

/** Sends playback reports and keeps the newest of each title the server has not answered to. Main thread only. */
internal class PlaybackReports {
    private var seq = 0L
    private val settled = HashMap<String, Long>()
    private val owed = LinkedHashMap<String, PlaybackReport>()
    /** Raised when another server, or none, takes the place of the one the reports are for. */
    private var epoch = 0

    fun next(item: PlexItem, state: String, atMs: Long, durationMs: Long, stream: String? = null) =
        PlaybackReport(++seq, item, state, atMs, durationMs, stream)

    fun owedFor(ratingKey: String): PlaybackReport? = owed[ratingKey]

    /** What to send now that the server answers again, oldest first. */
    fun due(): List<PlaybackReport> = owed.values.filter(::sendsLate).sortedBy { r -> r.seq }

    /** Sign-out, another server: nothing of this one's titles is owed any more. */
    fun clear() { epoch++; settled.clear(); owed.clear() }

    /**
     * Sends [r]; false when the server did not answer (it stays owed). Jellyfin knows only a percentage: a title stopped in its
     * final credits ([finished]) would stay in progress there and keep the show's next episode out of Up Next, so it is marked
     * watched after the report, and both are owed when either did not arrive. Plex applies its own rule.
     */
    suspend fun send(c: MediaClient, s: PlexServer, r: PlaybackReport): Boolean {
        val at = epoch
        val key = r.item.ratingKey
        val marks = s.isJellyfin && r.state == "stopped" && finished(r.atMs, r.durationMs, r.item.markers)
        var failure: Exception? = null
        try {
            c.timeline(s, r.item, r.state, r.atMs, r.durationMs, r.stream)
            if (marks) c.markWatched(s, key)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e
        }
        if (marks) Log.i(TAG, "finished key=$key at=${r.atMs}ms of ${r.durationMs}ms: marked watched ${failure?.let { e -> "failed (${safeError(e)})" } ?: "ok"}")
        if (at != epoch) return true
        val done = failure == null || requestFailure(failure) != RequestFailure.NO_ANSWER
        val left = owedAfter(owed[key], settled[key] ?: 0L, r, done)
        if (left == null) owed.remove(key) else owed[key] = left
        if (done) settled[key] = maxOf(settled[key] ?: 0L, r.seq)
        failure?.let { e -> Log.w(TAG, "report ${if (done) "refused" else "not answered"} key=$key state=${r.state} at=${r.atMs}ms: ${safeError(e)}") }
        return done
    }
}
