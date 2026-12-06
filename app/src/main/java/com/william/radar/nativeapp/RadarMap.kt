package com.william.radar.nativeapp

import androidx.core.graphics.toColorInt
import android.graphics.PointF
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.*
import org.maplibre.android.style.layers.PropertyFactory as PF
import org.maplibre.android.geometry.LatLngQuad
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.ImageSource
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet

enum class Basemap(val label: String) { TOPO("Topo"), HYBRID("Satellite"), STREET("Street"), DARK("Dark"), OTM("OpenTopo") }

/** Owns all MapLibre sources/layers. Layer order: base → SPC → composite frames → IEM site → Level II tiles → alerts → labels → me. */
class RadarMap(val map: MapLibreMap, val style: Style) : MapPort {
    companion object {
        /** v0.3.6.2: opacity of the composite frames not on screen. MapLibre does not request tiles for a raster layer at
         *  opacity 0 and turns a hidden layer's in-flight tiles "optional" (requests dropped), so a frame shown for one
         *  650 ms step could stay blank pass after pass (render_raster_layer.cpp: passes = None when opacity is 0;
         *  tile_pyramid.cpp). At 0.001 the layer is drawn, so its tiles load in the background and stay loaded, but it adds
         *  under 0.3 of a colour level (255 × 0.001), i.e. nothing visible on an 8-bit screen.
         *  v0.3.6.3 (review item 3): only the layers that will be shown exist (Logic.compKeep), so only those preload. */
        const val COMP_HIDDEN = Logic.COMP_HIDDEN
        const val COMP_READY_MS = Logic.CompGate.READY_MS
        private const val ESRI = "https://server.arcgisonline.com/ArcGIS/rest/services"
        private fun esri(s: String) = "$ESRI/$s/MapServer/tile/{z}/{y}/{x}"
        val BASES = mapOf(
            "b_topo" to listOf(esri("World_Topo_Map")), "b_img" to listOf(esri("World_Imagery")),
            "b_street" to listOf(esri("World_Street_Map")),
            "b_otm" to listOf("https://a.tile.opentopomap.org/{z}/{x}/{y}.png", "https://b.tile.opentopomap.org/{z}/{x}/{y}.png", "https://c.tile.opentopomap.org/{z}/{x}/{y}.png"))
        val LABELS = mapOf("l_trans" to esri("Reference/World_Transportation"), "l_places" to esri("Reference/World_Boundaries_and_Places"))
        /** v0.3.1 dark basemap: OpenFreeMap "dark" vector style (free incl. commercial, no key; OSM data), baked into
         *  assets/ofm_dark.json with ids prefixed ofm_, labels brightened, non-symbol layers first and symbol layers last
         *  so radar/alerts are inserted between them (city names stay readable on top of the radar). */
        var ofmFirstSymbol: String? = null; private set
        var ofmIds: List<String> = emptyList(); private set
        fun styleJson(ofm: String? = null): String {
            val src = BASES.entries.joinToString(",") { (id, t) -> "\"$id\":{\"type\":\"raster\",\"tiles\":[${t.joinToString(",") { "\"$it\"" }}],\"tileSize\":256,\"maxzoom\":${if (id == "b_otm") 17 else 19},\"attribution\":\"${if (id == "b_otm") "© OpenTopoMap (CC-BY-SA), © OpenStreetMap" else "Esri"}\"}" }
            val lay = BASES.keys.joinToString(",") { "{\"id\":\"$it\",\"type\":\"raster\",\"source\":\"$it\",\"layout\":{\"visibility\":\"none\"}}" }
            val o = ofm?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }
            if (o == null) { ofmFirstSymbol = null; ofmIds = emptyList()
                return "{\"version\":8,\"sources\":{$src},\"layers\":[{\"id\":\"bg\",\"type\":\"background\",\"paint\":{\"background-color\":\"#05070a\"}},$lay]}" }
            val ol = o.getJSONArray("layers"); ofmIds = (0 until ol.length()).map { ol.getJSONObject(it).getString("id") }; ofmFirstSymbol = o.getString("firstSymbol")
            val ls = (0 until ol.length()).joinToString(",") { ol.getJSONObject(it).toString() }
            return "{\"version\":8,\"glyphs\":${org.json.JSONObject.quote(o.getString("glyphs"))},\"sprite\":${org.json.JSONObject.quote(o.getString("sprite"))}," +
                "\"sources\":{$src,\"ofm\":${o.getJSONObject("source")}},\"layers\":[{\"id\":\"bg\",\"type\":\"background\",\"paint\":{\"background-color\":\"#05070a\"}},$lay,$ls]}"
        }
    }
    private val frameIds = ArrayList<String>()
    var opacity = 0.75f; private set
    override var frame = 0; private set

    init {
        // v0.3.3: no implicit style transition (MapLibre's default is 300 ms), so loop steps are hard cuts unless the
        // crossfade option is on (then only the Level II raster-opacity gets a transition, see showL2)
        style.transition = TransitionOptions(0, 0, false)
        val sym = ofmFirstSymbol?.takeIf { style.getLayer(it) != null }
        for ((id, url) in LABELS) { style.addSource(RasterSource("${id}_s", TileSet("2.1.0", url), 256))
            val l = RasterLayer(id, "${id}_s").withProperties(PF.visibility(Property.NONE)); if (sym != null) style.addLayerBelow(l, sym) else style.addLayer(l) }
        style.addSource(GeoJsonSource("spc")); style.addSource(GeoJsonSource("alerts")); style.addSource(GeoJsonSource("me"))
        style.addLayerBelow(FillLayer("spc_fill", "spc").withProperties(PF.fillColor(Expression.get("fill")), PF.fillOpacity(0.08f)), "l_trans")
        style.addLayerBelow(LineLayer("spc_line", "spc").withProperties(PF.lineColor(Expression.get("stroke")), PF.lineWidth(2f), PF.lineOpacity(0.9f)), "l_trans")
        // v0.3.4 (RadarScope-like): warnings = bold outline, no fill; watches/advisories thin outline + faint fill.
        // The fill layer stays (opacity 0 for warnings) so a tap inside a polygon still finds it.
        // v0.3.6 (F9): built from MapStyle.ALERTS / ALERT_PAIRS (data, unit-tested), styled by the feature class "cls";
        // watches ("watch" = 1, one dissolved outline per watch) and class 0 have their own pairs and Layers switches.
        val isWatch = Expression.eq(Expression.get("watch"), Expression.literal(1))
        fun match(w: MapStyle.Which): Expression = when (w) {
            MapStyle.Which.STMT -> Expression.eq(Expression.get("cls"), Expression.literal(0))
            MapStyle.Which.WATCH -> isWatch
            MapStyle.Which.ADVISORY -> Expression.all(Expression.eq(Expression.get("cls"), Expression.literal(1)), Expression.not(isWatch))
            MapStyle.Which.WARN -> Expression.eq(Expression.get("cls"), Expression.literal(2)) }
        for ((fillId, lineId, ws) in MapStyle.ALERT_PAIRS) {
            val filter = if (ws.size == 1) match(ws[0]) else Expression.any(*ws.map { match(it) }.toTypedArray())
            fun pick(f: (MapStyle.AlertStyle) -> Float): Expression = if (ws.size == 1) Expression.literal(f(MapStyle.style(ws[0]))) else
                Expression.switchCase(*ws.dropLast(1).flatMap { listOf(match(it), Expression.literal(f(MapStyle.style(it)))) }.toTypedArray(), Expression.literal(f(MapStyle.style(ws.last()))))
            style.addLayerBelow(FillLayer(fillId, "alerts").withFilter(filter).withProperties(PF.fillColor(Expression.get("color")), PF.fillOpacity(pick { it.fillOpacity }),
                PF.fillSortKey(Expression.get(MapStyle.SORT_KEY))), "l_trans")
            style.addLayerBelow(LineLayer(lineId, "alerts").withFilter(filter).withProperties(PF.lineColor(Expression.get("color")), PF.lineWidth(pick { it.lineWidth }),
                PF.lineOpacity(pick { it.lineOpacity }), PF.lineJoin(Property.LINE_JOIN_ROUND), PF.lineSortKey(Expression.get(MapStyle.SORT_KEY))), "l_trans")
        }
        // NWS Level III storm tracks / TVS / mesocyclones (above alerts, below my location)
        style.addSource(GeoJsonSource("storms"))
        fun k(v: String) = Expression.eq(Expression.get("kind"), Expression.literal(v))
        // v0.3.4 (RadarScope-like, minimal): significant cells (sig = 1, Logic.Tracks) get a small white ring with a centre dot
        // and ONE thin white forecast line to 45 min with short perpendicular ticks at 15/30/45 min; everything else is a small
        // dot, only from zoom 8. No past tracks (optional, faint), no labels below zoom 9.5, no per-point dots. A faint thin
        // dark casing (not the v0.3.1 6 dp black outline) keeps the white line readable over yellow/orange echoes.
        fun sigF(v: Int?): Expression? = v?.let { Expression.eq(Expression.get("sig"), Expression.literal(it)) }
        fun kinds(ks: List<String>): Expression = if (ks.size == 1) k(ks[0]) else Expression.any(*ks.map { k(it) }.toTypedArray())
        fun filt(ks: List<String>, sg: Int?): Expression = sigF(sg)?.let { Expression.all(kinds(ks), it) } ?: kinds(ks)
        // v0.3.6: built from MapStyle.STORM_LINES / STORM_CIRCLES (data, unit-tested)
        for (l in MapStyle.STORM_LINES) style.addLayer(LineLayer(l.id, "storms").withFilter(filt(l.kinds, l.sig)).withProperties(PF.lineColor(l.color), PF.lineWidth(l.width),
            PF.lineOpacity(l.opacity), PF.lineCap(Property.LINE_CAP_ROUND), PF.lineJoin(Property.LINE_JOIN_ROUND)).also { if (l.minZoom > 0f) it.minZoom = l.minZoom })
        for (c in MapStyle.STORM_CIRCLES) {
            val color = if (c.colorByKind.isEmpty()) Expression.color(c.color.toColorInt()) else Expression.match(Expression.get("kind"),
                Expression.color(c.color.toColorInt()), *c.colorByKind.map { (kk, v) -> Expression.stop(kk, Expression.color(v.toColorInt())) }.toTypedArray())
            val props = mutableListOf(PF.circleRadius(c.radius), PF.circleColor(color), PF.circleOpacity(c.opacity))
            c.stroke?.let { props += PF.circleStrokeColor(it); props += PF.circleStrokeWidth(c.strokeWidth); props += PF.circleStrokeOpacity(c.strokeOpacity) }
            style.addLayer(CircleLayer(c.id, "storms").withFilter(filt(c.kinds, c.sig)).withProperties(*props.toTypedArray()).also { if (c.minZoom > 0f) it.minZoom = c.minZoom })
        }
        // cell IDs only zoomed in (needs the OpenFreeMap glyphs; skipped on the glyph-less fallback style)
        if (sym != null) {
            fun label(id: String, sg: Expression, minZ: Float) = style.addLayer(SymbolLayer(id, "storms").withFilter(Expression.all(k("cell"), sg)).withProperties(PF.textField(Expression.get("id")),
                PF.textFont(arrayOf("Noto Sans Bold")), PF.textSize(11f), PF.textColor("#ffffff"), PF.textHaloColor("#000000"), PF.textHaloWidth(1.2f),
                PF.textOffset(arrayOf(0f, -1.2f)), PF.textAllowOverlap(false)).also { it.minZoom = minZ })
            for (l in MapStyle.STORM_LABELS) label(l.id, sigF(l.sig)!!, l.minZoom)
        }
        // 0.8.0 (C5): hunting stands: an orange dot from zoom 7, the name from zoom 10 (glyph styles only)
        style.addSource(GeoJsonSource("stands"))
        style.addLayer(CircleLayer("stands_dot", "stands").withProperties(PF.circleRadius(5f), PF.circleColor("#ff8c1a"), PF.circleStrokeColor("#ffffff"), PF.circleStrokeWidth(1.5f)).also { it.minZoom = 7f })
        if (sym != null) style.addLayer(SymbolLayer("stands_label", "stands").withProperties(PF.textField(Expression.get("name")), PF.textFont(arrayOf("Noto Sans Bold")),
            PF.textSize(11f), PF.textColor("#ffd9a8"), PF.textHaloColor("#000000"), PF.textHaloWidth(1.2f), PF.textOffset(arrayOf(0f, 1.1f))).also { it.minZoom = Stands.LABEL_ZOOM })
        style.addLayer(CircleLayer("me_halo", "me").withProperties(PF.circleRadius(14f), PF.circleColor(MapStyle.ME), PF.circleOpacity(0.25f)))
        style.addLayer(CircleLayer("me_dot", "me").withProperties(PF.circleRadius(6.5f), PF.circleColor(MapStyle.ME), PF.circleStrokeColor("#ffffff"), PF.circleStrokeWidth(2f)))
        // v0.3.7 (Claude item 1): thin ring at the Level II frame's range when it is a short-range cut (< 150 km)
        style.addSource(GeoJsonSource("range_ring"))
        style.addLayer(LineLayer("range_ring_line", "range_ring").withProperties(
            PF.lineColor("#FFFFFF"), PF.lineWidth(1.2f), PF.lineOpacity(0.55f), PF.lineDasharray(arrayOf(1.5f, 1.5f))))
    }

    /** v0.3.7: draw a dashed circle of radius `rangeKm` around the radar, or clear it when null/≤0. */
    override fun setRangeRing(lat: Double, lon: Double, rangeKm: Double?) {
        val src = style.getSource("range_ring") as? GeoJsonSource ?: return
        if (rangeKm == null || rangeKm <= 0 || rangeKm >= 150) {
            src.setGeoJson("""{"type":"FeatureCollection","features":[]}"""); return }
        val r = rangeKm * 1000.0; val n = 72
        val pts = (0..n).joinToString(",") { i ->
            val az = Math.toRadians(i * 360.0 / n)
            val dLat = (r * Math.cos(az)) / 111_320.0
            val dLon = (r * Math.sin(az)) / (111_320.0 * Math.cos(Math.toRadians(lat)).coerceAtLeast(0.2))
            "[${lon + dLon},${lat + dLat}]"
        }
        src.setGeoJson("""{"type":"Feature","geometry":{"type":"LineString","coordinates":[$pts]} }""")
    }
    override fun setBasemap(b: Basemap) {
        val on = when (b) { Basemap.TOPO -> setOf("b_topo"); Basemap.HYBRID -> setOf("b_img", "l_trans", "l_places"); Basemap.STREET -> setOf("b_street")
            Basemap.DARK -> ofmIds.toSet(); Basemap.OTM -> setOf("b_otm") }
        (BASES.keys + LABELS.keys + ofmIds).forEach { id -> style.getLayer(id)?.setProperties(PF.visibility(if (id in on) Property.VISIBLE else Property.NONE)) }
    }

    private fun replaceRaster(id: String, tiles: String, op: Float) = stack.batch<Unit> {
        dropLayer(id); style.getSource("${id}_s")?.let { style.removeSource(it) }
        style.addSource(RasterSource("${id}_s", TileSet("2.1.0", tiles).apply { maxZoom = 12f }, 256))
        stack.insert(id) { style.addLayerBelow(RasterLayer(id, "${id}_s").withProperties(PF.rasterOpacity(op), PF.rasterFadeDuration(0f)), it) }
        gate = Logic.CompGate.created(gate, id, System.currentTimeMillis())
    }
    private fun removeCompLayer(id: String) {
        dropLayer(id); style.getSource("${id}_s")?.let { style.removeSource(it) }
    }
    /** Composite frame offsets (minutes) behind frameIds, same order. */
    override var frameMinutes: List<Int> = emptyList(); private set
    /** v0.3.6.2: one layer per composite valid time (Logic.compLayers). A refresh only adds the layers that are new and
     *  removes the ones no longer wanted; every other layer keeps its loaded tiles (0.3.6/0.3.6.1 removed and re-created
     *  every layer on each new composite, ~every 5 min). */
    /** v0.3.6.3: `minutes` is Logic.compKeep's set (only frames that will be shown). While the Level II loop plays
     *  (`looping`) the newest frame is not shown here: syncComp picks the frame for the Level II scan on screen (item 6;
     *  0.3.6.2 showed the newest composite first, under an older Level II frame). `newestRelative`: Logic.compNewestFallback. */
    /** v0.3.8.1: composite readiness via Logic.CompGate — gate only for cold layers, never while looping. */
    private var gate = Logic.CompGate.State()
        set(v) { field = v; val p = Logic.CompGate.needsTick(v); if (p != gatePending) { gatePending = p; onGatePending?.invoke(p) } }
    /** v0.4.4 (timers): a gated previous layer is waiting to drop, so the UI's 250 ms tick must run (only then). */
    override var gatePending = false; private set
    override var onGatePending: ((Boolean) -> Unit)? = null
    private val shownId get() = gate.shownId
    /** v0.6.1-r1: each layer operation is one OverlayStack batch (one layer-list read, one order check). */
    override fun setComposite(on: Boolean, bust: Long, minutes: List<Int>, compValid: Long?, newestRelative: Boolean, looping: Boolean) =
        stack.batch<Unit> { compositeBatch(on, bust, minutes, compValid, newestRelative, looping) }
    private fun compositeBatch(on: Boolean, bust: Long, minutes: List<Int>, compValid: Long?, newestRelative: Boolean, looping: Boolean) {
        tickCompositeGate()
        gate = Logic.CompGate.setLooping(gate, looping)
        val want = if (on) Logic.compLayers(minutes, bust, compValid, newestRelative) else emptyList()
        val ids = want.map { it.id }.toSet()
        if (!on) {
            // v0.3.8.1: off while looping must fully clear (was pinning shownId and returning early)
            val (st, rem) = Logic.CompGate.hide(gate); gate = st
            (frameIds.toSet() + rem).forEach { removeCompLayer(it) }
            frameIds.clear(); frameMinutes = emptyList(); frame = -1
            return
        }
        val (st, drop) = Logic.CompGate.afterKeep(gate, ids, on = true); gate = st
        drop.forEach { removeCompLayer(it) }
        frameIds.filter { it !in ids && it !in gate.deferred }.forEach { removeCompLayer(it) }
        for (l in want) if (style.getLayer(l.id) == null) replaceRaster(l.id, l.tiles, COMP_HIDDEN)
        frameIds.clear(); frameIds += want.map { it.id }; frameMinutes = want.map { it.minutes }
        if (want.isEmpty()) return
        // v0.4.4: decision in Logic.CompGate.afterSet (unit-tested): while looping keep the shown frame, never the newest
        val (f, show) = Logic.CompGate.afterSet(looping, frameIds, shownId)
        if (show) showFrame(f) else frame = f
    }
    /** Call from the UI ticker so a gated previous layer drops / orphans are removed. */
    override fun tickCompositeGate(now: Long) {
        val t = Logic.CompGate.tick(gate, now, frameIds.toSet()); gate = t.state
        t.hide.forEach { style.getLayer(it)?.setProperties(PF.rasterOpacity(COMP_HIDDEN)) }
        t.remove.forEach { removeCompLayer(it) }
    }
    /** v0.3.8.1: hide every kept + deferred + gated layer (COMP_HIDDEN), then clear gate state. */
    override fun hideComposite() {
        tickCompositeGate()
        val (st, rem) = Logic.CompGate.hide(gate); gate = st
        frameIds.forEach { style.getLayer(it)?.setProperties(PF.rasterOpacity(COMP_HIDDEN)) }
        rem.forEach { id ->
            if (id in frameIds) style.getLayer(id)?.setProperties(PF.rasterOpacity(COMP_HIDDEN))
            else removeCompLayer(id)
        }
        frame = -1
    }
    override val frameCount get() = frameIds.size
    override fun showFrame(i: Int) {
        tickCompositeGate()
        val target = i.takeIf { it in frameIds.indices }
        if (target == null) { hideComposite(); return }
        val newId = frameIds[target]
        val sh = Logic.CompGate.show(gate, newId, System.currentTimeMillis(), frameIds.toSet()); gate = sh.state
        frame = target
        // exactly one (or gate+new when cold) at full opacity
        (frameIds.toSet() + sh.full + sh.hidden + gate.deferred).forEach { id ->
            val op = if (id in sh.full) opacity else COMP_HIDDEN
            style.getLayer(id)?.setProperties(PF.rasterOpacity(op))
        }
    }
    override fun setSite(site: String?, prod: String, bust: Long) = stack.batch<Unit> {
        dropLayer("site"); style.getSource("site_s")?.let { style.removeSource(it) }
        if (site != null) { replaceRaster("site", Logic.siteTiles(site, prod, bust), opacity)
            style.getLayer("site")?.setProperties(PF.visibility(if (siteVisible) Property.VISIBLE else Property.NONE)) }
    }
    private var siteVisible = true
    /** IEM single-site tiles are the fallback: hidden while a fresh Level II sweep is on screen. */
    override fun setSiteVisible(v: Boolean) { siteVisible = v; style.getLayer("site")?.setProperties(PF.visibility(if (v) Property.VISIBLE else Property.NONE)) }

    // ---------- Level II: georeferenced image tiles (GPU textures), above IEM site tiles, below alerts ----------
    /** v0.3.2 (review finding 2): every loop frame lives in its own slot of image sources ("l2_<slot>_<tile>"), uploaded
     *  to the GPU once when the frame first appears. Stepping the loop only changes raster-opacity (shown frame = user
     *  opacity, others 0), so no bitmap is re-sent per step (v0.3.1 called setImage on 9 tiles every 650 ms). */
    private var slots: List<String?> = emptyList()
    private var shownKey: String? = null
    private fun l2Id(slot: Int, i: Int) = "l2_${slot}_$i"
    /** Lowest Level II layer in the style (composite/site tiles go below it), else the alerts. */
    /** v0.6.0: radar slots go under the Windy arrows when they are on (arrows stay readable over echoes), else under the alerts. */
    /** v0.6.0-r2: overlay placement in MapOrder (unit-tested on layer-id lists); style.layers is bottom → top. */
    private fun layerIds(): List<String> = style.layers.map { it.id }
    /** Returns (keys now on the GPU, keys whose bitmaps were already released and must be rendered again). v0.3.6: the
     *  caller drops the bitmaps of uploaded frames: ImageSource copies the pixels into the native image. */
    override fun setL2Loop(all: List<Pair<String, List<Pair<L2.Tile, android.graphics.Bitmap>>>>?, shown: String?): Pair<List<String>, List<String>> =
        stack.batch { l2Batch(all, shown) }
    private fun l2Batch(all: List<Pair<String, List<Pair<L2.Tile, android.graphics.Bitmap>>>>?, shown: String?): Pair<List<String>, List<String>> {
        if (all == null) { showL2(null); return emptyList<String>() to emptyList() }
        val have = slots.filterNotNull().toSet()
        val frames = all.filter { it.first in have || it.second.isNotEmpty() }
        val missing = all.filter { it !in frames }.map { it.first }
        val plan = Logic.L2Slots.plan(slots, frames.map { it.first })
        for ((slot, fi) in plan.upload) frames[fi].second.forEachIndexed { i, (t, bmp) ->
            val q = LatLngQuad(LatLng(t.north, t.west), LatLng(t.north, t.east), LatLng(t.south, t.east), LatLng(t.south, t.west))
            val src = style.getSourceAs<ImageSource>(l2Id(slot, i) + "_s")
            if (src == null) {
                style.addSource(ImageSource(l2Id(slot, i) + "_s", q, bmp))
                stack.insert(l2Id(slot, i)) { below -> style.addLayerBelow(RasterLayer(l2Id(slot, i), l2Id(slot, i) + "_s").withProperties(PF.rasterOpacity(0f), PF.rasterFadeDuration(0f),
                    PF.rasterResampling(if (RenderMode.tileLinear(i, coreLinear)) Property.RASTER_RESAMPLING_LINEAR else Property.RASTER_RESAMPLING_NEAREST)), below) }   // r2: outer tiles nearest
            } else { src.setCoordinates(q); src.setImage(bmp) }
        }.also { for (i in frames[fi].second.size until 9) { dropLayer(l2Id(slot, i)); style.getSource(l2Id(slot, i) + "_s")?.let { style.removeSource(it) } } }
        for (slot in plan.free) for (i in 0 until 9) { dropLayer(l2Id(slot, i)); style.getSource(l2Id(slot, i) + "_s")?.let { style.removeSource(it) } }
        slots = plan.slots
        uploads += plan.upload.size
        showL2(shown, force = true)
        return frames.map { it.first } to missing
    }
    /** v0.5.0: core tile (index 4) filtering; applied to the layers already in the style and to every new one. */
    private var coreLinear = false
    override fun setL2CoreLinear(on: Boolean) {
        if (on == coreLinear) return
        coreLinear = on
        val mode = if (on) Property.RASTER_RESAMPLING_LINEAR else Property.RASTER_RESAMPLING_NEAREST
        slots.indices.forEach { k -> (style.getLayer(l2Id(k, 4)) as? RasterLayer)?.setProperties(PF.rasterResampling(mode)) }
    }
    /** Frame uploads so far (diagnostics). */
    var uploads = 0; private set
    /** Crossfade length for Level II frame changes (0 = hard cut, the default). */
    override var fadeMs = 0L
    /** Key actually visible on the map (may lag the requested frame while uploading). */
    override var displayedL2Key: String? = null; private set
    override fun showL2(key: String?) = showL2(key, force = false)
    private fun showL2(key: String?, force: Boolean) {
        // v0.3.8.1: if the requested key is not on the GPU yet, keep the current slot and report displayedL2Key
        val have = slots.filterNotNull()
        val show = when {
            key == null -> null
            key in have -> key
            else -> shownKey?.takeIf { it in have }  // keep old; don't blank
        }
        val prev = shownKey
        shownKey = show
        displayedL2Key = show
        // v0.6.0: only the outgoing and incoming slots change (Logic.L2Slots.opacityPlan), with the dip-free crossfade
        // (Logic.Loop.fadePlan); after uploads / opacity changes every slot is set (force)
        val fp = Logic.Loop.fadePlan(fadeMs)
        val tIn = TransitionOptions(fp.inMs, fp.inDelay, false); val tOut = TransitionOptions(fp.outMs, fp.outDelay, false)
        for ((k, on) in Logic.L2Slots.opacityPlan(slots, prev, show, force))
            for (i in 0 until 9) (style.getLayer(l2Id(k, i)) as? RasterLayer)?.let { it.rasterOpacityTransition = if (on) tIn else tOut; it.setProperties(PF.rasterOpacity(if (on) opacity else 0f)) }
    }
    /** v0.7.4 (long loops): archive frames stream through one image source ("l2_lite"), above the IEM layers like the
     *  detail slots (MapOrder: every "l2_" id is Level II). */
    private var liteOn = false
    private var liteAt: L2.Tile? = null
    override fun showL2Lite(tile: L2.Tile?, bmp: android.graphics.Bitmap?) = stack.batch<Unit> {
        if (tile == null || bmp == null) { liteOn = false; style.getLayer("l2_lite")?.setProperties(PF.rasterOpacity(0f)); return@batch }
        val q = LatLngQuad(LatLng(tile.north, tile.west), LatLng(tile.north, tile.east), LatLng(tile.south, tile.east), LatLng(tile.south, tile.west))
        val src = style.getSourceAs<ImageSource>("l2_lite_s")
        if (src == null) { style.addSource(ImageSource("l2_lite_s", q, bmp))
            stack.insert("l2_lite") { below -> style.addLayerBelow(RasterLayer("l2_lite", "l2_lite_s").withProperties(PF.rasterOpacity(0f), PF.rasterFadeDuration(0f),
                PF.rasterResampling(Property.RASTER_RESAMPLING_NEAREST)), below) } }
        else { if (liteCoordsChanged(liteAt, tile)) src.setCoordinates(q); src.setImage(bmp) }   // r1 (Claude): coordinates only on a new tile
        liteAt = tile
        // r1 (second 0.7.4 review, opt 15): the opacity is set when the layer is switched on, not on every archive step
        if (!liteOn) style.getLayer("l2_lite")?.setProperties(PF.rasterOpacity(opacity))
        liteOn = true
    }
    override fun dropL2Lite() = stack.batch<Unit> {
        liteOn = false; liteAt = null
        style.getLayer("l2_lite")?.let { style.removeLayer(it) }
        style.getSource("l2_lite_s")?.let { style.removeSource(it) }
    }
    override fun setOpacity(o: Float) { opacity = o; showFrame(frame); style.getLayer("site")?.setProperties(PF.rasterOpacity(o))
        if (liteOn) style.getLayer("l2_lite")?.setProperties(PF.rasterOpacity(o))
        showL2(shownKey, force = true) }
    /** v0.6.0 (Windy beta): arrows above the radar (below alerts), the field image under the radar.
     *  v0.6.1: a dark casing line under the arrows (same source): in William's 0.6.0 video the arrows WERE above the radar
     *  but, pale blue and a few px long when zoomed out, they disappeared into the light-blue/green echoes. All three layers
     *  go through the one anchored insert. */
    override fun setWindy(arrows: String?, field: GeoImage?) = stack.batch<Unit> { setWindyArrows(arrows); setWindyField(field) }
    /** v0.6.1-r1: arrows only (a camera rebuild sends just this; WindyPush). */
    override fun setWindyArrows(arrows: String?) = stack.batch<Unit> {
        if (arrows == null) { listOf(MapOrder.CASE, MapOrder.ARROWS).forEach { dropLayer(it) }
            style.getSource("windy_arrows")?.let { style.removeSource(it) } }
        else { val src = style.getSourceAs<GeoJsonSource>("windy_arrows") ?: GeoJsonSource("windy_arrows").also { style.addSource(it) }
            if (style.getLayer(MapOrder.ARROWS) == null) stack.insert(MapOrder.ARROWS) { addWindyLayer(MapOrder.ARROWS, it) }
            if (style.getLayer(MapOrder.CASE) == null) stack.insert(MapOrder.CASE) { addWindyLayer(MapOrder.CASE, it) }
            src.setGeoJson(arrows) }
    }
    /** v0.6.1-r1: the field image only when it changed (new run, field or place; WindyPush): a 640 KB bitmap per call. */
    override fun setWindyField(field: GeoImage?) = stack.batch<Unit> { fieldBatch(field) }
    private fun fieldBatch(field: GeoImage?) {
        if (field == null) { dropLayer("windy_field"); style.getSource("windy_field")?.let { style.removeSource(it) }
            windyBmp.replace(null); return }
        val q = LatLngQuad(LatLng(field.north, field.west), LatLng(field.north, field.east), LatLng(field.south, field.east), LatLng(field.south, field.west))
        val bmp = android.graphics.Bitmap.createBitmap(field.px, field.w, field.h, android.graphics.Bitmap.Config.ARGB_8888)
        val src = style.getSourceAs<ImageSource>("windy_field")
        if (src == null) { style.addSource(ImageSource("windy_field", q, bmp)); stack.insert(MapOrder.FIELD) { addWindyLayer(MapOrder.FIELD, it) } }
        else { src.setCoordinates(q); src.setImage(bmp) }
        windyBmp.replace(bmp)   // v0.6.0-r1: MapLibre has copied it; the previous field bitmap is recycled now
    }
    /** v0.6.1: build one Windy layer (its source must exist) below [below]; also used by the order repair. */
    private fun addWindyLayer(id: String, below: String) {
        val l: Layer = when (id) {
            MapOrder.ARROWS -> LineLayer(MapOrder.ARROWS, "windy_arrows").withProperties(PF.lineWidth(1.8f), PF.lineOpacity(0.95f),
                PF.lineCap(Property.LINE_CAP_ROUND), PF.lineJoin(Property.LINE_JOIN_ROUND),
                PF.lineColor(Expression.interpolate(Expression.linear(), Expression.get("spd"),
                    Expression.stop(0, Expression.color("#9ad0ff".toColorInt())), Expression.stop(15, Expression.color("#4fc3f7".toColorInt())),
                    Expression.stop(25, Expression.color("#ffeb3b".toColorInt())), Expression.stop(35, Expression.color("#ff9800".toColorInt())),
                    Expression.stop(50, Expression.color("#f44336".toColorInt())), Expression.stop(65, Expression.color("#e040fb".toColorInt())))))
            MapOrder.CASE -> LineLayer(MapOrder.CASE, "windy_arrows").withProperties(PF.lineWidth(4f), PF.lineOpacity(0.7f), PF.lineColor("#000000"),
                PF.lineCap(Property.LINE_CAP_ROUND), PF.lineJoin(Property.LINE_JOIN_ROUND))
            else -> RasterLayer(MapOrder.FIELD, "windy_field").withProperties(PF.rasterOpacity(0.7f), PF.rasterResampling(Property.RASTER_RESAMPLING_LINEAR))
        }
        style.addLayerBelow(l, below)
    }
    /** v0.6.1: the one anchored insert for every overlay (MapOrder.anchor on the live layer list, then an order check). */
    private val stack = OverlayStack({ layerIds() }, { id -> style.getLayer(id)?.let { style.removeLayer(it) } }, { id, below ->
        if (style.getSource(if (id == MapOrder.FIELD) "windy_field" else "windy_arrows") != null) addWindyLayer(id, below) },
        exists = { style.getLayer(it) != null })
    /** v0.6.1-r1: every overlay remove goes through here so the batch's cached layer list stays right. */
    private fun dropLayer(id: String) { style.getLayer(id)?.let { style.removeLayer(it) }; stack.removed(id) }
    private var idleCb: ((Double, Double, Double) -> Unit)? = null
    private val idleListener = MapLibreMap.OnCameraIdleListener { val c = map.cameraPosition; c.target?.let { idleCb?.invoke(it.latitude, it.longitude, c.zoom) } }
    override fun setOnCameraIdle(cb: ((Double, Double, Double) -> Unit)?) {
        if (idleCb == null && cb != null) map.addOnCameraIdleListener(idleListener) else if (idleCb != null && cb == null) map.removeOnCameraIdleListener(idleListener)
        idleCb = cb; if (cb != null) idleListener.onCameraIdle()   // report the current camera at once
    }
    override fun orderReport(): String = "overlay order repairs ${stack.repairs}" + (stack.lastViolation.takeIf { it.isNotEmpty() }?.let { " (last: ${it.take(3).joinToString()})" } ?: "")
    /** v0.6.0-r1 (Chief of Staff): the Windy field bitmaps (400 × 400 ARGB = 640 KB each) are recycled when replaced. */
    private val windyBmp = Handoff<android.graphics.Bitmap> { if (!it.isRecycled) it.recycle() }
    override fun setAlerts(json: String) { (style.getSource("alerts") as? GeoJsonSource)?.setGeoJson(json) }
    override fun setStands(json: String) { (style.getSource("stands") as? GeoJsonSource)?.setGeoJson(json) }
    override fun setAlertsVisible(v: Boolean, stmt: Boolean, watches: Boolean) {
        listOf(MapStyle.WATCH_FILL, MapStyle.WATCH_LINE).forEach { style.getLayer(it)?.setProperties(PF.visibility(if (watches) Property.VISIBLE else Property.NONE)) }
        listOf(MapStyle.ALERT_FILL, MapStyle.ALERT_LINE).forEach { style.getLayer(it)?.setProperties(PF.visibility(if (v) Property.VISIBLE else Property.NONE)) }
        listOf(MapStyle.STMT_FILL, MapStyle.STMT_LINE).forEach { style.getLayer(it)?.setProperties(PF.visibility(if (stmt) Property.VISIBLE else Property.NONE)) } }
    override fun setSpc(json: String) { (style.getSource("spc") as? GeoJsonSource)?.setGeoJson(json) }
    override fun setSpcVisible(v: Boolean) = listOf("spc_fill", "spc_line").forEach { style.getLayer(it)?.setProperties(PF.visibility(if (v) Property.VISIBLE else Property.NONE)) }
    override fun setStorms(json: String?) { (style.getSource("storms") as? GeoJsonSource)?.setGeoJson(json ?: "{\"type\":\"FeatureCollection\",\"features\":[]}") }
    /** v0.3.4: Off / Smart / All (Logic.Tracks). TVS/ETVS and mesocyclone markers are on in Smart and All. */
    override fun setTrackMode(mode: Int, past: Boolean) {
        MapStyle.stormVisibility(mode, past).forEach { (id, v) -> style.getLayer(id)?.setProperties(PF.visibility(if (v) Property.VISIBLE else Property.NONE)) }
    }
    override fun setMe(lat: Double, lon: Double) { (style.getSource("me") as? GeoJsonSource)?.setGeoJson("{\"type\":\"Point\",\"coordinates\":[$lon,$lat]}") }
    /** v0.4.5: map credits and logo sit just above the bottom panel (was MainActivity reaching into map.uiSettings). */
    override fun setChromeMargins(bottomPx: Int) { map.uiSettings.setAttributionMargins(16, 0, 0, bottomPx + 8); map.uiSettings.setLogoMargins(16, 0, 0, bottomPx + 8) }
    override fun camera(): Pair<Double, Double>? = map.cameraPosition.target?.let { it.latitude to it.longitude }
    override fun moveTo(lat: Double, lon: Double, zoom: Double?) {
        map.animateCamera(if (zoom != null) CameraUpdateFactory.newLatLngZoom(LatLng(lat, lon), zoom) else CameraUpdateFactory.newLatLng(LatLng(lat, lon)), 600) }
    override fun alertsAt(x: Float, y: Float): List<AlertInfo> = map.queryRenderedFeatures(PointF(x, y), *MapStyle.ALERT_LAYERS.toTypedArray())
        .mapNotNull { f -> f.properties()?.let { Alerts.info(it) } }.distinctBy { it.headline + it.event }
    /** v0.3.6 tap readout: every vector feature under the finger (no layer filter), named per MapStyle.layerName, plus the
     *  visible radar raster layers (raster layers are not queryable). Top first, one line per thing. */
    override fun featuresAt(x: Float, y: Float): List<String> {
        val out = LinkedHashSet<String>()
        for (f in map.queryRenderedFeatures(PointF(x, y))) {
            val p = f.properties()
            val ev = p?.get("event")?.takeIf { it.isJsonPrimitive }?.asString
            val kind = p?.get("kind")?.takeIf { it.isJsonPrimitive }?.asString
            val cell = p?.get("id")?.takeIf { it.isJsonPrimitive }?.asString
            val lbl = (p?.get("LABEL2") ?: p?.get("LABEL"))?.takeIf { it.isJsonPrimitive }?.asString
            when {
                ev != null -> out += ev
                kind == "tvs" || kind == "etvs" -> out += kind.uppercase() + (cell?.let { " ($it)" } ?: "")
                kind == "mda" || kind == "mdaelev" -> out += "Mesocyclone"
                kind != null && cell != null -> out += "Storm cell $cell"
                lbl != null -> out += "SPC outlook: $lbl"
            }
        }
        return out.toList()
    }
    /** v0.3.6 (D1) long-press: one line per feature of every visible non-raster layer at the point, top first:
     *  "layer · kind · event · id · sig" (only the properties present). */
    override fun debugAt(x: Float, y: Float): List<String> {
        val pt = PointF(x, y)
        val out = ArrayList<String>()
        for (l in style.layers.reversed()) {
            if (l is RasterLayer || l.id !in MapStyle.DATA_LAYERS || l.visibility.value != Property.VISIBLE) continue
            for (f in runCatching { map.queryRenderedFeatures(pt, l.id) }.getOrDefault(emptyList())) {
                val p = f.properties() ?: continue
                fun v(k: String) = p.get(k)?.takeIf { it.isJsonPrimitive }?.asString
                val parts = listOfNotNull(v("kind"), v("event"), v("id"), v("sig")?.let { "sig $it" }, v("LABEL2") ?: v("LABEL"), if (v("loading") == "1") "outline loading" else null)
                if (parts.isNotEmpty()) out += "${l.id}: ${parts.joinToString(" · ")}"
            }
        }
        return out.distinct().take(12)
    }
    /** Is a composite frame on screen (not hidden by F6 / layer off)? */
    override fun compShown(): Boolean = frame >= 0 && frameIds.isNotEmpty() && opacity > 0f
    /** Visible radar raster layers, top first (for the tap readout). */
    override fun rasterLayersShown(): List<String> = style.layers.reversed().filter { l -> l is RasterLayer && l.visibility.value == Property.VISIBLE &&
        (l.id.startsWith("l2_") || l.id == "site" || l.id.startsWith("comp_")) && ((l as RasterLayer).rasterOpacity.value ?: 0f) > COMP_HIDDEN }
        .mapNotNull { MapStyle.layerName(it.id) }.distinct()
}
