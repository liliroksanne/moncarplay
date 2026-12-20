package com.lilyroksanne.mon

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View

/**
 * Renderizador Matrix ASCII centrado basado en matrices precalculadas (AvatarGifData.kt).
 * Reproduce los cuadros de cada GIF cuadro por cuadro sin rotaciones ni deformaciones artificiales,
 * manteniendo la lluvia Matrix y el efecto de materializaciÃ³n en cascada al aparecer.
 */
class MatrixSkullView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var matrixColor: Int = Color.parseColor("#8A2BE2")
        set(value) { field = value; updatePaints() }
    var skullColor: Int = Color.parseColor("#E879F9")
        set(value) { field = value; updatePaints() }
    var matrixAlpha: Int = 85
        set(value) { field = value; updatePaints() }
    var skullAlpha: Int = 255
        set(value) { field = value; updatePaints() }

    var materializeDurationMillis: Long = 1400L
    var frameIntervalMillis: Long = 50L
    var maxCols: Int = 72
    var maxRows: Int = 52
    var minWaitSeconds: Float = 0.5f
    var maxWaitSeconds: Float = 0.95f
    var matrixChars: String = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789@#$%&*+|@-/\\<>"

    private var isModemSoundActive = false
    private var dancePlaying = false
    private var talking = false
    private var danceGenre: String? = null
    private var densityStep = 2 // 1=fino .. 5=grueso (menos detalle)
    private var customColorOverride: Int? = null
    private var customRainOverride: Int? = null
    // Zoom y paneo suave random de cÃ¡mara (izquierda <-> derecha, zoom in/out sutil)
    private var manualZoom: Float = 0f
    private var targetAutoZoom: Float = 1.0f
    private var smoothZoom: Float = 1.0f
    private var targetPanX: Float = 0f
    private var smoothPanX: Float = 0f
    private var targetPanY: Float = 0f
    private var smoothPanY: Float = 0f
    private var isBizarreGlitchActive = false
    private var nextBizarreToggleMs = SystemClock.elapsedRealtime() + 14_000L

    private var gifFrameIdx = 0
    private var lastGifTickMs = 0L
    private val trailFrames = ArrayDeque<List<String>>(4)
    private var allowedDanceNames: Set<String>? = null
    private var audioEnergy = 0.5f
    private var hasAudioEnergy = false
    private var lastAudioEnergyMs = 0L
    private var activeClipIdx = 0
    private var nextCamShiftMs = SystemClock.elapsedRealtime() + 3500L

    private val paintDancerLabel = Paint().apply {
        typeface = Typeface.MONOSPACE
        isAntiAlias = true
        color = Color.parseColor("#FFD166")
        textAlign = Paint.Align.CENTER
    }

    private var rngState: Int = (SystemClock.elapsedRealtime().toInt() xor 0x5F3759DF) or 1

    private val paintText = Paint().apply {
        typeface = Typeface.MONOSPACE
        isAntiAlias = false
        textSize = 18f
    }

    private val paintSkull = Paint().apply {
        typeface = Typeface.MONOSPACE
        isAntiAlias = false
        textSize = 18f
    }

    private val paintGlitch = Paint().apply {
        typeface = Typeface.MONOSPACE
        isAntiAlias = false
        textSize = 18f
        color = Color.WHITE
    }

    private val paintGhost = Paint().apply {
        typeface = Typeface.MONOSPACE
        isAntiAlias = false
        textSize = 18f
    }

    private var matrixRowBuf = CharArray(0)
    private var ghostRowBuf = CharArray(128)
    private val asciiRamp = " .:-=+*#%@AYys"
    private val rampLookup = IntArray(128) { -1 }.apply {
        for (i in asciiRamp.indices) {
            val code = asciiRamp[i].code
            if (code in 0..127) this[code] = i
        }
    }
    private val handler = Handler(Looper.getMainLooper())
    private var viewCreationTime = SystemClock.elapsedRealtime()
    private var isDematerializing = false
    private var dematStartMs = 0L
    private var dematCallback: (() -> Unit)? = null
    private var wantsAnimation = false
    private var isLoopPosted = false

    private val runnable = object : Runnable {
        override fun run() {
            if (!isLoopPosted) return
            invalidate()
            if (isLoopPosted) {
                handler.postDelayed(this, frameIntervalMillis)
            }
        }
    }

    init {
        updatePaints()
    }

    private fun nextInt32(): Int {
        var x = rngState
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        rngState = x
        return x
    }

    private fun nextFloat(): Float = (nextInt32() and 0x7FFFFF) * (1f / 8388608f)

    private fun nextBounded(bound: Int): Int = ((nextInt32() and 0x7FFFFFFF) % bound)

    fun setAnimationRunning(running: Boolean) {
        wantsAnimation = running
        syncAnimationLoop()
    }

    fun replayMaterialize() {
        isDematerializing = false
        dematCallback = null
        viewCreationTime = SystemClock.elapsedRealtime()
        isModemSoundActive = true
        handler.postDelayed({ isModemSoundActive = false }, 1150L)
        invalidate()
    }

    fun playDematerialize(onDone: () -> Unit) {
        isDematerializing = true
        dematStartMs = SystemClock.elapsedRealtime()
        dematCallback = onDone
        isModemSoundActive = true
        invalidate()
    }

    fun setMusicDance(playing: Boolean, genre: String?) {
        dancePlaying = playing
        danceGenre = genre
        if (!playing) hasAudioEnergy = false
        invalidate()
    }

    fun updateAudioEnergy(energy: Float) {
        audioEnergy = audioEnergy * 0.60f + energy.coerceIn(0f, 1f) * 0.40f
        hasAudioEnergy = true
        lastAudioEnergyMs = SystemClock.elapsedRealtime()
    }

    fun setAllowedDances(allowed: Set<String>?) {
        allowedDanceNames = allowed
    }

    fun nextDanceMove() {
        val clip = activeClip() ?: return
        if (clip.frames.isNotEmpty()) {
            gifFrameIdx = (gifFrameIdx + 1) % clip.frames.size
        }
        invalidate()
    }

    fun setTalking(isTalking: Boolean) {
        talking = isTalking
        invalidate()
    }

    fun setThemeDark(dark: Boolean) {
        matrixColor = customRainOverride ?: Color.parseColor(if (dark) "#8F265C" else "#8F265C")
        skullColor = customColorOverride ?: Color.parseColor(if (dark) "#A82D6C" else "#8F265C")
        matrixAlpha = if (dark) 95 else 75
        paintDancerLabel.color = Color.parseColor("#8F265C")
        updatePaints()
        invalidate()
    }

    fun setAsciiDensity(step: Int) {
        densityStep = step.coerceIn(1, 5)
        invalidate()
    }

    fun setCustomPalette(skullHex: String?, rainHex: String?, dark: Boolean) {
        customColorOverride = skullHex?.let { Color.parseColor(it) }
        customRainOverride = rainHex?.let { Color.parseColor(it) }
        setThemeDark(dark)
    }

    /**
     * 0f = AUTO dinÃ¡mico (intercala cuerpo completo, plano medio y close-up a la cabeza).
     * > 0f = zoom manual fijo (ej. 1.0f .. 2.4f).
     */
    fun setZoomLevel(zoom: Float) {
        manualZoom = if (zoom <= 0f) 0f else zoom.coerceIn(1.0f, 2.5f)
        invalidate()
    }

    fun setCharacterSizePx(size: Float) {
        paintText.textSize = size
        paintSkull.textSize = size
        paintGlitch.textSize = size
        invalidate()
    }

    fun setImageFrames(resIds: List<Int>) {
        // Conservado por compatibilidad; ahora se usan directamente las matrices de AvatarGifData.clips
        viewCreationTime = SystemClock.elapsedRealtime()
        invalidate()
    }

    fun resetIdleTimer() {}

    fun setModemSoundActive(active: Boolean) {
        isModemSoundActive = active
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

    private fun updatePaints() {
        paintText.color = matrixColor
        paintText.alpha = matrixAlpha
        paintSkull.color = skullColor
        paintSkull.alpha = skullAlpha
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

    private fun activeClipsPool(): List<AsciiGifClip> {
        val clips = AvatarGifData.clips
        if (clips.isEmpty()) return emptyList()
        val matched = when {
            talking -> clips.filter { it.name.contains("talk") }
            dancePlaying -> {
                val allDances = clips.filter { it.name.contains("dance") }
                val allowed = allowedDanceNames
                val filteredDances = if (!allowed.isNullOrEmpty()) {
                    allDances.filter { it.name in allowed }.ifEmpty { allDances }
                } else allDances
                val idles = clips.filter { it.name.contains("idle") }
                val energyLive = hasAudioEnergy && (SystemClock.elapsedRealtime() - lastAudioEnergyMs < 2500L)
                when {
                    energyLive && audioEnergy < 0.14f && idles.isNotEmpty() -> idles
                    energyLive && audioEnergy < 0.35f && filteredDances.isNotEmpty() && idles.isNotEmpty() ->
                        if (nextFloat() < 0.40f) idles else filteredDances
                    filteredDances.isNotEmpty() && idles.isNotEmpty() && nextFloat() < 0.12f -> idles
                    else -> filteredDances
                }
            }
            else -> clips.filter { it.name.contains("idle") }
        }
        return matched.ifEmpty { clips }
    }

    private fun pickNextRandomClip() {
        val pool = activeClipsPool()
        if (pool.isEmpty()) return
        val chosen = if (pool.size == 1) pool[0] else pool[nextBounded(pool.size)]
        val globalIdx = AvatarGifData.clips.indexOf(chosen)
        activeClipIdx = if (globalIdx >= 0) globalIdx else 0
    }

    private fun activeClip(): AsciiGifClip? {
        val clips = AvatarGifData.clips
        if (clips.isEmpty()) return null
        val c = clips.getOrNull(activeClipIdx)
        if (c != null) {
            val valid = when {
                talking -> c.name.contains("talk") || clips.none { it.name.contains("talk") }
                dancePlaying -> c.name.contains("dance") || c.name.contains("idle")
                else -> c.name.contains("idle") || clips.none { it.name.contains("idle") }
            }
            if (valid) return c
        }
        pickNextRandomClip()
        return clips.getOrNull(activeClipIdx) ?: clips.first()
    }

    override fun onDraw(canvas: Canvas) {
        val clip = activeClip() ?: return
        if (clip.frames.isEmpty() || width <= 0 || height <= 0) return

        val currentTime = SystemClock.elapsedRealtime()
        val matProgress = ((currentTime - viewCreationTime) / materializeDurationMillis.toFloat()).coerceIn(0f, 1f)
        val dematProgress = if (isDematerializing) {
            ((currentTime - dematStartMs) / 1200f).coerceIn(0f, 1f)
        } else 0f

        if (isDematerializing && dematProgress >= 1f) {
            isDematerializing = false
            isModemSoundActive = false
            val cb = dematCallback
            dematCallback = null
            handler.post { cb?.invoke() }
            return
        }

        val revealRow = matProgress * (clip.rows + 4)

        // Avance cuadro por cuadro; velocidad reactiva a la energía de frecuencias
        val energyLive = dancePlaying && hasAudioEnergy && (currentTime - lastAudioEnergyMs < 2500L)
        val effectiveDelayMs = if (energyLive) {
            (clip.frameDelayMs * (1.28f - audioEnergy * 0.55f)).toLong().coerceIn(55L, 210L)
        } else {
            clip.frameDelayMs
        }
        val shouldAnimateFrames = dancePlaying || talking || clip.frames.size > 1
        if (shouldAnimateFrames && currentTime - lastGifTickMs >= effectiveDelayMs) {
            clip.frames.getOrNull(gifFrameIdx)?.split("\n")?.let { f ->
                if (trailFrames.size >= 3) trailFrames.removeFirst()
                trailFrames.addLast(f)
            }
            lastGifTickMs = currentTime
            gifFrameIdx++
            if (gifFrameIdx >= clip.frames.size) {
                gifFrameIdx = 0
                pickNextRandomClip()
            }
        }
        val frameBlend = ((currentTime - lastGifTickMs).toFloat() / effectiveDelayMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
        val useGhostBlend = clip.frames.size <= 12 && trailFrames.isNotEmpty()

        // CÃ¡mara sutil y random: zoom in/out + paneo izquierda <-> derecha
        if (currentTime >= nextCamShiftMs) {
            nextCamShiftMs = currentTime + 3200L + nextBounded(3500)
            val roll = nextFloat()
            targetAutoZoom = when {
                roll < 0.38f -> 1.0f
                roll < 0.72f -> 1.25f + nextFloat() * 0.25f
                else -> 1.55f + nextFloat() * 0.30f
            }
            targetPanX = (nextFloat() * 2f - 1f) * 0.12f
            targetPanY = if (targetAutoZoom > 1.15f) (0.04f + nextFloat() * 0.10f) else 0f
        }

        val targetZoom = when {
            manualZoom > 0f -> manualZoom
            talking -> 1.72f
            else -> targetAutoZoom
        }
        smoothZoom += (targetZoom - smoothZoom) * 0.045f
        val wantPanX = if (manualZoom == 1.0f) 0f else targetPanX
        val wantPanY = if (manualZoom == 1.0f) 0f else targetPanY
        smoothPanX += (wantPanX - smoothPanX) * 0.045f
        smoothPanY += (wantPanY - smoothPanY) * 0.045f

        // Glitch ocasional estilo CarPlay (de vez en cuando cada ~15-24s por ~1.4s)
        if (currentTime >= nextBizarreToggleMs) {
            isBizarreGlitchActive = !isBizarreGlitchActive
            nextBizarreToggleMs = currentTime + if (isBizarreGlitchActive) {
                1000L + nextBounded(1300)
            } else {
                14_000L + nextBounded(10_000)
            }
        }

        // Ajuste automÃ¡tico de tamaÃ±o con densidad configurable (1=fino .. 5=menos detalle)
        val step = densityStep.coerceIn(1, 5)
        val effCols = ((clip.cols + step - 1) / step).coerceAtLeast(1)
        val effRows = ((clip.rows + step - 1) / step).coerceAtLeast(1)

        val usableH = (height - 26f).coerceAtLeast(40f)
        val cellH = usableH / effRows.toFloat()
        val charSize = (cellH / 1.15f).coerceIn(6f, 34f)
        if (paintSkull.textSize != charSize) {
            paintText.textSize = charSize
            paintSkull.textSize = charSize
            paintGlitch.textSize = charSize
        }

        val charW = paintSkull.measureText("W").coerceAtLeast(1f)
        val blockW = effCols * charW
        val blockH = effRows * cellH
        val originX = (width - blockW) * 0.5f
        val originY = ((usableH - blockH) * 0.5f).coerceAtLeast(0f)

        if (matrixRowBuf.size != effCols) {
            matrixRowBuf = CharArray(effCols)
        }
        val bodyRowBuf = CharArray(effCols)

        val frameLines = clip.frames[gifFrameIdx % clip.frames.size].split('\n')
        val matrixLen = matrixChars.length

        // Secuencia de ruido al hablar (como en CarPlay) o cuando se activa el mÃ³dem / desmaterializaciÃ³n
        val talkingOrModem = isModemSoundActive || talking || isDematerializing
        val analogInterferenceActive = talkingOrModem && nextFloat() < (if (isDematerializing) 0.85f else 0.40f)
        val glitchBlockStartY = if (analogInterferenceActive) nextBounded(effRows) else -1
        val glitchBlockHeight = if (analogInterferenceActive) 2 + nextBounded(6) else 0
        val analogShift = if (analogInterferenceActive) (nextFloat() * 48f - 24f) else 0f
        val useGlitchColor = analogInterferenceActive && nextFloat() < 0.30f
        val bizarreActive = isBizarreGlitchActive && nextFloat() < 0.25f

        val effRevealRow = matProgress * (effRows + 4)

        canvas.save()
        canvas.clipRect(0f, 0f, width.toFloat(), usableH)
        canvas.translate(smoothPanX * width, smoothPanY * usableH)
        if (smoothZoom > 1.01f) {
            // Enfocar hacia la parte superior (cabeza/hombros) al hacer zoom in
            canvas.scale(smoothZoom, smoothZoom, width * 0.5f, usableH * 0.18f)
        }

        for (ey in 0 until effRows) {
            val srcY = ey * step
            val isRowGlitched = analogInterferenceActive && ey >= glitchBlockStartY && ey < (glitchBlockStartY + glitchBlockHeight)
            val bizarreShift = if (bizarreActive && (ey % 3 == 0)) (nextFloat() * 24f - 12f) else 0f
            val rowX = originX + (if (isRowGlitched) analogShift else 0f) + bizarreShift
            val posY = originY + ey * cellH + cellH

            val rowDistFromFrontier = ey - effRevealRow
            val dematCutRow = if (isDematerializing) (1f - dematProgress) * effRows else effRows.toFloat() + 10f
            val rowRevealed = rowDistFromFrontier <= 0f && ey <= dematCutRow
            val isFrontierRain = (matProgress < 1f && rowDistFromFrontier > 0f && rowDistFromFrontier < 4.5f) ||
                (isDematerializing && kotlin.math.abs(ey - dematCutRow) < 4.5f)

            // Ruido ASCII sutil (el ruido principal de pantalla completa lo lleva el Ã¡lbum ASCII de fondo)
            var hasMatrix = false
            for (ex in 0 until effCols) {
                val prob = if (isFrontierRain) 0.45f else 0.018f
                if (nextFloat() < prob) {
                    matrixRowBuf[ex] = matrixChars[nextBounded(matrixLen)]
                    hasMatrix = true
                } else {
                    matrixRowBuf[ex] = ' '
                }
            }
            if (hasMatrix) {
                canvas.drawText(matrixRowBuf, 0, effCols, rowX, posY, paintText)
            }

            if (rowRevealed && srcY < frameLines.size) {
                val srcLine = frameLines[srcY]
                if (useGhostBlend) {
                    val trailCount = trailFrames.size
                    trailFrames.forEachIndexed { tIdx, prevLines ->
                        if (srcY < prevLines.size) {
                            val prevLine = prevLines[srcY]
                            if (ghostRowBuf.size < effCols) ghostRowBuf = CharArray(effCols)
                            var hasGhost = false
                            for (ex in 0 until effCols) {
                                val srcX = ex * step
                                val pch = if (srcX < prevLine.length) prevLine[srcX] else ' '
                                val cch = if (srcX < srcLine.length) srcLine[srcX] else ' '
                                if (pch != ' ' && cch == ' ') {
                                    ghostRowBuf[ex] = pch
                                    hasGhost = true
                                } else {
                                    ghostRowBuf[ex] = ' '
                                }
                            }
                            if (hasGhost) {
                                val ageFactor = (tIdx + 1f) / trailCount.toFloat()
                                val fade = (1f - frameBlend * 0.72f) * ageFactor
                                paintGhost.textSize = paintSkull.textSize
                                paintGhost.color = skullColor
                                paintGhost.alpha = (fade * 115f).toInt().coerceIn(18, 125)
                                val ghostShift = (trailCount - tIdx) * 1.4f * (1f - frameBlend * 0.5f)
                                canvas.drawText(ghostRowBuf, 0, effCols, rowX + ghostShift, posY, paintGhost)
                            }
                        }
                    }
                }
                var hasBody = false
                val rampLen = asciiRamp.length
                for (ex in 0 until effCols) {
                    val srcX = ex * step
                    val ch = if (srcX < srcLine.length) srcLine[srcX] else ' '
                    if (ch != ' ') {
                        val code = ch.code
                        val baseIdx = if (code in 0..127 && rampLookup[code] > 0) rampLookup[code] else 6
                        val jitter = nextBounded(5) - 2
                        val dynIdx = (baseIdx + jitter + (if (bizarreActive) 3 else 0)).coerceIn(1, rampLen - 1)
                        val talkDrop = talkingOrModem && nextFloat() < 0.18f
                        val visible = !talkDrop && nextFloat() < 0.90f
                        if (visible) {
                            bodyRowBuf[ex] = asciiRamp[dynIdx]
                            hasBody = true
                        } else {
                            bodyRowBuf[ex] = ' '
                        }
                    } else {
                        bodyRowBuf[ex] = ' '
                    }
                }
                if (hasBody) {
                    val activePaint = if (isRowGlitched && useGlitchColor) {
                        paintGlitch.color = if ((nextInt32() and 1) == 0) Color.WHITE else Color.RED
                        paintGlitch
                    } else if (bizarreActive) {
                        paintGlitch.color = if (nextFloat() < 0.35f) 0xFF00FF41.toInt() else skullColor
                        paintGlitch
                    } else {
                        paintSkull.alpha = if (useGhostBlend) {
                            (skullAlpha * (0.68f + 0.32f * frameBlend)).toInt().coerceIn(80, 255)
                        } else skullAlpha
                        paintSkull
                    }
                    canvas.drawText(bodyRowBuf, 0, effCols, rowX, posY, activePaint)
                }
            }
        }
        canvas.restore()

        paintDancerLabel.textSize = (height / 22f).coerceIn(11f, 18f)
        val statusStr = when {
            talking -> "ðŸŽ™ HABLANDO Â· ${clip.name.uppercase()}"
            dancePlaying -> "â™ª BAILANDO Â· ${clip.name.uppercase()} [${gifFrameIdx + 1}/${clip.frames.size}]"
            else -> "â—† ${clip.name.uppercase()} [${gifFrameIdx + 1}/${clip.frames.size}]"
        }
        canvas.drawText(statusStr, width * 0.5f, height - 6f, paintDancerLabel)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        isLoopPosted = false
        handler.removeCallbacks(runnable)
    }
}

