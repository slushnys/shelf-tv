@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.shelf.tv.ui

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Util
import dev.shelf.tv.data.SubtitlePick
import dev.shelf.tv.plex.PlexPart
import dev.shelf.tv.plex.PlexStream
import dev.shelf.tv.server.ServerKind
import dev.shelf.tv.server.sameCodecName

// Pure helpers of the player's direct stream (PlayerScreen): no player, no Android classes, so they can be unit tested.

/** Format id prefix of the sidecar subtitle configurations (PlayEngine.subtitleConfigs): what tells them from a track the stream carries. */
internal const val SIDECAR_ID_PREFIX = "shelf-sub:"

/**
 * The Plex stream id of a subtitle track that came from a sidecar file, null for one inside the stream. On the player the id
 * is "1:shelf-sub:14": Media3 puts each merged source's place in front (MergingMediaPeriod).
 */
internal fun sidecarStreamId(f: Format): Long? =
    f.id?.substringAfter(SIDECAR_ID_PREFIX, "")?.toLongOrNull()

internal fun isSidecarFormat(f: Format): Boolean = sidecarStreamId(f) != null

/** Subtitle codecs (as Plex names them) that Media3 renders from an MKV: text, PGS and DVB. VobSub has no renderer. */
private val RENDERABLE_SUBTITLE_CODECS = setOf("srt", "subrip", "ass", "ssa", "pgs", "hdmv_pgs_subtitle", "dvbsub", "dvb_subtitle")

internal fun isRenderableSubtitleCodec(codec: String?): Boolean = codec?.lowercase() in RENDERABLE_SUBTITLE_CODECS

/** The file's own subtitle streams (no sidecar file) that the direct stream can carry and the player can show, in the file's order. */
internal fun embeddedSubtitles(part: PlexPart?): List<PlexStream> =
    part?.streams.orEmpty().filter { s -> s.streamType == 3 && s.key == null && isRenderableSubtitleCodec(s.codec) }

private fun normLanguage(l: String?): String? = l?.let { c -> Util.normalizeLanguageCode(c) }

/** The MIME type Media3 gives a subtitle stream of the servers' [codec]; null when unknown. */
private fun subtitleMime(codec: String?): String? = when (sameCodecName(codec)) {
    "srt" -> MimeTypes.APPLICATION_SUBRIP
    "ass" -> MimeTypes.TEXT_SSA
    "pgs" -> MimeTypes.APPLICATION_PGS
    "dvbsub" -> MimeTypes.APPLICATION_DVBSUBS
    "vobsub", "dvd_subtitle", "dvdsub" -> MimeTypes.APPLICATION_VOBSUB
    "vtt", "webvtt" -> MimeTypes.TEXT_VTT
    "mov_text", "tx3g" -> MimeTypes.APPLICATION_TX3G
    else -> null
}

/**
 * Which of [part]'s subtitle streams each of the player's text tracks [formats] (all of them, in the player's order) is: a
 * sidecar file by its id; a track inside the file by language, then the file's own title, the forced flag and the codec, and
 * tracks alike in all of that by their order. Null for one the server does not list.
 */
internal fun subtitleStreamsFor(part: PlexPart, formats: List<Format>): List<PlexStream?> {
    val streams = part.streams.filter { s -> s.streamType == 3 }
    val inFile = streams.filterTo(ArrayList()) { s -> s.key == null }
    return formats.map { f ->
        val sidecar = sidecarStreamId(f)
        if (sidecar != null) return@map streams.firstOrNull { s -> s.id == sidecar }
        val lang = normLanguage(f.language)
        val forced = f.selectionFlags and C.SELECTION_FLAG_FORCED != 0
        // Media3 parses text subtitles as it reads the file: the track's own type is then in codecs.
        val mimes = listOf(f.codecs, f.sampleMimeType)
        inFile.filter { s -> lang == null || s.languageCode == null || normLanguage(s.languageCode) == lang }
            .maxWithOrNull(
                compareBy(
                    { s -> normLanguage(s.languageCode) == lang },
                    { s -> s.title?.trim().orEmpty() == f.label?.trim().orEmpty() },
                    { s -> s.forced == forced },
                    { s -> subtitleMime(s.codec)?.let { m -> m in mimes } == true },
                ),
            )?.also { s -> inFile.remove(s) }
    }
}

