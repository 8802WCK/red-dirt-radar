package com.william.radar.nativeapp

import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt

/** v0.7.4 (William: "the ability to show 7 frames up to 200 frames"; the design parked in NOTES-070 §3).
 *
 *  A loop now has two tiers:
 *  - **Detail** ([LoopTiers.DETAIL] newest frames): exactly the 0.3.x–0.7.3 frames. The newest is full resolution, the
 *    rest are half resolution, all 9 tiles; they keep their decoded sweep for the tap readout; they are uploaded once
 *    to the GPU and stepped by opacity. Their source volumes stay decoded in L2Live (as before).
 *  - **Archive** (every older frame): drawn once, Classic, into ONE [LoopTiers.LITE_PX]² tile over the whole ±460 km
 *    disk, then kept only as a compressed palette image ([LiteImage], typically tens of kB). Its source volume is then
 *    dropped from memory (L2Live.compact keeps a metadata stub so the frame list and the backfill still know it). The
 *    map shows an archive frame through ONE streaming image slot (RadarMap.showL2Lite): it is decoded into a reused
 *    buffer and bitmap just before it is shown, so GPU memory for the archive tier is one tile, not one per frame.
 *    The tap readout on an archive frame says so instead of reading a value.
 *
 *  Memory is bounded twice: archive images must fit [LoopTiers.liteBudget] (1/8 of the heap, 16–64 MB) or the loop is
 *  shortened ([LoopTiers.cap], header note), and decoded volumes are never more than the detail tier + the one volume
 *  being downloaded. Data: archive volumes are read only through their first sweep of the shown tilt and moment
 *  (L2Live.Hist.liteOnly), and every archive byte goes through the 0.7.0 disk cache, so a relaunch or a product change
 *  re-reads from the phone, not the network, while the cache holds it ([Caches.L2_MAX_BYTES]). */
object LoopLen {
    /** 0.7.5 (William, Radar Omega): the Play-button popup. Off (1) is not in the popup; it stays a Layers
     *  toggle. 100 and 200 were dropped (disclose); a saved 100 or 200 maps to 75. */
    val COUNTS = listOf(7, 14, 21, 30, 50, 75)
    val CHOICES = listOf(1) + COUNTS
    const val MAX = 75
    const val DEFAULT = 14
    /** The nearest count to [saved] (ties go to the shorter loop). 1 and below stay Off. A saved 10 (the
     *  0.7.4 default) maps to 14, not the nearest chip (7). */
    fun normalize(saved: Int): Int = when {
        saved <= 1 -> 1
        saved == 10 -> 14
        else -> COUNTS.minWith(compareBy<Int> { abs(it - saved) }.thenBy { it })
    }
    /** 0.7.5-r2: turning Off back on restores [last], not DEFAULT, unless [last] was also Off. */
    fun restoreFromOff(current: Int, last: Int): Int = when {
        current > 1 -> current
        last > 1 -> last
        else -> DEFAULT
    }
    /** Light data on (any reason, e.g. a metered phone connection) caps long loops here; Data Saver / weak / Always keep
     *  the 0.7.0 cap of [LightData.LOOP_CAP]. Light data "Off" lifts both. */
    const val METERED_CAP = 50
    /** r1 (Claude 0.7.4 review B): TDWR loops stop here. TDWR volumes are not compacted (tgftp keeps a short window and
     *  is not disk-cached), so every TDWR loop volume stays decoded; tgftp serves only recent hours anyway. */
    const val TDWR_MAX = 25
    fun forSite(n: Int, tdwr: Boolean): Int = if (tdwr) minOf(n, TDWR_MAX) else n
    /** r1: the chip help line: [estimate] for the frames loaded, the detail-tier note, and for a TDWR the cap. */
    fun help(asked: Int, load: Int, stepMs: Long, tdwr: Boolean): String = estimate(load, stepMs) +
        (if (load > LoopTiers.DETAIL) " · newest ${LoopTiers.DETAIL} frames full detail" else "") +
        (if (tdwr && asked > TDWR_MAX) " · TDWR loops stop at $TDWR_MAX frames" else "")
    fun forData(want: Int, d: LightData.Decision): Int = LightData.loopFor(want, d).let { if (d.active && it > METERED_CAP) METERED_CAP else it }
    /** Measured on real KTLX/KAMA files (V074Test.archiveVolumesReadOnlyTheirFirstSweep): bytes read per loop volume,
     *  normal (through the next tilt, the 0.3.8.1 rule) and archive tier (first complete sweep only). */
    const val DETAIL_MB = 1.5
    const val ARCHIVE_MB = 0.8
    /** "~15 h · first load ~220 MB" for the chip help line (NEXRAD; TDWR keeps only a few hours upstream). */
    fun estimate(n: Int, stepMs: Long): String {
        if (n <= 1) return "newest scan only"
        val h = (n - 1) * stepMs / 3_600_000.0
        val span = if (h < 1.5) "~${(h * 60).roundToInt()} min" else "~${h.roundToInt()} h"
        val mb = minOf(n, LoopTiers.DETAIL) * DETAIL_MB + maxOf(0, n - LoopTiers.DETAIL) * ARCHIVE_MB
        return "$span · first load ~${(mb / 10).roundToInt() * 10} MB"
    }
}

