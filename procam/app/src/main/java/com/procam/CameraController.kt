package com.procam

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.hardware.camera2.params.StreamConfigurationMap
import android.media.Image
import android.media.ImageReader
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.util.Size
import android.view.Surface
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

class CameraController(private val ctx: Context, private val st: CamState, private val gl: GlRenderer) {
    private val mgr = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val thread = HandlerThread("procam-cam").also { it.start() }
    private val h = Handler(thread.looper)

    private var dev: CameraDevice? = null
    private var sess: CameraCaptureSession? = null
    private var chars: CameraCharacteristics? = null
    private var reader: ImageReader? = null
    private var rawInfo: RawInfo? = null
    private var surfaces = listOf<Surface>()
    private var oesSize = Size(1920, 1080)
    private var usingRaw = false
    private val results = LinkedHashMap<Long, TotalCaptureResult>()
    @Volatile private var lastResult: TotalCaptureResult? = null
    private val capturePending = AtomicBoolean(false)
    private var recorder: VideoRecorder? = null
    private var recUri: Uri? = null

    // ------------------------------------------------------------ danh sach ong kinh
    fun listLenses() {
        val out = ArrayList<LensInfo>()
        for (id in mgr.cameraIdList) {
            try {
                val c = mgr.getCameraCharacteristics(id)
                val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: continue
                if (!caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE)) continue
                val facing = if (c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT) "Trước" else "Sau"
                val fl = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
                val ss = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                val eq = if (fl != null && ss != null) " ${(fl * 43.27f / hypot(ss.width, ss.height)).roundToInt()}mm" else ""
                val raw = if (caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)) " RAW" else ""
                out.add(LensInfo(id, "$id·$facing$eq$raw"))
            } catch (_: Exception) {}
        }
        st.lenses = out
        val back = out.firstOrNull { it.label.contains("Sau") } ?: out.firstOrNull()
        if (back != null && out.none { it.id == st.lensId }) st.lensId = back.id
    }

    // ------------------------------------------------------------ mo / dong
    @SuppressLint("MissingPermission")
    fun open() {
        if (ctx.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        h.post {
            closeInternal()
            try {
                mgr.openCamera(st.lensId, object : CameraDevice.StateCallback() {
                    override fun onOpened(d: CameraDevice) { dev = d; createSession(d) }
                    override fun onDisconnected(d: CameraDevice) { d.close(); dev = null }
                    override fun onError(d: CameraDevice, e: Int) { d.close(); dev = null; st.message = "Lỗi camera $e" }
                }, h)
            } catch (e: Exception) { st.message = "Mở camera: ${e.message}" }
        }
    }

    fun close() { h.post { closeInternal() } }

    private fun closeInternal() {
        if (recorder != null) stopRecordInternal()
        try { sess?.close() } catch (_: Exception) {}
        try { dev?.close() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
        sess = null; dev = null; reader = null
    }

    // ------------------------------------------------------------ phien chup
    private fun createSession(d: CameraDevice) {
        try {
            val c = mgr.getCameraCharacteristics(d.id); chars = c
            val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
            updateRanges(c)
            val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
            val cfaCode = c.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT) ?: -1
            val rawSizes = map.getOutputSizes(ImageFormat.RAW_SENSOR)
            val rawOk = caps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW) && !rawSizes.isNullOrEmpty() && cfaCode in 0..3
            st.rawSupported = rawOk
            val orient = c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            gl.srcOrient = orient
            usingRaw = st.mode == Mode.PHOTO && rawOk
            results.clear()
            if (usingRaw) {
                val size = rawSizes.maxByOrNull { it.width.toLong() * it.height }!!
                val cfaMap = when (cfaCode) { 0 -> intArrayOf(0, 1, 1, 2); 1 -> intArrayOf(1, 0, 2, 1); 2 -> intArrayOf(1, 2, 0, 1); else -> intArrayOf(2, 1, 1, 0) }
                val bl = c.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)
                val black = FloatArray(4) { bl?.getOffsetForIndex(it % 2, it / 2)?.toFloat() ?: 64f }
                val white = (c.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 1023).toFloat()
                val info = RawInfo(size.width, size.height, cfaMap, black, white, CamColor.from(c), orient, c)
                rawInfo = info; gl.useRaw(info)
                val r = ImageReader.newInstance(size.width, size.height, ImageFormat.RAW_SENSOR, 4)
                r.setOnImageAvailableListener({ rd -> onRaw(rd) }, h)
                reader = r; surfaces = listOf(r.surface)
                st.info = "RAW ${size.width}×${size.height}"
            } else {
                rawInfo = null
                oesSize = pickOesSize(map)
                surfaces = listOf(gl.createOesSurface(oesSize.width, oesSize.height))
                st.info = (if (st.mode == Mode.VIDEO) "Video " else "YUV ") + "${oesSize.width}×${oesSize.height}"
            }
            @Suppress("DEPRECATION")
            d.createCaptureSession(surfaces, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) { sess = s; applyNow() }
                override fun onConfigureFailed(s: CameraCaptureSession) { st.message = "Cấu hình luồng thất bại" }
            }, h)
        } catch (e: Exception) { st.message = "Phiên: ${e.message}" }
    }

    private fun pickOesSize(map: StreamConfigurationMap): Size {
        val sizes = map.getOutputSizes(SurfaceTexture::class.java).toList()
        if (st.mode == Mode.VIDEO) {
            val s169 = sizes.filter { it.width * 9 == it.height * 16 }
            return s169.minByOrNull { abs(it.height - st.videoH) } ?: sizes.maxByOrNull { it.width * it.height }!!
        }
        return sizes.filter { it.width * 3 == it.height * 4 && it.width <= 2048 }.maxByOrNull { it.width * it.height }
            ?: sizes.filter { it.width <= 1920 }.maxByOrNull { it.width * it.height } ?: sizes[0]
    }

    private fun updateRanges(c: CameraCharacteristics) {
        c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.let { st.isoMin = it.lower; st.isoMax = it.upper; st.iso = st.iso.coerceIn(it.lower, it.upper) }
        c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.let {
            st.expMin = it.lower; st.expMax = minOf(it.upper, 10_000_000_000L); st.shutterNs = st.shutterNs.coerceIn(st.expMin, st.expMax)
        }
        c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)?.let {
            val step = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0.33f
            st.evStep = step; st.evMin = it.lower * step; st.evMax = it.upper * step
        }
        st.minFocus = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
    }

    // ------------------------------------------------------------ request lap
    fun apply() { h.post { applyNow() } }

    private fun <T> CaptureRequest.Builder.put(k: CaptureRequest.Key<T>, v: T) { try { set(k, v) } catch (_: Exception) {} }

    private fun applyNow() {
        val d = dev ?: return; val s = sess ?: return; val c = chars ?: return
        try {
            val video = st.mode == Mode.VIDEO
            val b = d.createCaptureRequest(if (video) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW)
            surfaces.forEach { b.addTarget(it) }
            b.put(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
            if (st.autoExp) {
                b.put(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                b.put(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, (st.ev / st.evStep).roundToInt())
            } else {
                b.put(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                b.put(CaptureRequest.SENSOR_SENSITIVITY, st.iso)
                var t = st.shutterNs
                if (video) t = minOf(t, 1_000_000_000L / st.fps)
                b.put(CaptureRequest.SENSOR_EXPOSURE_TIME, t)
            }
            if (st.autoFocus || st.minFocus <= 0f) {
                b.put(CaptureRequest.CONTROL_AF_MODE, if (video) CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO else CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            } else {
                b.put(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                b.put(CaptureRequest.LENS_FOCUS_DISTANCE, st.focus * st.minFocus)
            }
            if (usingRaw) {
                b.put(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO) // lay neutral point cho "Auto"
                b.put(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON)
                val nr = c.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)
                if (nr?.contains(CaptureRequest.NOISE_REDUCTION_MODE_OFF) == true) b.put(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_OFF)
                val ed = c.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)
                if (ed?.contains(CaptureRequest.EDGE_MODE_OFF) == true) b.put(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
            } else {
                b.put(CaptureRequest.CONTROL_AWB_MODE, if (st.wbAuto) CaptureRequest.CONTROL_AWB_MODE_AUTO else CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT)
            }
            if (video) {
                val ranges = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                val r: Range<Int>? = ranges?.filter { it.upper == st.fps }?.maxByOrNull { it.lower } ?: ranges?.filter { it.upper >= st.fps }?.minByOrNull { it.upper }
                if (r != null) b.put(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, r)
            }
            s.setRepeatingRequest(b.build(), cb, h)
        } catch (e: Exception) { st.message = "Request: ${e.message}" }
    }

    private val cb = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            lastResult = result
            val ts = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: 0L
            synchronized(results) {
                results[ts] = result
                while (results.size > 8) { val it = results.keys.iterator(); it.next(); it.remove() }
            }
            result.get(CaptureResult.SENSOR_NEUTRAL_COLOR_POINT)?.let { n ->
                if (n.size >= 3) st.neutral = doubleArrayOf(n[0].toDouble(), n[1].toDouble(), n[2].toDouble())
            }
            if (usingRaw) gl.setShade(result.get(CaptureResult.STATISTICS_LENS_SHADING_CORRECTION_MAP))
            result.get(CaptureResult.SENSOR_SENSITIVITY)?.let { st.liveIso = it }
            result.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { st.liveExp = it }
        }
    }

    // ------------------------------------------------------------ chup anh
    private fun onRaw(rd: ImageReader) {
        val img = try { rd.acquireLatestImage() } catch (e: Exception) { null } ?: return
        if (capturePending.compareAndSet(true, false)) handleCapture(img, 0) else gl.submitRaw(img)
    }

    private fun handleCapture(img: Image, tries: Int) {
        val res = synchronized(results) { results[img.timestamp] }
        if (res == null && tries < 20) { h.postDelayed({ handleCapture(img, tries + 1) }, 25); return }
        val info = rawInfo; val c = chars
        if (info == null || c == null) { img.close(); return }
        val result = res ?: lastResult
        val base = "PROCAM_" + Saver.stamp()
        val wantDng = st.saveDng && result != null
        val wantProc = st.saveProc; val fmt = st.outFmt
        gl.stillRaw(img, result, wantProc) { bmp ->
            Saver.exec.execute {
                try {
                    if (wantDng) {
                        val uri = Saver.newImage(ctx, "$base.dng", "image/x-adobe-dng")
                        if (uri != null) {
                            val dng = DngCreator(c, result!!)
                            val o = when (info.orient) { 90 -> 6; 180 -> 3; 270 -> 8; else -> 1 }
                            dng.setOrientation(o)
                            ctx.contentResolver.openOutputStream(uri)?.use { os -> dng.writeImage(os, img) }
                            dng.close(); Saver.finish(ctx, uri)
                        }
                    }
                } catch (e: Exception) { st.message = "DNG: ${e.message}" }
                img.close()
                try { if (bmp != null) Saver.saveBitmap(ctx, bmp, base, fmt) } catch (e: Exception) { st.message = "Lưu: ${e.message}" }
                bmp?.recycle()
                st.message = "Đã lưu $base"
            }
        }
    }

    fun capture() {
        if (st.mode != Mode.PHOTO) return
        if (usingRaw) { capturePending.set(true); st.message = "Đang chụp…" }
        else {
            val base = "PROCAM_" + Saver.stamp(); val fmt = st.outFmt
            gl.stillFromPreview { bmp -> Saver.exec.execute { if (bmp != null) { Saver.saveBitmap(ctx, bmp, base, fmt); bmp.recycle(); st.message = "Đã lưu $base (không RAW)" } } }
        }
    }

    // ------------------------------------------------------------ quay video
    fun toggleRecord() { h.post { if (recorder == null) startRecordInternal() else stopRecordInternal() } }

    private fun startRecordInternal() {
        if (st.mode != Mode.VIDEO || usingRaw) { st.message = "Chuyển sang chế độ VIDEO"; return }
        try {
            val orient = chars?.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            val rot = if (st.videoPortrait && (orient == 90 || orient == 270)) orient else 0
            val swap = rot == 90 || rot == 270
            val ew = if (swap) oesSize.height else oesSize.width; val eh = if (swap) oesSize.width else oesSize.height
            val (uri, pfd) = Saver.newVideo(ctx, "PROCAM_" + Saver.stamp() + ".mp4") ?: run { st.message = "Không tạo được file"; return }
            val audioOk = st.audio && ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val bitrate = if (oesSize.height >= 2000) 80_000_000 else 35_000_000
            val rec = VideoRecorder(ew and 1.inv(), eh and 1.inv(), st.fps, bitrate, st.hevc, audioOk, pfd)
            rec.prepare()
            gl.startRecording(rec, rot)
            rec.start()
            recorder = rec; recUri = uri; st.recording = true
        } catch (e: Exception) { st.message = "Quay: ${e.message}"; recorder = null }
    }

    private fun stopRecordInternal() {
        val r = recorder ?: return; val uri = recUri
        recorder = null; st.recording = false
        gl.stopRecording { Saver.exec.execute { r.stop(); Saver.finish(ctx, uri); st.message = "Đã lưu video" } }
    }

    // ------------------------------------------------------------ WB tu mau xam o giua
    fun wbFromCenter() {
        if (!usingRaw) { st.message = "WB tâm chỉ dùng ở chế độ ảnh RAW"; return }
        Thread {
            val m = gl.measureCenter()
            fun lin(v: Float) = if (v <= 0.04045f) v / 12.92f else Math.pow(((v + 0.055f) / 1.055f).toDouble(), 2.4).toFloat()
            val r = lin(m[0]).coerceAtLeast(0.002f); val g = lin(m[1]).coerceAtLeast(0.002f); val b = lin(m[2]).coerceAtLeast(0.002f)
            val g0 = gl.currentGains()
            st.wbCustom = doubleArrayOf(g0[0] * g / r, g0[1], g0[2] * g / b)
            st.wbAuto = false
        }.start()
    }
}
