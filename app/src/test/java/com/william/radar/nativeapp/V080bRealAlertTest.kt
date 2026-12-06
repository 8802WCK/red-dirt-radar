package com.william.radar.nativeapp

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** 0.8.0-beta C1, checklist 16: the edge rule on a REAL NWS Tornado Warning polygon (api.weather.gov, Henry AL / Clay,
 *  Quitman, Randolph GA, sent 2026-12-04 17:29 EST, an original Alert message; saved as a test resource). Every vertex and every edge midpoint is inside; well outside is not. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V080bRealAlertTest {
    private val fc = File("src/test/resources/nws-tornado-warning-20261204.json").readText()
    private val f = JSONObject(fc).getJSONArray("features").getJSONObject(0)
    private val now = Logic.isoMs(f.getJSONObject("properties").getString("sent"))!! + 60_000L
    private val ring = f.getJSONObject("geometry").getJSONArray("coordinates").getJSONArray(0)
    private fun hit(lat: Double, lon: Double) = AlertWatch.scanPoint(listOf(f), AlertWatch.Point("gps", "My location", lat, lon), now, AlertWatch.notifyEvents(false)).notify.size == 1
    @Test fun everyVertexAndEdgeMidpointOfARealWarningRings() {
        assertEquals("Tornado Warning", f.getJSONObject("properties").getString("event"))
        var lat = 0.0; var lon = 0.0; val n = ring.length() - 1
        for (i in 0 until n) { val a = ring.getJSONArray(i); val b = ring.getJSONArray(i + 1)
            assertTrue("vertex $i", hit(a.getDouble(1), a.getDouble(0)))
            assertTrue("edge $i midpoint", hit((a.getDouble(1) + b.getDouble(1)) / 2, (a.getDouble(0) + b.getDouble(0)) / 2))
            lat += a.getDouble(1); lon += a.getDouble(0) }
        assertTrue("vertex mean (inside a warning box)", hit(lat / n, lon / n))
        assertFalse("1° north of every vertex is outside", hit((0 until n).maxOf { ring.getJSONArray(it).getDouble(1) } + 1.0, lon / n))
        assertTrue("the map's in-app check agrees on a vertex", Logic.warningsAt(fc, ring.getJSONArray(0).getDouble(1), ring.getJSONArray(0).getDouble(0), now).isNotEmpty())
    }
}
