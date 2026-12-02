package com.procam

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import kotlin.math.*

class MainActivity : ComponentActivity() {
    private lateinit var st: CamState
    private lateinit var gl: GlRenderer
    private lateinit var cc: CameraController
    private var asked = false
    private val perms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (it[Manifest.permission.CAMERA] == true) cc.open() else st.message = "Cần quyền Camera"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        st = CamState(); gl = GlRenderer(st); cc = CameraController(this, st, gl)
        cc.listLenses()
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { ProCamUi(st, gl, cc) } }
    }

    override fun onResume() {
        super.onResume()
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) cc.open()
        else if (!asked) { asked = true; perms.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)) }
    }

    override fun onPause() { cc.close(); super.onPause() }
}

// =================================================================== UI
private val Accent = Color(0xFFFFC107)

@Composable
fun Chip(text: String, on: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.padding(2.dp).clip(RoundedCornerShape(14.dp))
            .background(if (on) Accent else Color(0x66000000)).clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) { Text(text, color = if (on) Color.Black else Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium) }
}

@Composable
fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, text: String, onChange: (Float) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Color.White, fontSize = 12.sp, modifier = Modifier.width(64.dp))
        Slider(value.coerceIn(range.start, range.endInclusive), onChange, valueRange = range, modifier = Modifier.weight(1f))
        Text(text, color = Accent, fontSize = 12.sp, modifier = Modifier.width(66.dp))
    }
}

private fun shutterText(ns: Long) = if (ns >= 500_000_000L) String.format("%.1fs", ns / 1e9) else "1/${(1e9 / ns).roundToInt()}"

