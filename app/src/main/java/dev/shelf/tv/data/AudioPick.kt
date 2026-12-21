package dev.shelf.tv.data

import dev.shelf.tv.plex.PlexStream

/**
 * The audio track the user last picked for a show or movie: enough to find it again. The stream id is exact for a movie;
 * a show's episodes have streams of their own, so the kind of track (language, codec, channels, title) matches there.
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
        audio.firstOrNull { s -> s.id == streamId }?.let { return it }
        if (language == null || codec == null || channels == null) return null
        val kind = audio.filter { s ->
            s.languageCode.equals(language, ignoreCase = true) && s.codec.equals(codec, ignoreCase = true) && s.channels == channels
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
