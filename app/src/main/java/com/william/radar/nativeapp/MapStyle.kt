package com.william.radar.nativeapp

/** v0.3.6 (review: "replace source-regex tests"): the alert and storm layer styles as plain data. RadarMap builds its
 *  MapLibre layers from these lists, and the unit tests check the lists, not the Kotlin source text. */
object MapStyle {
    const val WHITE = "#ffffff"; const val BLACK = "#000000"; const val MESO = "#ffe600"; const val ME = "#2a7fff"
    const val TVS = "#ff0000"; const val ETVS = "#ff9600"

    /** When a storm layer is visible, from the track mode (Logic.Tracks) and the "Past tracks" switch. */
    enum class Vis { TRACKS, TRACKS_PAST, ALL, ALL_PAST;
        fun on(mode: Int, past: Boolean) = when (this) {
            TRACKS -> mode != Logic.Tracks.OFF; TRACKS_PAST -> mode != Logic.Tracks.OFF && past
            ALL -> mode == Logic.Tracks.ALL; ALL_PAST -> mode == Logic.Tracks.ALL && past } }
    /** sig: 1 = significant cells only, 0 = the others only, null = any. */
    data class StormLine(val id: String, val kinds: List<String>, val sig: Int?, val width: Float, val opacity: Float,
                         val color: String = WHITE, val minZoom: Float = 0f, val vis: Vis = Vis.TRACKS)
    data class StormCircle(val id: String, val kinds: List<String>, val sig: Int?, val radius: Float, val color: String, val opacity: Float = 1f,
                           val stroke: String? = null, val strokeWidth: Float = 0f, val strokeOpacity: Float = 1f, val minZoom: Float = 0f,
                           val colorByKind: Map<String, String> = emptyMap(), val vis: Vis = Vis.TRACKS)
    data class StormLabel(val id: String, val sig: Int, val minZoom: Float, val vis: Vis)

    /** Bottom → top. v0.3.4/0.3.5 RadarScope-like minimal look: one thin white forecast line with 15/30/45-min ticks for the
     *  significant cells, a faint dark casing; "All" adds a faint 1 dp line for the other cells, only zoomed in. */
    val STORM_LINES = listOf(
        StormLine("storm_past", listOf("past"), 1, 1.25f, 0.45f, vis = Vis.TRACKS_PAST),
        StormLine("storm_casing", listOf("fc"), 1, 3.5f, 0.28f, BLACK),
        StormLine("storm_fc", listOf("fc"), 1, 1.75f, 0.9f),
        StormLine("storm_tick", listOf("tick"), 1, 1.75f, 0.9f),
        StormLine("storm_fc_all", listOf("fc"), 0, 1f, 0.4f, minZoom = Logic.Tracks.DETAIL_ZOOM, vis = Vis.ALL),
        StormLine("storm_past_all", listOf("past"), 0, 1f, 0.35f, minZoom = Logic.Tracks.DETAIL_ZOOM, vis = Vis.ALL_PAST),
        StormLine("storm_mda", listOf("mda", "mdaelev"), null, 2.5f, 1f, MESO))
    val STORM_CIRCLES = listOf(
        StormCircle("storm_dot", listOf("cell"), 0, 2.5f, WHITE, 0.85f, BLACK, 0.5f, 0.5f, minZoom = Logic.Tracks.DETAIL_ZOOM),
        StormCircle("storm_cell", listOf("cell"), 1, 5f, BLACK, 0.25f, WHITE, 1.75f),
        StormCircle("storm_core", listOf("cell"), 1, 1.75f, WHITE),
        StormCircle("storm_tvs", listOf("tvs", "etvs"), null, 7f, TVS, stroke = WHITE, strokeWidth = 1.5f, colorByKind = mapOf("tvs" to TVS, "etvs" to ETVS)))
    val STORM_LABELS = listOf(StormLabel("storm_id", 1, Logic.Tracks.LABEL_ZOOM, Vis.TRACKS), StormLabel("storm_id_all", 0, 10.5f, Vis.ALL))
    /** v0.3.6 (D1): every app-drawn (non-raster) layer the long-press readout queries. */
    val DATA_LAYERS get() = ALERT_LAYERS + listOf("spc_fill", "spc_line") + STORM_LINES.map { it.id } + STORM_CIRCLES.map { it.id } + STORM_LABELS.map { it.id } + listOf("me_dot")
    fun stormVisibility(mode: Int, past: Boolean): Map<String, Boolean> =
        (STORM_LINES.map { it.id to it.vis } + STORM_CIRCLES.map { it.id to it.vis } + STORM_LABELS.map { it.id to it.vis }).associate { (id, v) -> id to v.on(mode, past) }

