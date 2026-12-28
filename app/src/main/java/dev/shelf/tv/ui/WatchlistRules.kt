package dev.shelf.tv.ui

import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.seerr.SeerrException
import dev.shelf.tv.seerr.AutoRequest
import dev.shelf.tv.seerr.SeerrDownload
import dev.shelf.tv.seerr.SeerrMediaInfo
import dev.shelf.tv.seerr.SeerrQuality
import dev.shelf.tv.seerr.SeerrSeason
import dev.shelf.tv.seerr.SeerrService
import dev.shelf.tv.seerr.SeerrVideo
import dev.shelf.tv.server.sameName
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

// The Watchlist's decisions, kept pure so they are unit tested; WatchlistStore holds the state they are made from.

// ---------------------------------------------------------------- the list and what was just changed on it

/**
 * A change made on the TV that the last read may not show yet: [item] put on the list ([on]) or taken off. [seq] orders
 * them; [landedAt] is when Plex took it (null: still on its way); [fallback] the change before it that had landed.
 */
data class ListIntent(val item: PlexItem, val on: Boolean, val seq: Long, val landedAt: Long? = null, val fallback: ListIntent? = null)

/** A read that started this long after a write landed is the truth, whatever it says. */
const val INTENT_SETTLE_MS = 3_000L

/** The list shown: the last read one with the changes on top of it, added titles in front (newest first), removed ones gone. */
fun applyIntents(read: List<PlexItem>, intents: Collection<ListIntent>): List<PlexItem> {
    if (intents.isEmpty()) return read
    val changed = intents.mapTo(HashSet()) { it.item.ratingKey }
    val added = intents.filter { it.on }.sortedByDescending { it.seq }.map { it.item }
    return added + read.filter { it.ratingKey !in changed }
}

/** The intents still needed after a read of [read] keys that started at [readStartedAt]; one not landed yet always is. */
fun settleIntents(intents: Map<String, ListIntent>, read: Set<String>, readStartedAt: Long): Map<String, ListIntent> =
    intents.filter { (key, intent) ->
        val landed = intent.landedAt ?: return@filter true
        (key in read) != intent.on && readStartedAt < landed + INTENT_SETTLE_MS
    }

// ---------------------------------------------------------------- download

/** Two presses of OK closer than this are one press by a quick thumb: the second must not act on what the first brought up. */
const val DOUBLE_PRESS_MS = 700L

/** How Shelf stands with Seerr: none, found but not signed in, signed in. */
enum class SeerrLink { NONE, FOUND, CONNECTED }

/** Seerr was asked about a title; [info] null = it was never requested. */
data class MediaAnswer(val info: SeerrMediaInfo?)

/** What a title's page and tile say about having or getting it. */
sealed interface DownloadState {
    data object Checking : DownloadState
    data object InLibrary : DownloadState
    data object NoSeerr : DownloadState
    data object CanAsk : DownloadState
    data class Counting(val secondsLeft: Int) : DownloadState
    data object Sending : DownloadState
    data object WaitingForApproval : DownloadState
    data object Requested : DownloadState
    data class Downloading(val percent: Int, val minutesLeft: Int?) : DownloadState
    /** Seerr has it, this server does not list it yet. */
    data object Downloaded : DownloadState
    data object Blocked : DownloadState
    /** Shelf asked for this film to be deleted, and nobody knows yet whether it was. */
    data object DeleteOpen : DownloadState
    data object NotFindable : DownloadState
    data class Failed(val message: String) : DownloadState
}

/**
 * The one place that decides it. [held]: the library of the server in use has it (null: it could not say, which is never
 * "no"). [deleteOpen]: it may just have been deleted. [detailed]: the title's full details were read (without them a missing tmdb id means nothing yet). A title in the
 * library wins over everything; a countdown or a request on its way over what Seerr last said.
 */
