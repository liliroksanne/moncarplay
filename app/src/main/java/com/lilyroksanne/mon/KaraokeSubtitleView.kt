package com.lilyroksanne.mon

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Subtítulos flotantes estilo Karaoke (sin caja de diálogo) optimizados para 60fps en head unit:
 * - Auto-ajuste (wrap a 2 líneas + auto-fit) para no salirse ni cortarse en los bordes del panel.
 * - Brillo neón por trazo GPU (sin blur gaussiano pesado por frame).
 * - Gradiente psicodélico reutilizado vía Shader.setLocalMatrix (cero allocs en onDraw).
 * - Animación por frecuencias (estirar/alargar/pulso) y efectos de salida (FALL / EXPLODE / SLIDE).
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

    // Caché de layout de líneas para no recalcular en cada frame
    private var cachedWidth = 0
    private var cachedLine = ""
    private var cachedSizeSp = 0f
    private var cachedFreq = false
    private var wrappedLines: List<String> = emptyList()
    private var fittedTextPx = 0f

    // Caché de shader psicodélico (cero allocs en onDraw)
    private var psyShader: LinearGradient? = null
    private var psyShaderSpan = 0f
    private val shaderMatrix = Matrix()

    private val paintShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val paintBase = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val paintActive = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val paintGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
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
        cachedWidth = 0 // forzar recálculo de wrap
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
        paintShadow.typeface = tf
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
            spawnExitEffect()
        }
        currentLine = cur
        nextLine = nxt
        sweepProgress = p
        invalidate()
    }

    private fun ensureWrappedLayout(w: Float, d: Float) {
        val iw = w.toInt()
        if (iw == cachedWidth && currentLine == cachedLine && sizeSp == cachedSizeSp && freqAnimEnabled == cachedFreq) {
            return
        }
        cachedWidth = iw
        cachedLine = currentLine
        cachedSizeSp = sizeSp
        cachedFreq = freqAnimEnabled

        if (currentLine.isBlank() || w <= 40f) {
            wrappedLines = emptyList()
            fittedTextPx = sizeSp * d
            return
        }

        val sideMargin = 18f * d
        val scaleReserve = if (freqAnimEnabled) 1.24f else 1.0f
        val maxW = max(60f * d, (w - sideMargin * 2f) / scaleReserve)

        var px = sizeSp * d
        paintBase.textSize = px
        val clean = currentLine.trim()
        if (paintBase.measureText(clean) <= maxW) {
            wrappedLines = listOf(clean)
            fittedTextPx = px
            return
        }

        // Dividir en 2 líneas balanceadas por palabras
        val words = clean.split(Regex("\\s+"))
        val lines = if (words.size >= 2) {
            var bestSplit = words.size / 2
            var bestDiff = Float.MAX_VALUE
            for (s in 1 until words.size) {
                val l1 = words.subList(0, s).joinToString(" ")
                val l2 = words.subList(s, words.size).joinToString(" ")
                val diff = kotlin.math.abs(paintBase.measureText(l1) - paintBase.measureText(l2))
                if (diff < bestDiff) {
                    bestDiff = diff
                    bestSplit = s
                }
            }
            listOf(
                words.subList(0, bestSplit).joinToString(" "),
                words.subList(bestSplit, words.size).joinToString(" ")
            )
        } else {
            listOf(clean)
        }

        // Ajustar tamaño si aún excede el ancho disponible
        val widest = lines.maxOf { paintBase.measureText(it) }
        if (widest > maxW && widest > 1f) {
            px = (px * (maxW / widest)).coerceAtLeast(11f * d)
        }
        wrappedLines = lines
        fittedTextPx = px
    }

    private fun psychedelicColorAt(offsetDeg: Float, nowMs: Long): Int {
        val hue = (((nowMs % 3200L) / 3200f) * 360f + offsetDeg) % 360f
        return Color.HSVToColor(floatArrayOf(hue, 0.92f, 1f))
    }

    private fun ensurePsychedelicShader(w: Float) {
        val span = max(240f, w * 0.9f)
        if (psyShader == null || kotlin.math.abs(span - psyShaderSpan) > 20f) {
            psyShaderSpan = span
            val cols = intArrayOf(
                Color.parseColor("#FF2A6D"),
                Color.parseColor("#F9C80E"),
                Color.parseColor("#00FF9D"),
                Color.parseColor("#00E5FF"),
                Color.parseColor("#9D4EDD"),
                Color.parseColor("#FF2A6D")
            )
            psyShader = LinearGradient(0f, 0f, span, 0f, cols, null, Shader.TileMode.REPEAT)
        }
    }

    private fun spawnExitEffect() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 20f || h <= 20f) return
        val d = resources.displayMetrics.density
        ensureWrappedLayout(w, d)
        val lines = if (wrappedLines.isNotEmpty()) wrappedLines else listOf(currentLine)
        val textPx = fittedTextPx.coerceAtLeast(12f * d)
        paintBase.textSize = textPx
        val lineStep = textPx * 1.15f
        val topBaseY = computeTopBaselineY(h, d, lines.size, nextLine.isNotBlank(), textPx)
        val activeCol = runCatching { Color.parseColor(activeColorHex) }.getOrElse { Color.parseColor("#2DE2E6") }

        val rng = Random.Default
        val nowMs = SystemClock.uptimeMillis()
        if (exitGlyphs.size > 48) exitGlyphs.clear()

        // Muestrear máx ~34 partículas en total para mantener 60fps estables
        val totalChars = lines.sumOf { it.length }.coerceAtLeast(1)
        val stride = max(1, totalChars / 34)
        var globalIdx = 0

        lines.forEachIndexed { li, lineTxt ->
            val lineY = topBaseY + li * lineStep
            val totalW = paintBase.measureText(lineTxt).coerceAtMost(w - 36f * d)
            val startX = w * 0.5f - totalW * 0.5f
            val chars = lineTxt.toCharArray()
            val stepX = if (chars.isNotEmpty()) totalW / chars.size else 12f * d

            var ci = 0
            while (ci < chars.size) {
                val end = min(chars.size, ci + stride)
                val piece = String(chars, ci, end - ci).trim()
                if (piece.isNotEmpty()) {
                    val cx = startX + (ci + (end - ci) * 0.5f) * stepX
                    val glyphCol = if (psychedelicEnabled) psychedelicColorAt(globalIdx * 24f, nowMs) else activeCol
                    when (exitFxMode) {
                        "FALL" -> exitGlyphs.add(
                            ExitGlyph(
                                ch = piece,
                                x = cx,
                                y = lineY,
                                vx = rng.nextFloat() * 65f * d - 32.5f * d,
                                vy = -(35f + rng.nextFloat() * 55f) * d,
                                rot = 0f,
                                vrot = (rng.nextFloat() - 0.5f) * 300f,
                                scale = 1f,
                                alpha = 1f,
                                color = glyphCol
                            )
                        )
                        "EXPLODE" -> {
                            val angle = rng.nextFloat() * (Math.PI.toFloat() * 2f)
                            val speed = (105f + rng.nextFloat() * 190f) * d
                            exitGlyphs.add(
                                ExitGlyph(
                                    ch = piece,
                                    x = cx,
                                    y = lineY,
                                    vx = cos(angle) * speed,
                                    vy = sin(angle) * speed - 35f * d,
                                    rot = 0f,
                                    vrot = (rng.nextFloat() - 0.5f) * 480f,
                                    scale = 1.06f,
                                    alpha = 1f,
                                    color = glyphCol
                                )
                            )
                        }
                        "SLIDE" -> exitGlyphs.add(
                            ExitGlyph(
                                ch = piece,
                                x = cx,
                                y = lineY,
                                vx = (rng.nextFloat() - 0.5f) * 14f * d,
                                vy = -(80f + globalIdx * 1.8f) * d,
                                rot = 0f,
                                vrot = 0f,
                                scale = 0.96f,
                                alpha = 1f,
                                color = glyphCol
                            )
                        )
                    }
                    globalIdx++
                }
                ci += stride
            }
        }
        lastFrameMs = nowMs
    }

    private fun computeTopBaselineY(h: Float, d: Float, lineCount: Int, hasNext: Boolean, textPx: Float): Float {
        val lineStep = textPx * 1.15f
        val nextH = if (hasNext) (textPx * 0.72f).coerceAtLeast(16f * d) else 0f
        val totalBlockH = (lineCount - 1) * lineStep + nextH
        return when (posMode) {
            "TOP" -> max(58f * d + textPx, 78f * d)
            "CENTER" -> (h * 0.52f) - totalBlockH * 0.4f
            else -> (h - 58f * d) - totalBlockH
        }.coerceIn(48f * d + textPx, h - 24f * d - totalBlockH)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (visibility != VISIBLE) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 20f || h <= 20f) return

        val now = SystemClock.uptimeMillis()
        val d = resources.displayMetrics.density
        val shadowCol = if (isDark) Color.argb(185, 6, 4, 14) else Color.argb(165, 248, 246, 255)

        if (currentLine.isNotBlank()) {
            ensureWrappedLayout(w, d)
            val lines = wrappedLines
            if (lines.isNotEmpty()) {
                val textPx = fittedTextPx
                val nextPx = (textPx * 0.62f).coerceIn(11f * d, 22f * d)
                paintShadow.textSize = textPx
                paintBase.textSize = textPx
                paintActive.textSize = textPx
                paintGlow.textSize = textPx
                paintNext.textSize = nextPx

                val baseActiveCol = runCatching { Color.parseColor(activeColorHex) }.getOrElse { Color.parseColor("#2DE2E6") }
                val baseCol = if (isDark) Color.argb(160, 235, 232, 255) else Color.argb(160, 25, 20, 44)

                paintShadow.color = shadowCol
                paintBase.color = baseCol

                if (psychedelicEnabled) {
                    ensurePsychedelicShader(w)
                    val shift = ((now % 3200L) / 3200f) * psyShaderSpan
                    shaderMatrix.setTranslate(-shift, 0f)
                    psyShader?.setLocalMatrix(shaderMatrix)
                    paintActive.shader = psyShader
                    paintGlow.shader = psyShader
                    paintGlow.strokeWidth = (if (glowEnabled) 4.8f else 2.6f) * d
                    paintGlow.alpha = if (glowEnabled) 135 else 85
                } else {
                    paintActive.shader = null
                    paintGlow.shader = null
                    paintActive.color = if (glowEnabled) Color.WHITE else baseActiveCol
                    paintGlow.color = baseActiveCol
                    paintGlow.strokeWidth = (4.4f + highLevel * 2.4f) * d
                    paintGlow.alpha = if (glowEnabled) 135 else 0
                }

                paintNext.color = if (psychedelicEnabled) {
                    val nc = psychedelicColorAt(160f, now)
                    Color.argb(185, Color.red(nc), Color.green(nc), Color.blue(nc))
                } else if (isDark) {
                    Color.argb(150, 200, 195, 230)
                } else {
                    Color.argb(150, 55, 45, 85)
                }

                val cx = w * 0.5f
                val lineStep = textPx * 1.15f
                val topBaseY = computeTopBaselineY(h, d, lines.size, nextLine.isNotBlank(), textPx)

                // Escala acotada por frecuencias para no salirse de los bordes
                val sx = if (freqAnimEnabled) (0.95f + midLevel * 0.20f + bassLevel * 0.08f) else 1f
                val sy = if (freqAnimEnabled) (0.94f + bassLevel * 0.36f - midLevel * 0.06f) else 1f
                val bounceY = if (freqAnimEnabled) (-bassLevel * 5f * d) else 0f

                canvas.save()
                canvas.translate(0f, bounceY)
                canvas.scale(sx, sy, cx, topBaseY)

                val nLines = lines.size
                for (li in lines.indices) {
                    val ln = lines[li]
                    val ly = topBaseY + li * lineStep
                    val lineProg = ((sweepProgress * nLines) - li).coerceIn(0f, 1f)
                    val lineW = paintBase.measureText(ln)
                    val splitX = (cx - lineW * 0.5f) + lineW * lineProg

                    // Sombra rápida sin blur gaussiano
                    canvas.drawText(ln, cx, ly + 1.5f * d, paintShadow)
                    canvas.drawText(ln, cx, ly, paintBase)

                    if (lineProg > 0.005f) {
                        canvas.save()
                        canvas.clipRect(0f, ly - textPx * 1.1f, splitX, ly + textPx * 0.35f)
                        if (glowEnabled || psychedelicEnabled) {
                            canvas.drawText(ln, cx, ly, paintGlow)
                        }
                        canvas.drawText(ln, cx, ly, paintActive)
                        canvas.restore()
                    }
                }

                if (nextLine.isNotBlank()) {
                    val maxNextW = max(60f * d, w - 36f * d)
                    val cnt = paintNext.breakText(nextLine, true, maxNextW, null)
                    val shownNext = if (cnt < nextLine.length && cnt > 2) nextLine.substring(0, cnt - 1) + "…" else nextLine.substring(0, cnt)
                    val nextY = topBaseY + (nLines - 1) * lineStep + (textPx * 0.88f).coerceAtLeast(18f * d)
                    canvas.drawText(shownNext, cx, nextY + 1f * d, paintShadow)
                    canvas.drawText(shownNext, cx, nextY, paintNext)
                }
                canvas.restore()

                if (psychedelicEnabled) {
                    postInvalidateOnAnimation()
                }
            }
        }

        // Animar partículas/letras de salida sin setShadowLayer (máxima fluidez GPU)
        if (exitGlyphs.isNotEmpty()) {
            val dt = ((now - lastFrameMs).coerceIn(8L, 45L)) / 1000f
            lastFrameMs = now
            val gravity = when (exitFxMode) {
                "EXPLODE" -> 280f * d
                "SLIDE" -> -40f * d
                else -> 420f * d
            }
            val basePx = fittedTextPx.coerceAtLeast(14f * d)
            val it = exitGlyphs.iterator()
            while (it.hasNext()) {
                val g = it.next()
                g.vy += gravity * dt
                g.x += g.vx * dt
                g.y += g.vy * dt
                g.rot += g.vrot * dt
                g.alpha -= dt * (if (exitFxMode == "SLIDE") 1.45f else 1.0f)
                if (g.alpha <= 0.02f || g.y > h + 40f * d || g.y < -40f * d) {
                    it.remove()
                    continue
                }
                paintParticle.textSize = basePx * g.scale
                paintParticle.color = Color.argb(
                    (g.alpha * 255).toInt().coerceIn(0, 255),
                    Color.red(g.color),
                    Color.green(g.color),
                    Color.blue(g.color)
                )
                canvas.save()
                canvas.translate(g.x, g.y)
                if (g.rot != 0f) canvas.rotate(g.rot)
                canvas.drawText(g.ch, 0f, 0f, paintParticle)
                canvas.restore()
            }
            if (exitGlyphs.isNotEmpty()) {
                postInvalidateOnAnimation()
            }
        }
    }
}
