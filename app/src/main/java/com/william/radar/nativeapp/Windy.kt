package com.william.radar.nativeapp

import kotlin.math.*

/** v0.6.0 (Windy layers BETA, off by default): HRRR 10 m wind arrows plus one field (2 m temperature or surface CAPE)
 *  around the radar site, built on the 0.4.5 groundwork: .idx byte ranges ([IdxFetcher]) inside the forecast
 *  [NetBudget], decoded by [Grib2]. Arrows are a GeoJSON line layer and the field an image source, so both stay locked to
 *  the map (no hand-synced overlay; animated particles need MapLibre CustomLayer + NDK and are deferred).
 *  Pure Kotlin (no Android types), unit-tested on real HRRR fixtures. */
object Windy {
    enum class Field(val label: String, val wants: List<GribIdx.Want>) {
        NONE("Wind only", emptyList()),
        TEMP("Temperature", listOf(GribIdx.Want("TMP", "2 m above ground"))),
        CAPE("CAPE", listOf(GribIdx.Want("CAPE", "surface")));
    }
    val WIND = listOf(GribIdx.Want("UGRD", "10 m above ground"), GribIdx.Want("VGRD", "10 m above ground"))
    /** HRRR forecast hour used: f01 (f00 is the analysis, often spun-up noise in the first minutes of a run). */
    const val FH = 1
    /** v0.7.0 (hunting wind): the forecast-hour slider runs f01…f18 (every hourly HRRR run reaches 18 h; the 00/06/12/18z
     *  runs reach 48 h but the newest run is used, so 18 is what is always there). */
    const val MAX_FH = 18
    /** v0.7.4: the longest wind lines [windLine] can print (layout: the wind block reserves room for these). */
    val WORST_LINES = listOf("+$MAX_FH h Wed 12 AM · NNW 188 G188 kt", "+$MAX_FH h Wed 12 AM (showing +$MAX_FH h)")
    /** v0.7.0: surface wind gust, OPTIONAL: fetched when the run's inventory has it (HRRR wrfsfc message 9, ~1.3 MB);
     *  a run without it still loads and the readout says "gust n/a". Not reported in [WindyLoader.Out.missing]. */
    val GUST = GribIdx.Want("GUST", "surface")
    /** v0.7.0: wind (and gust) at one point, earth-relative. [fromDeg] = direction the wind blows FROM (0 = north). */
    data class Point(val fromDeg: Double, val kt: Double, val gustKt: Double?)
    /** v0.7.0: the 10 m wind and surface gust at (lat, lon) from decoded grids (nearest grid point), or null off the grid. */
    fun point(u: Grib2.Field, v: Grib2.Field, gust: Grib2.Field?, lat: Double, lon: Double): Point? {
        val g = u.grid.nearest(lat, lon) ?: return null
        val uu = u.at(g[0], g[1]); val vv = v.at(g[0], g[1]); if (uu.isNaN() || vv.isNaN()) return null
        val e = earthWind(u.grid, u.gridRelativeWind, g[0], g[1], uu, vv)
        val spd = hypot(e[0].toDouble(), e[1].toDouble())
        val from = (Math.toDegrees(atan2(-e[0].toDouble(), -e[1].toDouble())) + 360.0) % 360.0
        val gk = gust?.let { gf -> gf.grid.nearest(lat, lon)?.let { gg -> gf.at(gg[0], gg[1]).takeIf { !it.isNaN() && it >= 0f } } }?.let { it * MS_TO_KT }
        return Point(from, spd * MS_TO_KT, gk)
    }
    private val COMPASS = listOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")
    /** 16-point compass name of a direction in degrees. */
    fun compass(deg: Double): String = COMPASS[(((deg % 360.0 + 360.0) % 360.0) / 22.5 + 0.5).toInt() % 16]
    private val VALID_FMT = java.time.format.DateTimeFormatter.ofPattern("EEE h a", java.util.Locale.US).withZone(java.time.ZoneId.of("America/Chicago"))
    /** "Sat 7 AM CT": the forecast's valid time in Central time. */
    fun validLabel(ms: Long): String = VALID_FMT.format(java.time.Instant.ofEpochMilli(ms)) + " CT"
    /** v0.7.0 readout line: "Wind Sat 7 AM CT (HRRR +5 h): from SSW (203°) 12 kt, gusts 21 kt". Calm under [CALM_KT]. */
    fun pointText(p: Point, validMs: Long, fh: Int): String {
        val w = if (p.kt < CALM_KT) "calm (${"%.0f".format(java.util.Locale.US, p.kt)} kt)"
            else "from ${compass(p.fromDeg)} (${"%.0f".format(java.util.Locale.US, p.fromDeg)}°) ${"%.0f".format(java.util.Locale.US, p.kt)} kt"
        val g = p.gustKt?.let { "gusts ${"%.0f".format(java.util.Locale.US, it)} kt" } ?: "gust n/a"
        return "Wind ${validLabel(validMs)} (HRRR +$fh h): $w, $g"
    }
    /** r1 (Claude #1): wait after a budget refusal: until [retryAtMs] (+1 s), at least 1 s; no time given (budget off) →
     *  the normal poll [pollMs]. */
    fun retryWaitMs(retryAtMs: Long?, now: Long, pollMs: Long): Long = if (retryAtMs == null) pollMs else (retryAtMs - now + 1_000L).coerceAtLeast(1_000L)
    /** r1: the slider label. [runMs]/[shownFh] = the grids on screen (null: none yet). "Wind +5 h · Thu 11 AM CT", plus
     *  "(showing +3 h)" while another hour is on screen (loading or refused), or "· loading…" before any grids. */
    fun hourLabel(fh: Int, runMs: Long?, shownFh: Int?): String = when {
        runMs == null -> "Wind +$fh h · loading…"
        shownFh != null && shownFh != fh -> "Wind +$fh h · ${validLabel(runMs + fh * 3_600_000L)} (showing +$shownFh h)"
        else -> "Wind +$fh h · ${validLabel(runMs + fh * 3_600_000L)}"
    }
    private val SHORT_FMT = java.time.format.DateTimeFormatter.ofPattern("EEE h a", java.util.Locale.US).withZone(java.time.ZoneId.of("America/Chicago"))
    /** v0.7.3: "+5 h Thu 11 AM": the slider hour and its valid time (Central; the header says all times are CT). */
    private fun hourShort(fh: Int, runMs: Long) = "+$fh h " + SHORT_FMT.format(java.time.Instant.ofEpochMilli(runMs + fh * 3_600_000L))
    /** v0.7.3: "NNW 8 G16 kt" / "NNW 8 kt" (no gust in the run) / "calm". */
    fun compactWind(p: Point): String {
        if (p.kt < CALM_KT) return "calm"
        val k = "%.0f".format(java.util.Locale.US, p.kt)
        return "${compass(p.fromDeg)} $k" + (p.gustKt?.let { " G${"%.0f".format(java.util.Locale.US, it)}" } ?: "") + " kt"
    }
    /** v0.7.3 (DIAG Q4): ONE wind line beside the slider; replaces the "At you: …" line and the label under the slider,
     *  so the forecast time is printed once. "+1 h Sun 12 AM · NNW 8 G16 kt" (wind where you are, from the grids on
     *  screen). While another hour is on screen (loading / refused) the wind is left out, because it would be for that
     *  other hour: "+5 h Sun 4 AM (showing +3 h)". Before any grids: "+5 h · loading…". The tap readout keeps the long form. */
    fun windLine(fh: Int, runMs: Long?, shownFh: Int?, atYou: Point?): String = when {
        runMs == null -> "+$fh h · loading…"
        shownFh != null && shownFh != fh -> hourShort(fh, runMs) + " (showing +$shownFh h)"
        else -> hourShort(fh, runMs) + (atYou?.let { " · " + compactWind(it) } ?: "")
    }
    const val HALF_KM = 700.0
    const val SPACING_KM = 45.0
    const val MS_TO_KT = 1.943844
    /** JSON numbers are always written with a dot, whatever the phone's locale. */
    internal fun f4(x: Double) = String.format(java.util.Locale.US, "%.4f", x)

