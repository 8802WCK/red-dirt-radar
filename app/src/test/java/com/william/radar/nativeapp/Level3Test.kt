package com.william.radar.nativeapp
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.*
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.*

/** Level III 58 STI / 61 TVS / 141 MD decoder: checked against MetPy (independent decoder) on archived + live files,
 *  against the products' own tabular AZ/RAN, and drawn over the matching Level II reflectivity. */
class Level3Test {
    private val ref = JSONArray(javaClass.classLoader!!.getResource("l3_metpy_ref.json")!!.readText())
    private fun pts(a: JSONArray) = (0 until a.length()).map { a.getJSONArray(it).let { p -> L3.Pt(p.getDouble(0), p.getDouble(1)) } }
    private fun near(a: L3.Pt, b: L3.Pt) = abs(a.x - b.x) < 1e-6 && abs(a.y - b.y) < 1e-6

    @Test fun matchesMetPy() {
        var files = 0; var cells = 0; var feats = 0; var skipped = 0
        for (i in 0 until ref.length()) {
            val r = ref.getJSONObject(i); val f = File(r.getString("file")); if (!f.exists()) { skipped++; continue }
            val p = L3.decode(f.readBytes()); files++
            assertEquals(f.name, r.getInt("code"), p.code); assertEquals(f.name, r.getLong("t"), p.volTimeMs)
            val rc = r.getJSONObject("cells")
            assertEquals(f.name + " cell ids", rc.keys().asSequence().toSet(), p.tracks.map { it.id }.toSet())
            for (t in p.tracks) { val c = rc.getJSONObject(t.id); cells++
                val pos = c.getJSONArray("pos"); assertTrue("${f.name} ${t.id} pos", near(t.pos, L3.Pt(pos.getDouble(0), pos.getDouble(1))))
                val past = pts(c.getJSONArray("past")); val fc = pts(c.getJSONArray("fc"))
                assertEquals("${f.name} ${t.id} past", past.size, t.past.size); past.zip(t.past).forEach { (a, b) -> assertTrue(near(a, b)) }
                assertEquals("${f.name} ${t.id} fc", fc.size, t.fc.size); fc.zip(t.fc).forEach { (a, b) -> assertTrue(near(a, b)) } }
            val rf = r.getJSONArray("feats"); val mine = p.features.toMutableList()
            for (k in 0 until rf.length()) { val x = rf.getJSONObject(k); feats++
                val kind = when (x.getString("type")) { "MDA (Elev.)" -> "MDA elev"; "MDA (Weak)" -> "MDA weak"; "Mesocyclone", "Mesocyclone (ext.)" -> "Meso"; else -> x.getString("type") }
                val m = mine.firstOrNull { it.kind == kind && near(it.pos, L3.Pt(x.getDouble("x"), x.getDouble("y"))) && abs(it.radiusKm - x.getDouble("radius")) < 1e-6 }
                assertNotNull("${f.name} feature $x", m); mine.remove(m) }
            assertTrue("${f.name} extra features ${mine.map { it.kind }}", mine.isEmpty())
        }
        println("L3 vs MetPy: $files files, $cells storm cells (pos/past/forecast), $feats TVS/MDA features identical; $skipped missing")
        assertTrue(files >= 60)
    }

