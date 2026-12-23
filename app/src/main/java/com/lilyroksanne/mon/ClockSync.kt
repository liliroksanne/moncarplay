package com.lilyroksanne.mon

import android.app.AlarmManager
import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Pone al estéreo la fecha, hora y zona del celular. Android solo deja cambiar el reloj del sistema a las apps
 * de fábrica o con root; si este estéreo no lo permite, el reloj de Mon enseña de todos modos la hora del celular.
 */
internal object ClockSync {
    private const val KEY = "phone_clock"
    private const val CLOSE_MS = 1_500L

    /** La hora del celular en un momento dado de este encendido ([boot]) y cuánto le faltaba al reloj del estéreo. */
    data class Mark(val phoneMs: Long, val elapsedMs: Long, val boot: Int, val offsetMs: Long, val zone: String) {
        fun encode() = "$phoneMs|$elapsedMs|$boot|$offsetMs|$zone"

        companion object {
            fun decode(raw: String?): Mark? = runCatching {
                val p = raw!!.split("|")
                Mark(p[0].toLong(), p[1].toLong(), p[2].toInt(), p[3].toLong(), p[4])
            }.getOrNull()
        }
    }

    /**
     * En el mismo encendido se cuenta desde la última vez que avisó el celular. Después de apagarse solo queda la
     * diferencia que había; si con ella saldría una hora anterior, el estéreo perdió su reloj y no se puede saber más.
     */
    fun timeAt(mark: Mark?, systemMs: Long, elapsedMs: Long, boot: Int): Long = when {
        mark == null -> systemMs
        mark.boot == boot && elapsedMs >= mark.elapsedMs -> mark.phoneMs + elapsedMs - mark.elapsedMs
        systemMs + mark.offsetMs >= mark.phoneMs -> systemMs + mark.offsetMs
        else -> systemMs
    }

    @Volatile private var mark: Mark? = null
    private var boot = 0
    private var rootFailed = false

    fun load(context: Context, state: MonStateStore) {
        boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)
        mark = Mark.decode(state.get(KEY))
    }

    fun now(): Long = timeAt(mark, System.currentTimeMillis(), SystemClock.elapsedRealtime(), boot)

    fun zone(): TimeZone = mark?.let { TimeZone.getTimeZone(it.zone) } ?: TimeZone.getDefault()

    /** Regresa null si el reloj del sistema quedó igual al del celular, o por qué no se pudo. Tarda: nunca en el hilo principal. */
    @Synchronized
    fun sync(context: Context, state: MonStateStore, phoneMs: Long, zone: String): String? {
        // Llega por la red y puede acabar en una orden del sistema: solo nombres de zona de verdad.
        if (zone !in TimeZone.getAvailableIDs() || !zone.matches(Regex("[A-Za-z0-9_+/-]+"))) return "zona desconocida"
        val at = SystemClock.elapsedRealtime()
        fun target() = phoneMs + SystemClock.elapsedRealtime() - at
        fun remember() {
            mark = Mark(phoneMs, at, boot, target() - System.currentTimeMillis(), zone)
                .also { state.put(KEY, it.encode()) }
        }
        fun timeOk() = abs(target() - System.currentTimeMillis()) < CLOSE_MS
        fun zoneOk() = systemZone().getOffset(phoneMs) == TimeZone.getTimeZone(zone).getOffset(phoneMs)
        remember() // El reloj de la app ya queda bien aunque lo demás tarde o falle.
        if (timeOk() && zoneOk()) return null

        val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        if (!zoneOk()) runCatching { alarms.setTimeZone(zone) }
        if (!timeOk()) runCatching { alarms.setTime(target()) }
        if (!(timeOk() && zoneOk()) && !rootFailed) {
            val utc = SimpleDateFormat("MMddHHmmyyyy.ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            val t = target()
            val order = "setprop persist.sys.timezone $zone; cmd alarm set-timezone $zone; " +
                "date -u @${t / 1000} || date -u ${utc.format(Date(t))}; hwclock -w"
            asRoot(listOf("su", "-c", order))
            if (!timeOk()) asRoot(listOf("su", "0", "sh", "-c", order))
            rootFailed = !timeOk()
        }
        remember()
        return when {
            !timeOk() -> "el estéreo no deja que una app cambie su reloj"
            !zoneOk() -> "la hora quedó, pero el estéreo no deja cambiar su zona horaria"
            else -> null
        }
    }

    private fun systemZone(): TimeZone = runCatching {
        val p = ProcessBuilder("getprop", "persist.sys.timezone").start()
        TimeZone.getTimeZone(p.inputStream.bufferedReader().use { it.readText() }.trim().ifEmpty { TimeZone.getDefault().id })
    }.getOrDefault(TimeZone.getDefault())

    private fun asRoot(command: List<String>) {
        runCatching {
            val p = ProcessBuilder(command).redirectErrorStream(true).start()
            p.outputStream.close()
            if (!p.waitFor(8, TimeUnit.SECONDS)) p.destroy()
        }
    }
}
