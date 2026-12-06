package com.william.radar.nativeapp

import android.graphics.Bitmap
import android.os.Bundle
import android.view.View

/** v0.4.5: a tap or long-press on the map, in screen pixels and map coordinates. No MapLibre types cross the seam. */
data class MapTap(val x: Float, val y: Float, val lat: Double, val lon: Double)

/** v0.4.5 (the real MapController seam promised in 0.4.4): every map operation the screen uses. RadarMap (MapLibre) is
 *  the only implementation in the app; unit tests drive MapController and the screen logic through a fake. The GPU (0.5),
 *  forecast (0.6) and 3D (0.7) layers are added here as new operations instead of reaching into MapLibre from the UI. */
interface MapPort : CompositeTarget {
    /** Composite frame on screen (-1 = none). */
    val frame: Int
    /** Crossfade length for Level II frame changes (0 = hard cut). */
    var fadeMs: Long
    /** Level II key actually visible (may lag the requested frame while uploading). */
    val displayedL2Key: String?
    /** A gated composite layer is waiting to drop (the UI's 250 ms tick runs only while this is true). */
    val gatePending: Boolean
    var onGatePending: ((Boolean) -> Unit)?

    fun setBasemap(b: Basemap)
    fun setOpacity(o: Float)
    /** Keep the map credits and logo just above the bottom panel. */
    fun setChromeMargins(bottomPx: Int)
    fun setAlerts(json: String)
    /** 0.8.0 (C5): hunting stand markers (GeoJSON points with "name"); default no-op for test ports. */
    fun setStands(json: String) {}
    fun setAlertsVisible(v: Boolean, stmt: Boolean, watches: Boolean)
    fun setSpc(json: String)
    fun setSpcVisible(v: Boolean)
    fun setStorms(json: String?)
    fun setTrackMode(mode: Int, past: Boolean)
    fun setMe(lat: Double, lon: Double)
    fun setSite(site: String?, prod: String, bust: Long)
    fun setSiteVisible(v: Boolean)
    fun setRangeRing(lat: Double, lon: Double, rangeKm: Double?)

    /** Upload new loop frames into their GPU slots; returns (keys on the GPU, keys whose bitmaps were already dropped). */
    fun setL2Loop(all: List<Pair<String, List<Pair<L2.Tile, Bitmap>>>>?, shown: String?): Pair<List<String>, List<String>>
    fun showL2(key: String?)
    /** v0.7.4 (long loops): the ONE streaming slot for archive frames: [bmp] over [tile] shown at the Level II opacity,
     *  null hides it. The pixels are copied when handed over, so the caller reuses one bitmap. Default: no slot (fakes). */
    fun showL2Lite(tile: L2.Tile?, bmp: Bitmap?) {}
    /** r1 (second 0.7.4 review, LOW 11): remove the archive frame source and layer (its GPU texture goes with them). */
    fun dropL2Lite() {}
    /** v0.5.0: display filtering of the 250 m core Level II tile: bilinear (true) or nearest (false); RenderMode.coreLinear. */
    fun setL2CoreLinear(on: Boolean)
    fun tickCompositeGate(now: Long = System.currentTimeMillis())
    fun compShown(): Boolean

    fun camera(): Pair<Double, Double>?
    fun moveTo(lat: Double, lon: Double, zoom: Double? = null)
    fun alertsAt(x: Float, y: Float): List<AlertInfo>
    fun featuresAt(x: Float, y: Float): List<String>
    fun debugAt(x: Float, y: Float): List<String>
    fun rasterLayersShown(): List<String>
    /** v0.6.0 (Windy beta): wind arrows (GeoJSON lines, property spd = kt) and an optional field image under the radar;
     *  null = remove. Default no-op so test fakes need not implement it. */
    fun setWindy(arrows: String?, field: GeoImage?) { setWindyArrows(arrows); setWindyField(field) }
    /** v0.6.1-r1: the two halves of [setWindy], sent separately by [WindyPush] (an arrow rebuild does not touch the field). */
    fun setWindyArrows(arrows: String?) {}
    fun setWindyField(field: GeoImage?) {}
    /** v0.6.1: camera idle (lat, lon, zoom), for the screen-spaced Windy arrows. Default no-op for test fakes. */
    fun setOnCameraIdle(cb: ((Double, Double, Double) -> Unit)?) {}
    /** v0.6.1: overlay order repairs (should stay 0) and the last violation seen, for the diagnostic report. */
    fun orderReport(): String = ""
}

/** v0.6.0-r2 (Claude r1 review #1): where each overlay layer goes, from the style's layer ids bottom → top. Wanted order:
 *  … basemap · windy_field · comp_* · site · l2_* · windy_arrows_case · windy_arrows · alerts …  Every radar add
 *  (composite, IEM site, Level II slots) is anchored at or below the arrows, so the arrows stay on top of the radar and
 *  the temp/CAPE field under all of it, whatever loads first (cold start before Level II, Level II off, composite there).
 *  v0.6.1: [anchor] is the one place an overlay's anchor is chosen, and it only ever returns a layer that IS in the style:
 *  MapLibre's addLayerBelow with an id that is not there does not fail, it silently puts the layer on TOP of everything
 *  (mbgl Collection::add: index of a missing id = size()). [violations] checks a real layer list against the order. */
