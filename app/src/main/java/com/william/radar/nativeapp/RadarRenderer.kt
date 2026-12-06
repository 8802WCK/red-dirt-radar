package com.william.radar.nativeapp

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** v0.4.4: the radar drawing path behind one interface, so 0.5's GPU renderer can slot in with the CPU renderer kept as
 *  the fallback. A renderer fills each tile's `px` (ARGB) for one cut and moment; it never changes the cut. */
interface RadarRenderer {
    /** Short name for the diagnostic report ("CPU", later "GPU"). */
    val name: String
    /** True when frames live as GPU textures this renderer manages itself (the CPU renderer's bitmaps are copied by MapLibre). */
    val ownsTextures: Boolean
    suspend fun draw(tiles: List<L2.Tile>, c: Cut, m: Int, lat: Double, lon: Double, lut: IntArray, ai: IntArray, filter: Boolean)
    suspend fun draw(tiles: List<L2.Tile>, c: Cut, m: Int, lat: Double, lon: Double, lut: IntArray, ai: IntArray, filter: Boolean, nonWeather: Boolean) =
        draw(tiles, c, m, lat, lon, lut, ai, filter)
    suspend fun draw(tiles: List<L2.Tile>, c: Cut, m: Int, lat: Double, lon: Double, lut: IntArray, ai: IntArray, filter: Boolean, nonWeather: Boolean, clearAir: Boolean) =
        draw(tiles, c, m, lat, lon, lut, ai, filter, nonWeather)
}

/** The 0.3.x–0.4.3 drawing path, unchanged: L2.render per tile, the 250 m/px core tile (index 4) split in 4 row bands that
 *  run in parallel, the other tiles one task each. */
object CpuRenderer : RadarRenderer {
    override val name = "CPU"
    override val ownsTextures = false
    override suspend fun draw(tiles: List<L2.Tile>, c: Cut, m: Int, lat: Double, lon: Double, lut: IntArray, ai: IntArray, filter: Boolean) =
        drawWith(Bands::parts, tiles, c, m, lat, lon, lut, ai, filter, false, false)
    override suspend fun draw(tiles: List<L2.Tile>, c: Cut, m: Int, lat: Double, lon: Double, lut: IntArray, ai: IntArray, filter: Boolean, nonWeather: Boolean) =
        drawWith(Bands::parts, tiles, c, m, lat, lon, lut, ai, filter, nonWeather, false)
    override suspend fun draw(tiles: List<L2.Tile>, c: Cut, m: Int, lat: Double, lon: Double, lut: IntArray, ai: IntArray, filter: Boolean, nonWeather: Boolean, clearAir: Boolean) =
        drawWith(Bands::parts, tiles, c, m, lat, lon, lut, ai, filter, nonWeather, clearAir)
    /** [split] = row bands per tile (tests compare [Bands.legacy] with [Bands.parts]: same pixels). */
    internal suspend fun drawWith(split: (Int, L2.Tile) -> Int, tiles: List<L2.Tile>, c: Cut, m: Int, lat: Double, lon: Double, lut: IntArray, ai: IntArray, filter: Boolean, nonWeather: Boolean = false, clearAir: Boolean = false) {
        // v0.7.0 (fresh eyes): a tile's pixel array is made HERE, before the bands start. render() allocates it when missing,
        // and two bands of a fresh tile could each allocate their own and lose the other's rows (0.4.4–0.6.1: latent for
        // the 4 core bands on the first frame of a site)
        Bands.prepare(tiles)
        L2.effectiveMask(c, m, filter, nonWeather, clearAir) // pre-cache merged mask once per cut before parallel bands
        coroutineScope {
            tiles.flatMapIndexed { i, t -> val parts = split(i, t)
                (0 until parts).map { k -> async { L2.render(t, c, m, lat, lon, lut, ai, t.h * k / parts, t.h * (k + 1) / parts, filter, nonWeather, clearAir) } } }.awaitAll()
        }
    }
}

/** v0.7.0 (William: smoothing "optimized and smoother"): how many parallel row bands each tile is drawn in. Every row is
 *  still drawn by exactly one task with the same per-pixel maths, so the pixels are identical to the 4-band split
 *  (V070Test); only the wall time changes. 0.4.4–0.6.1 split the 2048 × 2048 core in 4 and ran the 8 other tiles whole,
 *  so on an 8-core phone the two 255 × 2048 side tiles and the 4 core bands finished last. */
object Bands {
    val CORES: Int = Runtime.getRuntime().availableProcessors()
    /** Core tile (index 4): one band per core, 4…8; any other tile of ≥ 300 000 px (the long side tiles): 2; else 1. */
    fun parts(i: Int, t: L2.Tile): Int = partsFor(i, t, CORES)
    fun partsFor(i: Int, t: L2.Tile, cores: Int): Int = when { i == 4 -> cores.coerceIn(4, 8); t.w.toLong() * t.h >= 300_000L -> 2; else -> 1 }
    /** The 0.4.4–0.6.1 split (tests, timing comparison). */
    fun legacy(i: Int, @Suppress("UNUSED_PARAMETER") t: L2.Tile): Int = if (i == 4) 4 else 1
    /** Make every tile's pixel array before any band runs (single thread). */
    fun prepare(tiles: List<L2.Tile>) { for (t in tiles) if (t.px.size != t.w * t.h) t.px = IntArray(t.w * t.h) }
}
