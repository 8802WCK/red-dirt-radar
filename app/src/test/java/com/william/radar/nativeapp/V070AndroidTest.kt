package com.william.radar.nativeapp

import android.os.Looper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** v0.7.0 through the real RadarVm: the on-demand storm 3D (volume reused, view turned with no download, closing drops
 *  everything), the Windy forecast hour + point wind, and light data (poll setting, forecast budget, report line). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V070AndroidTest {
    private fun idleUntil(timeoutMs: Long, done: () -> Boolean): Boolean =
        TestIdle.until(timeoutMs, tick = { shadowOf(Looper.getMainLooper()).idle() }, done = done)

    @Test fun storm3dOnDemandReusesTheVolumeAndClears() {
        val vm = RadarVm(); var fetches = 0; val vol = V070Fakes.storm()
        vm.xsFetch = { _, _ -> fetches++; vol }
        assertNull(vm.s3dScene); assertEquals("nothing before the tap", 0, fetches)
        vm.storm3d("KSYN", V070Fakes.LAT0, V070Fakes.east(60.0))
        assertTrue("3D built ('${vm.s3dStatus}')", idleUntil(60_000) { vm.s3dImage != null })
        assertEquals(1, fetches); assertEquals(1, vm.s3dDraws); assertTrue(vm.xsCached)
        assertTrue(vm.s3dStatus, vm.s3dStatus.contains("points") && vm.s3dStatus.contains("echo top"))
        assertNotNull("section through the storm", vm.xsResult); assertTrue(vm.xsStatus, vm.xsStatus.startsWith("Section through the storm"))
        val first = vm.s3dImage!!
        vm.storm3dView(90.0, 40.0, 50f)
        assertTrue(idleUntil(30_000) { vm.s3dDraws == 2 })
        assertNotSame(first, vm.s3dImage); assertFalse(first.px.contentEquals(vm.s3dImage!!.px)); assertEquals("turning: no download", 1, fetches)
        vm.storm3d("KSYN", V070Fakes.LAT0, V070Fakes.east(60.0))   // again within 10 min: the volume in memory
        assertTrue(idleUntil(60_000) { vm.s3dImage != null && vm.s3dDraws == 3 }); assertEquals(1, fetches)
        vm.clearStorm3d(); shadowOf(Looper.getMainLooper()).idle()
        assertNull(vm.s3dScene); assertNull(vm.s3dImage); assertNull(vm.xsResult); assertFalse("full volume dropped", vm.xsCached); assertEquals("", vm.s3dStatus)
        vm.storm3dView(0.0, 20.0, 20f); assertTrue(idleUntil(60_000) { vm.s3dDrawDone }); shadowOf(Looper.getMainLooper()).idle()
        assertEquals("no scene: nothing drawn", 3, vm.s3dDraws)
        vm.storm3d("KSYN", V070Fakes.LAT0, V070Fakes.east(60.0)); assertTrue(idleUntil(60_000) { vm.s3dImage != null }); assertEquals("after closing: downloaded again", 2, fetches)
        vm.clearStorm3d(); shadowOf(Looper.getMainLooper()).idle()
        // a failed download says so and keeps nothing
        vm.xsFetch = { _, _ -> throw HttpError(503) }
        vm.storm3d("KSYN", V070Fakes.LAT0, V070Fakes.east(60.0))
        assertTrue(vm.s3dStatus, idleUntil(30_000) { vm.s3dStatus.startsWith("3D failed") }); assertNull(vm.s3dScene); assertFalse(vm.xsCached)
    }

    @Test fun windyForecastHourAndPointWind() {
        val run = V070Fakes.RUN
        val vm = RadarVm()
        vm.windyLoader = WindyLoader(V070Fakes.Hrrr(setOf(1, 4), gust = true, run = run), vm.forecastBudget) { run + 70 * 60_000L }
        assertNull("no grids: no readout", vm.windAt(35.47, -97.52))
        vm.configureWindy(true, Windy.Field.NONE, 35.47, -97.52, 4)
        assertTrue("windy loaded ('${vm.windyStatus}')", idleUntil(60_000) { vm.windyOut != null })
        assertEquals(4, vm.windyFh); assertEquals(4, vm.windyOut!!.fh)
        assertTrue(vm.windyStatus, vm.windyStatus.startsWith("HRRR run") && vm.windyStatus.contains("+4 h = Thu 10 AM CT"))
        val w = vm.windAt(35.47, -97.52)!!; assertTrue(w, w.startsWith("Wind Thu 10 AM CT (HRRR +4 h): ") && w.contains("gusts"))
        vm.configureWindy(true, Windy.Field.NONE, 35.47, -97.52, 1)
        assertTrue(idleUntil(60_000) { vm.windyOut?.fh == 1 }); assertTrue(vm.windAt(35.47, -97.52)!!.contains("(HRRR +1 h)"))
        vm.configureWindy(true, Windy.Field.NONE, 35.47, -97.52, 99); assertEquals("clamped to the last hour", Windy.MAX_FH, vm.windyFh)
        vm.configureWindy(false, Windy.Field.NONE, 35.47, -97.52, 1); assertNull(vm.windAt(35.47, -97.52))
    }

    @Test fun lightDataReachesThePollTheBudgetAndTheReport() {
        val fs = (File(Fix.L2, "today").listFiles() ?: emptyArray()).filter { it.name.startsWith("KTLX") && it.name.endsWith("_V06") }.sortedBy { it.name }
        Fix.require("KTLX Nov 2 2026 volumes (today)", fs.isNotEmpty())
        val last = fs.last(); val st = last.name.removePrefix("KTLX").removeSuffix("_V06")
        val fb = V036Test.FakeBuckets("KTLX"); fb.vols[7] = st to V036Test.split(last.readBytes()); fb.avail[7] = fb.vols.getValue(7).second.size
        val now = java.time.LocalDateTime.parse(st, java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")).toInstant(java.time.ZoneOffset.UTC).toEpochMilli() + 120_000
        var made: L2Live? = null
        val vm = RadarVm().also { vm -> vm.liveFactory = { icao, tilt, log -> L2Live(icao, tilt, fb.fetch, fb.text, fb.range, clock = { now }, log = log).also { made = it } } }
        assertEquals(60_000_000L, vm.forecastBudget.bytesPerHourNow); assertFalse(vm.lightActive)
        vm.applyLightData(LightData.decide(LightData.Mode.ON, null))
        assertTrue(vm.lightActive); assertEquals(20_000_000L, vm.forecastBudget.bytesPerHourNow)
        assertEquals("Light data: ON (always on)", vm.diagExtraLines()[0]); assertEquals("a replay feed has no disk cache", "Loop disk cache: off", vm.diagExtraLines()[1])
        assertTrue(vm.log.lines().any { it.contains("light data ON (always on)") })
        try {
            vm.configureL2(true, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 1, true, null)
            assertTrue("poll ran in light mode", idleUntil(60_000) { made?.light == true && vm.l2Frame != null })
            assertEquals(4, vm.diagLines().size)
        } finally { vm.configureL2(false, "KTLX", 35.333, -97.278, L2.REF, 0.5f, 1, true, null); shadowOf(Looper.getMainLooper()).idle() }
        vm.applyLightData(LightData.OFF); assertFalse(vm.lightActive); assertEquals(60_000_000L, vm.forecastBudget.bytesPerHourNow)
        assertEquals("Light data: off (off)", vm.diagExtraLines()[0])
    }
}
