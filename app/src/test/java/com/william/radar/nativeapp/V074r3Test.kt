package com.william.radar.nativeapp

import android.graphics.Bitmap
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 0.7.4-r3: Gemini's and Claude's r2 reviews of the archive decode ahead (MapController / LitePool): release races
 *  (generation), the destroy cancel, the wrap-around decode ahead, unpause on an archive frame, the main thread never
 *  taking the pool's monitor, decode-ahead jobs in launch order, the opacity slider and the pool counters. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V074r3Test {
    private class Port : MapPort by V045MapSeamTest.FakePort() {
        val lites = ArrayList<Pair<L2.Tile?, Bitmap?>>(); var uploadedKeys = setOf<String>()
        override fun showL2Lite(tile: L2.Tile?, bmp: Bitmap?) { lites += tile to bmp }
        override fun showL2(key: String?) { displayedL2Key = key?.takeIf { it in uploadedKeys } }
        override var displayedL2Key: String? = null
        override fun dropL2Lite() {}
    }
    private fun liteFrame(): RadarVm.L2Frame {
        val t = LoopTiers.liteTile(35.333, -97.278)
        val px = IntArray(t.w * t.h) { if (it % 640 in 300..340) 0xFF33CC33.toInt() else 0 }
        return RadarVm.L2Frame(emptyList(), "KTLX", L2.REF, 0.5f, 1L, 0f, 212, Cut(1), 35.333, -97.278, IntArray(0), "", "lite", false, "",
            lite = LiteImage.encode(px, t.w, t.h), liteTile = t, rangeKmIn = 460.0)
    }
    private fun detailFrame() = RadarVm.L2Frame(emptyList(), "KTLX", L2.REF, 0.5f, 2L, 0f, 212, Cut(1), 35.3, -97.3, IntArray(0), "", "d", true, "")
    private fun mapWith(port: MapPort, on: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.Default): MapController {
        val h = V045MapSeamTest.FakeHost(); val mc = MapController(h, on); mc.start(0.0, 0.0, {}, {}, {}); h.onReady!!(port); return mc }
    private fun waitFor(ms: Long = 5000, c: () -> Boolean): Boolean = TestIdle.until(ms, sleepMs = 5, done = c)

    /** Gemini r2 #1: Level II off while an archive frame is being decoded: the bitmap the release recycled is never
     *  handed to the map, no decode ahead is launched, and nothing stays allocated. */
    @Test fun releaseDuringAnInFlightDecodeShowsNothingAndPrefetchesNothing() = runBlocking {
        val port = Port(); val mc = mapWith(port)
        val a = liteFrame(); val b = liteFrame()
        val started = CountDownLatch(1)
        mc.pool.decodeHook = { started.countDown(); Thread.sleep(300) }
        val shown = async { mc.showL2Frame(a, b) }
        yield()
        assertTrue("decode started", started.await(5, TimeUnit.SECONDS))
        mc.pool.decodeHook = null
        mc.releaseLite()   // Level II off, mid-decode
        assertNull("nothing reported on screen", shown.await())
        assertTrue("no bitmap handed to the map: ${port.lites}", port.lites.isEmpty())
        assertNull(mc.liteKey); assertNull("no decode ahead asked for", mc.aheadWanted)
        mc.awaitAhead()
        assertEquals("only the one decode: no prefetch relaunched", 1, mc.liteDecodes)
        assertFalse("pool empty after the release", mc.pool.held)
        // and the next archive frame works again
        assertEquals(a.key, mc.showL2Frame(a)); assertFalse(port.lites.last().second!!.isRecycled)
    }

    /** Gemini r2 #1 / Claude r2 L1.2: a decode ahead already running (waiting for the pool) when the release lands
     *  allocates nothing after it; a stale prefetch on the pool itself does nothing. */
    @Test fun prefetchAfterReleaseAllocatesNothing() = runBlocking {
        val pool = LitePool(); val img = liteFrame().lite!!
        val g = pool.generation; pool.release()
        pool.prefetch(img, "stale", g)
        assertFalse("stale prefetch allocated nothing", pool.held); assertEquals(0, pool.decodes); assertNull(pool.aheadKey)
        assertNull("stale bitmap() decodes nothing", pool.bitmap(img, "stale", g)); assertFalse(pool.held)

        val ex = Executors.newSingleThreadExecutor { Thread(it, "r3-decode") }; val on = ex.asCoroutineDispatcher()
        try {
            val port = Port(); val mc = mapWith(port, on)
            val a = liteFrame(); val b = liteFrame()
            mc.showL2Frame(a); val dec = mc.liteDecodes
            val decodeThread = ex.submit<Thread> { Thread.currentThread() }.get()
            val done = CountDownLatch(1); val holding = CountDownLatch(1); var blocked = false
            val holder = Thread {
                synchronized(mc.pool) {
                    holding.countDown()
                    // the decode ahead of b is dispatched and blocked on the pool's monitor; the release lands now
                    blocked = waitFor { decodeThread.state == Thread.State.BLOCKED }
                    mc.releaseLite()
                }
                done.countDown()
            }
            holder.start(); assertTrue(holding.await(5, TimeUnit.SECONDS))
            mc.showL2Frame(a, b)   // launches the decode ahead (it blocks on the monitor the holder has)
            assertTrue(done.await(10, TimeUnit.SECONDS))
            assertTrue("the prefetch was waiting for the pool when the release landed", blocked)
            ex.submit {}.get()     // the prefetch has run
            assertEquals("no decode after the release", dec, mc.liteDecodes)
            assertFalse("nothing re-allocated", mc.pool.held); assertNull(mc.pool.aheadKey)
        } finally { ex.shutdownNow() }
    }

    /** Gemini r2 #1: ON_DESTROY cancels the decode-ahead scope; nothing decodes afterwards. */
    @Test fun destroyCancelsTheDecodeAheadScope() = runBlocking {
        val port = Port(); val mc = mapWith(port)
        val a = liteFrame(); val b = liteFrame()
        mc.showL2Frame(a, b); mc.awaitAhead()
        assertTrue(mc.aheadActive)
        mc.onLifecycle(androidx.lifecycle.Lifecycle.Event.ON_DESTROY, V045MapSeamTest.FakeSink())
        assertFalse("decode-ahead scope cancelled on destroy", mc.aheadActive)
        assertFalse(mc.pool.held)
        val dec = mc.liteDecodes
        assertNull(mc.showL2Frame(b, a)); assertFalse("decode-ahead scope stays cancelled", mc.aheadActive)
        assertEquals("nothing decoded after destroy", dec, mc.liteDecodes); assertFalse(mc.pool.held)
        // 0.7.5 (N4): showL2Frame returns at map == null; call decodeAhead directly so the destroyed guard is reached
        mc.decodeAheadNow(b, a)
        assertEquals("destroyed guard: no prefetch after destroy", dec, mc.liteDecodes)
        assertNull("destroyed guard: aheadWanted stays clear", mc.aheadWanted)
        assertFalse(mc.pool.held)
    }

    /** Claude r2 M2 / Gemini r2 #2: on the newest (detail) frame the oldest archive frame is decoded ahead, so the step
     *  across the wrap is a decode-ahead hit, not a decode on the step. */
    @Test fun wrapAroundFromTheNewestFrameIsADecodeAheadHit() = runBlocking {
        val port = Port(); val mc = mapWith(port)
        val a = liteFrame(); val b = liteFrame(); val d = detailFrame(); port.uploadedKeys = setOf(d.key)
        val frs = listOf(a, b, d)
        for (i in frs.indices) { mc.showL2Frame(frs[i], Logic.Loop.aheadFrame(frs, i, true)); mc.awaitAhead() }
        assertEquals("on the newest frame, frame 0 asked for ahead", a.key, mc.aheadWanted)
        assertEquals("frame 0 decoded ahead during the newest frame's hold", a.key, mc.pool.aheadKey)
        val hits = mc.liteAheadHits
        assertEquals(a.key, mc.showL2Frame(a, b))
        assertEquals("the wrap step is served from the decode ahead", hits + 1, mc.liteAheadHits)
        mc.awaitAhead()
        // a detail frame as the next frame cancels and forgets the decode ahead
        mc.showL2Frame(b, d); assertNull(mc.aheadWanted)
    }

    /** Gemini r2 #3: `playing` keys the screen's frame effect, so unpausing on an archive frame re-runs it with the next
     *  frame and the decode ahead starts at once (without decoding the frame on screen again). */
    @Test fun unpauseOnAnArchiveFrameStartsDecodeAheadAtOnce() = runBlocking {
        val src = java.io.File("src/main/java/com/william/radar/nativeapp/MainActivity.kt").readText()
        assertTrue("the showL2Frame effect is keyed on playing",
            Regex("""LaunchedEffect\((rm|mc\.map), l2Wanted\?\.key, l2On, playing, uploadSeq\)""").containsMatchIn(src))
        val port = Port(); val mc = mapWith(port)
        val a = liteFrame(); val b = liteFrame(); val d = detailFrame(); port.uploadedKeys = setOf(d.key)
        val frs = listOf(a, b, d)
        mc.showL2Frame(a, Logic.Loop.aheadFrame(frs, 0, false))   // paused on archive frame 0
        assertNull("paused: nothing ahead", mc.aheadWanted); val dec = mc.liteDecodes
        mc.showL2Frame(a, Logic.Loop.aheadFrame(frs, 0, true))    // the effect re-run by the unpause
        assertEquals(b.key, mc.aheadWanted); mc.awaitAhead()
        assertEquals("frame on screen not decoded again; the next one decoded ahead", dec + 1, mc.liteDecodes)
        assertEquals(b.key, mc.pool.aheadKey)
        val hits = mc.liteAheadHits; mc.showL2Frame(b, d); assertEquals("first step after unpause is a hit", hits + 1, mc.liteAheadHits)
    }

    /** Claude r2 L1.1: the main thread never waits for the pool's monitor: with a decode holding it, re-running the
     *  effect on the same frame and stepping to the newest frame return at once. */
    @Test fun mainNeverWaitsForThePoolMonitor() = runBlocking {
        val port = Port(); val mc = mapWith(port)
        val a = liteFrame(); val b = liteFrame(); val d = detailFrame(); port.uploadedKeys = setOf(d.key)
        mc.showL2Frame(a, b); mc.awaitAhead()
        val holding = CountDownLatch(1); val free = CountDownLatch(1)
        val holder = Thread { synchronized(mc.pool) { holding.countDown(); free.await(10, TimeUnit.SECONDS) } }
        holder.start(); assertTrue(holding.await(5, TimeUnit.SECONDS))
        try {
            val t0 = System.nanoTime()
            assertEquals(a.key, mc.showL2Frame(a, b))           // frame-list update on the same frame
            assertEquals(d.key, mc.showL2Frame(d, a))           // the newest frame, decoding frame 0 ahead
            val ms = (System.nanoTime() - t0) / 1e6
            assertTrue("main returned while the pool was busy: $ms ms", ms < 500)
        } finally { free.countDown(); holder.join() }
        mc.awaitAhead(); assertEquals(a.key, mc.pool.aheadKey)
    }

    /** Claude r2 L1.3: decode-ahead jobs run one at a time in launch order, so an older job never overwrites the newest. */
    @Test fun decodeAheadRunsInLaunchOrder() = runBlocking {
        val port = Port(); val mc = mapWith(port)
        val a = liteFrame(); val next = List(6) { liteFrame() }
        mc.showL2Frame(a); val dec = mc.liteDecodes
        val holding = CountDownLatch(1); val free = CountDownLatch(1)
        val holder = Thread { synchronized(mc.pool) { holding.countDown(); free.await(10, TimeUnit.SECONDS) } }
        holder.start(); assertTrue(holding.await(5, TimeUnit.SECONDS))
        for (n in next) { mc.showL2Frame(a, n); Thread.sleep(20) }
        free.countDown(); holder.join()
        mc.awaitAhead()
        assertEquals("the newest request wins", next.last().key, mc.pool.aheadKey)
        assertTrue("at most the running job and the newest decoded: ${mc.liteDecodes - dec}", mc.liteDecodes - dec <= 2)
    }

    /** Gemini r2 #6 / Claude r2 nit: "opUser" is written once when the drag ends and only for the light maps. */
    @Test fun opacitySliderMarksTheUserSettingOnceForLightMaps() {
        val mainSrc = java.io.File("src/main/java/com/william/radar/nativeapp/MainActivity.kt").readText()
        val sheetSrc = java.io.File("src/main/java/com/william/radar/nativeapp/SettingsSheet.kt").readText()
        val slider = sheetSrc.substring(sheetSrc.indexOf("Slider(opacity,")).substringBefore("\n")
        val onChange = slider.substringBefore("valueRange")
        assertFalse("no prefs write per drag tick: $onChange", onChange.contains("opUser"))
        assertTrue("slider calls onOpacityDone on finish: $slider", slider.contains("onValueChangeFinished = onOpacityDone"))
        assertTrue("written on finish, light maps only",
            Regex("""onOpacityDone = \{ if \(base != Basemap\.DARK\) prefs\.edit \{ putBoolean\("opUser", true\) \} \}""").containsMatchIn(mainSrc))
    }

    /** Gemini r2 #4: the pool counters read from other threads are volatile. */
    @Test fun poolCountersAreVolatile() {
        for (f in listOf("decodes", "aheadHits")) assertTrue(f, java.lang.reflect.Modifier.isVolatile(LitePool::class.java.getDeclaredField(f).modifiers))
    }

    /** 0.7.5 (N3): Play/Pause mid-step on the same archive key must not decode again. */
    @Test fun bitmapReturnsShownWithoutRedecode() {
        val img = liteFrame().lite!!
        val pool = LitePool()
        val b1 = pool.bitmap(img, "k")
        assertNotNull(b1)
        val d = pool.decodes
        val b2 = pool.bitmap(img, "k")
        assertEquals("same key is not decoded again", d, pool.decodes)
        assertSame(b1, b2)
    }
}
