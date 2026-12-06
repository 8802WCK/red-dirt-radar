package com.william.radar.nativeapp

import kotlin.math.*

/** NWS Level III graphic products: 58 STI (storm tracks), 61 TVS, 141 MD (mesocyclones). Public NOAA data via
 *  tgftp (SL.us008001/DF.of/DC.radar/DS.<58sti|61tvs|141md>/SI.<icao>/sn.last) or the unidata-nexrad-level3 bucket.
 *  Positions are in the product's i/j grid (¼ km east/north of the radar) → converted with the WGS-84 geodesic. */
object L3 {
    const val STI = 58; const val TVS = 61; const val MD = 141
    fun url(code: Int, icao: String) = "https://tgftp.nws.noaa.gov/SL.us008001/DF.of/DC.radar/DS.${when (code) { STI -> "58sti"; TVS -> "61tvs"; else -> "141md" }}/SI.${icao.lowercase()}/sn.last"

    data class Pt(val x: Double, val y: Double)   // km east / north of the radar
    class Track(val id: String, val pos: Pt, val past: List<Pt>, val fc: List<Pt>,
                /** tabular: movement FROM deg / kt (null = NEW cell), forecast error / mean error (nm). */
                var dirFrom: Int? = null, var kt: Int? = null, var errNm: Double? = null,
                /** v0.3.4: SCIT cell max reflectivity (dBZ) and its height (kft), from the product's "DBZM HGT" table rows. */
                var dbz: Int? = null, var dbzHgtKft: Double? = null)
    /** kind: "TVS", "ETVS", "MDA" (strength rank ≥ 5, low-level), "MDA elev", "MDA weak", "Meso". */
    class Feature(val kind: String, val pos: Pt, val radiusKm: Double, val label: String, var stormId: String? = null,
                  val past: List<Pt> = emptyList(), val fc: List<Pt> = emptyList(), var sr: String? = null)
    class Product(val code: Int, val lat: Double, val lon: Double, val volTimeMs: Long, val genTimeMs: Long,
                  val tracks: List<Track>, val features: List<Feature>, val tab: List<String>) {
        fun ll(p: Pt): Pair<Double, Double> = L2.Geo.forward(lat, lon, Math.toDegrees(atan2(p.x, p.y)).let { if (it < 0) it + 360 else it }, hypot(p.x, p.y) * 1000)
    }

    private class B(val b: ByteArray) {
        fun u8(o: Int) = b[o].toInt() and 0xff
        fun i16(o: Int) = (b[o].toInt() shl 8) or (b[o + 1].toInt() and 0xff)
        fun u16(o: Int) = i16(o) and 0xffff
        fun i32(o: Int) = (i16(o) shl 16) or u16(o + 2)
        fun str(o: Int, n: Int) = String(b, o, n, Charsets.ISO_8859_1)
    }

    /** Start of the NEXRAD message header: skips the WMO/AWIPS text header (tgftp files have 30 bytes, e.g. "SDUS54 KOUN …\r\r\nNSTTLX\r\r\n"). */
    fun headerStart(b: ByteArray): Int {
        if (b.size > 2 && b[0].toInt() == 0) return 0
        var crlf = 0; var i = 0
        while (i + 2 < min(b.size, 200)) { if (b[i] == '\r'.code.toByte() && b[i + 1] == '\r'.code.toByte() && b[i + 2] == '\n'.code.toByte()) { crlf++; i += 3; if (crlf == 2) return i; continue }; i++ }
        throw IllegalArgumentException("no Level III header")
    }
    private fun julian(d: Int, sec: Long) = (d - 1).toLong() * 86_400_000L + sec * 1000L