    /** u/v at grid point (i, j) as east/north components. HRRR (Lambert) winds are grid-relative: rotate by
     *  α = n · (lon − LoV) (NCEP convention); lat/lon grids are already earth-relative. */
    fun earthWind(grid: Grib2.Grid, gridRelative: Boolean, i: Int, j: Int, u: Float, v: Float): FloatArray {
        if (!gridRelative || grid !is Grib2.Lambert) return floatArrayOf(u, v)
        val lon = grid.latLon(i, j)[1]
        var dl = lon - grid.lov; dl = ((dl + 540.0) % 360.0) - 180.0
        val a = grid.cone * Math.toRadians(dl)
        val ca = cos(a); val sa = sin(a)
        return floatArrayOf((ca * u + sa * v).toFloat(), (-sa * u + ca * v).toFloat())
    }

    /** Arrow GeoJSON (one MultiLineString per arrow: the shaft (2 points) + the head (3 points), pointing where the wind blows TO) on a
     *  regular [spacingKm] lattice within ±[halfKm] of (lat0, lon0). Property spd = speed in kt (styled by the map). */
    fun arrows(u: Grib2.Field, v: Grib2.Field, lat0: Double, lon0: Double, halfKm: Double = HALF_KM, spacingKm: Double = SPACING_KM): String {
        val sb = StringBuilder("{\"type\":\"FeatureCollection\",\"features\":[")
        var first = true
        val n = (halfKm / spacingKm).toInt()
        for (jy in -n..n) for (ix in -n..n) {
            val lat = lat0 + jy * spacingKm / L2.KM_LAT
            val lon = lon0 + ix * spacingKm / (L2.KM_LAT * cos(Math.toRadians(lat)))
            val g = u.grid.nearest(lat, lon) ?: continue
            val uu = u.at(g[0], g[1]); val vv = v.at(g[0], g[1]); if (uu.isNaN() || vv.isNaN()) continue
            val e = earthWind(u.grid, u.gridRelativeWind, g[0], g[1], uu, vv)
            val spd = hypot(e[0].toDouble(), e[1].toDouble()); if (spd < 0.5) continue
            val len = minOf(spd * 2.5, spacingKm * 0.9)          // km: 10 m/s → 25 km, capped below the spacing
            val dx = e[0] / spd; val dy = e[1] / spd
            fun pt(km: Double, rotDeg: Double): String {
                val r = Math.toRadians(rotDeg); val ex = dx * cos(r) - dy * sin(r); val ey = dx * sin(r) + dy * cos(r)
                val la = lat + ey * km / L2.KM_LAT; val lo = lon + ex * km / (L2.KM_LAT * cos(Math.toRadians(lat)))
                return "[${f4(lo)},${f4(la)}]"
            }
            val tip = pt(len / 2, 0.0); val tail = pt(-len / 2, 0.0)
            val tipLat = lat + dy * len / 2 / L2.KM_LAT; val tipLon = lon + dx * len / 2 / (L2.KM_LAT * cos(Math.toRadians(lat)))
            fun head(rot: Double): String { val r = Math.toRadians(180 + rot); val ex = dx * cos(r) - dy * sin(r); val ey = dx * sin(r) + dy * cos(r)
                val k = len * 0.3; return "[${f4(tipLon + ex * k / (L2.KM_LAT * cos(Math.toRadians(lat))))},${f4(tipLat + ey * k / L2.KM_LAT)}]" }
            if (!first) sb.append(','); first = false
            sb.append("{\"type\":\"Feature\",\"properties\":{\"spd\":").append(String.format(java.util.Locale.US, "%.1f", spd * MS_TO_KT))
                .append("},\"geometry\":{\"type\":\"MultiLineString\",\"coordinates\":[[").append(tail).append(',').append(tip)
                .append("],[").append(head(25.0)).append(',').append(tip).append(',').append(head(-25.0)).append("]]}}")
        }
        return sb.append("]}").toString()
    }