object MapOrder {
    const val ARROWS = "windy_arrows"; const val FIELD = "windy_field"
    /** v0.6.1: dark casing under the arrows (same source) so they read over light-blue/green echoes. */
    const val CASE = "windy_arrows_case"
    fun isRadar(id: String) = id.startsWith("comp_") || id == "site" || id.startsWith("l2_")
    fun isWindy(id: String) = id == ARROWS || id == CASE || id == FIELD
    /** Lowest alert layer present (the ceiling of all overlays), else the topmost layer as a last resort (never a missing id). */
    private fun alerts(ids: List<String>): String = MapStyle.ALERT_LAYERS.firstOrNull { it in ids } ?: ids.last()
    /** Ceiling for radar layers: the arrows' casing / the arrows when on, else the lowest alert layer. */
    fun top(ids: List<String>): String = when { CASE in ids -> CASE; ARROWS in ids -> ARROWS; else -> alerts(ids) }
    /** Level II slots: right under the ceiling. */
    fun l2Below(ids: List<String>): String = top(ids)
    /** IEM site layer: under the lowest Level II slot, else under the ceiling (was: under the alerts = above the arrows). */
    fun siteBelow(ids: List<String>): String = ids.firstOrNull { it.startsWith("l2_") } ?: top(ids)
    /** Composite frames: under the site layer, else like the site layer. */
    fun compBelow(ids: List<String>): String = if ("site" in ids) "site" else siteBelow(ids)
    /** Windy arrows: under the alerts (above every radar layer already there; later radar layers go under them). */
    fun arrowsBelow(ids: List<String> = MapStyle.ALERT_LAYERS): String = alerts(ids)
    /** Windy field: under the lowest radar layer, else under the ceiling (the arrows). */
    fun fieldBelow(ids: List<String>): String = ids.firstOrNull { isRadar(it) } ?: top(ids)
    /** v0.6.1: the anchor for any overlay id, always an id in [ids] (ids must not be empty: the style has a background). */
    fun anchor(id: String, ids: List<String>): String = when {
        id.startsWith("l2_") -> l2Below(ids)
        id == "site" -> siteBelow(ids)
        id.startsWith("comp_") -> compBelow(ids)
        id == CASE -> if (ARROWS in ids) ARROWS else alerts(ids)
        id == ARROWS -> alerts(ids)
        id == FIELD -> fieldBelow(ids)
        else -> throw IllegalArgumentException("not an overlay: $id")
    }
    /** Rank of an overlay id bottom → top (null = not an overlay). */
    fun rank(id: String): Int? = when {
        id == FIELD -> 0; id.startsWith("comp_") -> 1; id == "site" -> 2; id.startsWith("l2_") -> 3
        id == CASE -> 4; id == ARROWS -> 5; id in MapStyle.ALERT_LAYERS -> 6; else -> null }
    /** v0.6.1: overlay ids that sit above a layer that should be above them (empty = the order is right). */
    fun violations(ids: List<String>): List<String> {
        val out = ArrayList<String>(); var maxRank = -1; var maxId = ""
        for (id in ids) { val r = rank(id) ?: continue
            if (r < maxRank) out += "$id above $maxId" else if (r > maxRank) { maxRank = r; maxId = id } }
        return out
    }
}

/** v0.6.1: the one anchored insert. RadarMap adds every overlay layer (composite, site, Level II slots, Windy field,
 *  arrows, casing) through [insert], which picks the anchor from the layer list (MapOrder.anchor), and the result is
 *  checked ([MapOrder.violations]). Should the order ever be wrong anyway, the Windy layers (cheap: no tiles, their
 *  sources stay) are taken out and put back at their anchors ([repairs] counts it for the diagnostic report). Pure
 *  Kotlin: tests drive it on a model with MapLibre's exact insert semantics.
 *  v0.6.1-r1 (Chief of Staff #3: two full layer-list reads per insert): RadarMap wraps each operation in [batch]. The
 *  list is read ONCE at the start, kept up to date by the inserts (MapLibre puts a layer right under its anchor) and by
 *  [removed], and read once more at the end for the real order check. A Level II upload of 9 tiles = 2 reads (was 18).
 *  Safety net: an anchor that is no longer in the style (a remove the batch was not told about) re-reads the list
 *  before it is used, so a stale cache can never hand MapLibre a missing anchor (= layer on top of everything). */
