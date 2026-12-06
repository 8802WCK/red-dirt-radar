package com.william.radar.nativeapp

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** 0.7.1 beta: GPS auto-select of the nearest radar (William, Nov 21). Pure logic: nearest-site math, hysteresis edges,
 *  poor/stale fixes, no-permission / no-fix fallback, Auto vs manual. Prefs + Location in V071AndroidTest. */
class V071Test {
    private val sites = Logic.parseSites(File("src/main/assets/sites.json").readText())
    private fun site(id: String) = sites.first { it.id == id }
    private val KM_PER_DEG = 6371.0 * Math.PI / 180   // along a meridian haversine is exactly R·Δφ
    private fun good(lat: Double, lon: Double) = Logic.SiteFix(lat, lon, 20f, 5_000)
    private val LATER = 100_000_000L   // well past the 10-min hold

    @Test fun versionIs071() {   // 0.7.2: at least 0.7.1 (exact version in V072Test), as the older version tests do
        assertTrue("versionCode ${BuildConfig.VERSION_CODE} must be ≥ 31", BuildConfig.VERSION_CODE >= 31)
        assertTrue(BuildConfig.VERSION_NAME, Ver.atLeast(BuildConfig.VERSION_NAME, "0.7.1"))
    }

    // ---------------------------------------------------------------- nearest-site math
    @Test fun nearestKnownCoordsAndTdwrNeverPicked() {
        assertEquals("Yukon", "TLX", Logic.nearest(sites, 35.5067, -97.7625).id)
        assertEquals("Denver", "FTG", Logic.nearest(sites, 39.74, -104.99).id)
        assertEquals("Wichita", "ICT", Logic.nearest(sites, 37.69, -97.34).id)
        // standing on the TOKC (Oklahoma City TDWR) dish: auto still picks the nearest NEXRAD (KTLX)
        val okc = site("OKC"); assertTrue(Logic.tdwr(okc))
        assertEquals("TLX", Logic.nearest(sites, okc.lat, okc.lon).id)
        assertTrue("no TDWR is ever the auto pick", sites.none { s -> Logic.tdwr(Logic.nearest(sites, s.lat + 0.01, s.lon + 0.01)) })
        // great-circle distance sanity: 1° of latitude, and KTLX ↔ TOKC (~24 km)
        assertEquals(KM_PER_DEG, Logic.distKm(0.0, 0.0, 1.0, 0.0), 1e-9)
        assertEquals(24.0, Logic.distKm(okc.lat, okc.lon, site("TLX").lat, site("TLX").lon), 3.0)
    }
    @Test fun nearestEdgesOfTheListAndTies() {
        // every NEXRAD in the list is its own nearest when you stand on it (first and last entries included)
        val nex = sites.filter { !Logic.tdwr(it) }
        for (s in listOf(nex.first(), nex.last()) + nex) assertEquals(s.id, Logic.nearest(sites, s.lat, s.lon).id)
        // far outside the network: still a site (never throws): mid-Pacific, Arctic
        assertNotNull(Logic.nearest(sites, 20.0, -150.0)); assertNotNull(Logic.nearest(sites, 89.0, 0.0))
        // exact tie: the first in list order wins, every time
        val a = Site("AAA", "XX", 0.0, -1.0, "A"); val b = Site("BBB", "XX", 0.0, 1.0, "B")
        repeat(3) { assertEquals("AAA", Logic.nearest(listOf(a, b), 0.0, 0.0).id); assertEquals("BBB", Logic.nearest(listOf(b, a), 0.0, 0.0).id) }
    }

