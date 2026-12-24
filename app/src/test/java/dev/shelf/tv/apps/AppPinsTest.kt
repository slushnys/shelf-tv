package dev.shelf.tv.apps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppPinsTest {
    private val saved = listOf("plex", "updating", "netflix", "input:hdmi1", "youtube")
    private val shown = setOf("plex", "netflix", "youtube") // one app is being updated, the HDMI input is not listed now

    @Test fun aMoveKeepsWhatIsNotThereNow() {
        assertEquals(listOf("netflix", "updating", "plex", "input:hdmi1", "youtube"), movedPin(saved, shown, "plex", 1))
        assertEquals(listOf("plex", "updating", "youtube", "input:hdmi1", "netflix"), movedPin(saved, shown, "youtube", -1))
    }

    @Test fun aMovePastTheEndIsNone() {
        assertNull(movedPin(saved, shown, "plex", -1))
        assertNull(movedPin(saved, shown, "youtube", 1))
        assertNull(movedPin(saved, shown, "updating", 1))
    }

    @Test fun aToggleKeepsTheRest() {
        assertEquals(listOf("plex", "updating", "input:hdmi1", "youtube"), toggledPin(saved, "netflix"))
        assertEquals(saved + "disney", toggledPin(saved, "disney"))
        assertEquals(listOf("a"), toggledPin(emptyList(), "a"))
    }

    @Test fun onlyAnUninstallDropsAPin() {
        assertEquals(saved, keptPins(saved, emptySet()))
        assertEquals(saved - "netflix", keptPins(saved, setOf("netflix", "other")))
    }
}
