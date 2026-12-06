package com.william.radar.nativeapp

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V078Test {
    private val now = Instant.parse("2026-11-23T14:00:00Z").toEpochMilli()
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test fun versionIs078() {
        assertTrue(BuildConfig.VERSION_CODE >= 38)
        assertTrue(Ver.atLeast(BuildConfig.VERSION_NAME, "0.7.8"))
        assertEquals("0.7.8+ keeps Scope 1 fast-start disabled until redesigned", Int.MAX_VALUE, RadarVm().fastStartMinFrames)
    }

    @Test fun scope0_loadingSequenceMonotonicAndLoadingMatchesPublishedFrames() {
        val fb = V076Test().let {
            val m = V076Test::class.java.getDeclaredMethod("ccFeed", Int::class.javaPrimitiveType)
            m.isAccessible = true
            m.invoke(it, 16) as V036Test.FakeBuckets
        }
        val vm = RadarVm().also {
            it.heapMax = 268_000_000L
            it.liveFactory = { ic, tilt, log -> L2Live(ic, tilt, fb.fetch, fb.text, fb.range, clock = { now }, log = log) }
        }
        val states = ArrayList<Triple<List<Long>, Pair<Int, Int>?, Pair<Int, Int>>>()
        try {
            vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 14, true, null, hideNonWeather = true)
            val ok = TestIdle.until(120_000, sleepMs = 15, tick = {
                idle()
                val fr = vm.l2Frames
                val ld = vm.l2Loading
                if (fr.isNotEmpty()) {
                    val scans = fr.map { it.scan }
                    val hdr = Logic.uiHeaderFrame(fr.lastIndex, fr.size, ld?.second)
                    states += Triple(scans, ld, hdr)
                }
            }) { vm.l2Frames.size >= 14 && vm.l2Loading == null }
            assertTrue("14-frame loop settled", ok)
            assertTrue("observed multiple states while loading (${states.size})", states.size >= 2)
            for ((scans, ld, hdr) in states) {
                // Every published frame list MUST be strictly sorted ascending by scan time
                assertTrue("frames strictly chronological: $scans", scans.zipWithNext().all { (a, b) -> a < b })
                if (ld != null) {
                    // Loading progress k MUST equal published l2Frames.size (never pendingFrames ahead!)
                    assertEquals("l2Loading.first (${ld.first}) == l2Frames.size (${scans.size})", scans.size, ld.first)
                    if (scans.size >= 2) {
                        assertEquals("header total anchored at target 14 during loading", 14, hdr.second)
                        assertEquals("newest loaded frame maps to 14/14 (0-based 13)", 13, hdr.first)
                    }
                }
            }
            val finalHdr = Logic.uiHeaderFrame(0, vm.l2Frames.size, vm.l2Loading?.second)
            assertEquals(0 to 14, finalHdr)
        } finally {
            vm.configureL2(false, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 14, true, null); idle()
        }
    }

    @Test fun scope1_fastStartPlaysInOrderThenNonWeatherFillsBehind() {
        val fb = V076Test().let {
            val m = V076Test::class.java.getDeclaredMethod("ccFeed", Int::class.javaPrimitiveType)
            m.isAccessible = true
            m.invoke(it, 16) as V036Test.FakeBuckets
        }
        val vm = RadarVm().also {
            it.heapMax = 268_000_000L
            it.fastStartMinFrames = 14
            it.liveFactory = { ic, tilt, log -> L2Live(ic, tilt, fb.fetch, fb.text, fb.range, clock = { now }, log = log) }
        }
        var sawFastStartUnfilteredArchive = false
        try {
            vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 14, true, null, hideNonWeather = true)
            // Phase 1: l2Loading finishes fast while archive frames are still nw=false and detail frames are ALREADY nw=true
            val phase1 = TestIdle.until(120_000, sleepMs = 15, tick = {
                idle()
                val fr = vm.l2Frames
                if (vm.l2Loading == null && fr.size >= 14) {
                    val lite = fr.filter { it.isLite }
                    val det = fr.filter { !it.isLite }
                    if (lite.any { !it.nonWeather } && det.all { it.nonWeather }) sawFastStartUnfilteredArchive = true
                }
            }) { vm.l2Frames.size >= 14 && vm.l2Loading == null }
            assertTrue("Phase 1 settled", phase1)
            assertTrue("Phase 1 started loop with filtered detail + fast unfiltered archive", sawFastStartUnfilteredArchive)
            assertTrue("Phase 1 chronological", vm.l2Frames.map { it.scan }.zipWithNext().all { (a, b) -> a < b })
            assertTrue("Detail frames ALWAYS safety-filtered immediately in Phase 1", vm.l2Frames.filter { !it.isLite }.all { it.nonWeather })

            // Phase 2: non-weather filter fills in behind across archive frames while already playing
            val phase2 = TestIdle.until(120_000, sleepMs = 20, tick = { idle() }) {
                vm.l2Frames.size >= 14 && vm.l2Frames.all { it.nonWeather } && vm.l2FilterLoading == null
            }
            assertTrue("Phase 2 filled non-weather filter across all 14 frames", phase2)
            assertTrue("All 14 frames carry /nw=1 signature", vm.l2Frames.all { it.sig.contains("/nw=1") })
            assertTrue("Still strictly chronological after Phase 2", vm.l2Frames.map { it.scan }.zipWithNext().all { (a, b) -> a < b })
        } finally {
            vm.configureL2(false, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 14, true, null); idle()
        }
    }

    @Test fun scope2_mapCenterNearestHysteresisAndPrefs() {
        val sites = listOf(
            Site("TLX", "OK", 35.333, -97.278, "Oklahoma City"),
            Site("VNX", "OK", 36.741, -98.128, "Vance AFB"),
            Site("ICT", "KS", 37.654, -97.443, "Wichita"),
            Site("OKC", "OK", 35.276, -97.510, "OKC TDWR")
        )
        val tlx = sites[0]; val vnx = sites[1]; val ict = sites[2]; val okc = sites[3]
        // Border midpoint slightly closer to VNX (approx 36.08, -97.70) -> hysteresis keeps TLX!
        val midLat = 36.08; val midLon = -97.70
        assertEquals("Near border hysteresis prevents flip-flop", "TLX", Logic.autoMapSite(sites, tlx, midLat, midLon, 0L, 100_000L, picked = false).id)
        // One-tap button ignores hysteresis and switches immediately
        assertEquals("One-tap switches immediately", "VNX", Logic.autoMapSite(sites, tlx, midLat, midLon, 0L, 100_000L, picked = true).id)
        // Hold prevents rapid double-switch within MAP_SITE_HOLD_MS even across wide pan to ICT
        assertEquals("Hold blocks switch within 5s", "TLX", Logic.autoMapSite(sites, tlx, ict.lat, ict.lon, 98_000L, 100_000L, picked = false).id)
        // After hold & clear margin -> switches to ICT
        assertEquals("Clear pan past hold switches to ICT", "ICT", Logic.autoMapSite(sites, tlx, ict.lat, ict.lon, 90_000L, 100_000L, picked = false).id)
        // TDWR never auto-picked
        assertEquals("TDWR never auto-picked", "TLX", Logic.autoMapSite(sites, null, okc.lat, okc.lon, 0L, 100_000L, picked = true).id)

        // mapNearestCandidate suggests switch only when clearly closer (>= 10 km closer)
        assertNull("No candidate near TLX", Logic.mapNearestCandidate(sites, tlx, tlx.lat + 0.05, tlx.lon))
        assertEquals("Suggests ICT when panned to Wichita", "ICT", Logic.mapNearestCandidate(sites, tlx, ict.lat, ict.lon)?.id)

        // Prefs mutually exclusive GPS vs Map auto mode
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences("v078_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        assertFalse(Prefs.autoMapSite(prefs))
        Prefs.setSiteAutoMode(prefs, gps = false, map = true)
        assertFalse(Prefs.autoSite(prefs))
        assertTrue(Prefs.autoMapSite(prefs))
    }
}
