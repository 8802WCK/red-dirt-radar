package com.william.radar.nativeapp

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.*

/** v0.3.3 loop pacing: even time grid, speed presets, newest-frame dwell. */
class V033Test {
    private val L = Logic.Loop
    private val MIN = 60_000L
    private val t0 = java.time.Instant.parse("2026-11-02T18:00:00Z").toEpochMilli()   // 12:00 PM CST
    private fun m(x: Double) = t0 + (x * MIN).toLong()
    private fun gapsMin(ts: List<Long>) = ts.zipWithNext { a, b -> (b - a) / 60_000.0 }

    @Test fun unevenTdwrBecomesEven() {
        // TOKC-like: 1-min hazardous-mode sweeps with holes, 12:10 → 12:53 (the newest at 12:53:20)
        val ts = (0..43).filter { it !in listOf(5, 6, 13, 14, 15, 24, 31, 32) }.map { m(10 + it + 20 / 60.0) }
        // v0.3.2 took the last n scans: 10 frames ~1 min apart → a 10-min loop that "moves so fast"
        val old = ts.takeLast(10); println("v0.3.2 last-10 gaps (min): ${gapsMin(old)}")
        val idx = L.pickEven(ts, 10, L.STEP_MS); val sel = idx.map { ts[it] }
        val g = gapsMin(sel); println("v0.3.3 even-grid gaps (min): ${g.map { "%.1f".format(it) }} span ${"%.1f".format((sel.last() - sel.first()) / 60_000.0)} min")
        assertEquals(10, sel.size); assertEquals(ts.last(), sel.last())                     // newest always shown
        assertEquals(idx.distinct(), idx); assertEquals(idx.sorted(), idx)                // no duplicates, oldest → newest
        val st = L.stepFor(ts, L.STEP_MS) / 60_000.0; assertEquals(5.0, st, 1e-9)            // 1-min scans → whole 5-scan steps
        assertTrue(g.all { it in 3.0..6.5 })                                              // never a 1-min crawl, never a leap
        assertTrue(g.dropLast(1).count { abs(it - st) <= 1.01 } >= 7)                     // ±1 scan except at the data holes
        assertTrue(g.last() in 2.0..7.0)                                                   // newest: within [0.5, 1.5) step of the grid
        assertTrue((sel.last() - sel.first()) / 60_000.0 in 36.0..47.0)                   // ~40 min, like RadarScope
        // rapid TDWR option: 2-min steps
        val r = L.pickEven(ts, 10, L.RAPID_STEP_MS).map { ts[it] }
        println("v0.3.3 rapid gaps (min): ${gapsMin(r).map { "%.1f".format(it) }}")
        assertTrue(gapsMin(r).dropLast(1).count { abs(it - 2.0) <= 1.01 } >= 7)            // one gap spans the 12:23–12:25 data hole
    }

    @Test fun videoCaseCrawlThenLeap() {
        // what William's recording showed: 3 frames 1 min apart, then 7 frames ~4.4 min apart (12:20 → 12:53)
        val ts = listOf(0.0, 1.0, 2.0).map { m(20 + it) } + (1..7).map { m(22 + it * 31.0 / 7) }
        val sel = L.pickEven(ts, 10, L.STEP_MS).map { ts[it] }
        println("video case: input gaps ${gapsMin(ts).map { "%.1f".format(it) }} → ${gapsMin(sel).map { "%.1f".format(it) }}")
        assertTrue(gapsMin(sel).all { it > 3.0 })                                         // the 1-min crawl is gone
        assertEquals(sel.distinct(), sel)
    }

    @Test fun nexradVolumesAllKept() {
        // KTLX today: volumes every ~4.3 min (18:10:17 … 18:57:58 UTC) → each is a frame, none dropped or doubled
        val ts = listOf("181017", "181421", "181844", "182306", "182710", "183115", "183525", "183947", "184424", "184845", "185322", "185758")
            .map { java.time.LocalDateTime.parse("2026-11-02T" + it.chunked(2).joinToString(":")).toInstant(java.time.ZoneOffset.UTC).toEpochMilli() }
        val sel = L.pickEven(ts, 10, L.STEP_MS).map { ts[it] }
        println("KTLX gaps (min): ${gapsMin(sel).map { "%.1f".format(it) }}")
        assertEquals(ts.takeLast(10), sel)
        // clear air: 10-min volumes → the grid widens to the radar's cadence, still 6 frames for a 6-loop
        val ca = (0 until 8).map { m(it * 10.0 + 0.3 * (it % 2)) }
        assertEquals(ca.takeLast(6), L.pickEven(ca, 6, L.STEP_MS).map { ca[it] })
        // fewer scans than frames: everything once, never padded with duplicates
        assertEquals(listOf(0, 1, 2), L.pickEven(listOf(m(0.0), m(5.0), m(10.0)), 10, L.STEP_MS))
        assertEquals(listOf(0), L.pickEven(listOf(m(1.0)), 10, L.STEP_MS)); assertTrue(L.pickEven(emptyList(), 10, L.STEP_MS).isEmpty())
        assertEquals(listOf(2), L.pickEven(listOf(m(0.0), m(5.0), m(10.0)), 1, L.STEP_MS))
    }