    /** v0.6.1 (William's 0.6.0 video: arrows collapsed into a dense grid of dots when zoomed out): arrows are laid out in
     *  SCREEN space. The camera (rounded down to half a zoom level, so a pinch does not rebuild every step) sets the lattice
     *  spacing so arrows sit about [SPACING_DP] apart, and their length is in dp too (readable at every zoom). Rebuilt from
     *  the cached HRRR grids on camera idle only (no download, see [View.needsRebuild]). */
    const val SPACING_DP = 50.0
    /** Shortest arrow drawn (dp): light winds still read as an arrow, not a dot. */
    const val MIN_LEN_DP = 14.0
    /** Calm: below this no arrow at all (a 14 dp arrow would overstate it). */
    const val CALM_KT = 2.0
    /** Wind at which an arrow reaches its full length (0.85 × spacing). */
    const val FULL_KT = 30.0
    /** Lattice half-size in spacings around the camera: 41 × 41 = 1681 arrows at most, ≥ 600 dp beyond the screen edge. */
    const val VIEW_N = 20
    /** HRRR is 3 km: a finer lattice only repeats grid points (r2, Claude #2: was 9 km = 144–580 dp apart at z10–12). */
    const val MIN_SPACING_KM = 3.0
    /** Metres per dp at a latitude and zoom (MapLibre: 512 dp world at zoom 0, Web Mercator). */
    fun metersPerDp(lat: Double, zoom: Double): Double = 40_075_016.686 * cos(Math.toRadians(lat)) / (512.0 * 2.0.pow(zoom))
    fun kmPerDp(lat: Double, zoom: Double): Double = metersPerDp(lat, zoom) / 1000.0
    /** Web Mercator world coordinates in dp at [zoom] (x east, y south) and back. */
    fun mercX(lon: Double, zoom: Double) = (lon + 180.0) / 360.0 * 512.0 * 2.0.pow(zoom)
    fun mercY(lat: Double, zoom: Double) = (1.0 - ln(tan(PI / 4 + Math.toRadians(lat) / 2)) / PI) / 2.0 * 512.0 * 2.0.pow(zoom)
    fun mercLon(x: Double, zoom: Double) = x / (512.0 * 2.0.pow(zoom)) * 360.0 - 180.0
    fun mercLat(y: Double, zoom: Double) = Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * y / (512.0 * 2.0.pow(zoom))))))
    data class View(val lat: Double, val lon: Double, val zoom: Double) {
        /** r2 (Claude #1): lattice spacing in SCREEN dp, the same everywhere on screen (the lattice is laid out in Web
         *  Mercator, so arrows near Canada and on the Gulf are as far apart on screen as at OKC). Zoomed in it widens so
         *  arrows stay ≥ [MIN_SPACING_KM] apart on the ground (at the camera latitude rounded to 2°, so a pan keeps it). */
        val spacingDp: Double get() = max(SPACING_DP, MIN_SPACING_KM * 1000.0 / metersPerDp((lat / 2.0).roundToInt() * 2.0, zoom))
        /** Ground spacing at the camera, km (diagnostics / tests). */
        val spacingKm: Double get() = spacingDp * kmPerDp
        val kmPerDp: Double get() = kmPerDp(lat, zoom)
        companion object {
            /** Camera → view: zoom rounded DOWN to 0.5 (arrows ≤ 1.41 × their design size, never smaller). */
            fun of(lat: Double, lon: Double, zoom: Double) = View(lat, lon, floor(zoom * 2.0) / 2.0)
            /** Rebuild only when the zoom step changes or the camera moved more than 8 spacings on screen (the lattice
             *  reaches [VIEW_N] = 20 spacings out, so the screen stays covered). */
            fun needsRebuild(prev: View?, next: View): Boolean = prev == null || prev.zoom != next.zoom ||
                hypot(mercX(next.lon, prev.zoom) - mercX(prev.lon, prev.zoom), mercY(next.lat, prev.zoom) - mercY(prev.lat, prev.zoom)) > 8 * prev.spacingDp
        }
    }
    /** Arrow length on screen (dp) for a speed in kt; null = calm, not drawn. */
    fun arrowLenDp(kt: Double): Double? = if (kt < CALM_KT) null else (kt / FULL_KT * 0.85 * SPACING_DP).coerceIn(MIN_LEN_DP, 0.85 * SPACING_DP)
    /** Lattice points (lat, lon) of a view: a square grid in Web Mercator dp, [View.spacingDp] apart, snapped to multiples
     *  of the spacing so panning keeps the arrows where they were. */
    fun lattice(v: View): List<Pair<Double, Double>> {
        val sp = v.spacingDp; val z = v.zoom; val world = 512.0 * 2.0.pow(z)
        val i0 = (mercX(v.lon, z) / sp).roundToInt(); val j0 = (mercY(v.lat, z) / sp).roundToInt()
        val out = ArrayList<Pair<Double, Double>>((2 * VIEW_N + 1) * (2 * VIEW_N + 1))
        for (j in j0 - VIEW_N..j0 + VIEW_N) {
            val y = j * sp; if (y <= 0.0 || y >= world) continue
            val lat = mercLat(y, z); if (lat !in -85.0..85.0) continue
            for (i in i0 - VIEW_N..i0 + VIEW_N) out += lat to mercLon(i * sp, z)
        }
        return out
    }
    /** Arrows for a view from decoded grids (no network). Same GeoJSON as [arrows] plus spd. */
    fun viewArrows(u: Grib2.Field, v: Grib2.Field, view: View): String {
        val sb = StringBuilder("{\"type\":\"FeatureCollection\",\"features\":[")
        var first = true
        for ((lat, lon) in lattice(view)) {
            val kpd = kmPerDp(lat, view.zoom)   // r2 (Claude #1): each arrow's own latitude, so its screen length is even
            val g = u.grid.nearest(lat, lon) ?: continue
            val uu = u.at(g[0], g[1]); val vv = v.at(g[0], g[1]); if (uu.isNaN() || vv.isNaN()) continue
            val e = earthWind(u.grid, u.gridRelativeWind, g[0], g[1], uu, vv)
            val spd = hypot(e[0].toDouble(), e[1].toDouble()); val kt = spd * MS_TO_KT
            val len = (arrowLenDp(kt) ?: continue) * kpd
            if (!first) sb.append(','); first = false
            appendArrow(sb, lat, lon, e[0] / spd, e[1] / spd, len, kt)
        }
        return sb.append("]}").toString()
    }
    private fun appendArrow(sb: StringBuilder, lat: Double, lon: Double, dx: Double, dy: Double, len: Double, kt: Double) {
        val kmLon = L2.KM_LAT * cos(Math.toRadians(lat))
        fun at(km: Double, rotDeg: Double, la0: Double, lo0: Double): String {
            val r = Math.toRadians(rotDeg); val ex = dx * cos(r) - dy * sin(r); val ey = dx * sin(r) + dy * cos(r)
            return "[${f4(lo0 + ex * km / kmLon)},${f4(la0 + ey * km / L2.KM_LAT)}]"
        }
        val tipLat = lat + dy * len / 2 / L2.KM_LAT; val tipLon = lon + dx * len / 2 / kmLon
        sb.append("{\"type\":\"Feature\",\"properties\":{\"spd\":").append(String.format(java.util.Locale.US, "%.1f", kt))
            .append("},\"geometry\":{\"type\":\"MultiLineString\",\"coordinates\":[[").append(at(-len / 2, 0.0, lat, lon)).append(',').append(at(len / 2, 0.0, lat, lon))
            .append("],[").append(at(len * 0.3, 205.0, tipLat, tipLon)).append(',').append(at(0.0, 0.0, tipLat, tipLon)).append(',').append(at(len * 0.3, 155.0, tipLat, tipLon)).append("]]}}")
    }

    /** °F colours (purple cold → red hot), ARGB with alpha 150. */
    private val TEMP_STOPS = listOf(-10f to 0x7a3fbf, 10f to 0x3f5fd0, 32f to 0x7fd6f0, 50f to 0x3fbf5f, 70f to 0xf0e040, 85f to 0xf09030, 100f to 0xe03020, 110f to 0x901010)
    /** CAPE J/kg: transparent under 100. */
    private val CAPE_STOPS = listOf(100f to 0x60c060, 1000f to 0xf0e040, 2000f to 0xf09030, 3000f to 0xe03020, 4000f to 0xe040e0, 5000f to 0x9050d0)
    fun fieldColor(f: Field, v: Float): Int {
        if (v.isNaN()) return 0
        val (x, stops) = when (f) { Field.TEMP -> ((v - 273.15f) * 9f / 5f + 32f) to TEMP_STOPS; Field.CAPE -> v to CAPE_STOPS; Field.NONE -> return 0 }
        if (f == Field.CAPE && x < 100f) return 0
        val s = stops; val rgb = when {
            x <= s[0].first -> s[0].second; x >= s.last().first -> s.last().second
            else -> { val j = s.indexOfFirst { it.first >= x }; val (v0, c0) = s[j - 1]; val (v1, c1) = s[j]; val t = (x - v0) / (v1 - v0)
                fun ch(sh: Int) = (((c0 shr sh) and 255) + (((c1 shr sh) and 255) - ((c0 shr sh) and 255)) * t).roundToInt()
                (ch(16) shl 16) or (ch(8) shl 8) or ch(0) } }
        return (150 shl 24) or rgb
    }
    /** The field as a Web-Mercator image over ±[halfKm] of (lat0, lon0), nearest grid point per pixel. */
    fun image(f: Field, field: Grib2.Field, lat0: Double, lon0: Double, halfKm: Double = HALF_KM, w: Int = 400, h: Int = 400): GeoImage {
        val north = lat0 + halfKm / L2.KM_LAT; val south = lat0 - halfKm / L2.KM_LAT
        val kmLon = L2.KM_LAT * cos(Math.toRadians(lat0)); val west = lon0 - halfKm / kmLon; val east = lon0 + halfKm / kmLon
        val yn = L2.mercY(north); val ys = L2.mercY(south)
        val px = IntArray(w * h)
        for (y in 0 until h) { val lat = L2.invMercY(yn + (ys - yn) * (y + 0.5) / h)
            for (x in 0 until w) { val lon = west + (east - west) * (x + 0.5) / w
                val g = field.grid.nearest(lat, lon) ?: continue
                px[y * w + x] = fieldColor(f, field.at(g[0], g[1])) } }
        return GeoImage(north, south, west, east, w, h, px)
    }
}

