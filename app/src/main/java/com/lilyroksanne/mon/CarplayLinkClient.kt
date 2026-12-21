package com.lilyroksanne.mon

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.audiofx.Visualizer
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import java.util.concurrent.Executors
import kotlin.math.hypot
import com.lilyroksanne.mon.util.MonLogger
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Cliente TCP para conectar MonCarPlay con el servidor LilyXM7 (puerto 8790) en el S25 Ultra.
 * Envía el catálogo de canciones disponibles y ejecuta comandos de música sin voz local.
 */
internal class CarplayLinkClient(
    private val context: Context,
    private val state: MonStateStore,
    private val music: LocalMp3Player,
    private val onStatusChange: (connected: Boolean, label: String) -> Unit,
    private val onRemoteSpeech: (active: Boolean, text: String?) -> Unit = { _, _ -> },
    private val onThemeSync: (isDark: Boolean) -> Unit = {},
    private val onRemoteArtwork: (Bitmap?) -> Unit = {},
    private val onAvatarVisible: (Boolean) -> Unit = {},
    private val onLocalAudioEnergy: (Float) -> Unit = {},
    private val onRemoteMischief: (effect: String, text: String?) -> Unit = { _, _ -> },
    private val onAllowedDances: (Set<String>) -> Unit = {},
    private val onObdAura: (rpm: Int, speedKmh: Int, coolantC: Int, batteryV: Float?, ecuOnline: Boolean) -> Unit = { _, _, _, _, _ -> },
    private val onLyricLine: (current: String, next: String) -> Unit = { _, _ -> },
    private val onLyricsSave: (title: String, lrcText: String) -> Unit = { _, _ -> },
    private val onLyricsShowToggle: (Boolean) -> Unit = {},
    private val onKaraokeStyle: (size: Float, font: String, colorHex: String, offsetMs: Int, pos: String, glow: Boolean, exitFx: String, psychedelic: Boolean, freqAnim: Boolean) -> Unit = { _, _, _, _, _, _, _, _, _ -> },
    private val onEmojiFx: (pattern: String, emojis: String) -> Unit = { _, _ -> },
    private val onWeatherMode: (isRain: Boolean, isNight: Boolean) -> Unit = { _, _ -> },
    private val onPingPongText: (String) -> Unit = {},
    private val onNoteFly: () -> Unit = {},
    private val onCloneAvatar: (Int) -> Unit = {},
    private val onCloneGuess: (Int) -> Unit = {},
    private val onDbzAura: (Boolean, Int) -> Unit = { _, _ -> },
    private val onAvatarHexColor: (String) -> Unit = {},
    private val onAvatarColorIdx: (Int) -> Unit = {},
    private val onAvatarDensity: (Int) -> Unit = {},
    private val onAsciiCharset: (String) -> Unit = {},
    private val onAsciiShape: (String, Boolean, String) -> Unit = { _, _, _ -> },
    private val onUiColorShift: (String, Long) -> Unit = { _, _ -> },
    private val onGiantMetric: (type: String, value: String, subtitle: String) -> Unit = { _, _, _ -> },
    private val onMatrixBreach: (payload: String) -> Unit = {},
    private val onTurboVisual: (Boolean) -> Unit = {},
    private val onKaraokeSabotage: (String) -> Unit = {},
    private val soloStatusProvider: () -> String = { "0|0|ninguno" }
) {
    companion object {
        const val PORT = 8790
        private const val TAG = "CarplayLinkClient"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var running = false
    @Volatile
    private var connected = false
    private var worker: Thread? = null
    private var socket: Socket? = null
    private var writer: BufferedWriter? = null
    private val writeLock = Any()
    private val logs = ArrayDeque<String>(50)
    private val tsFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private var lastSentCoverUri: Uri? = null
    private var audioVisualizer: Visualizer? = null
    private var visualizerSessionId = 0
    private var lastFftSentMs = 0L
    private var lastFftLogMs = 0L
    private val smoothBands = FloatArray(16) { 0f }
    @Volatile
    private var fftStreamEnabled = true
    @Volatile
    private var logsEnabled = true
    private val fftExecutor = Executors.newSingleThreadExecutor()
    private var hbCounter = 0
    private val posTicker = object : Runnable {
        override fun run() {
            if (running && connected) {
                if (music.syncFromDeviceVolume()) {
                    sendStateSnapshot()
                }
                if (music.isActive) {
                    val pos = music.currentPositionMs
                    val dur = music.durationMs
                    thread(name = "SendPos") { sendLine("POS|$pos|$dur") }
                    if (fftStreamEnabled && audioVisualizer == null) {
                        syncAudioVisualizer()
                    }
                } else if (hbCounter % 2 == 0) {
                    thread(name = "SendHb") { sendLine("HB") }
                }
                hbCounter++
            }
            if (running) mainHandler.postDelayed(this, 1000L)
        }
    }

    private fun addLog(msg: String) {
        if (!logsEnabled) return
        val line = "[${tsFmt.format(Date())}] $msg"
        synchronized(logs) {
            if (logs.size >= 150) logs.removeFirst()
            logs.addLast(line)
        }
        MonLogger.d(TAG, msg)
    }

    fun setLogsEnabled(enabled: Boolean) {
        logsEnabled = enabled
        MonLogger.ENABLED = enabled
        if (enabled) addLog("Logs activados en CarPlay.")
    }

    fun isLogsEnabled(): Boolean = logsEnabled

    fun clearLogs() {
        synchronized(logs) { logs.clear() }
    }

    fun exportLogsFile(ctx: Context): java.io.File {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val name = "moncarplay_logs_$stamp.txt"
        val text = getLogsText()
        val pubDir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
        val target = runCatching {
            if (pubDir != null && (pubDir.exists() || pubDir.mkdirs())) {
                val f = java.io.File(pubDir, name)
                f.writeText(text, Charsets.UTF_8)
                f
            } else null
        }.getOrNull()
        if (target != null) return target
        val fallback = java.io.File(ctx.getExternalFilesDir("Logs") ?: ctx.filesDir, name)
        fallback.writeText(text, Charsets.UTF_8)
        return fallback
    }

    fun getLogsText(): String = synchronized(logs) {
        if (logs.isEmpty()) "Sin logs todavía." else logs.joinToString("\n")
    }

    fun isLinkConnected(): Boolean = connected

    fun getTargetHost(): String {
        val manual = state.get("lily_host_ip")?.trim().orEmpty()
        if (manual.isNotEmpty()) return manual
        return detectGatewayIp() ?: "192.168.43.1"
    }

    fun setManualHost(ip: String) {
        state.put("lily_host_ip", ip.trim())
        reconnect()
    }

    private fun detectGatewayIp(): String? {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val net = cm.activeNetwork ?: return@runCatching null
            val caps = cm.getNetworkCapabilities(net) ?: return@runCatching null
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return@runCatching null
            val lp = cm.getLinkProperties(net) ?: return@runCatching null
            for (route in lp.routes) {
                val gw = route.gateway
                if (route.isDefaultRoute && gw is Inet4Address && !gw.isLoopbackAddress) {
                    return@runCatching gw.hostAddress
                }
            }
            // Respaldo: cualquier gateway IPv4 en rutas
            lp.routes.firstNotNullOfOrNull { r ->
                val gw = r.gateway
                if (gw is Inet4Address && !gw.isLoopbackAddress) gw.hostAddress else null
            }
        }.getOrNull()
    }

    fun start() {
        if (running) return
        running = true
        mainHandler.postDelayed(posTicker, 1000L)
        worker = thread(name = "CarplayLinkClient") {
            while (running) {
                val host = getTargetHost()
                notifyStatus(false, "BUSCANDO LILYXM7 ($host:$PORT)...")
                addLog("Intentando conectar a $host:$PORT...")
                try {
                    val s = Socket()
                    s.connect(InetSocketAddress(host, PORT), 2500)
                    s.soTimeout = 2500
                    socket = s
                    writer = BufferedWriter(OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8))
                    val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))

                    val greeting = reader.readLine()?.trim()
                    if (greeting != "WELCOME|LilyXM7") {
                        addLog("Host $host no respondió saludo LilyXM7 ($greeting)")
                        s.close()
                        continue
                    }

                    s.soTimeout = 0
                    connected = true
                    addLog("Saludo OK ($greeting) en $host:$PORT")
                    notifyStatus(true, "LILYXM7 CONECTADO ($host:$PORT)")
                    sendLine("HELLO|MonCarPlay")
                    sendTracksSnapshot()
                    sendStateSnapshot()

                    while (running) {
                        val line = reader.readLine() ?: break
                        handleCommand(line.trim())
                    }
                    addLog("Servidor cerró el socket.")
                } catch (e: Exception) {
                    addLog("Error enlace $host:$PORT -> ${e.message}")
                } finally {
                    connected = false
                    mainHandler.post {
                        music.setMicDucking(false)
                        music.setSpeechDucking(false)
                        releaseAudioVisualizer()
                    }
                    runCatching { socket?.close() }
                    socket = null
                    writer = null
                    notifyStatus(false, "SIN ENLACE ($host:$PORT)")
                }

                if (running) Thread.sleep(2800)
            }
        }
    }

    fun reconnect() {
        runCatching { socket?.close() }
    }

    fun stop() {
        if (!running) return
        running = false
        mainHandler.removeCallbacks(posTicker)
        mainHandler.post {
            music.setMicDucking(false)
            music.setSpeechDucking(false)
            releaseAudioVisualizer()
        }
        thread(name = "SendBye") {
            runCatching { sendLine("BYE") }
            runCatching { socket?.close() }
        }
        worker = null
    }

    fun sendLyricsHave(title: String) {
        if (!connected || title.isBlank()) return
        thread(name = "SendLyricsHave") { sendLine("LYRICS_HAVE|${title.replace("|", " ")}") }
    }

    fun sendTracksSnapshot() {
        if (!connected) return
        mainHandler.post {
            val entries = music.entries(null)
            val arr = JSONArray()
            for (e in entries) {
                arr.put(JSONObject().apply {
                    put("pos", e.position)
                    put("title", e.title)
                    put("genre", e.genre)
                })
            }
            thread(name = "SendTracks") {
                sendLine("SOLO_STATUS|${soloStatusProvider()}")
                sendLine("TRACKS|$arr")
            }
        }
    }

    fun sendStateSnapshot() {
        if (!connected) return
        mainHandler.post {
            val title = (music.currentTitle ?: "Sin pista").replace("|", " ")
            val playing = if (music.isActive) "1" else "0"
            val vol = music.volume
            val pos = music.currentPositionMs
            val dur = music.durationMs
            syncAudioVisualizer()
            thread(name = "SendState") {
                sendLine("STATE|$playing|$vol|$pos|$dur|$title")
            }
        }
    }

    private fun sendCoverIfNeeded() {
        if (!connected) return
        val uri = music.currentUri
        if (uri == lastSentCoverUri) return
        lastSentCoverUri = uri
        thread(name = "SendCover") {
            val b64 = if (uri != null) extractCoverBase64(uri) else ""
            sendLine("COVER|$b64")
        }
    }

    private fun extractCoverBase64(uri: Uri): String {
        return runCatching {
            val mmr = MediaMetadataRetriever()
            mmr.setDataSource(context, uri)
            val pic = mmr.embeddedPicture
            mmr.release()
            if (pic == null || pic.isEmpty()) return@runCatching ""
            val raw = BitmapFactory.decodeByteArray(pic, 0, pic.size) ?: return@runCatching ""
            val scaled = Bitmap.createScaledBitmap(raw, 140, 140, true)
            if (scaled !== raw) raw.recycle()
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 65, out)
            scaled.recycle()
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }.getOrDefault("")
    }

    private fun handleCommand(line: String) {
        if (line.isEmpty()) return
        MonLogger.d(TAG, "CMD <- $line")
        when {
            line == "PLAY" -> mainHandler.post {
                music.play()
                sendAck("PLAY")
            }
            line == "PAUSE" -> mainHandler.post {
                music.pause()
                sendAck("PAUSE")
            }
            line == "TOGGLE" -> mainHandler.post {
                if (music.isActive) music.pause() else music.play()
                sendAck("TOGGLE")
            }
            line == "NEXT" -> mainHandler.post {
                music.step(1)
                sendAck("NEXT")
            }
            line == "PREV" -> mainHandler.post {
                music.step(-1)
                sendAck("PREV")
            }
            line.startsWith("PLAY_INDEX:") -> {
                val idx = line.substringAfter("PLAY_INDEX:").toIntOrNull()
                if (idx != null) {
                    mainHandler.post {
                        music.select(idx)
                        music.play()
                        sendAck("PLAY_INDEX")
                    }
                }
            }
            line.startsWith("VOL:") -> {
                val vol = line.substringAfter("VOL:").toIntOrNull()
                if (vol != null) {
                    mainHandler.post {
                        music.setVolumeLevel(vol)
                        sendAck("VOL")
                    }
                }
            }
            line.startsWith("SEEK:") -> {
                val ms = line.substringAfter("SEEK:").toIntOrNull()
                if (ms != null) {
                    mainHandler.post {
                        music.seekTo(ms)
                        sendAck("SEEK")
                    }
                }
            }
            line == "DUCK:1" -> mainHandler.post {
                music.setMicDucking(true)
            }
            line == "DUCK:0" -> mainHandler.post {
                music.setMicDucking(false)
            }
            line == "SPEAK_ON" -> {
                addLog("SPEAK_ON <-")
                mainHandler.post { onRemoteSpeech(true, null) }
            }
            line.startsWith("SPEAK:") -> {
                val spokenText = line.substringAfter("SPEAK:")
                addLog("SPEAK <- '${spokenText.take(40)}'")
                mainHandler.post {
                    onRemoteSpeech(true, spokenText)
                }
            }
            line == "SPEAK_END" -> {
                addLog("SPEAK_END <-")
                mainHandler.post { onRemoteSpeech(false, null) }
            }
            line == "FFT_STREAM:1" -> {
                fftStreamEnabled = true
                addLog("FFT_STREAM:1 <- stream ON")
                mainHandler.post { syncAudioVisualizer() }
            }
            line == "FFT_STREAM:0" -> {
                fftStreamEnabled = false
                addLog("FFT_STREAM:0 <- stream OFF (caché)")
                mainHandler.post { releaseAudioVisualizer() }
            }
            line == "THEME:DARK" -> mainHandler.post {
                onThemeSync(true)
            }
            line == "THEME:LIGHT" -> mainHandler.post {
                onThemeSync(false)
            }
            line == "AVATAR:HIDE" -> {
                addLog("AVATAR:HIDE <-")
                mainHandler.post { onAvatarVisible(false) }
            }
            line == "AVATAR:SHOW" -> {
                addLog("AVATAR:SHOW <-")
                mainHandler.post { onAvatarVisible(true) }
            }
            line.startsWith("ART_BG|") -> {
                val b64 = line.substringAfter("ART_BG|")
                addLog("ART_BG <- ${b64.length / 1024} KB")
                thread(name = "DecodeArtBg") {
                    val bmp = if (b64.isNotBlank()) {
                        runCatching {
                            val bytes = Base64.decode(b64, Base64.DEFAULT)
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        }.getOrNull()
                    } else null
                    addLog("ART_BG decodificado: ${if (bmp != null) "${bmp.width}x${bmp.height}" else "null"}")
                    mainHandler.post { onRemoteArtwork(bmp) }
                }
            }
            line == "GET_TRACKS" -> {
                sendTracksSnapshot()
                sendStateSnapshot()
            }
            line == "PING" -> {
                thread(name = "SendPong") { sendLine("PONG") }
            }
            line.startsWith("MISCHIEF|") -> {
                val parts = line.split("|", limit = 3)
                val eff = parts.getOrNull(1).orEmpty()
                val msg = parts.getOrNull(2)?.takeIf { it.isNotBlank() }
                addLog("MISCHIEF <- $eff")
                mainHandler.post { onRemoteMischief(eff, msg) }
            }
            line.startsWith("DANCES|") -> {
                val csv = line.substringAfter("DANCES|")
                val set = csv.split(",").map { it.trim() }.filter { it.isNotBlank() }.toSet()
                mainHandler.post { onAllowedDances(set) }
            }
            line.startsWith("OBD_AURA|") -> {
                val parts = line.split("|")
                val r = parts.getOrNull(1)?.toIntOrNull() ?: 0
                val s = parts.getOrNull(2)?.toIntOrNull() ?: 0
                val c = parts.getOrNull(3)?.toIntOrNull() ?: 0
                val batt = parts.getOrNull(4)?.toFloatOrNull()
                val ecu = parts.getOrNull(5) == "1"
                mainHandler.post { onObdAura(r, s, c, batt, ecu) }
            }
            line.startsWith("LYRIC|") -> {
                val parts = line.split("|", limit = 3)
                val cur = parts.getOrNull(1)?.trim().orEmpty()
                val nxt = parts.getOrNull(2)?.trim().orEmpty()
                mainHandler.post { onLyricLine(cur, nxt) }
            }
            line.startsWith("LYRICS_SAVE|") -> {
                val parts = line.split("|", limit = 3)
                val title = parts.getOrNull(1)?.trim().orEmpty()
                val b64 = parts.getOrNull(2)?.trim().orEmpty()
                if (title.isNotEmpty() && b64.isNotEmpty()) {
                    val decoded = runCatching {
                        String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
                    }.getOrDefault("")
                    if (decoded.isNotEmpty()) {
                        mainHandler.post { onLyricsSave(title, decoded) }
                        thread(name = "SendLyricsHave") { sendLine("LYRICS_HAVE|$title") }
                    }
                }
            }
            line == "LYRICS_SHOW:1" -> mainHandler.post { onLyricsShowToggle(true) }
            line == "LYRICS_SHOW:0" -> mainHandler.post { onLyricsShowToggle(false) }
            line.startsWith("KARAOKE_STYLE|") -> {
                val parts = line.split("|")
                val sz = parts.getOrNull(1)?.toFloatOrNull() ?: 20f
                val ft = parts.getOrNull(2)?.trim().orEmpty().ifEmpty { "MONO" }
                val clr = parts.getOrNull(3)?.trim().orEmpty().ifEmpty { "#2DE2E6" }
                val offMs = parts.getOrNull(4)?.toIntOrNull() ?: 0
                val pos = parts.getOrNull(5)?.trim().orEmpty().ifEmpty { "BOTTOM" }
                val glow = parts.getOrNull(6)?.trim()?.let { it == "1" || it.equals("true", true) } ?: false
                val exitFx = parts.getOrNull(7)?.trim().orEmpty().ifEmpty { "NONE" }
                val psy = parts.getOrNull(8)?.trim()?.let { it == "1" || it.equals("true", true) } ?: false
                val freqAnim = parts.getOrNull(9)?.trim()?.let { it == "1" || it.equals("true", true) } ?: false
                mainHandler.post { onKaraokeStyle(sz, ft, clr, offMs, pos, glow, exitFx, psy, freqAnim) }
            }
            line.startsWith("EMOJI_FX|") -> {
                val parts = line.split("|", limit = 3)
                val pat = parts.getOrNull(1)?.trim().orEmpty().ifEmpty { "RAIN" }
                val em = parts.getOrNull(2)?.trim().orEmpty().ifEmpty { "PARTY" }
                mainHandler.post { onEmojiFx(pat, em) }
            }
            line.startsWith("WEATHER|") -> {
                val parts = line.split("|")
                val rain = parts.getOrNull(1) == "1"
                val night = parts.getOrNull(2) == "1"
                mainHandler.post { onWeatherMode(rain, night) }
            }
            line.startsWith("PINGPONG|") -> {
                val txt = line.substringAfter("PINGPONG|").trim()
                if (txt.isNotEmpty()) mainHandler.post { onPingPongText(txt) }
            }
            line == "NOTE_FLY" -> {
                mainHandler.post { onNoteFly() }
            }
            line.startsWith("GIANT_METRIC|") -> {
                val p = line.split("|", limit = 4)
                val t = p.getOrNull(1)?.trim().orEmpty().ifEmpty { "SPEED" }
                val v = p.getOrNull(2)?.trim().orEmpty()
                val s = p.getOrNull(3)?.trim().orEmpty()
                mainHandler.post { onGiantMetric(t, v, s) }
            }
            line.startsWith("MATRIX_BREACH") -> {
                val payload = line.substringAfter("MATRIX_BREACH|", "")
                mainHandler.post { onMatrixBreach(payload) }
            }
            line == "TURBO_VISUAL:1" -> mainHandler.post { onTurboVisual(true) }
            line == "TURBO_VISUAL:0" -> mainHandler.post { onTurboVisual(false) }
            line.startsWith("KARAOKE_SABOTAGE|") -> {
                val txt = line.substringAfter("KARAOKE_SABOTAGE|").trim()
                if (txt.isNotEmpty()) mainHandler.post { onKaraokeSabotage(txt) }
            }
            line.startsWith("CLONE_AVATAR|") -> {
                val n = line.substringAfter("CLONE_AVATAR|").toIntOrNull() ?: 4
                mainHandler.post { onCloneAvatar(n) }
            }
            line.startsWith("CLONE_GUESS|") -> {
                val n = line.substringAfter("CLONE_GUESS|").toIntOrNull() ?: 5
                mainHandler.post { onCloneGuess(n) }
            }
            line.startsWith("DBZ_AURA|") -> {
                val parts = line.split("|")
                val on = parts.getOrNull(1) == "1"
                val lvl = parts.getOrNull(2)?.toIntOrNull() ?: 1
                mainHandler.post { onDbzAura(on, lvl) }
            }
            line.startsWith("AVATAR_COLOR|") -> {
                val hex = line.substringAfter("AVATAR_COLOR|").trim()
                if (hex.isNotEmpty()) mainHandler.post { onAvatarHexColor(hex) }
            }
            line.startsWith("AVATAR_COLOR_IDX|") -> {
                val idx = line.substringAfter("AVATAR_COLOR_IDX|").trim().toIntOrNull()
                if (idx != null) mainHandler.post { onAvatarColorIdx(idx.coerceIn(0, 4)) }
            }
            line.startsWith("AVATAR_DENSITY|") -> {
                val dens = line.substringAfter("AVATAR_DENSITY|").trim().toIntOrNull()
                if (dens != null) mainHandler.post { onAvatarDensity(dens) }
            }
            line.startsWith("ASCII_CHARSET|") -> {
                val cs = line.substringAfter("ASCII_CHARSET|").trim()
                if (cs.isNotEmpty()) mainHandler.post { onAsciiCharset(cs) }
            }
            line.startsWith("SHAPE|") -> {
                val parts = line.split("|", limit = 4)
                val key = parts.getOrNull(1).orEmpty()
                val throwOut = parts.getOrNull(2) == "1"
                val b64 = parts.getOrNull(3).orEmpty()
                val prefs = context.getSharedPreferences("mon_shapes", Context.MODE_PRIVATE)
                val grid = if (b64.isNotBlank()) {
                    val decoded = runCatching {
                        String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
                    }.getOrDefault("")
                    if (decoded.isNotEmpty() && key.isNotEmpty()) {
                        prefs.edit().putString(key, decoded).apply()
                    }
                    decoded
                } else {
                    prefs.getString(key, "") ?: ""
                }
                if (grid.isNotEmpty()) {
                    mainHandler.post { onAsciiShape(key, throwOut, grid) }
                }
            }
            line.startsWith("UI_COLOR|") -> {
                val parts = line.split("|")
                val hex = parts.getOrNull(1)?.trim().orEmpty()
                val dur = parts.getOrNull(2)?.toLongOrNull()?.coerceIn(1000L, 120_000L) ?: 35_000L
                if (hex.isNotEmpty()) {
                    mainHandler.post { onUiColorShift(hex, dur) }
                }
            }
        }
    }

    private fun syncAudioVisualizer() {
        if (!connected || !music.isActive || !fftStreamEnabled) {
            releaseAudioVisualizer()
            return
        }
        val sessionId = music.audioSessionId
        if (audioVisualizer != null && (sessionId <= 0 || visualizerSessionId == sessionId)) return
        if (audioVisualizer != null) releaseAudioVisualizer()
        val trySessions = if (sessionId > 0) listOf(sessionId, 0) else listOf(0)
        var lastErr: Throwable? = null
        for (sid in trySessions) {
            val ok = runCatching {
                val minSize = Visualizer.getCaptureSizeRange()[0].coerceAtLeast(128)
                val vis = Visualizer(sid).apply {
                    captureSize = minSize
                    val rate = (Visualizer.getMaxCaptureRate() / 2).coerceIn(4000, 12000)
                    setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                        override fun onWaveFormDataCapture(v: Visualizer?, waveform: ByteArray?, samplingRate: Int) {}
                        override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, samplingRate: Int) {
                            if (!connected || !fftStreamEnabled || !music.isActive || fft == null || fft.size < 34) return
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastFftSentMs < 115L) return
                            lastFftSentMs = now
                            val posMs = music.currentPositionMs.coerceAtLeast(0)
                            val sb = StringBuilder("FFT|$posMs|")
                            val bands = 16
                            val usableBins = ((fft.size / 2) - 1).coerceAtLeast(bands)
                            val binsPerBand = (usableBins / bands).coerceAtLeast(1)
                            var maxOut = 0
                            var sumOut = 0
                            for (b in 0 until bands) {
                                var sumMag = 0.0
                                val startBin = 1 + b * binsPerBand
                                for (k in 0 until binsPerBand) {
                                    val idx = (startBin + k) * 2
                                    if (idx + 1 < fft.size) {
                                        val re = fft[idx].toDouble()
                                        val im = fft[idx + 1].toDouble()
                                        sumMag += hypot(re, im)
                                    }
                                }
                                val avgMag = sumMag / binsPerBand
                                val rawScaled = (kotlin.math.sqrt(avgMag) * 7.0).toFloat()
                                val floored = if (rawScaled < 4f) 0f else rawScaled
                                smoothBands[b] = smoothBands[b] * 0.55f + floored * 0.45f
                                val scaled = smoothBands[b].toInt().coerceIn(0, 99)
                                if (scaled > maxOut) maxOut = scaled
                                sumOut += scaled
                                if (b > 0) sb.append(',')
                                sb.append(scaled)
                            }
                            val energy = (sumOut.toFloat() / (bands * 99f)).coerceIn(0f, 1f)
                            mainHandler.post { onLocalAudioEnergy(energy) }
                            if (now - lastFftLogMs > 2500L) {
                                lastFftLogMs = now
                                addLog("FFT tx pos=${posMs}ms max=$maxOut sid=$sid")
                            }
                            val line = sb.toString()
                            fftExecutor.execute { sendLine(line) }
                        }
                    }, rate, false, true)
                    enabled = true
                }
                audioVisualizer = vis
                visualizerSessionId = sid
                addLog("FFT Visualizer activo (session=$sid)")
            }.onFailure { lastErr = it }.isSuccess
            if (ok) return
        }
        addLog("FFT Visualizer error: ${lastErr?.message}")
        releaseAudioVisualizer()
    }

    private fun releaseAudioVisualizer() {
        runCatching {
            audioVisualizer?.enabled = false
            audioVisualizer?.release()
        }
        audioVisualizer = null
        visualizerSessionId = 0
        for (i in smoothBands.indices) smoothBands[i] = 0f
    }

    private fun sendAck(action: String) {
        syncAudioVisualizer()
        val title = (music.currentTitle ?: "Sin pista").replace("|", " ")
        val playing = if (music.isActive) "1" else "0"
        val vol = music.volume
        val pos = music.currentPositionMs
        val dur = music.durationMs
        thread(name = "SendAck") {
            sendLine("ACK|$action|$title|$playing|$vol|$pos|$dur")
        }
    }

    private fun sendLine(text: String) {
        synchronized(writeLock) {
            runCatching {
                writer?.let {
                    it.write(text)
                    it.newLine()
                    it.flush()
                }
            }
        }
    }

    private fun notifyStatus(isConn: Boolean, label: String) {
        mainHandler.post { onStatusChange(isConn, label) }
    }
}
