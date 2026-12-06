package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

class V079Test {
    @Test fun versionIs079() {
        assertTrue(BuildConfig.VERSION_CODE >= 39)
        assertTrue(Ver.atLeast(BuildConfig.VERSION_NAME, "0.7.9"))
        assertEquals(Int.MAX_VALUE, RadarVm().fastStartMinFrames)
    }

    /** video-1201.mp4 root cause 1: when a radar is stale by ~2.5 h (e.g. newest scan 8:36 AM CT while wall clock
     *  is 11:03 AM CT), backfill must anchor its S3 listing lookback to min(now, oldestLiveMs), not wall-clock now,
     *  or a 14-frame loop gets truncated to ~6 frames. */
    @Test fun staleRadarBackfillReachesFull14Frames() = runBlocking {
        val fmt = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(ZoneOffset.UTC)
        val newestScanMs = Instant.parse("2026-12-01T14:36:00Z").toEpochMilli() // 8:36 AM CT
        val wallClockMs = Instant.parse("2026-12-01T17:03:00Z").toEpochMilli()  // 11:03 AM CT (~147 min stale)
        val stepMs = 7 * 60_000L
        val base = newestScanMs - 15 * stepMs
        val fb = V036Test.FakeBuckets("KTLX")
        for (i in 0..15) {
            val st = base + i * stepMs
            val name = fmt.format(Instant.ofEpochMilli(st))
            val recs = Synth.records("KTLX", Synth.nexradCuts(st, 360_000L))
            if (i < 15) fb.archive[fb.archiveKey(name)] = Synth.file("KTLX", st, recs)
            else {
                fb.vols[100] = name to Synth.chunks("KTLX", st, recs)
                fb.avail[100] = recs.size
            }
        }
        val lv = L2Live("KTLX", 0.5f, fb.fetch, fb.text, fb.range, clock = { wallClockMs })
        lv.step()
        repeat(2) {
            val step = Logic.Loop.stepFor(lv.frames(L2.REF).map { it.third.t1 }, Logic.Loop.STEP_MS)
            val span = Logic.Loop.backfillSpan(14, step)
            lv.loopSpanMs = span + step
            lv.backfill(13, spanMs = span, detailVols = LoopTiers.DETAIL - 1)
        }
        val frames = lv.frames(L2.REF)
        assertTrue("stale radar backfill must still recover all 14 frames, got ${frames.size}", frames.size >= 14)
    }

    /** video-1201.mp4 root cause 2: when LightData caps loopLoad to 6 (LOOP_CAP), frameCountBarBtn must show "6f ▾"
     *  matching loopLoad rather than "14f ▾", and LoopPlayerState must step through all 6 loaded frames in order. */
    @Test fun frameCountButtonReflectsLightDataCapAndPlayerStepsAll6FramesInOrder() {
        val lightCap = LightData.Decision(active = true, capLoop = true, reason = "weak connection")
        val loopLoad = LoopLen.forSite(LoopLen.forData(14, lightCap), tdwr = false)
        assertEquals(LightData.LOOP_CAP, loopLoad)
        val btn = frameCountBarBtn(loopLoad, {}, tdwr = false) {}
        assertEquals("${LightData.LOOP_CAP}f ▾", btn.text)
        assertEquals("Loop frame count: ${LightData.LOOP_CAP} frames", btn.desc)

        val scans = (0 until loopLoad).map { i -> 1_700_000_000_000L + i * 7 * 60_000L }
        val st = LoopPlayerState()
        val visited = (0 until loopLoad * 2).map { step -> st.tick(scans, first = step == 0) }
        assertEquals(listOf(5, 0, 1, 2, 3, 4, 5, 0, 1, 2, 3, 4), visited)
    }
}
