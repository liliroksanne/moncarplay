package com.lilyroksanne.mon

import android.content.Context
import org.json.JSONArray
import java.util.zip.GZIPInputStream

/**
 * Cargador compacto de animaciones ASCII desde assets/avatar_clips.dat (autogenerado por tools/gifs_to_kotlin.py).
 */
data class AsciiGifClip(
    val name: String,
    val category: String,
    val cols: Int,
    val rows: Int,
    val frameDelayMs: Long,
    val frames: Array<String>
)

object AvatarGifData {
    @Volatile
    var clips: List<AsciiGifClip> = emptyList()
        private set

    fun init(context: Context) {
        if (clips.isNotEmpty()) return
        synchronized(this) {
            if (clips.isNotEmpty()) return
            runCatching {
                val jsonStr = context.assets.open("avatar_clips.dat").use { ins ->
                    GZIPInputStream(ins).bufferedReader(Charsets.UTF_8).use { it.readText() }
                }
                val arr = JSONArray(jsonStr)
                val out = ArrayList<AsciiGifClip>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val fArr = o.getJSONArray("f")
                    val frames = Array(fArr.length()) { idx -> fArr.getString(idx) }
                    out.add(
                        AsciiGifClip(
                            name = o.getString("n"),
                            category = o.optString("c", "dance"),
                            cols = o.optInt("w", 72),
                            rows = o.optInt("h", 52),
                            frameDelayMs = o.optLong("d", 100L),
                            frames = frames
                        )
                    )
                }
                clips = out
            }
        }
    }
}

