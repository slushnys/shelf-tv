@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.shelf.tv.data

import androidx.media3.common.util.Util
import dev.shelf.tv.plex.PlexStream

/**
 * The audio track the user last picked for a show or movie: enough to find it again. The stream id is exact within a file;
 * a show's episodes have streams of their own, so the kind of track (language, codec, channels, title) matches there. On
 * Jellyfin an id is only the stream's place in its file, the same number in every episode: it never counts without the kind.
 * Stored per title owner next to the language choice (Prefs.trackChoice), which stays what Media3 prefers.
 */
data class AudioPick(
    val streamId: Long,
    val language: String?,
    val codec: String?,
    val channels: Int?,
    val title: String?,
) {
    /** "id\tlanguage\tcodec\tchannels\ttitle", an empty field for null. */
    fun encode(): String = listOf(streamId.toString(), language, codec, channels?.toString(), title).joinToString("\t") { f -> f?.replace('\t', ' ') ?: "" }

    /** The stream of [streams] (an item's part) this pick stands for, or null: the exact stream, else the same kind of track. */
    fun resolve(streams: List<PlexStream>): PlexStream? {
        val audio = streams.filter { s -> s.streamType == 2 }
        fun same(a: String?, b: String?) = a.equals(b, ignoreCase = true)
        audio.firstOrNull { s -> s.id == streamId && same(s.languageCode, language) && same(s.codec, codec) && s.channels == channels }?.let { return it }
        if (language == null || codec == null || channels == null) return null
        val kind = audio.filter { s ->
            same(s.languageCode, language) && same(s.codec, codec) && s.channels == channels
        }
        return kind.firstOrNull { s -> s.title == title } ?: kind.firstOrNull()
    }

    companion object {
        fun of(s: PlexStream) = AudioPick(s.id, s.languageCode, s.codec, s.channels, s.title)

        /** The pick [encode] wrote; null for nothing stored or a value that is not one. */
        fun parse(stored: String?): AudioPick? {
            val f = stored?.split('\t') ?: return null
            val id = f.getOrNull(0)?.toLongOrNull() ?: return null
            fun text(i: Int) = f.getOrNull(i)?.ifEmpty { null }
            return AudioPick(id, text(1), text(2), text(3)?.toIntOrNull(), text(4))
        }
    }
}

/**
 * The subtitle track the user last picked for a show or movie, as [AudioPick] is for audio: the language alone brought back
 * whichever track of it Media3 ranks first ("English (Full)" came back as the forced or the SDH one). [forced] and [sdh] are
 * the kind of track; title, codec and at last the stream id tell several of one kind apart.
 */
data class SubtitlePick(
    val streamId: Long,
    val language: String?,
    val title: String?,
    val forced: Boolean,
    val sdh: Boolean,
    val codec: String?,
) {
    /** "id\tlanguage\ttitle\tforced\tsdh\tcodec", an empty field for null, 1 for true. */
    fun encode(): String = listOf(streamId.toString(), language, title, if (forced) "1" else "", if (sdh) "1" else "", codec)
        .joinToString("\t") { f -> f?.replace('\t', ' ') ?: "" }

    /** The stream of [streams] (an item's part) this pick stands for, or null: the language decides then, as without a pick. */
    fun resolve(streams: List<PlexStream>): PlexStream? =
        streams.filter { s -> s.streamType == 3 && norm(s.languageCode) == norm(language) && isForced(s) == forced && isSdh(s) == sdh }
            .maxWithOrNull(compareBy({ s -> same(s.title, title) }, { s -> same(s.codec, codec) }, { s -> s.id == streamId }))

    companion object {
        private fun norm(l: String?): String? = l?.let { c -> Util.normalizeLanguageCode(c) }
        private fun same(a: String?, b: String?) = a?.trim().orEmpty().equals(b?.trim().orEmpty(), ignoreCase = true)
        private val SDH = Regex("\\b(SDH|CC|hearing impaired)\\b", RegexOption.IGNORE_CASE)
        private val FORCED = Regex("\\bforced\\b", RegexOption.IGNORE_CASE)
        private fun says(s: PlexStream, what: Regex) = listOfNotNull(s.title, s.displayTitle).any { t -> what.containsMatchIn(t) }

        /** Flagged so, or only named so: many files say it in the track's title alone. */
        private fun isForced(s: PlexStream) = s.forced || says(s, FORCED)
        private fun isSdh(s: PlexStream) = s.hearingImpaired || says(s, SDH)

        fun of(s: PlexStream) = SubtitlePick(s.id, s.languageCode, s.title, isForced(s), isSdh(s), s.codec)

        /** The pick [encode] wrote; null for nothing stored or a value that is not one. */
        fun parse(stored: String?): SubtitlePick? {
            val f = stored?.split('\t') ?: return null
            val id = f.getOrNull(0)?.toLongOrNull() ?: return null
            fun text(i: Int) = f.getOrNull(i)?.ifEmpty { null }
            return SubtitlePick(id, text(1), text(2), text(3) == "1", text(4) == "1", text(5))
        }
    }
}
