package dev.shelf.tv.ui

import dev.shelf.tv.plex.PlexItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What Search says over its results: every mix of the library's answer and Plex's online one. */
class SearchLinesTest {
    private fun lines(
        library: Int?, online: Int?, libraryFailed: Boolean = false, onlineFailed: Boolean = false,
        signedIn: Boolean = true, server: String? = "Plex", query: String = "dune",
    ): Pair<String, String?> = searchLines(query, signedIn, server, library, libraryFailed, online, onlineFailed).let { it.first to it.online }

    @Test fun beforeTyping() {
        assertEquals("Search your Jellyfin library, and every movie and show Plex knows.", lines(null, null, query = " ", server = "Jellyfin").first)
        assertEquals("Search every movie and show Plex knows.", lines(null, null, query = "", server = null).first)
        assertEquals("Search everything on your Jellyfin server.", lines(null, null, query = "", server = "Jellyfin", signedIn = false).first)
        assertEquals("Connect a media server to search your library.", lines(null, null, query = "", server = null, signedIn = false).first)
    }

    @Test fun bothAnswered() {
        assertEquals("In Your Library" to "Not in Your Library", lines(2, 3))
        assertEquals("In Your Library" to null, lines(2, 0))
        // One group needs one line.
        assertEquals("Not in Your Library" to null, lines(0, 3))
        assertEquals("No results for \"dune\"." to null, lines(0, 0))
    }

    @Test fun oneStillAsked() {
        assertEquals("Searching…" to null, lines(null, null))
        assertEquals("In Your Library" to null, lines(2, null))
        // Nothing in the library so far is not "no results".
        assertEquals("Searching…" to null, lines(0, null))
    }

    @Test fun oneFailed() {
        assertEquals("In Your Library" to "Plex's online search did not answer.", lines(2, 0, onlineFailed = true))
        assertEquals("Nothing in your library." to "Plex's online search did not answer.", lines(0, 0, onlineFailed = true))
        // A library that did not answer: nothing is said to be missing from it.
        assertEquals("Your library could not be searched." to "On Plex", lines(0, 3, libraryFailed = true))
        assertEquals("Your library could not be searched. Plex has nothing for \"dune\"." to null, lines(0, 0, libraryFailed = true))
        val failed = "Search failed. Check the connection, then press Search on the keyboard to try again."
        assertEquals(failed to null, lines(0, 0, libraryFailed = true, onlineFailed = true))
        assertEquals(failed to null, lines(0, 0, libraryFailed = true, signedIn = false))
        assertEquals(failed to null, lines(0, 0, onlineFailed = true, server = null))
    }

    @Test fun withoutALibraryOrAPlexSignIn() {
        assertEquals("On Plex" to null, lines(0, 3, server = null))
        assertEquals("Results" to null, lines(2, 0, signedIn = false))
        assertEquals("No results for \"dune\"." to null, lines(0, 0, signedIn = false))
        assertNull(lines(0, 0, signedIn = false, server = null).second)
    }

    @Test fun sameNamesAreToldApart() {
        fun item(type: String) = PlexItem(ratingKey = "1", type = type, title = "Parasite", year = 2019)
        assertEquals("2019", resultDetail(item("movie")))
        assertEquals("Show · 2019", resultDetail(item("show")))
        assertEquals("Show", resultDetail(item("show").copy(year = null)))
        assertEquals("", resultDetail(item("movie").copy(year = null)))
    }

    private fun title(key: String, name: String) = dev.shelf.tv.plex.PlexItem(ratingKey = key, type = "movie", title = name, year = 2000)
    private val found = listOf(title("1", "Movie 01"), title("2", "Movie 02"))
    private val beyond = listOf(title("pd:1", "Movie Wish"))
    private val first = searchAnswer(null, "movie", found, beyond, emptyMap())

    @org.junit.Test fun `the same words keep what they gave when something does not answer`() {
        org.junit.Assert.assertTrue(first.whole)
        org.junit.Assert.assertSame(first, searchAnswer(first, "movie", null, beyond, null))
        org.junit.Assert.assertSame(first, searchAnswer(first, "movie", found, null, emptyMap()))
        org.junit.Assert.assertSame(first, searchAnswer(first, "movie", found, beyond, null))
        // A whole answer always replaces it.
        assertEquals(found.take(1), searchAnswer(first, "movie", found.take(1), beyond, emptyMap()).library)
    }

    @org.junit.Test fun `other words and a first search that fails keep nothing`() {
        val other = searchAnswer(first, "heat", null, null, null)
        assertEquals(0, other.library.size + other.online.size)
        org.junit.Assert.assertFalse(other.whole)
        org.junit.Assert.assertFalse(searchAnswer(null, "movie", null, null, null).whole)
    }

    @org.junit.Test fun `the library that answers at last joins what the online search gave`() {
        val half = searchAnswer(null, "movie", null, beyond, null)
        assertEquals(beyond, half.online)
        val more = searchAnswer(half, "movie", found, null, emptyMap())
        assertEquals(found, more.library)
        assertEquals(beyond, more.online)
        org.junit.Assert.assertSame(half, searchAnswer(half, "movie", null, null, null))
    }
}
