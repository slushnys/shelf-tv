package dev.shelf.tv.ui

import android.util.Log
import dev.shelf.tv.plex.PlexHttpException
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexSection
import dev.shelf.tv.plex.PlexServer
import dev.shelf.tv.server.MediaClient
import dev.shelf.tv.server.UpNext
import dev.shelf.tv.server.isJellyfin
import dev.shelf.tv.server.safeError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

// How Home is read from the media server, what a failure changes and when it is asked again, as functions the ViewModel calls.

// ---------------------------------------------------------------- reading Home

data class LibraryShelf(val section: PlexSection, val items: List<PlexItem>)

/** What Home shows of the media server. */
data class HomeContent(
    val upNext: List<PlexItem> = emptyList(),
    val recent: List<LibraryShelf> = emptyList(),
    val sections: List<PlexSection> = emptyList(),
)

/**
 * One reading of Home. A part that could not be read is null, never empty: [upNext], or a section's entry in [recent]
 * (section key to its titles).
 */
class HomeAnswer(val sections: List<PlexSection>, val upNext: UpNext?, val recent: Map<String, List<PlexItem>?>) {
    /** Every part was read. Anything less is not saved, and is asked for again. */
    val complete: Boolean get() = upNext?.complete == true && sections.all { recent[it.key] != null }
}

/** Asks [s] for all of Home at once. Throws when the list of libraries cannot be read: the server then counts as not answering. */
suspend fun readHome(c: MediaClient, s: PlexServer): HomeAnswer = coroutineScope {
    suspend fun <T> part(name: String, block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("Shelf", "refresh: $name not read (${safeError(e)}): kept as it was")
        null
    }
    val upNext = async { part("up next") { c.continueWatching(s) } }
    val sections = c.sections(s)
    val recent = sections.map { sec -> async { sec.key to part("section ${sec.key}") { c.recentlyAdded(s, sec) } } }
    HomeAnswer(sections, upNext.await(), recent.awaitAll().toMap())
}

/** Home after [answer]: a part that failed stays as [shown]; a library the server no longer lists leaves. */
fun homeAfter(shown: HomeContent, answer: HomeAnswer): HomeContent = HomeContent(
    upNext = upNextAfter(shown.upNext, answer.upNext),
    recent = answer.sections.mapNotNull { sec ->
        val items = answer.recent[sec.key] ?: shown.recent.firstOrNull { it.section.key == sec.key }?.items
        items?.takeIf { it.isNotEmpty() }?.let { LibraryShelf(sec, it) }
    },
    sections = answer.sections,
)

/**
 * Up Next after [read] (null: not read). Of a partial one (Jellyfin's titles in progress without its Next Up) the next
 * episodes shown before stay, after the titles in progress and not beside an episode of the same show, as in a full one.
 */
private fun upNextAfter(shown: List<PlexItem>, read: UpNext?): List<PlexItem> {
    if (read == null) return shown
    if (read.complete) return read.items
    val keys = read.items.mapTo(HashSet()) { it.ratingKey }
    val shows = read.items.mapNotNullTo(HashSet()) { it.grandparentRatingKey }
    return read.items + shown.filter { (it.viewOffset ?: 0L) == 0L && it.ratingKey !in keys && it.grandparentRatingKey !in shows }
}

/**
 * All titles of [sections] in [sort] order, a page at a time: [onPage] gets the list so far after each. Throws when any page
 * cannot be read, or when [current] says the server is no longer the one shown: what [onPage] got by then is a part, not the library.
 */
suspend fun readLibrary(
    c: MediaClient, s: PlexServer, sections: List<PlexSection>, sort: String, current: () -> Boolean = { true }, onPage: (List<PlexItem>) -> Unit = {},
): List<PlexItem> {
    val out = ArrayList<PlexItem>()
    val seen = HashSet<String>() // a rescan between pages can repeat an item; grid keys must be unique
    for (sec in sections) {
        var start = 0
        var total = Int.MAX_VALUE
        while (start < total) {
            val page = c.allPage(s, sec, sort, start, if (start == 0) 70 else 500) // small first page: the grid shows fast
            if (!current()) throw java.io.IOException("another server is shown")
            if (page.items.isEmpty()) break
            page.items.filterTo(out) { seen.add(it.ratingKey) }
            start += page.items.size
            total = page.total
            onPage(out.toList())
        }
    }
    return out
}

// ---------------------------------------------------------------- whose Home it is

/** [s] stands in for the Plex server the user chose ([savedId]), which does not answer. */
fun isStandIn(s: PlexServer, savedId: String?): Boolean = !s.isJellyfin && savedId != null && savedId != s.id

/** Only a whole Home of the user's own server is written for the next start: never a loss, never a stand-in's. */
fun savesHome(answer: HomeAnswer, s: PlexServer, savedId: String?): Boolean = answer.complete && !isStandIn(s, savedId)

// ---------------------------------------------------------------- the hero

/**
 * The title Home's hero shows: the one of the tile the person is on ([place]; null: on the way to the tile Home lands on), else
 * of the last tile with a title they were on ([before]: they went on to an app, a pill, Search), else [landing].
 * [titleOf]: a tile's title, null for a tile without one and for one that is gone.
 */
