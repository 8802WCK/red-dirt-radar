package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** v0.3.6 (T5): 3 hours of a fake chunks + archive bucket (NEXRAD) and a fake tgftp (TDWR) on a virtual clock, seeded.
 *  Pauses of 0–90 min, archive lag 0–8 min, random 404s / timeouts. Drives L2Live the way RadarVm does (10-s polls,
 *  backfill after a new volume / a span change / a hole retry once a minute) and after every poll checks:
 *  ≤ 2 failed polls in a row; no loop gap over 1.5 grid steps (2.0 for the newest interval, v0.3.6.1) after the poll + backfill unless
 *  upstream has that gap too; nothing held is downloaded again (refetched 0, no archive fetch of a held volume); hist.size ≤ frames + 2 and
 *  ≤ 25 MB of history. Synthetic volumes (Synth): no real data is needed and the run takes a few seconds. */
class V036SimTest {
    private val N = 10
    // injected faults hit ~2 % of requests; a poll makes several, so 3 failed polls in a row happen by chance about once
    // per run. After 2 failed polls in a row the next poll gets no injected fault, so "≤ 2 in a row" tests the app, not luck.
    private class Stats { var endPauses = 0; var polls = 0; var failed = 0; var maxFailRun = 0; var checks = 0; var pauses = 0; var worstGapSteps = 0.0
        var maxHist = 0; var maxHistBytes = 0L; val violations = ArrayList<String>() }

    private class Flaky(val rnd: java.util.Random, val p: Double) {
        var on = true; var injected = 0
        fun maybe() { if (on && rnd.nextDouble() < p) { injected++; if (rnd.nextBoolean()) throw HttpError(if (rnd.nextBoolean()) 404 else 503) else throw java.net.SocketTimeoutException("timeout (injected)") } }
    }

