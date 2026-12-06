package com.william.radar.nativeapp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** v0.4.5 (0.6 groundwork, P0-9): a request budget for the forecast-model downloads (HRRR / GFS GRIB2 byte ranges).
 *  Radar, alerts and SPC traffic do NOT go through it (unchanged). Rules:
 *  - off switch: when [enabled] is false, [run] throws [Denied.Off] before anything else — zero requests;
 *  - one request in flight (later callers wait their turn);
 *  - per-minute / per-hour / per-day request caps and a per-hour byte cap (the W-5 cellular budget);
 *  - after a network failure, back off 60 s, then 120 s, then 300 s (a 404 is "not published yet", not a failure);
 *  - a denied request is not counted and the block is never called.
 *  Pure Kotlin with an injectable clock (unit-tested with a counting fake). */
class NetBudget(val limits: Limits = Limits.FORECAST, private val clock: () -> Long = System::currentTimeMillis,
                /** v0.7.0: the hourly byte cap in force now (light data lowers it); null = [Limits.bytesPerHour]. */
                private val bytesCap: (() -> Long)? = null, private val enabled: () -> Boolean) {
    /** v0.7.0: hourly byte cap in force now. */
    val bytesPerHourNow: Long get() = bytesCap?.invoke() ?: limits.bytesPerHour
    data class Limits(val perMinute: Int, val perHour: Int, val perDay: Int, val bytesPerHour: Long, val backoffMs: List<Long> = listOf(60_000L, 120_000L, 300_000L)) {
        companion object {
            /** Starting numbers for 0.6 (W-5: "a budget is referenced but never stated" — this states it): 60 MB per hour
             *  is about 12 HRRR wind fields (u + v at 10 m, ~2.4 MB each, whole CONUS). William can change it. */
            val FORECAST = Limits(perMinute = 20, perHour = 200, perDay = 1_200, bytesPerHour = 60_000_000L)
        }
    }
    sealed class Denied(msg: String, val retryAtMs: Long?) : RuntimeException(msg) {
        class Off : Denied("forecast data is off", null)
        class Rate(window: String, retryAt: Long) : Denied("request cap per $window reached", retryAt)
        class Bytes(retryAt: Long) : Denied("hourly data budget reached", retryAt)
        class Backoff(retryAt: Long) : Denied("backing off after a network failure", retryAt)
    }

    private val mutex = Mutex()
    private val times = ArrayDeque<Long>()               // request start times, last 24 h
    private val bytes = ArrayDeque<LongArray>()          // (time, bytes), last hour
    private var failures = 0
    private var backoffUntil = 0L
    /** Requests actually started (diagnostics / tests). */
    var started = 0; private set
    /** Bytes received in the last hour. */
    fun bytesLastHour(): Long = synchronized(this) { prune(clock()); bytes.sumOf { it[1] } }

    private fun prune(now: Long) {
        while (times.isNotEmpty() && now - times.first() >= DAY) times.removeFirst()
        while (bytes.isNotEmpty() && now - bytes.first()[0] >= HOUR) bytes.removeFirst()
    }
    /** Why a request of about [estBytes] would be refused now, or null if it may go. Does not record anything. */
    fun check(estBytes: Long = 0): Denied? = synchronized(this) {
        if (!enabled()) return Denied.Off()
        val now = clock(); prune(now)
        if (now < backoffUntil) return Denied.Backoff(backoffUntil)
        fun cap(window: Long, max: Int, name: String): Denied? {
            val inWin = times.filter { now - it < window }
            return if (inWin.size >= max) Denied.Rate(name, inWin.first() + window) else null
        }
        cap(MINUTE, limits.perMinute, "minute")?.let { return it }
        cap(HOUR, limits.perHour, "hour")?.let { return it }
        cap(DAY, limits.perDay, "day")?.let { return it }
        val used = bytes.sumOf { it[1] }
        if (used > 0 && used + estBytes > bytesPerHourNow) return Denied.Bytes(bytes.first()[0] + HOUR)
        return null
    }

    /** Run one budgeted request. [size] tells how many bytes the result cost. Throws [Denied] (block not called), or
     *  whatever the block throws (a non-404 failure starts / extends the backoff). */
    suspend fun <T> run(estBytes: Long, size: (T) -> Long, block: suspend () -> T): T {
        if (!enabled()) throw Denied.Off()
        return mutex.withLock {
            check(estBytes)?.let { throw it }
            synchronized(this) { times.addLast(clock()); started++ }
            val r = try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: HttpError) { if (e.code != 404) fail(); throw e }
            catch (e: Exception) { fail(); throw e }
            synchronized(this) { failures = 0; backoffUntil = 0L; bytes.addLast(longArrayOf(clock(), size(r))) }
            r
        }
    }
    private fun fail() = synchronized(this) {
        failures++; backoffUntil = clock() + limits.backoffMs[minOf(failures, limits.backoffMs.size) - 1]
    }

    companion object { const val MINUTE = 60_000L; const val HOUR = 3_600_000L; const val DAY = 86_400_000L }
}
