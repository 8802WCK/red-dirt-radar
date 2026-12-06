package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.awt.BasicStroke
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.util.zip.GZIPInputStream
import javax.imageio.ImageIO
import kotlin.math.*

/** v0.2.1: loop frames, dealiasing, storm-relative velocity, storm motion. */
class Level2LoopTest {
    private val outDir = File(System.getProperty("l2.out") ?: "/workspace/radar/l2-verify").apply { mkdirs() }
    private val mooreDir = File("${Fix.L2}/moore")
    private val MOORE = 35.33 to -97.48   // Moore, OK

    // ---------- synthetic dealiasing ----------
    private fun synthCut(vn: Float, noise: Double = 0.0, truth: (Double, Double) -> Double): Pair<Cut, Array<FloatArray>> {
        val rnd = java.util.Random(7); val c = Cut(1); c.complete = true; c.momentNames += "VEL"; c.maxGates[L2.VEL] = 920
        val tr = Array(720) { FloatArray(920) }
        for (i in 0 until 720) { val az = i * 0.5 + 0.25
            val d = ShortArray(920) { g -> val km = 2.0 + g * 0.25; val t = truth(az, km).toFloat(); tr[i][g] = t
                if (g < 8) 0 else if (rnd.nextDouble() < noise) { tr[i][g] = Float.NaN; (((rnd.nextDouble() * 2 - 1) * vn) * 2 + 1000).roundToInt().toShort() } else { val w = 2 * vn; val a = t - w * ((t / w).roundToInt()); (a * 2 + 1000).roundToInt().toShort() } }
            val moms = arrayOfNulls<Moment>(L2.MOMENTS.size); moms[L2.VEL] = Moment(920, 2000, 250, 2f, 1000f, null, d)
            c.radials += Radial(az.toFloat(), 1, 0L, 1, vn, moms) }
        return c to tr
    }
    private fun score(c: Cut, out: Array<FloatArray>, tr: Array<FloatArray>): Double {
        var ok = 0; var n = 0
        for (i in out.indices) for (g in out[i].indices) { val v = out[i][g]; if (v.isNaN() || tr[i][g].isNaN()) continue; n++; if (abs(v - tr[i][g]) < 0.6) ok++ }
        return ok.toDouble() / n
    }
    @Test fun dealiasSyntheticWindWithCouplet() {
        val vn = 12f
        // environmental flow from 240° increasing 10→34 m/s with range (height), plus a ±18 m/s couplet 60 km NE
        val (u, v) = L2.Motion.fromDirSpeed(240.0, 1.0).let { it.u to it.v }
        val (c, tr) = synthCut(vn, 0.05) { az, km ->
            val s = 10 + 24 * km / 232.0; val a = Math.toRadians(az)
            var x = s * (u * sin(a) + v * cos(a)) * L2.KT
            val dAz = (az - 45 + 540) % 360 - 180; val dr = km - 60
            if (abs(dr) < 6 && abs(dAz) < 6) x += 18 * sin(dAz / 6 * PI) * cos(dr / 6 * PI / 2)
            x }
        val rawScore = score(c, Array(720) { i -> FloatArray(920) { g -> val r = c.radials[i].moms[L2.VEL]!!.raw(g); if (r < 2) Float.NaN else c.radials[i].moms[L2.VEL]!!.value(r) } }, tr)
        val out = L2.dealias(c); val s = score(c, out, tr)
        println("synthetic dealias: raw correct ${"%.1f".format(rawScore * 100)}% → dealiased ${"%.2f".format(s * 100)}% (Vn $vn m/s, max |v| ~37, 5% random noise gates)")
        assertTrue(rawScore < 0.6); assertTrue("dealias score $s", s > 0.98)
    }

