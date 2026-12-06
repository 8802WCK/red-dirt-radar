package com.william.radar.nativeapp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/** 0.8.0 gate run 2: V0712Test.r1 failed once with ArrayIndexOutOfBounds inside the TEST fake (V036Test.FakeBuckets
 *  added to a plain ArrayList from parallel chunk fetches; the product never touches that list). The fake's lists are
 *  now synchronized; this proves many parallel fetches are all recorded and none throws. */
class V080bFakeRaceTest {
    @Test fun parallelChunkAndArchiveFetchesAreAllRecordedWithoutAnException() {
        val fb = V036Test.FakeBuckets("KTLX")
        fb.vols[1] = "20260101_000000" to listOf(ByteArray(1), ByteArray(1), ByteArray(1)); fb.avail[1] = 3
        fb.archive["a"] = ByteArray(1)
        val n = 4000
        runBlocking(Dispatchers.Default) {
            (0 until 8).map { async { repeat(n) {
                fb.fetch(L2Live.CHUNKS + fb.key(1, 1))
                fb.fetch(L2Live.ARCHIVE + "a")
            } } }.awaitAll()
        }
        assertEquals("every parallel chunk fetch recorded", 8 * n, fb.chunkVolsFetched.size)
        assertEquals("every parallel archive fetch recorded", 8 * n, fb.archiveFetched.size)
    }
}
