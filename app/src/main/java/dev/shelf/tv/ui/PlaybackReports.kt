package dev.shelf.tv.ui

import android.util.Log
import dev.shelf.tv.data.ListFile
import dev.shelf.tv.plex.LibraryPage
import dev.shelf.tv.plex.PlexHttpException
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexMedia
import dev.shelf.tv.plex.PlexPart
import dev.shelf.tv.plex.PlexSection
import dev.shelf.tv.plex.PlexServer
import dev.shelf.tv.server.MediaClient
import dev.shelf.tv.server.UpNext
import dev.shelf.tv.server.isJellyfin
import dev.shelf.tv.server.safeError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlin.math.abs

private const val TAG = "ShelfPlayer"

/** Whom a report is for: the server, and the user there (a Plex account as [accountMark] writes it). It goes nowhere else. */
@Serializable
data class ReportPlace(val server: String, val user: String) {
    val jellyfin: Boolean get() = server.startsWith("jf:")
}

/** The Plex account behind [token], to tell it from another one on disk: nothing of the token can be read from it. */
fun accountMark(token: String?): String? = token?.let {
    java.security.MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).take(8).joinToString("") { b -> "%02x".format(b) }
}

/**
 * One playback report to the server ([state]: playing, paused, stopped); [seq] orders them all. [at]: wall clock, when it was
 * made. [placed]: the server has the place already, only the watched mark that goes with it (Jellyfin) is still open.
 */
@Serializable
data class PlaybackReport(
    val seq: Long, val item: PlexItem, val state: String, val atMs: Long, val durationMs: Long, val stream: String? = null,
    val place: ReportPlace = ReportPlace("", ""), val at: Long = 0, val placed: Boolean = false,
)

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

/** The clocks of the TV and of the server may be this far apart. */
internal const val CLOCKS_APART_MS = 120_000L

/** A TV without the network does not know the date yet: a time before this one (2023) is none. */
private const val CLOCK_SET_MS = 1_700_000_000_000L

/** The server says that [item] was watched after [r] was made, here or on another device: what it has is newer. Not known is no. */
internal fun viewedSince(item: PlexItem, r: PlaybackReport): Boolean =
    r.at >= CLOCK_SET_MS && (item.lastViewedAt ?: 0L) * 1000 > r.at + CLOCKS_APART_MS

/** The title was left at its end. The markers are the report's own: a list's titles come without them. */
private fun PlaybackReport.finishes(of: PlexItem = item) = finished(atMs, durationMs, item.markers.ifEmpty { of.markers })

/** [item] as it stands with the report still [owed] for it: the server's own answer is from before that. */
internal fun withOwed(item: PlexItem, owed: PlaybackReport?): PlexItem = when {
    owed == null || !sendsLate(owed) || viewedSince(item, owed) -> item
    owed.finishes(item) -> item.copy(viewOffset = null, viewCount = maxOf(item.viewCount ?: 0, 1))
    else -> item.copy(viewOffset = owed.atMs)
}

/**
 * Up Next as the server will send it once it has the reports [owed] (oldest first). A film watched to its end leaves; an
 * episode stays, as watched: only the server knows which one is next.
 */
internal fun upNextOwed(upNext: List<PlexItem>, owed: List<PlaybackReport>, manyOfAShow: Boolean): List<PlexItem> =
    owed.filter(::sendsLate).fold(upNext) { row, r ->
        val card = upNextCard(row, r.item)
        when {
            card == null || (card.ratingKey == r.item.ratingKey && viewedSince(card, r)) -> row
            !r.finishes() -> upNextAfterPlaying(row, r.item, r.atMs, manyOfAShow)
            r.item.isMovie -> row - card
            else -> row.map { if (it !== card) it else withOwed(if (it.ratingKey == r.item.ratingKey) it else r.item, r) }
        }
    }

/** True when a paused film stands elsewhere than its last report said (a seek while paused): the server is told. */
internal fun movedSinceReport(reportedMs: Long, nowMs: Long): Boolean = abs(nowMs - reportedMs) > 1_000