    @Test fun bunkersRightMover() {
        // classic veering profile, in height AGL now (v0.3.2): S 10 m/s at the ground → W 25 m/s at 7 km
        val z = doubleArrayOf(0.0, 800.0, 1500.0, 3000.0, 4200.0, 5600.0, 7200.0)
        val spd = doubleArrayOf(10.0, 10.0, 12.0, 15.0, 18.0, 22.0, 25.0); val dir = doubleArrayOf(180.0, 180.0, 200.0, 230.0, 250.0, 260.0, 270.0)
        val (rm, _, mean) = StormMotion.bunkers(StormMotion.Profile.fromDirSpeed(z, null, spd, dir))
        val dev = hypot(rm.u - mean.u, rm.v - mean.v); assertEquals(7.5, dev, 1e-6)
        // deviation is to the right of the 0–0.5 → 5.5–6 km shear vector (cross product < 0)
        val pr = StormMotion.Profile.fromDirSpeed(z, null, spd, dir)
        val lo = StormMotion.layerMean(pr, 0.0, 500.0); val hi = StormMotion.layerMean(pr, 5500.0, 6000.0)
        val su = hi.first - lo.first; val sv = hi.second - lo.second
        assertTrue((su * (rm.v - mean.v) - sv * (rm.u - mean.u)) < 0)
        println("Bunkers RM from ${rm.dirFrom.roundToInt()}° at ${rm.speedKt.roundToInt()} kt; mean wind from ${mean.dirFrom.roundToInt()}° at ${mean.speedKt.roundToInt()} kt")
        val m = L2.Motion.fromDirSpeed(240.0, 30.0); assertEquals(240.0, m.dirFrom, 1e-6); assertEquals(30.0, m.speedKt, 1e-6)
    }
    @Test fun keyStartParsing() {
        assertEquals("20261101_193422", L2Live.startOf("KTLX/412/20261101-193422-001-S"))
        assertEquals("20130520_195941", L2Live.startOf("2013/05/20/KTLX/KTLX20130520_195941_V06.gz"))
    }

    // ---------- Moore 2013 (archive, uncompressed Archive II inside .gz) ----------
    private fun mooreVols(): List<Volume> {
        val fs = mooreDir.listFiles { f -> f.name.endsWith("_V06.gz") }?.sorted() ?: emptyList()
        Fix.require("Moore sample volumes missing", fs.size >= 6)
        return fs.map { f -> val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(GZIPInputStream(f.inputStream()).readBytes()); p.vol }
    }
    private fun crop(c: Cut, m: Int, prod: Int, v: Volume, center: Pair<Double, Double>, halfKm: Double, mPerPx: Double): BufferedImage {
        val mo = c.radials.first { it.moms[m] != null }.moms[m]!!
        val kmLon = L2.KM_LAT * cos(Math.toRadians(center.first))
        val n = (2 * halfKm * 1000 / mPerPx).roundToInt()
        val t = L2.Tile(center.first + halfKm / L2.KM_LAT, center.first - halfKm / L2.KM_LAT, center.second - halfKm / kmLon, center.second + halfKm / kmLon, n, n)
        L2.render(t, c, m, v.lat, v.lon, L2.lut(prod, mo), L2.azIndex(c))
        val img = BufferedImage(n, n, BufferedImage.TYPE_INT_ARGB); val g = img.createGraphics()
        g.color = Color(5, 7, 10); g.fillRect(0, 0, n, n)
        val bi = BufferedImage(n, n, BufferedImage.TYPE_INT_ARGB); bi.setRGB(0, 0, n, n, t.px, 0, n); g.drawImage(bi, 0, 0, null)
        // 10 km grid ticks + Moore marker
        g.color = Color(255, 255, 255, 60); g.stroke = BasicStroke(1f)
        val pxKm = n / (2 * halfKm); var k = -halfKm; while (k <= halfKm) { val p = ((k + halfKm) * pxKm).toInt(); g.drawLine(p, 0, p, n); g.drawLine(0, p, n, p); k += 10 }
        g.dispose(); return img
    }
    private fun label(img: BufferedImage, s: String, s2: String = "") { val g = img.createGraphics(); g.color = Color(0, 0, 0, 170); g.fillRect(0, 0, img.width, if (s2.isEmpty()) 30 else 54)
        g.color = Color.WHITE; g.font = g.font.deriveFont(18f); g.drawString(s, 8, 22); if (s2.isNotEmpty()) g.drawString(s2, 8, 46); g.dispose() }
    private fun grid(imgs: List<BufferedImage>, cols: Int, name: String) {
        val w = imgs[0].width; val h = imgs[0].height; val rows = (imgs.size + cols - 1) / cols
        val out = BufferedImage(cols * w + (cols - 1) * 4, rows * h + (rows - 1) * 4, BufferedImage.TYPE_INT_RGB); val g = out.createGraphics()
        g.color = Color(40, 40, 40); g.fillRect(0, 0, out.width, out.height)
        imgs.forEachIndexed { i, im -> g.drawImage(im, (i % cols) * (w + 4), (i / cols) * (h + 4), null) }; g.dispose()
        ImageIO.write(out, "png", File(outDir, name)); println("wrote ${File(outDir, name)}")
    }
    private fun jumps(c: Cut, vals: Array<FloatArray>?, vn: Float): Int {   // adjacent-gate jumps > Vn (aliasing boundaries)
        var j = 0
        c.radials.forEachIndexed { i, r -> val mo = r.moms[L2.VEL] ?: return@forEachIndexed
            var last = Float.NaN
            for (g in 0 until mo.ng) { val v = vals?.get(i)?.getOrNull(g) ?: mo.raw(g).let { if (it < 2) Float.NaN else mo.value(it) }
                if (!v.isNaN() && !last.isNaN() && abs(v - last) > vn) j++; if (!v.isNaN()) last = v } }
        return j
    }