@Composable
fun ProCamUi(st: CamState, gl: GlRenderer, cc: CameraController) {
    val ctx = LocalContext.current
    var sel by remember { mutableStateOf("") }      // thong so dang chinh
    var panel by remember { mutableStateOf("") }    // LUT | CURVE | FILM | SET
    val pickLut = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val l = Luts.loadCube(ctx.contentResolver, uri)
            if (l != null) st.setLut(l) else st.message = "Không đọc được file .cube"
        }
    }
    LaunchedEffect(st.message) { if (st.message.isNotEmpty()) { delay(3500); st.message = "" } }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = { c ->
            SurfaceView(c).apply {
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(h: SurfaceHolder) { gl.setWindow(h.surface) }
                    override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) { gl.resize(w, hh) }
                    override fun surfaceDestroyed(h: SurfaceHolder) { gl.clearWindow() }
                })
            }
        }, modifier = Modifier.fillMaxSize())

        if (st.grid) Canvas(Modifier.fillMaxSize()) {
            val c = Color(0x44FFFFFF)
            for (i in 1..2) { drawLine(c, Offset(size.width * i / 3, 0f), Offset(size.width * i / 3, size.height)); drawLine(c, Offset(0f, size.height * i / 3), Offset(size.width, size.height * i / 3)) }
        }

        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            // ---- thanh tren
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Chip("ẢNH", st.mode == Mode.PHOTO) { if (st.mode != Mode.PHOTO) { st.mode = Mode.PHOTO; cc.open() } }
                Chip("VIDEO", st.mode == Mode.VIDEO) { if (st.mode != Mode.VIDEO) { st.mode = Mode.VIDEO; cc.open() } }
                Spacer(Modifier.weight(1f))
                Text(
                    "${st.info}  ISO ${st.liveIso}  ${if (st.liveExp > 0) shutterText(st.liveExp) else ""}  ${st.estK.roundToInt()}K",
                    color = Color.White, fontSize = 11.sp
                )
            }
            if (st.lenses.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp)) {
                st.lenses.forEach { l -> Chip(l.label, st.lensId == l.id) { st.lensId = l.id; cc.open() } }
            }
            if (st.message.isNotEmpty()) Text(st.message, color = Accent, fontSize = 13.sp, modifier = Modifier.padding(8.dp))
            Row(Modifier.weight(1f).padding(6.dp)) {
                val bmp = st.scopeBmp
                if (st.scope != ScopeType.OFF && bmp != null)
                    Image(bmp.asImageBitmap(), null, Modifier.width(150.dp).clip(RoundedCornerShape(6.dp)))
            }

            // ---- bang chinh thong so
            Column(Modifier.fillMaxWidth().background(Color(0xAA000000)).padding(horizontal = 8.dp)) {
                when (sel) {
                    "ISO" -> {
                        val lo = ln(st.isoMin.toFloat()); val hi = ln(st.isoMax.toFloat())
                        LabeledSlider("ISO", ln(st.iso.toFloat()), lo..hi, st.iso.toString()) { st.iso = exp(it).roundToInt().coerceIn(st.isoMin, st.isoMax); cc.apply() }
                    }
                    "SS" -> {
                        val lo = ln(st.expMin.toFloat()); val hi = ln(st.expMax.toFloat())
                        LabeledSlider("Màn trập", ln(st.shutterNs.toFloat()), lo..hi, shutterText(st.shutterNs)) { st.shutterNs = exp(it).toLong().coerceIn(st.expMin, st.expMax); cc.apply() }
                    }
                    "EV" -> LabeledSlider("EV", st.ev, -3f..3f, String.format("%+.1f", st.ev)) { st.ev = it; if (st.autoExp) cc.apply() }
                    "AF" -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Chip("AF tự động", st.autoFocus) { st.autoFocus = !st.autoFocus; cc.apply() }
                            Chip("Focus peaking", st.peaking) { st.peaking = !st.peaking }
                        }
                        if (!st.autoFocus) LabeledSlider("Focus", st.focus, 0f..1f, if (st.focus < 0.01f) "∞" else String.format("%.2fm", 1f / (st.focus * st.minFocus + 0.001f))) { st.focus = it; cc.apply() }
                    }
                    "WB" -> {
                        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                            Chip("Auto", st.wbAuto && st.wbCustom == null) { st.wbAuto = true; st.wbCustom = null; cc.apply() }
                            Chip("Tâm (thẻ xám)") { cc.wbFromCenter() }
                            listOf("☀ 5500" to 5500f, "☁ 6500" to 6500f, "💡 3200" to 3200f, "Huỳnh quang 4300" to 4300f, "Bóng râm 7500" to 7500f).forEach { (n, k) ->
                                Chip(n) { st.wbAuto = false; st.wbCustom = null; st.wbK = k; cc.apply() }
                            }
                        }
                        LabeledSlider("Kelvin", st.estK.coerceIn(2000f, 10000f), 2000f..10000f, "${st.estK.roundToInt()}K") { st.wbAuto = false; st.wbCustom = null; st.wbK = it; st.estK = it; cc.apply() }
                        LabeledSlider("Tint", st.wbTint, -50f..50f, String.format("%+.0f", st.wbTint)) { st.wbTint = it }
                    }
                    "LOG" -> {
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            LOG_NAMES.forEachIndexed { i, n -> Chip(n, st.logMode == i) { st.logMode = i } }
                        }
                        Row { Chip("Ghi kèm LUT/film (burn-in)", st.burnLut) { st.burnLut = !st.burnLut } }
                    }
                    "SCOPE" -> Row(Modifier.horizontalScroll(rememberScrollState())) {
                        ScopeType.values().forEach { s -> Chip(when (s) { ScopeType.OFF -> "Tắt"; ScopeType.HIST -> "Histogram"; ScopeType.WAVE -> "Waveform"; ScopeType.PARADE -> "RGB Parade"; ScopeType.VECTOR -> "Vectorscope" }, st.scope == s) { st.scope = s } }
                        Chip("Zebra", st.zebra) { st.zebra = !st.zebra }
                        Chip("False color", st.falseColor) { st.falseColor = !st.falseColor }
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    Chip(if (st.autoExp) "AE" else "M", st.autoExp) { st.autoExp = !st.autoExp; cc.apply() }
                    Chip("ISO", sel == "ISO") { sel = if (sel == "ISO") "" else "ISO" }
                    Chip("S", sel == "SS") { sel = if (sel == "SS") "" else "SS" }
                    Chip("EV", sel == "EV") { sel = if (sel == "EV") "" else "EV" }
                    Chip("AF", sel == "AF") { sel = if (sel == "AF") "" else "AF" }
                    Chip("WB", sel == "WB") { sel = if (sel == "WB") "" else "WB" }
                    Chip("LUT: ${st.lutName}", st.lutOn) { panel = "LUT" }
                    Chip("Curve") { panel = "CURVE" }
                    Chip("Film") { panel = "FILM" }
                    if (st.mode == Mode.VIDEO) Chip("Log: ${LOG_NAMES[st.logMode]}", sel == "LOG") { sel = if (sel == "LOG") "" else "LOG" }
                    Chip("Scope", sel == "SCOPE") { sel = if (sel == "SCOPE") "" else "SCOPE" }
                    Chip("⚙") { panel = "SET" }
                }
                // ---- nut chup
                Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                    val rec = st.recording
                    Box(
                        Modifier.size(72.dp).clip(CircleShape).background(Color.White).clickable {
                            if (st.mode == Mode.PHOTO) cc.capture() else cc.toggleRecord()
                        }.padding(6.dp), contentAlignment = Alignment.Center
                    ) {
                        Box(Modifier.fillMaxSize().clip(if (rec) RoundedCornerShape(10.dp) else CircleShape).background(if (st.mode == Mode.VIDEO) Color.Red else Color(0xFFEEEEEE)))
                    }
                }
            }
        }

        // ---- cac panel
        if (panel.isNotEmpty()) Surface(
            color = Color(0xF0101010), modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.7f).systemBarsPadding()
        ) {
            Column(Modifier.padding(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(when (panel) { "LUT" -> "LUT màu"; "CURVE" -> "Đường cong màu (live)"; "FILM" -> "Giả lập film"; else -> "Cài đặt" }, color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    TextButton({ panel = "" }) { Text("Đóng") }
                }
                when (panel) {
                    "LUT" -> LutPanel(st, { pickLut.launch(arrayOf("*/*")) }, { st.message = "Đã xuất ${Luts.exportAll(ctx)} LUT vào Download/ProCam_LUTs" })
                    "CURVE" -> CurvePanel(st)
                    "FILM" -> FilmPanel(st)
                    else -> SettingsPanel(st, cc)
                }
            }
        }
    }
}

