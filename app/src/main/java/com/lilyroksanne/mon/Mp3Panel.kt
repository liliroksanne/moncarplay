package com.lilyroksanne.mon

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import java.util.Locale

/**
 * Cyberpunk Left Panel optimized for low-RAM CarPlay head units:
 * - Album artwork rendered directly on the left panel
 * - Large Linux console clock & date + Wi-Fi/BT/Vol/RAM header
 * - Track title + sleek CyberSliderView song progress bar (no bloated OEM SeekBar)
 * - Optimized 12-bar frequency visualizer
 * - Playback controls + EQ + sleek CyberSliderView volume bar + Shuffle + Hablar
 * - Bottom Drive background sync progress / error / success diagnostic bar
 * - Cyberpunk-styled popups for EQ, Library, and Drive Diagnostics
 */
internal class Mp3Panel(
    context: Context,
    private val music: LocalMp3Player,
    microphone: View,
    limitedMemory: Boolean,
    private val onPlayButtonTap: () -> Boolean,
    onFactTap: () -> Unit,
    private val retrySync: () -> Unit,
    private val onMusicChanged: (Mp3Panel) -> Unit,
    addFiles: () -> Unit
) : FrameLayout(context) {

    private val neonCyan = Color.rgb(0, 240, 255)
    private val neonMagenta = Color.rgb(255, 42, 133)
    private val neonPurple = Color.rgb(181, 55, 242)
    private val neonGreen = Color.rgb(57, 255, 20)
    private val neonAmber = Color.rgb(255, 184, 0)
    private val neonRed = Color.rgb(255, 51, 92)

    private var currentCoverBitmap: Bitmap? = null
    private var sync = DriveSyncStatus.State()
    private var panelActive = false
    private var isUserSeeking = false

    private val progressHandler = Handler(Looper.getMainLooper())
    private val progressTicker = object : Runnable {
        override fun run() {
            if (!panelActive) return
            updateTrackProgress()
            if (music.isActive) {
                music.checkpointIfPlaying()
                progressHandler.postDelayed(this, 500L)
            }
        }
    }

    private val coverView = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        alpha = 0.60f
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        colorFilter = ColorMatrixColorFilter(
            floatArrayOf(
                0.18f, 0.28f, 0.05f, 0f, 6f,
                0.05f, 0.09f, 0.02f, 0f, 1f,
                0.24f, 0.40f, 0.08f, 0f, 12f,
                0f, 0f, 0f, 1f, 0f
            )
        )
    }

    private val rightBorderLine = View(context).apply {
        setBackgroundColor(Color.argb(175, 0, 240, 255))
    }

    private val statusHeader = CyberStatusHeader(context)
    private val visualizer = CyberVisualizerView(context).apply {
        frameDelayMs = if (limitedMemory) 165L else 100L
    }

    private val factButton = cyberButton("DATO", "Buscar un dato de la rola", neonCyan, onFactTap)
    private val equalizerButton = cyberButton("EQ", "Abrir ecualizador", neonCyan, ::showEqualizer)
    private val shuffleButton = cyberButton("ALEATORIO", "Activar aleatorio", neonPurple) { music.toggleShuffle() }
    private val volumeValue = label(11f, neonCyan).apply {
        text = "${music.volume}%"
        minWidth = dp(34)
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
    }
    private val volumeBar = CyberSliderView(
        context = context,
        activeColor = neonMagenta,
        thumbColor = neonCyan
    ).apply {
        max = 100
        progress = music.volume
        contentDescription = "Volumen de la música"
        onChange = { level, fromUser ->
            if (fromUser) {
                music.setVolumeLevel(level)
                volumeValue.text = "$level%"
            }
        }
    }

    private val track = label(15f, Color.WHITE).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private val status = label(10.5f, Color.rgb(180, 225, 245)).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private val tvElapsed = label(10.5f, neonCyan).apply { text = "00:00" }
    private val tvDuration = label(10.5f, Color.rgb(185, 165, 220)).apply { text = "00:00" }
    private val trackSeekBar = CyberSliderView(
        context = context,
        activeColor = neonCyan,
        thumbColor = neonMagenta
    ).apply {
        max = 1000
        progress = 0
        contentDescription = "Posición de la canción"
        onStartDrag = { isUserSeeking = true }
        onChange = { value, fromUser ->
            if (fromUser) {
                val dur = music.durationMs
                if (dur > 0) {
                    val targetMs = ((value.toLong() * dur) / 1000L).toInt()
                    tvElapsed.text = formatTime(targetMs)
                }
            }
        }
        onEndDrag = { value ->
            isUserSeeking = false
            val dur = music.durationMs
            if (dur > 0) {
                val targetMs = ((value.toLong() * dur) / 1000L).toInt()
                music.seekTo(targetMs)
            }
        }
    }

    private val previous = cyberButton("⏮", "Pista anterior", neonCyan) { music.step(-1) }
    private val toggle = cyberButton("▶", "Reproducir", neonMagenta) {
        if (!onPlayButtonTap()) {
            if (music.currentTitle != null) {
                if (music.isActive) music.pause() else music.play()
            }
        }
    }
    private val next = cyberButton("⏭", "Siguiente pista", neonCyan) { music.step(1) }
    private val addMp3Btn = cyberButton("+ MP3", "Agregar MP3", neonPurple) { addFiles() }
    private val library = cyberButton("BIBLIOTECA", "Abrir biblioteca por género", neonPurple, ::showLibrary)

    private val syncCardBorder = GradientDrawable().apply {
        cornerRadius = dp(6).toFloat()
        setColor(Color.rgb(8, 5, 18))
        setStroke(dp(1), neonCyan)
    }

    private val syncTitle = label(11f, neonCyan).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private val syncNote = label(10f, Color.rgb(210, 215, 235)).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private val syncProgress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 100
        progressTintList = ColorStateList.valueOf(neonCyan)
        indeterminateTintList = ColorStateList.valueOf(neonMagenta)
        progressBackgroundTintList = ColorStateList.valueOf(Color.argb(90, 0, 240, 255))
    }

    init {
        background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.rgb(38, 11, 60), Color.rgb(10, 4, 21), Color.rgb(28, 8, 45))
        )

        addView(coverView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(6), dp(12), dp(6))
        }

        // 1. Large Linux Console Clock, Date & System Icons
        content.addView(
            statusHeader,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )

        val trackRow = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(track, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(factButton, LinearLayout.LayoutParams(dp(58), dp(34)))
        }
        content.addView(trackRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        content.addView(
            status,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(1)
            }
        )

        // 3. Sleek Cyberpunk Song Progress Line (custom CyberSliderView + mm:ss)
        val progressRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(tvElapsed, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            addView(
                trackSeekBar,
                LinearLayout.LayoutParams(0, dp(28), 1f).apply {
                    marginStart = dp(4)
                    marginEnd = dp(4)
                }
            )
            addView(tvDuration, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        content.addView(
            progressRow,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2)
            }
        )

        // 4. Optimized 12-bar Cyberpunk Frequency Visualizer
        content.addView(
            visualizer,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(34)).apply {
                topMargin = dp(2)
                bottomMargin = dp(2)
            }
        )

        previous.textSize = 19f
        toggle.textSize = 21f
        next.textSize = 19f
        addRow(content, previous, toggle, next, height = 44)
        addRow(content, addMp3Btn, library, equalizerButton, height = 38)

        // Sleek Cyberpunk Volume Bar + Shuffle Row
        val volRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(label(11f, neonMagenta).apply {
                text = "VOL"
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            })
            addView(
                volumeBar,
                LinearLayout.LayoutParams(0, dp(34), 1f).apply {
                    marginStart = dp(4)
                    marginEnd = dp(4)
                }
            )
            addView(volumeValue)
            addView(
                shuffleButton,
                LinearLayout.LayoutParams(dp(84), dp(36)).apply {
                    marginStart = dp(6)
                }
            )
        }
        content.addView(
            volRow,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(38)).apply {
                topMargin = dp(4)
            }
        )

        // 5. Hablar voice button in the left panel
        content.addView(
            microphone,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(5)
            }
        )

        content.addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))

        // 6. Bottom Drive Sync Progress & Diagnostic Bar
        val syncCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(5), dp(8), dp(5))
            background = syncCardBorder
            isFocusable = true
            isClickable = true
            setOnClickListener { showSyncDetails() }

            addView(syncTitle)
            addView(
                syncProgress,
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(5)).apply {
                    topMargin = dp(3)
                    bottomMargin = dp(3)
                }
            )
            addView(syncNote)
        }
        content.addView(
            syncCard,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(5)
            }
        )

        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(
            rightBorderLine,
            LayoutParams(dp(2), LayoutParams.MATCH_PARENT, Gravity.END)
        )

        renderSync(sync)
        music.onChange = ::refresh
        refresh()
    }

    private fun showEqualizer() {
        val presets = MusicEqPreset.entries
        val descriptions = mapOf(
            MusicEqPreset.FLAT to "Sin alteración de frecuencias",
            MusicEqPreset.ROCK to "Graves firmes y agudos brillantes",
            MusicEqPreset.HIGH_ENERGY to "Pegada fuerte en bajos y brillo",
            MusicEqPreset.SYNTH_DARK to "Bajos profundos, agudos suaves",
            MusicEqPreset.BASS to "Refuerzo extra en subgraves",
            MusicEqPreset.VOICE to "Realce de medios y voces claras"
        )
        CyberDialogs.showChoiceDialog(
            context = context,
            title = "ECUALIZADOR :: AUDIO EQ",
            options = presets.map { CyberDialogs.Option(it.label.uppercase(Locale.ROOT), descriptions[it]) },
            initialSelected = presets.indexOf(music.eqPreset),
            accent = neonCyan,
            onSelectionChanged = { choice ->
                music.chooseEqualizer(presets[choice])
                if (music.eqFailed) {
                    android.widget.Toast.makeText(
                        context,
                        "El estéreo no ofrece ecualizador para esta salida.",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            },
            actions = listOf(CyberDialogs.Action("LISTO", neonMagenta))
        )
    }

    fun setArtwork(bitmap: Bitmap?) {
        val old = currentCoverBitmap
        currentCoverBitmap = bitmap
        coverView.setImageBitmap(bitmap)
        if (old != null && old !== bitmap && !old.isRecycled) {
            old.recycle()
        }
    }

    fun clearArtwork() {
        setArtwork(null)
    }

    fun setPanelActive(active: Boolean) {
        panelActive = active
        if (active) {
            statusHeader.start()
            progressHandler.removeCallbacks(progressTicker)
            progressHandler.post(progressTicker)
        } else {
            statusHeader.stop()
            progressHandler.removeCallbacks(progressTicker)
        }
        visualizer.setActive(active)
    }

    fun setUnlockHint(message: String?) {
        statusHeader.setUnlockHint(message)
    }

    private fun updateTrackProgress() {
        if (isUserSeeking) return
        val hasTrack = music.currentTitle != null
        val duration = if (hasTrack) music.durationMs else 0
        val position = if (hasTrack) music.currentPositionMs else 0
        trackSeekBar.isEnabled = hasTrack && duration > 0
        if (duration > 0) {
            tvElapsed.text = formatTime(position)
            tvDuration.text = formatTime(duration)
            trackSeekBar.progress = ((position.toLong() * 1000L) / duration).toInt().coerceIn(0, 1000)
        } else {
            tvElapsed.text = "00:00"
            tvDuration.text = "00:00"
            trackSeekBar.progress = 0
        }
    }

    private fun formatTime(ms: Int): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        val min = totalSec / 60
        val sec = totalSec % 60
        return String.format(Locale.US, "%02d:%02d", min, sec)
    }

    fun renderSync(state: DriveSyncStatus.State) {
        sync = state
        val accentColor = when (state.phase) {
            DriveSyncStatus.Phase.SEARCHING, DriveSyncStatus.Phase.DOWNLOADING -> neonCyan
            DriveSyncStatus.Phase.COMPLETE -> neonGreen
            DriveSyncStatus.Phase.WAITING -> neonAmber
            DriveSyncStatus.Phase.ERROR -> neonRed
            DriveSyncStatus.Phase.IDLE -> neonPurple
        }
        syncCardBorder.setStroke(dp(1), accentColor)
        syncTitle.setTextColor(accentColor)
        syncTitle.text = "DRIVE // ${state.summary}"

        syncProgress.progressTintList = ColorStateList.valueOf(accentColor)
        syncProgress.indeterminateTintList = ColorStateList.valueOf(accentColor)
        syncProgress.isIndeterminate = state.busy && state.percent == null
        if (!syncProgress.isIndeterminate) {
            syncProgress.progress = state.percent ?: when (state.phase) {
                DriveSyncStatus.Phase.COMPLETE, DriveSyncStatus.Phase.ERROR -> 100
                else -> 0
            }
        }

        syncNote.setTextColor(
            when {
                state.phase == DriveSyncStatus.Phase.ERROR || state.errors.isNotEmpty() -> Color.rgb(255, 130, 155)
                state.downloaded.isNotEmpty() -> Color.rgb(155, 255, 165)
                else -> Color.rgb(195, 225, 240)
            }
        )
        syncNote.text = when {
            state.phase == DriveSyncStatus.Phase.DOWNLOADING -> "▼ ${state.title}"
            state.phase == DriveSyncStatus.Phase.SEARCHING -> ">> Buscando rolas en Drive..."
            state.errors.isNotEmpty() -> "✕ ${state.errors.last()}"
            state.downloaded.isNotEmpty() -> "✓ Descargó (${state.downloaded.size}): ${state.downloaded.last()}"
            state.phase == DriveSyncStatus.Phase.WAITING -> "⏳ Sin Internet · toca para log"
            state.phase == DriveSyncStatus.Phase.COMPLETE -> "✓ Al día · toca para diagnóstico"
            else -> ">> Toca para diagnosticar / sync"
        }
    }

    private fun showSyncDetails() {
        val detail = buildString {
            appendLine("Estado: ${sync.summary}")
            appendLine("Pistas detectadas en Drive: ${sync.totalFoundInDrive}")
            if (sync.title.isNotBlank()) appendLine("Actual: ${sync.title}")
            if (sync.downloaded.isNotEmpty()) {
                appendLine().appendLine("✓ DESCARGADAS (${sync.downloaded.size}):")
                sync.downloaded.forEach { appendLine("  • $it") }
            }
            if (sync.errors.isNotEmpty()) {
                appendLine().appendLine("✕ ERRORES (${sync.errors.size}):")
                sync.errors.forEach { appendLine("  • $it") }
            }
            if (sync.logs.isNotEmpty()) {
                appendLine().appendLine(">> LOG DE DIAGNÓSTICO:")
                sync.logs.takeLast(12).forEach { appendLine(it) }
            }
        }.trim()
        CyberDialogs.showMessageDialog(
            context = context,
            title = "DRIVE // DIAGNÓSTICO",
            message = detail,
            accent = neonCyan,
            actions = listOf(
                CyberDialogs.Action("CERRAR", neonPurple),
                CyberDialogs.Action("REVISAR AHORA", neonCyan) { retrySync() }
            )
        )
    }

    private fun showLibrary() {
        val genres = music.genres
        val labels = listOf("Todas las rolas") + genres
        CyberDialogs.showChoiceDialog(
            context = context,
            title = "BIBLIOTECA DE MÚSICA",
            options = labels.map { CyberDialogs.Option(it) },
            accent = neonPurple,
            onItemInstantClick = { choice, dialog ->
                dialog.dismiss()
                showTracks(genres.getOrNull(choice - 1))
            },
            actions = listOf(
                CyberDialogs.Action("EDITAR GÉNERO", neonCyan) { chooseTrackToEdit() },
                CyberDialogs.Action("CERRAR", neonMagenta)
            )
        )
    }

    private fun showTracks(genre: String?) {
        val tracks = music.entries(genre)
        CyberDialogs.showChoiceDialog(
            context = context,
            title = genre ?: "TODAS LAS ROLAS",
            options = tracks.map { CyberDialogs.Option(it.title, it.genre) },
            accent = neonCyan,
            onItemInstantClick = { choice, dialog ->
                dialog.dismiss()
                music.select(tracks[choice].position, genre)
            },
            actions = listOf(
                CyberDialogs.Action("VOLVER", neonPurple) { showLibrary() },
                CyberDialogs.Action("CERRAR", neonMagenta)
            )
        )
    }

    private fun chooseTrackToEdit() {
        val tracks = music.entries(null)
        CyberDialogs.showChoiceDialog(
            context = context,
            title = "ELIGE UNA ROLA",
            options = tracks.map { CyberDialogs.Option(it.title, it.genre) },
            accent = neonPurple,
            onItemInstantClick = { choice, dialog ->
                dialog.dismiss()
                editGenre(tracks[choice])
            },
            actions = listOf(
                CyberDialogs.Action("VOLVER", neonCyan) { showLibrary() }
            )
        )
    }

    private fun editGenre(entry: LocalMp3Player.LibraryEntry) {
        CyberDialogs.showInputDialog(
            context = context,
            title = entry.title,
            initialValue = entry.genre,
            hint = "Género",
            accent = neonCyan,
            onSave = { value ->
                music.setGenre(entry.position, value)
                showLibrary()
            },
            onCancel = { showLibrary() }
        )
    }

    private fun refresh() {
        val title = music.currentTitle
        track.text = title ?: "[ SIN PISTAS ]"
        status.text = music.error ?: if (title == null) {
            "Importa MP3 o espera sync de Drive"
        } else {
            "${music.currentGenre} · ${music.positionLabel} · ${if (music.isActive) "PLAYING" else "PAUSED"}"
        }
        previous.isEnabled = title != null
        toggle.isEnabled = true
        toggle.alpha = if (title != null) 1f else 0.72f
        next.isEnabled = title != null
        library.isEnabled = title != null
        toggle.text = if (music.isActive) "Ⅱ" else "▶"
        toggle.contentDescription = if (music.isActive) "Pausar" else "Reproducir"

        volumeBar.progress = music.volume
        volumeValue.text = "${music.volume}%"

        updateTrackProgress()
        progressHandler.removeCallbacks(progressTicker)
        if (panelActive && music.isActive) {
            progressHandler.postDelayed(progressTicker, 500L)
        }

        visualizer.updateAudioState(music.isActive, music.audioSessionId)
        factButton.isEnabled = music.currentUri != null
        equalizerButton.text = if (music.eqPreset == MusicEqPreset.FLAT) "EQ" else "EQ · ON"
        shuffleButton.text = if (music.shuffle) "ALEAT. ✓" else "ALEATORIO"
        shuffleButton.contentDescription = if (music.shuffle) "Desactivar aleatorio" else "Activar aleatorio"
        onMusicChanged(this)
    }

    private fun addRow(parent: LinearLayout, vararg buttons: Button, height: Int) {
        val row = LinearLayout(context)
        buttons.forEachIndexed { index, button ->
            row.addView(
                button,
                LinearLayout.LayoutParams(0, dp(height), 1f).apply {
                    if (index > 0) marginStart = dp(6)
                }
            )
        }
        parent.addView(
            row,
            LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(5)
            }
        )
    }

    private fun label(size: Float, color: Int) = TextView(context).apply {
        textSize = size
        typeface = Typeface.MONOSPACE
        setTextColor(color)
    }

    private fun cyberButton(
        title: String,
        description: String,
        strokeColor: Int,
        action: () -> Unit
    ) = monButton(context, title, description, strokeColor, action)

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        progressHandler.removeCallbacks(progressTicker)
    }
}
