package com.william.radar.nativeapp

import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 0.8.0-beta: C5 (stands), B1 (zoom / light hold), B3 (remembered sections), version. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V080bPlacesTest {
    private val prefs get() = Prefs.get(ApplicationProvider.getApplicationContext())
    @Test fun version() { assertTrue(BuildConfig.VERSION_CODE >= 46) }   // 0.8.1: exact check moved to V081bVersionTest

    // ---------- C5 stands
    @Test fun standsRoundTripAndBadPointsAreRefused() {
        val a = Stands.add(emptyList(), "", 35.61, -97.91, "s1")!!
        assertEquals("Stand 1", a[0].name)
        val b = Stands.add(a, "  North ridge  ", 35.62, -97.92, "s2")!!
        assertEquals(listOf("Stand 1", "North ridge"), b.map { it.name })
        assertNull("not a coordinate", Stands.add(b, "x", Double.NaN, 0.0, "s3")); assertNull(Stands.add(b, "x", 95.0, 0.0, "s3"))
        assertEquals(b, Stands.parse(Stands.json(b)))
        assertEquals(listOf("North ridge"), Stands.remove(b, "s1").map { it.name })
        assertEquals("Stand 3", Stands.nextName(b))
        Prefs.setStands(prefs, b); assertEquals(b, Prefs.stands(prefs))
    }
    @Test fun standsAreCapped() {
        var l = emptyList<Stands.Stand>(); repeat(Stands.MAX) { l = Stands.add(l, "", 35.0, -97.0, "s$it")!! }
        assertNull(Stands.add(l, "", 35.0, -97.0, "over"))
    }
    @Test fun standsGeojsonIsLonLatPointsWithNames() {
        val f = JSONObject(Stands.geojson(listOf(Stands.Stand("s1", "Oak", 35.6, -97.9)))).getJSONArray("features").getJSONObject(0)
        assertEquals("Oak", f.getJSONObject("properties").getString("name"))
        val c = f.getJSONObject("geometry").getJSONArray("coordinates"); assertEquals(-97.9, c.getDouble(0), 0.0); assertEquals(35.6, c.getDouble(1), 0.0)
    }
    @Test fun corruptStandsPrefsReadAsEmpty() { prefs.edit().putString("stands", "{not json").commit(); assertTrue(Prefs.stands(prefs).isEmpty()) }

    @Test fun moonFollowsThePickedPlace() {
        val auto = SunMoon.Place(35.33, -97.28, "KTLX")
        val lease = AlertWatch.Place("l", "TX lease", 34.07, -102.35)
        assertEquals(SunMoon.Place(34.07, -102.35, "TX lease"), MyPlace.sunPlace(lease, auto))
        assertEquals(auto, MyPlace.sunPlace(null, auto))
        val z = java.time.ZoneId.of("America/Chicago"); val d = java.time.LocalDate.of(2026, 12, 4)
        val ok = SunMoon.moonDay(d, z, 35.5067, -97.7625); val tx = SunMoon.moonDay(d, z, 34.07, -102.35)
        assertTrue("4.6° further west: moonrise later at the lease", (tx.rise ?: 0L) > (ok.rise ?: Long.MAX_VALUE))
    }

    // ---------- B1
    @Test fun zoomedInFramesAreHeldLongerAndMoreSoWithLightData() {
        // 0.8.1 (Claude r1 M6 / Gemini D1): from zoom 9; Light on its own
        assertEquals("zoomed out, no Light: unchanged", 300L, Logic.Loop.holdFor(300L, 8.9, false))
        assertEquals("no camera yet: unchanged", 300L, Logic.Loop.holdFor(300L, null, false))
        assertEquals(375L, Logic.Loop.holdFor(300L, 9.0, false))
        assertEquals(562L, Logic.Loop.holdFor(300L, 10.0, true))
        assertTrue("Slow > Normal > Fast still", Logic.Loop.holdFor(600L, 9.5, false) > Logic.Loop.holdFor(300L, 9.5, false))
    }

    // ---------- B3
    @Test fun openSectionsAreRemembered() {
        prefs.edit().clear().commit()
        assertEquals("first time: Radar & Loop open (0.7.15 default)", setOf("radar"), Prefs.openSections(prefs))
        Prefs.setOpenSections(prefs, setOf("alerts", "data")); assertEquals(setOf("alerts", "data"), Prefs.openSections(prefs))
        Prefs.setOpenSections(prefs, emptySet()); assertEquals("all closed stays closed", emptySet<String>(), Prefs.openSections(prefs))
    }
}