object LoopTiers {
    /** Newest frames kept as detail frames (the 0.7.3 frame design; 0.7.3's maximum loop). */
    const val DETAIL = 6   // 0.8.4 (Bug A, heap): was 10; 4 fewer decoded history volumes + full-res images held
    /** Archive frames: one tile of LITE_PX² over ±[LITE_KM] (1.44 km/px). */
    // 0.8.5 (William: older frames blurry): 640 px over ±100 km = 312 m/px, close to the live frame's 250 m/px core (was 640 px over
    // ±460 km = 1.44 km/px, a smeared upscale at local zoom). Same compressed-image budget; Data Saver never lowers this.
    const val LITE_PX = 640
    const val LITE_KM = 100.0
    /** Metres per pixel of an archive image (the live core tile is 250). */
    val LITE_M_PER_PX: Double get() = 2 * LITE_KM * 1000.0 / LITE_PX
    const val MB = 1_000_000L
    fun detail(n: Int): Int = minOf(n, DETAIL)
    /** Heap allowed for archive images: 1/8 of the app's heap limit, 16–64 MB (268 MB phone → 33 MB). */
    fun liteBudget(maxHeap: Long): Long = (maxHeap / 8).coerceIn(16 * MB, 64 * MB)
    /** Planning size of one archive image before any is measured: ~5× the largest real one measured (23 kB, KAMA
     *  VCP 34 clear air; V074Test.archiveFramesOfRealVolumes). Once 5 are drawn the measured average is used. */
    const val LITE_EST_BYTES = 166_000L   // 0.8.5: real REF images at 640² over ±100 km (was ±460 km, 120 kB)
    /** Frames the loop may hold: [n], shortened when the archive images would not fit the budget. [avgLite] = the
     *  measured average archive image (or [LITE_EST_BYTES]). */
    fun cap(n: Int, maxHeap: Long, avgLite: Long): Int {
        if (n <= DETAIL) return n
        val fit = (liteBudget(maxHeap) / maxOf(1L, avgLite)).toInt()
        return minOf(n, DETAIL + fit)
    }
    /** The archive tile around a radar: the outer edges of [L2.layout] (same ±460 km box), LITE_PX × LITE_PX. */
    fun liteTile(lat0: Double, lon0: Double): L2.Tile {
        val kmLon = L2.KM_LAT * cos(Math.toRadians(lat0))
        return L2.Tile(lat0 + LITE_KM / L2.KM_LAT, lat0 - LITE_KM / L2.KM_LAT, lon0 - LITE_KM / kmLon, lon0 + LITE_KM / kmLon, LITE_PX, LITE_PX)
    }
}

/** An archive frame's pixels, compressed. Classic draws only colour-table colours, so the image is a palette (≤ 255
 *  colours + transparent) of one byte per pixel, deflated; an image with more colours (never seen) is kept as deflated
 *  ARGB instead. [decodeInto] fills a caller's (reused) pixel array. */
