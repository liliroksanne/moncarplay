package com.lilyroksanne.mon

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.lilyroksanne.mon.util.MonLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

internal class MonStateStore private constructor(private val context: Context) : SQLiteOpenHelper(context, "mon_state.db", null, 1) {
    data class Playback(val uri: String, val positionMs: Int, val playing: Boolean)

    private val values = ConcurrentHashMap<String, String>()
    private val disk = Dispatchers.IO.limitedParallelism(1)
    private val writer = CoroutineScope(SupervisorJob() + disk)
    private var loaded = false

    suspend fun load() = withContext(disk) {
        if (loaded) return@withContext
        readableDatabase.query("mon_state", arrayOf("name", "value"), null, null, null, null, null).use {
            while (it.moveToNext()) values[it.getString(0)] = it.getString(1)
        }
        loaded = true
        MonLogger.i("MonState", "Estado cargado desde SQLite; claves=${values.size}")
    }

    fun get(key: String): String? = values[key]
    fun bool(key: String, default: Boolean): Boolean = get(key)?.toBooleanStrictOrNull() ?: default
    fun int(key: String, default: Int): Int = get(key)?.toIntOrNull() ?: default

    fun put(key: String, value: String) {
        if (values.put(key, value) == value) return
        writer.launch {
            runCatching { save(writableDatabase, key, value) }.onFailure {
                values.remove(key, value)
                MonLogger.e("MonState", "No se pudo guardar $key", it)
            }
        }
    }

    fun playback(): Playback? = get("playback")?.let { stored ->
        runCatching {
            JSONObject(stored).let {
                Playback(it.getString("uri"), it.optInt("position").coerceAtLeast(0), it.optBoolean("playing"))
            }
        }.getOrNull()
    }

    fun storePlayback(uri: String, position: Int, playing: Boolean) =
        put("playback", JSONObject().put("uri", uri).put("position", position).put("playing", playing).toString())

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE mon_state (name TEXT PRIMARY KEY, value TEXT NOT NULL)")
        val voice = context.getSharedPreferences("MonPrefs", Context.MODE_PRIVATE)
        val music = context.getSharedPreferences("MonMp3", Context.MODE_PRIVATE)
        val weather = context.getSharedPreferences("MonBulletin", Context.MODE_PRIVATE)
        val initial = mapOf(
            "voice_enabled" to voice.getBoolean("voice_enabled", true).toString(),
            "selected_voice" to voice.getString("selected_voice", null),
            "eqPreset" to music.getString("eqPreset", null),
            "volume" to music.getInt("volume", 100).toString(),
            "shuffle" to music.getBoolean("shuffle", false).toString(),
            "weatherCity" to weather.getString("weatherCity", null)
        )
        initial.forEach { (key, value) -> if (value != null) save(db, key, value) }
        val oldUri = runCatching {
            JSONArray(music.getString("tracks", "[]") ?: "[]")
                .optJSONObject(music.getInt("index", 0))?.optString("uri")
        }.getOrNull()?.takeIf { it.isNotBlank() }
        oldUri?.let {
            save(db, "playback", JSONObject().put("uri", it).put("position", 0).put("playing", false).toString())
        }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("Migración pendiente de $oldVersion a $newVersion")
    }

    companion object {
        private var instance: MonStateStore? = null

        @Synchronized
        fun get(context: Context): MonStateStore =
            instance ?: MonStateStore(context.applicationContext).also { instance = it }
    }

    private fun save(db: SQLiteDatabase, key: String, value: String) {
        val row = ContentValues().apply {
            put("name", key)
            put("value", value)
        }
        check(db.insertWithOnConflict("mon_state", null, row, SQLiteDatabase.CONFLICT_REPLACE) != -1L)
    }
}
