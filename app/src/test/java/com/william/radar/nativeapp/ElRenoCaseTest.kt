package com.william.radar.nativeapp

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.zip.GZIPInputStream
import javax.imageio.ImageIO
import kotlin.math.*

/** Case study: El Reno, OK EF3 tornado, 31 May 2013 (KTLX archive Level II). Test-only; skipped when data is absent.
 *  Overlays: NWS OUN damage contour + per-minute tornado positions (ElRenoTornadoPath_final.kmz), OSM I-40 / US-81. */
class ElRenoCaseTest {
    private val dataDir = File("${Fix.L2}/elreno")
    private val outDir = File(System.getProperty("l2.out.elreno") ?: "/workspace/radar/l2-verify/elreno").apply { mkdirs() }
    private val CENTER = 35.488 to -97.955
    private val EL_RENO = 35.532 to -97.955
    private val YUKON = 35.5067 to -97.7625
    private val CDT = DateTimeFormatter.ofPattern("h:mm:ss a z").withZone(ZoneId.of("America/Chicago"))
    private val UTC = DateTimeFormatter.ofPattern("HH:mm:ss'Z'").withZone(ZoneId.of("UTC"))
    private fun t(ms: Long) = "${CDT.format(Instant.ofEpochMilli(ms))} (${UTC.format(Instant.ofEpochMilli(ms))})"
    private val MOTION = L2.Motion.fromDirSpeed(290.0, 20.0)   // NWS OUN event page SRM setting (estimate)

    // ---------- overlay data ----------
    class Line(val kind: Char, val name: String, val pts: List<Pair<Double, Double>>)
    private val overlay by lazy { File(dataDir, "overlay.txt").readLines().filter { it.isNotBlank() }.map { l -> val p = l.split('\t')
        Line(p[0][0], p[1], p[2].split(' ').map { s -> s.split(',').let { it[0].toDouble() to it[1].toDouble() } }) } }
    /** NWS per-minute positions: epoch ms (CDT = UTC-5) → lat/lon. */
    private val track by lazy { overlay.filter { it.kind == 'T' }.map { l -> val (h, m) = l.name.split(':').map { it.toInt() }
        Instant.parse("2013-05-31T%02d:%02d:00Z".format(h + 12 + 5, m)).toEpochMilli() to l.pts[0] }.sortedBy { it.first } }
    private fun nwsPos(ms: Long): Pair<Double, Double>? {
        val tr = track; if (ms < tr.first().first - 60_000 || ms > tr.last().first + 60_000) return null
        val j = tr.indexOfFirst { it.first >= ms }.let { if (it <= 0) 1 else it }.coerceAtMost(tr.size - 1)
        val (t0, p0) = tr[j - 1]; val (t1, p1) = tr[j]; val f = ((ms - t0).toDouble() / (t1 - t0)).coerceIn(0.0, 1.0)
        return p0.first + (p1.first - p0.first) * f to p0.second + (p1.second - p0.second) * f
    }
    private fun km(a: Pair<Double, Double>, b: Pair<Double, Double>) = hypot((a.first - b.first) * L2.KM_LAT, (a.second - b.second) * L2.KM_LAT * cos(Math.toRadians(a.first)))

    // ---------- volumes ----------
    private fun files(site: String) = dataDir.listFiles { f -> f.name.startsWith(site) && f.name.endsWith("_V06.gz") }?.sorted() ?: emptyList()
    private fun load(f: File): Volume { val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(GZIPInputStream(f.inputStream()).readBytes()); return p.vol }
    /** Time the beam swept a point (radial nearest the azimuth). */
    private fun timeAt(c: Cut, v: Volume, p: Pair<Double, Double>): Long {
        val az = (Math.toDegrees(atan2((p.second - v.lon) * cos(Math.toRadians(v.lat)), p.first - v.lat)) + 360) % 360
        return c.radials.minBy { abs(((it.az - az + 540) % 360) - 180) }.time
    }

