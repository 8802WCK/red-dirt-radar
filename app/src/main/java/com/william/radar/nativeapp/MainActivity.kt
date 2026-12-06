package com.william.radar.nativeapp

import androidx.core.graphics.toColorInt
import androidx.core.content.edit
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlin.math.roundToInt
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.maplibre.android.MapLibre

class MainActivity : ComponentActivity() {
    val goTo = mutableStateOf<Triple<Double, Double, String?>?>(null)
    /** v0.4.5 (parked item): MapView state across a process restart (rotation keeps the activity: configChanges). */
    var savedMapState: Bundle? = null; private set
    /** v0.4.5: set by RadarScreen while its MapController is alive. */
    var mapStateSaver: ((Bundle) -> Unit)? = null
    var mapLowMemory: (() -> Unit)? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        savedMapState = savedInstanceState?.getBundle(MAP_STATE)
        MapLibre.getInstance(this)
        handleGoTo(intent)
        setContent { MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF2AD1FF), surface = Color(0xFF0C1016), background = Color(0xFF05070A))) { RadarScreen() } }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        mapStateSaver?.let { save -> outState.putBundle(MAP_STATE, Bundle().also(save)) }
    }
    @Deprecated("Android still calls it below API 34")
    override fun onLowMemory() { @Suppress("DEPRECATION") super.onLowMemory(); mapLowMemory?.invoke() }
    override fun onTrimMemory(level: Int) { super.onTrimMemory(level); if (MapController.trimFreesMap(level)) mapLowMemory?.invoke() }
    companion object { const val MAP_STATE = "mapView" }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); setIntent(intent); handleGoTo(intent)
    }
    private fun handleGoTo(i: Intent?) {
        if (i == null || !i.hasExtra(AlertBg.EXTRA_LAT)) return
        goTo.value = Triple(i.getDoubleExtra(AlertBg.EXTRA_LAT, 0.0), i.getDoubleExtra(AlertBg.EXTRA_LON, 0.0), i.getStringExtra(AlertBg.EXTRA_HEAD))
        i.removeExtra(AlertBg.EXTRA_LAT)
    }
}

