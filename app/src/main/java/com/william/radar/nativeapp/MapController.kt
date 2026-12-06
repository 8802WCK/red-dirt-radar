package com.william.radar.nativeapp

import android.content.Context
import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** v0.4.4: the map half of the screen, moved out of MainActivity.RadarScreen.
 *  v0.4.5: a real seam. MapController talks only to [MapHost] (the view + lifecycle) and [MapPort] (map operations) and
 *  to the view model through [LoopSink]; no MapLibre type appears in its API, so it is unit-tested with fakes
 *  (V045MapSeamTest). MapLibreHost below is the only MapLibre-aware piece besides RadarMap. */
class MapController(private val host: MapHost,
                    /** r1 (second 0.7.4 review, HIGH 1): where archive frames are decoded (never the main thread). */
                    private val decodeOn: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.Default) {
    /** Real map: MapView + RadarMap. [saved] = the MapView state from the activity's saved instance state, if any. */
    constructor(ctx: Context, saved: Bundle? = null) : this(MapLibreHost(ctx, saved))

    val view get() = host.view
    /** The style-ready map (null until the style loads, and again after ON_DESTROY). Compose state. */
    var map by mutableStateOf<MapPort?>(null); private set
    /** v0.4.4 (timers): mirrors MapPort.gatePending, so the 250 ms tick runs only while a gate is pending. */
    var gatePending by mutableStateOf(false); private set
    /** v0.4.4 (timers): screen resumed (the 15 s clock runs only then). */
    var resumed by mutableStateOf(true); private set
    /** v0.4.5: start() sets the map up once; a second call (recomposition, re-entry) is ignored. */
    var started = false; private set
    private var destroyed = false

    /** Lifecycle forwarding as 0.4.3/0.4.4 (map lifecycle + Level II foreground flag and refresh on return).
     *  v0.4.5: ON_DESTROY also drops the port, so nothing calls into a destroyed map afterwards. */
    fun onLifecycle(e: Lifecycle.Event, sink: LoopSink) {
        if (destroyed) return
        when (e) {
            Lifecycle.Event.ON_START -> host.onStart()
            Lifecycle.Event.ON_RESUME -> { resumed = true; host.onResume(); if (!sink.foreground) { sink.foreground = true; sink.refreshAll() } }
            Lifecycle.Event.ON_PAUSE -> { resumed = false; host.onPause() }
            Lifecycle.Event.ON_STOP -> { host.onStop(); sink.foreground = false }
            // r1 (second 0.7.4 review, LOW 11): the archive pixels/bitmap and the map's streaming texture go too
            // r3 (Gemini r2 #1): the decode-ahead scope is cancelled too, so nothing decodes for a destroyed screen
            Lifecycle.Event.ON_DESTROY -> { releaseLite(); aheadScope.cancel(); destroyed = true; resumed = false; map?.onGatePending = null; map = null; gatePending = false; host.onDestroy() }
            else -> {}
        }
    }
    /** v0.4.5 (parked item): MapView.onLowMemory, forwarded from the activity's memory callbacks. */
    fun onLowMemory() { if (!destroyed) host.onLowMemory() }
    /** v0.4.5 (parked item): MapView.onSaveInstanceState, forwarded from the activity. */
    fun onSaveInstanceState(out: Bundle) { if (!destroyed) host.onSaveInstanceState(out) }

    /** Map setup (style, gestures, start camera, tap / long-press). Runs once. */
    fun start(lat: Double, lon: Double, onGesture: () -> Unit, onTap: (MapTap) -> Unit, onLongPress: (MapTap) -> Unit) {
        if (started || destroyed) return
        started = true
        host.start(lat, lon, onGesture, onTap, onLongPress) { p ->
            if (destroyed) return@start
            p.onGatePending = { pending -> gatePending = pending }
            gatePending = p.gatePending
            map = p
        }
    }

    /** Frames are uploaded once when they enter the loop (bitmaps dropped after upload, re-rendered on demand). */
    fun uploadLoop(sink: LoopSink, frames: List<RadarVm.L2Frame>, l2On: Boolean, shownKey: String?) {
        val r = map ?: return
        // v0.7.4: archive frames have no GPU slot (showL2Frame streams them through one)
        val (up, missing) = r.setL2Loop(if (l2On) frames.filter { !it.isLite }.map { it.key to it.tiles } else null, if (l2On) shownKey else null)
        sink.onL2Uploaded(up, missing)
    }
    /** Show the wanted Level II frame; returns the key the map actually displays (may lag while uploading). */
    fun showL2(key: String?): String? { val r = map ?: return null; r.showL2(key); return r.displayedL2Key }
    /** v0.7.4 (long loops): show a loop frame. A detail frame = [showL2]; an archive frame is decoded into the pooled
     *  pixels and bitmap ([LitePool]) and handed to the map's one streaming slot, the detail slots go transparent.
     *  Returns the key on screen. */
    suspend fun showL2Frame(f: RadarVm.L2Frame?, next: RadarVm.L2Frame? = null): String? = liteLock.withLock {
        val r = map ?: return@withLock null
        val img = f?.lite; val t = f?.liteTile
        if (img == null || t == null) {
            // r1 (second 0.7.4 review, MEDIUM 8): the detail frame first; the archive layer is hidden only once a detail
            // frame is on screen (or nothing is wanted). 0.7.4 hid it first, so a detail frame not uploaded yet left
            // the map blank at the archive → detail step
            r.showL2(f?.key)
            val shown = r.displayedL2Key
            // r3 (Claude r2 M2 / Gemini r2 #2): the newest (detail) frame's 1.5 s hold decodes archive frame 0 ahead, so the
            // loop wrap is served from the decode ahead instead of decoding frame 0 on the step
            decodeAhead(f, next)
            if (shown != null || f == null || liteKey == null) { r.showL2Lite(null, null); liteKey = null; return@withLock shown }
            return@withLock liteKey
        }
        // r1 (second 0.7.4 review, HIGH 1): the frame already in the streaming slot is not decoded again (every backfill
        // / poll update of the frame list re-ran this effect), and a new one is decoded off the main thread
        if (f.key != liteKey) {
            // r3 (Gemini r2 #1, Claude r2 L1.2): the pool generation is captured before the decode; a releaseLite() while
            // it runs bumps it, so a bitmap the release recycled is never handed to the map and nothing is decoded ahead
            val g = gen
            // 0.7.5 (Gemini r3): clear aheadWanted before withContext so a cancel mid-decode cannot leave a stale want
            if (aheadWanted == f.key) aheadWanted = null
            val bmp = withContext(decodeOn) { lite.bitmap(img, f.key, g) }
            if (map !== r || g != gen || bmp == null) return@withLock null
            r.showL2Lite(t, bmp); liteKey = f.key
        }
        if (aheadWanted == f.key) aheadWanted = null
        r.showL2(null)
        decodeAhead(f, next)
        f.key
    }
    /** r2 (William's RadarScope side-by-side: 200 frames at 100 ms a step): the next archive frame is decoded into the
     *  pool's second bitmap while this one shows, so the step to it only hands the bitmap over (no decode on the step).
     *  r3 (Claude r2 L1.1): the key wanted ahead is kept here, on the caller's (main) side, so the main thread never
     *  takes the pool's monitor (r2 read LitePool.aheadKey, which waited for a decode in progress). A next frame with
     *  no archive image (a detail frame) cancels the job (Gemini r2 #2). */
    /** 0.7.5 (N4): tests call this after destroy so the [destroyed] guard is reached (showL2Frame returns at map == null). */
    internal fun decodeAheadNow(f: RadarVm.L2Frame?, next: RadarVm.L2Frame?) = decodeAhead(f, next)
    private fun decodeAhead(f: RadarVm.L2Frame?, next: RadarVm.L2Frame?) {
        val img = next?.lite
        if (img == null) { aheadJob?.cancel(); aheadJob = null; aheadWanted = null; return }
        if (destroyed || next.key == f?.key || aheadWanted == next.key) return
        aheadJob?.cancel()
        aheadWanted = next.key; val g = gen
        aheadJob = aheadScope.launch { lite.prefetch(img, next.key, g) }
    }
    /** r3 (Claude r2 L1.3): one decode-ahead at a time, in launch order (an older job can no longer overwrite a newer
     *  prefetch); cancelled in ON_DESTROY (Gemini r2 #1). */
    private val aheadScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + decodeOn.limitedParallelism(1))
    private var aheadJob: kotlinx.coroutines.Job? = null
    /** r3: the archive frame asked for ahead (main side; null = none). */
    internal var aheadWanted: String? = null; private set
    /** r3: the pool generation; [releaseLite] bumps it, decodes started under an older one are dropped. Main side. */
    private var gen = 0
    /** r3 (tests): the decode-ahead scope is still live (false after ON_DESTROY). */
    internal val aheadActive: Boolean get() = aheadScope.isActive
    /** r3 (tests): wait for the decode ahead in flight, if any. */
    internal suspend fun awaitAhead() { aheadJob?.join() }
    /** r3 (tests): the archive pool. */
    internal val pool: LitePool get() = lite
    /** r2: archive steps served from the frame decoded ahead (tests). */
    val liteAheadHits: Int get() = lite.aheadHits
    /** r1 (second 0.7.4 review, LOW 11): Level II off / destroy: the map's archive source and texture are removed and the
     *  pooled pixels, index array, inflater and bitmap (~3.6 MB) are freed.
     *  r3 (Gemini r2 #1, Claude r2 L1.2): the generation is bumped first, so a decode or a decode ahead already running
     *  or queued is dropped (it allocates nothing after the release and nothing it made reaches the map). */
    fun releaseLite() { gen++; aheadJob?.cancel(); aheadJob = null; aheadWanted = null; map?.dropL2Lite(); liteKey = null; lite.release(gen) }
    private val lite = LitePool()
    /** One archive decode / hand-over at a time (the bitmap is reused; MapLibre copies it in setImage). */
    private val liteLock = kotlinx.coroutines.sync.Mutex()
    /** The archive frame in the streaming slot (null = slot hidden). */
    var liteKey: String? = null; private set
    /** Archive decodes so far (tests). */
    val liteDecodes: Int get() = lite.decodes
    /** The thread of the last archive decode (tests). */
    val liteDecodeThread: String? get() = lite.lastThread

    /** v0.5.0: core-tile display filtering for the frame on screen (bilinear only for smoothed REF/SW). */
    fun coreFilter(smooth: Boolean, prod: Int) { map?.setL2CoreLinear(RenderMode.coreLinear(smooth, prod)) }
    /** v0.4.4-r2: composite rebuild + loop sync (CompositeSync, unit-tested against a fake map). */
    val comp = CompositeSync { map }
    fun tickGate(now: Long = System.currentTimeMillis()) { map?.tickCompositeGate(now) }

    companion object {
        /** v0.4.5: which onTrimMemory levels free the map's caches: RUNNING_CRITICAL (15, pre-Android 14) and BACKGROUND
         *  (40) or worse. UI_HIDDEN (20) does not: the user may come straight back. */
        fun trimFreesMap(level: Int): Boolean = level == 15 || level >= 40
    }
}