    // ---------------- NEXRAD: chunks bucket + archive ----------------
    @Test fun nexradThreeHours() { for (seed in listOf(1, 2, 3)) nexrad(seed) }
    private fun nexrad(seed: Int) = runBlocking {
        val t0 = System.nanoTime(); val rnd = java.util.Random(seed.toLong())
        val start = 1_793_620_800_000L   // 2026-11-02 12:00 UTC (synthetic)
        val volMs = 270_000L; val nVol = (3 * 3600_000L / volMs).toInt() + 25
        val vStart = (0 until nVol).map { start - 20 * volMs + it * volMs }               // volumes start 90 min before the run
        val recs = vStart.map { Synth.records("KTLX", Synth.nexradCuts(it, volMs), radials = 360, gates = 8, perRecord = 120) }
        val chunks = vStart.indices.map { Synth.chunks("KTLX", vStart[it], recs[it]) }
        val lag = vStart.map { (rnd.nextDouble() * 8 * 60_000).toLong() }
        val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(java.time.ZoneOffset.UTC)
        val fb = V036Test.FakeBuckets("KTLX")
        for (i in vStart.indices) { fb.vols[i + 1] = fmt.format(java.time.Instant.ofEpochMilli(vStart[i])) to chunks[i]
            fb.archive[fb.archiveKey(fmt.format(java.time.Instant.ofEpochMilli(vStart[i])))] = Synth.file("KTLX", vStart[i], recs[i]) }
        var now = start
        val volEnd = vStart.indices.map { vStart[it] + volMs }
        fun archived(i: Int) = volEnd[i] + lag[i] <= now
        fb.listingFilter = { k, _ -> val i = vStart.indexOfFirst { fb.archiveKey(fmt.format(java.time.Instant.ofEpochMilli(it))) == k }; i >= 0 && archived(i) }
        fun publish() { for (i in vStart.indices) { val v = i + 1
            val n = recs[i].count { it.t1 + 8_000 <= now }                                    // a chunk is up ~8 s after its last radial
            // the bucket keeps ~ the last 2 h of volumes
            if (n > 0 && vStart[i] >= now - 2 * 3600_000L) fb.avail[v] = n else fb.avail.remove(v) } }
        val flaky = Flaky(rnd, 0.02)
        val fetch: suspend (String) -> ByteArray = { flaky.maybe(); fb.fetch(it) }
        val text: suspend (String) -> String = { flaky.maybe(); fb.text(it) }
        val range: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b -> flaky.maybe(); fb.range(u, a, b) }
        val lv = L2Live("KTLX", 0.5f, fetch, text, range, clock = { now })
        // upstream frames: volume i's 0.5° sweep (first cut) is reachable if archived, or if it is one of the two newest chunk
        // volumes (the live pair; older chunk volumes are not a backfill source, see the report)
        fun upstream(): List<Long> = vStart.indices.filter { archived(it) || (fb.avail[it + 1] ?: 0) >= 3 && it + 1 >= (fb.avail.keys.maxOrNull() ?: 0) - 1 }.map { Synth.nexradCuts(vStart[it], volMs)[0].t1 }
        val s = run(lv, rnd, { now }, { now = it }, ::publish, ::upstream, flaky, fb.archiveFetched, "NEXRAD seed $seed")
        println("T5 NEXRAD seed $seed: ${s.polls} polls, ${s.pauses} pauses, ${flaky.injected} injected failures, worst fail run ${s.maxFailRun}, " +
            "worst gap ${"%.2f".format(s.worstGapSteps)} steps, hist ≤ ${s.maxHist} (${s.maxHistBytes / 1000} kB), downloaded ${lv.downloaded / 1000} kB, " +
            "pauses after E ${s.endPauses}, archive ${lv.archiveBytes / 1000} kB, refetched ${lv.refetched}, jumps ${lv.jumped}, ${(System.nanoTime() - t0) / 1_000_000} ms")
        assertTrue(s.violations.take(8).joinToString("\n"), s.violations.isEmpty())
        assertTrue("no pause started right after an E chunk", s.endPauses >= 1)
        assertTrue("run took too long", (System.nanoTime() - t0) / 1_000_000 < 10_000)
    }

    // ---------------- TDWR: tgftp ----------------
    @Test fun tdwrThreeHours() { for (seed in listOf(1, 2, 3)) tdwr(seed) }
    private fun tdwr(seed: Int) = runBlocking {
        val t0 = System.nanoTime(); val rnd = java.util.Random(seed.toLong() + 100)
        val start = 1_793_620_800_000L; val fileMs = 360_000L
        val nF = (3 * 3600_000L / fileMs).toInt() + 20
        val fStart = (0 until nF).map { start - 18 * fileMs + it * fileMs }
        // v0.3.8.1: 72 radials (was 360) — same cut times/els; was the 2.5× sim slowdown (bzip2+parse), not the assertions
        val recs = fStart.map { Synth.records("TOKC", Synth.tdwrCuts(it, 5, 60_000L), radials = 72, gates = 8, perRecord = 72) }
        val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(java.time.ZoneOffset.UTC)
        val names = fStart.map { "TOKC_" + fmt.format(java.time.Instant.ofEpochMilli(it)) + ".bz2" }
        val files = names.indices.associate { names[it] to Synth.file("TOKC", fStart[it], recs[it]) }
        val tg = V036Test.FakeTgftp(files)
        var now = start
        fun publish() { tg.listed.clear()
            for (i in names.indices) { if (fStart[i] > now || fStart[i] < now - 100 * 60_000L) continue   // tgftp keeps ~100 min
                tg.listed += names[i]
                val upTo = recs[i].takeWhile { it.t1 + 10_000 <= now }.sumOf { it.bytes.size } + 24
                tg.limit[names[i]] = minOf(files.getValue(names[i]).size, upTo) } }
        val flaky = Flaky(rnd, 0.02)
        val text: suspend (String) -> String = { flaky.maybe(); tg.text(it) }
        val range: suspend (String, Long, Long) -> Pair<ByteArray, Long?> = { u, a, b -> flaky.maybe(); tg.range(u, a, b) }
        val lv = L2Live("TOKC", 0.5f, tg.fetch, text, range, clock = { now })
        fun upstream(): List<Long> = names.indices.filter { names[it] in tg.listed }.flatMap { i -> Synth.tdwrCuts(fStart[i], 5, 60_000L).filter { it.el == 0.5f && it.t1 + 10_000 <= now }.map { it.t1 } }
        val s = run(lv, rnd, { now }, { now = it }, ::publish, ::upstream, flaky, null, "TDWR seed $seed")
        println("T5 TDWR seed $seed: ${s.polls} polls, ${s.pauses} pauses, ${flaky.injected} injected failures, worst fail run ${s.maxFailRun}, " +
            "worst gap ${"%.2f".format(s.worstGapSteps)} steps, hist ≤ ${s.maxHist} (${s.maxHistBytes / 1000} kB), downloaded ${lv.downloaded / 1000} kB, refetched ${lv.refetched}, " +
            "${(System.nanoTime() - t0) / 1_000_000} ms")
        assertTrue(s.violations.take(8).joinToString("\n"), s.violations.isEmpty())
        assertTrue("run took too long", (System.nanoTime() - t0) / 1_000_000 < 10_000)
    }

    /** RadarVm's poll loop on a virtual clock. */
    private suspend fun run(lv: L2Live, rnd: java.util.Random, now: () -> Long, setNow: (Long) -> Unit, publish: () -> Unit,
                            upstream: () -> List<Long>, flaky: Flaky, archiveFetched: List<String>?, name: String): Stats {
        val s = Stats(); val end = now() + 3 * 3600_000L
        val holeRetry = Logic.Loop.HoleRetry(); var lastCur = -2; var lastSpan = 0L; var lastCurKey = ""
        var failRun = 0; var organic = 0; var nextPause = now() + (5 + rnd.nextInt(30)) * 60_000L
        var wasEnded = false
        val held = HashSet<String>()                 // volume starts held (live or history) before each poll
        while (now() < end) {
            if (now() >= nextPause) { s.pauses++; setNow(now() + (rnd.nextDouble() * 90 * 60_000).toLong()); nextPause = now() + (10 + rnd.nextInt(40)) * 60_000L }
            flaky.on = failRun < 2; publish(); s.polls++
            held.clear(); held += lv.hist.filterValues { it.data.isNotEmpty() }.keys; listOfNotNull(lv.cur, lv.prev).filter { it.ended || L2.sweepsNear(it.vol, 0.5f, L2.REF).isNotEmpty() }   // held = has a frame
                .forEach { v -> v.keys.firstOrNull()?.let { held += L2Live.startOf(it) } }
            val archBefore = archiveFetched?.size ?: 0; val injBefore = flaky.injected
            try {
                lv.step()
                val times = { lv.frames(L2.REF).map { it.third.t1 } }
                val grid = Logic.Loop.stepFor(times(), Logic.Loop.STEP_MS); val span = Logic.Loop.backfillSpan(N, grid)
                lv.loopSpanMs = span + grid
                val pk = { val t = times(); Logic.Loop.pickEven(t, N, Logic.Loop.STEP_MS).map { t[it] }.sorted() }
                val hole = Logic.Loop.holes(pk(), grid, lv.liveOldestMs() ?: Long.MAX_VALUE).firstOrNull { holeRetry.shouldTry(it, now()) }
                val curKey = lv.cur?.keys?.firstOrNull() ?: ""
                if (curKey != lastCurKey || hole != null || span > lastSpan) {
                    // v0.3.8.1: pass hole so retries actually re-open (matched RadarVm; was a no-op reopen before)
                    lv.backfill(N - 1, spanMs = span, hole = hole); lastCurKey = curKey; lastSpan = span }
                failRun = 0
                // v0.3.6.1 (Q4): some pauses start right after the E chunk of the current volume (the stale and the
                // jump path of 0.3.6 met there; both are resync() now)
                val ended = lv.cur?.ended == true && lv.mode == "chunks"
                if (ended && !wasEnded && rnd.nextInt(3) == 0) { nextPause = now() + RadarVm.L2_MS; s.endPauses++ }
                wasEnded = ended
                // ---- checks ----
                s.checks++
                archiveFetched?.drop(archBefore)?.forEach { k -> if (held.any { L2Live.startOf(k) == it }) s.violations += "$name ${Logic.ct(now())}: archive fetch of held $k\n  " + lv.log.last(25).joinToString("\n  ") }
                if (lv.refetched != 0L) { s.violations += "$name ${Logic.ct(now())}: refetched ${lv.refetched}\n  " + lv.log.last(25).joinToString("\n  "); return s }
                val g2 = Logic.Loop.stepFor(times(), Logic.Loop.STEP_MS); val p = pk()
                if (p.size >= 2) {
                    val window = p.last() - Logic.Loop.backfillSpan(N, g2)
                    val up = upstream().filter { it >= window && it <= p.last() }
                    // v0.3.6.1: interior intervals ≤ 1.5 grid steps, the newest ≤ 2.0 (Logic.Loop.isGap), unless upstream
                    // has the gap too
                    for ((j, ab) in p.zipWithNext().withIndex()) { val (a, b) = ab; val r = (b - a).toDouble() / g2; if (r > s.worstGapSteps) s.worstGapSteps = r
                        if (r > (if (j == p.size - 2) 2.0 else 1.5)) { val missing = up.filter { it > a + g2 / 2 && it < b - g2 / 2 }
                            if (missing.isNotEmpty()) s.violations += "$name ${Logic.ct(now())}: gap ${Logic.ct(a)}–${Logic.ct(b)} (${"%.1f".format(r)} steps) but upstream has ${missing.map { Logic.ct(it) }}\n  " + lv.log.last(6).joinToString("\n  ") } }
                }
                val frames = minOf(N, lv.frames(L2.REF).size)
                s.maxHist = maxOf(s.maxHist, lv.hist.size); val hb = lv.hist.values.sumOf { it.data.size.toLong() }; s.maxHistBytes = maxOf(s.maxHistBytes, hb)
                if (lv.hist.size > N + 2) s.violations += "$name ${Logic.ct(now())}: hist.size ${lv.hist.size} > ${N + 2} (frames $frames)"
                if (hb > 25_000_000L) s.violations += "$name ${Logic.ct(now())}: history ${hb / 1000} kB > 25 MB"
            } catch (e: Exception) {
                s.failed++; failRun++; s.maxFailRun = maxOf(s.maxFailRun, failRun)
                // a failure with no injected fault in that poll is the app's own (F1's endless 404 was one)
                if (flaky.injected == injBefore) { organic++; s.violations += "$name ${Logic.ct(now())}: poll failed with no injected fault: ${e.message}" }
                if (failRun > 2) s.violations += "$name ${Logic.ct(now())}: $failRun failed polls in a row (${e.message})"
            }
            setNow(now() + RadarVm.L2_MS)
        }
        return s
    }
}
