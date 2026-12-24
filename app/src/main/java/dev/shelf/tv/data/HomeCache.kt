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

    /** Raised by [clear]: a save started before it (the Home of a sign-in that is gone) writes nothing. */
    @Volatile var epoch = 0
        private set

    fun exists(): Boolean = file.exists()

    /** When what the file holds was last read from the server (see [save] and [stillTrue]); null without a file. */
    fun savedAt(): Long? = file.lastModified().takeIf { it > 0 }

    /** Reads and decodes the file: call off the main thread. */
    fun load(): HomeSnapshot? = runCatching {
        if (file.exists()) json.decodeFromString(HomeSnapshot.serializer(), file.readText()) else null
    }.onFailure { Log.w("Shelf", "cache read: ${it.javaClass.simpleName}") }.getOrNull()

    @Synchronized
    fun save(s: HomeSnapshot, of: Int) {
        if (of != epoch) return
        runCatching {
            val tmp = File(file.parentFile, "$name.tmp")
            tmp.writeText(json.encodeToString(HomeSnapshot.serializer(), s))
            tmp.renameTo(file)
        }.onFailure { Log.w("Shelf", "cache write: ${it.javaClass.simpleName}") }
    }

    /** The server has just given the same Home as the file's: only its time moves, nothing is rewritten. */
    @Synchronized
    fun stillTrue(of: Int) { if (of == epoch && file.exists()) file.setLastModified(System.currentTimeMillis()) }

    @Synchronized
    fun clear() { epoch++; file.delete() }

    companion object {
        /** The active server's snapshot (the screensaver's art). */
        fun read(context: Context): HomeSnapshot? = HomeCache(context, Prefs(context).activeBackend).load()
    }
}