fun homeHero(place: String?, before: String?, landing: PlexItem?, titleOf: (String) -> PlexItem?): PlexItem? =
    if (place == null) landing else titleOf(place) ?: before?.let(titleOf) ?: landing

/**
 * The hero's title once Home's is [wanted]: replaced only while the Home tab is in front (a title of the Movies grid or of
 * Search is in none of Home's rows, and the focus rests on it), and never by the same one, which may be known more fully.
 */
fun heroAfter(homeInFront: Boolean, shown: PlexItem?, wanted: PlexItem?): PlexItem? =
    if (!homeInFront || shown?.ratingKey == wanted?.ratingKey) shown else wanted

// ---------------------------------------------------------------- Up Next after the player

/** The show [item] is an episode of. */
fun showOf(item: PlexItem): String? = if (item.isEpisode) item.grandparentRatingKey else null

/** The card of [upNext] that stands for [item]: its own, else its show's (the player went on from the episode the row still has). */
fun upNextCard(upNext: List<PlexItem>, item: PlexItem): PlexItem? =
    upNext.firstOrNull { it.ratingKey == item.ratingKey } ?: showOf(item)?.let { show -> upNext.firstOrNull { showOf(it) == show } }

/**
 * [upNext] as the server sends it once it knows that [item] was left at [atMs]: last watched, so first, and in the place of its
 * show's card. A title that has no card there gets none: it comes with the refresh. [manyOfAShow]: the server (Jellyfin) keeps
 * every episode that is in progress, not only the show's last.
 */
fun upNextAfterPlaying(upNext: List<PlexItem>, item: PlexItem, atMs: Long, manyOfAShow: Boolean): List<PlexItem> {
    val card = upNextCard(upNext, item) ?: return upNext
    val first = (if (card.ratingKey == item.ratingKey) card else item).copy(viewOffset = atMs)
    val show = showOf(item)
    return listOf(first) + upNext.filter {
        it.ratingKey != item.ratingKey && (show == null || showOf(it) != show || (manyOfAShow && (it.viewOffset ?: 0L) > 0L))
    }
}

// ---------------------------------------------------------------- asking again

/** Automatic retries: the first wait, and the cap it doubles up to. */
private const val RETRY_BASE_MS = 4_000L
private const val RETRY_MAX_MS = 60_000L

/** The wait before retry number [attempt] (0 = the first): 4 s, 8 s, 16 s, 32 s, then every minute. */
fun retryWait(attempt: Int): Long = minOf(RETRY_MAX_MS, RETRY_BASE_MS shl attempt.coerceIn(0, 4))

/**
 * After a failed refresh Home is always asked for again (see [retryWait]). True: the server is also looked up anew (connect),
 * [sinceLookup] ms after the last time. A refused sign-in (401): connect signs in anew or signs out. No server there, or
 * another one, at the saved address: it may have moved, so once a minute. A server that says it is busy (5xx) is where it was.
 */
fun looksUpAfter(e: Throwable, sinceLookup: Long): Boolean {
    val code = (e as? PlexHttpException)?.code
    return when {
        code == 401 -> sinceLookup > 10_000 // connect ends in a refresh: a server that goes on refusing must not make a loop
        code != null && code >= 500 -> false
        else -> sinceLookup > 60_000
    }
}

/** What a network that comes up starts. */
enum class NetworkStep {
    /** A connect is under way. */
    SKIP,
    /** Home as it always is on a wake, not more often than its throttle allows. */
    REFRESH,
    /** The saved address at once, the lookup beside it. */
    REFRESH_AND_LOOK_UP,
    LOOK_UP,
}

/** [connecting]: a connect is running now; [ready]: a server is shown; [failing]: its last answer was a failure, or it is a stand-in. */
fun networkStep(connecting: Boolean, ready: Boolean, failing: Boolean): NetworkStep = when {
    connecting -> NetworkStep.SKIP
    !ready -> NetworkStep.LOOK_UP
    failing -> NetworkStep.REFRESH_AND_LOOK_UP
    else -> NetworkStep.REFRESH
}

private val libraryDone = Regex("\"state\"\\s*:\\s*[59]\\b") // 5 = an item's metadata is in, 9 = the item is deleted
private val deleted = Regex("\"metadataState\"\\s*:\\s*\"deleted\"")

/** A Plex notification of [type] that changes what the library holds: an item added, changed or deleted. */
fun libraryChanged(type: String, raw: String): Boolean =
    type == "timeline" && (libraryDone.containsMatchIn(raw) || deleted.containsMatchIn(raw))

// ---------------------------------------------------------------- answers that are kept

/** A lookup's answer: [value], or null for "it has none". A lookup that failed has no answer and is not kept. */
class Looked<T : Any>(val value: T?, val at: Long)

/** Shelf runs for weeks: a logo, a score or a trailer that was not there yesterday may be there today. */
private const val NONE_HOLDS_MS = 24 * 3_600_000L

