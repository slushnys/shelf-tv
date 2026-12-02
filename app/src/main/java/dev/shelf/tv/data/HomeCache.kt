package dev.shelf.tv.data

import android.content.Context
import android.util.Log
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexSection
import dev.shelf.tv.plex.PlexServer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class CachedShelf(val section: PlexSection, val items: List<PlexItem>)

/** Last known home screen, so the launcher paints instantly at power-on. */
@Serializable
data class HomeSnapshot(
    val server: PlexServer? = null,
    val continueWatching: List<PlexItem> = emptyList(),
    val recent: List<CachedShelf> = emptyList(),
    val sections: List<PlexSection> = emptyList(),
)

class HomeCache(context: Context) {
    private val file = File(context.filesDir, "home.json")
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    fun exists(): Boolean = file.exists()

    /** Reads and decodes the file: call off the main thread. */
    fun load(): HomeSnapshot? = runCatching {
        if (file.exists()) json.decodeFromString(HomeSnapshot.serializer(), file.readText()) else null
    }.onFailure { Log.w("Shelf", "cache read", it) }.getOrNull()

    @Synchronized
    fun save(s: HomeSnapshot) {
        runCatching {
            val tmp = File(file.parentFile, "home.json.tmp")
            tmp.writeText(json.encodeToString(HomeSnapshot.serializer(), s))
            tmp.renameTo(file)
        }.onFailure { Log.w("Shelf", "cache write", it) }
    }

    @Synchronized
    fun clear() { file.delete() }

    companion object {
        fun read(context: Context): HomeSnapshot? = HomeCache(context).load()
    }
}
