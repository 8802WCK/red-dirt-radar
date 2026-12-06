package com.william.radar.nativeapp
import org.junit.Assume.assumeTrue
import org.junit.Assert.*
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.awt.*
import java.awt.image.BufferedImage
import java.io.File
import java.util.zip.GZIPInputStream
import javax.imageio.ImageIO
import kotlin.math.*

/** v0.3.0 verification images (dealias before/after, ±140 kt scale). */
class V030VerifyTest {
    private val out = File("/workspace/radar/l2-verify/v030").also { it.mkdirs() }
    private fun load(f: File) = L2.Parser(L2Live.keepFor(0.5f)).also { it.feed(GZIPInputStream(f.inputStream()).readBytes()) }.vol
    private fun mercY(lat: Double) = ln(tan(PI / 4 + Math.toRadians(lat) / 2))
    private fun crop(c: Cut, prod: Int, v: Volume, center: Pair<Double, Double>, halfKm: Double, mPerPx: Double): Pair<BufferedImage, L2.Tile> {
        val mo = c.radials.first { it.moms[L2.VEL] != null }.moms[L2.VEL]!!
        val kmLon = L2.KM_LAT * cos(Math.toRadians(center.first)); val n = (2 * halfKm * 1000 / mPerPx).roundToInt()
        val t = L2.Tile(center.first + halfKm / L2.KM_LAT, center.first - halfKm / L2.KM_LAT, center.second - halfKm / kmLon, center.second + halfKm / kmLon, n, n)
        L2.render(t, c, L2.momentOf(prod), v.lat, v.lon, L2.lut(prod, mo), L2.azIndex(c))
        val img = BufferedImage(n, n, BufferedImage.TYPE_INT_RGB); val g = img.createGraphics(); g.color = Color(5, 7, 10); g.fillRect(0, 0, n, n)
        val bi = BufferedImage(n, n, BufferedImage.TYPE_INT_ARGB); bi.setRGB(0, 0, n, n, t.px, 0, n); g.drawImage(bi, 0, 0, null); g.dispose()
        return img to t
    }
    private fun mark(img: BufferedImage, t: L2.Tile, p: Pair<Double, Double>, s: String) { val g = img.createGraphics()
        val x = ((p.second - t.west) / (t.east - t.west) * t.w).roundToInt(); val y = ((mercY(t.north) - mercY(p.first)) / (mercY(t.north) - mercY(t.south)) * t.h).roundToInt()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); g.stroke = BasicStroke(2.5f); g.color = Color.WHITE; g.drawOval(x - 12, y - 12, 24, 24)
        g.font = g.font.deriveFont(Font.BOLD, 14f); g.drawString(s, x + 15, y + 5); g.dispose() }
    private fun label(img: BufferedImage, a: String, b: String) { val g = img.createGraphics(); g.color = Color(0, 0, 0, 190); g.fillRect(0, 0, img.width, 48)
        g.color = Color.WHITE; g.font = g.font.deriveFont(15f); g.drawString(a, 8, 19); g.drawString(b, 8, 40); g.dispose() }
    private fun legend(w: Int): BufferedImage { val t = L2.TABLES[L2.VEL]; val img = BufferedImage(w, 60, BufferedImage.TYPE_INT_RGB); val g = img.createGraphics()
        g.color = Color(20, 22, 28); g.fillRect(0, 0, w, 60)
        for (x in 20 until w - 20) { val v = t.min + (t.max - t.min) * (x - 20) / (w - 40f); g.color = Color(L2.colorOf(t, v)); g.drawLine(x, 8, x, 30) }
        g.color = Color.WHITE; g.font = g.font.deriveFont(13f)
        for (k in -140..140 step 35) { val x = 20 + ((k + 140) / 280f * (w - 40)).roundToInt(); g.drawLine(x, 30, x, 36); g.drawString("$k", x - 12, 52) }
        g.drawString("kt (VEL/SRV, v0.3.0)", w / 2 + 30, 52); g.dispose(); return img }
    private fun grid(rows: List<List<BufferedImage>>, foot: BufferedImage?, name: String) {
        val w = rows[0][0].width; val h = rows[0][0].height; val cols = rows.maxOf { it.size }
        val W = cols * w + (cols - 1) * 4; val H = rows.size * (h + 4) + (foot?.height ?: 0)
        val o = BufferedImage(W, H, BufferedImage.TYPE_INT_RGB); val g = o.createGraphics(); g.color = Color(40, 40, 40); g.fillRect(0, 0, W, H)
        rows.forEachIndexed { r, row -> row.forEachIndexed { i, im -> g.drawImage(im, i * (w + 4), r * (h + 4), null) } }
        foot?.let { g.drawImage(it, 0, rows.size * (h + 4), W, it.height, null) }; g.dispose(); ImageIO.write(o, "png", File(out, name)); println("wrote $name") }
    private fun extreme(a: Array<FloatArray>, vn: Float) = a.sumOf { r -> r.count { !it.isNaN() && abs(it) > 2 * vn } }
    private fun mm(a: Array<FloatArray>) = "%d/%d kt".format((a.minOf { r -> r.filter { !it.isNaN() }.minOrNull() ?: 0f } * L2.KT).roundToInt(), (a.maxOf { r -> r.filter { !it.isNaN() }.maxOrNull() ?: 0f } * L2.KT).roundToInt())

    @Test fun dealiasBeforeAfter() {
        for ((stamp, center) in listOf("230523" to (35.4719 to -98.0645), "231434" to (35.4581 to -97.9875))) {
            val f = File("${Fix.L2}/elreno/KTLX20130531_${stamp}_V06.gz"); Fix.require(f.exists())
            val v = load(f); val c = L2.pickCut(v, 0.5f, L2.VEL)!!; val vn = c.radials.first { it.nyq > 0 }.nyq
            DA.L1 = false; DA.EXT = false; val old = DA.dealias(c) { _, _ -> }; DA.L1 = true; DA.EXT = true
            val new = L2.dealias(c)
            val cuts = listOf(Triple("raw (aliased, Nyquist ${(vn * L2.KT).roundToInt()} kt)", c, ""),
                Triple("v0.2.1 dealias", L2.deriveVel(c, false, null, old), ">2Vn gates ${extreme(old, vn)}, range ${mm(old)}"),
                Triple("v0.3.0 dealias", L2.deriveVel(c, true, null), ">2Vn gates ${extreme(new, vn)}, range ${mm(new)}"))
            val ct = Logic.ct(c.t1)
            val near = cuts.map { (nm, cc, st) -> crop(cc, L2.VEL, v, center, 20.0, 50.0).also { (im, t) -> mark(im, t, center, "NWS track"); label(im, "KTLX 0.5° VEL $nm", "$ct · $st") }.first }
            val wide = cuts.map { (nm, cc, st) -> crop(cc, L2.VEL, v, v.lat to v.lon, 160.0, 400.0).also { (im, t) -> mark(im, t, center, ""); label(im, "full sweep ±160 km · $nm", "$ct · 31 May 2013 (El Reno)") }.first }
            grid(listOf(near, wide), legend(800), "dealias_${stamp}_before_after.png")
        }
    }

    private fun cropM(c: Cut, prod: Int, v: Volume, center: Pair<Double, Double>, halfKm: Double, mPerPx: Double): BufferedImage {
        val m = L2.momentOf(prod); val mo = c.radials.first { it.moms[m] != null }.moms[m]!!
        val kmLon = L2.KM_LAT * cos(Math.toRadians(center.first)); val n = (2 * halfKm * 1000 / mPerPx).roundToInt()
        val t = L2.Tile(center.first + halfKm / L2.KM_LAT, center.first - halfKm / L2.KM_LAT, center.second - halfKm / kmLon, center.second + halfKm / kmLon, n, n)
        L2.render(t, c, m, v.lat, v.lon, L2.lut(prod, mo), L2.azIndex(c))
        val img = BufferedImage(n, n, BufferedImage.TYPE_INT_RGB); val g = img.createGraphics(); g.color = Color(5, 7, 10); g.fillRect(0, 0, n, n)
        val bi = BufferedImage(n, n, BufferedImage.TYPE_INT_ARGB); bi.setRGB(0, 0, n, n, t.px, 0, n); g.drawImage(bi, 0, 0, null)
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        fun xy(la: Double, lo: Double) = ((lo - t.west) / (t.east - t.west) * n).roundToInt() to ((mercY(t.north) - mercY(la)) / (mercY(t.north) - mercY(t.south)) * n).roundToInt()
        g.color = Color(255, 255, 255, 90); for (km in listOf(25, 50, 88, 150, 200, 300, 400)) { val r = km * 1000 / mPerPx; val (x, y) = xy(v.lat, v.lon); g.drawOval((x - r).toInt(), (y - r).toInt(), (2 * r).toInt(), (2 * r).toInt()) }
        g.font = g.font.deriveFont(Font.BOLD, 13f)
        for ((nm, ll) in listOf("Yukon" to (35.5067 to -97.7625), "OKC" to (35.4676 to -97.5164), "KTLX" to (35.3331 to -97.2778))) { val (x, y) = xy(ll.first, ll.second); g.color = Color.WHITE; g.fillOval(x - 4, y - 4, 8, 8); g.drawString(nm, x + 6, y - 6) }
        g.dispose(); return img
    }
    private fun tokcChecks(v: Volume, tag: String): Pair<Cut, Cut> {
        assertEquals("TOKC", v.icao); assertTrue(v.nyqEst)
        val ref = L2.pickCut(v, 0.5f, L2.REF)!!; val vel = L2.pickCut(v, 0.5f, L2.VEL)!!
        val ny = vel.radials.map { it.nyq }.filter { it > 0 }; val refKm = ref.radials.maxOf { it.moms[L2.REF]?.maxRange ?: 0 } / 1000; val velKm = vel.radials.maxOf { it.moms[L2.VEL]?.maxRange ?: 0 } / 1000
        val raw = Array(vel.radials.size) { i -> val mo = vel.radials[i].moms[L2.VEL]; if (mo == null) FloatArray(0) else FloatArray(mo.ng) { g -> val r = mo.raw(g); if (r < 2) Float.NaN else mo.value(r) } }
        val maxAbs = raw.maxOf { r -> r.filter { !it.isNaN() }.maxOfOrNull { abs(it) } ?: 0f }
        val beyond = raw.sumOf { r -> r.count { !it.isNaN() && abs(it) > 1.1f * ny.max() } }; val tot = raw.sumOf { r -> r.count { !it.isNaN() } }
        println("TOKC[$tag] VCP ${v.vcp} REF cut ${ref.elNum} ${"%.2f".format(ref.el)}° to $refKm km; VEL cut ${vel.elNum} ${"%.2f".format(vel.el)}° to $velKm km; " +
            "Nyq est ${"%.1f".format(ny.min())}–${"%.1f".format(ny.max())} m/s (${(ny.min() * L2.KT).roundToInt()}–${(ny.max() * L2.KT).roundToInt()} kt); max|v| ${"%.1f".format(maxAbs)} m/s; " +
            "gates >1.1·Vn: $beyond of $tot; radarUnfolded ${L2.radarUnfolded(vel)}")
        assertTrue(refKm > 300); assertTrue(velKm in 60..100)
        if (tot > 2000 && beyond > 0.005 * tot) { assertTrue(L2.radarUnfolded(vel))
            val d = L2.dealias(vel); assertTrue("dealias must leave radar-unfolded TDWR velocity untouched", d.indices.all { i -> d[i].indices.all { g -> d[i][g].isNaN() && raw[i][g].isNaN() || d[i][g] == raw[i][g] } }) }
        return ref to vel
    }

    @Test fun tokcArchivedFile() {
        val f = File("${Fix.L2}/tokc/TOKC_20261102_051547.bz2"); Fix.require(f.exists())
        val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(f.readBytes()); val v = p.vol
        val (ref, vel) = tokcChecks(v, "archived ${f.name}")
        val a = cropM(ref, L2.REF, v, v.lat to v.lon, 200.0, 500.0).also { label(it, "TOKC TDWR REF ${"%.1f".format(ref.el)}° (long-range cut, 300 m)", "scan ${Logic.ct(ref.t1)} · saved tgftp file ${f.name}") }
        val b = cropM(vel, L2.VEL, v, v.lat to v.lon, 100.0, 250.0).also { label(it, "TOKC VEL ${"%.1f".format(vel.el)}° (radar-unfolded, 88 km max)", "Nyq est. ${(vel.radials.minOf { it.nyq } * L2.KT).roundToInt()}–${(vel.radials.maxOf { it.nyq } * L2.KT).roundToInt()} kt · ${Logic.ct(vel.t1)}") }
        grid(listOf(listOf(a, b)), null, "TOKC_archived_REF_VEL.png")
    }

    @Test fun tokcLive() = runBlocking { Fix.live()   // v0.3.6: live network, opt-in (-Plive)
        val lv = L2Live("TOKC", 0.5f, { Net.bytes(it) }, { Net.get(it, "text/plain") }, { u, a, b -> Net.range(u, a, b) })
        assertTrue(lv.tdwr); assertEquals("tgftp", lv.mode)
        lv.step(); val first = lv.cur!!.keys.first(); val b1 = lv.downloaded
        kotlinx.coroutines.delay(45_000); lv.step()
        val (vv, ref) = lv.pick(L2.REF)!!; val vel = lv.pick(L2.VEL)
        val now = System.currentTimeMillis()
        println("TOKC live: cur ${lv.cur?.keys?.first()} (first ${first}), prev ${lv.prev?.keys?.first()}, downloaded ${lv.downloaded / 1000} kB (first poll ${b1 / 1000} kB); " +
            "REF scan end ${Logic.ct(ref.t1)} age ${(now - ref.t1) / 1000} s, doneAt ${vv.doneAt[ref.elNum]?.let { if (it < 0) "already complete" else "latency ${(it - ref.t1) / 1000} s" }}")
        assertTrue("TOKC newest sweep older than 15 min", now - ref.t1 < 15 * 60_000)
        val (rr, ve) = tokcChecks(vv.vol, "live")
        lv.backfill(4); val fr = lv.frames(L2.REF)
        println("TOKC loop frames ${fr.size}: " + fr.joinToString { Logic.ct(it.third.t1) } + " · loop ${lv.histBytes / 1000} kB")
        assertTrue(fr.size >= 3); assertTrue(fr.zipWithNext().all { (a, b) -> b.third.t1 > a.third.t1 })
        val lat = { c: Cut -> listOfNotNull(lv.cur, lv.prev).firstOrNull { it.vol === vv.vol }?.doneAt?.get(c.elNum)?.takeIf { it > 0 }?.let { "latency ${(it - c.t1) / 1000} s" } ?: "latency unknown (complete at first download)" }
        val a = cropM(rr, L2.REF, vv.vol, vv.vol.lat to vv.vol.lon, 200.0, 500.0).also { label(it, "LIVE TOKC REF ${"%.1f".format(rr.el)}° · scan ${Logic.ct(rr.t1)}", "age ${(now - rr.t1) / 60000} min at test time · ${lat(rr)}") }
        val b = cropM(ve, L2.VEL, vv.vol, vv.vol.lat to vv.vol.lon, 100.0, 250.0).also { label(it, "LIVE TOKC VEL ${"%.1f".format(ve.el)}° · ${Logic.ct(ve.t1)}", "Nyq est. ${(ve.radials.minOf { it.nyq } * L2.KT).roundToInt()}–${(ve.radials.maxOf { it.nyq } * L2.KT).roundToInt()} kt · unfolded by radar: ${L2.radarUnfolded(ve)}") }
        val loop = fr.takeLast(4).map { (_, v2, c2) -> cropM(c2, L2.REF, v2, v2.lat to v2.lon, 200.0, 500.0).also { label(it, "TOKC REF loop ${Logic.ct(c2.t1)}", "") } }
        grid(listOf(listOf(a, b), loop.take(2), loop.drop(2).take(2)).filter { it.size == 2 }, null, "TOKC_live_REF_VEL_loop.png")
    }

    /** Long (≤ 9 min) live run: poll tgftp like the app (10 s) until a sweep is seen completing, then report its
     *  scan-end → decoded latency. Run with -Dtokc.latency=1. */
    @Test fun tokcLatency() = runBlocking {
        assumeTrue("opt-in 9-minute live TOKC latency probe (run with -Dtokc.latency=1 or TOKC_LATENCY=1)", System.getProperty("tokc.latency") != null || System.getenv("TOKC_LATENCY") != null)
        val lv = L2Live("TOKC", 0.5f, { Net.bytes(it) }, { Net.get(it, "text/plain") }, { u, a, b -> Net.range(u, a, b) })
        val t0 = System.currentTimeMillis(); val seen = ArrayList<String>()
        while (System.currentTimeMillis() - t0 < 9 * 60_000) {
            lv.step()
            for (v in listOfNotNull(lv.prev, lv.cur)) for ((el, at) in v.doneAt) if (at > 0) { val c = v.vol.cuts[el] ?: continue
                val s = "${v.keys.first()} cut $el ${"%.2f".format(c.el)}° scan end ${Logic.ct(c.t1)} → decoded ${Logic.ct(at)}: latency ${(at - c.t1) / 1000} s"
                if (s !in seen) { seen += s; println("LAT $s") } }
            if (seen.count { "cut 2 " in it } >= 1 && seen.size >= 3) break
            kotlinx.coroutines.delay(10_000)
        }
        assertTrue("no sweep completed while polling", seen.isNotEmpty())
    }
}
