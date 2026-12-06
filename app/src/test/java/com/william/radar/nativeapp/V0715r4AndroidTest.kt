package com.william.radar.nativeapp

import android.os.Looper
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 0.7.15 r4: save back-off reset on a restart, Deflater guard after onCleared. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w448dp-h997dp-xxhdpi")
class V0715r4AndroidTest {
    @Test fun aRestartResetsTheSaveBackOff() {
        val vm = RadarVm().also { it.liveFactory = { ic, t, log -> L2Live(ic, t, { throw java.io.IOException("offline") },
            { throw java.io.IOException("offline") }, { _, _, _ -> throw java.io.IOException("offline") }, log = log) } }
        try {
            vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 21, true, null); shadowOf(Looper.getMainLooper()).idle()
            vm.snapFailAt = System.currentTimeMillis()
            val r0 = vm.restarts
            vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 21, true, null, smooth = true)
            assertEquals("the smooth change restarted the feed", r0 + 1, vm.restarts)
            assertTrue("the back-off of the old load is gone: ${vm.snapFailAt}", vm.snapFailAt < 0)
        } finally { vm.configureL2(false, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 21, true, null); shadowOf(Looper.getMainLooper()).idle() }
    }
    /** r4 (Claude r3): an old job mid-render must not log a milestone for the new load; the ⏱ list is cleared and re-armed under l2Lock. */
    @Test fun aRestartHoldsTheMilestonesOffUntilTheNewJobHoldsTheLock() {
        val vm = RadarVm().also { it.liveFactory = { ic, t, log -> L2Live(ic, t, { throw java.io.IOException("offline") },
            { throw java.io.IOException("offline") }, { _, _, _ -> throw java.io.IOException("offline") }, log = log) } }
        try {
            vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 21, true, null); shadowOf(Looper.getMainLooper()).idle()
            // stands in for the old job in the middle of a render; taken on another thread (the live job may be waiting on the main
            // looper while it holds l2Lock, so blocking the test's main thread here deadlocks); bounded wait
            val got = java.util.concurrent.CountDownLatch(1)
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch { vm.l2Lock.lock(); got.countDown() }
            val tl = System.currentTimeMillis(); while (got.count > 0L && System.currentTimeMillis() - tl < 30_000) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
            assertEquals("l2Lock taken", 0L, got.count)
            var locked = true
            try {
                vm.log.add("⏱ old load milestone"); val r0 = vm.restarts
                vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 21, true, null, smooth = true)
                assertEquals(r0 + 1, vm.restarts)
                assertTrue("both milestones are held off (so the old job logs nothing for the new load)", vm.msFirst && vm.msPlayable)
                assertTrue("the old list is still there until the new job holds the lock", vm.log.timing().any { "old load milestone" in it })
                vm.l2Lock.unlock(); locked = false
                val t0 = System.currentTimeMillis()
                while (System.currentTimeMillis() - t0 < 20_000 && vm.log.timing().any { "old load milestone" in it }) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
                assertTrue("the new job cleared the list", vm.log.timing().none { "old load milestone" in it })
                assertTrue("and re-armed both milestones", !vm.msFirst && !vm.msPlayable)
            } finally { if (locked) vm.l2Lock.unlock() }
        } finally { vm.configureL2(false, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 21, true, null); shadowOf(Looper.getMainLooper()).idle() }
    }
    @Test fun noDeflaterIsMadeOrKeptAfterOnCleared() {
        val vm = RadarVm(); var d: java.util.zip.Deflater? = null
        assertEquals(1, vm.withSnapDeflater { d = it; 1 }); assertNotNull(d)
        vm.onCleared()
        try { d!!.totalIn; fail("the Deflater was not ended by onCleared") } catch (e: NullPointerException) { }
        assertNull("no new Deflater after onCleared", vm.withSnapDeflater { fail("block must not run"); 2 })
    }
}
