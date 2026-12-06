package com.william.radar.nativeapp

import org.junit.Assert.*
import org.junit.Test

/** 0.8.3-beta: fixes from Claude r3 + Gemini r3 of 0.8.2 (JVM: StormTimer). Each test names its finding. */
class V083bTest {
    private val yLat = 35.5067; private val yLon = -97.7625
    private val t0 = 1_780_000_000_000L; private val min = 60_000L
    private val kmLon = 1 / (111.32 * Math.cos(Math.toRadians(yLat)))
    private fun cell(id: String, kmWestAt0: Double, dbz: Int = 55) = StormTimer.Cell(id, (0..3).map { k -> yLat to yLon - (kmWestAt0 - 15.0 * k) * kmLon }, dbz)
    private fun fresh(id: String, kmWest: Double, dbz: Int = 55) = StormTimer.Cell(id, listOf(yLat to yLon - kmWest * kmLon), dbz)
    private fun v(cells: List<StormTimer.Cell>, volAgoMin: Long, nowMs: Long = t0) = StormTimer.verdict("Yukon", yLat, yLon, cells, nowMs - volAgoMin * min, nowMs)

    @Test fun h1_aTrackedLineAndANewCellOnThePlaceReadsNow() {
        val x = v(listOf(cell("L", 40.0), fresh("N1", 0.5)), 5)
        assertEquals(StormTimer.Kind.ETA, x.kind); assertEquals("N1", x.cellId); assertEquals(0, x.minutes)
        assertTrue(x.text, "now or within minutes" in x.text && StormTimer.NO_TRACK_TXT in x.text)
        assertEquals("the volume time", t0 - 5 * min, x.etaMs)
        val same = v(listOf(fresh("N1", 0.5), cell("L", 40.0)), 5); assertEquals("N1", same.cellId)   // list order does not matter
    }
    @Test fun h1_aNewCellFarAwayDoesNotHideTheLine_andALineAlreadyHereWins() {
        val far = v(listOf(cell("L", 40.0), fresh("N2", 20.0)), 5)
        assertEquals("L", far.cellId); assertEquals(StormTimer.Kind.ETA, far.kind); assertEquals(29, far.minutes)
        assertEquals("a tracked cell over the place (m <= 2) keeps the lead", "L", v(listOf(cell("L", 5.0), fresh("N1", 0.5)), 5).cellId)
    }
    @Test fun m1_aCellOverheadHasAnEtaFixedByTheVolume() {
        val o = listOf(cell("O", 0.0)); val a = StormTimer.verdict("Yukon", yLat, yLon, o, t0, t0 + 67_000L); val b = StormTimer.verdict("Yukon", yLat, yLon, o, t0, t0 + 127_000L)
        assertEquals(StormTimer.Kind.ETA, a.kind); assertEquals(t0, a.etaMs); assertEquals(a.etaMs, b.etaMs)
        assertEquals(t0, StormTimer.verdict("Yukon", yLat, yLon, listOf(cell("O", 0.0)), t0, t0 + 5 * min + 7_000L).etaMs)
    }
}