@Composable
fun LutPanel(st: CamState, onImport: () -> Unit, onExport: () -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        Chip("Tắt LUT", !st.lutOn) { st.setLut(null) }
        Chip("Nạp .cube") { onImport() }
        Chip("Xuất tất cả .cube") { onExport() }
        Chip("Kèm grain/halation", st.applyFilmFx) { st.applyFilmFx = !st.applyFilmFx }
    }
    LabeledSlider("Cường độ", st.lutStrength, 0f..1f, "${(st.lutStrength * 100).roundToInt()}%") { st.lutStrength = it }
    LazyColumn {
        listOf("Film" to "Phim", "Cine" to "Cine", "Camera" to "Kiểu máy ảnh (xấp xỉ)").forEach { (cat, title) ->
            item { Text(title, color = Accent, modifier = Modifier.padding(top = 8.dp)) }
            items(Luts.library.filter { it.cat == cat }) { look ->
                Text(look.name, color = if (st.lutName == look.name) Accent else Color.White,
                    modifier = Modifier.fillMaxWidth().clickable { st.applyLook(look) }.padding(vertical = 8.dp))
            }
        }
    }
}

@Composable
fun FilmPanel(st: CamState) {
    LabeledSlider("Grain", st.grain, 0f..0.4f, String.format("%.2f", st.grain)) { st.grain = it }
    LabeledSlider("Cỡ hạt", st.grainSize, 1f..4f, String.format("%.1f", st.grainSize)) { st.grainSize = it }
    LabeledSlider("Halation", st.halation, 0f..1f, String.format("%.2f", st.halation)) { st.halation = it }
    LabeledSlider("Bloom", st.bloom, 0f..1f, String.format("%.2f", st.bloom)) { st.bloom = it }
    LabeledSlider("Vignette", st.vignette, 0f..1f, String.format("%.2f", st.vignette)) { st.vignette = it }
    LabeledSlider("Bão hòa", st.sat, 0f..2f, String.format("%.2f", st.sat)) { st.sat = it }
    Text("Chọn preset film trong mục LUT để nạp cả LUT + grain + halation.", color = Color.Gray, fontSize = 12.sp)
}

