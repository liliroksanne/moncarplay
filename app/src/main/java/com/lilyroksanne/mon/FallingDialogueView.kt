package com.lilyroksanne.mon

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import kotlin.math.ceil
import kotlin.random.Random

/**
 * Overlay de diálogo estilo terminal (mismo UX/UI que el escáner LilyXM7)
 * para mensajes Ping-Pong y eventos sobre el avatar en MonCarPlay.
 */
class FallingDialogueView(context: Context) : View(context) {

    private data class Glyph(
        val ch: String,
        val baseX: Float,
        val baseY: Float,
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        var rot: Float,
        var vRot: Float,
        var alpha: Float,
        var startDelayMs: Long
    )

    private var darkMode = false
    private var headerText = ""
    private var bodyText = ""
    private val glyphs = mutableListOf<Glyph>()
    private val fallingGlyphs = mutableListOf<Glyph>()
    private val cardRect = RectF()

    private var state = STATE_IDLE
    private var stateStartMs = 0L
    private var lastFrameMs = 0L
    private var revealChars = 0
    private var holdDurationMs = 3600L
    private var pingPongMode = false
    private val avatarAsciiRamp = " .:-=+*#%@AYys"

    private val density = resources.displayMetrics.density

    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
    }
    private val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textSize = 11.5f * density
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textSize = 13.5f * density
    }

    init {
        isClickable = false
        isFocusable = false
        visibility = GONE
        applyColors()
    }

    fun setDarkMode(dark: Boolean) {
        darkMode = dark
        applyColors()
        invalidate()
    }

    private fun applyColors() {
        if (darkMode) {
            cardPaint.color = Color.argb(215, 11, 9, 20)
            borderPaint.color = Color.parseColor("#39E5B6")
            headerPaint.color = Color.parseColor("#39E5B6")
            textPaint.color = Color.parseColor("#E9E4FF")
        } else {
            cardPaint.color = Color.argb(224, 246, 243, 255)
            borderPaint.color = Color.parseColor("#0A9C6D")
            headerPaint.color = Color.parseColor("#0A9C6D")
            textPaint.color = Color.parseColor("#19142C")
        }
    }

    private fun launchExplosion(list: List<Glyph>, instant: Boolean) {
        val cx = if (cardRect.width() > 0f) cardRect.centerX() else width * 0.5f
        for (g in list) {
            val dx = g.baseX - cx
            g.startDelayMs = if (instant) 0L else Random.nextLong(0L, 140L)
            g.vx = dx * 1.45f + (Random.nextFloat() * 240f - 120f) * density
            g.vy = -(Random.nextFloat() * 230f + 190f) * density
            g.vRot = (Random.nextFloat() * 520f - 260f)
        }
    }

    fun showPingPongFromScanner(title: String, body: String) {
        val cleanBody = body.replace("\r", "").trim()
        if (cleanBody.isEmpty()) return
        if (state != STATE_IDLE && glyphs.isNotEmpty()) {
            val count = if (state == STATE_TYPING) revealChars.coerceIn(0, glyphs.size) else glyphs.size
            val prev = glyphs.subList(0, count).filter { it.alpha > 0.05f }
            launchExplosion(prev, instant = true)
            fallingGlyphs.addAll(prev)
        }
        pingPongMode = true
        textPaint.textSize = 18.0f * density
        textPaint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        headerText = "lily@vitara:~$ ${title.lowercase()}"
        bodyText = "> $cleanBody"
        revealChars = 0
        holdDurationMs = (2400L + cleanBody.length * 24L).coerceIn(2800L, 5200L)
        state = STATE_TYPING
        stateStartMs = SystemClock.uptimeMillis()
        lastFrameMs = stateStartMs
        glyphs.clear()
        visibility = VISIBLE
        if (width > 0 && height > 0) buildGlyphLayout(width, height)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0 && state != STATE_IDLE && glyphs.isEmpty()) {
            buildGlyphLayout(w, h)
        }
    }

    private fun buildGlyphLayout(totalW: Int, totalH: Int) {
        glyphs.clear()
        val padH = 12f * density
        val padV = 9f * density
        val marginH = 12f * density
        val bottomMargin = 14f * density
        val maxBoxW = (totalW - marginH * 2f).coerceAtLeast(120f * density)
        val innerW = (maxBoxW - padH * 2f).coerceAtLeast(80f * density)

        val headerHeight = 15f * density
        val lineHeight = textPaint.fontSpacing.coerceAtLeast(15f * density)

        val lines = wrapLines(bodyText, innerW)
        val boxH = padV * 2f + headerHeight + 4f * density + lines.size * lineHeight
        val topY = (totalH - boxH - bottomMargin).coerceAtLeast(8f * density)
        cardRect.set(marginH, topY, totalW - marginH, topY + boxH)

        val startX = cardRect.left + padH
        var baselineY = cardRect.top + padV + headerHeight + 4f * density - textPaint.ascent()

        for (line in lines) {
            var cursorX = startX
            for (ch in line) {
                val s = ch.toString()
                val cw = textPaint.measureText(s)
                if (!ch.isWhitespace()) {
                    glyphs.add(
                        Glyph(
                            ch = s,
                            baseX = cursorX,
                            baseY = baselineY,
                            x = cursorX,
                            y = baselineY,
                            vx = 0f,
                            vy = 0f,
                            rot = 0f,
                            vRot = 0f,
                            alpha = 1f,
                            startDelayMs = 0L
                        )
                    )
                }
                cursorX += cw
            }
            baselineY += lineHeight
        }
    }

    private fun wrapLines(text: String, maxWidth: Float): List<String> {
        val out = mutableListOf<String>()
        for (rawLine in text.split('\n')) {
            val words = rawLine.split(' ')
            var current = StringBuilder()
            for (w in words) {
                val candidate = if (current.isEmpty()) w else "$current $w"
                if (textPaint.measureText(candidate) <= maxWidth) {
                    current.clear()
                    current.append(candidate)
                } else {
                    if (current.isNotEmpty()) {
                        out.add(current.toString())
                        current.clear()
                    }
                    if (textPaint.measureText(w) <= maxWidth) {
                        current.append(w)
                    } else {
                        val chunk = StringBuilder()
                        for (c in w) {
                            chunk.append(c)
                            if (textPaint.measureText(chunk.toString()) > maxWidth && chunk.length > 1) {
                                out.add(chunk.substring(0, chunk.length - 1))
                                chunk.delete(0, chunk.length - 1)
                            }
                        }
                        if (chunk.isNotEmpty()) current.append(chunk)
                    }
                }
            }
            if (current.isNotEmpty()) out.add(current.toString())
        }
        return if (out.isEmpty()) listOf("") else out
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        if (state != STATE_IDLE && glyphs.isEmpty() && bodyText.isNotEmpty()) {
            buildGlyphLayout(width, height)
        }

        val now = SystemClock.uptimeMillis()
        val dt = ((now - lastFrameMs).coerceIn(1L, 50L)) / 1000f
        lastFrameMs = now
        val gravity = 720f * density
        val maxFallY = height.toFloat() + 40f * density
        var needNextFrame = false

        if (fallingGlyphs.isNotEmpty()) {
            val it = fallingGlyphs.iterator()
            while (it.hasNext()) {
                val g = it.next()
                g.vy += gravity * dt
                g.x += g.vx * dt
                g.y += g.vy * dt
                g.rot += g.vRot * dt
                if (g.y > height * 0.72f && g.vy > 0f) {
                    g.alpha = (1f - (g.y - height * 0.72f) / (height * 0.28f).coerceAtLeast(1f)).coerceIn(0f, 1f)
                }
                if (g.y < maxFallY && g.alpha > 0.02f && g.x > -40f && g.x < width + 40f) {
                    needNextFrame = true
                    textPaint.alpha = (g.alpha * 255f).toInt().coerceIn(0, 255)
                    canvas.save()
                    canvas.rotate(g.rot, g.x, g.y)
                    canvas.drawText(g.ch, g.x, g.y, textPaint)
                    canvas.restore()
                } else {
                    it.remove()
                }
            }
        }

        if (state != STATE_IDLE && glyphs.isNotEmpty()) {
            when (state) {
                STATE_TYPING -> {
                    val elapsed = now - stateStartMs
                    val totalChars = glyphs.size
                    revealChars = ceil(elapsed / 1000f * 55f).toInt().coerceAtMost(totalChars)
                    drawCardBackdrop(canvas, 1f)
                    drawHeader(canvas, 1f)
                    textPaint.alpha = 255
                    for (i in 0 until revealChars) {
                        val g = glyphs[i]
                        canvas.drawText(g.ch, g.baseX, g.baseY, textPaint)
                    }
                    if (revealChars >= totalChars) {
                        state = STATE_HOLDING
                        stateStartMs = now
                    }
                    needNextFrame = true
                }
                STATE_HOLDING -> {
                    val elapsed = now - stateStartMs
                    drawCardBackdrop(canvas, 1f)
                    drawHeader(canvas, 1f)
                    val camoWindow = (holdDurationMs - elapsed).coerceAtLeast(0L)
                    val camoRatio = if (camoWindow < 480L) (1f - camoWindow / 480f) * 0.45f else 0f
                    val baseColor = textPaint.color
                    for (g in glyphs) {
                        if (camoRatio > 0f && Random.nextFloat() < camoRatio) {
                            textPaint.color = if (Random.nextBoolean()) Color.parseColor("#FF2A6D") else Color.parseColor("#2DE2E6")
                            textPaint.alpha = 235
                            val ch = avatarAsciiRamp[Random.nextInt(1, avatarAsciiRamp.length)].toString()
                            canvas.drawText(ch, g.baseX, g.baseY, textPaint)
                        } else {
                            textPaint.color = baseColor
                            textPaint.alpha = 255
                            canvas.drawText(g.ch, g.baseX, g.baseY, textPaint)
                        }
                    }
                    textPaint.color = baseColor
                    if (elapsed >= holdDurationMs) {
                        state = STATE_DISMANTLE
                        stateStartMs = now
                    }
                    needNextFrame = true
                }
                STATE_DISMANTLE -> {
                    val elapsed = now - stateStartMs
                    val t = (elapsed / 300f).coerceIn(0f, 1f)
                    drawDismantledCard(canvas, t)
                    drawHeader(canvas, 1f - t)
                    val baseColor = textPaint.color
                    for (g in glyphs) {
                        if (Random.nextFloat() < (0.35f + t * 0.55f)) {
                            textPaint.color = if (Random.nextBoolean()) Color.parseColor("#FF2A6D") else Color.parseColor("#2DE2E6")
                            textPaint.alpha = 240
                            val ch = avatarAsciiRamp[Random.nextInt(1, avatarAsciiRamp.length)].toString()
                            canvas.drawText(ch, g.baseX, g.baseY, textPaint)
                        } else {
                            textPaint.color = baseColor
                            textPaint.alpha = 255
                            canvas.drawText(g.ch, g.baseX, g.baseY, textPaint)
                        }
                    }
                    textPaint.color = baseColor
                    if (t >= 1f) {
                        launchExplosion(glyphs, instant = false)
                        state = STATE_FALLING
                        stateStartMs = now
                    }
                    needNextFrame = true
                }
                STATE_FALLING -> {
                    val elapsed = now - stateStartMs
                    var anyAlive = false
                    for (g in glyphs) {
                        if (elapsed < g.startDelayMs) {
                            anyAlive = true
                            textPaint.alpha = 255
                            canvas.drawText(g.ch, g.baseX, g.baseY, textPaint)
                            continue
                        }
                        g.vy += gravity * dt
                        g.x += g.vx * dt
                        g.y += g.vy * dt
                        g.rot += g.vRot * dt
                        if (g.y > height * 0.72f && g.vy > 0f) {
                            g.alpha = (1f - (g.y - height * 0.72f) / (height * 0.28f).coerceAtLeast(1f)).coerceIn(0f, 1f)
                        }
                        if (g.y < maxFallY && g.alpha > 0.02f && g.x > -40f && g.x < width + 40f) {
                            anyAlive = true
                            textPaint.alpha = (g.alpha * 255f).toInt().coerceIn(0, 255)
                            canvas.save()
                            canvas.rotate(g.rot, g.x, g.y)
                            canvas.drawText(g.ch, g.x, g.y, textPaint)
                            canvas.restore()
                        }
                    }
                    if (anyAlive) {
                        needNextFrame = true
                    } else {
                        state = STATE_IDLE
                        glyphs.clear()
                    }
                }
            }
        }

        if (needNextFrame) {
            postInvalidateOnAnimation()
        } else if (state == STATE_IDLE && fallingGlyphs.isEmpty()) {
            visibility = GONE
        }
    }

    private fun drawDismantledCard(canvas: Canvas, t: Float) {
        val prevCardAlpha = cardPaint.alpha
        val prevBorderAlpha = borderPaint.alpha
        cardPaint.alpha = (prevCardAlpha * (1f - t)).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(cardRect, 8f * density, 8f * density, cardPaint)
        borderPaint.alpha = (prevBorderAlpha * (1f - t)).toInt().coerceIn(0, 255)
        val spread = 24f * density * t

        canvas.save()
        canvas.translate(0f, -spread * 1.1f)
        canvas.rotate(-5f * t, cardRect.centerX(), cardRect.top)
        canvas.drawLine(cardRect.left, cardRect.top, cardRect.right, cardRect.top, borderPaint)
        canvas.restore()

        canvas.save()
        canvas.translate(0f, spread * 0.7f)
        canvas.rotate(6f * t, cardRect.centerX(), cardRect.bottom)
        canvas.drawLine(cardRect.left, cardRect.bottom, cardRect.right, cardRect.bottom, borderPaint)
        canvas.restore()

        canvas.save()
        canvas.translate(-spread, 0f)
        canvas.rotate(-8f * t, cardRect.left, cardRect.centerY())
        canvas.drawLine(cardRect.left, cardRect.top, cardRect.left, cardRect.bottom, borderPaint)
        canvas.restore()

        canvas.save()
        canvas.translate(spread, 0f)
        canvas.rotate(8f * t, cardRect.right, cardRect.centerY())
        canvas.drawLine(cardRect.right, cardRect.top, cardRect.right, cardRect.bottom, borderPaint)
        canvas.restore()

        cardPaint.alpha = prevCardAlpha
        borderPaint.alpha = prevBorderAlpha
    }

    private fun drawCardBackdrop(canvas: Canvas, alphaFactor: Float) {
        val prevCardAlpha = cardPaint.alpha
        val prevBorderAlpha = borderPaint.alpha
        cardPaint.alpha = (prevCardAlpha * alphaFactor).toInt().coerceIn(0, 255)
        borderPaint.alpha = (prevBorderAlpha * alphaFactor).toInt().coerceIn(0, 255)
        val r = 8f * density
        canvas.drawRoundRect(cardRect, r, r, cardPaint)
        canvas.drawRoundRect(cardRect, r, r, borderPaint)
        cardPaint.alpha = prevCardAlpha
        borderPaint.alpha = prevBorderAlpha
    }

    private fun drawHeader(canvas: Canvas, alphaFactor: Float) {
        headerPaint.alpha = (255f * alphaFactor).toInt().coerceIn(0, 255)
        val x = cardRect.left + 12f * density
        val y = cardRect.top + 10f * density - headerPaint.ascent()
        canvas.drawText(headerText, x, y, headerPaint)
    }

    companion object {
        private const val STATE_IDLE = 0
        private const val STATE_TYPING = 1
        private const val STATE_HOLDING = 2
        private const val STATE_DISMANTLE = 3
        private const val STATE_FALLING = 4
    }
}
