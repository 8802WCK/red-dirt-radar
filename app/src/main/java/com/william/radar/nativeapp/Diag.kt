package com.william.radar.nativeapp

/** v0.4.4 (BLK-5 / P0-10 prep): numbers for the "Share diagnostic report" so memory, render time and data use can be
 *  measured on the phone. Pure Kotlin (unit-tested); RadarVm feeds it. */
object Diag {
    const val RENDER_KEEP = 20
    const val MIN_RATE_MS = 60_000L
    /** v0.7.0: window of the recent data rate. */
    const val WINDOW_MS = 15 * 60_000L
    /** Render times (ms) of the last [RENDER_KEEP] frames and the app's HTTP bytes since the meter started. */
    class Meter(private val clock: () -> Long = System::currentTimeMillis) {
        private val renders = ArrayDeque<Long>()
        private var startMs = -1L; private var startBytes = 0L
        @Synchronized fun render(ms: Long) { renders.addLast(ms); while (renders.size > RENDER_KEEP) renders.removeFirst() }
        @Synchronized fun renderTimes(): List<Long> = renders.toList()
        /** v0.7.0: (time, bytes) samples for the recent rate. The session average over-states a short session: the
         *  cold-start loop backfill (~15 MB in the first minute) reads as ~900 MB/h (William's 0.6.1 report: 876.8 MB/h). */
        private val samples = ArrayDeque<LongArray>()
        /** Record the byte counter now (RadarVm calls it once per Level II poll). Keeps the newest sample at least
         *  [WINDOW_MS] old as the window start. */
        @Synchronized fun sample(bytesNow: Long) { val now = clock(); samples.addLast(longArrayOf(now, bytesNow))
            while (samples.size > 2 && now - samples[1][0] >= WINDOW_MS) samples.removeFirst() }
        /** MB per hour over the last ~[WINDOW_MS], or null until [MIN_RATE_MS] of samples exist. */
        @Synchronized fun recentMbPerHour(): Double? { if (samples.size < 2) return null
            val a = samples.first(); val b = samples.last(); val dt = b[0] - a[0]; if (dt < MIN_RATE_MS) return null
            return (b[1] - a[1]) / 1e6 / (dt / 3_600_000.0) }
        /** v0.4.4-r2 (MF-1): set the data-rate baseline now (RadarVm does this when it is created), so the first Share
         *  after a soak reports MB/h instead of "measuring". Later calls do nothing. */
        @Synchronized fun start(bytesNow: Long) { if (startMs < 0) { startMs = clock(); startBytes = bytesNow } }
        val started: Boolean get() = synchronized(this) { startMs >= 0 }
        /** First call starts the clock; later calls give MB per hour, or null until [MIN_RATE_MS] has passed. */
        @Synchronized fun mbPerHour(bytesNow: Long): Pair<Double, Double>? {
            val now = clock()
            if (startMs < 0) { startMs = now; startBytes = bytesNow; return null }
            val dt = now - startMs; if (dt < MIN_RATE_MS) return null
            val mb = (bytesNow - startBytes) / 1e6; val h = dt / 3_600_000.0
            return mb to mb / h
        }
    }
    fun heapLine(usedBytes: Long, maxBytes: Long): String = "Heap: ${usedBytes / 1_000_000} MB used of ${maxBytes / 1_000_000} MB max"
    /** CPU renderer: MapLibre owns the textures, so this is an estimate from the bitmaps handed to it (4 bytes/pixel). */
    fun textureLine(renderer: RadarRenderer, frames: Int, estBytes: Long): String =
        if (renderer.ownsTextures) "GPU textures: ${estBytes / 1_000_000} MB in $frames frames (${renderer.name})"
        else "GPU textures: n/a (${renderer.name} renderer; MapLibre holds ~${estBytes / 1_000_000} MB of radar bitmaps for $frames frames, estimate)"
    fun renderLine(renderer: RadarRenderer, times: List<Long>): String =
        if (times.isEmpty()) "Render: no frames drawn yet (${renderer.name})"
        else "Render: last ${times.last()} ms · avg ${times.average().toLong()} ms · max ${times.max()} ms over ${times.size} frames (${renderer.name})"
    fun dataLine(rate: Pair<Double, Double>?, recent: Double? = null): String =
        if (rate == null) "Data: measuring (needs 1 min)"
        else "Data: ${"%.1f".format(rate.first)} MB this session = ${"%.1f".format(rate.second)} MB/h (app downloads: Level II, alerts, storms, SPC; map tiles not counted)" +
            (recent?.let { " · last 15 min: ${"%.1f".format(it)} MB/h (steady state; the session figure includes the loop's cold start)" } ?: "")
}
