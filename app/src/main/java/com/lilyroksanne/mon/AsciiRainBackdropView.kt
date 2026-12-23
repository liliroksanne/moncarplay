package com.lilyroksanne.mon

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random

/**
 * Fondo ASCII estilo video musical para toda la app:
 * - Ruido ASCII constante cubriendo toda la pantalla cuando no hay Ã¡lbum o entre transiciones.
 * - Cuando hay galerÃ­a de fotos (Ã¡lbumes + artista), intercala cada ~7s entre:
 *   1) Foto en ASCII a PANTALLA COMPLETA (center-crop, auto-contraste nÃ­tido, revelÃ¡ndose poco a poco)
 *   2) Disco de Vinilo ASCII girando y rebotando en modo ping-pong.
 */
internal class AsciiRainBackdropView(context: Context) : View(context) {

    private data class Drop(
        var x: Float,
        var y: Float,
        var speed: Float,
        var glyphIdx: Int,
        var colorVariant: Int
    )

    private val idleGlyphs = arrayOf("·", ".", ":", "◆", "+")
    private val musicGlyphs = arrayOf("♪", "♫", "◆", "0", "1", "*", "+", ":")
    private var asciiRamp = " .:-=+*#%@AY"
    private var noiseChars = " .:-=+*#%@01"

    fun setAsciiSymbolPreset(presetOrChars: String) {
        val clean = presetOrChars.trim()
        when (clean.uppercase(java.util.Locale.ROOT)) {
            "CLASSIC", "" -> {
                asciiRamp = " .:-=+*#%@AY"
                noiseChars = " .:-=+*#%@01"
            }
            "CYBER" -> {
                asciiRamp = " .░▒▓█╬╠╣║═╔"
                noiseChars = " ░▒▓█╬╠╣║═01"
            }
            "RUNES" -> {
                asciiRamp = " ·:∴∵ΨΩΔΛΣΦΘ"
                noiseChars = " ΨΩΔΛΣΦΘΞЖЯ"
            }
            "KATANA" -> {
                asciiRamp = " .･ｰｱｲｳｴｵｶｷｸ"
                noiseChars = " ｱｲｳｴｵｶｷｸｹｺ01"
            }
            "HEARTS" -> {
                asciiRamp = " ·.∘○✦★✧♣♦♥♠"
                noiseChars = " ♥♦♣♠★☆✦✧✿"
            }
            "BINARY" -> {
                asciiRamp = " .,:;010101#"
                noiseChars = " 01010101#@"
            }
            else -> {
                val base = clean.filter { !it.isWhitespace() }.ifEmpty { "@#%*" }
                asciiRamp = " $base"
                noiseChars = " $base"
            }
        }
        invalidate()
    }
    /** Cada cuánto se redibuja. Cubre toda la pantalla: a la velocidad del monitor se comía el procesador del estéreo. */
    var frameMs = 66L
    private val drops = mutableListOf<Drop>()
    private val rng = Random(42)

    private var isDark = false
    private var playing = false
    private var tempoFactor = 1.0f
    private var weatherRain = false
    private var weatherNight = false
    private var lightningUntilMs = 0L
    private var lastFrameNs = 0L

    fun setWeatherMode(rain: Boolean, night: Boolean) {
        weatherRain = rain
        weatherNight = night
        invalidate()
    }

    @Volatile
    private var fullGrids: List<Array<IntArray>> = emptyList()
    @Volatile
    private var vinylGrids: List<Array<IntArray>> = emptyList()
    private var fullCols = 0
    private var fullRows = 0
    private var fullRowBuf = CharArray(0)

    /** Una galería así de larga son cuadros de un video: van más rápido y casi sin vinilo. */
    private fun isVideo(photos: Int) = photos > 7
    private fun isVinylStep(photos: Int) = if (isVideo(photos)) sceneStep % 5 == 4 else sceneStep % 2 == 1