/** What [r] keeps on disk: enough to send it and to show the title's card, not the file's streams and the cast. */
internal fun forDisk(r: PlaybackReport): PlaybackReport = r.copy(
    item = r.item.copy(
        media = r.item.media.take(1).map { m -> PlexMedia(id = m.id, parts = m.parts.take(1).map { p -> PlexPart(id = p.id, key = p.key) }) },
        roles = emptyList(), directors = emptyList(), onDeck = null,
    ),
)

/** How a report that was owed ended this time. */
internal enum class Late {
    SENT,
    /** The title was watched since: the server's place is the newer one. */
    OUTDATED,
    /** The server had trouble with this title: the others may go all the same. */
    REFUSED_NOW,
    /** Nobody answers. */
    AWAY,
    /** Not for this server or user, or a newer one took its place. */
    NOT_THIS,
}

/**
 * Sends playback reports and keeps the newest of each title the server has not answered to, also over a restart ([file]): where
 * a title was left is the owner's. One that is on its way counts as owed too, as Shelf may be ended before the answer. Main
 * thread only; the file's work is done elsewhere. [account]: the Plex account's token; [jellyfinUser]: the user signed in there.
 */
internal class PlaybackReports(
    private val scope: CoroutineScope,
    private val file: ListFile<PlaybackReport>?,
    private val account: () -> String?,
    private val jellyfinUser: () -> String?,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var seq = 0L
    private val settled = HashMap<String, Long>()
    /** By [keyOf]. Never changed in place: a client's answer may be read on another thread. */
    @Volatile private var owed: Map<String, PlaybackReport> = emptyMap()
    /** The reports on their way now. */
    private val flying = HashSet<Long>()
    /** Raised by a sign-out, for Plex and for Jellyfin: what was on its way then is nobody's any more. */
    private val epochs = intArrayOf(0, 0)
    private fun epochOf(jellyfin: Boolean) = if (jellyfin) 1 else 0

    private fun keyOf(p: ReportPlace, ratingKey: String) = "${p.server} ${p.user} $ratingKey"
    private fun userOf(jellyfin: Boolean): String = (if (jellyfin) jellyfinUser() else accountMark(account())).orEmpty()

    fun placeOf(s: PlexServer) = ReportPlace(s.id, if (s.isJellyfin) s.userId.orEmpty() else userOf(jellyfin = false))

    fun next(s: PlexServer, item: PlexItem, state: String, atMs: Long, durationMs: Long, stream: String? = null) =
        PlaybackReport(++seq, item, state, atMs, durationMs, stream, placeOf(s), clock())

    fun owedFor(s: PlexServer, ratingKey: String): PlaybackReport? = if (owed.isEmpty()) null else owed[keyOf(placeOf(s), ratingKey)]

    /** Everything owed to [s], oldest first. */
    fun owedTo(s: PlexServer): List<PlaybackReport> =
        if (owed.isEmpty()) emptyList() else placeOf(s).let { p -> owed.values.filter { it.place == p }.sortedBy { it.seq } }

    /** What to send now that [s] answers again, oldest first. */
    fun due(s: PlexServer): List<PlaybackReport> = owedTo(s).filter { sendsLate(it) && it.seq !in flying }

    /** A sign-out, or another account: nothing is owed there any more, and what is on its way is not kept. */
    fun forget(jellyfin: Boolean) {
        epochs[epochOf(jellyfin)]++
        owed = owed.filterValues { it.place.jellyfin != jellyfin }
        settled.keys.removeAll { it.startsWith("jf:") == jellyfin }
        save(atOnce = true)
    }

    /** [item] (a title, or the whole of a show or season) was marked by hand: that is newer than where it was left. */
    fun drop(s: PlexServer, item: PlexItem) {
        val key = item.ratingKey
        for (r in owedTo(s)) if (r.item.ratingKey == key || r.item.parentRatingKey == key || r.item.grandparentRatingKey == key) {
            val at = keyOf(r.place, r.item.ratingKey)
            owed = owed - at
            settled[at] = ++seq
        }
        save(atOnce = true)
    }

    /**
     * Sends [r]; false when the server did not answer (it stays owed). Jellyfin knows only a percentage: a title stopped in its
     * final credits ([finished]) would stay in progress there and keep the show's next episode out of Up Next, so it is marked
     * watched after the report, and what of the two did not arrive is owed. Plex applies its own rule.
     */
    suspend fun send(c: MediaClient, s: PlexServer, r: PlaybackReport): Boolean {
        val epoch = epochs[epochOf(r.place.jellyfin)]
        val key = r.item.ratingKey
        val at = keyOf(r.place, key)
        val marks = s.isJellyfin && r.state == "stopped" && r.finishes()
        owedAfter(owed[at], settled[at] ?: Long.MIN_VALUE, r, settled = false)?.let { keep(at, it) }
        save(atOnce = sendsLate(r))
        var failure: Exception? = null
        var placed = r.placed
        flying += r.seq
        try {
            if (!placed) c.timeline(s, r.item, r.state, r.atMs, r.durationMs, r.stream)
            placed = true
            if (marks) c.markWatched(s, key)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e
        } finally {
            flying -= r.seq
        }
        if (marks) Log.i(TAG, "finished key=$key at=${r.atMs}ms of ${r.durationMs}ms: marked watched ${failure?.let { e -> "failed (${safeError(e)})" } ?: "ok"}")
        if (epoch != epochs[epochOf(r.place.jellyfin)]) return true
        val done = failure == null || requestFailure(failure) != RequestFailure.NO_ANSWER
        // The server took the place, or may have: what it says of the last viewing from now on can be this very report.
        val mayHaveIt = placed || (failure != null && failure !is PlexHttpException)
        val left = owedAfter(owed[at], settled[at] ?: Long.MIN_VALUE, if (mayHaveIt) r.copy(placed = placed, at = clock()) else r, done)
        if (left == null) owed = owed - at else keep(at, left)
        if (done) settled[at] = maxOf(settled[at] ?: Long.MIN_VALUE, r.seq)
        save(atOnce = done || sendsLate(r))
        failure?.let { e -> Log.w(TAG, "report ${if (done) "refused" else "not answered"} key=$key state=${r.state} at=${r.atMs}ms: ${safeError(e)}") }
        return done
    }

    /** Sends [r], which was owed, unless the title was watched since on another device: it may be days old. */
    suspend fun sendLate(c: MediaClient, s: PlexServer, r: PlaybackReport): Late {
        val at = keyOf(r.place, r.item.ratingKey)
        if (r.place != placeOf(s) || owed[at] != r) return Late.NOT_THIS
        val now = try {
            c.metadata(s, r.item.ratingKey)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (requestFailure(e) == RequestFailure.NO_ANSWER) return if (e is PlexHttpException) Late.REFUSED_NOW else Late.AWAY
            null // no such title: the answer to the report itself decides
        }
        if (r.place != placeOf(s) || owed[at] != r || r.seq in flying) return Late.NOT_THIS
        if (now != null && viewedSince(now, r)) {
            owed = owed - at
            settled[at] = maxOf(settled[at] ?: Long.MIN_VALUE, r.seq)
            save(atOnce = true)
            return Late.OUTDATED
        }
        return if (send(c, s, r)) Late.SENT else Late.REFUSED_NOW
    }

    private fun keep(at: String, r: PlaybackReport) {
        val now = owed + (at to r)
        owed = if (now.size > KEPT) now - now.minBy { it.value.seq }.key else now
    }

    // ---------------- the file ----------------

    private val io = Dispatchers.IO.limitedParallelism(1)
    /** What the file holds; null: not known. */
    private var onDisk: List<PlaybackReport>? = null
    private var saving: Job? = null
    private var urgent = false

    /** The reports of the last run are here once this is done. The player they were from is gone: each says where it was left. */
    private val restored: Job = scope.launch {
        val read = file?.let { f -> withContext(io) { f.load() } }.orEmpty()
        if (read.isEmpty()) onDisk = read
        val old = read.filter {
            it.item.ratingKey.isNotBlank() && it.atMs >= 0 && it.place.user.isNotEmpty() &&
                it.place.user == userOf(it.place.jellyfin) && epochs[epochOf(it.place.jellyfin)] == 0
        }.sortedBy { it.seq }
        old.forEachIndexed { i, r ->
            val at = keyOf(r.place, r.item.ratingKey)
            // Before every report of this run, whose count begins at 1.
            if (at !in owed && at !in settled) keep(at, r.copy(seq = (i - old.size).toLong(), state = "stopped", stream = null))
        }
        if (old.isNotEmpty()) Log.i(TAG, "reports owed from the last run: ${old.size}")
    }

    /** Waits for the reports of the last run: what a server or the saved Home says is not shown without them. */
    suspend fun ready() = restored.join()

    /**
     * Writes what is owed. A pause or a stop at once ([atOnce]); a playing film's report waits a moment, as a server that
     * answers settles it before then, and nothing is written every ten seconds.
     */
    private fun save(atOnce: Boolean) {
        val f = file ?: return
        urgent = urgent || atOnce
        saving?.cancel()
        saving = scope.launch {
            ready()
            if (!urgent) delay(SAVE_AFTER_MS)
            urgent = false
            val list = owed.values.sortedBy { it.seq }.map(::forDisk)
            if (list == onDisk) return@launch
            onDisk = list
            withContext(NonCancellable + io) { f.save(list) }
        }
    }

    private companion object {
        /** Titles at most: the oldest goes. */
        const val KEPT = 50
        const val SAVE_AFTER_MS = 1_000L
    }
}

