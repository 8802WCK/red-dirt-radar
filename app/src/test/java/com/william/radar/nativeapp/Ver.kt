package com.william.radar.nativeapp

/** v0.5.0: version lineage for the old versionIsXYZ tests. They asserted "0.3.x or 0.4.x" with startsWith, which 0.5.0
 *  breaks; this keeps their meaning (this build is that version or later) with a numeric compare, and is stricter than
 *  before: each test now requires at least its own version, not just the same minor line. */
object Ver {
    fun parts(v: String): List<Int> = v.split('.').map { p -> p.takeWhile { it.isDigit() }.toInt() }
    fun atLeast(v: String, min: String): Boolean {
        val a = parts(v); val b = parts(min)
        for (i in 0 until maxOf(a.size, b.size)) { val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }; if (x != y) return x > y }
        return true
    }
}
