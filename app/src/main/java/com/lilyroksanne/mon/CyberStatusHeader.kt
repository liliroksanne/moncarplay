package com.lilyroksanne.mon

import android.app.ActivityManager
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.TextUtils
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Cyberpunk Linux-console system header placed at the top of the left panel.
 * The clock shows the phone's time (see [ClockSync]). Features a large, easy-to-read clock and Linux date, plus live Wi-Fi, Bluetooth,
 * volume, battery/RAM telemetry sampled at a low frequency to save CarPlay CPU/RAM.
 */
internal class CyberStatusHeader(context: Context) : LinearLayout(context) {

    private val handler = Handler(Looper.getMainLooper())
    private val esMxLocale = Locale("es", "MX")
    private val clockFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val dateFormat = SimpleDateFormat("EEE d MMM yyyy", esMxLocale)
    private val batteryFilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
    private val dateBuf = Date()
    private val memInfo = ActivityManager.MemoryInfo()

    private val connectivity = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val activityManager = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager

    private val tvClock: TextView
    private val tvDate: TextView
    private val tvTelemetry: TextView
    private val clockNote = TextView(context).apply {
        typeface = Typeface.MONOSPACE
        maxLines = 2
        visibility = GONE
    }
    private val tvLockHint: TextView

    private var active = false
    private var tickCount = 0
    private var lastDateMinute = -1L
    private var lastTelemetryText = ""

    private val ticker = object : Runnable {
        override fun run() {
            if (!active) return
            updateClock()
            if (tickCount % 15 == 0) {
                updateTelemetry()
            }
            tickCount++
            handler.postDelayed(this, 1000L)
        }
    }

    init {
        orientation = VERTICAL
        setPadding(dp(8), dp(6), dp(8), dp(6))
        background = GradientDrawable().apply {
            setColor(Color.rgb(7, 4, 16))
            setStroke(dp(1), Color.rgb(0, 210, 235))
            cornerRadius = dp(6).toFloat()
        }

        tvClock = TextView(context).apply {
            textSize = 26f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.rgb(0, 240, 255))
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        tvDate = TextView(context).apply {
            textSize = 13.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.rgb(57, 255, 20))
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        tvTelemetry = TextView(context).apply {
            textSize = 10.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.rgb(255, 110, 199))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        tvLockHint = TextView(context).apply {
            textSize = 10.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.rgb(255, 184, 0))
            maxLines = 1
            visibility = GONE
        }

