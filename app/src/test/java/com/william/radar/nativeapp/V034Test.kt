package com.william.radar.nativeapp

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.*

/** v0.3.4 "Red Dirt Radar": Smart storm tracks (≤ 5 significant cells), RadarScope-like minimal styling,
 *  zoom declutter, Off/Smart/All toggle, cold-start "loading k/n…" header. Real data = public NWS files saved on the box. */
class V034Test {
    private val T = Logic.Tracks
    private val l3 = File("${Fix.L3}/v034"); private val l2 = File("${Fix.L2}/v034")
    private val yLat = 35.5067; private val yLon = -97.7625
    private fun prod(name: String) = File(l3, name).also { Fix.require(name, it.exists() && it.length() > 0) }.let { L3.decode(it.readBytes()) }

    @Test fun stiDbzTable() {
        val p = prod("58sti_tokc_1925Z.bin")   // prod() requires the fixture (v0.4.4: dead null checks removed)
        val d = p.tracks.associate { it.id to it.dbz }
        println("TOKC 1:23 PM CT STI cells ${p.tracks.size}: " + p.tracks.joinToString(" ") { "${it.id}=${it.dbz}@${it.dbzHgtKft}" })
        assertEquals(15, p.tracks.size)
        assertEquals(61, d["L0"]); assertEquals(63, d["A1"]); assertEquals(38, d["Y0"]); assertEquals(55, d["D1"])
        assertTrue(p.tracks.all { it.dbz != null })
    }

    private fun cell(id: String, dbz: Int? = 45, tvs: Int = 0, meso: Int = 0, dist: Double? = 100.0, warn: String? = null) = Logic.Tracks.Cell(id, 35.0, -97.0, dbz, tvs, meso, dist, warn)

    @Test fun rankingAndCap() {
        val cs = listOf(cell("A", dbz = 70), cell("B", tvs = 2), cell("C", meso = 7), cell("D", warn = "Severe Thunderstorm Warning"),
            cell("E", warn = "Tornado Warning"), cell("F", dist = 5.0), cell("G", tvs = 1), cell("H"), cell("I", dbz = 54, dist = 60.0))
        val p = T.pick(cs); println("pick: $p")
        assertEquals(5, p.size)
        assertEquals(listOf("B", "G", "C", "E", "D"), p)                          // TVS > ETVS > meso > tornado warning > severe warning
        assertTrue("H" !in p && "I" !in p)
        assertTrue(T.score(cell("H")) == 0.0 && T.reasons(cell("I")).isEmpty())    // 54 dBZ, 37 mi away, no warning: not significant
        assertTrue(T.score(cell("x", dbz = 60)) > T.score(cell("y", dbz = 56)))
        assertTrue(T.score(cell("n", dist = 1.0)) > T.score(cell("f", dist = 39.0)))
        assertEquals(0.0, T.score(cell("w", dbz = 38, dist = 16.0)), 0.0)                // weak shower near you: no track
        assertEquals(listOf("TVS", "meso SR 6", "in Tornado Warning", "62 dBZ", "2 mi from you"), T.reasons(cell("z", 62, 2, 6, 3.0, "Tornado Warning")))
        assertEquals(listOf(T.SMART, T.ALL, T.OFF), listOf(T.next(T.OFF), T.next(T.SMART), T.next(T.ALL)))
        assertEquals(listOf("Off", "Smart", "All"), T.MODES)
    }

    private fun warnings() = File(l3, "warnings_ok_1325ct.json").also { Fix.require("warnings_ok_1325ct.json", it.exists()) }.readText()

    @Test fun realSceneSmart() {
        for ((site, t) in listOf("tokc" to "1925Z", "ktlx" to "1920Z")) {
            val s = prod("58sti_${site}_$t.bin")
            val tvs = prod("61tvs_${site}_$t.bin"); val md = prod("141md_${site}_$t.bin")
            val cs = T.cells(s, tvs, md, yLat, yLon, T.stormWarnings(warnings()))
            val p = T.pick(cs); val by = cs.associateBy { it.id }
            println("${site.uppercase()} ${Logic.ct(s.volTimeMs)}: ${cs.size} cells, TVS ${tvs.features.size}, MD ${md.features.size}, Smart → " +
                p.joinToString("; ") { "$it ${T.reasons(by.getValue(it))}" })
            assertTrue(p.size <= T.MAX_SIG && p.isNotEmpty() && p.size < cs.size)
            val minPicked = p.minOf { T.score(by.getValue(it)) }
            assertTrue(cs.filter { it.id !in p }.all { T.score(it) <= minPicked })
            val g = org.json.JSONObject(L3.geojson(s, tvs, md, true, p.toSet())).getJSONArray("features")
            val sigCells = (0 until g.length()).map { g.getJSONObject(it).getJSONObject("properties") }.filter { it.getString("kind") == "cell" && it.getInt("sig") == 1 }
            assertEquals(p.size, sigCells.size)
        }
    }

