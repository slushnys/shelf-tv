package dev.shelf.tv.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryTest {
    private val jf = FoundServer(ServerKind.JELLYFIN, "c503", "HomeServer", "http://192.168.1.50:8096")
    private val plexProbe = FoundServer(ServerKind.PLEX, "70ca", "Plex on 192.168.1.50", "http://192.168.1.50:32400")
    private val plexGdm = FoundServer(ServerKind.PLEX, "70ca", "HomeServer", "http://192.168.1.50:32400")

    @Test fun jellyfinPublicInfo() {
        val body = """{"LocalAddress":"http://192.168.1.50:8096","ServerName":"HomeServer","Version":"12.4.0","ProductName":"Jellyfin Server","OperatingSystem":"","Id":"c503","StartupWizardCompleted":true}"""
        assertEquals(jf, parseJellyfinPublicInfo(body, "http://192.168.1.50:8096"))
        assertNull(parseJellyfinPublicInfo("""{"ProductName":"Emby Server","Id":"x"}""", "http://a:8096"))
        assertNull(parseJellyfinPublicInfo("<html>", "http://a:8096"))
        assertNull(parseJellyfinPublicInfo("""{"ServerName":"x"}""", "http://a:8096"))
    }

    @Test fun jellyfinUdpReply() {
        assertEquals(jf, parseJellyfinDiscoveryReply("""{"Address":"http://192.168.1.50:8096","Id":"c503","Name":"HomeServer","EndpointAddress":null}"""))
        assertNull(parseJellyfinDiscoveryReply("""{"Name":"x"}"""))
    }

    @Test fun plexIdentity() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
<MediaContainer size="0" apiVersion="1.2.5" claimed="1" machineIdentifier="70ca" version="1.43.6.11212-fa660d0cd">
</MediaContainer>"""
        assertEquals(plexProbe, parsePlexIdentity(xml, "http://192.168.1.50:32400"))
        assertEquals(plexProbe, parsePlexIdentity("""{"MediaContainer":{"size":0,"claimed":true,"machineIdentifier":"70ca","version":"1.43"}}""", "http://192.168.1.50:32400"))
        assertNull(parsePlexIdentity("""{"MediaContainer":{}}""", "http://a:32400"))
    }

    @Test fun gdmReply() {
        val text = "HTTP/1.0 200 OK\r\nContent-Type: plex/media-server\r\nResource-Identifier: 70ca\r\nName: HomeServer\r\nPort: 32400\r\nVersion: 1.43\r\n\r\n"
        assertEquals(plexGdm, parseGdmReply(text, "192.168.1.50"))
        assertNull(parseGdmReply("HTTP/1.0 200 OK\r\nContent-Type: plex/media-player\r\nResource-Identifier: p1\r\n", "192.168.1.9"))
        assertNull(parseGdmReply("garbage", "192.168.1.9"))
    }

    @Test fun dedupeKeepsNamesAndPutsJellyfinFirst() {
        val out = dedupeServers(listOf(plexProbe, jf, plexGdm, jf.copy(address = "http://other:8096")))
        assertEquals(listOf(jf, plexGdm), out)
        assertEquals(listOf(plexProbe), dedupeServers(listOf(plexProbe, plexProbe)))
        // Same id, different kind: two servers.
        assertEquals(2, dedupeServers(listOf(jf, jf.copy(kind = ServerKind.PLEX))).size)
    }

    @Test fun reachedAddressWinsOverTheUdpReply() {
        val udp = FoundServer(ServerKind.JELLYFIN, "id1", "Home", "http://172.17.0.2:8096")
        val tcp = FoundServer(ServerKind.JELLYFIN, "id1", "Home", "http://192.168.1.50:8096", reached = true)
        assertEquals(listOf(tcp), dedupeServers(listOf(udp, tcp)))
        // Plex: the probe's address, GDM's name.
        val gdm = FoundServer(ServerKind.PLEX, "p1", "Media", "http://10.0.0.9:32400")
        val probe = FoundServer(ServerKind.PLEX, "p1", "Plex on 192.168.1.50", "http://192.168.1.50:32400", reached = true)
        assertEquals(listOf(probe.copy(name = "Media")), dedupeServers(listOf(gdm, probe)))
    }

    @Test fun choiceRule() {
        assertEquals(DiscoveryChoice.None, discoveryChoice(emptyList()))
        assertEquals(DiscoveryChoice.Only(jf), discoveryChoice(listOf(jf)))
        val pick = discoveryChoice(listOf(jf, plexGdm))
        assertTrue(pick is DiscoveryChoice.Pick)
        assertEquals(listOf(jf, plexGdm), (pick as DiscoveryChoice.Pick).servers)
    }

    @Test fun targets() {
        val t = scanTargets("192.168.1.179")
        assertEquals(253, t.size)
        assertEquals("192.168.1.1", t.first())
        assertEquals("192.168.1.254", t.last())
        assertTrue("192.168.1.179" !in t)
        assertTrue(scanTargets("fe80::1").isEmpty())
        assertTrue(scanTargets("300.1.1.1").isEmpty())
    }

    @Test fun theOtherPortIsProbedAgainWhereOneServerWasFound() {
        // Jellyfin answered on .50, Plex did not: Plex's port there once more; nothing else.
        assertEquals(listOf("192.168.1.50" to 32400), reprobeTargets(listOf(jf)))
        // Plex by its GDM answer on .60 only: Jellyfin's port there.
        assertEquals(listOf("192.168.1.60" to 8096), reprobeTargets(listOf(plexGdm.copy(address = "http://192.168.1.60:32400"))))
        // Both on the same host: nothing to probe again.
        assertEquals(emptyList<Pair<String, Int>>(), reprobeTargets(listOf(jf, plexProbe, plexGdm)))
        assertEquals(emptyList<Pair<String, Int>>(), reprobeTargets(emptyList()))
        // Two hosts, one server each: the other port on each.
        assertEquals(
            setOf("192.168.1.50" to 32400, "192.168.1.61" to 8096),
            reprobeTargets(listOf(jf, plexProbe.copy(address = "http://192.168.1.61:32400"))).toSet(),
        )
    }

    @Test fun sameAddressWhateverCaseOrSlash() {
        assertTrue(sameAddress("http://192.168.1.50:8096", "http://192.168.1.50:8096/"))
        assertTrue(sameAddress("http://HomeServer.lan:8096", " http://homeserver.lan:8096 "))
        // The server at another address (a new DHCP lease), or the same host by another name: not the address the token was issued for.
        org.junit.Assert.assertFalse(sameAddress("http://192.168.1.50:8096", "http://192.168.1.51:8096"))
        org.junit.Assert.assertFalse(sameAddress("http://homeserver.lan:8096", "http://192.168.1.50:8096"))
    }
}
