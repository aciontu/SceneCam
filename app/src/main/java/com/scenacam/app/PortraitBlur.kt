package com.scenacam.app

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Estomparea fundalului făcută de aplicație, pentru telefoanele care nu oferă Bokeh aplicațiilor terțe.
 *
 * Lucrează pe o copie micșorată a fotografiei și pe masca persoanei (0 = fundal, 1 = persoană):
 * 1. aliniază marginile măștii la marginile reale din imagine (filtru ghidat);
 * 2. estompează doar fundalul, cu un disc, ca un obiectiv luminos. Culorile persoanei nu intră în
 *    calcul, deci nu apare un halou în jurul ei;
 * 3. la rezoluția întreagă păstrează persoana neatinsă și pune fundalul estompat în rest.
 *
 * Nu depinde de Android, deci poate fi testat pe orice calculator.
 */
class PortraitBlur(
    private val w: Int,
    private val h: Int,
    /** Pixelii ARGB ai copiei micșorate. */
    small: IntArray,
    mask: FloatArray
) {

    /** Cât din imagine ocupă persoana (0..1). */
    val coverage: Float

    private val alpha: FloatArray
    private val blurred: IntArray

    init {
        val n = w * h
        require(small.size >= n && mask.size >= n)
        var sum = 0.0
        for (i in 0 until n) sum += mask[i]
        coverage = (sum / n).toFloat()

        val longSide = max(w, h)
        alpha = refine(small, mask, max(2, longSide / 128))
        blurred = lensBlur(small, max(2, (longSide * BLUR_RADIUS).roundToInt()))
    }

    /**
     * Compune rândurile [y] … [y]+[rows] ale fotografiei întregi ([fullW] x [fullH]), direct în [px].
     */
    fun composeRows(px: IntArray, fullW: Int, fullH: Int, y: Int, rows: Int) {
        val sx = w.toFloat() / fullW
        val sy = h.toFloat() / fullH
        for (r in 0 until rows) {
            val fy = ((y + r + 0.5f) * sy - 0.5f).coerceIn(0f, (h - 1).toFloat())
            val y0 = fy.toInt()
            val y1 = min(h - 1, y0 + 1)
            val wy = ((fy - y0) * 256f).toInt()
            val row0 = y0 * w
            val row1 = y1 * w
            var o = r * fullW
            for (x in 0 until fullW) {
                val fx = ((x + 0.5f) * sx - 0.5f).coerceIn(0f, (w - 1).toFloat())
                val x0 = fx.toInt()
                val x1 = min(w - 1, x0 + 1)
                val wx = ((fx - x0) * 256f).toInt()
                val w00 = (256 - wx) * (256 - wy)
                val w10 = wx * (256 - wy)
                val w01 = (256 - wx) * wy
                val w11 = wx * wy
                val a = (alpha[row0 + x0] * w00 + alpha[row0 + x1] * w10 +
                    alpha[row1 + x0] * w01 + alpha[row1 + x1] * w11) / 65536f
                if (a < 0.996f) {
                    val c00 = blurred[row0 + x0]
                    val c10 = blurred[row0 + x1]
                    val c01 = blurred[row1 + x0]
                    val c11 = blurred[row1 + x1]
                    val p = px[o]
                    val k = (a * 256f).toInt()
                    val red = mix((p shr 16) and 255, lerp(c00, c10, c01, c11, 16, w00, w10, w01, w11), k)
                    val green = mix((p shr 8) and 255, lerp(c00, c10, c01, c11, 8, w00, w10, w01, w11), k)
                    val blue = mix(p and 255, lerp(c00, c10, c01, c11, 0, w00, w10, w01, w11), k)
                    px[o] = (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
                }
                o++
            }
        }
    }

    private fun mix(sharp: Int, blur: Int, k: Int): Int = (sharp * k + blur * (256 - k) + 128) shr 8

    private fun lerp(
        a: Int, b: Int, c: Int, d: Int, shift: Int, wa: Int, wb: Int, wc: Int, wd: Int
    ): Int = (((a shr shift) and 255) * wa + ((b shr shift) and 255) * wb +
        ((c shr shift) and 255) * wc + ((d shr shift) and 255) * wd + 32768) shr 16

    // ------------------------------------------------------------------ masca

    /** Filtru ghidat: masca urmează marginile din luminanța imaginii (păr, umeri). */
    private fun refine(small: IntArray, mask: FloatArray, radius: Int): FloatArray {
        val n = w * h
        val guide = FloatArray(n)
        for (i in 0 until n) {
            val p = small[i]
            guide[i] = (((p shr 16) and 255) * 0.299f + ((p shr 8) and 255) * 0.587f + (p and 255) * 0.114f) / 255f
        }
        val meanI = boxMean(guide, radius)
        val meanP = boxMean(mask, radius)
        val corrIP = boxMean(FloatArray(n) { guide[it] * mask[it] }, radius)
        val corrII = boxMean(FloatArray(n) { guide[it] * guide[it] }, radius)
        val a = FloatArray(n)
        val b = FloatArray(n)
        for (i in 0 until n) {
            val variance = corrII[i] - meanI[i] * meanI[i]
            a[i] = (corrIP[i] - meanI[i] * meanP[i]) / (variance + GUIDE_EPS)
            b[i] = meanP[i] - a[i] * meanI[i]
        }
        val ma = boxMean(a, radius)
        val mb = boxMean(b, radius)
        return FloatArray(n) {
            // Trecerea e strânsă în jurul lui 0,5, ca persoana să rămână complet clară.
            val t = ((ma[it] * guide[it] + mb[it] - 0.25f) / 0.5f).coerceIn(0f, 1f)
            t * t * (3f - 2f * t)
        }
    }

    private fun boxMean(src: FloatArray, r: Int): FloatArray {
        val tmp = FloatArray(w * h)
        val prefix = DoubleArray(max(w, h) + 1)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) prefix[x + 1] = prefix[x] + src[row + x]
            for (x in 0 until w) {
                val a = max(0, x - r)
                val b = min(w, x + r + 1)
                tmp[row + x] = ((prefix[b] - prefix[a]) / (b - a)).toFloat()
            }
        }
        val out = FloatArray(w * h)
        for (x in 0 until w) {
            for (y in 0 until h) prefix[y + 1] = prefix[y] + tmp[y * w + x]
            for (y in 0 until h) {
                val a = max(0, y - r)
                val b = min(h, y + r + 1)
                out[y * w + x] = ((prefix[b] - prefix[a]) / (b - a)).toFloat()
            }
        }
        return out
    }

    // ------------------------------------------------------------------ estomparea

    /**
     * Disc uniform, ponderat cu fundalul. Culorile se mediază la pătrat (aproximativ lumină liniară),
     * ca punctele luminoase să devină discuri luminoase, nu pete gri.
     */
    private fun lensBlur(small: IntArray, radius: Int): IntArray {
        val stride = w + 1
        // Sume cumulate pe rând: roșu, verde, albastru, pondere.
        val pr = LongArray(stride * h)
        val pg = LongArray(stride * h)
        val pb = LongArray(stride * h)
        val pw = LongArray(stride * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                val j = y * stride + x
                val p = small[i]
                val weight = ((1f - alpha[i]) * 255f).roundToInt().toLong()
                val r = ((p shr 16) and 255).toLong()
                val g = ((p shr 8) and 255).toLong()
                val b = (p and 255).toLong()
                pr[j + 1] = pr[j] + r * r * weight
                pg[j + 1] = pg[j] + g * g * weight
                pb[j + 1] = pb[j] + b * b * weight
                pw[j + 1] = pw[j] + weight
            }
        }
        val half = IntArray(2 * radius + 1) { val d = it - radius; sqrt((radius * radius - d * d).toDouble()).toInt() }
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val from = max(0, y - radius)
            val to = min(h - 1, y + radius)
            for (x in 0 until w) {
                val i = y * w + x
                var r = 0L
                var g = 0L
                var b = 0L
                var total = 0L
                for (yy in from..to) {
                    val hw = half[yy - y + radius]
                    val lo = yy * stride + max(0, x - hw)
                    val hi = yy * stride + min(w, x + hw + 1)
                    r += pr[hi] - pr[lo]
                    g += pg[hi] - pg[lo]
                    b += pb[hi] - pb[lo]
                    total += pw[hi] - pw[lo]
                }
                out[i] = if (total < 255L) {
                    small[i] // în interiorul persoanei nu există fundal; pixelul nici nu va fi folosit
                } else {
                    (0xFF shl 24) or (root(r, total) shl 16) or (root(g, total) shl 8) or root(b, total)
                }
            }
        }
        return out
    }

    private fun root(sum: Long, total: Long): Int = sqrt(sum.toDouble() / total).roundToInt().coerceIn(0, 255)

    companion object {
        /** Raza discului, ca parte din latura lungă a fotografiei. Mai mare = fundal mai estompat. */
        const val BLUR_RADIUS = 0.014f

        /** Sub atât din cadru considerăm că nu e nicio persoană și lăsăm fotografia neschimbată. */
        const val MIN_COVERAGE = 0.02f

        private const val GUIDE_EPS = 0.0008f
    }
}
