package com.simaigateway.companion.dialer

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Sliding PCM window and the Persona SDK's spectral mouth targets. Owned by the playback worker. */
internal class SakuraPcmAnalysis(private val sampleRate: Int) {
    private val window = DoubleArray(FFT_SIZE)
    private val real = DoubleArray(FFT_SIZE)
    private val imaginary = DoubleArray(FFT_SIZE)
    private val taper = DoubleArray(FFT_SIZE) { 0.5 - 0.5 * cos(2 * PI * it / FFT_SIZE) }
    private val reordering = IntArray(FFT_SIZE) { Integer.reverse(it) ushr (32 - 10) }
    private val cosines = DoubleArray(FFT_SIZE / 2) { cos(-2 * PI * it / FFT_SIZE) }
    private val sines = DoubleArray(FFT_SIZE / 2) { sin(-2 * PI * it / FFT_SIZE) }
    private var cursor = 0
    private var previousRms = 0.0
    private var dipUntil = 0L

    fun reset() {
        window.fill(0.0)
        cursor = 0
        previousRms = 0.0
        dipUntil = 0L
    }

    fun analyze(pcm: ByteArray, offset: Int, length: Int, now: Long, hint: Double?): SakuraMouthPose {
        for (i in offset until offset + length - 1 step 2) {
            val sample = (pcm[i].toInt() and 0xff) or (pcm[i + 1].toInt() shl 8)
            window[cursor] = sample / 32768.0
            cursor = (cursor + 1) and (FFT_SIZE - 1)
        }

        var squareSum = 0.0
        var crossings = 0
        var previous = 0.0
        for (i in window.indices) {
            val sample = window[(cursor + i) and (FFT_SIZE - 1)]
            squareSum += sample * sample
            if (i > 0 && (previous < 0) != (sample < 0)) crossings++
            previous = sample
            real[reordering[i]] = sample * taper[i]
            imaginary[reordering[i]] = 0.0
        }

        val rms = sqrt(squareSum / FFT_SIZE)
        if (previousRms > 0.045 && rms < previousRms * 0.58 && rms > 0.008) dipUntil = now + 55
        previousRms = rms
        if (rms < 0.007) return SakuraViseme.REST.pose
        if (now < dipUntil) return SakuraViseme.M.pose

        transform()
        val first = band(140, 490, 0.45)
        val second = band(515, 1010, 0.48)
        val third = band(1030, 2790, 0.52)
        val fourth = band(2810, 6500, 0.58)
        if (rms < 0.028 && first > second * 1.15 && third < 0.22) return SakuraViseme.M.pose
        if (crossings.toDouble() / FFT_SIZE > 0.22 || fourth > second * 0.85 && fourth > 0.22 && rms < 0.14) {
            return SakuraMouthPose(minOf(0.32, 0.16 + rms * 1.2), 0.55, fricative = 1.0)
        }

        val gain = minOf(1.0, (rms * 5.2).pow(0.82))
        val open = minOf(1.0, (0.58 * second + 0.32 * first + 0.25 * third) * 1.15 * gain)
        var form = third * 1.55 - first * 1.05
        if (second > first * 1.02 && second > third * 1.05) form *= 0.35
        if (hint != null) form = form * 0.65 + hint * 0.35
        return SakuraMouthPose(open, form.coerceIn(-1.0, 1.0))
    }

    private fun transform() {
        var length = 2
        while (length <= FFT_SIZE) {
            val half = length / 2
            val stride = FFT_SIZE / length
            for (start in 0 until FFT_SIZE step length) {
                for (i in 0 until half) {
                    val even = start + i
                    val odd = even + half
                    val cos = cosines[i * stride]
                    val sin = sines[i * stride]
                    val r = real[odd] * cos - imaginary[odd] * sin
                    val im = real[odd] * sin + imaginary[odd] * cos
                    real[odd] = real[even] - r
                    imaginary[odd] = imaginary[even] - im
                    real[even] += r
                    imaginary[even] += im
                }
            }
            length *= 2
        }
    }

    private fun band(start: Int, end: Int, sensitivity: Double): Double {
        val first = (start.toDouble() * FFT_SIZE / sampleRate).roundToInt().coerceIn(0, FFT_SIZE / 2 - 1)
        val last = (end.toDouble() * FFT_SIZE / sampleRate).roundToInt().coerceIn(first, FFT_SIZE / 2 - 1)
        var sum = 0.0
        for (bin in first..last) {
            val magnitude = (hypot(real[bin], imaginary[bin]) / FFT_SIZE).coerceAtLeast(1e-8)
            val db = 20 * log10(magnitude)
            sum += (sensitivity + (db + 25) / 85).coerceIn(0.0, 1.0)
        }
        return sum / (last - first + 1)
    }

    private companion object { const val FFT_SIZE = 1024 }
}

internal fun sakuraTranscriptHint(text: String): Double? = when (text.trimEnd().lastOrNull()?.lowercaseChar()) {
    'i', 'e', 'y' -> 0.75
    'o', 'u', 'w' -> -0.8
    'a' -> 0.05
    else -> null
}
