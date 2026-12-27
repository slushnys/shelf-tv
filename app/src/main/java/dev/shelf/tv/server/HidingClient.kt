package dev.shelf.tv.server

import dev.shelf.tv.plex.LibraryPage
import dev.shelf.tv.plex.PlexItem
import dev.shelf.tv.plex.PlexSection
import dev.shelf.tv.plex.PlexServer

/**
 * [real] without the titles that [hides] says are not there: a server goes on listing a deleted film until it has noticed, or
 * until its trash is emptied. Every answer that lists titles goes through here, so none of them can bring one back.
 */
class HidingClient(private val real: MediaClient, private val hides: (PlexServer, PlexItem) -> Boolean) : MediaClient by real {
    private fun List<PlexItem>.on(s: PlexServer) = filterNot { hides(s, it) }

    override suspend fun continueWatching(server: PlexServer) = real.continueWatching(server).let { UpNext(it.items.on(server), it.complete) }
    override suspend fun recentlyAdded(server: PlexServer, section: PlexSection, count: Int) = real.recentlyAdded(server, section, count).on(server)
    override suspend fun allPage(server: PlexServer, section: PlexSection, sort: String, start: Int, size: Int): LibraryPage =
        real.allPage(server, section, sort, start, size).let { LibraryPage(it.items.on(server), it.total, it.rows) }
    override suspend fun metadata(server: PlexServer, ratingKey: String) = real.metadata(server, ratingKey)?.takeIf { !hides(server, it) }
    override suspend fun metadataBatch(server: PlexServer, ratingKeys: List<String>) = real.metadataBatch(server, ratingKeys).on(server)
    override suspend fun search(server: PlexServer, query: String) = real.search(server, query).on(server)
    override suspend fun findHeld(server: PlexServer, titles: List<PlexItem>, maxAgeMs: Long) =
        real.findHeld(server, titles, maxAgeMs).filterValues { !hides(server, it) }
}
