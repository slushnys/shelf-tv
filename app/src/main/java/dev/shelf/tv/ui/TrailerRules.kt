package dev.shelf.tv.ui

// A YouTube trailer's decisions, kept pure so they are unit tested; YoutubeTrailer holds the player.

/** The addresses a YouTube video is known by, whole: nothing before, and only a query, a fragment or a path after the id. */
private val YOUTUBE_VIDEO = Regex(
    "https://(?:(?:www\\.|m\\.)?youtube\\.com/(?:watch\\?(?:[^#\\s]*&)?v=|embed/|shorts/)|(?:www\\.)?youtube-nocookie\\.com/embed/|youtu\\.be/)" +
        "([A-Za-z0-9_-]{11})(?:[?&#/]\\S*)?",
)

/** The id of the video at [url]; null for anything else. It comes from another server, and goes into the player's page. */
fun youtubeId(url: String?): String? = url?.let { YOUTUBE_VIDEO.matchEntire(it) }?.groupValues?.get(1)

/** The video in the YouTube app. */
fun youtubeWatchUrl(id: String): String = "https://www.youtube.com/watch?v=$id"

/** What the player's page tells. */
sealed interface YoutubeEvent {
    /** The player is there and was told to play. */
    data object Ready : YoutubeEvent
    data object Playing : YoutubeEvent
    data object Paused : YoutubeEvent
    data object Ended : YoutubeEvent
    /** The picture moved on. */
    data object Moved : YoutubeEvent
    data class Failed(val code: Int) : YoutubeEvent
}

/** A message of the page ("ready", "state:1", "time:12.3", "error:150"); null for what changes nothing. */
fun youtubeEvent(message: String?): YoutubeEvent? = when (message?.substringBefore(':')) {
    "ready" -> YoutubeEvent.Ready
    "time" -> YoutubeEvent.Moved
    "error" -> YoutubeEvent.Failed(message.substringAfter(':').toIntOrNull() ?: 0)
    "state" -> when (message.substringAfter(':')) {
        "0" -> YoutubeEvent.Ended
        "1" -> YoutubeEvent.Playing
        "2" -> YoutubeEvent.Paused
        else -> null
    }
    else -> null
}

/** The owner lets the video play on YouTube only (101, and 150, which is the same): the YouTube app has it. Any other error is one there too. */
fun youtubeAppHasIt(code: Int): Boolean = code == 101 || code == 150

/** A trailer that does not move for this long, and was not paused, is given up: at its start, and in the middle of it. */
const val TRAILER_STUCK_MS = 12_000L

/** No advertisement before a trailer is longer; a sound that goes on past this is something else's. */
const val ADVERT_MAX_MS = 90_000L

/**
 * [stillMs]: since the picture last moved. [advert]: the video itself has not begun, but there is sound: YouTube may play an
 * advertisement first and tells nothing of it.
 */
fun trailerStuck(stillMs: Long, paused: Boolean, advert: Boolean): Boolean = stillMs >= TRAILER_STUCK_MS && !paused && !advert
