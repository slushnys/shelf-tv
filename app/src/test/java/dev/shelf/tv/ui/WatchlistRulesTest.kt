package dev.shelf.tv.ui

import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.seerr.AutoRequest
import dev.shelf.tv.seerr.SeerrDownload
import dev.shelf.tv.seerr.SeerrMediaInfo
import dev.shelf.tv.seerr.SeerrQuality
import dev.shelf.tv.seerr.SeerrRequestInfo
import dev.shelf.tv.seerr.SeerrSeason
import dev.shelf.tv.seerr.SeerrSeasonStatus
import dev.shelf.tv.seerr.SeerrVideo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class WatchlistRulesTest {
    @Test fun whenThePageAsksForTheFreeSpace() {
        val at = 1_000_000L
        assertEquals("never read", listOf(0L), spaceAsks(at, null, null))
        assertEquals("just read", emptyList<Long>(), spaceAsks(at, at - 29_999, null))
        assertEquals("old", listOf(0L), spaceAsks(at, at - 30_000, null))
        assertEquals("a film was deleted just now", listOf(0L, 60_000L), spaceAsks(at, at - 40_000, at))
        assertEquals("read since, before the room was there", listOf(50_000L), spaceAsks(at, at - 5_000, at - 10_000))
        assertEquals("the page comes back when the minute is over", listOf(0L), spaceAsks(at, at - 10_000, at - 65_000))
        assertEquals("read after that minute", emptyList<Long>(), spaceAsks(at, at - 10_000, at - 71_000))
        assertEquals("a long time ago", listOf(0L), spaceAsks(at, at - 600_000, at - 900_000))
    }

    private fun item(key: String, title: String = key, type: String = "movie", year: Int? = null, guid: String? = null) =
        PlexItem(ratingKey = key, type = type, title = title, year = year, guid = guid)

    private fun keys(l: List<PlexItem>) = l.map { it.ratingKey }

    // ---------- changes on top of the list ----------

    @Test fun addedGoInFrontNewestFirstRemovedGo() {
        val read = listOf(item("a"), item("b"), item("c"))
        val intents = listOf(
            ListIntent(item("x"), on = true, seq = 1), ListIntent(item("b"), on = false, seq = 2),
            ListIntent(item("c"), on = true, seq = 3),
        )
        assertEquals(listOf("c", "x", "a"), keys(applyIntents(read, intents)))
        assertEquals(listOf("a", "b", "c"), keys(applyIntents(read, emptyList())))
    }

    @Test fun anIntentLastsUntilAReadAgreesOrCameLongEnoughAfterTheWrite() {
        val pending = ListIntent(item("x"), on = true, seq = 1)
        val landed = pending.copy(landedAt = 10_000)
        fun left(i: ListIntent, read: Set<String>, started: Long) = settleIntents(mapOf("x" to i), read, started).size
        assertEquals(1, left(pending, setOf("x"), 99_000)) // on its way: kept, whatever a read says
        assertEquals(0, left(landed, setOf("x"), 9_000)) // the read agrees
        assertEquals(1, left(landed, emptySet(), 9_000)) // an older read
        assertEquals(1, left(landed, emptySet(), 12_999))
        assertEquals(0, left(landed, emptySet(), 13_000)) // 3 s after: Plex is the truth
        assertEquals(0, left(landed.copy(on = false), emptySet(), 9_000))
    }

    // ---------- download ----------

    private fun state(
        held: Boolean? = false, detailed: Boolean = true, tmdb: Int? = 1, countdown: Int? = null, sending: Boolean = false,
        failed: String? = null, link: SeerrLink = SeerrLink.CONNECTED, media: MediaAnswer? = MediaAnswer(null), more: Boolean = false,
    ) = downloadState(held, detailed, tmdb, countdown, sending, failed, link, media, more)

    private fun media(status: Int, vararg requests: Int, downloads: List<SeerrDownload> = emptyList()) =
        MediaAnswer(SeerrMediaInfo(status = status, downloadStatus = downloads, requests = requests.map { SeerrRequestInfo(it) }))

    @Test fun aRequestNamesItsServerOnlyWhereSeerrHasNoDefault() {
        fun s(id: Int, default: Boolean = false, k4: Boolean = false) = dev.shelf.tv.seerr.SeerrService(id, is4k = k4, isDefault = default)
        assertEquals(RequestServer.Default, requestServer(listOf(s(0), s(1, default = true))))
        assertEquals(RequestServer.Default, requestServer(emptyList()))
        assertEquals("a 4K server takes no such request", RequestServer.Default, requestServer(listOf(s(3, default = true, k4 = true))))
        assertEquals(RequestServer.Only(0), requestServer(listOf(s(0), s(1, default = true, k4 = true))))
        assertEquals(RequestServer.Undecided, requestServer(listOf(s(0), s(1))))
        assertEquals(0, requestService(listOf(s(0), s(1, k4 = true)))?.id)
        assertEquals(1, requestService(listOf(s(0), s(1, default = true)))?.id)
        assertEquals(null, requestService(listOf(s(0), s(1))))
    }

    @Test fun everyCase() {
        assertEquals(DownloadState.InLibrary, state(held = true))
        assertEquals(DownloadState.Counting(3), state(countdown = 3))
        assertEquals(DownloadState.Sending, state(sending = true))
        assertEquals(DownloadState.Checking, state(held = null))
        assertEquals(DownloadState.Checking, state(media = null))
        assertEquals(DownloadState.Checking, state(tmdb = null, detailed = false))
        assertEquals(DownloadState.NotFindable, state(tmdb = null))
        assertEquals(DownloadState.NoSeerr, state(link = SeerrLink.NONE))
        assertEquals(DownloadState.CanAsk, state(link = SeerrLink.FOUND, media = null))
        assertEquals(DownloadState.CanAsk, state())
        assertEquals(DownloadState.Failed("no"), state(failed = "no"))
        assertEquals(DownloadState.WaitingForApproval, state(media = media(2, 1)))
        assertEquals(DownloadState.Requested, state(media = media(3, 2)))
        assertEquals(DownloadState.Downloading(75, 2), state(media = media(3, 2, downloads = listOf(SeerrDownload(100.0, 25.0, "00:01:05")))))
        assertEquals(DownloadState.Downloaded, state(media = media(5)))
        assertEquals(DownloadState.Downloaded, state(media = media(4)))
        assertEquals(DownloadState.CanAsk, state(media = media(4), more = true))
        assertEquals(DownloadState.Blocked, state(media = media(6)))
        assertEquals(DownloadState.CanAsk, state(media = media(7, 5)))
        assert(state(media = media(1, 3)) is DownloadState.Failed)
        assert(state(media = media(3, 4)) is DownloadState.Failed)
    }

    @Test fun theOrder() {
        // In the library wins over everything.
        assertEquals(DownloadState.InLibrary, state(held = true, countdown = 2, sending = true, failed = "x", link = SeerrLink.NONE))
        // A countdown or a request on its way wins over Seerr's last answer and an old failure.
        assertEquals(DownloadState.Counting(2), state(countdown = 2, failed = "x", media = media(5)))
        assertEquals(DownloadState.Sending, state(sending = true, media = media(3, 2)))
        // "Could not ask the library" is never "not in it": no offer, though what is on its way is still told.
        assertEquals(DownloadState.Checking, state(held = null, link = SeerrLink.FOUND, media = null))
        assertEquals(DownloadState.Checking, state(held = null, media = MediaAnswer(null)))
        assertEquals(DownloadState.Checking, state(held = null, failed = "x"))
        assertEquals(DownloadState.Requested, state(held = null, media = media(3, 2)))
        // An old failure gives way to what Seerr says is on its way.
        assertEquals(DownloadState.Requested, state(failed = "x", media = media(3, 2)))
        assertEquals(DownloadState.Downloaded, state(failed = "x", media = media(5)))
    }

    @Test fun aPartlyAvailableShowTellsAnOpenRequestBeforeOfferingMore() {
        assertEquals(DownloadState.Requested, state(media = media(4, 2), more = true))
        assertEquals(DownloadState.WaitingForApproval, state(media = media(4, 1), more = true))
        assertEquals(DownloadState.CanAsk, state(media = media(4, 5), more = true))
    }

    @Test fun labelsAndLines() {
        assertEquals("Play", downloadLabel(DownloadState.InLibrary, show = false))
        assertEquals("Open Show", downloadLabel(DownloadState.InLibrary, show = true))
        assertEquals("Downloading 42%", downloadLabel(DownloadState.Downloading(42, null), false))
        for (s in listOf(DownloadState.NoSeerr, DownloadState.NotFindable, DownloadState.Blocked)) assertNull(downloadLabel(s, false))
        fun line(
            s: DownloadState, link: SeerrLink = SeerrLink.CONNECTED, auto: String? = null, onList: Boolean = true,
            library: Boolean = false, details: Boolean = false,
        ) = statusLine(s, link, "192.168.1.50", SeerrQuality("HD-1080p", 253L shl 30), auto, onList, "Jellyfin", library, details)
        assertEquals("Quality: HD-1080p. The server's drive it goes to has 253 GB free.", line(DownloadState.CanAsk))
        assertEquals(
            "Downloads go through Seerr at 192.168.1.50. The first one signs in there with your Plex account.",
            line(DownloadState.CanAsk, SeerrLink.FOUND),
        )
        assertEquals("auto", line(DownloadState.CanAsk, auto = "auto", onList = false))
        assertEquals("Quality: HD-1080p. The server's drive it goes to has 253 GB free.", line(DownloadState.CanAsk, auto = "auto", onList = true))
        assertEquals("", line(DownloadState.Checking))
        assertEquals("Jellyfin did not answer. Shelf tries again.", line(DownloadState.Checking, library = true, details = true))
        assertEquals("plex.tv did not answer. Shelf tries again.", line(DownloadState.Checking, details = true))
        assertEquals("Downloading starts in 4 seconds.", line(DownloadState.Counting(4)))
        assertEquals("Downloading starts in 1 second.", line(DownloadState.Counting(1)))
        assertEquals("12 min left", line(DownloadState.Downloading(10, 12)))
        assertEquals("Downloaded. Jellyfin has not added it yet.", line(DownloadState.Downloaded))
    }

    @Test fun autoRequestIsSaidAsItIs() {
        assertEquals("Seerr downloads everything on the Watchlist by itself. Change that in Settings.", autoRequestLine(AutoRequest(true, true)))
        assertEquals("Seerr downloads every movie on the Watchlist by itself. Change that in Settings.", autoRequestLine(AutoRequest(true, false)))
        assertEquals("Seerr downloads every show on the Watchlist by itself. Change that in Settings.", autoRequestLine(AutoRequest(false, true)))
    }

    @Test fun freeSpaceInWords() {
        assertEquals("0 GB", freeSpace(500L shl 20))
        assertEquals("999 GB", freeSpace(999L shl 30))
        assertEquals("1.0 TB", freeSpace(1000L shl 30))
        assertEquals("3.4 TB", freeSpace((3.4 * (1L shl 40)).toLong()))
    }

    @Test fun progressAndTimeLeft() {
        assertEquals(754L, timeLeftSeconds("00:12:34"))
        assertEquals(93_784L, timeLeftSeconds("1.02:03:04"))
        assertEquals(5L, timeLeftSeconds("00:00:05.1234567"))
        assertNull(timeLeftSeconds("soon"))
        assertNull(timeLeftSeconds(null))
        // Two episodes: their sizes together, the longer wait.
        assertEquals(
            DownloadState.Downloading(50, 13),
            downloadProgress(listOf(SeerrDownload(100.0, 0.0, "00:00:00"), SeerrDownload(100.0, 100.0, "00:12:34"))),
        )
        assertEquals(DownloadState.Downloading(0, null), downloadProgress(listOf(SeerrDownload())))
    }

    @Test fun marks() {
        val movie = item("1")
        assertEquals("Ready", tileBadge(movie, DownloadState.InLibrary))
        assertNull(tileBadge(movie.copy(viewOffset = 5), DownloadState.InLibrary))
        assertNull(tileBadge(movie.copy(viewCount = 1), DownloadState.InLibrary))
        assertNull(tileBadge(item("2", type = "show"), DownloadState.InLibrary))
        assertEquals("In 4 s", tileBadge(null, DownloadState.Counting(4)))
        assertEquals("42%", tileBadge(null, DownloadState.Downloading(42, 1)))
        assertEquals("Requested", tileBadge(null, DownloadState.WaitingForApproval))
        assertNull(tileBadge(null, DownloadState.CanAsk))
    }

    // ---------- seasons ----------

    private val three = listOf(SeerrSeason(0, 3), SeerrSeason(1, 10), SeerrSeason(2, 8), SeerrSeason(3, 6))

    @Test fun seasons() {
        assertEquals(
            listOf("Season 1" to listOf(1), "Season 3 (latest)" to listOf(3), "All 3 Seasons" to listOf(1, 2, 3)),
            seasonChoices(three, null).map { it.label to it.seasons },
        )
        // One there, one asked for: one left, no question.
        val info = SeerrMediaInfo(seasons = listOf(SeerrSeasonStatus(1, 5)), requests = listOf(SeerrRequestInfo(2, listOf(SeerrSeasonStatus(3)))))
        assertEquals(listOf(SeasonChoice("Season 2", listOf(2))), seasonChoices(three, info))
        assertEquals(
            listOf("Season 2", "Season 3 (latest)", "All 2 Remaining Seasons"),
            seasonChoices(three, SeerrMediaInfo(seasons = listOf(SeerrSeasonStatus(1, 5)))).map { it.label },
        )
        // A declined request leaves its season open; specials never count; an announced empty season is not offered.
        val declined = SeerrMediaInfo(requests = listOf(SeerrRequestInfo(3, listOf(SeerrSeasonStatus(1)))))
        assertEquals(listOf(1, 2), openSeasons(listOf(SeerrSeason(0, 1), SeerrSeason(1, 2), SeerrSeason(2, 2), SeerrSeason(3, 0)), declined))
        assertEquals(emptyList<SeasonChoice>(), seasonChoices(listOf(SeerrSeason(1, 2)), SeerrMediaInfo(seasons = listOf(SeerrSeasonStatus(1, 3)))))
    }

    // ---------- the rest ----------

    @Test fun releaseDate() {
        val today = LocalDate.of(2026, 12, 24)
        assertEquals("Out 8 January 2027", releaseLine("2027-01-08", today))
        assertNull(releaseLine("2026-12-24", today))
        assertNull(releaseLine("2024-09-12", today))
        assertNull(releaseLine(null, today))
        assertNull(releaseLine("soon", today))
    }

    @Test fun onlyAYoutubeTrailerIsOpened() {
        val videos = listOf(
            SeerrVideo("YouTube", "Teaser", "https://www.youtube.com/watch?v=aaaaaaaaaa1"),
            SeerrVideo("YouTube", "Trailer", "https://evil.example/watch?v=aaaaaaaaaa2"),
            SeerrVideo("Vimeo", "Trailer", "https://www.youtube.com/watch?v=aaaaaaaaaa3"),
            SeerrVideo("YouTube", "Trailer", "https://www.youtube.com/watch?v=4"),
            SeerrVideo("YouTube", "Trailer", "https://www.youtube.com/watch?v=aaaaaaaaaa5"),
            SeerrVideo("YouTube", "Trailer", "https://www.youtube.com/watch?v=aaaaaaaaaa6"),
        )
        assertEquals("aaaaaaaaaa5", youtubeTrailerOf(videos))
        assertNull(youtubeTrailerOf(videos.take(4)))
    }

    @Test fun aTitleAlwaysOffersATrailer() {
        val id = "aaaaaaaaaa3"
        assertEquals(TrailerWay("Trailer", TrailerFrom.Plex), trailerWay("http://plex/trailer.mp4", id, "Tampopo", 1985))
        assertEquals("not looked up yet", TrailerWay("Trailer", TrailerFrom.Plex), trailerWay(null, null, "Tampopo", 1985))
        assertEquals(TrailerWay("Trailer", TrailerFrom.Youtube(id)), trailerWay("", id, "Tampopo", 1985))
        assertEquals("Seerr not heard yet", TrailerWay("Trailer", TrailerFrom.Unheard), trailerWay("", null, "Tampopo", 1985))
        assertEquals(
            TrailerWay("Find Trailer on YouTube", TrailerFrom.Search("https://www.youtube.com/results?search_query=Am%C3%A9lie+%26+co+2001+trailer")),
            trailerWay("", "", "Amélie & co", 2001),
        )
        assertEquals(TrailerFrom.Search("https://www.youtube.com/results?search_query=Drive+trailer"), trailerWay("", "", "Drive", null).from)
    }

    @Test fun searchCountsWhatTheLibraryHasUnderAnotherSpelling() {
        val own = item("100", "Heat", year = 1995)
        val online = listOf(item("pd:1", "Heat", year = 1995), item("pd:2", "La Haine", year = 1995))
        // The library's own search found nothing for "1995"; asked about the online titles it knows Heat.
        val (library, beyond) = splitResults(emptyList(), online, mapOf("pd:1" to own))
        assertEquals(listOf("100"), library.map { it.ratingKey })
        assertEquals(listOf("pd:2"), beyond.map { it.ratingKey })
        // Found by both: once.
        assertEquals(listOf("100"), splitResults(listOf(own), online, mapOf("pd:1" to own)).first.map { it.ratingKey })
    }

    @Test fun searchLeavesOutWhatTheLibraryHas() {
        val library = listOf(
            item("1", "Amélie", year = 2001),
            item("2", "Dune", year = 2021, guid = "plex://movie/x"),
            item("3", "Fargo", type = "show", year = 2014),
        )
        val online = listOf(
            item("pd:a", "Amelie", year = 2002),
            item("pd:x", "Dune Part One", year = 1984, guid = "plex://movie/x"),
            item("pd:b", "Dune", year = 1984),
            item("pd:c", "Fargo", year = 2014), // the film, not the show
            item("pd:d", "Amelie"), // no year: not certainly the same
        )
        assertEquals(listOf("pd:b", "pd:c", "pd:d"), keys(catalogNotInLibrary(library, online)))
    }

    @Test fun seerrsFailureIsSaidInWordsNotInCodes() {
        fun said(code: Int, words: String? = null, signingIn: Boolean = false) = seerrFailure("nas", dev.shelf.tv.seerr.SeerrException(code, words), signingIn)
        assertEquals("Seerr at nas refused the request. Look in Seerr, or try again later.", said(404))
        assertEquals("Seerr at nas has a problem. Try again later.", said(502))
        assertEquals("Seerr at nas: Movie quota exceeded.", said(403, "Movie quota exceeded."))
        assertEquals("Seerr at nas does not let this Plex account sign in.", said(403, "Access denied.", signingIn = true))
        assertEquals("Seerr at nas does not allow signing in with Plex.", said(500, "Plex login is disabled", signingIn = true))
        for (raw in listOf(
            "Request failed with status code 502", "connect ECONNREFUSED 10.0.0.2:7878", "TypeError: x is undefined",
            "HTTP 500", "Unable to read http://radarr:7878/api", "{\"a\":1}", "", "  ",
        )) assertEquals(raw, "Seerr at nas has a problem. Try again later.", said(500, raw))
        assertEquals("Seerr at nas did not answer. Check that it is on.", seerrFailure("nas", java.net.ConnectException("refused")))
        assertEquals("Seerr at nas sent an answer Shelf cannot read.", seerrFailure("nas", IllegalArgumentException("{token}")))
        assertEquals("No seasons available to request", seerrWords("No seasons available to request"))
        assertEquals("You have asked for 100 films", seerrWords("You have asked for 100 films"))
    }
}
