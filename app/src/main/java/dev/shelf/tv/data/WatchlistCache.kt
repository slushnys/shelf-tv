package dev.shelf.tv.data

import android.util.Log
import dev.shelf.tv.plex.PlexItem
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** One title's full details and when they were read. */
@Serializable
data class CachedDetail(val at: Long, val item: PlexItem)

/** Whether the account has watched an online title, and when it was asked. */
@Serializable
data class CachedSeen(val at: Long, val seen: Boolean)

/** The Watchlist as last seen: the rows in order, and the details and watched marks read for them. */
@Serializable
data class WatchlistSnapshot(
    val items: List<PlexItem> = emptyList(),
    val details: Map<String, CachedDetail> = emptyMap(),
    val seen: Map<String, CachedSeen> = emptyMap(),
)

/** watchlist.json in [dir], beside Home's snapshot, so the row is there on the first frame. */
class WatchlistCache(dir: File) {
    private val file = File(dir, "watchlist.json")
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    /** Raised by [clear]: a save started before it (another account's list) writes nothing. */
    @Volatile var epoch = 0
        private set

    fun exists(): Boolean = file.exists()

    /** Reads and decodes the file: call off the main thread. */
    fun load(): WatchlistSnapshot? = runCatching {
        if (file.exists()) json.decodeFromString(WatchlistSnapshot.serializer(), file.readText()) else null
    }.onFailure { Log.w("Shelf", "watchlist cache read: ${it.javaClass.simpleName}") }.getOrNull()

    @Synchronized
    fun save(s: WatchlistSnapshot, of: Int) {
        if (of != epoch) return
        runCatching {
            val tmp = File(file.parentFile, "watchlist.json.tmp")
            tmp.writeText(json.encodeToString(WatchlistSnapshot.serializer(), s))
            tmp.renameTo(file)
        }.onFailure { Log.w("Shelf", "watchlist cache write", it) }
    }

    @Synchronized
    fun clear() { epoch++; file.delete() }
}
