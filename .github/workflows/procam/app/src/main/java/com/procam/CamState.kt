package com.procam

import android.graphics.Bitmap
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.geometry.Offset

enum class Mode { PHOTO, VIDEO }
enum class ScopeType { OFF, HIST, WAVE, PARADE, VECTOR }
enum class OutFmt { JPEG, PNG, WEBP, TIFF }
val LOG_NAMES = listOf("Rec.709", "S-Log3", "LogC3", "V-Log", "Flat Log")

data class LensInfo(val id: String, val label: String)

class CamState {
    // --- che do / camera
    var mode by mutableStateOf(Mode.PHOTO)
    var lenses by mutableStateOf(listOf<LensInfo>())
    var lensId by mutableStateOf("0")
    var rawSupported by mutableStateOf(false)
    var info by mutableStateOf("")
    var message by mutableStateOf("")
    var recording by mutableStateOf(false)

    // --- dinh dang anh
    var saveDng by mutableStateOf(true)
    var saveProc by mutableStateOf(true)
    var outFmt by mutableStateOf(OutFmt.JPEG)

    // --- phoi sang / lay net
    var autoExp by mutableStateOf(true)
    var iso by mutableIntStateOf(100)
    var shutterNs by mutableLongStateOf(8_000_000L)
    var ev by mutableFloatStateOf(0f)
    var autoFocus by mutableStateOf(true)
    var focus by mutableFloatStateOf(0f)
    var isoMin by mutableIntStateOf(50); var isoMax by mutableIntStateOf(3200)
    var expMin by mutableLongStateOf(100_000L); var expMax by mutableLongStateOf(1_000_000_000L)
    var evMin by mutableFloatStateOf(-3f); var evMax by mutableFloatStateOf(3f); var evStep by mutableFloatStateOf(1f / 3f)
    var minFocus by mutableFloatStateOf(10f)
    var liveIso by mutableIntStateOf(0); var liveExp by mutableLongStateOf(0L)

    // --- can bang trang
    var wbAuto by mutableStateOf(true)
    var wbK by mutableFloatStateOf(5500f)
    var wbTint by mutableFloatStateOf(0f)
    var estK by mutableFloatStateOf(5500f)
    @Volatile var wbCustom: DoubleArray? = null
    @Volatile var neutral: DoubleArray? = null

    // --- mau / duong cong
    var sat by mutableFloatStateOf(1f)
    val curves: Array<SnapshotStateList<Offset>> = Array(4) { mutableStateListOf(Offset(0f, 0f), Offset(1f, 1f)) }
    @Volatile var curveTable: ByteArray = Curves.identityTable()
    @Volatile var curveVer = 0
    fun rebuildCurves() { curveTable = Curves.table(curves.map { it.toList() }); curveVer++ }

    // --- LUT
    @Volatile var lut: LutData? = null
    @Volatile var lutVer = 0
    var lutName by mutableStateOf("Không")
    var lutOn by mutableStateOf(false)
    var lutStrength by mutableFloatStateOf(1f)
    fun setLut(l: LutData?) { lut = l; lutVer++; lutOn = l != null; lutName = l?.name ?: "Không" }

    // --- film sim
    var grain by mutableFloatStateOf(0f)
    var grainSize by mutableFloatStateOf(1.5f)
    var halation by mutableFloatStateOf(0f)
    var bloom by mutableFloatStateOf(0f)
    var vignette by mutableFloatStateOf(0f)
    var applyFilmFx by mutableStateOf(true)
    fun applyLook(l: Look) {
        setLut(Luts.build(l))
        if (applyFilmFx) { grain = l.grain; halation = l.halation; vignette = l.vignette; bloom = l.bloom }
    }

    // --- video
    var videoH by mutableIntStateOf(1080)
    var fps by mutableIntStateOf(30)
    var hevc by mutableStateOf(true)
    var audio by mutableStateOf(true)
    var logMode by mutableIntStateOf(0)
    var burnLut by mutableStateOf(false)
    var videoPortrait by mutableStateOf(true)

    // --- overlay / scope
    var zebra by mutableStateOf(false)
    var peaking by mutableStateOf(false)
    var falseColor by mutableStateOf(false)
    var grid by mutableStateOf(true)
    var scope by mutableStateOf(ScopeType.HIST)
    var scopeBmp by mutableStateOf<Bitmap?>(null)
}
