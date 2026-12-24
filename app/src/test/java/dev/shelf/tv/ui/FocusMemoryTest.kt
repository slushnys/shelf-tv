package dev.shelf.tv.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** [FocusMemory.place]: the tile the user is on, also while focus is on its way back to it. */
class FocusMemoryTest {
    private fun onTile(key: String) = FocusMemory().apply { focused(key); consumed() }

    @Test fun `the last focused tile is the place`() {
        assertEquals("wl:a", onTile("wl:a").place())
    }

    @Test fun `a menu that closes lends focus to the tab bar, the place stays`() {
        val m = onTile("wl:a")
        m.focused("tab0") // the card is gone: the framework's own pick
        m.pending = "wl:a" // the card hands focus back
        assertEquals("tab0", m.lastKey())
        assertEquals("wl:a", m.place())
        m.focused("wl:a"); m.consumed()
        assertEquals("wl:a", m.place())
    }

    @Test fun `a key pressed meanwhile is the user's own move`() {
        val m = onTile("wl:a")
        m.focused("tab0"); m.pending = "wl:a"
        m.pressed(); m.focused("tab1")
        assertEquals("tab1", m.place())
    }

    @Test fun `on the way to the default tile there is no place yet`() {
        val m = onTile("wl:a")
        m.pending = FocusMemory.DEFAULT // HOME
        assertNull(m.place())
        m.focused("cw1"); m.consumed()
        assertEquals("cw1", m.place())
    }

    @Test fun `another screen's place is the tile it was left on`() {
        val m = onTile("wl:a")
        m.enter(Screen.Detail("1"))
        m.pending = "download"
        assertEquals("wl:a", m.place(Screen.Home.toString()))
        assertEquals("download", m.place())
    }
}
