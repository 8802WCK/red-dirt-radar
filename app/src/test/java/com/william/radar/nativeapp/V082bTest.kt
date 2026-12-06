package com.william.radar.nativeapp

import org.junit.Assert.*
import org.junit.Test

/** 0.8.2-beta: fixes from Claude r2 + Gemini r2 of 0.8.1 (JVM). Each test names its finding. */
class V082bTest {
    private val yLat = 35.5067; private val yLon = -97.7625
    private val t0 = 1_780_000_000_000L
    private val kmLon = 1 / (111.32 * Math.cos(Math.toRadians(yLat)))
    private fun cell(id: String, kmWestAt0: Double, dbz: Int = 55) = StormTimer.Cell(id, (0..3).map { k -> yLat to yLon - (kmWestAt0 - 15.0 * k) * kmLon }, dbz)
    private fun fresh(id: String, kmWest: Double, dbz: Int = 55) = StormTimer.Cell(id, listOf(yLat to yLon - kmWest * kmLon), dbz)   // a NEW cell: one point, no track

    @Test fun s1_aNewCellOnThePlaceReadsNowNotUnknown() {
        val v = StormTimer.verdict("Yukon", yLat, yLon, listOf(fresh("N1", 0.5)), t0 - 5 * 60_000L, t0)
        assertEquals(StormTimer.Kind.ETA, v.kind)
        assertTrue(v.text, "now or within minutes" in v.text && "no track yet" in v.text)
        assertEquals("Heavy rain at Yukon", v.head); assertEquals(0, v.minutes)
        assertEquals("a cell 20 km away with no track is still unknown", StormTimer.Kind.UNKNOWN,
            StormTimer.verdict("Yukon", yLat, yLon, listOf(fresh("N2", 20.0)), t0 - 5 * 60_000L, t0).kind)
    }
    @Test fun s3_theHorizonOnlyCountsCellsTheCheckUses() {
        assertEquals("a 30 dBZ shower is not counted: no window", "No tracked storms near Yukon",
            StormTimer.verdict("Yukon", yLat, yLon, listOf(cell("W", 100.0, 30)), t0, t0).text)
        assertEquals("No tracked storm headed for Yukon in the next ~45 min", StormTimer.verdict("Yukon", yLat, yLon, listOf(cell("S", 100.0, 55), cell("W", 100.0, 30)), t0, t0).text)
    }
    @Test fun theEtaAndTheWindowAreFixedByTheVolumeNotByNow() {
        val a = StormTimer.verdict("Yukon", yLat, yLon, listOf(cell("A", 25.0)), t0, t0 + 60_000L)
        val b = StormTimer.verdict("Yukon", yLat, yLon, listOf(cell("A", 25.0)), t0, t0 + 2 * 60_000L)
        assertEquals(StormTimer.Kind.ETA, a.kind); assertEquals(a.etaMs, b.etaMs)
        val n1 = StormTimer.verdict("Yukon", yLat, yLon, listOf(cell("S", 100.0)), t0, t0 + 60_000L)
        val n2 = StormTimer.verdict("Yukon", yLat, yLon, listOf(cell("S", 100.0)), t0, t0 + 2 * 60_000L)
        assertNotNull(n1.etaMs); assertEquals(n1.etaMs, n2.etaMs); assertEquals(t0 + 45 * 60_000L, n1.etaMs)
    }
    @Test fun l4_aNegativeFromMinIsSafe() {
        val p = cell("A", 25.0).path
        assertEquals(StormTimer.firstWithin(p, yLat, yLon, fromMin = 0.0), StormTimer.firstWithin(p, yLat, yLon, fromMin = -20.0))   // -20: index -1 without the guard (-5 truncates to 0)
    }
}
