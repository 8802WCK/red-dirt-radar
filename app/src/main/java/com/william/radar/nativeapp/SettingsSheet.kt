package com.william.radar.nativeapp

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

const val TAG_SETTINGS_SHEET = "settingsSheet"
const val TAG_SEC_RADAR = "secRadar"
const val TAG_SEC_MAP = "secMap"
const val TAG_SEC_ALERTS = "secAlerts"
const val TAG_SEC_DATA = "secData"
const val TAG_SEC_ABOUT = "secAbout"
const val TAG_ADD_STAND = "addStand"
const val TAG_STAND_NAME = "standName"
/** 0.8.2 (Gemini r2 L1): the name field is full-width above the button, like Places. Starts BLANK; a blank name becomes the
 *  next free "Stand N" ([Stands.add] → nextName). Cleared after each add. */
@androidx.compose.runtime.Composable
internal fun StandAddRow(onAdd: (String) -> Unit) {
    var standName by remember { mutableStateOf("") }
    OutlinedTextField(standName, { standName = it.take(40) }, Modifier.fillMaxWidth().testTag(TAG_STAND_NAME), label = { Text("Stand name (blank = next number)") }, singleLine = true)
    Spacer(Modifier.height(6.dp))
    Btn("Add at map center", Modifier.fillMaxWidth().testTag(TAG_ADD_STAND), onClick = { onAdd(standName); standName = "" })
}
const val TAG_REMOVE_PLACE = "removePlace"
const val TAG_REMOVE_STAND = "removeStand"
/** 0.8.1 (Gemini M5): "Remove" with a ≥ 48 dp touch target (0.8.0: the 12 sp text alone). */
@Composable fun RemoveLink(tag: String, onClick: () -> Unit) {
    Box(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clickable(onClick = onClick).testTag(tag), contentAlignment = Alignment.Center) {
        Text("Remove", fontSize = 12.sp, color = Color(0xFFFF8A80), modifier = Modifier.padding(start = 8.dp))
    }
}
const val TAG_SETTINGS_FRAME_COUNT = "settingsFrameCount"

@Composable
private fun SettingsSection(
    title: String,
    summary: String,
    expanded: Boolean,
    tag: String,
    onToggle: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        Modifier.fillMaxWidth().padding(bottom = 8.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF131924))
    ) {
        Row(
            Modifier.fillMaxWidth().testTag(tag)
                .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
                .clickable(role = Role.Button, onClick = onToggle)
                .heightIn(min = 48.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (summary.isNotEmpty()) {
                    Text(summary, fontSize = 11.5.sp, color = Color(0xFF9AA4B8), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Text(if (expanded) "▾" else "▸", fontSize = 14.sp, color = Color(0xFF9AA4B8), modifier = Modifier.padding(start = 8.dp).clearAndSetSemantics {})
        }
        if (expanded) {
            Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp), content = content)
        }
    }
}