    // ---------- rendering ----------
    private fun mercY(lat: Double) = ln(tan(PI / 4 + Math.toRadians(lat) / 2))
    inner class Img(val img: BufferedImage, val t: L2.Tile) {
        fun xy(p: Pair<Double, Double>): Pair<Int, Int> = ((p.second - t.west) / (t.east - t.west) * t.w).roundToInt() to
            ((mercY(t.north) - mercY(p.first)) / (mercY(t.north) - mercY(t.south)) * t.h).roundToInt()
    }
    private fun crop(c: Cut, m: Int, prod: Int, v: Volume, center: Pair<Double, Double> = CENTER, halfKm: Double = 22.0, mPerPx: Double = 55.0): Img {
        val mo = c.radials.first { it.moms[m] != null }.moms[m]!!
        val kmLon = L2.KM_LAT * cos(Math.toRadians(center.first)); val n = (2 * halfKm * 1000 / mPerPx).roundToInt()
        val t = L2.Tile(center.first + halfKm / L2.KM_LAT, center.first - halfKm / L2.KM_LAT, center.second - halfKm / kmLon, center.second + halfKm / kmLon, n, n)
        L2.render(t, c, m, v.lat, v.lon, L2.lut(prod, mo), L2.azIndex(c))
        val img = BufferedImage(n, n, BufferedImage.TYPE_INT_ARGB); val g = img.createGraphics()
        g.color = Color(5, 7, 10); g.fillRect(0, 0, n, n)
        val bi = BufferedImage(n, n, BufferedImage.TYPE_INT_ARGB); bi.setRGB(0, 0, n, n, t.px, 0, n); g.drawImage(bi, 0, 0, null); g.dispose()
        return Img(img, t)
    }
    /** Roads, NWS damage contour, town dots, NWS tornado position at `ms`, optional detection marker. */
    private fun decorate(im: Img, ms: Long?, det: Pair<Double, Double>? = null, contour: Boolean = true) {
        val g = im.img.createGraphics(); g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        fun poly(l: Line, c: Color, w: Float) { g.color = c; g.stroke = BasicStroke(w); val p = l.pts.map { im.xy(it) }
            for (k in 1 until p.size) g.drawLine(p[k - 1].first, p[k - 1].second, p[k].first, p[k].second) }
        overlay.filter { it.kind == 'U' }.forEach { poly(it, Color(200, 200, 200, 150), 1.5f) }
        overlay.filter { it.kind == 'I' }.forEach { poly(it, Color(255, 255, 255, 230), 2.5f) }
        if (contour) overlay.filter { it.kind == 'C' }.forEach { poly(it, Color(255, 255, 0, 170), 1.5f) }
        g.font = g.font.deriveFont(Font.BOLD, 15f)
        fun town(p: Pair<Double, Double>, s: String) { val (x, y) = im.xy(p); g.color = Color.WHITE; g.fillOval(x - 4, y - 4, 8, 8); g.color = Color.BLACK; g.drawString(s, x + 7, y - 5); g.color = Color.WHITE; g.drawString(s, x + 6, y - 6) }
        town(EL_RENO, "El Reno"); town(YUKON, "Yukon")
        // I-40 label near the west edge
        overlay.filter { it.kind == 'I' }.flatMap { it.pts }.minByOrNull { abs(it.second - (im.t.west + (im.t.east - im.t.west) * 0.06)) + abs(it.first - CENTER.first) * 0.2 }?.let {
            val (x, y) = im.xy(it); g.color = Color.WHITE; g.drawString("I-40", x, y + 18) }
        if (ms != null) nwsPos(ms)?.let { p -> val (x, y) = im.xy(p); g.stroke = BasicStroke(2.5f); g.color = Color.BLACK; g.drawOval(x - 13, y - 13, 26, 26); g.color = Color(255, 255, 255); g.drawOval(x - 12, y - 12, 24, 24) }
        if (det != null) { val (x, y) = im.xy(det); g.stroke = BasicStroke(2.5f); g.color = Color(0, 255, 255); g.drawLine(x - 16, y, x - 6, y); g.drawLine(x + 6, y, x + 16, y); g.drawLine(x, y - 16, x, y - 6); g.drawLine(x, y + 6, x, y + 16) }
        g.color = Color(255, 255, 255, 200); g.font = g.font.deriveFont(Font.PLAIN, 12f)
        g.drawString("○ NWS OUN surveyed position · yellow: NWS damage contour · I-40/US-81: OSM", 6, im.img.height - 8); g.dispose()
    }
    private fun label(img: BufferedImage, s: String, s2: String = "") { val g = img.createGraphics(); g.color = Color(0, 0, 0, 175); g.fillRect(0, 0, img.width, if (s2.isEmpty()) 28 else 50)
        g.color = Color.WHITE; g.font = g.font.deriveFont(16f); g.drawString(s, 8, 20); if (s2.isNotEmpty()) g.drawString(s2, 8, 42); g.dispose() }
    private fun grid(imgs: List<BufferedImage>, cols: Int, name: String) {
        val w = imgs[0].width; val h = imgs[0].height; val rows = (imgs.size + cols - 1) / cols
        val out = BufferedImage(cols * w + (cols - 1) * 4, rows * h + (rows - 1) * 4, BufferedImage.TYPE_INT_RGB); val g = out.createGraphics()
        g.color = Color(40, 40, 40); g.fillRect(0, 0, out.width, out.height)
        imgs.forEachIndexed { i, im -> g.drawImage(im, (i % cols) * (w + 4), (i / cols) * (h + 4), null) }; g.dispose()
        ImageIO.write(out, "png", File(outDir, name)); println("wrote ${File(outDir, name)}")
    }

