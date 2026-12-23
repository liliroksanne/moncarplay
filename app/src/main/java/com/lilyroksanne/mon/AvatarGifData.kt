package com.lilyroksanne.mon

import android.content.Context
import android.util.JsonReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.concurrent.thread

/**
 * Una animación. Se queda comprimida en memoria y solo se abre mientras sale en pantalla:
 * abiertas todas a la vez ocupan unos 10 MB.
 */
class AsciiGifClip(
    val name: String,
    val category: String,
    val cols: Int,
    val rows: Int,
    val frameDelayMs: Long,
    val frameCount: Int,
    private val packed: ByteArray
) {
    /** Cuadros ya partidos en renglones. */
    val frames: List<List<String>> get() = OpenClips.get(this)

    internal val body: AvatarFraming.Body by lazy {
        AvatarFraming.bodyOf(Array(frameCount) { frames[it].joinToString("\n") }, cols, rows)
    }

    internal fun unpack(): List<List<String>> =
        GZIPInputStream(ByteArrayInputStream(packed)).bufferedReader(Charsets.UTF_8).use { it.readText() }
            .split(FRAME_END).map { it.split('\n') }

    companion object {
        private const val FRAME_END = '\u0001'

        internal fun pack(frames: List<String>): ByteArray = ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).bufferedWriter(Charsets.UTF_8).use { w ->
                frames.forEachIndexed { i, f ->
                    if (i > 0) w.write(FRAME_END.code)
                    w.write(f)
                }
            }
        }.toByteArray()
    }
}

/** Las últimas animaciones que salieron: la actual, la anterior y las de los clones. */
private object OpenClips {
    private const val MAX = 4
    private val open = object : LinkedHashMap<String, List<List<String>>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<List<String>>>) = size > MAX
    }

    @Synchronized
    fun get(clip: AsciiGifClip): List<List<String>> = open.getOrPut(clip.name) { clip.unpack() }
}

object AvatarGifData {
    @Volatile
    var clips: List<AsciiGifClip> = emptyList()
        private set
    private var loading = false

    /** Lee assets/avatar_clips.dat de una en una y sin detener la pantalla; mientras tanto [clips] está vacío. */
    @Synchronized
    fun init(context: Context) {
        if (loading || clips.isNotEmpty()) return
        loading = true
        val assets = context.applicationContext.assets
        thread(name = "AvatarClips") {
            runCatching {
                val out = ArrayList<AsciiGifClip>()
                JsonReader(GZIPInputStream(assets.open("avatar_clips.dat")).bufferedReader(Charsets.UTF_8)).use { r ->
                    r.beginArray()
                    while (r.hasNext()) out.add(readClip(r))
                }
                clips = out
            }
            loading = false
        }
    }

    private fun readClip(r: JsonReader): AsciiGifClip {
        var name = ""
        var category = "dance"
        var cols = 72
        var rows = 52
        var delay = 100L
        val frames = ArrayList<String>()
        r.beginObject()
        while (r.hasNext()) {
            when (r.nextName()) {
                "n" -> name = r.nextString()
                "c" -> category = r.nextString()
                "w" -> cols = r.nextInt()
                "h" -> rows = r.nextInt()
                "d" -> delay = r.nextLong()
                "f" -> {
                    r.beginArray()
                    while (r.hasNext()) frames.add(r.nextString())
                    r.endArray()
                }
                else -> r.skipValue()
            }
        }
        r.endObject()
        return AsciiGifClip(name, category, cols, rows, delay, frames.size, AsciiGifClip.pack(frames))
    }
}