/** v0.4.5: the MapLibre side of [MapHost]: MapView + lifecycle, and the 0.4.3/0.4.4 getMapAsync setup unchanged (no
 *  rotate/tilt, attribution margins, start camera on the site, the dark style, then RadarMap). */
class MapLibreHost(private val ctx: Context, saved: Bundle? = null) : MapHost {
    private val mapView: MapView = MapView(ctx).also { it.onCreate(saved) }
    override val view get() = mapView
    override fun onStart() = mapView.onStart()
    override fun onResume() = mapView.onResume()
    override fun onPause() = mapView.onPause()
    override fun onStop() = mapView.onStop()
    override fun onDestroy() = mapView.onDestroy()
    override fun onLowMemory() = mapView.onLowMemory()
    override fun onSaveInstanceState(out: Bundle) = mapView.onSaveInstanceState(out)
    override fun start(lat: Double, lon: Double, onGesture: () -> Unit, onTap: (MapTap) -> Unit, onLongPress: (MapTap) -> Unit, onReady: (MapPort) -> Unit) {
        mapView.getMapAsync { m ->
            m.uiSettings.isRotateGesturesEnabled = false; m.uiSettings.isTiltGesturesEnabled = false
            m.uiSettings.setAttributionMargins(16, 0, 0, 260); m.uiSettings.setLogoMargins(16, 0, 0, 260)
            m.cameraPosition = CameraPosition.Builder().target(LatLng(lat, lon)).zoom(RadarVm.START_ZOOM).build()
            m.addOnCameraMoveStartedListener { reason -> if (reason == 1) onGesture() } // REASON_API_GESTURE
            m.setStyle(Style.Builder().fromJson(RadarMap.styleJson(runCatching { ctx.assets.open("ofm_dark.json").bufferedReader().readText() }.getOrNull()))) { st ->
                onReady(RadarMap(m, st)) }
            fun tap(ll: LatLng): MapTap { val pt = m.projection.toScreenLocation(ll); return MapTap(pt.x, pt.y, ll.latitude, ll.longitude) }
            m.addOnMapClickListener { ll -> onTap(tap(ll)); true }
            m.addOnMapLongClickListener { ll -> onLongPress(tap(ll)); true }
        }
    }
}

