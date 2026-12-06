package com.william.radar.nativeapp

import android.os.Looper
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 0.7.15 (A): a restart that changes nothing the saved loop was drawn with keeps it on screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w448dp-h997dp-xxhdpi")
class V0715AndroidTest {
    @get:Rule val tmp = TemporaryFolder()
    @After fun reset() { LoopSnap.resetForTests() }
    private fun idleUntil(ms: Long, done: () -> Boolean) = TestIdle.until(ms, tick = { shadowOf(Looper.getMainLooper()).idle() }, done = done)
    @Test fun savedLoopSurvivesARestartWithTheSameDrawingSettings() {
        val d = tmp.newFolder(); LoopSnap.init(d)
        val now = System.currentTimeMillis(); var calls = 0
        val vm = RadarVm().also { it.liveFactory = { ic, t, log -> L2Live(ic, t, { calls++; throw java.io.IOException("offline") },
            { calls++; throw java.io.IOException("offline") }, { _, _, _ -> calls++; throw java.io.IOException("offline") }, log = log) } }
        vm.configureL2(false, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 21, true, null); shadowOf(Looper.getMainLooper()).idle()
        val px = IntArray(64 * 64) { if (it % 5 == 0) 0xFF33CC33.toInt() else 0 }
        val scans = (11 downTo 0).map { now - 120_000L - it * 270_000L }
        assertTrue(LoopSnap.write(d, LoopSnap.Snap(LoopSnap.key("KTLX", L2.REF, 0.5f), vm.snapSig(L2.REF, 0.5f), 35.333, -97.278, now,
            scans.map { LoopSnap.Frame(it, 0.48f, 0.5f, 1, 26.5f, 212, 460.0, LiteImage.encode(px, 64, 64)) })))
        vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 21, true, null)
        assertTrue("saved loop on screen", idleUntil(20_000) { vm.l2Frames.size == 12 })
        assertTrue("feed started (offline)", idleUntil(20_000) { calls > 0 }); shadowOf(Looper.getMainLooper()).idle()
        // the smooth-render decision settling (MainActivity smoothAsk) restarts the feed; the saved loop is not drawn with it
        val r0 = vm.restarts
        vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 21, true, null, smooth = true)
        // r2 (Claude test gap): the restart is asserted to have happened (r1 ignored this wait's result)
        assertEquals("the smooth change restarted the feed", r0 + 1, vm.restarts)
        val c0 = calls; assertTrue("the restarted feed polled", idleUntil(20_000) { calls > c0 }); shadowOf(Looper.getMainLooper()).idle()
        assertEquals("saved loop still shown after the restart", 12, vm.l2Frames.count { it.id.startsWith("snap/") })
        assertNotNull(vm.l2FromSnap)
        vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.9f, 21, true, null, smooth = true); shadowOf(Looper.getMainLooper()).idle()
        assertTrue("another tilt drops it", vm.l2Frames.none { it.id.startsWith("snap/") }); assertNull(vm.l2FromSnap)
        vm.configureL2(false, "KTLX", 35.333, -97.278, L2.REF, 0.9f, 21, true, null); shadowOf(Looper.getMainLooper()).idle()
    }
}
