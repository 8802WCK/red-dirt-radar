package com.william.radar.nativeapp

import android.os.Looper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import kotlin.concurrent.thread

/** v0.6.0 beta through the real RadarVm on the recorded Nov 3 TOKC tgftp loop: the cold-start re-render while the
 *  poll still holds the lock (pendingAgain), soft edges and their Classic fallback, Windy on/off through the VM and its
 *  budget, the cross-section job with its volume reuse, and the beta preference defaults. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V060AndroidTest {
    private fun idleUntil(timeoutMs: Long, done: () -> Boolean): Boolean =
        TestIdle.until(timeoutMs, tick = { shadowOf(Looper.getMainLooper()).idle() }, done = done)
    private fun replayVm(): RadarVm {
        val dir = File(Fix.L2, "v037/tgftp"); Fix.require("TOKC tgftp Nov 3 2026 (v037)", dir.isDirectory)
        val files = dir.listFiles()!!.filter { it.name.endsWith(".bz2") }.sortedBy { it.name }
        val bytes = files.associate { it.name to it.readBytes() }
        val now = V0362Replay.ms(files.last().name.removePrefix("TOKC_").removeSuffix(".bz2")) + 8 * 60_000L
        return RadarVm().also { vm -> vm.liveFactory = { icao, tilt, log ->
            L2Live(icao, tilt, { throw HttpError(404) }, { _ -> bytes.entries.joinToString("\n") { "${it.value.size} ${it.key}" } },
                { u, a, b -> val f = bytes[u.substringAfterLast('/')] ?: throw HttpError(404)
                    if (a >= f.size) ByteArray(0) to a else f.copyOfRange(a.toInt(), minOf(f.size.toLong(), b + 1).toInt()) to f.size.toLong() },
                clock = { now }, log = log) } }
    }
    private val N = 4
    private fun configure(vm: RadarVm, prod: Int, smooth: Boolean, soft: Boolean = false) =
        vm.configureL2(true, "TOKC", 35.276, -97.510, prod, 0.5f, N, true, null, Logic.Loop.STEP_MS, Logic.TDWR_SCANS_LONG, spikeFilter = true, smooth = smooth, softEdges = soft)
    private fun published(vm: RadarVm, ok: (RadarVm.L2Frame) -> Boolean) = idleUntil(120_000) {
        vm.l2Frames.size >= N && vm.l2Loading == null && vm.l2Frames.all(ok) }
    private fun stop(vm: RadarVm) { vm.configureL2(false, "TOKC", 35.276, -97.510, L2.REF, 0.5f, N, true, null); shadowOf(Looper.getMainLooper()).idle() }

    private fun countingClassic(vm: RadarVm): java.util.concurrent.atomic.AtomicInteger {
        val n = java.util.concurrent.atomic.AtomicInteger()
        vm.renderer = object : RadarRenderer {
            override val name = "CPU"; override val ownsTextures = false
            override suspend fun draw(tiles: List<L2.Tile>, c: Cut, m: Int, lat: Double, lon: Double, lut: IntArray, ai: IntArray, filter: Boolean) {
                n.incrementAndGet(); CpuRenderer.draw(tiles, c, m, lat, lon, lut, ai, filter) }
        }
        return n
    }

    @Test fun releasedFramesRedrawnByTheRunningPassNotAfterTheLock() {
        val vm = replayVm(); val draws = countingClassic(vm)
        try {
            configure(vm, L2.REF, smooth = false)
            assertTrue("loop published (${vm.l2Frames.size}, '${vm.l2Status}')", published(vm) { true })
            // the map uploaded every frame (bitmaps dropped), then a new map asks for all of them again …
            val before = vm.l2Frames.toList(); before.forEach { it.release() }
            // … while the poll is in the middle of the initial backfill (it holds l2Lock for minutes on a slow network)
            assertTrue("test holds the lock (the poll may be mid-pass)", idleUntil(60_000) { vm.l2Lock.tryLock() })
            try {
                val atLock = vm.uploadAtLock.get()
                vm.onL2Uploaded(emptyList(), before.map { it.key })
                // 0.7.5-r3: a completion signal (the job has reached the lock we hold) instead of a 300 ms sleep
                assertTrue("the upload job reached the lock", idleUntil(60_000) { vm.uploadAtLock.get() > atLock }); shadowOf(Looper.getMainLooper()).idle()
                assertTrue("the upload job waits for the lock", vm.l2Frames.all { it.released })
                // the backfill's own per-file pass (renderLoop from onFile) runs inside the lock and must re-draw them now
                val t = thread { runBlocking { vm.renderPassLocked() } }
                assertTrue("re-drawn by the running pass", idleUntil(60_000) { !t.isAlive && vm.l2Frames.size == before.size && vm.l2Frames.none { it.released } })
                assertTrue("new frame objects (new map keys)", vm.l2Frames.map { it.key }.intersect(before.map { it.key }.toSet()).isEmpty())
                assertEquals(before.map { it.scan }, vm.l2Frames.map { it.scan })
                // the flag is consumed: a second pass keeps the fresh frames
                val keys = vm.l2Frames.map { it.key }
                val t2 = thread { runBlocking { vm.renderPassLocked() } }; t2.join(60_000); shadowOf(Looper.getMainLooper()).idle()
                assertEquals(keys, vm.l2Frames.map { it.key })
                // r2 (Claude #4): the map uploads the re-drawn frames and drops their bitmaps again; when the lock is
                // released the waiting upload job must NOT draw and upload the whole loop a second time
                vm.l2Frames.forEach { it.release() }
            } finally { vm.l2Lock.unlock() }
            val d = draws.get()
            assertTrue("the waiting upload job has finished", idleUntil(60_000) { vm.uploadDone }); shadowOf(Looper.getMainLooper()).idle()
            assertEquals("no second full-loop draw after the lock", d, draws.get())
            assertTrue(vm.l2Frames.all { it.released })
        } finally { stop(vm) }
    }

    // final (Claude r2 optional): a pass that took the re-request but returns without drawing gives it back
    private fun passInLock(vm: RadarVm): Throwable? {
        var err: Throwable? = null
        val t = thread { try { runBlocking { vm.renderPassLocked() } } catch (e: Throwable) { err = e } }
        assertTrue("pass finished", idleUntil(60_000) { !t.isAlive }); return err   // the pass posts to Main: keep the looper running
    }

    @Test fun reRequestKeptWhenThePassHasNoFrames() {
        val vm = RadarVm().also { vm -> vm.liveFactory = { icao, tilt, log ->
            L2Live(icao, tilt, { throw HttpError(404) }, { _ -> "" }, { _, _, _ -> throw HttpError(404) }, clock = { 0L }, log = log) } }
        try {
            configure(vm, L2.REF, smooth = false)
            assertTrue(idleUntil(30_000) { vm.hasLive }); assertTrue(idleUntil(60_000) { vm.l2Lock.tryLock() })
            try {
                vm.onL2Uploaded(emptyList(), listOf("f1")); assertTrue(vm.reRequestPending)
                assertNull(passInLock(vm))
                assertTrue("no frames to draw: the re-request is given back", vm.reRequestPending)
            } finally { vm.l2Lock.unlock() }
        } finally { stop(vm) }
    }

    @Test fun reRequestKeptWhenSrvHasNoStormMotion() {
        val vm = replayVm(); vm.motionFetch = { _, _ -> throw java.io.IOException("no GFS in tests") }
        try {
            configure(vm, L2.P_SRV, smooth = false)
            assertTrue(idleUntil(30_000) { vm.hasLive }); assertTrue(idleUntil(120_000) { vm.l2Loading == null && vm.l2Lock.tryLock() })
            try {
                assertNull(vm.motion)
                vm.onL2Uploaded(emptyList(), listOf("f1")); assertTrue(vm.reRequestPending)
                assertNull(passInLock(vm))
                assertTrue(vm.l2Status, vm.l2Status.contains("SRV needs a storm motion"))
                assertTrue("SRV without motion: the re-request is given back", vm.reRequestPending)
            } finally { vm.l2Lock.unlock() }
        } finally { stop(vm) }
    }

    @Test fun reRequestKeptWhenTheDrawThrows() {
        val vm = replayVm(); val draws = countingClassic(vm); val good = vm.renderer
        try {
            configure(vm, L2.REF, smooth = false)
            assertTrue(published(vm) { true })
            assertTrue(idleUntil(60_000) { vm.l2Lock.tryLock() })
            val before = vm.l2Frames.toList()
            try {
                before.forEach { it.release() }
                vm.renderer = object : RadarRenderer {
                    override val name = "CPU"; override val ownsTextures = false
                    override suspend fun draw(tiles: List<L2.Tile>, c: Cut, m: Int, lat: Double, lon: Double, lut: IntArray, ai: IntArray, filter: Boolean) { throw IllegalStateException("draw failed") }
                }
                vm.onL2Uploaded(emptyList(), before.map { it.key })
                val e = passInLock(vm)
                assertTrue("the pass failed: $e", e is IllegalStateException)
                assertTrue("draw threw: the re-request is given back", vm.reRequestPending)
                vm.renderer = good
            } finally { vm.l2Lock.unlock() }
            // the waiting upload job now re-draws the asked frames (r2 would have skipped it: flag already consumed)
            val d0 = draws.get()
            assertTrue("re-drawn after the failed pass", idleUntil(60_000) { vm.l2Frames.size == before.size && vm.l2Frames.none { it.released } })
            assertTrue(draws.get() > d0)
        } finally { stop(vm) }
    }

    /** r2 (Claude #4): the normal re-request (no backfill holding the lock) still re-draws every asked frame, once. */
    @Test fun normalReRequestRedrawsOnce() {
        val vm = replayVm(); val draws = countingClassic(vm)
        try {
            configure(vm, L2.REF, smooth = false)
            assertTrue(published(vm) { true })
            val before = vm.l2Frames.toList(); before.forEach { it.release() }
            val d0 = draws.get()
            vm.onL2Uploaded(emptyList(), before.map { it.key })
            assertTrue("re-drawn", idleUntil(60_000) { vm.l2Frames.size == before.size && vm.l2Frames.none { it.released } })
            assertTrue("the upload job has finished", idleUntil(60_000) { vm.uploadDone }); shadowOf(Looper.getMainLooper()).idle()
            assertEquals("each asked frame drawn exactly once", before.size, draws.get() - d0)
            assertEquals(before.map { it.scan }, vm.l2Frames.map { it.scan })
        } finally { stop(vm) }
    }

    @Test fun softEdgesThroughTheVmAndBackToSharp() {
        val vm = replayVm(); var soft = 0
        vm.softRenderer = object : RadarRenderer {
            override val name = "Smooth soft"; override val ownsTextures = false
            override suspend fun draw(tiles: List<L2.Tile>, c: Cut, m: Int, lat: Double, lon: Double, lut: IntArray, ai: IntArray, filter: Boolean) {
                synchronized(this) { soft++ }; SoftRenderer.draw(tiles, c, m, lat, lon, lut, ai, filter) }
        }
        try {
            configure(vm, L2.REF, smooth = true, soft = true)
            assertTrue("soft loop published", published(vm) { it.smooth && it.sig.contains("/e=soft/s=true") })
            assertTrue(soft >= N)
            configure(vm, L2.REF, smooth = true, soft = false)
            assertTrue("sharp Smooth re-draw", published(vm) { it.smooth && it.sig.contains("/e=sharp/s=true") })
            configure(vm, L2.REF, smooth = false, soft = true)
            assertTrue("Classic ignores soft (signature sharp)", published(vm) { !it.smooth && it.sig.contains("/e=sharp/s=false") })
        } finally { stop(vm) }
    }

    @Test fun softFailureFallsBackToClassicHonestly() {
        val vm = replayVm()
        vm.softRenderer = object : RadarRenderer {
            override val name = "Smooth soft"; override val ownsTextures = false
            override suspend fun draw(tiles: List<L2.Tile>, c: Cut, m: Int, lat: Double, lon: Double, lut: IntArray, ai: IntArray, filter: Boolean) { throw IllegalStateException("no") }
        }
        try {
            configure(vm, L2.REF, smooth = true, soft = true)
            assertTrue("Classic loop after the fallback", published(vm) { !it.smooth && it.sig.endsWith("/e=sharp/s=false") })
            assertTrue(idleUntil(5_000) { vm.smoothFallbackUi != null })
            assertEquals("Smooth (off for now)", RenderMode.smoothChip(vm.smoothFallbackUi))
        } finally { stop(vm) }
    }

    private val RUN = java.time.Instant.parse("2026-11-12T12:00:00Z").toEpochMilli()
    private class FakeHrrr(run: Long) : RangeSource {
        val parts = listOf(Triple("UGRD", "10 m above ground", "hrrr-20261112-12z-f01-UGRD10m.grib2"), Triple("VGRD", "10 m above ground", "hrrr-20261112-12z-f01-VGRD10m.grib2"),
            Triple("TMP", "2 m above ground", "hrrr-20261112-12z-f01-TMP2m.grib2")).map { Triple(it.first, it.second, Fix.file("grib/${it.third}").readBytes()) }
        val body = parts.fold(ByteArray(0)) { a, p -> a + p.third }
        val idx = run { var off = 0L; parts.mapIndexed { i, p -> "${i + 1}:$off:d=2026111212:${p.first}:${p.second}:1 hour fcst:".also { off += p.third.size } }.joinToString("\n") + "\n" }
        val url = NoaaModels.url(NoaaModels.Model.HRRR, run, 1)
        override suspend fun text(url: String): String { if (url == "${this.url}.idx") return idx; throw HttpError(404) }
        override suspend fun range(url: String, from: Long, to: Long?): ByteArray = body.copyOfRange(from.toInt(), ((to ?: (body.size - 1L)) + 1).toInt())
    }

    @Test fun windyOnLoadsOffClearsAndStopsTheBudget() {
        val vm = RadarVm()
        vm.windyLoader = WindyLoader(FakeHrrr(RUN), vm.forecastBudget) { RUN + 70 * 60_000L }
        assertNull(vm.windyOut)
        assertThrows(NetBudget.Denied.Off::class.java) { runBlocking { vm.forecastBudget.run(1, { 0L }) { 0 } } }
        vm.configureWindy(true, Windy.Field.TEMP, 35.3, -97.5)
        assertTrue("windy loaded ('${vm.windyStatus}')", idleUntil(60_000) { vm.windyOut != null })
        assertNotNull(vm.windyOut!!.image); assertTrue(vm.windyOut!!.arrows.contains("MultiLineString"))
        assertTrue(vm.windyStatus, vm.windyStatus.startsWith("HRRR run")); assertTrue(vm.forecastBudget.bytesLastHour() > 0)
        // r2 (Claude minor): a site change whose load fails does not keep the old site's arrows
        vm.windyLoader = WindyLoader(object : RangeSource {
            override suspend fun text(url: String): String = throw HttpError(404)
            override suspend fun range(url: String, from: Long, to: Long?): ByteArray = throw HttpError(404) }, vm.forecastBudget) { RUN + 70 * 60_000L }
        vm.configureWindy(true, Windy.Field.TEMP, 32.8, -96.8)
        assertNull("old arrows dropped at once", vm.windyOut)
        assertTrue(vm.windyStatus, idleUntil(30_000) { vm.windyStatus.startsWith("Windy failed") }); assertNull(vm.windyOut)
        vm.configureWindy(false, Windy.Field.TEMP, 35.3, -97.5)
        assertNull(vm.windyOut); assertEquals("", vm.windyStatus)
        assertThrows("off = no forecast request at all", NetBudget.Denied.Off::class.java) { runBlocking { vm.forecastBudget.run(1, { 0L }) { 0 } } }
    }

    @Test fun crossSectionJobReusesTheVolume() {
        val vm = replayVm(); var fetches = 0; var now = 1_000_000L; val asTdwr = ArrayList<Boolean>()
        val f = Fix.file(Fix.KTLX_1101)
        vm.xsClock = { now }
        vm.xsFetch = { _, tdwr -> fetches++; asTdwr += tdwr; val p = L2.Parser(); p.feed(f.readBytes()); p.vol.also { if (it.lat.isNaN()) { it.lat = 35.333; it.lon = -97.278 } } }
        try {
            configure(vm, L2.REF, smooth = false)   // l2Icao = TOKC; the fake hands a NEXRAD volume (seam test only)
            vm.crossSection(L2.REF, 35.333, -97.0, 35.333, -95.8)
            assertTrue("section ('${vm.xsStatus}')", idleUntil(60_000) { vm.xsResult != null })
            assertEquals(1, fetches); assertEquals("TOKC is fetched as TDWR", listOf(true), asTdwr); assertTrue(vm.xsStatus, vm.xsStatus.contains("tilts"))
            now += 5 * 60_000L; vm.crossSection(L2.VEL, 35.333, -97.0, 35.333, -95.8)
            assertTrue(idleUntil(60_000) { vm.xsResult?.prod == L2.VEL }); assertEquals("reused within 10 min", 1, fetches)
            now += 6 * 60_000L; vm.crossSection(L2.REF, 35.333, -97.0, 35.333, -95.8)
            assertTrue(idleUntil(60_000) { vm.xsResult?.prod == L2.REF }); assertEquals("refetched after 10 min", 2, fetches)
            vm.xsFetch = { _, _ -> throw HttpError(503) }; now += 11 * 60_000L
            vm.crossSection(L2.REF, 35.333, -97.0, 35.333, -95.8)
            assertTrue(idleUntil(30_000) { vm.xsStatus.startsWith("Cross-section failed") }); assertNull(vm.xsResult)
        } finally { stop(vm) }
    }

    /** r1 (Chief of Staff): turning 3D off drops the result and the cached full volume; the next section downloads again. */
    @Test fun crossSectionClearedWhen3dTurnedOff() {
        val vm = replayVm(); var fetches = 0
        val f = Fix.file(Fix.KTLX_1101)
        vm.xsFetch = { _, _ -> fetches++; val p = L2.Parser(); p.feed(f.readBytes()); p.vol.also { if (it.lat.isNaN()) { it.lat = 35.333; it.lon = -97.278 } } }
        try {
            configure(vm, L2.REF, smooth = false)
            vm.crossSection(L2.REF, 35.333, -97.0, 35.333, -95.8)
            assertTrue(idleUntil(60_000) { vm.xsResult != null }); assertTrue(vm.xsCached)
            vm.clearCrossSection()
            assertNull(vm.xsResult); assertEquals("", vm.xsStatus); assertFalse("full volume dropped", vm.xsCached)
            vm.crossSection(L2.REF, 35.333, -97.0, 35.333, -95.8)
            assertTrue(idleUntil(60_000) { vm.xsResult != null }); assertEquals("downloaded again after clearing", 2, fetches)
            // clearing while a section is loading cancels it: no late result appears
            vm.xsFetch = { _, _ -> kotlinx.coroutines.delay(2_000); fetches++; error("should have been cancelled") }
            vm.clearCrossSection(); vm.crossSection(L2.REF, 35.333, -97.0, 35.333, -95.8); vm.clearCrossSection()
            assertTrue("the cancelled job has ended", idleUntil(60_000) { vm.xsDone }); shadowOf(Looper.getMainLooper()).idle()
            assertNull(vm.xsResult); assertEquals("", vm.xsStatus); assertEquals(2, fetches)
        } finally { stop(vm) }
    }

    /** r2 (Claude #2): 3D turned off while the (non-cancellable) parse runs: the volume is NOT stored afterwards. */
    @Test fun clearDuringParseDoesNotKeepTheVolume() {
        val vm = replayVm(); val fetchN = java.util.concurrent.atomic.AtomicInteger()
        val f = Fix.file(Fix.KTLX_1101)
        vm.xsFetch = { _, _ -> fetchN.incrementAndGet(); Thread.sleep(1_500)   // stands in for the CPU-bound parse: no suspension point
            val p = L2.Parser(); p.feed(f.readBytes()); p.vol.also { if (it.lat.isNaN()) { it.lat = 35.333; it.lon = -97.278 } } }
        try {
            configure(vm, L2.REF, smooth = false)
            vm.crossSection(L2.REF, 35.333, -97.0, 35.333, -95.8)
            assertTrue("the parse has started", idleUntil(60_000) { fetchN.get() == 1 }); vm.clearCrossSection()
            assertTrue("the job has ended", idleUntil(60_000) { vm.xsDone }); shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, fetchN.get())
            assertFalse("volume not stored after clearing", vm.xsCached); assertNull(vm.xsResult); assertEquals("", vm.xsStatus)
            // and a completed section still caches it (reuse path intact)
            vm.crossSection(L2.REF, 35.333, -97.0, 35.333, -95.8)
            assertTrue(idleUntil(60_000) { vm.xsResult != null }); assertTrue(vm.xsCached)
        } finally { stop(vm) }
    }

    /** r1: the real recycler RadarMap uses on real (Robolectric) bitmaps: the old field bitmap is recycled, the current one never. */
    @Test fun windyFieldBitmapsRecycledSafely() {
        val h = Handoff<android.graphics.Bitmap> { if (!it.isRecycled) it.recycle() }
        val img = Windy.image(Windy.Field.TEMP, Grib2.decode(Fix.file("grib/hrrr-20261112-12z-f01-TMP2m.grib2").readBytes()), 35.3, -97.5)
        fun bmp() = android.graphics.Bitmap.createBitmap(img.px, img.w, img.h, android.graphics.Bitmap.Config.ARGB_8888)
        val b1 = bmp(); h.replace(b1); assertFalse(b1.isRecycled)
        val b2 = bmp(); h.replace(b2); assertTrue("old field bitmap recycled", b1.isRecycled); assertFalse("current one kept", b2.isRecycled)
        h.replace(b2); assertFalse("re-set of the same bitmap keeps it", b2.isRecycled)
        h.replace(null); assertTrue("layer removed → recycled", b2.isRecycled)
    }

    @Test fun betaPrefsDefaultOff() {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("v060-test", 0)
        assertFalse(Prefs.windyBeta(p)); assertFalse(Prefs.xsBeta(p)); assertEquals(0, Prefs.windyField(p)); assertTrue(Prefs.softEdges(p))
        assertEquals(Windy.Field.NONE, Windy.Field.entries[Prefs.windyField(p)])
    }
}