    // ---------- analysis helpers (prototypes for the app) ----------
    private fun ll(v: Volume, c: Cut, i: Int, g: Int): Pair<Double, Double> { val r = c.radials[i]; val mo = r.moms[L2.VEL]!!
        val rr = (mo.first + g * mo.gs) * cos(Math.toRadians(c.el.toDouble())) / 1000.0; val a = Math.toRadians(r.az.toDouble())
        return v.lat + rr * cos(a) / L2.KM_LAT to v.lon + rr * sin(a) / (L2.KM_LAT * cos(Math.toRadians(v.lat))) }
    class Couplet(val p: Pair<Double, Double>, val dv: Float, val vin: Float, val vout: Float, val km: Double, val sepKm: Double)
    /** Cyclonic azimuthal shear: max (v[az+] − v[az−]) over pairs ≤ 2.5 km apart, same/adjacent gate, from 15 to 150 km. */
    private fun couplet(v: Volume, c: Cut, vals: Array<FloatArray>, near: Pair<Double, Double>? = null, within: Double = 1e9): Couplet? {
        val ord = c.radials.indices.sortedBy { c.radials[it].az }; val n = ord.size; var best: Couplet? = null
        for (k in 0 until n) { val i = ord[k]; val mo = c.radials[i].moms[L2.VEL] ?: continue; val a = vals[i]
            for (g in a.indices) { val v0 = a[g]; if (v0.isNaN()) continue
                val rkm = (mo.first + g * mo.gs) / 1000.0; if (rkm < 15 || rkm > 150) continue
                val maxK = max(1, (2.5 / (rkm * Math.toRadians(0.5))).toInt())
                if (near != null && km(ll(v, c, i, g), near) > within) continue
                for (d in 1..maxK) { val b = vals[ord[(k + d) % n]]
                    for (dg in -1..1) { val v1 = b.getOrNull(g + dg) ?: continue; if (v1.isNaN()) continue
                        val dv = v1 - v0; if (best == null || dv > best.dv) { val pa = ll(v, c, i, g); val pb = ll(v, c, ord[(k + d) % n], g + dg)
                            best = Couplet((pa.first + pb.first) / 2 to (pa.second + pb.second) / 2, dv, v0, v1, rkm, km(pa, pb)) } } } } }
        return best
    }
    /** Polarimetric TDS gates (Ryzhkov et al. 2005-style thresholds): CC < 0.80 with REF ≥ 40 dBZ, near a point. */
    private fun tds(v: Volume, cc: Cut, ref: Cut, near: Pair<Double, Double>, within: Double): Triple<Int, Float, Pair<Double, Double>?> {
        var n = 0; var minCc = 2f; var sx = 0.0; var sy = 0.0; val ai = L2.azIndex(ref)
        cc.radials.forEach { r -> val mo = r.moms[L2.RHO] ?: return@forEach; val a = Math.toRadians(r.az.toDouble())
            for (g in 0 until mo.ng) { val raw = mo.raw(g); if (raw < 2) continue
                val rr = (mo.first + g * mo.gs) * cos(Math.toRadians(cc.el.toDouble())) / 1000.0; if (rr > 160) break
                val p = v.lat + rr * cos(a) / L2.KM_LAT to v.lon + rr * sin(a) / (L2.KM_LAT * cos(Math.toRadians(v.lat)))
                if (abs(p.first - near.first) * L2.KM_LAT > within || km(p, near) > within) continue
                val x = mo.value(raw); val z = L2.sample(ref, L2.REF, v.lat, v.lon, p.first, p.second, ai)?.second ?: continue
                if (x < 0.80f && z >= 40f) { n++; sx += p.first; sy += p.second }; if (z >= 40f && x < minCc) minCc = x } }
        return Triple(n, minCc, if (n > 0) sx / n to sy / n else null)
    }
    private fun jumps(c: Cut, vals: Array<FloatArray>?, vn: Float): Int { var j = 0
        c.radials.forEachIndexed { i, r -> val mo = r.moms[L2.VEL] ?: return@forEachIndexed; var last = Float.NaN
            for (g in 0 until mo.ng) { val v = vals?.get(i)?.getOrNull(g) ?: mo.raw(g).let { if (it < 2) Float.NaN else mo.value(it) }
                if (!v.isNaN() && !last.isNaN() && abs(v - last) > vn) j++; if (!v.isNaN()) last = v } }
        return j }
    private fun rawVals(c: Cut) = Array(c.radials.size) { i -> val mo = c.radials[i].moms[L2.VEL]; if (mo == null) FloatArray(0) else FloatArray(mo.ng) { g -> val r = mo.raw(g); if (r < 2) Float.NaN else mo.value(r) } }
    private fun foldedFrac(v: Volume, c: Cut, near: Pair<Double, Double>, within: Double): Pair<Int, Int> { var f = 0; var all = 0
        c.radials.forEachIndexed { i, r -> val mo = r.moms[L2.VEL] ?: return@forEachIndexed
            for (g in 0 until mo.ng) { if ((mo.first + g * mo.gs) > 160_000) break; if (km(ll(v, c, i, g), near) > within) continue; all++; if (mo.raw(g) == 1) f++ } }
        return f to all }
    private fun kt(x: Float) = (x * L2.KT).roundToInt()

