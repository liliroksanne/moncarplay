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

internal class OfflineMonSpeech(private val context: Context) {
    @SuppressLint("MissingPermission")
    suspend fun listen(onReady: () -> Unit): String = microphone.withLock {
        val modelDirectory = unpack()
        currentCoroutineContext().ensureActive()
        Model(modelDirectory.path).use { model ->
            Recognizer(model, SAMPLE_RATE.toFloat()).use { recognizer ->
                val encoding = AudioFormat.ENCODING_PCM_16BIT
                val channels = AudioFormat.CHANNEL_IN_MONO
                val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, channels, encoding)
                check(minimum > 0) { "El micrófono no admite audio de 16 kHz." }
                val recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, channels, encoding,
                    maxOf(minimum * 2, 4096)
                )
                try {
                    check(recorder.state == AudioRecord.STATE_INITIALIZED) { "El micrófono no está disponible." }
                    recorder.startRecording()
                    check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                    onReady()
                    val samples = ShortArray(1600)
                    val deadline = SystemClock.elapsedRealtime() + 9_000
                    while (SystemClock.elapsedRealtime() < deadline) {
                        currentCoroutineContext().ensureActive()
                        val count = recorder.read(samples, 0, samples.size)
                        check(count >= 0) { "El estéreo no pudo leer del micrófono." }
                        if (count > 0 && recognizer.acceptWaveForm(samples, count)) {
                            val phrase = text(recognizer.result)
                            if (phrase.isNotBlank()) return@withLock phrase
                        }
                    }
                    text(recognizer.finalResult)
                } finally {
                    runCatching { recorder.stop() }
                    recorder.release()
                }
            }
        }
    }

    private suspend fun unpack(): File {
        val destination = File(context.noBackupFilesDir, "vosk-es-0.42")
        val ready = File(destination, ".ready")
        if (ready.isFile && File(destination, "am/final.mdl").isFile) return destination
        destination.mkdirs()
        val root = destination.canonicalPath + File.separator
        val asset = try {
            context.assets.open(MODEL_ASSET)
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

    private fun text(result: String) = JSONObject(result).optString("text").trim()

    private companion object {
        const val SAMPLE_RATE = 16000
        const val MODEL_ASSET = "vosk-es-0.42.zip"
        val microphone = Mutex()
    }
}
