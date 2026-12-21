package com.lilyroksanne.mon

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Subtítulos flotantes estilo Karaoke (sin caja de diálogo) con barrido progresivo,
 * posición configurable (BOTTOM / CENTER / TOP), brillo neón y efectos de salida
 * (FALL, EXPLODE, SLIDE) cuando pasa cada línea.
 */
internal class KaraokeSubtitleView(context: Context) : View(context) {

    private data class ExitGlyph(
        val ch: String,
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        var rot: Float,
        var vrot: Float,
        var scale: Float,
        var alpha: Float,
        val color: Int
    )

    private var currentLine: String = ""
    private var nextLine: String = ""
    private var sweepProgress: Float = 0f
    private var isDark: Boolean = false

    private var sizeSp: Float = 20f
    private var fontKey: String = "MONO"
    private var activeColorHex: String = "#2DE2E6"
    private var posMode: String = "BOTTOM" // BOTTOM, CENTER, TOP
    private var glowEnabled: Boolean = false
    private var exitFxMode: String = "NONE" // NONE, FALL, EXPLODE, SLIDE

    private val exitGlyphs = mutableListOf<ExitGlyph>()
    private var lastFrameMs = 0L

    private val paintBase = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val paintActive = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val paintGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val paintNext = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val paintParticle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }

    init {
        isClickable = false
        isFocusable = false
        applyTypeface()
    }

    fun setThemeDark(dark: Boolean) {
        isDark = dark
        invalidate()
    }

    fun setStyle(
        size: Float,
        font: String,
        colorHex: String,
        position: String = posMode,
        glow: Boolean = glowEnabled,
        exitFx: String = exitFxMode
    ) {
        sizeSp = size.coerceIn(13f, 48f)
        fontKey = font.uppercase(java.util.Locale.ROOT)
        if (colorHex.isNotBlank()) {
            activeColorHex = if (colorHex.startsWith("#")) colorHex else "#$colorHex"
        }
        posMode = position.uppercase(java.util.Locale.ROOT).let {
            if (it == "TOP" || it == "CENTER" || it == "BOTTOM") it else "BOTTOM"
        }
        glowEnabled = glow
        exitFxMode = exitFx.uppercase(java.util.Locale.ROOT).let {
            if (it == "FALL" || it == "EXPLODE" || it == "SLIDE" || it == "NONE") it else "NONE"
        }
        applyTypeface()
        invalidate()
    }

    private fun applyTypeface() {
        val tf = when (fontKey) {
            "SANS" -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            "SERIF" -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
            "CONDENSED" -> Typeface.create("sans-serif-condensed", Typeface.BOLD)
            else -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        paintBase.typeface = tf
        paintActive.typeface = tf
        paintGlow.typeface = tf
        paintNext.typeface = tf
        paintParticle.typeface = tf
    }

    fun setLines(cur: String, nxt: String, progress: Float) {
        val p = progress.coerceIn(0f, 1f)
        if (cur == currentLine && nxt == nextLine && kotlin.math.abs(p - sweepProgress) < 0.015f) return
        if (cur != currentLine && currentLine.isNotBlank() && exitFxMode != "NONE") {
            spawnExitEffect(currentLine)
        }
        currentLine = cur
        nextLine = nxt
        sweepProgress = p
        invalidate()
    }

    private fun spawnExitEffect(oldLine: String) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 20f || h <= 20f) return
        val d = resources.displayMetrics.density
        val textPx = sizeSp * d
        paintBase.textSize = textPx
        val totalW = paintBase.measureText(oldLine).coerceAtMost(w - 28f * d)
        val startX = w * 0.5f - totalW * 0.5f
        val baseY = computeBaseY(h, d, nextLine.isNotBlank())
        val activeCol = runCatching { Color.parseColor(activeColorHex) }.getOrElse { Color.parseColor("#2DE2E6") }

        val chars = oldLine.toCharArray()
        val stepX = if (chars.isNotEmpty()) totalW / chars.size else 12f * d
        val rng = Random.Default

        if (exitGlyphs.size > 120) exitGlyphs.clear()
        for (i in chars.indices) {
            val ch = chars[i].toString()
            if (ch.isBlank()) continue
            val cx = startX + (i + 0.5f) * stepX
            when (exitFxMode) {
                "FALL" -> exitGlyphs.add(
                    ExitGlyph(
                        ch = ch,
                        x = cx,
                        y = baseY,
                        vx = rng.nextFloat() * 70f * d - 35f * d,
                        vy = -(40f + rng.nextFloat() * 60f) * d,
                        rot = 0f,
                        vrot = (rng.nextFloat() - 0.5f) * 320f,
                        scale = 1f,
                        alpha = 1f,
                        color = activeCol
                    )
                )
                "EXPLODE" -> {
                    val angle = rng.nextFloat() * (Math.PI.toFloat() * 2f)
                    val speed = (110f + rng.nextFloat() * 210f) * d
                    exitGlyphs.add(
                        ExitGlyph(
                            ch = ch,
                            x = cx,
                            y = baseY,
                            vx = cos(angle) * speed,
                            vy = sin(angle) * speed - 40f * d,
                            rot = 0f,
                            vrot = (rng.nextFloat() - 0.5f) * 520f,
                            scale = 1.08f,
                            alpha = 1f,
                            color = activeCol
                        )
                    )
                }
                "SLIDE" -> exitGlyphs.add(
                    ExitGlyph(
                        ch = ch,
                        x = cx,
                        y = baseY,
                        vx = (rng.nextFloat() - 0.5f) * 16f * d,
                        vy = -(85f + i * 2f) * d,
                        rot = 0f,
                        vrot = 0f,
                        scale = 0.96f,
                        alpha = 1f,
                        color = activeCol
                    )
                )
            }
        }
        lastFrameMs = SystemClock.uptimeMillis()
    }

    private fun computeBaseY(h: Float, d: Float, hasNext: Boolean): Float {
        return when (posMode) {
            "TOP" -> 86f * d
            "CENTER" -> h * 0.52f
            else -> if (hasNext) h - 82f * d else h - 64f * d
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (visibility != VISIBLE) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 20f || h <= 20f) return

        val d = resources.displayMetrics.density
        val textPx = sizeSp * d
        paintBase.textSize = textPx
        paintActive.textSize = textPx
        paintGlow.textSize = textPx
        paintNext.textSize = (textPx * 0.65f).coerceIn(11f * d, 24f * d)

        val activeCol = runCatching { Color.parseColor(activeColorHex) }.getOrElse { Color.parseColor("#2DE2E6") }
        val baseCol = if (isDark) Color.argb(150, 235, 232, 255) else Color.argb(150, 25, 20, 44)
        val shadowCol = if (isDark) Color.argb(220, 8, 6, 18) else Color.argb(195, 248, 246, 255)

        if (currentLine.isNotBlank()) {
            paintBase.color = baseCol
            paintBase.setShadowLayer(4f * d, 0f, 1.5f * d, shadowCol)

            paintActive.color = if (glowEnabled) Color.WHITE else activeCol
            paintActive.setShadowLayer(
                if (glowEnabled) 18f * d else 5f * d,
                0f,
                if (glowEnabled) 0f else 1.5f * d,
                if (glowEnabled) activeCol else shadowCol
            )
            paintGlow.color = activeCol
            paintGlow.setShadowLayer(22f * d, 0f, 0f, activeCol)

            paintNext.color = if (isDark) Color.argb(140, 200, 195, 230) else Color.argb(140, 55, 45, 85)
            paintNext.setShadowLayer(3f * d, 0f, 1f * d, shadowCol)

            val cx = w * 0.5f
            val baseY = computeBaseY(h, d, nextLine.isNotBlank())

            val textW = paintBase.measureText(currentLine).coerceAtMost(w - 24f * d)
            val leftX = cx - textW * 0.5f
            val splitX = leftX + textW * sweepProgress

            canvas.drawText(currentLine, cx, baseY, paintBase)
            canvas.save()
            canvas.clipRect(0f, 0f, splitX, h)
            if (glowEnabled) {
                canvas.drawText(currentLine, cx, baseY, paintGlow)
            }
            canvas.drawText(currentLine, cx, baseY, paintActive)
            canvas.restore()

            if (nextLine.isNotBlank()) {
                canvas.drawText(nextLine, cx, baseY + (textPx * 0.85f).coerceAtLeast(18f * d), paintNext)
            }
        }

        // Animar partículas/letras de salida
        if (exitGlyphs.isNotEmpty()) {
            val now = SystemClock.uptimeMillis()
            val dt = ((now - lastFrameMs).coerceIn(8L, 45L)) / 1000f
            lastFrameMs = now
            val gravity = when (exitFxMode) {
                "EXPLODE" -> 280f * d
                "SLIDE" -> -40f * d
                else -> 420f * d
            }
            val it = exitGlyphs.iterator()
            while (it.hasNext()) {
                val g = it.next()
                g.vy += gravity * dt
                g.x += g.vx * dt
                g.y += g.vy * dt
                g.rot += g.vrot * dt
                g.alpha -= dt * (if (exitFxMode == "SLIDE") 1.4f else 0.95f)
                if (g.alpha <= 0.02f || g.y > h + 40f * d || g.y < -40f * d) {
                    it.remove()
                    continue
                }
                paintParticle.textSize = textPx * g.scale
                paintParticle.color = Color.argb(
                    (g.alpha * 255).toInt().coerceIn(0, 255),
                    Color.red(g.color),
                    Color.green(g.color),
                    Color.blue(g.color)
                )
                if (glowEnabled) {
                    paintParticle.setShadowLayer(12f * d, 0f, 0f, g.color)
                } else {
                    paintParticle.setShadowLayer(3f * d, 0f, 1f * d, shadowCol)
                }
                canvas.save()
                canvas.translate(g.x, g.y)
                canvas.rotate(g.rot)
                canvas.drawText(g.ch, 0f, 0f, paintParticle)
                canvas.restore()
            }
            if (exitGlyphs.isNotEmpty()) {
                postInvalidateOnAnimation()
            }
        }
    }
}