    fun decode(bytes: ByteArray): Product {
        val b = B(bytes); val o = headerStart(bytes)
        require(bytes.size >= o + 120) { "Level III file too short (${bytes.size} bytes)" }
        val code = b.i16(o); val p = o + 18
        require(b.i16(p) == -1) { "bad product description block" }
        val lat = b.i32(p + 2) / 1000.0; val lon = b.i32(p + 6) / 1000.0
        require(b.i16(p + 12) == code) { "product code mismatch" }
        val vol = julian(b.u16(p + 22), b.i32(p + 24).toLong() and 0xffffffffL)
        val gen = julian(b.u16(p + 28), b.i32(p + 30).toLong() and 0xffffffffL)
        val sym = b.i32(p + 90); val tabOff = b.i32(p + 98)
        val tracks = ArrayList<Track>(); val feats = ArrayList<Feature>()
        if (sym > 0) symbology(b, o + sym * 2, code, tracks, feats)
        val tab = if (tabOff > 0) runCatching { tabular(b, o + tabOff * 2) }.getOrDefault(emptyList()) else emptyList()
        if (code == STI) { applyStiTab(tracks, tab); applyStiDbz(bytes, tracks) }
        if (code == MD) applyMdTab(feats, tab)
        return Product(code, lat, lon, vol, gen, tracks, feats, tab)
    }

    private fun pt(b: B, at: Int) = Pt(b.i16(at) / 4.0, b.i16(at + 2) / 4.0)

    /** Nested packets inside 23/24 (past / forecast): positions from special-symbol (2) points, linked vectors (6) as fallback. */
    private fun nestedPts(b: B, from: Int, to: Int): List<Pt> {
        val pts = ArrayList<Pt>(); val vec = ArrayList<Pt>(); var q = from
        while (q + 4 <= to) { val c = b.i16(q); val l = b.u16(q + 2); val d = q + 4
            if (d + l > to) break
            when (c) { 2 -> pts += pt(b, d); 6 -> { var k = d; while (k + 4 <= d + l) { vec += pt(b, k); k += 4 } } }
            q = d + l }
        return if (pts.isNotEmpty()) pts else vec.drop(1)
    }

    private fun symbology(b: B, s: Int, code: Int, tracks: MutableList<Track>, feats: MutableList<Feature>) {
        require(b.i16(s) == -1 && b.i16(s + 2) == 1) { "bad symbology block" }
        val nl = b.i16(s + 8); var p = s + 10
        repeat(nl) {
            require(b.i16(p) == -1) { "bad layer divider" }
            val end = p + 6 + b.i32(p + 2); var q = p + 6
            require(end <= b.b.size) { "layer overruns the file" }
            var lastPos: Pt? = null; var cur: Track? = null; var curF: Feature? = null
            var past: List<Pt> = emptyList(); var pendTvs = ArrayList<Feature>()
            while (q + 4 <= end) {
                val c = b.i16(q); val l = b.u16(q + 2); val d = q + 4
                if (d + l > end) break
                when (c) {
                    2 -> lastPos = pt(b, d)
                    15 -> { val id = b.str(d + 4, 2).trim(); val pos = pt(b, d)
                        if (code == STI) { cur = Track(id, lastPos ?: pos, emptyList(), emptyList()); tracks += cur!! }
                        else pendTvs.forEach { if (it.stormId == null) it.stormId = id }
                        pendTvs.clear() }
                    23 -> { past = nestedPts(b, d, d + l)
                        cur?.let { tracks[tracks.size - 1] = Track(it.id, it.pos, past, it.fc).also { t -> cur = t } }
                        curF?.let { f -> feats[feats.size - 1] = Feature(f.kind, f.pos, f.radiusKm, f.label, f.stormId, past, f.fc).also { curF = it } } }
                    24 -> { val fc = nestedPts(b, d, d + l)
                        cur?.let { tracks[tracks.size - 1] = Track(it.id, it.pos, it.past, fc).also { t -> cur = t } }
                        curF?.let { f -> feats[feats.size - 1] = Feature(f.kind, f.pos, f.radiusKm, f.label, f.stormId, f.past, fc).also { curF = it } } }
                    12, 26 -> { var k = d; while (k + 4 <= d + l) { val f = Feature(if (c == 12) "TVS" else "ETVS", pt(b, k), 0.0, ""); feats += f; pendTvs += f; k += 4 } }
                    20 -> { var k = d; while (k + 8 <= d + l) {
                        val kind = when (b.i16(k + 4)) { 1, 3 -> "Meso"; 5, 7 -> "TVS"; 6, 8 -> "ETVS"; 9 -> "MDA"; 10 -> "MDA elev"; 11 -> "MDA weak"; else -> "?" }
                        val f = Feature(kind, pt(b, k), b.i16(k + 6) / 4.0, ""); feats += f; curF = f; k += 8 } }
                    8 -> { val txt = b.str(d + 6, l - 6).trim()
                        val f = curF; if (f != null && f.label.isEmpty()) feats[feats.size - 1] = Feature(f.kind, f.pos, f.radiusKm, txt, f.stormId, f.past, f.fc).also { curF = it } }
                }
                q = d + l
            }
            p = end
        }
    }