    private var sceneStep = 0 // ver isVinylStep: pantalla completa o vinilo ping-pong
    private var activePhotoIdx = 0
    private var lastSceneSwitchMs = 0L
    private var coverRevealStartMs = 0L

    private val vinylCols = 34
    private val vinylRows = 26
    private var vinylRowBuf = CharArray(vinylCols)

    private var posX = 80f
    private var posY = 180f
    private var velX = 56f
    private var velY = 40f
    private var spinDeg = 0f

    private var noiseCols = 0
    private var noiseRows = 0
    private var noiseRowBuf = CharArray(0)
    @Volatile
    private var pendingGallery: List<Bitmap> = emptyList()

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textAlign = Paint.Align.CENTER
    }
    private val paintNoise = Paint().apply {
        typeface = Typeface.MONOSPACE
        isAntiAlias = false
    }
    private val paintFull = Paint().apply {
        typeface = Typeface.MONOSPACE
        isAntiAlias = false
    }
    private val paintVinyl = Paint().apply {
        typeface = Typeface.MONOSPACE
        isAntiAlias = false
    }

    init {
        isClickable = false
        isFocusable = false
        paint.textSize = 13f * resources.displayMetrics.density
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) invalidate()
    }

    private var tints = intArrayOf(0, 0, 0)

    fun setPalette(p: MonPalette) {
        isDark = p.dark
        tints = intArrayOf(p.hot, p.accent, p.avatar)
        invalidate()
    }

    fun setMusicState(isPlaying: Boolean, trackTitle: String) {
        playing = isPlaying
        val hash = abs(trackTitle.hashCode())
        tempoFactor = if (isPlaying) 0.9f + (hash % 7) * 0.16f else 0.35f
        invalidate()
    }

    fun setAlbumGallery(bitmaps: List<Bitmap>) {
        pendingGallery = bitmaps
        if (bitmaps.isEmpty()) {
            fullGrids = emptyList()
            vinylGrids = emptyList()
            invalidate()
            return
        }
        rebuildGallery(bitmaps, width, height)
    }

    fun setAlbumCover(bmp: Bitmap?) {
        setAlbumGallery(if (bmp != null) listOf(bmp) else emptyList())
    }

    private fun toAutoContrastGrid(src: Bitmap, cols: Int, rows: Int, isCircleVinyl: Boolean): Array<IntArray> {
        val scaled = Bitmap.createScaledBitmap(src, cols, rows, true)
        val rawGrays = IntArray(cols * rows)
        var minG = 255
        var maxG = 0
        for (y in 0 until rows) {
            for (x in 0 until cols) {
                val p = scaled.getPixel(x, y)
                val g = (((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 150 + (p and 0xFF) * 29) shr 8
                rawGrays[y * cols + x] = g
                if (g < minG) minG = g
                if (g > maxG) maxG = g
            }
        }
        if (scaled !== src && !scaled.isRecycled) scaled.recycle()

        val rampLen = asciiRamp.length
        val span = (maxG - minG).coerceAtLeast(28)
        val grid = Array(rows) { IntArray(cols) }
        val cx = (cols - 1) * 0.5f
        val cy = (rows - 1) * 0.5f

        for (y in 0 until rows) {
            for (x in 0 until cols) {
                if (isCircleVinyl) {
                    val nx = (x - cx) / cx
                    val ny = (y - cy) / cy
                    val dist = hypot(nx.toDouble(), ny.toDouble()).toFloat()
                    if (dist > 1.0f || dist < 0.13f) {
                        grid[y][x] = -1
                        continue
                    } else if (dist > 0.84f) {
                        grid[y][x] = if (((dist * 30).toInt() % 2) == 0) 9 else 5
                        continue
                    }
                }
                val norm = ((rawGrays[y * cols + x] - minG) * 255) / span
                val idx = ((255 - norm) * (rampLen - 1)) / 255
                grid[y][x] = idx.coerceIn(if (isCircleVinyl) 1 else 0, rampLen - 1)
            }
        }
        return grid
    }

    private fun rebuildGallery(bitmaps: List<Bitmap>, w: Int, h: Int) {
        if (w <= 0 || h <= 0 || bitmaps.isEmpty()) return
        val fTextSz = (10.0f * resources.displayMetrics.density).coerceIn(12f, 28f)
        paintFull.textSize = fTextSz
        val fCharW = paintFull.measureText("W").coerceAtLeast(5f)
        val fCellH = (fTextSz * 1.12f).coerceAtLeast(7f)
        val fCols = (w / fCharW).toInt().coerceIn(32, 92)
        val fRows = (h / fCellH).toInt().coerceIn(42, 120)

        thread(name = "AlbumVideoAscii") {
            val fList = ArrayList<Array<IntArray>>(bitmaps.size)
            val vList = ArrayList<Array<IntArray>>(bitmaps.size)
            val dstRatio = w.toFloat() / h.toFloat()

            for (src in bitmaps) {
                if (src.isRecycled) continue
                // 1. Pantalla completa (center-crop)
                val srcRatio = src.width.toFloat() / src.height.toFloat()
                val cw: Int
                val ch: Int
                val cx0: Int
                val cy0: Int
                if (srcRatio > dstRatio) {
                    ch = src.height
                    cw = (src.height * dstRatio).toInt().coerceIn(1, src.width)
                    cx0 = (src.width - cw) / 2
                    cy0 = 0
                } else {
                    cw = src.width
                    ch = (src.width / dstRatio).toInt().coerceIn(1, src.height)
                    cx0 = 0
                    cy0 = (src.height - ch) / 2
                }
                val cropped = Bitmap.createBitmap(src, cx0, cy0, cw, ch)
                fList.add(toAutoContrastGrid(cropped, fCols, fRows, isCircleVinyl = false))
                if (cropped !== src && !cropped.isRecycled) cropped.recycle()

                // 2. Vinilo cuadrado
                val side = minOf(src.width, src.height)
                val sq = Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
                vList.add(toAutoContrastGrid(sq, vinylCols, vinylRows, isCircleVinyl = true))
                if (sq !== src && !sq.isRecycled) sq.recycle()
            }

            post {
                fullCols = fCols
                fullRows = fRows
                if (fullRowBuf.size != fCols) fullRowBuf = CharArray(fCols)
                fullGrids = fList
                vinylGrids = vList
                sceneStep = 0
                activePhotoIdx = 0
                val now = SystemClock.elapsedRealtime()
                coverRevealStartMs = now
                lastSceneSwitchMs = now
                invalidate()
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        drops.clear()
        if (w <= 0 || h <= 0) return

        val textSz = (11.5f * resources.displayMetrics.density).coerceIn(14f, 34f)
        paintNoise.textSize = textSz
        val charW = paintNoise.measureText("W").coerceAtLeast(6f)
        val cellH = (textSz * 1.12f).coerceAtLeast(8f)
        noiseCols = (w / charW).toInt().coerceIn(28, 86)
        noiseRows = (h / cellH).toInt().coerceIn(36, 110)
        if (noiseRowBuf.size < noiseCols) noiseRowBuf = CharArray(noiseCols)

        val cols = (w / (24 * resources.displayMetrics.density)).toInt().coerceIn(10, 26)
        val stepX = w.toFloat() / cols
        for (i in 0 until cols) {
            drops.add(
                Drop(
                    x = stepX * i + stepX * 0.5f,
                    y = rng.nextFloat() * h,
                    speed = (28f + rng.nextFloat() * 44f) * resources.displayMetrics.density,
                    glyphIdx = rng.nextInt(musicGlyphs.size),
                    colorVariant = i % 3
                )
            )
        }
        posX = w * 0.25f
        posY = h * 0.28f
        if (pendingGallery.isNotEmpty()) rebuildGallery(pendingGallery, w, h)
        lastFrameNs = System.nanoTime()
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val now = System.nanoTime()
        val dt = ((now - lastFrameNs) / 1_000_000_000f).coerceIn(0.005f, 0.25f)
        lastFrameNs = now
        val nowMs = SystemClock.elapsedRealtime()

        val magentaTint = tints[0]
        val fGrids = fullGrids
        val vGrids = vinylGrids
        val hasAlbum = fGrids.isNotEmpty() && vGrids.isNotEmpty()

        if (hasAlbum && nowMs - lastSceneSwitchMs >= (if (isVideo(fGrids.size)) 4_000L else 7_000L)) {
            lastSceneSwitchMs = nowMs
            sceneStep++
            if (!isVinylStep(fGrids.size)) {
                activePhotoIdx = (activePhotoIdx + 1) % fGrids.size
                coverRevealStartMs = nowMs
            }
        }

        val showFullScreenScene = hasAlbum && !isVinylStep(fGrids.size) && fullCols > 0 && fullRows > 0 && fullRowBuf.size >= fullCols
        val showVinylScene = hasAlbum && isVinylStep(fGrids.size)

        if (showFullScreenScene) {
            // Escena A: Foto del álbum/artista en ASCII cubriendo TODA la pantalla vertical/horizontal sin dejar bordes vacíos
            val grid = fGrids[activePhotoIdx % fGrids.size]
            val elapsed = (nowMs - coverRevealStartMs).coerceAtLeast(0L)
            val revealRows = ((elapsed / 1800f).coerceIn(0f, 1f) * fullRows).toInt()
            val cellH = h / fullRows.toFloat()
            paintFull.textSize = (cellH / 1.08f).coerceIn(9f, 32f)
            paintFull.textScaleX = 1f
            val baseCharW = paintFull.measureText("W").coerceAtLeast(1f)
            paintFull.textScaleX = (w / (fullCols * baseCharW)).coerceIn(0.75f, 1.85f)
            val fAlpha = if (isDark) 98 else 76
            paintFull.color = Color.argb(fAlpha, Color.red(magentaTint), Color.green(magentaTint), Color.blue(magentaTint))

            val rampLen = asciiRamp.length
            val noiseLen = noiseChars.length
            for (y in 0 until fullRows.coerceAtMost(grid.size)) {
                val isAlbumRow = y < revealRows
                val row = grid[y]
                for (x in 0 until fullCols) {
                    if (isAlbumRow) {
                        val base = row[x]
                        if (base <= 0) {
                            fullRowBuf[x] = if (rng.nextFloat() < 0.06f) noiseChars[rng.nextInt(noiseLen)] else ' '
                        } else {
                            val jit = rng.nextInt(3) - 1
                            fullRowBuf[x] = asciiRamp[(base + jit).coerceIn(1, rampLen - 1)]
                        }
                    } else {
                        fullRowBuf[x] = if (rng.nextFloat() < 0.18f) noiseChars[rng.nextInt(noiseLen)] else ' '
                    }
                }
                canvas.drawText(fullRowBuf, 0, fullCols, 0f, y * cellH + cellH * 0.86f, paintFull)
            }
        } else {
            // Ruido ASCII constante en toda la pantalla (cuando no hay Ã¡lbum o durante escena de vinilo)
            if (noiseCols > 0 && noiseRows > 0 && noiseRowBuf.size >= noiseCols) {
                val cellH = h / noiseRows.toFloat()
                paintNoise.textSize = (cellH / 1.12f).coerceIn(10f, 34f)
                val nAlpha = if (isDark) 44 else 30
                paintNoise.color = Color.argb(nAlpha, Color.red(magentaTint), Color.green(magentaTint), Color.blue(magentaTint))
                val noiseLen = noiseChars.length
                for (y in 0 until noiseRows) {
                    for (x in 0 until noiseCols) {
                        noiseRowBuf[x] = if (rng.nextFloat() < 0.15f) noiseChars[rng.nextInt(noiseLen)] else ' '
                    }
                    canvas.drawText(noiseRowBuf, 0, noiseCols, 0f, y * cellH + cellH * 0.86f, paintNoise)
                }
            }
        }

        if (showVinylScene) {
            // Escena B: Vinilo ASCII nÃ­tido girando y rebotando en ping-pong
            val grid = vGrids[activePhotoIdx % vGrids.size]
            val vTextSz = (6.8f * resources.displayMetrics.density).coerceIn(10f, 22f)
            paintVinyl.textSize = vTextSz
            val vCharW = paintVinyl.measureText("W").coerceAtLeast(4f)
            val vCellH = vTextSz * 1.10f
            val discW = vinylCols * vCharW
            val discH = vinylRows * vCellH

            val speedMult = if (playing) 1.0f else 0.35f
            posX += velX * speedMult * dt
            posY += velY * speedMult * dt
            if (posX <= 8f) { posX = 8f; velX = abs(velX) }
            if (posX + discW >= w - 8f) { posX = (w - 8f - discW).coerceAtLeast(8f); velX = -abs(velX) }
            if (posY <= 24f) { posY = 24f; velY = abs(velY) }
            if (posY + discH >= h - 24f) { posY = (h - 24f - discH).coerceAtLeast(24f); velY = -abs(velY) }

            spinDeg = (spinDeg + (if (playing) 26f else 7f) * dt) % 360f

            val vAlpha = if (isDark) 138 else 112
            paintVinyl.color = Color.argb(vAlpha, Color.red(magentaTint), Color.green(magentaTint), Color.blue(magentaTint))

            canvas.save()
            canvas.rotate(spinDeg, posX + discW * 0.5f, posY + discH * 0.5f)
            val rampLen = asciiRamp.length
            for (y in 0 until vinylRows) {
                val row = grid[y]
                for (x in 0 until vinylCols) {
                    val v = row[x]
                    vinylRowBuf[x] = if (v < 0) ' ' else asciiRamp[v.coerceIn(0, rampLen - 1)]
                }
                canvas.drawText(vinylRowBuf, 0, vinylCols, posX, posY + y * vCellH + vCellH * 0.85f, paintVinyl)
            }
            canvas.restore()
        }

        // PartÃ­culas ASCII sutiles cayendo
        if (drops.isNotEmpty()) {
            val alpha = if (playing) (if (isDark) 58 else 38) else (if (isDark) 30 else 22)
            val glyphs = if (playing) musicGlyphs else idleGlyphs

            for (d in drops) {
                val baseColor = tints[d.colorVariant]
                paint.color = Color.argb(alpha, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))
                val ch = glyphs[d.glyphIdx % glyphs.size]
                canvas.drawText(ch, d.x, d.y, paint)

                d.y += d.speed * tempoFactor * dt
                if (weatherRain) d.x += d.speed * 0.25f * dt
                if (d.y > h + 24f) {
                    d.y = -12f
                    d.x = rng.nextFloat() * w
                    d.glyphIdx = rng.nextInt(glyphs.size)
                }
            }
        }
        if (weatherRain) {
            if (nowMs > lightningUntilMs && rng.nextFloat() < 0.0028f) {
                lightningUntilMs = nowMs + 110L
            }
            if (nowMs <= lightningUntilMs) {
                canvas.drawColor(Color.argb(34, 210, 235, 255))
            }
            val rainTint = if (weatherNight || isDark) Color.argb(72, 95, 210, 255) else Color.argb(55, 20, 115, 205)
            paint.color = rainTint
            val count = 18
            for (i in 0 until count) {
                val rx = rng.nextFloat() * w
                val ry = rng.nextFloat() * h
                canvas.drawText(if (i % 2 == 0) "/" else "|", rx, ry, paint)
            }
        }
        if (isShown) postInvalidateDelayed(frameMs)
    }
}