    /** NWS alert polygons, styled by class (v0.3.6, spec F9). `cls` is written by Alerts.collection:
     *    2 = ends with "Warning": 3 dp, opacity 1.0, fill 0 (kept for taps)
     *    1 = ends with "Watch" or "Advisory": 1.5 dp, 0.9, fill 0.06
     *    0 = statements and everything else: 1 dp, 0.5, no fill (Special Weather Statement wedges looked like track cones)
     *  Refinement for watches (William, Nov 2 3:59 PM CT screenshot): one dissolved outline per watch instead of a bold
     *  outline per county, 1 dp, 0.55, no fill, under advisories and warnings, own Layers switch. All alert layers sort
     *  by "z" (Logic.alertZ, higher on top). A fill layer with opacity 0 is still hit by a tap (the alert sheet). */
    enum class Which { STMT, WATCH, ADVISORY, WARN }
    data class AlertStyle(val which: Which, val cls: Int, val lineWidth: Float, val lineOpacity: Float, val fillOpacity: Float)
    val ALERTS = listOf(AlertStyle(Which.STMT, 0, 1f, 0.5f, 0f), AlertStyle(Which.WATCH, 1, 1f, 0.55f, 0f),
        AlertStyle(Which.ADVISORY, 1, 1.5f, 0.9f, 0.06f), AlertStyle(Which.WARN, 2, 3f, 1f, 0f))
    const val SORT_KEY = "z"
    fun cls(event: String): Int = when { event.endsWith("Warning") -> 2; event.endsWith("Watch") || event.endsWith("Advisory") -> 1; else -> 0 }
    fun which(event: String): Which = when (cls(event)) { 2 -> Which.WARN; 1 -> if (event.endsWith("Watch")) Which.WATCH else Which.ADVISORY; else -> Which.STMT }
    fun alertFor(event: String): AlertStyle = ALERTS.first { it.which == which(event) }
    fun style(w: Which) = ALERTS.first { it.which == w }
    /** Layer pairs bottom → top: class 0 (Layers "Statements & other"), watches (Layers "Watches"), advisories + warnings
     *  (Layers "NWS warnings & advisories"). */
    const val STMT_FILL = "alerts_stmt_fill"; const val STMT_LINE = "alerts_stmt_line"; const val WATCH_FILL = "alerts_watch_fill"; const val WATCH_LINE = "alerts_watch_line"; const val ALERT_FILL = "alerts_fill"; const val ALERT_LINE = "alerts_line"
    val ALERT_LAYERS = listOf(STMT_FILL, STMT_LINE, WATCH_FILL, WATCH_LINE, ALERT_FILL, ALERT_LINE)
    /** Which styles each layer pair draws (RadarMap builds its filters and switchCase from this). */
    val ALERT_PAIRS: List<Triple<String, String, List<Which>>> = listOf(Triple(STMT_FILL, STMT_LINE, listOf(Which.STMT)),
        Triple(WATCH_FILL, WATCH_LINE, listOf(Which.WATCH)), Triple(ALERT_FILL, ALERT_LINE, listOf(Which.ADVISORY, Which.WARN)))

    /** Tap readout (v0.3.6: every layer under the finger): a readable name per layer id, null = not worth listing. */
    fun layerName(id: String): String? = when {
        id == STMT_FILL || id == STMT_LINE -> "NWS statement"
        id == WATCH_FILL || id == WATCH_LINE -> "NWS watch"
        id == ALERT_FILL || id == ALERT_LINE -> "NWS alert"
        id == "spc_fill" || id == "spc_line" -> "SPC outlook"
        id == "storm_tvs" -> "TVS / ETVS"
        id == "storm_mda" -> "Mesocyclone"
        id.startsWith("storm_cell") || id == "storm_core" || id == "storm_dot" || id.startsWith("storm_id") -> "Storm cell"
        id.startsWith("storm_fc") || id == "storm_tick" || id == "storm_casing" -> "Storm forecast track"
        id.startsWith("storm_past") -> "Storm past track"
        id == "me_dot" || id == "me_halo" -> "My location"
        id.startsWith("l2_") -> "Level II"
        id == "site" -> "IEM single-site radar"
        id.startsWith("comp_") -> "IEM composite"
        else -> null }
}
