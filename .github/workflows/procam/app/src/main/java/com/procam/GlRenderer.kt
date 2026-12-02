package com.procam

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.LensShadingMap
import android.media.Image
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.*

class RawInfo(
    val w: Int, val h: Int, val cfa: IntArray, val black: FloatArray, val white: Float,
    val color: CamColor?, val orient: Int, val chars: CameraCharacteristics
)

class Prog(vs: String, fs: String) {
    val id: Int
    private val locs = HashMap<String, Int>()
    init {
        val v = compile(GLES30.GL_VERTEX_SHADER, vs); val f = compile(GLES30.GL_FRAGMENT_SHADER, fs)
        id = GLES30.glCreateProgram()
        GLES30.glAttachShader(id, v); GLES30.glAttachShader(id, f)
        GLES30.glBindAttribLocation(id, 0, "aPos")
        GLES30.glLinkProgram(id)
        val ok = IntArray(1); GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException("Link: " + GLES30.glGetProgramInfoLog(id))
    }
    private fun compile(t: Int, s: String): Int {
        val sh = GLES30.glCreateShader(t); GLES30.glShaderSource(sh, s); GLES30.glCompileShader(sh)
        val ok = IntArray(1); GLES30.glGetShaderiv(sh, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) throw RuntimeException("Shader: " + GLES30.glGetShaderInfoLog(sh))
        return sh
    }
    private fun loc(n: String) = locs.getOrPut(n) { GLES30.glGetUniformLocation(id, n) }
    fun use() = GLES30.glUseProgram(id)
    fun i(n: String, v: Int) = GLES30.glUniform1i(loc(n), v)
    fun f(n: String, v: Float) = GLES30.glUniform1f(loc(n), v)
    fun f2(n: String, a: Float, b: Float) = GLES30.glUniform2f(loc(n), a, b)
    fun f3(n: String, a: FloatArray) = GLES30.glUniform3f(loc(n), a[0], a[1], a[2])
    fun f4(n: String, a: FloatArray) = GLES30.glUniform4f(loc(n), a[0], a[1], a[2], a[3])
    fun i2(n: String, a: Int, b: Int) = GLES30.glUniform2i(loc(n), a, b)
    fun i4(n: String, a: IntArray) = GLES30.glUniform4i(loc(n), a[0], a[1], a[2], a[3])
    fun m2(n: String, a: FloatArray) = GLES30.glUniformMatrix2fv(loc(n), 1, false, a, 0)
    fun m3(n: String, a: FloatArray) = GLES30.glUniformMatrix3fv(loc(n), 1, false, a, 0)
    fun m4(n: String, a: FloatArray) = GLES30.glUniformMatrix4fv(loc(n), 1, false, a, 0)
}

class GlRenderer(private val st: CamState) {
    private val thread = HandlerThread("procam-gl").also { it.start() }
    val handler = Handler(thread.looper)

    private var dpy: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var ctx: EGLContext = EGL14.EGL_NO_CONTEXT
    private var cfg: EGLConfig? = null
    private var pbuf: EGLSurface = EGL14.EGL_NO_SURFACE
    private var win: EGLSurface = EGL14.EGL_NO_SURFACE
    private var enc: EGLSurface = EGL14.EGL_NO_SURFACE
    private var ready = false

