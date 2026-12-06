package com.william.radar.nativeapp
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class LogicTest {
    private val sites = Logic.parseSites(File("src/main/assets/sites.json").readText())
    @Test fun parsesAllSites() { assertTrue(sites.size >= 150); assertNotNull(sites.find { it.id == "TLX" }) }
    @Test fun tdwrOkc() { val t = sites.first { it.id == "OKC" }; assertEquals("TOKC", Logic.icao(t)); assertTrue(Logic.tdwr(t)); assertEquals("KTLX", Logic.icao(sites.first { it.id == "TLX" })); assertEquals("TJUA", Logic.icao(sites.first { it.id == "JUA" })) }
    @Test fun nearestYukonIsTLX() = assertEquals("TLX", Logic.nearest(sites, 35.5067, -97.7625).id)
    @Test fun nearestDenverIsFTG() = assertEquals("FTG", Logic.nearest(sites, 39.74, -104.99).id)
    @Test fun nearestPuebloIsPUX() = assertEquals("PUX", Logic.nearest(sites, 38.25, -104.6).id)
    @Test fun nearestGrandJunctionIsGJX() = assertEquals("GJX", Logic.nearest(sites, 39.06, -108.55).id)
    @Test fun alertAreaIncludesNeighbors() = assertEquals("OK,KS,MO,AR,TX,NM,CO", Logic.alertArea("OK"))
    @Test fun compositeUrls() {
        assertEquals("https://mesonet.agron.iastate.edu/cache/tile.py/1.0.0/nexrad-n0q-900913-m05m/{z}/{x}/{y}.png?_=1", Logic.compTiles(5, 1))
        assertTrue(Logic.compTiles(0, 1).contains("nexrad-n0q-900913/{z}"))
        assertTrue(Logic.siteTiles("TLX", "N0B", 1).contains("ridge::TLX-N0B-0/{z}"))
    }
    @Test fun parsesMeta() = assertEquals(1793473500000L, Logic.parseValid("{\"meta\":{\"valid\":\"2026-10-31T19:05:00Z\"}}"))
    @Test fun ctFormat() = assertEquals("2:05 PM CT", Logic.ct(1793473500000L))
    @Test fun ageText() = assertEquals("7 min", Logic.age(0, 7 * 60000 + 5))
    @Test fun colors() { assertEquals("#FF0000", Logic.alertColor("Tornado Warning")); assertEquals("#C0C0C0", Logic.alertColor("Zzz")) }
}
