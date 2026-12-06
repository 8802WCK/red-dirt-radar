package com.william.radar.nativeapp

import org.junit.Assert.*
import org.junit.Test

/** 0.8.5 (older loop frames were blurry): an archive image is about as sharp as the live frame's core tile (≤ 1.25× its m/px; the 200-frame loop must fit the heap budget at ≈165 kB per image). */
class V085dTest {
    private fun mPerPx(t: L2.Tile, lat: Double) = (t.east - t.west) * L2.KM_LAT * Math.cos(Math.toRadians(lat)) * 1000.0 / t.w

    @Test fun archiveImageResolutionIsAtLeastTheLiveFrames() {
        val lat = 35.333; val lon = -97.278
        val live = L2.layout(lat, lon)[4]          // the core tile: 250 m/px
        val arch = LoopTiers.liteTile(lat, lon)
        assertEquals(250.0, mPerPx(live, lat), 1.0)
        assertTrue("archive ${mPerPx(arch, lat)} m/px must be ≤ 1.25 × live ${mPerPx(live, lat)} m/px", mPerPx(arch, lat) <= mPerPx(live, lat) * 1.25 + 0.5)
        assertEquals(LoopTiers.LITE_M_PER_PX, mPerPx(arch, lat), 1.0)
        assertTrue("covers a typical local zoom and local zoom (≥ ±80 km)", LoopTiers.LITE_KM >= 80.0)
    }
}
