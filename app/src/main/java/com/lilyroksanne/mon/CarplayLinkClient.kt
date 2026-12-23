package com.lilyroksanne.mon

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import java.util.concurrent.Executors
import com.lilyroksanne.mon.util.MonLogger
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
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
    /** Cuadros del video oficial de la rola, para el fondo. */
    private val onRemoteFrames: (List<Bitmap>) -> Unit = {},
    private val onAvatarVisible: (Boolean) -> Unit = {},
    /** Graves, medios y agudos de 0 a 1, ya calculados por el celular. */
    private val onBands: (Float, Float, Float) -> Unit = { _, _, _ -> },
    private val onPalette: (MonPalette, Long) -> Unit = { _, _ -> },
    /** LOW, MID o FULL: cuánto se permite dibujar. */
    private val onLoad: (String) -> Unit = {},
    private val onClock: (String?) -> Unit = {},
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
    private val onDriveFetch: (title: String) -> Unit = {},
    private val onSongOffer: (SongOffer) -> Unit = {},
    private val soloStatusProvider: () -> String = { "0|0|ninguno" }
) {
    companion object {
        const val PORT = 8790
        private const val TAG = "CarplayLinkClient"
        private const val HOTSPOT_PREFIX = "S25 Ultra"
        private const val ABILITIES = "VOICE2,TIME,LOAD,BANDS,PALETTE,SONG"
    }

    private val wavPlayer = RemoteWavPlayer(context) { msg -> addLog(msg) }
    private val wakeLock = Object()
    private var wifiCallback: ConnectivityManager.NetworkCallback? = null
    private var lastHotspotScanMs = 0L

    fun getWavCacheCount(): Int = wavPlayer.cachedCount()
    fun getVoicesSummary(): String = wavPlayer.voicesSummary()

    @Suppress("DEPRECATION")
    fun getCurrentWifiSsid(): String {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        return wm?.connectionInfo?.ssid?.trim('"')?.takeIf { it.isNotBlank() && it != "<unknown ssid>" } ?: "N/A"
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
    @Volatile
    private var logsEnabled = true
    /** Un solo hilo: una portada nueva nunca le gana a los cuadros que llegaron después de ella. */
    private val artExecutor = Executors.newSingleThreadExecutor { Thread(it, "DecodeArt").apply { isDaemon = true } }
    private val pendingFrames = ArrayList<String>()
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
                } else if (hbCounter % 2 == 0) {
                    thread(name = "SendHb") { sendLine("HB") }
                }
                if (hbCounter % 15 == 0) sendMemory()
                hbCounter++
            }
            if (running) mainHandler.postDelayed(this, 1000L)
        }
    }

    /** La memoria del estéreo, para que Alice decida cuánta escenografía mandar. */
    fun sendMemory() {
        if (!connected) return
        val info = ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(info)
        val heap = Runtime.getRuntime().run { totalMemory() - freeMemory() }
        val mb = 1024 * 1024L
        val line = "RAM|${info.availMem / mb}|${info.totalMem / mb}|${if (info.lowMemory) 1 else 0}|" +
            "${(heap + android.os.Debug.getNativeHeapAllocatedSize()) / mb}"
        thread(name = "SendRam") { sendLine(line) }
    }

    private fun playVoice(checksum: String, text: String?): Boolean = wavPlayer.playIfCached(
        checksum = checksum,
        onStart = {
            music.setSpeechDucking(true)
            onRemoteSpeech(true, text)
        },
        onDone = {
            music.setSpeechDucking(false)
            onRemoteSpeech(false, null)
            sendVoiceDone(checksum)
        }
    )

    /** También cuando no se pudo reproducir: si no, Alice se queda esperando a que termine. */
    private fun sendVoiceDone(checksum: String) {
        thread(name = "SendVoiceDone") { sendLine("WAV_DONE|$checksum") }
    }

    private fun addLog(msg: String) {
        if (!logsEnabled) return
        val line = "[${tsFmt.format(Date())}] $msg"
        synchronized(logs) {
            if (logs.size >= 400) logs.removeFirst()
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

    private fun buildCandidateHosts(): List<String> {
        val list = LinkedHashSet<String>()
        val manual = state.get("lily_host_ip")?.trim().orEmpty()
        if (manual.isNotEmpty()) list.add(manual)
        detectGatewayIp()?.let { list.add(it) }
        list.add("192.168.43.1")
        list.add("192.168.137.1")
        list.add("192.168.49.1")
        return list.toList()
    }

    @Suppress("DEPRECATION")
    private fun ensureHotspotConnected() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastHotspotScanMs < 10_000L) return
        lastHotspotScanMs = now

        runCatching {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            if (!wm.isWifiEnabled) {
                addLog("Wi-Fi apagado -> intentando encender...")
                runCatching { wm.isWifiEnabled = true }
                return
            }
            val curSsid = wm.connectionInfo?.ssid?.trim('"').orEmpty()
            if (curSsid.startsWith(HOTSPOT_PREFIX, ignoreCase = true)) {
                return
            }
            runCatching { wm.startScan() }
            val configured = runCatching { wm.configuredNetworks }.getOrNull().orEmpty()
            val matchCfg = configured.firstOrNull { cfg ->
                cfg.SSID?.trim('"')?.startsWith(HOTSPOT_PREFIX, ignoreCase = true) == true
            }
            if (matchCfg != null) {
                addLog("Reconectando a hotspot guardado: ${matchCfg.SSID}...")
                wm.enableNetwork(matchCfg.networkId, true)
                wm.reconnect()
                return
            }
            val scanned = runCatching { wm.scanResults }.getOrNull().orEmpty()
                .firstOrNull { it.SSID?.startsWith(HOTSPOT_PREFIX, ignoreCase = true) == true }
            if (scanned != null) {
                addLog("Hotspot detectado en escaneo: ${scanned.SSID} (${scanned.level} dBm)")
                wm.reconnect()
            }
        }
    }

    private fun registerWifiCallback() {
        if (wifiCallback != null) return
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    addLog("Wi-Fi disponible -> despertando enlace con Alice")
                    synchronized(wakeLock) { wakeLock.notifyAll() }
                }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (!connected) synchronized(wakeLock) { wakeLock.notifyAll() }
                }
            }
            cm.registerNetworkCallback(req, cb)
            wifiCallback = cb
        }
    }

    private fun unregisterWifiCallback() {
        val cb = wifiCallback ?: return
        wifiCallback = null
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.unregisterNetworkCallback(cb)
        }
    }

    fun start() {
        if (running) return
        running = true
        registerWifiCallback()
        mainHandler.postDelayed(posTicker, 1000L)
        worker = thread(name = "CarplayLinkClient") {
            while (running) {
                ensureHotspotConnected()
                val candidates = buildCandidateHosts()
                var connectedAny = false

                for (host in candidates) {
                    if (!running) break
                    notifyStatus(false, "BUSCANDO ALICE ($host:$PORT)...")
                    addLog("Intentando conectar a $host:$PORT...")
                    try {
                        val s = Socket()
                        s.connect(InetSocketAddress(host, PORT), 1200)
                        s.soTimeout = 2500
                        socket = s
                        writer = BufferedWriter(OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8))
                        val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))

                        val greeting = reader.readLine()?.trim()
                        if (greeting != "WELCOME|LilyXM7") {
                            addLog("Host $host no respondió saludo Alice ($greeting)")
                            s.close()
                            continue
                        }

                        connectedAny = true
                        s.soTimeout = 0
                        connected = true
                        addLog("Saludo OK ($greeting) en $host:$PORT")
                        notifyStatus(true, "ALICE CONECTADA ($host:$PORT)")
                        sendLine("HELLO|MonCarPlay")
                        sendLine("ABILITIES|$ABILITIES")
                        sendLine("WAV_CACHE|${wavPlayer.cachedChecksumsCsv()}")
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
                        wavPlayer.stop()
                        mainHandler.post {
                            music.setMicDucking(false)
                            music.setSpeechDucking(false)
                            onBands(0f, 0f, 0f)
                        }
                        runCatching { socket?.close() }
                        socket = null
                        writer = null
                        notifyStatus(false, "SIN ENLACE ($host:$PORT)")
                    }
                    if (connectedAny) break
                }

                if (running) {
                    synchronized(wakeLock) {
                        runCatching { wakeLock.wait(2200L) }
                    }
                }
            }
        }
    }

    fun reconnect() {
        runCatching { socket?.close() }
        synchronized(wakeLock) { wakeLock.notifyAll() }
    }

    fun stop() {
        if (!running) return
        running = false
        unregisterWifiCallback()
        wavPlayer.stop()
        synchronized(wakeLock) { wakeLock.notifyAll() }
        mainHandler.removeCallbacks(posTicker)
        mainHandler.post {
            music.setMicDucking(false)
            music.setSpeechDucking(false)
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

    /** Avisa a Alice que la rola que pidió ya está en la biblioteca y en qué posición. */
    fun sendDriveDone(position: Int, title: String, asked: String) = sendTracksSnapshot(
        "DRIVE_DONE|" + JSONObject().put("pos", position).put("title", title).put("asked", asked)
    )

    fun sendDriveFail(asked: String, reason: String) {
        if (!connected) return
        thread(name = "SendDriveFail") {
            sendLine("DRIVE_FAIL|" + JSONObject().put("asked", asked).put("reason", reason))
        }
    }

    /** Rolas nuevas que bajó la sincronización automática. */
    fun sendDriveSynced(titles: List<String>) = sendTracksSnapshot("DRIVE_SYNCED|${JSONArray(titles)}")

    /** [after] se envía en seguida del catálogo, para que Alice ya conozca las rolas que menciona. */
    fun sendTracksSnapshot(after: String? = null) {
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
                after?.let { sendLine(it) }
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
            thread(name = "SendState") {
                sendLine("STATE|$playing|$vol|$pos|$dur|$title")
            }
        }
    }

    private fun handleCommand(line: String) {
        if (line.isEmpty()) return
        // Solo el principio: la voz y las imágenes vienen completas en el mismo renglón.
        if (!line.startsWith("BANDS|")) MonLogger.d(TAG, "CMD <- ${line.take(100)}")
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
                music.setSpeechDucking(true)
            }
            line == "DUCK:0" -> mainHandler.post {
                music.setSpeechDucking(false)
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
            line == "WAV_STOP" -> {
                addLog("WAV_STOP <- silenciando voz")
                wavPlayer.stop()
            }
            line.startsWith("VOICE_VOL:") -> {
                val vol = line.substringAfter("VOICE_VOL:").trim().toIntOrNull()
                if (vol != null) {
                    wavPlayer.setVoiceVolume(vol)
                    addLog("VOICE_VOL <- $vol%")
                }
            }
            line.startsWith("WAV_PLAY|") -> {
                val parts = line.split("|", limit = 3)
                val checksum = parts.getOrNull(1)?.trim().orEmpty()
                val shortText = parts.getOrNull(2)?.trim()?.takeIf { it.isNotEmpty() }
                if (checksum.isNotEmpty()) {
                    val played = playVoice(checksum, shortText)
                    if (played) {
                        addLog("WAV_PLAY cache hit ($checksum)")
                    } else {
                        addLog("WAV_MISS ($checksum) -> pidiendo WAV")
                        thread(name = "SendWavMiss") { sendLine("WAV_MISS|$checksum") }
                    }
                }
            }
            line.startsWith("VOICE|") -> {
                val p = line.split("|", limit = 6)
                if (p.size == 6) {
                    val checksum = p[1].trim()
                    thread(name = "SaveAndPlayVoice") {
                        val saved = wavPlayer.saveVoice(checksum, p[2], p[3], p[4])
                        if (saved) sendLine("WAV_ACK|$checksum")
                        addLog("Voz ${p[2]} (${p[4].length * 3 / 4096} KB ${p[3]}): ${if (saved) "guardada" else "no se pudo guardar"}")
                        if (!saved || !playVoice(checksum, p[5].trim().ifEmpty { null })) sendVoiceDone(checksum)
                    }
                }
            }
            line.startsWith("VOICE_NOW|") -> {
                val names = line.substringAfter("|").split(",").filter { it.isNotBlank() }
                thread(name = "VoiceNow") { wavPlayer.setCurrentVoices(names) }
                addLog("Voz de Alice: ${names.joinToString()}")
            }
            line.startsWith("TIME|") -> {
                val p = line.split("|")
                val ms = p.getOrNull(1)?.toLongOrNull()
                val zone = p.getOrNull(2).orEmpty()
                if (ms != null) thread(name = "ClockSync") {
                    val why = ClockSync.sync(context, state, ms, zone)
                    addLog(if (why == null) "Reloj del estéreo igual al del celular" else "Reloj: $why; Mon usa la hora del celular")
                    sendLine("CLOCK|${why.orEmpty()}")
                    mainHandler.post { onClock(why) }
                }
            }
            line.startsWith("LOAD|") -> {
                val level = line.substringAfter("|").trim()
                addLog("Rendimiento: $level")
                mainHandler.post { onLoad(level) }
            }
            line.startsWith("BANDS|") -> {
                val b = line.substringAfter("|").split(",").mapNotNull { it.toIntOrNull() }
                if (b.size == 3) mainHandler.post { onBands(b[0] / 100f, b[1] / 100f, b[2] / 100f) }
            }
            line.startsWith("PALETTE|") -> {
                val p = line.split("|", limit = 3)
                val palette = MonPalette.decode(p.getOrNull(2))
                if (palette != null) mainHandler.post { onPalette(palette, p[1].toLongOrNull() ?: 0L) }
            }
            line.startsWith("WAV_DATA|") -> {
                val parts = line.split("|", limit = 4)
                val checksum = parts.getOrNull(1)?.trim().orEmpty()
                val b64 = parts.getOrNull(2)?.trim().orEmpty()
                val shortText = parts.getOrNull(3)?.trim()?.takeIf { it.isNotEmpty() }
                addLog("WAV_DATA rx <- $checksum (${b64.length / 1024} KB b64)")
                if (checksum.isNotEmpty() && b64.isNotEmpty()) {
                    thread(name = "SaveAndPlayWav") {
                        val saved = wavPlayer.saveGzipBase64Wav(checksum, b64)
                        if (saved != null) {
                            sendLine("WAV_ACK|$checksum")
                            addLog("WAV guardado y reproduciendo ($checksum)")
                            playVoice(checksum, shortText)
                        } else {
                            addLog("Error guardando WAV $checksum")
                        }
                    }
                }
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
                pendingFrames.clear()
                artExecutor.execute {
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
            line.startsWith("ART_FRAME|") -> {
                val parts = line.split("|", limit = 4)
                val index = parts.getOrNull(1)?.toIntOrNull()
                val total = parts.getOrNull(2)?.toIntOrNull()?.takeIf { it in 1..60 }
                if (index == 0) pendingFrames.clear()
                if (parts.size < 4 || total == null || index != pendingFrames.size) return // Falta uno: se queda la portada.
                pendingFrames.add(parts[3])
                if (pendingFrames.size < total) return
                val frames = pendingFrames.toList()
                pendingFrames.clear()
                artExecutor.execute {
                    val bitmaps = frames.mapNotNull {
                        runCatching {
                            val bytes = Base64.decode(it, Base64.DEFAULT)
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        }.getOrNull()
                    }
                    addLog("ART_FRAME: ${bitmaps.size} cuadros del video")
                    if (bitmaps.isNotEmpty()) mainHandler.post { onRemoteFrames(bitmaps) }
                }
            }
            line == "GET_TRACKS" -> {
                sendTracksSnapshot()
                sendStateSnapshot()
            }
            line.startsWith("DRIVE_FETCH|") -> {
                val title = line.substringAfter("|").trim()
                addLog("DRIVE_FETCH <- $title")
                if (title.isNotEmpty()) mainHandler.post { onDriveFetch(title) }
            }
            line.startsWith("SONG_SEND|") -> {
                val host = socket?.inetAddress?.hostAddress
                val offer = host?.let { SongOffer.parse(it, line.substringAfter("|")) }
                addLog("SONG_SEND <- ${offer?.title ?: "no se entendió"}")
                if (offer != null) mainHandler.post { onSongOffer(offer) }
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

    private fun sendAck(action: String) {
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
