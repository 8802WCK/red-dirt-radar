package com.william.radar.nativeapp

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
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

/** 0.8.0-beta A1 / A2 through the app's poll loop (RadarVm), A3 through the background poll (AlertBg). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V080bVmTest {
    private fun idleUntil(ms: Long, done: () -> Boolean) = TestIdle.until(ms, tick = { shadowOf(Looper.getMainLooper()).idle() }, done = done)
    private val fmt = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(ZoneOffset.UTC)
    private val now = Instant.parse("2026-12-04T19:50:00Z").toEpochMilli()
    private fun feed(arch: Int): V036Test.FakeBuckets {
        val fb = V036Test.FakeBuckets("KTLX")
        for (i in 0..arch + 1) {
            val st = now - 60_000L - i * 300_000L; val name = fmt.format(Instant.ofEpochMilli(st))
            val cuts = Synth.nexradCuts(st, 240_000L); val recs = Synth.records("KTLX", cuts, vcp = if (i <= 1) cuts.map { it.el } else null)
            if (i <= 1) { val ch = Synth.chunks("KTLX", st, recs); fb.vols[500 - i] = name to ch; fb.avail[500 - i] = ch.size }
            else fb.archive[fb.archiveKey(name)] = Synth.file("KTLX", st, recs)
        }
        return fb
    }
    @Test fun theAppPullsPrevBesideTheBackfillAndLogsTheFirstFrameParts() {
        val fb = feed(6); var made: L2Live? = null
        val vm = RadarVm().also { it.liveFactory = { ic, t, log -> L2Live(ic, t, fb.fetch, fb.text, fb.range, clock = { now }, log = log).also { l -> made = l } } }
        try {
            vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 6, true, null)
            assertTrue("loop complete: ${vm.log.timing()}", idleUntil(60_000) { vm.log.timing().any { "⏱ loop complete" in it } })
            assertTrue("A2 breakdown after the first live frame: ${vm.log.timing()}", vm.log.timing().any { "⏱ first frame parts: fetch rest" in it && "decode" in it && "mask" in it })
            assertEquals("A1: prev taken beside the backfill pass", 1, made!!.prevBeside)
            assertTrue("⏱ prev line says beside: ${vm.log.timing()}", vm.log.timing().any { "⏱ prev pulled" in it && "beside the backfill" in it })
        } finally { vm.configureL2(false, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 6, true, null); shadowOf(Looper.getMainLooper()).idle() }
    }
    @Test fun aBackgroundPollWithNothingToCheckIsRecorded() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val p = Prefs.get(ctx); p.edit().clear().putBoolean("placesSeeded080", true).putString("places", "[]").commit()
        AlertBg.poll(ctx)
        assertTrue("attempt time written", Prefs.lastTryAt(p) > 0L)
        assertEquals("skipped: no location and no saved place", Prefs.lastTryNote(p))
        assertEquals("lastPoll stays 'never' (NWS not asked)", 0L, Prefs.lastPollAt(p))
    }
}
