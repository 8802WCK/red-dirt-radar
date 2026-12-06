package com.william.radar.nativeapp

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/** 0.8.5: a tgftp file older than this (by its name's time) is final and may be disk-cached. */
internal const val TGFTP_FINISHED_MS = 15 * 60_000L
private val TGFTP_TIME = Regex("_(\\d{8})_(\\d{6})\\.bz2$")

/** v0.7.0 (parked item 2, Nov 16 audit): a small on-disk blob store in the app's cache directory, so data the phone
 *  already downloaded survives a relaunch instead of being fetched again. Bounded by total size and by age since last
 *  use; the least recently used blobs go first. Android may also clear the cache directory itself (that only costs a
 *  re-download). Writes go to a temp file and are renamed into place, so a crash mid-write never leaves a half blob.
 *  Thread-safe (one lock per store). Pure JVM (java.io only), unit-tested with a virtual clock. */
class DiskCache(val dir: File, maxBytes: Long, val maxAgeMs: Long,
                /** r3 (Claude opt 3): where [putAsync] writes run (null = on the caller, as r2). Before [clock] so a
                 *  trailing `{ now }` stays the clock (gate run 1: it bound to this Executor, a SAM type). */
                private val writer: java.util.concurrent.Executor? = null,
                private val clock: () -> Long = System::currentTimeMillis) {
    /** r4: blobs handed to [putAsync] and not on disk yet (tests, heap accounting). */
    internal val pendingCount: Int get() = pending.size
    /** r3 (Claude opt 3): blobs handed to [putAsync] and not yet on disk; [get] answers from here first. */
    private val pending = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    /** r4 (Claude): bytes of the blobs in [pending] (summed, so it cannot drift; [pending] holds at most a few). */
    internal val pendingBytes: Long get() = pending.values.sumOf { it.size.toLong() }
    /** r4 (Claude): key -> ticket of its newest [putAsync]; a write whose ticket is no longer the newest is skipped, so an older, shorter blob never lands over a newer one. */
    private val tickets = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val ticketSeq = AtomicLong()
    private val keyLocks = Array(16) { Any() }
    private fun keyLock(key: String) = keyLocks[(key.hashCode() and 0x7fffffff) % keyLocks.size]
    @Volatile private var gen = 0
    /** r3 (Gemini): called by [clear] (CachedRange drops its memory copies). */
    val onClear = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    /** r3 (Claude opt 3): [put] on [writer]; until it lands, [get] returns [b]. A write queued before [clear] is dropped. */
    fun putAsync(key: String, b: ByteArray) {
        val w = writer ?: return put(key, b)
        if (b.size > maxBytes) return
        val g = gen   // r4 (Gemini): gen first, so a clear() between the next lines drops this write
        val t = ticketSeq.incrementAndGet(); tickets[key] = t
        pending[key] = b   // r4 (Claude): the newest copy replaces an older one still waiting (it is never written)
        // r4 (Claude): at most PENDING_CAP_BYTES wait to be written; past that the caller writes now (a slow writer slows
        // the caller down instead of holding more memory)
        if (pendingBytes > PENDING_CAP_BYTES) { writeNewest(key, b, t, g); return }
        try { w.execute { writeNewest(key, b, t, g) } }
        catch (e: java.util.concurrent.RejectedExecutionException) { writeNewest(key, b, t, g) }
    }
    /** r4 (Claude): writes [b] only if it is still this key's newest [putAsync] copy and no [clear] came since; writes of one key are serialised. */
    private fun writeNewest(key: String, b: ByteArray, t: Long, g: Int) {
        try { synchronized(keyLock(key)) { if (gen == g && tickets[key] == t) put(key, b) } }
        finally { pending.remove(key, b); tickets.remove(key, t) }
    }
    /** r1: settable (Caches.sizeL2: the Level II store follows the loop length). */
    @Volatile var maxBytes: Long = maxBytes
    private fun file(key: String) = File(dir, sha(key))
    /** The blob for [key], or null (missing, too old, unreadable). A hit counts as a use (LRU).
     *  r3 (Claude opt 3): no lock (r2 read the file under the store's lock, so one slow read held up every put):
     *  blobs are renamed into place whole, so a read sees an old or a new blob, never half of one. */
    fun get(key: String): ByteArray? {
        pending[key]?.let { return it }
        val f = file(key); if (!f.isFile) return null
        // r3: a lastModified of 0 (setLastModified failed) must not count as “older than maxAge” — that deleted
        // good blobs; a transient read error must not delete them either (gate run 2: relaunch missed 2 of 6)
        val mt = f.lastModified()
        if (mt > 0L && clock() - mt > maxAgeMs) { f.delete(); approx.set(-1); return null }
        return try { f.readBytes().also { f.setLastModified(clock()) } } catch (e: Exception) { null }
    }
    /** Store [b] under [key] (replacing any older blob), then trim the store to its bounds. A blob larger than the whole
     *  store is not kept. Failures (disk full, no directory) are ignored: the cache is an optimisation only. */
    fun put(key: String, b: ByteArray) {
        if (b.size > maxBytes) return
        // r3 (Claude opt 3): the file is written and renamed outside the lock (a temp name per thread); only the
        // running total and the trim decision are taken under it
        val f = file(key); val tmp = File(dir, f.name + "." + Thread.currentThread().id + ".tmp")
        val was = if (f.isFile) f.length() else 0L
        try { dir.mkdirs(); tmp.writeBytes(b); if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) { tmp.delete(); approx.set(-1); return } }; f.setLastModified(clock()) }
        catch (e: Exception) { tmp.delete(); approx.set(-1); return }
        account(b.size - was)
    }
    @Synchronized private fun account(delta: Long) {
        // r1 (second 0.7.4 review, opt 14): the directory is listed and every blob stat'ed only when the running total
        // is over the budget, the total is not known yet, or the age sweep is due; 0.7.4 did it on every put (two puts
        // per archive volume: ~80,000 stat calls over a 200-frame load)
        // r4 (Claude): the total is an AtomicLong (r3: `approx += delta` here raced with `approx = -1` elsewhere, which could skip the trim for up to an hour)
        approx.updateAndGet { if (it >= 0) it + delta else it }
        val a = approx.get()
        if (a < 0 || a > maxBytes || clock() - lastTrim >= trimEveryMs) trim()
    }
    /** r1 (opt 14): bytes held, kept up to date by [put] / [get] / [trim]; −1 = not known (the next put lists the store). */
    private val approx = AtomicLong(-1L)
    private var lastTrim = Long.MIN_VALUE / 2
    /** r1: the age sweep runs at most this often from [put] (a quarter of [maxAgeMs], at most an hour). */
    private val trimEveryMs = minOf(3_600_000L, maxOf(1L, maxAgeMs / 4))
    /** r1: full directory listings so far (tests, measurement). */
    @Volatile var trims = 0; private set
    /** Drop blobs unused for longer than [maxAgeMs], then the least recently used until the total is ≤ [maxBytes]. */
    @Synchronized fun trim() {
        val now = clock(); trims++; lastTrim = now
        val fs = (dir.listFiles() ?: return).filter { it.isFile && !it.name.endsWith(".tmp") }.toMutableList()
        fs.removeAll { f -> (now - f.lastModified() > maxAgeMs).also { if (it) f.delete() } }
        var total = fs.sumOf { it.length() }
        for (f in fs.sortedBy { it.lastModified() }) { if (total <= maxBytes) break; total -= f.length(); f.delete() }
        approx.set(total)
    }
    fun clear() { synchronized(this) { gen++; pending.clear(); tickets.clear(); dir.listFiles()?.forEach { it.delete() }; approx.set(0) }; onClear.forEach { it() } }
    /** Bytes held on disk now. */
    val bytes: Long @Synchronized get() = (dir.listFiles() ?: emptyArray()).filter { it.isFile && !it.name.endsWith(".tmp") }.sumOf { it.length() }
    companion object {
        /** r4 (Claude): most bytes that may wait in [putAsync]'s queue; past it the caller writes at once. */
        const val PENDING_CAP_BYTES = 6_000_000L
        fun sha(s: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

/** v0.7.0: Level II loop backfill reads (HTTP Range on the NEXRAD archive bucket) through a [DiskCache]. Archive objects
 *  are written once, complete, and never change, so a byte prefix of one is valid forever: the blob is an 8-byte total
 *  (−1 = unknown) followed by bytes [0, n) of the object. A request inside the held prefix (or inside a file held
 *  completely) is answered from disk with no network; a request that starts at the end of the prefix is fetched from
 *  [from] that point and appended. Anything else (another bucket, tgftp files that still grow, a request that leaves a hole)
 *  goes to the network untouched and is not stored. Errors (404 …) propagate exactly as before. */
class CachedRange(private val cache: DiskCache, private val io: CoroutineDispatcher = Dispatchers.IO,
                  private val remote: suspend (String, Long, Long) -> Pair<ByteArray, Long?>) {
    /** 0.8.5: wall clock (tests set it). */
    internal var clock: () -> Long = System::currentTimeMillis
    init { cache.onClear += { clearMem() } }
    /** Requests answered from disk only, and their bytes (diagnostics, tests). */
    val hits = AtomicLong(); val hitBytes = AtomicLong()
    /** Requests that reached the network. */
    val misses = AtomicLong()
    /** 0.8.5: a TDWR tgftp file is cached once it is long finished (a file spans ~6 min and is final ~20 s after the next is
     *  listed; [TGFTP_FINISHED_MS] is far past that), so a reload / site switch back reads the loop's older files from disk
     *  (0.8.4 re-downloaded every ~4 MB file each time). The newest files, which still grow, are never stored. */
    fun cacheable(url: String) = url.startsWith(L2Live.ARCHIVE) || tgftpFinished(url)
    private fun tgftpFinished(url: String): Boolean {
        if (!url.startsWith(L2Live.TGFTP)) return false
        val m = TGFTP_TIME.find(url) ?: return false
        val t = runCatching { java.time.LocalDateTime.parse(m.groupValues[1] + m.groupValues[2], java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss")).toInstant(java.time.ZoneOffset.UTC).toEpochMilli() }.getOrNull() ?: return false
        return clock() - t > TGFTP_FINISHED_MS
    }

    suspend fun range(url: String, from: Long, to: Long): Pair<ByteArray, Long?> {
        if (!cacheable(url) || from < 0 || to < from) { misses.incrementAndGet(); return remote(url, from, to) }
        // r2 (Claude #6): answers are exactly [from, to] again (0.7.15 handed back the whole held prefix, up to 3 MB, which
        // grew h.data and the bzip2 work). The "read the disk once" win comes from a small in-memory copy of the last
        // few blobs instead: a volume read piece by piece reads its disk blob once.
        val blob = memGet(url) ?: withContext(io) { cache.get(url) }?.takeIf { it.size >= 8 }?.also { memPut(url, it) }
        val n = (blob?.size ?: 8) - 8
        val total = blob?.let { java.nio.ByteBuffer.wrap(it, 0, 8).long.takeIf { t -> t >= 0 } }
        val complete = total != null && n.toLong() == total
        // r4 (Gemini, Claude): an ask that starts inside the held prefix is answered from it with no network call even when it
        // runs past its end (the fetch loop in L2Live.fetchOne keeps asking from where the short answer stopped, so the missing
        // part is fetched by the next call). r3's README claimed this; its edit never landed (checklist 33).
        if (from < n) {
            val b = blob!!.copyOfRange(8 + from.toInt(), 8 + minOf(n.toLong(), to + 1).toInt())
            hits.incrementAndGet(); hitBytes.addAndGet(b.size.toLong()); return b to total
        }
        misses.incrementAndGet()
        if (from > n || complete) return remote(url, from, to)   // would leave a hole / past the end: not stored
        val (b, tot) = remote(url, n.toLong(), to)
        val t = tot ?: total
        // 0.7.15 (H): the blob (8-byte total + prefix + new bytes) is built once and the answer sliced from it
        val nb = ByteArray(8 + n + b.size)
        java.nio.ByteBuffer.wrap(nb, 0, 8).putLong(t ?: -1L)
        if (blob != null) System.arraycopy(blob, 8, nb, 8, n); System.arraycopy(b, 0, nb, 8 + n, b.size)
        // r3 (Claude opt 3): the disk write runs behind (DiskCache.putAsync); reads see the blob meanwhile
        if (b.isNotEmpty()) { memPut(url, nb); withContext(io) { cache.putAsync(url, nb) } }
        return nb.copyOfRange(8 + from.toInt(), 8 + minOf((n + b.size).toLong(), to + 1).toInt()) to t
    }
    /** r2: last blobs read or written (url → blob), at most [MEM_N] and [MEM_BYTES]; archive objects never change.
     *  r3 (Claude #1): 2 blobs / 3 MB (r2: 4 / 8 MB, outside the heap proof), a blob over the cap is never kept, and
     *  the copies are dropped when a backfill pass ends ([clearMem]) and on [DiskCache.clear]. */
    private val mem = LinkedHashMap<String, ByteArray>(8, 0.75f, true); private var memBytes = 0L
    private fun memGet(url: String): ByteArray? = synchronized(mem) { mem[url] }
    private fun memPut(url: String, blob: ByteArray): Unit = synchronized(mem) {
        if (blob.size > MEM_BYTES) { mem.remove(url)?.let { memBytes -= it.size }; return }
        mem.put(url, blob)?.let { memBytes -= it.size }; memBytes += blob.size
        val it = mem.entries.iterator()
        while ((mem.size > MEM_N || memBytes > MEM_BYTES) && it.hasNext()) { val e = it.next(); if (e.key == url) continue; memBytes -= e.value.size; it.remove() }
    }
    fun clearMem() = synchronized(mem) { mem.clear(); memBytes = 0L }
    /** Blobs held in memory now (tests). */
    val memSize: Int get() = synchronized(mem) { mem.size }
    companion object { const val MEM_N = 2; const val MEM_BYTES = 3_000_000L }
}

/** v0.7.0: the app's disk caches, set up once by [RadarApp] (null in plain unit tests: nothing is cached). */
object Caches {
    /** Level II backfill (archive byte prefixes), the floor: a 10-frame loop reads ~15 MB (detail tier 1.5 MB a volume,
     *  measured 0.7.4); unused for 12 h → dropped. r1 (Claude 0.7.4 review D): the store grows with the loop
     *  ([l2BytesFor]): 0.7.4 kept 160 MB, less than a 200-frame first load (~170 MB). */
    const val L2_MAX_BYTES = 160_000_000L
    /** r1: per loop frame (≈ the 1.5 MB detail / 0.8 MB archive volume plus headroom for other tilts / products). */
    const val L2_BYTES_PER_FRAME = 1_800_000L
    /** r1: the Level II store size for an [frames]-frame loop: max(160 MB, 1.8 MB × frames) (200 frames → 360 MB). */
    fun l2BytesFor(frames: Int): Long = maxOf(L2_MAX_BYTES, L2_BYTES_PER_FRAME * frames)
    /** r1: resize the Level II store for the loop now asked for (shrinking trims it at the next write). */
    fun sizeL2(frames: Int) { l2?.maxBytes = l2BytesFor(frames) }
    const val L2_MAX_AGE_MS = 12 * 3_600_000L
    /** r4 (Gemini): the cache's write-behind thread: one low-priority thread, at most 2 blobs queued behind the one being
     *  written; when full the caller writes (CallerRunsPolicy), so queued + in-flight blobs stay <= 3 (r3: an unbounded queue). */
    fun l2Writer(): java.util.concurrent.ThreadPoolExecutor = java.util.concurrent.ThreadPoolExecutor(1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
        java.util.concurrent.ArrayBlockingQueue(2), { r -> Thread(r, "l2-cache-write").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } },
        java.util.concurrent.ThreadPoolExecutor.CallerRunsPolicy())
    /** HRRR GRIB2 messages per run and forecast hour (u, v, gust, field ≈ 6–7.5 MB per hour). */
    const val WINDY_MAX_BYTES = 120_000_000L
    const val WINDY_MAX_AGE_MS = 6 * 3_600_000L
    @Volatile var l2: DiskCache? = null; private set
    @Volatile var windy: DiskCache? = null; private set
    /** r1 (Claude minor): the stores are made at once (cheap) and the start-up clean-up (directory listing, deletes) runs
     *  on [background], not on the main thread at app start (also when BootReceiver wakes the app). Reads and writes
     *  meanwhile are safe: every DiskCache call takes the same lock. */
    /** r1 test seam: back to "no disk caches" (the state plain unit tests assume). */
    internal fun resetForTests() { l2 = null; windy = null }
    fun init(cacheDir: File, background: (Runnable) -> Unit = { r -> Thread(r, "cache-trim").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start() }) {
        val a = DiskCache(File(cacheDir, "l2-archive"), L2_MAX_BYTES, L2_MAX_AGE_MS, writer = l2Writer())  // r3 (Claude opt 3), r4 bounded
        val b = DiskCache(File(cacheDir, "hrrr"), WINDY_MAX_BYTES, WINDY_MAX_AGE_MS)
        l2 = a; windy = b
        LoopSnap.init(File(cacheDir, "loop-snap"), background)   // 0.7.14: last session's loop
        RadarWidget.dir = cacheDir   // 0.8.1 (Claude r1 M7): the widget thumbnail's folder, passed explicitly
        background(Runnable { runCatching { a.trim() }; runCatching { b.trim() } })
    }
}

/** v0.7.0 (parked item 1, Nov 16 audit): "light data" for a metered, Data Saver or weak connection. Pure decision (the
 *  Android side, [MainActivity], reads ConnectivityManager and passes [Net]). Effects while active:
 *  - NEXRAD live volumes are downloaded only through the last cut of the shown tilt (L2Live.light): the rest of each
 *    volume (higher tilts, ~2/3 of its bytes) is never shown on the map;
 *  - Level II polls every [POLL_MS] instead of 10 s;
 *  - the forecast (Windy) budget drops to [FORECAST_BYTES_PER_HOUR];
 *  - with Data Saver, a weak link or "Always", the loop is capped at [LOOP_CAP] frames (backfill is the biggest cost).
 *  Metered alone does not cap the loop: most phone plans report "metered" even when unlimited. */
object LightData {
    enum class Mode(val label: String) { AUTO("Auto"), ON("Always"), OFF("Off") }
    /** metered = no NOT_METERED capability; saver = Data Saver on for this app; kbps = the platform's downstream estimate. */
    data class Net(val metered: Boolean, val saver: Boolean, val kbps: Int?)
    /** 0.7.14 [weak]: the decision came from the bandwidth estimate alone (phones report it badly, e.g. behind a VPN):
     *  light data stays on (30 s poll, live volume through the shown tilt) but the loop is NOT cut to [LOOP_CAP]. */
    data class Decision(val active: Boolean, val capLoop: Boolean, val reason: String, val weak: Boolean = false)
    const val WEAK_KBPS = 1_500
    const val LOOP_CAP = 6
    const val POLL_MS = 30_000L
    const val FORECAST_BYTES_PER_HOUR = 20_000_000L
    val OFF = Decision(false, false, "off")
    fun mode(i: Int): Mode = Mode.entries[i.coerceIn(0, Mode.entries.size - 1)]
    fun decide(mode: Mode, net: Net?): Decision = decide(mode, net, net?.kbps?.let { it in 1 until WEAK_KBPS } == true)
    /** [weak] = the link counts as weak now (the plain rule above, or [Tracker]'s hysteresis). */
    fun decide(mode: Mode, net: Net?, weak: Boolean): Decision = when (mode) {
        Mode.OFF -> OFF
        Mode.ON -> Decision(true, true, "always on")
        Mode.AUTO -> when {
            net == null -> Decision(false, false, "network unknown")
            net.saver -> Decision(true, true, "Data Saver is on")
            weak -> Decision(true, true, "weak connection (~${net.kbps ?: "?"} kbps)", weak = true)
            net.metered -> Decision(true, false, "metered connection")
            else -> Decision(false, false, "unmetered connection")
        }
    }
    /** r1 (Claude #3): a weak link turns light data on below [WEAK_KBPS] but off only at or above [STRONG_KBPS]. */
    const val STRONG_KBPS = 3_000
    /** r1: an automatic change (bandwidth, metered) is applied at most once per [HOLD_MS]; the user's own mode change and
     *  a Data Saver switch at once. */
    const val HOLD_MS = 3 * 60_000L

    /** r1 (Claude #3): the screen's light-data state with hysteresis and a hold, so a cell link whose bandwidth estimate
     *  wanders around 1.5 Mbps does not restart Level II over and over (each loop-cap change re-configures the feed).
     *  Only a change of (active, capLoop) counts as a change; the reason text of a kept decision is not updated. */
    class Tracker(private val clock: () -> Long = System::currentTimeMillis) {
        private var weak = false
        private var last: Decision? = null; private var lastMode: Mode? = null; private var lastSaver = false; private var since = 0L
        private var pending = false
        /** When a held change may be applied (re-ask then), or null when nothing is waiting. */
        @Synchronized fun pendingUntil(): Long? = if (pending) since + HOLD_MS else null
        @Synchronized fun decide(mode: Mode, net: Net?): Decision {
            // r2 (Claude r1 review #1/#2): "no network known" is not a reading. At launch (before NetWatch reports) and
            // during a signal drop it keeps the last decision (or "network unknown" before any) and records nothing: no
            // hold starts, so the first real network applies at once and a short drop changes nothing. A held change is
            // dropped (re-decided on the next reading; the hold still counts from the last real change).
            if (net == null && mode == Mode.AUTO) {
                pending = false
                return last?.takeIf { lastMode == Mode.AUTO } ?: decide(mode, null, false)
            }
            val now = clock(); val k = net?.kbps
            if (k != null && k > 0) weak = if (weak) k < STRONG_KBPS else k < WEAK_KBPS   // between the two: unchanged
            val want = decide(mode, net, weak)
            val l = last
            val saver = net?.saver == true
            // the user's own choices apply at once: the mode chip, and Data Saver switched in the phone's settings
            if (l == null || mode != lastMode || saver != lastSaver) { last = want; lastMode = mode; lastSaver = saver; since = now; pending = false; return want }
            if (want.active == l.active && want.capLoop == l.capLoop) { pending = false; return l }
            if (now - since < HOLD_MS) { pending = true; return l }
            last = want; since = now; pending = false; return want
        }
    }
    /** Loop frames to load: the user's choice, capped while [d] says so ("Off" = 1 stays 1). */
    fun loopFor(want: Int, d: Decision): Int = if (d.active && d.capLoop && !d.weak && want > LOOP_CAP) LOOP_CAP else want
    /** 0.7.14: the Frames menu / chip note when light data shortens the loop, null when it does not. */
    fun capNote(d: Decision, load: Int, asked: Int): String? = if (d.active && load in 2 until asked) "Light data (${d.reason}): loading $load of $asked frames" else null
}
