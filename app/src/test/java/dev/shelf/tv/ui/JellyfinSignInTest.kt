package dev.shelf.tv.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class JellyfinSignInTest {
    private val server = JellyfinSignIn.Server("http://jf.lan:8096", "Home", quickConnect = true, code = "123456")

    @Test fun stepsOfTheSignIn() {
        assertEquals(JellyfinStep.ADDRESS, jellyfinStep(JellyfinSignIn.Address("No Jellyfin server answered"), byPassword = false))
        assertEquals(JellyfinStep.CHECKING, jellyfinStep(JellyfinSignIn.Checking, byPassword = false))
        assertEquals(JellyfinStep.SIGNING_IN, jellyfinStep(JellyfinSignIn.SigningIn, byPassword = true))
    }

    @Test fun quickConnectShowsTheCodeAloneUntilAPasswordIsAskedFor() {
        // No text field beside the code: a focused field brings up the TV's keyboard over it.
        assertEquals(JellyfinStep.CODE, jellyfinStep(server, byPassword = false))
        assertEquals(JellyfinStep.CODE, jellyfinStep(server.copy(code = null), byPassword = false))
        assertEquals(JellyfinStep.PASSWORD, jellyfinStep(server, byPassword = true))
    }

    @Test fun withoutQuickConnectOnlyThePassword() {
        // Quick Connect off on the server, or failed (the view model turns it off with an error to show).
        val off = server.copy(quickConnect = false, code = null, error = "Quick Connect failed: sign in with your user name and password")
        assertEquals(JellyfinStep.PASSWORD, jellyfinStep(off, byPassword = false))
        assertEquals(JellyfinStep.PASSWORD, jellyfinStep(off, byPassword = true))
    }
}