    @Test fun mooreDealiasSrvAndLoopStrip() {
        val vols = mooreVols()
        val v = vols[3]; val c = L2.pickCut(v, 0.5f, L2.VEL)!!
        val vn = c.radials.first { it.nyq > 0 }.nyq
        val t0 = System.nanoTime(); val dv = L2.dealias(c); val ms = (System.nanoTime() - t0) / 1e6
        val jr = jumps(c, null, vn); val jd = jumps(c, dv, vn)
        println("Moore ${Logic.ct(c.t1)} VEL ${"%.1f".format(c.el)}° Nyquist ${"%.1f".format(vn)} m/s: gate jumps >Vn raw $jr → dealiased $jd, dealias ${ms.toInt()} ms")
        assertTrue(jd < jr)
        val motion = L2.Motion.fromDirSpeed(240.0, 22.0)   // manual (no archived GFS for 2013); typical of 20 May 2013
        val raw = crop(c, L2.VEL, L2.VEL, v, MOORE, 45.0, 150.0); label(raw, "KTLX VEL raw ${"%.1f".format(c.el)}° ${Logic.ct(c.t1)}", "Moore, OK 20 May 2013 · Nyq ${"%.0f".format(vn * L2.KT)} kt")
        val dc = L2.deriveVel(c, true, null)
        val dea = crop(dc, L2.VEL, L2.VEL, v, MOORE, 45.0, 150.0); label(dea, "VEL dealiased (continuity unfold)", "jumps>Vn: $jr → $jd")
        val sc = L2.deriveVel(c, true, motion)
        val srv = crop(sc, L2.VEL, L2.P_SRV, v, MOORE, 45.0, 150.0); label(srv, "SRV dealiased, motion 240°/22 kt (manual)", "")
        ImageIO.write(dea, "png", File(outDir, "KTLX_VEL_dealiased_moore.png")); ImageIO.write(srv, "png", File(outDir, "KTLX_SRV_moore.png"))
        grid(listOf(raw, dea, srv), 3, "KTLX_VEL_raw_dealiased_SRV_moore.png")
        // loop strip: one 0.5° REF sweep per volume (what the app animates)
        val frames = vols.mapNotNull { vv -> L2.pickCut(vv, 0.5f, L2.REF)?.let { vv to it } }
        assertEquals(6, frames.size); assertTrue(frames.zipWithNext().all { (a, b) -> b.second.t1 > a.second.t1 })
        val imgs = frames.mapIndexed { i, (vv, cc) -> crop(cc, L2.REF, L2.REF, vv, MOORE, 45.0, 250.0).also { label(it, "${i + 1}/6 REF 0.5° ${Logic.ct(cc.t1)}") } }
        grid(imgs, 3, "KTLX_REF_loop_strip_moore.png")
    }

