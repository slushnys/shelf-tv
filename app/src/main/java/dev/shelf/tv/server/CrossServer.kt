@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.shelf.tv.server

import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexMedia
import dev.shelf.tv.plex.PlexPart
import dev.shelf.tv.plex.PlexStream
import kotlin.math.abs

// The same title on the other server: a Jellyfin title's TrueHD/7.1 track plays from Plex's copy of it (Plex's direct stream
// keeps 7.1 as E-AC3, Jellyfin's ffmpeg makes 5.1 at most). Pure, so it is unit tested.

/** The external ids both servers know a title by ("imdb://tt…", "tmdb://…", "tvdb://…"), lower case; others left out. */
fun externalIds(item: PlexItem): Set<String> =
    item.guids.mapNotNullTo(HashSet()) { g ->
        val id = g.id.trim().lowercase()
        id.takeIf { s -> EXTERNAL_SCHEMES.any { p -> s.startsWith(p) } && s.substringAfter("://").isNotBlank() }
    }

private val EXTERNAL_SCHEMES = listOf("imdb://", "tmdb://", "tvdb://")

/** True when [a] and [b] are the same movie or show: of one type, sharing an external id. */
fun sameTitle(a: PlexItem, b: PlexItem): Boolean =
    a.type == b.type && externalIds(a).any { id -> id in externalIds(b) }

private fun plain(title: String): String =
    java.text.Normalizer.normalize(title, java.text.Normalizer.Form.NFD).lowercase(java.util.Locale.ROOT).filter { it.isLetterOrDigit() }

/** The same movie or show going by name: type, title without accents and punctuation, year give or take one (both known). */
fun sameName(a: PlexItem, b: PlexItem): Boolean =
    a.type == b.type && a.year != null && b.year != null && kotlin.math.abs(a.year - b.year) <= 1 && plain(a.title) == plain(b.title)

/**
 * [titles]' keys to the keys of the items of [library] that are the same movie or show ([sameTitle]'s rule, indexed). One that
 * carries no id at all (an online search's result) goes by name.
 */
fun matchByExternalIds(titles: List<PlexItem>, library: List<PlexItem>): Map<String, String> {
    val byId = HashMap<String, String>()
    // The first copy of a title wins.
    for (item in library.asReversed()) for (id in externalIds(item)) byId[item.type + " " + id] = item.ratingKey
    return titles.mapNotNull { t ->
        val ids = externalIds(t)
        val own = if (ids.isEmpty()) library.firstOrNull { sameName(t, it) }?.ratingKey else ids.firstNotNullOfOrNull { byId[t.type + " " + it] }
        own?.let { t.ratingKey to it }
    }.toMap()
}

/** Of [candidates] (a search's), the ones worth asking for their ids: [like]'s type, its year give or take one (when both have one). */
fun twinCandidates(like: PlexItem, candidates: List<PlexItem>): List<PlexItem> =
    candidates.filter { c -> c.type == like.type && (like.year == null || c.year == null || kotlin.math.abs(c.year - like.year) <= 1) }

/** The episode of [episodes] (a season's) numbered as [like] is: season and episode number. */
fun sameEpisode(like: PlexItem, episodes: List<PlexItem>): PlexItem? =
    episodes.firstOrNull { e -> e.isEpisode && e.index == like.index && (e.parentIndex == null || e.parentIndex == like.parentIndex) }

/** A codec's name on either server as one name: Jellyfin's "subrip", "dca", "pgssub" are Plex's "srt", "dts", "pgs". */
fun sameCodecName(codec: String?): String? = when (val c = codec?.lowercase()) {
    null -> null
    "subrip" -> "srt"
    "dca" -> "dts"
    "pgssub", "hdmv_pgs_subtitle" -> "pgs"
    "dvb_subtitle" -> "dvbsub"
    "ssa" -> "ass"
    else -> c
}

private fun lang(l: String?): String? = l?.let { c -> androidx.media3.common.util.Util.normalizeLanguageCode(c) }

