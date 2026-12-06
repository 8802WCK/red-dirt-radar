package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** v0.3.5: loop gap after a skipped TDWR file, All-mode track style, first-run Smart default.
 *  Real-data tests use public NWS tgftp TOKC Level II files from Nov 2 2026 1:38–2:20 PM CT in /workspace/l2/v035
 *  (skipped when absent). */
class V035Test {
    private val L = Logic.Loop
    private val l2 = File("${Fix.L2}/v035")
    private fun hm(t: Long) = Logic.ct(t).removeSuffix(" CT")
    private fun files() = l2.listFiles { f -> f.name.startsWith("TOKC_") }?.sortedBy { it.name } ?: emptyList()
    private fun sweeps(f: File) = L2.Parser(L2Live.keepFor(0.5f)).also { it.feed(f.readBytes()) }.let { p -> L2.sweepsNear(p.vol, 0.5f, L2.REF).map { it.t1 } }

    /** Fake tgftp: `avail` = files listed in dir.list right now, with how many bytes exist (the newest file grows). */
    private class FakeTgftp(val dir: File) {
        val avail = LinkedHashMap<String, Int>(); var bytesServed = 0L
        val text: suspend (String) -> String = { avail.entries.joinToString("\n") { "${it.value} ${it.key}" } }
        val range: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b ->
            val n = u.substringAfterLast('/'); val lim = avail[n] ?: throw RuntimeException("404 $n")
            val all = File(dir, n).readBytes()
            val out = if (a >= lim) ByteArray(0) else all.copyOfRange(a.toInt(), minOf(lim.toLong(), b + 1).toInt())
            bytesServed += out.size; out to lim.toLong() }
        fun show(name: String, frac: Double = 1.0) { avail[name] = (File(dir, name).length() * frac).toInt() }
    }

    private fun maxGapMin(ts: List<Long>) = ts.zipWithNext { a, b -> (b - a) / 60_000.0 }.maxOrNull() ?: 0.0
    private fun pickTs(ts: List<Long>) = L.pickEven(ts, 10, L.STEP_MS).map { ts[it] }

    /** William's 2:05 PM loop: reproduce the 1:55 → 2:05 jump (a whole file missing from the frames) and show the
     *  v0.3.5 live/backfill logic keeps the 1:56–2:01 file after a poll pause, without downloading anything twice. */
    @Test fun pausedPollKeepsSkippedFile() = runBlocking {
        val fs = files(); Fix.require(fs.size >= 6)
        val names = fs.map { it.name }
        // what the phone had: every sweep except the 195609 file → grid jumps 1:55 → 2:05
        val without = fs.filter { it.name != "TOKC_20261102_195609.bz2" }.flatMap { sweeps(it) }.sorted().distinctBy { it / 30_000 }
        val upto205 = without.filter { hm(it) != "" }.let { ts -> ts.subList(0, ts.indexOfFirst { hm(it) == "2:05 PM" } + 1) }
        val bad = pickTs(upto205); val step = L.stepFor(upto205, L.STEP_MS)
        val holeGaps = L.gaps(bad, step)
        println("v0.3.4 frames without 195609: ${bad.map { hm(it) }} gap=${maxGapMin(bad)} step=${step/60000.0} gaps=$holeGaps")
        // Real gap assertion (not bad.size >= 2). With k==0 empty-slot retry the jump is ~7 min (1:55→2:02),
        // not the old 10-min 1:55→2:05; still must be an isGap (>1.5 steps) so a regression that hides holes fails.
        assertTrue("reproduces a real grid hole without 195609 (gap=${maxGapMin(bad)})", holeGaps.isNotEmpty())
        assertTrue("hole ≥ 1.5 grid steps", maxGapMin(bad) > 1.5 * step / 60_000.0)

        val net = FakeTgftp(l2)
        val lv = L2Live("TOKC", 0.5f, { throw RuntimeException("no whole-file fetch on tgftp") }, net.text, net.range)
        // 1:55 PM CT: app open, polling; 195009 is the growing newest file
        names.take(3).forEach { net.show(it) }; net.show(names[2], 0.85)
        lv.step(); lv.backfill(10, spanMs = 10 * 270_000L)
        // app paused (screen off) for > 6 min, resumes at ~2:05 PM: 195609 done, 200209 growing
        net.show(names[2]); net.show(names[3]); net.show(names[4], 0.7)
        lv.step(); lv.backfill(10, spanMs = 10 * 270_000L)
        val ts = lv.frames(L2.REF).map { it.third.t1 }.sorted()
        val sel = pickTs(ts); println("v0.3.5 frames after resume: ${sel.map { hm(it) }} (all ${ts.map { hm(it) }})")
        assertTrue("1:56–2:01 file is in the loop", ts.any { hm(it) in setOf("1:57 PM", "1:58 PM", "2:00 PM", "2:01 PM") })
        assertTrue("no interval above 1.6 steps", maxGapMin(sel) <= 1.6 * L.stepFor(ts, L.STEP_MS) / 60_000.0)
        // continuous polling across the next rollover: old live files become history, nothing is downloaded twice
        net.show(names[4]); net.show(names[5], 0.4); lv.step(); lv.backfill(10, spanMs = 10 * 270_000L)
        net.show(names[5]); net.show(names[6], 0.5); lv.step(); lv.backfill(10, spanMs = 10 * 270_000L)
        val ts2 = lv.frames(L2.REF).map { it.third.t1 }.sorted(); val sel2 = pickTs(ts2)
        println("after two rollovers: ${sel2.map { hm(it) }}; bytes served ${net.bytesServed / 1000} kB, refetched ${lv.refetched}")
        assertEquals(0L, lv.refetched)
        assertTrue(maxGapMin(sel2) <= 1.6 * L.stepFor(ts2, L.STEP_MS) / 60_000.0)
        val total = fs.take(7).sumOf { it.length() }
        assertTrue("each byte fetched at most once (${net.bytesServed} vs $total)", net.bytesServed <= total)
    }

    /** Upstream completeness: with every public file, the grid never leaves more than ~1.5 steps between frames. */
    @Test fun upstreamGridHasNoTenMinuteGap() {
        val fs = files(); Fix.require(fs.size >= 6)
        val all = fs.flatMap { sweeps(it) }.sorted().distinctBy { it / 30_000 }
        val step = L.stepFor(all, L.STEP_MS); var worst = 0.0
        for (i in all.indices) { if (all[i] < all.first() + 30 * 60_000) continue
            val ts = all.subList(0, i + 1); worst = maxOf(worst, maxGapMin(pickTs(ts))) }
        println("TOKC 0.5° sweeps: ${all.map { hm(it) }}; step ${step / 1000}s, worst grid gap ${"%.1f".format(worst)} min")
        assertTrue(worst <= 1.5 * step / 60_000.0 + 1.0)
    }

    @Test fun firstRunDefaultIsSmart() {
        val T = Logic.Tracks
        assertEquals(T.SMART, T.initialMode(null, null))          // fresh install
        assertEquals(T.SMART, T.initialMode(null, true))          // v0.3.3 tracks on
        assertEquals(T.OFF, T.initialMode(null, false))           // v0.3.3 tracks off
        assertEquals(T.ALL, T.initialMode(T.ALL, null))           // user picked All (chip / Layers)
        assertEquals(T.SMART, T.initialMode(7, null))             // junk
        // v0.3.6: a saved value only counts when the user set it (0.3.4/0.3.5 wrote it on every launch)
        assertEquals(T.SMART, T.startMode(T.ALL, false, null)); assertEquals(T.ALL, T.startMode(T.ALL, true, null))
        assertEquals(T.OFF, T.startMode(T.ALL, false, false)); assertEquals(T.OFF, T.startMode(T.OFF, true, true))
    }

    /** No dashed / blue / cone storm graphics anywhere; All mode is one faint thin white line per extra cell.
     *  v0.3.6: checks the style data RadarMap is built from (MapStyle), not the Kotlin source text. */
    @Test fun trackStyleAudit() { val T = Logic.Tracks
        val lines = MapStyle.STORM_LINES; val ids = lines.map { it.id } + MapStyle.STORM_CIRCLES.map { it.id }
        for (old in listOf("storm_fcpt", "storm_cone", "storm_unc", "storm_tick_all")) assertFalse(old, old in ids)
        assertTrue(lines.size >= 5)
        for (l in lines) assertTrue(l.id, l.color.lowercase() in setOf(MapStyle.WHITE, MapStyle.BLACK, MapStyle.MESO))
        for (c in MapStyle.STORM_CIRCLES) assertFalse(c.id, c.color.lowercase() == "#50c8ff")
        val all = lines.filter { it.sig == 0 }
        assertEquals(setOf("storm_fc_all", "storm_past_all"), all.map { it.id }.toSet())
        for (l in all) assertTrue(l.id, l.width <= 1f && l.opacity <= 0.45f && l.color == MapStyle.WHITE)
        // visibility per mode
        val off = MapStyle.stormVisibility(T.OFF, true); assertTrue(off.values.none { it })
        val smart = MapStyle.stormVisibility(T.SMART, false)
        assertTrue(smart.getValue("storm_fc") && !smart.getValue("storm_fc_all") && !smart.getValue("storm_past"))
        val allOn = MapStyle.stormVisibility(T.ALL, true); assertTrue(allOn.values.all { it })
    }


        /** Opt-in probes (-Dv035probe=1). */
    @Test fun gapProbe() { assumeTrue("opt-in 0.3.5 probe (run with -Pv035probe)", System.getProperty("v035probe") != null)
        val fs = l2.listFiles { f -> f.name.startsWith("TOKC_") }?.sortedBy { it.name } ?: emptyList(); Fix.require(fs.isNotEmpty())
        val byFile = LinkedHashMap<String, List<Long>>()
        for (f in fs) { val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(f.readBytes())
            byFile[f.name] = L2.sweepsNear(p.vol, 0.5f, L2.REF).map { it.t1 }
            println("${f.name}: ${byFile[f.name]!!.map { hm(it) }}  els=${p.vol.cuts.values.map { "%.1f".format(it.el) }.distinct()}") }
        val all = byFile.values.flatten().sorted().distinctBy { it / 30_000 }
        println("step=${L.stepFor(all, L.STEP_MS) / 1000}s")
        for (i in all.indices) { if (all[i] < all.first() + 30 * 60_000) continue
            val ts = all.subList(0, i + 1); val sel = L.pickEven(ts, 10, L.STEP_MS).map { ts[it] }
            println("newest ${hm(ts.last())}: ${sel.map { hm(it) }} gaps ${sel.zipWithNext { a, b -> "%.1f".format((b - a) / 60_000.0) }}") }
    }

    @Test fun incrementalProbe() { assumeTrue("opt-in 0.3.5 probe (run with -Pv035probe)", System.getProperty("v035probe") != null)
        for (name in listOf("TOKC_20261102_195009.bz2", "TOKC_20261102_195609.bz2", "TOKC_20261102_200209.bz2")) {
            val b = File(l2, name).takeIf { it.exists() }?.readBytes() ?: continue
            for (piece in listOf(2_000_000, 80_000, 17_000)) {
                val p = L2.Parser(L2Live.keepFor(0.5f)); var off = 0; var err: String? = null
                while (off < b.size) { val e = minOf(b.size, off + piece)
                    try { p.feed(b.copyOfRange(off, e)) } catch (x: Throwable) { if (err == null) err = "${x.javaClass.simpleName}: ${x.message} @${off}" }
                    off = e }
                println("$name piece=$piece sweeps=${L2.sweepsNear(p.vol, 0.5f, L2.REF).map { hm(it.t1) }} err=$err cuts=${p.vol.cuts.size}")
            }
        }
    }

    @Test fun renderProbe() { assumeTrue("opt-in 0.3.5 probe (run with -Pv035probe)", System.getProperty("v035probe") != null)
        val f = File(l2, "TOKC_20261102_200209.bz2"); assumeTrue("probe volume ${f.name} not on this machine", f.exists())
        val p = L2.Parser(L2Live.keepFor(0.5f)); p.feed(f.readBytes())
        val c = L2.sweepsNear(p.vol, 0.5f, L2.REF).first { hm(it.t1) == "2:05 PM" }
        val out = File("/tmp/v035probe").apply { mkdirs() }
        for ((nm, z) in listOf("z75" to 0.9, "z9" to 0.25)) {
            val W = 1000; val H = 1000; val t = L2.Tile(35.47 + z, 35.47 - z, -97.6 - z * 1.23, -97.6 + z * 1.23, W, H)
            val mo = c.radials.first { it.moms[L2.REF] != null }.moms[L2.REF]!!
            L2.render(t, c, L2.REF, p.vol.lat, p.vol.lon, L2.lut(L2.REF, mo), L2.azIndex(c))
            val img = java.awt.image.BufferedImage(W, H, java.awt.image.BufferedImage.TYPE_INT_RGB); val g = img.createGraphics()
            g.color = java.awt.Color(0x12, 0x15, 0x1b); g.fillRect(0, 0, W, H)
            val ri = java.awt.image.BufferedImage(W, H, java.awt.image.BufferedImage.TYPE_INT_ARGB); ri.setRGB(0, 0, W, H, t.px, 0, W); g.drawImage(ri, 0, 0, null); g.dispose()
            javax.imageio.ImageIO.write(img, "png", File(out, "tokc_205_$nm.png"))
        }
    }
}