/**
 * The subtitle stream of [part] the user's last pick for the show or movie stands for: null without a pick, with subtitles
 * off, or when [part] has no such track (the language of [saved], the remembered "audioLang, subLang", decides then).
 */
internal fun savedSubtitle(part: PlexPart?, saved: Pair<String?, String?>?, pick: SubtitlePick?): PlexStream? =
    if (saved?.second == null || saved.second == "off") null else pick?.resolve(part?.streams.orEmpty())

/**
 * The embedded subtitle stream a title starts with when it goes to the direct stream and the player had no subtitle track
 * showing to read it from: the choice [trackParamsFor] makes ([saved] = the remembered "audioLang, subLang" of the show or
 * movie and [pick] its exact subtitle track, else Plex's own selected stream). Null when subtitles are off, when a sidecar
 * file (the one picked, or one of that language) plays by itself, or when the file has no embedded stream of it.
 */
internal fun startEmbeddedSubtitle(part: PlexPart?, saved: Pair<String?, String?>?, pick: SubtitlePick? = null): PlexStream? {
    val streams = part?.streams.orEmpty().filter { s -> s.streamType == 3 }
    val embedded = embeddedSubtitles(part)
    if (embedded.isEmpty()) return null
    val selected = streams.firstOrNull { s -> s.selected }
    val subsOn = if (saved != null) saved.second != null && saved.second != "off" else selected != null
    if (!subsOn) return null
    val picked = savedSubtitle(part, saved, pick)
    if (picked != null && picked.key != null) return null
    if (picked != null && picked in embedded) return picked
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

/** The direct stream's one request, which the server answers with an HTTP error when it refuses: Plex's start.mkv, Jellyfin's /Videos/<id>/stream.mkv. */
internal fun isDirectStreamPath(path: String?): Boolean =
    path != null && (path.endsWith("/start.mkv") || Regex("^/Videos/[^/]+/stream\\.mkv$").matches(path))

/** Audio codecs (sameCodecName's) this TV takes as they are at 7.1 too: such a track never needs a conversion. */
internal val TV_PASSTHROUGH = setOf("eac3", "ac3", "dts")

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
    /** The same again in a moment: a server in trouble (5xx, 429) has not refused the title. */
    RETRY,
    /** A new session with a fresh decision, once the failed one is stopped (a 4xx the first time). */
    FRESH_SESSION,
    /** Direct play again at the same position, with the best audio track the TV plays as it is (a 4xx twice). */
    DIRECT_PLAY,
    /** The step the title was already on: the stereo downmix or the HLS transcode (trouble that lasts through every try, or no track to fall back to). */
    SERVER_FALLBACK,
}

/**
 * The step after a start failure with [httpStatus]; [freshTried]: the fresh session was already tried; [canDirectPlay]: a
 * playable audio track exists; [triesLeft]: the network retries are not used up.
 */
