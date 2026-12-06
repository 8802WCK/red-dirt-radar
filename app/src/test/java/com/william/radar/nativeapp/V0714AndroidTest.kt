package com.william.radar.nativeapp

import android.os.Looper
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertTextEquals
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w448dp-h997dp-xxhdpi")
class V0714AndroidTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()
    @After fun reset() { LoopSnap.resetForTests() }
    private fun idleUntil(ms: Long, done: () -> Boolean) = TestIdle.until(ms, tick = { shadowOf(Looper.getMainLooper()).idle() }, done = done)

    /** item 8: the Frames menu says why and offers Load all. */
    @Test fun framesMenuShowsReasonAndLoadAll() {
        var all = false
        rule.setContent { LoopCountMenu(true, {}, 21, false, "Light data (Data Saver is on): loading 6 of 21 frames", { all = true }) {} }
        rule.onNodeWithTag(TAG_LOOP_CAP_NOTE, useUnmergedTree = true).assertTextEquals("Light data (Data Saver is on): loading 6 of 21 frames")
        rule.onNodeWithTag(TAG_LOAD_ALL).performClick()
        assertTrue(all)
    }

    /** item 1: cold launch, no network at all: last session's loop is on screen, marked saved; a product switch drops it. */
    @Test fun coldLaunchShowsSavedLoopWithZeroNetwork() {
        val d = tmp.newFolder(); LoopSnap.init(d)
        val now = System.currentTimeMillis()
        var calls = 0
        val vm = RadarVm().also { it.liveFactory = { ic, t, log -> L2Live(ic, t, { calls++; throw java.io.IOException("offline") },
            { calls++; throw java.io.IOException("offline") }, { _, _, _ -> calls++; throw java.io.IOException("offline") }, log = log) } }
        vm.configureL2(false, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 21, true, null); shadowOf(Looper.getMainLooper()).idle()
        val px = IntArray(64 * 64) { if (it % 5 == 0) 0xFF33CC33.toInt() else 0 }
        val scans = (11 downTo 0).map { now - 120_000L - it * 270_000L } + listOf(now - 9 * 3_600_000L)   // + one stale frame
        assertTrue(LoopSnap.write(d, LoopSnap.Snap(LoopSnap.key("KTLX", L2.REF, 0.5f), vm.snapSig(L2.REF, 0.5f), 35.333, -97.278, now,
            scans.sorted().map { LoopSnap.Frame(it, 0.48f, 0.5f, 1, 26.5f, 212, 460.0, LiteImage.encode(px, 64, 64)) })))
        vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 21, true, null)
        assertTrue("saved loop on screen", idleUntil(20_000) { vm.l2Frames.size == 12 })
        assertTrue(vm.l2Frames.all { it.isLite && it.id.startsWith("snap/") })
        assertTrue("stale frame dropped", vm.l2Frames.none { it.scan < now - 3_600_000L })
        assertEquals("marked as saved, newest scan", scans.maxOf { it.takeIf { s -> s > now - 3_600_000L } ?: 0L }, vm.l2FromSnap)
        assertTrue("it was offline", idleUntil(20_000) { calls > 0 }); shadowOf(Looper.getMainLooper()).idle()
        assertEquals("still shown while offline", 12, vm.l2Frames.size)
        vm.configureL2(true, "KTLX", 35.333, -97.278, L2.VEL, 0.5f, 21, true, null); shadowOf(Looper.getMainLooper()).idle()
        assertTrue("product switch: no REF saved frame on a VEL loop", vm.l2Frames.none { it.id.startsWith("snap/") }); assertNull(vm.l2FromSnap)
        vm.configureL2(false, "KTLX", 35.333, -97.278, L2.VEL, 0.5f, 21, true, null); shadowOf(Looper.getMainLooper()).idle()
    }
}
