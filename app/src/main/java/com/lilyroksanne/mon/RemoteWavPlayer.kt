package com.lilyroksanne.mon

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.audiofx.LoudnessEnhancer
import android.os.Handler
import android.os.Looper
import android.util.Base64
import com.lilyroksanne.mon.util.MonLogger
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.GZIPInputStream

/**
 * Reproductor y caché de lo que dice Alice. Cada archivo se llama `<checksum>__<voz>.<ext>`, para no pedir dos veces
 * la misma frase y saber con qué voz quedó guardada.
 */
internal class RemoteWavPlayer(
    private val context: Context,
    private val onLog: (String) -> Unit = {}
) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val cacheDir: File by lazy {
        File(context.applicationContext.filesDir, "alice_wavs").apply { mkdirs() }
    }
    private var player: MediaPlayer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var activeFinishCallback: (() -> Unit)? = null
    @Volatile
    private var voiceGain: Float = 2.0f

    fun setVoiceVolume(volPercent: Int) {
        voiceGain = (volPercent.coerceIn(0, 300) / 100f)
        mainHandler.post {
            applyPlayerGain()
        }
    }

    private fun applyPlayerGain() {
        val mp = player ?: return
        val baseVol = voiceGain.coerceIn(0f, 1f)
        runCatching { mp.setVolume(baseVol, baseVol) }
        val boostMb = if (voiceGain > 1.0f) ((voiceGain - 1.0f) * 900f).toInt().coerceIn(0, 1800) else 0
        runCatching {
            if (boostMb > 0 && mp.audioSessionId != 0) {
                val le = loudnessEnhancer ?: LoudnessEnhancer(mp.audioSessionId).also { loudnessEnhancer = it }
                le.setTargetGain(boostMb)
                le.enabled = true
            } else {
                loudnessEnhancer?.enabled = false
            }
        }
    }
    private val safetyRunnable = Runnable {
        MonLogger.w("RemoteWavPlayer", "Timeout de reproducción WAV -> restaurando música")
        finishPlayback()
    }

    private fun files(): List<File> =
        cacheDir.listFiles { f -> f.isFile && f.extension in EXTENSIONS && f.length() > 44L }?.toList().orEmpty()

    private fun find(checksum: String): File? = files().firstOrNull { it.nameWithoutExtension.substringBefore(SEP) == checksum }

    private fun voiceOf(file: File) = file.nameWithoutExtension.substringAfter(SEP, "")

    @Volatile private var currentVoices: Set<String> = emptySet()

    /** Las voces que Alice usa hoy. Las grabaciones de antes, que no dicen de qué voz son, ya no sirven. */
    fun setCurrentVoices(names: List<String>) {
        currentVoices = names.map(::cleanName).toSet()
        files().filter { voiceOf(it).isEmpty() }.forEach { it.delete() }
        trimCacheIfNeeded(MAX_FILES)
    }

    fun voicesSummary(): String {
        val byVoice = files().groupingBy { voiceOf(it).ifEmpty { "sin voz anotada" } }.eachCount()
        return byVoice.entries.sortedByDescending { it.value }
            .joinToString(", ") { (v, n) -> "$v ($n)" + if (v in currentVoices) " ✓" else "" }
            .ifEmpty { "ninguna todavía" }
    }

    private fun cleanName(raw: String) = raw.filter { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }.take(80)

    fun saveVoice(checksum: String, voice: String, ext: String, b64: String): Boolean {
        if (checksum.isEmpty() || !checksum.all { it.isLetterOrDigit() } || ext !in EXTENSIONS) return false
        val tmp = File(cacheDir, "$checksum.part")
        return runCatching {
            tmp.writeBytes(Base64.decode(b64, Base64.DEFAULT))
            find(checksum)?.delete()
            check(tmp.length() > 44L && tmp.renameTo(File(cacheDir, checksum + SEP + cleanName(voice) + "." + ext)))
            trimCacheIfNeeded(MAX_FILES)
        }.onFailure {
            tmp.delete()
            onLog("No se guardó la voz $checksum: ${it.message}")
        }.isSuccess
    }

    fun cachedChecksumsCsv(limit: Int = 200): String {
        return files().sortedByDescending { it.lastModified() }.take(limit)
            .joinToString(",") { it.nameWithoutExtension.substringBefore(SEP) }
    }

    fun cachedCount(): Int = files().size

    fun saveGzipBase64Wav(checksum: String, b64: String): File? {
        if (checksum.isBlank() || b64.isBlank()) {
            onLog("WAV save abortado: checksum o b64 vacío")
            return null
        }
        return runCatching {
            val gzBytes = Base64.decode(b64, Base64.DEFAULT)
            val dest = File(cacheDir, "$checksum.wav")
            val tmp = File(cacheDir, "$checksum.wav.part")
            GZIPInputStream(ByteArrayInputStream(gzBytes)).use { input ->
                tmp.outputStream().use { output ->
                    input.copyTo(output, bufferSize = 16 * 1024)
                }
            }
            if (tmp.isFile && tmp.length() > 44L) {
                if (dest.exists()) dest.delete()
                if (tmp.renameTo(dest)) {
                    trimCacheIfNeeded(MAX_FILES)
                    onLog("WAV guardado OK: $checksum (${dest.length() / 1024} KB)")
                    dest
                } else {
                    tmp.delete()
                    onLog("WAV error al renombrar tmp -> $checksum")
                    null
                }
            } else {
                tmp.delete()
                onLog("WAV descomprimido inválido (<44B) para $checksum")
                null
            }
        }.onFailure {
            onLog("WAV error gunzip/decode $checksum: ${it.message}")
        }.getOrNull()
    }

    fun playIfCached(
        checksum: String,
        onStart: () -> Unit,
        onDone: () -> Unit
    ): Boolean {
        val file = find(checksum) ?: return false
        file.setLastModified(System.currentTimeMillis())

        mainHandler.post {
            finishPlayback(notifyPrevious = false)
            activeFinishCallback = onDone
            onStart()
            runCatching {
                val mp = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    setDataSource(file.absolutePath)
                    setVolume(voiceGain, voiceGain)
                    setOnCompletionListener {
                        onLog("WAV terminado ($checksum)")
                        finishPlayback()
                    }
                    setOnErrorListener { _, what, extra ->
                        onLog("WAV MediaPlayer error ($checksum): what=$what extra=$extra")
                        finishPlayback()
                        true
                    }
                    prepare()
                    player = this
                    applyPlayerGain()
                    start()
                }
                onLog("WAV reproduciendo ($checksum, ${file.length() / 1024} KB, gain=${(voiceGain * 100).toInt()}%)")
                mainHandler.removeCallbacks(safetyRunnable)
                mainHandler.postDelayed(safetyRunnable, maxOf(25_000L, (player?.duration ?: 0) + 4_000L))
            }.onFailure {
                onLog("WAV error al iniciar MediaPlayer ($checksum): ${it.message}")
                MonLogger.w("RemoteWavPlayer", "Error reproduciendo WAV $checksum: ${it.message}")
                finishPlayback()
            }
        }
        return true
    }

    fun stop() {
        mainHandler.post { finishPlayback() }
    }

    private fun finishPlayback(notifyPrevious: Boolean = true) {
        mainHandler.removeCallbacks(safetyRunnable)
        runCatching { loudnessEnhancer?.enabled = false }
        runCatching { loudnessEnhancer?.release() }
        loudnessEnhancer = null
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        val cb = activeFinishCallback
        activeFinishCallback = null
        if (notifyPrevious) cb?.invoke()
    }

    private fun trimCacheIfNeeded(maxFiles: Int) {
        val files = files()
        if (files.size <= maxFiles) return
        // Primero se van las de voces que ya no se usan.
        files.sortedWith(compareBy({ voiceOf(it) in currentVoices }, { it.lastModified() }))
            .take(files.size - maxFiles)
            .forEach { runCatching { it.delete() } }
    }

    private companion object {
        const val SEP = "__"
        const val MAX_FILES = 150
        val EXTENSIONS = setOf("m4a", "wav")
    }
}
