package com.william.radar.nativeapp

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.opengl.GLES30

/** v0.4.5 (0.5 groundwork, GPU feasibility): can this phone draw the radar as a polar texture in a fragment shader
 *  (0.5's "Smooth" renderer)? Off by default: it runs only when Layers → Advanced → "GPU check" is on, once per app
 *  start, off the main thread, on a 1×1 offscreen EGL surface that is torn down again. It draws nothing on the map and
 *  changes no rendering; the answer goes into the diagnostic report so the 0.5 path is chosen from the real Pixel.
 *  [decide] is pure and unit-tested; [probe] needs a real GPU (on the box/Robolectric EGL is absent → null → "unavailable"). */
object GpuProbe {
    /** What the GPU reports. */
    data class Caps(val glesMajor: Int, val glesMinor: Int, val renderer: String, val maxTextureSize: Int,
                    val highpFragment: Boolean, val colorBufferFloat: Boolean)

    sealed class Verdict(val line: String) {
        /** Smoothed GPU rendering is feasible on the Kotlin GL path (no NDK). */
        class Ok(val caps: Caps, val note: String) : Verdict("GPU: OK for smoothed radar · ${caps.renderer} · GLES ${caps.glesMajor}.${caps.glesMinor} · max texture ${caps.maxTextureSize}$note")
        class No(val reason: String) : Verdict("GPU: not suitable for smoothed radar ($reason) — CPU renderer stays")
        object NotRun : Verdict("GPU: check off (Layers → Advanced)")
    }

    /** Largest polar texture 0.5 needs: super-res WSR-88D REF (1832 gates × 720 radials); TDWR is smaller. */
    const val NEED_GATES = 1832
    const val NEED_RADIALS = 720

    /** Feasibility rule for 0.5's polar-texture shader: OpenGL ES 3.0+ (R8/R16 textures, texelFetch), a max texture size
     *  that holds one sweep without tiling, high-precision floats in the fragment shader (range/azimuth math at 460 km),
     *  and a hardware GPU (software renderers would be slower than the CPU path). */
    fun decide(c: Caps?): Verdict {
        if (c == null) return Verdict.No("no OpenGL ES context")
        if (c.glesMajor < 3) return Verdict.No("OpenGL ES ${c.glesMajor}.${c.glesMinor}; needs 3.0")
        if (c.maxTextureSize < maxOf(NEED_GATES, NEED_RADIALS)) return Verdict.No("max texture ${c.maxTextureSize} < $NEED_GATES")
        if (!c.highpFragment) return Verdict.No("no highp float in fragment shaders")
        val r = c.renderer.lowercase()
        if (listOf("swiftshader", "llvmpipe", "softpipe", "software").any { it in r }) return Verdict.No("software renderer ${c.renderer}")
        return Verdict.Ok(c, if (c.colorBufferFloat) " · float targets" else "")
    }

    @Volatile private var cached: Verdict? = null
    /** Probe once per process (thread-safe); later calls return the cached answer. */
    fun verdict(probe: () -> Caps? = ::probe): Verdict = cached ?: synchronized(this) { cached ?: decide(runCatching(probe).getOrNull()).also { cached = it } }
    internal fun resetForTest() { cached = null }

    /** Query the GPU through a throwaway ES 3 pbuffer context. Returns null when EGL or ES 3 is unavailable. */
    fun probe(): Caps? {
        val dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY) ?: return null
        if (dpy == EGL14.EGL_NO_DISPLAY) return null
        val ver = IntArray(2)
        // Fresh-eyes fix: no eglTerminate at the end. The default display is shared with MapLibre's GL surface in this
        // process; terminating it could pull the display out from under the map on EGL stacks without refcounting.
        // Our own context and surface are destroyed below; leaving the display initialised costs nothing.
        if (!EGL14.eglInitialize(dpy, ver, 0, ver, 1)) return null
        run {
            val attrs = intArrayOf(EGL14.EGL_RENDERABLE_TYPE, 0x40 /* EGL_OPENGL_ES3_BIT_KHR */, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_NONE)
            val cfgs = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
            if (!EGL14.eglChooseConfig(dpy, attrs, 0, cfgs, 0, 1, n, 0) || n[0] < 1) return null
            val cfg = cfgs[0] ?: return null
            val ctx = EGL14.eglCreateContext(dpy, cfg, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
            if (ctx == null || ctx == EGL14.EGL_NO_CONTEXT) return null
            val surf = EGL14.eglCreatePbufferSurface(dpy, cfg, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            try {
                if (surf == null || surf == EGL14.EGL_NO_SURFACE || !EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) return null
                val major = IntArray(1); val minor = IntArray(1); val maxTex = IntArray(1)
                GLES30.glGetIntegerv(GLES30.GL_MAJOR_VERSION, major, 0); GLES30.glGetIntegerv(GLES30.GL_MINOR_VERSION, minor, 0)
                GLES20.glGetIntegerv(GLES20.GL_MAX_TEXTURE_SIZE, maxTex, 0)
                val range = IntArray(2); val prec = IntArray(1)
                GLES20.glGetShaderPrecisionFormat(GLES20.GL_FRAGMENT_SHADER, GLES20.GL_HIGH_FLOAT, range, 0, prec, 0)
                val ext = GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty()
                return Caps(major[0], minor[0], GLES20.glGetString(GLES20.GL_RENDERER).orEmpty(), maxTex[0], prec[0] >= 16,
                    "GL_EXT_color_buffer_float" in ext)
            } finally {
                EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (surf != null && surf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, surf)
                EGL14.eglDestroyContext(dpy, ctx)
            }
        }
    }
}