    // ---------------------------------------------------------------- hysteresis
    @Test fun midpointJitterNeverFlips() {
        val tlx = site("TLX"); val vnx = site("VNX")
        val mLat = (tlx.lat + vnx.lat) / 2; val mLon = (tlx.lon + vnx.lon) / 2
        var cur = tlx; var switches = 0; var last = 0L
        for (i in 0 until 200) {   // ±3 km of GPS wander around the midpoint, each fix 20 min apart (hold never blocks)
            val now = LATER + i * 20 * 60_000L; val d = if (i % 2 == 0) 0.027 else -0.027
            val n = Logic.autoSiteFor(sites, true, cur, good(mLat + d, mLon + d), last, now)
            if (n.id != cur.id) { switches++; cur = n; last = now }
        }
        assertEquals(0, switches); assertEquals("TLX", cur.id)
    }
    /** Two sites on the equator-meridian: cur at 0°, other at [sepKm] north; the fix moves north along the line. */
    private fun edge(sepKm: Double, x: Double): String {
        val cur = Site("CUR", "XX", 0.0, 0.0, "cur"); val oth = Site("OTH", "XX", sepKm / KM_PER_DEG, 0.0, "oth")
        return Logic.autoSiteFor(listOf(cur, oth), true, cur, good(x / KM_PER_DEG, 0.0), 0, LATER).id
    }
    @Test fun thresholdJustUnderAndOver() {
        // 300 km apart: the 15 % rule binds (dn ≤ 0.85·dc ⇔ x ≥ 300/1.85 = 162.16 km)
        val f = 300 / 1.85
        assertEquals("CUR", edge(300.0, f - 0.5)); assertEquals("OTH", edge(300.0, f + 0.5))
        // 60 km apart: the 10 km rule binds (dc − dn ≥ 10 ⇔ x ≥ 35 km; 15 % alone would allow 32.4 km)
        assertEquals("CUR", edge(60.0, 34.5)); assertEquals("CUR", edge(60.0, 33.0)); assertEquals("OTH", edge(60.0, 35.5))
        // the hold: a switch 9 min ago blocks, 11 min ago does not
        val cur = Site("CUR", "XX", 0.0, 0.0, "cur"); val oth = Site("OTH", "XX", 1.0, 0.0, "oth"); val fx = good(0.9, 0.0)
        assertEquals("CUR", Logic.autoSiteFor(listOf(cur, oth), true, cur, fx, LATER - 9 * 60_000L, LATER).id)
        assertEquals("OTH", Logic.autoSiteFor(listOf(cur, oth), true, cur, fx, LATER - 11 * 60_000L, LATER).id)
    }
    @Test fun poorOrStaleFixesNeverMoveTheSite() {
        val tlx = site("TLX"); val wichita = 37.69 to -97.34
        fun at(acc: Float?, age: Long) = Logic.autoSiteFor(sites, true, tlx, Logic.SiteFix(wichita.first, wichita.second, acc, age), 0, LATER).id
        assertEquals("ICT", at(20f, 1_000)); assertEquals("ICT", at(Logic.AUTO_SITE_MAX_ACC_M, 1_000)); assertEquals("ICT", at(null, 1_000))
        assertEquals("accuracy 5.1 km", "TLX", at(5_100f, 1_000)); assertEquals("cell-tower fix 20 km", "TLX", at(20_000f, 1_000))
        assertEquals("29 min old", "ICT", at(20f, 29 * 60_000L)); assertEquals("31 min old", "TLX", at(20f, 31 * 60_000L))
        assertEquals("age unknown", "TLX", at(20f, Long.MAX_VALUE))
        // tapping Auto with only a poor fix also keeps the current site
        assertEquals("TLX", Logic.autoSiteFor(sites, true, tlx, Logic.SiteFix(wichita.first, wichita.second, 9_000f, 0), 0, LATER, picked = true).id)
    }

    // ---------------------------------------------------------------- fallbacks, Auto vs manual
    @Test fun noPermissionOrNoFixKeepsTheLastSite() {
        val ftg = site("FTG")
        assertEquals("no fix (permission denied / no provider)", "FTG", Logic.autoSiteFor(sites, true, ftg, null, 0, LATER).id)
        assertEquals("tap Auto without a fix", "FTG", Logic.autoSiteFor(sites, true, ftg, null, 0, LATER, picked = true).id)
    }
    @Test fun autoVsManual() {
        val ftg = site("FTG"); val yukon = good(35.5067, -97.7625)
        assertEquals("manual: a good fix 900 km away changes nothing", "FTG", Logic.autoSiteFor(sites, false, ftg, yukon, 0, LATER).id)
        assertEquals("manual TDWR stays", "OKC", Logic.autoSiteFor(sites, false, site("OKC"), yukon, 0, LATER).id)
        assertEquals("tap Auto: nearest at once, hold ignored", "TLX", Logic.autoSiteFor(sites, true, ftg, yukon, LATER, LATER, picked = true).id)
        assertEquals("Auto with a TDWR current: straight to the nearest NEXRAD", "TLX", Logic.autoSiteFor(sites, true, site("OKC"), yukon, LATER, LATER).id)
        // tap Auto right beside the current site's neighbour: picked ignores the margin
        val tlx = site("TLX"); val nearVnxSide = good(36.1, -97.75)
        val n = Logic.nearest(sites, nearVnxSide.lat, nearVnxSide.lon)
        assertEquals(n.id, Logic.autoSiteFor(sites, true, tlx, nearVnxSide, 0, LATER, picked = true).id)
    }
}