        addView(tvClock)
        addView(
            tvDate,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2)
            }
        )
        addView(clockNote)
        addView(
            tvTelemetry,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(3)
            }
        )
        addView(tvLockHint)

        updateClock()
        updateTelemetry()
    }

    /** El reloj ocupa todo lo ancho del panel, sin pasarse de una parte del alto para no empujar los botones. */
    fun fitClock(widthDp: Int, panelHeightDp: Int) {
        val clock = (widthDp / 3.9f).coerceAtMost(panelHeightDp * 0.12f).coerceIn(32f, 84f)
        tvClock.setTextSize(TypedValue.COMPLEX_UNIT_DIP, clock)
        tvDate.setTextSize(TypedValue.COMPLEX_UNIT_DIP, (widthDp / 9.4f).coerceAtMost(clock * 0.5f).coerceAtLeast(16f))
        clockNote.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f)
    }

    /** Dice por qué el reloj del estéreo no quedó igual; aquí de todos modos se ve la hora del celular. */
    fun setClockNote(why: String?) {
        clockNote.text = why?.let { "hora de tu cel · $it" }
        clockNote.visibility = if (why == null) GONE else VISIBLE
        lastDateMinute = -1L
        updateClock()
    }

    fun setPalette(p: MonPalette) {
        background = GradientDrawable().apply {
            setColor(p.card)
            setStroke(dp(1), p.border)
        }
        tvClock.setTextColor(p.accent)
        tvDate.setTextColor(p.text)
        tvTelemetry.setTextColor(p.avatar)
        clockNote.setTextColor(p.muted)
        tvLockHint.setTextColor(Color.parseColor(if (p.dark) "#FFB800" else "#A66300"))
    }

    fun setCompact(compact: Boolean) {
        if (compact) {
            setPadding(dp(6), dp(4), dp(6), dp(4))
            tvTelemetry.textSize = 9.5f
            tvLockHint.textSize = 9.5f
        } else {
            setPadding(dp(8), dp(6), dp(8), dp(6))
            tvTelemetry.textSize = 10.5f
            tvLockHint.textSize = 10.5f
        }
    }

    fun start() {
        if (active) return
        active = true
        tickCount = 0
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    fun stop() {
        active = false
        handler.removeCallbacks(ticker)
    }

    fun setUnlockHint(message: String?) {
        if (message.isNullOrBlank()) {
            tvLockHint.visibility = GONE
        } else {
            tvLockHint.text = message
            tvLockHint.visibility = VISIBLE
        }
    }

    private fun updateClock() {
        val now = ClockSync.now()
        dateBuf.time = now
        val minuteBucket = now / 60_000L
        if (minuteBucket != lastDateMinute) {
            lastDateMinute = minuteBucket
            val zone = ClockSync.zone()
            clockFormat.timeZone = zone
            dateFormat.timeZone = zone
            tvDate.text = dateFormat.format(dateBuf).replace(".", "").uppercase(esMxLocale)
        }
        tvClock.text = SpannableString(clockFormat.format(dateBuf)).apply { setSpan(RelativeSizeSpan(0.42f), 5, 8, 0) }
    }

    private fun updateTelemetry() {
        val netLabel = readNetworkLabel()
        val btLabel = readBluetoothLabel()
        val volLabel = readVolumeLabel()
        val pwrLabel = readPowerOrRamLabel()
        val next = "$netLabel  $btLabel  $volLabel  $pwrLabel"
        if (next != lastTelemetryText) {
            lastTelemetryText = next
            tvTelemetry.text = next
        }
    }

    private fun readNetworkLabel(): String {
        val activeNet = runCatching { connectivity.activeNetwork }.getOrNull()
        val caps = activeNet?.let { runCatching { connectivity.getNetworkCapabilities(it) }.getOrNull() }
        if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            return "NET:OFF"
        }
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI:${readWifiBars()}"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "4G:ON"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETH:ON"
            else -> "NET:ON"
        }
    }

    @Suppress("DEPRECATION")
    private fun readWifiBars(): String = runCatching {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val rssi = wm?.connectionInfo?.rssi ?: return "███"
        when {
            rssi >= -55 -> "████"
            rssi >= -67 -> "███░"
            rssi >= -78 -> "██░░"
            else -> "█░░░"
        }
    }.getOrDefault("ON")

    private fun readBluetoothLabel(): String = runCatching {
        val bm = context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        if (bm?.adapter?.isEnabled == true) "BT:ON" else "BT:OFF"
    }.getOrDefault("BT:--")

    private fun readVolumeLabel(): String = runCatching {
        val cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        "VOL:${(cur * 100) / max}%"
    }.getOrDefault("VOL:--")

    private fun readPowerOrRamLabel(): String {
        val battery = runCatching {
            val intent = context.applicationContext.registerReceiver(null, batteryFilter)
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
            if (level >= 0 && scale > 0) {
                val pct = (level * 100) / scale
                if (plugged != 0) "AC:$pct%" else "BAT:$pct%"
            } else null
        }.getOrNull()

        val ramMb = runCatching {
            activityManager.getMemoryInfo(memInfo)
            memInfo.availMem / (1024L * 1024L)
        }.getOrNull()

        return when {
            ramMb != null && battery != null -> "$battery ${ramMb}M"
            ramMb != null -> "RAM:${ramMb}M"
            battery != null -> battery
            else -> "PWR:OK"
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stop()
    }
}
