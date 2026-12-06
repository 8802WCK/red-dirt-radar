package com.william.radar.nativeapp

import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import androidx.lifecycle.Lifecycle
import org.junit.Assert.*
import org.junit.Test

/** v0.4.5 item 1: MapController is a real seam. These tests drive it with a fake [MapHost], [MapPort] and [LoopSink] —
 *  no MapLibre, no Android map — and check the API itself carries no MapLibre type. */
class V045MapSeamTest {
    class FakePort : MapPort {
        val calls = ArrayList<String>()
        override var frame = -1
        override var fadeMs = 0L
        override var displayedL2Key: String? = null
        override var gatePending = false
        override var onGatePending: ((Boolean) -> Unit)? = null
        var slots = emptyList<String>()
        var missingNext = emptyList<String>()
        override fun setComposite(on: Boolean, bust: Long, minutes: List<Int>, compValid: Long?, newestRelative: Boolean, looping: Boolean) { calls += "setComposite($on,$looping)" }
        override val frameCount get() = frameMinutes.size
        override var frameMinutes: List<Int> = emptyList()
        override fun hideComposite() { calls += "hideComposite" }
        override fun showFrame(i: Int) { calls += "showFrame($i)"; frame = i }
        override fun setBasemap(b: Basemap) { calls += "setBasemap($b)" }
        override fun setOpacity(o: Float) { calls += "setOpacity($o)" }
        override fun setChromeMargins(bottomPx: Int) { calls += "setChromeMargins($bottomPx)" }
        override fun setAlerts(json: String) { calls += "setAlerts" }
        override fun setAlertsVisible(v: Boolean, stmt: Boolean, watches: Boolean) { calls += "setAlertsVisible($v,$stmt,$watches)" }
        override fun setSpc(json: String) { calls += "setSpc" }
        override fun setSpcVisible(v: Boolean) { calls += "setSpcVisible($v)" }
        override fun setStorms(json: String?) { calls += "setStorms" }
        override fun setTrackMode(mode: Int, past: Boolean) { calls += "setTrackMode($mode,$past)" }
        override fun setMe(lat: Double, lon: Double) { calls += "setMe" }
        override fun setSite(site: String?, prod: String, bust: Long) { calls += "setSite($site)" }
        override fun setSiteVisible(v: Boolean) { calls += "setSiteVisible($v)" }
        override fun setRangeRing(lat: Double, lon: Double, rangeKm: Double?) { calls += "setRangeRing($rangeKm)" }
        override fun setL2Loop(all: List<Pair<String, List<Pair<L2.Tile, Bitmap>>>>?, shown: String?): Pair<List<String>, List<String>> {
            calls += "setL2Loop(${all?.map { it.first }},$shown)"
            if (all == null) { slots = emptyList(); displayedL2Key = null; return emptyList<String>() to emptyList() }
            val miss = all.map { it.first }.filter { it in missingNext }
            slots = all.map { it.first } - miss.toSet(); showL2(shown)
            return slots to miss
        }
        override fun showL2(key: String?) { calls += "showL2($key)"
            displayedL2Key = when { key == null -> null; key in slots -> key; else -> displayedL2Key?.takeIf { it in slots } } }
        override fun tickCompositeGate(now: Long) { calls += "tick($now)" }
        override fun setL2CoreLinear(on: Boolean) { calls += "coreLinear($on)" }   // v0.5.0 port member
        override fun compShown() = frame >= 0
        override fun camera(): Pair<Double, Double>? = 35.5 to -97.7
        override fun moveTo(lat: Double, lon: Double, zoom: Double?) { calls += "moveTo($zoom)" }
        override fun alertsAt(x: Float, y: Float): List<AlertInfo> = emptyList()
        override fun featuresAt(x: Float, y: Float): List<String> = listOf("feature@$x,$y")
        override fun debugAt(x: Float, y: Float): List<String> = emptyList()
        override fun rasterLayersShown(): List<String> = emptyList()
    }
    class FakeHost : MapHost {
        val calls = ArrayList<String>()
        var startCount = 0
        var onReady: ((MapPort) -> Unit)? = null; var onTap: ((MapTap) -> Unit)? = null; var onLong: ((MapTap) -> Unit)? = null; var onGesture: (() -> Unit)? = null
        override val view: View get() = throw UnsupportedOperationException("no view in a JVM test")
        override fun onStart() { calls += "start" }
        override fun onResume() { calls += "resume" }
        override fun onPause() { calls += "pause" }
        override fun onStop() { calls += "stop" }
        override fun onDestroy() { calls += "destroy" }
        override fun onLowMemory() { calls += "lowMemory" }
        override fun onSaveInstanceState(out: Bundle) { calls += "save" }
        override fun start(lat: Double, lon: Double, onGesture: () -> Unit, onTap: (MapTap) -> Unit, onLongPress: (MapTap) -> Unit, onReady: (MapPort) -> Unit) {
            startCount++; calls += "setup($lat,$lon)"; this.onReady = onReady; this.onTap = onTap; this.onLong = onLongPress; this.onGesture = onGesture }
    }
    class FakeSink : LoopSink {
        override var foreground = true
        var refreshes = 0
        val uploads = ArrayList<Pair<List<String>, List<String>>>()
        override fun refreshAll() { refreshes++ }
        override fun onL2Uploaded(uploaded: List<String>, missing: List<String>) { uploads += uploaded to missing }
    }
    private fun frame(): RadarVm.L2Frame = RadarVm.L2Frame(emptyList(), "KTLX", L2.REF, 0.5f, 0L, 0f, 212, Cut(1), 35.3, -97.3, IntArray(0), "", "id", true, "")