private val Panel = Color(0xD90C1016)   // v0.3.1: translucent so the map shows through

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RadarScreen() {
    val ctx = LocalContext.current
    val prefs = remember { Prefs.get(ctx) }
    val sites = remember { Logic.parseSites(ctx.assets.open("sites.json").bufferedReader().readText()) }
    // v0.4.4: the map half lives in MapController (MapView, lifecycle, setup, loop upload, composite sync)
    // v0.4.5: MapController is a real seam (MapHost + MapPort); the screen sees only MapPort, never MapLibre types
    val act = ctx as? MainActivity
    val mc = remember { MapController(ctx, act?.savedMapState) }
    val rm = mc.map
    // v0.3.1: the dark basemap (OpenFreeMap, free/no key) becomes the default once; later choices are remembered
    var base by remember { mutableStateOf(Prefs.basemap(prefs)) }
    var autoMap by remember { mutableStateOf(Prefs.autoMapSite(prefs)) }
    var autoSite by remember { mutableStateOf(Prefs.autoSite(prefs) && !autoMap) }
    var lastAutoSwitch by remember { mutableLongStateOf(0L) }   // U3: at most one auto switch per 10 min
    var lastMapSwitch by remember { mutableLongStateOf(0L) }    // 0.7.8 (Scope 2): map-center auto hysteresis
    var site by remember { mutableStateOf(Prefs.startSite(prefs, sites)) }   // v0.7.1: last used, else last manual pick
    var mapCenter by remember { mutableStateOf(site.lat to site.lon) }
    var mapZoom by remember { mutableStateOf<Double?>(null) }   // 0.8.0 (B1): last camera-idle zoom
    var showComp by remember { mutableStateOf(prefs.getBoolean("comp", true)) }
    var siteProd by remember { mutableStateOf(Prefs.siteProd(prefs).also { Prefs.ensureCfgv(prefs) }) } // OFF, N0B, N0S — read before ensureCfgv
    var l2On by remember { mutableStateOf(prefs.getBoolean("l2", true)) }
    var l2Prod by remember { mutableIntStateOf(prefs.getInt("l2Prod", L2.REF)) }
    var l2Tilt by remember { mutableFloatStateOf(prefs.getFloat("l2Tilt", 0.5f)) }
    var readout by remember { mutableStateOf<String?>(null) }
    // v0.6.1: a tap's point stays inspected; its text follows the frame on screen (Logic.Inspect), readout = other messages
    var inspect by remember { mutableStateOf<Logic.Inspect?>(null) }
    // 0.7.5: 7/14/21/30/50/75 (LoopLen.COUNTS); a saved 10 (0.7.4 default) maps to 14; 100/200 map to 75
    var l2Loop by remember { mutableIntStateOf(LoopLen.normalize(prefs.getInt("l2Loop", LoopLen.DEFAULT))) }
    var l2LoopLast by remember { mutableIntStateOf(Prefs.loopLast(prefs)) }
    var showClearAir by remember { mutableStateOf(Prefs.showClearAir(prefs)) }
    var hideNonWeather by remember { mutableStateOf(Prefs.hideNonWeather(prefs)) }
    // v0.3.3 loop pacing (remembered): speed Slow/Normal/Fast, crossfade (off = hard cuts), TDWR rapid 2-min spacing
    var l2Speed by remember { mutableIntStateOf(prefs.getInt("l2Speed", 1)) }
    var l2Fade by remember { mutableStateOf(Prefs.loopFade(prefs)) }   // v0.4.4: crossfade on by default (one-time migration)
    var l2Rapid by remember { mutableStateOf(prefs.getBoolean("l2Rapid", false)) }
    // v0.3.7: TDWR long-range-only by default (consistent 417 km frames); "All scans" keeps Doppler repeats too
    var tdwrScans by remember { mutableIntStateOf(prefs.getInt("tdwrScans", Logic.TDWR_SCANS_LONG)) }
    var l2Dealias by remember { mutableStateOf(prefs.getBoolean("l2Dealias", true)) }
    var spikeFilter by remember { mutableStateOf(Prefs.spikeFilter(prefs)) }   // v0.4.4: Layers → Advanced
    var gpuCheck by remember { mutableStateOf(Prefs.gpuCheck(prefs)) }   // v0.4.5: Layers → Advanced, default off
    // v0.5.0: Smooth / Classic (Layers; default Smooth). r2 (Claude rec. 2): Smooth is plain Kotlin + MapLibre bilinear
    // filtering, so it does not need the GPU check; the check runs only when Advanced → "GPU check" is on (default off).
    var smoothWant by remember { mutableStateOf(Prefs.smoothRadar(prefs)) }
    var softWant by remember { mutableStateOf(Prefs.softEdges(prefs)) }   // v0.6.0: Layers → Edges
    // v0.6.0 BETA features, both off by default (Layers → Beta)
    var windyBeta by remember { mutableStateOf(Prefs.windyBeta(prefs)) }
    var windyField by remember { mutableIntStateOf(Prefs.windyField(prefs)) }
    // v0.7.0 (William: 3D "like Radar Omega", not always on): the 0.6.0 "3D (beta)" switch and ✂ two-tap tool are gone.
    // A "3D" button is offered only after a tap on a tornado threat (Storm3D.offer); nothing downloads before it is pressed.
    var s3dAt by remember { mutableStateOf<Pair<Double, Double>?>(null) }   // centre of the offered storm
    var lastTap by remember { mutableStateOf<Pair<Double, Double>?>(null) }   // 0.8.5: last tapped point (centre for the 2D | 3D control)
    var s3dYaw by remember { mutableFloatStateOf(200f) }
    var s3dPitch by remember { mutableFloatStateOf(25f) }
    var s3dMin by remember { mutableFloatStateOf(Storm3D.THRESHOLDS.first()) }
    var windyFh by remember { mutableIntStateOf(Windy.FH) }   // v0.7.0: forecast hour on screen (back to +1 h each launch)
    var lightMode by remember { mutableIntStateOf(prefs.getInt("lightData", 0)) }   // v0.7.0: 0 Auto, 1 Always, 2 Off
    var net by remember { mutableStateOf<LightData.Net?>(null) }
    LaunchedEffect(windyBeta, windyField) { prefs.edit { putBoolean("windyBeta", windyBeta); putInt("windyField", windyField) } }
    LaunchedEffect(softWant) { prefs.edit { putBoolean("softEdges", softWant) } }
    var gpuVerdict by remember { mutableStateOf<GpuProbe.Verdict?>(null) }
    val gpuLine = gpuVerdict?.line ?: GpuProbe.Verdict.NotRun.line
    LaunchedEffect(gpuCheck, smoothWant) { prefs.edit { putBoolean("gpuCheck", gpuCheck); putBoolean("smoothRadar", smoothWant) } }
    // 0.5.0 build (Claude N2): the probe keys on the diagnostic switch only, so Smooth/Classic toggles never re-run it
    LaunchedEffect(gpuCheck) {
        gpuVerdict = if (gpuCheck) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { GpuProbe.verdict() } else null
    }
    var advanced by remember { mutableStateOf(false) }
    var setupDone by remember { mutableStateOf(Prefs.setupCardDone(prefs)) }
    var motManual by remember { mutableStateOf(prefs.getBoolean("motManual", false)) }
    var motDir by remember { mutableFloatStateOf(prefs.getFloat("motDir", 240f)) }
    var motKt by remember { mutableFloatStateOf(prefs.getFloat("motKt", 30f)) }
    val player = remember { LoopPlayerState() }   // 0.7.5-r3: index (-1 = newest) + shown scan, shared with tests
    var showAlerts by remember { mutableStateOf(true) }; var showSpc by remember { mutableStateOf(true) }
    var showStmt by remember { mutableStateOf(prefs.getBoolean("showStmt", true)) }   // v0.3.6 (F9): class 0, statements & other
    var showWatches by remember { mutableStateOf(prefs.getBoolean("showWatches", true)) }   // v0.3.6: watches, own switch
    // v0.3.4: storm tracks Off / Smart / All (remembered). Users who had turned v0.3.3 tracks off stay off.
    // v0.3.6 (review item 7): only a choice made with the chip / Layers is remembered ("trackModeUserSet"); the value
    // 0.3.4/0.3.5 wrote on every launch is dropped once, so those installs start in Smart again
    // v0.3.6 (F7): one-time migration "tracksMig" = 36 (Logic.Tracks.migrate)
    var trackMode by remember { mutableIntStateOf(Prefs.trackMode(prefs)) }
    fun chooseTrackMode(m: Int) { trackMode = m; prefs.edit { putInt("trackMode", m); putBoolean("trackModeUserSet", true) } }
    var trackPast by remember { mutableStateOf(prefs.getBoolean("trackPast", false)) }
    fun chooseTrackPast(v: Boolean) { trackPast = v; prefs.edit { putBoolean("trackPast", v) } }   // F7: written only on a choice
    val showStorms = trackMode != Logic.Tracks.OFF
    var opLight by remember { mutableFloatStateOf(Prefs.opacityLight(prefs)) }   // r2: 0.9 default, user's own kept
    var opDark by remember { mutableFloatStateOf(Prefs.opacityDark(prefs)) }   // full opacity on black, like the verify renders
    var playing by remember { mutableStateOf(true) }
    var loopMenu by remember { mutableStateOf(false) }
    var follow by remember { mutableStateOf(true) }
    var me by remember { mutableStateOf<Location?>(null) }
    val vm: RadarVm = viewModel()
    DisposableEffect(vm) { vm.notifyPoll = { if (Prefs.warnAlertsOn(Prefs.get(ctx))) AlertBg.poll(ctx) }; onDispose { vm.notifyPoll = null } }   // 0.8.5 (item 10)
    val l2Frames = vm.l2Frames
    var mapShownKey by remember { mutableStateOf<String?>(null) }
    val l2Scans = remember(l2Frames) { l2Frames.map { it.scan } }
    // 0.7.5-r3 (S1): the index is retargeted by scan time in this composition, before the map is asked for a frame
    val l2Keys = remember(l2Frames) { l2Frames.map { it.key } }
    val l2IdxNow = player.idxNow(l2Scans)
    val l2Wanted = player.wanted(l2Frames, l2Scans)   // r2: one tested rule (V074r2Test, V075r3AndroidTest)
    var scrubbing by remember { mutableStateOf(false) }   // v0.6.0: hard cuts while the slider is dragged (no fade lag)
    // 0.7.8 (Scope 0): one consistent display index & frame across Header, Slider, Scrub label, and Map
    val displayIdx = if (!l2On || l2Frames.isEmpty()) -1
        else if (scrubbing && l2IdxNow in l2Frames.indices) l2IdxNow
        else AlertWatch.uiFrameIndex(l2Keys, mapShownKey, if (l2IdxNow in l2Frames.indices) l2IdxNow else l2Frames.lastIndex)
    val l2Shown = if (!l2On || displayIdx !in l2Frames.indices) null else l2Frames[displayIdx]
    val shownNow = rememberUpdatedState(l2Shown)
    val stormsNow = rememberUpdatedState(showStorms)
    var frameLbl by remember { mutableStateOf("") }
    var compFrameT by remember { mutableStateOf<Long?>(null) }
    var bottomPx by remember { mutableIntStateOf(0) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var sheet by remember { mutableStateOf("") } // layers, sites, alerts
    var tapped by remember { mutableStateOf<List<AlertInfo>>(emptyList()) }
    val state = site.state

    // ---------- location ----------
    var hasLoc by remember { mutableStateOf(ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED || ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) }
    val notifyPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) AlertBg.ensure(ctx) }
    // v0.4.5 (parked item): notification permission asked once at startup, after the location prompt (one dialog at a time)
    fun askNotifyOnce() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && Logic.askNotifyAtStart(Build.VERSION.SDK_INT, Prefs.warnAlertsOn(prefs), AlertBg.canNotify(ctx), Prefs.notifyAsked(prefs))) {
            Prefs.setNotifyAsked(prefs); runCatching { notifyPerm.launch(Manifest.permission.POST_NOTIFICATIONS) } }
    }
    val permL = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r -> hasLoc = r.values.any { it }; askNotifyOnce() }
    val bgLocPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val batteryPerm = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { }
    var stormBlocked by remember { mutableStateOf(Prefs.stormBlocked(prefs)) }
    var ignoreBatt by remember { mutableStateOf(AlertBg.ignoringBattery(ctx)) }
    var dndOk by remember { mutableStateOf(AlertBg.tornadoBypassesDnd(ctx)) }   // v0.4.4: setup card
    var stormErr by remember { mutableStateOf(Prefs.stormStartError(prefs)) }
    LaunchedEffect(Unit) { if (!hasLoc) permL.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) else askNotifyOnce() }
    var places by remember { mutableStateOf(Prefs.places(prefs)) }
    var warnOn by remember { mutableStateOf(Prefs.warnAlertsOn(prefs)) }
    var warnSvr by remember { mutableStateOf(Prefs.includeSvrFfw(prefs)) }
    var placeName by remember { mutableStateOf(AlertWatch.nextName(places)) }
    // 0.8.0 (C4): the place picked from My places (storm timer + Sun & Moon use it until ◎ is tapped)
    var selPlace by remember { mutableStateOf(places.firstOrNull { it.id == Prefs.selPlace(prefs) }) }
    var placesMenu by remember { mutableStateOf(false) }
    var stands by remember { mutableStateOf(Prefs.stands(prefs)) }   // 0.8.0 (C5)
    LaunchedEffect(me?.latitude, me?.longitude, me?.time) { me?.let { Prefs.setLastFix(prefs, it.latitude, it.longitude, it.time, it.elapsedRealtimeNanos, if (it.hasAccuracy()) it.accuracy else null) } }
    // v0.7.2: where the Sun & Moon card and the shooting-hours mark are computed (good fix → last fix → current site)
    val sunPlace = remember(me, site, selPlace) { MyPlace.sunPlace(selPlace, SunMoon.place(me?.let { siteFixOf(it) }, Prefs.lastFix(prefs)?.let { it.lat to it.lon }, site, Prefs.lastFixAcc(prefs))) }
    val lifeOwner = LocalLifecycleOwner.current
    DisposableEffect(lifeOwner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) {
                ignoreBatt = AlertBg.ignoringBattery(ctx); dndOk = AlertBg.tornadoBypassesDnd(ctx); stormErr = Prefs.stormStartError(prefs)
                if (ignoreBatt) {
                    Prefs.setStormBlocked(prefs, false); stormBlocked = false
                    // v0.4.3: if storm mode is still in its 45-min hold, start the service again after a pause.
                    if (Prefs.warnAlertsOn(prefs) && System.currentTimeMillis() < Prefs.stormUntil(prefs)) StormService.start(ctx)
                }
                else stormBlocked = Prefs.stormBlocked(prefs)
            }
        }
        lifeOwner.lifecycle.addObserver(obs)
        onDispose { lifeOwner.lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(sheet, warnOn) {
        if (warnOn && sheet == "layers" && !Prefs.batteryPrompted(prefs) && !AlertBg.ignoringBattery(ctx)) {
            Prefs.setBatteryPrompted(prefs, true)
            try { batteryPerm.launch(AlertBg.batterySettingsIntent(ctx)) } catch (_: Exception) { AlertBg.openBatterySettings(ctx) }
        }
    }
    /** 0.8.0 (C4): one tap to a saved place: map at town zoom, nearest radar (manual pick, as the map-center chip). */
    fun goPlace(pl: AlertWatch.Place) {
        val j = MyPlace.jump(pl, sites)
        rm?.moveTo(pl.lat, pl.lon, j.zoom); follow = false; selPlace = pl; Prefs.setSelPlace(prefs, pl.id)
        // 0.8.1 (Claude r1 M8): the radar switches only for a place > 150 km from it, never in an auto site mode; the
        // site mode and the site product (siteProd) are left alone (0.8.0 set manual mode and turned an OFF product on)
        val sw = MyPlace.switchTo(pl, site, j.site, autoSite || autoMap)
        if (sw != null) { site = sw; Prefs.setManualSite(prefs, sw.id) }   // manual mode: the picked radar is remembered
        vm.log.add("my place ${pl.name}${if (sw != null) " → ${sw.id}" else ""}")
    }
    // 0.8.0 (C3): the widget follows the app's saved loop and storm timer (no polling of its own)
    DisposableEffect(vm) {
        // 0.8.1: + the radar's position (thumbnail dots); runs on the save thread, so the redraw is off the main thread
        vm.onSnapSaved = { scan, ic, la, lo -> Prefs.get(ctx).edit().putLong("widgetScan", scan).putString("widgetSite", ic)
            .putFloat("widgetLat", la.toFloat()).putFloat("widgetLon", lo.toFloat()).apply(); RadarWidget.refresh(ctx) }
        vm.widgetPlaced = { RadarWidget.placed(ctx) }   // 0.8.1 (Gemini): no thumbnail work without a widget
        onDispose { vm.onSnapSaved = null; vm.widgetPlaced = { false } }   // 0.8.2 (Gemini r2 M2): a late save writes no thumbnail
    }
    val go = act?.goTo?.value
    LaunchedEffect(go) {
        val t = go ?: return@LaunchedEffect
        rm?.moveTo(t.first, t.second, 9.0); follow = false
        act.goTo.value = null
    }
    DisposableEffect(hasLoc) {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val l = LocationListener { loc -> if (me == null || loc.accuracy <= (me?.accuracy ?: 9e9f) * 2 || loc.time - (me?.time ?: 0) > 60_000) me = loc }
        @SuppressLint("MissingPermission") fun start() {
            listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }.forEach { p ->
                runCatching { lm.getLastKnownLocation(p)?.let { if (me == null) me = it } }
                runCatching { lm.requestLocationUpdates(p, 30_000L, 200f, l) } }
        }
        if (hasLoc) start()
        onDispose { runCatching { lm.removeUpdates(l) } }
    }
    // 0.8.4 (alerts location): each time the screen comes to the foreground, ask for one fresh fix (fused / GPS /
    // network, Android 11+), cancelled after FRESH_FIX_TIMEOUT_MS; the last known fix above stays the fallback.
    // Foreground only: no background location permission.
    LaunchedEffect(hasLoc, mc.resumed) {
        if (!hasLoc || !mc.resumed || Build.VERSION.SDK_INT < 30) return@LaunchedEffect
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val cs = android.os.CancellationSignal()
        @SuppressLint("MissingPermission", "NewApi") fun ask(p: String) = runCatching {
            lm.getCurrentLocation(p, cs, ctx.mainExecutor) { loc -> if (loc != null && loc.time >= (me?.time ?: 0L)) me = loc } }
        try {
            listOf("fused", LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                .filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }.forEach { ask(it) }
            kotlinx.coroutines.delay(Logic.FRESH_FIX_TIMEOUT_MS)
        } finally { cs.cancel() }
    }
    LaunchedEffect(me, rm, autoSite, follow) {
        val loc = me ?: return@LaunchedEffect; val r = rm ?: return@LaunchedEffect
        r.setMe(loc.latitude, loc.longitude)
        // v0.3.6: hysteresis, so driving between two radars does not flip the site back and forth
        // v0.7.1: poor (> 5 km) or stale (> 30 min) fixes never move the site; same location updates, no extra polling
        if (autoSite) { val n = Logic.autoSiteFor(sites, true, site, siteFixOf(loc), lastAutoSwitch, System.currentTimeMillis())
            if (n.id != site.id) { site = n; lastAutoSwitch = System.currentTimeMillis(); vm.log.add("auto site → ${n.id}") } }
        if (follow) r.moveTo(loc.latitude, loc.longitude)
    }

    // ---------- map (v0.4.4: MapController) ----------
    DisposableEffect(mc) {
        act?.mapStateSaver = { mc.onSaveInstanceState(it) }; act?.mapLowMemory = { mc.onLowMemory() }
        onDispose { act?.mapStateSaver = null; act?.mapLowMemory = null }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> mc.onLifecycle(e, vm) }
        owner.lifecycle.addObserver(obs); onDispose { owner.lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(Unit) {
        mc.start(site.lat, site.lon, onGesture = { follow = false }, onTap = { t ->
                val storm = if (stormsNow.value) vm.stormSample(t.lat, t.lon) else null
                val r = mc.map
                // v0.3.6: list every layer under the finger, not just the top one
                val here = r?.let { it.featuresAt(t.x, t.y) + it.rasterLayersShown() }.orEmpty()
                // v0.6.1: the Level II value is sampled from the frame on screen as the loop plays (Logic.Inspect)
                readout = null; inspect = Logic.Inspect(t.lat, t.lon, storm, here)
                // v0.3.6.1 (must-fix 5): only warnings open the alert sheet; a tap inside a watch, advisory or statement
                // just lists it in the readout above (long-press lists every feature with its layer)
                val under = r?.alertsAt(t.x, t.y).orEmpty()
                // v0.7.0: offer 3D only for a tornado threat: a NWS TVS/ETVS within 10 km of the tap, or a Tornado Warning
                // under the finger. Centre = the TVS when it is that close, else the tapped point.
                lastTap = t.lat to t.lon
                val tv = if (l2On) vm.nearestTvs(t.lat, t.lon) else null
                s3dAt = if (l2On && Storm3D.offer(tv?.third, under.map { it.event }))
                    (if (tv != null && tv.third <= Storm3D.TVS_KM) tv.first to tv.second else t.lat to t.lon) else null
                val a = Logic.sheetAlerts(under); if (a.isNotEmpty()) { tapped = a; sheet = "alerts" } },
            // v0.3.6 (D1): long-press = "what's under my finger": every visible non-raster feature (layer, kind, event, id,
            // sig), the Level II sample with its scan time, and the composite frame time
            onLongPress = { t ->
                val r = mc.map
                val lines = ArrayList<String>(r?.debugAt(t.x, t.y).orEmpty())
                if (l2On) shownNow.value?.let { f -> lines += "Level II ${Logic.ct(f.scan)}: ${vm.l2Sample(t.lat, t.lon, f) ?: "no echo"}" }
                if (r != null && r.compShown()) compFrameT?.let { lines += "Composite frame ${Logic.ct(it)}" }
                inspect = null; readout = if (lines.isEmpty()) "Nothing drawn here" else lines.joinToString("\n"); vm.log.add("long-press: ${lines.size} items") })
    }
    // v0.6.0-r1: 3D off → no pick mode, no open section sheet, and the VM drops its full volume and result
    // v0.7.0: the 3D sheet closed (or never open) → the VM drops the volume, scene, image and section
    LaunchedEffect(sheet) { if (sheet != "storm3d") vm.clearStorm3d() }
    LaunchedEffect(site) { s3dAt = null; lastTap = null }
    LaunchedEffect(windyBeta, windyField, site, windyFh) { vm.configureWindy(windyBeta, Windy.Field.entries[windyField.coerceIn(0, Windy.Field.entries.size - 1)], site.lat, site.lon, windyFh) }
    // v0.7.0 light data: Auto follows the phone's network (metered / Data Saver / weak), Always, Off
    // v0.7.0 r1: NetWatch (capabilities + Data Saver broadcast); LightData.Tracker adds hysteresis and a 3-min hold
    DisposableEffect(Unit) {
        val w = NetWatch(ctx) { net = it }
        net = w.read(); w.start()
        onDispose { w.stop() }
    }
    val lightTracker = remember { LightData.Tracker() }
    var lightDec by remember { mutableStateOf(lightTracker.decide(LightData.mode(lightMode), net)) }
    LaunchedEffect(lightMode, net) {
        while (true) {
            lightDec = lightTracker.decide(LightData.mode(lightMode), net)
            val until = lightTracker.pendingUntil() ?: break   // a held change: look again when the hold ends
            delay((until - System.currentTimeMillis()).coerceAtLeast(1_000L))
        }
    }
    LaunchedEffect(lightDec) { vm.applyLightData(lightDec) }
    LaunchedEffect(lightMode) { prefs.edit { putInt("lightData", lightMode) } }
    // v0.7.4: light data also caps long loops at 50; r1 (Claude review B): a TDWR (e.g. TOKC) at LoopLen.TDWR_MAX
    // 0.7.14: "Load all" in the Frames menu lifts the light-data cap for this session (not saved)
    var loadAll by remember { mutableStateOf(false) }
    val loopLoad = LoopLen.forSite(if (loadAll) l2Loop else LoopLen.forData(l2Loop, lightDec), L2.isTdwr(Logic.icao(site)))
    val loopAsked = LoopLen.forSite(l2Loop, L2.isTdwr(Logic.icao(site)))
    val capNote = LightData.capNote(lightDec, loopLoad, loopAsked)
    // v0.6.1: arrows laid out for the camera (vm.windyArrows), rebuilt on camera idle from the cached grids
    // v0.6.1-r1 (Chief of Staff #1): WindyPush sends the field image only when it is a new image (run/field/place)
    val windyPush = remember { WindyPush() }
    LaunchedEffect(rm, vm.windyArrows, vm.windyOut, windyBeta) { rm?.let { windyPush.push(it, vm.windyArrows?.takeIf { windyBeta && vm.windyOut != null }, vm.windyOut?.image?.takeIf { windyBeta }) } }
    DisposableEffect(rm) {
        rm?.setOnCameraIdle { la, lo, z ->
            vm.windyCamera(la, lo, z)
            mapCenter = la to lo; mapZoom = z   // 0.8.0 (B1)
            if (autoMap) {
                val t = System.currentTimeMillis()
                val n = Logic.autoMapSite(sites, site, la, lo, lastMapSwitch, t)
                if (n.id != site.id) { site = n; lastMapSwitch = t; vm.log.add("auto map site → ${n.id}") }
            }
        }
        onDispose { rm?.setOnCameraIdle(null) }
    }
    LaunchedEffect(rm, base) { rm?.setBasemap(base); prefs.edit { putString("base", base.name); putInt("baseMig", 31) } }
    val opacity = if (base == Basemap.DARK) opDark else opLight
    LaunchedEffect(rm, opacity) { rm?.setOpacity(opacity); prefs.edit { putFloat("op", opLight); putFloat("opDark", opDark) } }
    // v0.3.6: three independent switches: warnings + advisories, watches, statements & other (F9 class 0)
    LaunchedEffect(rm, showAlerts, showStmt, showWatches) { rm?.setAlertsVisible(showAlerts, showStmt, showWatches)
        prefs.edit { putBoolean("showStmt", showStmt); putBoolean("showWatches", showWatches) } }
    LaunchedEffect(rm, showSpc) { rm?.setSpcVisible(showSpc) }
    LaunchedEffect(site, autoSite, autoMap, siteProd, showComp) {
        prefs.edit { putString("site", site.id); putString("siteProd", siteProd); putBoolean("comp", showComp); putInt("cfgv", 2) }
        Prefs.setSiteAutoMode(prefs, autoSite, autoMap)
    }
    LaunchedEffect(site, siteProd, state, showComp) { vm.configure(site.id, if (Logic.tdwr(site)) "OFF" else siteProd, state, showComp) }
    val loopStep = if (l2Rapid && Logic.tdwr(site) && tdwrScans == Logic.TDWR_SCANS_ALL) Logic.Loop.RAPID_STEP_MS else Logic.Loop.STEP_MS
    val smoothAsk = RenderMode.decide(smoothWant, null).smooth   // the session fallback is the view model's own
    val renderNote = RenderMode.decide(smoothWant, vm.smoothFallbackUi).note
    LaunchedEffect(site, l2On, l2Prod, l2Tilt, l2Loop, loopLoad, l2Dealias, motManual, motDir, motKt, loopStep, tdwrScans, spikeFilter, smoothAsk, softWant, showClearAir, hideNonWeather) {
        vm.configureL2(l2On, Logic.icao(site), site.lat, site.lon, l2Prod, l2Tilt, loopLoad, l2Dealias, if (motManual) L2.Motion.fromDirSpeed(motDir.toDouble(), motKt.toDouble()) else null, loopStep, tdwrScans, spikeFilter, smoothAsk, softWant, showClearAir, hideNonWeather); readout = null; inspect = null
        prefs.edit { putBoolean("l2", l2On); putInt("l2Prod", l2Prod); putFloat("l2Tilt", l2Tilt); putInt("l2Loop", l2Loop); if (l2Loop > 1) putInt("l2LoopLast", l2Loop); putBoolean("l2Dealias", l2Dealias); putBoolean("motManual", motManual); putFloat("motDir", motDir); putFloat("motKt", motKt); putInt("tdwrScans", tdwrScans); putBoolean("spikeFilter", spikeFilter) }
        Prefs.setShowClearAir(prefs, showClearAir); Prefs.setHideNonWeather(prefs, hideNonWeather) }
    LaunchedEffect(l2Speed, l2Fade, l2Rapid) { prefs.edit { putInt("l2Speed", l2Speed); putBoolean("l2Fade", l2Fade); putBoolean("l2Rapid", l2Rapid) } }
    // 0.8.0 (B1): per-frame hold follows the map zoom (and Light data) — Logic.Loop.holdFor
    // 0.8.1 (Claude r1 Low): only the zoom threshold crossing recomposes here (derivedStateOf), not every camera stop
    val zoomedIn by remember { derivedStateOf { (mapZoom ?: 0.0) >= Logic.Loop.ZOOM_HOLD_FROM } }
    val playMs = Logic.Loop.holdFor(Logic.Loop.speedMs(l2Speed), if (zoomedIn) Logic.Loop.ZOOM_HOLD_FROM else null, lightDec.active)
    LaunchedEffect(rm, l2Fade, playMs, scrubbing, l2Frames.size) { rm?.fadeMs = Logic.Loop.fadeMs(l2Fade && !scrubbing, Logic.Loop.frameMsFor(l2Frames.size, playMs)) }
    // v0.3.3 player: per-frame times from Logic.Loop.schedule (even grid, newest held 1.5 s); a new frame list does not
    // restart the loop or cut the newest-frame dwell (the player follows the shown scan time into the new list)
    val hasLoop = l2On && l2Frames.size >= 2
    // 0.7.5–0.7.10 played once 2+ frames existed while "loading k/n" was still showing. 0.7.11 (video-1201c): the player
    // holds the newest frame until the load finishes (Logic.Loop.playerIdle), then plays the whole loop from its oldest.
    // 0.7.5-r3: the player lives in LoopPlayer.kt (the same code the tests drive): parks while not resumed without
    // resetting the index; no loop resets the index AND the shown scan (S2); a new list retargets by scan time.
    // 0.7.13: hold on newest only below the play prefix (Logic.Loop.loadHold); above it the loop plays while older frames fill in
    // 0.7.13-r2 (Claude F5): all four loop decisions from one pure, tested function
    val loopUi = Logic.Loop.loopUi(l2On, playing, vm.l2Loading, l2Frames.size)
    val l2Hold = loopUi.hold
    LoopPlayerEffect(player, l2Scans, playing, hasLoop, mc.resumed, playMs, loopStep, l2Hold, resetKey = l2LoopResetKey(Logic.icao(site), l2On, l2Loop), filling = loopUi.filling)
    val l2Fresh = Logic.l2Fresh(l2On, vm.l2Frame?.scan, now)
    // v0.7.3 (DIAG Q2): no IEM composite under fresh Level II (it drew a neighbour radar's blocky clear-air staircase next
    // to the Level II echoes); every composite call below uses compShown, the user's toggle stays showComp
    // v0.7.4: clear-air VCPs only, never under a TDWR, one scan of grace on the archive fallback (Claude 0.7.3 review)
    val compFresh = Logic.compL2Fresh(l2On, vm.l2Frame?.scan, now, vm.l2Archive, vm.loopGridStep)
    val compShown = Logic.compVisible(showComp, compFresh, vm.l2Frame?.vcp, Logic.tdwr(site))
    LaunchedEffect(rm, l2Shown?.smooth, l2Shown?.prod) { mc.coreFilter(l2Shown?.smooth == true, l2Shown?.prod ?: L2.REF) }   // v0.5.0
    // 0.7.8-r2 (Scope 0 / B5): shared display wiring exercised directly by both RadarScreen and V078AndroidTest
    val l2ActivePlay = loopUi.activePlay
    L2DisplayEffect(mc, vm, l2On, l2Frames, l2Wanted, if (l2On) player.ahead(l2Frames, l2Scans, l2ActivePlay) else null, l2ActivePlay, mapShownKey) { mapShownKey = it }
    // r1 (second 0.7.4 review, LOW 11): Level II off frees the archive pixels/bitmap and the map's streaming texture
    LaunchedEffect(rm, l2On) { if (rm != null && !l2On) mc.releaseLite() }
    // v0.3.7.2: ring only for REF short-range (not TDWR VEL/SRV/SW, not high NEXRAD tilts)
    LaunchedEffect(rm, l2Shown?.key, l2Shown?.rangeKm, l2On, l2Prod, site) {
        val r = rm ?: return@LaunchedEffect; val f = l2Shown
        if (!l2On || f == null) r.setRangeRing(0.0, 0.0, null)
        else r.setRangeRing(f.lat, f.lon, Logic.shortRangeRingKm(f.prod, f.cut, f.rangeKm, Logic.tdwr(site)))
    }
    LaunchedEffect(rm, l2Fresh, vm.siteKey) { rm?.setSiteVisible(!l2Fresh) }
    // v0.3.6 (F6): while the Level II loop plays, the composite under it shows the frame nearest the Level II scan on
    // screen (hidden when none is within 5 min); its own timer loop stops. One clock for both layers.
    val l2Looping = l2On && l2Frames.size >= 2
    // v0.3.6.1 (must-fix 4): composite frames reach back as far as the Level II loop (30–90 min, 15-min buckets)
    val compMins = Logic.compMinutes(if (l2Looping) vm.compValid?.let { cv -> l2Frames.firstOrNull()?.let { cv - it.scan } } ?: 0L else 0L)
    // v0.3.7.2: exact match or nearest within COMP_HOLD_MS (not keyed off r.frame); v0.4.4: body in MapController.syncComp
    fun syncComp() { mc.comp.sync(l2Looping, compShown, vm.compValid, l2Shown?.scan)?.let { compFrameT = it.time; frameLbl = it.label } }
    LaunchedEffect(rm, l2Looping, l2Shown?.scan, vm.compValid, vm.compBust, compShown, compMins) { if (rm != null) syncComp() }

    // ---------- push VM data into the map (no network here) ----------
    // v0.3.6.3 (review item 3): layers only for the composite frames the Level II loop maps to (≤ 1 per Level II frame)
    val compKeep = Logic.compKeep(compMins, vm.compValid, if (l2Looping) l2Frames.map { it.scan } else emptyList(), l2Looping)
    // v0.4.4-r2: setComposite then the loop sync, in one tested call (CompositeSync.set; V044Test.compositeSetThenSync)
    LaunchedEffect(rm, vm.compBust, compShown, compKeep, vm.compNewestRel, l2Looping) { if (rm == null) return@LaunchedEffect
        mc.comp.set(compShown && vm.compBust > 0, vm.compBust, compKeep, vm.compValid, vm.compNewestRel, looping = l2Looping,
            showComp = compShown, shownScan = l2Shown?.scan)?.let { compFrameT = it.time; frameLbl = it.label } }
    LaunchedEffect(rm, vm.siteKey) { val r = rm ?: return@LaunchedEffect; val k = vm.siteKey.split("|")
        if (k.size == 3) r.setSite(k[0], k[1], k[2].toLong()) else r.setSite(null, "", 0) }
    LaunchedEffect(rm, stands) { rm?.setStands(Stands.geojson(stands)) }   // 0.8.0 (C5)
    LaunchedEffect(rm, vm.alertsJson) { val r = rm ?: return@LaunchedEffect; vm.alertsJson?.let { r.setAlerts(it) } }
    LaunchedEffect(rm, vm.stormJson) { rm?.setStorms(vm.stormJson) }
    LaunchedEffect(rm, trackMode, trackPast) { rm?.setTrackMode(trackMode, trackPast) }
    // which cells get tracks depends on where you are (≤ 40 km); ~1 km steps so GPS jitter does not rebuild the layer
    LaunchedEffect(me?.latitude?.let { (it * 100).roundToInt() }, me?.longitude?.let { (it * 100).roundToInt() }) { vm.setStormContext(me?.latitude, me?.longitude) }
    LaunchedEffect(site, showStorms) { vm.configureStorms(showStorms, Logic.icao(site)) }
    LaunchedEffect(rm, vm.spcJson) { val r = rm ?: return@LaunchedEffect; vm.spcJson?.let { r.setSpc(it) } }
    LaunchedEffect(rm, playing, compShown, vm.compValid, l2Looping, mc.resumed) {
        val r = rm ?: return@LaunchedEffect
        if (l2Looping) return@LaunchedEffect   // F6: driven by the Level II player above
        if (!mc.resumed) return@LaunchedEffect   // v0.4.4 (timers): no composite animation while the screen is not resumed
        while (isActive) {
            if (r.frameCount > 0) {
                // its own loop plays the last 30 min only (the older layers exist for the Level II loop)
                val first = r.frameMinutes.indexOfFirst { it <= 30 }.coerceAtLeast(0)
                val i = if (playing) (if (r.frame < first || r.frame >= r.frameCount - 1) first else r.frame + 1) else r.frameCount - 1
                r.showFrame(i); val m = r.frameMinutes.getOrElse(i) { 0 }
                frameLbl = vm.compValid?.let { Logic.ct(it - m * 60_000L) } ?: (if (m == 0) "latest" else "-$m min"); compFrameT = vm.compValid?.let { it - m * 60_000L }
            }
            delay(if (playing && r.frame == r.frameCount - 1) 1500 else 650)
            if (!playing) delay(1000)
        }
    }
    // v0.4.4 (gap "timers"): the 15 s clock runs only while the screen is resumed (it catches up at once on resume), and
    // the 250 ms composite-gate tick only while a gated layer is waiting to drop (RadarMap.gatePending).
    LaunchedEffect(mc.resumed) {
        if (!Logic.Timers.clock(mc.resumed)) return@LaunchedEffect
        while (isActive) { now = System.currentTimeMillis(); mc.tickGate(now); delay(Logic.Timers.CLOCK_MS) }
    }
    LaunchedEffect(rm, mc.gatePending) {
        if (rm == null || !Logic.Timers.gateTick(mc.gatePending)) return@LaunchedEffect
        while (isActive && mc.gatePending) { delay(Logic.Timers.GATE_TICK_MS); mc.tickGate() }
    }

    // ---------- header model (v0.3.1) ----------
    var hdrOpen by remember { mutableStateOf(false) }
    var hdrPin by remember { mutableStateOf(prefs.getBoolean("hdrPin", false)) }
    var hdrTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(hdrPin) { prefs.edit { putBoolean("hdrPin", hdrPin) } }
    LaunchedEffect(hdrOpen, hdrPin, hdrTick) { if (hdrOpen && !hdrPin) { delay(8_000); hdrOpen = false } }
    val tdwrSite = Logic.tdwr(site)
    val l2Times = l2Frames.map { it.scan }
    val radarOk = Logic.radarOkMin(l2Times)
    val l2Failed = vm.l2Status.startsWith("Level II failed")
    val chips = buildList {
        if (l2On) add(Logic.Feed("${if (tdwrSite) Logic.icao(site) else "L2"} ${L2.TABLES[l2Prod].name}${vm.l2Frame?.let { " " + Logic.elLabel(it.cmdEl, it.el) } ?: ""}", vm.l2Frame?.scan, radarOk, radar = true, failed = l2Failed) to true)
        add(Logic.Feed(if (showComp && !compShown) "Comp standby" else "Comp", vm.compValid, 10, radar = !l2On) to showComp)   // v0.7.3: hidden under fresh Level II
        if (siteProd != "OFF" && !tdwrSite) add(Logic.Feed("IEM $siteProd${if (l2Fresh) " standby" else ""}", vm.siteValid, 10) to true)
        add(Logic.Feed(if (vm.alertsAt == null) "Alerts" else "Alerts ${vm.alertCount}", vm.alertsAt, 3) to (showAlerts || showWatches || showStmt))
        add(Logic.Feed("SPC ${vm.spcMax}", vm.spcAt, 20) to showSpc)
        add(Logic.Feed("Tracks ${vm.stormCount}", vm.stormAt, 12) to (showStorms && vm.stormAt != null))
    }
    // 0.8.0 (C2): storm timer for the picked place, else a fresh fix, else Home (MyPlace.target)
    val timerAt = MyPlace.target(selPlace, me?.takeIf { now - it.time <= AlertWatch.FIX_MAX_AGE_MS }?.let { it.latitude to it.longitude }, places)
    // 0.8.1 (Gemini M1): stormInfo + site in the keys, so turning storm tracks on (or a failed pull) shows at once
    val timer = remember(vm.stormAt, vm.stormInfo, site.id, timerAt, now / 60_000L, showStorms) { timerAt?.let { t -> vm.stormTimer(t.first, t.second, t.third, now) } }
    // 0.8.1: saved with its absolute ETA + the track volume (fresh data re-stamps an unchanged line); no "" write while storm
    // tracks are still being configured (startup flicker); the redraw decodes off the main thread
    // 0.8.2 (Gemini r2 M1/M3, Claude r2 S2): keyed on what CHANGED (not the minute-ticking words); the place dot has its own effect
    // 0.8.3 (Claude r3 S4): a location-only user stores nothing until the first fix attempt resolved (a fix, no permission, or 10 s)
    var locResolved by remember { mutableStateOf(false) }
    LaunchedEffect(hasLoc, me != null) { if (!hasLoc || me != null) locResolved = true else { delay(10_000); locResolved = true } }
    val widgetVerdict = RadarWidget.toSave(timer, showStorms, RadarWidget.hasPlaceOrPending(timerAt != null, locResolved))
    LaunchedEffect(RadarWidget.sig(widgetVerdict), vm.stormAt, showStorms) {   // 0.8.3 (Gemini r3 L2): showStorms is a key
        if (!RadarWidget.shouldSave(widgetVerdict, showStorms)) return@LaunchedEffect
        if (RadarWidget.saveTimer(ctx, widgetVerdict, vm.stormAt)) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { RadarWidget.refresh(ctx) } }
    LaunchedEffect(timerAt, locResolved) { if (timerAt == null && !locResolved) return@LaunchedEffect; kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        if (RadarWidget.savePlaceDot(ctx, timerAt?.second, timerAt?.third)) RadarWidget.refresh(ctx) } }
    // a widget placed after the last loop save: allow one thumbnail write from the current loop on resume
    LaunchedEffect(mc.resumed) {
        if (mc.resumed && kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { RadarWidget.thumbWanted(RadarWidget.placed(ctx), RadarWidget.thumbFile(RadarWidget.dir ?: ctx.cacheDir).isFile) }) vm.allowThumbWrite() }
    val myWarn = remember(vm.alertsJson, me?.latitude, me?.longitude) { me?.let { Logic.warningsAt(vm.alertsJson, it.latitude, it.longitude) } ?: emptyList() }
    val hdr = run {
        val notes = ArrayList<Pair<String, Long>>()
        if (myWarn.isNotEmpty()) notes += "In effect at your location: ${myWarn.joinToString(", ")}. Tap the shaded area on the map for the NWS text." to 0xFFFF8A80
        else if (me == null) notes += "Your location is off, so warnings for your exact spot can't be checked. Warning areas are still drawn on the map." to 0xFFFFCC80
        if (l2On) Logic.loopNote(l2Times, Logic.icao(site), l2Tilt, tdwrSite)?.let { notes += it to 0xFF9AD0FF }
        if (l2On) vm.l2Frame?.let { f -> if (L2.isTdwr(f.icao)) notes += Logic.tdwrNote(f.icao, f.scan, f.latencyMs) to 0xFF9AD0FF
            f.stats.substringAfter("⚠", "").takeIf { it.isNotBlank() }?.let { notes += "⚠${it.trim()}." to 0xFFFFCC80 } }
        if (showStorms && vm.stormInfo.isNotEmpty()) notes += vm.stormInfo to 0xFFB8C2D6
        timer?.takeIf { it.kind != StormTimer.Kind.NONE }?.let { notes += "⏱ ${it.text}" to (if (it.kind == StormTimer.Kind.ETA) 0xFFFFD84AL else 0xFFB8C2D6L) }
        if (l2On && vm.l2Status.isNotEmpty()) notes += vm.l2Status to 0xFFFFCC80
        if (l2On && vm.l2Loading == null) for (g in vm.loopGaps) notes += Logic.Loop.gapNote(g.first, g.second, g.third) to 0xFFFFCC80   // U4 / F8; v0.3.7 hide while loading
        if (vm.err.isNotEmpty()) notes += vm.err to 0xFFFF8A80
        // r1 (second 0.7.4 review, MEDIUM 4): the header says when memory shortened the loop (CHANGES / LongLoop said so; 0.7.4 showed it only in Layers)
        if (l2On) Logic.Loop.cappedNote(vm.loopCapped, LoopLen.forSite(l2Loop, tdwrSite))?.let { notes += it to 0xFFFFD84A }
        if (l2On && loopLoad < LoopLen.forSite(l2Loop, tdwrSite)) notes += "Light data (${lightDec.reason}): loading $loopLoad of $l2Loop frames." to 0xFFFFD84AL
        if (l2On && vm.l2Loading == null && vm.loopCapped == 0) Logic.Loop.availableNote(l2Frames.size, loopLoad)?.let { notes += it to 0xFFFFD84AL }
        if (!hasLoc) notes += "Location off: tap ◎ to allow, or pick a radar site." to 0xFFFFCC80
        if (l2On) Logic.staleRadarNote(l2Frames.lastOrNull()?.scan, System.currentTimeMillis())?.let { notes += it to 0xFFFF6E6EL }   // 0.8.4 (KAMA)
        if (Logic.setupCardShown(warnOn, setupDone, ignoreBatt, dndOk)) notes += "Tornado alerts need a one-time setup: open Layers." to 0xFFFFCC80
        val frameT = if (l2On && l2Shown != null) l2Shown.scan else if (compShown) compFrameT else null
        val latestT = if (l2On && l2Shown != null) l2Frames.last().scan else vm.compValid
        // v0.4.0: index from the key the map is actually showing so the yellow time and the N/M counter stay together
        val (hdrIdx, hdrCount) = if (l2On) Logic.uiHeaderFrame(displayIdx.coerceAtLeast(0), l2Frames.size, vm.l2Loading?.second) else 0 to 1
        if (l2On) vm.l2FilterLoading?.let { (fd, ft) -> notes += Logic.filterLoadingNote(fd, ft) to 0xFF9AD0FF }
        l2Shown?.let { f -> Logic.shortRangeNote(f.prod, f.cut, f.rangeKm, tdwrSite)?.let { notes += it to 0xFF9AD0FF } }
        val modeSuffix = when { autoMap -> " · map auto"; autoSite -> " · nearest site (auto)"; else -> "" }
        HeaderState(Logic.icao(site), "${site.name}, ${site.state}$modeSuffix",
            if (l2On) "${L2.TABLES[l2Shown?.prod ?: l2Prod].name} ${(l2Shown ?: vm.l2Frame)?.let { Logic.elLabel(it.cmdEl, it.el) } ?: "%.1f°".format(java.util.Locale.US, l2Tilt)}" else "Composite",
            frameT, latestT, hdrIdx, hdrCount,
            Logic.health(chips.filter { it.second }.map { it.first }, now), myWarn, maxOf(0, vm.tvsCount), maxOf(0, vm.mesoCount), chips, notes, now,
            if (l2On) vm.l2Loading else null, vm.logTail,
            // v0.7.3 (DIAG Q3): "clear-air · ~9 min scans" when the shown NEXRAD volume is clear-air
            if (l2On && !tdwrSite) l2Shown?.let { Logic.clearAirHint(it.vcp, vm.loopGridStep) } else null,
            vcp = if (l2On) l2Shown?.vcp else null)
    }

    // map credits (OpenFreeMap/OSM, Esri) and logo sit just above the bottom panel so they stay visible
    LaunchedEffect(rm, bottomPx) { rm?.setChromeMargins(bottomPx) }
    BackHandler(enabled = sheet.isNotEmpty()) { sheet = "" }

    // ---------- UI ----------
    Box(Modifier.fillMaxSize().background(Color(0xFF05070A))) {
        AndroidView({ mc.view }, Modifier.fillMaxSize())
        // ---- v0.3.1 header: one slim translucent line over the map; tap for details ----
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp)
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))) {
            StatusHeader(hdr, hdrOpen || hdrPin, hdrPin, { if (hdrPin) { hdrPin = false; hdrOpen = false } else hdrOpen = !hdrOpen; hdrTick++ },
                { hdrPin = it; hdrOpen = it; hdrTick++ })
        }
        // v0.3.6 (F7): the chip opens an Off / Smart / All menu (0.3.5 cycled on each tap, so a slider drag that ended on
        // the chip silently changed the mode); 12 dp more clearance above the bottom panel / slider
        val dens = androidx.compose.ui.platform.LocalDensity.current
        // v0.7.3 (DIAG Q4): the pill only when tracks are on and no loop is playing (Layers still switches tracks)
        val loopPlaying = loopUi.loopPlaying || (playing && !l2On && compShown)
        // v0.7.4 (Claude 0.7.3 review): TracksPill owns its menu state, so hiding the pill (loop starts) closes the menu
        // and it never reopens by itself when the pill comes back (0.7.3 kept trackMenu = true across the hide)
        fun pickMapNearest() {
            val n = Logic.autoMapSite(sites, site, mapCenter.first, mapCenter.second, picked = true)
            autoSite = false; autoMap = false; follow = false
            if (n.id != site.id) {
                site = n; lastMapSwitch = System.currentTimeMillis(); Prefs.setManualSite(prefs, n.id)
                if (Logic.tdwr(n)) l2On = true else if (siteProd == "OFF") siteProd = "N0B"
                vm.log.add("map center site → ${n.id}")
            }
        }
        val mapCand = remember(mapCenter, site.id, autoMap) { if (!autoMap) Logic.mapNearestCandidate(sites, site, mapCenter.first, mapCenter.second) else null }
        if (mapCand != null) {
            val candIcao = Logic.icao(mapCand)
            Box(
                Modifier.align(Alignment.BottomStart).padding(start = 10.dp, bottom = with(dens) { bottomPx.toDp() } + 20.dp)
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("mapNearestBtn")
                    .clip(RoundedCornerShape(50)).background(Color(0xD9123A5A))
                    .clickable(role = Role.Button) { pickMapNearest() }
                    .semantics { contentDescription = "Switch to nearest radar to map center, $candIcao" }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(Modifier.clearAndSetSemantics {}, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    androidx.compose.foundation.Canvas(Modifier.size(14.dp)) {
                        val c = Color(0xFF7FD4FF); val sw = 1.4.dp.toPx(); val r = size.minDimension * 0.32f
                        drawCircle(c, radius = r, style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
                        drawCircle(c, radius = 1.6.dp.toPx())
                        val cx = size.width / 2f; val cy = size.height / 2f; val o = size.minDimension * 0.48f; val i = r
                        drawLine(c, androidx.compose.ui.geometry.Offset(cx, cy - o), androidx.compose.ui.geometry.Offset(cx, cy - i), sw)
                        drawLine(c, androidx.compose.ui.geometry.Offset(cx, cy + i), androidx.compose.ui.geometry.Offset(cx, cy + o), sw)
                        drawLine(c, androidx.compose.ui.geometry.Offset(cx - o, cy), androidx.compose.ui.geometry.Offset(cx - i, cy), sw)
                        drawLine(c, androidx.compose.ui.geometry.Offset(cx + i, cy), androidx.compose.ui.geometry.Offset(cx + o, cy), sw)
                    }
                    Text(candIcao, fontSize = 13.sp, color = Color(0xFF7FD4FF), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                }
            }
        }
        if (Logic.Tracks.pillVisible(trackMode, loopPlaying)) TracksPill(trackMode, showStorms,
            Modifier.align(Alignment.BottomEnd).padding(end = 10.dp, bottom = with(dens) { bottomPx.toDp() } + 22.dp)) { i ->
            chooseTrackMode(i); android.widget.Toast.makeText(ctx, Logic.Tracks.toast(i), android.widget.Toast.LENGTH_SHORT).show() }
        // 0.8.5: always-visible 2D | 3D control (works with or without a tornado warning; the warning / TVS shortcuts stay)
        Mode3dToggle(sheet == "storm3d", on2d = { if (sheet == "storm3d") sheet = "" }, on3d = {
            val tdwr = L2.isTdwr(Logic.icao(site))
            val note = Logic.Mode3d.note(l2On, tdwr, lightDec.active)
            if (note != null) android.widget.Toast.makeText(ctx, note, android.widget.Toast.LENGTH_LONG).show()
            if (Logic.Mode3d.opens(l2On)) {
                val c = Logic.Mode3d.centre(s3dAt, lastTap, site.lat to site.lon)
                vm.storm3d(Logic.icao(site), c.first, c.second, s3dYaw.toDouble(), s3dPitch.toDouble(), s3dMin); sheet = "storm3d" } },
            Modifier.align(Alignment.CenterEnd).padding(end = 6.dp))
        // bottom controls (thumb zone)
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().onGloballyPositioned { bottomPx = it.size.height }
            .background(Panel, RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp))
            .navigationBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp)) {
            // v0.6.1: re-sampled only when the shown frame changes (cached per key), not on every crossfade recomposition
            val inspectText = inspect?.text(if (l2On) l2Shown?.key else null) { la, lo -> vm.l2Sample(la, lo, l2Shown) }
            // v0.7.0 (hunting wind): with Windy on, a tap also gives the wind + gust there for the forecast hour on screen
            val tapWind = if (windyBeta && readout == null) inspect?.let { vm.windAt(it.lat, it.lon) } else null
            (readout ?: inspectText?.let { if (tapWind != null) "$it\n$tapWind" else it })?.let { t -> Text(t, Modifier.fillMaxWidth().clickable { readout = null; inspect = null; s3dAt = null }.padding(bottom = 4.dp), fontSize = 14.sp, color = Color.White, fontWeight = FontWeight.SemiBold) }
            // r1 (Claude #1): the slider shows whenever Windy is on (0.7.0 hid it while an hour loaded or was refused)
            if (windyBeta) {   // v0.7.0: hour-by-hour slider + the wind where you are
                var fhDrag by remember { mutableStateOf<Float?>(null) }
                val fhShown = (fhDrag ?: windyFh.toFloat()).roundToInt()
                // v0.7.2: the slider hour outside legal shooting hours (OK rule) is marked in amber; v0.7.3 (DIAG Q4): only
                // within 2 h of dawn / dusk (SunMoon.outsideNearEdge), not all night
                val outside = remember(fhShown, vm.windyOut?.runMs, sunPlace) { vm.windyOut?.runMs?.let { r ->
                    SunMoon.outsideNearEdge(r + fhShown * 3_600_000L, java.time.ZoneId.systemDefault(), sunPlace.lat, sunPlace.lon) } == true }
                // v0.7.3 (DIAG Q4): one wind line (time printed once, wind at you); v0.7.4 (William's 0.7.3 field video): in its
                // own full-width card above the scrubber, wrapped, never cut (0.7.3's fixed half-row slot cut it and sat on the dots)
                val atYou = me?.let { vm.windyOut?.windAt(it.latitude, it.longitude) }
                WindyHourSlider(fhDrag ?: windyFh.toFloat(), Windy.MAX_FH, { fhDrag = it },
                    { fhDrag?.let { windyFh = it.roundToInt().coerceIn(1, Windy.MAX_FH) }; fhDrag = null },
                    Windy.windLine(fhShown, vm.windyOut?.runMs, vm.windyOut?.fh, atYou), outside)
            }
            vm.l2Loading?.takeIf { l2On }?.let { ld ->   // v0.6.0: a clear loading state instead of a stale-looking frame
                val (k, n) = ld
                LoopLoadingRow(k, n, filling = loopUi.filling)   // 0.7.13: "Adding older frames" once the loop plays
            }
            vm.l2FromSnap?.takeIf { l2On }?.let { s ->   // 0.7.14: last session's loop is on screen until the live one loads
                Text(snapLabel(s), Modifier.testTag(TAG_SNAP_ROW), fontSize = 12.sp, color = Color(0xFFFFCC80), maxLines = 1, softWrap = false)
            }
            var scrubPos by remember { mutableStateOf<Float?>(null) }   // v0.6.0: continuous thumb while dragging
            if (l2On && l2Frames.size > 1 && vm.l2Loading == null) Row(Modifier.testTag(TAG_LOOP_SCRUBBER), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).height(32.dp)) {
                    Slider(scrubPos ?: displayIdx.coerceIn(0, l2Frames.lastIndex).toFloat(), {
                        playing = false; scrubbing = true; scrubPos = it
                        val i = Logic.Loop.scrubIndex(it, l2Frames.size)
                        if (i != l2IdxNow) player.scrubTo(i, l2Scans)   // 0.7.5-r3 (N1): writes the shown scan, not a dead pausedScan
                    }, Modifier.fillMaxSize(), valueRange = 0f..(l2Frames.size - 1).toFloat(),
                        onValueChangeFinished = { scrubPos = null; scrubbing = false })
                    // v0.3.6 (U4): a red mark between two frames more than 1.5 steps apart
                    // v0.3.7: hide while the loop is still downloading — partial lists create false alternating marks
                    val marks = if (vm.l2Loading != null) emptyList() else Logic.Loop.gapMarks(l2Frames.map { it.scan }, vm.loopGridStep)
                    if (marks.isNotEmpty()) androidx.compose.foundation.Canvas(Modifier.matchParentSize()) {
                        val pad = 10.dp.toPx(); val w = size.width - 2 * pad
                        for (f in marks) { val x = pad + w * f; drawRect(Color(0xFFFF5A5A), androidx.compose.ui.geometry.Offset(x - 1.5f, size.height / 2 - 9.dp.toPx()),
                            androidx.compose.ui.geometry.Size(3f, 6.dp.toPx())) } }
                }
                // the frame on screen: same yellow time as the header, plus how far behind the newest scan it is
                val back = l2Shown?.let { l2Frames.last().scan - it.scan } ?: 0L
                Text(Logic.Loop.scrubLabel(l2Shown?.scan, back, System.currentTimeMillis()), fontSize = 12.sp,
                    color = Color(0xFFFFD84A), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            }
            if (l2On && l2Shown != null) Legend(L2.TABLES[l2Shown.prod], l2Shown, if (l2Shown.prod == L2.P_SRV) vm.motion else null, l2Dealias, L2.floorFor(l2Shown.prod, Logic.sigClearAir(l2Shown.sig)), l2Shown.prod == L2.REF && Logic.sigNonWeather(l2Shown.sig))
            // r1 (Claude minor): BottomBar keeps the weighted 0.7.2 layout when labels fit and scrolls instead of clipping
            BottomBar(buildList {
                add(playBarBtn(playing, l2On, { playing = !playing }, { loopMenu = true }) {})
                val loadedBar = if (vm.l2Loading == null && l2Frames.isNotEmpty()) l2Frames.size else null
                if (l2On) add(frameCountBarBtn(loopLoad, { loopMenu = true }, tdwr = L2.isTdwr(Logic.icao(site)), loaded = loadedBar, asked = loopAsked) {
                    LoopCountMenu(loopMenu, { loopMenu = false }, l2Loop, L2.isTdwr(Logic.icao(site)), capNote, { loadAll = true }) { l2Loop = it; if (it > 1) l2LoopLast = it } })
                add(followBarBtn(follow, {
                    if (!hasLoc) permL.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                    follow = true; selPlace = null; Prefs.setSelPlace(prefs, ""); me?.let { rm?.moveTo(it.latitude, it.longitude, 8.0) } }, { placesMenu = true }) {
                    PlacesMenu(placesMenu, { placesMenu = false }, places, selPlace?.id) { goPlace(it) } })
                add(BarBtn("${Logic.icao(site)} ▾", 1.5f) { sheet = "sites" })
                add(BarBtn("Layers", 1.5f) { sheet = "layers" })
                s3dAt?.takeIf { l2On }?.let { c -> add(BarBtn("3D", 1f, active = true) {   // v0.7.0: tornado cells only
                    vm.storm3d(Logic.icao(site), c.first, c.second, s3dYaw.toDouble(), s3dPitch.toDouble(), s3dMin); sheet = "storm3d" }) }
                add(BarBtn("☀", 1f) { sheet = "sun" })   // v0.7.2: Sun & Moon card
                add(BarBtn("⟳", 1f) { vm.refreshAll() })
            }, Modifier.windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)))
        }
        if (sheet.isNotEmpty()) ModalBottomSheet(onDismissRequest = { sheet = "" }, containerColor = Color(0xFF0C1016)) {
            when (sheet) {
                "sun" -> SunMoonCard(sunPlace, java.time.ZoneId.systemDefault(), now)
                "layers" -> SettingsSheetContent(
                    site = site, state = state,
                    base = base, onBase = { base = it },
                    opacity = opacity,
                    onOpacityChange = { if (base == Basemap.DARK) opDark = it else opLight = it },
                    onOpacityDone = { if (base != Basemap.DARK) prefs.edit { putBoolean("opUser", true) } },
                    l2On = l2On, onL2On = { l2On = it },
                    l2Prod = l2Prod, onL2Prod = { l2Prod = it },
                    l2Tilt = l2Tilt, onL2Tilt = { l2Tilt = it },
                    l2Tilts = vm.l2Tilts,
                    l2Loop = l2Loop, l2LoopLast = l2LoopLast,
                    onL2Loop = { l2Loop = it; if (it > 1) l2LoopLast = it },
                    loopLoad = loopLoad, loopStep = loopStep, loopGridStep = vm.loopGridStep, loopCapped = vm.loopCapped,
                    l2FramesCount = l2Frames.size, l2Loading = vm.l2Loading != null, l2Speed = l2Speed, onL2Speed = { l2Speed = it },
                    l2Fade = l2Fade, onL2Fade = { l2Fade = it },
                    tdwrScans = tdwrScans, onTdwrScans = { tdwrScans = it },
                    l2Rapid = l2Rapid, onL2Rapid = { l2Rapid = it },
                    l2Dealias = l2Dealias, onL2Dealias = { l2Dealias = it },
                    showClearAir = showClearAir, onShowClearAir = { showClearAir = it },
                    hideNonWeather = hideNonWeather, onHideNonWeather = { hideNonWeather = it },
                    smoothWant = smoothWant, onSmoothWant = { smoothWant = it },
                    smoothFallbackUi = vm.smoothFallbackUi, renderNote = renderNote,
                    softWant = softWant, onSoftWant = { softWant = it },
                    advanced = advanced, onAdvanced = { advanced = it },
                    spikeFilter = spikeFilter, onSpikeFilter = { spikeFilter = it },
                    gpuCheck = gpuCheck, onGpuCheck = { gpuCheck = it },
                    motManual = motManual, onMotManual = { motManual = it },
                    motDir = motDir, onMotDir = { motDir = it },
                    motKt = motKt, onMotKt = { motKt = it },
                    motionAuto = vm.motionAuto, l2Frame = vm.l2Frame,
                    showComp = showComp, onShowComp = { showComp = it },
                    siteProd = siteProd, onSiteProd = { siteProd = it },
                    windyBeta = windyBeta, onWindyBeta = { windyBeta = it },
                    windyField = windyField, onWindyField = { windyField = it },
                    windyStatus = vm.windyStatus,
                    lightMode = lightMode, onLightMode = { lightMode = it }, lightDec = lightDec,
                    showAlerts = showAlerts, onShowAlerts = { showAlerts = it },
                    showWatches = showWatches, onShowWatches = { showWatches = it },
                    showStmt = showStmt, onShowStmt = { showStmt = it },
                    showSpc = showSpc, onShowSpc = { showSpc = it },
                    trackMode = trackMode, onTrackMode = { chooseTrackMode(it) },
                    trackPast = trackPast, onTrackPast = { chooseTrackPast(it) },
                    stormInfo = vm.stormInfo, stormSig = vm.stormSig,
                    warnOn = warnOn,
                    onWarnOn = { on ->
                        warnOn = on; prefs.edit { putBoolean("warnAlerts", on) }
                        if (on) {
                            if (Build.VERSION.SDK_INT >= 33 && !AlertBg.canNotify(ctx)) notifyPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
                            AlertBg.ensure(ctx)
                        } else AlertBg.cancel(ctx)
                    },
                    warnSvr = warnSvr, onWarnSvr = { v -> warnSvr = v; prefs.edit { putBoolean("warnSvrFfw", v) } },
                    setupCardVisible = Logic.setupCardShown(warnOn, setupDone, ignoreBatt, dndOk),
                    ignoreBatt = ignoreBatt, dndOk = dndOk,
                    canNotify = Build.VERSION.SDK_INT < 33 || AlertBg.canNotify(ctx),
                    hasLoc = hasLoc, hasBgLoc = AlertBg.hasBackgroundLocation(ctx),
                    stormBlocked = stormBlocked, stormErr = stormErr,
                    onBatterySettings = { try { batteryPerm.launch(AlertBg.batterySettingsIntent(ctx)) } catch (_: Exception) { AlertBg.openBatterySettings(ctx) } },
                    onDndSettings = { AlertBg.createChannels(ctx); runCatching { ctx.startActivity(AlertBg.tornadoChannelSettingsIntent(ctx)) } },
                    onSetupDone = { setupDone = true; Prefs.setSetupCardDone(prefs) },
                    onRequestNotify = { if (Build.VERSION.SDK_INT >= 33) notifyPerm.launch(Manifest.permission.POST_NOTIFICATIONS) },
                    onRequestBgLoc = { if (Build.VERSION.SDK_INT >= 29) bgLocPerm.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) },
                    // 0.8.0 (B3): the place inputs in one PlacesUi; (C5) stands
                    placesUi = PlacesUi(
                    places = places,
                    onGoPlace = { pl -> goPlace(pl); sheet = "" },
                    onRemovePlace = { pl -> places = AlertWatch.removePlace(places, pl.id); Prefs.setPlaces(prefs, places); if (selPlace?.id == pl.id) { selPlace = null; Prefs.setSelPlace(prefs, "") }; placeName = AlertWatch.nextName(places) },
                    placeName = placeName, onPlaceName = { placeName = it },
                    onSaveMapCenter = {
                        val c = rm?.camera() ?: mapCenter
                        AlertWatch.addPlace(places, placeName, c.first, c.second, "p${System.currentTimeMillis()}")?.let {
                            places = it; Prefs.setPlaces(prefs, places); placeName = AlertWatch.nextName(places)
                        }
                    },
                    onSaveMyLocation = {
                        me?.let { g ->
                            AlertWatch.addPlace(places, placeName, g.latitude, g.longitude, "p${System.currentTimeMillis()}")?.let {
                                places = it; Prefs.setPlaces(prefs, places); placeName = AlertWatch.nextName(places)
                            }
                        }
                    },
                    stands = stands, onGoStand = { st -> rm?.moveTo(st.lat, st.lon, Stands.GO_ZOOM); follow = false; sheet = "" },
                    onRemoveStand = { st -> stands = Stands.remove(stands, st.id); Prefs.setStands(prefs, stands) },
                    onAddStand = { name -> val c = rm?.camera() ?: mapCenter   // 0.8.1 (Gemini M5): the typed name ("" = Stand N)
                        Stands.add(stands, name, c.first, c.second, "s${System.currentTimeMillis()}")?.let { stands = it; Prefs.setStands(prefs, stands) } }),
                    versionName = appVersion(ctx),
                    onShareReport = {
                        val body = buildString {
                            appendLine("Red Dirt Radar ${appVersion(ctx)} (vc ${BuildConfig.VERSION_CODE})")
                            appendLine("Site ${Logic.icao(site)} · autoGps=$autoSite autoMap=$autoMap l2=$l2On · ${L2.TABLES[l2Prod].name} · tilt=$l2Tilt · loop $l2Loop · tdwrScans=$tdwrScans")
                            appendLine("Time ${Logic.ct(System.currentTimeMillis())}")
                            appendLine("Device ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE}")
                            appendLine("step=${vm.loopGridStep} ms · compValid=${vm.compValid?.let { Logic.ct(it) } ?: "null"} · keep=$compKeep")
                            appendLine("frames (${l2Frames.size}): " + l2Frames.joinToString { Logic.ct(it.scan).removeSuffix(" CT") + "#${it.cut.elNum}/${it.rangeKm.toInt()}km" })
                            appendLine("alertsOn=$warnOn svrFfw=$warnSvr hasLoc=$hasLoc bgLoc=${AlertBg.hasBackgroundLocation(ctx)} lastPoll=${Logic.pollStamp(Prefs.lastPollAt(prefs), System.currentTimeMillis())} lastTry=${Logic.pollStamp(Prefs.lastTryAt(prefs), System.currentTimeMillis())} (${Prefs.lastTryNote(prefs).ifEmpty { "none" }})")
                            appendLine("places=${places.joinToString { it.name }.ifEmpty { "none" }}")
                            vm.diagLines().forEach { appendLine(it) }
                            vm.diagExtraLines().forEach { appendLine(it) }
                            appendLine("interference filter=${if (spikeFilter) "on" else "off"} · crossfade=${if (l2Fade) "on" else "off"} · tornado DND override=${if (dndOk) "on" else "off"} · battery exempt=$ignoreBatt${if (stormBlocked) " (blocked)" else ""}")
                            if (stormErr.isNotEmpty()) appendLine("storm mode start failure: $stormErr")
                            mc.map?.orderReport()?.takeIf { it.isNotEmpty() }?.let { appendLine(it) }
                            appendLine(gpuLine)
                            appendLine("radar look=${if (smoothWant) "Smooth" + (if (softWant) " soft" else " sharp") else "Classic"} · $renderNote")
                            appendLine("--- Data log (${vm.log.size}) ---")
                            vm.log.lines().forEach { appendLine(it) }
                        }
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"; putExtra(Intent.EXTRA_SUBJECT, "Red Dirt Radar report"); putExtra(Intent.EXTRA_TEXT, body)
                        }
                        ctx.startActivity(Intent.createChooser(send, "Share diagnostic report"))
                    }
                )
                "sites" -> {
                    val ref = me?.let { it.latitude to it.longitude } ?: (site.lat to site.lon)
                    val mapNearest = Logic.nearest(sites, mapCenter.first, mapCenter.second)
                    var q by remember { mutableStateOf("") }
                    Column(Modifier.padding(horizontal = 16.dp)) {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(!autoSite && !autoMap, { autoSite = false; autoMap = false }, { Text("Manual") }, Modifier.height(48.dp))
                            FilterChip(autoSite, {
                                autoSite = true; autoMap = false; val t = System.currentTimeMillis()
                                val n = Logic.autoSiteFor(sites, true, site, me?.let { siteFixOf(it) }, lastAutoSwitch, t, picked = true)
                                if (n.id != site.id) { site = n; lastAutoSwitch = t }
                            }, { Text("Auto: GPS") }, Modifier.height(48.dp))
                            FilterChip(autoMap, {
                                autoMap = true; autoSite = false; follow = false; val t = System.currentTimeMillis()
                                val n = Logic.autoMapSite(sites, site, mapCenter.first, mapCenter.second, lastMapSwitch, t, picked = true)
                                if (n.id != site.id) { site = n; lastMapSwitch = t }
                            }, { Text("Auto: Map") }, Modifier.height(48.dp))
                        }
                        Spacer(Modifier.height(6.dp))
                        Btn("Nearest to map center (${Logic.icao(mapNearest)})", Modifier.fillMaxWidth().testTag("sitesMapNearestBtn"), active = mapNearest.id == site.id) {
                            pickMapNearest(); sheet = ""
                        }
                        Spacer(Modifier.height(6.dp))
                        OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth(), label = { Text("Search site, city or state (e.g. CO)") }, singleLine = true)
                        LazyColumn(Modifier.heightIn(max = 460.dp)) {
                            items(sites.filter { q.isBlank() || it.id.contains(q, true) || it.name.contains(q, true) || it.state.equals(q.trim(), true) }
                                .sortedBy { Logic.distKm(ref.first, ref.second, it.lat, it.lon) }.take(60)) { s ->
                                SiteRow("${Logic.icao(s)}  ${s.name}, ${s.state}  ·  ${(Logic.distKm(ref.first, ref.second, s.lat, s.lon) * 0.621).toInt()} mi", !autoSite && !autoMap && s.id == site.id) {
                                    autoSite = false; autoMap = false; follow = false; site = s; Prefs.setManualSite(prefs, s.id)
                                    if (Logic.tdwr(s)) l2On = true else if (siteProd == "OFF") siteProd = "N0B"
                                    rm?.moveTo(s.lat, s.lon, 7.0); sheet = ""
                                }
                            }
                        }
                        Spacer(Modifier.navigationBarsPadding().height(8.dp))
                    }
                }
                "storm3d" -> Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()).navigationBarsPadding()) {   // v0.7.0
                    Text("3D storm view", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(vm.s3dStatus, fontSize = 12.sp, color = Color(0xFF9AA4B8))
                    vm.s3dImage?.let { im ->
                        val img = remember(im) { android.graphics.Bitmap.createBitmap(im.px, im.w, im.h, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap() }
                        androidx.compose.foundation.Image(img, "3D storm", Modifier.fillMaxWidth().aspectRatio(im.w.toFloat() / im.h).background(Color(0xFF05070A)),
                            contentScale = androidx.compose.ui.layout.ContentScale.FillBounds)
                        Text("Turn ${s3dYaw.roundToInt()}°", fontSize = 12.sp)
                        Slider(s3dYaw, { s3dYaw = it; vm.storm3dView(s3dYaw.toDouble(), s3dPitch.toDouble(), s3dMin) }, valueRange = 0f..359f)
                        Text("Tilt ${s3dPitch.roundToInt()}°", fontSize = 12.sp)
                        Slider(s3dPitch, { s3dPitch = it; vm.storm3dView(s3dYaw.toDouble(), s3dPitch.toDouble(), s3dMin) }, valueRange = 5f..85f)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Storm3D.THRESHOLDS.forEach { d -> FilterChip(s3dMin == d, { s3dMin = d; vm.storm3dView(s3dYaw.toDouble(), s3dPitch.toDouble(), d) }, { Text("≥ ${d.toInt()} dBZ") }, Modifier.height(48.dp)) } }
                        Text("Reflectivity points within ${Storm3D.RADIUS_KM.toInt()} km, height stretched ×${Storm3D.VERT}; ring = 10 km, tick = north, white stem = the storm point. Height above the radar; empty above the top tilt.",
                            fontSize = 11.sp, color = Color(0xFF6F7A8E))
                    }
                    vm.xsResult?.let { r ->
                        Spacer(Modifier.height(8.dp)); Text(vm.xsStatus, fontSize = 12.sp, color = Color(0xFF9AA4B8))
                        val img = remember(r) { android.graphics.Bitmap.createBitmap(r.px, r.w, r.h, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap() }
                        Row {
                            Column(Modifier.height(160.dp), verticalArrangement = Arrangement.SpaceBetween) {
                                listOf(15, 10, 5, 0).forEach { Text("$it km", fontSize = 10.sp, color = Color(0xFF9AA4B8)) } }
                            androidx.compose.foundation.Image(img, "cross-section", Modifier.weight(1f).height(160.dp).background(Color(0xFF05070A)),
                                contentScale = androidx.compose.ui.layout.ContentScale.FillBounds, filterQuality = androidx.compose.ui.graphics.FilterQuality.Low)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }
                "alerts" -> Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()).navigationBarsPadding()) {
                    s3dAt?.takeIf { l2On }?.let { c -> Btn("3D storm view (tornado warning)", Modifier.fillMaxWidth(), active = true) {   // v0.7.0
                        vm.storm3d(Logic.icao(site), c.first, c.second, s3dYaw.toDouble(), s3dPitch.toDouble(), s3dMin); sheet = "storm3d" }; Spacer(Modifier.height(8.dp)) }
                    tapped.forEach { a ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(14.dp).background(runCatching { Color(a.color.toColorInt()) }.getOrDefault(Color.Gray), RoundedCornerShape(3.dp)))
                            Text("  ${a.event}", fontWeight = FontWeight.Bold, fontSize = 18.sp) }
                        Text(a.headline, fontSize = 14.sp, color = Color(0xFFDDE3EE))
                        Text("Expires: ${a.expires.take(16).replace('T', ' ')} (local to issuing office)", fontSize = 12.sp, color = Color(0xFF9AA4B8))
                        Text(a.area, fontSize = 12.sp, color = Color(0xFF9AA4B8))
                        Spacer(Modifier.height(6.dp)); Text(a.description, fontSize = 13.sp)
                        if (a.instruction.isNotBlank()) { Spacer(Modifier.height(4.dp)); Text(a.instruction, fontSize = 13.sp, color = Color(0xFFFFE08A)) }
                        HorizontalDivider(Modifier.padding(vertical = 10.dp))
                    }
                }
            }
        }
    }
}

