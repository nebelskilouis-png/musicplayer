package com.example.musicplayer

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.sin

/**
 * Klangfarbe eines 100-ms-Stücks für die Stimm-Erkennung (Werkstatt-Modus).
 * MFCC 1–12 (Mel-Cepstrum) gemittelt über die lauteren 25-ms-Abschnitte + Sprach-Anteil.
 * Rein rechnerisch, es wird nichts gespeichert.
 */
class VoiceFeatures(private val rate: Int) {
    companion object {
        const val NUM_CEPS = 12
        private const val FRAME = 400   // 25 ms bei 16 kHz
        private const val HOP = 160     // 10 ms
        private const val NFFT = 512
        private const val NUM_MEL = 24
    }

    private val window = DoubleArray(FRAME) { 0.54 - 0.46 * cos(2 * PI * it / (FRAME - 1)) }
    private val re = DoubleArray(NFFT)
    private val im = DoubleArray(NFFT)
    private val power = DoubleArray(NFFT / 2 + 1)
    private val melLow = IntArray(NUM_MEL)
    private val melFilters: Array<DoubleArray>
    private val dct = Array(NUM_CEPS) { k ->
        DoubleArray(NUM_MEL) { m -> cos(PI * (k + 1) * (m + 0.5) / NUM_MEL) }
    }
    private val binHz = rate.toDouble() / NFFT
    private val speechLo = (250 / binHz).toInt()
    private val speechHi = (3500 / binHz).toInt()
    private val allLo = (60 / binHz).toInt()

    init {
        fun mel(f: Double) = 2595 * log10(1 + f / 700)
        fun inv(m: Double) = 700 * (Math.pow(10.0, m / 2595) - 1)
        val lo = mel(100.0)
        val hi = mel(6000.0)
        val pts = DoubleArray(NUM_MEL + 2) { inv(lo + (hi - lo) * it / (NUM_MEL + 1)) / binHz }
        melFilters = Array(NUM_MEL) { m ->
            val a = pts[m]
            val b = pts[m + 1]
            val c = pts[m + 2]
            val start = a.toInt()
            melLow[m] = start
            val len = (c.toInt() - start + 2).coerceAtLeast(1)
            DoubleArray(len) { j ->
                val k = start + j
                when {
                    k < a || k > c -> 0.0
                    k <= b -> (k - a) / (b - a).coerceAtLeast(1e-6)
                    else -> (c - k) / (c - b).coerceAtLeast(1e-6)
                }
            }
        }
    }

    /** Schreibt Sprach-Anteil nach out[1] und MFCC nach out[2..]. */
    fun compute(buf: ShortArray, n: Int, out: DoubleArray) {
        val frames = if (n < FRAME) 0 else (n - FRAME) / HOP + 1
        if (frames == 0) return
        val ceps = Array(frames) { DoubleArray(NUM_CEPS) }
        val energy = DoubleArray(frames)
        var speechE = 0.0
        var allE = 0.0
        val mel = DoubleArray(NUM_MEL)
        for (f in 0 until frames) {
            val off = f * HOP
            for (i in 0 until NFFT) {
                re[i] = if (i < FRAME) buf[off + i] / 32768.0 * window[i] else 0.0
                im[i] = 0.0
            }
            fft(re, im)
            var e = 0.0
            for (k in 0..NFFT / 2) {
                val p = re[k] * re[k] + im[k] * im[k]
                power[k] = p
                e += p
                if (k in allLo..NFFT / 2) allE += p
                if (k in speechLo..speechHi) speechE += p
            }
            energy[f] = e
            for (m in 0 until NUM_MEL) {
                val filt = melFilters[m]
                var acc = 0.0
                val start = melLow[m]
                for (j in filt.indices) {
                    val k = start + j
                    if (k in 0..NFFT / 2) acc += filt[j] * power[k]
                }
                mel[m] = ln(acc + 1e-10)
            }
            for (c in 0 until NUM_CEPS) {
                var acc = 0.0
                val row = dct[c]
                for (m in 0 until NUM_MEL) acc += row[m] * mel[m]
                ceps[f][c] = acc
            }
        }
        out[1] = if (allE > 0) speechE / allE else 0.0
        // nur die lautere Hälfte der Abschnitte mitteln (Pausen zwischen Silben raus)
        val sorted = energy.sorted()
        val cut = sorted[frames / 2]
        var used = 0
        for (f in 0 until frames) {
            if (energy[f] < cut) continue
            used++
            for (c in 0 until NUM_CEPS) out[2 + c] += ceps[f][c]
        }
        if (used > 0) for (c in 0 until NUM_CEPS) out[2 + c] /= used
    }

    private fun fft(x: DoubleArray, y: DoubleArray) {
        val n = x.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                var t = x[i]; x[i] = x[j]; x[j] = t
                t = y[i]; y[i] = y[j]; y[j] = t
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang)
            val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0
                var ci = 0.0
                for (k in 0 until len / 2) {
                    val a = i + k
                    val b = a + len / 2
                    val tr = x[b] * cr - y[b] * ci
                    val ti = x[b] * ci + y[b] * cr
                    x[b] = x[a] - tr; y[b] = y[a] - ti
                    x[a] += tr; y[a] += ti
                    val nr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = nr
                }
                i += len
            }
            len = len shl 1
        }
    }
}