fun downloadState(
    held: Boolean?,
    detailed: Boolean,
    tmdb: Int?,
    countdown: Int?,
    sending: Boolean,
    failed: String?,
    link: SeerrLink,
    media: MediaAnswer?,
    moreSeasons: Boolean,
    deleteOpen: Boolean = false,
): DownloadState {
    if (held == true) return DownloadState.InLibrary
    if (deleteOpen) return DownloadState.DeleteOpen
    if (countdown != null) return DownloadState.Counting(countdown)
    if (sending) return DownloadState.Sending
    val told = media?.let { seerrState(it.info, moreSeasons) }
    // On its way or there already: that stays true whatever else went wrong since.
    val underWay = told?.takeIf { it != DownloadState.CanAsk && it !is DownloadState.Failed }
    // What Seerr knows about such a title is still told; only the offer to ask for it waits for the library.
    if (held == null) return underWay ?: DownloadState.Checking
    if (tmdb == null) return if (detailed) DownloadState.NotFindable else DownloadState.Checking
    if (link == SeerrLink.NONE) return DownloadState.NoSeerr
    if (failed != null) return underWay ?: DownloadState.Failed(failed)
    if (link == SeerrLink.FOUND) return DownloadState.CanAsk
    return told ?: DownloadState.Checking
}

/** The Radarr or Sonarr a request goes to. */
sealed interface RequestServer {
    /** Seerr's default server. None set up at all is the same request: Seerr says what is wrong. */
    data object Default : RequestServer
    /** No default, but only this one it could be. */
    data class Only(val id: Int) : RequestServer
    /** Several and none the default: the choice is the owner's. */
    data object Undecided : RequestServer
}

/**
 * Seerr sends a request that names no server to its default one. Without a default it approves the request and sends it
 * nowhere, without a word: so it is named then ([RequestServer.Only]), or not asked at all ([RequestServer.Undecided]).
 */
fun requestServer(services: List<SeerrService>): RequestServer {
    val fit = services.filter { !it.is4k }
    return when {
        fit.isEmpty() || fit.any { it.isDefault } -> RequestServer.Default
        fit.size == 1 -> RequestServer.Only(fit[0].id)
        else -> RequestServer.Undecided
    }
}

/** The server whose quality the page names: the one a request goes to. */
fun requestService(services: List<SeerrService>): SeerrService? = when (val to = requestServer(services)) {
    RequestServer.Default -> services.firstOrNull { it.isDefault && !it.is4k }
    is RequestServer.Only -> services.firstOrNull { it.id == to.id && !it.is4k }
    RequestServer.Undecided -> null
}

fun undecidedLine(show: Boolean): String = (if (show) "Sonarr" else "Radarr").let { kind ->
    "Seerr has several $kind servers and none is the default. Choose one in Seerr: Settings, Services, $kind, Default Server."
}

private const val REQUEST_PENDING = 1
private const val REQUEST_APPROVED = 2
private const val REQUEST_DECLINED = 3
private const val REQUEST_FAILED = 4
/** Also of a new request: Seerr takes the title for available, closes the request at once and sends nothing to Radarr. */
internal const val REQUEST_COMPLETED = 5

