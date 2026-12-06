package com.william.radar.nativeapp

import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 0.8.1: the widget thumbnail really carries the radar dot, the range ring and the place dot (pixels, native graphics). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class V081bThumbDrawTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    @Test fun thumbnailHasRadarDotRingAndPlaceDot() {
        assertTrue(RadarWidget.saveThumb(LiteImage.encode(IntArray(320 * 320) { 0 }, 320, 320)))
        val east100 = -97.28 + 50 / (111.32 * Math.cos(Math.toRadians(35.33)))
        Prefs.get(ctx).edit().putFloat("widgetLat", 35.33f).putFloat("widgetLon", -97.28f)
            .putFloat("widgetPlaceLat", 35.33f).putFloat("widgetPlaceLon", east100.toFloat()).commit()
        val b = RadarWidget.loadThumb(ctx)!!
        assertEquals(320, b.width)
        assertEquals("radar dot (white) at the centre", Color.WHITE, b.getPixel(160, 160))
        val px = (160 + 160.0 * 50 / 100).toInt()
        assertEquals("place dot (yellow) 50 km east", Color.rgb(255, 216, 74), b.getPixel(px, 160))
        val bg = b.getPixel(120, 40)
        val ringX = (160 + RadarWidget.ringPx(320)).toInt()
        assertTrue("ring drawn at 40 km", (ringX - 1..ringX + 1).any { b.getPixel(it, 160) != bg })
    }
}
