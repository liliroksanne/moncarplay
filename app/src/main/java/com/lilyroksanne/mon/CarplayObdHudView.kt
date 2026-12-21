package com.lilyroksanne.mon

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

/**
 * HUD OBD2 animado estilo terminal cyberpunk para el panel derecho del CarPlay
 * cuando Alice se pasa al celular. Respeta el tema Light/Dark del tablero.
 */
internal class CarplayObdHudView(context: Context) : View(context) {

    private var isDark = false
    private var speedKmh = 0
    private var rpm = 0
    private var coolantC = 0
    private var batteryV: Float? = null
    private var ecuOnline = false

    private var smoothSpeed = 0f
    private var smoothRpm = 0f
    private var speedPeak = 0f
    private var peakHold = 0
    private var pulsePhase = 0f

    private val arcRect = RectF()
    private val paintCard = Paint(Paint.ANTI_ALIAS_FLAG)
    private val paintStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val paintArcBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val paintArcFg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val paintNeedle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val paintBig = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val paintMono = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val paintCell = Paint(Paint.ANTI_ALIAS_FLAG)

    fun setThemeDark(dark: Boolean) {
        isDark = dark
        invalidate()
    }

    fun setTelemetry(rpmVal: Int, speedVal: Int, coolantVal: Int, batt: Float?, online: Boolean) {
        rpm = rpmVal.coerceAtLeast(0)
        speedKmh = speedVal.coerceAtLeast(0)
        coolantC = coolantVal.coerceAtLeast(0)
        batteryV = batt
        ecuOnline = online
        if (visibility == VISIBLE) postInvalidateOnAnimation()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (visibility != VISIBLE) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 40f || h <= 40f) return

        val d = resources.displayMetrics.density
        pulsePhase += 0.09f

        val targetSpd = (speedKmh / 160f).coerceIn(0f, 1f)
        val targetRpm = (rpm / 6500f).coerceIn(0f, 1f)
        smoothSpeed = smoothSpeed * 0.78f + targetSpd * 0.22f
        smoothRpm = smoothRpm * 0.74f + targetRpm * 0.26f

        if (smoothSpeed >= speedPeak) {
            speedPeak = smoothSpeed
            peakHold = 18
        } else if (peakHold > 0) {
            peakHold--
        } else {
            speedPeak = (speedPeak - 0.008f).coerceAtLeast(smoothSpeed)
        }

        val cardBg = if (isDark) Color.argb(175, 20, 16, 40) else Color.argb(185, 255, 255, 255)
        val borderCol = Color.parseColor(if (isDark) "#2C244F" else "#CFC6E6")
        val cyan = Color.parseColor(if (isDark) "#2DE2E6" else "#0097A7")
        val magenta = Color.parseColor(if (isDark) "#A82D6C" else "#8F265C")
        val gold = Color.parseColor(if (isDark) "#F9C80E" else "#C98A00")
        val textCol = Color.parseColor(if (isDark) "#F0EDFF" else "#19142C")
        val warnCol = Color.parseColor("#FF2A6D")

        val pad = 12f * d
        val cardW = w - pad * 2f
        val topY = 14f * d
        val gaugeH = (h * 0.50f).coerceIn(130f * d, 230f * d)

        // Tarjeta superior: Velocímetro animado
        paintCard.color = cardBg
        paintStroke.color = borderCol
        paintStroke.strokeWidth = 1.4f * d
        canvas.drawRoundRect(pad, topY, pad + cardW, topY + gaugeH, 10f * d, 10f * d, paintCard)
        canvas.drawRoundRect(pad, topY, pad + cardW, topY + gaugeH, 10f * d, 10f * d, paintStroke)

