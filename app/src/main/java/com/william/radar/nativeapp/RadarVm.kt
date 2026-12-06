package com.william.radar.nativeapp

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.graphics.Bitmap
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** All network loading + refresh loops live here (viewModelScope), never in composition scopes.
 *  Loops survive sheets/recomposition/rotation; they idle while the app is in the background. */
class RadarVm : ViewModel(), LoopSink {
    var compValid by mutableStateOf<Long?>(null); private set
    var compBust by mutableStateOf(0L); private set
    /** v0.3.6.3 (review item 4): newest composite frame from IEM's relative "latest" layer because the timestamped tile for
     *  that time failed or was empty (Logic.compNewestFallback). Checked once per new composite time, one z3 tile. */
    var compNewestRel by mutableStateOf(false); private set
    var siteValid by mutableStateOf<Long?>(null); private set
    var siteKey by mutableStateOf(""); private set   // "SITE|PROD|bust", "" = off
    var alertsJson by mutableStateOf<String?>(null); private set
    var alertCount by mutableIntStateOf(0); private set
    var alertsAt by mutableStateOf<Long?>(null); private set
    var spcJson by mutableStateOf<String?>(null); private set
    var spcAt by mutableStateOf<Long?>(null); private set
    var spcMax by mutableStateOf(""); private set
    var err by mutableStateOf(""); private set
    /** Written on the main thread (lifecycle), read by the refresh loops on Dispatchers.Default: @Volatile so a loop sees
     *  the change on its next tick (v0.3.2, review finding 4; v0.3.1 had a plain field with no visibility guarantee). */
    @Volatile override var foreground = true