/** Seerr's view of a title ([info] null: never requested); [moreSeasons]: a show has seasons still to ask for. */
fun seerrState(info: SeerrMediaInfo?, moreSeasons: Boolean): DownloadState {
    if (info == null) return DownloadState.CanAsk
    if (info.status == 6) return DownloadState.Blocked
    if (info.status == 5) return DownloadState.Downloaded
    if (info.downloadStatus.isNotEmpty()) return downloadProgress(info.downloadStatus)
    val asked = info.requests.map { it.status }
    return when (info.status) {
        2 -> DownloadState.WaitingForApproval
        3 -> when {
            asked.isNotEmpty() && asked.all { it == REQUEST_FAILED } -> DownloadState.Failed("Seerr could not hand this over. Look at the request in Seerr.")
            REQUEST_PENDING in asked && REQUEST_APPROVED !in asked -> DownloadState.WaitingForApproval
            else -> DownloadState.Requested
        }
        // Some of a show is there: a request still open is told before more seasons are offered.
        4 -> when {
            REQUEST_PENDING in asked -> DownloadState.WaitingForApproval
            REQUEST_APPROVED in asked -> DownloadState.Requested
            moreSeasons -> DownloadState.CanAsk
            else -> DownloadState.Downloaded
        }
        // Unknown or deleted: the last request says what happens. One approved before the title was deleted fetches nothing any more.
        else -> when (asked.lastOrNull()) {
            REQUEST_PENDING -> DownloadState.WaitingForApproval
            REQUEST_APPROVED -> if (info.status == 7) DownloadState.CanAsk else DownloadState.Requested
            REQUEST_DECLINED -> DownloadState.Failed("Seerr declined the last request for this.")
            REQUEST_FAILED -> DownloadState.Failed("Seerr could not hand this over. Look at the request in Seerr.")
            else -> DownloadState.CanAsk
        }
    }
}

/** On its way: something to keep asking Seerr about. */
fun inFlight(info: SeerrMediaInfo?): Boolean = when (seerrState(info, moreSeasons = false)) {
    DownloadState.WaitingForApproval, DownloadState.Requested -> true
    is DownloadState.Downloading -> true
    else -> false
}

/** Seconds in a "00:12:34" or "1.02:03:04" time left; null when it says nothing. */
fun timeLeftSeconds(text: String?): Long? {
    val parts = text?.split(':') ?: return null
    if (parts.size != 3) return null
    val days = if ('.' in parts[0]) parts[0].substringBefore('.').toLongOrNull() ?: return null else 0L
    val hours = parts[0].substringAfter('.').toLongOrNull() ?: return null
    val minutes = parts[1].toLongOrNull() ?: return null
    val seconds = parts[2].substringBefore('.').toLongOrNull() ?: return null
    return days * 86_400 + hours * 3_600 + minutes * 60 + seconds
}

/** All of a title's downloads as one: the share that has arrived, and the longest time left among them. */
fun downloadProgress(downloads: List<SeerrDownload>): DownloadState.Downloading {
    val size = downloads.sumOf { it.size ?: 0.0 }
    val left = downloads.sumOf { it.sizeLeft ?: 0.0 }
    val percent = if (size > 0) ((size - left) / size * 100).toInt().coerceIn(0, 100) else 0
    val seconds = downloads.mapNotNull { timeLeftSeconds(it.timeLeft) }.maxOrNull()?.takeIf { it > 0 }
    return DownloadState.Downloading(percent, seconds?.let { ((it + 59) / 60).toInt() })
}

/** The Download button's words; null: no button (the status line says why). */
fun downloadLabel(state: DownloadState, show: Boolean): String? = when (state) {
    DownloadState.InLibrary -> if (show) "Open Show" else "Play"
    DownloadState.NoSeerr, DownloadState.NotFindable, DownloadState.Blocked, DownloadState.DeleteOpen -> null
    DownloadState.Checking -> "Checking"
    DownloadState.CanAsk, is DownloadState.Failed -> "Download"
    is DownloadState.Counting -> "Undo"
    DownloadState.Sending -> "Requesting"
    DownloadState.WaitingForApproval, DownloadState.Requested -> "Requested"
    is DownloadState.Downloading -> "Downloading ${state.percent}%"
    DownloadState.Downloaded -> "Downloaded"
}

/** A press on the button does something in these states. */
fun downloadPressable(state: DownloadState): Boolean =
    state == DownloadState.InLibrary || state == DownloadState.CanAsk || state is DownloadState.Failed || state is DownloadState.Counting

/** Said wherever it matters that Seerr's Auto-Request is on: adding a title is then as good as Download. */
fun autoRequestLine(auto: AutoRequest): String {
    val what = if (auto.movies && auto.shows) "everything" else if (auto.movies) "every movie" else "every show"
    return "Seerr downloads $what on the Watchlist by itself. Change that in Settings."
}