        val cx = pad + cardW * 0.5f
        val radius = (minOf(cardW * 0.38f, gaugeH * 0.44f)).coerceAtLeast(42f * d)
        val cy = topY + gaugeH * 0.56f
        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius)

        paintArcBg.color = borderCol
        paintArcBg.strokeWidth = 10f * d
        canvas.drawArc(arcRect, 145f, 250f, false, paintArcBg)

        val speedCol = when {
            speedKmh >= 100 -> warnCol
            speedKmh >= 60 -> gold
            else -> cyan
        }
        paintArcFg.color = speedCol
        paintArcFg.strokeWidth = 10f * d
        val sweep = (250f * smoothSpeed).coerceAtLeast(if (speedKmh > 0) 6f else 0f)
        if (sweep > 0f) {
            canvas.drawArc(arcRect, 145f, sweep, false, paintArcFg)
        }

        // Aguja animada
        val angleDeg = 145f + 250f * smoothSpeed
        val rad = Math.toRadians(angleDeg.toDouble())
        val nx = cx + (radius * 0.78f * cos(rad)).toFloat()
        val ny = cy + (radius * 0.78f * sin(rad)).toFloat()
        paintNeedle.color = magenta
        paintNeedle.strokeWidth = 3f * d
        canvas.drawLine(cx, cy, nx, ny, paintNeedle)

        // Valor de velocidad + etiqueta
        paintBig.color = textCol
        paintBig.textSize = (radius * 0.48f).coerceIn(22f, 52f)
        canvas.drawText(speedKmh.toString(), cx, cy + paintBig.textSize * 0.28f, paintBig)

        paintMono.textAlign = Paint.Align.CENTER
        paintMono.color = speedCol
        paintMono.textSize = (11f * d).coerceIn(11f, 18f)
        canvas.drawText("KM/H · VITARA OBD2", cx, topY + 18f * d, paintMono)

        val ecuText = if (ecuOnline) "● ECU EN LÍNEA" else "○ ECU EN ESPERA"
        paintMono.color = if (ecuOnline) cyan else magenta
        paintMono.textSize = (10f * d).coerceIn(10f, 16f)
        canvas.drawText(ecuText, cx, topY + gaugeH - 12f * d, paintMono)

        // Tarjeta inferior: Barras animadas RPM + Temp + Batería
        val statsTop = topY + gaugeH + 10f * d
        val statsH = (h - statsTop - 52f * d).coerceAtLeast(88f * d)
        canvas.drawRoundRect(pad, statsTop, pad + cardW, statsTop + statsH, 10f * d, 10f * d, paintCard)
        canvas.drawRoundRect(pad, statsTop, pad + cardW, statsTop + statsH, 10f * d, 10f * d, paintStroke)

        paintMono.textAlign = Paint.Align.LEFT
        val innerX = pad + 14f * d
        val innerW = cardW - 28f * d
        val row1Y = statsTop + 22f * d

        paintMono.color = textCol
        paintMono.textSize = (12f * d).coerceIn(12f, 19f)
        canvas.drawText("RPM: ${if (rpm > 0) rpm else "--"}", innerX, row1Y, paintMono)

        val tempCol = if (coolantC >= 95) warnCol else if (coolantC >= 87) gold else cyan
        paintMono.color = tempCol
        paintMono.textAlign = Paint.Align.RIGHT
        canvas.drawText("TEMP: ${if (coolantC > 0) "${coolantC}°C" else "--°C"}", innerX + innerW, row1Y, paintMono)

        // Barra de cuadritos RPM animada
        val barY = row1Y + 10f * d
        val cells = 18
        val gap = 4f * d
        val cellW = (innerW - gap * (cells - 1)) / cells.toFloat()
        val cellH = (12f * d).coerceIn(10f, 18f)
        val activeCells = (smoothRpm * cells).toInt().coerceIn(0, cells)
        val shimmer = (0.85f + 0.15f * sin(pulsePhase)).coerceIn(0.7f, 1f)
        for (i in 0 until cells) {
            val x = innerX + i * (cellW + gap)
            val isOn = i < activeCells
            paintCell.color = when {
                !isOn -> borderCol
                i >= 14 -> warnCol
                i >= 10 -> gold
                else -> cyan
            }
            paintCell.alpha = if (isOn) (230 * shimmer).toInt().coerceIn(160, 255) else 95
            canvas.drawRoundRect(x, barY, x + cellW, barY + cellH, 2.5f * d, 2.5f * d, paintCell)
        }
        paintCell.alpha = 255

        // Batería abajo
        val battStr = batteryV?.let { String.format(java.util.Locale.US, "%.1f V", it) } ?: "-- V"
        paintMono.textAlign = Paint.Align.LEFT
        paintMono.color = magenta
        paintMono.textSize = (11.5f * d).coerceIn(11f, 18f)
        canvas.drawText("BATERÍA: $battStr", innerX, barY + cellH + 22f * d, paintMono)

        paintMono.textAlign = Paint.Align.RIGHT
        paintMono.color = textCol
        canvas.drawText("ALICE EN CELULAR", innerX + innerW, barY + cellH + 22f * d, paintMono)

        if (speedKmh > 0 || rpm > 0 || ecuOnline) {
            postInvalidateDelayed(90L)
        }
    }
}
