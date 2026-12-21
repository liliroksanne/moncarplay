package com.lilyroksanne.mon

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.audiofx.Visualizer
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.sin

/** Renders a compact frequency spectrum only while playback or its decay is visible. */
internal class CyberVisualizerView(context: Context, private val limitedMemory: Boolean) : View(context) {

    private val barCount = if (limitedMemory) 8 else 12
    private val levels = FloatArray(barCount)
    private val targets = FloatArray(barCount)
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

    private var visualizer: Visualizer? = null
    private var attachedSessionId: Int = 0
    private var audioSessionId = 0
    private var hasRealFft = false
    var onAudioBands: ((bass: Float, mid: Float, high: Float) -> Unit)? = null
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
            if (isPlaying && !hasRealFft) phase += 0.34f

            for (i in 0 until barCount) {
                val target = if (isPlaying) {
                    if (hasRealFft) {
                        targets[i]
                    } else {
                        val w1 = (sin(phase * 1.2f + i * 0.65f) + 1f) * 0.35f
                        val w2 = (sin(phase * 2.3f - i * 0.85f) + 1f) * 0.20f
                        val weight = if (i < 4) 0.22f else if (i < 8) 0.12f else 0.05f
                        (w1 + w2 + weight).coerceIn(0.08f, 0.94f)
                    }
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

    fun updateAudioState(playing: Boolean, audioSessionId: Int) {
        val stateChanged = isPlaying != playing || this.audioSessionId != audioSessionId
        isPlaying = playing
        this.audioSessionId = audioSessionId

        if (isVisibleActive && playing && audioSessionId > 0) {
            if (attachedSessionId != audioSessionId || (stateChanged && visualizer == null)) {
                attachVisualizer(audioSessionId)
            } else {
                runCatching { if (visualizer?.enabled == false) visualizer?.enabled = true }
            }
        } else {
            if (limitedMemory) releaseVisualizer()
            else runCatching { if (visualizer?.enabled == true) visualizer?.enabled = false }
            if (!playing) {
                hasRealFft = false
                targets.fill(0f)
            }
        }

        if (stateChanged && isVisibleActive && !isLoopScheduled) {
            isLoopScheduled = true
            handler.post(tickRunnable)
        }
    }

    private fun attachVisualizer(sessionId: Int) {
        releaseVisualizer()
        attachedSessionId = sessionId
        hasRealFft = false

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }

        try {
            val range = Visualizer.getCaptureSizeRange()
            val captureSize = (if (limitedMemory) range[0] else 128).coerceIn(range[0], range[1])
            val vis = Visualizer(sessionId)
            visualizer = vis
            vis.apply {
                this.captureSize = captureSize
                setDataCaptureListener(
                    object : Visualizer.OnDataCaptureListener {
                        override fun onWaveFormDataCapture(v: Visualizer?, waveform: ByteArray?, samplingRate: Int) {}
                        override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, samplingRate: Int) {
                            if (v !== visualizer || fft == null || fft.size < 4 || !isPlaying || !isVisibleActive) return
                            processFftFast(fft)
                        }
                    },
                    minOf(Visualizer.getMaxCaptureRate(), (1_000_000L / frameDelayMs).toInt()),
                    false,
                    true
                )
                enabled = true
            }

        } catch (_: Exception) {
            releaseVisualizer()
            attachedSessionId = sessionId
        }
    }

    private fun processFftFast(fft: ByteArray) {
        val bins = fft.size shr 1
        if (bins <= 2) return
        val usable = bins - 1
        for (band in 0 until barCount) {
            val startBin = (1 + (usable * band * band) / (barCount * barCount)).coerceIn(1, bins - 1)
            val endBin = (1 + (usable * (band + 1) * (band + 1)) / (barCount * barCount)).coerceIn(startBin, bins - 1)
            var peakMag = 0
            for (k in startBin..endBin) {
                val idx = k shl 1
                val mag = abs(fft[idx].toInt()) + abs(fft[idx + 1].toInt())
                if (mag > peakMag) peakMag = mag
            }
            // Fast linear+gain scaling (zero sqrt/log)
            val gain = 1.0f + band * 0.14f
            targets[band] = ((peakMag * gain) / 72f).coerceIn(0f, 1f)
        }
        hasRealFft = true
        onAudioBands?.let { cb ->
            val third = (barCount / 3).coerceAtLeast(1)
            var b = 0f; var m = 0f; var h = 0f
            for (i in 0 until barCount) {
                when {
                    i < third -> b += targets[i]
                    i < third * 2 -> m += targets[i]
                    else -> h += targets[i]
                }
            }
            val highCnt = (barCount - third * 2).coerceAtLeast(1)
            post { cb((b / third).coerceIn(0f, 1f), (m / third).coerceIn(0f, 1f), (h / highCnt).coerceIn(0f, 1f)) }
        }
    }

    fun setActive(active: Boolean) {
        isVisibleActive = active
        if (!active) {
            isLoopScheduled = false
            handler.removeCallbacks(tickRunnable)
            releaseVisualizer()
        } else if (isPlaying) {
            if (audioSessionId > 0 && visualizer == null) attachVisualizer(audioSessionId)
            if (!isLoopScheduled) {
                isLoopScheduled = true
                handler.post(tickRunnable)
            }
        }
    }

    fun releaseVisualizer() {
        val vis = visualizer
        visualizer = null
        attachedSessionId = 0
        hasRealFft = false
        if (vis != null) {
            runCatching { vis.enabled = false }
            runCatching { vis.release() }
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
        releaseVisualizer()
    }
}
