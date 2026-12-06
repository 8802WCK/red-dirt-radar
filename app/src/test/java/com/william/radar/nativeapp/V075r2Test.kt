package com.william.radar.nativeapp

import android.os.Looper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 0.7.5-r2: liteSig /ca= (blocker), holdScan on prepend, playerPark, and clear-air only on REF. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V075r2Test {
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private val now = java.time.Instant.parse("2026-11-23T08:00:00Z").toEpochMilli()
    /** 0.7.5-r3 (Claude S8): [clearAirGates] puts 10 dBZ gates (20–39) in every 0.5° radial, so the 5–15 dBZ band is
     *  really in the data and the archive IMAGES (not just their labels) must change with the toggle. */
    private fun feed(count: Int, clearAirGates: Boolean = false): V036Test.FakeBuckets {
        val icao = "KTLX"; val step = 270_000L
        val fb = V036Test.FakeBuckets(icao)
        val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(java.time.ZoneOffset.UTC)
        val newestStart = now - 6 * 60_000L
        for (i in 0 until count) {
            val st = newestStart - i * step
            val recs = Synth.records(icao, Synth.nexradCuts(st), radials = 360, gates = 120,
                raw = if (clearAirGates) { _: Synth.CutSpec, r: Int, g: Int -> when { g in 12 until 20 -> 75 /* 4.5 dBZ */; g in 20 until 26 -> 82 /* 8 dBZ */; g in 26 until 32 -> 86 /* 10 dBZ */; g in 32 until 36 -> 90 /* 12 dBZ */; g in 36 until 40 -> 95 /* 14.5 dBZ */; else -> 66 + 2 * (20 + (r + g) % 30) } } else null,
                vel = { c -> if (c.elNum == 1) { r: Int, g: Int -> (129 + (r % 90) - 45 + g % 5).coerceIn(2, 255) } else null })
            if (i == 0) { val ch = Synth.chunks(icao, st, recs); fb.vols[500] = fmt.format(java.time.Instant.ofEpochMilli(st)) to ch; fb.avail[500] = ch.size }
            else fb.archive[fb.archiveKey(fmt.format(java.time.Instant.ofEpochMilli(st)))] = Synth.file(icao, st, recs)
        }
        return fb
    }
    private fun idleUntil(timeoutMs: Long, done: () -> Boolean): Boolean =
        TestIdle.until(timeoutMs, sleepMs = 20, tick = { idle() }, done = done)

    @Test fun prependWhilePlayingDoesNotJumpBackwardWithoutATick() {
        // 0.7.5-r3 (Claude S4): the production LoopPlayerState (what MainActivity draws from), not a hand-made list.
        val st = LoopPlayerState()
        val before = listOf(10L, 20L, 30L)
        st.scrubTo(1, before)                          // on scan 20 at index 1
        val after = listOf(1L, 2L, 10L, 20L, 30L)      // backfill prepends two older frames, no player tick yet
        assertEquals("the raw index now points at an older scan", 2L, after[st.idx])
        assertEquals("what the screen asks the map for stays on scan 20", 20L, st.wanted(after, after))
        assertEquals("decode-ahead is the frame after 20", 30L, st.ahead(after, after, playing = true))
        assertEquals(3, st.idxNow(after))
        st.reset(); assertEquals("idle draws the newest", 30L, st.wanted(after, after))
        assertEquals("kept from r2: no shown scan, no hold", -1, Logic.Loop.holdScan(-1, 30L, after))
    }

    @Test fun playerParksWithoutResettingTheIndex() {
        assertTrue(Logic.Loop.playerPark(hasLoop = true, resumed = false))
        assertFalse(Logic.Loop.playerPark(hasLoop = true, resumed = true))
        assertFalse(Logic.Loop.playerPark(hasLoop = false, resumed = false))
        assertFalse("park is not idle: idle would set l2Idx = -1", Logic.Loop.playerIdle(hasLoop = true))
        val idx = 4
        val afterPause = if (Logic.Loop.playerIdle(true)) -1 else if (Logic.Loop.playerPark(true, false)) idx else idx + 1
        assertEquals("index kept while not resumed", 4, afterPause)
    }

    private fun opaque(f: RadarVm.L2Frame): Int { val l = f.lite!!; return l.decodeInto(IntArray(l.w * l.h)).count { (it ushr 24) != 0 } }

    @Test fun togglingClearAirRerendersDetailAndArchiveFrames() {
        val fb = feed(16, clearAirGates = true)
        val vm = RadarVm().also { it.heapMax = 268_000_000L
            it.liveFactory = { ic, tilt, log -> L2Live(ic, tilt, fb.fetch, fb.text, fb.range, clock = { now }, log = log) } }
        vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 14, true, null, showClearAir = false)
        assertTrue("14-frame loop loaded", idleUntil(120_000) { vm.l2Frames.size >= 14 && vm.l2Loading == null })
        val lite0 = vm.l2Frames.filter { it.isLite }
        val det0 = vm.l2Frames.filter { !it.isLite }
        assertTrue("default 14 has archive frames (DETAIL is 10): lite=${lite0.size} detail=${det0.size}", lite0.isNotEmpty() && det0.isNotEmpty())
        assertTrue("archive at /ca=0: ${lite0.map { it.sig }}", lite0.all { it.sig.contains("/ca=0") })
        assertTrue("detail at /ca=0", det0.all { it.sig.contains("/ca=0") })
        val px0 = lite0.associate { it.scan to opaque(it) }

        vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 14, true, null, showClearAir = true)
        assertTrue("toggled on: every frame at /ca=1", idleUntil(120_000) {
            vm.l2Loading == null && vm.l2Frames.size >= 14 &&
                vm.l2Frames.filter { it.isLite }.let { it.isNotEmpty() && it.all { f -> f.sig.contains("/ca=1") } } &&
                vm.l2Frames.filter { !it.isLite }.all { it.sig.contains("/ca=1") }
        })
        val lite1 = vm.l2Frames.filter { it.isLite }; val det1 = vm.l2Frames.filter { !it.isLite }
        assertTrue("archive updated to /ca=1: ${lite1.map { it.sig }}", lite1.isNotEmpty() && lite1.all { it.sig.contains("/ca=1") })
        assertTrue("detail updated to /ca=1", det1.isNotEmpty() && det1.all { it.sig.contains("/ca=1") })
        // Claude S8: the archive IMAGES change, not only their labels: the 10 dBZ gates are painted at ca=1
        val px1 = lite1.associate { it.scan to opaque(it) }
        val common = px0.keys.intersect(px1.keys)
        assertTrue("archive frames in both loops: $common", common.isNotEmpty())
        for (s in common) assertTrue("archive $s: ca=1 paints more pixels (${px1[s]}) than ca=0 (${px0[s]})", px1[s]!! > px0[s]!!)
        // Claude #15: pin floor boundaries directly (4.5 dBZ stays transparent at ca=1; 8, 10, 12, 14.5 dBZ flip opaque)
        val ref = L2.TABLES[L2.REF]
        assertEquals(0, L2.colorOf(ref, 4.5f, L2.floorFor(L2.REF, true)))
        for (dbz in listOf(8f, 10f, 12f, 14.5f)) {
            assertEquals("ca=0 hides $dbz", 0, L2.colorOf(ref, dbz, L2.floorFor(L2.REF, false)))
            assertNotEquals("ca=1 shows $dbz", 0, L2.colorOf(ref, dbz, L2.floorFor(L2.REF, true)))
        }

        vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 14, true, null, showClearAir = false)
        assertTrue("toggled off: every frame at /ca=0", idleUntil(120_000) {
            vm.l2Loading == null && vm.l2Frames.size >= 14 &&
                vm.l2Frames.filter { it.isLite }.let { it.isNotEmpty() && it.all { f -> f.sig.contains("/ca=0") } } &&
                vm.l2Frames.filter { !it.isLite }.all { it.sig.contains("/ca=0") }
        })
        vm.configureL2(false, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 14, true, null); idle()
    }

    @Test fun togglingClearAirOnVelDoesNotRerender() {
        val fb = feed(8)
        val vm = RadarVm().also { it.heapMax = 268_000_000L
            it.liveFactory = { ic, tilt, log -> L2Live(ic, tilt, fb.fetch, fb.text, fb.range, clock = { now }, log = log) } }
        vm.configureL2(true, "KTLX", 35.333, -97.278, L2.VEL, 0.5f, 7, true, null, showClearAir = false)
        assertTrue("VEL loop loaded", idleUntil(120_000) { vm.l2Frames.size >= 2 && vm.l2Loading == null })
        assertTrue("VEL signatures have no /ca=: ${vm.l2Frames.map { it.sig }}", vm.l2Frames.none { it.sig.contains("/ca=") })
        val restarts = vm.restarts; val passes = vm.renderPasses
        val sigs = vm.l2Frames.map { it.sig }
        // 0.7.5-r3 (Claude S5): configureL2 → restartL2 is synchronous, so the counter answers at once; no sleep
        vm.configureL2(true, "KTLX", 35.333, -97.278, L2.VEL, 0.5f, 7, true, null, showClearAir = true)
        assertEquals("VEL toggle is not a restart / re-render", restarts, vm.restarts)
        // Documentation-only checks (Claude r3 #6): configureL2 is synchronous, so `restarts` above does the real check.
        assertEquals("kept from r2: VEL toggle is not a re-render", passes, vm.renderPasses)
        assertEquals(sigs, vm.l2Frames.map { it.sig })
        vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 7, true, null, showClearAir = true)
        assertEquals("control: a product change does restart", restarts + 1, vm.restarts)
        vm.configureL2(false, "KTLX", 35.333, -97.278, L2.VEL, 0.5f, 7, true, null); idle()
    }
}
