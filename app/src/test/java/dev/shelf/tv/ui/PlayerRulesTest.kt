package dev.shelf.tv.ui

import androidx.compose.ui.input.key.Key
import androidx.media3.common.PlaybackException
import dev.shelf.tv.plex.PlexHttpException
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexMarker
import java.io.IOException
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerRulesTest {
    private val min = 60_000L

    // ---------- seeks ----------

    /** Where Media3 lands a seek to [target] in a file with keyframes at [first] (before it) and [second] (after it), all in ms. */
    private fun SeekMode.lands(target: Long, first: Long, second: Long): Long =
        params.resolveSeekPositionUs(target * 1000, first * 1000, second * 1000) / 1000

    @Test fun aSkipNeverLandsWhereItsPillShows() {
        val intro = PlexMarker("intro", 30_000, 90_000)
        assertTrue(showsSkipIntro(30_000, intro, skipped = false))
        assertFalse(showsSkipIntro(29_999, intro, skipped = false))
        // Any keyframe spacing up to 20 s, the intro's end anywhere between two of them.
        for (gap in 500L..20_000L step 500L) for (into in 0L until gap step 250L) {
            val at = SeekMode.SKIP.lands(90_000, 90_000 - into, 90_000 - into + gap)
            assertFalse("gap=$gap into=$into at=$at", showsSkipIntro(at, intro, skipped = false))
            assertTrue("gap=$gap into=$into at=$at", at in 89_000L..94_000L)
        }
        assertFalse(showsSkipIntro(40_000, intro, skipped = true)) // rewound into it later: not offered again
        assertFalse(showsSkipIntro(40_000, null, skipped = false))
    }

    @Test fun aSkipToTheEndOfCreditsNeverMeetsItsPillEither() {
        val markers = listOf(PlexMarker("credits", 80 * min, 85 * min))
        for (gap in 500L..20_000L step 500L) for (into in 0L until gap step 250L) {
            val end = 85 * min
            val at = SeekMode.SKIP.lands(end, end - into, end - into + gap)
            assertEquals(EndOffer.None, endOffer(at, 90 * min, markers, isEpisode = false, hasNext = false))
        }
    }

    @Test fun theStepBackNeverLandsAhead() {
        for (gap in 500L..30_000L step 500L) for (into in 0L until gap step 250L) {
            val at = SeekMode.BACK.lands(60_000, 60_000 - into, 60_000 - into + gap)
            assertTrue("gap=$gap into=$into at=$at", at in 55_000L..60_000L)
        }
    }

    @Test fun ordinarySeeksTakeTheNearestKeyframe() {
        assertEquals(58_000L, SeekMode.NEAREST.lands(60_000, 58_000, 68_000))
        assertEquals(61_000L, SeekMode.NEAREST.lands(60_000, 51_000, 61_000))
    }

    // ---------- credits ----------

    private val length = 100 * min
    private fun credits(from: Long, to: Long, final: Boolean = false) = PlexMarker("credits", from, to, final)
    private fun movie(at: Long, vararg m: PlexMarker) = endOffer(at, length, m.toList(), isEpisode = false, hasNext = false)
    private fun episode(at: Long, vararg m: PlexMarker) = endOffer(at, length, m.toList(), isEpisode = true, hasNext = true)
    private fun lastEpisode(at: Long, vararg m: PlexMarker) = endOffer(at, length, m.toList(), isEpisode = true, hasNext = false)

    @Test fun withoutCreditsOnlyAnEpisodeOffersTheNextOneAndNeverCounts() {
        for (at in listOf(0L, length / 2, length - 30_000)) assertEquals(EndOffer.None, episode(at))
        assertEquals(EndOffer.NextEpisode(counts = false), episode(length - 29_999))
        assertEquals(EndOffer.NextEpisode(counts = false), episode(length))
        assertEquals(EndOffer.None, movie(length - 1_000))
        assertEquals(EndOffer.None, lastEpisode(length - 1_000))
        assertEquals(EndOffer.None, endOffer(0, 0, emptyList(), isEpisode = true, hasNext = true)) // length not known yet
    }

    @Test fun finalCreditsToTheEnd() {
        val end = credits(95 * min, length - 10_000, final = true) // the marker stops a little short of the file
        assertEquals(EndOffer.None, episode(95 * min - 1, end))
        assertEquals(EndOffer.NextEpisode(counts = true), episode(95 * min, end))
        assertEquals(EndOffer.NextEpisode(counts = true), episode(length - 1, end)) // lasts to the end of the file
        assertEquals(EndOffer.SkipCredits(length), movie(96 * min, end))
        assertEquals(EndOffer.SkipCredits(length), lastEpisode(96 * min, end))
        assertEquals(EndOffer.None, movie(length - 500, end)) // where the skip lands
    }

    @Test fun aServerThatFlagsNothingStillHasFinalCreditsWhenTheyLastToTheEnd() {
        assertEquals(EndOffer.NextEpisode(counts = true), episode(96 * min, credits(95 * min, length)))
        assertNull(finalCredits(listOf(credits(80 * min, 85 * min)), length))
    }

    @Test fun creditsInTheMiddleAreSkippedToTheirEndAndTheFinalOnesGoOn() {
        val middle = credits(80 * min, 85 * min)
        val end = credits(95 * min, length, final = true)
        for (offer in listOf(::movie, ::episode, ::lastEpisode)) {
            assertEquals(EndOffer.SkipCredits(85 * min), offer(81 * min, arrayOf(middle, end)))
            assertEquals(EndOffer.None, offer(90 * min, arrayOf(middle, end))) // the scene between them
        }
        assertEquals(EndOffer.NextEpisode(counts = true), episode(96 * min, middle, end))
        assertEquals(EndOffer.SkipCredits(length), movie(96 * min, middle, end))
    }

    @Test fun aSceneAfterTheCreditsIsNeverCut() {
        for (final in listOf(false, true)) {
            val early = credits(94 * min, length - 2 * min, final) // two minutes of film follow
            assertEquals(EndOffer.SkipCredits(length - 2 * min), movie(95 * min, early))
            assertEquals(EndOffer.SkipCredits(length - 2 * min), lastEpisode(95 * min, early))
            assertEquals(EndOffer.None, movie(length - min, early))
            assertEquals(EndOffer.None, episode(length - min, early))
            assertEquals(EndOffer.NextEpisode(counts = false), episode(length - 20_000, early))
        }
        // Flagged final: the next episode is offered, but it never starts by itself while film is left.
        assertEquals(EndOffer.NextEpisode(counts = false), episode(95 * min, credits(94 * min, length - 2 * min, final = true)))
        assertEquals(EndOffer.SkipCredits(length - 2 * min), episode(95 * min, credits(94 * min, length - 2 * min)))
    }

    @Test fun anEmptyMarkerIsNone() {
        assertEquals(EndOffer.None, movie(95 * min, credits(95 * min, 95 * min, final = true)))
    }

    @Test fun plexsFinalFlagIsReadHoweverItIsWritten() {
        val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false }
        fun flag(text: String) = json.decodeFromString(PlexItem.serializer(), """{"Marker":[{"id":5,"type":"credits","startTimeOffset":1,"endTimeOffset":2$text}]}""").markers.single().isFinal
        for (yes in listOf("true", "1", "\"1\"", "\"true\"")) assertTrue(yes, flag(""","final":$yes"""))
        for (no in listOf("false", "0", "\"0\"", "null", "{}", "\"\"")) assertFalse(no, flag(""","final":$no"""))
        assertFalse(flag(""))
        // Written to the Home snapshot and read back.
        val item = PlexItem(ratingKey = "1", markers = listOf(credits(1, 2, final = true)))
        assertEquals(item, json.decodeFromString(PlexItem.serializer(), json.encodeToString(PlexItem.serializer(), item)))
    }

    @Test fun finishedIsInsideTheFinalCreditsOrNinetyPercent() {
        val end = credits(80 * min, length, final = true)
        assertTrue(finished(81 * min, length, listOf(end))) // 81 percent, but the credits run
        assertFalse(finished(79 * min, length, listOf(end)))
        assertFalse(finished(81 * min, length, listOf(credits(80 * min, 85 * min)))) // credits in the middle
        assertTrue(finished(90 * min, length, emptyList()))
        assertFalse(finished(90 * min - 1, length, emptyList()))
        assertTrue(finished(length, length, emptyList()))
        assertFalse(finished(5 * min, 0, emptyList())) // length unknown
        assertFalse(finished(0, 0, emptyList()))
    }

    // ---------- the next episode by itself ----------

    @Test fun theCountdownHoldsItsNumberWhileNothingPlays() {
        var left = COUNTDOWN_MS
        assertEquals(10, countdownNumber(left))
        repeat(12) { left = countdownLeft(left, COUNTDOWN_TICK_MS, runs = true) } // 3 s
        assertEquals(7, countdownNumber(left))
        repeat(1000) { left = countdownLeft(left, COUNTDOWN_TICK_MS, runs = false) } // paused, or standby
        assertEquals(7, countdownNumber(left))
        repeat(27) { left = countdownLeft(left, COUNTDOWN_TICK_MS, runs = true) }
        assertEquals(1, countdownNumber(left))
        // One tick from the end, and paused: it never gets there.
        assertEquals(COUNTDOWN_TICK_MS, countdownLeft(left, COUNTDOWN_TICK_MS, runs = false))
        assertEquals(0L, countdownLeft(left, COUNTDOWN_TICK_MS, runs = true))
    }

    @Test fun theEndOfTheFileGoesOnOnlyForSomebodyWatching() {
        val there = Found.Known("E2")
        val none = Found.Known(null)
        assertEquals(EndStep.NEXT, endStep(wantsPlay = true, there, autoSwitches = 0))
        assertEquals(EndStep.NEXT, endStep(wantsPlay = true, there, autoSwitches = 2))
        assertEquals(EndStep.ASK, endStep(wantsPlay = true, there, autoSwitches = 3))
        assertEquals(EndStep.LEAVE, endStep(wantsPlay = true, none, autoSwitches = 0))
        assertEquals(EndStep.LEAVE, endStep(wantsPlay = true, none, autoSwitches = 3)) // nothing to ask about
        for (next in listOf(there, none, Found.Failed, Found.Asking)) assertEquals(EndStep.STAY, endStep(wantsPlay = false, next, autoSwitches = 0))
    }

    @Test fun anEpisodeThatCouldNotBeLookedUpIsNotTheLastOne() {
        for (n in listOf(0, 3)) for (next in listOf(Found.Failed, Found.Asking)) assertEquals(EndStep.LOOK_UP, endStep(wantsPlay = true, next, n))
    }

    // ---------- what a failed request means ----------

    @Test fun onlyAnAnswerIsARefusal() {
        for (e in listOf(PlexHttpException(400, "x"), PlexHttpException(401, "x"), PlexHttpException(404, "x"), kotlinx.serialization.SerializationException("x"), IllegalArgumentException())) {
            assertEquals("$e", RequestFailure.REFUSED, requestFailure(e))
        }
        for (e in listOf(PlexHttpException(500, "x"), PlexHttpException(503, "x"), PlexHttpException(429, "x"), PlexHttpException(408, "x"),
            IOException("down"), java.net.SocketTimeoutException(), java.net.UnknownHostException("h"), java.net.ConnectException())) {
            assertEquals("$e", RequestFailure.NO_ANSWER, requestFailure(e))
        }
        assertEquals(RequestFailure.CANCELLED, requestFailure(kotlinx.coroutines.CancellationException()))
    }

    @Test fun aLookupKeepsFailedApartFromNone() = kotlinx.coroutines.runBlocking {
        assertEquals(Found.Known("E2"), found { "E2" })
        assertEquals(Found.Known(null), found<String> { null })
        assertEquals(Found.Failed, found<String> { throw PlexHttpException(503, "x") })
        assertEquals(Found.Failed, found<String> { throw IOException() })
        assertEquals(Found.Known(null), found<String> { throw PlexHttpException(404, "x") })
        val gone = try { found<String> { throw kotlinx.coroutines.CancellationException("left") }; false } catch (_: kotlinx.coroutines.CancellationException) { true }
        assertTrue(gone)
    }

    @Test fun theServersReturnTriesOnceForAFilmMeantToPlay() {
        assertTrue(triesByItself(offline = true, wantsPlay = true, onScreen = true, tried = false))
        assertFalse(triesByItself(offline = false, wantsPlay = true, onScreen = true, tried = false)) // refused, or the TV can't play it
        assertFalse(triesByItself(offline = true, wantsPlay = false, onScreen = true, tried = false)) // paused
        assertFalse(triesByItself(offline = true, wantsPlay = true, onScreen = false, tried = false)) // standby
        assertFalse(triesByItself(offline = true, wantsPlay = true, onScreen = true, tried = true))
    }

    // ---------- the start ----------

    @Test fun fromTheBeginningIsUsedUpByTheFirstStart() {
        assertEquals(0L, startPosition(fromStart = true, first = true, savedMs = 54_000))
        assertEquals(54_000L, startPosition(fromStart = true, first = false, savedMs = 54_000)) // Next, then Previous
        assertEquals(54_000L, startPosition(fromStart = false, first = true, savedMs = 54_000))
        assertEquals(0L, startPosition(fromStart = false, first = true, savedMs = null))
    }

    @Test fun mediaKeysDecideWhetherALoadingTitleWaitsPaused() {
        assertTrue(startPausedAfter(Key.MediaPause, was = false) && startPausedAfter(Key.MediaPause, was = true))
        assertFalse(startPausedAfter(Key.MediaPlay, was = true))
        assertTrue(startPausedAfter(Key.MediaPlayPause, was = false))
        assertFalse(startPausedAfter(Key.MediaPlayPause, was = true))
        assertTrue(startPausedAfter(Key.DirectionCenter, was = true))
        assertFalse(startPausedAfter(Key.DirectionLeft, was = false))
    }

    // ---------- keys ----------

    @Test fun theFilmIsMeantToPlayAlsoWhileItLoads() {
        assertTrue(wantsPlay(playWhenReady = true, resumeAfterLoad = false)) // playing or buffering
        assertTrue(wantsPlay(playWhenReady = false, resumeAfterLoad = true)) // held for a new session
        assertFalse(wantsPlay(playWhenReady = false, resumeAfterLoad = false))
    }

    @Test fun aQuickSecondOkCountsForNothing() {
        for (ms in listOf(0L, 100L, 300L, 450L, 699L)) assertTrue(quickSecondOk(10_000 + ms, 10_000))
        assertFalse(quickSecondOk(10_700, 10_000))
        assertFalse(quickSecondOk(50_000, 0))
    }

    // ---------- hold to seek ----------

    /** A key held for [seconds] with a repeat every [everyMs], after its press; the first repeat comes after 400 ms. */
    private fun hold(from: Long, dir: Int, seconds: Double, durationMs: Long, everyMs: Long = 50): Long {
        var at = scrubTo(from, dir, 0, 0, 0, durationMs)
        var held = 400L
        var gap = 400L
        while (held <= seconds * 1000) {
            at = scrubTo(at, dir, 1, held, gap, durationMs)
            gap = everyMs; held += everyMs
        }
        return at
    }

    @Test fun aTapIsTenSeconds() {
        assertEquals(70_000L, scrubTo(60_000, 1, 0, 0, 5_000, 120 * min))
        assertEquals(50_000L, scrubTo(60_000, -1, 0, 0, 5_000, 120 * min))
        assertEquals(0L, scrubTo(4_000, -1, 0, 0, 0, 120 * min))
        assertEquals(120 * min, scrubTo(120 * min - 5_000, 1, 0, 0, 0, 120 * min)) // a tap reaches the end
    }

    @Test fun aHeldKeySpeedsUpWithTime() {
        assertEquals(60.0, scrubSpeed(0, 120 * min), 0.01)
        assertEquals(210.0, scrubSpeed(1_500, 120 * min), 0.01)
        assertEquals(360.0, scrubSpeed(3_000, 120 * min), 0.01) // a 2 h film in 20 s
        assertEquals(360.0, scrubSpeed(60_000, 120 * min), 0.01)
        assertEquals(120.0, scrubSpeed(3_000, 20 * min), 0.01) // an episode: 2 min per second at most
    }

    @Test fun holdingCoversTheSameWhateverTheRepeatRate() {
        val slow = hold(0, 1, 5.0, 120 * min, everyMs = 100)
        val fast = hold(0, 1, 5.0, 120 * min, everyMs = 25)
        assertTrue("$slow $fast", kotlin.math.abs(slow - fast) < 30_000)
        assertTrue(hold(0, 1, 1.0, 120 * min) in 40_000L..120_000L) // a second of holding stays near
        assertTrue(hold(0, 1, 4.0, 120 * min) < 25 * min) // it was the whole film
    }

    @Test fun aStalledRepeatDoesNotJump() {
        assertEquals(scrubTo(0, 1, 5, 3_000, 100, 120 * min), scrubTo(0, 1, 5, 3_000, 4_000, 120 * min))
    }

    @Test fun aHeldKeyStopsBeforeTheEnd() {
        assertEquals(120 * min - 30_000, hold(100 * min, 1, 60.0, 120 * min))
        // Tapped nearer than that already: holding on neither goes back nor further.
        assertEquals(120 * min - 12_000, scrubTo(120 * min - 12_000, 1, 3, 1_000, 50, 120 * min))
        assertEquals(0L, hold(20 * min, -1, 60.0, 120 * min))
        assertEquals(10_000L, scrubTo(10_000, 1, 3, 1_000, 50, 20_000)) // shorter than the gap
        assertEquals(0L, scrubTo(0, 1, 3, 1_000, 50, 0)) // length unknown
    }

    // ---------- "Ends at" ----------

    @Test fun theEndTimeMovesOnlyWhenItReallyMoved() {
        assertEquals(1_000_000L, steadyEnd(1_000_000, 1_000_700)) // a position tick
        assertEquals(1_060_000L, steadyEnd(1_000_000, 1_060_000)) // a minute of pause
        assertEquals(910_000L, steadyEnd(1_000_000, 910_000)) // a skip
    }

    // ---------- failures ----------

    @Test fun aFailureSaysWhatIsTrueAndNamesNoCode() {
        val http = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
        assertEquals("The server refused to play this. Press OK to try again.", playbackFailureText(http, 403))
        assertEquals("The server can't find this title. Press OK to try again.", playbackFailureText(http, 404))
        assertEquals("The server has a problem. Press OK to try again.", playbackFailureText(http, 503))
        assertEquals("Can't reach the server. Press OK to try again.", playbackFailureText(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, null))
        assertEquals("The TV can't play this file. Press OK to try again.", playbackFailureText(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, null))
        assertEquals("The server refused to play this. Press OK to try again.", loadFailureText(PlexHttpException(401, "x")))
        assertEquals("Can't reach the server. Press OK to try again.", loadFailureText(IOException("timeout")))
        assertEquals("The server doesn't have this title. Press OK to try again.", loadFailureText(null))
        assertEquals("Couldn't load this title. Press OK to try again.", loadFailureText(IllegalStateException()))
        for (code in 1000..7001) assertFalse(playbackFailureText(code, null).contains("ERROR_"))
        for (status in 400..599) assertFalse(playbackFailureText(http, status).contains(Regex("HTTP|\\d")))
    }

    @Test fun aServerThatCouldNotBeAskedIsSaidWithoutACode() {
        assertEquals("Can't reach Plex. Check the network.", connectFailureText("Plex", java.net.SocketTimeoutException("failed to connect to /10.0.0.2")))
        assertEquals("Can't reach Jellyfin. Check that it is on.", connectFailureText("Jellyfin", IOException("timeout"), "Check that it is on."))
        assertEquals("Plex has a problem. Try again in a moment.", connectFailureText("Plex", PlexHttpException(502, "x")))
        assertEquals("Plex refused the request. Try again later.", connectFailureText("Plex", PlexHttpException(403, "x")))
        assertEquals("plex.tv sent an answer Shelf cannot read. Try again later.", connectFailureText("plex.tv", IllegalStateException("token=x")))
    }
}