    @Test fun geojsonMinimal() {
        val s = prod("58sti_tokc_1925Z.bin")
        val g = org.json.JSONObject(L3.geojson(s, null, null, true, setOf("L0"))).getJSONArray("features")
        val fs = (0 until g.length()).map { g.getJSONObject(it) }
        fun kind(f: org.json.JSONObject) = f.getJSONObject("properties").getString("kind")
        assertTrue(fs.none { kind(it) == "pastpt" || kind(it) == "fcpt" })
        val fc = fs.filter { kind(it) == "fc" }; assertTrue(fc.isNotEmpty())
        assertTrue(fc.all { it.getJSONObject("geometry").getJSONArray("coordinates").length() <= 4 })        // now + 15/30/45 min
        val ticks = fs.filter { kind(it) == "tick" }
        assertEquals(fc.sumOf { it.getJSONObject("geometry").getJSONArray("coordinates").length() - 1 }, ticks.size)
        assertEquals(setOf(15, 30, 45), ticks.map { it.getJSONObject("properties").getInt("min") }.toSet())
        for (t in ticks) { val c = t.getJSONObject("geometry").getJSONArray("coordinates")
            val a = c.getJSONArray(0); val b = c.getJSONArray(1)
            val km = Logic.distKm(a.getDouble(1), a.getDouble(0), b.getDouble(1), b.getDouble(0)); assertTrue("tick $km km", km in 1.9..5.1) }
        val sig = fs.filter { kind(it) == "cell" }.associate { it.getJSONObject("properties").getString("id") to it.getJSONObject("properties").getInt("sig") }
        assertEquals(1, sig["L0"]); assertEquals(14, sig.values.count { it == 0 })
        // past trimmed to ~30 min
        for (t in s.tracks.filter { it.past.isNotEmpty() }) {
            val p = fs.first { kind(it) == "past" && it.getJSONObject("properties").getString("id") == t.id }.getJSONObject("geometry").getJSONArray("coordinates").length() - 1
            assertTrue(p * L3.pastStepMin(t) <= 30 * 1.5 + 0.01 || p == 1)
        }
        // stale product: no forecast lines or ticks
        val stale = org.json.JSONObject(L3.geojson(s, null, null, false)).getJSONArray("features")
        assertTrue((0 until stale.length()).none { stale.getJSONObject(it).getJSONObject("properties").getString("kind") in setOf("fc", "tick") })
    }

    @Test fun loadingAndWiring() {
        assertEquals("loading 3/10…", Logic.loadingText(3 to 10)); assertEquals("loading 10/10…", Logic.loadingText(12 to 10))
        // v0.3.6: source-text wiring checks replaced by the style data (MapStyle) RadarMap is built from
        assertEquals(3f, MapStyle.alertFor("Tornado Warning").lineWidth)                       // bold warning outlines
        assertEquals(0f, MapStyle.alertFor("Tornado Warning").fillOpacity)
        assertTrue(MapStyle.STORM_LINES.filter { it.vis == MapStyle.Vis.ALL || it.vis == MapStyle.Vis.ALL_PAST }.all { it.minZoom == Logic.Tracks.DETAIL_ZOOM })
        assertTrue((MapStyle.STORM_LINES.map { it.id } + MapStyle.STORM_CIRCLES.map { it.id }).none { it in setOf("storm_pastpt", "storm_fcpt") })
        val mf = File("src/main/AndroidManifest.xml").readText(); assertTrue(mf.contains("android:label=\"Red Dirt Radar\""))
        assertTrue(File("build.gradle").readText().contains("applicationId 'com.william.radar.nativeapp'"))
        assertTrue(Logic.about("0.3.4").startsWith("Red Dirt Radar 0.3.4") && Logic.about("x").contains("Not an official warning source"))
    }

