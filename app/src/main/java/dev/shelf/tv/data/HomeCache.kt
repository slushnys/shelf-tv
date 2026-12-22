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

/** One file per media server kind ([backend]: dev.shelf.tv.server.ServerKind): Plex keeps its home.json, Jellyfin has its own. */
class HomeCache(context: Context, backend: String = dev.shelf.tv.server.ServerKind.PLEX) {
    private val name = if (backend == dev.shelf.tv.server.ServerKind.PLEX) "home.json" else "home-$backend.json"
    private val file = File(context.filesDir, name)
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    fun exists(): Boolean = file.exists()

    /** Reads and decodes the file: call off the main thread. */
    fun load(): HomeSnapshot? = runCatching {
        if (file.exists()) json.decodeFromString(HomeSnapshot.serializer(), file.readText()) else null
    }.onFailure { Log.w("Shelf", "cache read", it) }.getOrNull()

    @Synchronized
    fun save(s: HomeSnapshot) {
        runCatching {
            val tmp = File(file.parentFile, "$name.tmp")
            tmp.writeText(json.encodeToString(HomeSnapshot.serializer(), s))
            tmp.renameTo(file)
        }.onFailure { Log.w("Shelf", "cache write", it) }
    }

    @Synchronized
    fun clear() { file.delete() }

    companion object {
        /** The active server's snapshot (the screensaver's art). */
        fun read(context: Context): HomeSnapshot? = HomeCache(context, Prefs(context).activeBackend).load()
    }
}
