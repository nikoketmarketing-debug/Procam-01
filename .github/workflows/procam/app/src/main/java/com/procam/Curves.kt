package com.procam

import androidx.compose.ui.geometry.Offset
import kotlin.math.max
import kotlin.math.roundToInt

object Curves {
    /** Noi suy PCHIP (don dieu) -> bang 256 gia tri */
    fun eval(p: List<Offset>): FloatArray {
        val pts = p.sortedBy { it.x }
        val n = pts.size
        if (n < 2) return FloatArray(256) { it / 255f }
        val x = FloatArray(n) { pts[it].x }; val y = FloatArray(n) { pts[it].y }
        val h = FloatArray(n - 1) { max(x[it + 1] - x[it], 1e-5f) }
        val d = FloatArray(n - 1) { (y[it + 1] - y[it]) / h[it] }
        val m = FloatArray(n)
        if (n == 2) { m[0] = d[0]; m[1] = d[0] } else {
            for (i in 1 until n - 1) {
                m[i] = if (d[i - 1] * d[i] <= 0f) 0f else {
                    val w1 = 2 * h[i] + h[i - 1]; val w2 = h[i] + 2 * h[i - 1]
                    (w1 + w2) / (w1 / d[i - 1] + w2 / d[i])
                }
            }
            m[0] = d[0]; m[n - 1] = d[n - 2]
        }
        return FloatArray(256) { i ->
            val t = i / 255f
            if (t <= x[0]) y[0] else if (t >= x[n - 1]) y[n - 1] else {
                var k = 0
                while (k < n - 2 && t > x[k + 1]) k++
                val hh = h[k]; val s = (t - x[k]) / hh
                val s2 = s * s; val s3 = s2 * s
                val v = (2 * s3 - 3 * s2 + 1) * y[k] + (s3 - 2 * s2 + s) * hh * m[k] +
                        (-2 * s3 + 3 * s2) * y[k + 1] + (s3 - s2) * hh * m[k + 1]
                v.coerceIn(0f, 1f)
            }
        }
    }

    fun identityTable() = ByteArray(256 * 4) { idx -> if (idx % 4 == 3) -1 else (idx / 4).toByte() }

    /** curves[0]=master, 1..3 = R,G,B. Tra ve RGBA8 256x1 */
    fun table(curves: List<List<Offset>>): ByteArray {
        val master = eval(curves[0])
        val ch = Array(3) { eval(curves[it + 1]) }
        val out = ByteArray(256 * 4)
        for (i in 0 until 256) {
            val v = (master[i] * 255f).roundToInt().coerceIn(0, 255)
            for (c in 0..2) out[i * 4 + c] = (ch[c][v] * 255f).roundToInt().coerceIn(0, 255).toByte()
            out[i * 4 + 3] = -1
        }
        return out
    }
}