internal fun startFailureStep(httpStatus: Int, freshTried: Boolean, canDirectPlay: Boolean, triesLeft: Boolean): StartFailureStep = when {
    isNoAnswerStatus(httpStatus) && triesLeft -> StartFailureStep.RETRY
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

/** The audio and subtitle stream ids to save on the server's part after a pick in the panel; null: nothing. */
internal data class StreamsToSave(val audio: Long?, val subtitle: Long?)

/**
 * What a pick of track type [picked] saves on the server: that type's stream alone. The other one is what the player happens
 * to play, never a choice; and while the server converts, the audio on the player ([audio]) is its own conversion, whose
 * format says nothing of which track of the file it came from. [subtitle]: 0 for subtitles off.
 */
internal fun streamsToSave(picked: Int, converting: Boolean, audio: Long?, subtitle: Long?): StreamsToSave? = when (picked) {
    C.TRACK_TYPE_AUDIO -> audio?.takeIf { !converting }?.let { a -> StreamsToSave(a, null) }
    C.TRACK_TYPE_TEXT -> subtitle?.let { x -> StreamsToSave(null, x) }
    else -> null
}

// ---------- what plays, and who sends it (the badges, the panel, the stats line) ----------

/** The name a server kind is shown with: "Plex", "Jellyfin". */
internal fun serverName(kind: String): String = if (kind == ServerKind.JELLYFIN) "Jellyfin" else "Plex"

/** A converted track's codec as the badges and the panel name it ("E-AC3", "AC3"), else the player's own name for it. */
internal fun convertedCodecName(mime: String?): String? = when (mime) {
    MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "E-AC3"
    MimeTypes.AUDIO_AC3 -> "AC3"
    null -> null
    else -> audioCodecName(mime)
}

/** Who converts a track and to what: "Plex, E-AC3 7.1"; the server alone when neither is known. */
internal fun conversionText(kind: String, codec: String?, channels: Int?): String {
    val what = listOfNotNull(codec, channels?.let(::channelsName)).joinToString(" ")
    return if (what.isEmpty()) serverName(kind) else "${serverName(kind)}, $what"
}

/** What a direct stream makes of a track of [channels]: E-AC3, up to 7.1 from Plex, 5.1 from Jellyfin (its encoder has no 7.1). */
internal fun expectedConversion(kind: String, channels: Int?): String =
    conversionText(kind, "E-AC3", channels?.let { c -> minOf(c, if (kind == ServerKind.JELLYFIN) 6 else 8) })

/**
 * The badge that says what plays ([mode]: PlayerScreen's playMode): "Direct play"; in the direct stream who converts the
 * audio and what arrives ("Audio converted by Plex, E-AC3 7.1": [audioMime] and [channels] once known); "Converted by Plex".
 */
internal fun playModeBadge(mode: String, kind: String, audioMime: String?, channels: Int?): String = when (mode) {
    "direct" -> "Direct play"
    "directstream" -> "Audio converted by " + conversionText(kind, convertedCodecName(audioMime), channels)
    else -> "Converted by ${serverName(kind)}"
}

/** The stats line's source: the server sending the stream and how ("Jellyfin direct play", "Plex direct stream"). */
internal fun playSourceText(kind: String, mode: String): String =
    serverName(kind) + " " + when (mode) { "direct" -> "direct play"; "directstream" -> "direct stream"; else -> "transcode" }

/**
 * True when the video a direct stream delivers ([mime], as the player reads it) is the file's own copied ([codec] as the
 * server names it, [dolbyVision]: the file has it): the same codec, Dolby Vision kept. Unknown codecs pass.
 */
internal fun copiedVideo(codec: String?, dolbyVision: Boolean, mime: String?): Boolean {
    if (dolbyVision) return mime == MimeTypes.VIDEO_DOLBY_VISION
    return when (codec?.lowercase()) {
        "hevc", "h265" -> mime == MimeTypes.VIDEO_H265
        "h264", "avc" -> mime == MimeTypes.VIDEO_H264
        else -> true
    }
}

/** A direct stream's tracks on the copy of a Jellyfin title on Plex (PlayerScreen.twinPick). */
internal class TwinPick(val twin: ShelfViewModel.PlexTwin, val audio: PlexStream, val subtitle: PlexStream?)

/** How long a direct stream's start waits for the lookup of the title's copy on Plex, before it takes Jellyfin's 5.1. */
internal const val TWIN_WAIT_MS = 3_000L
