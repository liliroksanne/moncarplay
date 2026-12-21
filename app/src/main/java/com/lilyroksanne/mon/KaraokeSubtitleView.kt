package com.lilyroksanne.mon

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Subtítulos flotantes estilo Karaoke (sin caja de diálogo) con barrido progresivo,
 * posición configurable (BOTTOM / CENTER / TOP), brillo neón, modo psicodélico,
 * animación por frecuencias (estirar/alargar/agrandar/achicar) y efectos de salida.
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
    private var psychedelicEnabled: Boolean = false
    private var freqAnimEnabled: Boolean = false

    private var bassLevel = 0f
    private var midLevel = 0f
    private var highLevel = 0f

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

    fun setAudioBands(bass: Float, mid: Float, high: Float) {
        if (!freqAnimEnabled) return
        // Ataque rápido, caída suave para que estire/alargue con punch
        bassLevel = (bassLevel * 0.45f + bass.coerceIn(0f, 1f) * 0.55f)
        midLevel = (midLevel * 0.5f + mid.coerceIn(0f, 1f) * 0.5f)
        highLevel = (highLevel * 0.5f + high.coerceIn(0f, 1f) * 0.5f)
        if (visibility == VISIBLE && currentLine.isNotBlank()) {
            invalidate()
        }
    }

    fun setStyle(
        size: Float,
        font: String,
        colorHex: String,
        position: String = posMode,
        glow: Boolean = glowEnabled,
        exitFx: String = exitFxMode,
        psychedelic: Boolean = psychedelicEnabled,
        freqAnim: Boolean = freqAnimEnabled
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
        psychedelicEnabled = psychedelic
        freqAnimEnabled = freqAnim
        if (!freqAnimEnabled) {
            bassLevel = 0f
            midLevel = 0f
            highLevel = 0f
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

    private fun psychedelicColorAt(offsetDeg: Float, nowMs: Long): Int {
        val hue = (((nowMs % 3200L) / 3200f) * 360f + offsetDeg) % 360f
        return Color.HSVToColor(floatArrayOf(hue, 0.92f, 1f))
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
        val nowMs = SystemClock.uptimeMillis()

        if (exitGlyphs.size > 120) exitGlyphs.clear()
        for (i in chars.indices) {
            val ch = chars[i].toString()
            if (ch.isBlank()) continue
            val cx = startX + (i + 0.5f) * stepX
            val glyphCol = if (psychedelicEnabled) psychedelicColorAt(i * 28f, nowMs) else activeCol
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
                        color = glyphCol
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
                            color = glyphCol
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
                        color = glyphCol
                    )
                )
            }
        }
        lastFrameMs = nowMs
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

        val now = SystemClock.uptimeMillis()
        val d = resources.displayMetrics.density
        val textPx = sizeSp * d
        paintBase.textSize = textPx
        paintActive.textSize = textPx
        paintGlow.textSize = textPx
        paintNext.textSize = (textPx * 0.65f).coerceIn(11f * d, 24f * d)

        val baseActiveCol = runCatching { Color.parseColor(activeColorHex) }.getOrElse { Color.parseColor("#2DE2E6") }
        val activeCol = if (psychedelicEnabled) psychedelicColorAt(0f, now) else baseActiveCol
        val baseCol = if (isDark) Color.argb(150, 235, 232, 255) else Color.argb(150, 25, 20, 44)
        val shadowCol = if (isDark) Color.argb(220, 8, 6, 18) else Color.argb(195, 248, 246, 255)

        if (currentLine.isNotBlank()) {
            val cx = w * 0.5f
            val baseY = computeBaseY(h, d, nextLine.isNotBlank())
            val textW = paintBase.measureText(currentLine).coerceAtMost(w - 24f * d)
            val leftX = cx - textW * 0.5f
            val splitX = leftX + textW * sweepProgress

            paintBase.color = baseCol
            paintBase.setShadowLayer(4f * d, 0f, 1.5f * d, shadowCol)

            if (psychedelicEnabled) {
                val c1 = psychedelicColorAt(0f, now)
                val c2 = psychedelicColorAt(95f, now)
                val c3 = psychedelicColorAt(190f, now)
                val c4 = psychedelicColorAt(285f, now)
                val shader = LinearGradient(
                    leftX, baseY, leftX + textW.coerceAtLeast(40f * d), baseY,
                    intArrayOf(c1, c2, c3, c4), null, Shader.TileMode.CLAMP
                )
                paintActive.shader = shader
                paintGlow.shader = shader
                paintActive.setShadowLayer(
                    if (glowEnabled) 20f * d else 7f * d,
                    0f, 0f, c2
                )
                paintGlow.setShadowLayer(24f * d, 0f, 0f, c1)
            } else {
                paintActive.shader = null
                paintGlow.shader = null
                val glowRadius = (if (glowEnabled) 18f else 5f) + (if (freqAnimEnabled) highLevel * 12f else 0f)
                paintActive.color = if (glowEnabled) Color.WHITE else activeCol
                paintActive.setShadowLayer(
                    glowRadius * d,
                    0f,
                    if (glowEnabled) 0f else 1.5f * d,
                    if (glowEnabled) activeCol else shadowCol
                )
                paintGlow.color = activeCol
                paintGlow.setShadowLayer((22f + highLevel * 10f) * d, 0f, 0f, activeCol)
            }

            paintNext.color = if (psychedelicEnabled) {
                Color.argb(175, Color.red(psychedelicColorAt(160f, now)), Color.green(psychedelicColorAt(160f, now)), Color.blue(psychedelicColorAt(160f, now)))
            } else if (isDark) {
                Color.argb(140, 200, 195, 230)
            } else {
                Color.argb(140, 55, 45, 85)
            }
            paintNext.setShadowLayer(3f * d, 0f, 1f * d, shadowCol)

            // Transformación por frecuencias (estirar/alargar/agrandar/achicar con la música)
            val sx = if (freqAnimEnabled) (0.94f + midLevel * 0.34f + bassLevel * 0.14f) else 1f
            val sy = if (freqAnimEnabled) (0.92f + bassLevel * 0.48f - midLevel * 0.08f) else 1f
            val bounceY = if (freqAnimEnabled) (-bassLevel * 7f * d) else 0f

            canvas.save()
            canvas.translate(0f, bounceY)
            canvas.scale(sx, sy, cx, baseY)

            canvas.drawText(currentLine, cx, baseY, paintBase)
            canvas.save()
            canvas.clipRect(0f, 0f, splitX, h)
            if (glowEnabled || psychedelicEnabled) {
                canvas.drawText(currentLine, cx, baseY, paintGlow)
            }
            canvas.drawText(currentLine, cx, baseY, paintActive)
            canvas.restore()

            if (nextLine.isNotBlank()) {
                canvas.drawText(nextLine, cx, baseY + (textPx * 0.85f).coerceAtLeast(18f * d), paintNext)
            }
            canvas.restore()

            if (psychedelicEnabled) {
                postInvalidateOnAnimation()
            }
        }

        // Animar partículas/letras de salida
        if (exitGlyphs.isNotEmpty()) {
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
                if (glowEnabled || psychedelicEnabled) {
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