@Composable fun Legend(t: L2.Table, f: RadarVm.L2Frame, mot: L2.Motion?, dealias: Boolean, hideBelow: Float? = null, nonWeatherHidden: Boolean = false) {
    val nyq = f.nyq
    val lo = hideBelow ?: t.min
    val n = 56; val cols = (0..n).map { Color(L2.colorOf(t, lo + (t.max - lo) * it / n, hideBelow).let { c -> if (c == 0) t.stops[0].second else c }) }
    val vel = t.name == "VEL" || t.name == "SRV"
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("${t.name} ${if (t.max < 2) "%.1f".format(java.util.Locale.US, lo) else "%.0f".format(java.util.Locale.US, lo)}", fontSize = 11.sp, color = Color(0xFFB8C2D6), maxLines = 1, softWrap = false)
        Box(Modifier.weight(1f).height(8.dp).padding(horizontal = 6.dp).background(androidx.compose.ui.graphics.Brush.horizontalGradient(cols), RoundedCornerShape(4.dp)))
        Text("${if (t.max < 2) "%.2f".format(java.util.Locale.US, t.max) else "%.0f".format(java.util.Locale.US, t.max)} ${t.unit}" +
            (if (nonWeatherHidden) " · non-weather hidden" else "") +
            (if (vel && nyq > 0) " · Nyq " + (if (f.nyqHi - f.nyqLo > 0.5f) "${(f.nyqLo * L2.KT).roundToInt()}–${(f.nyqHi * L2.KT).roundToInt()}" else "%.0f".format(java.util.Locale.US, nyq * L2.KT)) +
                (if (f.nyqEst) " est." else "") + (if (f.radarUnfolded) " · unfolded by radar" else if (dealias) " · dealiased" else "") else "") +
            (mot?.let { " · motion ${it.dirFrom.roundToInt()}°/${it.speedKt.roundToInt()} kt" } ?: ""), fontSize = 11.sp, color = Color(0xFFB8C2D6), maxLines = 1, softWrap = false)
    }
}
@Composable fun AgeChip(label: String, t: Long?, okMin: Int, now: Long, on: Boolean) {
    if (!on) return
    val c = when (t?.let { Logic.ageColor(it, okMin, now) }) { 0 -> Color(0xFF6EE09A); 1 -> Color(0xFFFFCC66); 2 -> Color(0xFFFF7B7B); else -> Color(0xFF9AA4B8) }
    Text(if (t == null) "$label …" else "$label ${Logic.ct(t).removeSuffix(" CT")} (${Logic.age(t, now)})", Modifier.background(Color(0x221E2A3A), RoundedCornerShape(6.dp)).padding(horizontal = 5.dp, vertical = 1.dp),
        fontSize = 12.sp, color = c, maxLines = 1, softWrap = false)
}
@OptIn(ExperimentalFoundationApi::class)
@Composable fun Btn(text: String, modifier: Modifier = Modifier, active: Boolean = false, onLongClick: (() -> Unit)? = null,
                   desc: String? = null, longLabel: String? = null, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    val bg = if (active) Color(0xFF123A5A) else Color(0xFF1A2130)
    // 0.7.5-r3 (Claude S9): a spoken name instead of the "⏸" / "▶" symbol when one is given
    val named = if (desc != null) Modifier.semantics { contentDescription = desc } else Modifier
    val innerMod = if (desc != null) Modifier.clearAndSetSemantics {} else Modifier
    if (onLongClick == null) {
        Button(onClick, modifier.height(48.dp).then(named), shape = shape, contentPadding = PaddingValues(horizontal = 2.dp),
            colors = ButtonDefaults.buttonColors(containerColor = bg, contentColor = Color.White)) { Text(text, innerMod, fontSize = 16.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip) }
    } else {
        Box(modifier.height(48.dp).clip(shape).background(bg).combinedClickable(role = Role.Button, onLongClickLabel = longLabel, onClick = onClick, onLongClick = onLongClick).then(named), contentAlignment = Alignment.Center) {
            Text(text, innerMod, color = Color.White, fontSize = 16.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
        }
    }
}
@Composable fun Toggle(label: String, v: Boolean, on: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable { on(!v) }, verticalAlignment = Alignment.CenterVertically) { Text(label, Modifier.weight(1f)); Switch(v, on) }
@Composable fun SiteRow(label: String, sel: Boolean, onClick: () -> Unit) =
    Text(label, Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 52.dp).padding(vertical = 14.dp), color = if (sel) Color(0xFF2AD1FF) else Color.White, fontSize = 15.sp)

