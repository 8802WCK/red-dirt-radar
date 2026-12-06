package com.william.radar.nativeapp

import org.junit.Assert.*
import org.junit.Test

/** 0.8.0-beta C2 (storm timer) and C4 (My place). */
class V080bTimerTest {
    private val yLat = 35.5067; private val yLon = -97.7625
    private val t0 = 1_780_000_000_000L
    /** A cell 30 km west of Yukon moving east 1 km/min: positions now, +15, +30, +45 min. */
    private fun eastbound(id: String = "C4", dbz: Int? = 55, startKmWest: Double = 30.0): StormTimer.Cell {
        val kmLon = 1 / (111.32 * Math.cos(Math.toRadians(yLat)))
        return StormTimer.Cell(id, (0..3).map { k -> yLat to yLon - (startKmWest - 15.0 * k) * kmLon }, dbz)
    }
    @Test fun etaIsWhenTheCoreComesWithinReach() {
        val m = StormTimer.firstWithin(eastbound().path, yLat, yLon)!!
        assertEquals("30 km at 1 km/min, reach 6 km → 24 min", 24.0, m, 0.2)
        val v = StormTimer.verdict("Yukon", yLat, yLon, listOf(eastbound()), t0, t0)
        assertEquals(StormTimer.Kind.ETA, v.kind); assertEquals(24, v.minutes)
        assertEquals("Heavy rain at Yukon in ~25 min (storm C4, NWS straight-line track, rough)", v.text)
    }
    @Test fun theProductsAgeIsTakenOff() {
        val v = StormTimer.verdict("Yukon", yLat, yLon, listOf(eastbound()), t0 - 10 * 60_000L, t0)
        assertEquals(14, v.minutes); assertTrue("14 min shows as ~15 (5-min steps from 10 min)", "in ~15 min" in v.text)
    }
    @Test fun aCellOverThePlaceIsNow() {
        val v = StormTimer.verdict("Yukon", yLat, yLon, listOf(eastbound(startKmWest = 3.0)), t0, t0)
        assertTrue(v.text, "now or within minutes" in v.text); assertEquals(0, v.minutes)
    }
    @Test fun aMissIsNotAnEtaAndWeakCellsAreIgnored() {
        val kmLat = 1 / 110.57
        val north = StormTimer.Cell("D1", eastbound().path.map { (la, lo) -> la + 20 * kmLat to lo }, 60)
        assertEquals(StormTimer.Kind.NONE, StormTimer.verdict("Yukon", yLat, yLon, listOf(north), t0, t0).kind)
        assertEquals("No tracked storm headed for Yukon in the next ~45 min", StormTimer.verdict("Yukon", yLat, yLon, listOf(north), t0, t0).text)
        assertEquals("a 30 dBZ shower is not rain worth a timer", StormTimer.Kind.NONE, StormTimer.verdict("Yukon", yLat, yLon, listOf(eastbound(dbz = 30)), t0, t0).kind)
    }
    @Test fun unknownIsSaidHonestly() {
        val none = StormTimer.verdict("Yukon", yLat, yLon, emptyList(), null, t0)
        assertEquals(StormTimer.Kind.UNKNOWN, none.kind); assertEquals("Storm timer for Yukon: unknown (no fresh NWS storm tracks)", none.text)
        val kmLon = 1 / (111.32 * Math.cos(Math.toRadians(yLat)))
        val fresh = StormTimer.Cell("N7", listOf(yLat to yLon - 16 * kmLon), 52)
        val v = StormTimer.verdict("Yukon", yLat, yLon, listOf(fresh), t0, t0)
        assertEquals(StormTimer.Kind.UNKNOWN, v.kind); assertEquals("Storm timer for Yukon: unknown (storm N7, 10 mi away, has no track yet)", v.text)
    }
    @Test fun theEarliestOfSeveralCellsWins() {
        val v = StormTimer.verdict("Yukon", yLat, yLon, listOf(eastbound("A1", 45, 50.0), eastbound("B2", 52, 20.0)), t0, t0)
        assertEquals("B2", v.cellId); assertEquals(14, v.minutes)
        assertTrue("45 dBZ says rain, not heavy", StormTimer.verdict("Yukon", yLat, yLon, listOf(eastbound("A1", 45)), t0, t0).text.startsWith("Rain at Yukon"))
    }

    // ---------- C4
    private val sites = Logic.parseSites(java.io.File("src/main/assets/sites.json").readText())
    @Test fun aPlaceJumpsToTheNearestRadarAtTownZoom() {
        val j = MyPlace.jump(AlertWatch.DEFAULT_PLACES[0], sites)
        assertEquals("Yukon → KTLX", "KTLX", Logic.icao(j.site)); assertEquals(9.0, j.zoom, 0.0)
        // approximate Lamb County, TX centre (test point only; the lease is not stored)
        assertEquals("Lamb County → KLBB", "KLBB", Logic.icao(MyPlace.jump(AlertWatch.Place("t", "lease", 34.07, -102.35), sites).site))
        assertFalse("never a TDWR", Logic.tdwr(j.site))
    }
    @Test fun timerPlacePrefersThePickedPlaceThenGpsThenHome() {
        val home = AlertWatch.DEFAULT_PLACES
        val lease = AlertWatch.Place("l", "TX lease", 34.0, -102.3)
        assertEquals("TX lease", MyPlace.target(lease, 35.0 to -97.0, home)!!.first)
        assertEquals("your location", MyPlace.target(null, 35.0 to -97.0, home)!!.first)
        assertEquals("Home (Yukon)", MyPlace.target(null, null, home)!!.first)
        assertNull(MyPlace.target(null, null, emptyList()))
    }
    @Test fun followButtonLongPressOpensMyPlaces() {
        var menu = false
        val b = followBarBtn(false, {}, { menu = true }) {}
        assertEquals(PLACES_LONG_LABEL, b.longLabel); assertEquals("◎", b.text)
        b.onLongClick!!.invoke(); assertTrue(menu)
    }
}
