package com.william.radar.nativeapp

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs

/** Real-time Level II feed for one site.
 *  Primary: unidata-nexrad-level2-chunks (S/I/E chunks appear every ~10–30 s while a volume is scanned).
 *  Fallback: newest complete volume file from unidata-nexrad-level2.
 *  Not thread-safe: driven from a single ViewModel coroutine. Every fetch is followed by a synchronous
 *  parse+append, so a cancellation never leaves a half-applied chunk. */
class L2Live(val icao: String, target: Float, private val fetch: suspend (String) -> ByteArray, private val text: suspend (String) -> String,
             private val range: (suspend (String, Long, Long) -> Pair<ByteArray, Long?>)? = null,
             /** v0.3.6 (T5): injectable clock (wall time, ms) so a test can replay hours of polling on a virtual clock. */
             private val clock: () -> Long = System::currentTimeMillis,
             /** v0.3.6 (D3): data-event ring buffer shown in the header details. */
             val log: Logic.EventLog = Logic.EventLog(clock = clock)) {
    companion object {
        const val CHUNKS = "https://unidata-nexrad-level2-chunks.s3.amazonaws.com/"
        const val ARCHIVE = "https://unidata-nexrad-level2.s3.amazonaws.com/"
        /** NWS public Level II for TDWR sites: one growing file per volume, TOKC_yyyyMMdd_HHmmss.bz2 (UTC start time). */
        const val TGFTP = "https://tgftp.nws.noaa.gov/data/radar/nexrad_level2/"
        /** "size name" lines of a tgftp dir.list → (name, size) sorted by name (= time). */
        fun parseDirList(s: String): List<Pair<String, Long>> = s.lines().mapNotNull { l -> val p = l.trim().split(Regex("\\s+"))
            if (p.size == 2 && p[1].endsWith(".bz2")) p[1] to (p[0].toLongOrNull() ?: return@mapNotNull null) else null }.sortedBy { it.first }
        private val KEY = Regex("<Key>([^<]+)</Key>")
        private val PFX = Regex("<Prefix>[A-Z0-9]{4}/(\\d+)/</Prefix>")
        fun keepFor(t: Float): (Float) -> Boolean = { abs(it - t) < 0.3f }
        /** v0.7.0: decoded tilts plus VCP angles not already within 0.25° of one (0.1° groups, ascending). */
        /** v0.7.4: each measured tilt group replaced by the VCP angle within [Logic.EL_LABEL_TOL] of it (0.1° steps),
         *  else kept; without Message 5 the measured groups as before. Distinct, ascending. */
        fun commandedTilts(measured: List<Float>, vcp: FloatArray?): List<Float> {
            if (vcp == null) return measured
            return measured.map { m -> vcp.filter { it > 0f && abs(it - m) <= Logic.EL_LABEL_TOL }.minByOrNull { abs(it - m) }
                ?.let { Math.round(it * 10f) / 10f } ?: m }.distinct().sorted()
        }
        /** 0.7.14: the first group of VCP cuts at tilt [t] (e.g. 0.5° CS + CD) is read: its last cut is complete or a later
         *  cut has started. null without Message 5 or when the VCP has no cut at [t]. Unlike [targetDone] (every SAILS
         *  repeat) this stops at the first group, and unlike the 0.3.7 rule it does not wait for the next tilt to start. */
        fun firstGroupDone(v: Volume, t: Float): Boolean? {
            val a = v.vcpEl ?: return null
            var e = a.indexOfFirst { abs(it - t) < 0.3f }; if (e < 0) return null
            while (e + 1 < a.size && abs(a[e + 1] - t) < 0.3f) e++
            val last = e + 1
            return v.cuts[last]?.complete == true || v.cuts.keys.any { it > last }
        }
        fun mergeTilts(decoded: List<Float>, vcp: List<Float>): List<Float> {
            val out = ArrayList(decoded)
            for (a in vcp.sorted()) if (a > 0f && out.none { abs(it - a) < 0.25f }) out += Math.round(a * 10f) / 10f
            return out.sorted()
        }
        /** v0.3.6.1 (Q5): see Vol.targetDone. */
        /** r3 (Claude #5): the last cut of the shown tilt in the VCP has started arriving (prev/behind pulls then keep
         *  one GET in flight, so little is fetched past their stop). */
        fun lastTargetCutStarted(v: Volume, t: Float): Boolean {
            val a = v.vcpEl ?: return false
            val last = a.indices.lastOrNull { abs(a[it] - t) < 0.3f }?.plus(1) ?: return false
            return v.cuts.keys.any { it >= last } }
        fun targetDone(v: Volume, t: Float): Boolean {
            val a = v.vcpEl ?: return false
            val last = a.indices.lastOrNull { abs(a[it] - t) < 0.3f }?.plus(1) ?: return false
            return v.cuts[last]?.complete == true || v.cuts.keys.any { it > last } }
        /** v0.3.6.1 (Q6): two volume names are the same volume when their starts are < NEAR_MS apart (chunk and archive
         *  starts of one volume match to the second; consecutive volumes are ≥ ~2 min apart). 0.3.6 used 90 s. */
        const val NEAR_MS = 15_000L
        /** v0.3.6.2: a rolled-over tgftp file counts as finished once a poll adds nothing this long after the rollover. */
        const val PREV_SETTLE_MS = 60_000L
        /** v0.3.6.2: longest time one tgftp volume file spans (VCP 80 ≈ 6 min, VCP 90 ≈ 6 min; slack for monitor mode). */
        const val FILE_SPAN_MS = 10 * 60_000L
        /** Loop never reaches further back than this before the newest frame (v0.3.1). */
        const val LOOP_MAX_SPAN_MS = 60 * 60_000L
        /** v0.7.4: archive days listed at most (a 200-frame clear-air loop reaches ~2 days back). */
        const val MAX_LIST_DAYS = 3
        /** v0.7.4: Range piece for archive-tier volumes (bytes). */
        const val LITE_CHUNK = 400_000
        /** 0.8.0 (B2): first and longest wait before a volume that failed to decode is fetched again. */
        const val BAD_FIRST_MS = 120_000L; const val BAD_MAX_MS = 30 * 60_000L
        /** 0.7.12: bounded parallel archive fetch+parse concurrency in [backfill]. */
        const val BACKFILL_CONCURRENCY = 4
        /** 0.7.15: parses at once in backfill (heap proof decides; see README). */
        const val LEARN_KEEP = 3
        const val MAX_LIST_PAGES = 20
        val NEXT_TOKEN = Regex("<NextContinuationToken>([^<]+)</NextContinuationToken>")
        /** r3 (Claude #1): 2 (r2: 3). The REF → VEL restore at 200 frames through the real Range cache peaked at
         *  +223 MB with 3 parses (limit 225 MB, margin 2 MB < the 15 MB asked); see GATE.md for the figure with 2. */
        const val PARSE_CONCURRENCY = 2
        /** 0.7.15: chunk GETs in flight in pull() (1 with light data). */
        const val PULL_WINDOW = 4
        /** 0.7.15 (C): up to [win] [fetch]es in flight; results go to [apply] in the order of [keys] on the caller's
         *  coroutine, whole; [stop] is checked before each apply (true = the rest is cancelled, never applied).
         *  r2 (Claude #3): each fetch's failure is caught in its own async and thrown only when that key's turn to be
         *  applied comes, so every key before it is applied first (as 0.7.14), and a failure past the stop is dropped
         *  quietly. r2 (Claude #5): fetches that had already finished when [stop] said stop are returned (in key order)
         *  so the caller can keep them; unfinished ones are cancelled. */
        internal suspend fun <T> orderedFetch(keys: List<String>, win: Int, fetch: suspend (String) -> T, stop: () -> Boolean,
                                               /** r3 (Claude #5): window asked again before each refill (null = [win]) */ winNow: (() -> Int)? = null,
                                               apply: suspend (String, T) -> Unit): List<Pair<String, T>> = coroutineScope {
            val q = ArrayDeque<Pair<String, kotlinx.coroutines.Deferred<Result<T>>>>(); var next = 0
            val left = ArrayList<Pair<String, T>>()
            try {
                while (true) {
                    if (stop()) { for ((k, d) in q) if (d.isCompleted && !d.isCancelled) d.await().getOrNull()?.let { left += k to it }; break }
                    while (q.size < (winNow?.invoke() ?: win).coerceAtLeast(1) && next < keys.size) { val k = keys[next++]
                        q.addLast(k to async { try { Result.success(fetch(k)) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { Result.failure(e) } }) }
                    val (k, d) = q.removeFirstOrNull() ?: break
                    apply(k, d.await().getOrThrow())
                }
            } finally { q.forEach { it.second.cancel() } }
            left
        }
        /** 0.7.15 (F): largest first Range piece asked from what an earlier volume needed. */
        const val LEARN_MAX = 3_000_000
        /** 0.7.15 (F): slice fed to the parser at a time while learning where the tilt ends. */
        const val LEARN_SLICE = 65_536
        /** 0.7.15 (D): a day listing fetched ahead is used for this long. */
        const val WARM_MS = 90_000L
        /** v0.3.6 (S5): tgftp names / live starts older than this before the newest are forgotten. */
        const val SEEN_KEEP_MS = 2 * 3600_000L
        /** v0.3.8: how long to stay on archive files before probing the chunks bucket again. */
        const val ARCHIVE_PROBE_MS = 5 * 60_000L
        const val FAIL_TO_ARCHIVE = 3
        /** 0.8.5: TDWR (tgftp) backfill fetches this many older files at once (was one at a time, ~2 s per 4 MB file),
         *  newest first; each is added to the loop as it arrives. */
        const val TGFTP_PAR = 3
        /** 0.8.5 (field crash, 236/268 MB): above this share of the heap limit a backfill decodes ONE volume at a time (and
         *  fetches at most 2), instead of [PARSE_CONCURRENCY] decodes beside the previous-volume pull. */
        const val HEAP_PRESSURE = 0.70
        val REAL_HEAP: () -> Pair<Long, Long> = { val r = Runtime.getRuntime(); (r.totalMemory() - r.freeMemory()) to r.maxMemory() }
        fun widthFor(normal: Int, used: Long, max: Long): Int = if (max > 0 && used > (max * HEAP_PRESSURE).toLong()) 1 else normal
        /** 0.8.5: a TDWR backfill pass stops starting new files after this long, so the loading row can never sit forever. */
        const val TGFTP_BACKFILL_MS = 90_000L
        /** 0.8.4 (KAMA field bug, Dec 4 2026): a real-time chunk volume whose first chunk is older than this is not live.
         *  KAMA's chunk feed stopped at 23:12 UTC and left volume folders 406–583 from Dec 2–3; the circular-gap order
         *  picked 583 (Dec 3 14:43 UTC) as "newest" and the app showed a day-old 2-frame loop. */
        const val CHUNK_STALE_MS = 30 * 60_000L
        private val KEY_TIME = Regex("/(\\d{8})-(\\d{6})-")
        /** Start time (UTC ms) in a chunk key ("KAMA/583/20261203-144305-001-S"); null = not parseable. */
        fun chunkKeyMs(key: String): Long? = KEY_TIME.find(key)?.let { m -> runCatching { java.time.LocalDateTime.parse(m.groupValues[1] + m.groupValues[2],
            java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss")).toInstant(java.time.ZoneOffset.UTC).toEpochMilli() }.getOrNull() }
        /** A chunk key is live unless its time is known and older than [CHUNK_STALE_MS]. */
        fun chunkKeyLive(key: String, now: Long): Boolean = chunkKeyMs(key)?.let { now - it <= CHUNK_STALE_MS } ?: true
        private val FMT = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
        /** v0.3.6 (F1): UTC ms of a volume start / file / key name, null if it has none. One parser, also used by near(). */
        fun startMs(name: String): Long? = runCatching {
            java.time.LocalDateTime.parse(startOf(name), FMT).toInstant(java.time.ZoneOffset.UTC).toEpochMilli() }.getOrNull()
        /** "yyyyMMdd_HHmmss" volume start from an archive key (…/KTLX20261101_194126_V06) or chunk key (KTLX/899/20261101-194126-001-S). */
        fun startOf(key: String): String = Regex("(\\d{8})[_-](\\d{6})").find(key.substringAfterLast('/').let { if (it.length < 15) key else it })?.let { "${it.groupValues[1]}_${it.groupValues[2]}" } ?: key
    }
    class Vol(val num: Int, val source: String, keep: (Float) -> Boolean, private val clock: () -> Long = System::currentTimeMillis) {
        val keys = ArrayList<String>(); val chunks = ArrayList<ByteArray>()
        /** r2 (Claude #5): chunks downloaded past a pull's stop point, used by the next pull instead of a new GET. */
        val spare = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
        var parser = L2.Parser(keep); var ended = false
        /** v0.3.6.2 (tgftp): when this file stopped being the newest (0 = still newest). It is grown on every poll until
         *  it stops growing and PREV_SETTLE_MS have passed: tgftp finishes a file ~18 s after the next one is listed. */
        var rolledAt = 0L
        val vol get() = parser.vol
        /** v0.3.6 (F2): index of the last chunk that added radials to a kept cut (near the target tilt, SAILS repeats
         *  included). Retiring keeps chunks[0..lastUseful]; chunk 0 (S) always, it carries the volume header. */
        var lastUseful = -1; private set
        private fun keptRadials() = vol.cuts.values.sumOf { if (it.kept && it.decided) it.radials.size else 0 }
        fun add(key: String, b: ByteArray) { val before = keptRadials()
            parser.feed(b); chunks += b; keys += key
            if (keptRadials() > before) lastUseful = chunks.size - 1
            if (key.endsWith("-E") || source == "archive") ended = true; noteDone() }
        /** tgftp: bytes appended to the same growing file. */
        fun append(b: ByteArray) { if (b.isEmpty()) return; parser.feed(b); chunks += b; noteDone() }
        /** Wall-clock time each sweep was first seen complete; -1 when it was already complete in the first download
         *  (then the delivery latency is unknown and is not shown). */
        val doneAt = HashMap<Int, Long>(); private var feeds = 0
        private fun noteDone() { feeds++; val now = clock()
            for (c in vol.cuts.values) if (c.complete && c.elNum !in doneAt) doneAt[c.elNum] = if (feeds == 1) -1L else now }
        fun reparse(keep: (Float) -> Boolean) { parser = L2.Parser(keep); lastUseful = -1
            chunks.forEachIndexed { i, b -> val before = keptRadials(); parser.feed(b); if (keptRadials() > before) lastUseful = i } }
        val bytes get() = chunks.sumOf { it.size.toLong() }
        /** v0.3.6.1 (Q5): every cut of the target tilt in this volume's VCP (Message 5) is in: the last one is complete or
         *  a later cut has started. False without Message 5. */
        fun targetDone(t: Float): Boolean = L2Live.targetDone(vol, t)
    }
    var target = target; private set
    var cur: Vol? = null; private set
    var prev: Vol? = null; private set
    private var order: List<Int> = emptyList()
    private var lastNew = 0L
    var downloaded = 0L; private set
    /** v0.3.6 (F1): times a stale TDWR live pair was dropped (gone from dir.list or older than the loop). */
    var resets = 0; private set
    /** v0.3.6 (F3): NEXRAD catch-up jumps to the newest volume. */
    var jumped = 0; private set
    /** v0.3.6 (F2/T5): bytes fetched from the archive bucket (backfill + archive fallback). */
    var archiveBytes = 0L; private set
    /** v0.3.6 (F4): how far back frames() reaches; RadarVm sets it from the loop grid (never below LOOP_MAX_SPAN_MS). */
    var loopSpanMs = 0L
    val tdwr = L2.isTdwr(icao)
    var mode = if (tdwr) "tgftp" else "chunks"; private set
    /** v0.3.8: when archive fallback started; probe chunks again after ARCHIVE_PROBE_MS. */
    private var archiveSince = 0L
    /** v0.3.8.1: consecutive chunk-poll failures; ≥ FAIL_TO_ARCHIVE → archive regardless of cur. */
    private var chunkFails = 0
    /** v0.7.0 light data (LightData): NEXRAD live volumes are pulled only through the last cut of the shown tilt (from the
     *  VCP, Message 5), like `prev` since 0.3.6.1; the next volume is taken as soon as it is listed. Set by RadarVm before
     *  each poll; off = the 0.6.1 behaviour (every chunk of the live volume). TDWR (tgftp, ~1–1.6 MB files) is unchanged. */
    @Volatile var light = false
    /** 0.7.12 test seam: concurrency for parallel archive backfill (default BACKFILL_CONCURRENCY; 1 = 0.7.11 serial). */
    internal var backfillConcurrency = BACKFILL_CONCURRENCY
    /** 0.7.14 (item 3): detail volumes stop at the end of the first target-tilt group (Message 5) and grow 400 kB at a
     *  time; false = the 0.7.13 rule (through the start of the next tilt, 1.5 MB pieces). Test seam / revert switch. */
    internal var fastDetail = true
    /** 0.7.15 (E, Gemini #1 / Claude #3): concurrent Message 31 + bzip2 parses in [backfill] (0.7.12–0.7.14: one at a time
     *  under parseLock). Each worker owns its L2.Parser; DecodePool is synchronized. 1 = the 0.7.14 behaviour. */
    internal var parseConcurrency = PARSE_CONCURRENCY
    /** 0.8.5: (used, max) heap bytes now; tests replace it. */
    /** 0.8.5: (used, max) heap. Default = no pressure (max 0), so JVM tests do not depend on the test JVM's heap; the app sets [REAL_HEAP]. */
    internal var heapProbe: () -> Pair<Long, Long> = { 0L to 0L }
    private fun underPressure(): Boolean = heapProbe().let { (u, m) -> widthFor(2, u, m) == 1 }
    /** 0.7.15 (C, Claude #2): chunk GETs in flight in [pull] (fed to the parser in key order). 1 = 0.7.14 (serial). */
    internal var pullWindow = PULL_WINDOW
    /** 0.7.15 (F): bytes the last finished detail / archive-tier volume needed for the shown tilt (0 = none yet); older
     *  volumes ask for that + 10 % in their first Range request instead of 1.5 MB / 400 kB. */
    /** r2 (Claude #10 / Gemini): learned sizes are kept per (tilt, moment, tier); another tilt or moment starts unlearned. */
    /** r3 (Claude opt 4): the last [LEARN_KEEP] needs per key; the first request asks for the largest of them + 10 %
     *  (r2 used only the last one, so one small volume made the next big one take two requests). */
    private val learned = java.util.concurrent.ConcurrentHashMap<String, List<Int>>()
    private fun learnKey(t: Float, m: Int, lite: Boolean) = "$t/$m/${if (lite) "lite" else "detail"}"
    internal fun noteNeed(key: String, n: Int) { learned.merge(key, listOf(n)) { a, b -> (a + b).takeLast(LEARN_KEEP) } }
    internal fun needOf(key: String): Int = learned[key]?.maxOrNull() ?: 0
    val learnedDetail: Int get() = needOf(learnKey(target, histMom, false))
    val learnedLite: Int get() = needOf(learnKey(target, histMom, true))
    internal var learnPieces = true
    /** r3: learn from the parser's record ends (false = r2's 64 kB slices; revert switch). */
    internal var learnByRecord = true
    /** 0.7.15 (C): stop the first poll's current-volume pull at the shown tilt (test seam / revert switch). */
    internal var firstPullStop = true
    /** 0.7.15 (G, Claude #5): a backfill slot is free when its volume finishes, not when its result is taken in order;
     *  finished-but-unused results are capped at [conc] + 2. false = the 0.7.14 window. */
    internal var freeSlotOnFinish = true
    /** 0.7.15 (B): when this feed started (wall clock of [clock]); milestones are logged as "⏱ … +N ms". */
    @Volatile var bornAt = clock(); private set
    fun sinceStart(): Long = clock() - bornAt
    @Volatile private var listLogged = false; @Volatile private var chunkLogged = false; @Volatile private var prevLogged = false
    /** r3 (Claude #2): the next step() is a "first poll" again (pull to the first group, render before prev). */
    @Volatile private var firstPending = false
    /** r3 (Claude #2): a same-site restartL2 reuses this feed: the ⏱ clock, its once-only lines and the first-poll stop
     *  start over (r2 measured them from the feed's birth and never stopped early again once `cur` existed). */
    fun beginLoad() { bornAt = clock(); listLogged = false; chunkLogged = false; prevLogged = false; firstPending = true; prevPending = false; firstChunkAt = 0L
        synchronized(badVols) { badVols.clear() } }   // 0.8.1 (Claude r1 Low / Gemini): a new load starts with no backoffs
    /** 0.8.0 (A2): wall-clock (of [clock]) when this load's first chunk arrived (0 = not yet), and the time all pulls spent
     *  in chunk GETs and in decoding them (ns, cumulative; the app takes the first poll's share for the ⏱ breakdown). */
    @Volatile var firstChunkAt = 0L; private set
    val pullNetNs = java.util.concurrent.atomic.AtomicLong(); val pullParseNs = java.util.concurrent.atomic.AtomicLong()
    fun nowMs(): Long = clock()
    /** 0.8.0 (A1): on a first poll the previous volume is pulled BESIDE the backfill's archive workers (one more parse
     *  permit user, PARSE_CONCURRENCY unchanged) instead of before them. false = 0.7.15 (RadarVm pulls it first). */
    internal var prevWithBackfill = true
    /** 0.8.0 (A1): previous volumes taken beside a backfill pass (tests and the heap proof check the path ran). */
    @Volatile var prevBeside = 0; private set
    /** 0.8.0 (B2): an archive volume that fails to decode is skipped for a while (2 min, doubling to 30 min) instead of
     *  ending the backfill pass on every poll. false = 0.7.15 (the error ends the pass). */
    internal var badFileBackoff = true
    private val badVols = HashMap<String, Pair<Long, Long>>()   // volume start → (skip until, last wait); 0.8.1: guarded by itself
    private var ppPlanned = false
    /** 0.8.1: network errors are retried by the next poll, never backed off as a bad file. */
    private fun isNetErr(e: Throwable) = e is java.io.IOException || e is HttpError
    /** 0.8.1 (Gemini): GET / decode totals when the first chunk arrived (before its decode). */
    @Volatile var firstChunkNetNs = 0L; private set
    @Volatile var firstChunkParseNs = 0L; private set
    internal fun badSkipped(st: String, at: Long = clock()): Boolean = synchronized(badVols) { badVols.entries.any { near(it.key, st) && at < it.value.first } }
    internal fun badCount(): Int = synchronized(badVols) { badVols.size }
    /** r3 (Claude opt 1 / Gemini A): on a first poll whose current volume already shows the tilt, the previous volume is
     *  not pulled in step(); the caller renders, then calls [pullPrev]. */
    @Volatile var prevPending = false; private set
    internal var renderBeforePrev = true
    /** r3: called when a backfill pass ends (the app clears the Range cache's memory copies). */
    @Volatile var afterBackfill: (() -> Unit)? = null
    /** 0.7.15 (D): archive day listings fetched ahead (while the first live poll runs): prefix → (time, keys). */
    private val warm = java.util.concurrent.ConcurrentHashMap<String, Triple<Long, String, List<String>>>()
    internal var feedHook: ((String, ByteArray) -> Unit)? = null
    /** The live volume holds everything light mode needs (only meaningful with [light] on a NEXRAD site). */
    private fun lightDone(v: Vol): Boolean = light && !tdwr && v.targetDone(target)

    /** Parser of whichever live/loop volume produced `v` (for corrupt-data warnings). */
    fun parserOf(v: Volume): L2.Parser? = listOfNotNull(cur, prev).firstOrNull { it.vol === v }?.parser ?: hist.values.firstOrNull { it.parser.vol === v }?.parser

    fun setTarget(t: Float) { if (t == target) return; target = t; val k = keepFor(t); cur?.reparse(k); prev?.reparse(k); hist.values.forEach { it.reparse() }
        // v0.3.6 (F2.5): history made from live chunks holds only the chunks up to the old tilt; if it does not reach the new
        // one, drop it and let backfill fetch the volume from the archive
        val short = hist.filterValues { it.url == null && it.compact == null && L2.sweepsNear(it.parser.vol, t, histMom).isEmpty() }.keys
        if (short.isNotEmpty()) { short.forEach { hist.remove(it) }; log.add("tilt ${t}°: ${short.size} chunk-made loop volume(s) dropped for refetch") }
        // v0.3.6.1 (Q5): a NEXRAD prev pulled only through the old tilt's last cut is pulled again for the new tilt
        prev?.let { p -> if (!tdwr && !p.ended && !p.targetDone(t)) { prev = null; p.keys.firstOrNull()?.let { liveSeen.remove(startOf(it)) }; log.add("tilt ${t}°: previous volume re-pulled") } } }

    // ---------- loop backfill: older volumes from the archive bucket, Range-downloaded only up to the selected tilt ----------
    /** url == null: made from live chunks (v0.3.6 F2), never Range-extended. */
    inner class Hist(val key: String, var url: String? = ARCHIVE + key) {
        val start = startOf(key)
        /** v0.3.6: came from the live pair (bytes already on the phone), not from a backfill download. */
        var retired = false
        var data = ByteArray(0); var total: Long? = null
        /** v0.3.8: empty 404 backoff (60 s doubling, 10 min cap). */
        var backoffUntil = 0L; var backoffMs = 60_000L
        var parser = L2.Parser(keepFor(target), keepMom = { keepMoment(it) })
        /** v0.7.4 (long loops): metadata stub (Stubs.volume) once this volume's archive frames are drawn; its bytes and
         *  decoded sweeps are dropped then. null = held in full (every 0.3.x–0.7.3 volume, every detail-tier volume). */
        var compact: Volume? = null; private set
        /** v0.7.4: an archive-tier volume (older than the loop's detail tier): read only through its first complete sweep
         *  of the shown tilt and moment, not through the next tilt (NEXRAD only; TDWR files are read whole as before). */
        var liteOnly = false
        /** The volume the loop sees: the stub when compacted, else the decoded one. */
        val vol: Volume get() = compact ?: parser.vol
        fun reparse() { if (compact != null) { restore(); return }
            parser = L2.Parser(keepFor(target), keepMom = { keepMoment(it) }); if (data.isNotEmpty()) parser.feed(data) }
        /** v0.7.4: drop the bytes and the decoded sweeps, keep a stub with [keep]'s sweeps (the drawn archive frames). A
         *  volume made from live chunks (no URL) gets its archive URL, so it can be read again (NEXRAD only). */
        fun compactTo(keep: List<Cut>) {
            compact = Stubs.volume(parser.vol, keep); data = ByteArray(0)
            parser = L2.Parser(keepFor(target), keepMom = { keepMoment(it) })
            if (url == null && !tdwr) url = ARCHIVE + key
        }
        /** v0.7.4: a drawn archive frame is needed again (new product, tilt or filter, or a frame the stub lacks): the
         *  volume is read again from byte 0 (from the disk cache while it holds the file). */
        fun restore() {
            compact = null; data = ByteArray(0); total = null; backoffUntil = 0L; backoffMs = 60_000L; liteOnly = true
            restoreWanted = true
            parser = L2.Parser(keepFor(target), keepMom = { keepMoment(it) })
            if (url == null && !tdwr) url = ARCHIVE + key
        }
        val doneForTarget: Boolean get() {
            if (compact != null) return true
            if (url == null) return true
            if (total != null && data.size >= total!!) return true
            // v0.7.4: an archive-tier NEXRAD volume is done at its first complete sweep of the tilt and moment
            if (liteOnly && !tdwr && !holeExtending && L2.sweepsNear(parser.vol, target, histMom).isNotEmpty()) return true
            if (tdwr) return false                    // TDWR: whole file (≈1–1.6 MB) so every repeat of the low tilt is a loop frame
            // v0.3.8.1: full SAILS (every target cut) only during hole retries; normal backfill stops after the first
            // complete target cut past the next higher tilt (same as 0.3.7.x) — saves several MB × 9 history vols
            if (holeExtending && parser.vol.vcpEl != null) return targetDone(parser.vol, target)
            if (retired && parser.vol.vcpEl != null) return targetDone(parser.vol, target)
            if (fastDetail) firstGroupDone(parser.vol, target)?.let { return it }   // 0.7.14
            val near = parser.vol.cuts.values.filter { abs(it.el - target) < 0.25f }
            val last = near.maxOfOrNull { it.elNum } ?: return false
            return near.any { it.complete } && parser.vol.cuts.values.any { it.elNum > last && abs(it.el - target) >= 0.25f }
        }
    }
    val hist = java.util.TreeMap<String, Hist>()
    var histMom = L2.REF; private set
    /** 0.7.6: keep RHO (CC) on REF history volumes so the non-weather filter works on archive frames too. */
    private fun keepMoment(m: Int): Boolean = m == histMom || (histMom == L2.REF && m == L2.RHO)
    /** Bytes of history held now. r1 (second 0.7.4 review, HIGH 3): a live sum. 0.7.4 counted downloads up and
     *  compaction down, but never counted a retired live volume's bytes (retire) nor subtracted pruned volumes, so the
     *  figure drifted and went negative once retired volumes were compacted. */
    val histBytes: Long get() = hist.values.sumOf { it.data.size.toLong() }
    /** v0.3.8.1: when true, doneForTarget walks all SAILS repeats (hole retry); normal backfill stops at first target cut. */
    private var holeExtending = false
    fun setHistMoment(m: Int) { if (m == histMom) return; histMom = m; hist.values.forEach { it.reparse() } }

    /** Make sure the `count` volumes before the live ones are present (decoded for target tilt + histMom).
     *  Per volume download is capped (≈ first sweeps only, typically 1–4 MB). Returns true if anything changed. */
    suspend fun backfill(count: Int, capBytes: Int = 8_000_000, chunk: Int = 1_500_000, spanMs: Long = 0L,
                         /** v0.7.4: how many of the newest wanted volumes are read in full (the loop's detail tier); older
                         *  NEW ones are archive-tier ([Hist.liteOnly]). Default: all of them (0.7.3 behaviour). */
                         detailVols: Int = Int.MAX_VALUE,
                         /** v0.3.4: called after each older file/volume is in, so the loop can grow on screen while it loads. */
                         onFile: suspend () -> Unit = {},
                         /** v0.3.6.2: a loop hole (from, to) being retried: history files around it are fetched again. */
                         hole: Pair<Long, Long>? = null): Boolean {
        val ab0 = aheadBytes; val au0 = aheadUsed   // r3 (Claude #6): the summary's ahead figures are this pass's
        val rg = range ?: return false
        if (count <= 0) { val ch = hist.isNotEmpty(); hist.clear(); return ch }
        holeExtending = hole != null
        try {
        if (tdwr) return backfillTgftp(count, rg, capBytes, chunk, spanMs, onFile, hole)
        // 0.8.0 (A1): the first poll's held-back previous volume is planned here and pulled beside the archive workers
        // 0.8.1 (Claude r1 Low / Gemini H3): a failed plan, or a pass that throws before the beside-pull is applied, puts
        // prevPending back, so the app's after-backfill pullPrev tries again this poll (0.8.0 left it to the next step())
        val pp = if (mode == "chunks" && prevWithBackfill && prevPending && prev == null) { prevPending = false; ppPlanned = true   // 0.8.2 (Gemini r2 L2): a cancelled plan restores the flag in the finally
            try { prevPlan() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { prevPending = true; log.add("chunks: previous volume pull failed: ${e.message}"); null } } else null
        ppPlanned = pp != null
        val liveStarts = listOfNotNull(cur, prev).mapNotNull { v -> v.keys.firstOrNull()?.let { startOf(it) } } + listOfNotNull(pp?.st)
        val oldestLive = liveStarts.minOrNull() ?: "99999999_999999"
        val oldestLiveMs = liveStarts.mapNotNull { startMs(it) }.minOrNull() ?: clock()
        val now = java.time.Instant.ofEpochMilli(clock()).atZone(java.time.ZoneOffset.UTC)
        val anchor = java.time.Instant.ofEpochMilli(minOf(clock(), oldestLiveMs)).atZone(java.time.ZoneOffset.UTC)
        val keys = ArrayList<String>()
        // v0.7.4 (long loops): as many days back as the loop reaches (a 200-frame clear-air loop spans ~30 h; 0.7.3 listed
        // today and yesterday). A finished day's listing never changes, so it is listed once per feed (pastDays).
        // 0.7.9: anchor lookback at minOf(clock, oldestLiveMs) so a stale/offline radar still backfills all N frames.
        val lookbackMin = maxOf((count + 4) * 11L, if (spanMs > 0L) (spanMs / 60_000L) + 45L else 0L)
        val from = anchor.minusMinutes(lookbackMin)
        val days = java.time.temporal.ChronoUnit.DAYS.between(from.toLocalDate(), now.toLocalDate()).toInt().coerceIn(1, MAX_LIST_DAYS)
        for (back in 0..days) { val d = now.minusDays(back.toLong())
            val pre = "%04d/%02d/%02d/%s/".format(d.year, d.monthValue, d.dayOfMonth, icao)
            val sa = if (back == 0 && from.toLocalDate() == d.toLocalDate()) from.let { "&start-after=$pre$icao%04d%02d%02d_%02d%02d00".format(it.year, it.monthValue, it.dayOfMonth, it.hour, it.minute) } else ""
            // r1 (Claude nit): a past day's listing is cached only once `now` is 30 min past that day's end (its last
            // volume may not be listed yet in the first minutes after 00:00 UTC; caching it then left a lasting hole)
            keys += if (back > 0 && count > LoopTiers.DETAIL) pastDays[pre] ?: warmOr(pre, "").also {
                // r1 (second 0.7.4 review, MEDIUM 6): an empty listing is never cached (asked again next time)
                if (it.isNotEmpty() && clock() >= d.toLocalDate().plusDays(1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli() + PAST_DAY_SETTLE_MS) pastDays[pre] = it }
            else warmOr(pre, sa)
            if (keys.size >= count + 2 || from.toLocalDate() >= d.toLocalDate()) break
        }
        // v0.3.6 (F2.4): prune history by time window, not by what the archive lists (a volume retired from the live pair
        // is often not listed yet; 0.3.5's retainAll(listing) would delete it and the loop had a hole until the next volume)
        val stepMs = if (spanMs > 0) maxOf(60_000L, spanMs / count.coerceAtLeast(1)) else 11 * 60_000L
        val keepFrom = oldestLiveMs - (count + 1) * stepMs
        var changed = hist.entries.removeIf { (startMs(it.key) ?: 0L) < keepFrom }
        // v0.3.6.1 (Q2): the volume right behind `prev` is often not in the archive yet (archive lag 0–8 min) and was a
        // loop hole until it was; take it from the chunks bucket (still there), through its last target-tilt cut only.
        // It keeps its archive URL while it lacks target cuts (Q1), so nothing is downloaded twice.
        // 0.7.15 (D, Claude #4): the volume behind `prev` is pulled from the chunks bucket WHILE the archive workers run
        // (0.7.14 pulled it first, one chunk at a time, and the workers waited); it joins history after them, on this
        // coroutine. Only the GETs run alongside: the checks and the history change stay here.
        val behind = if (mode == "chunks") try { chunkBehindPrevPlan(keys, keepFrom, pp?.pn) } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { log.add("chunks backfill failed: ${e.message}"); null } else null
        // v0.3.8 (cleanup): NEXRAD hole retry re-opens history around the gap (same idea as tgftp)
        if (hole != null) for (h in hist.values) { val s0 = startMs(h.start) ?: continue
            if (h.url != null && h.total != null && s0 <= hole.second && s0 + 15 * 60_000L >= hole.first) {
                log.add("loop hole: re-checking archive ${h.key.substringAfterLast('/')} from byte ${h.data.size}"); h.total = null; h.backoffUntil = 0L } }
        val listed = keys.sorted().distinct().filter { k -> val st = startOf(k); st < oldestLive && liveStarts.none { near(it, st) } && (startMs(k) ?: 0L) >= keepFrom }
        // existing history is matched to archive keys by near() (start times can differ by seconds)
        val histOnly = hist.values.filter { h -> h.start < oldestLive && liveStarts.none { near(it, h.start) } && listed.none { near(startOf(it), h.start) } }.map { it.key }
        // 0.7.12: 1-volume archive slack when prev == null so a missing target tilt in one archive file doesn't leave loop short
        // 0.8.0 (A1): the slack is not taken while the previous volume is being pulled beside this pass (it is the loop's)
        // 0.8.0 (B2): a volume in its bad-file wait is not wanted, so an older one fills its place
        val want = (listed + histOnly).filter { k -> !badFileBackoff || !badSkipped(startOf(k)) }.sortedBy { startOf(it) }
            .takeLast(if (prev == null && pp == null) count + 1 else count)
        val wantStarts = want.map { startOf(it) }
        if (hist.keys.retainAll { st -> wantStarts.any { near(it, st) } }) changed = true
        val nowMs = clock()
        data class FetchRes(val chunks: List<ByteArray>, val total: Long?, val refetchedBytes: Long, val logs: List<String>,
                            val backoffUntil: Long?, val backoffMs: Long, val parser: L2.Parser?, val err: Throwable? = null, val stat: VolStat? = null)
        data class BackfillItem(val h: Hist, val st: String, val url: String?, val needsFetch: Boolean,
                                val initBytes: ByteArray, val initTotal: Long?, val initBackoffMs: Long,
                                val liteOnly: Boolean, val retired: Boolean, val piece: Int, val wasLiveSeen: Boolean)
        val seenHist = HashSet<Hist>()
        val items = want.reversed().withIndex().mapNotNull { (wi, k) ->      // newest first so the loop fills backwards
            val st = startOf(k)
            val h = hist[st] ?: hist.values.firstOrNull { near(it.start, st) } ?: Hist(k).also { hist[st] = it; it.liteOnly = wi >= detailVols }
            if (!seenHist.add(h)) return@mapNotNull null // keep newest key when two listed keys fall within NEAR_MS
            // r1 (second 0.7.4 review, HIGH 2): the tier follows the volume's place in the loop on every pass, not only
            // when it is first made: a restored archive volume (Hist.restore sets liteOnly) that is now in the detail
            // tier (shorter loop, a stubbed detail frame read again) is read through the next tilt again
            h.liteOnly = wi >= detailVols
            // v0.3.8: adopt the listed archive key when the held URL drifted (replaced volume name)
            if (k in listed && h.key != k) {
                log.add("backfill $st: adopt listed key ${k.substringAfterLast('/')}"); h.url = ARCHIVE + k
                // keep bytes; key string on Hist is val — url is what Range uses
            }
            val url = h.url
            val fetch = url != null && k in listed && nowMs >= h.backoffUntil && !h.doneForTarget && h.data.size < capBytes
            val piece = if (h.liteOnly && !tdwr) minOf(chunk, LITE_CHUNK) else chunk
            BackfillItem(h, st, url, fetch, if (fetch && h.data.isNotEmpty()) h.data else ByteArray(0),
                h.total, h.backoffMs, h.liteOnly, h.retired, piece, fetch && liveSeen.any { near(it, st) })
        }
        // 0.7.12: fetch & parse up to BACKFILL_CONCURRENCY archive volumes concurrently into worker-local parsers,
        // then apply into Hist and invoke onFile() strictly in newest-first order (zero shared-state races).
        val holeEx = holeExtending; val tgt = target; val hm = histMom; val isTdwr = tdwr; val fd = fastDetail && !tdwr
        val pressured = underPressure()
        if (pressured) log.add("low memory: backfill decodes one volume at a time")
        val conc = backfillConcurrency.coerceAtLeast(1).let { if (items.size > LoopLen.MAX || pressured) minOf(it, 2) else it }
        val parseSem = Semaphore((if (pressured) 1 else parseConcurrency).coerceIn(1, conc))
        val doLearn = learnPieces && !tdwr && hole == null
        suspend fun fetchOne(item: BackfillItem): FetchRes {
            var curSize = item.initBytes.size
            var tot = item.initTotal
            var backoffMs = item.initBackoffMs
            var backoffUntil: Long? = null
            val parser = L2.Parser(keepFor(tgt), keepMom = { it == hm || (hm == L2.REF && it == L2.RHO) })
            var netMs = 0L; var parseMs = 0L; var waitMs = 0L; var reqs = 0; var need = -1
            var workerDoneRef: (Boolean) -> Boolean = { false }; var curSizeRef: () -> Int = { 0 }; var stat: VolStat? = null
            suspend fun feed(b: ByteArray) { val w0 = System.nanoTime()
                parseSem.withPermit { val p0 = System.nanoTime(); waitMs += (p0 - w0) / 1_000_000
                    feedHook?.invoke(item.st, b)
                    if (doLearn && need < 0 && item.initBytes.isEmpty() && !item.retired) {
                        // 0.7.15 (F): fed in slices to learn where the tilt ends (every byte is still fed, in order)
                        // r2 (Gemini Medium): the end-of-file rule is not asked here (curSize already counts the whole piece,
                        // so 0.7.15 "learned" 64 kB on any piece that reached the end); once found, the rest is fed at once
                        // r3 (Gemini): the parser reports each record's end, so the need is the exact byte after the record
                        // that finished the tilt (r2 rounded up to a 64 kB slice); the piece is fed whole (no copies)
                        if (learnByRecord) { val base = curSizeRef() - b.size - parser.bytesIn
                            parser.onRecord = { c -> if (need < 0 && workerDoneRef(false)) need = (base + c).toInt() }
                            try { parser.feed(b) } finally { parser.onRecord = null } }
                        else { var o = 0; while (o < b.size) { val e = minOf(b.size, o + LEARN_SLICE); parser.feed(if (o == 0 && e == b.size) b else b.copyOfRange(o, e)); o = e
                            if (workerDoneRef(false)) { need = curSizeRef() - b.size + e; if (e < b.size) parser.feed(b.copyOfRange(e, b.size)); break } } }
                    } else parser.feed(b)
                    parseMs += (System.nanoTime() - p0) / 1_000_000 } }
            val chunks = ArrayList<ByteArray>()
            val logs = ArrayList<String>()
            var refBytes = 0L
            var err: Throwable? = null
            fun workerDone(eof: Boolean = true): Boolean {
                if (eof && tot != null && curSize >= tot!!) return true
                if (item.liteOnly && !isTdwr && !holeEx && L2.sweepsNear(parser.vol, tgt, hm).isNotEmpty()) return true
                if (isTdwr) return false
                if (holeEx && parser.vol.vcpEl != null) return targetDone(parser.vol, tgt)
                if (item.retired && parser.vol.vcpEl != null) return targetDone(parser.vol, tgt)
                if (fd) firstGroupDone(parser.vol, tgt)?.let { return it }   // 0.7.14
                val near = parser.vol.cuts.values.filter { abs(it.el - tgt) < 0.25f }
                val last = near.maxOfOrNull { it.elNum } ?: return false
                return near.any { c -> c.complete } && parser.vol.cuts.values.any { c -> c.elNum > last && abs(c.el - tgt) >= 0.25f }
            }
            workerDoneRef = { workerDone(it) }; curSizeRef = { curSize }
            try {
                if (item.initBytes.isNotEmpty()) feed(item.initBytes)
                while (!workerDone() && curSize < capBytes) {
                    // 0.7.14: after the first piece a detail volume is extended 400 kB at a time (it usually needs only
                    // a few hundred kB more to finish the tilt; 0.7.13 asked for another 1.5 MB)
                    val pc0 = if (fd && curSize > 0 && !item.liteOnly) minOf(item.piece, LITE_CHUNK) else item.piece
                    // 0.7.15 (F): the first piece is what the last finished volume of this tier needed, + 10 %
                    val ln = needOf(learnKey(tgt, hm, item.liteOnly))
                    val pc = if (doLearn && curSize == 0 && ln > 0) (ln + ln / 10).coerceIn(LITE_CHUNK, minOf(LEARN_MAX, capBytes)) else pc0
                    val n0 = System.nanoTime(); reqs++
                    val (b, newTot) = try { rg(item.url!!, curSize.toLong(), curSize.toLong() + pc - 1).also { netMs += (System.nanoTime() - n0) / 1_000_000 } }
                    catch (e: HttpError) {
                        if (e.code != 404) throw e
                        logs += "backfill ${item.st}: 404"
                        if (curSize > 0) tot = curSize.toLong()
                        else {
                            val wait = backoffMs
                            backoffUntil = nowMs + wait
                            backoffMs = minOf(backoffMs * 2, 10 * 60_000L)
                            logs += "backfill ${item.st}: empty 404, retry in ${wait / 1000}s"
                        }
                        break
                    }
                    if (newTot != null) tot = newTot
                    if (b.isEmpty()) { tot = curSize.toLong(); break }
                    if (curSize == 0 && item.wasLiveSeen) refBytes += b.size
                    curSize += b.size; chunks += b; feed(b)
                }
                if (need > 0) noteNeed(learnKey(tgt, hm, item.liteOnly), need)
                // r2 (Claude #2): one summary line per backfill instead of a line per volume
                if (reqs > 0) stat = VolStat(item.st, netMs, parseMs, waitMs, (curSize - item.initBytes.size).toLong(), reqs)  // r3 (Claude #6): new bytes only
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                err = e
            }
            return FetchRes(chunks, tot, refBytes, logs, backoffUntil, backoffMs, if (chunks.isNotEmpty()) parser else null, err, stat)
        }
        // Sliding window of at most `conc` in-flight volumes ahead of onFile() so long-loop heap stays bounded (V074HeapProofTest).
        val stats = ArrayList<VolStat>()
        coroutineScope {
            val jobs = arrayOfNulls<kotlinx.coroutines.Deferred<FetchRes>>(items.size)
            var nextLaunch = 0
            var active = 0
            // r2 (Claude #9): its parse takes a parse permit like the archive workers' parses
            // 0.8.0 (A1): launched first; applied (prev set, onFile) on this coroutine as soon as it is done
            val pj = pp?.let { p -> async { try { pull(p.v, p.ks, record = false, gate = { blk -> parseSem.withPermit { blk() } }, keepAhead = false) { p.v.targetDone(target) }; null }
                catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { e } } }
            var ppDone = pj == null
            suspend fun takePrev(force: Boolean) { val j = pj ?: return
                if (!ppDone && (force || j.isCompleted)) { ppDone = true; if (prevApply(pp!!, j.await())) { changed = true; onFile() } } }
            val bj = behind?.let { b -> async { try { chunkBehindPrevPull(b) { blk -> parseSem.withPermit { blk() } }; null } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { e } } }
            fun running() = jobs.count { it?.isActive == true }
            fun fillWindow(idx: Int) {
                while (nextLaunch < items.size && (if (freeSlotOnFinish) running() < conc && nextLaunch - idx < conc + 2 else active < conc)) {
                    val nxt = items[nextLaunch]
                    if (nxt.needsFetch) { jobs[nextLaunch] = async { fetchOne(nxt) }; active++ }
                    nextLaunch++
                }
            }
            fillWindow(0)
            for (idx in items.indices) {
                takePrev(false)
                val item = items[idx]
                val j = jobs[idx]
                // 0.7.15 (G): while waiting for volume idx, a slot freed by any later volume finishing is refilled at once
                if (freeSlotOnFinish && j != null) while (j.isActive) {
                    // r2 (Gemini High): j is always registered, so the select can never be left with no clause
                    select<Unit> { j.onJoin { }; for (d in jobs) if (d != null && d !== j && d.isActive) d.onJoin { }
                        if (!ppDone && pj?.isActive == true) pj.onJoin { } }
                    takePrev(false)
                    fillWindow(idx)
                }
                val res = j?.await()
                if (jobs[idx] != null) { jobs[idx] = null; active-- }
                // 0.8.1 (Gemini): a bad file's bytes are not joined into the history entry it is about to leave
                val badNow = res?.err?.let { e -> badFileBackoff && !isNetErr(e) } == true
                if (res != null) {
                    val h = item.h; val had = h.data.size
                    if (res.total != null) h.total = res.total
                    if (res.backoffUntil != null) { h.backoffUntil = res.backoffUntil; h.backoffMs = res.backoffMs }
                    res.logs.forEach { m -> log.add(m) }; res.stat?.let { stats += it }
                    if (res.chunks.isNotEmpty() && !badNow) {
                        val added = res.chunks.sumOf { c -> c.size }
                        val parser = requireNotNull(res.parser)
                        val all = if (h.data.isEmpty() && res.chunks.size == 1) res.chunks[0] else ByteArray(h.data.size + added).also { dst ->
                            var p = h.data.size
                            if (p > 0) System.arraycopy(h.data, 0, dst, 0, p)
                            for (c in res.chunks) { System.arraycopy(c, 0, dst, p, c.size); p += c.size }
                        }
                        h.data = all; h.parser = parser
                        downloaded += added; archiveBytes += added; refetched += res.refetchedBytes; changed = true
                        h.backoffUntil = 0L; h.backoffMs = 60_000L
                    }
                    if (h.data.size > had) log.add("backfill ${item.st}: ${(h.data.size - had) / 1000} kB from archive")
                    if (res.err != null) {
                        val e = res.err
                        if (!badFileBackoff || isNetErr(e)) throw e
                        val wait = synchronized(badVols) {
                            val t = clock(); badVols.entries.removeIf { it.value.first + BAD_MAX_MS < t }   // 0.8.1: long-expired backoffs pruned
                            val w = badVols.entries.firstOrNull { near(it.key, item.st) }?.value?.second?.let { minOf(it * 2, BAD_MAX_MS) } ?: BAD_FIRST_MS
                            badVols.entries.removeIf { near(it.key, item.st) }; badVols[item.st] = (t + w) to w; w }
                        if (hist.entries.removeIf { it.value === item.h }) changed = true
                        log.add("backfill ${item.st}: bad file (${e.message ?: e.javaClass.simpleName}); skipped for ${wait / 1000} s, the loop goes on without it")
                    }
                }
                fillWindow(idx + 1)
                onFile()
            }
            takePrev(true)
            bj?.await()?.let { e -> log.add("chunks backfill failed: ${e.message}") } ?: behind?.let { if (chunkBehindPrevApply(it)) { changed = true; onFile() } }
            summary(stats, aheadBytes - ab0, aheadUsed - au0)?.let { log.add(it) }
        }
        return changed
        } finally { holeExtending = false; if (ppPlanned && prev == null) prevPending = true; ppPlanned = false; afterBackfill?.invoke() }
    }
    /** TDWR loop: older volume files listed in tgftp dir.list (≈1–1.6 MB each, fetched whole). Files are added newest
     *  first until the loop has `count` distinct low-tilt sweeps besides the live ones: in hazardous mode (0.5° every
     *  ~1 min) that is one or two files, in monitor mode (one 0.5° sweep per ~6-min file) one file per frame. */
    private suspend fun backfillTgftp(count: Int, rg: suspend (String, Long, Long) -> Pair<ByteArray, Long?>, capBytes: Int, chunk: Int, spanMs: Long = 0L,
                                      onFile: suspend () -> Unit = {}, hole: Pair<Long, Long>? = null): Boolean {
        // v0.3.6.2: a hole retry really fetches. 0.3.6/0.3.6.1 re-ran backfill, but every history file already had its
        // `total`, so doneForTarget was true and nothing was requested: the retry was a no-op. Files whose time span
        // touches the hole are re-opened (total = null) and Range-extended from what is held (a finished file answers
        // 416 / no new bytes, one small request); a file that 404'd earlier is fetched again from byte 0.
        if (hole != null) for (h in hist.values) { val s = startMs(h.start) ?: continue
            if (h.url != null && h.total != null && s <= hole.second && s + FILE_SPAN_MS >= hole.first) {
                log.add("loop hole: re-checking ${h.key.substringAfterLast('/')} from byte ${h.data.size}"); h.total = null } }
        val liveNames = listOfNotNull(cur, prev).mapNotNull { it.keys.firstOrNull() }
        val names = (dirList ?: parseDirList(text("$TGFTP$icao/dir.list"))).map { it.first }
        val oldest = liveNames.minOrNull() ?: "~"
        val older = names.filter { it < oldest }.takeLast(count).reversed()      // newest first, never more files than frames
        val m = histMom
        var have = listOfNotNull(prev, cur).sumOf { L2.sweepsNear(it.vol, target, m).size }
        // v0.3.3: the even-spaced loop needs sweeps covering the whole span (e.g. 9 × 4.5 min), not just `count` sweeps
        val liveT = listOfNotNull(prev, cur).flatMap { v -> L2.sweepsNear(v.vol, target, m).map { it.t1 } }
        val newestT = liveT.maxOrNull(); var oldestT = liveT.minOrNull() ?: Long.MAX_VALUE
        fun covered() = newestT != null && newestT - oldestT >= spanMs
        val keep = ArrayList<String>()
        var changed = false
        // 0.8.5: TGFTP_PAR files at a time, newest first; results are taken in that order, each handed to the loop (onFile)
        // as soon as it and the ones before it are in. A pass stops starting files after TGFTP_BACKFILL_MS.
        val t0 = clock(); var next = 0
        while (next < older.size) {
            if (have >= count + 1 && covered()) break
            if (clock() - t0 > TGFTP_BACKFILL_MS) { log.add("tgftp backfill stopped after ${(clock() - t0) / 1000} s; ${older.size - next} older file(s) left for the next pass"); break }
            val par = if (underPressure()) 1 else TGFTP_PAR
            val batch = older.subList(next, minOf(older.size, next + par)); next += batch.size
            val work = batch.map { k -> keep += startOf(k); Triple(k, hist.getOrPut(startOf(k)) { Hist(k, "$TGFTP$icao/$k") }, 0) }
            val hadOf = work.map { it.second.data.size }
            coroutineScope {
                val jobs = work.map { (k, h, _) -> async { fetchTgftpFile(k, h, rg, capBytes, chunk) } }
                for ((i, w) in work.withIndex()) {
                    val (k, h, _) = w; val had = hadOf[i]
                    val first = jobs[i].await()
                    if (first > 0) { if (k in seen) refetched += first; see(k) }
                    if (h.data.size > had) { downloaded += h.data.size - had; changed = true }
                    val sw = L2.sweepsNear(h.vol, target, m)
                    have += sw.size; sw.minOfOrNull { it.t1 }?.let { if (it < oldestT) oldestT = it }
                    if (h.data.size > had) log.add("backfill $k: ${(h.data.size - had) / 1000} kB from tgftp")
                    onFile()
                }
            }
        }
        if (hist.keys.retainAll(keep.toSet())) changed = true
        return changed
    }
    /** 0.8.5: one older tgftp file, Range-read until done for the target (the old per-file loop body). Touches only [h];
     *  returns the size of the first piece when the file was empty before (for the refetch count), else 0. */
    private suspend fun fetchTgftpFile(k: String, h: Hist, rg: suspend (String, Long, Long) -> Pair<ByteArray, Long?>, capBytes: Int, chunk: Int): Int {
        var first = 0; var tried404 = false
        while (!h.doneForTarget && h.data.size < capBytes) {
            // v0.3.6.1: a single 404 on a listed file is retried once at once (the T5 sim's transient 404 marked a
            // listed file complete with no data, a permanent loop hole); a second 404 = the file is really gone
            val (b, tot) = try { rg(h.url ?: break, h.data.size.toLong(), h.data.size.toLong() + chunk - 1) }
                catch (e: HttpError) { if (e.code != 404) throw e
                    if (!tried404) { tried404 = true; log.add("tgftp 404 $k (backfill), retrying"); continue }
                    log.add("tgftp 404 $k (backfill)"); h.total = h.data.size.toLong(); break }
            if (tot != null) h.total = tot
            if (b.isEmpty()) { h.total = h.data.size.toLong(); break }
            if (h.data.isEmpty()) first = b.size
            h.data += b; h.parser.feed(b)
        }
        return first
    }
    private var dirList: List<Pair<String, Long>>? = null
    /** v0.7.4: archive listings of finished days (long loops only), by prefix. */
    private val pastDays = HashMap<String, List<String>>()
    /** r1: a finished day's listing is final (cached) only this long after its end (00:00 UTC). */
    val PAST_DAY_SETTLE_MS = 30 * 60_000L
    /** 0.7.15 (D, Claude #4): list the archive day(s) a cold backfill will need, while the first live poll runs (both
     *  days at once across 00:00 UTC). Starts 20 min earlier than backfill would from `now`, since backfill anchors at
     *  the oldest live volume. Only [warm] is written; backfill uses an entry once, within [WARM_MS]. */
    suspend fun prelist(count: Int, spanMs: Long) = coroutineScope {
        if (tdwr) return@coroutineScope
        val now = java.time.Instant.ofEpochMilli(clock()).atZone(java.time.ZoneOffset.UTC)
        val lookbackMin = maxOf((count + 4) * 11L, if (spanMs > 0L) (spanMs / 60_000L) + 45L else 0L) + 20
        val from = now.minusMinutes(lookbackMin)
        val days = if (from.toLocalDate() < now.toLocalDate()) 1 else 0
        (0..days).map { back -> val d = now.minusDays(back.toLong())
            val pre = "%04d/%02d/%02d/%s/".format(d.year, d.monthValue, d.dayOfMonth, icao)
            val sa = if (back == 0 && from.toLocalDate() == d.toLocalDate()) "&start-after=$pre$icao%04d%02d%02d_%02d%02d00".format(from.year, from.monthValue, from.dayOfMonth, from.hour, from.minute) else ""
            async { try { val t = clock(); val ks = listDay(pre, sa); if (ks.isNotEmpty()) warm[pre] = Triple(t, sa.substringAfter("start-after=", ""), ks) }
                catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { } }
        }.awaitAll()
        log.add("⏱ archive listing ahead +${sinceStart()} ms (${warm.size} day(s))")
    }
    private suspend fun warmOr(pre: String, sa: String): List<String> {
        val w = warm.remove(pre); val want = sa.substringAfter("start-after=", "")
        if (w != null && clock() - w.first <= WARM_MS && (w.second.isEmpty() || (want.isNotEmpty() && w.second <= want)))
            return if (want.isEmpty()) w.third else w.third.filter { it > want }
        return listDay(pre, sa)
    }
    /** r3: follows IsTruncated / NextContinuationToken (S3 returns at most 1000 keys a page; r2 read page 1 only). */
    internal suspend fun listDay(pre: String, sa: String): List<String> {
        val out = ArrayList<String>(); var tok: String? = null; var pages = 0
        do { val t = text("${ARCHIVE}?list-type=2&prefix=$pre$sa" + (tok?.let { "&continuation-token=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: ""))
            KEY.findAll(t).mapTo(out) { it.groupValues[1] }
            tok = if (t.contains("<IsTruncated>true</IsTruncated>")) NEXT_TOKEN.find(t)?.groupValues?.get(1) else null
        } while (tok != null && ++pages < MAX_LIST_PAGES)
        return out.filter { Regex("_V0\\d$").containsMatchIn(it) } }
    /** Bytes downloaded again for a file that was already fetched (should stay 0 since v0.3.5). */
    var refetched = 0L; private set
    private val seen = HashSet<String>()
    /** v0.3.6.1 (Q2): see backfill. Returns the start of the volume added to history, or null. */
    private class Behind(val pn: Int, val st: String, val ks: List<String>, val v: Vol)
    /** 0.7.15: the checks of 0.7.14's chunkBehindPrev (on the backfill coroutine); null = nothing to pull. */
    /** r2 (Claude #2): one volume's timings, rolled into one "backfill summary" line. */
    data class VolStat(val st: String, val netMs: Long, val parseMs: Long, val waitMs: Long, val bytes: Long, val reqs: Int)
    /** r2 (Claude #2): totals, medians and the slowest volume of one backfill pass (null = nothing fetched). */
    internal fun summary(st: List<VolStat>, ab: Long = aheadBytes, au: Long = aheadUsed): String? {
        if (st.isEmpty()) return null
        fun med(f: (VolStat) -> Long) = st.map(f).sorted()[st.size / 2]
        val slow = st.maxByOrNull { it.netMs + it.parseMs + it.waitMs }!!
        return "backfill summary: ${st.size} volume(s), ${st.sumOf { it.bytes } / 1000} kB in ${st.sumOf { it.reqs }} request(s); " +
            "fetch ${st.sumOf { it.netMs }} ms (median ${med { it.netMs }}), parse ${st.sumOf { it.parseMs }} ms (median ${med { it.parseMs }}), " +
            "wait ${st.sumOf { it.waitMs }} ms; slowest ${slow.st} ${slow.netMs}+${slow.parseMs}+${slow.waitMs} ms; " +
            "chunks fetched ahead ${ab / 1000} kB, unused ${(ab - au).coerceAtLeast(0) / 1000} kB"
    }
    private suspend fun chunkBehindPrevPlan(archiveKeys: List<String>, keepFrom: Long, prevNum: Int? = null): Behind? {
        val pnum = prev?.num ?: prevNum ?: return null; val i = order.indexOf(pnum); if (i < 1) return null
        val pn = order[i - 1]; val ks = listKeys(pn); val st = ks.firstOrNull()?.let { startOf(it) } ?: return null
        if ((startMs(st) ?: 0L) < keepFrom || archiveKeys.any { near(startOf(it), st) } || hist.values.any { near(it.start, st) }) return null
        return Behind(pn, st, ks, Vol(pn, "chunks", keepFor(target), clock))
    }
    /** 0.7.15: the GETs (any coroutine; touches only the plan's own Vol). */
    private suspend fun chunkBehindPrevPull(b: Behind, gate: suspend (() -> Unit) -> Unit) { val v = b.v; pull(v, b.ks, record = false, gate = gate, keepAhead = false) { v.targetDone(target) } }
    /** 0.7.15: back on the backfill coroutine: counters, then history (as 0.7.14 did right after its pull). */
    private fun chunkBehindPrevApply(b: Behind): Boolean {
        val v = b.v; if (v.chunks.isEmpty()) return false
        downloaded += v.bytes + v.spare.values.sumOf { it.size.toLong() }; lastNew = clock(); v.keys.forEach { liveSeen += startOf(it) }
        if (b.ks.lastOrNull()?.endsWith("-E") == true && v.keys.size == b.ks.size) v.ended = true
        log.add("chunks backfill: volume ${b.pn} (${b.st}) from the chunks bucket, ${v.chunks.size} of ${b.ks.size} chunks")
        retire(v); return hist.values.any { h -> near(h.start, b.st) }
    }
    /** Volume starts that were downloaded live (chunks or tgftp), to count bytes fetched a second time. */
    private val liveSeen = HashSet<String>()
    /** v0.3.6 (S5): remember a tgftp name / live start; forget ones older than SEEN_KEEP_MS (0.3.5 kept them all session). */
    private fun see(name: String) { seen += name; liveSeen += startOf(name); val ms = startMs(name) ?: return
        if ((seen.size + liveSeen.size) % 16 == 0) { seen.removeIf { (startMs(it) ?: ms) < ms - SEEN_KEEP_MS }; liveSeen.removeIf { (startMs(it) ?: ms) < ms - SEEN_KEEP_MS } } }
    internal val seenSize get() = seen.size + liveSeen.size
    /** v0.3.5 (TDWR) / v0.3.6 (NEXRAD, F2): a volume leaving the live pair becomes loop history instead of being dropped
     *  and downloaded again. Volumes that finished downloading (ended) are retired, and unfinished ones that already hold a
     *  complete target-tilt sweep (T5); anything else is dropped and backfill fetches it from the archive. TDWR keeps the whole file (every ~1-min low-tilt repeat is a frame). NEXRAD
     *  keeps chunks[0..lastUseful] (the S chunk + every chunk that fed a target-tilt cut, SAILS repeats included) and has
     *  no URL, so it is never Range-extended. */
    private fun retire(v: Vol) {
        val name = v.keys.firstOrNull() ?: return
        // T5 found: a pause mid-volume left cur unfinished; 0.3.6's first cut dropped it and the archive copy of the same
        // sweep was downloaded again. An unfinished volume that already holds a complete target-tilt sweep is retired too.
        val usable = v.ended || L2.sweepsNear(v.vol, target, histMom).isNotEmpty()
        if (!usable || v.chunks.isEmpty()) { log.add("dropped unfinished ${startOf(name)} (no complete sweep; not retired)")
            // nothing of it is held any more, so fetching it from the archive later is not a re-download (T5)
            seen.remove(name); liveSeen.remove(startOf(name)); return }
        val st = startOf(name)
        val n = if (tdwr) v.chunks.size else maxOf(1, v.lastUseful + 1)
        val o = java.io.ByteArrayOutputStream(); v.chunks.take(n).forEach { o.write(it) }
        val bytes = o.toByteArray()
        if (hist.values.any { near(it.start, st) && it.data.size >= bytes.size }) return
        // v0.3.6.1 (Q1): an unfinished NEXRAD volume that does not yet hold every target cut of its VCP keeps its archive
        // URL: chunks[0..lastUseful] is a byte prefix of the archive file, so backfill Range-extends it from data.size
        // once the archive lists it (0.3.6 gave it no URL, so a SAILS repeat scanned after a pause was never fetched)
        val extend = !v.ended && (tdwr || !v.targetDone(target))
        val h = Hist(if (tdwr) name else archiveKey(st), if (tdwr) "$TGFTP$icao/$name" else if (extend) ARCHIVE + archiveKey(st) else null)
        // review (smaller items): 0.3.5 set total = data.size here, marking a partial file complete. An unfinished file
        // keeps total = null so backfill can Range-extend it later.
        h.retired = true; h.data = bytes; h.total = if (extend) null else bytes.size.toLong(); h.reparse()
        hist.keys.filter { near(it, st) }.forEach { hist.remove(it) }
        hist[st] = h
        log.add("retired $st → loop history (${bytes.size / 1000} kB${if (tdwr) "" else ", $n of ${v.chunks.size} chunks"}${if (v.ended) "" else ", unfinished"})")
    }
    /** Archive bucket key of a NEXRAD volume from its start (chunk volume start == archive file time, checked). */
    fun archiveKey(start: String): String = "${start.substring(0, 4)}/${start.substring(4, 6)}/${start.substring(6, 8)}/$icao/$icao${start}_V06"

    /** TDWR poll: the newest tgftp file grows while the volume is scanned, so it is Range-appended like a chunk
     *  stream; when a newer file appears the old one is completed and becomes `prev`. */
    private suspend fun tgftpStep(): Boolean {
        val rg = range ?: throw RuntimeException("range requests unavailable")
        val list = parseDirList(text("$TGFTP$icao/dir.list")).also { dirList = it }
        val newest = list.lastOrNull()?.first ?: throw RuntimeException("no TDWR files for $icao on tgftp")
        suspend fun grow(v: Vol): Boolean { var any = false
            // T5: a name counts as seen only once bytes of it arrived (0.3.5 marked it before the request, so a request
            // that failed made the retry count as a re-download)
            val again = v.bytes == 0L && v.keys.first() in seen
            while (true) { val from = v.bytes; val (b, _) = rg("$TGFTP$icao/${v.keys.first()}", from, from + 2_000_000 - 1)
                if (b.isEmpty()) break; if (from == 0L) see(v.keys.first()); if (again) refetched += b.size; v.append(b); downloaded += b.size; any = true; lastNew = clock(); if (b.size < 2_000_000) break }
            return any }
        suspend fun growOk(v: Vol): Boolean = try { grow(v); true } catch (e: HttpError) { if (e.code != 404) throw e; log.add("tgftp 404 ${v.keys.first()}"); false }
        var changed = false
        var c = cur
        if (c == null || c.keys.first() != newest) {
            val prevName = list.getOrNull(list.size - 2)?.first
            val names = list.mapTo(HashSet()) { it.first }
            val oldName = c?.keys?.first()
            // v0.3.6 (F1): a live pair gone from dir.list (tgftp rotated it out) or older than the loop span is stale: drop
            // it without growing or retiring it. 0.3.5 grew it anyway; the Range request 404'd, cur never advanced and
            // every poll failed until the app was killed.
            val stale = oldName != null && (oldName !in names || (startMs(newest) ?: 0L) - (startMs(oldName) ?: 0L) > LOOP_MAX_SPAN_MS)
            if (stale) { log.add("tgftp: live file $oldName stale (${if (oldName !in names) "gone from dir.list" else "older than the loop"}); dropped")
                cur = null; prev = null; c = null; resets++; changed = true }
            // v0.3.6.2: the file that just stopped being the newest is NOT complete yet (0.3.6/0.3.6.1 marked it ended
            // here; tgftp lists the next file 9–24 s after it starts but finishes the old one ~18 s after that, so the
            // last cut(s) could be frozen out). It keeps growing on later polls (below) until it settles.
            else if (c != null) { growOk(c); c.rolledAt = clock(); changed = true }
            // v0.3.5: `prev` is always the file just before the newest one, so a file skipped during a poll pause is never
            // lost (the 1:55 → 2:05 PM CT jump on Nov 2). v0.3.6: the new prev/cur are assigned BEFORE anything is
            // retired, so a cancellation while the new prev downloads leaves the old pair untouched (0.3.5 could leave
            // cur/prev pointing at volumes already copied into history → the new prev was downloaded again from byte 0).
            val old = listOfNotNull(prev, c)
            val newPrev = when {
                prevName == null -> null
                c != null && c.keys.first() == prevName -> c
                prev?.keys?.first() == prevName -> prev
                hist.values.any { it.key == prevName && it.total != null } -> null          // already complete in history
                else -> Vol(startOf(prevName).takeLast(6).toInt(), "tgftp", keepFor(target), clock).also { p -> p.keys += prevName; growOk(p); p.rolledAt = clock() }
            }
            val newCur = Vol(startOf(newest).takeLast(6).toInt(), "tgftp", keepFor(target), clock).also { it.keys += newest }
            prev = newPrev?.takeIf { it.ended || it.chunks.isNotEmpty() }; cur = newCur; c = newCur; changed = true
            old.filter { it !== prev && it !== cur }.forEach { retire(it) }
            log.add("tgftp rollover → $newest (prev ${prev?.keys?.first() ?: "none"})")
        } else prev?.let { p -> if (!p.ended) {
            // v0.3.6.2: finish the previous file: grow it until a poll brings nothing new ≥ PREV_SETTLE_MS after rollover
            val before = p.bytes
            val ok = growOk(p)
            if (p.bytes > before) changed = true
            else if (!ok || clock() - p.rolledAt >= PREV_SETTLE_MS) { p.ended = true; log.add("tgftp ${p.keys.first()} complete (${p.bytes / 1000} kB)") } } }
        return grow(c!!) || changed
    }

    private fun near(a: String, b: String): Boolean { val x = startMs(a); val y = startMs(b)
        return if (x == null || y == null) a == b else abs(x - y) < NEAR_MS }

    /** Loop frames for a moment, oldest → newest: every distinct sweep at the tilt (L2.sweepsNear) of every live and
     *  history volume; pickEven chooses the grid. v0.3.6 (F10): NEXRAD too (0.3.5 took pickCut = the SAILS repeat for
     *  live volumes but the first sweep for archive history, so spacing jittered ~2 min and a frame's time jumped back
     *  when its volume retired). v0.3.6 (F5): the id is the scan ("t1@elNum"), not its container, so a scan keeps its
     *  rendered frame when its file moves from live to history. Frames older than max(LOOP_MAX_SPAN_MS, loopSpanMs)
     *  before the newest are dropped. */
    fun frames(m: Int): List<Triple<String, Volume, Cut>> {
        val out = ArrayList<Triple<String, Volume, Cut>>()
        fun add(v: Volume) { L2.sweepsNear(v, target, m).forEach { out += Triple("${it.t1}@${it.elNum}", v, it) } }
        for (h in hist.values) add(h.vol)
        for (v in listOfNotNull(prev, cur)) add(v.vol)
        val s = out.sortedBy { it.third.t1 }.distinctBy { it.third.t1 / 30_000 }
        val newest = s.lastOrNull()?.third?.t1 ?: return s
        return s.filter { newest - it.third.t1 <= maxOf(LOOP_MAX_SPAN_MS, loopSpanMs) }
    }

    /** v0.7.4 (long loops): history volumes whose every sweep at the tilt is older than [before] (the oldest detail
     *  frame) and that are fully read are compacted to stubs holding only the sweeps in [keepIds] ("t1@elNum", the
     *  drawn archive frames). Live volumes are never touched. Returns how many were compacted. */
    fun compact(before: Long, keepIds: Set<String>): Int {
        // r1 (Claude 0.7.4 review B): never for TDWR. A compacted TDWR volume can be read again only from tgftp, which
        // keeps a short window and is not disk-cached (its files grow): after a product or tilt change every compacted
        // TDWR volume older than that window 404'd and left the loop for good. TDWR loops are capped instead
        // (LoopLen.TDWR_MAX), so their decoded volumes stay bounded.
        if (tdwr) return 0
        var n = 0
        for (h in hist.values) {
            if (h.compact != null || h.data.isEmpty() || !h.doneForTarget) continue
            val sw = L2.sweepsNear(h.parser.vol, target, histMom)
            if (sw.isEmpty() || sw.any { it.t1 >= before }) continue
            h.compactTo(sw.filter { "${it.t1}@${it.elNum}" in keepIds }); n++
        }
        if (n > 0) log.add("long loop: $n archive volume(s) drawn and dropped from memory (${decodedHist} still decoded)")
        return n
    }
    /** v0.7.4: history volumes held decoded (not compacted, with bytes). */
    val decodedHist: Int get() = hist.values.count { it.compact == null && it.data.isNotEmpty() }
    /** v0.7.4: archive frames [ids] ("t1@elNum") must be drawn again: their stub volumes are read again on the next
     *  backfill ([restoreWanted]). */
    fun restore(ids: Collection<String>): Int {
        var n = 0
        for (h in hist.values) { val c = h.compact ?: continue
            if (L2.sweepsNear(c, target, histMom).any { "${it.t1}@${it.elNum}" in ids }) { h.restore(); n++ } }
        if (n > 0) { restoreWanted = true; restoredVolumes += n; log.add("long loop: $n archive volume(s) read again (frames to redraw)") }
        return n
    }
    @Volatile var restoreWanted = false
    /** r1: archive volumes sent back for reading again since this feed started (tests, diagnostics). */
    @Volatile var restoredVolumes = 0; private set
    private suspend fun listVols(): List<Int> = L2.orderVolumes(PFX.findAll(text("${CHUNKS}?list-type=2&prefix=$icao/&delimiter=/")).map { it.groupValues[1].toInt() }.toList())
    /** r3 (Claude opt 2): [after] = the last key already held; only newer keys are listed (S3 lists in key order). */
    private suspend fun listKeys(n: Int, after: String? = null): List<String> =
        KEY.findAll(text("${CHUNKS}?list-type=2&prefix=$icao/$n/" + (if (listAfter && after != null) "&start-after=$after" else ""))).map { it.groupValues[1] }.toList().sorted()
    internal var listAfter = true
    /** 0.7.15 (C): up to [pullWindow] chunk GETs in flight (1 with light data, so nothing past its stop point is fetched);
     *  every chunk is fed to the parser in KEY ORDER on this coroutine, one whole chunk at a time (a fetch is never
     *  half-applied). [stop] is checked before each chunk is applied; GETs still in flight then are cancelled and their
     *  bytes are not used. A failed GET throws after the chunks before it were applied (as 0.7.14). */
    /** r2 (Claude #5): chunks fetched past a stop point (kept on the Vol for its next pull) and how many of them were
     *  used later; the difference is bytes downloaded for nothing (Data log, backfill summary). */
    // 0.8.1 (Claude r1 Low / Gemini): added from the concurrent beside-pull and behind-pull: atomic (a @Volatile += lost updates)
    private val aheadBytesA = java.util.concurrent.atomic.AtomicLong(); private val aheadUsedA = java.util.concurrent.atomic.AtomicLong()
    val aheadBytes: Long get() = aheadBytesA.get()
    val aheadUsed: Long get() = aheadUsedA.get()
    /** r3 (Claude #5 / Gemini): only the current volume keeps chunks fetched past its stop ([keepAhead]); prev and
     *  behind pulls never pull again, so they keep one GET in flight once the tilt's last cut has started. */
    internal var oneNearEnd = true
    private suspend fun pull(v: Vol, keys: List<String>, record: Boolean = true, gate: (suspend (() -> Unit) -> Unit)? = null, keepAhead: Boolean = true, stop: () -> Boolean = { false }): Boolean {
        val w = if (light) 1 else pullWindow
        var any = false
        // fetch result: (bytes, came from the Vol's kept chunks)
        val left = orderedFetch(keys.filter { it !in v.keys }, w, { k -> v.spare.remove(k)?.let { it to true } ?: run { val n0 = System.nanoTime()
                    val b = fetch(CHUNKS + k); pullNetNs.addAndGet(System.nanoTime() - n0); b to false } }, stop,
                if (keepAhead || !oneNearEnd) null else ({ if (lastTargetCutStarted(v.vol, target)) 1 else w })) { k, (b, kept) ->
            // 0.8.1 (Gemini): the first chunk's arrival is stamped BEFORE its decode, with the GET / decode totals at that
            // moment, so "fetch rest" and the GET / decode parts after it cover the same span (0.8.0 stamped after the decode)
            if (record && !chunkLogged && firstChunkAt == 0L) { firstChunkAt = clock(); firstChunkNetNs = pullNetNs.get(); firstChunkParseNs = pullParseNs.get() }
            val add = { val p0 = System.nanoTime(); v.add(k, b); pullParseNs.addAndGet(System.nanoTime() - p0) }   // 0.8.0 (A2)
            if (gate != null) gate { add() } else add(); any = true
            if (kept) aheadUsedA.addAndGet(b.size.toLong()) else if (record) downloaded += b.size
            if (record) { lastNew = clock(); liveSeen += startOf(k)
                if (!chunkLogged) { chunkLogged = true; log.add("⏱ first chunk +${sinceStart()} ms") } } }
        var kb = 0L
        for ((k, r) in left) { val (b, kept) = r; if (keepAhead) v.spare[k] = b; if (!kept) { kb += b.size; aheadBytesA.addAndGet(b.size.toLong()); if (record) downloaded += b.size } }
        if (kb > 0) log.add("chunks: ${left.count { !it.second.second }} chunk(s) past the stop ${if (keepAhead) "kept for the next pull" else "dropped"} (${kb / 1000} kB)")
        return any
    }

    /** The previous volume from the chunks bucket (step(), or [pullPrev] after the first frame). True = pulled. */
    private suspend fun pullPrevOf(cv: Vol): Boolean {
        var pulled = false
        if (prev == null && order.size >= 2 && order.indexOf(cv.num) >= 1 && order[order.indexOf(cv.num) - 1] != prevInHist) {
            val pn = order[order.indexOf(cv.num) - 1]
            val pk = listKeys(pn)
            // v0.3.6.1: found by the Q1 test: after a stale resync the volume before the new one is often the one just
            // retired to history; 0.3.6 pulled it again from the chunks bucket (and backfill then dropped the history
            // copy). Now history keeps it (Range-extended from the archive if unfinished, Q1) and prev stays empty.
            val pst = pk.firstOrNull()?.let { startOf(it) }
            if (pst != null && hist.values.any { near(it.start, pst) }) { prevInHist = pn; log.add("chunks: previous volume $pn already in loop history"); return false }
            val p = Vol(pn, "chunks", keepFor(target), clock)
            // a failed pull throws its partial bytes away: they are not held, so the archive copy is not a re-download
            // v0.3.6.1 (Q5): pulled only through the last target-tilt cut of its VCP (Message 5 in the S chunk), about a
            // third of the volume for 0.5° without SAILS; everything after it is never shown
            val pt0 = clock()
            val ok = try { pull(p, pk, keepAhead = false) { p.targetDone(target) } } catch (e: Exception) { p.keys.firstOrNull()?.let { liveSeen.remove(startOf(it)) }; throw e }
            pulled = ok   // r4: returned directly (r3 kept a mutable prevPulledNow)
            // r2 (Claude #7): how long the previous volume's pull takes before the first frame (phone checklist)
            if (ok && !prevLogged) { prevLogged = true; log.add("⏱ prev pulled +${sinceStart()} ms (${p.chunks.size} chunks, ${clock() - pt0} ms)") }
            if (ok) { prev = p; log.add("chunks: previous volume $pn as prev (${p.chunks.size} chunks${if (p.ended) "" else ", through the last ${target}° cut"})") }
        }
        return pulled
    }
    /** 0.8.0 (A1): the previous volume to pull beside the backfill (null = none; the same checks as [pullPrevOf]). */
    private class PrevPlan(val pn: Int, val st: String, val ks: List<String>, val v: Vol, val t0: Long)
    private suspend fun prevPlan(): PrevPlan? {
        val cv = cur ?: return null; val i = order.indexOf(cv.num)
        if (prev != null || i < 1) return null
        val pn = order[i - 1]; if (pn == prevInHist) return null
        val pk = listKeys(pn); val pst = pk.firstOrNull()?.let { startOf(it) } ?: return null
        if (hist.values.any { near(it.start, pst) }) { prevInHist = pn; log.add("chunks: previous volume $pn already in loop history"); return null }
        return PrevPlan(pn, pst, pk, Vol(pn, "chunks", keepFor(target), clock), clock())
    }
    /** 0.8.0 (A1): back on the backfill coroutine: counters, then `prev` (what [pullPrevOf] did after its pull). A failed
     *  pull leaves [prevPending] set, so the app's after-backfill [pullPrev] tries again. */
    private fun prevApply(p: PrevPlan, err: Throwable?): Boolean {
        val v = p.v
        if (err != null || v.chunks.isEmpty()) { prevPending = true; log.add("chunks: previous volume pull beside the backfill failed: ${err?.message ?: "no chunks"}"); return false }
        downloaded += v.bytes; lastNew = clock(); v.keys.forEach { liveSeen += startOf(it) }
        if (!prevLogged) { prevLogged = true; log.add("⏱ prev pulled +${sinceStart()} ms (${v.chunks.size} chunks, ${clock() - p.t0} ms, beside the backfill)") }
        prevBeside++; prev = v; log.add("chunks: previous volume ${p.pn} as prev (${v.chunks.size} chunks${if (v.ended) "" else ", through the last ${target}° cut"}, beside the backfill)")
        return true
    }
    /** r3 (Claude opt 1): the previous volume deferred by the first poll; failures are logged (the next step retries). */
    suspend fun pullPrev(): Boolean {
        if (!prevPending) return false; prevPending = false
        val cv = cur ?: return false
        return try { pullPrevOf(cv) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { log.add("chunks: previous volume pull failed: ${e.message}"); false }
    }
    /** One poll. Returns true if new radials were decoded. */
    suspend fun step(): Boolean {
        if (mode == "archive") {
            // v0.3.8.1: after ARCHIVE_PROBE_MS, list AND fetch one chunk before leaving archive
            if (clock() - archiveSince >= ARCHIVE_PROBE_MS) {
                try {
                    val vols = listVols()
                    if (vols.isNotEmpty()) {
                        val k = listKeys(vols.last()).firstOrNull()
                        if (k != null && chunkKeyLive(k, clock())) {   // 0.8.4: a stale chunk feed is not a way back
                            fetch(CHUNKS + k)   // prove GETs work, not just listing
                            mode = "chunks"; archiveSince = 0L; chunkFails = 0
                            log.add("chunks probe OK → leaving archive"); return step()
                        }
                    }
                    archiveSince = clock(); log.add("chunks probe: list empty, stay on archive")
                } catch (e: kotlinx.coroutines.CancellationException) { throw e
                } catch (e: Exception) {
                    archiveSince = clock()   // v0.3.8.1: don't re-probe every poll
                    log.add("chunks probe failed: ${e.message}")
                }
            }
            return archiveStep()
        }
        if (mode == "tgftp") return tgftpStep()
        try {
            val c0 = cur
            val stale = c0 != null && !c0.ended && clock() - lastNew > 8 * 60_000
            var changed = false
            if (c0 == null || stale) resync(if (c0 == null) "start" else "volume ${c0.num} stale (no new chunk for 8 min)")
            val c = cur!!
            // 0.7.15 (C): on the feed's first poll the current volume is pulled only to the end of the shown tilt's first
            // group (draw first); the rest of the volume comes on the next poll (10 s), as light data does every poll
            val first = c0 == null || firstPending; firstPending = false
            // v0.7.0 light data: a live volume already holding every cut of the shown tilt is not listed or pulled again
            if (!lightDone(c)) changed = pull(c, listKeys(c.num, c.keys.lastOrNull()).also { if (!listLogged) { listLogged = true; log.add("⏱ chunk listing +${sinceStart()} ms (${it.size} chunks)") } }) {
                lightDone(c) || (first && firstPullStop && firstGroupDone(c.vol, target) == true) } || changed
            if (c.ended || lightDone(c)) {                    // volume finished (light: done for the shown tilt): move on when the next one starts
                order = listVols()
                val i = order.indexOf(c.num); val behind = order.size - 1 - i
                if (i < 0 || behind > 1) {
                    // v0.3.6 (F3): far behind (app was paused): jump to the newest volume. 0.3.5 walked forward one volume
                    // per 10-s poll (c.num + 1) and downloaded every chunk of each old volume first.
                    resync(if (i < 0) "volume ${c.num} gone" else "$behind volumes behind")
                    val nc = cur!!; changed = pull(nc, listKeys(nc.num)) { lightDone(nc) } || changed
                } else if (behind == 1) {
                    val next = order[i + 1]; val nk = listKeys(next)
                    if (nk.isNotEmpty()) {
                        // v0.3.6 (F2): the old `prev` becomes loop history (0.3.5 dropped it); prev/cur assigned first
                        val oldPrev = prev; val n = Vol(next, "chunks", keepFor(target), clock)
                        prev = c; cur = n; oldPrev?.let { retire(it) }
                        log.add("chunks: volume ${c.num} → $next")
                        changed = pull(n, nk) { lightDone(n) } || changed }
                }
            }
            val cv = cur!!
            // v0.3.6 (T5): always fill prev from the chunks bucket (0.3.5 did only while cur had no target sweep yet;
            // otherwise the volume before the newest waited for the archive, 0–8 min, and was a loop hole meanwhile)
            // r3 (Claude opt 1 / Gemini A): first poll and the tilt is already on hand → draw first, prev after (pullPrev)
            if (first && renderBeforePrev && prev == null && (lightDone(cv) || firstGroupDone(cv.vol, target) == true)) prevPending = true
            else if (pullPrevOf(cv)) changed = true
            chunkFails = 0
            return changed
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Exception) {
            log.add("chunks poll failed: ${e.message}")
            chunkFails++
            // v0.3.8.1: fall back after FAIL_TO_ARCHIVE consecutive failures (or immediately when cur==null at start)
            if (cur == null || chunkFails >= FAIL_TO_ARCHIVE) {
                val n = chunkFails; mode = "archive"; archiveSince = clock(); chunkFails = 0
                log.add("chunks unusable → archive files (fails=$n)"); return archiveStep()
            }
            throw e
        }
    }

    /** v0.3.6.1 (Q4): one way to (re)start the live pair: list the volumes and start at the newest; the old pair is
     *  retired (loop history) or dropped. Used at start, when the current volume went stale (no new chunk for 8 min,
     *  e.g. after the screen was off) and when the app fell more than one volume behind (0.3.6 had two copies of this). */
    /** v0.3.6.1: volume number whose prev fill was skipped because it is already loop history. */
    private var prevInHist = -1
    private suspend fun resync(reason: String) {
        order = listVols(); if (order.isEmpty()) throw RuntimeException("no real-time chunks for $icao")
        val last = order.last(); val c = cur
        if (c?.num != last) {
            // 0.8.4: the "newest" folder must hold a live volume; otherwise this throws and the caller falls back to the
            // archive files (immediately at start, after FAIL_TO_ARCHIVE fails later)
            val k0 = KEY.find(text("${CHUNKS}?list-type=2&prefix=$icao/$last/&max-keys=1"))?.groupValues?.get(1)
            if (k0 != null && !chunkKeyLive(k0, clock())) throw RuntimeException("real-time chunks for $icao are stale (newest folder $last starts ${k0.substringAfterLast('/').take(15)} UTC)")
            val old = listOfNotNull(prev, c); val n = Vol(last, "chunks", keepFor(target), clock)
            prev = null; cur = n; old.forEach { retire(it) }
            if (c != null) jumped++
            log.add("chunks: $reason; ${if (c == null) "start at" else "jumped to"} volume $last")
        }
        lastNew = clock()
    }

    internal suspend fun archiveStep(): Boolean {
        val now = java.time.Instant.ofEpochMilli(clock()).atZone(java.time.ZoneOffset.UTC)
        var keys = emptyList<String>()
        for (back in 0..1) { val d = now.minusDays(back.toLong())
            val pre = "%04d/%02d/%02d/%s/".format(d.year, d.monthValue, d.dayOfMonth, icao)
            keys = listDay(pre, "")   // r4 (Gemini): follows IsTruncated like the backfill listing
            if (keys.isNotEmpty()) break }
        val k = keys.maxOrNull() ?: throw RuntimeException("no Level II volumes for $icao")
        if (cur?.keys?.firstOrNull() == k) return false
        val v = Vol(0, "archive", keepFor(target), clock); val b = fetch(ARCHIVE + k); downloaded += b.size; archiveBytes += b.size; v.add(k, b)
        prev = cur; cur = v; return true
    }

    /** Newest displayable cut for a moment: current volume first, then the previous one. */
    fun pick(m: Int): Pair<Vol, Cut>? {
        cur?.let { v -> L2.pickCut(v.vol, target, m)?.let { return v to it } }
        prev?.let { v -> L2.pickCut(v.vol, target, m)?.let { return v to it } }
        return null
    }
    /** v0.3.6 (F8): start of the oldest volume of the live pair (holes after it fill on the next poll). */
    fun liveOldestMs(): Long? = listOfNotNull(prev, cur).mapNotNull { v -> v.keys.firstOrNull()?.let { startMs(it) } }.minOrNull()
    fun tilts(): List<Float> {
        val t = (cur?.vol?.tilts ?: emptyList()).ifEmpty { prev?.vol?.tilts ?: emptyList() }
        val vcp = (cur?.vol?.vcpEl ?: prev?.vol?.vcpEl)
        // v0.7.4 (Claude 0.7.3 review): the chips name the VCP's commanded angles, like the header (Logic.elLabel); the
        // measured groups flipped 0.4°/0.5° between volumes on KAMA's 0.48° cut
        val cmd = commandedTilts(t, vcp)
        // v0.7.0 light data: the live volume stops after the shown tilt, so its decoded cuts do not list the higher tilts;
        // the VCP (Message 5) still names every one, so the tilt picker keeps them all
        if (!light || tdwr || vcp == null) return cmd
        return mergeTilts(cmd, vcp.toList())
    }
}