    @Test fun seamApiHasNoMapLibreTypes() {
        fun leaks(c: Class<*>): List<String> = (c.methods.flatMap { m -> (m.parameterTypes.toList() + m.returnType).map { "${c.simpleName}.${m.name}: ${it.name}" } } +
            c.constructors.flatMap { k -> k.parameterTypes.map { "${c.simpleName}(): ${it.name}" } }).filter { "org.maplibre" in it }
        for (c in listOf(MapController::class.java, MapPort::class.java, MapHost::class.java, LoopSink::class.java, CompositeTarget::class.java, MapTap::class.java))
            assertEquals("${c.simpleName} exposes MapLibre types", emptyList<String>(), leaks(c))
        assertTrue("RadarMap implements the port", MapPort::class.java.isAssignableFrom(RadarMap::class.java))
        assertTrue("MapLibreHost implements the host", MapHost::class.java.isAssignableFrom(MapLibreHost::class.java))
        assertTrue("RadarVm is the loop sink", LoopSink::class.java.isAssignableFrom(RadarVm::class.java))
    }

    @Test fun lifecycleForwardingAndRefreshOnReturn() {
        val h = FakeHost(); val s = FakeSink(); val mc = MapController(h)
        mc.onLifecycle(Lifecycle.Event.ON_START, s); mc.onLifecycle(Lifecycle.Event.ON_RESUME, s)
        assertEquals("foreground already: no refresh", 0, s.refreshes); assertTrue(mc.resumed)
        mc.onLifecycle(Lifecycle.Event.ON_PAUSE, s); assertFalse(mc.resumed)
        mc.onLifecycle(Lifecycle.Event.ON_STOP, s); assertFalse("stop clears foreground", s.foreground)
        mc.onLifecycle(Lifecycle.Event.ON_START, s); mc.onLifecycle(Lifecycle.Event.ON_RESUME, s)
        assertTrue(s.foreground); assertEquals("back from stop: exactly one refresh", 1, s.refreshes)
        mc.onLifecycle(Lifecycle.Event.ON_RESUME, s); assertEquals("a second resume does not refresh again", 1, s.refreshes)
        mc.onLowMemory(); mc.onSaveInstanceState(Bundle())
        assertEquals(listOf("start", "resume", "pause", "stop", "start", "resume", "resume", "lowMemory", "save"), h.calls)
    }

    @Test fun startRunsOnceAndPortArrivesWithGateMirror() {
        val h = FakeHost(); val mc = MapController(h); val taps = ArrayList<MapTap>(); var gestures = 0
        assertNull(mc.map); assertNull("no map yet: showL2 is a no-op", mc.showL2("f1"))
        mc.start(35.3, -97.3, { gestures++ }, { taps += it }, { taps += it.copy(x = -it.x) })
        mc.start(1.0, 2.0, {}, {}, {})
        assertEquals("map set up exactly once", 1, h.startCount); assertTrue(mc.started)
        val p = FakePort().apply { gatePending = true }
        h.onReady!!(p)
        assertSame(p, mc.map); assertTrue("gate state copied when the port arrives", mc.gatePending)
        p.onGatePending!!(false); assertFalse(mc.gatePending)
        p.onGatePending!!(true); assertTrue(mc.gatePending)
        h.onTap!!(MapTap(10f, 20f, 35.0, -97.0)); h.onLong!!(MapTap(3f, 4f, 35.1, -97.1)); h.onGesture!!()
        assertEquals(listOf(MapTap(10f, 20f, 35.0, -97.0), MapTap(-3f, 4f, 35.1, -97.1)), taps); assertEquals(1, gestures)
    }