/** Free space with the GB Seerr and Radarr count in (1024s): "235 GB", "3.4 TB". */
fun freeSpace(bytes: Long): String {
    val gb = bytes / (1L shl 30)
    return if (gb < 1000) "$gb GB" else String.format(Locale.US, "%.1f TB", bytes / (1L shl 40).toDouble())
}

/**
 * Seerr's own [words] as the screen may say them ("Movie quota exceeded."), or null for none and for what only a log should
 * have: a status, an exception's name, a system error, an address ("Request failed with status code 502", "connect ECONNREFUSED ...").
 */
fun seerrWords(words: String?): String? = words?.takeIf { it.isNotBlank() && !technical.containsMatchIn(it) }

private val technical = Regex("(?i:\\b(?:status|code|http)\\b\\D{0,8}\\d{3})|\\bE[A-Z]{4,}\\b|\\w(?:Error|Exception)\\b|://|[{<]")

/** What the screen says when Seerr at [host] did not do what it was asked. The log has the status. */
fun seerrFailure(host: String, e: Throwable, signingIn: Boolean = false): String {
    val at = "Seerr at $host"
    if (e !is SeerrException) {
        return if (e is kotlinx.serialization.SerializationException || e is IllegalArgumentException) "$at sent an answer Shelf cannot read."
        else "$at did not answer. Check that it is on."
    }
    val said = seerrWords(e.words)
    return when {
        said?.contains("Plex login is disabled", ignoreCase = true) == true -> "$at does not allow signing in with Plex."
        signingIn && e.code == 403 -> "$at does not let this Plex account sign in."
        said != null -> "$at: $said"
        isNoAnswerStatus(e.code) -> "$at has a problem. Try again later."
        else -> "$at refused the request. Look in Seerr, or try again later."
    }
}

/** The one line under the buttons. [autoRequest]: [autoRequestLine] when it is on for this kind of title, else null. */
fun statusLine(
    state: DownloadState,
    link: SeerrLink,
    host: String,
    quality: SeerrQuality?,
    autoRequest: String?,
    onList: Boolean,
    server: String,
    libraryFailed: Boolean,
    detailsFailed: Boolean,
): String = when (state) {
    DownloadState.CanAsk -> when {
        autoRequest != null && !onList -> autoRequest
        link == SeerrLink.FOUND -> "Downloads go through Seerr at $host. The first one signs in there with your Plex account."
        quality != null -> "Quality: ${quality.profile}." + (quality.freeBytes?.let { " The server's drive it goes to has ${freeSpace(it)} free." } ?: "")
        else -> ""
    }
    is DownloadState.Counting -> "Downloading starts in ${counted(state.secondsLeft, "second")}."
    DownloadState.Sending -> "Asking Seerr."
    DownloadState.WaitingForApproval -> "Waiting for someone to approve it in Seerr."
    DownloadState.Requested -> "Seerr is looking for a copy. It shows up here when it has downloaded."
    is DownloadState.Downloading -> state.minutesLeft?.let { "${formatMinutes(it)} left" } ?: ""
    DownloadState.Downloaded -> "Downloaded. $server has not added it yet."
    DownloadState.NoSeerr -> "To download from here, connect Seerr in Settings."
    DownloadState.NotFindable -> "Seerr has no id for this title, so it cannot be requested from here."
    DownloadState.DeleteOpen -> "Whether this film was deleted is not known yet. Shelf is finding out."
    DownloadState.Blocked -> "Seerr has this title on its blocklist."
    is DownloadState.Failed -> state.message
    // The page asks again by itself while it says so.
    DownloadState.Checking -> if (libraryFailed) "$server did not answer. Shelf tries again." else if (detailsFailed) "plex.tv did not answer. Shelf tries again." else ""
    DownloadState.InLibrary -> ""
}

