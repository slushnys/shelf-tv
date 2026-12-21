@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.shelf.tv.ui

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Util
import dev.shelf.tv.plex.PlexPart
import dev.shelf.tv.plex.PlexStream

// Pure helpers of the player's direct stream (PlayerScreen): no player, no Android classes, so they can be unit tested.

/** Format id prefix of the sidecar subtitle configurations (PlayEngine.subtitleConfigs): what tells them from a track the stream carries. */
internal const val SIDECAR_ID_PREFIX = "shelf-sub:"

/** True for a subtitle track that came from a sidecar file (its Plex stream id follows the prefix), false for one inside the stream. */
internal fun isSidecarFormat(f: Format): Boolean = f.id?.startsWith(SIDECAR_ID_PREFIX) == true

/** Subtitle codecs (as Plex names them) that Media3 renders from an MKV: text, PGS and DVB. VobSub has no renderer. */
private val RENDERABLE_SUBTITLE_CODECS = setOf("srt", "subrip", "ass", "ssa", "pgs", "hdmv_pgs_subtitle", "dvbsub", "dvb_subtitle")

internal fun isRenderableSubtitleCodec(codec: String?): Boolean = codec?.lowercase() in RENDERABLE_SUBTITLE_CODECS

/** The file's own subtitle streams (no sidecar file) that the direct stream can carry and the player can show, in the file's order. */
internal fun embeddedSubtitles(part: PlexPart?): List<PlexStream> =
    part?.streams.orEmpty().filter { s -> s.streamType == 3 && s.key == null && isRenderableSubtitleCodec(s.codec) }

private fun normLanguage(l: String?): String? = l?.let { c -> Util.normalizeLanguageCode(c) }

/**
 * The embedded subtitle stream a title starts with when it goes to the direct stream and the player had no subtitle track
 * showing to read it from: the choice [trackParamsFor] makes ([saved] = the remembered "audioLang, subLang" of the show or
 * movie, else Plex's own selected stream). Null when subtitles are off, when a sidecar file of that language plays by itself,
 * or when the file has no embedded stream of it.
 */
internal fun startEmbeddedSubtitle(part: PlexPart?, saved: Pair<String?, String?>?): PlexStream? {
    val streams = part?.streams.orEmpty().filter { s -> s.streamType == 3 }
    val embedded = embeddedSubtitles(part)
    if (embedded.isEmpty()) return null
    val selected = streams.firstOrNull { s -> s.selected }
    val subsOn = if (saved != null) saved.second != null && saved.second != "off" else selected != null
    if (!subsOn) return null
    val lang = normLanguage(if (saved != null) saved.second else selected?.languageCode)
        ?: return selected?.takeIf { s -> s in embedded }
    if (streams.any { s -> s.key != null && normLanguage(s.languageCode) == lang }) return null
    val same = embedded.filter { s -> normLanguage(s.languageCode) == lang }
    return same.firstOrNull { s -> s.selected } ?: same.firstOrNull { s -> !s.forced } ?: same.firstOrNull()
}

/** A subtitle stream's panel row, named as direct play names the same track (language, the file's own title in brackets). */
internal fun plexSubtitleLabel(s: PlexStream): String =
    trackLabel(trackName(normLanguage(s.languageCode), s.title) ?: "Subtitles", null, Format.NO_VALUE)

/**
 * Where a direct stream session started at [atMs] counts its time from: the transcoder starts on whole seconds, and (copyts=0)
 * its timestamps begin at 0 there. With copyts=1 (only through the test hook) they are the file's own: no offset.
 */
internal fun directStreamBaseOffsetMs(atMs: Long, keepsTimestamps: Boolean): Long = if (keepsTimestamps) 0L else atMs / 1000 * 1000

/** The title position of a direct stream, HLS transcode or direct play: a session still being started reads the target it is going to. */
internal fun titlePositionMs(streamTargetMs: Long?, baseOffsetMs: Long, playerPositionMs: Long): Long =
    streamTargetMs ?: (baseOffsetMs + playerPositionMs.coerceAtLeast(0))

/** Audio the decoder turns into multichannel PCM, which this TV's audio output refuses: it never passes through as it is. */
private val PCM_DECODED_AUDIO = setOf(
    MimeTypes.AUDIO_AAC, "audio/mp4a-latm", MimeTypes.AUDIO_OPUS, MimeTypes.AUDIO_FLAC, MimeTypes.AUDIO_VORBIS, MimeTypes.AUDIO_RAW,
)

/** True if playing [f] (an audio track of the file) hands the audio sink more than two channels of PCM. */
internal fun decodesToMultichannelPcm(f: Format): Boolean =
    f.sampleMimeType in PCM_DECODED_AUDIO && f.channelCount > 2

/**
 * True for an HTTP status in which the server answered and refused (4xx): asking again gets the same answer, so it is no
 * network blip. 408 and 429 ask for another try later and stay retryable.
 */
internal fun isRefusalStatus(status: Int?): Boolean = status != null && status in 400..499 && status != 408 && status != 429

/**
 * Whether a playback error is a network blip worth the same request again (Wi-Fi loss, a timeout, a 5xx): Media3's IO
 * error codes (2000..2999), unless [httpStatus] (of the response behind it, if any) is a refusal ([isRefusalStatus]).
 */
internal fun isRetryableNetworkError(errorCode: Int, httpStatus: Int?): Boolean = errorCode in 2000..2999 && !isRefusalStatus(httpStatus)

/** What follows a direct stream session whose start.mkv the server answered with an HTTP error. */
internal enum class StartFailureStep {
    /** A new session with a fresh decision, once the failed one is stopped (a 4xx the first time). */
    FRESH_SESSION,
    /** Direct play again at the same position, with the best audio track the TV plays as it is (a 4xx twice). */
    DIRECT_PLAY,
    /** The step the title was already on: the stereo downmix or the HLS transcode (not a 4xx, or no track to fall back to). */
    SERVER_FALLBACK,
}

/** The step after a start failure with [httpStatus]; [freshTried]: the fresh session was already tried; [canDirectPlay]: a playable audio track exists. */
internal fun startFailureStep(httpStatus: Int, freshTried: Boolean, canDirectPlay: Boolean): StartFailureStep = when {
    !isRefusalStatus(httpStatus) -> StartFailureStep.SERVER_FALLBACK
    !freshTried -> StartFailureStep.FRESH_SESSION
    canDirectPlay -> StartFailureStep.DIRECT_PLAY
    else -> StartFailureStep.SERVER_FALLBACK
}

/**
 * The audio stream of [part] to direct play when the server's stream failed: among the streams in [playable] (the ones the TV
 * plays as they are; null = not known yet, so none), the language of [like] (the stream that was being converted; no
 * language: any), the most channels first, then the file's selected one, then the file's order. Null when there is none.
 */
internal fun bestPlayableAudio(part: PlexPart?, playable: Set<Long>?, like: PlexStream?): PlexStream? {
    if (playable.isNullOrEmpty()) return null
    val lang = normLanguage(like?.languageCode)
    return part?.streams.orEmpty()
        .filter { s -> s.streamType == 2 && s.id in playable && (lang == null || normLanguage(s.languageCode) == lang) }
        .maxWithOrNull(compareBy<PlexStream>({ s -> s.channels ?: 0 }, { s -> s.selected }))
}
