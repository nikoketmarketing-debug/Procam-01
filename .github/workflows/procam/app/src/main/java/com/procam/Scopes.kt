package com.procam

import android.graphics.Bitmap
import kotlin.math.*

object Scopes {
    const val SW = 192
    const val SH = 108
    private const val BG = 0xCC101010.toInt()

    private fun add(out: IntArray, i: Int, mask: Int) { out[i] = 0xFF000000.toInt() or (out[i] and 0xFFFFFF) or mask }

    /** px: RGBA, hang duoi truoc (glReadPixels) */
    fun render(t: ScopeType, px: ByteArray, w: Int, h: Int): Bitmap {
        val out = IntArray(SW * SH) { BG }
        fun r(i: Int) = px[i].toInt() and 0xFF
        when (t) {
            ScopeType.HIST -> {
                val cnt = Array(3) { IntArray(SW) }
                for (i in 0 until w * h) for (c in 0..2) cnt[c][r(i * 4 + c) * (SW - 1) / 255]++
                var mx = 1
                for (c in 0..2) for (x in 2 until SW - 2) mx = max(mx, cnt[c][x])
                val masks = intArrayOf(0xD00000, 0x00D000, 0x0000D0)
                for (c in 0..2) for (x in 0 until SW) {
                    val hh = min(SH - 1, cnt[c][x] * (SH - 1) / mx)
                    for (k in 0..hh) add(out, (SH - 1 - k) * SW + x, masks[c])
                }
            }
            ScopeType.WAVE -> {
                val cnt = IntArray(SW * SH)
                for (y in 0 until h) for (x in 0 until w) {
                    val i = (y * w + x) * 4
                    val l = (0.2126f * r(i) + 0.7152f * r(i + 1) + 0.0722f * r(i + 2)) / 255f
                    cnt[(SH - 1 - (l * (SH - 1)).toInt()) * SW + x * SW / w]++
                }
                for (i in cnt.indices) if (cnt[i] > 0) { val v = min(255, 40 + cnt[i] * 40); out[i] = 0xFF000000.toInt() or ((v / 2) shl 16) or (v shl 8) or (v / 2) }
            }
            ScopeType.PARADE -> {
                val pw = SW / 3; val cnt = IntArray(SW * SH)
                for (y in 0 until h) for (x in 0 until w) for (c in 0..2) {
                    val v = r((y * w + x) * 4 + c)
                    cnt[(SH - 1 - v * (SH - 1) / 255) * SW + c * pw + x * pw / w]++
                }
                for (i in cnt.indices) if (cnt[i] > 0) {
                    val v = min(255, 50 + cnt[i] * 50); val c = (i % SW) / pw
                    out[i] = 0xFF000000.toInt() or when (c) { 0 -> v shl 16; 1 -> v shl 8; else -> v }
                }
            }
            ScopeType.VECTOR -> {
                val cx = SW / 2; val cy = SH / 2; val rad = SH / 2 - 2
                val cnt = IntArray(SW * SH)
                for (i in 0 until w * h) {
                    val rr = r(i * 4) / 255f; val gg = r(i * 4 + 1) / 255f; val bb = r(i * 4 + 2) / 255f
                    val y = 0.2126f * rr + 0.7152f * gg + 0.0722f * bb
                    val cb = (bb - y) / 1.8556f; val cr = (rr - y) / 1.5748f
                    val px2 = (cx + cb * 2f * rad * 0.95f).roundToInt(); val py = (cy - cr * 2f * rad * 0.95f).roundToInt()
                    if (px2 in 0 until SW && py in 0 until SH) cnt[py * SW + px2]++
                }
                for (a in 0 until 120) { val ang = a * 2 * PI / 120; val x = (cx + cos(ang) * rad).roundToInt(); val y = (cy + sin(ang) * rad).roundToInt(); if (x in 0 until SW && y in 0 until SH) out[y * SW + x] = 0xFF606060.toInt() }
                for (k in 0..rad) { // duong da (skin tone) ~ 123 do
                    val ang = Math.toRadians(123.0); val x = (cx + cos(ang) * k).roundToInt(); val y = (cy - sin(ang) * k).roundToInt()
                    if (x in 0 until SW && y in 0 until SH) out[y * SW + x] = 0xFF806040.toInt()
                }
                for (i in cnt.indices) if (cnt[i] > 0) { val v = min(255, 80 + cnt[i] * 60); out[i] = 0xFF000000.toInt() or (v shl 16) or (v shl 8) or v }
            }
            else -> {}
        }
        val bmp = Bitmap.createBitmap(SW, SH, Bitmap.Config.ARGB_8888)
        bmp.setPixels(out, 0, SW, 0, 0, SW, SH)
        return bmp
    }
}
