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

/** Parameters that name a stream choice: everything but where it starts and which session it is (a seek does not change the decision). */
private val SESSION_PARAMS = setOf("offset", "session", "X-Plex-Session-Identifier")

/** Two direct stream requests with the same key get the same decision from the server (see PlayerScreen.startDirectStream). */
internal fun decisionKey(params: List<Pair<String, String>>): String =
    params.filter { (k, _) -> k !in SESSION_PARAMS }.joinToString("&") { (k, v) -> "$k=$v" }

/** Audio the decoder turns into multichannel PCM, which this TV's audio output refuses: it never passes through as it is. */
private val PCM_DECODED_AUDIO = setOf(
    MimeTypes.AUDIO_AAC, "audio/mp4a-latm", MimeTypes.AUDIO_OPUS, MimeTypes.AUDIO_FLAC, MimeTypes.AUDIO_VORBIS, MimeTypes.AUDIO_RAW,
)

/** True if playing [f] (an audio track of the file) hands the audio sink more than two channels of PCM. */
internal fun decodesToMultichannelPcm(f: Format): Boolean =
    f.sampleMimeType in PCM_DECODED_AUDIO && f.channelCount > 2
