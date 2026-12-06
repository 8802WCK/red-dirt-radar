package com.william.radar.nativeapp

import android.os.Looper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 0.7.5-r3 (Claude r2 S7): the clear-air setting is read ONCE per render pass, so a frame's label (/ca=) and its colour
 *  table always agree, even when the setting flips in the middle of a pass. Real RadarVm + L2Live on synthetic KTLX
 *  volumes that contain 10 dBZ gates (so the two floors really paint different pixels). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V075r3Test {
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private val now = java.time.Instant.parse("2026-11-23T08:00:00Z").toEpochMilli()
    private fun feed(count: Int): V036Test.FakeBuckets {
        val icao = "KTLX"; val step = 270_000L
        val fb = V036Test.FakeBuckets(icao)
        val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(java.time.ZoneOffset.UTC)
        val newestStart = now - 6 * 60_000L
        for (i in 0 until count) {
            val st = newestStart - i * step
            val recs = Synth.records(icao, Synth.nexradCuts(st), radials = 360, gates = 120,
                raw = { _, r, g -> when { g in 12 until 20 -> 75 /* 4.5 dBZ */; g in 20 until 26 -> 82 /* 8 dBZ */; g in 26 until 32 -> 86 /* 10 dBZ */; g in 32 until 36 -> 90 /* 12 dBZ */; g in 36 until 40 -> 95 /* 14.5 dBZ */; else -> 66 + 2 * (20 + (r + g) % 30) } })
            if (i == 0) { val ch = Synth.chunks(icao, st, recs); fb.vols[500] = fmt.format(java.time.Instant.ofEpochMilli(st)) to ch; fb.avail[500] = ch.size }
            else fb.archive[fb.archiveKey(fmt.format(java.time.Instant.ofEpochMilli(st)))] = Synth.file(icao, st, recs)
        }
        return fb
    }

    /** Flips `clearAir` just before the 2nd draw of [flipKind] ("lite" = archive frames, "detail" = half/full frames).
     *  Every draw is grouped by its label (sig + kind): one label must always mean one picture, and ca=1 must paint
     *  more than ca=0 (the 10 dBZ ring). Reverting the per-pass snapshot in renderLite or renderFrame fails this. */
    private fun flipMidPass(flipKind: String) {
        val fb = feed(16)
        val vm = RadarVm().also { it.heapMax = 268_000_000L
            it.liveFactory = { ic, tilt, log -> L2Live(ic, tilt, fb.fetch, fb.text, fb.range, clock = { now }, log = log) } }
        val draws = java.util.Collections.synchronizedList(ArrayList<Triple<String, String, Int>>())
        val seen = java.util.concurrent.atomic.AtomicInteger()
        vm.drawnHook = { sig, kind, opaque -> draws += Triple(sig, kind, opaque) }
        // the race: the setting changes while a pass is between its signature and its colour table
        vm.beforeDraw = { kind -> if ((kind == "lite") == (flipKind == "lite") && seen.incrementAndGet() == 2) vm.clearAir = true }
        try {
            vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 14, true, null, showClearAir = false)
            fun has(kind: String, ca: Int) = synchronized(draws) { draws.any { it.second == kind && it.first.contains("/ca=$ca") } }
            // a bare clearAir write (no configureL2) does not invalidate archive frames already drawn, so after a detail-pass
            // flip only detail frames are redrawn at ca=1; the lite flip lands while archive frames are still being drawn
            val kinds = if (flipKind == "lite") listOf("lite", "half") else listOf("half")
            assertTrue("drawn at both settings: $kinds", TestIdle.until(240_000, tick = { idle() }) {
                kinds.all { has(it, 0) && has(it, 1) } })
            assertTrue("the flip happened inside a pass", seen.get() >= 2)
            val all = synchronized(draws) { draws.toList() }
            val groups = all.groupBy { it.first + " | " + it.second }
            for ((k, g) in groups) assertEquals("one label, one picture: $k drew ${g.map { it.third }.distinct()} opaque pixels", 1, g.map { it.third }.distinct().size)
            for (kind in kinds) {
                val o0 = all.first { it.second == kind && it.first.contains("/ca=0") }.third
                val o1 = all.first { it.second == kind && it.first.contains("/ca=1") }.third
                assertTrue("$kind: ca=1 paints the 10 dBZ gates ($o1) that ca=0 hides ($o0)", o1 > o0)
            }
        } finally { vm.drawnHook = null; vm.beforeDraw = null
            vm.configureL2(false, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 14, true, null); idle() }
    }

    @Test fun s7AFlipMidPassNeverPaintsAFrameWithTheOtherFloor() = flipMidPass("lite")
    @Test fun s7AFlipMidDetailPassNeverPaintsAFrameWithTheOtherFloor() = flipMidPass("detail")
}