    private fun tabular(b: B, t: Int): List<String> {
        require(b.i16(t) == -1 && b.i16(t + 2) == 3) { "bad tabular block" }
        var q = t + 8 + 120
        require(b.i16(q) == -1) { "bad tabular divider" }
        val np = b.i16(q + 2); q += 4; val lines = ArrayList<String>()
        repeat(np) { while (q + 2 <= b.b.size) { val n = b.i16(q); q += 2; if (n == -1) break; if (n < 0 || q + n > b.b.size) return lines; lines += b.str(q, n); q += n } }
        return lines
    }
    private val STI_ROW = Regex("^\\s+([A-Z][0-9])\\s+\\d+/\\s*\\d+\\s+(NEW|(\\d+)/\\s*(\\d+)).*?(\\d+\\.\\d)/\\s*\\d+\\.\\d\\s*$")
    private fun applyStiTab(tracks: List<Track>, tab: List<String>) {
        val m = tab.mapNotNull { STI_ROW.find(it) }.associateBy { it.groupValues[1] }
        for (t in tracks) m[t.id]?.let { r -> if (r.groupValues[2] != "NEW") { t.dirFrom = r.groupValues[3].toInt(); t.kt = r.groupValues[4].toInt() }; t.errNm = r.groupValues[5].toDouble() }
    }
    /** The STI graphic attribute table pages: rows " STORM ID  L0  L1 …" … " DBZM HGT   61  4.6   57  4.9 …", one column
     *  per cell. Read straight from the product text (the rows are plain ASCII text packets). */
    fun applyStiDbz(bytes: ByteArray, tracks: List<Track>) {
        val s = String(bytes, Charsets.ISO_8859_1)
        val idRe = Regex("STORM ID((?:\\s+[A-Z][0-9])+)"); val dbzRe = Regex("DBZM HGT((?:\\s+\\d+\\s+\\d+\\.\\d)+)")
        val byId = tracks.associateBy { it.id }
        val ids = idRe.findAll(s).toList()
        ids.forEachIndexed { i, m ->
            val end = ids.getOrNull(i + 1)?.range?.first ?: s.length
            val row = dbzRe.find(s.substring(m.range.last + 1, end)) ?: return@forEachIndexed
            val cols = m.groupValues[1].trim().split(Regex("\\s+"))
            val vals = Regex("(\\d+)\\s+(\\d+\\.\\d)").findAll(row.groupValues[1]).map { it.groupValues[1].toInt() to it.groupValues[2].toDouble() }.toList()
            cols.zip(vals).forEach { (id, v) -> byId[id]?.let { it.dbz = v.first; it.dbzHgtKft = v.second } }
        }
    }
    private val MD_ROW = Regex("^\\s*(\\d+)\\s+\\d+/\\s*\\d+\\s+(\\d+L?)\\s+([A-Z0-9]{2})\\s")
    private fun applyMdTab(feats: List<Feature>, tab: List<String>) {
        val m = tab.mapNotNull { MD_ROW.find(it) }.associateBy { it.groupValues[1] }
        for (f in feats) m[f.label.trim()]?.let { f.sr = it.groupValues[2]; f.stormId = it.groupValues[3] }
    }