    @Test fun elRenoCase() {
        val fs = files("KTLX"); Fix.require("El Reno KTLX volumes missing", fs.size >= 10 && File(dataDir, "overlay.txt").exists())
        val frameDir = File(outDir, "frames").apply { mkdirs() }
        val strip = ArrayList<BufferedImage>(); val stripWant = listOf("230048", "230957", "231911", "232345", "232823", "233734")
        val rows = StringBuilder("vol,el,beam_utc,beam_cdt,nyq_kt,nws_lat,nws_lon,raw_jumps,dealias_jumps,det_lat,det_lon,det_err_km,dv_kt,vin_kt,vout_kt,near_dv_kt,near_vin_kt,near_vout_kt,near_err_km,raw_near_dv_kt,folded_pct_10km,tds_gates,tds_min_cc,tds_err_km\n")
        var gif = 0; var peak: Triple<File, Volume, Long>? = null; var peakDv = 0f
        for (f in fs) {
            val v = load(f); val stamp = f.name.substring(13, 19)
            val ref = L2.pickCut(v, 0.5f, L2.REF) ?: continue; val vel = L2.pickCut(v, 0.5f, L2.VEL); val cc = L2.pickCut(v, 0.5f, L2.RHO)
            val tRef = timeAt(ref, v, CENTER); val nws = nwsPos(tRef)
            val rImg = crop(ref, L2.REF, L2.REF, v); decorate(rImg, tRef)
            label(rImg.img, "KTLX REF ${"%.1f".format(ref.el)}°  ${t(tRef)}", "31 May 2013 · ${v.vcp.let { "VCP $it" }} · ${"%.0f".format(km(CENTER, v.lat to v.lon))} km from radar")
            if (stamp in stripWant) strip += rImg.img
            if (vel == null) { println("$stamp: no 0.5° VEL"); continue }
            val vn = vel.radials.first { it.nyq > 0 }.nyq; val tVel = timeAt(vel, v, CENTER); val nwsV = nwsPos(tVel)
            val raw = rawVals(vel); val dv = L2.dealias(vel)
            val det = couplet(v, vel, dv); val nearD = nwsV?.let { couplet(v, vel, dv, it, 4.0) }; val nearR = nwsV?.let { couplet(v, vel, raw, it, 4.0) }
            val (fo, all) = foldedFrac(v, vel, nwsV ?: CENTER, 10.0)
            val td = if (cc != null && nwsV != null) tds(v, cc, ref, nwsV, 4.0) else null
            rows.append(listOf(stamp, "%.2f".format(vel.el), UTC.format(Instant.ofEpochMilli(tVel)), CDT.format(Instant.ofEpochMilli(tVel)), kt(vn), nwsV?.first?.let { "%.4f".format(it) } ?: "", nwsV?.second?.let { "%.4f".format(it) } ?: "",
                jumps(vel, null, vn), jumps(vel, dv, vn), "%.4f".format(det!!.p.first), "%.4f".format(det.p.second), nwsV?.let { "%.1f".format(km(det.p, it)) } ?: "",
                kt(det.dv), kt(det.vin), kt(det.vout), nearD?.let { kt(it.dv) } ?: "", nearD?.let { kt(it.vin) } ?: "", nearD?.let { kt(it.vout) } ?: "", nearD?.let { "%.1f".format(km(it.p, nwsV)) } ?: "",
                nearR?.let { kt(it.dv) } ?: "", "%.1f".format(100.0 * fo / max(1, all)), td?.first ?: "", td?.second?.let { "%.2f".format(it) } ?: "", td?.third?.let { "%.1f".format(km(it, nwsV!!)) } ?: "").joinToString(",") + "\n")
            if (nearD != null && nearD.dv > peakDv) { peakDv = nearD.dv; peak = Triple(f, v, tVel) }
            // GIF frame: REF | SRV
            val sImg = crop(L2.deriveVel(vel, true, MOTION), L2.VEL, L2.P_SRV, v); decorate(sImg, tVel, nearD?.p)
            label(sImg.img, "SRV (dealiased) 290°/20 kt est.  ${t(tVel)}", "Nyquist ${kt(vn)} kt · couplet ΔV ${nearD?.let { kt(it.dv) } ?: "-"} kt")
            grid(listOf(rImg.img, sImg.img), 2, "frames/f%02d_$stamp.png".format(gif++))
        }
        File(outDir, "elreno_ktlx_stats.csv").writeText(rows.toString()); println(rows)
        grid(strip, 3, "KTLX_REF_loop_strip_elreno.png")

        // peak panel: REF | raw VEL | dealiased VEL | SRV | CC
        // artifact volume (largest "ΔV" — a dealias error, see report) kept as a bug illustration
        peak!!.let { (af, av, at) -> val c0 = L2.pickCut(av, 0.5f, L2.VEL)!!; val np = nwsPos(at)!!
            val r0 = crop(c0, L2.VEL, L2.VEL, av, np, 9.0, 22.0); decorate(r0, at, null, false); label(r0.img, "VEL raw ${t(at)}", "Nyquist ${kt(c0.radials.first { it.nyq > 0 }.nyq)} kt")
            val d0 = crop(L2.deriveVel(c0, true, null), L2.VEL, L2.VEL, av, np, 9.0, 22.0); decorate(d0, at, null, false); label(d0.img, "VEL dealiased (app v0.2.1)", "BUG: yellow streak = +2Vn mis-unfold")
            grid(listOf(r0.img, d0.img), 2, "KTLX_dealias_artifact_${af.name.substring(13, 19)}.png") }
        // peak panel: NWS OUN max size/intensity 6:24–6:26 PM CDT → 23:23:45Z volume (0.5° at ~6:24 PM CDT)
        val pf = fs.first { it.name.contains("232345") }; val v = load(pf); val tVel = timeAt(L2.pickCut(v, 0.5f, L2.VEL)!!, v, CENTER)
        val vel = L2.pickCut(v, 0.5f, L2.VEL)!!; val ref = L2.pickCut(v, 0.5f, L2.REF)!!; val cc = L2.pickCut(v, 0.5f, L2.RHO)
        val vn = vel.radials.first { it.nyq > 0 }.nyq; val dv = L2.dealias(vel); val nws = nwsPos(tVel)!!
        val nearD = couplet(v, vel, dv, nws, 4.0)!!; val nearR = couplet(v, vel, rawVals(vel), nws, 4.0)!!
        val zoom = nws; val hk = 9.0; val mpp = 22.0
        val tRef = timeAt(ref, v, nws)
        val a = crop(ref, L2.REF, L2.REF, v, zoom, hk, mpp); decorate(a, tRef, null, false); label(a.img, "REF ${"%.1f".format(ref.el)}° ${t(tRef)}", "hook / debris ball")
        val b = crop(vel, L2.VEL, L2.VEL, v, zoom, hk, mpp); decorate(b, tVel, null, false); label(b.img, "VEL raw · Nyquist ${kt(vn)} kt", "near-track ΔV raw ${kt(nearR.dv)} kt (${kt(nearR.vin)}/${kt(nearR.vout)})")
        val c = crop(L2.deriveVel(vel, true, null), L2.VEL, L2.VEL, v, zoom, hk, mpp); decorate(c, tVel, nearD.p, false); label(c.img, "VEL dealiased (app algorithm)", "ΔV ${kt(nearD.dv)} kt: ${kt(nearD.vin)} in / ${kt(nearD.vout)} out")
        val d = crop(L2.deriveVel(vel, true, MOTION), L2.VEL, L2.P_SRV, v, zoom, hk, mpp); decorate(d, tVel, nearD.p, false); label(d.img, "SRV, motion 290°/20 kt (estimate:", "NWS OUN SRM setting for this storm)")
        val panels = arrayListOf(a.img, b.img, c.img, d.img)
        if (cc != null) { val tc = timeAt(cc, v, nws); val td = tds(v, cc, ref, nwsPos(tc)!!, 4.0)
            val e = crop(cc, L2.RHO, L2.RHO, v, zoom, hk, mpp); decorate(e, tc, td.third, false); label(e.img, "CC ${t(tc)}", "TDS gates (CC<0.80, Z≥40): ${td.first}, min CC ${"%.2f".format(td.second)}")
            panels += e.img
            val z = crop(ref, L2.REF, L2.REF, v, zoom, hk, mpp); decorate(z, tRef, td.third, false); label(z.img, "REF + TDS centroid (cyan)", "")
            grid(listOf(z.img, e.img, d.img), 3, "KTLX_CC_TDS_peak_${pf.name.substring(13, 19)}.png") }
        grid(panels.take(4), 4, "KTLX_REF_VEL_dealiased_SRV_peak_${pf.name.substring(13, 19)}.png")
        grid(panels, 5, "KTLX_peak_all5_${pf.name.substring(13, 19)}.png")
        println("peak ${pf.name}: near-track ΔV ${kt(nearD.dv)} kt; jumps raw ${jumps(vel, null, vn)} → ${jumps(vel, dv, vn)}")

        // every volume: CC/TDS panels strip (zoomed) for the tornado lifetime
        val ccStrip = ArrayList<BufferedImage>()
        for (f in fs.filter { it.name.substring(13, 19) in listOf("230523", "231434", "232345", "232823", "233259", "233734") }) { val vv = load(f)
            val ccc = L2.pickCut(vv, 0.5f, L2.RHO) ?: continue; val rr = L2.pickCut(vv, 0.5f, L2.REF)!!; val tc = timeAt(ccc, vv, CENTER); val p = nwsPos(tc) ?: continue
            val td = tds(vv, ccc, rr, p, 4.0); val e = crop(ccc, L2.RHO, L2.RHO, vv, CENTER, 16.0, 40.0); decorate(e, tc, td.third)
            label(e.img, "CC 0.5° ${t(tc)}", "TDS gates ${td.first} · min CC ${"%.2f".format(td.second)}"); ccStrip += e.img }
        if (ccStrip.isNotEmpty()) grid(ccStrip, 3, "KTLX_CC_strip_elreno.png")

        // naive extrapolation vs the NWS track: where a "storm motion arrow" would have put the tornado 5/10 min later
        val sb = StringBuilder("NWS-track extrapolation test (motion from the previous 5 min, linear):\n")
        val tr = track
        for (k in 5 until tr.size) { val (t0, p0) = tr[k - 5]; val (t1, p1) = tr[k]
            for (ahead in listOf(5, 10)) { val j = tr.indexOfFirst { it.first == t1 + ahead * 60_000L }; if (j < 0) continue
                val pred = p1.first + (p1.first - p0.first) * ahead / 5.0 to p1.second + (p1.second - p0.second) * ahead / 5.0
                sb.append("  from ${CDT.format(Instant.ofEpochMilli(t1))} +${ahead} min: error ${"%.2f".format(km(pred, tr[j].second))} km; speed ${"%.0f".format(km(p0, p1) / 5 * 60 / 1.609)} mph\n") } }
        File(outDir, "elreno_extrapolation.txt").writeText(sb.toString()); println(sb)
    }

