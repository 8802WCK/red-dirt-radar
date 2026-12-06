package com.william.radar.nativeapp

import android.location.Location
import androidx.core.content.edit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** 0.7.1: site persistence (Auto flag, last used, last manual pick) and how a platform Location becomes a SiteFix. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V071AndroidTest {
    private val sites = Logic.parseSites(File("src/main/assets/sites.json").readText())
    private fun prefs() = Prefs.get(RuntimeEnvironment.getApplication()).also { it.edit(commit = true) { clear() } }

    @Test fun startSiteLastUsedThenManualThenKtlx() {
        val p = prefs()
        assertTrue("Auto on by default", Prefs.autoSite(p)); assertEquals("fresh install", "TLX", Prefs.startSite(p, sites).id)
        Prefs.setManualSite(p, "FTG"); assertEquals("only a manual pick saved", "FTG", Prefs.startSite(p, sites).id)
        p.edit(commit = true) { putString("site", "VNX"); putBoolean("autoSite", true) }
        assertEquals("last used wins", "VNX", Prefs.startSite(p, sites).id)
        p.edit(commit = true) { putString("site", "ZZZ") }
        assertEquals("unknown last site → manual pick", "FTG", Prefs.startSite(p, sites).id)
        p.edit(commit = true) { putString("manualSite", "QQQ") }
        assertEquals("both unknown → KTLX", "TLX", Prefs.startSite(p, sites).id)
        p.edit(commit = true) { putBoolean("autoSite", false); putString("site", "OKC") }
        assertFalse(Prefs.autoSite(p)); assertEquals("manual TDWR remembered", "OKC", Prefs.startSite(p, sites).id)
    }
    @Test fun manualPickThenAutoThenRelaunch() {
        // the same calls MainActivity makes: manual pick (autoSite=false, site, manualSite), then Auto with a Yukon fix
        val p = prefs(); val ftg = sites.first { it.id == "FTG" }
        Prefs.setManualSite(p, ftg.id); p.edit(commit = true) { putString("site", ftg.id); putBoolean("autoSite", false) }
        assertEquals("FTG", Prefs.startSite(p, sites).id); assertFalse(Prefs.autoSite(p))
        val n = Logic.autoSiteFor(sites, true, ftg, Logic.SiteFix(35.5067, -97.7625, 15f, 2_000), 0, 1L shl 40, picked = true)
        p.edit(commit = true) { putString("site", n.id); putBoolean("autoSite", true) }
        assertEquals("relaunch: the auto site", "TLX", Prefs.startSite(p, sites).id); assertTrue(Prefs.autoSite(p))
        assertEquals("manual pick still remembered", "FTG", p.getString("manualSite", null))
    }
    @Test fun locationBecomesSiteFix() {
        val now = 10_000_000_000_000L
        val l = Location("gps").apply { latitude = 35.5; longitude = -97.7; accuracy = 12f; elapsedRealtimeNanos = now - 90_000_000_000L; time = 1L }
        val f = siteFixOf(l, now, 0L)
        assertEquals(35.5, f.lat, 0.0); assertEquals(-97.7, f.lon, 0.0); assertEquals(12f, f.accM!!, 0f); assertEquals(90_000L, f.ageMs)
        val noAcc = Location("network").apply { latitude = 35.5; longitude = -97.7; elapsedRealtimeNanos = now - 1_000_000_000L }
        assertNull("accuracy not reported", siteFixOf(noAcc, now).accM)
        // no elapsed time: wall clock age; neither: unusable
        val wall = Location("network").apply { latitude = 1.0; longitude = 1.0; accuracy = 10f; time = 1_000_000L }
        assertEquals(60_000L, siteFixOf(wall, now, 1_060_000L).ageMs)
        val none = Location("x").apply { accuracy = 10f }
        assertFalse(Logic.fixUsable(siteFixOf(none, now, 5L)))
    }
}