    @Test fun geojsonLayers() {
        val sti = L3.decode(File("${Fix.L3}/norman/TLX_NST_2023_02_27_03_55_34").readBytes()); val md = L3.decode(File("${Fix.L3}/norman/TLX_NMD_2023_02_27_03_55_34").readBytes())
        val tvs = L3.decode(File("${Fix.L3}/tvslive/SI.kabx_sn.0223").readBytes())
        val fs = JSONObject(L3.geojson(sti, tvs, md, true)).getJSONArray("features")
        val kinds = (0 until fs.length()).map { fs.getJSONObject(it).getJSONObject("properties").getString("kind") }.groupingBy { it }.eachCount()
        println("L3 geojson kinds $kinds")
        assertEquals(sti.tracks.size, kinds["cell"]); assertEquals(sti.tracks.count { it.fc.isNotEmpty() }, kinds["fc"]); assertEquals(1, kinds["tvs"])
        assertEquals(md.features.count { it.kind == "MDA" || it.kind == "MDA elev" || it.kind == "Meso" }, (kinds["mda"] ?: 0) + (kinds["mdaelev"] ?: 0))
        // first cell: its GeoJSON point is the geodesic position of the product's (x, y)
        val c0 = (0 until fs.length()).map { fs.getJSONObject(it) }.first { it.getJSONObject("properties").getString("kind") == "cell" }
        val xy = c0.getJSONObject("geometry").getJSONArray("coordinates"); val t = sti.tracks.first { it.id == c0.getJSONObject("properties").getString("id") }
        val (la, lo) = sti.ll(t.pos); assertEquals(la, xy.getDouble(1), 1e-5); assertEquals(lo, xy.getDouble(0), 1e-5)
        assertEquals(0, JSONObject(L3.geojson(null, null, null, true)).getJSONArray("features").length())
    }

    @Test fun positionsMatchTabularAzRan() {
        var n = 0; var worstAz = 0.0; var worstNm = 0.0
        val row = Regex("^\\s+([A-Z][0-9])\\s+(\\d+)/\\s*(\\d+)\\s")
        for (f in File("${Fix.L3}/norman").listFiles()!!.filter { it.name.contains("_NST_") } + File("${Fix.L3}/c2024").listFiles()!!.filter { it.name.contains("_NST_") }) {
            val p = L3.decode(f.readBytes()); val tab = p.tab.mapNotNull { row.find(it) }.associateBy { it.groupValues[1] }
            for (t in p.tracks) { val r = tab[t.id] ?: continue; n++
                var az = Math.toDegrees(atan2(t.pos.x, t.pos.y)); if (az < 0) az += 360
                val nm = hypot(t.pos.x, t.pos.y) / 1.852
                var da = abs(az - r.groupValues[2].toDouble()); if (da > 180) da = 360 - da
                if (nm > 10) worstAz = max(worstAz, da); worstNm = max(worstNm, abs(nm - r.groupValues[3].toDouble())) }
        }
        println("L3 STI graphic vs tabular AZ/RAN: $n cells, worst |Δaz| %.2f° (beyond 10 nm), worst |Δrange| %.2f nm (tab is rounded to 1°/1 nm)".format(worstAz, worstNm))
        assertTrue(n > 3000); assertTrue(worstAz <= 1.5); assertTrue(worstNm <= 1.0)
    }

    @Test fun liveFilesDecode() { Fix.live()   // v0.3.6: live network, opt-in (-Plive)
        // KTLX + TOKC (the app's sites) and four Florida sites that had storms at test time (non-empty live products)
        for (code in listOf(L3.STI, L3.TVS, L3.MD)) for (icao in listOf("ktlx", "tokc", "kmlb", "kamx")) {
            val (b, lm) = try { (java.net.URL(L3.url(code, icao)).openConnection() as java.net.HttpURLConnection).let { c -> c.connectTimeout = 15000; c.readTimeout = 15000
                c.inputStream.use { it.readBytes() } to c.lastModified } } catch (e: Exception) { assumeTrue("network: $e", false); return }
            val p = L3.decode(b)
            val age = (System.currentTimeMillis() - p.volTimeMs) / 1000
            val rows = p.tab.count { STI_ROW.containsMatchIn(it) }
            println("L3 live ${icao.uppercase()} $code: volume ${Logic.ct(p.volTimeMs)} ${java.time.Instant.ofEpochMilli(p.volTimeMs).atZone(java.time.ZoneId.of("America/Chicago")).toLocalDate()} (age ${age / 60} min${if (age > 1200) ", STALE" else ""}), " +
                "${p.tracks.size} tracks, ${p.features.size} TVS/MDA features" + (if (code == L3.STI) ", tab rows $rows" else ""))
            assertEquals(code, p.code)
            // decoded product generation time agrees with the server's Last-Modified (the clock we show is right)
            assertTrue("gen time vs Last-Modified ${(lm - p.genTimeMs) / 1000}s", abs(lm - p.genTimeMs) < 15 * 60_000)
            // the tabular block lists at most a page-limited subset; every listed ID must be a decoded graphic cell, same position
            if (code == L3.STI) { assertTrue(rows <= p.tracks.size)
                for (r in p.tab.mapNotNull { STI_ID.find(it) }) { val t = p.tracks.firstOrNull { it.id == r.groupValues[1] }; assertNotNull(r.value, t)
                    var az = Math.toDegrees(atan2(t!!.pos.x, t.pos.y)); if (az < 0) az += 360; var da = abs(az - r.groupValues[2].toDouble()); if (da > 180) da = 360 - da
                    assertTrue("${t.id} az", da <= 1.5 || hypot(t.pos.x, t.pos.y) < 18); assertTrue("${t.id} rng", abs(hypot(t.pos.x, t.pos.y) / 1.852 - r.groupValues[3].toDouble()) <= 1.0) } }
        }
    }
    private val STI_ID = Regex("^\\s+([A-Z][0-9])\\s+(\\d+)/\\s*(\\d+)\\s")
    private val STI_ROW = Regex("^\\s+[A-Z][0-9]\\s+\\d+/\\s*\\d+\\s")