/**
 * The stream of [streams] (the other server's copy of the title) that is [s]: the same type, language and codec, for audio
 * the same channel count; the same title, then the same forced flag break a tie, then the first. Stream ids are never
 * compared: each server numbers its own. Null when there is none.
 */
fun matchingStream(s: PlexStream, streams: List<PlexStream>): PlexStream? {
    val same = streams.filter { o ->
        o.streamType == s.streamType && lang(o.languageCode) == lang(s.languageCode) && sameCodecName(o.codec) == sameCodecName(s.codec) &&
            (s.streamType != 2 || o.channels == s.channels)
    }
    return same.firstOrNull { o -> o.title != null && o.title.equals(s.title, ignoreCase = true) }
        ?: same.firstOrNull { o -> o.forced == s.forced }
        ?: same.firstOrNull()
}

/** True for an audio track whose conversion keeps more on Plex: above 5.1 (Jellyfin's E-AC3 is 5.1 at most). */
fun needsPlexForSurround(s: PlexStream?): Boolean = s != null && s.streamType == 2 && (s.channels ?: 0) > 6

/** How far the other server's copy may differ in length and still be the same file (a remux of the same cut). */
const val TWIN_LENGTH_TOLERANCE_MS = 5_000L

/**
 * Of [candidates] (the other server's copies of the title: its Media list), the index of the one that is [file] (the title's
 * own): one part, as long as [file] give or take [toleranceMs]; of several, the same size class (above 1080p or not), then
 * the same Dolby Vision, then the closest length. Null when none is that long: another cut or edition, where the resume
 * position, the sidecar subtitles and the markers would not line up.
 */
fun twinMediaIndex(file: PlexMedia, candidates: List<PlexMedia>, toleranceMs: Long = TWIN_LENGTH_TOLERANCE_MS): Int? {
    val length = file.parts.firstOrNull()?.duration ?: return null
    fun dv(m: PlexMedia) = m.parts.firstOrNull()?.streams?.any { s -> s.streamType == 1 && s.doviPresent == true } == true
    fun off(m: PlexMedia) = abs((m.parts.single().duration ?: Long.MAX_VALUE / 2) - length)
    return candidates.withIndex()
        .filter { (_, m) -> m.parts.size == 1 && m.parts[0].duration != null && off(m) <= toleranceMs }
        .minWithOrNull(
            compareBy<IndexedValue<PlexMedia>>({ (_, m) -> if (m.above1080p == file.above1080p) 0 else 1 }, { (_, m) -> if (dv(m) == dv(file)) 0 else 1 })
                .thenBy { (_, m) -> off(m) },
        )?.index
}

/** A Plex part's selected audio and subtitle streams (null: none flagged; for the subtitle, none shown). */
data class StreamSelection(val audio: Long?, val subtitle: Long?)

fun selectionOf(part: PlexPart): StreamSelection = StreamSelection(
    part.streams.firstOrNull { s -> s.streamType == 2 && s.selected }?.id,
    part.streams.firstOrNull { s -> s.streamType == 3 && s.selected }?.id,
)

/**
 * The selection to set on a part that has [now] so that Plex converts [want] (its subtitle only when one is wanted: a
 * stream without one asks for none); null when [now] already is that.
 */
fun selectionChange(now: StreamSelection, want: StreamSelection): StreamSelection? {
    val audio = want.audio?.takeIf { a -> a != now.audio }
    val subtitle = want.subtitle?.takeIf { x -> x != now.subtitle }
    return if (audio == null && subtitle == null) null else StreamSelection(audio, subtitle)
}

/**
 * What puts back [before] on a part after [set] (a [selectionChange]) was set there: the audio, and the subtitle (0: none,
 * as Plex takes it) only where [set] changed them; null when there is nothing to put back.
 */
fun selectionRestore(before: StreamSelection, set: StreamSelection): StreamSelection? {
    val audio = before.audio?.takeIf { set.audio != null && set.audio != before.audio }
    val subtitle = if (set.subtitle != null && set.subtitle != before.subtitle) before.subtitle ?: 0L else null
    return if (audio == null && subtitle == null) null else StreamSelection(audio, subtitle)
}