@Composable
fun CurvePanel(st: CamState) {
    var ch by remember { mutableIntStateOf(0) }
    val names = listOf("RGB", "R", "G", "B")
    val colors = listOf(Color.White, Color.Red, Color.Green, Color(0xFF4488FF))
    Row {
        names.forEachIndexed { i, n -> Chip(n, ch == i) { ch = i } }
        Chip("Reset kênh") { st.curves[ch].clear(); st.curves[ch].add(Offset(0f, 0f)); st.curves[ch].add(Offset(1f, 1f)); st.rebuildCurves() }
        Chip("Reset hết") { st.curves.forEach { it.clear(); it.add(Offset(0f, 0f)); it.add(Offset(1f, 1f)) }; st.rebuildCurves() }
    }
    Text("Chạm để thêm điểm · kéo để chỉnh · chạm đúp để xóa điểm", color = Color.Gray, fontSize = 11.sp)
    val pts = st.curves[ch]
    var drag by remember { mutableIntStateOf(-1) }
    Canvas(
        Modifier.padding(top = 8.dp).fillMaxWidth().aspectRatio(1f).background(Color(0xFF1A1A1A))
            .pointerInput(ch) {
                detectTapGestures(onDoubleTap = { o ->
                    val p = Offset(o.x / size.width, 1f - o.y / size.height)
                    val i = pts.indices.minByOrNull { (pts[it] - p).getDistance() } ?: return@detectTapGestures
                    if (i != 0 && i != pts.size - 1 && (pts[i] - p).getDistance() < 0.08f) { pts.removeAt(i); st.rebuildCurves() }
                })
            }
            .pointerInput(ch) {
                detectDragGestures(
                    onDragStart = { o ->
                        val p = Offset((o.x / size.width).coerceIn(0f, 1f), (1f - o.y / size.height).coerceIn(0f, 1f))
                        var i = pts.indices.minByOrNull { (pts[it] - p).getDistance() } ?: -1
                        if (i < 0 || (pts[i] - p).getDistance() > 0.07f) {
                            pts.add(p); pts.sortBy { it.x }; i = pts.indexOf(p)
                        }
                        drag = i
                    },
                    onDragEnd = { drag = -1 }, onDragCancel = { drag = -1 }
                ) { change, _ ->
                    val i = drag; if (i < 0 || i >= pts.size) return@detectDragGestures
                    val p = Offset((change.position.x / size.width).coerceIn(0f, 1f), (1f - change.position.y / size.height).coerceIn(0f, 1f))
                    val lo = if (i > 0) pts[i - 1].x + 0.01f else 0f; val hi = if (i < pts.size - 1) pts[i + 1].x - 0.01f else 1f
                    val x = if (i == 0) 0f else if (i == pts.size - 1) 1f else p.x.coerceIn(lo, hi)
                    pts[i] = Offset(x, p.y); st.rebuildCurves(); change.consume()
                }
            }
    ) {
        val g = Color(0x33FFFFFF)
        for (i in 1..3) { drawLine(g, Offset(size.width * i / 4, 0f), Offset(size.width * i / 4, size.height)); drawLine(g, Offset(0f, size.height * i / 4), Offset(size.width, size.height * i / 4)) }
        drawLine(Color(0x44FFFFFF), Offset(0f, size.height), Offset(size.width, 0f))
        val tbl = Curves.eval(pts.toList())
        val path = Path()
        for (i in 0 until 256) { val x = i / 255f * size.width; val y = (1f - tbl[i]) * size.height; if (i == 0) path.moveTo(x, y) else path.lineTo(x, y) }
        drawPath(path, colors[ch], style = Stroke(3f))
        pts.forEach { drawCircle(colors[ch], 9f, Offset(it.x * size.width, (1f - it.y) * size.height)) }
    }
}

@Composable
fun SettingsPanel(st: CamState, cc: CameraController) {
    LazyColumn {
        item { Column {
            Text("Ảnh", color = Accent)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                Chip("DNG (RAW)", st.saveDng) { st.saveDng = !st.saveDng }
                Chip("Ảnh đã xử lý", st.saveProc) { st.saveProc = !st.saveProc }
                OutFmt.values().forEach { f -> Chip(f.name, st.outFmt == f) { st.outFmt = f } }
            }
            Text(if (st.rawSupported) "Camera này hỗ trợ RAW." else "Camera này KHÔNG có RAW: ảnh lấy từ khung preview đã xử lý.", color = Color.Gray, fontSize = 12.sp)
            Text("Video", color = Accent, modifier = Modifier.padding(top = 10.dp))
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                Chip("1080p", st.videoH == 1080) { st.videoH = 1080; if (st.mode == Mode.VIDEO) cc.open() }
                Chip("4K", st.videoH == 2160) { st.videoH = 2160; if (st.mode == Mode.VIDEO) cc.open() }
                listOf(24, 30, 60).forEach { f -> Chip("${f}fps", st.fps == f) { st.fps = f; cc.apply() } }
                Chip("HEVC", st.hevc) { st.hevc = true }
                Chip("H.264", !st.hevc) { st.hevc = false }
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                Chip("Âm thanh", st.audio) { st.audio = !st.audio }
                Chip("Quay dọc", st.videoPortrait) { st.videoPortrait = !st.videoPortrait }
            }
            Text("Hiển thị", color = Accent, modifier = Modifier.padding(top = 10.dp))
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                Chip("Lưới 3×3", st.grid) { st.grid = !st.grid }
                Chip("Zebra", st.zebra) { st.zebra = !st.zebra }
                Chip("Peaking", st.peaking) { st.peaking = !st.peaking }
                Chip("False color", st.falseColor) { st.falseColor = !st.falseColor }
            }
        } }
    }
}