/** A free space read longer ago than this is asked for again when a page shows it. */
const val SPACE_OLD_MS = 30_000L
/** Seerr answers with the number it had and fetches a new one behind that: the second ask, this much later, gets it. */
const val SPACE_AGAIN_MS = 3_000L
/** What a deleted film took can come back this long after Seerr said that it is deleted. */
const val SPACE_FREED_MS = 60_000L

/**
 * When a page that shows the free space asks for it, in ms from [now]: at once when the number is old, and once more when a film
 * deleted at [freedAt] has made room. [readAt]: the last whole answer (null: none).
 */
fun spaceAsks(now: Long, readAt: Long?, freedAt: Long?): List<Long> {
    val freed = freedAt?.let { it + SPACE_FREED_MS }
    val old = readAt == null || now - readAt >= SPACE_OLD_MS || (freed != null && freed in (readAt + 1)..now)
    return listOfNotNull(0L.takeIf { old }, freed?.let { it - now }?.takeIf { it > 0 })
}

/** What Seerr's old request for a deleted title stands in the way of: a new one is refused while it is there. */
const val OLD_REQUEST = "Seerr still has the old request for this. Delete that request in Seerr, then press Download again."

/** Seerr closed a new request at once ([REQUEST_COMPLETED]) and shows no reason for it. */
const val CLOSED_REQUEST = "Seerr closed the request at once, as if the title were downloaded already. Nothing is downloaded. Look in Seerr."

/** Seerr's row of a deleted film still says "downloaded", and it could not be put right ([e]): a request would fetch nothing, so none is sent. */
fun rowStuckLine(host: String, e: Throwable): String = "Seerr at $host still lists this film as downloaded, " + when {
    (e as? SeerrException)?.code.let { it == 401 || it == 403 } -> "and your Plex account may not change that. It needs the right to manage requests there."
    e is SeerrException -> "and could not change that. Try again later."
    else -> "and did not answer when Shelf asked it to change that. Try again later."
} + " Nothing was requested."

/** "1 app", "2 apps". */
fun counted(n: Int, what: String): String = "$n $what" + if (n == 1) "" else "s"

/** A watched mark of an online title is asked for again after a day. */
const val SEEN_TTL_MS = 24 * 3_600_000L

/** The mark at a Watchlist tile's corner; null: none of its own (a held title shows the library's marks). */
fun tileBadge(held: PlexItem?, state: DownloadState): String? = when {
    held != null -> if (held.isMovie && !held.watched && (held.viewOffset ?: 0L) == 0L) "Ready" else null
    state is DownloadState.Counting -> "In ${state.secondsLeft} s"
    state is DownloadState.Downloading -> "${state.percent}%"
    state == DownloadState.Requested || state == DownloadState.WaitingForApproval || state == DownloadState.Sending -> "Requested"
    else -> null
}

// ---------------------------------------------------------------- seasons

data class SeasonChoice(val label: String, val seasons: List<Int>)

/** A show's numbered seasons with episodes (specials never count). */
private fun numbered(seasons: List<SeerrSeason>): List<Int> {
    val all = seasons.filter { it.seasonNumber > 0 }
    return all.filter { it.episodeCount > 0 }.ifEmpty { all }.map { it.seasonNumber }.distinct().sorted()
}

/** The seasons not there and not asked for yet. */
fun openSeasons(seasons: List<SeerrSeason>, info: SeerrMediaInfo?): List<Int> {
    val taken = HashSet<Int>()
    info?.seasons?.filter { it.status in 2..5 }?.forEach { taken += it.seasonNumber }
    info?.requests?.filter { it.status == REQUEST_PENDING || it.status == REQUEST_APPROVED }
        ?.forEach { r -> r.seasons.forEach { taken += it.seasonNumber } }
    return numbered(seasons).filter { it !in taken }
}

