package dev.shelf.tv.data

import android.content.ContextWrapper
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HomeCacheTest {
    @get:Rule val folder = TemporaryFolder()
    private val cache by lazy { HomeCache(object : ContextWrapper(null) { override fun getFilesDir() = folder.root }) }
    private val home = HomeSnapshot(PlexServer("s", "S", "http://s", "t"), listOf(PlexItem(ratingKey = "1")))

    @Test fun aHomeSavedAfterASignOutIsNotWritten() {
        val before = cache.epoch
        cache.save(home, before)
        assertEquals(home, cache.load())
        cache.clear()
        cache.save(home, before)
        cache.stillTrue(before)
        assertNull(cache.load())
        assertNull(cache.savedAt())
    }

    @Test fun theSameHomeOnlyMovesItsTime() {
        cache.save(home, cache.epoch)
        java.io.File(folder.root, "home.json").setLastModified(1_000_000)
        assertEquals(1_000_000L, cache.savedAt())
        cache.stillTrue(cache.epoch)
        assertTrue(cache.savedAt()!! > 1_000_000)
        assertEquals(home, cache.load())
    }
}
