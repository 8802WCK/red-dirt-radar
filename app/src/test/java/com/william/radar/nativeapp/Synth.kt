package com.william.radar.nativeapp

import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** v0.3.6 (T4/T5): a tiny Archive II (message 31) writer for fast, deterministic tests. REF only (r1: optional VEL), `radials` radials per
 *  cut, `gates` gates, one bzip2 record per `perRecord` radials. Layout as the real feeds: 24-byte "AR2V0006" volume header,
 *  then [4-byte length + bzip2 stream] records. Chunks (real-time bucket): chunk 0 = header + first record, then one
 *  record per chunk; the concatenation of the chunks is the archive file (true for the real KTLX chunks, checked in
 *  V036Test). */
object Synth {
    /** One elevation cut: angle, number, and when (ms UTC) its first and last radial are scanned. */
    data class CutSpec(val el: Float, val elNum: Int, val t0: Long, val t1: Long)
    /** NEXRAD-like volume: 0.5° (SAILS repeat optional) then higher tilts, `durMs` long. */
    fun nexradCuts(start: Long, durMs: Long = 270_000L, sails: Boolean = false): List<CutSpec> {
        val els = if (sails) listOf(0.5f, 0.9f, 1.3f, 0.5f, 1.8f, 2.4f, 3.1f, 4.0f, 5.1f, 6.4f) else listOf(0.5f, 0.9f, 1.3f, 1.8f, 2.4f, 3.1f, 4.0f, 5.1f, 6.4f, 8.0f)
        val d = durMs / els.size
        return els.mapIndexed { i, e -> CutSpec(e, i + 1, start + i * d, start + i * d + d - 2_000) }
    }
    /** TDWR-hazardous-like volume: 0.5° every minute (`repeats`) with a 1.0° cut between. */
    fun tdwrCuts(start: Long, repeats: Int = 5, everyMs: Long = 60_000L): List<CutSpec> {
        val out = ArrayList<CutSpec>(); var n = 1
        for (r in 0 until repeats) { val t = start + r * everyMs
            out += CutSpec(0.5f, n++, t, t + 25_000); out += CutSpec(1.0f, n++, t + 30_000, t + 55_000) }
        return out
    }

    class Record(val bytes: ByteArray, val t1: Long)
    /** Records (each `[len][bzip2]`) with the time of their last radial. */
    /** v0.7.4: [shape] = per-cut (radials, gates) instead of [radials] / [gates] (a realistic 720 × 1832 lowest cut
     *  with small higher cuts); [raw] = REF raw byte at (cut, radial, gate) instead of the 20–49 dBZ ramp. */
    fun records(icao: String, cuts: List<CutSpec>, radials: Int = 360, gates: Int = 8, perRecord: Int = 360, seed: Int = 0,
                shape: ((CutSpec) -> Pair<Int, Int>)? = null, raw: ((CutSpec, Int, Int) -> Int)? = null,
                /** r1: a VEL moment (raw byte at cut, radial, gate; null = none / REF only) on the cuts where it is non-null. */
                vel: ((CutSpec) -> ((Int, Int) -> Int)?)? = null,
                /** 0.7.6: optional RHO (CC) moment (raw byte at cut, radial, gate; scale 300, offset -60). */
                rho: ((CutSpec) -> ((Int, Int) -> Int)?)? = null,
                /** 0.7.6-r2: optional RAD Nyquist velocity in m/s (emits RAD block so dealias tests exercise real folding). */
                nyqMs: Float = 0f, rhoGates: Int = -1,
                /** 0.8.0: a Message 5 (VCP) with these cut angles ahead of the first radial (null = none, as before). */
                vcp: List<Float>? = null): List<Record> {
        val out = ArrayList<Record>()
        cuts.forEachIndexed { ci, c -> val (radials, gates) = shape?.invoke(c) ?: (radials to gates)
            var r0 = 0
            while (r0 < radials) { val r1 = minOf(radials, r0 + perRecord)
                val msgs = ByteArrayOutputStream()
                var lastT = 0L
                if (vcp != null && ci == 0 && r0 == 0) msgs.write(msg5(vcp))
                for (r in r0 until r1) {
                    val t = c.t0 + (c.t1 - c.t0) * r / (radials - 1)
                    val status = when { r == 0 && ci == 0 -> 3; r == 0 -> 0; r == radials - 1 && ci == cuts.size - 1 -> 4; r == radials - 1 -> 2; else -> 1 }
                    val vf = vel?.invoke(c)
                    val rf = rho?.invoke(c)
                    msgs.write(msg31(icao, t, r * 360f / radials, status, c.elNum, c.el, gates, seed + r, raw?.let { f -> { g: Int -> f(c, r, g) } },
                        vf?.let { f -> { g: Int -> f(r, g) } }, rf?.let { f -> { g: Int -> f(r, g) } }, nyqMs, rhoGates)); lastT = t }
                out += Record(bz(msgs.toByteArray()), lastT); r0 = r1 }
        }
        return out
    }
    fun header(icao: String, start: Long): ByteArray = ByteBuffer.allocate(24).apply {
        put("AR2V0006.001".toByteArray()); putInt((start / 86_400_000L + 1).toInt()); putInt((start % 86_400_000L).toInt()); put(icao.toByteArray()) }.array()
    fun file(icao: String, start: Long, recs: List<Record>): ByteArray = ByteArrayOutputStream().apply { write(header(icao, start)); recs.forEach { write(it.bytes) } }.toByteArray()
    fun chunks(icao: String, start: Long, recs: List<Record>): List<ByteArray> = recs.mapIndexed { i, r -> if (i == 0) header(icao, start) + r.bytes else r.bytes }