    private fun mercY(lat: Double) = ln(tan(PI / 4 + Math.toRadians(lat) / 2))
    @Test fun overlayOnLevel2() {
        val out = File("/workspace/radar/l2-verify/v030").also { it.mkdirs() }
        val panels = ArrayList<BufferedImage>()
        for ((l2, l3) in listOf("KTLX20230227_035534_V06" to "${Fix.L3}/norman/TLX_%s_2023_02_27_03_55_34", "KTLX20240428_024012_V06" to "${Fix.L3}/c2024/TLX_%s_2024_04_28_02_40_12")) {
            val f2 = File("${Fix.L2}/l3cases/$l2"); Fix.require(f2.exists())
            val v = L2.Parser(L2Live.keepFor(0.5f)).also { it.feed(f2.readBytes()) }.vol
            // first 0.5° sweep of the volume (not the mid-volume SAILS repeat), i.e. the one the STI volume time refers to
            val c = v.cuts.values.filter { abs(it.el - 0.5f) < 0.3f && it.radials.any { r -> r.moms[L2.REF] != null } }.minBy { it.elNum }
            val sti = L3.decode(File(l3.format("NST")).readBytes()); val md = L3.decode(File(l3.format("NMD")).readBytes())
            // every STI centroid should sit on reflectivity: max REF within 5 km of the cell position
            val ai = L2.azIndex(c); var onEcho = 0
            for (t in sti.tracks) { val (la, lo) = sti.ll(t.pos); var mx = -99f
                for (dx in -5..5) for (dy in -5..5) { val q = L2.Geo.forward(la, lo, Math.toDegrees(atan2(dx.toDouble(), dy.toDouble())), hypot(dx.toDouble(), dy.toDouble()) * 1000)
                    L2.sample(c, L2.REF, v.lat, v.lon, q.first, q.second, ai)?.second?.let { if (!it.isNaN()) mx = max(mx, it) } }
                if (mx >= 30f) onEcho++ }
            println("L3 overlay $l2: ${sti.tracks.size} STI cells, $onEcho with ≥30 dBZ within 5 km; ${md.features.size} MDA features; STI vol ${Logic.ct(sti.volTimeMs)}, L2 scan ${Logic.ct(c.t1)}")
            assertTrue(onEcho >= 0.8 * sti.tracks.size)
            // picture
            val half = 170.0; val n = 900; val mo = c.radials.first { it.moms[L2.REF] != null }.moms[L2.REF]!!
            val kmLon = L2.KM_LAT * cos(Math.toRadians(v.lat))
            val t = L2.Tile(v.lat + half / L2.KM_LAT, v.lat - half / L2.KM_LAT, v.lon - half / kmLon, v.lon + half / kmLon, n, n)
            L2.render(t, c, L2.REF, v.lat, v.lon, L2.lut(L2.REF, mo), ai)
            val img = BufferedImage(n, n, BufferedImage.TYPE_INT_RGB); val g = img.createGraphics(); g.color = Color(5, 7, 10); g.fillRect(0, 0, n, n)
            g.drawImage(BufferedImage(n, n, BufferedImage.TYPE_INT_ARGB).also { it.setRGB(0, 0, n, n, t.px, 0, n) }, 0, 0, null)
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            fun xy(ll: Pair<Double, Double>) = ((ll.second - t.west) / (t.east - t.west) * n).toInt() to ((mercY(t.north) - mercY(ll.first)) / (mercY(t.north) - mercY(t.south)) * n).toInt()
            g.font = g.font.deriveFont(Font.BOLD, 12f)
            for (tr in sti.tracks) {
                val cur = xy(sti.ll(tr.pos))
                g.stroke = BasicStroke(2f); g.color = Color(255, 255, 255, 200)
                (listOf(tr.pos) + tr.past).map { xy(sti.ll(it)) }.zipWithNext().forEach { (a, b) -> g.drawLine(a.first, a.second, b.first, b.second) }
                tr.past.forEach { val p = xy(sti.ll(it)); g.fillOval(p.first - 2, p.second - 2, 4, 4) }
                g.color = Color(80, 200, 255); g.stroke = BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, floatArrayOf(6f, 5f), 0f)
                (listOf(tr.pos) + tr.fc).map { xy(sti.ll(it)) }.zipWithNext().forEach { (a, b) -> g.drawLine(a.first, a.second, b.first, b.second) }
                tr.fc.forEach { val p = xy(sti.ll(it)); g.drawLine(p.first - 3, p.second, p.first + 3, p.second); g.drawLine(p.first, p.second - 3, p.first, p.second + 3) }
                g.stroke = BasicStroke(2f); g.color = Color.WHITE; g.drawOval(cur.first - 5, cur.second - 5, 10, 10); g.drawString(tr.id, cur.first + 7, cur.second - 5)
            }
            for (x in md.features.filter { it.kind == "MDA" || it.kind == "MDA elev" }) { val p = xy(md.ll(x.pos)); val r = max(4, (max(x.radiusKm, 1.0) * 1000 / (2 * half * 1000 / n)).toInt() + 4)
                g.color = Color(255, 230, 0); g.stroke = BasicStroke(2.5f); g.drawOval(p.first - r, p.second - r, 2 * r, 2 * r) }
            for ((nm, ll) in listOf("Yukon" to (35.5067 to -97.7625), "Norman" to (35.2226 to -97.4395), "KTLX" to (35.3331 to -97.2778))) { val p = xy(ll); g.color = Color(255, 120, 255); g.fillOval(p.first - 4, p.second - 4, 8, 8); g.drawString(nm, p.first + 6, p.second + 14) }
            g.color = Color(0, 0, 0, 190); g.fillRect(0, 0, n, 50); g.color = Color.WHITE; g.font = g.font.deriveFont(14f)
            g.drawString("KTLX 0.5° REF ${Logic.ct(c.t1)} + NWS 58 STI (white = past track, blue dashed = NWS forecast 15/30/45/60 min) + 141 MD (yellow)", 8, 20)
            g.drawString("${sti.tracks.size} cells, $onEcho on ≥30 dBZ within 5 km · ${md.features.count { it.kind == "MDA" || it.kind == "MDA elev" }} mesocyclones (SR≥5) · archived public NOAA data", 8, 42)
            g.dispose(); panels += img
        }
        val o = BufferedImage(panels.size * 904, 900, BufferedImage.TYPE_INT_RGB); val g = o.createGraphics(); panels.forEachIndexed { i, p -> g.drawImage(p, i * 904, 0, null) }; g.dispose()
        ImageIO.write(o, "png", File(out, "storm_tracks_archived.png")); println("wrote storm_tracks_archived.png")
    }
}
