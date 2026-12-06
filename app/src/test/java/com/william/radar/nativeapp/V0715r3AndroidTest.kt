package com.william.radar.nativeapp

import android.os.Looper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** 0.7.15 r3: first frame before the archive listing; a restart starts its own ⏱ list; snapshot signature check. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w448dp-h997dp-xxhdpi")
class V0715r3AndroidTest {
    private fun idleUntil(ms: Long, done: () -> Boolean) = TestIdle.until(ms, tick = { shadowOf(Looper.getMainLooper()).idle() }, done = done)
    private fun ms(st: String) = java.text.SimpleDateFormat("yyyyMMdd_HHmmss").apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.parse(st)!!.time
    @Test fun theFirstLiveFrameIsDrawnWhileTheArchiveListingIsStillHeld() {
        val d = File(Fix.L2, "v036/chunks_KTLX_40"); Fix.require("KTLX chunks 40", d.isDirectory)
        val fb = V036Test.FakeBuckets("KTLX"); val fs = d.listFiles()!!.sortedBy { it.name }; val st = fs[0].name.substring(0, 15).replace('-', '_')
        fb.vols[40] = st to fs.map { it.readBytes() }; fb.avail[40] = fs.size
        val held = CompletableDeferred<Unit>(); val listingAsked = CompletableDeferred<Unit>()
        val text: suspend (String) -> String = { u -> if (u.startsWith(L2Live.ARCHIVE)) { listingAsked.complete(Unit); kotlinx.coroutines.withTimeoutOrNull(60_000) { held.await() } }; fb.text(u) }
        val vm = RadarVm().also { it.liveFactory = { ic, t, log -> L2Live(ic, t, fb.fetch, text, fb.range, clock = { ms(st) + 240_000L }, log = log) } }
        try {
            vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 21, true, null)
            assertTrue("the archive listing was asked for", idleUntil(30_000) { listingAsked.isCompleted })
            assertTrue("⏱ first live frame logged while the listing is held: ${vm.log.timing()}", idleUntil(30_000) { vm.log.timing().any { "⏱ first live frame" in it } })
            assertFalse(held.isCompleted)
            held.complete(Unit)
            // r3 (Claude #2): a same-site restart starts a new ⏱ list
            val r0 = vm.restarts; vm.log.add("⏱ marker of the old load")
            vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 21, true, null, smooth = true)
            assertEquals(r0 + 1, vm.restarts)
            // r4 (Claude r3): the new job clears the ⏱ list under l2Lock (not synchronously in restartL2), so the assert waits for the marker to
            // go and for the restarted load's own first frame, then checks the old load's lines are not still there (r3: `none { first live frame }` right after the restart)
            assertTrue("the restarted load logs its own and the old list is gone: ${vm.log.timing()}", idleUntil(30_000) { vm.log.timing().none { "marker of the old load" in it } && vm.log.timing().any { "⏱ first live frame" in it } })
            assertEquals("one load start, one first frame (the old load's lines are gone): ${vm.log.timing()}", 1 to 1, vm.log.timing().count { "⏱ load start" in it } to vm.log.timing().count { "⏱ first live frame" in it })
        } finally { held.complete(Unit); vm.configureL2(false, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 21, true, null); shadowOf(Looper.getMainLooper()).idle() }
    }
    /** Claude #4: a frame drawn with other clear-air / non-weather / filter settings is not saved under this signature. */
    @Test fun aFrameDrawnWithOtherSettingsIsNotSaved() {
        val vm = RadarVm(); val sig = "0/0.5/21/x/f=true/ca=1/nw=0/e=soft"
        assertFalse(vm.sigDisagrees(sig, ca = true, nw = false, flt = true))
        assertTrue("clear air", vm.sigDisagrees(sig, ca = false, nw = false, flt = true))
        assertTrue("non-weather", vm.sigDisagrees(sig, ca = true, nw = true, flt = true))
        assertTrue("filter", vm.sigDisagrees(sig, ca = true, nw = false, flt = false))
        assertFalse("a VEL signature has no ca / nw", vm.sigDisagrees("2/0.5/x/f=true/e=soft", ca = true, nw = true, flt = true))
    }
}