    @Test fun kfdrView() {
        val fs = files("KFDR"); Fix.require("KFDR missing", fs.isNotEmpty() && File(dataDir, "overlay.txt").exists())
        val imgs = ArrayList<BufferedImage>()
        for (f in fs) { val v = load(f); val vel = L2.pickCut(v, 0.5f, L2.VEL) ?: continue; val tv = timeAt(vel, v, CENTER); val p = nwsPos(tv) ?: CENTER
            val vn = vel.radials.first { it.nyq > 0 }.nyq; val dv = L2.dealias(vel); val cp = couplet(v, vel, dv, p, 4.0)
            val s = crop(L2.deriveVel(vel, true, MOTION), L2.VEL, L2.P_SRV, v, p, 12.0, 30.0); decorate(s, tv, cp?.p)
            val bh = km(p, v.lat to v.lon).let { it * sin(Math.toRadians(vel.el.toDouble())) + it * it / (2 * 8494.0) }
            label(s.img, "KFDR SRV ${"%.1f".format(vel.el)}° ${t(tv)}", "${"%.0f".format(km(p, v.lat to v.lon))} km, beam ~${"%.1f".format(bh)} km AGL · Nyq ${kt(vn)} kt · ΔV ${cp?.let { kt(it.dv) }} kt")
            println("KFDR ${f.name}: el ${vel.el} range ${km(p, v.lat to v.lon)} km beam ${"%.2f".format(bh)} km, ΔV ${cp?.let { kt(it.dv) }} kt in ${cp?.let { kt(it.vin) }} out ${cp?.let { kt(it.vout) }}")
            imgs += s.img }
        if (imgs.isNotEmpty()) grid(imgs, imgs.size, "KFDR_SRV_elreno.png")
    }
}
