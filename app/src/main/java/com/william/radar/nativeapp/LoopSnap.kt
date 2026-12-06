package com.william.radar.nativeapp

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.CRC32

/** 0.7.14 (item 1): last session's finished loop, saved to the phone so the next launch shows motion at once.
 *  - Frames are saved as archive images ([LiteImage], the compressed Classic 640² form archive frames already use), so
 *    a saved loop draws exactly like a long loop's archive frames and costs no decode or render at launch.
 *  - One file per site / product / tilt ([key]); the render settings ([Snap.sig]) must match, else it is not used.
 *  - Written to a temp file and renamed (never half-written); a CRC over the body, the app's versionCode and [FORMAT] are
 *    checked on read; a file that fails any check is deleted and ignored. Files of another versionCode are deleted.
 *  - Frames older than the loop window are dropped on read (never shown); the screen marks the loop "Saved loop
 *    (newest h:mm) · updating…" until the live loop has loaded, and each frame keeps its own scan time. */
object LoopSnap {
    /** 2 (0.7.15): the body is streamed to the file through a CRC; its length and CRC follow it (1: before it). */
    const val FORMAT = 2
    /** 0.7.15 (B): why the last [read] returned null ("" = it did not). */
    @Volatile var lastWhy = ""; private set
    private const val MAGIC = 0x52444C53   // "RDLS"
    /** Disk budget: per file and for all files (oldest deleted first). */
    const val MAX_FILE_BYTES = 12_000_000
    const val MAX_TOTAL_BYTES = 30_000_000L
    @Volatile var dir: File? = null; private set
    /** versionCode written into and required of every file (a test seam; the app's BuildConfig value). */
    @Volatile var versionCode: Int = BuildConfig.VERSION_CODE

    class Frame(val scan: Long, val el: Float, val cmdEl: Float?, val elNum: Int, val nyq: Float, val vcp: Int, val rangeKm: Double, val img: LiteImage)
    class Snap(val key: String, val sig: String, val lat: Double, val lon: Double, val savedAt: Long, val frames: List<Frame>)

    fun key(icao: String, prod: Int, tilt: Float) = "${icao}_${prod}_${Math.round(tilt * 10)}"
    private fun file(d: File, key: String) = File(d, "$key.snap")

    fun init(d: File, background: (Runnable) -> Unit = { it.run() }) {
        dir = d
        background(Runnable { runCatching { d.mkdirs(); d.listFiles()?.forEach { f -> if (f.name.endsWith(".tmp") || headerVersion(f) != versionCode) f.delete() } } })
    }
    internal fun resetForTests() { dir = null; versionCode = BuildConfig.VERSION_CODE }
    private fun headerVersion(f: File): Int? = runCatching { DataInputStream(f.inputStream().buffered()).use { i ->
        if (i.readInt() != MAGIC || i.readInt() != FORMAT) null else i.readInt() } }.getOrNull()

    /** Saves [s] (atomic). False when it would not fit [MAX_FILE_BYTES] or on any I/O error. */
    fun write(d: File, s: Snap): Boolean = runCatching {
        // 0.7.15 (I, Gemini #6): body streamed straight to the temp file through a CRC (0.7.14 built it in a byte array,
        // copied it again and ran the CRC over the copy); its length + CRC are written after it
        val est = s.frames.sumOf { 64L + it.img.bytes }; if (est > MAX_FILE_BYTES + 4096L) return false
        d.mkdirs()
        val tmp = File(d, "${s.key}.tmp")
        val raw = tmp.outputStream().buffered(64 * 1024)
        var n = 0; var crc = 0L
        DataOutputStream(raw).use { h ->
            h.writeInt(MAGIC); h.writeInt(FORMAT); h.writeInt(versionCode); h.flush()
            val ck = java.util.zip.CheckedOutputStream(object : java.io.FilterOutputStream(raw) {
                override fun write(b: Int) { raw.write(b) }
                override fun write(b: ByteArray, off: Int, len: Int) { raw.write(b, off, len) }
                override fun close() { } }, CRC32())
            val o = DataOutputStream(ck)
            o.writeUTF(s.key); o.writeUTF(s.sig); o.writeDouble(s.lat); o.writeDouble(s.lon); o.writeLong(s.savedAt); o.writeInt(s.frames.size)
            for (f in s.frames) { o.writeLong(f.scan); o.writeFloat(f.el); o.writeFloat(f.cmdEl ?: Float.NaN); o.writeInt(f.elNum); o.writeFloat(f.nyq)
                o.writeInt(f.vcp); o.writeDouble(f.rangeKm); f.img.writeTo(o) }
            o.flush(); n = o.size(); crc = ck.checksum.value
            h.writeInt(n); h.writeLong(crc)
        }
        if (n > MAX_FILE_BYTES) { tmp.delete(); return false }
        val dst = file(d, s.key)
        if (!tmp.renameTo(dst)) { dst.delete(); if (!tmp.renameTo(dst)) { tmp.delete(); return false } }
        trim(d)
        true
    }.getOrDefault(false)