/** v0.7.4: one pixel array, one index scratch and one bitmap reused for every archive frame shown (no allocation per
 *  loop step; MapLibre copies the bitmap when it is handed over). */
class LitePool {
    /** r2: two slots, the one on screen and the one decoded ahead ([prefetch]); a step to the frame decoded ahead swaps
     *  them (the map copied the old one in setImage, so it is free for the next decode ahead). */
    private class Slot { var px = IntArray(0); var bmp: android.graphics.Bitmap? = null; var key: String? = null
        fun drop() { px = IntArray(0); bmp?.recycle(); bmp = null; key = null } }
    private var shown = Slot(); private var ahead = Slot()
    private var scratch = ByteArray(0)
    /** r1 (second 0.7.4 review, opt 13): one Inflater for every decode (ended in [release]). */
    private var inf: java.util.zip.Inflater? = null
    /** r3 (Gemini r2 #4): written under the monitor, read from any thread. */
    @Volatile var decodes = 0; private set
    /** r2: steps served from the slot decoded ahead. */
    @Volatile var aheadHits = 0; private set
    /** r3: bumped by [release]; [bitmap] / [prefetch] with another generation do nothing (a release won the race). */
    var generation = 0; private set
    /** r3 (tests): called inside a decode, under the monitor. */
    @Volatile internal var decodeHook: (() -> Unit)? = null
    val aheadKey: String? @Synchronized get() = ahead.key
    @Volatile var lastThread: String? = null; private set
    private fun decode(img: LiteImage, s: Slot): android.graphics.Bitmap {
        val n = img.w * img.h
        if (s.px.size != n) s.px = IntArray(n)
        if (scratch.size != n) scratch = ByteArray(n)
        decodes++; lastThread = Thread.currentThread().name; decodeHook?.invoke()
        val p = img.decodeInto(s.px, scratch, inf ?: java.util.zip.Inflater().also { inf = it })
        val b = s.bmp?.takeIf { it.width == img.w && it.height == img.h && !it.isRecycled } ?: androidx.core.graphics.createBitmap(img.w, img.h).also { s.bmp = it }   // r1: KTX (lint UseKtx); ARGB_8888 default
        b.setPixels(p, 0, img.w, 0, 0, img.w, img.h)
        return b
    }
    /** r1 (second 0.7.4 review, LOW 11): drop the pixels, the index array, the bitmaps and the inflater.
     *  r3: [gen] = the new generation (default: the next one). */
    @Synchronized fun release(gen: Int = generation + 1) { generation = gen; shown.drop(); ahead.drop(); scratch = ByteArray(0); inf?.end(); inf = null }
    val held: Boolean @Synchronized get() = shown.bmp != null || shown.px.isNotEmpty() || ahead.bmp != null || ahead.px.isNotEmpty()
    /** The bitmap for [img]: the slot decoded ahead when it holds [key] (no decode), else decoded now.
     *  r3: null when [gen] is not the pool's generation (released since the caller asked): nothing is decoded. */
    @Synchronized fun bitmap(img: LiteImage, key: String? = null, gen: Int = generation): android.graphics.Bitmap? {
        if (gen != generation) return null
        // 0.7.5 (N3, Claude r3): already showing this key — return it, do not decode again (Play/Pause mid-step)
        if (key != null && shown.key == key) shown.bmp?.takeIf { !it.isRecycled }?.let { return it }
        if (key != null && ahead.key == key) { ahead.bmp?.takeIf { !it.isRecycled }?.let { b -> aheadHits++; val s = shown; shown = ahead; ahead = s; ahead.key = null; return b } }
        val b = decode(img, shown); shown.key = key; return b
    }
    /** r2: decode [img] into the second slot ahead of its step.
     *  r3 (Gemini r2 #1, Claude r2 L1.2): a prefetch queued before a release allocates nothing after it. */
    @Synchronized fun prefetch(img: LiteImage, key: String, gen: Int = generation) { if (gen != generation || ahead.key == key) return; ahead.key = null; decode(img, ahead); ahead.key = key }
}
