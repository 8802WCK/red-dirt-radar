package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in (LIVE_L2=1): replays what RadarVm does on a cold start for TOKC and KTLX and prints how many loop frames exist
 *  after the first poll and after the backfill, and how long the backfill takes. Used to explain the "1/2" header. */
class V034LiveProbe {
    @Test fun coldStartLoop() = runBlocking {
        assumeTrue("opt-in live cold-start probe (set LIVE_L2=1)", System.getenv("LIVE_L2") != null)
        for (icao in listOf("TOKC", "KTLX")) {
            val lv = L2Live(icao, 0.5f, { Net.bytes(it) }, { Net.get(it, "application/xml") }, { u, a, b -> Net.range(u, a, b) })
            val t0 = System.currentTimeMillis(); lv.step(); val t1 = System.currentTimeMillis()
            fun loop() = lv.frames(L2.REF).let { all -> Logic.Loop.pickEven(all.map { it.third.t1 }, 10, Logic.Loop.STEP_MS).map { all[it].third.t1 } }
            println("PROBE $icao first poll ${t1 - t0} ms: ${lv.frames(L2.REF).size} sweeps → loop ${loop().size} frames ${loop().map { Logic.ct(it) }}")
            var k = 0
            lv.backfill(9, spanMs = 9 * Logic.Loop.STEP_MS, onFile = { k++; println("PROBE $icao  +file $k at ${System.currentTimeMillis() - t1} ms → loop ${loop().size}") })
            println("PROBE $icao backfill ${System.currentTimeMillis() - t1} ms, ${"%.1f".format(lv.histBytes / 1e6)} MB: loop ${loop().size} frames ${loop().map { Logic.ct(it) }}")
        }
    }
}
