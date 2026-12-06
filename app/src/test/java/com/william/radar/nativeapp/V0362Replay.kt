package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** v0.3.6.2: replay of the real TOKC files saved from NWS tgftp on the evening of Nov 2 2026 (volumes starting
 *  5:56–7:10 PM CT, fixtures l2/v0362/tgftp) on a virtual clock through L2Live + the RadarVm poll logic (pickEven, holes, HoleRetry,
 *  backfill with the hole). Each file grows record by record: a record is on tgftp `lat` after its last radial (measured
 *  20–24 s tonight), a new name is in dir.list `dirLag` after the file starts (measured 9–24 s). Times are CT. */
class V0362Replay {
    val dir = File(Fix.L2, "v0362/tgftp")
    companion object {
        val FMT: java.time.format.DateTimeFormatter = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
        val ZONE: java.time.ZoneId = java.time.ZoneId.of("America/Chicago")
        fun ms(s: String) = java.time.LocalDateTime.parse(s, FMT).toInstant(java.time.ZoneOffset.UTC).toEpochMilli()
        fun ct(t: Long): String = java.time.Instant.ofEpochMilli(t).atZone(ZONE).format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"))
        /** Nov 2 2026, h:m:s CT → epoch ms. */
        fun at(hms: String) = java.time.LocalDateTime.parse("2026-11-02T$hms").atZone(ZONE).toInstant().toEpochMilli()
        private var cache: List<F>? = null
    }
    /** One tgftp file: bytes, the byte end of each LDM record and the newest radial time after it. */
    class F(val name: String, val start: Long, val bytes: ByteArray, val recEnd: List<Int>, val recT: List<Long>)
    fun load(): List<F> = cache ?: dir.listFiles()!!.filter { it.name.endsWith(".bz2") }.sortedBy { it.name }.map { f ->
        val b = f.readBytes(); val recs = V036Test.split(b); val p = L2.Parser(L2Live.keepFor(0.5f)); var off = 0
        val ends = ArrayList<Int>(); val ts = ArrayList<Long>()
        for (r in recs) { p.feed(r); off += r.size; ends += off; ts += (p.vol.cuts.values.maxOfOrNull { it.t1 } ?: 0L) }
        F(f.name, ms(f.name.removePrefix("TOKC_").removeSuffix(".bz2")), b, ends, ts) }.also { cache = it }

    class Cfg(val lat: Long = 20_000L, val dirLag: Long = 24_000L, val failP: Double = 0.0, val bytesPerSec: Double = 0.0,
              val pauses: List<Pair<String, String>> = emptyList(), val seed: Long = 1, val quiet: Boolean = true,
              val start: String = "18:30:00", val end: String = "18:50:00", val want: String = "18:46:50")
    /** Result of one replay: the live object (still wired to the fake network at `now`), the loop at `want`. */
    class Sim(val lv: L2Live, val atWant: List<Cut>, val anomalies: List<String>, val text: String, val net: SimNet, val n: Int = 9) {
        val gridStep get() = Logic.Loop.stepFor(lv.frames(L2.REF).map { it.third.t1 }, Logic.Loop.STEP_MS)
        fun picked(): List<Cut> { val all = lv.frames(L2.REF); return Logic.Loop.pickEven(all.map { it.third.t1 }, n, Logic.Loop.STEP_MS).map { all[it].third } }
    }
    class SimNet { var now = 0L; var requests = 0; var bytes = 0L }