    /** 0.8.0: Message 5 in its 2432-byte slot: halfword 3 of the body = cut count, 46-byte cut records from byte 22,
     *  first halfword = binary angle (as L2.Parser.msg5 reads it). */
    fun msg5(els: List<Float>): ByteArray { val b = ByteBuffer.allocate(2432)
        b.putShort(12, ((2432 - 12) / 2).toShort()); b.put(15, 5); val o = 28
        b.putShort(o + 6, els.size.toShort()); els.forEachIndexed { i, e -> b.putShort(o + 22 + 46 * i, Math.round(e * 32768f / 180f).toShort()) }
        return b.array() }
    private fun bz(b: ByteArray): ByteArray {
        val o = ByteArrayOutputStream(); BZip2CompressorOutputStream(o, 1).use { it.write(b) }
        val z = o.toByteArray(); return ByteBuffer.allocate(4 + z.size).putInt(z.size).put(z).array()
    }
    private fun msg31(icao: String, t: Long, az: Float, status: Int, elNum: Int, el: Float, gates: Int, seed: Int, raw: ((Int) -> Int)? = null,
                      vel: ((Int) -> Int)? = null, rho: ((Int) -> Int)? = null, nyqMs: Float = 0f, rhoGates: Int = -1): ByteArray {
        val rGates = if (rhoGates > 0) minOf(gates, rhoGates) else gates
        val volLen = 44; val refLen = 28 + gates; val radLen = if (nyqMs > 0f) 20 else 0
        val nb = 2 + (if (vel != null) 1 else 0) + (if (rho != null) 1 else 0) + (if (nyqMs > 0f) 1 else 0)
        val body = 32 + nb * 4 + volLen + refLen + (if (vel != null) 28 + gates else 0) + (if (rho != null) 28 + rGates else 0) + radLen
        val size = (16 + body + 1) / 2 * 2
        val b = ByteBuffer.allocate(12 + size)
        b.position(12); b.putShort((size / 2).toShort()); b.put(0); b.put(31)
        val o = 12 + 16
        b.position(o); b.put(icao.toByteArray()); b.putInt((t % 86_400_000L).toInt()); b.putShort((t / 86_400_000L + 1).toInt().toShort())
        b.putShort(o + 10, 0); b.putFloat(o + 12, az); b.put(o + 20, 1); b.put(o + 21, status.toByte()); b.put(o + 22, elNum.toByte())
        b.putFloat(o + 24, el); b.putShort(o + 30, nb.toShort())
        val vol = 32 + nb * 4; val ref = vol + volLen
        b.putInt(o + 32, vol); b.putInt(o + 36, ref)
        b.position(o + vol); b.put('R'.code.toByte()); b.put("VOL".toByteArray())
        b.putFloat(o + vol + 8, 35.333f); b.putFloat(o + vol + 12, -97.278f); b.putShort(o + vol + 16, 370); b.putShort(o + vol + 40, 212)
        b.position(o + ref); b.put('D'.code.toByte()); b.put("REF".toByteArray())
        b.putShort(o + ref + 8, gates.toShort()); b.putShort(o + ref + 10, 2125); b.putShort(o + ref + 12, 250); b.put(o + ref + 19, 8)
        b.putFloat(o + ref + 20, 2f); b.putFloat(o + ref + 24, 66f)
        for (g in 0 until gates) b.put(o + ref + 28 + g, (raw?.invoke(g) ?: (66 + 2 * (20 + (seed + g) % 30))).toByte())
        var nextBlock = ref + refLen
        var ptrIdx = 40
        if (vel != null) {   // r1: VEL block after REF (scale 2, offset 129: 0.5 m/s steps, as Archive II)
            val vb = nextBlock; b.putInt(o + ptrIdx, vb); ptrIdx += 4; nextBlock += 28 + gates
            b.position(o + vb); b.put('D'.code.toByte()); b.put("VEL".toByteArray())
            b.putShort(o + vb + 8, gates.toShort()); b.putShort(o + vb + 10, 2125); b.putShort(o + vb + 12, 250); b.put(o + vb + 19, 8)
            b.putFloat(o + vb + 20, 2f); b.putFloat(o + vb + 24, 129f)
            for (g in 0 until gates) b.put(o + vb + 28 + g, vel(g).toByte())
        }
        if (rho != null) {   // 0.7.6: RHO block (scale 300, offset -60, as Archive II; 1192 gates on real WSR-88D)
            val rb = nextBlock; b.putInt(o + ptrIdx, rb); ptrIdx += 4; nextBlock += 28 + rGates
            b.position(o + rb); b.put('D'.code.toByte()); b.put("RHO".toByteArray())
            b.putShort(o + rb + 8, rGates.toShort()); b.putShort(o + rb + 10, 2125); b.putShort(o + rb + 12, 250); b.put(o + rb + 19, 8)
            b.putFloat(o + rb + 20, 300f); b.putFloat(o + rb + 24, -60f)
            for (g in 0 until rGates) b.put(o + rb + 28 + g, rho(g).toByte())
        }
        if (nyqMs > 0f) {
            val radb = nextBlock; b.putInt(o + ptrIdx, radb)
            b.position(o + radb); b.put('R'.code.toByte()); b.put("RAD".toByteArray())
            b.putShort(o + radb + 16, (nyqMs * 100f).toInt().toShort())
        }
        return b.array()
    }
}
