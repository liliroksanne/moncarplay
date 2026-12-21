package com.lilyroksanne.mon

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.random.Random

/**
 * Overlay especial para efectos fuera de lo común en CarPlay:
 * 1) Alerta Gigante de Emergencia (Velocidad o Temperatura en enorme + frase de Alice).
 * 2) Matrix Breach con PIDs OBD hexadecimales reales volando por la pantalla.
 */
internal class CarplaySpecialFxView(context: Context) : View(context) {

    private var giantActive = false
    private var giantEndMs = 0L
    private var giantTitle = ""
    private var giantValue = ""
    private var giantSub = ""
    private var giantColor = Color.parseColor("#FF2A6D")

    private data class MatrixCol(
        var x: Float,
        var y: Float,
        var speed: Float,
        var text: String,
        var alpha: Int
    )

    private var breachActive = false
    private var breachEndMs = 0L
    private val breachCols = mutableListOf<MatrixCol>()
    private var lastFrameMs = 0L

    private val d = resources.displayMetrics.density
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * d
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val matrixPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textSize = 12f * d
    }
    private val boxRect = RectF()

    fun showGiantMetric(metricType: String, valueText: String, aliceSub: String, durationMs: Long = 6500L) {
        val isTemp = metricType.contains("TEMP", true)
        giantTitle = if (isTemp) "⚠ TEMPERATURA MOTOR" else "🚨 VELOCIDAD ACTUAL"
        giantValue = valueText.ifBlank { if (isTemp) "104 °C" else "118 km/h" }
        giantSub = aliceSub.ifBlank { "¡No mames, bájale o checa eso we!" }
        giantColor = Color.parseColor(if (isTemp) "#FF5252" else "#FF2A6D")
        giantActive = true
        giantEndMs = SystemClock.uptimeMillis() + durationMs
        visibility = VISIBLE
        bringToFront()
        invalidate()
    }

    fun startMatrixBreach(obdLines: List<String>, durationMs: Long = 4500L) {
        val w = width.toFloat().coerceAtLeast(600f)
        val rng = Random.Default
        val seeds = if (obdLines.isNotEmpty()) obdLines else listOf(
            "01 0C 1F 40", "01 0D 5C", "01 05 7A", "01 11 4B", "AT RV 14.2V", "01 42 38 10"
        )
        breachCols.clear()
        val count = 16
        for (i in 0 until count) {
            breachCols.add(
                MatrixCol(
                    x = (w / count) * i + rng.nextFloat() * 14f * d,
                    y = -rng.nextFloat() * 240f * d,
                    speed = (180f + rng.nextFloat() * 220f) * d,
                    text = seeds[i % seeds.size],
                    alpha = 155 + rng.nextInt(100)
                )
            )
        }
        breachActive = true
        breachEndMs = SystemClock.uptimeMillis() + durationMs
        lastFrameMs = SystemClock.uptimeMillis()
        visibility = VISIBLE
        bringToFront()
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (giantActive && event.actionMasked == MotionEvent.ACTION_DOWN) {
            giantActive = false
            if (!breachActive) visibility = GONE
            invalidate()
            return true
        }
        return false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now = SystemClock.uptimeMillis()
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        if (breachActive) {
            if (now >= breachEndMs) {
                breachActive = false
                breachCols.clear()
            } else {
                val dt = ((now - lastFrameMs).coerceIn(8L, 45L)) / 1000f
                lastFrameMs = now
                bgPaint.color = Color.argb(130, 0, 12, 8)
                canvas.drawRect(0f, 0f, w, h, bgPaint)
                for (c in breachCols) {
                    c.y += c.speed * dt
                    if (c.y > h + 40f * d) c.y = -30f * d
                    matrixPaint.color = Color.argb(c.alpha, 0, 255, 136)
                    canvas.drawText(c.text, c.x, c.y, matrixPaint)
                    matrixPaint.color = Color.argb((c.alpha * 0.55f).toInt(), 0, 229, 255)
                    canvas.drawText(c.text.reversed(), c.x, c.y - 18f * d, matrixPaint)
                }
            }
        }

        if (giantActive) {
            if (now >= giantEndMs) {
                giantActive = false
            } else {
                val pulse = ((now / 180L) % 2L == 0L)
                bgPaint.color = Color.argb(if (pulse) 210 else 185, 18, 4, 10)
                canvas.drawRect(0f, 0f, w, h, bgPaint)

                val pad = 28f * d
                boxRect.set(pad, h * 0.16f, w - pad, h * 0.84f)
                boxPaint.color = Color.argb(235, 14, 8, 18)
                canvas.drawRoundRect(boxRect, 18f * d, 18f * d, boxPaint)
                borderPaint.color = if (pulse) giantColor else Color.parseColor("#FF9E00")
                canvas.drawRoundRect(boxRect, 18f * d, 18f * d, borderPaint)

                titlePaint.color = Color.parseColor("#FF9E00")
                titlePaint.textSize = (w * 0.032f).coerceIn(15f * d, 24f * d)
                canvas.drawText(giantTitle, w * 0.5f, boxRect.top + 48f * d, titlePaint)

                valuePaint.color = if (pulse) Color.WHITE else giantColor
                valuePaint.textSize = (w * 0.13f).coerceIn(48f * d, 108f * d)
                canvas.drawText(giantValue, w * 0.5f, h * 0.56f, valuePaint)

                subPaint.color = Color.parseColor("#00E5FF")
                subPaint.textSize = (w * 0.028f).coerceIn(13f * d, 20f * d)
                canvas.drawText(giantSub.take(56), w * 0.5f, boxRect.bottom - 34f * d, subPaint)
            }
        }

        if (breachActive || giantActive) {
            postInvalidateOnAnimation()
        } else {
            visibility = GONE
        }
    }
}