/** versionName from the package manager (e.g. "0.3.4"). */
fun appVersion(ctx: Context): String = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"

/** v0.7.1: a location fix as auto-site sees it (accuracy only when reported; age from elapsed realtime, else wall clock). */
internal fun siteFixOf(loc: Location, nowElapsedNanos: Long = android.os.SystemClock.elapsedRealtimeNanos(), nowWall: Long = System.currentTimeMillis()): Logic.SiteFix {
    val age = AlertBg.locationAgeMs(loc, nowElapsedNanos).takeIf { it != Long.MAX_VALUE } ?: (if (loc.time > 0L) nowWall - loc.time else Long.MAX_VALUE)
    return Logic.SiteFix(loc.latitude, loc.longitude, if (loc.hasAccuracy()) loc.accuracy else null, age)
}

/** 0.7.6-r2 (Claude #12): key resets loop player on site change, L2 off/on, or Loop Off/On transition. */
internal fun l2LoopResetKey(icao: String, l2On: Boolean, l2Loop: Int): Any = Triple(icao, l2On, l2Loop > 1)

/** 0.7.8-r2 (B5): Level II loop upload + frame display effect shared by RadarScreen and V078AndroidTest.
 *  Does NOT key showL2Frame on l2Frames so backfill prepends never cancel an in-flight archive decode. */
@Composable
internal fun L2DisplayEffect(
    mc: MapController,
    sink: LoopSink,
    l2On: Boolean,
    l2Frames: List<RadarVm.L2Frame>,
    l2Wanted: RadarVm.L2Frame?,
    ahead: RadarVm.L2Frame?,
    playing: Boolean,
    mapShownKey: String?,
    onShown: (String?) -> Unit
) {
    val latestAhead by rememberUpdatedState(ahead)
    var uploadSeq by remember { mutableIntStateOf(0) }
    LaunchedEffect(mc.map, l2Frames, l2On) {
        mc.uploadLoop(sink, l2Frames, l2On, l2Wanted?.key)
        if (l2On && l2Wanted != null && !l2Wanted.isLite && mapShownKey != l2Wanted.key) uploadSeq++
    }
    // 0.7.8 (Scope 0): do NOT key on l2Frames so backfill prepends never cancel an in-flight archive frame decode
    LaunchedEffect(mc.map, l2Wanted?.key, l2On, playing, uploadSeq) {
        if (mc.map == null) return@LaunchedEffect
        onShown(mc.showL2Frame(if (l2On) l2Wanted else null, if (l2On) latestAhead else null))
    }
}
