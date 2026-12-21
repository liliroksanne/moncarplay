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

    private val paintAura = Paint().apply {
        typeface = Typeface.MONOSPACE
        isAntiAlias = false
        textSize = 18f
    }

    private val paintKiStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val paintKiGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private var obdRpm: Int = 0
    private var obdSpeedKmh: Int = 0
    private var obdCoolantC: Int = 0
    private var isWarpTurbo: Boolean = false
    private var isOverheatAura: Boolean = false

    private data class AvatarClone(
        val clip: AsciiGifClip,
        val offsetXFrac: Float,
        val offsetYFrac: Float,
        val scale: Float,
        val tintColor: Int,
        val frameOffset: Int,
        val speedMul: Float
    )

    private val clones = mutableListOf<AvatarClone>()
    private var clonesExpireMs = 0L

    fun spawnClones(
        count: Int,
        durationMs: Long = kotlin.random.Random.nextLong(30_000L, 90_000L + 1L)
    ) {
        val allClips = AvatarGifData.clips
        if (allClips.isEmpty()) return
        clones.clear()
        val n = count.coerceIn(0, 12)
        if (n == 0) {
            clonesExpireMs = 0L
            invalidate()
            return
        }
        val palette = intArrayOf(
            Color.parseColor("#FF2A6D"),
            Color.parseColor("#2DE2E6"),
            Color.parseColor("#FFD166"),
            Color.parseColor("#C77DFF")
        )
        val rng = kotlin.random.Random
        for (i in 0 until n) {
            val c = allClips[rng.nextInt(allClips.size)]
            val side = if (i % 2 == 0) -1f else 1f
            val ox = side * (0.14f + rng.nextFloat() * 0.24f)
            val oy = (rng.nextFloat() * 0.42f - 0.21f)
            val sc = 0.36f + rng.nextFloat() * 0.46f
            clones.add(
                AvatarClone(
                    clip = c,
                    offsetXFrac = ox,
                    offsetYFrac = oy,
                    scale = sc,
                    tintColor = palette[i % palette.size],
                    frameOffset = rng.nextInt(0, c.frames.size.coerceAtLeast(1)),
                    speedMul = 0.75f + rng.nextFloat() * 0.65f
                )
            )
        }
        clonesExpireMs = SystemClock.elapsedRealtime() + durationMs
        invalidate()
    }

    private var dbzAuraEnabled: Boolean = false
    private var dbzAuraLevel: Int = 1 // 1=SSJ Gold, 2=SSJ Blue, 3=Ultra Instinct
    private var dbzAuraExpireMs: Long = 0L
    private var activeShapeLines: List<String> = emptyList()
    private var activeShapeStartMs: Long = 0L
    private var activeShapeThrowOut: Boolean = false
    private var activeShapeDurationMs: Long = 28_000L

    fun setDragonBallAura(
        enabled: Boolean,
        level: Int = 1,
        durationMs: Long = kotlin.random.Random.nextLong(30_000L, 90_000L + 1L)
    ) {
        dbzAuraEnabled = enabled
        dbzAuraLevel = level.coerceIn(1, 3)
        dbzAuraExpireMs = if (enabled) SystemClock.elapsedRealtime() + durationMs.coerceIn(3_000L, 120_000L) else 0L
        invalidate()
    }

    fun launchAsciiShape(gridText: String, throwOut: Boolean = true, durationMs: Long = 24_000L) {
        val lines = gridText.replace("\r", "").split('\n').filter { it.isNotEmpty() }
        if (lines.isEmpty()) return
        activeShapeLines = lines
        activeShapeStartMs = SystemClock.elapsedRealtime()
        activeShapeThrowOut = throwOut
        activeShapeDurationMs = durationMs.coerceIn(3_600L, 90_000L)
        invalidate()
    }

    fun setCustomHexColor(hex: String?) {
        val clean = hex?.trim().orEmpty()
        if (clean.isEmpty()) return
        runCatching {
            val normalized = if (clean.startsWith("#")) clean else "#$clean"
            val parsed = Color.parseColor(normalized)
            skullColor = parsed
            matrixColor = parsed
            updatePaints()
            invalidate()
        }
    }

    fun setObdAura(rpm: Int?, speedKmh: Int?, coolantC: Int?) {
        obdRpm = rpm ?: 0
        obdSpeedKmh = speedKmh ?: 0
        obdCoolantC = coolantC ?: 0
        isWarpTurbo = obdRpm >= 2600 || obdSpeedKmh >= 55
        isOverheatAura = obdCoolantC >= 87
        invalidate()
    }

    private var matrixRowBuf = CharArray(0)
    private var ghostRowBuf = CharArray(128)
    private val asciiRamp = " .:-=+*#%@AYys"
    private var displayRamp = " .:-=+*#%@AYys"
    @Volatile
    private var avatarBodyHidden = false

    fun setAvatarBodyHidden(hidden: Boolean) {
        avatarBodyHidden = hidden
        invalidate()
    }

    fun setAsciiSymbolPreset(presetOrChars: String) {
        val clean = presetOrChars.trim()
        when (clean.uppercase(java.util.Locale.ROOT)) {
            "CLASSIC", "" -> {
                displayRamp = asciiRamp
                matrixChars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789@#$%&*"
            }
            "CYBER" -> {
                displayRamp = " .░▒▓█╬╠╣║═╔╗╚╝"
                matrixChars = "░▒▓█╬╠╣║═╔╗╚╝01"
            }
            "RUNES" -> {
                displayRamp = " ·:∴∵ΨΩΔΛΣΦΘΞЖ"
                matrixChars = "ΨΩΔΛΣΦΘΞЖЯБДФЦЧШЩ"
            }
            "KATANA" -> {
                displayRamp = " .･ｰｱｲｳｴｵｶｷｸｹｺ"
                matrixChars = "ｱｲｳｴｵｶｷｸｹｺｻｼｽｾｿﾀﾁﾂﾃﾄ01"
            }
            "HEARTS" -> {
                displayRamp = " ·.∘○✦★✧♣♦♥♠✿"
                matrixChars = "♥♦♣♠★☆✦✧✿❀❂❄"
            }
            "BINARY" -> {
                displayRamp = " .,:;010101#@%"
                matrixChars = "0101010101100110#%"
            }
            else -> {
                val base = clean.filter { !it.isWhitespace() }.ifEmpty { "@#%*" }
                displayRamp = " $base"
                matrixChars = base
            }
        }
        invalidate()
    }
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
        AvatarGifData.init(context)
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

    private var freqColorUntilMs: Long = 0L
    private var freqColorCooldownMs: Long = 0L
    private var activeFreqColor: Int = 0

    fun updateAudioEnergy(energy: Float) {
        audioEnergy = audioEnergy * 0.60f + energy.coerceIn(0f, 1f) * 0.40f
        hasAudioEnergy = true
        val now = SystemClock.elapsedRealtime()
        lastAudioEnergyMs = now
        if (dancePlaying && audioEnergy >= 0.14f && now > freqColorCooldownMs) {
            val dur = kotlin.random.Random.nextLong(4_500L, 9_500L)
            freqColorUntilMs = now + dur
            freqColorCooldownMs = now + dur + 4_500L
            val palette = intArrayOf(
                Color.parseColor("#FF2A6D"),
                Color.parseColor("#2DE2E6"),
                Color.parseColor("#FFD166"),
                Color.parseColor("#C77DFF"),
                Color.parseColor("#39E5B6")
            )
            val nextCol = palette[kotlin.random.Random.nextInt(palette.size)]
            activeFreqColor = if (nextCol == activeFreqColor) palette[(palette.indexOf(nextCol) + 1) % palette.size] else nextCol
        }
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
        densityStep = step.coerceIn(1, 10)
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
        val talks = clips.filter { it.category == "talk" }
        val dances = clips.filter { it.category == "dance" }
        val idles = clips.filter { it.category == "idle" }
        val matched = when {
            talking -> talks
            dancePlaying -> {
                val allowed = allowedDanceNames
                val filteredDances = if (!allowed.isNullOrEmpty()) {
                    dances.filter { it.name in allowed }.ifEmpty { dances }
                } else dances
                val energyLive = hasAudioEnergy && (SystemClock.elapsedRealtime() - lastAudioEnergyMs < 2500L)
                when {
                    energyLive && audioEnergy < 0.14f && idles.isNotEmpty() -> idles
                    energyLive && audioEnergy < 0.35f && filteredDances.isNotEmpty() && idles.isNotEmpty() ->
                        if (nextFloat() < 0.40f) idles else filteredDances
                    filteredDances.isNotEmpty() && idles.isNotEmpty() && nextFloat() < 0.12f -> idles
                    else -> filteredDances
                }
            }
            else -> idles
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
                talking -> c.category == "talk" || clips.none { it.category == "talk" }
                dancePlaying -> c.category == "dance" || c.category == "idle"
                else -> c.category == "idle" || clips.none { it.category == "idle" }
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

        // Ajuste automático de tamaño con densidad configurable (10=máximo detalle .. 1=retro grueso)
        val step = when (densityStep.coerceIn(1, 10)) {
            10, 9 -> 1
            8, 7 -> 2
            6, 5 -> 3
            4, 3 -> 4
            2 -> 5
            else -> 6
        }
        val effCols = ((clip.cols + step - 1) / step).coerceAtLeast(1)
        val effRows = ((clip.rows + step - 1) / step).coerceAtLeast(1)

        val usableH = (height - 26f).coerceAtLeast(40f)
        val cellH = usableH / effRows.toFloat()
        val fontBoost = if (densityStep % 2 == 0) 1.07f else 0.96f
        val charSize = (cellH / 1.15f * fontBoost).coerceIn(3.5f, 36f)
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

        val useFreqPulse = dancePlaying && hasAudioEnergy && currentTime < freqColorUntilMs
        paintSkull.color = if (useFreqPulse) {
            if (audioEnergy > 0.76f && ((currentTime / 140L) % 2L == 0L)) Color.parseColor("#2DE2E6") else activeFreqColor
        } else skullColor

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

            // Ruido ASCII sutil + Aura OBD2 (Warp Turbo / Sobrecalentamiento)
            val auraActive = isOverheatAura || isWarpTurbo
            var hasMatrix = false
            for (ex in 0 until effCols) {
                val prob = when {
                    isFrontierRain -> 0.45f
                    isOverheatAura -> 0.085f
                    isWarpTurbo -> 0.065f
                    else -> 0.018f
                }
                if (nextFloat() < prob) {
                    matrixRowBuf[ex] = matrixChars[nextBounded(matrixLen)]
                    hasMatrix = true
                } else {
                    matrixRowBuf[ex] = ' '
                }
            }
            if (hasMatrix) {
                if (auraActive && !isFrontierRain) {
                    paintAura.textSize = paintText.textSize
                    paintAura.color = when {
                        isOverheatAura -> if ((ey + (currentTime / 90L).toInt()) % 2 == 0) Color.parseColor("#FF4500") else Color.parseColor("#FFB000")
                        else -> if ((ey + (currentTime / 70L).toInt()) % 2 == 0) Color.parseColor("#2DE2E6") else Color.parseColor("#FF2A6D")
                    }
                    canvas.drawText(matrixRowBuf, 0, effCols, rowX, posY, paintAura)
                } else {
                    canvas.drawText(matrixRowBuf, 0, effCols, rowX, posY, paintText)
                }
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
                            val drLen = displayRamp.length
                            val mappedIdx = if (drLen == rampLen) dynIdx else ((dynIdx * drLen) / rampLen).coerceIn(1, drLen - 1)
                            bodyRowBuf[ex] = displayRamp[mappedIdx]
                            hasBody = true
                        } else {
                            bodyRowBuf[ex] = ' '
                        }
                    } else {
                        bodyRowBuf[ex] = ' '
                    }
                }
                if (hasBody && !avatarBodyHidden) {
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
        if (clones.isNotEmpty()) {
            if (currentTime > clonesExpireMs) {
                clones.clear()
            } else {
                for (cl in clones) {
                    val cStep = (step + 1).coerceAtLeast(2)
                    val cCols = ((cl.clip.cols + cStep - 1) / cStep).coerceAtLeast(1)
                    val cRows = ((cl.clip.rows + cStep - 1) / cStep).coerceAtLeast(1)
                    val fIdx = ((gifFrameIdx * cl.speedMul).toInt() + cl.frameOffset) % cl.clip.frames.size
                    val cLines = cl.clip.frames[fIdx].split('\n')
                    val cCellH = usableH / cRows.toFloat()
                    val cCharSize = (cCellH / 1.15f).coerceIn(5f, 28f)
                    paintGhost.textSize = cCharSize
                    paintGhost.color = cl.tintColor
                    paintGhost.alpha = 185
                    val cCharW = paintGhost.measureText("W").coerceAtLeast(1f)
                    val cOrigX = (width - cCols * cCharW) * 0.5f
                    val cOrigY = ((usableH - cRows * cCellH) * 0.5f).coerceAtLeast(0f)
                    val buf = CharArray(cCols)
                    canvas.save()
                    canvas.translate(cl.offsetXFrac * width, cl.offsetYFrac * usableH)
                    canvas.scale(cl.scale, cl.scale, width * 0.5f, usableH * 0.5f)
                    for (ey in 0 until cRows) {
                        val sy = ey * cStep
                        if (sy >= cLines.size) break
                        val ln = cLines[sy]
                        var any = false
                        for (ex in 0 until cCols) {
                            val sx = ex * cStep
                            val ch = if (sx < ln.length) ln[sx] else ' '
                            buf[ex] = ch
                            if (ch != ' ') any = true
                        }
                        if (any) {
                            canvas.drawText(buf, 0, cCols, cOrigX, cOrigY + ey * cCellH + cCellH, paintGhost)
                        }
                    }
                    canvas.restore()
                }
            }
        }
        if (dbzAuraEnabled && currentTime > dbzAuraExpireMs) {
            dbzAuraEnabled = false
        }
        if (dbzAuraEnabled) {
            val (cOuter, cInner, cBolt) = when (dbzAuraLevel) {
                2 -> Triple(Color.parseColor("#2979FF"), Color.parseColor("#00E5FF"), Color.WHITE)
                3 -> Triple(Color.parseColor("#A855F7"), Color.parseColor("#E0E7FF"), Color.WHITE)
                else -> Triple(Color.parseColor("#FF8C00"), Color.parseColor("#FFD700"), Color.parseColor("#FFF8B8"))
            }
            val cx = width * 0.5f
            val cy = usableH * 0.52f
            val pulse = 1.0f + 0.08f * kotlin.math.sin(currentTime * 0.018).toFloat()
            val rx = (width * 0.28f) * pulse
            val ry = (usableH * 0.44f) * pulse

            paintKiGlow.color = cOuter
            paintKiGlow.alpha = 52
            canvas.drawOval(cx - rx * 1.18f, cy - ry * 1.06f, cx + rx * 1.18f, cy + ry * 1.06f, paintKiGlow)
            paintKiGlow.color = cInner
            paintKiGlow.alpha = 44
            canvas.drawOval(cx - rx * 0.85f, cy - ry * 0.88f, cx + rx * 0.85f, cy + ry * 0.88f, paintKiGlow)

            paintKiStroke.color = cInner
            paintKiStroke.strokeWidth = 3.2f
            paintKiStroke.alpha = 185
            canvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, paintKiStroke)
            val ringExpand = ((currentTime % 700L) / 700f)
            paintKiStroke.alpha = ((1f - ringExpand) * 210f).toInt().coerceIn(0, 255)
            paintKiStroke.strokeWidth = 2.6f
            canvas.drawOval(
                cx - rx * (0.7f + ringExpand * 0.6f),
                usableH * 0.84f - 12f * (1f + ringExpand),
                cx + rx * (0.7f + ringExpand * 0.6f),
                usableH * 0.96f,
                paintKiStroke
            )

            val kiChars = charArrayOf('^', '|', '*', '/', '\\', '#', '▲', '~')
            paintAura.textSize = (usableH / 16f).coerceIn(14f, 30f)
            val tick = (currentTime / 45L).toInt()
            for (k in 0 until 54) {
                val side = if (k % 2 == 0) -1f else 1f
                val spread = 0.45f + ((k * 19 + tick * 7) % 55) / 100f
                val kx = cx + side * rx * spread
                val rise = ((currentTime * 0.55f + k * 41f) % usableH)
                val ky = usableH - rise
                paintAura.color = if (k % 3 == 0) cBolt else if (k % 2 == 0) cInner else cOuter
                paintAura.alpha = if (ky < usableH * 0.16f) 140 else 240
                canvas.drawText(kiChars[(k + tick) % kiChars.size].toString(), kx, ky, paintAura)
            }

            paintKiStroke.color = cBolt
            paintKiStroke.strokeWidth = 2.8f
            paintKiStroke.alpha = 230
            for (b in 0 until 4) {
                if (((currentTime / 90L + b) % 3L) == 0L) continue
                val bx = cx + (if (b % 2 == 0) -1f else 1f) * rx * (0.55f + 0.35f * nextFloat())
                var by = usableH * (0.18f + 0.55f * nextFloat())
                val path = android.graphics.Path()
                path.moveTo(bx, by)
                var curX = bx
                for (seg in 0 until 4) {
                    curX += (nextFloat() - 0.5f) * 34f
                    by += 22f + nextFloat() * 18f
                    path.lineTo(curX, by)
                }
                canvas.drawPath(path, paintKiStroke)
            }
        }
        if (activeShapeLines.isNotEmpty()) {
            val elapsed = currentTime - activeShapeStartMs
            if (elapsed > activeShapeDurationMs) {
                activeShapeLines = emptyList()
            } else {
                val p = (elapsed.toFloat() / activeShapeDurationMs.toFloat()).coerceIn(0f, 1f)
                val sRows = activeShapeLines.size
                val sCols = activeShapeLines.maxOf { it.length }.coerceAtLeast(1)
                val sCellH = (usableH * 0.78f) / sRows.toFloat()
                val sCharSize = (sCellH / 1.06f).coerceIn(9f, 28f)
                paintAura.textSize = sCharSize
                val sCharW = paintAura.measureText("W").coerceAtLeast(1f)
                val sOrigX = (width - sCols * sCharW) * 0.5f
                val sOrigY = (usableH - sRows * sCellH) * 0.5f

                val beatBoost = if (hasAudioEnergy) audioEnergy * 0.28f else 0f
                val scaleVal: Float
                val rotVal: Float
                val tx: Float
                val ty: Float
                val alphaVal: Int
                if (activeShapeThrowOut && p > 0.34f) {
                    val tp = ((p - 0.34f) / 0.66f).coerceIn(0f, 1f)
                    scaleVal = (1.05f + beatBoost) + tp * 1.75f
                    rotVal = tp * 220f
                    tx = -width * 0.44f * tp
                    ty = -usableH * 0.22f * tp
                    alphaVal = ((1f - tp) * 255f).toInt().coerceIn(0, 255)
                } else {
                    val mp = (p / 0.34f).coerceIn(0f, 1f)
                    scaleVal = (0.55f + mp * 0.50f) + beatBoost
                    rotVal = (1f - mp) * -22f
                    tx = 0f
                    ty = 0f
                    alphaVal = (mp * 255f).toInt().coerceIn(70, 255)
                }
                paintAura.color = when (((currentTime / 95L) % 3L).toInt()) {
                    0 -> Color.parseColor("#2DE2E6")
                    1 -> Color.parseColor("#FF2A6D")
                    else -> Color.parseColor("#FFD166")
                }
                paintAura.alpha = alphaVal
                canvas.save()
                canvas.translate(tx, ty)
                canvas.scale(scaleVal, scaleVal, width * 0.5f, usableH * 0.5f)
                canvas.rotate(rotVal, width * 0.5f, usableH * 0.5f)
                for (sy in 0 until sRows) {
                    val ln = activeShapeLines[sy]
                    val remapped = if (displayRamp == asciiRamp) ln else buildString(ln.length) {
                        val drLen = (displayRamp.length - 1).coerceAtLeast(1)
                        for (c in ln) {
                            if (c == ' ') append(' ')
                            else append(displayRamp[1 + ((c.code) % drLen)])
                        }
                    }
                    canvas.drawText(remapped, sOrigX, sOrigY + sy * sCellH + sCellH, paintAura)
                }
                canvas.restore()
            }
        }
        canvas.restore()

        if (!avatarBodyHidden) {
            paintDancerLabel.textSize = (height / 22f).coerceIn(11f, 18f)
            val statusStr = when {
                talking -> "🎙 HABLANDO · ${clip.name.uppercase()}"
                dancePlaying -> "♪ BAILANDO · ${clip.name.uppercase()} [${gifFrameIdx + 1}/${clip.frames.size}]"
                else -> "◆ ${clip.name.uppercase()} [${gifFrameIdx + 1}/${clip.frames.size}]"
            }
            canvas.drawText(statusStr, width * 0.5f, height - 6f, paintDancerLabel)
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        isLoopPosted = false
        handler.removeCallbacks(runnable)
    }
}