    @Test fun destroyDropsThePortAndIgnoresLateCalls() {
        val h = FakeHost(); val s = FakeSink(); val mc = MapController(h)
        mc.start(0.0, 0.0, {}, {}, {})
        val p = FakePort(); h.onReady!!(p); p.onGatePending!!(true)
        mc.onLifecycle(Lifecycle.Event.ON_DESTROY, s)
        assertNull("no calls into a destroyed map", mc.map); assertFalse(mc.gatePending); assertNull(p.onGatePending)
        val n = h.calls.size
        mc.onLifecycle(Lifecycle.Event.ON_RESUME, s); mc.onLowMemory(); mc.onSaveInstanceState(Bundle()); mc.tickGate(5)
        assertEquals("host untouched after destroy", n, h.calls.size); assertFalse(p.calls.any { it.startsWith("tick") })
        mc.uploadLoop(s, listOf(frame()), true, null); assertTrue("no upload after destroy", s.uploads.isEmpty())
        // a style that finishes loading after destroy must not resurrect the map
        val h2 = FakeHost(); val mc2 = MapController(h2); mc2.start(0.0, 0.0, {}, {}, {})
        mc2.onLifecycle(Lifecycle.Event.ON_DESTROY, s); h2.onReady!!(FakePort()); assertNull(mc2.map)
    }

    @Test fun uploadLoopAndShowL2GoThroughThePort() {
        val h = FakeHost(); val s = FakeSink(); val mc = MapController(h)
        val f1 = frame(); val f2 = frame(); val f3 = frame()
        mc.uploadLoop(s, listOf(f1), true, f1.key); assertTrue("no map: nothing uploaded, sink not told", s.uploads.isEmpty())
        mc.start(0.0, 0.0, {}, {}, {}); val p = FakePort(); h.onReady!!(p)
        p.missingNext = listOf(f3.key)
        mc.uploadLoop(s, listOf(f1, f2, f3), true, f2.key)
        assertEquals(listOf(f1.key, f2.key) to listOf(f3.key), s.uploads.last())
        assertEquals(f2.key, mc.showL2(f2.key))
        assertEquals("unknown key keeps the shown frame (no blank)", f2.key, mc.showL2("nope"))
        assertEquals(f1.key, mc.showL2(f1.key)); assertNull(mc.showL2(null))
        mc.uploadLoop(s, listOf(f1, f2), false, f1.key)
        assertEquals("Level II off: loop cleared through the port", "setL2Loop(null,null)", p.calls.last { it.startsWith("setL2Loop") })
        assertEquals(emptyList<String>() to emptyList<String>(), s.uploads.last())
        mc.tickGate(1234); assertEquals("tick(1234)", p.calls.last())
    }

    @Test fun compositeSyncUsesThePort() {
        val h = FakeHost(); val mc = MapController(h)
        assertNull("no map: composite sync does nothing", mc.comp.set(true, 1, listOf(0, 10), 600_000L, false, true, true, 600_000L))
        mc.start(0.0, 0.0, {}, {}, {}); val p = FakePort().apply { frameMinutes = listOf(10, 0) }; h.onReady!!(p)
        val r = mc.comp.set(true, 1, listOf(10, 0), 600_000L, false, looping = true, showComp = true, shownScan = 600_000L)
        assertEquals("setComposite first, then the frame for the shown scan", listOf("setComposite(true,true)", "showFrame(1)"), p.calls)
        assertEquals(600_000L, r?.time)
    }

    @Test fun trimLevelsThatFreeTheMap() {
        assertFalse(MapController.trimFreesMap(5)); assertFalse(MapController.trimFreesMap(10))
        assertTrue(MapController.trimFreesMap(15)); assertFalse("UI_HIDDEN keeps caches (quick return)", MapController.trimFreesMap(20))
        assertTrue(MapController.trimFreesMap(40)); assertTrue(MapController.trimFreesMap(60)); assertTrue(MapController.trimFreesMap(80))
    }
}
