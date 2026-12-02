package com.procam

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.util.Locale
import kotlin.math.pow

class LutData(val name: String, val size: Int, val data: FloatArray)

/** Mo ta mot "look" bang tham so; tu do sinh LUT 3D (khong sao chep LUT cua hang nao). */
class Look(
    val name: String, val cat: String,
    val contrast: Float = 1f, val sat: Float = 1f,
    val shadow: FloatArray = floatArrayOf(0f, 0f, 0f), val high: FloatArray = floatArrayOf(0f, 0f, 0f),
    val gain: FloatArray = floatArrayOf(1f, 1f, 1f), val gamma: Float = 1f, val fade: Float = 0f,
    val bw: Boolean = false, val grain: Float = 0f, val halation: Float = 0f,
    val bloom: Float = 0f, val vignette: Float = 0f
)

object Luts {
    private fun sm(x: Float) = x * x * (3 - 2 * x)

    fun Look.tone(r: Float, g: Float, b: Float): FloatArray {
        val c = floatArrayOf(r, g, b)
        for (i in 0..2) {
            var v = c[i].coerceIn(0f, 1f).pow(1f / gamma)
            v = if (contrast >= 1f) { val t = ((contrast - 1f) * 2f).coerceIn(0f, 1f); v + (sm(v) - v) * t }
            else 0.5f + (v - 0.5f) * contrast
            c[i] = v
        }
        var l = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]
        for (i in 0..2) c[i] = l + (c[i] - l) * sat
        l = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]
        val ws = (1 - l) * (1 - l); val wh = l * l
        for (i in 0..2) {
            c[i] = (c[i] + shadow[i] * ws + high[i] * wh) * gain[i]
            c[i] = fade + c[i] * (1 - fade)
        }
        if (bw) { val y = 0.30f * c[0] + 0.59f * c[1] + 0.11f * c[2]; c[0] = y; c[1] = y; c[2] = y }
        for (i in 0..2) c[i] = c[i].coerceIn(0f, 1f)
        return c
    }

    private val cache = HashMap<String, LutData>()
    fun build(look: Look, n: Int = 33): LutData = cache.getOrPut(look.name) {
        val d = FloatArray(n * n * n * 3); var i = 0
        for (b in 0 until n) for (g in 0 until n) for (r in 0 until n) {
            val o = look.tone(r / (n - 1f), g / (n - 1f), b / (n - 1f))
            d[i++] = o[0]; d[i++] = o[1]; d[i++] = o[2]
        }
        LutData(look.name, n, d)
    }

    private fun f(vararg v: Float) = v

    val library: List<Look> = listOf(
        // ---- Phim (xap xi dac tinh, khong phai LUT chinh hang)
        Look("Portra 400-like", "Film", contrast = 0.95f, sat = 0.92f, shadow = f(0f, 0.008f, 0.014f), high = f(0.025f, 0.012f, -0.012f), fade = 0.02f, grain = 0.05f, halation = 0.12f, vignette = 0.12f),
        Look("Gold 200-like", "Film", contrast = 1.1f, sat = 1.15f, high = f(0.03f, 0.015f, -0.03f), gain = f(1.04f, 1.0f, 0.9f), fade = 0.015f, grain = 0.07f, halation = 0.15f, vignette = 0.15f),
        Look("Ektar 100-like", "Film", contrast = 1.25f, sat = 1.35f, gain = f(1.02f, 1f, 0.98f), grain = 0.03f, vignette = 0.08f),
        Look("Velvia 50-like", "Film", contrast = 1.35f, sat = 1.55f, shadow = f(0.01f, -0.01f, 0.02f), gamma = 0.95f, grain = 0.03f, vignette = 0.1f),
        Look("Provia 100-like", "Film", contrast = 1.15f, sat = 1.1f, grain = 0.03f),
        Look("Superia 400-like", "Film", contrast = 1.1f, sat = 1.12f, shadow = f(-0.005f, 0.02f, 0.01f), high = f(0.0f, 0.01f, -0.015f), fade = 0.025f, grain = 0.09f, halation = 0.1f, vignette = 0.15f),
        Look("Tri-X 400-like", "Film", contrast = 1.4f, bw = true, fade = 0.015f, grain = 0.14f, vignette = 0.2f),
        Look("HP5 400-like", "Film", contrast = 1.15f, bw = true, fade = 0.02f, grain = 0.1f, vignette = 0.12f),
        Look("CineStill 800T-like", "Film", contrast = 1.05f, sat = 1.05f, shadow = f(-0.015f, 0.01f, 0.04f), high = f(0.03f, 0.0f, -0.02f), grain = 0.08f, halation = 0.6f, bloom = 0.15f, vignette = 0.1f),
        // ---- Cine
        Look("Teal & Orange", "Cine", contrast = 1.15f, sat = 1.1f, shadow = f(-0.03f, 0.015f, 0.04f), high = f(0.05f, 0.015f, -0.04f)),
        Look("Bleach Bypass", "Cine", contrast = 1.45f, sat = 0.5f, gamma = 1.05f, grain = 0.06f),
        Look("Day for Night", "Cine", contrast = 1.1f, sat = 0.7f, shadow = f(-0.02f, 0f, 0.05f), gain = f(0.8f, 0.9f, 1.15f), gamma = 0.8f),
        Look("Matrix Green", "Cine", contrast = 1.2f, sat = 0.9f, shadow = f(-0.03f, 0.04f, -0.03f), gain = f(0.9f, 1.05f, 0.9f)),
        Look("Warm Vintage", "Cine", contrast = 0.95f, sat = 0.9f, high = f(0.04f, 0.02f, -0.04f), gain = f(1.05f, 1f, 0.9f), fade = 0.05f, grain = 0.05f, vignette = 0.2f),
        Look("Cool Steel", "Cine", contrast = 1.15f, sat = 0.8f, shadow = f(-0.02f, 0f, 0.03f), gain = f(0.95f, 1f, 1.08f)),
        Look("Noir", "Cine", contrast = 1.5f, bw = true, gamma = 1.1f, grain = 0.08f, vignette = 0.3f),
        Look("Flat Cine (de grade)", "Cine", contrast = 0.8f, sat = 0.85f, fade = 0.06f),
        // ---- Kieu may anh (xap xi bang ma tran/curve, khong phai LUT cua hang)
        Look("Sony-like", "Camera", contrast = 1.05f, sat = 1.05f, high = f(0.005f, 0.003f, 0f), gain = f(1.0f, 1.0f, 1.01f)),
        Look("Canon-like", "Camera", contrast = 1.0f, sat = 1.05f, high = f(0.012f, 0.006f, -0.006f), gain = f(1.03f, 1.0f, 0.97f)),
        Look("Fuji Classic-like", "Camera", contrast = 1.18f, sat = 0.82f, shadow = f(-0.012f, 0.012f, 0.012f), high = f(0.012f, 0.004f, -0.016f), fade = 0.02f),
        Look("Leica-like", "Camera", contrast = 1.25f, sat = 0.9f, shadow = f(-0.01f, -0.005f, 0.0f), gamma = 1.05f),
        Look("Hasselblad-like", "Camera", contrast = 1.05f, sat = 0.95f, high = f(0.01f, 0.006f, 0f)),
        Look("Nikon-like", "Camera", contrast = 1.1f, sat = 1.1f, high = f(0.02f, 0.012f, -0.012f), gain = f(1.02f, 1.01f, 0.98f)),
    )

    // ---------- .cube ----------
    fun parseCube(name: String, text: String): LutData? {
        var n = 0; val vals = ArrayList<Float>()
        var dmin = 0f; var dmax = 1f
        for (raw in text.lineSequence()) {
            val l = raw.trim()
            if (l.isEmpty() || l.startsWith("#")) continue
            val p = l.split(Regex("\\s+"))
            when {
                p[0] == "LUT_3D_SIZE" -> n = p[1].toInt()
                p[0] == "DOMAIN_MIN" -> dmin = p[1].toFloat()
                p[0] == "DOMAIN_MAX" -> dmax = p[1].toFloat()
                p[0][0].isDigit() || p[0][0] == '-' || p[0][0] == '.' -> if (p.size >= 3) {
                    vals.add(p[0].toFloat()); vals.add(p[1].toFloat()); vals.add(p[2].toFloat())
                }
            }
        }
        if (n < 2 || vals.size != n * n * n * 3) return null
        val sc = 1f / (dmax - dmin)
        return LutData(name, n, FloatArray(vals.size) { ((vals[it] - dmin) * sc).coerceIn(0f, 1f) })
    }

    fun loadCube(cr: ContentResolver, uri: Uri): LutData? = try {
        val text = cr.openInputStream(uri)!!.bufferedReader().use { it.readText() }
        var nm = uri.lastPathSegment ?: "LUT"
        nm = nm.substringAfterLast('/').removeSuffix(".cube")
        parseCube(nm, text)
    } catch (e: Exception) { null }

    fun toCube(l: LutData): String {
        val sb = StringBuilder("TITLE \"${l.name}\"\nLUT_3D_SIZE ${l.size}\nDOMAIN_MIN 0 0 0\nDOMAIN_MAX 1 1 1\n")
        var i = 0
        while (i < l.data.size) {
            sb.append(String.format(Locale.US, "%.6f %.6f %.6f\n", l.data[i], l.data[i + 1], l.data[i + 2])); i += 3
        }
        return sb.toString()
    }

    /** Xuat tat ca LUT ra Download/ProCam_LUTs de dung trong DaVinci/Premiere... */
    fun exportAll(ctx: Context): Int {
        var n = 0
        for (look in library) {
            val v = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, look.name.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".cube")
                put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/ProCam_LUTs")
            }
            val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: continue
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(toCube(build(look)).toByteArray()) }
            n++
        }
        return n
    }
}
