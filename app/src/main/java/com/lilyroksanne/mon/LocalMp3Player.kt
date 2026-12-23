package com.lilyroksanne.mon

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.lilyroksanne.mon.util.MonLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal class LocalMp3Player(
    private val context: Context,
    private val preferences: SharedPreferences,
    private val state: MonStateStore
) {
    private data class Track(val uri: Uri, val title: String, val genre: String)
    data class LibraryEntry(val position: Int, val title: String, val genre: String)

    private val mainHandler = Handler(Looper.getMainLooper())
    private val importer = Mp3Import(context)
    private val drive = MusicDownloads(context)
    private val driveUpdates = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        val saved = key?.let(drive::savedTrack) ?: return@OnSharedPreferenceChangeListener
        runOnMain { addDownload(saved) }
    }
    private val importLock = Mutex()
    private var queueGenre: String? = null

    private val library = mutableListOf<Track>()
    private var index = 0
    private var player: MediaPlayer? = null
    private var equalizer: Equalizer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    var eqPreset = MusicEqPreset.entries.firstOrNull { it.name == state.get("eqPreset") }
        ?: MusicEqPreset.FLAT
        private set
    var eqFailed = false
        private set
    private var ready = false
    private var playWhenReady = false
    private var pendingPositionMs = 0
    private var previousCheckpoint = 0L
    private var restored = false
    var volume: Int = state.int("volume", 100).coerceIn(0, 100)
        private set
    var shuffle: Boolean = state.bool("shuffle", false)
        private set
    private var speechDucking = false
    private var pausedForSpeech = false
    private var micDucking = false
    private val duckWatchdogHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val duckWatchdogRunnable = Runnable {
        if (micDucking) {
            micDucking = false
            applyVolume()
        }
    }
    private val shuffled = mutableListOf<Int>()
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val audioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(audioAttributes)
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener { change ->
            if (change == AudioManager.AUDIOFOCUS_LOSS || (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT && !speechDucking && !micDucking)) {
                runOnMain { pause() }
            }
        }
        .build()

    var onChange: (() -> Unit)? = null
    var error: String? = null
        private set
    val genres: List<String> get() = library.map { it.genre }.distinct().sorted()
    val currentGenre: String? get() = library.getOrNull(index)?.genre
    val currentUri: Uri? get() = library.getOrNull(index)?.uri
    val currentTitle: String? get() = library.getOrNull(index)?.title
    val positionLabel: String get() = if (library.isEmpty()) "" else "${index + 1} / ${library.size}"
    val isActive: Boolean get() = playWhenReady
    val audioSessionId: Int get() = runCatching { player?.audioSessionId ?: 0 }.getOrDefault(0)
    val durationMs: Int
        get() = if (ready) runCatching { player?.duration?.coerceAtLeast(0) ?: 0 }.getOrDefault(0) else 0
    val currentPositionMs: Int
        get() = if (ready) runCatching { player?.currentPosition?.coerceAtLeast(0) ?: 0 }.getOrDefault(0) else 0

    fun seekTo(positionMs: Int) {
        if (!ready) return
        val maxDuration = durationMs
        val target = if (maxDuration > 0) positionMs.coerceIn(0, maxDuration) else positionMs.coerceAtLeast(0)
        runCatching { player?.seekTo(target) }
        checkpointPlayback(target)
    }

    init {
        val saved = runCatching { JSONArray(preferences.getString("tracks", "[]") ?: "[]") }
            .getOrDefault(JSONArray())
        for (i in 0 until saved.length()) {
            val entry = saved.optJSONObject(i) ?: continue
            val uri = entry.optString("uri")
            val title = entry.optString("title")
            if (uri.isNotBlank() && title.isNotBlank()) {
                library.add(Track(Uri.parse(uri), title, cleanGenre(entry.optString("genre"))))
            }
        }
        drive.savedTracks().forEach(::addDownloadInternal)
        drive.index.registerOnSharedPreferenceChangeListener(driveUpdates)
        val storedUri = state.playback()?.uri
        val savedPosition = library.indexOfFirst { it.uri.toString() == storedUri }
        index = if (savedPosition >= 0) savedPosition
            else preferences.getInt("index", 0).coerceIn(0, library.lastIndex.coerceAtLeast(0))
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    private fun notifyChanged() {
        runOnMain { onChange?.invoke() }
    }

    suspend fun addFiles(uris: List<Uri>): String? = importLock.withLock {
        if (uris.isEmpty()) return@withLock null
        var added = 0
        var skipped = 0
        for (uri in uris.distinct()) {
            try {
                val copy = withContext(Dispatchers.IO) { importer.copy(uri) }
                withContext(Dispatchers.Main) {
                    if (library.none { it.uri == copy.uri }) {
                        val oldPosition = library.indexOfFirst { it.uri == uri }
                        val imported = Track(copy.uri, copy.title, cleanGenre(copy.genre))
                        if (oldPosition >= 0) library[oldPosition] = imported else library.add(imported)
                        added++
                        saveLibrary()
                        onChange?.invoke()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                skipped++
            }
        }
        when {
            skipped > 0 -> "Guardadas: $added. No se pudieron importar $skipped archivos MP3."
            added == 0 -> "Estas pistas ya están en tu biblioteca."
            added == 1 -> "Guardé una rola en la biblioteca."
            else -> "Guardé $added rolas en la biblioteca."
        }
    }

    fun addDownload(download: MusicDownloads.SavedTrack): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { addDownloadInternal(download) }
            return true
        }
        return addDownloadInternal(download)
    }

    private fun addDownloadInternal(download: MusicDownloads.SavedTrack): Boolean {
        val uri = Uri.fromFile(download.file)
        if (library.any { it.uri == uri }) return false
        library.add(Track(uri, download.title, cleanGenre(download.genre)))
        saveLibrary()
        onChange?.invoke()
        return true
    }

    fun positionOf(download: MusicDownloads.SavedTrack): Int {
        val uri = Uri.fromFile(download.file)
        return library.indexOfFirst { it.uri == uri }
    }

    fun entries(genre: String?): List<LibraryEntry> = library.mapIndexedNotNull { position, track ->
        if (genre == null || track.genre == genre) LibraryEntry(position, track.title, track.genre)
        else null
    }

    fun applyFoundGenre(uri: Uri, genre: String) {
        val position = library.indexOfFirst { it.uri == uri }
        if (library.getOrNull(position)?.genre == UNTAGGED) setGenre(position, genre)
    }

    fun setGenre(position: Int, genre: String) {
        val track = library.getOrNull(position) ?: return
        library[position] = track.copy(genre = cleanGenre(genre))
        if (position == index && queueGenre != null) queueGenre = library[position].genre
        saveLibrary()
        notifyChanged()
    }

    fun select(position: Int, genre: String? = null) {
        if (position in library.indices) {
            if (queueGenre != genre) shuffled.clear()
            queueGenre = genre
            load(position)
        }
    }

    fun step(delta: Int) {
        val queue = entries(queueGenre)
        if (queue.isEmpty()) return
        if (shuffle && delta > 0) {
            load(shuffledNext(queue))
            return
        }
        val current = queue.indexOfFirst { it.position == index }
        val goal = if (current == -1) 0 else Math.floorMod(current + delta, queue.size)
        load(queue[goal].position)
    }

    val voiceVolumeGain: Float
        get() = ((volume / 100f)).coerceIn(0.17f, 1f)

    fun setVolumeLevel(value: Int) {
        volume = value.coerceIn(0, 100)
        state.put("volume", volume.toString())
        applyVolume()
        runCatching {
            val maxIdx = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (maxIdx > 0) {
                val targetIdx = kotlin.math.round((volume / 100f) * maxIdx).toInt().coerceIn(0, maxIdx)
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetIdx, 0)
            }
        }
        notifyChanged()
    }

    fun syncFromDeviceVolume(): Boolean {
        return runCatching {
            val maxIdx = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (maxIdx <= 0) return false
            val curIdx = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            val pct = kotlin.math.round((curIdx.toFloat() / maxIdx.toFloat()) * 100f).toInt().coerceIn(0, 100)
            if (kotlin.math.abs(pct - volume) >= 3) {
                volume = pct
                state.put("volume", volume.toString())
                notifyChanged()
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }

    private val speechWatchdogRunnable = Runnable {
        if (speechDucking) {
            resumeAfterSpeech()
        }
    }

    fun pauseForSpeech() {
        duckWatchdogHandler.removeCallbacks(speechWatchdogRunnable)
        speechDucking = true
        duckWatchdogHandler.postDelayed(speechWatchdogRunnable, 25_000L)
        if (playWhenReady) {
            pausedForSpeech = true
            playWhenReady = false
            if (ready) runCatching { player?.pause() }
            notifyChanged()
        }
    }

    fun resumeAfterSpeech() {
        duckWatchdogHandler.removeCallbacks(speechWatchdogRunnable)
        speechDucking = false
        if (pausedForSpeech) {
            pausedForSpeech = false
            play()
        } else {
            applyVolume()
        }
    }

    fun setSpeechDucking(enabled: Boolean) {
        if (enabled) pauseForSpeech() else resumeAfterSpeech()
    }

    fun setMicDucking(enabled: Boolean) {
        duckWatchdogHandler.removeCallbacks(duckWatchdogRunnable)
        micDucking = enabled
        if (enabled) {
            duckWatchdogHandler.postDelayed(duckWatchdogRunnable, 25_000L)
        }
        applyVolume()
    }

    private fun applyVolume() {
        // El volumen principal lo controla el dispositivo (AudioManager.STREAM_MUSIC);
        // el reproductor queda al 100% y solo baja suavemente (0.58f) cuando Alice o Lily hablan.
        val level = when {
            volume <= 0 -> 0f
            micDucking -> 0.58f
            else -> 1f
        }
        if (ready) {
            runCatching { player?.setVolume(level, level) }
            runCatching { loudnessEnhancer?.enabled = false }
            runCatching { equalizer?.let { eqPreset.applyTo(it) } }
        }
    }

    private fun applyDspVolumeAttenuation(norm: Float) {
        if (!ready || audioSessionId == 0) return
        val attenMb = ((norm.coerceIn(0f, 1f) - 1f) * 2000f).toInt()
        runCatching {
            val le = loudnessEnhancer ?: LoudnessEnhancer(audioSessionId).also { loudnessEnhancer = it }
            le.setTargetGain(attenMb)
            le.enabled = attenMb < -30
        }
        // Si el EQ está activo o necesitamos atenuar por hardware DSP cuando el estéreo ignora setVolume
        if (norm < 0.98f || equalizer != null) {
            runCatching {
                val eq = equalizer ?: Equalizer(0, audioSessionId).also { equalizer = it }
                val range = eq.bandLevelRange
                val minMb = range[0].toInt()
                val maxMb = range[1].toInt()
                eqPreset.applyTo(eq)
                val bandOffset = ((norm.coerceIn(0f, 1f) - 1f) * 1500f).toInt()
                for (b in 0 until eq.numberOfBands.toInt()) {
                    val cur = eq.getBandLevel(b.toShort()).toInt()
                    eq.setBandLevel(b.toShort(), (cur + bandOffset).coerceIn(minMb, maxMb).toShort())
                }
                eq.enabled = true
            }
        }
    }

    fun toggleShuffle() {
        shuffle = !shuffle
        shuffled.clear()
        state.put("shuffle", shuffle.toString())
        notifyChanged()
    }

    private fun shuffledNext(queue: List<LibraryEntry>): Int {
        val positions = queue.map { it.position }
        shuffled.retainAll(positions.toSet())
        shuffled.remove(index)
        if (shuffled.isEmpty()) shuffled.addAll(positions.filter { it != index }.shuffled())
        return if (shuffled.isNotEmpty()) shuffled.removeAt(shuffled.lastIndex) else positions.first()
    }

    private fun cleanGenre(genre: String?): String {
        val cleaned = genre?.trim().orEmpty().take(80)
        if (cleaned.isEmpty()) return UNTAGGED
        return library.firstOrNull { it.genre.equals(cleaned, ignoreCase = true) }?.genre ?: cleaned
    }

    fun play() {
        pausedForSpeech = false
        if (library.isEmpty() || playWhenReady) return
        val current = player
        if (current == null) {
            load(index)
        } else {
            playWhenReady = true
            if (ready) start(current)
            checkpointPlayback()
            notifyChanged()
        }
    }

    fun resumeSavedPlayback() {
        if (restored) return
        restored = true
        val previous = state.playback() ?: return
        val position = library.indexOfFirst { it.uri.toString() == previous.uri }
        if (position >= 0) load(position, previous.positionMs, previous.playing)
    }

    fun checkpointIfPlaying() {
        if (playWhenReady && SystemClock.elapsedRealtime() - previousCheckpoint >= 12_000) checkpointPlayback()
    }

    private fun checkpointPlayback(position: Int = if (ready) currentPositionMs else pendingPositionMs) {
        val uri = currentUri ?: return
        previousCheckpoint = SystemClock.elapsedRealtime()
        state.storePlayback(uri.toString(), position, playWhenReady)
    }

    fun pauseForBackground(releaseDecoder: Boolean = false) {
        val wasPlaying = playWhenReady || pausedForSpeech
        pausedForSpeech = false
        speechDucking = false
        if (releaseDecoder && player != null) {
            playWhenReady = wasPlaying
            checkpointPlayback()
            restored = false
            releasePlayer()
            notifyChanged()
            return
        }
        if (wasPlaying) {
            playWhenReady = true
            checkpointPlayback()
            restored = false
        }
        pause(save = false)
    }

    fun pause(save: Boolean = true) {
        pausedForSpeech = false
        playWhenReady = false
        if (ready) runCatching { player?.pause() }
        if (save) checkpointPlayback()
        audioManager.abandonAudioFocusRequest(focusRequest)
        notifyChanged()
    }

    private fun load(position: Int, resumeMs: Int = 0, autoPlay: Boolean = true) {
        MonLogger.d("Mp3Player", "Cargando pista: índice=$position, posiciónMs=$resumeMs, reproducir=$autoPlay")
        releasePlayer()
        index = position
        preferences.edit().putInt("index", index).apply()
        error = null
        playWhenReady = autoPlay
        pendingPositionMs = resumeMs
        checkpointPlayback()
        val next = MediaPlayer()
        player = next
        try {
            next.setAudioAttributes(audioAttributes)
            next.setDataSource(context, library[index].uri)
            next.setOnPreparedListener {
                if (it === player) {
                    ready = true
                    applyVolume()
                    applyEqualizer()
                    if (pendingPositionMs > 0) it.seekTo(pendingPositionMs.coerceAtMost(durationMs))
                    if (playWhenReady) start(it)
                    notifyChanged()
                }
            }
            next.setOnCompletionListener {
                if (it !== player) return@setOnCompletionListener
                val queue = entries(queueGenre)
                if (shuffle && queue.size > 1) {
                    load(shuffledNext(queue))
                    return@setOnCompletionListener
                }
                val after = queue.firstOrNull { entry -> entry.position > index }
                if (after != null) {
                    load(after.position)
                } else {
                    it.seekTo(0)
                    pause(save = false)
                    checkpointPlayback(0)
                }
            }
            next.setOnErrorListener { source, _, _ ->
                if (source === player) reportError("No pude abrir este MP3. Revisa el archivo o elige otra pista.")
                true
            }
            next.prepareAsync()
            notifyChanged()
        } catch (_: Exception) {
            reportError("No pude abrir este MP3. Revisa el archivo o elige otra pista.")
        }
    }

    fun chooseEqualizer(preset: MusicEqPreset) {
        MonLogger.i("Mp3Player", "Ecualizador seleccionado: ${preset.name}")
        eqPreset = preset
        state.put("eqPreset", preset.name)
        applyEqualizer()
        notifyChanged()
    }

    private fun applyEqualizer() {
        if (!ready || audioSessionId == 0) return
        eqFailed = false
        if (eqPreset == MusicEqPreset.FLAT && equalizer == null) return
        try {
            val effect = equalizer ?: Equalizer(0, audioSessionId).also { equalizer = it }
            eqPreset.applyTo(effect)
        } catch (_: RuntimeException) {
            eqFailed = true
            runCatching { equalizer?.release() }
            equalizer = null
        }
    }

    private fun start(current: MediaPlayer) {
        if (audioManager.requestAudioFocus(focusRequest) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            playWhenReady = false
            error = "El audio no está disponible en este momento."
            return
        }
        error = null
        try {
            current.start()
            applyVolume()
        } catch (_: IllegalStateException) {
            reportError("No pude reproducir este MP3.")
        }
    }

    private fun reportError(message: String) {
        MonLogger.w("Mp3Player", message)
        releasePlayer()
        error = message
        notifyChanged()
    }

    private fun saveLibrary() {
        val contents = JSONArray()
        library.forEach { track ->
            contents.put(
                JSONObject()
                    .put("uri", track.uri.toString())
                    .put("title", track.title)
                    .put("genre", track.genre)
            )
        }
        preferences.edit().putString("tracks", contents.toString()).apply()
    }

    private fun releasePlayer() {
        runCatching { equalizer?.release() }
        equalizer = null
        runCatching { loudnessEnhancer?.release() }
        loudnessEnhancer = null
        eqFailed = false
        pausedForSpeech = false
        playWhenReady = false
        ready = false
        runCatching { player?.release() }
        player = null
        audioManager.abandonAudioFocusRequest(focusRequest)
    }

    fun close() {
        drive.index.unregisterOnSharedPreferenceChangeListener(driveUpdates)
        onChange = null
        releasePlayer()
    }

    private companion object {
        const val UNTAGGED = "Sin género"
        const val VOICE_VOLUME_MULTIPLIER = 1.17f
    }
}
