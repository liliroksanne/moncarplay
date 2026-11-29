package com.lilyroksanne.mon

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.sin
import kotlin.random.Random

/**
 * Ultra-optimized Matrix ASCII avatar view built for limited CarPlay hardware.
 * Preserves ALL original animations (frame cycling, fade-in, Matrix shimmer,
 * analog modem glitch, bizarre idle glitch) in a clean austere mode:
 * - Row-batched canvas.drawText(charArray, 0, cols, ...) cuts draw calls by ~50x.
 * - Precomputes compact ByteArray luminance maps asynchronously off the UI thread.
 * - Zero allocations in onDraw() and austere ~9.5 FPS frame pacing.
 */
class MatrixSkullView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var matrixColor: Int = Color.parseColor("#8A2BE2")
        set(value) { field = value; updatePaints() }
    var skullColor: Int = Color.parseColor("#DA70D6")
        set(value) { field = value; updatePaints() }
    var matrixAlpha: Int = 85
        set(value) { field = value; updatePaints() }
    var skullAlpha: Int = 255
        set(value) { field = value; updatePaints() }

    var initialFadeDurationMillis: Long = 1400L
    var frameIntervalMillis: Long = 105L // ~9.5 FPS austere smooth Matrix animation
    var matrixChars: String = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789@#$%&*+|@-/\\<>"

    private var isModemSoundActive = false

    var minWaitSeconds: Float = 0.45f
    var maxWaitSeconds: Float = 0.95f

    private val asciiRamp = " .:-=+*#%@AYys"

    private val paintText = Paint().apply {
        typeface = Typeface.MONOSPACE
        isAntiAlias = false
        textSize = 32f
    }

    private val paintSkull = Paint().apply {
        typeface = Typeface.MONOSPACE
        isAntiAlias = false
        textSize = 32f
    }

    private val paintGlitch = Paint().apply {
        typeface = Typeface.MONOSPACE
        isAntiAlias = false
        textSize = 32f
        color = Color.WHITE
    }

    private var lastActivityTime = System.currentTimeMillis()
    private var isBizarreIdleGlitchActive = false
    private var bizarreGlitchEndTime = 0L

    private var frameResIds: List<Int> = emptyList()
    @Volatile
    private var grayMapsList: List<ByteArray> = emptyList()
    @Volatile
    private var gridRows = 0
    @Volatile
    private var gridCols = 0
    private var cachedCharHeight = 31.2f
    private var currentFrameIndex = 0

    // Preallocated row buffers for 1-call-per-row batch drawing (zero allocations in onDraw)
    private var matrixRowBuf = CharArray(0)
    private var skullRowBuf = CharArray(0)

    private val handler = Handler(Looper.getMainLooper())
    private val buildScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var buildJob: Job? = null
    private var viewCreationTime = System.currentTimeMillis()
    private var nextFrameSwitchTime = 0L

    private var wantsAnimation = false
    private var isLoopPosted = false

    private val runnable = object : Runnable {
        override fun run() {
            if (!isLoopPosted) return
            val now = System.currentTimeMillis()
            val maps = grayMapsList
            if (maps.isNotEmpty() && now >= nextFrameSwitchTime) {
                currentFrameIndex = (currentFrameIndex + 1) % maps.size
                val randomSeconds = Random.nextDouble(minWaitSeconds.toDouble(), maxWaitSeconds.toDouble())
                nextFrameSwitchTime = now + (randomSeconds * 1000).toLong()
            }
            invalidate()
            if (isLoopPosted) {
                handler.postDelayed(this, frameIntervalMillis)
            }
        }
    }

    init {
        updatePaints()
    }

    fun setAnimationRunning(running: Boolean) {
        wantsAnimation = running
        syncAnimationLoop()
    }

    private fun syncAnimationLoop() {
        val shouldRun = wantsAnimation && isAttachedToWindow && windowVisibility == VISIBLE && visibility == VISIBLE
        if (shouldRun && !isLoopPosted) {
            isLoopPosted = true
            handler.post(runnable)
        } else if (!shouldRun && isLoopPosted) {
            isLoopPosted = false
            handler.removeCallbacks(runnable)
        }
    }

    fun setModemSoundActive(active: Boolean) {
        isModemSoundActive = active
        resetIdleTimer()
    }

    fun resetIdleTimer() {
        lastActivityTime = System.currentTimeMillis()
        isBizarreIdleGlitchActive = false
        bizarreGlitchEndTime = 0L
    }

    private fun updatePaints() {
        paintText.color = matrixColor
        paintText.alpha = matrixAlpha
        paintSkull.color = skullColor
        paintSkull.alpha = skullAlpha
    }

    fun setCharacterSizePx(size: Float) {
        if (paintText.textSize == size) return
        grayMapsList = emptyList()
        paintText.textSize = size
        paintSkull.textSize = size
        paintGlitch.textSize = size
        scheduleAsyncBuild(width, height)
    }

    fun setImageFrames(resIds: List<Int>) {
        frameResIds = resIds.toList()
        grayMapsList = emptyList()
        currentFrameIndex = 0
        viewCreationTime = System.currentTimeMillis()
        nextFrameSwitchTime = viewCreationTime + 500L
        if (width > 0 && height > 0) {
            scheduleAsyncBuild(width, height)
        }
    }

    private fun scheduleAsyncBuild(w: Int, h: Int) {
        if (frameResIds.isEmpty() || w <= 0 || h <= 0) return
        val idsSnapshot = frameResIds
        val charW = paintText.measureText("W").coerceAtLeast(1f)
        val charH = (paintText.textSize * 1.2f).coerceAtLeast(1f)
        val targetCols = (w / charW).toInt().coerceIn(1, 90)
        val targetRows = (h / charH).toInt().coerceIn(1, 60)

        buildJob?.cancel()
        buildJob = buildScope.launch {
            val cacheByResId = HashMap<Int, ByteArray>()
            val result = ArrayList<ByteArray>(idsSnapshot.size)
            for (resId in idsSnapshot) {
                val existing = cacheByResId[resId]
                if (existing != null) {
                    result.add(existing)
                    continue
                }
                val drawable = ContextCompat.getDrawable(context, resId) ?: continue
                val bmp = drawable.toBitmap()
                val grayMap = buildGrayMap(bmp, targetCols, targetRows, charW, charH)
                cacheByResId[resId] = grayMap
                result.add(grayMap)
            }
            withContext(Dispatchers.Main) {
                cachedCharHeight = charH
                gridCols = targetCols
                gridRows = targetRows
                if (matrixRowBuf.size != targetCols) {
                    matrixRowBuf = CharArray(targetCols)
                    skullRowBuf = CharArray(targetCols)
                }
                grayMapsList = result
                invalidate()
            }
        }
    }

    private fun buildGrayMap(
        bmp: Bitmap,
        targetCols: Int,
        targetRows: Int,
        charW: Float,
        charH: Float
    ): ByteArray {
        val scale = minOf(
            targetCols * charW / bmp.width,
            targetRows * charH / bmp.height
        )
        val scaledWidth = (bmp.width * scale / charW).toInt().coerceIn(1, targetCols)
        val scaledHeight = (bmp.height * scale / charH).toInt().coerceIn(1, targetRows)

        val scaledBitmap = Bitmap.createScaledBitmap(bmp, scaledWidth, scaledHeight, true)
        val grayMap = ByteArray(targetRows * targetCols) { 0xFF.toByte() }
        val pixels = IntArray(scaledWidth * scaledHeight)
        try {
            scaledBitmap.getPixels(pixels, 0, scaledWidth, 0, 0, scaledWidth, scaledHeight)
            val offsetY = (targetRows - scaledHeight) / 2
            val offsetX = (targetCols - scaledWidth) / 2

            for (y in 0 until scaledHeight) {
                val rowOffset = (y + offsetY) * targetCols + offsetX
                val srcOffset = y * scaledWidth
                for (x in 0 until scaledWidth) {
                    val pixel = pixels[srcOffset + x]
                    val alpha = (pixel ushr 24) and 0xFF
                    if (alpha < 16) {
                        grayMap[rowOffset + x] = 0xFF.toByte()
                    } else {
                        val red = (pixel shr 16) and 0xFF
                        val green = (pixel shr 8) and 0xFF
                        val blue = pixel and 0xFF
                        val gray = (red * 77 + green * 150 + blue * 29) shr 8
                        grayMap[rowOffset + x] = gray.toByte()
                    }
                }
            }
        } finally {
            if (scaledBitmap !== bmp && !scaledBitmap.isRecycled) scaledBitmap.recycle()
        }
        return grayMap
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            scheduleAsyncBuild(w, h)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncAnimationLoop()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        syncAnimationLoop()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncAnimationLoop()
    }

    override fun onDraw(canvas: Canvas) {
        val maps = grayMapsList
        val rows = gridRows
        val cols = gridCols
        if (maps.isEmpty() || rows <= 0 || cols <= 0 || matrixRowBuf.size < cols) return

        if (currentFrameIndex >= maps.size) currentFrameIndex = 0
        val currentGrayMap = maps[currentFrameIndex]

        val currentTime = System.currentTimeMillis()
        val elapsed = currentTime - viewCreationTime
        val initialFadeFactor = (elapsed / initialFadeDurationMillis.toFloat()).coerceIn(0f, 1f)

        val idleMillis = currentTime - lastActivityTime
        val idleThresholdMillis = 27_000L

        if (idleMillis > idleThresholdMillis) {
            if (!isBizarreIdleGlitchActive && currentTime > bizarreGlitchEndTime) {
                if (Random.nextFloat() < 0.06f) {
                    isBizarreIdleGlitchActive = true
                    bizarreGlitchEndTime = currentTime + Random.nextLong(1000L, 2500L)
                }
            } else if (isBizarreIdleGlitchActive && currentTime > bizarreGlitchEndTime) {
                isBizarreIdleGlitchActive = false
                bizarreGlitchEndTime = currentTime + Random.nextLong(3500L, 7500L)
            }
        } else {
            isBizarreIdleGlitchActive = false
            bizarreGlitchEndTime = 0L
        }

        val charHeight = cachedCharHeight
        val rampLen = asciiRamp.length
        val matrixLen = matrixChars.length

        val analogInterferenceActive = isModemSoundActive && Random.nextFloat() < 0.4f
        val glitchBlockStartY = if (analogInterferenceActive) Random.nextInt(0, rows) else -1
        val glitchBlockHeight = if (analogInterferenceActive) Random.nextInt(2, 8) else 0
        val analogShift = if (analogInterferenceActive) (Random.nextFloat() * 64f - 32f) else 0f
        val useGlitchColor = analogInterferenceActive && Random.nextFloat() < 0.3f

        val bizarreInterferenceActive = isBizarreIdleGlitchActive && Random.nextFloat() < 0.12f
        val bizarreInvertMap = isBizarreIdleGlitchActive && Random.nextBoolean()
        val bizarreAsciiShift = if (isBizarreIdleGlitchActive) Random.nextInt(0, rampLen) else 0

        for (y in 0 until rows) {
            val isRowGlitched = analogInterferenceActive && y >= glitchBlockStartY && y < (glitchBlockStartY + glitchBlockHeight)
            val bizarreWaveShift = if (bizarreInterferenceActive) (sin(y / 5.0) * 32.0).toFloat() else 0f
            val rowShiftX = (if (isRowGlitched) analogShift else 0f) + bizarreWaveShift
            val posY = y * charHeight + charHeight
            val rowOffset = y * cols

            var hasMatrixChars = false
            var hasSkullChars = false

            for (x in 0 until cols) {
                if (Random.nextFloat() < 0.11f) {
                    matrixRowBuf[x] = matrixChars[Random.nextInt(matrixLen)]
                    hasMatrixChars = true
                } else {
                    matrixRowBuf[x] = ' '
                }

                val rawGray = currentGrayMap[rowOffset + x].toInt() and 0xFF
                val baseGray = if (bizarreInvertMap) 255 - rawGray else rawGray

                if (baseGray < 240) {
                    val noise = Random.nextInt(-5, 6)
                    val dynamicGray = (baseGray + noise).coerceIn(0, 255)
                    var index = (dynamicGray * (rampLen - 1)) / 255
                    if (isBizarreIdleGlitchActive) {
                        index = (index + bizarreAsciiShift) % rampLen
                    }

                    val constantInterference = if (Random.nextFloat() < 0.22f) 0.72f else 0.94f
                    val fadeGlitchFactor = if (isModemSoundActive && Random.nextFloat() < 0.7f) 0.15f else 1.0f
                    val bizarreFadeFactor = if (bizarreInterferenceActive && Random.nextFloat() < 0.45f) 0.0f else 1.0f
                    val combinedVisibility = initialFadeFactor * constantInterference * fadeGlitchFactor * bizarreFadeFactor

                    if (Random.nextFloat() < combinedVisibility) {
                        skullRowBuf[x] = asciiRamp[index]
                        hasSkullChars = true
                    } else {
                        skullRowBuf[x] = ' '
                    }
                } else {
                    skullRowBuf[x] = ' '
                }
            }

            if (hasMatrixChars) {
                canvas.drawText(matrixRowBuf, 0, cols, rowShiftX, posY, paintText)
            }
            if (hasSkullChars) {
                val activePaint = if (isRowGlitched && useGlitchColor) {
                    paintGlitch.color = if (Random.nextBoolean()) Color.WHITE else Color.RED
                    paintGlitch
                } else if (bizarreInterferenceActive) {
                    paintGlitch.color = if (Random.nextFloat() < 0.15f) 0xFF00FF41.toInt() else skullColor
                    paintGlitch
                } else {
                    paintSkull
                }
                canvas.drawText(skullRowBuf, 0, cols, rowShiftX, posY, activePaint)
            }
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        isLoopPosted = false
        handler.removeCallbacks(runnable)
        buildJob?.cancel()
    }
}