class OverlayStack(private val ids: () -> List<String>, private val remove: (String) -> Unit, private val readdWindy: (String, String) -> Unit,
                   private val exists: (String) -> Boolean = { true }) {
    var repairs = 0; private set
    var lastViolation: List<String> = emptyList(); private set
    private var cache: MutableList<String>? = null
    /** Run [body] with one list read before and one real order check after (nested batches join the outer one). */
    fun <T> batch(body: () -> T): T {
        if (cache != null) return body()
        cache = ids().toMutableList()
        // r2 (Claude #4): check/repair only after a successful operation; a throwing one (map torn down mid-call)
        // propagates its own exception, not one from a repair on a half-done style
        val r = try { body() } catch (e: Throwable) { cache = null; throw e }
        cache = null; check(); return r
    }
    fun insert(id: String, add: (below: String) -> Unit) = batch {
        var c = cache!!
        var below = MapOrder.anchor(id, c)
        if (!exists(below)) { c = ids().toMutableList(); cache = c; below = MapOrder.anchor(id, c) }
        add(below)
        c.add(c.indexOf(below).coerceAtLeast(0), id)
    }
    /** A layer was removed inside a batch (keeps the cached list right; harmless outside one). */
    fun removed(id: String) { cache?.remove(id) }
    /** Verify the real order (one read); repair by re-adding the Windy layers present (field, arrows, then the casing). */
    fun check() {
        val now = ids(); val bad = MapOrder.violations(now)
        if (bad.isEmpty()) { lastViolation = emptyList(); return }   // r2 (Claude nit): the report shows a CURRENT violation only
        lastViolation = bad
        // only a Windy layer out of place is repaired here (radar layers are only ever added at their anchors)
        if (bad.none { v -> v.split(" above ").any { MapOrder.isWindy(it) } }) return
        repairs++
        val present = now.filter { MapOrder.isWindy(it) }
        present.forEach(remove)
        for (w in listOf(MapOrder.FIELD, MapOrder.ARROWS, MapOrder.CASE)) if (w in present) readdWindy(w, MapOrder.anchor(w, ids()))
    }
}

/** v0.6.1-r1 (Chief of Staff #1): what goes to the map for Windy. The arrows are sent when their GeoJSON changes (a
 *  camera rebuild); the field image (400 × 400 ARGB: a 640 KB bitmap made and uploaded each time) only when it is a
 *  different image, i.e. a new run, field or place (the loader hands out a new GeoImage only then). A new map port
 *  (style reload) gets both again. */
class WindyPush {
    private var port: MapPort? = null
    private var arrows: String? = null; private var field: GeoImage? = null; private var sent = false
    var fieldUploads = 0; private set
    var arrowUploads = 0; private set
    fun push(p: MapPort, a: String?, f: GeoImage?) {
        val fresh = p !== port || !sent
        if (fresh || a != arrows) { p.setWindyArrows(a); arrowUploads++ }
        if (fresh || f !== field) { p.setWindyField(f); fieldUploads++ }
        port = p; arrows = a; field = f; sent = true
    }
}

/** v0.6.0-r1: owner of the resource last handed to a consumer that copies it when it is handed over (MapLibre's
 *  ImageSource copies the bitmap's pixels in setImage / its constructor). [replace] is called AFTER the new one was
 *  handed over (or after the layer using it was removed, with null): only then is the previous one released, so it is
 *  never released while still the current image, and the same object handed twice is never released. */
class Handoff<T : Any>(private val release: (T) -> Unit) {
    var current: T? = null; private set
    fun replace(next: T?) { val old = current; current = next; if (old != null && old !== next) release(old) }
}

/** v0.6.0: an ARGB image covering a lat/lon box, rows north → south on a Web Mercator grid (no Bitmap: pure data). */
class GeoImage(val north: Double, val south: Double, val west: Double, val east: Double, val w: Int, val h: Int, val px: IntArray)

/** v0.4.5: owner of the map view: Android lifecycle forwarding and the one-time setup that produces a [MapPort].
 *  MapLibreHost is the real one; tests use a fake. */
interface MapHost {
    val view: View
    fun onStart()
    fun onResume()
    fun onPause()
    fun onStop()
    fun onDestroy()
    fun onLowMemory()
    fun onSaveInstanceState(out: Bundle)
    /** Set up the map once; [onReady] gets the port when the style has loaded. */
    fun start(lat: Double, lon: Double, onGesture: () -> Unit, onTap: (MapTap) -> Unit, onLongPress: (MapTap) -> Unit, onReady: (MapPort) -> Unit)
}

/** v0.4.5: what MapController needs from the view model (RadarVm implements it; tests use a fake). */
interface LoopSink {
    var foreground: Boolean
    fun refreshAll()
    fun onL2Uploaded(uploaded: List<String>, missing: List<String>)
}

/** r1 (Claude 0.7.4 review): the archive slot's ImageSource needs new coordinates only when the archive tile moved (a
 *  new site); every loop step used to call setCoordinates. */
fun liteCoordsChanged(prev: L2.Tile?, t: L2.Tile): Boolean = prev == null || prev.north != t.north || prev.south != t.south ||
    prev.west != t.west || prev.east != t.east
