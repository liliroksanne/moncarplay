package com.lilyroksanne.mon

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.view.View
import kotlin.math.sin

/**
 * Barras de adorno mientras Mon está sola. No analiza el audio: las frecuencias de verdad las saca el celular
 * y, con él enlazado, las barras se ven allá.
 */
internal class CyberVisualizerView(context: Context, private val limitedMemory: Boolean) : View(context) {

    private val barCount = if (limitedMemory) 8 else 12
    private val levels = FloatArray(barCount)
    private val peaks = FloatArray(barCount)

    private val density = context.resources.displayMetrics.density
    private val paintLow = Paint().apply { color = Color.rgb(0, 235, 255); style = Paint.Style.FILL }
    private val paintHigh = Paint().apply { color = Color.rgb(255, 42, 133); style = Paint.Style.FILL }
    private val paintPeak = Paint().apply { color = Color.WHITE; style = Paint.Style.FILL }
    private val paintBase = Paint().apply { color = Color.argb(70, 0, 235, 255); style = Paint.Style.FILL }
    private val paintBorder = Paint().apply {
        color = Color.argb(120, 0, 240, 255)
        style = Paint.Style.STROKE
        strokeWidth = density
    }

    private var isPlaying = false
    private var isVisibleActive = false
    private var isLoopScheduled = false
    private var phase = 0f

    private val handler = Handler(Looper.getMainLooper())
    private val frameDelayMs = if (limitedMemory) 225L else 100L

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!isVisibleActive) {
                isLoopScheduled = false
                return
            }
            var stillMoving = false
            if (isPlaying) phase += 0.34f

            for (i in 0 until barCount) {
                val target = if (isPlaying) {
                    val w1 = (sin(phase * 1.2f + i * 0.65f) + 1f) * 0.35f
                    val w2 = (sin(phase * 2.3f - i * 0.85f) + 1f) * 0.20f
                    val weight = if (i < 4) 0.22f else if (i < 8) 0.12f else 0.05f
                    (w1 + w2 + weight).coerceIn(0.08f, 0.94f)
                } else {
                    0f
                }

                val current = levels[i]
                val next = if (target > current) {
                    current + (target - current) * 0.58f
                } else {
                    (current - 0.13f).coerceAtLeast(target)
                }
                levels[i] = next

                if (!limitedMemory) peaks[i] = maxOf(next, peaks[i] - 0.05f)
                if (next > 0.02f || peaks[i] > 0.02f) stillMoving = true
            }

            invalidate()
            if (isPlaying || stillMoving) {
                handler.postDelayed(this, frameDelayMs)
            } else {
                isLoopScheduled = false
            }
        }
    }

    fun updateAudioState(playing: Boolean) {
        isPlaying = playing
        if (isVisibleActive && playing) schedule()
    }

    private fun schedule() {
        if (isLoopScheduled) return
        isLoopScheduled = true
        handler.post(tickRunnable)
    }

    fun setActive(active: Boolean) {
        isVisibleActive = active
        if (!active) {
            isLoopScheduled = false
            handler.removeCallbacks(tickRunnable)
        } else if (isPlaying) {
            schedule()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val pad = 3f * density
        canvas.drawRect(1f, 1f, w - 1f, h - 1f, paintBorder)

        val innerW = (w - pad * 2f).coerceAtLeast(1f)
        val innerH = (h - pad * 2f).coerceAtLeast(1f)
        val gap = 3f * density
        val barW = ((innerW - gap * (barCount - 1)) / barCount).coerceAtLeast(3f)
        val baseBottom = h - pad
        val highThresholdY = baseBottom - innerH * 0.65f
        val peakThickness = 2f * density
        val baseLineH = 2f * density

        for (i in 0 until barCount) {
            val left = pad + i * (barW + gap)
            val right = left + barW
            val level = levels[i]

            if (level <= 0.02f) {
                canvas.drawRect(left, baseBottom - baseLineH, right, baseBottom, paintBase)
            } else {
                val top = baseBottom - level * innerH
                if (limitedMemory) {
                    canvas.drawRect(left, top, right, baseBottom, if (top < highThresholdY) paintHigh else paintLow)
                } else if (top < highThresholdY) {
                    canvas.drawRect(left, highThresholdY, right, baseBottom, paintLow)
                    canvas.drawRect(left, top, right, highThresholdY, paintHigh)
                } else {
                    canvas.drawRect(left, top, right, baseBottom, paintLow)
                }
            }

            val peak = peaks[i]
            if (peak > 0.05f) {
                val py = (baseBottom - peak * innerH).coerceIn(pad, baseBottom - peakThickness)
                canvas.drawRect(left, py, right, py + peakThickness, paintPeak)
            }
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        isLoopScheduled = false
        handler.removeCallbacks(tickRunnable)
        setActive(false)
    }
}
