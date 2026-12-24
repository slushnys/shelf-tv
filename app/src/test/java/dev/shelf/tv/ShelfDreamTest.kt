package dev.shelf.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShelfDreamTest {
    @Test fun theTextsStandElsewhereAfterEveryMove() {
        for (step in 0 until 500) assertNotEquals(dreamPlace(step), dreamPlace(step + 1))
        val places = (0 until 500).map(::dreamPlace)
        assertEquals(30, places.toSet().size) // 15 places in either corner order
        assertTrue(places.all { it.dx in 0..72 && it.dy in 0..56 })
    }

    @Test fun aServerThatIsAwayIsAskedLessAndLess() {
        assertEquals(listOf(14L, 28L, 56L, 112L, 224L, 300L, 300L), (0..6).map { dreamWait(it) / 1000 })
    }
}