    // ---------- map layers ----------
    private fun c(ll: Pair<Double, Double>) = "[%.5f,%.5f]".format(java.util.Locale.US, ll.second, ll.first)
    private fun feat(geom: String, props: String) = "{\"type\":\"Feature\",\"geometry\":$geom,\"properties\":{$props}}"
    /** Minutes between past STI positions: from the spacing of the past points and the cell speed when known
     *  (a 45-kt cell 3.4 nm apart = 4.5 min), else NEXRAD's typical 4.5 min. */
    fun pastStepMin(t: Track): Double {
        val kt = t.kt ?: return 4.5; if (kt < 5 || t.past.isEmpty()) return 4.5
        val d = (listOf(t.pos) + t.past).zipWithNext { a, b -> hypot(a.x - b.x, a.y - b.y) }.average() / 1.852
        return (d / kt * 60).coerceIn(1.0, 12.0)
    }
    /** GeoJSON for the map (kinds: past, fc, tick, cell, tvs, etvs, mda, mdaelev). Every track feature carries
     *  sig = 1 when the cell is in `sig` (null = all cells significant), so the map styles significant cells fully and
     *  the rest as a dot (Logic.Tracks). v0.3.4: forecast only to 45 min with small perpendicular ticks at 15/30/45 min,
     *  past track only the last `pastMin` minutes, no per-point dots. `fcOk` = false hides forecast tracks (stale product). */
    fun geojson(sti: Product?, tvs: Product?, md: Product?, fcOk: Boolean, sig: Set<String>? = null, pastMin: Double = 30.0): String {
        val f = ArrayList<String>()
        sti?.tracks?.forEach { t ->
            val cur = sti.ll(t.pos); val sg = if (sig == null || t.id in sig) 1 else 0
            val keepPast = minOf(t.past.size, max(1, (pastMin / pastStepMin(t)).roundToInt()))
            val past = t.past.take(keepPast)
            if (past.isNotEmpty()) f += feat("{\"type\":\"LineString\",\"coordinates\":[${(listOf(t.pos) + past).joinToString(",") { c(sti.ll(it)) }}]}", "\"kind\":\"past\",\"id\":\"${t.id}\",\"sig\":$sg")
            val fc = t.fc.take(3)
            if (fcOk && fc.isNotEmpty()) {
                f += feat("{\"type\":\"LineString\",\"coordinates\":[${(listOf(t.pos) + fc).joinToString(",") { c(sti.ll(it)) }}]}", "\"kind\":\"fc\",\"id\":\"${t.id}\",\"sig\":$sg")
                var prev = t.pos
                fc.forEachIndexed { k, p ->
                    val dx = p.x - prev.x; val dy = p.y - prev.y; val len = hypot(dx, dy)
                    if (len > 0.05) {
                        val h = (0.12 * len).coerceIn(1.0, 2.5); val nx = -dy / len * h; val ny = dx / len * h
                        f += feat("{\"type\":\"LineString\",\"coordinates\":[${c(sti.ll(Pt(p.x + nx, p.y + ny)))},${c(sti.ll(Pt(p.x - nx, p.y - ny)))}]}",
                            "\"kind\":\"tick\",\"min\":${(k + 1) * 15},\"sig\":$sg")
                    }
                    prev = p
                }
            }
            f += feat("{\"type\":\"Point\",\"coordinates\":${c(cur)}}", "\"kind\":\"cell\",\"id\":\"${t.id}\",\"sig\":$sg")
        }
        tvs?.features?.forEach { x -> f += feat("{\"type\":\"Point\",\"coordinates\":${c(tvs.ll(x.pos))}}", "\"kind\":\"${if (x.kind == "TVS") "tvs" else "etvs"}\"") }
        md?.features?.filter { it.kind == "MDA" || it.kind == "MDA elev" || it.kind == "Meso" }?.forEach { x ->
            val ring = (0..36).joinToString(",") { k -> val a = 10.0 * k; c(L2.Geo.forward(md.ll(x.pos).first, md.ll(x.pos).second, a, max(x.radiusKm, 1.0) * 1000)) }
            f += feat("{\"type\":\"LineString\",\"coordinates\":[$ring]}", "\"kind\":\"${if (x.kind == "MDA elev") "mdaelev" else "mda"}\"") }
        return "{\"type\":\"FeatureCollection\",\"features\":[${f.joinToString(",")}]}"
    }
}