/**
 * [real] with what is still owed to the server on top of every answer: it does not know yet where a title was left, and an old
 * place must not come back on any screen.
 */
internal class OwedClient(private val real: MediaClient, private val reports: PlaybackReports) : MediaClient by real {
    private suspend fun owed(s: PlexServer): Map<String, PlaybackReport> {
        reports.ready()
        return reports.owedTo(s).associateBy { it.item.ratingKey }
    }

    private fun PlexItem.with(owed: Map<String, PlaybackReport>): PlexItem {
        if (owed.isEmpty()) return this
        val own = withOwed(this, owed[ratingKey])
        val next = own.onDeck?.metadata?.takeIf { l -> l.any { it.ratingKey in owed } } ?: return own
        return own.copy(onDeck = own.onDeck.copy(metadata = next.map { withOwed(it, owed[it.ratingKey]) }))
    }

    private suspend fun List<PlexItem>.on(s: PlexServer): List<PlexItem> = owed(s).let { o -> if (o.isEmpty()) this else map { it.with(o) } }

    override suspend fun continueWatching(server: PlexServer): UpNext {
        val row = real.continueWatching(server)
        reports.ready()
        return UpNext(upNextOwed(row.items, reports.owedTo(server), manyOfAShow = server.isJellyfin), row.complete)
    }
    override suspend fun recentlyAdded(server: PlexServer, section: PlexSection, count: Int) = real.recentlyAdded(server, section, count).on(server)
    override suspend fun allPage(server: PlexServer, section: PlexSection, sort: String, start: Int, size: Int): LibraryPage =
        real.allPage(server, section, sort, start, size).let { LibraryPage(it.items.on(server), it.total, it.rows) }
    override suspend fun metadata(server: PlexServer, ratingKey: String) = real.metadata(server, ratingKey)?.with(owed(server))
    override suspend fun metadataBatch(server: PlexServer, ratingKeys: List<String>) = real.metadataBatch(server, ratingKeys).on(server)
    override suspend fun children(server: PlexServer, ratingKey: String) = real.children(server, ratingKey).on(server)
    override suspend fun playable(server: PlexServer, ratingKey: String) = real.playable(server, ratingKey)?.with(owed(server))
    override suspend fun search(server: PlexServer, query: String) = real.search(server, query).on(server)
    override suspend fun findHeld(server: PlexServer, titles: List<PlexItem>, maxAgeMs: Long) =
        real.findHeld(server, titles, maxAgeMs).let { found -> owed(server).let { o -> if (o.isEmpty()) found else found.mapValues { it.value.with(o) } } }
}
