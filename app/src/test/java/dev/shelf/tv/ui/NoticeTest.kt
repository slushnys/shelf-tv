package dev.shelf.tv.ui

import dev.shelf.tv.plex.PlexItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NoticeTest {
    @Test fun aLongNoticeStaysLongEnoughToBeRead() {
        assertEquals(4_000L, noticeMs(""))
        assertEquals(4_000L, noticeMs("Heat was added to your watchlist"))
        val long = "Seerr at nas had trouble with Radarr. " + openLine(PlexItem(ratingKey = "7", title = "Heat", year = 1995))
        assertTrue("$long: ${noticeMs(long)}", noticeMs(long) in 8_000..9_500)
        assertEquals(10_000L, noticeMs("x".repeat(500)))
        assertTrue((0..500).zipWithNext().all { (a, b) -> noticeMs("x".repeat(a)) <= noticeMs("x".repeat(b)) })
    }

    @Test fun oneIsNotMany() {
        assertEquals(listOf("0 apps", "1 app", "2 apps"), (0..2).map { counted(it, "app") })
    }
}