    private fun trim(d: File) {
        val fs = d.listFiles { f -> f.name.endsWith(".snap") }?.sortedByDescending { it.lastModified() } ?: return
        var total = 0L; for (f in fs) { total += f.length(); if (total > MAX_TOTAL_BYTES) f.delete() }
    }

    /** The saved loop for [key] drawn with [sig], frames older than [now] − [windowMs] dropped; null when there is none,
     *  it is damaged (deleted then), of another version / settings, or no frame is left in the window. */
    fun read(d: File, key: String, sig: String, now: Long, windowMs: Long): Snap? {
        lastWhy = ""
        val f = file(d, key); if (!f.isFile) { lastWhy = "no saved loop for this site / product / tilt"; return null }
        val s = try {
            require(f.length() in 24L..(MAX_FILE_BYTES + 24L)) { "size" }
            val all = f.readBytes()
            DataInputStream(all.inputStream()).use { i ->
                if (i.readInt() != MAGIC || i.readInt() != FORMAT || i.readInt() != versionCode) throw IllegalStateException("written by another app version")
                val n = all.size - 24
                val t = java.nio.ByteBuffer.wrap(all, all.size - 12, 12)
                require(t.getInt() == n) { "length" }; val crc = t.getLong()
                require(CRC32().also { it.update(all, 12, n) }.value == crc) { "crc" }
                DataInputStream(java.io.ByteArrayInputStream(all, 12, n)).use { o ->
                    val k = o.readUTF(); val sg = o.readUTF(); val lat = o.readDouble(); val lon = o.readDouble(); val at = o.readLong(); val m = o.readInt()
                    require(m in 0..LoopLen.MAX) { "frames" }
                    val fr = List(m) { Frame(o.readLong(), o.readFloat(), o.readFloat().takeIf { !it.isNaN() }, o.readInt(), o.readFloat(), o.readInt(), o.readDouble(), LiteImage.readFrom(o)) }
                    Snap(k, sg, lat, lon, at, fr)
                }
            }
        } catch (e: Exception) { f.delete(); lastWhy = "saved loop unreadable (${e.message}), deleted"; return null }
        if (s.key != key || s.sig != sig) { lastWhy = "saved loop drawn with other settings"; return null }
        val keep = s.frames.filter { it.scan >= now - windowMs && it.scan <= now + 60_000L }.sortedBy { it.scan }
        if (keep.isEmpty()) lastWhy = "saved loop too old (all ${s.frames.size} frames outside the ${windowMs / 60_000} min window)"
        return if (keep.isEmpty()) null else Snap(s.key, s.sig, s.lat, s.lon, s.savedAt, keep)
    }

    /** While the live loop loads: the live frames plus saved frames older than the oldest live one (60 s apart at least),
     *  newest saved first, at most [n] frames in all, oldest → newest. */
    fun <T> merge(saved: List<T>, live: List<T>, n: Int, scan: (T) -> Long): List<T> {
        if (saved.isEmpty()) return live
        val oldestLive = live.minOfOrNull(scan) ?: Long.MAX_VALUE
        val room = (n - live.size).coerceAtLeast(0)
        val older = saved.filter { scan(it) < oldestLive - 60_000L }.sortedBy(scan).takeLast(room)
        return (older + live).sortedBy(scan)
    }
}
