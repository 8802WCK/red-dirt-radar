package com.william.radar.nativeapp

import android.os.Looper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V080Test {
    private val fmt = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(ZoneOffset.UTC)
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test fun versionIs080() {
        assertTrue(BuildConfig.VERSION_CODE >= 40)
        assertTrue(Ver.atLeast(BuildConfig.VERSION_NAME, "0.7.10"))
        assertEquals(Int.MAX_VALUE, RadarVm().fastStartMinFrames)
    }

    /** When all 21 scans exist within the loop window on a fresh radar, RadarVm loads all 21 in chronological order
     *  and frameCountBarBtn displays "21f ▾" (no false shortage note). */
    @Test fun full21FrameLoopLoadsAll21InOrderWhenAvailable() {
        val now = Instant.parse("2026-12-01T17:42:00Z").toEpochMilli()
        val step = 7 * 60_000L
        val fb = V036Test.FakeBuckets("KTLX")
        for (i in 0 until 24) {
            val st = now - 3 * 60_000L - i * step
            val name = fmt.format(Instant.ofEpochMilli(st))
            val recs = Synth.records("KTLX", Synth.nexradCuts(st, 360_000L))
            if (i == 0) {
                val ch = Synth.chunks("KTLX", st, recs)
                fb.vols[500] = name to ch
                fb.avail[500] = ch.size
            } else {
                fb.archive[fb.archiveKey(name)] = Synth.file("KTLX", st, recs)
            }
        }
        val vm = RadarVm().also {
            it.heapMax = 268_000_000L
            it.liveFactory = { ic, tilt, log -> L2Live(ic, tilt, fb.fetch, fb.text, fb.range, clock = { now }, log = log) }
        }
        try {
            vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 21, true, null, hideNonWeather = false)
            val ok = TestIdle.until(120_000, sleepMs = 15, tick = { idle() }) { vm.l2Frames.size >= 21 && vm.l2Loading == null }
            assertTrue("21-frame loop loaded all 21 frames (got ${vm.l2Frames.size})", ok)
            val scans = vm.l2Frames.map { it.scan }
            assertTrue("frames strictly chronological", scans.zipWithNext().all { (a, b) -> a < b })
            val btn = frameCountBarBtn(21, {}, tdwr = false, loaded = vm.l2Frames.size) {}
            assertEquals("21f ▾", btn.text)
            assertNull(Logic.Loop.availableNote(vm.l2Frames.size, 21))
        } finally {
            vm.configureL2(false, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 21, true, null); idle()
        }
    }

    /** Reproduces video-1201b.mp4 (KTLX Dec 1, 2026 11:42 AM CT): KTLX had a 2h36m outage (14:42Z -> 17:18Z) and only
     *  4 scans existed in the 21-frame window (11:19, 11:26, 11:33, 11:40 AM CT).
     *  Only those 4 post-outage scans load (pre-outage 8:42 AM frames do not sneak in), the button shows "4/21f ▾"
     *  instead of a misleading "21f ▾", and availableNote explains why only 4 of 21 scans are present. */
    @Test fun outageRecoveringKtlxShowsHonestCountAndNote() {
        val now = Instant.parse("2026-12-01T17:42:00Z").toEpochMilli() // 11:42 AM CT
        val fb = V036Test.FakeBuckets("KTLX")
        val preOutage = listOf("2026-12-01T14:21:18Z", "2026-12-01T14:28:22Z", "2026-12-01T14:35:15Z", "2026-12-01T14:42:12Z")
        for (iso in preOutage) {
            val st = Instant.parse(iso).toEpochMilli()
            val recs = Synth.records("KTLX", Synth.nexradCuts(st, 360_000L))
            fb.archive[fb.archiveKey(fmt.format(Instant.ofEpochMilli(st)))] = Synth.file("KTLX", st, recs)
        }
        val postArchive = listOf("2026-12-01T17:17:59Z", "2026-12-01T17:24:50Z")
        for (iso in postArchive) {
            val st = Instant.parse(iso).toEpochMilli()
            val recs = Synth.records("KTLX", Synth.nexradCuts(st, 360_000L))
            fb.archive[fb.archiveKey(fmt.format(Instant.ofEpochMilli(st)))] = Synth.file("KTLX", st, recs)
        }
        val prevSt = Instant.parse("2026-12-01T17:31:49Z").toEpochMilli()
        val curSt = Instant.parse("2026-12-01T17:38:50Z").toEpochMilli()
        val prevCh = Synth.chunks("KTLX", prevSt, Synth.records("KTLX", Synth.nexradCuts(prevSt, 360_000L)))
        val curCh = Synth.chunks("KTLX", curSt, Synth.records("KTLX", Synth.nexradCuts(curSt, 360_000L)))
        fb.vols[500] = fmt.format(Instant.ofEpochMilli(prevSt)) to prevCh; fb.avail[500] = prevCh.size
        fb.vols[501] = fmt.format(Instant.ofEpochMilli(curSt)) to curCh; fb.avail[501] = curCh.size

        val vm = RadarVm().also {
            it.heapMax = 268_000_000L
            it.liveFactory = { ic, tilt, log -> L2Live(ic, tilt, fb.fetch, fb.text, fb.range, clock = { now }, log = log) }
        }
        try {
            vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 21, true, null, hideNonWeather = false)
            val ok = TestIdle.until(120_000, sleepMs = 15, tick = { idle() }) { vm.l2Frames.size == 4 && vm.l2Loading == null }
            assertTrue("4 post-outage frames settled (got ${vm.l2Frames.size})", ok)
            val scans = vm.l2Frames.map { it.scan }
            assertTrue("chronological", scans.zipWithNext().all { (a, b) -> a < b })

            val btn = frameCountBarBtn(21, {}, tdwr = false, loaded = vm.l2Frames.size) {}
            assertEquals("4f ▾", btn.text)
            assertEquals("Loop frame count: 4 of 21 frames loaded", btn.desc)
            val note = Logic.Loop.availableNote(vm.l2Frames.size, 21)
            assertNotNull(note)
            assertTrue("note mentions 4 of 21", note!!.contains("4 of 21"))

            // Stepping stays strictly in order across all 4 frames
            val st = LoopPlayerState()
            val visited = (0 until 8).map { k -> st.tick(scans, first = k == 0) }
            assertEquals(listOf(3, 0, 1, 2, 3, 0, 1, 2), visited)
        } finally {
            vm.configureL2(false, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 21, true, null); idle()
        }
    }

    /** Guardrail: when lookback crosses UTC midnight (from.toLocalDate() < now.toLocalDate()), back==0 listing for today
     *  must not attach yesterday's timestamp in start-after. */
    @Test fun backfillAcrossUtcMidnightOmitsStaleStartAfterOnTodayPrefix() = runBlocking {
        val now = Instant.parse("2026-12-02T01:00:00Z").toEpochMilli() // 7:00 PM CT
        val step = 7 * 60_000L
        val fb = V036Test.FakeBuckets("KTLX")
        for (i in 0 until 22) {
            val st = now - 2 * 60_000L - i * step
            val name = fmt.format(Instant.ofEpochMilli(st))
            val recs = Synth.records("KTLX", Synth.nexradCuts(st, 360_000L))
            if (i == 0) {
                val ch = Synth.chunks("KTLX", st, recs)
                fb.vols[600] = name to ch; fb.avail[600] = ch.size
            } else {
                fb.archive[fb.archiveKey(name)] = Synth.file("KTLX", st, recs)
            }
        }
        val urls = ArrayList<String>()
        val wrappedText: suspend (String) -> String = { u -> urls += u; fb.text(u) }
        val lv = L2Live("KTLX", 0.5f, fb.fetch, wrappedText, fb.range, clock = { now })
        lv.step()
        repeat(2) {
            val grid = Logic.Loop.stepFor(lv.frames(L2.REF).map { it.third.t1 }, Logic.Loop.STEP_MS)
            val span = Logic.Loop.backfillSpan(21, grid)
            lv.loopSpanMs = span + grid
            lv.backfill(20, spanMs = span, detailVols = LoopTiers.DETAIL - 1)
        }
        val todayQuery = urls.firstOrNull { it.contains("prefix=2026/12/02/KTLX/") }
        assertNotNull("queried today prefix", todayQuery)
        assertFalse("today query must not carry yesterday start-after: $todayQuery", todayQuery!!.contains("start-after="))
        assertTrue("recovered >= 21 frames across UTC midnight (got ${lv.frames(L2.REF).size})", lv.frames(L2.REF).size >= 21)
    }
}
