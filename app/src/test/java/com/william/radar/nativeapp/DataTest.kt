package com.william.radar.nativeapp
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DataTest {
    @Test fun spcMaxPicksHighestRisk() {
        assertEquals("SLGT", Logic.spcMax("""[{"LABEL":"TSTM"},{"LABEL":"SLGT"},{"LABEL":"MRGL"}]"""))
        assertEquals("none", Logic.spcMax("{}"))
    }
    /** Live network: NWS alerts for OK + neighbors become drawable GeoJSON (every feature has geometry + color). */
    @Test fun alertsBuildDrawableGeoJson() = runBlocking { Fix.live()   // v0.3.6: live network, opt-in (-Plive)
        val (gj, n) = Alerts.load("OK")
        val fc = JSONObject(gj); val f = fc.getJSONArray("features")
        println("alerts=$n drawable features=${f.length()}")
        if (n > 0) assertTrue("no drawable features from $n alerts", f.length() > 0)
        for (i in 0 until f.length()) { val o = f.getJSONObject(i)
            assertTrue(o.getJSONObject("geometry").getString("type") in setOf("Polygon", "MultiPolygon", "GeometryCollection"))
            assertTrue(o.getJSONObject("properties").getString("color").matches(Regex("#[0-9A-F]{6}"))) }
    }
    @Test fun siteMetaLive() = runBlocking { Fix.live()   // v0.3.6: live network, opt-in (-Plive)
        val v = Logic.parseValid(Net.get(Logic.siteMeta("TLX", "N0B")))
        assertNotNull(v); assertTrue("KTLX N0B older than 2 h", System.currentTimeMillis() - v!! < 2 * 3600_000)
    }
}
