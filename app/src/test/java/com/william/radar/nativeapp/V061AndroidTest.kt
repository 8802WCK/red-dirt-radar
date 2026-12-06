package com.william.radar.nativeapp

import android.os.Looper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** v0.6.1 through the real RadarVm: Windy arrows follow the camera from the cached grids (no download), and the tap
 *  readout sampled from each shown frame carries that frame's time (recorded Nov 3 TOKC loop). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V061AndroidTest {
    private fun idleUntil(timeoutMs: Long, done: () -> Boolean): Boolean =
        TestIdle.until(timeoutMs, tick = { shadowOf(Looper.getMainLooper()).idle() }, done = done)
    private val RUN = java.time.Instant.parse("2026-11-12T12:00:00Z").toEpochMilli()
    private class FakeHrrr(run: Long) : RangeSource {
        val parts = listOf("UGRD" to "10 m above ground" to "hrrr-20261112-12z-f01-UGRD10m.grib2", "VGRD" to "10 m above ground" to "hrrr-20261112-12z-f01-VGRD10m.grib2")
            .map { it.first to Fix.file("grib/${it.second}").readBytes() }
        val body = parts.fold(ByteArray(0)) { a, p -> a + p.second }
        val idx = run { var off = 0L; parts.mapIndexed { i, (vl, b) -> "${i + 1}:$off:d=2026111212:${vl.first}:${vl.second}:1 hour fcst:".also { off += b.size } }.joinToString("\n") + "\n" }
        val url = NoaaModels.url(NoaaModels.Model.HRRR, run, 1)
        override suspend fun text(url: String): String { if (url == "${this.url}.idx") return idx; throw HttpError(404) }
        override suspend fun range(url: String, from: Long, to: Long?): ByteArray = body.copyOfRange(from.toInt(), ((to ?: (body.size - 1L)) + 1).toInt())
    }
    private fun count(json: String?) = org.json.JSONObject(json!!).getJSONArray("features").length()

    @Test fun arrowsFollowTheCameraFromTheCachedGrids() {
        val vm = RadarVm()
        vm.windyLoader = WindyLoader(FakeHrrr(RUN), vm.forecastBudget) { RUN + 70 * 60_000L }
        vm.windyCamera(35.3, -97.5, 6.6)   // camera reports before the data: no arrows yet, nothing built
        assertNull(vm.windyArrows); assertEquals(0, vm.arrowBuilds)
        vm.configureWindy(true, Windy.Field.NONE, 35.3, -97.5)
        assertTrue("windy loaded ('${vm.windyStatus}')", idleUntil(60_000) { vm.windyArrows != null })
        val req = vm.windyLoader.requests; val first = vm.windyArrows; assertEquals(1, vm.arrowBuilds)
        assertEquals("first arrows already for the camera", vm.windyOut!!.arrowsFor(Windy.View.of(35.3, -97.5, 6.6)), first)
        assertNotEquals("not the fixed 45 km lattice of 0.6.0", vm.windyOut!!.arrows, first)
        vm.windyCamera(35.31, -97.49, 6.9); assertTrue(idleUntil(60_000) { vm.arrowsDone }); shadowOf(Looper.getMainLooper()).idle()
        assertEquals("same zoom step, small pan: no rebuild", 1, vm.arrowBuilds)
        vm.windyCamera(35.3, -97.5, 4.2)
        assertTrue(idleUntil(30_000) { vm.arrowBuilds == 2 })
        assertTrue("zoomed out: fewer arrows (${count(vm.windyArrows)} vs ${count(first)})", count(vm.windyArrows) < count(first))
        assertEquals("no download for a zoom", req, vm.windyLoader.requests)
        // a new place drops the arrows at once; off clears them
        vm.configureWindy(true, Windy.Field.NONE, 32.8, -96.8); assertNull("old place's arrows dropped", vm.windyArrows)
        assertTrue(idleUntil(60_000) { vm.windyArrows != null })
        assertEquals("the zoomed-out camera is kept for the new place", vm.windyOut!!.arrowsFor(Windy.View.of(35.3, -97.5, 4.2)), vm.windyArrows)
        vm.configureWindy(false, Windy.Field.NONE, 32.8, -96.8); assertNull(vm.windyArrows); assertNull(vm.windyOut)
        vm.windyCamera(30.0, -95.0, 8.0); shadowOf(Looper.getMainLooper()).idle(); assertNull("off: a camera move builds nothing", vm.windyArrows)
    }

    @Test fun readoutSampledFromEachFrameCarriesThatFramesTime() {
        val dir = File(Fix.L2, "v037/tgftp"); Fix.require("TOKC tgftp Nov 3 2026 (v037)", dir.isDirectory)
        val files = dir.listFiles()!!.filter { it.name.endsWith(".bz2") }.sortedBy { it.name }
        val bytes = files.associate { it.name to it.readBytes() }
        val now = V0362Replay.ms(files.last().name.removePrefix("TOKC_").removeSuffix(".bz2")) + 8 * 60_000L
        val vm = RadarVm().also { vm -> vm.liveFactory = { icao, tilt, log ->
            L2Live(icao, tilt, { throw HttpError(404) }, { _ -> bytes.entries.joinToString("\n") { "${it.value.size} ${it.key}" } },
                { u, a, b -> val f = bytes[u.substringAfterLast('/')] ?: throw HttpError(404)
                    if (a >= f.size) ByteArray(0) to a else f.copyOfRange(a.toInt(), minOf(f.size.toLong(), b + 1).toInt()) to f.size.toLong() },
                clock = { now }, log = log) } }
        try {
            vm.configureL2(true, "TOKC", 35.276, -97.510, L2.REF, 0.5f, 3, true, null, Logic.Loop.STEP_MS, Logic.TDWR_SCANS_LONG, spikeFilter = true, smooth = false, softEdges = false)
            assertTrue("loop published", idleUntil(120_000) { vm.l2Frames.size >= 3 && vm.l2Loading == null })
            val fr = vm.l2Frames.toList(); assertTrue(fr.map { it.scan }.toSet().size == fr.size)
            val lat = 35.6; val lon = -97.3   // inside the TDWR coverage
            val ins = Logic.Inspect(lat, lon, null, listOf("Level II"))
            for (f in fr) {
                val t = ins.text(f.key) { la, lo -> vm.l2Sample(la, lo, f) }
                assertNotNull(t); assertTrue("readout for ${Logic.ct(f.scan)}: $t", t!!.contains(Logic.ct(f.scan)))
            }
            assertEquals("one sample per frame", fr.size, ins.samples)
        } finally { vm.configureL2(false, "TOKC", 35.276, -97.510, L2.REF, 0.5f, 3, true, null); shadowOf(Looper.getMainLooper()).idle() }
    }

    /** r1 (Chief of Staff #1): a camera rebuild changes only the arrows; the field image (and so WindyPush's upload) stays
     *  the same object, and a new place brings a new image. */
    @Test fun cameraRebuildKeepsTheSameFieldImage() {
        val vm = RadarVm()
        val tmp = Fix.file("grib/hrrr-20261112-12z-f01-TMP2m.grib2").readBytes()
        val base = FakeHrrr(RUN)
        val body = base.body + tmp
        val idx = base.idx + "3:${base.body.size}:d=2026111212:TMP:2 m above ground:1 hour fcst:\n"
        vm.windyLoader = WindyLoader(object : RangeSource {
            override suspend fun text(url: String): String { if (url == "${base.url}.idx") return idx; throw HttpError(404) }
            override suspend fun range(url: String, from: Long, to: Long?): ByteArray = body.copyOfRange(from.toInt(), ((to ?: (body.size - 1L)) + 1).toInt())
        }, vm.forecastBudget) { RUN + 70 * 60_000L }
        vm.configureWindy(true, Windy.Field.TEMP, 35.3, -97.5)
        assertTrue("windy loaded ('${vm.windyStatus}')", idleUntil(60_000) { vm.windyArrows != null })
        val img = vm.windyOut!!.image; assertNotNull(img)
        val push = WindyPush(); val port = object : MapPort by V045MapSeamTest.FakePort() {}
        push.push(port, vm.windyArrows, vm.windyOut?.image)
        vm.windyCamera(35.3, -97.5, 4.2); assertTrue(idleUntil(30_000) { vm.arrowBuilds == 2 })
        assertSame("arrow-only rebuild: same field image", img, vm.windyOut!!.image)
        push.push(port, vm.windyArrows, vm.windyOut?.image)
        assertEquals(2, push.arrowUploads); assertEquals("field not re-rendered", 1, push.fieldUploads)
        vm.configureWindy(true, Windy.Field.TEMP, 32.8, -96.8); assertTrue(idleUntil(60_000) { vm.windyArrows != null })
        assertNotSame("new place: new image", img, vm.windyOut!!.image)
        push.push(port, vm.windyArrows, vm.windyOut?.image); assertEquals(2, push.fieldUploads)
        vm.configureWindy(false, Windy.Field.TEMP, 32.8, -96.8)
    }
}
