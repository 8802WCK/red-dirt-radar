package com.william.radar.nativeapp

import org.junit.Test

/** Runs the independent review harness (Nov 2 2026) against the app's code; output goes to the test report. */
class ReviewHarnessTest {
    private val sample: String get() = Fix.file(Fix.KTLX_1101).path   // v0.4.4: manifest fixture (was a classpath resource)
    @Test fun harness() = reviewHarnessMain(arrayOf(sample))
    @Test fun azFix() = reviewAzFixMain(arrayOf(sample))
    @Test fun hard() = reviewHardMain()
}