    /** Live: L2Live with archive backfill builds a multi-frame loop (newest last), product switch reparses without refetch. */
    @Test fun liveLoopBackfillAndSrv() = runBlocking { Fix.live()   // v0.3.6: live network, opt-in (-Plive)
        val lv = L2Live("KTLX", 0.5f, { Net.bytes(it) }, { Net.get(it, "application/xml") }, { u, a, b -> Net.range(u, a, b) })
        lv.step()
        val t0 = System.nanoTime(); lv.backfill(5); val s = (System.nanoTime() - t0) / 1e9
        val fr = lv.frames(L2.REF)
        println("live loop: ${fr.size} frames, hist ${lv.hist.size} vols, ${"%.1f".format(lv.histBytes / 1e6)} MB in ${"%.1f".format(s)} s: " + fr.joinToString { Logic.ct(it.third.t1) })
        assertTrue(fr.size >= 5); assertTrue(fr.zipWithNext().all { (a, b) -> b.third.t1 > a.third.t1 })
        assertTrue(lv.histBytes < 5 * 8_000_000L)
        val imgs = fr.takeLast(6).mapIndexed { i, (_, vv, cc) -> crop(cc, L2.REF, L2.REF, vv, vv.lat to vv.lon, 200.0, 1000.0).also { label(it, "${i + 1} REF ${Logic.ct(cc.t1)}") } }
        grid(imgs, 3, "KTLX_REF_loop_strip_live.png")
        // switch to VEL: history reparses from stored bytes (may need more bytes for the Doppler cut)
        val before = lv.histBytes; lv.setHistMoment(L2.VEL); lv.backfill(5)
        val fv = lv.frames(L2.VEL); println("VEL frames ${fv.size}, extra ${(lv.histBytes - before) / 1000} kB")
        assertTrue(fv.size >= 5)
        val (rm, mean) = StormMotion.fetch(35.33, -97.28)
        println("live Bunkers RM ${rm.dirFrom.roundToInt()}°/${rm.speedKt.roundToInt()} kt, mean ${mean.dirFrom.roundToInt()}°/${mean.speedKt.roundToInt()} kt")
        val (_, vv, cc) = fv.last()
        val vn = cc.radials.first { it.nyq > 0 }.nyq; val dv = L2.dealias(cc)
        println("live VEL ${Logic.ct(cc.t1)} el ${"%.1f".format(cc.el)} Nyq ${"%.1f".format(vn)} m/s: jumps raw ${jumps(cc, null, vn)} → dealiased ${jumps(cc, dv, vn)}, changed ${dv.sumOf { r -> r.count { !it.isNaN() && abs(it) > vn * 1.01 } }} of ${dv.sumOf { r -> r.count { !it.isNaN() } }} gates")
        val r0 = crop(cc, L2.VEL, L2.VEL, vv, vv.lat to vv.lon, 200.0, 1000.0).also { label(it, "Live VEL raw ${Logic.ct(cc.t1)}") }
        val a = crop(L2.deriveVel(cc, true, null), L2.VEL, L2.VEL, vv, vv.lat to vv.lon, 200.0, 1000.0).also { label(it, "Live VEL dealiased ${Logic.ct(cc.t1)}") }
        val b = crop(L2.deriveVel(cc, true, rm), L2.VEL, L2.P_SRV, vv, vv.lat to vv.lon, 200.0, 1000.0).also { label(it, "Live SRV, Bunkers RM ${rm.dirFrom.roundToInt()}°/${rm.speedKt.roundToInt()} kt") }
        grid(listOf(r0, a, b), 3, "KTLX_VEL_SRV_live.png")
    }
}