class LiteImage private constructor(val w: Int, val h: Int, private val palette: IntArray?, private val data: ByteArray) {
    val bytes: Int get() = data.size + (palette?.size ?: 0) * 4 + 32
    /** 0.7.14 (saved loop): the exact compressed form, read back by [readFrom]. */
    fun writeTo(o: java.io.DataOutputStream) { o.writeInt(w); o.writeInt(h); o.writeInt(palette?.size ?: -1); palette?.forEach { o.writeInt(it) }; o.writeInt(data.size); o.write(data) }
    /** r1 (second 0.7.4 review, opt 13): [reuse] = a caller's Inflater (reset here, never ended here); null = one per call. */
    fun decodeInto(px: IntArray, scratch: ByteArray? = null, reuse: Inflater? = null): IntArray {
        val n = w * h; require(px.size >= n)
        val inf = reuse?.also { it.reset() } ?: Inflater()
        try {
            inf.setInput(data)
            if (palette != null) {
                val idx = if (scratch != null && scratch.size >= n) scratch else ByteArray(n)
                var k = 0; while (k < n) { val r = inf.inflate(idx, k, n - k); if (r == 0 && (inf.finished() || inf.needsInput())) break; k += r }
                for (i in 0 until n) px[i] = palette[idx[i].toInt() and 0xFF]
            } else {
                val raw = ByteArray(n * 4); var k = 0
                while (k < raw.size) { val r = inf.inflate(raw, k, raw.size - k); if (r == 0 && (inf.finished() || inf.needsInput())) break; k += r }
                java.nio.ByteBuffer.wrap(raw).asIntBuffer().get(px, 0, n)
            }
        } finally { if (reuse == null) inf.end() }
        return px
    }
    companion object {
        /** 0.7.14: [writeTo]'s form; throws on sizes no archive image has (a damaged file). */
        fun readFrom(i: java.io.DataInputStream): LiteImage {
            val w = i.readInt(); val h = i.readInt(); require(w in 1..4096 && h in 1..4096) { "bad size" }
            val np = i.readInt(); require(np in -1..256) { "bad palette" }
            val pal = if (np < 0) null else IntArray(np) { i.readInt() }
            val n = i.readInt(); require(n in 1..64_000_000) { "bad data" }
            return LiteImage(w, h, pal, ByteArray(n).also { i.readFully(it) })
        }
        /** r1 (second 0.7.4 review, opt 13): a run of one colour (most of a radar tile: transparent, or one echo colour
         *  along a row) skips the palette lookup; [deflater] / [idxScratch] = a caller's reused Deflater (reset here,
         *  never ended here) and index array (≥ w × h). The output is byte-identical to 0.7.4's. */
        /** 0.8.5: archive images are deflated at the default level (BEST_SPEED made 188 kB images at ±80 km; ±100 km at the default level is ≈165 kB, so the 200-frame loop fits the heap/8 budget). */
        const val LEVEL = Deflater.DEFAULT_COMPRESSION
        fun encode(px: IntArray, w: Int, h: Int, deflater: Deflater? = null, idxScratch: ByteArray? = null): LiteImage {
            val n = w * h
            val pal = HashMap<Int, Int>(); val idx = if (idxScratch != null && idxScratch.size >= n) idxScratch else ByteArray(n); var ok = true
            var lastC = 0; var lastK = -1
            for (i in 0 until n) { val c = px[i]
                if (c == lastC && lastK >= 0) { idx[i] = lastK.toByte(); continue }
                val k = pal.getOrPut(c) { pal.size }
                if (k > 255) { ok = false; break }
                idx[i] = k.toByte(); lastC = c; lastK = k }
            val src = if (ok) idx else java.nio.ByteBuffer.allocate(n * 4).also { it.asIntBuffer().put(px, 0, n) }.array()
            val d = deflater?.also { it.reset() } ?: Deflater(LEVEL)
            val out = java.io.ByteArrayOutputStream(maxOf(1024, n / 16)); val buf = ByteArray(65536)
            try { d.setInput(src, 0, if (ok) n else src.size); d.finish(); while (!d.finished()) { val r = d.deflate(buf); out.write(buf, 0, r) } } finally { if (deflater == null) d.end() }
            val palette = if (ok) IntArray(pal.size).also { a -> pal.forEach { (c, k) -> a[k] = c } } else null
            return LiteImage(w, h, palette, out.toByteArray())
        }
    }
}

/** Metadata-only copies (v0.7.4): what the frame list, the loop pick and the backfill need from a volume whose archive
 *  frame is drawn: cut numbers, angles, times, moments, gate counts, radial count, whether the sweep was full. */
object Stubs {
    /** 0.7.14: the metadata-only cut of a saved-loop frame (angle, time, a full sweep). */
    fun cutAt(elNum: Int, el: Float, t1: Long): Cut = Cut(elNum).also { s ->
        s.setEl(el); s.t0 = t1; s.t1 = t1; s.complete = true; s.decided = true; s.stubRadials = 720; s.stubFull = true }
    fun cut(c: Cut): Cut = Cut(c.elNum).also { s ->
        s.copyEl(c); s.count = c.count; s.t0 = c.t0; s.t1 = c.t1; s.complete = c.complete; s.kept = c.kept; s.decided = true
        s.byVcp = c.byVcp; s.damaged = c.damaged; s.momentNames += c.momentNames; s.maxGates = c.maxGates.copyOf()
        s.stubRadials = c.radials.size; s.stubFull = L2.fullSweep(c) }
    fun volume(v: Volume, keep: List<Cut>): Volume = Volume().also { s ->
        s.icao = v.icao; s.lat = v.lat; s.lon = v.lon; s.heightM = v.heightM; s.vcp = v.vcp; s.vcpEl = v.vcpEl?.copyOf(); s.nyqEst = v.nyqEst
        s.complete = v.complete; for (c in keep) s.cuts[c.elNum] = cut(c) }
}
