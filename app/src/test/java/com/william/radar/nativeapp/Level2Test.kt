package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.awt.BasicStroke
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.*

class Level2Test {
    private val sample by lazy { Fix.ktlx1101() }   // v0.4.4: manifest fixture (was a classpath resource)
    private val outDir = File(System.getProperty("l2.out") ?: "/workspace/radar/l2-verify").apply { mkdirs() }

    @Test fun decodesRealVolume() {
        val t0 = System.nanoTime(); val p = L2.Parser(); p.feed(sample); val ms = (System.nanoTime() - t0) / 1e6
        val v = p.vol
        println("KTLX volume: ${sample.size} B, ${p.records} records, ${v.cuts.size} cuts, decode ${ms.toInt()} ms, VCP ${v.vcp}, tilts ${v.tilts}")
        assertEquals("KTLX", v.icao)
        assertEquals(35.333, v.lat, 0.01); assertEquals(-97.278, v.lon, 0.01)   // KTLX (Twin Lakes, OK)
        assertTrue(v.cuts.size >= 8)
        assertTrue(v.complete)
        val ref = L2.pickCut(v, 0.5f, L2.REF)!!
        assertEquals(0.5f, ref.el, 0.15f)
        assertEquals(720, ref.radials.size)                      // super-res 0.5° radials
        val m0 = ref.radials[0].moms[L2.REF]!!
        assertEquals(250, m0.gs); assertTrue("REF range ${m0.maxRange}", m0.maxRange > 400_000)
        // value sanity: all decoded dBZ within physical range
        var n = 0; var mx = -99f; var mn = 99f
        for (r in ref.radials) { val m = r.moms[L2.REF] ?: continue; for (g in 0 until m.ng) { val raw = m.raw(g); if (raw >= 2) { val d = m.value(raw); n++; mx = max(mx, d); mn = min(mn, d) } } }
        println("0.5° REF: $n valid gates, dBZ $mn..$mx")
        assertTrue(mn >= -33f && mx <= 95f && n > 1000)
        val vel = L2.pickCut(v, 0.5f, L2.VEL)!!
        val nyq = vel.radials.first { it.nyq > 0 }.nyq
        var vmax = 0f; for (r in vel.radials) { val m = r.moms[L2.VEL] ?: continue; for (g in 0 until m.ng) { val raw = m.raw(g); if (raw >= 2) vmax = max(vmax, abs(m.value(raw))) } }
        println("0.5° VEL cut ${vel.elNum}: Nyquist $nyq m/s, max |v| $vmax m/s, gates ${vel.radials[0].moms[L2.VEL]!!.ng}")
        assertTrue(nyq in 15f..40f); assertTrue(vmax <= nyq + 1f)   // aliased velocities never exceed Nyquist
        assertTrue(vel.has(L2.SW) && ref.has(L2.ZDR) && ref.has(L2.RHO))
        val times = ref.radials.map { it.time }; assertTrue(times.max() - times.min() in 5_000..120_000)
    }

    @Test fun keepFilterDropsOtherTilts() {
        val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(sample)
        val kept = p.vol.cuts.values.filter { it.kept }
        assertTrue(kept.all { abs(it.el - 0.5f) < 0.3f })
        assertTrue(p.vol.cuts.values.filter { !it.kept }.all { c -> c.radials.all { it.moms.isEmpty() } })
        assertTrue(p.vol.tilts.size >= 8)   // metadata for the tilt picker still present
    }

    @Test fun incrementalFeedMatchesWholeFile() {
        val a = L2.Parser(); a.feed(sample)
        val b = L2.Parser(); var i = 0; val step = 777_777
        while (i < sample.size) { val n = min(step, sample.size - i); b.feed(sample.copyOfRange(i, i + n)); i += n }
        assertEquals(a.vol.cuts.size, b.vol.cuts.size)
        assertEquals(a.vol.cuts.values.sumOf { it.radials.size }, b.vol.cuts.values.sumOf { it.radials.size })
    }

    @Test fun volumeOrderWraps() {
        assertEquals(899, L2.orderVolumes((377..899).shuffled()).last()); assertEquals(377, L2.orderVolumes((377..899).shuffled()).first())
        assertEquals(listOf(900, 999, 1, 2, 50), L2.orderVolumes(listOf(1, 2, 50, 900, 999)))
        assertEquals("KTLX", Logic.icao(Site("TLX", "OK", 0.0, 0.0, ""))); assertEquals("PHKI", Logic.icao(Site("HKI", "HI", 0.0, 0.0, "")))
    }

    @Test fun layoutTilesShareEdges() {
        val t = L2.layout(35.333, -97.278)
        assertEquals(9, t.size); assertEquals(2048, t[4].w); assertEquals(2048, t[4].h)
        assertEquals(t[3].east, t[4].west, 1e-12); assertEquals(t[1].south, t[4].north, 1e-12)
    }