    // ---------------- before / after renders of today's dense scene ----------------
    private val out = File("/workspace/radar/l2-verify/v034").apply { mkdirs() }
    private val DP = 2.625f                         // Pixel-class density
    private class View(val lat: Double, val lon: Double, val zoom: Double, val wDp: Int, val hDp: Int, val dp: Float) {
        val w = (wDp * dp).roundToInt(); val h = (hDp * dp).roundToInt()
        val world = 512.0 * 2.0.pow(zoom) * dp          // MapLibre: 512 dp world at zoom 0
        fun mx(lo: Double) = (lo + 180) / 360 * world
        fun my(la: Double) = (1 - ln(tan(PI / 4 + Math.toRadians(la) / 2)) / PI) / 2 * world
        val cx = mx(lon); val cy = my(lat)
        fun x(lo: Double) = (mx(lo) - cx + w / 2).toFloat(); fun y(la: Double) = (my(la) - cy + h / 2).toFloat()
        fun lonAt(px: Double) = (px - w / 2 + cx) / world * 360 - 180
        fun latAt(py: Double) = Math.toDegrees(atan(sinh(PI * (1 - 2 * (py - h / 2 + cy) / world))))
    }
    private class Scene(val radar: String, val v: Volume, val c: Cut, val sti: L3.Product, val tvs: L3.Product?, val md: L3.Product?, val warn: String?)

