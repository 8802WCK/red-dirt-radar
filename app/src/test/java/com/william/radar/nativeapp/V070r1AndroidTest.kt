package com.william.radar.nativeapp

import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.nio.file.Files

/** 0.7.0 beta r1 through the real RadarVm / Android pieces: Claude #1 (refused hour keeps the arrows, cached hours stay
 *  reachable, retry at the refusal's time), #4 (3D drag conflated, drawer never stuck after closing) and Data Saver
 *  toggles picked up at once (NetWatch). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V070r1AndroidTest {
    private fun idleUntil(timeoutMs: Long, done: () -> Boolean): Boolean =
        TestIdle.until(timeoutMs, tick = { shadowOf(Looper.getMainLooper()).idle() }, done = done)

    @Test fun refusedHourKeepsArrowsAndCachedHoursStayReachable() {
        val run = V070Fakes.RUN; val vm = RadarVm()
        val store = DiskCache(Files.createTempDirectory("v070r1").toFile(), Caches.WINDY_MAX_BYTES, Caches.WINDY_MAX_AGE_MS)
        vm.applyLightData(LightData.decide(LightData.Mode.ON, null))   // 20 MB/h: about 3 new hours
        vm.windyLoader = WindyLoader(V070Fakes.Hrrr(setOf(1, 2, 3, 4), gust = true, run = run), vm.forecastBudget, store = store) { run + 70 * 60_000L }
        for (h in 1..3) {
            vm.configureWindy(true, Windy.Field.NONE, 35.47, -97.52, h)
            if (h > 1) assertNotNull("hour change: the arrows stay while +$h h loads", vm.windyArrows)
            assertTrue("+$h h ('${vm.windyStatus}')", idleUntil(60_000) { vm.windyOut?.fh == h && vm.windyArrows != null })
        }
        vm.configureWindy(true, Windy.Field.NONE, 35.47, -97.52, 4)
        assertTrue(vm.windyStatus, idleUntil(60_000) { vm.windyStatus.startsWith("Windy paused") })
        assertEquals("the refused hour is the one asked for", 4, vm.windyFh)
        assertEquals("last hour kept on screen", 3, vm.windyOut!!.fh); assertNotNull("arrows kept", vm.windyArrows)
        assertTrue(vm.windyStatus, vm.windyStatus.contains("showing +3 h"))
        assertTrue("retry when the hour frees up, not in 10 min: ${vm.windyWaitMs}", vm.windyWaitMs in 3_000_000L..3_601_000L)
        // a cached hour is one slide away, refused budget or not: no request
        val req = vm.windyLoader.requests
        vm.configureWindy(true, Windy.Field.NONE, 35.47, -97.52, 2)
        assertTrue(vm.windyStatus, idleUntil(60_000) { vm.windyOut?.fh == 2 && vm.windyStatus.startsWith("HRRR run") })
        assertEquals("from disk", req, vm.windyLoader.requests); assertNotNull(vm.windyArrows)
        // a place change still drops the old arrows at once (0.6.0 r2)
        vm.configureWindy(true, Windy.Field.NONE, 32.8, -96.8, 2); assertNull(vm.windyArrows); assertNull(vm.windyOut)
        vm.configureWindy(false, Windy.Field.NONE, 32.8, -96.8, 2); shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun threeDDragIsConflatedAndTheDrawerNeverSticks() {
        val vm = RadarVm(); vm.xsFetch = { _, _ -> V070Fakes.storm() }
        vm.storm3d("KSYN", V070Fakes.LAT0, V070Fakes.east(60.0))
        assertTrue(idleUntil(60_000) { vm.s3dImage != null })
        val sc = vm.s3dScene!!
        // r2 (Claude r1 review #4; this r1-only test was changed on purpose): renders are no longer dropped when a newer
        // position waits, so the view must turn DURING the drag. Each render is made to take 40 ms (a phone-like render of
        // a big storm; the box draws this test storm in < 1 ms), and the drag sends 50 events 10 ms apart (500 ms).
        val renderMs = 40L
        vm.s3dRender = { s, y, p, m, c -> Thread.sleep(renderMs); Storm3D.render(s, y, p, m, cancelled = c) }
        val dragMs = 500L
        val d0 = vm.s3dDraws; val r0 = vm.s3dRenders.get()
        for (i in 0 until 50) { vm.storm3dView(i * 7.0, 20.0, 20f); Thread.sleep(dragMs / 50); shadowOf(Looper.getMainLooper()).idle() }
        val drawnDuringDrag = vm.s3dDraws - d0
        val want = Storm3D.render(sc, 49 * 7.0, 20.0, 20f).px
        assertTrue("the newest view is drawn", idleUntil(30_000) { vm.s3dImage?.px?.contentEquals(want) == true })
        assertTrue("the drawer has ended", idleUntil(30_000) { vm.s3dDrawDone }); shadowOf(Looper.getMainLooper()).idle()
        val draws = vm.s3dDraws - d0; val renders = vm.s3dRenders.get() - r0
        println("3D drag of 50 events over $dragMs ms (render ≈ $renderMs ms): $renders renders started, $draws drawn, $drawnDuringDrag during the drag, max ${vm.s3dMaxActive.get()} at once")
        assertTrue("the view turns during the drag: $drawnDuringDrag images before release", drawnDuringDrag >= 2)
        assertEquals("every render started also finished and was shown", renders, draws)
        assertEquals("never more than one render at once", 1, vm.s3dMaxActive.get())
        assertTrue("$renders renders for 50 events (still conflated)", renders < 25)
        assertTrue(vm.s3dImage!!.px.contentEquals(want))
        // closing mid-draw: nothing posted afterwards, and the next storm draws normally (drawer not stuck)
        // 0.7.5-r3: wait until that render has really started (s3dRenders), so the close lands mid-render; before r3 the
        // close could win the race before the drawer picked the request up, and the check below could not fail
        val rBefore = vm.s3dRenders.get(); vm.storm3dView(100.0, 30.0, 35f)
        assertTrue("the drawer is mid-render when the sheet closes", idleUntil(30_000) { vm.s3dRenders.get() > rBefore })
        vm.clearStorm3d(); assertTrue("the cancelled drawer has ended", idleUntil(30_000) { vm.s3dDrawDone }); shadowOf(Looper.getMainLooper()).idle()
        assertNull(vm.s3dImage); assertNull(vm.s3dScene)
        vm.storm3d("KSYN", V070Fakes.LAT0, V070Fakes.east(60.0)); assertTrue(idleUntil(60_000) { vm.s3dImage != null })
        val d1 = vm.s3dDraws; vm.storm3dView(10.0, 40.0, 50f)
        assertTrue("drawer works after a close", idleUntil(30_000) { vm.s3dDraws == d1 + 1 })
        assertTrue(vm.s3dImage!!.px.contentEquals(Storm3D.render(vm.s3dScene!!, 10.0, 40.0, 50f).px))
        vm.clearStorm3d()
    }

    @Test fun netWatchPicksUpDataSaverAndCapabilities() {
        val ctx = RuntimeEnvironment.getApplication()
        val cm = ctx.getSystemService(ConnectivityManager::class.java); val scm = shadowOf(cm)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED); shadowOf(caps).setLinkDownstreamBandwidthKbps(50_000)
        scm.setNetworkCapabilities(cm.activeNetwork, caps)
        val got = ArrayList<LightData.Net?>()
        val w = NetWatch(ctx) { got += it }
        assertEquals(LightData.Net(false, false, 50_000), w.read())
        w.start(); assertEquals(1, scm.networkCallbacks.size)
        // Data Saver switched on in Settings: reported at once, no network change needed
        scm.setRestrictBackgroundStatus(ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED)
        ctx.sendBroadcast(Intent(ConnectivityManager.ACTION_RESTRICT_BACKGROUND_CHANGED)); shadowOf(Looper.getMainLooper()).idle()
        assertEquals(LightData.Net(false, true, 50_000), got.last())
        assertTrue(LightData.decide(LightData.Mode.AUTO, got.last()).capLoop)
        // a capability change (weak cell)
        val cell = ShadowNetworkCapabilities.newInstance(); shadowOf(cell).setLinkDownstreamBandwidthKbps(900)
        scm.networkCallbacks.first().onCapabilitiesChanged(cm.activeNetwork!!, cell)
        assertEquals(LightData.Net(true, true, 900), got.last())
        // stopped: nothing more
        w.stop(); assertEquals(0, scm.networkCallbacks.size); val n = got.size
        ctx.sendBroadcast(Intent(ConnectivityManager.ACTION_RESTRICT_BACKGROUND_CHANGED)); shadowOf(Looper.getMainLooper()).idle()
        assertEquals(n, got.size)
    }
}
