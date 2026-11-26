package com.lilyroksanne.mon

import android.media.audiofx.Equalizer
import kotlin.math.ln
import kotlin.math.roundToInt

internal enum class MusicEqPreset(val label: String, private val gains: List<Int>) {
    FLAT("Plano", listOf(0, 0, 0, 0, 0)),
    ROCK("Rock", listOf(4, 2, -2, 2, 3)),
    HIGH_ENERGY("High Energy", listOf(5, 2, 0, 3, 5)),
    SYNTH_DARK("Synth Dark", listOf(5, 3, 0, -2, -4)),
    BASS("Graves", listOf(6, 3, 0, -1, -1)),
    VOICE("Voces", listOf(-3, -1, 3, 4, 0));

    fun applyTo(equalizer: Equalizer) {
        if (this == FLAT) {
            equalizer.enabled = false
            return
        }
        val limits = equalizer.bandLevelRange
        for (band in 0 until equalizer.numberOfBands.toInt()) {
            val frequency = (equalizer.getCenterFreq(band.toShort()) / 1000f).coerceAtLeast(1f)
            val gain = gainAt(frequency).coerceIn(limits[0].toInt(), limits[1].toInt())
            equalizer.setBandLevel(band.toShort(), gain.toShort())
        }
        equalizer.enabled = true
    }

    private fun gainAt(frequency: Float): Int {
        val next = centers.indexOfFirst { it >= frequency }
        if (next == -1) return gains.last() * 100
        if (next == 0) return gains.first() * 100
        val lower = ln(centers[next - 1])
        val upper = ln(centers[next])
        val t = (ln(frequency) - lower) / (upper - lower)
        return ((gains[next - 1] * (1 - t) + gains[next] * t) * 100).roundToInt()
    }

    private companion object {
        val centers = floatArrayOf(60f, 230f, 910f, 3_600f, 14_000f)
    }
}