/** True while [answer] needs no new lookup at [now]: "none" holds for a day. */
fun stillKnown(answer: Looked<*>?, now: Long): Boolean =
    answer != null && (answer.value != null || now - answer.at in 0 until NONE_HOLDS_MS)

// ---------------------------------------------------------------- what is said when the server does not answer

enum class HomeTrouble {
    /** The server does not answer. */
    SILENT,
    /** It answers, but not for every part of Home. */
    PARTIAL,
}

/**
 * How the server shown answers. [goodAt]: when all of Home was last read (wall clock; null = not yet). [since]: when the
 * [trouble] began. [said]: it has lasted long enough to be told (see [troubleWait]).
 */
data class HomeHealth(val goodAt: Long? = null, val trouble: HomeTrouble? = null, val since: Long? = null, val said: Boolean = false)

/** After a reading begun at [asked] that ended at [now]: [trouble] null = all of Home was read. */
fun HomeHealth.after(trouble: HomeTrouble?, asked: Long, now: Long): HomeHealth = when (trouble) {
    null -> HomeHealth(goodAt = now)
    this.trouble -> this
    else -> copy(trouble = trouble, since = asked)
}

/**
 * What failed to load loads again after this answer: the server is back from the trouble [before], or a list or page has
 * failed since ([missed]) though Home itself never did.
 */
fun loadsAgain(before: HomeTrouble?, now: HomeTrouble?, missed: Boolean): Boolean =
    now != HomeTrouble.SILENT && (missed || (before != null && before != now))

private const val TROUBLE_SAID_AFTER_MS = 5_000L

/** How long the trouble is still kept quiet: 5 s from its beginning, or from the wake if that came later. All in one clock's ms. */
fun troubleWait(began: Long, wokeAt: Long, now: Long): Long = (maxOf(began, wokeAt) + TROUBLE_SAID_AFTER_MS - now).coerceIn(0, TROUBLE_SAID_AFTER_MS)

/** The TV's way to write a time of day (12 or 24 hours) and a date. */
class Moments(val time: (Long) -> String, val day: (Long) -> String)

/**
 * "21:40" of today, "Dec 24, 21:40" of another day, after [today] or [before] ("at", "on"); null for a time that is not in the
 * past (the TV's clock was wrong).
 */
private fun moment(at: Long, now: Long, says: Moments, today: String, before: String): String? {
    if (at > now) return null
    fun dayOf(ms: Long) = java.util.Calendar.getInstance().run { timeInMillis = ms; get(java.util.Calendar.YEAR) to get(java.util.Calendar.DAY_OF_YEAR) }
    return if (dayOf(at) == dayOf(now)) "$today ${says.time(at)}" else "$before ${says.day(at)}, ${says.time(at)}"
}

/** Home's quiet line about [server] ("Plex", "Jellyfin"), or null when there is nothing to tell. [showing]: rows of an earlier answer are on screen. */
fun troubleLine(health: HomeHealth, server: String, showing: Boolean, now: Long, says: Moments): String? {
    if (!health.said) return null
    return when (health.trouble) {
        null -> null
        HomeTrouble.PARTIAL -> "$server did not send all of Home. Shelf keeps asking for the rest."
        HomeTrouble.SILENT -> {
            val was = health.goodAt?.takeIf { showing }?.let { moment(it, now, says, "at", "on") }
            "$server is not answering." + if (was != null) " Showing what was here $was." else " Shelf keeps trying."
        }
    }
}

/** Home's status text while Up Next is empty. "Nothing in progress" only once all of Home was read. */
fun emptyUpNextLine(health: HomeHealth, server: String, trouble: String?): String = when {
    trouble != null -> trouble
    health.goodAt != null -> "Nothing in progress. Start something in $server and it shows up here."
    else -> "Reading your $server library"
}

/** Settings, Account, while a server is shown: [account] when it answers. */
fun accountLine(health: HomeHealth, server: String, account: String, now: Long, says: Moments): String {
    if (!health.said || health.trouble != HomeTrouble.SILENT) return account
    val since = health.since?.let { moment(it, now, says, "since", "since") }
    return "$server is not answering" + (if (since != null) " $since" else "") + ". Press OK to try again"
}

// ---------------------------------------------------------------- a library grid

/** What a grid says besides its titles: [beside] the sort buttons, or [under] the titles (alone when there are none). */
data class GridNote(val beside: String? = null, val under: String? = null)

/**
 * [complete]: the whole library in this order is on screen; [partial]: only its first pages; [previous]: the order shown
 * before. [failed]: the last load ended early; false while it runs or after it succeeded. Why is the log's.
 */
fun gridNote(complete: Boolean, partial: Boolean, previous: Boolean, failed: Boolean): GridNote = when {
    complete -> GridNote()
    !failed -> GridNote(under = if (partial || previous) null else "Loading…")
    partial -> GridNote(under = "The rest did not load. Shelf loads it when the server answers again.")
    previous -> GridNote(beside = "This order did not load. The titles are in the order from before.")
    else -> GridNote(under = "The library did not load. Shelf loads it when the server answers again.")
}