    // ---------- Level II ----------
    class L2Frame(tiles: List<Pair<L2.Tile, Bitmap>>, val icao: String, val prod: Int, val el: Float, val scan: Long, val nyq: Float, val vcp: Int,
                  val cut: Cut, val lat: Double, val lon: Double, val ai: IntArray, val stats: String, val id: String, val full: Boolean, val sig: String,
                  /** Nyquist range over the sweep (TDWR alternates PRFs radial to radial), whether it was estimated, whether
                   *  VEL came already unfolded by the radar, and scan-end → decoded-on-phone latency (null = unknown). */
                  val nyqLo: Float = nyq, val nyqHi: Float = nyq, val nyqEst: Boolean = false, val radarUnfolded: Boolean = false, val latencyMs: Long? = null,
                  /** v0.4.4: drawn with the interference mask applied (the tap readout says "filtered" on masked gates). */
                  val filter: Boolean = true,
                  /** v0.5.0: drawn by the Smooth renderer (false = Classic, including a smooth draw that fell back). */
                  val smooth: Boolean = false,
                  /** v0.7.3 (DIAG Q1): the cut's VCP commanded angle (Message 5), null without one; the header prints it
                   *  (Logic.elLabel) instead of the measured mean [el], which wobbles 0.44–0.48° on a 0.48° cut. */
                  val cmdEl: Float? = null,
                  /** v0.7.4 (long loops): an archive-tier frame: one compressed [LoopTiers.LITE_PX]² image over the whole
                   *  disk ([liteTile]), no bitmaps, a metadata-only [cut] and no [ai] (no tap readout). null = detail frame. */
                  val lite: LiteImage? = null, val liteTile: L2.Tile? = null, rangeKmIn: Double? = null,
                  /** 0.7.6: drawn with dual-pol non-weather (CC) mask applied. */
                  val nonWeather: Boolean = false) {
        /** Unique per rendered frame: the map keeps one GPU slot per key (RadarMap.setL2Loop). */
        val key: String = "f" + SEQ.incrementAndGet()
        /** Bitmaps until the map has copied them to the GPU (v0.3.6: then dropped, ~80 MB for a 10-frame loop). */
        @Volatile var tiles: List<Pair<L2.Tile, Bitmap>> = tiles; private set
        val released get() = tiles.isEmpty()
        val isLite: Boolean get() = lite != null
        fun release() { tiles = emptyList() }
        /** v0.3.6: how far this sweep reaches (km) for the shown product, from the gate geometry (composite hiding). */
        val rangeKm: Double by lazy { rangeKmIn ?: cut.radials.firstNotNullOfOrNull { it.moms.getOrNull(L2.momentOf(prod)) }?.let { (it.first + it.ng.toDouble() * it.gs) / 1000.0 } ?: 0.0 }
        companion object { private val SEQ = java.util.concurrent.atomic.AtomicLong() }
    }
    /** Loop frames oldest → newest; the newest is full resolution (250 m/px core), older ones 500 m/px to keep memory sane. */
    var l2Frames by mutableStateOf<List<L2Frame>>(emptyList()); private set
    val l2Frame: L2Frame? get() = l2Frames.lastOrNull()
    var l2Tilts by mutableStateOf<List<Float>>(emptyList()); private set
    var l2Status by mutableStateOf(""); private set
    /** While the loop's older frames are still downloading: (frames on screen, frames wanted). */
    var l2Loading by mutableStateOf<Pair<Int, Int>?>(null); private set
    /** 0.7.14 (item 1): newest scan of last session's saved loop while it is on screen (until the live loop has loaded). */
    var l2FromSnap by mutableStateOf<Long?>(null); private set
    /** 0.7.14: the saved-loop frames merged into [l2Frames] (main thread writes; the poll reads). */
    @Volatile private var snapFrames: List<L2Frame> = emptyList()
    private val snapLites = HashMap<String, LiteImage>(); @Volatile private var snapSavedNewest = 0L; @Volatile private var snapSavedCount = 0; @Volatile private var snapSavedAt = 0L
    private fun withSnap(real0: List<L2Frame>): List<L2Frame> { val real = Logic.Loop.forSite(real0, l2Icao) { it.icao }; val sf = Logic.Loop.forSite(snapFrames, l2Icao) { it.icao }
        return if (sf.isEmpty()) real else LoopSnap.merge(sf, real, loopN) { it.scan } }
    /** Main thread: the live loop is complete (or the settings changed): saved frames leave the list. */
    /** 0.7.15 (A): key + settings of the saved loop on screen ("" = none). */
    private var snapShown = ""
    private fun snapId(icao: String, prod: Int, tilt: Float) = "${LoopSnap.key(icao, prod, tilt)}|${snapSig(prod, tilt)}"
    @Volatile private var snapWhyLast = ""
    /** r2 (Gemini Medium): called from the poll and the loop-snap thread. */
    @Synchronized private fun snapWhy(w: String) { if (w != snapWhyLast) { snapWhyLast = w; if (w.isNotEmpty()) log.add("saved loop: $w") } }
    /** r2 (Claude #8 / Gemini Medium): the save thread and its Deflater are released with the ViewModel. */
    // r3 (Claude #3): ViewModel.onCleared is empty, so super is not called (lint EmptySuperCall); the Deflater is ended
    // only if one was ever made (r2's `by lazy` made one just to end it)
    // r4 (Gemini): public (a test calls it); `cleared` is set under snapLock, so a draw that finishes after onCleared cannot
    // make a new Deflater that nobody ends (withSnapDeflater returns null then)
    public override fun onCleared() { snapJob?.cancel(); snapExec.close(); synchronized(snapLock) { cleared = true; snapDeflater?.end(); snapDeflater = null } }
    private var cleared = false
    /** r4: runs [block] with the shared snapshot Deflater under the lock; null (block not run) once the ViewModel is cleared. */
    internal fun <T> withSnapDeflater(block: (java.util.zip.Deflater) -> T): T? = synchronized(snapLock) {
        if (cleared) null else block(snapDeflater ?: java.util.zip.Deflater(java.util.zip.Deflater.BEST_SPEED).also { snapDeflater = it }) }
    /** 0.7.15 (I): saves run one at a time on a low-priority thread, outside l2Lock. */
    private val snapExec = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "loop-snap").apply { priority = Thread.MIN_PRIORITY; isDaemon = true } }.asCoroutineDispatcher()
    @Volatile private var snapJob: Job? = null
    internal var snapInBackground = true
    private val snapLock = Any()
    private var snapDeflater: java.util.zip.Deflater? = null
    /** r3 (Claude #3): a failed save waits 60 s before the next try (r2 retried every poll). */
    @Volatile internal var snapFailAt = Long.MIN_VALUE / 2
    private var snapIdx = ByteArray(0)
    private fun dropSnap() {
        val sf = snapFrames; l2FromSnap = null; snapShown = ""; if (sf.isEmpty()) return
        snapFrames = emptyList(); val ids = sf.toHashSet(); l2Frames = l2Frames.filter { it !in ids }
    }
    internal fun snapSig(prod: Int, tilt: Float, ca: Boolean = clearAir, nw: Boolean = nonWeather, flt: Boolean = filterOn) = "$prod/$tilt/flt=$flt${caTag(prod, ca)}${nwTag(prod, nw)}/dl=$dealias/m=$manualMotion/ts=$tdwrScans/st=$loopStep/lt=${LoopTiers.LITE_PX}x${LoopTiers.LITE_KM.toInt()}"
    /** 0.7.14: last session's loop for this site / product / tilt / settings, shown before the first live frame. */
    private suspend fun loadSnap(icao: String, prod: Int, tilt: Float, n: Int) {
        val d = LoopSnap.dir ?: return
        if (prod == L2.P_SRV || n <= 1) { snapWhy("none for ${if (n <= 1) "a 1-frame loop" else "SRV"}"); return }
        val sig = snapSig(prod, tilt); val now = System.currentTimeMillis()
        val window = Logic.Loop.backfillSpan(n, loopStep) + loopStep + 10 * 60_000L
        val s = withContext(Dispatchers.IO) { LoopSnap.read(d, LoopSnap.key(icao, prod, tilt), sig, now, window) } ?: run { snapWhy(LoopSnap.lastWhy); return }
        if (s.frames.size < 2) { snapWhy("only ${s.frames.size} saved frame in the window"); return }
        val tile = LoopTiers.liteTile(s.lat, s.lon)
        val fr = s.frames.takeLast(n).map { f -> L2Frame(emptyList(), icao, prod, f.el, f.scan, f.nyq, f.vcp, Stubs.cutAt(f.elNum, f.el, f.scan), s.lat, s.lon, IntArray(0),
            "saved frame (last session) · ${f.img.bytes / 1000} kB", "snap/${f.scan}", false, "snap", filter = filterOn, cmdEl = f.cmdEl,
            lite = f.img, liteTile = tile, rangeKmIn = f.rangeKm, nonWeather = prod == L2.REF && nonWeather) }
        post { if (l2On && l2Icao == icao && l2Prod == prod && l2Tilt == tilt && l2Frames.isEmpty()) {
            snapFrames = fr; snapShown = snapId(icao, prod, tilt); l2FromSnap = fr.last().scan; l2Frames = fr; log.add("saved loop: ${fr.size} frames shown while loading (⏱ +${System.currentTimeMillis() - loadT0} ms)") } }
    }
    /** 0.7.14: saves the loaded loop (archive images as they are; detail frames drawn once as archive images, cached). */
    private suspend fun saveSnap(icao: String, prod: Int, tilt: Float) {
        val d = LoopSnap.dir ?: run { snapWhy("not saved (no cache folder)"); return }
        if (icao != l2Icao) { snapWhy("not saved (site changed)"); return }   // 0.8.5: a save of the old site never writes into the new one
        lastSnapArgs = Triple(icao, prod, tilt)   // 0.8.3 (Gemini r3 M2): allowThumbWrite re-runs this save
        if (prod == L2.P_SRV) { snapWhy("not saved for SRV"); return }
        if (snapFrames.isNotEmpty() || l2Loading != null) { snapWhy("not saved yet (loop still loading)"); return }
        val fr = ArrayList(l2Frames); if (fr.size < 2) { snapWhy("not saved (${fr.size} frame)"); return }
        val newest = fr.last().scan; val now = System.currentTimeMillis()
        if (newest == snapSavedNewest && (fr.size == snapSavedCount || now - snapSavedAt < 60_000L)) return
        // r3 (Claude #3): a cancelled save may still be drawing its frame: nothing is queued behind it
        if (snapJob?.isCompleted == false) return
        if (now - snapFailAt < 60_000L) return
        // r2 (Claude #8 / Gemini Medium): the drawing settings are taken together with the signature they are saved under
        // r3 (Claude #4): each setting read once; the signature is built from those same values
        val ca = clearAir; val nw = nonWeather; val flt = filterOn; val sig = snapSig(prod, tilt, ca, nw, flt)
        // 0.7.15 (I, Claude #8 / Gemini #6): drawing the detail frames as archive images and the file write run on a
        // low-priority thread outside l2Lock (0.7.14 held the lock, so the next live poll waited for them)
        val work: suspend () -> Unit = work@{
            val out = ArrayList<LoopSnap.Frame>(fr.size); val keys = HashSet<String>()
            // r4 (Gemini): settings checks first and WITHOUT the back-off (a transient mismatch is not a failure); only a real
            // draw / write failure sets snapFailAt (r3 set it at the start of every save, so a skipped one blocked the next site)
            for (f in fr) {
                if (f.icao != icao || f.prod != prod || f.id.startsWith("snap/")) { snapWhy("not saved (mixed frames)"); return@work }
                if (sigDisagrees(f.sig, ca, nw, flt)) { snapWhy("not saved (a frame was drawn with other settings)"); return@work }
            }
            for (f in fr) {
                kotlin.coroutines.coroutineContext.ensureActive()   // r3 (Claude #3): a cancelled save stops at the next frame
                val k = "${f.icao}|${f.id}|${f.sig}"; keys += k
                val img = f.lite ?: synchronized(snapLites) { snapLites[k] } ?: liteOf(f, ca)?.also { synchronized(snapLites) { snapLites[k] = it } } ?: run { snapFailAt = now; snapWhy("not saved (a frame could not be drawn)"); return@work }
                out += LoopSnap.Frame(f.scan, f.el, f.cmdEl, f.cut.elNum, f.nyq, f.vcp, f.rangeKm, img)
            }
            synchronized(snapLites) { snapLites.keys.retainAll(keys) }
            val snap = LoopSnap.Snap(LoopSnap.key(icao, prod, tilt), sig, fr.last().lat, fr.last().lon, now, out)
            kotlin.coroutines.coroutineContext.ensureActive()
            val ok = LoopSnap.write(d, snap)
            snapFailAt = if (ok) Long.MIN_VALUE / 2 else now
            // r2 (Claude #8): marked saved only once written (0.7.15 marked it before, so a failed draw blocked a retry)
            if (ok) { snapSavedNewest = newest; snapSavedCount = fr.size; snapSavedAt = now }
            // 0.8.0 (C3): the widget's thumbnail is the newest saved frame (no extra download; written with the loop)
            // 0.8.1: only when a widget is placed (Gemini), into the widget's own folder (Claude r1 M7), with the radar's position
            if (ok && widgetThumbs && widgetPlaced()) out.lastOrNull()?.let { lf -> if (RadarWidget.saveThumb(lf.img)) onSnapSaved?.invoke(lf.scan, icao, snap.lat, snap.lon) }
            snapWhy(""); log.add("saved loop: ${out.size} frames ${if (ok) "written" else "not written"}")
        }
        if (snapInBackground) snapJob = viewModelScope.launch(snapExec) { try { work() } catch (e: CancellationException) { snapFailAt = Long.MIN_VALUE / 2; throw e } catch (e: Exception) { snapFailAt = now; log.add("saved loop not written: ${e.message}") } }
        else withContext(Dispatchers.IO) { work() }
    }
    /** 0.8.0 (C3): called (save thread) after the widget thumbnail was written: (newest scan, radar). */
    /** 0.8.2 (Gemini r2 M2): a widget was placed after the last save: let the next save through the throttle (writes the thumbnail). */
    /** 0.8.3 (Gemini r3 M2): ... and (when a loop was already handled) saves right away instead of waiting for the next poll. */
    fun allowThumbWrite(): kotlinx.coroutines.Job? { snapSavedNewest = 0L; val a = lastSnapArgs ?: return null
        return viewModelScope.launch { try { snapNow(a.first, a.second, a.third) } catch (e: CancellationException) { throw e } catch (e: Exception) { log.add("saved loop not written: ${e.message}") } } }
    @Volatile internal var lastSnapArgs: Triple<String, Int, Float>? = null
    /** Test seam: what allowThumbWrite runs (the real save). */
    internal var snapNow: suspend (String, Int, Float) -> Unit = { i, p, t -> saveSnap(i, p, t) }
    @Volatile var onSnapSaved: ((Long, String, Double, Double) -> Unit)? = null
    /** 0.8.1 (Gemini): is a widget on the home screen (the app sets it; tests leave it true)? */
    @Volatile var widgetPlaced: () -> Boolean = { true }
    internal var widgetThumbs = true
    /** r3 (Claude #4): a frame whose render signature names other clear-air / non-weather / filter settings. */
    internal fun sigDisagrees(sig: String, ca: Boolean, nw: Boolean, flt: Boolean): Boolean =
        ("/ca=" in sig && Logic.sigClearAir(sig) != ca) || ("/nw=" in sig && Logic.sigNonWeather(sig) != nw) ||
            (FLT.find(sig)?.groupValues?.get(1)?.let { it != flt.toString() } ?: false)
    private val FLT = Regex("/f=(true|false)")
    private suspend fun liteOf(f: L2Frame, ca: Boolean = clearAir): LiteImage? = try {
        val m = L2.momentOf(f.prod); val c = f.cut
        val mo = c.radials.firstNotNullOfOrNull { it.moms.getOrNull(m) }
        if (mo == null) null else {
            val t = LoopTiers.liteTile(f.lat, f.lon)
            // 0.7.15 (I): the frame's own azimuth index (0.7.14 built it again) and one reused Deflater + index buffer
            val ai = if (f.ai.size == L2.AZ_BINS) f.ai else L2.azIndex(c)
            CpuRenderer.draw(listOf(t), c, m, f.lat, f.lon, L2.lut(f.prod, mo, L2.floorFor(f.prod, ca)), ai, f.filter, f.nonWeather, ca)
            withSnapDeflater { dfl -> if (snapIdx.size < t.w * t.h) snapIdx = ByteArray(t.w * t.h); LiteImage.encode(t.px, t.w, t.h, dfl, snapIdx) }
        }
    } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
    /** 0.7.8 (Scope 1): background non-weather filter fill-in progress (filtered, total) while a long REF loop plays. */
    var l2FilterLoading by mutableStateOf<Pair<Int, Int>?>(null); private set
    /** 0.7.8 (Scope 1): loops >= this many frames start playing immediately with archive frames unfiltered, then fill behind. */
    internal var fastStartMinFrames = Int.MAX_VALUE   // 0.7.8-r2 (Claude B1-B3): fast-start deferred to 0.7.9
    @Volatile private var fastStartDeferNw = false
    var motionAuto by mutableStateOf<L2.Motion?>(null); private set
    private var motionAutoAt = 0L; private var motionAutoKey = ""
    private var l2On = false; private var l2Icao = ""; private var l2Prod = L2.REF; private var l2Tilt = 0.5f
    /** 0.7.5: false = hide Level II REF below 15 dBZ; true = show from 5 dBZ. */
    /** 0.7.5-r3 (Claude S7): written on Main (configureL2), read by the render pass on Dispatchers.Default: @Volatile, and
     *  read ONCE per pass (renderLoopBody snapshots it for both the signature and the colour table). internal: tests. */
    @Volatile internal var clearAir = false
    /** 0.7.6: dual-pol CC filter for non-weather echoes (birds/bugs/clutter) on Level II REF. Default ON. */
    @Volatile internal var nonWeather = true
    /** 0.7.5-r2: /ca= and 0.7.6 /nw= are only in REF signatures, so toggles do not invalidate VEL/etc. */
    private fun caTag(p: Int = l2Prod, ca: Boolean = clearAir) = if (p == L2.REF) "/ca=${if (ca) 1 else 0}" else ""
    private fun nwTag(p: Int = l2Prod, nw: Boolean = nonWeather) = if (p == L2.REF) "/nw=${if (nw) 1 else 0}" else ""
    /** 0.7.5-r3 (test seams, no behaviour): restartL2 calls so far (Claude S5: a VEL clear-air toggle is checked with no
     *  sleep); poll iterations finished; a hook after each Level II draw (signature, frame kind, opaque pixels). */
    @Volatile internal var restarts = 0; private set
    internal val pollTicks = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile internal var drawnHook: ((sig: String, kind: String, opaque: Int) -> Unit)? = null
    @Volatile internal var drawnHashHook: ((sig: String, kind: String, opaque: Int, hash: Int) -> Unit)? = null
    @Volatile internal var lastNwStats: L2.SpikeStats? = null; private set
    /** 0.8.0 (A2): non-weather mask time summed over every render (ms); the first frame's share goes in its ⏱ line. */
    // 0.8.1 (Claude r1 Low): summed from concurrent render paths: an atomic microsecond count (a @Volatile += lost updates)
    private val maskUs = java.util.concurrent.atomic.AtomicLong()
    internal val maskMsTotal: Double get() = maskUs.get() / 1000.0
    private fun addMaskMs(ms: Double) { maskUs.addAndGet((ms * 1000).toLong()) }
    /** 0.7.5-r3 (test seam): runs inside renderLite before the colour table is built (S7 test flips [clearAir] here). */
    @Volatile internal var beforeDraw: ((kind: String) -> Unit)? = null
    private var l2Lat = 0.0; private var l2Lon = 0.0
    private var loopN = 8; private var loopStep = Logic.Loop.STEP_MS; @Volatile internal var dealias = true; private var manualMotion: L2.Motion? = null
    private var live: L2Live? = null; private var l2Job: Job? = null
    internal val l2Lock = Mutex()   // internal: V060AndroidTest holds it to stand in for a long backfill
    private var layoutFull: List<L2.Tile> = emptyList(); private var layoutHalf: List<L2.Tile> = emptyList(); private var layoutAt = Double.NaN to Double.NaN
    private var lastBackfillCur = -1; private var backfillSig = ""; private var lastSpan = 0L
    /** v0.3.6 gap check: last time a hole in the loop triggered an extra backfill. */
    /** v0.3.6 (D3): data event log shared with L2Live; the header details show the last 20 lines. */
    val log = Logic.EventLog()
    var logTail by mutableStateOf<List<String>>(emptyList()); private set
    /** v0.3.6 (F8/U4): loop holes before the live pair: retried at most once a minute, 5 tries per hole. */
    private val holeRetry = Logic.Loop.HoleRetry()
    var loopGaps by mutableStateOf<List<Triple<Long, Long, Logic.Loop.GapState>>>(emptyList()); private set   // (from, to, state)
    var loopGridStep by mutableLongStateOf(Logic.Loop.STEP_MS); private set
    /** v0.7.4: Level II is on the archive fallback (chunks bucket failing): archive files land a scan or more late. */
    var l2Archive by mutableStateOf(false); private set
    /** v0.3.6.3 (review item 5): step of the frame list last published (renderLoop), and the Data-log line on changes. */
    @Volatile private var shownStep = Logic.Loop.STEP_MS
    private val gapWatch = Logic.Loop.GapWatch()
    /** Gaps of the published loop with their states; logs one line when the gap list or the step changes. */
    /** 0.8.4: every held scan time at the loop's moment (thinning gaps are not holes). */
    @Volatile private var heldScans: List<Long> = emptyList()
    private fun loopGapsFor(lv: L2Live, picked: List<Long>, step: Long, n: Int): List<Triple<Long, Long, Logic.Loop.GapState>> {
        if (n <= 1 || picked.isEmpty()) return emptyList()
        val hs = Logic.Loop.holes(picked, step, lv.liveOldestMs() ?: Long.MAX_VALUE, heldScans)
        val g = Logic.Loop.gaps(picked, step).map { Triple(it.first, it.second, Logic.Loop.gapState(it, hs, holeRetry.gaveUp(it))) }
        gapWatch.line(picked, step, g.map { it.first to it.second }) { gap -> gap !in hs }?.let { log.add(it) }
        return g
    }
    /** Uploaded frames' bitmaps are dropped; when the map needs one again (new map after rotation) it is re-rendered. */
    private var uploadJob: Job? = null
    /** r1 (T2 finding): signalled after every upload, so a multi-frame pass can wait for its frames to reach the map. */
    private val uploadTick = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    /** 0.7.5-r3 (test seams): the upload job has reached the Level II lock; it has finished. */
    internal val uploadAtLock = java.util.concurrent.atomic.AtomicInteger(0)
    internal val uploadDone: Boolean get() = uploadJob?.isCompleted != false
    override fun onL2Uploaded(uploaded: List<String>, missing: List<String>) {
        l2Frames.filter { it.key in uploaded }.forEach { it.release() }
        uploadTick.trySend(Unit)
        if (missing.isEmpty()) return
        // v0.6.0 (cold start): the poll holds l2Lock for the whole initial backfill (minutes on a slow phone network), so
        // the job below could only re-draw the missing frames after it. The flag lets the backfill's own per-file pass
        // (renderLoop from onFile) re-draw them at once.
        pendingAgain.set(true)
        val lv = live ?: return; val prod = l2Prod; val n = loopN
        // v0.3.8: re-check product/loopN inside the lock; cancelled with restartL2
        uploadJob?.cancel()
        uploadJob = viewModelScope.launch(Dispatchers.Default) {
            uploadAtLock.incrementAndGet()
            l2Lock.withLock {
                if (live !== lv || l2Prod != prod || loopN != n) return@withLock
                // v0.6.0-r2 (Claude #4): a pass that ran meanwhile (the backfill's per-file pass, or the poll) already
                // re-drew the requested frames and consumed the flag: don't draw and upload the whole loop again
                if (!pendingAgain.getAndSet(false)) return@withLock
                renderLoop(lv, l2Prod, loopN, again = true)
            }
        }
    }

    /** manual = null → automatic (Bunkers right-mover from GFS). */
    /** v0.3.7: Logic.TDWR_SCANS_ALL or TDWR_SCANS_LONG (ignored for NEXRAD). */
    private var tdwrScans = Logic.TDWR_SCANS_LONG
    /** v0.4.4 (BLK-2): interference mask on/off (Layers → Advanced; default on). Part of the render signature. */
    @Volatile internal var filterOn = true
    /** v0.4.4: how a Level II feed is made (network in the app; a recorded replay in V044VmTest). */
    internal var liveFactory: (String, Float, Logic.EventLog) -> L2Live = { icao, tilt, log ->
        L2Live(icao, tilt, { Net.bytes(it) }, { Net.get(it, "application/xml") }, l2Range(), log = log).also { it.afterBackfill = { l2Cache?.clearMem() }; it.heapProbe = L2Live.REAL_HEAP } }
    /** v0.7.0 (parked item 2): loop backfill through the on-disk archive cache (Caches.l2), so a relaunch re-reads the loop
     *  from the phone instead of the network; without a cache (plain unit tests) the 0.6.1 direct Range read. */
    @Volatile internal var l2Cache: CachedRange? = null; private set   // made on the poll thread, read by the report (Main)
    private fun l2Range(): suspend (String, Long, Long) -> Pair<ByteArray, Long?> {
        val dc = Caches.l2 ?: return { u, a, b -> Net.range(u, a, b) }
        val cr = l2Cache ?: CachedRange(dc) { u, a, b -> Net.range(u, a, b) }.also { l2Cache = it }
        return { u, a, b -> cr.range(u, a, b) }
    }
    // ---------------- v0.7.0 light data (parked item 1) ----------------
    /** Light data in force (LightData.decide on the screen side). Read by the poll on Default, hence @Volatile. */
    @Volatile private var lightOn = false
    var lightData by mutableStateOf(LightData.OFF); private set
    /** Main thread. Takes effect on the next poll (live volumes through the shown tilt, 30 s polls) and at once for the
     *  forecast budget; the loop cap goes through configureL2 (the screen passes LightData.loopFor). */
    fun applyLightData(d: LightData.Decision) {
        if (d == lightData) return
        lightData = d; lightOn = d.active
        log.add("light data ${if (d.active) "ON" else "off"} (${d.reason})"); logTail = log.view(20)
    }
    internal val lightActive: Boolean get() = lightOn
    /** v0.4.4: the drawing path (CPU now; 0.5 adds a GPU renderer with this one as the fallback). */
    var renderer: RadarRenderer = CpuRenderer
    /** v0.5.0: Smooth asked for by the screen (user picked Smooth AND the GPU check passed). Part of the render signature. */
    @Volatile private var smoothOn = false
    /** v0.6.0: Smooth with soft edges (Layers → Edges); false = 0.5.0's exact Classic pixel set. */
    @Volatile internal var softOn = false
    /** v0.6.0: the soft-edge drawing path (tests can swap it). */
    internal var softRenderer: RadarRenderer = SoftRenderer
    /** v0.5.0: why Smooth was switched off for this session (a smooth draw failed, or was too slow), or null. */
    @Volatile var smoothFallback: String? = null; private set
    /** Same, as Compose state for the Layers sheet. */
    var smoothFallbackUi by mutableStateOf<String?>(null); private set
    /** v0.5.0: 3 slow full-resolution smooth DRAWS in a row switch Smooth off (tests use a tighter guard). */
    internal var slowGuard = RenderMode.SlowGuard()
    /** v0.5.0 r2: the VEL dealias / SRV step (a seam so a test can make it slow; it must not count as drawing time). */
    internal var deriveVel: (Cut, Boolean, L2.Motion?, Boolean) -> Cut = { c, d, mot, f -> L2.deriveVel(c, d, mot, filter = f) }
    /** v0.5.0: the smooth drawing path (tests swap in a failing one to check the fallback). */
    internal var smoothRenderer: RadarRenderer = SmoothRenderer
    /** v0.5.0: Smooth is drawing now (asked for and not switched off). */
    val smoothActive get() = smoothOn && smoothFallback == null
    /** The renderer frames are drawn with now (diagnostics). */
    val activeRenderer: RadarRenderer get() = if (smoothActive) smoothRenderer else renderer
    private fun smoothOff(why: String) { if (smoothFallback == null) { smoothFallback = why; log.add("smooth off: $why")
        viewModelScope.launch(Dispatchers.Main) { smoothFallbackUi = why } } }
    // ---------------- v0.6.0 Windy layers BETA (off by default) ----------------
    @Volatile private var windyOn = false
    /** The forecast-data budget (0.4.5 NetBudget): off switch = the Windy toggle, caps, backoff. */
    val forecastBudget = NetBudget(bytesCap = { if (lightOn) LightData.FORECAST_BYTES_PER_HOUR else NetBudget.Limits.FORECAST.bytesPerHour }) { windyOn }
    internal var windyLoader = WindyLoader(NoaaHttp, forecastBudget, store = Caches.windy)
    var windyOut by mutableStateOf<WindyLoader.Out?>(null); private set
    var windyStatus by mutableStateOf(""); private set
    /** v0.6.1: the arrows on the map, laid out for the camera (Windy.View); rebuilt from the cached grids on camera idle. */
    var windyArrows by mutableStateOf<String?>(null); private set
    /** v0.6.1-r1 (Chief of Staff #2): written on Main (windyCamera), read by the Windy job on Default. */
    @Volatile private var windyView: Windy.View? = null
    private var arrowsJob: Job? = null
    /** Arrow rebuilds so far (tests: camera idle without a zoom step / big pan does nothing). */
    internal var arrowBuilds = 0; private set
    /** v0.6.1: camera idle (Main). Cheap when nothing changed: only a zoom step or a pan of 8+ spacings rebuilds. */
    fun windyCamera(lat: Double, lon: Double, zoom: Double) {
        val v = Windy.View.of(lat, lon, zoom)
        if (!Windy.View.needsRebuild(windyView, v)) return
        windyView = v; windyOut?.let { rebuildArrows(it, v) }
    }
    /** 0.7.5-r3 (test seam): no arrow rebuild is running. */
    internal val arrowsDone: Boolean get() = arrowsJob?.isCompleted != false
    private fun rebuildArrows(o: WindyLoader.Out, v: Windy.View) {
        arrowsJob?.cancel()
        arrowsJob = viewModelScope.launch(Dispatchers.Default) {
            val a = o.arrowsFor(v) ?: o.arrows
            post { if (windyOut === o) { windyArrows = a; arrowBuilds++ } }
        }
    }
    private var windyJob: Job? = null
    private var windyCfg = ""
    /** v0.7.0: forecast hour on screen (slider, 1…18). */
    var windyFh by mutableIntStateOf(Windy.FH); private set
    fun configureWindy(on: Boolean, field: Windy.Field, lat: Double, lon: Double, fh: Int = Windy.FH) {
        val h = fh.coerceIn(1, Windy.MAX_FH)
        val cfg = "$on/$field/$lat/$lon/$h"; if (cfg == windyCfg) return
        // r1 (Claude #1): an HOUR change alone (Windy on, same field and place) keeps the arrows and grids on screen until
        // the new hour is in; if the budget refuses it, they stay, the slider stays (MainActivity), and cached hours remain
        // one slide away. A field or place change still drops them at once (0.6.0 r2).
        val hourOnly = on && windyOn && windyCfg.substringBeforeLast('/') == cfg.substringBeforeLast('/')
        windyCfg = cfg; windyFh = h
        windyOn = on; windyJob?.cancel(); windyJob = null
        if (!hourOnly) { arrowsJob?.cancel(); windyArrows = null }   // v0.6.1: the arrows follow windyOut (never the old site/field's)
        if (!on) { windyOut = null; windyStatus = ""; windyLoader.clear(); return }   // r2: drop the decoded grids too
        windyLoader.invalidate()   // final (Chief of Staff): a load of the old field/place still running can't store its grids
        if (!hourOnly) windyOut = null   // r2 (Claude minor): a new site/field never keeps the old arrows if its load fails
        windyStatus = "Windy: loading HRRR +$h h…"
        windyJob = viewModelScope.launch(Dispatchers.Default) {
            while (isActive) {
                var wait = WINDY_POLL_MS
                if (foreground) try {
                    val o = windyLoader.load(field, lat, lon, h)
                    val st = "HRRR run ${Logic.ct(o.runMs)}, +${o.fh} h = ${Windy.validLabel(o.validMs)}" + (if (o.fallback) " (newest run not out yet)" else "") +
                        (if (o.gust == null) " · gust n/a" else "") +
                        (if (o.missing.isNotEmpty()) " · missing ${o.missing.joinToString { it.variable }}" else "") +
                        " · ${forecastBudget.bytesLastHour() / 1_000_000} MB this hour"
                    // v0.6.1: arrows for the current camera built here (Default) before publishing, so the first
                    // arrows already have screen spacing; a poll with the same result (same Out) keeps them
                    val v = windyView ?: Windy.View.of(lat, lon, START_ZOOM)
                    val keep = o === windyOut
                    val a = if (keep) null else (o.arrowsFor(v) ?: o.arrows)
                    post { if (!keep) { windyOut = o; windyArrows = a; arrowBuilds++
                        windyView?.let { cur -> if (cur != v) rebuildArrows(o, cur) } }   // camera moved while building
                        windyStatus = st }
                } catch (e: CancellationException) { throw e }
                catch (e: NetBudget.Denied) {
                    // r1 (Claude #1): retry when the refusal says it may go (a per-minute cap: seconds), not 10 min later
                    wait = Windy.retryWaitMs(e.retryAtMs, System.currentTimeMillis(), WINDY_POLL_MS); windyWaitMs = wait
                    post { windyStatus = "Windy paused: ${e.message}; retry ${Logic.ct(System.currentTimeMillis() + wait)}" +
                        (windyOut?.takeIf { it.fh != h }?.let { " · showing +${it.fh} h" } ?: "") } }
                catch (e: Exception) { log.add("windy failed: ${e.message ?: e.javaClass.simpleName}"); post { windyStatus = "Windy failed (${e.message ?: e.javaClass.simpleName}); retrying in 10 min" } }
                delay(wait)
            }
        }
    }

    /** r1: the last wait chosen after a budget refusal (tests). */
    @Volatile internal var windyWaitMs = 0L; private set
    /** v0.7.0 (hunting wind): wind + gust at a point for the hour on screen, from the cached grids (no download). */
    fun windAt(lat: Double, lon: Double): String? = windyOut?.windText(lat, lon)

    // ---------------- v0.7.0 storm 3D (on demand, tornado cells only) ----------------
    var s3dScene by mutableStateOf<Storm3D.Scene?>(null); private set
    var s3dImage by mutableStateOf<Storm3D.Image?>(null); private set
    var s3dStatus by mutableStateOf(""); private set
    private var s3dJob: Job? = null; private var s3dDrawJob: Job? = null
    /** Draws so far (tests: turning the view re-draws from the scene, no download). */
    internal var s3dDraws = 0; private set
    /** Tap on "3D" for a tornado cell at (lat, lon): newest full volume of [icao] (reused 10 min, same cache as the
     *  cross-section), the storm's points, the first view, and a cross-section through the storm along its motion
     *  (west → east when no motion is known). Nothing runs before the tap. */
    fun storm3d(icao: String, lat: Double, lon: Double, yaw: Double = 200.0, pitch: Double = 25.0, minDbz: Float = Storm3D.THRESHOLDS.first()) {
        s3dJob?.cancel(); stopViews(); xsJob?.cancel()
        s3dScene = null; s3dImage = null; xsResult = null; xsStatus = ""
        s3dStatus = "3D: loading the newest full volume of $icao…"
        s3dJob = viewModelScope.launch(Dispatchers.Default) {
            try {
                val now = xsClock()
                val cached = xsVol?.takeIf { it.first == icao && now - it.second < XS_REUSE_MS }?.third
                val v = cached ?: xsFetch(icao, L2.isTdwr(icao))
                ensureActive()
                if (v.lat.isNaN() && icao == l2Icao) { v.lat = l2Lat; v.lon = l2Lon }
                val sc = Storm3D.scene(v, lat, lon)
                ensureActive()
                val img = sc?.let { Storm3D.render(it, yaw, pitch, minDbz) }
                // section through the storm: ±25 km along the storm motion (where it is going), else west → east
                val mot = motion; val dir = mot?.let { Math.toDegrees(kotlin.math.atan2(it.u, it.v)) } ?: 90.0
                fun pt(km: Double) = (lat + km * kotlin.math.cos(Math.toRadians(dir)) / L2.KM_LAT) to (lon + km * kotlin.math.sin(Math.toRadians(dir)) / (L2.KM_LAT * kotlin.math.cos(Math.toRadians(lat))))
                val a = pt(-Storm3D.RADIUS_KM); val b = pt(Storm3D.RADIUS_KM)
                val xr = XSection.compute(v, L2.REF, a.first, a.second, b.first, b.second)
                val st = when {
                    sc == null -> "3D: no usable tilts in this volume"
                    sc.n == 0 -> "3D: no echo ≥ ${Storm3D.THRESHOLDS.first().toInt()} dBZ within ${Storm3D.RADIUS_KM.toInt()} km of this point (${v.icao.ifEmpty { icao }} ${Logic.ct(sc.scan)})"
                    else -> "${v.icao.ifEmpty { icao }} ${Logic.ct(sc.scan)} · ${sc.tilts} tilts · ${sc.n} points" + (if (sc.stride > 1) " (1 in ${sc.stride})" else "") +
                        " · echo top ≥ 20 dBZ ${"%.1f".format(sc.topKm(20f))} km, ≥ 50 dBZ ${"%.1f".format(sc.topKm(50f))} km"
                }
                post { if (cached == null) xsVol = Triple(icao, now, v); s3dScene = sc; s3dImage = img; if (img != null) s3dDraws++; s3dStatus = st; xsResult = xr
                    xsStatus = if (xr == null) "" else "Section through the storm (${if (mot != null) "along its motion" else "west → east"}), ${"%.0f".format(xr.lengthKm)} km" }
            } catch (e: CancellationException) { throw e }
            catch (e: OutOfMemoryError) { post { xsVol = null; s3dStatus = "3D failed (volume too large for this phone's memory)" }; log.add("storm 3D: out of memory") }
            catch (e: Exception) { log.add("storm 3D failed: ${e.message ?: e.javaClass.simpleName}"); post { s3dStatus = "3D failed (${e.message ?: e.javaClass.simpleName})" } }
        }
    }
    /** Turn / tilt / threshold the 3D view: re-drawn from the scene in memory (no download).
     *  r1 (Claude #4): CONFLATED. A slider drag sends dozens of requests; only the newest waits ([s3dPending]) and one
     *  drawer job draws it. r2: a draw in progress finishes and is shown; then the drawer takes the newest request
     *  (positions in between are skipped). At most one render runs; closing the sheet stops it inside the render loop. */
    fun storm3dView(yaw: Double, pitch: Double, minDbz: Float) {
        val sc = s3dScene ?: return
        val j: Job
        synchronized(s3dLock) {
            s3dPending = ViewReq(sc, yaw, pitch, minDbz)
            if (s3dDrawJob != null) return   // the running drawer takes the newest request
            j = viewModelScope.launch(Dispatchers.Default, start = kotlinx.coroutines.CoroutineStart.LAZY) { drawViews() }
            s3dDrawJob = j; s3dLastDrawJob = j
        }
        j.start()
    }
    private class ViewReq(val sc: Storm3D.Scene, val yaw: Double, val pitch: Double, val minDbz: Float)
    private val s3dLock = Any()
    /** 0.7.5-r3 (test seam): the last view drawer (kept after stopViews clears s3dDrawJob) and whether it has ended. */
    @Volatile private var s3dLastDrawJob: Job? = null
    internal val s3dDrawDone: Boolean get() = s3dLastDrawJob?.isCompleted != false
    private var s3dPending: ViewReq? = null   // guarded by s3dLock (as is s3dDrawJob)
    /** Renders started by the view drawer (tests: a drag of many requests starts only a few). */
    internal val s3dRenders = java.util.concurrent.atomic.AtomicInteger()
    /** r2: renders running right now, and the most ever at once (tests: never more than one). */
    private val s3dActive = java.util.concurrent.atomic.AtomicInteger()
    internal val s3dMaxActive = java.util.concurrent.atomic.AtomicInteger()
    /** r2: the view renderer (tests slow it down to a phone's render time; the box JVM draws the test storm in < 1 ms). */
    internal var s3dRender: (Storm3D.Scene, Double, Double, Float, () -> Boolean) -> Storm3D.Image =
        { sc, yaw, pitch, minDbz, cancelled -> Storm3D.render(sc, yaw, pitch, minDbz, cancelled = cancelled) }
    private suspend fun drawViews() {
        val me = kotlin.coroutines.coroutineContext[Job]
        while (true) {
            val r = synchronized(s3dLock) { s3dPending.also { s3dPending = null } ?: run { if (s3dDrawJob === me) s3dDrawJob = null; null } } ?: return
            s3dRenders.incrementAndGet()
            val a = s3dActive.incrementAndGet(); s3dMaxActive.accumulateAndGet(a) { x, y -> maxOf(x, y) }
            val img = run {
                // r2 (Claude r1 review #4): a render stops only when the sheet closes / a new storm loads (job cancelled),
                // not when a newer position waits: each render finishes and shows, then the drawer jumps to the newest,
                // so the view turns during a drag instead of only when the finger pauses.
                try { s3dRender(r.sc, r.yaw, r.pitch, r.minDbz) { me?.isActive == false } } finally { s3dActive.decrementAndGet() }
            }
            kotlin.coroutines.coroutineContext.ensureActive()   // closed while the last points were drawn: post nothing
            post { if (s3dScene === r.sc) { s3dImage = img; s3dDraws++ } }
        }
    }
    private fun stopViews() = synchronized(s3dLock) { s3dDrawJob?.cancel(); s3dDrawJob = null; s3dPending = null }
    /** Sheet closed: drop the jobs, the scene, the image, the section and the cached full volume (≈ 45 MB). */
    fun clearStorm3d() { s3dJob?.cancel(); s3dJob = null; stopViews(); s3dScene = null; s3dImage = null; s3dStatus = ""; clearCrossSection() }

    // ---------------- v0.6.0 cross-section (3D BETA) ----------------
    var xsResult by mutableStateOf<XSection.Result?>(null); private set
    var xsStatus by mutableStateOf(""); private set
    private var xsJob: Job? = null
        set(v) { field = v; if (v != null) xsLastJob = v }
    /** 0.7.5-r3 (test seam): the last cross-section job (kept after clearCrossSection) and whether it has ended. */
    @Volatile private var xsLastJob: Job? = null
    internal val xsDone: Boolean get() = xsLastJob?.isCompleted != false
    /** (icao, fetched at, volume): reused for 10 min. r2: written on Main only (in the same post as the result, so a
     *  cancelled job never stores it again after clearCrossSection); read from the job, hence @Volatile. */
    @Volatile private var xsVol: Triple<String, Long, Volume>? = null
    /** Test seam: where the full volume comes from. */
    internal var xsFetch: suspend (String, Boolean) -> Volume = { icao, tdwr -> XVolume.fetch(icao, tdwr).second }
    internal var xsClock: () -> Long = System::currentTimeMillis
    /** v0.6.0-r1 (Chief of Staff): 3D turned off → drop the job, the result and the cached full volume (≈ 45 MB). */
    fun clearCrossSection() { xsJob?.cancel(); xsJob = null; xsVol = null; xsResult = null; xsStatus = "" }
    internal val xsCached: Boolean get() = xsVol != null
    fun crossSection(prod: Int, aLat: Double, aLon: Double, bLat: Double, bLon: Double) {
        val icao = l2Icao; xsJob?.cancel()
        xsResult = null; xsStatus = "Cross-section: loading the newest full volume of $icao…"
        xsJob = viewModelScope.launch(Dispatchers.Default) {
            try {
                val now = xsClock()
                val cached = xsVol?.takeIf { it.first == icao && now - it.second < XS_REUSE_MS }?.third
                val v = cached ?: xsFetch(icao, L2.isTdwr(icao))   // the parse inside is not cancellable: keep v local
                ensureActive()
                if (v.lat.isNaN() && icao == l2Icao) { v.lat = l2Lat; v.lon = l2Lon }
                val r = XSection.compute(v, prod, aLat, aLon, bLat, bLon)
                val st = if (r == null) "Cross-section: no usable tilts in this volume"
                    else "${v.icao.ifEmpty { icao }} ${Logic.ct(r.scan)} · ${r.tilts.size} tilts (${"%.1f".format(r.tilts.first())}°–${"%.1f".format(r.tilts.last())}°) · ${"%.0f".format(r.lengthKm)} km"
                post { if (cached == null) xsVol = Triple(icao, now, v); xsResult = r; xsStatus = st }   // not run once cancelled
            } catch (e: CancellationException) { throw e }
            catch (e: OutOfMemoryError) { post { xsVol = null }; log.add("cross-section: out of memory"); post { xsStatus = "Cross-section failed (volume too large for this phone's memory)" } }
            catch (e: Exception) { log.add("cross-section failed: ${e.message ?: e.javaClass.simpleName}"); post { xsStatus = "Cross-section failed (${e.message ?: e.javaClass.simpleName})" } }
        }
    }

    /** v0.4.4 (P0-10 prep): render times and data rate for the diagnostic report. */
    val meter = Diag.Meter().also { it.start(Net.rxBytes.get()) }   // v0.4.4-r2 (MF-1): baseline at creation
    fun configureL2(on: Boolean, icao: String, lat: Double, lon: Double, prod: Int, tilt: Float, loop: Int, dealiasOn: Boolean, manual: L2.Motion?, stepMs: Long = Logic.Loop.STEP_MS, tdwrScanMode: Int = Logic.TDWR_SCANS_LONG,
                    spikeFilter: Boolean = true, smooth: Boolean = false, softEdges: Boolean = false, showClearAir: Boolean = false, hideNonWeather: Boolean = true) {
        val fetchSame = on == l2On && icao == l2Icao && tilt == l2Tilt && (l2Job != null || !on)
        // 0.7.5-r2 / 0.7.6: the clear-air floor and non-weather filter only affect REF, so toggles on VEL/SRV/etc. are not a re-render
        val refAffects = prod == L2.REF || l2Prod == L2.REF
        val renderSame = prod == l2Prod && loop == loopN && stepMs == loopStep && dealiasOn == dealias && manual == manualMotion && tdwrScanMode == tdwrScans && spikeFilter == filterOn && smooth == smoothOn && softEdges == softOn && (!refAffects || (showClearAir == clearAir && hideNonWeather == nonWeather))
        // r1 (Claude 0.7.4 review D): the Level II disk cache is sized to the loop (a 200-frame first load is ~170 MB)
        Caches.sizeL2(loop)
        if (fetchSame && renderSame) return
        l2On = on; l2Icao = icao; l2Prod = prod; l2Tilt = tilt; l2Lat = lat; l2Lon = lon; loopN = loop; loopStep = stepMs; dealias = dealiasOn; manualMotion = manual; tdwrScans = tdwrScanMode
        filterOn = spikeFilter; smoothOn = smooth; softOn = softEdges; clearAir = showClearAir; nonWeather = hideNonWeather
        restartL2()
    }
    val motion: L2.Motion? get() = manualMotion ?: motionAuto

    /** 0.7.15 (B): milestone clock of the current load (restartL2). */
    @Volatile private var loadT0 = System.currentTimeMillis(); @Volatile internal var msFirst = false; @Volatile internal var msPlayable = false
    /** 0.7.15 test seams / revert switches. */
    internal var keepSnapOnRestart = true; internal var prelistOn = true
    private fun restartL2() {
        restarts++
        // 0.7.15 (A): a restart for the same site / product / tilt / drawing settings (e.g. the smooth-render decision
        // settling at launch) keeps the saved loop on screen; anything else drops it (0.7.14 always dropped it)
        val keepSnap = l2On && snapShown.isNotEmpty() && snapShown == snapId(l2Icao, l2Prod, l2Tilt) && keepSnapOnRestart
        if (!keepSnap) dropSnap()
        snapJob?.cancel()   // r2 (Claude #8): a save of the old site / settings stops drawing during the new cold start
        snapFailAt = Long.MIN_VALUE / 2   // r4 (Gemini): a failed save on the old site / settings must not block the first save on the new one
        // r4 (Claude r3 #2): until this load's job takes l2Lock, a render of the old job must not log a milestone for the new load,
        // so both are "already logged"; the job clears the ⏱ list and re-arms them under l2Lock (next to beginLoad)
        loadT0 = System.currentTimeMillis(); msFirst = true; msPlayable = true
        l2Job?.cancel(); l2Job = null; uploadJob?.cancel(); uploadJob = null
        pendingFrames = null
        // r1 (second 0.7.4 review, MEDIUM 4): Level II off forgets the shortened length and the measured image sizes
        if (!l2On) { l2Frames = emptyList(); l2Status = ""; l2Loading = null; l2FilterLoading = null; fastStartDeferNw = false; live = null; l2Archive = false; loopCapped = 0; liteStats = 0 to 0L; return }
        val icao = l2Icao; val prod = l2Prod; val tilt = l2Tilt
        var n = loopLenNow(icao).let { (k, c) -> loopCapped = c; k }
        l2Job = viewModelScope.launch(Dispatchers.Default) {
            val l2Scope = this
            // r2 (Claude #1): the archive listing ahead runs beside the first poll but the first render never waits for it
            var prelistJob: Job? = null
            l2Lock.withLock {
                live?.takeIf { it.icao == icao }?.beginLoad()   // r3 (Claude #2): same-site restart: first-poll rules again
                log.clearTiming(); msFirst = false; msPlayable = false   // r4 (Claude r3): the ⏱ lines are this load's; the old job has left l2Lock
                if (live?.icao != icao) { live = null; post { l2Frames = snapFrames; l2Tilts = emptyList(); loopGaps = emptyList() }; lastBackfillCur = -1; lastSpan = 0L; holeRetry.reset(); gapWatch.reset() }
                // cached data, no refetch, except a long loop's archive frames for another product / tilt: their volumes
                // are stubs and are read again (L2Live.restore → restoreWanted → the next backfill, "loading k/n")
                live?.let { it.setTarget(tilt); it.setHistMoment(L2.momentOf(prod)); renderLoop(it, prod, n) }
            }
            // 0.7.14 (item 1): a new feed (launch, another site): last session's loop plays while the live one loads
            log.add("⏱ load start $icao prod $prod ${tilt}° (${n} frames${if (keepSnap) ", saved loop kept" else ""})")
            if (live == null && snapFrames.isEmpty()) try { loadSnap(icao, prod, tilt, n) } catch (e: CancellationException) { throw e } catch (e: Exception) { log.add("saved loop not read: ${e.message}") }
            while (isActive) {
                if (foreground) l2Lock.withLock {
                    try {
                        // r1 (second 0.7.4 review, MEDIUM 4): the cap is worked out again every poll, from the measured
                        // archive image sizes once there are some (0.7.4 fixed it at start from the 120 kB estimate)
                        n = loopLenNow(icao).let { (k, c) -> if (k != n) log.add("long loop: holding $k frames (was $n; measured archive images)")
                            if (c != loopCapped) post { loopCapped = c }; k }
                        val lv = live ?: liveFactory(icao, tilt, log).also { live = it; log.add("Level II $icao started (${if (it.tdwr) "TDWR tgftp" else "NEXRAD chunks"})") }
                        lv.light = lightOn   // v0.7.0
                        lv.setHistMoment(L2.momentOf(prod))
                        if (l2Frames.isEmpty()) post { l2Status = if (lv.tdwr) "Level II: fetching $icao TDWR from NWS tgftp…" else "Level II: fetching $icao real-time chunks…" }
                        // 0.7.15 (D, Claude #4): the SRV storm-motion fetch and the cold archive listing run while
                        // the first live poll pulls its chunks (0.7.14: one after the other)
                        // 0.8.0 (A2): counters before the poll that draws the first live frame
                        val t0 = if (!msFirst) longArrayOf(lv.pullNetNs.get(), lv.pullParseNs.get()) else null
                        coroutineScope {
                            val mj = if (prod == L2.P_SRV && manualMotion == null) async { ensureMotion() } else null
                            if (n > 1 && lastBackfillCur == -1 && prelistOn && prelistJob == null) prelistJob = l2Scope.launch {
                                try { lv.prelist(n - 1, Logic.Loop.backfillSpan(n, loopStep)) } catch (e: CancellationException) { throw e } catch (_: Exception) { } }
                            lv.step(); mj?.await()   // SRV needs the motion before it draws; the listing is not awaited here
                        }
                        meter.sample(Net.rxBytes.get())   // v0.7.0: recent data rate
                        val tl = lv.tilts(); post { if (tl.isNotEmpty() && tl != l2Tilts) l2Tilts = tl }
                        val stepEnd = lv.nowMs(); val mask0 = maskMsTotal; val r0 = System.nanoTime()
                        renderLoop(lv, prod, n)   // cheap when nothing changed (per-frame cache)
                        if (!msFirst && l2Frames.any { !it.id.startsWith("snap/") }) { msFirst = true; log.add("⏱ first live frame +${System.currentTimeMillis() - loadT0} ms")
                            // 0.8.1 (Gemini): GETs / decode counted from the first chunk's arrival, the same span as "fetch rest"
                            if (t0 != null) { val fc = lv.firstChunkAt > 0L
                                log.add(Logic.firstFrameParts(if (fc) stepEnd - lv.firstChunkAt else null,
                                (lv.pullNetNs.get() - (if (fc) lv.firstChunkNetNs else t0[0])) / 1_000_000, (lv.pullParseNs.get() - (if (fc) lv.firstChunkParseNs else t0[1])) / 1_000_000, maskMsTotal - mask0, (System.nanoTime() - r0) / 1_000_000)) } }
                        // r3 (Claude opt 1 / Gemini A): the previous volume, held back so the first frame drew first
                        // 0.8.0 (A1): when a backfill pass follows, L2Live pulls it beside the archive workers instead
                        if (lv.prevPending && (n <= 1 || !lv.prevWithBackfill || lv.mode != "chunks") && lv.pullPrev()) renderLoop(lv, prod, n)
                        val sig = "$tilt/${L2.momentOf(prod)}/$n/$loopStep/$tdwrScans${caTag(prod)}${nwTag(prod)}"
                        // v0.3.7.2: same pickLoop as renderLoop (long-range grid + newest short outside spacing)
                        val m = L2.momentOf(prod)
                        val held = lv.frames(m); heldScans = held.map { it.third.t1 }
                        val pick = Logic.pickLoop(held, tdwrScans, m, lv.tdwr, n, loopStep)
                        val gridStep = pick.step
                        val span = Logic.Loop.backfillSpan(n, gridStep)
                        lv.loopSpanMs = span + gridStep   // F4: frames() keeps everything the loop asks for
                        // F8: holes between picked frames before the live pair → one backfill retry a minute, 5 tries per hole
                        val picked = pick.frames.map { it.third.t1 }
                        val liveOldest = lv.liveOldestMs() ?: Long.MAX_VALUE
                        val holes = if (n > 1) Logic.Loop.holes(picked, gridStep, liveOldest, heldScans) else emptyList()
                        val now = System.currentTimeMillis()
                        val hole = holes.firstOrNull { holeRetry.shouldTry(it, now) }
                        if (hole != null) log.add("loop gap ${Logic.ct(hole.first).removeSuffix(" CT")}–${Logic.ct(hole.second)}: backfill retry ${holeRetry.tries(hole)}/${holeRetry.maxTries}")
                        // F4: a grid step that changed (first frames in → clear-air 10-min spacing seen) re-runs backfill
                        // with the longer span; nothing already held is fetched again
                        val spanChanged = span > lastSpan
                        val restoring = lv.restoreWanted; lv.restoreWanted = false
                        if (n > 1 && (lv.cur?.num != lastBackfillCur || sig != backfillSig || hole != null || spanChanged || restoring)) {
                            // v0.3.4: the loop grows on screen file by file and the header says "loading k/n" until it is
                            // complete (the cold-start backfill is 6–9 files, ~14–17 MB; the "1/2" William saw was this window)
                            val initial = lastBackfillCur == -1 || sig != backfillSig
                            val showLoad = initial || restoring || (spanChanged && l2Frames.size < n)
                            if (showLoad) {
                                fastStartDeferNw = nonWeather && prod == L2.REF && n >= fastStartMinFrames
                                post { l2Loading = l2Frames.size to n; l2FilterLoading = null }
                            }
                            try {
                                var files = 0
                                // r2 (Claude #1): backfill uses the listing fetched ahead (waits only if it is still running)
                                prelistJob?.let { if (it.isActive) it.join() }
                                val bc = lv.backfill(n - 1, spanMs = span, detailVols = detailN - 1, onFile = {
                                    files++
                                    if (showLoad || n > detailN) {
                                        val pub = n <= detailN || files % RENDER_BATCH == 0 || l2Frames.size < detailN
                                        renderLoop(lv, prod, n, publish = pub)
                                        if (showLoad && pub) post { l2Loading = l2Frames.size to n }
                                        if (showLoad && !msPlayable && l2Frames.count { !it.id.startsWith("snap/") } >= minOf(n, LoopTiers.DETAIL).coerceAtLeast(2)) { msPlayable = true
                                            log.add("⏱ loop playable +${System.currentTimeMillis() - loadT0} ms (${l2Frames.size} frames)") } } }, hole = hole)
                                lastBackfillCur = lv.cur?.num ?: -1; backfillSig = sig; lastSpan = span
                                if (bc || pendingFrames != null) renderLoop(lv, prod, n)
                                if (showLoad) log.add("⏱ loop complete +${System.currentTimeMillis() - loadT0} ms (${l2Frames.size} frames)")
                                if (snapFrames.isNotEmpty()) post { dropSnap() }   // 0.7.14: the live loop is in
                            } finally { withContext(NonCancellable) { fastStartDeferNw = false; post { l2Loading = null } } }
                            // r1 (second review MEDIUM 4): the archive images just drawn are the measurement; the cap is
                            // worked out again at once (a longer loop then loads on the next poll)
                            loopLenNow(icao).let { (k, c) -> if (c != loopCapped) post { loopCapped = c }
                                if (k != n) { log.add("long loop: holding $k frames (was $n; measured archive images)"); n = k } }
                        } else if (n <= 1 && lv.hist.isNotEmpty()) { lv.backfill(0); renderLoop(lv, prod, n) }
                        // 0.8.0 (A1): no backfill ran, or its beside-pull failed: the previous volume is pulled here
                        if (lv.prevPending && lv.pullPrev()) renderLoop(lv, prod, n)
                        // v0.3.6.1: "(retrying)" only for a gap that is a hole (before the live pair) still being retried
                        // v0.3.6.3 (item 5): with the step of the published frame list (renderLoop), not this poll's pre-backfill step
                        val st = shownStep; val gaps = loopGapsFor(lv, l2Frames.map { it.scan }, st, n)
                        val tail = log.view(20)
                        val arch = lv.mode == "archive"
                        post { loopGaps = gaps; loopGridStep = st; logTail = tail; l2Archive = arch; if (l2Status.startsWith("Level II failed")) l2Status = "" }
                        try { saveSnap(icao, prod, tilt) } catch (e: CancellationException) { throw e } catch (e: Exception) { log.add("saved loop not written: ${e.message}") }
                    } catch (e: Throwable) {
                        if (e is CancellationException) throw e
                        log.add("Level II poll failed: ${e.message ?: e.javaClass.simpleName}")
                        val tail = log.view(20)
                        post { logTail = tail; l2Status = "Level II failed (${e.message ?: e.javaClass.simpleName}); showing IEM tiles"; fail("Level II", e) }
                    }
                }
                pollTicks.incrementAndGet()
                // 0.7.8 (Scope 1): if fast-start deferred the non-weather filter on archive frames, fill them in behind while playing
                val triedNw = HashSet<String>()
                while (isActive && foreground && nonWeather && prod == L2.REF) {
                    val pending = l2Frames.filter { it.isLite && !it.nonWeather && it.id !in triedNw && !it.id.startsWith("snap/") }
                    if (pending.isEmpty()) { if (l2FilterLoading != null) post { l2FilterLoading = null }; break }
                    val done = l2Frames.size - l2Frames.count { it.isLite && !it.nonWeather }
                    val total = l2Frames.size
                    post { l2FilterLoading = done to total }
                    val batch = pending.takeLast(8)
                    val batchIds = batch.mapTo(HashSet()) { it.id }
                    triedNw.addAll(batchIds)
                    l2Lock.withLock {
                        val lv = live ?: return@withLock
                        if (lv.icao != icao || !nonWeather || l2Prod != L2.REF) return@withLock
                        lv.restore(batch.map { "${it.scan}@${it.cut.elNum}" })
                        val m2 = L2.momentOf(prod)
                        val pk = Logic.pickLoop(lv.frames(m2), tdwrScans, m2, lv.tdwr, n, loopStep)
                        val sp = Logic.Loop.backfillSpan(n, pk.step)
                        lv.backfill(n - 1, spanMs = sp, detailVols = detailN - 1)
                        lv.restoreWanted = false
                        renderLoop(lv, prod, n, nwBatchKeys = batchIds)
                    }
                    val rem = l2Frames.count { it.isLite && !it.nonWeather && it.id !in triedNw }
                    if (rem == 0) { post { l2FilterLoading = null }; break }
                    else post { l2FilterLoading = (l2Frames.size - l2Frames.count { it.isLite && !it.nonWeather }) to l2Frames.size }
                    delay(10)
                }
                delay(if (live?.mode == "archive") Logic.SITE_MS else if (lightOn) LightData.POLL_MS else L2_MS)   // v0.7.0: light data polls every 30 s
            }
        }
    }
    private suspend fun post(b: () -> Unit) = withContext(Dispatchers.Main) { b() }

    /** v0.6.0 final: test seam for the automatic storm motion (GFS). */
    internal var motionFetch: suspend (Double, Double) -> L2.Motion = { lat, lon -> StormMotion.fetch(lat, lon).first }
    private suspend fun ensureMotion() {
        val key = "%.1f,%.1f".format(l2Lat, l2Lon)
        if (motionAuto != null && key == motionAutoKey && System.currentTimeMillis() - motionAutoAt < 3_600_000) return
        try { val rm = motionFetch(l2Lat, l2Lon); motionAutoAt = System.currentTimeMillis(); motionAutoKey = key; post { motionAuto = rm } }
        catch (e: CancellationException) { throw e } catch (e: Exception) { post { l2Status = "Storm motion fetch failed (${e.message}); set it manually for SRV" } }
    }

    /** Render (or reuse) the last N frames for the product. Cached by frame id + render signature. */
    @Volatile private var rerenderReleased = false
    /** v0.6.0: the map asked for released frames again; the next renderLoop (whoever runs it) re-draws them. */
    private val pendingAgain = java.util.concurrent.atomic.AtomicBoolean(false)
    /** v0.6.0 test seam: the per-file pass the backfill runs (caller holds l2Lock). */
    internal suspend fun renderPassLocked() { val lv = live ?: return; renderLoop(lv, l2Prod, loopN) }
    /** [carry]: v0.5.0 r2: frames already drawn in a pass that stopped because Smooth was switched off; those drawn in
     *  Classic are reused (their signature says s=false), so only the smooth ones are drawn again. */
    private suspend fun renderLoop(lv: L2Live, prod: Int, n: Int, again: Boolean = false, carry: List<L2Frame> = emptyList(), publish: Boolean = true, nwBatchKeys: Set<String>? = null) {
        // r1 (opt 12): a pass that does not publish leaves the re-request for the next publishing pass
        if (!publish && !again) { renderLoopBody(lv, prod, n, false, carry, false, nwBatchKeys); return }
        val ag = again || pendingAgain.getAndSet(false)
        // v0.6.0 final (Claude r2 optional): a pass that took the re-request but ends without drawing (no frames, SRV
        // without a storm motion, a draw that throws or is cancelled) gives it back, so the upload job / next pass still
        // re-draws the frames the map asked for
        try { guardOom(ag) { renderLoopBody(lv, prod, n, ag, carry, true, nwBatchKeys) } } catch (e: Throwable) { if (ag) pendingAgain.set(true); throw e }
    }
    /** 0.8.4 (Bug A): a frame image that cannot be allocated (heap full) no longer ends the pass as a poll failure: the
     *  frames on screen stay (the last good frame is kept, nothing is published), the re-request is given back, and the
     *  log says so. */
    @Volatile internal var oomDrops = 0; private set
    internal suspend fun guardOom(ag: Boolean, body: suspend () -> Unit) {
        try { body() } catch (e: OutOfMemoryError) { if (ag) pendingAgain.set(true); oomDrops++; log.add("radar image dropped: low memory") }
    }
    /** v0.6.0 final: true while a re-request of released frames is waiting for a pass (tests). */
    internal val reRequestPending: Boolean get() = pendingAgain.get()
    internal val hasLive: Boolean get() = live != null
    /** r1 (second 0.7.4 review, opt 12): the frame list of the last pass that was not handed to the screen yet. */
    @Volatile private var pendingFrames: List<L2Frame>? = null
    /** r1 (opt 12): render passes, and passes that handed a new frame list to the screen (tests, measurement). */
    @Volatile internal var renderPasses = 0; private set
    @Volatile internal var framePosts = 0; private set
    private suspend fun renderLoopBody(lv: L2Live, prod: Int, n: Int, ag: Boolean, carry: List<L2Frame>, publish: Boolean, nwBatchKeys: Set<String>? = null) {
        val gen0 = restarts   // 0.8.5: this pass belongs to the site / settings of the load that started it
        renderPasses++
        rerenderReleased = ag
        val m = L2.momentOf(prod)
        // v0.3.7.2: pickLoop shared with poll (TDWR LONG+REF = long-range grid + newest short outside spacing)
        val pick = Logic.pickLoop(lv.frames(m), tdwrScans, m, lv.tdwr, n, loopStep)
        val fr = pick.frames
        if (fr.isEmpty()) {
            if (ag) pendingAgain.set(true)
            post { l2Status = if (lv.cur == null) "Level II: no data yet" else "Level II: waiting for a complete ${L2.TABLES[prod].name} ${"%.1f".format(lv.target)}° sweep (vol ${lv.cur?.num}, ${lv.cur?.keys?.size} chunks)" }
            return }
        val mot = if (prod == L2.P_SRV) motion else null
        if (prod == L2.P_SRV && mot == null) { if (ag) pendingAgain.set(true); post { l2Status = "SRV needs a storm motion: waiting for GFS winds or set one manually" }; return }
        val sm = smoothActive
        val ca = clearAir   // 0.7.5-r3 (S7) & 0.7.6 / r2 (Claude #4, #5): snapshot ALL render toggles once per pass
        val flt = filterOn
        val dl = dealias
        val nw = nonWeather
        val so = softOn
        val sig = "$prod/${lv.target}/$dl/$tdwrScans/${mot?.let { "%.2f,%.2f".format(java.util.Locale.US, it.u, it.v) }}/f=$flt${caTag(prod, ca)}${nwTag(prod, nw)}/e=${if (sm && so) "soft" else "sharp"}/s=$sm"
        // released = bitmaps already dropped after GPU upload; reused unless the map asked for them again (onL2Uploaded)
        // r1 (T2 finding): after a product or tilt change no old frame can be reused, so none is kept for this pass (0.7.4
        // held the whole old list, and through it the old decoded sweeps, until the pass ended)
        val keep = "$prod/${lv.target}/"
        val old = ((pendingFrames ?: l2Frames) + carry).filter { it.sig.startsWith(keep) }.associateBy { it.id + "|" + (if (it.isLite) "L" else it.full) }
        val out = ArrayList<L2Frame>()
        // v0.7.4 (long loops): frames older than the newest LoopTiers.DETAIL are archive frames (renderLite); their
        // signature leaves out Smooth / soft edges (always drawn Classic)
        val detailFrom = maxOf(0, fr.size - detailN)
        // r1 (Claude 0.7.4 review C): no storm motion in the archive signature. The automatic motion refreshes hourly and
        // every manual nudge changes it; with it in the signature each change invalidated every archive frame (all stubs),
        // so the loop fell to 10 frames and ~190 volumes were read and drawn again. Archive SRV frames keep the motion
        // they were drawn with; the detail tier (sig) follows the new motion.
        val deferNw = fastStartDeferNw && m == L2.REF
        val again = ArrayList<String>(); var drawn = 0
        // r1 (T2 finding): detail frames this pass will draw; 3 or more (a product / tilt / motion / filter change) are
        // handed to the screen one by one (below); the 1–2 of an ordinary poll are not
        val toDraw = if (publish) (detailFrom until fr.size).count { j -> val (jid, _, jc) = fr[j]
            val p = old["$jid/${jc.elNum}/${jc.t1}/${jc.nRadials}|${j == fr.size - 1}"]
            !(p != null && p.sig == sig && !(p.released && rerenderReleased)) && !(p == null && jc.isStub) } else 0
        fr.forEachIndexed { i, (id, vol, c) ->
            val full = i == fr.size - 1
            // v0.3.6: volume start + elevation number + sweep time (+ radial count while a sweep still grows)
            val fid = "$id/${c.elNum}/${c.t1}/${c.nRadials}"
            if (i < detailFrom) {
                val prev = old["$fid|L"]
                val frameNw = when {
                    m != L2.REF || !nw -> false
                    deferNw -> false
                    nwBatchKeys != null -> (fid in nwBatchKeys) || (prev?.nonWeather == true)
                    else -> true
                }
                val fLiteSig = "$prod/${lv.target}/$dl/$tdwrScans/f=$flt${caTag(prod, ca)}${nwTag(prod, frameNw)}"
                if (prev != null && prev.sig == fLiteSig) out += prev
                else if (c.isStub) again += "${c.t1}@${c.elNum}"      // drawn before, then dropped: read it again
                else out += renderLite(lv, vol, c, prod, fid, fLiteSig, mot, ca, flt, dl, frameNw)
                return@forEachIndexed
            }
            val prev = old["$fid|$full"]
            if (prev == null && c.isStub) { again += "${c.t1}@${c.elNum}"; return@forEachIndexed }
            if (prev != null && prev.sig == sig && !(prev.released && rerenderReleased)) { out += prev; return@forEachIndexed }
            out += renderFrame(lv, vol, c, prod, full, fid, sig, mot, ca, sm, flt, dl, nw, so); drawn++
            // r1 (T2 finding): a pass that draws several detail frames (product / tilt / SRV motion / filter change) hands
            // the list to the screen after each one, so the map uploads them and their bitmaps are
            // dropped as the pass goes; 0.7.4 held all ten frames' bitmaps until the end of the pass (the REF → VEL
            // switch at 200 frames peaked at +208–262 MB). Positions not drawn yet keep their previous frame.
            if (publish && l2Loading == null && toDraw >= 3 && i < fr.size - 1) {
                val part = ArrayList<L2Frame>(out.size + fr.size - i)
                part.addAll(out)
                for (j in i + 1 until fr.size) { val (jid, _, jc) = fr[j]
                    val jf = "$jid/${jc.elNum}/${jc.t1}/${jc.nRadials}"
                    (old["$jf|${j == fr.size - 1}"] ?: old["$jf|L"])?.let { part += it } }
                if (part.zipWithNext().any { (a, b) -> a.scan > b.scan }) part.sortBy { it.scan }
                framePosts++; post { l2Frames = withSnap(part) }
                // wait (briefly) for the map to take this frame's bitmaps before drawing the next, so a switch holds about
                // one frame's bitmaps at a time, not ten; no map (background) = the timeout, the pass goes on
                val nf = out.last()
                kotlinx.coroutines.withTimeoutOrNull(UPLOAD_WAIT_MS) { while (!nf.released) uploadTick.receive() }
            }
        }
        // v0.7.4: the archive images must fit the heap budget: the oldest are evicted first (the header says so); cap()
        // already shortened the loop from the estimate, this catches images larger than estimated
        val budget = LoopTiers.liteBudget(heapMax); var liteBytes = out.sumOf { it.lite?.bytes?.toLong() ?: 0L }; var evicted = 0
        while (liteBytes > budget) { val k = out.indexOfFirst { it.isLite }; if (k < 0) break; liteBytes -= out[k].lite!!.bytes; out.removeAt(k); evicted++ }
        if (evicted > 0) { val held = out.size; post { loopCapped = held } }
        if (again.isNotEmpty()) lv.restore(again)
        // v0.7.4: archive volumes whose frames are drawn leave memory (a stub stays); the detail tier is untouched
        if (detailFrom > 0) lv.compact(fr[detailFrom].third.t1, out.filter { it.isLite }.mapTo(HashSet()) { "${it.scan}@${it.cut.elNum}" })
        liteStats = out.count { it.isLite } to out.sumOf { it.lite?.bytes?.toLong() ?: 0L }
        // v0.5.0: Smooth was switched off during this pass: draw the whole loop again in Classic (once: sm is now false)
        if (sm && !smoothActive) return renderLoop(lv, prod, n, ag, carry = out)
        if (!publish) { pendingFrames = out; return }
        pendingFrames = null
        if (Logic.Loop.staleSite(gen0, restarts, lv.icao, l2Icao)) { log.add("old-site frames dropped (${lv.icao} pass after a switch to $l2Icao)"); return }
        if (out.zipWithNext().any { (a, b) -> a.scan > b.scan }) out.sortBy { it.scan }
        val same = out.size == l2Frames.size && out.indices.all { out[it] === l2Frames[it] }
        if (!same) framePosts++
        val gaps = loopGapsFor(lv, out.map { it.scan }, pick.step, n); shownStep = pick.step; val tail = log.view(20)
        post {
            if (Logic.Loop.staleSite(gen0, restarts, lv.icao, l2Icao)) return@post
            if (!same) { l2Frames = withSnap(out); l2Loading?.let { l2Loading = l2Frames.size to it.second } }
            loopGridStep = pick.step; loopGaps = gaps; logTail = tail; if (!l2Status.startsWith("Level II: loading loop")) l2Status = ""
        }
    }

    /** v0.7.4: archive frames drawn so far in this loop and their compressed bytes (diagnostics, heap budget). */
    @Volatile internal var liteStats = 0 to 0L; private set
    /** v0.7.4 test seam: frames kept as detail frames (LoopTiers.DETAIL; the 200-frame proof sets the loop length here
     *  to measure the 0.7.3 design, every frame a detail frame). */
    internal var detailN: Int = LoopTiers.DETAIL
    /** v0.7.4 test seam: the app's heap limit (the 200-frame proof runs it at the phone's 268 MB). */
    internal var heapMax: Long = Runtime.getRuntime().maxMemory()
    /** v0.7.4: the loop length actually held when the heap budget shortened it (0 = not shortened). */
    var loopCapped by mutableIntStateOf(0); private set
    /** r1 (second 0.7.4 review, MEDIUM 4): the loop length held now: the asked length (TDWR capped, Claude B) shortened
     *  by the heap budget from the measured archive image sizes (the estimate until 5 are drawn). Sets [loopCapped]. */
    private fun loopLenNow(icao: String): Pair<Int, Int> {
        val asked = LoopLen.forSite(loopN, L2.isTdwr(icao))
        val n = LoopTiers.cap(asked, heapMax, liteAvg())
        return n to (if (n < asked) n else 0)
    }
    private fun liteAvg(): Long = liteStats.let { (n, b) -> if (n >= 5) maxOf(b / n, LoopTiers.LITE_EST_BYTES / 4) else LoopTiers.LITE_EST_BYTES }
    private var liteTile: L2.Tile? = null; private var liteAt: Pair<Double, Double>? = null
    /** r1 (second 0.7.4 review, opt 13): one Deflater and index array for every archive image (render thread, l2Lock). */
    private val liteDeflater = java.util.zip.Deflater(LiteImage.LEVEL); private var liteIdx = ByteArray(0)
    /** v0.7.4: an archive frame: Classic, one LITE_PX² tile over ±460 km, compressed at once (LiteImage); the tile's pixel
     *  array is reused for every archive frame. */
    private suspend fun renderLite(lv: L2Live, vol: Volume, c0: Cut, prod: Int, fid: String, sig: String, mot: L2.Motion?, ca: Boolean, flt: Boolean, dl: Boolean, nw: Boolean): L2Frame {
        val m = L2.momentOf(prod)
        val lat = if (vol.lat.isNaN()) l2Lat else vol.lat; val lon = if (vol.lon.isNaN()) l2Lon else vol.lon
        if (liteAt != lat to lon) { liteTile = LoopTiers.liteTile(lat, lon); liteAt = lat to lon }
        val t = liteTile!!
        val t0 = System.nanoTime()
        val c = if (m == L2.VEL && (dl || mot != null)) deriveVel(c0, dl, mot, flt) else c0
        val mo = c.radials.firstNotNullOf { it.moms.getOrNull(m) }
        beforeDraw?.invoke("lite")
        val lut = L2.lut(prod, mo, L2.floorFor(prod, ca)); val ai = L2.azIndex(c)
        CpuRenderer.draw(listOf(t), c, m, lat, lon, lut, ai, flt, nw, ca)
        if (nw && m == L2.REF) lastNwStats = L2.nonWeatherMask(c, m, ca).stats.also { addMaskMs(it.ms) }
        // 0.7.15 (J, Claude #9): the 262,144-pixel opaque count only when a test hook reads it (as the detail path does)
        if (drawnHook != null || drawnHashHook != null) { val opaquePx = t.px.count { (it ushr 24) != 0 }
            drawnHook?.invoke(sig, "lite", opaquePx)
            drawnHashHook?.invoke(sig, "lite", opaquePx, t.px.contentHashCode()) }
        val img = LiteImage.encode(t.px, t.w, t.h, liteDeflater, liteIdx.takeIf { it.size >= t.w * t.h } ?: ByteArray(t.w * t.h).also { liteIdx = it })
        val range = c0.radials.firstNotNullOfOrNull { it.moms.getOrNull(m) }?.let { (it.first + it.ng.toDouble() * it.gs) / 1000.0 } ?: 0.0
        val nyq = c0.radials.firstOrNull { it.nyq > 0 }?.nyq ?: 0f
        val ms = (System.nanoTime() - t0) / 1_000_000
        return L2Frame(emptyList(), lv.icao, prod, c0.el, c0.t1, nyq, vol.vcp, Stubs.cut(c0), lat, lon, IntArray(0),
            "archive frame · ${img.bytes / 1000} kB · drawn in $ms ms", fid, false, sig, filter = flt, cmdEl = vol.vcpAngle(c0.elNum),
            lite = img, liteTile = t, rangeKmIn = range, nonWeather = nw)
    }
    private suspend fun renderFrame(lv: L2Live, vol: Volume, c0: Cut, prod: Int, full: Boolean, fid: String, sig: String, mot: L2.Motion?, ca: Boolean, sm: Boolean = false, flt: Boolean = filterOn, dl: Boolean = dealias, nw: Boolean = nonWeather, so: Boolean = softOn): L2Frame {
        val m = L2.momentOf(prod)
        val lat = if (vol.lat.isNaN()) l2Lat else vol.lat; val lon = if (vol.lon.isNaN()) l2Lon else vol.lon
        if (layoutAt != lat to lon) { layoutFull = L2.layout(lat, lon); layoutHalf = L2.layout(lat, lon, coreM = 500.0, outerM = 1000.0); layoutAt = lat to lon }
        val t0 = System.nanoTime()
        val filter = flt
        // v0.4.4 (BLK-2): the VEL interference mask is taken from the raw cut before dealiasing (deriveVel filter)
        val c = if (m == L2.VEL && (dl || mot != null)) deriveVel(c0, dl, mot, filter) else c0
        val mo = c.radials.firstNotNullOf { it.moms.getOrNull(m) }
        beforeDraw?.invoke(if (full) "full" else "half")
        val lut = L2.lut(prod, mo, L2.floorFor(prod, ca)); val ai = L2.azIndex(c)
        val layout = if (full) layoutFull else layoutHalf
        // v0.5.0: Smooth draws through FallbackRenderer: a failure is drawn again in Classic and switches Smooth off
        var drewSmooth = sm && smoothActive   // once switched off mid-pass, the rest of the pass draws Classic directly
        // v0.5.0 r2 (Claude MF-1): the slow-draw guard counts the draw call only, not the dealias / SRV step before it or
        // the bitmap copies after it. A Classic redraw after a smooth failure falls inside the timer but is never recorded
        // (drewSmooth is false by then, and Smooth is already off): intended, don't "fix"
        val d0 = System.nanoTime()
        if (drewSmooth) FallbackRenderer(if (so) softRenderer else smoothRenderer, renderer) { e -> drewSmooth = false; smoothOff("smooth drawing failed: ${e.javaClass.simpleName}") }
            .draw(layout, c, m, lat, lon, lut, ai, filter, nw, ca)
        else renderer.draw(layout, c, m, lat, lon, lut, ai, filter, nw, ca)
        if (nw && m == L2.REF) lastNwStats = L2.nonWeatherMask(c, m, ca).stats.also { addMaskMs(it.ms) }
        val drawMs = (System.nanoTime() - d0) / 1_000_000
        if (drawnHook != null || drawnHashHook != null) {
            val opaquePx = layout.sumOf { t -> t.px.count { (it ushr 24) != 0 } }
            val kind = if (full) "full" else "half"
            drawnHook?.invoke(sig, kind, opaquePx)
            drawnHashHook?.let { h ->
                var acc = 1
                for (t in layout) acc = 31 * acc + t.px.contentHashCode()
                h(sig, kind, opaquePx, acc)
            }
        }
        val bm = layout.map { t -> t to Bitmap.createBitmap(t.px, t.w, t.h, Bitmap.Config.ARGB_8888) }
        val ms = (System.nanoTime() - t0) / 1_000_000
        meter.render(ms)
        if (drewSmooth && full) slowGuard.record(drawMs)?.let { smoothOff(it) }
        val nyq = c0.radials.firstOrNull { it.nyq > 0 }?.nyq ?: 0f
        val ny = c0.radials.map { it.nyq }.filter { it > 0 }; val nyLo = ny.minOrNull() ?: 0f; val nyHi = ny.maxOrNull() ?: 0f
        val unfolded = m == L2.VEL && vol.nyqEst && L2.radarUnfolded(c0)
        val done = listOfNotNull(lv.cur, lv.prev).firstOrNull { it.vol === vol }?.doneAt?.get(c0.elNum)
        val latency = done?.takeIf { it > 0 }?.let { it - c0.t1 }
        val stats = "${"%.1f".format(java.util.Locale.US, lv.downloaded / 1e6)} MB dl (loop ${"%.1f".format(java.util.Locale.US, lv.histBytes / 1e6)}) · render $ms ms" + if (lv.mode == "archive") " · archive fallback" else ""
        val pw = lv.parserOf(vol)?.takeIf { it.warnings > 0 }
        val st2 = stats + (if (lv.mode == "tgftp") " · NWS tgftp" else "") + (pw?.let { " · ⚠ ${it.warnings} damaged record(s) skipped — scan may be incomplete (${it.lastWarning})" } ?: "")
        // v0.5.0 r2: a frame of a smooth pass that was drawn in Classic carries the Classic signature, so the Classic
        // re-pass after Smooth switches off reuses it instead of drawing it again
        val sigOut = if (sm && !drewSmooth) sig.substringBeforeLast("/e=") + "/e=sharp/s=false" else sig   // v0.6.0: = the Classic pass signature
        return L2Frame(bm, lv.icao, prod, c.el, c.t1, nyq, vol.vcp, c, lat, lon, ai, st2, fid, full, sigOut, nyLo, nyHi, vol.nyqEst, unfolded, latency, filter, drewSmooth, vol.vcpAngle(c0.elNum), nonWeather = nw)
    }

    /** Tap readout: value of a displayed Level II frame under a point. */
    fun l2Sample(lat: Double, lon: Double, f: L2Frame? = l2Frame): String? {
        f ?: return null
        if (f.isLite) return "Archive frame ${Logic.ct(f.scan)}: values are read on the newest ${LoopTiers.DETAIL} frames only"
        val s = L2.sampleGate(f.cut, L2.momentOf(f.prod), f.lat, f.lon, lat, lon, f.ai, f.filter, f.nonWeather, Logic.sigClearAir(f.sig)) ?: return null
        return readoutText(f.prod, s, Logic.distKm(f.lat, f.lon, lat, lon), f.icao, f.scan)
    }

    // ---------- v0.4.4 (P0-10 prep): diagnostic report lines ----------
    fun diagLines(): List<String> {
        val rt = Runtime.getRuntime()
        val fr = l2Frames.filter { !it.isLite }
        val est = fr.sumOf { f -> (if (f.full) layoutFull else layoutHalf).sumOf { it.w.toLong() * it.h } * 4L }
        return listOf(Diag.heapLine(rt.totalMemory() - rt.freeMemory(), rt.maxMemory()), Diag.textureLine(activeRenderer, fr.size, est),
            Diag.renderLine(activeRenderer, meter.renderTimes()), Diag.dataLine(meter.mbPerHour(Net.rxBytes.get()), meter.recentMbPerHour()))
    }
    /** v0.7.0: light data state and the loop's disk cache (extra report lines; [diagLines] keeps its 4 lines). */
    fun diagExtraLines(): List<String> = listOf(
        "Light data: ${if (lightData.active) "ON" else "off"} (${lightData.reason})",
        l2Cache?.let { c -> "Loop disk cache: ${c.hits.get()} reads from disk (${c.hitBytes.get() / 1_000_000} MB not downloaded), ${c.misses.get()} from the network; ${(Caches.l2?.bytes ?: 0L) / 1_000_000} MB on disk" }
            ?: "Loop disk cache: off",
        liteStats.let { (n, b) -> "Long loop: ${l2Frames.size} frames (${l2Frames.size - n} detail, $n archive images ${"%.1f".format(java.util.Locale.US, b / 1e6)} MB of ${LoopTiers.liteBudget(heapMax) / 1_000_000} MB budget)" + (if (loopCapped > 0) " · shortened to $loopCapped" else "") + " · ${live?.decodedHist ?: 0} history volumes decoded" },
        lastNwStats?.let { st -> "Non-weather mask: ${"%.1f".format(java.util.Locale.US, st.ms)} ms (${st.gates} gates across ${st.radials} radials)" } ?: "Non-weather mask: inactive")

    // ---------- NWS Level III storm tracks (58 STI) + TVS (61) + mesocyclones (141) ----------
    var stormJson by mutableStateOf<String?>(null); private set
    var stormInfo by mutableStateOf(""); private set
    var stormAt by mutableStateOf<Long?>(null); private set
    var stormCount by mutableIntStateOf(0); private set
    /** Fresh (≤ STORM_STALE_MS) NWS TVS/ETVS and mesocyclone (MDA strength ≥ 5) detections for the site; -1 = product unavailable. */
    var tvsCount by mutableIntStateOf(-1); private set
    var mesoCount by mutableIntStateOf(-1); private set
    private var stormOn = false; private var stormIcao = ""; private var stormJob: Job? = null
    private var sti: L3.Product? = null; private var tvs: L3.Product? = null; private var md: L3.Product? = null
    fun configureStorms(on: Boolean, icao: String) {
        if (on == stormOn && icao == stormIcao && (stormJob != null || !on)) return
        stormOn = on; stormIcao = icao; restartStorms()
    }
    /** v0.3.6 (S4): `keep` (app resume, same site) only restarts the job; the last products stay on the map until new
     *  ones arrive instead of the tracks blinking off for a minute. A site or on/off change clears them. */
    private fun restartStorms(keep: Boolean = false) {
        stormJob?.cancel(); stormJob = null
        if (!keep) { sti = null; tvs = null; md = null; stormJson = null; stormSig = emptyList(); smartPick.reset(); stormInfo = ""; stormAt = null; stormCount = 0; tvsCount = -1; mesoCount = -1 }
        if (!stormOn || stormIcao.isEmpty()) return
        val ic = stormIcao
        stormJob = loop(STORM_MS) {
            val got = listOf(L3.STI, L3.TVS, L3.MD).map { code -> try { Result.success(L3.decode(Net.bytes(L3.url(code, ic)))) } catch (e: CancellationException) { throw e } catch (e: Throwable) { Result.failure(e) } }
            val now = System.currentTimeMillis()
            fun fresh(p: L3.Product?) = p != null && now - p.volTimeMs in -120_000L..STORM_STALE_MS
            val s0 = got[0].getOrNull(); val t0 = got[1].getOrNull(); val m0 = got[2].getOrNull()
            sti = s0?.takeIf { fresh(it) }; tvs = t0?.takeIf { fresh(it) }; md = m0?.takeIf { fresh(it) }
            rebuildStorms()
            stormAt = sti?.volTimeMs; stormCount = sti?.tracks?.size ?: 0
            val nT = tvs?.features?.count { it.kind == "TVS" || it.kind == "ETVS" } ?: 0
            val nM = md?.features?.count { it.kind == "MDA" || it.kind == "MDA elev" } ?: 0
            tvsCount = if (tvs == null) -1 else nT; mesoCount = if (md == null) -1 else nM
            stormInfo = when {
                s0 == null -> "Storm tracks: $ic STI download/decode failed (${got[0].exceptionOrNull()?.message ?: "?"}); nothing drawn"
                sti == null -> "Storm tracks: newest $ic STI product is from ${Logic.ctDay(s0.volTimeMs, now)} (stale, older than ${STORM_STALE_MS / 60_000} min): nothing drawn"
                else -> "NWS $ic storm tracks · volume ${Logic.ct(sti!!.volTimeMs)} · ${sti!!.tracks.size} cells · TVS/ETVS ${if (tvs == null) "n/a" else nT} · mesocyclones ${if (md == null) "n/a" else nM}"
            }
        }
    }
    // v0.3.4: which cells get a forecast track (Logic.Tracks) depends on the user's position and the warning polygons
    private var meLat: Double? = null; private var meLon: Double? = null
    /** Significant cells, most significant first, with why (for the tap readout and the Layers sheet). */
    var stormSig by mutableStateOf<List<Pair<String, List<String>>>>(emptyList()); private set
    fun setStormContext(lat: Double?, lon: Double?) {
        if (lat == meLat && lon == meLon) return
        meLat = lat; meLon = lon; if (sti != null) rebuildStorms()
    }
    fun onAlertsChanged() { if (sti != null) rebuildStorms() }
    /** 0.8.0 (C2): the storm timer for a place from the tracks held now (null = storm tracks off). */
    fun stormTimer(place: String, lat: Double, lon: Double, now: Long = System.currentTimeMillis()): StormTimer.Verdict? {
        if (!stormOn || stormIcao.isEmpty()) return null
        // 0.8.1 (Claude r1 H1 / Gemini H1): the tracks' radar goes in, so a place out of its range is "unknown"
        val s = sti; return StormTimer.verdict(place, lat, lon, s?.let { StormTimer.cellsOf(it) }.orEmpty(), s?.volTimeMs, now, s?.let { Triple(stormIcao, it.lat, it.lon) })
    }
    /** v0.3.6 Smart hysteresis: cells tracked last time keep their track while they stay in the top KEEP_RANK. */
    private val smartPick = Logic.Tracks.Smart()
    private fun rebuildStorms() {
        val s = sti
        val cells = if (s == null) emptyList() else Logic.Tracks.cells(s, tvs, md, meLat, meLon, Logic.Tracks.stormWarnings(alertsJson))
        val pick = smartPick.update(cells); val byId = cells.associateBy { it.id }
        stormSig = pick.map { it to Logic.Tracks.reasons(byId.getValue(it)) }
        stormJson = L3.geojson(s, tvs, md, true, pick.toSet())
    }
    /** Tap readout for the nearest storm-track cell / TVS / mesocyclone within 8 km. */
    fun stormSample(lat: Double, lon: Double): String? {
        var best: Pair<Double, String>? = null
        fun consider(d: Double, s: String) { if (d < 8.0 && (best == null || d < best!!.first)) best = d to s }
        sti?.let { p -> for (t in p.tracks) { val (la, lo) = p.ll(t.pos)
            val why = stormSig.firstOrNull { it.first == t.id }?.second
            consider(Logic.distKm(lat, lon, la, lo), "Storm ${t.id} (NWS STI): " + (t.dbz?.let { "max $it dBZ · " } ?: "") +
                (if (why != null) "tracked: ${why.joinToString(", ")} · " else "") + (if (t.dirFrom != null) "moving from ${t.dirFrom}° at ${t.kt} kt" else if (t.fc.isEmpty()) "new or slow cell, no forecast" else "moving") +
                (if (t.fc.isNotEmpty() && why != null) " · line = NWS straight-line forecast, ticks every 15 min to 45 min (estimate)" else "") + " · ${Logic.ct(p.volTimeMs)}") } }
        tvs?.let { p -> for (f in p.features) { val (la, lo) = p.ll(f.pos)
            consider(Logic.distKm(lat, lon, la, lo) - 1.0, "NWS ${f.kind} (tornado vortex signature algorithm${f.stormId?.let { ", storm $it" } ?: ""}) · ${Logic.ct(p.volTimeMs)} · radar detection, not a confirmed tornado") } }
        md?.let { p -> for (f in p.features.filter { it.kind == "MDA" || it.kind == "MDA elev" }) { val (la, lo) = p.ll(f.pos)
            consider(Logic.distKm(lat, lon, la, lo) - 0.5, "NWS mesocyclone ${f.label}${f.sr?.let { ", strength rank $it" } ?: ""}${f.stormId?.let { ", storm $it" } ?: ""}${if (f.kind == "MDA elev") " (elevated)" else ""} · ${Logic.ct(p.volTimeMs)}") } }
        return best?.second
    }

    /** v0.7.0 (on-demand 3D): the nearest NWS TVS/ETVS to (lat, lon) as (lat, lon, km), or null when none is loaded. */
    fun nearestTvs(lat: Double, lon: Double): Triple<Double, Double, Double>? {
        val p = tvs ?: return null
        return p.features.filter { it.kind == "TVS" || it.kind == "ETVS" }.map { f -> val (la, lo) = p.ll(f.pos); Triple(la, lo, Logic.distKm(lat, lon, la, lo)) }
            .minByOrNull { it.third }
    }

    private var site = ""; private var prod = "OFF"; private var state = ""; private var comp = true
    private var compJob: Job? = null; private var siteJob: Job? = null; private var alertJob: Job? = null; private var spcJob: Job? = null
    private var errJob: Job? = null

    private fun fail(msg: String, e: Throwable) {
        if (e is CancellationException) throw e          // cancellation is normal, never shown
        err = "$msg: ${e.message ?: e.javaClass.simpleName}"
        errJob?.cancel(); errJob = viewModelScope.launch { delay(30_000); err = "" }
    }
    private fun loop(period: Long, body: suspend () -> Unit) = viewModelScope.launch {
        while (isActive) { if (foreground) body(); delay(period) }
    }

    fun configure(site: String, prod: String, state: String, comp: Boolean) {
        if (comp != this.comp || compJob == null) { this.comp = comp; restartComp() }
        if (site != this.site || prod != this.prod || siteJob == null) { this.site = site; this.prod = prod; restartSite() }
        if (state != this.state || alertJob == null) { this.state = state; restartAlerts() }
        if (spcJob == null) restartSpc()
    }
    override fun refreshAll() { restartComp(); restartSite(); restartAlerts(); restartSpc(); if (l2On) restartL2(); if (stormOn) restartStorms(keep = true) }
    companion object {
        /** v0.4.4 (P0-4): tap readout text. The value is the RAW value; a gate the interference mask hides says "filtered". */
        fun readoutText(prod: Int, s: L2.GateSample, km: Double, icao: String, scan: Long): String {
            val m = L2.momentOf(prod); val t = L2.TABLES[prod]
            val v = when { s.raw == 0 -> "below threshold"; s.raw == 1 -> "range folded"
                m == L2.VEL -> "%.0f kt %s".format(java.util.Locale.US, kotlin.math.abs(s.value!!), if (s.value < 0) "inbound" else "outbound")
                prod == L2.RHO -> "CC %.3f".format(java.util.Locale.US, s.value); else -> "%.1f %s".format(java.util.Locale.US, s.value, t.unit) }
            val filt = when (s.maskKind) {
                1 -> " (filtered: interference)"
                2 -> " (filtered: non-weather)"
                else -> if (s.masked) " (filtered)" else ""
            }
            return "${t.name} $v$filt · ${"%.0f".format(java.util.Locale.US, km * 0.621)} mi from $icao · ${Logic.ct(scan)}"
        }
        const val L2_MS = 10_000L; const val STORM_MS = 60_000L; const val STORM_STALE_MS = 20 * 60_000L
        /** v0.6.0: Windy re-check (a new HRRR run is fetched once; same run = no request). */
        const val WINDY_POLL_MS = 10 * 60_000L
        /** v0.6.1: the map's start zoom (MapLibreHost), used for the first arrows before the camera reports. */
        const val START_ZOOM = 6.6
        /** r1 (second 0.7.4 review, opt 12): a long loop's frame list goes to the screen every this many backfill files. */
        const val RENDER_BATCH = 5
        /** r1 (T2 finding): how long a multi-frame pass waits for the map to upload a frame before drawing the next. */
        const val UPLOAD_WAIT_MS = 400L
        /** v0.6.0: a downloaded full volume is reused for cross-sections for this long. */
        const val XS_REUSE_MS = 10 * 60_000L }

    private fun restartComp() { compJob?.cancel(); if (!comp) { compValid = null; compBust = 0; compJob = null; return }
        var last = -1L
        compJob = loop(Logic.COMP_MS) {
            try { val v = Logic.parseValid(Net.get(Logic.compMeta()))
                // v0.3.6.3: the newest-tile check runs before anything is published, so valid time, fallback and bust change together
                val fb = if (v != null && v != last) newestCompMissing(v) else compNewestRel
                compNewestRel = fb
                // v0.3.8: never overwrite a good compValid with null (meta glitch → blank composite)
                if (v != null) { compValid = v; if (v != last) { last = v; compBust = v / 1000 } } }
            catch (e: Throwable) { fail("Composite check failed", e); if (compBust == 0L) compBust = System.currentTimeMillis() / 60000 }
        } }
    private suspend fun newestCompMissing(v: Long): Boolean {
        val arch = Logic.compProbeTiles(Logic.compArchiveTiles(v)); val rel = Logic.compProbeTiles(Logic.compTiles(0, v / 1000))
        val a = try { Net.bytes(arch).size } catch (e: CancellationException) { throw e } catch (e: Exception) { log.add("composite ${Logic.ct(v)}: timestamped tile failed (${e.message ?: e.javaClass.simpleName})"); null }
        val r = if (a == null || a <= Logic.EMPTY_TILE) try { Net.bytes(rel).size } catch (e: CancellationException) { throw e } catch (e: Exception) { null } else null
        val fb = Logic.compNewestFallback(a, r)
        if (fb != compNewestRel) log.add(if (fb) "composite ${Logic.ct(v)}: newest frame from IEM latest layer (timestamped tile ${a?.let { "$it B" } ?: "failed"}${r?.let { ", latest $it B" } ?: ""})"
            else "composite ${Logic.ct(v)}: timestamped tile OK again")
        logTail = log.view(20); return fb
    }
    private fun restartSite() { siteJob?.cancel(); siteValid = null
        if (prod == "OFF" || site.isEmpty()) { siteKey = ""; siteJob = null; return }
        val s = site; val p = prod; var last = -1L
        siteKey = "$s|$p|${System.currentTimeMillis() / 60000}"
        siteJob = loop(Logic.SITE_MS) {
            try { val v = Logic.parseValid(Net.get(Logic.siteMeta(s, p))); siteValid = v
                if (v != null && v != last) { if (last > 0) siteKey = "$s|$p|${v / 1000}"; last = v } }
            catch (e: Throwable) { fail("K$s scan check failed", e) }
        } }
    private fun restartAlerts() { alertJob?.cancel(); val st = state; if (st.isEmpty()) return
        alertJob = loop(Logic.ALERT_MS) { alertsTick { Alerts.load(st) } } }
    /** 0.8.5 (item 10: the 4:56 PM Tornado Warning's notice came ~8 min late, after the map banner): every in-app alert
     *  refresh (60 s) is followed at once by the notification poll, so a warning the map shows is never waiting for the
     *  next background poll (15 min WorkManager, or storm mode every 90 s when the service may run). */
    @Volatile var notifyPoll: (suspend () -> Unit)? = null
    internal suspend fun alertsTick(load: suspend () -> Pair<String, Int>) {
        try { val (gj, n) = load(); alertsJson = gj; onAlertsChanged(); alertCount = n; alertsAt = System.currentTimeMillis() }
        catch (e: Throwable) { fail("Alerts failed", e) }
        try { notifyPoll?.invoke() } catch (e: CancellationException) { throw e } catch (e: Throwable) { log.add("notification poll failed: ${e.message}") }
    }
    private fun restartSpc() { spcJob?.cancel()
        spcJob = loop(Logic.SPC_MS) {
            try { val s = Net.get(Logic.SPC_D1); spcJson = s; spcAt = System.currentTimeMillis(); spcMax = Logic.spcMax(s) }
            catch (e: Throwable) { fail("SPC failed", e) }
        } }
}