    @Test fun selectionStableAsSweepsArrive() {
        // 1-min TDWR: each new sweep must not reshuffle the older frames (no re-render/re-upload churn)
        var changed = 0
        var prev: Set<Long>? = null
        for (now in 40..80) {
            val ts = (0..now).map { m(it.toDouble()) }; val sel = L.pickEven(ts, 10, L.STEP_MS).map { ts[it] }.toSet()
            prev?.let { p -> changed += (sel - p).size }
            prev = sel
        }
        println("41 new sweeps → $changed frame changes (newest + grid roll-over)")
        assertTrue("churn $changed", changed <= 41 * 2 + 10)
    }

    @Test fun pacingSchedule() {
        val ts = (0 until 10).map { m(it * 4.5) }
        // 0.7.4-r2 (William's RadarScope side-by-side): Slow 0.6 s / Normal 0.3 s / Fast 0.18 s, newest held 1.5 s, no
        // extra hold on the oldest frame (v0.6.0–0.7.4: 1.5 / 1.0 / 0.6 s, 3 s, oldest ≥ 800 ms; 0.3.3–0.5.0: 0.9 / 0.5 / 0.3 s, 2 s)
        assertEquals(List(9) { 300L } + 1500L, L.schedule(ts, L.speedMs(1), L.STEP_MS))   // Normal
        assertEquals(List(9) { 180L } + 1500L, L.schedule(ts, L.speedMs(2), L.STEP_MS))   // Fast
        assertEquals(List(9) { 600L } + 1500L, L.schedule(ts, L.speedMs(0), L.STEP_MS))   // Slow
        assertEquals(listOf(600L, 300L, 180L), L.SPEEDS.map { it.second })
        assertEquals(1500L, L.DWELL_MS)
        println("Normal 10-frame cycle ${L.schedule(ts, 500, L.STEP_MS).sum()} ms (v0.3.2: ${9 * 650 + 1800} ms)")
        // proportional: a 9-min data gap is shown 1.5× (clamped), a 2-min one 0.75×
        val gap = listOf(m(0.0), m(4.5), m(13.5), m(15.5), m(20.0))
        assertEquals(listOf(500L, 750L, 375L, 500L, L.DWELL_MS), L.schedule(gap, 500, L.STEP_MS))   // r2: oldest not held (0.7.4: 800)
        assertEquals(listOf(500L, 500L, 500L, 500L, L.DWELL_MS), L.schedule(gap, 500, L.STEP_MS, proportional = false))
        assertEquals(listOf(L.DWELL_MS), L.schedule(listOf(m(0.0)), 500, L.STEP_MS))
        // crossfade is off by default and never longer than half a frame
        assertEquals(0L, L.fadeMs(false, 500)); assertEquals(400L, L.fadeMs(true, 900)); assertEquals(150L, L.fadeMs(true, 300))   // v0.6.0: cap 400 ms (was 250)
        assertEquals(400L, L.fadeMs(true, 1000)); assertEquals(300L, L.fadeMs(true, 600))
    }

    @Test fun playerFollowsScanWhenListChanges() {
        val a = listOf(m(0.0), m(4.5), m(9.0), m(13.5))
        assertEquals(3, L.follow(m(13.5), a)); assertEquals(1, L.follow(m(4.5), a))
        val b = a.drop(1) + m(18.0)                  // a new volume: the frame on screen keeps its place by time
        assertEquals(2, L.follow(m(13.5), b)); assertEquals(0, L.follow(m(0.0), b)); assertEquals(1, L.follow(m(10.0), b))
        assertEquals(b.size - 1, L.follow(null, b)); assertEquals(-1, L.follow(m(1.0), emptyList()))
        // v0.3.6: the source-text checks on MainActivity/RadarMap were removed (review: replace source-regex tests)
    }

    // ---------------- real data: today's storms (public NOAA files saved on the box) ----------------
    private val dir = File("${Fix.L2}/today")
    private val out = File("/workspace/radar/l2-verify/v033/frames").apply { mkdirs() }
    private val yLat = 35.5067; private val yLon = -97.7625

