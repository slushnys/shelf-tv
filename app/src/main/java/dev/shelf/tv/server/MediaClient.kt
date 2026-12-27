package dev.shelf.tv.server

import dev.shelf.tv.plex.LibraryPage
import dev.shelf.tv.plex.PlexHttpException
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexPart
import dev.shelf.tv.plex.PlexSection
import dev.shelf.tv.plex.PlexServer
import dev.shelf.tv.plex.PlexStream
import dev.shelf.tv.plex.plexImageUrl
import dev.shelf.tv.jellyfin.jellyfinImageUrl

/** Which kind of media server a [PlexServer] is: its [PlexServer.kind], and the backend chosen in Settings (Prefs.backend). */
object ServerKind {
    const val PLEX = "plex"
    const val JELLYFIN = "jellyfin"
}

val PlexServer.isJellyfin: Boolean get() = kind == ServerKind.JELLYFIN

/**
 * One direct stream session as the server will send it (see PlayerScreen.startDirectStream): the video copied as it is,
 * the audio converted, one progressive MKV at [url] that cannot seek (a seek is a new session).
 */
class DirectStreamPlan(
    val url: String,
    /** The request's parameters for the log, the token left out. */
    val request: String,
    /** What the server decided, for the log; null where it has no decision step (Jellyfin). */
    val decision: String?,
    /** Why the server would not copy the video (or burn the subtitle in), or why it could not say: null when it will copy. */
    val refusal: String?,
    /** The embedded subtitle stream asked for is muxed into the stream. */
    val carriesSubtitle: Boolean,
    /** The stream keeps the file's timestamps (no offset to add); false: they count from the session's start, on whole seconds. */
    val keepsTimestamps: Boolean,
    /** The player adds the sidecar subtitle files beside the stream. */
    val sidecars: Boolean,
    /** The file's audio stream the server says it converts; null where it does not say (Jellyfin takes the index asked for). */
    val audioStream: Long? = null,
    /** The file's subtitle stream the server says it carries, likewise. */
    val subtitleStream: Long? = null,
)

/** Up Next as the server gave it; [complete] false: a part of it could not be read (Jellyfin's Next Up), so a title missing here is not gone. */
class UpNext(val items: List<PlexItem>, val complete: Boolean = true)

/**
 * What a server says of a film's files. [listed]: it still has the title; [there]: at least one of its files can be read
 * now. [paths] of the files on the server, and the Plex library ([section]) it is in, for [MediaClient.lookAgain].
 */
class FilmFiles(val listed: Boolean, val there: Boolean, val paths: List<String> = emptyList(), val section: String? = null) {
    companion object { val NONE = FilmFiles(listed = false, there = false) }
}

/** Scrub thumbnails of one part, whichever server made them (Plex's BIF, Jellyfin's trickplay tiles). */
interface ScrubThumbs {
    val size: Int
    /** Index of the thumbnail at or just before [positionMs]; -1 when there is none. */
    fun indexAt(positionMs: Long): Int
    /** Thumbnail [i], decoded (off the main thread); null when it cannot be had. */
    suspend fun image(i: Int): android.graphics.Bitmap?
}

/**
 * What the app asks of a media server, whichever it is: the library, its art, direct play and playback reports. The
 * items are the app's models (PlexItem and the rest, named after the first server), and every key in them is the client's
 * own: a Jellyfin client namespaces its ids (see jellyfin.jfKey), so Prefs keys, the Home cache, focus memory and the
 * logo/IMDb caches never mix the two servers' titles. What Plex alone does (plex.tv sign-in, the HLS transcode, the
 * notification socket, online trailers) stays on PlexClient.
 */
interface MediaClient {
    /**
     * True when the server converts for this app in a direct stream ([directStream]: the video copied, the audio converted).
     * False: direct play only, and a title or track that needs conversion fails clearly instead.
     */
    val converts: Boolean

    /** True when the server also makes the HLS transcode (the last resort: the video converted too). Plex only. */
    val transcodes: Boolean