    @Test fun colorTables() {
        assertEquals(0, L2.colorOf(L2.TABLES[L2.REF], 0f))                       // below 5 dBZ transparent
        assertEquals(0xFFfd0000.toInt(), L2.colorOf(L2.TABLES[L2.REF], 50f))
        assertEquals(0xFF3c3c3c.toInt(), L2.colorOf(L2.TABLES[L2.VEL], 0f))
        // v0.3.0: ±140 kt, inner ±70 unchanged, distinct colours beyond 70
        for (t in listOf(L2.TABLES[L2.VEL], L2.TABLES[L2.P_SRV])) { assertEquals(-140f, t.min); assertEquals(140f, t.max)
            assertEquals(0xFFff00ff.toInt(), L2.colorOf(t, -70f)); assertEquals(0xFFffff80.toInt(), L2.colorOf(t, 70f))
            assertEquals(0xFFffffff.toInt(), L2.colorOf(t, -140f)); assertEquals(0xFF401000.toInt(), L2.colorOf(t, 140f))
            org.junit.Assert.assertNotEquals(L2.colorOf(t, 70f), L2.colorOf(t, 110f)); org.junit.Assert.assertNotEquals(L2.colorOf(t, -70f), L2.colorOf(t, -110f)) }
    }

    /** Renders the decoded 0.5° sweep through the same rasterizer the app uses → PNGs for visual check. */
    @Test fun renderPngs() {
        val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(sample); val v = p.vol
        for (m in listOf(L2.REF, L2.VEL, L2.RHO)) {
            val c = L2.pickCut(v, 0.5f, m)!!; val mo = c.radials.first { it.moms[m] != null }.moms[m]!!
            val lut = L2.lut(m, mo); val ai = L2.azIndex(c)
            val tiles = L2.layout(v.lat, v.lon)
            val t0 = System.nanoTime(); tiles.forEach { L2.render(it, c, m, v.lat, v.lon, lut, ai) }; val ms = (System.nanoTime() - t0) / 1e6
            println("${L2.MOMENTS[m]} render 9 tiles ${ms.toInt()} ms (JVM)")
            // core tile at native 250 m/px
            val core = tiles[4]; assertTrue(core.px.count { it != 0 } > 1000)
            png(core.px, core.w, core.h, "KTLX_${L2.MOMENTS[m]}_0.5_core_250m.png", c, m, v, 256.0)
            // full ±460 km mosaic: paste tiles scaled to 800 m/px
            val S = (920_000 / 800.0).roundToInt(); val img = BufferedImage(S, S, BufferedImage.TYPE_INT_ARGB)
            val g = img.createGraphics(); g.color = Color(5, 7, 10); g.fillRect(0, 0, S, S)
            val kmPx = S / 920.0; val e = doubleArrayOf(-460.0, -256.0, 256.0, 460.0)
            tiles.forEachIndexed { k, t -> val i = k % 3; val j = k / 3
                val bi = BufferedImage(t.w, t.h, BufferedImage.TYPE_INT_ARGB); bi.setRGB(0, 0, t.w, t.h, t.px, 0, t.w)
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR)
                g.drawImage(bi, ((e[i] + 460) * kmPx).roundToInt(), ((e[j] + 460) * kmPx).roundToInt(), ((e[i + 1] - e[i]) * kmPx).roundToInt(), ((e[j + 1] - e[j]) * kmPx).roundToInt(), null) }
            rings(g, S / 2.0, kmPx, v); g.dispose()
            ImageIO.write(img, "png", File(outDir, "KTLX_${L2.MOMENTS[m]}_0.5_full_460km.png"))
        }
    }

    private fun png(px: IntArray, w: Int, h: Int, name: String, c: Cut, m: Int, v: Volume, halfKm: Double) {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB); val g = img.createGraphics()
        g.color = Color(5, 7, 10); g.fillRect(0, 0, w, h)
        val bi = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB); bi.setRGB(0, 0, w, h, px, 0, w); g.drawImage(bi, 0, 0, null)
        rings(g, w / 2.0, w / (2 * halfKm), v)
        g.color = Color.WHITE; g.font = g.font.deriveFont(28f)
        g.drawString("${v.icao} ${L2.TABLES[m].name} ${"%.1f".format(c.el)}°  ${Logic.ct(c.t1)}  VCP ${v.vcp}  (250 m/px, decoded on box)", 20, 40)
        g.dispose(); ImageIO.write(img, "png", File(outDir, name))
    }
    private fun rings(g: java.awt.Graphics2D, cx: Double, kmPx: Double, v: Volume) {
        g.color = Color(255, 255, 255, 90); g.stroke = BasicStroke(1.5f)
        for (km in listOf(50, 100, 150, 200, 250, 300, 400)) { val r = km * kmPx; g.drawOval((cx - r).toInt(), (cx - r).toInt(), (2 * r).toInt(), (2 * r).toInt()) }
        // Oklahoma City (35.4676,-97.5164) and Yukon (35.5067,-97.7625) markers
        for ((la, lo) in listOf(35.4676 to -97.5164, 35.5067 to -97.7625)) {
            val x = cx + (lo - v.lon) * 111.195 * cos(Math.toRadians(v.lat)) * kmPx; val y = cx - (la - v.lat) * 111.195 * kmPx
            g.color = Color.WHITE; g.fillOval(x.toInt() - 4, y.toInt() - 4, 8, 8) }
    }

    /** Live network: the real-time chunk feed for KTLX decodes and yields a 0.5° REF cut. */
    @Test fun liveChunksKtlx() = runBlocking { Fix.live()   // v0.3.6: live network, opt-in (-Plive)
        val live = L2Live("KTLX", 0.5f, { Net.bytes(it) }, { Net.get(it, "application/xml") })
        live.step()
        val c = live.pick(L2.REF)
        println("live: mode ${live.mode}, cur ${live.cur?.num} (${live.cur?.keys?.size} chunks, ended ${live.cur?.ended}), prev ${live.prev?.num}, ${live.downloaded} B, cut ${c?.second?.elNum} @ ${c?.second?.t1?.let { Logic.ct(it) }}")
        assertNotNull(c); assertTrue(System.currentTimeMillis() - c!!.second.t1 < 30 * 60_000)
        assertFalse(live.step() && live.cur!!.keys.isEmpty())
    }

    /** Offline replay of the chunk bucket: the sample volume split into S/I/E chunks; checks progressive decode and the volume hand-over. */
    @Test fun chunkReplayAndRollover() = runBlocking {
        val recs = ArrayList<ByteArray>(); var o = 24; val bb = java.nio.ByteBuffer.wrap(sample)
        while (o + 4 <= sample.size) { val n = abs(bb.getInt(o)); recs += sample.copyOfRange(o, o + 4 + n); o += 4 + n }
        val chunks = recs.mapIndexed { k, r -> if (k == 0) sample.copyOfRange(0, 24) + r else r }
        fun name(v: Int, k: Int, last: Int) = "KTLX/$v/20261101-193422-%03d-%s".format(k + 1, if (k == 0) "S" else if (k == last) "E" else "I")
        val avail = HashMap<Int, Int>()   // volume -> chunks published
        avail[998] = chunks.size; avail[999] = 3
        val text: suspend (String) -> String = { u ->
            if (u.contains("delimiter")) avail.keys.joinToString("") { "<Prefix>KTLX/$it/</Prefix>" }
            // r3: the chunk listing may carry start-after (keys after it only, as S3 does); r2's regex needed the URL to end at the prefix
            else { val v = Regex("KTLX/(\\d+)/(&|$)").find(u)!!.groupValues[1].toInt(); val n = avail[v] ?: 0; val sa = Regex("start-after=([^&]+)").find(u)?.groupValues?.get(1) ?: ""
                (0 until n).map { name(v, it, if (v == 998 || n == chunks.size) chunks.size - 1 else -1) }.filter { it > sa }.joinToString("") { "<Key>$it</Key>" } } }
        val fetch: suspend (String) -> ByteArray = { u -> chunks[u.substringAfterLast('/').split('-')[2].toInt() - 1] }
        // 0.8.4: the clock sits 5 min after the chunk keys' start (a stale chunk folder now falls back to the archive)
        val live = L2Live("KTLX", 0.5f, fetch, text, clock = { java.time.Instant.parse("2026-11-01T19:39:22Z").toEpochMilli() })
        assertTrue(live.step())
        assertEquals(999, live.cur!!.num); assertEquals(998, live.prev!!.num)         // 999 has no complete 0.5 yet → previous volume used
        assertEquals(998, live.pick(L2.REF)!!.first.num)
        avail[999] = 12; live.step()
        assertEquals(999, live.pick(L2.REF)!!.first.num)                                 // progressive: new volume's sweep shown as soon as complete
        avail[999] = chunks.size; avail[1] = 2; live.step()
        assertTrue(live.prev!!.ended); assertEquals(1, live.cur!!.num)                    // 999 → 1 wrap
        assertEquals(999, live.pick(L2.REF)!!.first.num)
        live.setTarget(1.3f); assertEquals(1.3f, live.pick(L2.REF)!!.second.el, 0.2f)    // tilt change re-decodes cached chunks
    }
}