    private lateinit var pRaw: Prog
    private lateinit var pOes: Prog
    private lateinit var pFx: Prog
    private var rawTex = 0; private var oesTex = 0; private var curveTex = 0; private var lutTex = 0; private var shadeTex = 0
    private var f1Fbo = 0; private var f1Tex = 0; private var f1W = 0; private var f1H = 0
    private var smFbo = 0; private var smTex = 0
    private var surfW = 0; private var surfH = 0
    private var oesST: SurfaceTexture? = null
    private val texMat = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }
    private val ident4 = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }
    private val quad: FloatBuffer = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }

    private enum class Src { NONE, RAW, OES }
    private var src = Src.NONE
    @Volatile private var raw: RawInfo? = null
    private var haveRaw = false
    private var curveVer = -1; private var lutVer = -1; private var lutN = 2
    private var frameNo = 0
    private var lastGains = doubleArrayOf(1.0, 1.0, 1.0)
    private val pending = AtomicInteger(0)
    private var recorder: VideoRecorder? = null
    private var encRot = 0
    private var firstTs = -1L
    private val smW = 160; private val smH = 90
    private val smBuf = ByteBuffer.allocateDirect(smW * smH * 4).order(ByteOrder.nativeOrder())

    init { handler.post { try { initEgl(); initGl(); ready = true } catch (e: Exception) { st.message = "GL: ${e.message}" } } }

    // ------------------------------------------------------------ EGL / GL init
    private fun initEgl() {
        dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2); EGL14.eglInitialize(dpy, v, 0, v, 1)
        val attrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            0x3142, 1, // EGL_RECORDABLE_ANDROID
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE)
        val cfgs = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
        EGL14.eglChooseConfig(dpy, attrs, 0, cfgs, 0, 1, n, 0)
        cfg = cfgs[0] ?: throw RuntimeException("Khong co EGLConfig ES3")
        ctx = EGL14.eglCreateContext(dpy, cfg, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        pbuf = EGL14.eglCreatePbufferSurface(dpy, cfg, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        makeCurrent(pbuf)
    }

    private fun makeCurrent(s: EGLSurface) { EGL14.eglMakeCurrent(dpy, s, s, ctx) }

    private fun tex(): Int { val a = IntArray(1); GLES30.glGenTextures(1, a, 0); return a[0] }

    private fun initGl() {
        pRaw = Prog(Shaders.VERT, Shaders.RAW_FS)
        pOes = Prog(Shaders.VERT, Shaders.OES_FS)
        pFx = Prog(Shaders.VERT, Shaders.FX_FS)
        rawTex = tex(); oesTex = tex(); curveTex = tex(); lutTex = tex(); shadeTex = tex(); smTex = tex()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rawTex); nearest(GLES30.GL_TEXTURE_2D)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, curveTex); linear(GLES30.GL_TEXTURE_2D)
        uploadCurve()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadeTex); linear(GLES30.GL_TEXTURE_2D)
        setShadeData(1, 1, floatArrayOf(1f, 1f, 1f, 1f))
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTex); linear(GLES30.GL_TEXTURE_3D)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        uploadLut(LutData("id", 2, floatArrayOf(0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f, 1f, 1f, 0f, 0f, 0f, 1f, 1f, 0f, 1f, 0f, 1f, 1f, 1f, 1f, 1f)))
        lutN = 2
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, smTex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, smW, smH, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        linear(GLES30.GL_TEXTURE_2D)
        val fb = IntArray(1); GLES30.glGenFramebuffers(1, fb, 0); smFbo = fb[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, smFbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, smTex, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun nearest(t: Int) {
        GLES30.glTexParameteri(t, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST); GLES30.glTexParameteri(t, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(t, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE); GLES30.glTexParameteri(t, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }
    private fun linear(t: Int) {
        GLES30.glTexParameteri(t, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR); GLES30.glTexParameteri(t, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(t, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE); GLES30.glTexParameteri(t, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    private fun uploadCurve() {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, curveTex)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, 256, 1, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, ByteBuffer.wrap(st.curveTable))
        curveVer = st.curveVer
    }

    private fun uploadLut(l: LutData) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3); GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTex)
        val fb = ByteBuffer.allocateDirect(l.data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(l.data); fb.position(0)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage3D(GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGB16F, l.size, l.size, l.size, 0, GLES30.GL_RGB, GLES30.GL_FLOAT, fb)
        lutN = l.size
    }

    private fun setShadeData(w: Int, h: Int, d: FloatArray) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadeTex)
        val fb = ByteBuffer.allocateDirect(d.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(d); fb.position(0)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, w, h, 0, GLES30.GL_RGBA, GLES30.GL_FLOAT, fb)
    }

    private fun syncParams() {
        if (curveVer != st.curveVer) uploadCurve()
        if (lutVer != st.lutVer) { st.lut?.let { uploadLut(it) }; lutVer = st.lutVer }
    }

    // ------------------------------------------------------------ API cong khai
    fun <T> sync(f: () -> T): T {
        var r: Any? = null; var err: Throwable? = null
        val l = CountDownLatch(1)
        handler.post { try { r = f() } catch (t: Throwable) { err = t }; l.countDown() }
        l.await(); err?.let { throw it }
        @Suppress("UNCHECKED_CAST") return r as T
    }

    fun setWindow(s: Surface) = handler.post {
        if (!ready) return@post
        if (win != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, win)
        win = EGL14.eglCreateWindowSurface(dpy, cfg, s, intArrayOf(EGL14.EGL_NONE), 0)
        makeCurrent(pbuf)
    }
    fun resize(w: Int, h: Int) { surfW = w; surfH = h }
    fun clearWindow() = handler.post {
        if (!ready) return@post
        makeCurrent(pbuf)
        if (win != EGL14.EGL_NO_SURFACE) { EGL14.eglDestroySurface(dpy, win); win = EGL14.EGL_NO_SURFACE }
    }

    fun useRaw(info: RawInfo) = handler.post {
        raw = info; src = Src.RAW; haveRaw = false
        oesST?.release(); oesST = null
        ensureF1(info.w / 2, info.h / 2)
    }

    /** Tao Surface cho luong YUV (video / may khong co RAW). */
    fun createOesSurface(w: Int, h: Int): Surface = sync {
        oesST?.release()
        val s = SurfaceTexture(oesTex); s.setDefaultBufferSize(w, h)
        s.setOnFrameAvailableListener({ handler.post { onOesFrame() } }, handler)
        oesST = s; src = Src.OES; raw = null; firstTs = -1
        ensureF1(w, h)
        Surface(s)
    }

    private fun ensureF1(w: Int, h: Int) {
        if (w == f1W && h == f1H && f1Fbo != 0) return
        if (f1Fbo != 0) { GLES30.glDeleteFramebuffers(1, intArrayOf(f1Fbo), 0); GLES30.glDeleteTextures(1, intArrayOf(f1Tex), 0) }
        f1W = w; f1H = h
        f1Tex = tex()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, f1Tex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        linear(GLES30.GL_TEXTURE_2D)
        val fb = IntArray(1); GLES30.glGenFramebuffers(1, fb, 0); f1Fbo = fb[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, f1Fbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, f1Tex, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    fun submitRaw(img: Image) {
        if (pending.get() >= 2) { img.close(); return }
        pending.incrementAndGet()
        handler.post {
            try { uploadRaw(img); haveRaw = true } catch (e: Exception) { st.message = "RAW: ${e.message}" }
            img.close(); pending.decrementAndGet()
            renderFrame()
        }
    }

    fun setShade(map: LensShadingMap?) {
        if (map == null) return
        val c = map.columnCount; val r = map.rowCount
        val d = FloatArray(c * r * 4)
        for (y in 0 until r) for (x in 0 until c) for (k in 0..3) d[(y * c + x) * 4 + k] = map.getGainFactor(k, x, y)
        handler.post { if (ready) setShadeData(c, r, d) }
    }

    private fun uploadRaw(img: Image) {
        val p = img.planes[0]; val buf = p.buffer; buf.rewind()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, rawTex)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 2)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, p.rowStride / 2)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R16UI, img.width, img.height, 0, GLES30.GL_RED_INTEGER, GLES30.GL_UNSIGNED_SHORT, buf)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)
    }

    private fun onOesFrame() {
        val s = oesST ?: return
        try {
            s.updateTexImage(); s.getTransformMatrix(texMat)
            renderFrame(s.timestamp)
        } catch (e: Exception) { /* surface da huy */ }
    }

    // ------------------------------------------------------------ mau
    private fun wbAndCcm(info: RawInfo): Pair<FloatArray, FloatArray> {
        val col = info.color ?: return floatArrayOf(1f, 1f, 1f) to M3.colMajor(M3.IDENTITY)
        val custom = st.wbCustom; val neu = st.neutral
        val k: Double; val gains: DoubleArray
        if (custom != null) { k = col.estimateK(doubleArrayOf(1 / custom[0], 1 / custom[1], 1 / custom[2])); gains = custom }
        else if (st.wbAuto && neu != null) { k = col.estimateK(neu); gains = doubleArrayOf(neu[1] / neu[0], 1.0, neu[1] / neu[2]) }
        else { k = st.wbK.toDouble(); gains = col.wb(k).first }
        if (abs(st.estK - k) > 20) st.estK = k.toFloat()
        lastGains = gains
        val g = floatArrayOf(gains[0].toFloat(), (gains[1] * (1 - st.wbTint * 0.006)).toFloat(), gains[2].toFloat())
        return g to M3.colMajor(col.wb(k).second)
    }

    private fun relWb(): FloatArray {
        if (st.wbAuto) return floatArrayOf(1f, 1f, 1f)
        val a = Kelvin.linRgb(5500.0); val b = Kelvin.linRgb(st.wbK.toDouble())
        val r = a[0] / b[0]; val g = a[1] / b[1]; val bl = a[2] / b[2]
        return floatArrayOf((r / g).toFloat(), 1f - st.wbTint * 0.006f, (bl / g).toFloat())
    }

    private fun logMode() = if (st.mode == Mode.VIDEO) st.logMode else 0
    private fun evShader() = if (st.autoExp) 0f else st.ev

    // ------------------------------------------------------------ cac pass
    private fun bindTex(unit: Int, target: Int, t: Int) { GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit); GLES30.glBindTexture(target, t) }

    private fun drawQuad() {
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, quad)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(0)
    }

    private fun gradeUniforms(p: Prog) {
        p.i("uCurve", 1); p.f("uEv", evShader()); p.i("uLogMode", logMode()); p.f("uSat", st.sat)
    }

    /** Nguon -> f1 (hoac fbo tuy chon). superpixel: nua do phan giai */
    private fun pass1(fbo: Int, w: Int, h: Int, superpix: Boolean) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glViewport(0, 0, w, h)
        bindTex(1, GLES30.GL_TEXTURE_2D, curveTex)
        if (src == Src.RAW) {
            val info = raw ?: return
            val p = pRaw; p.use(); gradeUniforms(p)
            bindTex(0, GLES30.GL_TEXTURE_2D, rawTex); bindTex(2, GLES30.GL_TEXTURE_2D, shadeTex)
            p.i("uRaw", 0); p.i("uShade", 2)
            p.m4("uTex", ident4)
            p.i2("uSize", info.w, info.h); p.i4("uCfa", info.cfa); p.f4("uBlack", info.black); p.f("uWhite", info.white)
            val (g, ccm) = wbAndCcm(info)
            p.f3("uWb", g); p.m3("uCcm", ccm); p.i("uSuper", if (superpix) 1 else 0)
            drawQuad()
        } else if (src == Src.OES) {
            val p = pOes; p.use(); gradeUniforms(p)
            bindTex(0, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
            p.i("uOes", 0); p.m4("uTex", texMat); p.f3("uRelWb", relWb())
            drawQuad()
        }
    }

    private class Fx(val decode: Boolean, val lut: Boolean, val fx: Boolean, val over: Boolean, val rotDeg: Int)

    /** f1 -> dich (man hinh / encoder / fbo) */
    private fun pass2(fbo: Int, vx: Int, vy: Int, vw: Int, vh: Int, o: Fx, srcTex: Int = f1Tex, sw: Int = f1W, sh: Int = f1H) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glViewport(vx, vy, vw, vh)
        val p = pFx; p.use()
        bindTex(0, GLES30.GL_TEXTURE_2D, srcTex); bindTex(3, GLES30.GL_TEXTURE_3D, lutTex)
        p.i("uSrc", 0); p.i("uLut", 3); p.m4("uTex", ident4)
        p.i("uLutOn", if (o.lut && st.lutOn && st.lut != null) 1 else 0)
        p.f("uLutMix", st.lutStrength); p.f("uLutN", lutN.toFloat())
        p.i("uDecode", if (o.decode) 1 else 0); p.i("uLogMode", logMode())
        p.i("uFx", if (o.fx) 1 else 0); p.i("uOver", if (o.over) 1 else 0)
        p.i("uZebra", if (st.zebra) 1 else 0); p.i("uPeak", if (st.peaking) 1 else 0); p.i("uFalse", if (st.falseColor) 1 else 0)
        p.f2("uTexel", 1f / sw, 1f / sh)
        val a = Math.toRadians(o.rotDeg.toDouble()); val c = cos(a).toFloat(); val s = sin(a).toFloat()
        p.m2("uRot", floatArrayOf(c, s, -s, c))
        p.f("uGrain", st.grain); p.f("uGrainSize", max(1f, st.grainSize * vh / 1080f))
        p.f("uHal", st.halation); p.f("uBloom", st.bloom); p.f("uVig", st.vignette)
        p.f("uTime", (frameNo % 97) * 1.37f); p.f("uRad", max(2f, sh * 0.01f))
        drawQuad()
    }

    private fun rotDeg() = raw?.orient ?: srcOrient
    @Volatile var srcOrient = 90

    private fun renderFrame(tsNs: Long = 0L) {
        if (!ready || src == Src.NONE) return
        if (src == Src.RAW && !haveRaw) return
        try {
            syncParams(); frameNo++
            makeCurrent(pbuf)
            pass1(f1Fbo, f1W, f1H, true)
            val rd = rotDeg()
            if (win != EGL14.EGL_NO_SURFACE && surfW > 0) {
                makeCurrent(win)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                GLES30.glViewport(0, 0, surfW, surfH); GLES30.glClearColor(0f, 0f, 0f, 1f); GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                val swap = rd == 90 || rd == 270
                val dw = (if (swap) f1H else f1W).toFloat(); val dh = (if (swap) f1W else f1H).toFloat()
                val sc = min(surfW / dw, surfH / dh); val vw = (dw * sc).toInt(); val vh = (dh * sc).toInt()
                pass2(0, (surfW - vw) / 2, (surfH - vh) / 2, vw, vh, Fx(decode = true, lut = true, fx = true, over = true, rotDeg = rd))
                EGL14.eglSwapBuffers(dpy, win)
            }
            val rec = recorder
            if (rec != null && enc != EGL14.EGL_NO_SURFACE && src == Src.OES) {
                makeCurrent(enc)
                EGL14.eglSwapInterval(dpy, 0)
                val burn = st.burnLut || st.logMode == 0
                val swap = encRot == 90 || encRot == 270
                val ew = if (swap) f1H else f1W; val eh = if (swap) f1W else f1H
                pass2(0, 0, 0, ew, eh, Fx(decode = burn && st.logMode > 0, lut = burn, fx = burn, over = false, rotDeg = encRot))
                if (firstTs < 0) firstTs = tsNs
                EGLExt.eglPresentationTimeANDROID(dpy, enc, max(0L, tsNs - firstTs))
                EGL14.eglSwapBuffers(dpy, enc)
            }
            if (st.scope != ScopeType.OFF && frameNo % 4 == 0) {
                makeCurrent(pbuf)
                pass2(smFbo, 0, 0, smW, smH, Fx(decode = true, lut = true, fx = false, over = false, rotDeg = 0))
                smBuf.rewind()
                GLES30.glReadPixels(0, 0, smW, smH, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, smBuf)
                val arr = ByteArray(smW * smH * 4); smBuf.rewind(); smBuf.get(arr)
                st.scopeBmp = Scopes.render(st.scope, arr, smW, smH)
            }
        } catch (e: Exception) { st.message = "Render: ${e.message}" }
    }

    // ------------------------------------------------------------ chup anh
    private fun readFbo(fbo: Int, w: Int, h: Int, orient: Int): Bitmap {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        buf.rewind()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.copyPixelsFromBuffer(buf)
        val m = Matrix(); m.postScale(1f, -1f); m.postRotate(orient.toFloat())
        val out = Bitmap.createBitmap(bmp, 0, 0, w, h, m, true)
        if (out !== bmp) bmp.recycle()
        return out
    }

    private fun tempFbo(w: Int, h: Int): Pair<Int, Int> {
        val t = tex()
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
        linear(GLES30.GL_TEXTURE_2D)
        val f = IntArray(1); GLES30.glGenFramebuffers(1, f, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, f[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, t, 0)
        return f[0] to t
    }

    /**
     * Xu ly day du do phan giai tu RAW: demosaic bilinear + WB + CCM + curve + LUT + film.
     * Goi onDone tren luong GL; img duoc giu mo cho DNG -> nguoi nhan phai dong.
     */
    fun stillRaw(img: Image, res: TotalCaptureResult?, wantBitmap: Boolean, onDone: (Bitmap?) -> Unit) {
        handler.post {
            var bmp: Bitmap? = null
            try {
                val info = raw!!
                if (wantBitmap) {
                    makeCurrent(pbuf)
                    uploadRaw(img)
                    if (res != null) res.get(android.hardware.camera2.CaptureResult.STATISTICS_LENS_SHADING_CORRECTION_MAP)?.let { m ->
                        val c = m.columnCount; val r = m.rowCount; val d = FloatArray(c * r * 4)
                        for (y in 0 until r) for (x in 0 until c) for (k in 0..3) d[(y * c + x) * 4 + k] = m.getGainFactor(k, x, y)
                        setShadeData(c, r, d)
                    }
                    val sup = info.w.toLong() * info.h > 30_000_000L
                    val fw = if (sup) info.w / 2 else info.w; val fh = if (sup) info.h / 2 else info.h
                    val (fa, ta) = tempFbo(fw, fh); val (fb, tb) = tempFbo(fw, fh)
                    val savedMode = st.mode
                    pass1(fa, fw, fh, sup)
                    pass2(fb, 0, 0, fw, fh, Fx(decode = false, lut = true, fx = true, over = false, rotDeg = 0), ta, fw, fh)
                    bmp = readFbo(fb, fw, fh, info.orient)
                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                    GLES30.glDeleteFramebuffers(2, intArrayOf(fa, fb), 0); GLES30.glDeleteTextures(2, intArrayOf(ta, tb), 0)
                }
            } catch (e: Throwable) { st.message = "Chup loi: ${e.message}" }
            onDone(bmp)
        }
    }

    /** May khong co RAW: luu khung hinh da xu ly tu luong preview. */
    fun stillFromPreview(onDone: (Bitmap?) -> Unit) {
        handler.post {
            var bmp: Bitmap? = null
            try {
                makeCurrent(pbuf)
                val (fb, tb) = tempFbo(f1W, f1H)
                pass2(fb, 0, 0, f1W, f1H, Fx(decode = true, lut = true, fx = true, over = false, rotDeg = 0))
                bmp = readFbo(fb, f1W, f1H, srcOrient)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                GLES30.glDeleteFramebuffers(1, intArrayOf(fb), 0); GLES30.glDeleteTextures(1, intArrayOf(tb), 0)
            } catch (e: Throwable) { st.message = "Chup loi: ${e.message}" }
            onDone(bmp)
        }
    }

    // ------------------------------------------------------------ quay video
    fun startRecording(rec: VideoRecorder, rot: Int) = handler.post {
        recorder = rec; encRot = rot; firstTs = -1
        enc = EGL14.eglCreateWindowSurface(dpy, cfg, rec.surface, intArrayOf(EGL14.EGL_NONE), 0)
    }
    fun stopRecording(done: () -> Unit) = handler.post {
        makeCurrent(pbuf)
        if (enc != EGL14.EGL_NO_SURFACE) { EGL14.eglDestroySurface(dpy, enc); enc = EGL14.EGL_NO_SURFACE }
        recorder = null
        done()
    }

    /** Do mau trung binh o giua khung (sau giai ma, khong LUT) -> [r,g,b] 0..1 */
    fun measureCenter(): FloatArray = sync {
        makeCurrent(pbuf)
        pass2(smFbo, 0, 0, smW, smH, Fx(decode = true, lut = false, fx = false, over = false, rotDeg = 0))
        smBuf.rewind()
        GLES30.glReadPixels(0, 0, smW, smH, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, smBuf)
        var r = 0.0; var g = 0.0; var b = 0.0; var n = 0
        for (y in smH * 35 / 100 until smH * 65 / 100) for (x in smW * 40 / 100 until smW * 60 / 100) {
            val i = (y * smW + x) * 4
            r += smBuf.get(i).toInt() and 0xFF; g += smBuf.get(i + 1).toInt() and 0xFF; b += smBuf.get(i + 2).toInt() and 0xFF; n++
        }
        floatArrayOf((r / n / 255).toFloat(), (g / n / 255).toFloat(), (b / n / 255).toFloat())
    }

    fun currentGains(): DoubleArray = lastGains.copyOf()
}