    fun run(fs: List<F>, cfg: Cfg): Sim = runBlocking {
        val o = StringBuilder("===== cold start ${cfg.start} CT, latency ${cfg.lat / 1000}s, dir.list lag ${cfg.dirLag / 1000}s fail ${cfg.failP} rate ${cfg.bytesPerSec} pauses ${cfg.pauses} seed ${cfg.seed}\n")
        val net = SimNet().apply { now = at(cfg.start) }; val end = at(cfg.end) + if (cfg.end == cfg.want) RadarVm.L2_MS else 0L
        val rnd = java.util.Random(cfg.seed)
        fun size(f: F): Int { var n = 24; for (j in f.recEnd.indices) if (f.recT[j] + cfg.lat <= net.now) n = f.recEnd[j]; return n }
        fun listed() = fs.filter { it.start + cfg.dirLag <= net.now }
        val text: suspend (String) -> String = { _ -> net.now += 300; if (rnd.nextDouble() < cfg.failP) throw java.io.IOException("timeout dir.list")
            listed().joinToString("\n") { "${size(it)} ${it.name}" } }
        val range: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b ->
            val f = fs.first { it.name == u.substringAfterLast('/') }
            if (f !in listed()) throw HttpError(404)
            if (rnd.nextDouble() < cfg.failP) { net.now += 5_000; throw java.io.IOException("timeout") }
            val sz = size(f); net.requests++
            val r = if (a >= sz) ByteArray(0) to a else f.bytes.copyOfRange(a.toInt(), minOf(sz.toLong(), b + 1).toInt()) to sz.toLong()
            net.bytes += r.first.size
            if (cfg.bytesPerSec > 0) net.now += (r.first.size / cfg.bytesPerSec * 1000).toLong() + 300
            r }
        val lv = L2Live("TOKC", 0.5f, { throw HttpError(404) }, text, range, clock = { net.now })
        val N = 9; val holeRetry = Logic.Loop.HoleRetry(); var lastCur = -1; var lastSpan = 0L; var sig = false
        var lastLine = ""; var atWant: List<Cut>? = null; val anomalies = ArrayList<String>()
        val want = at(cfg.want)
        while (net.now < end) {
            val paused = cfg.pauses.any { (a, b) -> net.now >= at(a) && net.now < at(b) }
            if (!paused) try {
                lv.step()
                val all0 = lv.frames(L2.REF)
                val picked0 = Logic.Loop.pickEven(all0.map { it.third.t1 }, N, Logic.Loop.STEP_MS).map { all0[it].third.t1 }
                val grid = Logic.Loop.stepFor(all0.map { it.third.t1 }, Logic.Loop.STEP_MS); val span = Logic.Loop.backfillSpan(N, grid)
                lv.loopSpanMs = span + grid
                // as RadarVm: holes before the live pair, one retry a minute, 5 per hole, the hole handed to backfill
                val hole = Logic.Loop.holes(picked0, grid, lv.liveOldestMs() ?: Long.MAX_VALUE).firstOrNull { holeRetry.shouldTry(it, net.now) }
                if (lv.cur?.num != lastCur || !sig || hole != null || span > lastSpan) {
                    lv.backfill(N - 1, spanMs = span, hole = hole); lastCur = lv.cur?.num ?: -1; sig = true; lastSpan = span }
                val all = lv.frames(L2.REF)
                val p = Logic.Loop.pickEven(all.map { it.third.t1 }, N, Logic.Loop.STEP_MS).map { all[it] }
                val picked = p.map { it.third.t1 }
                for ((_, _, c) in p) if (!L2.fullSweep(c) || c.radials.size < 355) anomalies += "${cfg.seed}/${cfg.start} ${ct(net.now)}: partial frame ${ct(c.t1)} #${c.elNum} ${c.radials.size} radials"
                val gaps = Logic.Loop.gaps(picked, grid)
                if (net.now >= want && gaps.isNotEmpty()) anomalies += "${cfg.seed}/${cfg.start} ${ct(net.now)}: gaps " + gaps.joinToString { ct(it.first) + "–" + ct(it.second) }
                if (net.now >= want && atWant == null) atWant = p.map { it.third }
                val line = p.joinToString(" ") { (_, _, c) -> "${ct(c.t1).substring(0, 5)}#${c.elNum}" } +
                    "  gaps=" + gaps.joinToString { ct(it.first).substring(0, 5) + "–" + ct(it.second).substring(0, 5) } + " grid=${grid / 1000}s n=${p.size}"
                if (line != lastLine && !cfg.quiet) { o.append("${ct(net.now)} cur=${lv.cur?.keys?.first()?.substring(14, 20)} prev=${lv.prev?.keys?.first()?.substring(14, 20)} hist=${lv.hist.keys.joinToString(",") { it.substring(9) }}\n   $line\n"); lastLine = line }
            } catch (e: Exception) { if (!cfg.quiet) o.append("${ct(net.now)} poll failed: ${e.message}\n") }
            if (net.now >= want && cfg.end == cfg.want) break
            net.now += RadarVm.L2_MS
        }
        if (!cfg.quiet) o.append("log tail:\n  " + lv.log.last(40).joinToString("\n  ") + "\n")
        Sim(lv, atWant ?: emptyList(), anomalies, o.toString(), net)
    }

    /** Randomised replays (latency, dir.list lag, failures, slow network, pauses, cold start time): no partial frame, ever,
     *  and no loop gap at William's 6:46:50 PM CT moment. STRESS_N runs (default 8; 60 were run for the 0.3.6.2 report). */
    @Test fun stress() {
        Fix.require("TOKC tgftp files Nov 2 2026 6:16–6:52 PM CT", dir.isDirectory)
        val fs = load(); val rnd = java.util.Random(7); val all = ArrayList<String>()
        repeat((System.getProperty("stressN") ?: System.getenv("STRESS_N") ?: "8").toInt()) { k ->
            val st = "18:%02d:%02d".format(30 + rnd.nextInt(17), rnd.nextInt(60))
            val ps = if (rnd.nextBoolean()) emptyList() else { val a = 31 + rnd.nextInt(14); listOf("18:%02d:%02d".format(a, rnd.nextInt(60)) to "18:%02d:%02d".format(minOf(46, a + 1 + rnd.nextInt(8)), rnd.nextInt(60))) }
            val cfg = Cfg(lat = 15_000L + rnd.nextInt(60_000), dirLag = 5_000L + rnd.nextInt(60_000), failP = listOf(0.0, 0.1, 0.3)[rnd.nextInt(3)],
                bytesPerSec = listOf(0.0, 100_000.0, 400_000.0, 2_000_000.0)[rnd.nextInt(4)], pauses = ps, seed = k.toLong(), start = st)
            all += run(fs, cfg).anomalies
        }
        if (all.isNotEmpty()) File("build/v0362-stress.txt").writeText(all.joinToString("\n"))
        assertEquals("anomalies (see build/v0362-stress.txt): ${all.take(3)}", 0, all.size)
    }
}