@Composable
fun SettingsSheetContent(
    site: Site,
    state: String,
    base: Basemap,
    onBase: (Basemap) -> Unit,
    opacity: Float,
    onOpacityChange: (Float) -> Unit,
    onOpacityDone: () -> Unit,
    l2On: Boolean,
    onL2On: (Boolean) -> Unit,
    l2Prod: Int,
    onL2Prod: (Int) -> Unit,
    l2Tilt: Float,
    onL2Tilt: (Float) -> Unit,
    l2Tilts: List<Float>,
    l2Loop: Int,
    l2LoopLast: Int,
    onL2Loop: (Int) -> Unit,
    loopLoad: Int,
    loopStep: Long,
    loopGridStep: Long,
    loopCapped: Int,
    l2FramesCount: Int,
    l2Loading: Boolean = false,
    l2Speed: Int,
    onL2Speed: (Int) -> Unit,
    l2Fade: Boolean,
    onL2Fade: (Boolean) -> Unit,
    tdwrScans: Int,
    onTdwrScans: (Int) -> Unit,
    l2Rapid: Boolean,
    onL2Rapid: (Boolean) -> Unit,
    l2Dealias: Boolean,
    onL2Dealias: (Boolean) -> Unit,
    showClearAir: Boolean,
    onShowClearAir: (Boolean) -> Unit,
    hideNonWeather: Boolean,
    onHideNonWeather: (Boolean) -> Unit,
    smoothWant: Boolean,
    onSmoothWant: (Boolean) -> Unit,
    smoothFallbackUi: String?,
    renderNote: String,
    softWant: Boolean,
    onSoftWant: (Boolean) -> Unit,
    advanced: Boolean,
    onAdvanced: (Boolean) -> Unit,
    spikeFilter: Boolean,
    onSpikeFilter: (Boolean) -> Unit,
    gpuCheck: Boolean,
    onGpuCheck: (Boolean) -> Unit,
    motManual: Boolean,
    onMotManual: (Boolean) -> Unit,
    motDir: Float,
    onMotDir: (Float) -> Unit,
    motKt: Float,
    onMotKt: (Float) -> Unit,
    motionAuto: L2.Motion?,
    l2Frame: RadarVm.L2Frame?,
    showComp: Boolean,
    onShowComp: (Boolean) -> Unit,
    siteProd: String,
    onSiteProd: (String) -> Unit,
    windyBeta: Boolean,
    onWindyBeta: (Boolean) -> Unit,
    windyField: Int,
    onWindyField: (Int) -> Unit,
    windyStatus: String,
    lightMode: Int,
    onLightMode: (Int) -> Unit,
    lightDec: LightData.Decision,
    showAlerts: Boolean,
    onShowAlerts: (Boolean) -> Unit,
    showWatches: Boolean,
    onShowWatches: (Boolean) -> Unit,
    showStmt: Boolean,
    onShowStmt: (Boolean) -> Unit,
    showSpc: Boolean,
    onShowSpc: (Boolean) -> Unit,
    trackMode: Int,
    onTrackMode: (Int) -> Unit,
    trackPast: Boolean,
    onTrackPast: (Boolean) -> Unit,
    stormInfo: String,
    stormSig: List<Pair<String, List<String>>>,
    warnOn: Boolean,
    onWarnOn: (Boolean) -> Unit,
    warnSvr: Boolean,
    onWarnSvr: (Boolean) -> Unit,
    setupCardVisible: Boolean,
    ignoreBatt: Boolean,
    dndOk: Boolean,
    canNotify: Boolean,
    hasLoc: Boolean,
    hasBgLoc: Boolean,
    stormBlocked: Boolean,
    stormErr: String,
    onBatterySettings: () -> Unit,
    onDndSettings: () -> Unit,
    onSetupDone: () -> Unit,
    onRequestNotify: () -> Unit,
    onRequestBgLoc: () -> Unit,
    placesUi: PlacesUi,
    versionName: String,
    onShareReport: () -> Unit
) {
    // 0.8.0 (B3): which sections are open is remembered across sheets and launches (0.7.15: Radar open, others closed, every time)
    val sp = Prefs.get(androidx.compose.ui.platform.LocalContext.current)
    var open by remember { mutableStateOf(Prefs.openSections(sp)) }
    fun tog(k: String) { open = if (k in open) open - k else open + k; Prefs.setOpenSections(sp, open) }
    val openRadar = "radar" in open; val openMap = "map" in open; val openAlerts = "alerts" in open; val openData = "data" in open; val openAbout = "about" in open
    val places = placesUi.places

    val tdwr = Logic.tdwr(site)
    val icao = Logic.icao(site)
    val speedName = Logic.Loop.SPEEDS[l2Speed.coerceIn(0, Logic.Loop.SPEEDS.size - 1)].first
    val radarSummary = if (l2On) "$icao ${L2.TABLES[l2Prod].name} · ${if (l2Loop <= 1) "Off" else "${l2Loop}f"} · $speedName" else "Composite fallback"
    val mapSummary = "${base.label} · ${(opacity * 100).toInt()}% · Tracks: ${Logic.Tracks.MODES[trackMode]}"
    val alertsSummary = "${if (warnOn) "Alerts ON" else "Alerts off"} · ${places.size} saved"
    val dataSummary = "Light: ${LightData.Mode.entries[lightMode.coerceIn(0, LightData.Mode.entries.size - 1)].label}" + if (windyBeta) " · Windy" else ""

    Column(Modifier.testTag(TAG_SETTINGS_SHEET).padding(horizontal = 14.dp, vertical = 8.dp).verticalScroll(rememberScrollState()).navigationBarsPadding()) {
        if (setupCardVisible) Column(
            Modifier.fillMaxWidth().padding(bottom = 8.dp)
                .background(Color(0xFF1A2A1A), RoundedCornerShape(10.dp)).padding(10.dp)
        ) {
            Text("Tornado alerts: one-time setup", fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Text("Allow background battery + Override Do Not Disturb on tornado channel.", fontSize = 11.5.sp, color = Color(0xFFDDE3EE))
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Btn(if (ignoreBatt) "Battery ✓" else "Battery", Modifier.weight(1f), active = ignoreBatt, onClick = onBatterySettings)
                Btn(if (dndOk) "DND ✓" else "DND", Modifier.weight(1f), active = dndOk, onClick = onDndSettings)
                Btn("Done", Modifier.weight(0.7f), onClick = onSetupDone)
            }
        }

        SettingsSection("Radar & Loop", radarSummary, openRadar, TAG_SEC_RADAR, { tog("radar") }) {
            Toggle("Level II raw ($icao${if (tdwr) ", TDWR" else ""})", l2On, onL2On)
            if (l2On) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    L2.TABLES.forEachIndexed { i, t -> FilterChip(l2Prod == i, { onL2Prod(i) }, { Text(t.name) }, Modifier.height(48.dp)) }
                }
                Text("Tilt", fontSize = 12.sp, color = Color(0xFF9AA4B8))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (l2Tilts.ifEmpty { listOf(0.5f) }).let { ts ->
                        val sel = Logic.selectedTilt(l2Tilt, ts)
                        ts.forEach { t -> FilterChip(t == sel, { onL2Tilt(t) }, { Text("%.1f°".format(java.util.Locale.US, t)) }, Modifier.height(48.dp)) }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text("Loop frame count", Modifier.testTag(TAG_SETTINGS_FRAME_COUNT), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFDDE3EE))
                LoopOffAndHint(l2Loop, l2LoopLast, tdwr, onL2Loop)
                if (l2Loop > 1) Text(LoopLen.help(l2Loop, loopLoad, loopGridStep, tdwr), fontSize = 11.5.sp, color = Color(0xFF9AA4B8))
                if (loopLoad != LoopLen.forSite(l2Loop, tdwr)) Text("Light data (${lightDec.reason}): loading $loopLoad frames.", fontSize = 11.5.sp, color = Color(0xFFFFD84A))
                if (loopCapped > 0) Text("Memory: holding $loopCapped frames.", fontSize = 11.5.sp, color = Color(0xFFFFD84A))
                if (l2Loop > 1 && !l2Loading && loopCapped == 0) Logic.Loop.availableNote(l2FramesCount, loopLoad)?.let { Text(it, fontSize = 11.5.sp, color = Color(0xFFFFD84A)) }
                if (l2Loop > 1) {
                    Spacer(Modifier.height(4.dp))
                    Text(Logic.Loop.dwellHeading(), Modifier.testTag(TAG_SPEED_HEADING), fontSize = 12.sp, color = Color(0xFF9AA4B8))
                    LoopSpeedChips(l2FramesCount, l2Speed, onL2Speed)
                    Toggle("Crossfade (${Logic.Loop.FADE_MS} ms)", l2Fade, onL2Fade)
                    if (tdwr) {
                        Text("TDWR scans", fontSize = 12.sp, color = Color(0xFF9AA4B8))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(tdwrScans == Logic.TDWR_SCANS_LONG, { onTdwrScans(Logic.TDWR_SCANS_LONG) }, { Text("Long-range") }, Modifier.height(48.dp))
                            FilterChip(tdwrScans == Logic.TDWR_SCANS_ALL, { onTdwrScans(Logic.TDWR_SCANS_ALL) }, { Text("All scans") }, Modifier.height(48.dp))
                        }
                        if (tdwrScans == Logic.TDWR_SCANS_ALL) Toggle("TDWR rapid loop (2 min)", l2Rapid, onL2Rapid)
                    }
                }
                Toggle("Dealias velocity (VEL/SRV)", l2Dealias, onL2Dealias)
                Toggle("Show clear-air (< 15 dBZ)", showClearAir, onShowClearAir)
                Toggle("Hide non-weather echoes", hideNonWeather, onHideNonWeather)
                Text("Masks birds, bugs, and ground clutter with dual-pol CC (also hides insect fine lines and outflow boundaries). Echoes ≥40 dBZ and nearby gates stay shown; tap a hidden spot for its raw value.", fontSize = 11.5.sp, color = Color(0xFF9AA4B8))

                Text("Radar look", fontSize = 12.sp, color = Color(0xFF9AA4B8))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(smoothWant, { onSmoothWant(true) }, { Text(RenderMode.smoothChip(smoothFallbackUi)) }, Modifier.height(48.dp))
                    FilterChip(!smoothWant, { onSmoothWant(false) }, { Text("Classic") }, Modifier.height(48.dp))
                }
                if (smoothWant) Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Edges", fontSize = 12.sp, color = Color(0xFF9AA4B8))
                    FilterChip(softWant, { onSoftWant(true) }, { Text("Soft") }, Modifier.height(48.dp))
                    FilterChip(!softWant, { onSoftWant(false) }, { Text("Sharp") }, Modifier.height(48.dp))
                }
                Text("$renderNote · tap shows raw gate", fontSize = 11.5.sp, color = Color(0xFF9AA4B8))

                Text("Storm motion (SRV)", fontSize = 12.sp, color = Color(0xFF9AA4B8))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(!motManual, { onMotManual(false) }, { Text("Auto (GFS)") }, Modifier.height(48.dp))
                    FilterChip(motManual, { onMotManual(true) }, { Text("Manual") }, Modifier.height(48.dp))
                }
                if (motManual) {
                    Text("From ${motDir.roundToInt()}° at ${motKt.roundToInt()} kt", fontSize = 12.sp)
                    Slider(motDir, { onMotDir((it / 5).roundToInt() * 5f) }, valueRange = 0f..355f)
                    Slider(motKt, { onMotKt(it.roundToInt().toFloat()) }, valueRange = 0f..80f)
                } else {
                    Text(motionAuto?.let { "Auto: ${it.dirFrom.roundToInt()}° / ${it.speedKt.roundToInt()} kt" } ?: "Loads when SRV selected", fontSize = 11.5.sp, color = Color(0xFF9AA4B8))
                }

                Text(if (advanced) "Advanced ▾" else "Advanced ▸",
                    Modifier.fillMaxWidth().clickable { onAdvanced(!advanced) }.heightIn(min = 44.dp).padding(vertical = 8.dp),
                    fontSize = 12.5.sp, color = Color(0xFF9AA4B8))
                if (advanced) {
                    Toggle("Interference spike filter", spikeFilter, onSpikeFilter)
                    Toggle("GPU check (diagnostics)", gpuCheck, onGpuCheck)
                }
            }
            Toggle("National composite (IEM n0q)", showComp, onShowComp)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (tdwr) Text("IEM site tiles unavailable for TDWR.", fontSize = 11.5.sp, color = Color(0xFF9AA4B8))
                else listOf("OFF" to "IEM off", "N0B" to "IEM $icao refl", "N0S" to "IEM $icao SRV").forEach { (k, l) ->
                    FilterChip(siteProd == k, { onSiteProd(k) }, { Text(l, fontSize = 12.5.sp) }, Modifier.height(48.dp))
                }
            }
        }

        SettingsSection("Overlays & Map", mapSummary, openMap, TAG_SEC_MAP, { tog("map") }) {
            Text("Basemap", fontSize = 12.sp, color = Color(0xFF9AA4B8))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Basemap.entries.forEach { b -> FilterChip(base == b, { onBase(b) }, { Text(b.label) }, Modifier.height(48.dp)) }
            }
            Text("Radar opacity ${(opacity * 100).toInt()}%", fontSize = 12.sp, color = Color(0xFF9AA4B8))
            Slider(opacity, onOpacityChange, valueRange = 0.2f..1f, onValueChangeFinished = onOpacityDone)
            Toggle("NWS warnings & advisories ($state+)", showAlerts, onShowAlerts)
            Toggle("Watches", showWatches, onShowWatches)
            Toggle("Statements & other", showStmt, onShowStmt)
            Toggle("SPC Day 1 outlook", showSpc, onShowSpc)
            Text("Storm tracks ($icao)", fontSize = 12.sp, color = Color(0xFF9AA4B8))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Logic.Tracks.MODES.forEachIndexed { i, l -> FilterChip(trackMode == i, { onTrackMode(i) }, { Text(l) }, Modifier.height(48.dp)) }
            }
            if (trackMode != Logic.Tracks.OFF) {
                Toggle("Past tracks (30 min)", trackPast, onTrackPast)
                if (stormInfo.isNotEmpty()) Text(stormInfo, fontSize = 11.5.sp, color = Color(0xFFB8C2D6))
                if (stormSig.isNotEmpty()) Text("Tracked: " + stormSig.joinToString(" · ") { (id, why) -> "$id (${why.joinToString(", ")})" }, fontSize = 11.5.sp, color = Color(0xFFB8C2D6))
                Text("White ring + line = NWS SCIT straight-line forecast with ticks at 15/30/45 min (an estimate, not a warning). Red dot = TVS, orange = ETVS (algorithm detections, not confirmed tornadoes), yellow ring = mesocyclone (strength rank ≥ 5). Tap a storm for its motion. Products older than 20 min are not drawn.", fontSize = 11.5.sp, color = Color(0xFF9AA4B8))
            }
        }

        SettingsSection("Alerts & Places", alertsSummary, openAlerts, TAG_SEC_ALERTS, { tog("alerts") }) {
            Toggle("Warning alerts (screen off)", warnOn, onWarnOn)
            if (warnOn) {
                Toggle("Also Severe T-Storm & Flash Flood", warnSvr, onWarnSvr)
                if (Build.VERSION.SDK_INT >= 33 && !canNotify) {
                    Text("Notifications off — tap to allow", fontSize = 12.sp, color = Color(0xFFFFCC80), modifier = Modifier.clickable(onClick = onRequestNotify).padding(vertical = 4.dp))
                }
                if (hasLoc && !hasBgLoc) {
                    Text("Background location off — tap to allow always", fontSize = 12.sp, color = Color(0xFFFFCC80), modifier = Modifier.clickable(onClick = onRequestBgLoc).padding(vertical = 4.dp))
                }
                if (stormBlocked) Text("Battery optimization is blocking Storm mode.", fontSize = 12.sp, color = Color(0xFFFFCC80))
                Logic.stormStartNotice(stormErr)?.let { Text(it, fontSize = 12.sp, color = Color(0xFFFFCC80)) }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (!ignoreBatt) Btn("Battery", Modifier.weight(1f), onClick = onBatterySettings)
                    Btn("Tornado sound", Modifier.weight(1f), onClick = onDndSettings)
                }
                Text("Tornado warnings ring as an alarm. Turn on Override Do Not Disturb there once, or a 3 a.m. tornado warning may stay silent in Bedtime mode. Checks every 15 min when quiet, ~1 min near a warning or tornado watch.", fontSize = 11.5.sp, color = Color(0xFF9AA4B8))
            }
            for (pl in places) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("${pl.name} (${"%.3f".format(java.util.Locale.US, pl.lat)}, ${"%.3f".format(java.util.Locale.US, pl.lon)})",
                        Modifier.weight(1f).clickable { placesUi.onGoPlace(pl) }, fontSize = 12.5.sp, color = Color(0xFFDDE3EE))
                    RemoveLink(TAG_REMOVE_PLACE) { placesUi.onRemovePlace(pl) }
                }
            }
            if (places.size < AlertWatch.MAX_PLACES) {
                OutlinedTextField(placesUi.placeName, placesUi.onPlaceName, Modifier.fillMaxWidth(), label = { Text("Place name") }, singleLine = true)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Btn("Save map center", Modifier.weight(1f), onClick = placesUi.onSaveMapCenter)
                    Btn("Save my location", Modifier.weight(1f), onClick = placesUi.onSaveMyLocation)
                }
            } else {
                Text("Up to ${AlertWatch.MAX_PLACES} places.", fontSize = 11.5.sp, color = Color(0xFF9AA4B8))
            }
            // 0.8.0 (C5): hunting stands (map markers); tap a name to go there
            Text("Stands (${placesUi.stands.size})", fontSize = 12.5.sp, color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
            for (s in placesUi.stands) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("🎯 ${s.name}", Modifier.weight(1f).clickable { placesUi.onGoStand(s) }, fontSize = 12.5.sp, color = Color(0xFFDDE3EE))
                    RemoveLink(TAG_REMOVE_STAND) { placesUi.onRemoveStand(s) }
                }
            }
            // 0.8.1 (Gemini M5): a stand can be named when added (empty = "Stand N")
            if (placesUi.stands.size < Stands.MAX) {
                StandAddRow(placesUi.onAddStand)
            }
        }

        SettingsSection("Data & Beta", dataSummary, openData, TAG_SEC_DATA, { tog("data") }) {
            Text("Light data (${if (lightDec.active) "ON: ${lightDec.reason}" else "off: ${lightDec.reason}"})", fontSize = 12.sp, color = Color(0xFF9AA4B8))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                LightData.Mode.entries.forEachIndexed { i, m -> FilterChip(lightMode == i, { onLightMode(i) }, { Text(m.label) }, Modifier.height(48.dp)) }
            }
            Toggle("Windy beta (HRRR wind + field)", windyBeta, onWindyBeta)
            if (windyBeta) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Windy.Field.entries.forEachIndexed { i, f -> FilterChip(windyField == i, { onWindyField(i) }, { Text(f.label) }, Modifier.height(48.dp)) }
                }
                Text(windyStatus.ifEmpty { "HRRR arrows + forecast hour slider (+1..+18 h)." }, fontSize = 11.5.sp, color = Color(0xFF9AA4B8))
            }
            Text("3D storm view: tap a storm inside a Tornado Warning, or within 10 km of an NWS TVS, and a \"3D\" button appears. Downloads one full volume only when pressed (NEXRAD ~5–15 MB, TDWR ~3 MB).", fontSize = 11.5.sp, color = Color(0xFF9AA4B8))
        }

        SettingsSection("Diagnostics & About", "v$versionName", openAbout, TAG_SEC_ABOUT, { tog("about") }) {
            l2Frame?.let { Text("${it.icao} VCP ${it.vcp} · scan ${Logic.ct(it.scan)} · ${it.stats}", fontSize = 11.5.sp, color = Color(0xFF9AA4B8)) }
            Text(Logic.about(versionName), fontSize = 11.5.sp, color = Color(0xFF9AA4B8))
            Spacer(Modifier.height(6.dp))
            Btn("Share diagnostic report", Modifier.fillMaxWidth(), onClick = onShareReport)
        }
        Text("Not an official warning source.", fontSize = 11.sp, color = Color(0xFF9AA4B8), modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
    }
}