    suspend fun continueWatching(server: PlexServer): UpNext
    suspend fun sections(server: PlexServer): List<PlexSection>
    suspend fun recentlyAdded(server: PlexServer, section: PlexSection, count: Int = 24): List<PlexItem>
    /** [sort] is a Plex sort key ("addedAt:desc", "titleSort", "originallyAvailableAt:desc"): the grid's and Prefs' own. */
    suspend fun allPage(server: PlexServer, section: PlexSection, sort: String, start: Int, size: Int): LibraryPage
    suspend fun metadata(server: PlexServer, ratingKey: String): PlexItem?
    suspend fun metadataBatch(server: PlexServer, ratingKeys: List<String>): List<PlexItem>
    /** A show's seasons, a season's episodes. */
    suspend fun children(server: PlexServer, ratingKey: String): List<PlexItem>
    /** Full metadata incl. media parts and streams, intro/credits markers and the external ids, for playback. */
    suspend fun playable(server: PlexServer, ratingKey: String): PlexItem?
    /** Local trailers and other extras; a trailer's part plays through [directPlayUrl]. */
    suspend fun extras(server: PlexServer, ratingKey: String): List<PlexItem>
    suspend fun search(server: PlexServer, query: String): List<PlexItem>
    /**
     * Which of [titles] (online ones, see plex/PlexCatalog.kt) this library has: the title's own key to the server's item.
     * Throws when the server cannot be asked: that is no answer, never "not in the library". [maxAgeMs]: how old an answer
     * will do, where asking means listing the whole library.
     */
    suspend fun findHeld(server: PlexServer, titles: List<PlexItem>, maxAgeMs: Long = 0): Map<String, PlexItem>
    /** Whether [ratingKey]'s files are there, read from the disk, not from what the library last knew. Throws when the server cannot say. */
    suspend fun filmFiles(server: PlexServer, ratingKey: String): FilmFiles
    /** Has the server look at the folders of a film that was deleted: it may not have noticed. */
    suspend fun lookAgain(server: PlexServer, was: FilmFiles)
    suspend fun markWatched(server: PlexServer, ratingKey: String)
    suspend fun markUnwatched(server: PlexServer, ratingKey: String)
    /** False when [removeFromContinueWatching] could not take [item] out of the row (the menu then leaves the action out). */
    fun canRemoveFromContinueWatching(item: PlexItem): Boolean = true
    suspend fun removeFromContinueWatching(server: PlexServer, ratingKey: String)
    /**
     * Reports playback: [state] "playing", "paused" or "stopped" at [timeMs] of [durationMs]. [stream]: the direct stream
     * session on this server that is playing (null: direct play, or a stream from elsewhere), for a server whose reports say so.
     */
    suspend fun timeline(server: PlexServer, item: PlexItem, state: String, timeMs: Long, durationMs: Long, stream: String? = null)
    fun imageUrl(server: PlexServer, path: String?, width: Int, height: Int, png: Boolean = false): String?
    fun directPlayUrl(server: PlexServer, part: PlexPart): String
    /** A sidecar subtitle file's URL (streams with a key); null for a stream inside the file. */
    fun subtitleUrl(server: PlexServer, stream: PlexStream): String?
    /** Pre-generated scrub thumbnails, if the server has them for this part. */
    suspend fun scrubIndex(server: PlexServer, part: PlexPart): ScrubThumbs?
    /** Saves the chosen audio / subtitle stream on the server, where the server keeps such a choice. */
    suspend fun setStreams(server: PlexServer, partId: Long, audioStreamId: Long?, subtitleStreamId: Long?)

    /**
     * A direct stream session [session] of [item] from [atMs], converting audio stream [audioStreamId] (null: the server's
     * choice) and carrying the embedded subtitle stream [subtitleStreamId], if any. [hook] is the `debug.shelf.ds` test
     * hook (`k=v&k=v`). Only where [converts]; a network error throws.
     */
    suspend fun directStream(
        server: PlexServer, item: PlexItem, atMs: Long, session: String, audioStreamId: Long?, subtitleStreamId: Long?, hook: String,
    ): DirectStreamPlan = throw UnsupportedOperationException("no direct stream")

    /** Keeps conversion [session] alive while its player reads nothing (paused). */
    suspend fun pingDirectStream(server: PlexServer, session: String) {}

    /** Ends a conversion session the player has left (nothing to do where the server never converts for it). */
    suspend fun stopTranscode(server: PlexServer, session: String)
}

/** [path]'s image URL on [server], whichever kind it is. Shared with the screensaver, which has no client. */
fun serverImageUrl(server: PlexServer, path: String?, width: Int, height: Int, png: Boolean = false): String? =
    if (server.isJellyfin) jellyfinImageUrl(server, path, width, height, png) else plexImageUrl(server, path, width, height, png)

/**
 * [e] as a log line's reason (the screen says it in words: connectFailureText, loadFailureText, seerrFailure): the HTTP status, or the exception's kind (with a short network message).
 * Never a decoder's message: kotlinx-serialization quotes the JSON it read, which can be a sign-in answer with its token.
 */
fun safeError(e: Throwable): String = when (e) {
    is PlexHttpException -> "HTTP ${e.code}"
    is kotlinx.serialization.SerializationException, is IllegalArgumentException -> "unexpected answer"
    is java.io.IOException -> e.javaClass.simpleName + (e.message?.takeIf { m -> m.length <= 120 && '{' !in m && '"' !in m }?.let { m -> ": $m" } ?: "")
    else -> e.javaClass.simpleName
}
