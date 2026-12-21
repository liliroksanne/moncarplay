package com.lilyroksanne.mon

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.Locale

/**
 * Base de datos SQLite local en MonCarPlay para guardar las letras LRC
 * enviadas desde LilyXM7 y sincronizarlas offline.
 */
internal class MonLyricsDb(context: Context) : SQLiteOpenHelper(context, "mon_lyrics.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS track_lyrics (
                track_id TEXT PRIMARY KEY,
                track_title TEXT NOT NULL,
                lrc_text TEXT NOT NULL,
                source TEXT NOT NULL,
                ts INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }

    fun trackIdFor(title: String): String =
        title.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")

    fun getLyrics(title: String): String? {
        val tid = trackIdFor(title)
        if (tid.isEmpty()) return null
        return runCatching {
            readableDatabase.rawQuery(
                "SELECT lrc_text FROM track_lyrics WHERE track_id = ? LIMIT 1",
                arrayOf(tid)
            ).use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()
    }

    fun saveLyrics(title: String, lrcText: String, source: String = "SCANNER") {
        val tid = trackIdFor(title)
        if (tid.isEmpty() || lrcText.isBlank()) return
        runCatching {
            val cv = ContentValues().apply {
                put("track_id", tid)
                put("track_title", title.trim().take(120))
                put("lrc_text", lrcText)
                put("source", source)
                put("ts", System.currentTimeMillis())
            }
            writableDatabase.insertWithOnConflict("track_lyrics", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    fun parseLrc(lrcText: String): List<Pair<Int, String>> {
        if (lrcText.isBlank()) return emptyList()
        val re = Regex("\\[(\\d{1,2}):(\\d{2})(?:\\.(\\d{1,3}))?](.*)")
        val out = mutableListOf<Pair<Int, String>>()
        for (raw in lrcText.lines()) {
            val m = re.find(raw.trim()) ?: continue
            val min = m.groupValues[1].toIntOrNull() ?: 0
            val sec = m.groupValues[2].toIntOrNull() ?: 0
            val msPart = m.groupValues[3]
            val frac = when (msPart.length) {
                1 -> (msPart.toIntOrNull() ?: 0) * 100
                2 -> (msPart.toIntOrNull() ?: 0) * 10
                3 -> msPart.toIntOrNull() ?: 0
                else -> 0
            }
            val lyric = m.groupValues[4].trim()
            if (lyric.isNotEmpty() && !lyric.startsWith("[")) {
                out.add(((min * 60 + sec) * 1000 + frac) to lyric)
            }
        }
        return out.sortedBy { it.first }
    }

    private fun isInstrumentalMarker(text: String): Boolean {
        val t = text.trim().lowercase(Locale.ROOT)
        return t.isEmpty() || t == "♪" || t == "♫" || t == "..." || t.contains("instrumental")
    }

    fun activeLineAt(lines: List<Pair<Int, String>>, posMs: Int): Pair<String, String> {
        if (lines.isEmpty() || posMs < 0) return "" to ""
        var idx = -1
        for (i in lines.indices) {
            if (lines[i].first <= posMs) idx = i else break
        }
        if (idx < 0) return "" to lines.first().second.takeUnless { isInstrumentalMarker(it) }.orEmpty()
        val raw = lines[idx].second
        if (isInstrumentalMarker(raw)) return "" to ""
        val nxt = lines.getOrNull(idx + 1)?.second?.takeUnless { isInstrumentalMarker(it) }.orEmpty()
        return raw to nxt
    }

    fun activeLineProgressAt(lines: List<Pair<Int, String>>, posMs: Int): Triple<String, String, Float> {
        if (lines.isEmpty() || posMs < 0) return Triple("", "", 0f)
        var idx = -1
        for (i in lines.indices) {
            if (lines[i].first <= posMs) idx = i else break
        }
        if (idx < 0) return Triple("", lines.first().second.takeUnless { isInstrumentalMarker(it) }.orEmpty(), 0f)
        val raw = lines[idx].second
        if (isInstrumentalMarker(raw)) return Triple("", "", 0f)
        val startMs = lines[idx].first
        val endMs = lines.getOrNull(idx + 1)?.first ?: (startMs + 4000)
        val span = (endMs - startMs).coerceAtLeast(800)
        val progress = ((posMs - startMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
        val nxt = lines.getOrNull(idx + 1)?.second?.takeUnless { isInstrumentalMarker(it) }.orEmpty()
        return Triple(raw, nxt, progress)
    }
}