/** What Download asks about a show: empty = nothing left, one = no question. */
fun seasonChoices(seasons: List<SeerrSeason>, info: SeerrMediaInfo?): List<SeasonChoice> {
    val all = numbered(seasons)
    val left = openSeasons(seasons, info)
    if (left.isEmpty()) return emptyList()
    if (left.size == 1) return listOf(SeasonChoice("Season ${left[0]}", left))
    val latest = left.last()
    return listOf(
        SeasonChoice("Season ${left.first()}", listOf(left.first())),
        SeasonChoice("Season $latest" + if (latest == all.last()) " (latest)" else "", listOf(latest)),
        SeasonChoice(if (left.size == all.size) "All ${left.size} Seasons" else "All ${left.size} Remaining Seasons", left),
    )
}

// ---------------------------------------------------------------- small ones

/** "Out 18 December 2026" for a release date after [today]; null otherwise. */
fun releaseLine(date: String?, today: LocalDate): String? {
    val day = date?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() } ?: return null
    return if (day.isAfter(today)) "Out " + day.format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.US)) else null
}

/** The video id of the first YouTube trailer among Seerr's related videos. */
fun youtubeTrailerOf(videos: List<SeerrVideo>): String? = videos.firstNotNullOfOrNull { v ->
    if (v.site.equals("YouTube", ignoreCase = true) && v.type.equals("Trailer", ignoreCase = true)) youtubeId(v.url) else null
}

/** Where a title's trailer is to be had. */
sealed interface TrailerFrom {
    /** Plex's own, played by the backdrop's player. */
    data object Plex : TrailerFrom
    /** The video [id], played in Shelf by YouTube's player. */
    data class Youtube(val id: String) : TrailerFrom
    /** Seerr was not heard yet: a press waits for it. */
    data object Unheard : TrailerFrom
    /** Nobody names one: YouTube's search at [url]. */
    data class Search(val url: String) : TrailerFrom
}

data class TrailerWay(val label: String, val from: TrailerFrom)

/**
 * Every title not in the library offers one, so its page and its menu always lead with the trailer and never with Download:
 * Plex's own ([plex]: its URL, "" for none, null for not looked up yet), else the one Seerr names ([youtube]: its video id,
 * "" for none, null for not heard yet), else YouTube's search.
 */
fun trailerWay(plex: String?, youtube: String?, title: String, year: Int?): TrailerWay = when {
    plex != "" -> TrailerWay("Trailer", TrailerFrom.Plex)
    youtube == null -> TrailerWay("Trailer", TrailerFrom.Unheard)
    youtube != "" -> TrailerWay("Trailer", TrailerFrom.Youtube(youtube))
    else -> TrailerWay(
        "Find Trailer on YouTube",
        TrailerFrom.Search("https://www.youtube.com/results?search_query=" + java.net.URLEncoder.encode(listOfNotNull(title, year, "trailer").joinToString(" "), "UTF-8")),
    )
}

const val FIND_TILE = "wl-find"

/** A Watchlist tile's focus key. */
fun watchlistTile(key: String): String = "wl:$key"

/** The online results [library]'s own do not already have: neither by guid nor by name ([sameName]). */
fun catalogNotInLibrary(library: List<PlexItem>, catalog: List<PlexItem>): List<PlexItem> =
    catalog.filterNot { c -> library.any { l -> (c.guid != null && l.guid == c.guid) || sameName(l, c) } }

/**
 * Search's two groups: what the library has (its own results, then what only the online search matched, by another spelling or
 * a year) and what it does not. [held]: the library's answer about [online], a title's key to its own item.
 */
fun splitResults(library: List<PlexItem>, online: List<PlexItem>, held: Map<String, PlexItem>): Pair<List<PlexItem>, List<PlexItem>> {
    val own = (library + online.mapNotNull { held[it.ratingKey] }).distinctBy { it.ratingKey }
    return own to catalogNotInLibrary(own, online.filter { it.ratingKey !in held })
}
