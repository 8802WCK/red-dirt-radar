package com.william.radar.nativeapp

import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

/** 0.8.0-beta C1 (tornado / severe alert, life safety): polygon edges, expiry, cancel, duplicates, no location, places. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V080bAlertTest {
    private val now = Instant.parse("2026-12-04T22:00:00Z").toEpochMilli()
    private fun iso(ms: Long) = Instant.ofEpochMilli(ms).toString()
    /** Square warning 35–36 N, 98–97 W, optional hole 35.4–35.6 N, 97.6–97.4 W. */
    private fun warn(id: String, ev: String = "Tornado Warning", expires: Long = now + 1_800_000L, type: String = "Alert", hole: Boolean = false, vtec: String? = null): JSONObject {
        val outer = "[[-98,35],[-97,35],[-97,36],[-98,36],[-98,35]]"
        val h = if (hole) ",[[-97.6,35.4],[-97.4,35.4],[-97.4,35.6],[-97.6,35.6],[-97.6,35.4]]" else ""
        val v = vtec?.let { ""","parameters":{"VTEC":["$it"]}""" } ?: ""
        return JSONObject("""{"id":"$id","properties":{"id":"$id","event":"$ev","headline":"$ev","messageType":"$type","sent":"${iso(now - 600_000L)}","expires":"${iso(expires)}","ends":"${iso(expires)}"$v},
            "geometry":{"type":"Polygon","coordinates":[$outer$h]}}""")
    }
    private val tor = AlertWatch.notifyEvents(false)
    private fun pt(lat: Double, lon: Double, id: String = "gps", name: String = "My location") = AlertWatch.Point(id, name, lat, lon)
    private fun hits(f: JSONObject, lat: Double, lon: Double) = AlertWatch.scanPoint(listOf(f), pt(lat, lon), now, tor).notify

    @Test fun aPointOnAWarningEdgeOrVertexIsInside() {
        val f = warn("a1")
        assertEquals("right edge", 1, hits(f, 35.5, -97.0).size)
        assertEquals("top edge", 1, hits(f, 36.0, -97.5).size)
        assertEquals("vertex", 1, hits(f, 35.0, -98.0).size)
        assertTrue("in-app check agrees", Logic.warningsAt(JSONObject().put("type", "FeatureCollection").put("features", org.json.JSONArray().put(f)).toString(), 36.0, -97.5, now).contains("Tornado Warning"))
    }
    @Test fun justOutsideAndInsideAHoleStayOutside() {
        // 0.8.1 (Claude r1 M5): the check uses the 5-decimal point sent to NWS: 36.000001 is sent as 36.00000 (on the edge);
        // 1e-5° (~1.1 m) past the edge is still outside
        assertTrue("1e-5° (~1.1 m) past the top edge is outside", hits(warn("a2"), 36.00001, -97.5).isEmpty())
        assertTrue("inside the hole", hits(warn("a3", hole = true), 35.5, -97.5).isEmpty())
        assertEquals("on the hole's edge counts as inside the warning", 1, hits(warn("a4", hole = true), 35.4, -97.5).size)
        assertEquals("plain inside", 1, hits(warn("a5"), 35.2, -97.8).size)
    }
    @Test fun anExpiredWarningDoesNotRingAndCancelsItsNotice() {
        val sc = AlertWatch.scanPoint(listOf(warn("e1", expires = now - 60_000L)), pt(35.5, -97.5), now, tor)
        assertTrue(sc.notify.isEmpty()); assertEquals(listOf("e1"), sc.endedIds)
        val seen = AlertWatch.Seen(listOf(AlertWatch.SeenEntry("e1", null, now - 900_000L, expiresMs = now - 60_000L)))
        val v = AlertWatch.decide(sc, seen, now, 0L)
        assertTrue(v.ring.isEmpty()); assertEquals(listOf("e1"), v.cancelIds)
    }
    @Test fun aCancelMessageEndsTheWarning() {
        val sc = AlertWatch.scanPoint(listOf(warn("c1", type = "Cancel")), pt(35.5, -97.5), now, tor)
        assertTrue(sc.notify.isEmpty()); assertTrue("c1" in sc.endedIds)
    }
    @Test fun oneWarningOverTwoPointsRingsOnceAndNotAgain() {
        val f = warn("d1", vtec = "/O.NEW.KOUN.TO.W.0042.261204T2200Z-261204T2230Z/")
        val sc = AlertWatch.mergeScans(listOf(AlertWatch.scanPoint(listOf(f), pt(35.5, -97.7), now, tor),
            AlertWatch.scanPoint(listOf(f), pt(35.47, -97.52, "okc", "OKC"), now, tor)))
        assertEquals("one hit for two points", 1, sc.notify.size)
        val v1 = AlertWatch.decide(sc, AlertWatch.Seen(), now, 0L)
        assertEquals(1, v1.ring.size); assertTrue("tornado rings loud", v1.ring[0].loud)
        val v2 = AlertWatch.decide(sc, v1.seen, now + 60_000L, v1.stormUntil)
        assertTrue("same warning next poll: no second ring", v2.ring.isEmpty())
    }
    @Test fun severeThunderstormOnlyWhenSvrFfwIsOn() {
        val f = warn("s1", ev = "Severe Thunderstorm Warning")
        assertTrue(AlertWatch.scanPoint(listOf(f), pt(35.5, -97.5), now, AlertWatch.notifyEvents(false)).notify.isEmpty())
        assertEquals(1, AlertWatch.scanPoint(listOf(f), pt(35.5, -97.5), now, AlertWatch.notifyEvents(true)).notify.size)
    }
    @Test fun noLocationNoPlacesMeansNoPointsButDefaultsAreSeededOnce() {
        assertTrue(AlertWatch.pollPoints(null, null, emptyList(), now).isEmpty())
        val prefs = Prefs.get(ApplicationProvider.getApplicationContext()); prefs.edit().clear().commit()
        Prefs.seedPlaces(prefs)   // 0.8.1: the one-time seed runs in RadarApp.onCreate, not inside Prefs.places
        assertEquals("first run: Yukon + OKC", listOf("Home (Yukon)", "OKC"), Prefs.places(prefs).map { it.name })
        assertEquals(2, AlertWatch.pollPoints(null, null, Prefs.places(prefs), now).size)
        Prefs.setPlaces(prefs, emptyList())
        Prefs.seedPlaces(prefs); assertTrue("removing them sticks (seeded once)", Prefs.places(prefs).isEmpty())
        prefs.edit().clear().putString("places", AlertWatch.placesJson(listOf(AlertWatch.Place("p1", "Camp", 34.0, -101.0)))).commit()
        assertEquals("a user's own places are kept, nothing added", listOf("Camp"), Prefs.places(prefs).map { it.name })
    }
    @Test fun defaultPlacesAreInsideOklahoma() {
        for (p in AlertWatch.DEFAULT_PLACES) assertTrue(p.name, p.lat in 35.3..35.7 && p.lon in -97.9..-97.3)
        assertTrue("Yukon is west of OKC", AlertWatch.DEFAULT_PLACES[0].lon < AlertWatch.DEFAULT_PLACES[1].lon)
    }
}
