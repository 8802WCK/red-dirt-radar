package com.william.radar.nativeapp

/** 0.7.5-r2 (Claude nit 8): one wait for the Android / view-model tests: tick, then check a POSITIVE condition, until
 *  it holds or [timeoutMs] runs out. 0.7.5-r3 (Claude r2 S5): nanoTime is monotonic, so a wall-clock jump cannot cut
 *  the bound short, but it keeps running while the box is starved of CPU exactly like the wall clock, so this is only a
 *  ceiling for something that must happen. "Nothing happened" checks must not use it with a quiet period: they wait
 *  for a completion signal (job finished, counter) and then assert. */
object TestIdle {
    fun until(timeoutMs: Long, sleepMs: Long = 50L, tick: () -> Unit = {}, done: () -> Boolean): Boolean {
        val end = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < end) {
            tick()
            if (done()) return true
            if (sleepMs > 0) Thread.sleep(sleepMs)
        }
        tick()
        return done()
    }
}