    private fun base(s: Scene, vw: View): Pair<BufferedImage, Graphics2D> {
        val t = L2.Tile(vw.latAt(0.0), vw.latAt(vw.h.toDouble()), vw.lonAt(0.0), vw.lonAt(vw.w.toDouble()), vw.w, vw.h)
        val mo = s.c.radials.first { it.moms[L2.REF] != null }.moms[L2.REF]!!
        L2.render(t, s.c, L2.REF, s.v.lat, s.v.lon, L2.lut(L2.REF, mo), L2.azIndex(s.c))
        val img = BufferedImage(vw.w, vw.h, BufferedImage.TYPE_INT_RGB); val g = img.createGraphics()
        g.color = Color(0x12, 0x15, 0x1b); g.fillRect(0, 0, vw.w, vw.h)
        val ri = BufferedImage(vw.w, vw.h, BufferedImage.TYPE_INT_ARGB); ri.setRGB(0, 0, vw.w, vw.h, t.px, 0, vw.w); g.drawImage(ri, 0, 0, null)
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        return img to g
    }
    private fun path(vw: View, pts: List<Pair<Double, Double>>) = Path2D.Float().apply { pts.forEachIndexed { i, (la, lo) -> if (i == 0) moveTo(vw.x(lo), vw.y(la)) else lineTo(vw.x(lo), vw.y(la)) } }
    private fun coords(a: org.json.JSONArray) = (0 until a.length()).map { a.getJSONArray(it).let { p -> p.getDouble(1) to p.getDouble(0) } }
    private fun col(hex: Int, a: Float) = Color((hex shr 16) and 255, (hex shr 8) and 255, hex and 255, (a * 255).roundToInt())
    private fun Graphics2D.stroke(wDp: Float, dp: Float, dash: FloatArray? = null) {
        stroke = if (dash == null) BasicStroke(wDp * dp, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                 else BasicStroke(wDp * dp, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 4f, dash.map { it * wDp * dp }.toFloatArray(), 0f) }
    private fun Graphics2D.circle(vw: View, la: Double, lo: Double, rDp: Float, fill: Color?, strokeC: Color?, swDp: Float) {
        val r = rDp * vw.dp; val e = Ellipse2D.Float(vw.x(lo) - r, vw.y(la) - r, 2 * r, 2 * r)
        if (fill != null) { color = fill; fill(e) }; if (strokeC != null && swDp > 0) { color = strokeC; stroke(swDp, vw.dp); draw(e) } }

    private fun warnPolys(s: Scene, vw: View, g: Graphics2D, before: Boolean) {
        val fs = runCatching { org.json.JSONObject(s.warn ?: return).getJSONArray("features") }.getOrNull() ?: return
        for (i in 0 until fs.length()) { val geo = fs.getJSONObject(i).getJSONObject("geometry")
            val ev = fs.getJSONObject(i).getJSONObject("properties").getString("event")
            val c = if (ev.startsWith("Tornado")) 0xff0000 else 0xffa500
            val rings = if (geo.getString("type") == "Polygon") listOf(geo.getJSONArray("coordinates").getJSONArray(0))
                        else (0 until geo.getJSONArray("coordinates").length()).map { geo.getJSONArray("coordinates").getJSONArray(it).getJSONArray(0) }
            for (r in rings) { val p = path(vw, coords(r)).apply { closePath() }
                if (before) { g.color = col(c, 0.22f); g.fill(p); g.color = col(c, 1f); g.stroke(2f, vw.dp); g.draw(p) }
                else { g.color = col(c, 1f); g.stroke(3f, vw.dp); g.draw(p) } }   // v0.3.4: bold outline, no fill (RadarScope)
        }
    }
    private fun me(vw: View, g: Graphics2D) { g.circle(vw, yLat, yLon, 6f, Color(0x2f, 0x80, 0xff), Color.WHITE, 2f) }

    /** v0.3.3 style: every cell, full past (white 3.5 dp + dots), 60-min blue dashed forecast + dots, black casing, 8 dp rings + labels. */
    private fun drawBefore(s: Scene, vw: View, g: Graphics2D) {
        val p = s.sti; val dp = vw.dp
        for (t in p.tracks) { val now = p.ll(t.pos); val past = listOf(now) + t.past.map { p.ll(it) }; val fc = listOf(now) + t.fc.map { p.ll(it) }
            g.color = col(0, 0.55f); if (past.size > 1) { g.stroke(6f, dp); g.draw(path(vw, past)) }; if (fc.size > 1) { g.stroke(6f, dp); g.draw(path(vw, fc)) } }
        for (t in p.tracks) { val now = p.ll(t.pos)
            if (t.past.isNotEmpty()) { g.color = Color.WHITE; g.stroke(3.5f, dp); g.draw(path(vw, listOf(now) + t.past.map { p.ll(it) })) }
            if (t.fc.isNotEmpty()) { g.color = Color(0x50, 0xc8, 0xff); g.stroke(3.5f, dp, floatArrayOf(2f, 1.2f)); g.draw(path(vw, listOf(now) + t.fc.map { p.ll(it) })) }
            t.past.forEach { val (la, lo) = p.ll(it); g.circle(vw, la, lo, 3.5f, Color.WHITE, Color.BLACK, 1f) }
            t.fc.forEach { val (la, lo) = p.ll(it); g.circle(vw, la, lo, 4f, Color(0x50, 0xc8, 0xff), Color.BLACK, 1f) } }
        mdTvs(s, vw, g, 4f, 11f)
        g.font = Font(Font.SANS_SERIF, Font.BOLD, (13 * dp).roundToInt())
        for (t in p.tracks) { val (la, lo) = p.ll(t.pos); g.circle(vw, la, lo, 8f, col(0, 0.35f), Color.WHITE, 3f)
            val fm = g.fontMetrics; val x = vw.x(lo) - fm.stringWidth(t.id) / 2f; val y = vw.y(la) - 13 * 1.3f * dp
            g.color = Color.BLACK; for (dx in -2..2) for (dy in -2..2) g.drawString(t.id, x + dx, y + dy); g.color = Color.WHITE; g.drawString(t.id, x, y) }
    }
    private fun mdTvs(s: Scene, vw: View, g: Graphics2D, mdW: Float, tvsR: Float) {
        val geo = org.json.JSONObject(L3.geojson(null, s.tvs, s.md, true)).getJSONArray("features")
        for (i in 0 until geo.length()) { val f = geo.getJSONObject(i); val k = f.getJSONObject("properties").getString("kind")
            when (k) { "mda", "mdaelev" -> { g.color = Color(0xff, 0xe6, 0); g.stroke(mdW, vw.dp); g.draw(path(vw, coords(f.getJSONObject("geometry").getJSONArray("coordinates")))) }
                "tvs", "etvs" -> { val c = f.getJSONObject("geometry").getJSONArray("coordinates")
                    g.circle(vw, c.getDouble(1), c.getDouble(0), tvsR, if (k == "tvs") Color(0xff, 0x1a, 0x1a) else Color(0xff, 0x8c, 0), Color.WHITE, 1.5f) } } }
    }
    /** v0.3.4 style, mirroring RadarMap's storm layers (widths in dp, opacities, minZoom), for mode SMART / ALL. */
    private fun drawAfter(s: Scene, vw: View, g: Graphics2D, mode: Int, past: Boolean = false): List<String> {
        val cs = T.cells(s.sti, s.tvs, s.md, yLat, yLon, T.stormWarnings(s.warn)); val pick = T.pick(cs)
        val geo = org.json.JSONObject(L3.geojson(s.sti, s.tvs, s.md, true, pick.toSet())).getJSONArray("features")
        val fs = (0 until geo.length()).map { geo.getJSONObject(it) }
        fun k(f: org.json.JSONObject) = f.getJSONObject("properties").getString("kind")
        fun sig(f: org.json.JSONObject) = f.getJSONObject("properties").optInt("sig", 1) == 1
        fun line(kind: String, sg: Boolean, w: Float, a: Float, c: Int = 0xffffff, minZ: Double = 0.0) { if (vw.zoom < minZ) return
            fs.filter { k(it) == kind && sig(it) == sg }.forEach { g.color = col(c, a); g.stroke(w, vw.dp); g.draw(path(vw, coords(it.getJSONObject("geometry").getJSONArray("coordinates")))) } }
        val all = mode == T.ALL; val z = T.DETAIL_ZOOM.toDouble()
        if (past) line("past", true, 1.25f, 0.45f)
        line("fc", true, 3.5f, 0.28f, 0); line("fc", true, 1.75f, 0.9f); line("tick", true, 1.75f, 0.9f)
        if (all) { line("fc", false, 1f, 0.4f, minZ = z); if (past) line("past", false, 1f, 0.35f, minZ = z) }
        mdTvs(s, vw, g, 2.5f, 7f)
        for (f in fs.filter { k(it) == "cell" }) { val c = f.getJSONObject("geometry").getJSONArray("coordinates"); val la = c.getDouble(1); val lo = c.getDouble(0)
            if (sig(f)) { g.circle(vw, la, lo, 5f, col(0, 0.25f), Color.WHITE, 1.75f); g.circle(vw, la, lo, 1.75f, Color.WHITE, null, 0f) }
            else if (vw.zoom >= z) g.circle(vw, la, lo, 2.5f, col(0xffffff, 0.75f), col(0, 0.5f), 0.75f) }
        if (vw.zoom >= T.LABEL_ZOOM) { g.font = Font(Font.SANS_SERIF, Font.BOLD, (11 * vw.dp).roundToInt())
            for (f in fs.filter { k(it) == "cell" && (sig(it) || (all && vw.zoom >= 10.5)) }) { val c = f.getJSONObject("geometry").getJSONArray("coordinates")
                val id = f.getJSONObject("properties").getString("id"); val x = vw.x(c.getDouble(0)) + 7 * vw.dp; val y = vw.y(c.getDouble(1)) - 5 * vw.dp
                g.color = Color.BLACK; for (dx in -1..1) for (dy in -1..1) g.drawString(id, x + dx, y + dy); g.color = Color.WHITE; g.drawString(id, x, y) } }
        return pick
    }
    private fun caption(g: Graphics2D, vw: View, top: String, bottom: List<String>) {
        val dp = vw.dp; g.color = Color(0, 0, 0, 185); g.fillRect(0, 0, vw.w, (34 * dp).roundToInt())
        g.fillRect(0, vw.h - ((10 + 15 * bottom.size) * dp).roundToInt(), vw.w, ((10 + 15 * bottom.size) * dp).roundToInt())
        g.color = Color(0xff, 0xd8, 0x4a); g.font = Font(Font.SANS_SERIF, Font.BOLD, (15 * dp).roundToInt()); g.drawString(top, 8 * dp, 23 * dp)
        g.color = Color(0xd0, 0xd8, 0xe8); g.font = Font(Font.SANS_SERIF, Font.PLAIN, (11 * dp).roundToInt())
        bottom.forEachIndexed { i, l -> g.drawString(l, 8 * dp, vw.h - (10 + 15 * (bottom.size - 1 - i) - 9) * dp - 6 * dp) }
    }

    private fun scene(radar: String, stiT: String): Scene? {
        val sti = prod("58sti_${radar.lowercase()}_$stiT.bin")
        val files = l2.listFiles { f -> f.name.startsWith(radar) }?.sortedBy { it.name } ?: return null
        var best: Pair<Volume, Cut>? = null
        for (f in files) { val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(f.readBytes())
            for (c in L2.sweepsNear(p.vol, 0.5f, L2.REF)) if (best == null || abs(c.t1 - sti.volTimeMs) < abs(best.second.t1 - sti.volTimeMs)) best = p.vol to c }
        val b = best ?: return null
        return Scene(radar, b.first, b.second, sti, prod("61tvs_${radar.lowercase()}_$stiT.bin"), prod("141md_${radar.lowercase()}_$stiT.bin"), warnings())
    }

    @Test fun beforeAfterMedia() {
        val manifest = org.json.JSONObject()
        for ((radar, t) in listOf("TOKC" to "1925Z", "KTLX" to "1925Z")) {
            val s = scene(radar, t) ?: continue
            assertTrue("REF sweep within 4 min of the STI volume", abs(s.c.t1 - s.sti.volTimeMs) < 4 * 60_000)
            val src = "public NWS: ${radar} Level II REF ${"%.1f".format(s.c.el)}° ${Logic.ct(s.c.t1)} · STI/TVS/MD ${Logic.ct(s.sti.volTimeMs)}"
            val wN = runCatching { org.json.JSONObject(s.warn!!).getJSONArray("features").length() }.getOrDefault(0)
            val vw = View(35.45, -97.62, 7.3, 412, 760, DP)
            fun save(name: String, draw: (Graphics2D) -> List<String>, top: String) {
                val (img, g) = base(s, vw); warnPolys(s, vw, g, name.contains("before")); val extra = draw(g); me(vw, g)
                caption(g, vw, top, listOf(src, "NWS warnings in effect 1:25 PM CT: $wN (api.weather.gov) · Yukon = blue dot") + extra)
                g.dispose(); ImageIO.write(img, "png", File(out, name)); println("wrote ${File(out, name)}")
            }
            val r = radar.lowercase()
            save("${r}_before_v033.png", { g -> drawBefore(s, vw, g); listOf("v0.3.3: ${s.sti.tracks.size} cells, all tracks, blue dashes, labels") }, "BEFORE v0.3.3 · $radar ${Logic.ct(s.sti.volTimeMs)}")
            var pick = emptyList<String>()
            save("${r}_after_v034_smart.png", { g -> pick = drawAfter(s, vw, g, T.SMART); listOf("v0.3.4 Tracks: Smart → ${pick.size} of ${s.sti.tracks.size} cells: ${pick.joinToString(" ")}") },
                "AFTER v0.3.4 Smart · $radar ${Logic.ct(s.sti.volTimeMs)}")
            val vz = View(35.47, -97.62, 9.0, 412, 760, DP)
            run { val (img, g) = base(s, vz); warnPolys(s, vz, g, false); drawAfter(s, vz, g, T.SMART); me(vz, g)
                caption(g, vz, "AFTER v0.3.4 Smart, zoom 9 · $radar", listOf(src, "zoom ≥ 8: other cells as small dots; ids for tracked cells from zoom 9.5"))
                g.dispose(); ImageIO.write(img, "png", File(out, "${r}_after_v034_smart_zoom9.png")) }
            run { val (img, g) = base(s, vz); warnPolys(s, vz, g, false); drawAfter(s, vz, g, T.ALL); me(vz, g)
                caption(g, vz, "AFTER v0.3.4 All, zoom 9 · $radar", listOf(src, "All: faint forecasts for every cell when zoomed in"))
                g.dispose(); ImageIO.write(img, "png", File(out, "${r}_after_v034_all_zoom9.png")) }
            // side-by-side
            val a = ImageIO.read(File(out, "${r}_before_v033.png")); val b = ImageIO.read(File(out, "${r}_after_v034_smart.png"))
            val sb = BufferedImage(a.width + b.width + 12, a.height, BufferedImage.TYPE_INT_RGB); val g = sb.createGraphics()
            g.color = Color.BLACK; g.fillRect(0, 0, sb.width, sb.height); g.drawImage(a, 0, 0, null); g.drawImage(b, a.width + 12, 0, null); g.dispose()
            ImageIO.write(sb, "png", File(out, "${r}_compare.png"))
            manifest.put(r, org.json.JSONObject().put("ref_scan_ct", Logic.ct(s.c.t1)).put("sti_ct", Logic.ct(s.sti.volTimeMs)).put("cells", s.sti.tracks.size)
                .put("smart", org.json.JSONArray(pick)).put("warnings", wN))
        }
        Fix.require(manifest.length() > 0)
        File(out, "manifest.json").writeText(manifest.toString(1))
    }
}