    private fun frame(v: Volume, c: Cut, name: String, top: String, bottom: String) {
        val W = 540; val H = 540
        val t = L2.Tile(yLat + 0.55, yLat - 0.55, yLon - 0.68, yLon + 0.68, W, H)
        val mo = c.radials.first { it.moms[L2.REF] != null }.moms[L2.REF]!!
        L2.render(t, c, L2.REF, v.lat, v.lon, L2.lut(L2.REF, mo), L2.azIndex(c))
        val img = BufferedImage(W, H, BufferedImage.TYPE_INT_RGB); val g = img.createGraphics()
        g.color = Color(5, 7, 10); g.fillRect(0, 0, W, H)
        val ri = BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB); ri.setRGB(0, 0, W, H, t.px, 0, W); g.drawImage(ri, 0, 0, null)
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        val yx = W / 2; val yy = H / 2
        g.color = Color.WHITE; g.fillOval(yx - 4, yy - 4, 8, 8); g.font = Font(Font.SANS_SERIF, Font.BOLD, 13); g.drawString("Yukon", yx + 7, yy + 4)
        g.color = Color(0, 0, 0, 170); g.fillRect(0, 0, W, 26); g.fillRect(0, H - 24, W, 24)
        g.color = Color(0xFF, 0xD8, 0x4A); g.font = Font(Font.SANS_SERIF, Font.BOLD, 15); g.drawString(top, 8, 18)
        g.color = Color(0xD0, 0xD8, 0xE8); g.font = Font(Font.SANS_SERIF, Font.PLAIN, 12); g.drawString(bottom, 8, H - 8)
        g.dispose(); ImageIO.write(img, "png", File(out, name))
    }

    private data class Scan(val v: Volume, val c: Cut, val file: String)

    @Test fun todaysStormsMedia() {
        val tokc = dir.listFiles { f -> f.name.startsWith("TOKC_") }?.sortedBy { it.name } ?: emptyList()
        val ktlx = dir.listFiles { f -> f.name.startsWith("KTLX") }?.sortedBy { it.name } ?: emptyList()
        Fix.require(tokc.size >= 6 && ktlx.size >= 10)
        val manifest = org.json.JSONObject()
        // TOKC: every 0.5° REF sweep in the saved tgftp files
        val ts = ArrayList<Scan>()
        for (f in tokc) { val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(f.readBytes()); L2.sweepsNear(p.vol, 0.5f, L2.REF).forEach { ts += Scan(p.vol, it, f.name) } }
        val all = ts.sortedBy { it.c.t1 }.distinctBy { it.c.t1 / 30_000 }
        println("TOKC sweeps: ${all.size}, ${all.map { Logic.ct(it.c.t1).removeSuffix(" CT") }}")
        // v0.3.2 selection: live cur+prev files, then older files newest-first until ≥ n sweeps, last n frames
        val n = 10
        val byFile = all.groupBy { it.file }; val files = byFile.keys.sorted()
        val used = ArrayList(files.takeLast(2)); var have = used.sumOf { byFile[it]!!.size }
        for (f in files.dropLast(2).reversed()) { if (have >= n) break; used += f; have += byFile[f]!!.size }
        val oldSel = all.filter { it.file in used }.takeLast(n)
        val newIdx = L.pickEven(all.map { it.c.t1 }, n, L.STEP_MS); val newSel = newIdx.map { all[it] }
        fun desc(s: List<Scan>) = s.map { Logic.ct(it.c.t1).removeSuffix(" CT") } + " gaps " + gapsMin(s.map { it.c.t1 }).map { "%.1f".format(it) }
        println("TOKC v0.3.2 frames: ${desc(oldSel)}"); println("TOKC v0.3.3 frames: ${desc(newSel)}")
        val g = gapsMin(newSel.map { it.c.t1 }).dropLast(1); assertTrue(g.max() / g.min() < 1.3)
        assertTrue(gapsMin(oldSel.map { it.c.t1 }).all { it < 2.0 })                       // v0.3.2 repro: a ~10-min loop of 1-min scans
        // KTLX: one 0.5° sweep per volume (first 4 MB of each archive file)
        val ks = ktlx.mapNotNull { f -> val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(f.readBytes()); L2.pickCut(p.vol, 0.5f, L2.REF)?.let { Scan(p.vol, it, f.name) } }.sortedBy { it.c.t1 }
        val kSel = L.pickEven(ks.map { it.c.t1 }, n, L.STEP_MS).map { ks[it] }
        println("KTLX v0.3.3 frames: ${desc(kSel)}")
        fun export(tag: String, label: String, sel: List<Scan>, durs: List<Long>) {
            val arr = org.json.JSONArray()
            sel.forEachIndexed { i, s -> val name = "${tag}_%02d.png".format(i)
                frame(s.v, s.c, name, "$label  ${i + 1}/${sel.size}  ${Logic.ct(s.c.t1)}",
                    "REF ${"%.1f".format(s.c.el)}° · public NOAA ${s.file} · shown ${durs[i]} ms")
                arr.put(org.json.JSONObject().put("png", name).put("scan_ct", Logic.ct(s.c.t1)).put("ms", durs[i])) }
            manifest.put(tag, arr)
        }
        export("tokc_v032", "TOKC v0.3.2", oldSel, oldSel.indices.map { if (it == oldSel.size - 1) 1800L else 650L })
        export("tokc_v033", "TOKC v0.3.3", newSel, L.schedule(newSel.map { it.c.t1 }, L.speedMs(1), L.STEP_MS))
        export("ktlx_v033", "KTLX v0.3.3", kSel, L.schedule(kSel.map { it.c.t1 }, L.speedMs(1), L.STEP_MS))
        File(out, "manifest.json").writeText(manifest.toString(1))
    }
}
