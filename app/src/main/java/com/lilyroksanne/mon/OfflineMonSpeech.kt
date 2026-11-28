package com.lilyroksanne.mon

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.zip.ZipInputStream

/**
 * Optimized offline Spanish speech recognizer powered by Vosk:
 * - Caches the unpacked Vosk Model in RAM across calls (cuts startup from ~5s down to <80ms).
 * - Streams 50ms audio frames and monitors partial results for an end-of-speech grace period,
 *   so short car commands ("pon música", "siguiente rola") respond almost immediately.
 */
internal class OfflineMonSpeech(private val context: Context) {

    suspend fun warmUp() {
        modelLock.withLock {
            if (cachedModel != null) return
            val dir = unpack(context.applicationContext)
            currentCoroutineContext().ensureActive()
            cachedModel = Model(dir.path)
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun listen(
        onReady: () -> Unit,
        onPartial: (String) -> Unit = {}
    ): String = microphone.withLock {
        val model = getOrLoadModel()
        currentCoroutineContext().ensureActive()

        Recognizer(model, SAMPLE_RATE.toFloat()).use { recognizer ->
            val encoding = AudioFormat.ENCODING_PCM_16BIT
            val channels = AudioFormat.CHANNEL_IN_MONO
            val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, channels, encoding)
            check(minimum > 0) { "El micrófono no admite audio de 16 kHz." }
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                channels,
                encoding,
                maxOf(minimum * 2, 3200)
            )
            try {
                check(recorder.state == AudioRecord.STATE_INITIALIZED) { "El micrófono no está disponible." }
                recorder.startRecording()
                check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                onReady()

                val samples = ShortArray(800) // 50ms chunks for fast partial updates & endpointing
                val startMs = SystemClock.elapsedRealtime()
                val maxTotalDeadline = startMs + 11_000L
                val noSpeechDeadline = startMs + 5_000L

                val segments = mutableListOf<String>()
                var lastPartial = ""
                var lastSpeechChangeMs = 0L

                while (SystemClock.elapsedRealtime() < maxTotalDeadline) {
                    currentCoroutineContext().ensureActive()
                    val count = recorder.read(samples, 0, samples.size)
                    check(count >= 0) { "El estéreo no pudo leer del micrófono." }
                    val now = SystemClock.elapsedRealtime()

                    if (count > 0) {
                        if (recognizer.acceptWaveForm(samples, count)) {
                            val phrase = extractField(recognizer.result, "text")
                            if (phrase.isNotBlank()) {
                                segments += phrase
                                lastPartial = ""
                                lastSpeechChangeMs = now
                            }
                        } else {
                            val partial = extractField(recognizer.partialResult, "partial")
                            if (partial.isNotBlank() && partial != lastPartial) {
                                lastPartial = partial
                                lastSpeechChangeMs = now
                                onPartial((segments + partial).joinToString(" "))
                            }
                        }
                    }

                    if (lastSpeechChangeMs > 0 && (now - lastSpeechChangeMs) >= 1_650L) {
                        val finalized = extractField(recognizer.finalResult, "text")
                        return@withLock (segments + finalized.ifBlank { lastPartial }).filter(String::isNotBlank).joinToString(" ")
                    }

                    // No speech detected at all within 5s -> stop waiting
                    if (lastSpeechChangeMs == 0L && now >= noSpeechDeadline) {
                        break
                    }
                }
                val finalPhrase = extractField(recognizer.finalResult, "text")
                (segments + finalPhrase.ifBlank { lastPartial }).filter(String::isNotBlank).joinToString(" ")
            } finally {
                runCatching { recorder.stop() }
                recorder.release()
            }
        }
    }

    private suspend fun getOrLoadModel(): Model = modelLock.withLock {
        cachedModel?.let { return@withLock it }
        val dir = unpack(context.applicationContext)
        currentCoroutineContext().ensureActive()
        Model(dir.path).also { cachedModel = it }
    }

    private suspend fun unpack(appContext: Context): File {
        val destination = File(appContext.noBackupFilesDir, "vosk-es-0.42")
        val ready = File(destination, ".ready")
        if (ready.isFile && File(destination, "am/final.mdl").isFile) return destination
        destination.mkdirs()
        val root = destination.canonicalPath + File.separator
        val asset = try {
            appContext.assets.open(MODEL_ASSET)
        } catch (error: java.io.FileNotFoundException) {
            throw IllegalStateException("Esta instalación no trae el modelo en español. Actualiza Mon con la APK completa.", error)
        }
        ZipInputStream(asset.buffered()).use { zip ->
            val buffer = ByteArray(64 * 1024)
            var entry = zip.nextEntry
            while (entry != null) {
                val name = entry.name.removePrefix("vosk-model-small-es-0.42/")
                if (name.isNotEmpty() && !entry.isDirectory) {
                    val output = File(destination, name)
                    check(output.canonicalPath.startsWith(root))
                    output.parentFile?.mkdirs()
                    output.outputStream().buffered().use {
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = zip.read(buffer)
                            if (count == -1) break
                            it.write(buffer, 0, count)
                        }
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        check(File(destination, "am/final.mdl").isFile)
        ready.writeText("0.42")
        return destination
    }

    private fun extractField(json: String, key: String): String =
        runCatching { JSONObject(json).optString(key).trim() }.getOrDefault("")

    companion object {
        private const val SAMPLE_RATE = 16000
        private const val MODEL_ASSET = "vosk-es-0.42.zip"
        private val microphone = Mutex()
        private val modelLock = Mutex()
        @Volatile
        private var cachedModel: Model? = null

        fun releaseCachedModel() {
            val model = cachedModel
            cachedModel = null
            if (model != null) {
                runCatching { model.close() }
            }
        }
    }
}
