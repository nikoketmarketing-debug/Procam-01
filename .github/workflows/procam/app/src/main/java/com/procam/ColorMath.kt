package com.procam

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.params.ColorSpaceTransform
import android.util.Rational
import kotlin.math.*

object M3 {
    fun mul(a: DoubleArray, b: DoubleArray): DoubleArray {
        val r = DoubleArray(9)
        for (i in 0..2) for (j in 0..2) { var s = 0.0; for (k in 0..2) s += a[i * 3 + k] * b[k * 3 + j]; r[i * 3 + j] = s }
        return r
    }
    fun mulV(a: DoubleArray, v: DoubleArray) = DoubleArray(3) { i -> a[i * 3] * v[0] + a[i * 3 + 1] * v[1] + a[i * 3 + 2] * v[2] }
    fun inv(m: DoubleArray): DoubleArray {
        val a = m[0]; val b = m[1]; val c = m[2]; val d = m[3]; val e = m[4]; val f = m[5]; val g = m[6]; val h = m[7]; val i = m[8]
        val det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
        val s = if (abs(det) < 1e-12) 1.0 else 1.0 / det
        return doubleArrayOf(
            (e * i - f * h) * s, -(b * i - c * h) * s, (b * f - c * e) * s,
            -(d * i - f * g) * s, (a * i - c * g) * s, -(a * f - c * d) * s,
            (d * h - e * g) * s, -(a * h - b * g) * s, (a * e - b * d) * s)
    }
    fun lerp(a: DoubleArray, b: DoubleArray, w: Double) = DoubleArray(9) { a[it] * w + b[it] * (1 - w) }
    fun diag(v: DoubleArray) = doubleArrayOf(v[0], 0.0, 0.0, 0.0, v[1], 0.0, 0.0, 0.0, v[2])
    fun colMajor(m: DoubleArray) = FloatArray(9) { val c = it / 3; val r = it % 3; m[r * 3 + c].toFloat() }
    val IDENTITY = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
}

object Kelvin {
    /** xy theo nhiet do mau (xap xi Kim et al.) */
    fun xy(t0: Double): DoubleArray {
        val t = t0.coerceIn(1667.0, 25000.0)
        val x = if (t <= 4000) -0.2661239e9 / t.pow(3) - 0.2343589e6 / t.pow(2) + 0.8776956e3 / t + 0.179910
        else -3.0258469e9 / t.pow(3) + 2.1070379e6 / t.pow(2) + 0.2226347e3 / t + 0.240390
        val y = when {
            t <= 2222 -> -1.1063814 * x.pow(3) - 1.34811020 * x.pow(2) + 2.18555832 * x - 0.20219683
            t <= 4000 -> -0.9549476 * x.pow(3) - 1.37418593 * x.pow(2) + 2.09137015 * x - 0.16748867
            else -> 3.0817580 * x.pow(3) - 5.87338670 * x.pow(2) + 3.75112997 * x - 0.37001483
        }
        return doubleArrayOf(x, y)
    }
    fun xyz(k: Double): DoubleArray { val p = xy(k); return doubleArrayOf(p[0] / p[1], 1.0, (1 - p[0] - p[1]) / p[1]) }
    private val XYZ_TO_SRGB = doubleArrayOf(3.2406, -1.5372, -0.4986, -0.9689, 1.8758, 0.0415, 0.0557, -0.2040, 1.0570)
    fun linRgb(k: Double) = M3.mulV(XYZ_TO_SRGB, xyz(k))
}

class CamColor(
    private val cm1: DoubleArray, private val cm2: DoubleArray,
    private val fm1: DoubleArray?, private val fm2: DoubleArray?,
    private val k1: Double, private val k2: Double
) {
    private fun w(k: Double): Double {
        val t1 = 1 / k1; val t2 = 1 / k2
        if (abs(t1 - t2) < 1e-9) return 1.0
        return ((1 / k - t2) / (t1 - t2)).coerceIn(0.0, 1.0)
    }
    private fun cm(k: Double) = M3.lerp(cm1, cm2, w(k))
    private fun norm(n: DoubleArray) = doubleArrayOf(n[0] / n[1], 1.0, n[2] / n[1])
    private fun neutral(k: Double) = norm(M3.mulV(cm(k), Kelvin.xyz(k)))

    /** @return (gain R,G,B ; ma tran camera->sRGB tuyen tinh, hang-chinh) */
    fun wb(k: Double): Pair<DoubleArray, DoubleArray> {
        val n = neutral(k)
        val gains = doubleArrayOf(1 / n[0], 1.0, 1 / n[2])
        val fm = if (fm1 != null && fm2 != null) M3.lerp(fm1, fm2, w(k)) else M3.mul(M3.inv(cm(k)), M3.diag(n))
        return gains to M3.mul(XYZ_D50_TO_SRGB, fm)
    }

    fun estimateK(obs: DoubleArray): Double {
        val o = norm(obs)
        var best = 5500.0; var be = Double.MAX_VALUE
        var k = 2000.0
        while (k <= 12000.0) {
            val n = neutral(k)
            val e = (n[0] - o[0]).pow(2) + (n[2] - o[2]).pow(2)
            if (e < be) { be = e; best = k }
            k += 50.0
        }
        return best
    }

    companion object {
        private val XYZ_D50_TO_SRGB = doubleArrayOf(
            3.1338561, -1.6168667, -0.4906146,
            -0.9787684, 1.9161415, 0.0334540,
            0.0719453, -0.2289914, 1.4052427)

        private fun tf(t: ColorSpaceTransform): DoubleArray {
            val a = Array(9) { Rational(0, 1) }
            t.copyElements(a, 0)
            return DoubleArray(9) { a[it].toDouble() }
        }
        private fun illumK(code: Int) = when (code) {
            17 -> 2856.0; 18 -> 4874.0; 19 -> 6774.0; 20 -> 5500.0; 21 -> 6504.0; 22 -> 7500.0
            23 -> 5003.0; 24 -> 3200.0; 14 -> 4200.0; 15 -> 3500.0; 12 -> 6430.0; 13 -> 5000.0
            else -> 6504.0
        }

        fun from(c: CameraCharacteristics): CamColor? {
            val t1 = c.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1) ?: return null
            val t2 = c.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2) ?: t1
            val i1: Int = c.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1) ?: 21
            val i2: Int = c.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2)?.toInt() ?: i1
            val f1 = c.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX1)
            val f2 = c.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX2) ?: f1
            return CamColor(tf(t1), tf(t2), f1?.let { tf(it) }, f2?.let { tf(it) }, illumK(i1), illumK(i2))
        }
    }
}
