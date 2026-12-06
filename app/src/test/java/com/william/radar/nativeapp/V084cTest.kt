package com.william.radar.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 0.8.4 (build round): Bug A low-memory handling, thinning gaps are not loop holes, smaller detail tier. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class V084cTest {
    @Test fun aFrameImageThatCannotBeAllocatedKeepsTheLastGoodFrameAndSaysSo() {
        val vm = RadarVm()
        val before = vm.l2Frames
        runBlocking { vm.guardOom(true) { throw OutOfMemoryError("Failed to allocate a 4194316 byte allocation") } }
        assertEquals(1, vm.oomDrops)
        assertTrue(vm.log.lines().toString(), vm.log.lines().any { it.contains("radar image dropped: low memory") })
        assertTrue("the re-request is given back", vm.reRequestPending)
        assertSame("frames on screen untouched", before, vm.l2Frames)
    }

    @Test fun aGapMadeByThinningIsNotAHole() {
        val scan = 210_000L; val step = 270_000L                       // ~3.5 min VCP, 4:30 loop step
        val all = (0..12).map { it * scan }
        val picked = listOf(0L, 2 * scan, 3 * scan + 60_000L)          // 0 → 7:00 skips the held 3:30 scan
        assertEquals("old rule calls it a hole", listOf(0L to 2 * scan), Logic.Loop.holes(picked, step, Long.MAX_VALUE).take(1))
        assertTrue("held scan inside, ≤ step + scan interval → not a hole", Logic.Loop.holes(picked, step, Long.MAX_VALUE, all).none { it == 0L to 2 * scan })
        // a real hole (no held scan inside) is still retried
        assertEquals(listOf(0L to 2 * scan), Logic.Loop.holes(picked, step, Long.MAX_VALUE, picked))
        // wider than step + scan interval: still a hole even with a scan inside
        assertEquals(listOf(0L to 1_260_000L), Logic.Loop.holes(listOf(0L, 1_260_000L), step, Long.MAX_VALUE, listOf(0L, 630_000L, 1_260_000L)))
    }

    @Test fun detailTierIsSixFrames() { assertEquals(6, LoopTiers.DETAIL) }
}
