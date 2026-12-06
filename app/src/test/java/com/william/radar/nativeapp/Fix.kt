package com.william.radar.nativeapp

import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import java.io.File

/** v0.3.6 test fixtures. T2 of the 0.3.6 spec: a missing fixture SKIPS a local run and FAILS under -Pci (system
 *  property ci). (The earlier review asked for fail-always; the spec supersedes it, and -Pci keeps that guarantee.)
 *  Directory: system property fixtures.dir (set by Gradle, default <project>/fixtures) or env RADAR_FIXTURES.
 *  Fill it with `./gradlew fetchTestData` (= fetchFixtures: public NOAA / Unidata archive files, sha256-checked,
 *  fixtures-manifest.tsv). */
object Fix {
    val root: File = File(System.getProperty("fixtures.dir") ?: System.getenv("RADAR_FIXTURES") ?: "../fixtures")
    val L2: String get() = File(root, "l2").path
    val L3: String get() = File(root, "l3").path
    fun require(ok: Boolean) = require("real-data fixture", ok)
    val ci: Boolean get() = System.getProperty("ci") != null || System.getenv("CI") != null
    fun require(what: String, ok: Boolean) { if (ok) return
        val msg = "missing test fixture ($what) under $root: run ./gradlew fetchTestData"
        if (ci) fail(msg) else assumeTrue("$msg (skipped; fails under -Pci)", false) }
    /** v0.4.4 (P0-3): a manifest fixture by relative path: the fixtures dir first, else the vendored copy in the source tree
     *  (app/src/test/fixtures-vendored). Missing → skip locally, FAIL under -Pci (like [require]). */
    fun file(rel: String): File {
        val f = File(root, rel).takeIf { it.isFile } ?: File("src/test/fixtures-vendored/$rel")
        require(rel, f.isFile)
        return f
    }
    /** KTLX 0.5° sample volume of Nov 1 2026 19:34 UTC (was a classpath resource until 0.4.4; now a manifest fixture). */
    const val KTLX_1101 = "l2/ktlx/KTLX20261101_193422_V06"
    /** TOKC 9:11 PM CT Nov 11 2026 volume with the 301–302° interference spoke (and 9:05 PM, same spoke). */
    const val TOKC_SPIKE = "l2/tokc-spike/TOKC_20261112_031139.bz2"
    const val TOKC_SPIKE_0305 = "l2/tokc-spike/TOKC_20261112_030539.bz2"
    fun ktlx1101(): ByteArray = file(KTLX_1101).readBytes()
    /** Live-network tests are opt-in: ./gradlew testDebugUnitTest -Plive */
    fun live() = assumeTrue("live-network test (run with -Plive)", System.getProperty("live") != null || System.getenv("LIVE") != null)
}