/** v0.6.0: fetch + build the Windy layers. One HRRR run is fetched once per (run, field, place); a newer run is tried on
 *  the next call after it is due (NoaaModels lag). Every request goes through [budget] (off switch, caps, backoff). */
/** v0.6.0-r1: the network calls run on [io] (Dispatchers.IO); GRIB decoding and drawing stay on the caller's dispatcher (Default). */
class WindyLoader(private val src: RangeSource, private val budget: NetBudget,
                  private val io: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.IO,
                  /** v0.7.0: GRIB messages already downloaded, per run + forecast hour + variable (disk, [Caches.windy]); null = none.
                   *  Scrubbing back to an hour seen before costs no download. An empty blob = "not in that run's inventory". */
                  private val store: DiskCache? = null,
                  private val clock: () -> Long = System::currentTimeMillis) {
    /** v0.6.1: [u]/[v] = the cached decoded wind grids, so the arrows can be rebuilt for a new camera without a download. */
    class Out(val runMs: Long, val fallback: Boolean, val field: Windy.Field, arrows: String?, val image: GeoImage?, val missing: List<GribIdx.Want>,
              val u: Grib2.Field? = null, val v: Grib2.Field? = null, private val place: Pair<Double, Double>? = null,
              /** v0.7.0: forecast hour of these grids and the decoded surface gust (null = not in the run). */
              val fh: Int = Windy.FH, val gust: Grib2.Field? = null) {
        /** v0.7.0: the time this forecast hour is valid for. */
        val validMs: Long get() = runMs + fh * 3_600_000L
        /** v0.7.0 (hunting wind): wind and gust at a point from the cached grids (no download); null without grids / off-grid. */
        fun windAt(lat: Double, lon: Double): Windy.Point? { val uu = u ?: return null; val vv = v ?: return null; return Windy.point(uu, vv, gust, lat, lon) }
        fun windText(lat: Double, lon: Double): String? = windAt(lat, lon)?.let { Windy.pointText(it, validMs, fh) }
        /** The 0.6.0 fixed 45 km layout around the place. r2 (Claude #3): built only if someone asks (the map always gets
         *  [arrowsFor] when the grids are attached), never on every load. */
        private val fixed = lazy { arrows ?: Windy.arrows(u!!, v!!, place!!.first, place.second) }
        val arrows: String get() = fixed.value
        internal val fixedBuilt: Boolean get() = fixed.isInitialized()
        /** v0.6.1: arrows laid out for the camera (screen-space spacing); null when the grids are not attached. */
        fun arrowsFor(view: Windy.View): String? { val uu = u ?: return null; val vv = v ?: return null; return Windy.viewArrows(uu, vv, view) }
    }
    /** v0.6.0-r2: decoded grids of one run + field. HRRR covers CONUS, so a site change only rebuilds arrows + image (no
     *  download). Held while Windy is on (≈ 8 MB per field on the 1799 × 1059 grid); [clear] drops them. */
    private class Grids(val runMs: Long, val field: Windy.Field, val u: Grib2.Field, val v: Grib2.Field, val f: Grib2.Field?, val missing: List<GribIdx.Want>,
                        val fh: Int = Windy.FH, val gust: Grib2.Field? = null)
    private var grids: Grids? = null; private var gridsFallback = false; private var gridsAt = 0L
    private var last: Out? = null; private var lastPlace = ""
    private var gen = 0
    private val req = java.util.concurrent.atomic.AtomicInteger()
    /** Requests made (idx + ranges), thread-safe (final: was a plain Int). */
    val requests: Int get() = req.get()
    /** Windy off: drop the grids and the last result. A load still running when this is called cannot store them again. */
    fun clear() = synchronized(this) { gen++; grids = null; last = null; lastPlace = "" }
    /** Field or place changed (final, Chief of Staff): a load still running for the old one may finish but cannot store
     *  its grids or result; the grids on hand stay (a site change still reuses them). */
    fun invalidate() = synchronized(this) { gen++ }

    /** Reuse rules (r2):
     *  - grids of the same field are reused while their run is the newest due, or (a fallback to the previous run) for
     *    [RETRY_MS] after the last try, so a late HRRR run costs one small retry per 15 min;
     *  - when the grids on hand ARE the previous run, only the newest run is tried; its 404 keeps them (marked fallback)
     *    instead of downloading the same run again (Claude r1 review #3);
     *  - another place with the same grids: no request, only arrows + image rebuilt (#5). */
    suspend fun load(field: Windy.Field, lat: Double, lon: Double, fh: Int = Windy.FH): Out {
        require(fh in 1..Windy.MAX_FH) { "forecast hour $fh outside 1..${Windy.MAX_FH}" }
        val now = clock()
        val runs = NoaaModels.runsToTry(NoaaModels.Model.HRRR, now)
        val place = String.format(java.util.Locale.US, "%.2f,%.2f", lat, lon)
        val g0: Grids?; val fb0: Boolean; val at0: Long; val myGen: Int
        synchronized(this) { g0 = grids?.takeIf { it.field == field && it.fh == fh }; fb0 = gridsFallback; at0 = gridsAt; myGen = gen }
        var g = g0; var fb = fb0
        if (g == null || !(g.runMs == runs[0] || (fb0 && now - at0 < RETRY_MS))) {
            val counting = object : RangeSource {
                override suspend fun text(url: String): String { req.incrementAndGet(); return kotlinx.coroutines.withContext(io) { src.text(url) } }
                override suspend fun range(url: String, from: Long, to: Long?): ByteArray { req.incrementAndGet(); return kotlinx.coroutines.withContext(io) { src.range(url, from, to) } }
            }
            val fetcher = IdxFetcher(counting, budget); val wants = Windy.WIND + field.wants + Windy.GUST
            if (g != null && g.runMs == runs[1]) {
                try { g = decode(runs[0], field, fh, fetchStored(fetcher, runs[0], fh, wants)); fb = false }
                catch (e: HttpError) { if (e.code != 404) throw e; fb = true }
            } else {
                // newest due run first, then the one before (IdxFetcher.fetchLatest's order), each through the store
                var res: IdxFetcher.Result? = null; var run = runs[0]; var f = false; var last: HttpError? = null
                for ((i, r) in runs.withIndex()) {
                    try { res = fetchStored(fetcher, r, fh, wants); run = r; f = i > 0; break }
                    catch (e: HttpError) { if (e.code != 404) throw e; last = e }
                }
                g = decode(run, field, fh, res ?: throw (last ?: HttpError(404))); fb = f
            }
            synchronized(this) { if (gen == myGen) { grids = g; gridsFallback = fb; gridsAt = now } }
        }
        val gg = g!!
        synchronized(this) { last?.let { o -> if (o.runMs == gg.runMs && o.field == field && o.fh == gg.fh && o.fallback == fb && lastPlace == place) return o } }
        val img = gg.f?.let { Windy.image(field, it, lat, lon) }
        val out = Out(gg.runMs, fb, field, null, img, gg.missing, gg.u, gg.v, lat to lon, gg.fh, gg.gust)
        synchronized(this) { if (gen == myGen) { last = out; lastPlace = place } }
        return out
    }
    private fun decode(run: Long, field: Windy.Field, fh: Int, res: IdxFetcher.Result): Grids {
        val u = res.fields[Windy.WIND[0]]?.let { Grib2.decode(it) } ?: throw Grib2.Malformed("HRRR run has no 10 m wind")
        val v = res.fields[Windy.WIND[1]]?.let { Grib2.decode(it) } ?: throw Grib2.Malformed("HRRR run has no 10 m wind")
        val f = field.wants.firstOrNull()?.let { w -> res.fields[w]?.let { Grib2.decode(it) } }
        val gust = res.fields[Windy.GUST]?.let { Grib2.decode(it) }
        return Grids(run, field, u, v, f, res.missing.filter { it != Windy.GUST }, fh, gust)   // gust is optional (readout: "n/a")
    }
    /** v0.7.0: messages held in [store] for (run, fh) are used as they are; only the others are fetched (one .idx + ranges,
     *  inside the budget). r1 (Claude #2): each message is stored the moment its range arrives, so a budget refusal
     *  part-way through an hour keeps what was already paid for (the next try fetches only the rest). The gust is
     *  optional and fetched last: refused → "gust n/a" for now, nothing stored, asked again with a later load; absent
     *  from the inventory → stored as an empty blob so it is not asked again. A missing required message is never stored. */
    private suspend fun fetchStored(fetcher: IdxFetcher, run: Long, fh: Int, wants: List<GribIdx.Want>): IdxFetcher.Result {
        val url = NoaaModels.url(NoaaModels.Model.HRRR, run, fh)
        val opt = setOf(Windy.GUST)
        val st = store ?: return fetcher.fetch(url, wants, opt)
        fun key(w: GribIdx.Want) = "$url|${w.variable}|${w.level}"
        val held = HashMap<GribIdx.Want, ByteArray>()
        for (w in wants.distinct()) kotlinx.coroutines.withContext(io) { st.get(key(w)) }?.let { held[w] = it }
        val need = wants.distinct().filter { it !in held }
        // r2 (Claude r1 review #3): when only optional messages (the gust) are missing and the budget refuses even the
        // inventory, the saved hour is shown with "gust n/a" instead of failing (asked again on a later load).
        val fresh = if (need.isEmpty()) null else try {
            fetcher.fetch(url, need, opt) { w, b -> kotlinx.coroutines.withContext(io) { st.put(key(w), b) } }
        } catch (e: NetBudget.Denied) { if (!opt.containsAll(need)) throw e; IdxFetcher.Result("", emptyMap(), need, need) }
        if (fresh != null && Windy.GUST in need && Windy.GUST in fresh.missing && Windy.GUST !in fresh.refused)
            kotlinx.coroutines.withContext(io) { st.put(key(Windy.GUST), ByteArray(0)) }
        val all = LinkedHashMap<GribIdx.Want, ByteArray>()
        for (w in wants.distinct()) (fresh?.fields?.get(w) ?: held[w]?.takeIf { it.isNotEmpty() })?.let { all[w] = it }
        return IdxFetcher.Result(fresh?.run ?: "", all, wants.distinct().filter { it !in all }, fresh?.refused.orEmpty())
    }
    companion object { const val RETRY_MS = 15 * 60_000L
    }
}
