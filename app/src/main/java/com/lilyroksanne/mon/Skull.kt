package com.lilyroksanne.mon

import android.Manifest
import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.lilyroksanne.mon.util.HardwareKeyboardHelper
import com.lilyroksanne.mon.util.MonLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class Skull : AppCompatActivity(), TextToSpeech.OnInitListener {

    private val importMp3 = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        allowTemporaryExternalIntent = false
        importTracks(uris)
    }

    private fun importTracks(uris: List<android.net.Uri>) {
        if (uris.isEmpty()) return
        lifecycleScope.launch {
            viewModel.music.addFiles(uris)?.let { message ->
                android.widget.Toast.makeText(this@Skull, message, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun receiveSharedMp3(intent: Intent) {
        val streams = when (intent.action) {
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            Intent.ACTION_SEND -> listOfNotNull(
                androidx.core.content.IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, android.net.Uri::class.java)
            )
            Intent.ACTION_SEND_MULTIPLE ->
                androidx.core.content.IntentCompat.getParcelableArrayListExtra(
                    intent, Intent.EXTRA_STREAM, android.net.Uri::class.java
                ).orEmpty()
            else -> return
        }
        val clip = intent.clipData
        val clips = (0 until (clip?.itemCount ?: 0)).mapNotNull { clip?.getItemAt(it)?.uri }
        importTracks((streams + clips).filter { it.scheme == "content" })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receiveSharedMp3(intent)
    }

    private val musicDownloads by lazy { MusicDownloads(applicationContext) }
    private val lyricsDb by lazy { MonLyricsDb(applicationContext) }
    private var activeCarplayLyrics: List<Pair<Int, String>> = emptyList()
    private var lyricsEnabled = true
    private var lastShownLyricTitle = ""
    private var karaokeSizeSp = 20f
    private var karaokeFont = "MONO"
    private var karaokeColorHex = "#2DE2E6"
    private var karaokeOffsetMs = 0
    private var karaokePos = "BOTTOM"
    private var karaokeGlow = false
    private var karaokeExitFx = "NONE"
    private var karaokePsychedelic = false
    private var karaokeFreqAnim = false
    private var karaokeSabotageText = ""
    private var karaokeSabotageUntilMs = 0L
    private val localLyricTicker = object : Runnable {
        override fun run() {
            if (lyricsEnabled && ::lyricBanner.isInitialized) {
                val nowUptime = android.os.SystemClock.uptimeMillis()
                if (karaokeSabotageText.isNotBlank() && nowUptime < karaokeSabotageUntilMs) {
                    if (lyricBanner.visibility != View.VISIBLE) {
                        lyricBanner.visibility = View.VISIBLE
                        lyricBanner.bringToFront()
                    }
                    lyricBanner.setLines(karaokeSabotageText, "😈 Alice saboteando...", 0.72f)
                    uiHandler.postDelayed(this, 100L)
                    return
                } else {
                    karaokeSabotageText = ""
                }
                val m = viewModel.music
                if (m.isActive && activeCarplayLyrics.isNotEmpty()) {
                    val (cur, nxt, prog) = lyricsDb.activeLineProgressAt(activeCarplayLyrics, m.currentPositionMs + karaokeOffsetMs)
                    if (cur.isNotBlank()) {
                        if (lyricBanner.visibility != View.VISIBLE) {
                            lyricBanner.visibility = View.VISIBLE
                            lyricBanner.bringToFront()
                        }
                        lyricBanner.setLines(cur, nxt, prog)
                    } else {
                        lyricBanner.visibility = View.GONE
                    }
                } else {
                    lyricBanner.visibility = View.GONE
                }
            }
            uiHandler.postDelayed(this, 100L)
        }
    }

    private val TAG = "SkullActivity"
    private val viewModel: MainViewModel by viewModels()

    private lateinit var screenContainer: FrameLayout
    private lateinit var dashboard: LinearLayout
    private var bootOverlay: CyberBootOverlay? = null
    private lateinit var matrixView: MatrixSkullView
    private lateinit var obdHudView: CarplayObdHudView
    private lateinit var lyricBanner: KaraokeSubtitleView
    private lateinit var specialFxView: CarplaySpecialFxView
    private lateinit var emojiOverlay: EmojiRainOverlayView
    private lateinit var musicPanel: Mp3Panel
    private lateinit var dialogueBox: MatrixDialogueBox
    private lateinit var etUserInput: EditText
    private lateinit var bottomWrapper: LinearLayout
    private lateinit var tvLastMessages: TextView
    private lateinit var fallingDialogueView: FallingDialogueView
    private lateinit var ttsSwitch: Switch
    private lateinit var micButton: Button
    private var carplayLink: CarplayLinkClient? = null
    private lateinit var linkStatusPill: TextView
    private lateinit var btnHldTheme: Button
    private lateinit var btnAvatarCtrl: Button
    private lateinit var asciiBackdrop: AsciiRainBackdropView
    private val topBarButtons = mutableListOf<Button>()
    private var asciiDensity = 10
    private var asciiColorIdx = 0
    private var asciiZoomIdx = 0
    private var isHldDark = false
    private var palette = MonPalette.LIGHT
    private var paletteFade: android.animation.ValueAnimator? = null
    private var isLight = false

    private val timestampFormat = SimpleDateFormat("yyMMdd-HHmmss", Locale.US)

    private val femaleVoicePattern = Regex(
        """(?:^|[^a-z])(?:female|femenin[ao]?|woman|girl|chica|mujer|monica|paulina|angelica|sofia|lucia|helena|sabina|marisol|esperanza|carmen|conchita|penelope|lupe|mia|paloma|elena|isabela|laura|valeria|sara|dalia|sfb|esf|fsc|eea|eef|eec)(?=$|[^a-z])"""
    )
    private val maleVoicePattern = Regex(
        """(?:^|[^a-z])(?:male|masculin[ao]?|hombre|man|jorge|diego|carlos|juan|enrique|miguel|alvaro|raul|pablo|esd|esc|eed|eeb|edm)(?=$|[^a-z])"""
    )

    private var tts: TextToSpeech? = null
    private var isTtsReady = false
    private var cachedSpanishVoices: List<Voice> = emptyList()
    private var pendingStartupSpeech: String? = null

    private var speechRecognizer: SpeechRecognizer? = null
    private var offlineSpeechJob: Job? = null
    private var offlineWarmupJob: Job? = null
    private var bootJob: Job? = null
    private var activeUtteranceId: String? = null
    private var unlockAfterUtterance = false
    private var utteranceCounter = 0
    private val resetSpeechVolume = Runnable { finishUtterance(activeUtteranceId) }
    private var isListening = false
    private var isAiBusy = false
    private var awaitingDownloadTitle = false

    private val sentMessagesHistory = mutableListOf<String>()

    private var aiJob: Job? = null
    private var artworkJob: Job? = null
    private var artworkTrack: android.net.Uri? = null
    private var bulletinJob: Job? = null
    private var factJob: Job? = null
    private var greetingJob: Job? = null
    private var greetedThisSession = false
    private var lastRadioTrack: android.net.Uri? = null
    private var lastTrackIntroAt: Long? = null
    private var lastSpokenAt = 0L
    private val automaticallyAnnounced = android.util.LruCache<android.net.Uri, Boolean>(32)
    private lateinit var messageBar: LinearLayout
    private val limitedMemory by lazy {
        val manager = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(memory)
        // Activate low-resource profile on 2-4 GB CarPlay head units and low-RAM devices
        manager.isLowRamDevice ||
            memory.totalMem in 1L..(4_500_000_000L) ||
            memory.availMem < 900L * 1024 * 1024
    }
    private val albumArtwork by lazy {
        AlbumArtwork(applicationContext, maxEdge = if (limitedMemory) 256 else 420)
    }
    private val factsByTrack = object : android.util.LruCache<android.net.Uri, List<String>>(16) {}
    private val lastFactIndex = object : android.util.LruCache<android.net.Uri, Int>(16) {}
    private val bulletin by lazy { RoadBulletin(viewModel.state) }
    private val weatherCommand = Regex("""^(?:(?:alice|mon)[, ]+)?clima(?:\s+en\s+(.+?))?[?!.]*$""", RegexOption.IGNORE_CASE)
    private val newsCommand = Regex("""^(?:(?:alice|mon)[, ]+)?(?:dame\s+las\s+|las\s+)?(?:noticias|titulares)[?!.]*$""", RegexOption.IGNORE_CASE)
    private var isAppInForeground = false
    private var isWideLayout = true
    private var isBootComplete = false
    private var isCarplayLinked = false
    private var isAvatarHiddenOnCarplay = false
    private var aloneSinceMs = 0L
    private var soloFxCount = 0
    private var lastSoloFxDesc = "ninguno"
    private val soloFxRunnable = object : Runnable {
        override fun run() {
            val isLinked = isCarplayLinked
            if (!isLinked || isAvatarHiddenOnCarplay) {
                if (aloneSinceMs == 0L) {
                    aloneSinceMs = System.currentTimeMillis()
                    viewModel.state.put("carplay_alone_since_ms", aloneSinceMs.toString())
                }
                if (::matrixView.isInitialized) {
                    matrixView.alpha = 1f
                    matrixView.setAvatarBodyHidden(isAvatarHiddenOnCarplay)
                    val keys = arrayOf("sierpinski", "diamond", "spiral", "hex", "cube")
                    val chosen = keys[(System.currentTimeMillis() % keys.size).toInt()]
                    matrixView.launchAsciiShape(generateMonSoloShape(chosen), throwOut = true, durationMs = 17_000L)
                    soloFxCount++
                    lastSoloFxDesc = "$soloFxCount fractales/formas solo ($chosen)"
                }
                if (::asciiBackdrop.isInitialized && (System.currentTimeMillis() % 3L == 0L)) {
                    val presets = arrayOf("CYBER", "RUNES", "KATANA", "HEARTS", "BINARY", "CLASSIC")
                    asciiBackdrop.setAsciiSymbolPreset(presets[(System.currentTimeMillis() % presets.size).toInt()])
                }
                if (::emojiOverlay.isInitialized && (System.currentTimeMillis() % 5L < 2L)) {
                    val pats = arrayOf("RAIN", "FLOAT", "SPIRAL", "EXPLOSION")
                    val sets = arrayOf("CHILL", "PARTY", "SYNTH", "LOVE")
                    emojiOverlay.launch(
                        pats[(System.currentTimeMillis() % pats.size).toInt()],
                        sets[((System.currentTimeMillis() / 7L) % sets.size).toInt()]
                    )
                }
            }
            uiHandler.postDelayed(this, 18_000L + (System.currentTimeMillis() % 10_000L))
        }
    }

    private fun generateMonSoloShape(kind: String): String = when (kind) {
        "sierpinski" -> buildString {
            val n = 16
            for (y in 0 until n) {
                for (s in 0 until (n - 1 - y)) append(' ')
                for (x in 0..y) append(if ((x and (y - x)) == 0) "▲ " else "  ")
                if (y < n - 1) append('\n')
            }
        }
        "diamond" -> buildString {
            val r = 8
            for (y in -r..r) {
                val w = r - kotlin.math.abs(y)
                for (x in -r..r) append(if (kotlin.math.abs(x) <= w) (if (kotlin.math.abs(x) == w) '◆' else '·') else ' ')
                if (y < r) append('\n')
            }
        }
        "spiral" -> buildString {
            val n = 17
            val c = n / 2
            for (y in 0 until n) {
                for (x in 0 until n) {
                    val dx = (x - c).toDouble()
                    val dy = (y - c).toDouble()
                    val dist = kotlin.math.hypot(dx, dy)
                    val ang = kotlin.math.atan2(dy, dx)
                    val v = kotlin.math.sin(dist * 1.4 - ang * 2.0)
                    append(if (v > 0.35 && dist <= c) '@' else if (v > 0.0 && dist <= c) '*' else ' ')
                }
                if (y < n - 1) append('\n')
            }
        }
        "hex" -> buildString {
            val n = 15
            val c = n / 2
            for (y in 0 until n) {
                for (x in 0 until n) {
                    val d = kotlin.math.max(kotlin.math.abs(x - c), (kotlin.math.abs(x - c) + kotlin.math.abs(y - c) * 2) / 2)
                    append(if (d == c || d == c / 2) '⬡' else if (d < c && (x + y) % 3 == 0) ':' else ' ')
                }
                if (y < n - 1) append('\n')
            }
        }
        else -> """
            +---------------+
            |\             /|
            | +-----------+ |
            | |  *  ◆  *  | |
            | | ◆  CAR  ◆ | |
            | |  *  ◆  *  | |
            | +-----------+ |
            |/             \|
            +---------------+
        """.trimIndent()
    }

    // === KIOSK EXIT LOCK STATE (3x Hablar + 1x Play) ===
    private val uiHandler = Handler(Looper.getMainLooper())
    private var exitUnlocked = false
    private var allowTemporaryExternalIntent = false
    private var comboHablarCount = 0
    private var lastComboTapMs = 0L
    private val comboTimeoutMs = 5_000L
    private val clearHintRunnable = Runnable {
        if (::musicPanel.isInitialized) musicPanel.setUnlockHint(null)
    }

    // Track last announced Drive sync runs so Mon announces check start and completion once
    private var announcedSearchRunId = -1L
    private var announcedFinishRunId = -1L
    private var announcedWaitingOnce = false

    private val chooseHome = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        allowTemporaryExternalIntent = false
        if (!MonHome.isDefault(this)) MonHome.setHomeEnabled(this, false)
    }

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        allowTemporaryExternalIntent = false
        if (isGranted) {
            startListening()
        } else {
            MonLogger.w(TAG, "Permiso de micrófono denegado")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        configureLockscreenAndFullscreen()
        registerBackBlocker()


        // Cliente puro de música: sin TTS ni reconocimiento de voz local
        // (El reconocimiento de voz y la locutora viven en LilyXM7)

        kotlinx.coroutines.runBlocking { viewModel.state.load() }
        isHldDark = viewModel.state.get("hld_dark")?.toBooleanStrictOrNull() ?: false
        palette = MonPalette.decode(viewModel.state.get("palette")) ?: MonPalette.of(isHldDark)
        ClockSync.load(this, viewModel.state)
        asciiDensity = viewModel.state.get("ascii_density")?.toIntOrNull()?.coerceIn(1, 10) ?: 10
        asciiColorIdx = viewModel.state.get("ascii_color_idx")?.toIntOrNull()?.coerceIn(0, 4) ?: 0
        asciiZoomIdx = viewModel.state.get("ascii_zoom_idx")?.toIntOrNull()?.coerceIn(0, 4) ?: 0
        val savedLogsEnabled = viewModel.state.get("logs_enabled")?.toBooleanStrictOrNull() ?: true
        MonLogger.ENABLED = savedLogsEnabled

        screenContainer = FrameLayout(this).apply {
            setBackgroundColor(palette.bg)
        }
        val savedCharset = viewModel.state.get("ascii_charset")?.trim().orEmpty()
        asciiBackdrop = AsciiRainBackdropView(this).apply {
            setPalette(palette)
            if (savedCharset.isNotEmpty()) setAsciiSymbolPreset(savedCharset)
        }
        screenContainer.addView(
            asciiBackdrop,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        emojiOverlay = EmojiRainOverlayView(this)
        screenContainer.addView(
            emojiOverlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        val boot = CyberBootOverlay(this, isHldDark).apply {
            pushStep(8, "[ 0.05 ] Iniciando Mon + motor de voz...")
            if (MonHome.isDefault(this@Skull)) {
                addRecoveryButton {
                    bootJob?.cancel()
                    MonHome.disableHome(this@Skull)
                    finish()
                }
            }
        }
        bootOverlay = boot
        screenContainer.addView(
            boot,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        setContentView(screenContainer)
        applyImmersiveFullscreen()

        // Phased boot initialization keeps the main thread responsive on limited 2-4GB CarPlay units
        bootJob = lifecycleScope.launch {
            delay(140L)
            boot.pushStep(22, "[ 0.20 ] [ OK ] Preparando subsistema de logs y memoria...")
            withContext(Dispatchers.IO) { MonLogger.init(this@Skull) }

            delay(180L)
            boot.pushStep(42, "[ 0.42 ] [ OK ] Construyendo interfaz Cyberpunk + audio...")
            viewModel.state.load()
            buildMainDashboard(savedInstanceState == null)

            delay(180L)
            boot.pushStep(62, "[ 0.65 ] [ OK ] Preparando reconocimiento de voz...")

            delay(180L)
            boot.pushStep(78, "[ 0.90 ] [ OK ] Cargando historial de chat y biblioteca...")
            val history = viewModel.memoryRepo.getLastChatMessages(12)
            if (history.isNotEmpty()) {
                sentMessagesHistory.addAll(history)
                renderUserMessages()
            }

            delay(180L)
            boot.pushStep(92, "[ 1.15 ] [ OK ] Enlazando servicio Drive en segundo plano...")
            DriveSyncStatus.restore(applicationContext)
            observeDriveSync()

            delay(180L)
            boot.pushStep(100, "[ 1.40 ] [ OK ] Tablero listo. Arrancando avatar Matrix...")
            delay(160L)

            finishBootSequence()
            delay(if (limitedMemory) 4_000L else 1_000L)
            DriveSyncJob.registerNetworkObserver(applicationContext)
            DriveSyncJob.start(applicationContext)
        }
    }

    private fun preWarmOfflineSpeech() {
        if (offlineWarmupJob?.isActive == true) return
        offlineWarmupJob = lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                AutomaticWork.tryRun(applicationContext) {
                    val offline = OfflineMonSpeech(applicationContext)
                    // On <=4GB CarPlay units only unpack the zip to disk (0 MB native RAM until HABLAR is tapped)
                    if (limitedMemory) offline.unpackOnly() else offline.warmUp()
                }
            }.onFailure { MonLogger.w(TAG, "Warmup de voz offline omitido: ${it.message}") }
        }
    }

    private fun buildMainDashboard(shouldHandleSharedIntent: Boolean) {
        val density = resources.displayMetrics.density
        val dpToPx = { dp: Int -> (dp * density).toInt() }
        val dpToPxf = { dp: Float -> dp * density }

        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        isWideLayout = screenW > screenH
        val initialPanelW = (screenW * 0.36f).toInt().coerceIn(dpToPx(220), (screenW * 0.44f).toInt().coerceAtLeast(dpToPx(220)))

        dashboard = LinearLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            orientation = if (isWideLayout) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        }
        val rootLayout = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        // Right panel keeps pure Matrix avatar background (album art lives in the left panel!)
        matrixView = MatrixSkullView(this).apply {
            id = View.generateViewId()
            alpha = 0f // Inicia en el celular; aparece aquí al conectarse o tras 15 min sin enlace
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            frameIntervalMillis = if (limitedMemory) 75L else 55L
            maxCols = if (limitedMemory) 56 else 78
            maxRows = if (limitedMemory) 36 else 52
            setCharacterSizePx(if (limitedMemory) 36f else 32f)
            minWaitSeconds = 0.5f
            maxWaitSeconds = 0.95f
            setImageFrames(
                listOf(
                    R.drawable.lily_idle_1,
                    R.drawable.lily_idle_2,
                    R.drawable.lily_idle_3,
                    R.drawable.lily_idle_1,
                )
            )
        }

        // Modo cliente puro: oculta micrófono local
        micButton = Button(this).apply {
            visibility = View.GONE
            setOnClickListener { }
        }

        val music = viewModel.music

        musicPanel = Mp3Panel(
            context = this,
            music = music,
            microphone = micButton,
            limitedMemory = limitedMemory,
            onPlayButtonTap = ::handlePlayClickForUnlock,
            onFactTap = {
                if (!isAiBusy && isBootComplete) respondToInput("dame un dato de la rola")
            },
            retrySync = {
                driveCheckAsked = true
                announceBot("Revisando Drive ahora mismo para buscar nuevas rolas, Lily.", unlockInputAfter = false)
                DriveSyncJob.start(applicationContext, force = true)
            },
            onMusicChanged = { panel ->
                val uri = music.currentUri
                val name = music.currentTitle
                if (uri != null && name != null && music.isActive && music.durationMs > 0) {
                    maybeIntroduceTrack(uri, name)
                }
                if (name != null && name != lastShownLyricTitle) {
                    lastShownLyricTitle = name
                    val cached = lyricsDb.getLyrics(name)
                    if (!cached.isNullOrBlank()) {
                        activeCarplayLyrics = lyricsDb.parseLrc(cached)
                        carplayLink?.sendLyricsHave(name)
                    } else {
                        activeCarplayLyrics = emptyList()
                        if (::lyricBanner.isInitialized) lyricBanner.visibility = View.GONE
                    }
                }
                refreshArtwork(panel)
            }
        ) {
            allowTemporaryExternalIntent = true
            importMp3.launch(arrayOf("audio/*", "application/octet-stream"))
        }

        dialogueBox = MatrixDialogueBox(this).apply {
            skullView = matrixView
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.TOP
            }
            typingVolume = 0f
            onDialogueFinished = {}
        }

        bottomWrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.BOTTOM
                setMargins(dpToPx(12), 0, dpToPx(12), dpToPx(12))
            }
        }

        val topControlsLayout = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        val topControlsScroll = HorizontalScrollView(this).apply {
            isFillViewport = true
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(dpToPx(4), 0, dpToPx(4), dpToPx(4))
            }
            addView(
                topControlsLayout,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.END
                )
            )
        }

        val savedVoiceState = false

        ttsSwitch = Switch(this).apply {
            visibility = View.GONE
            isChecked = false
        }
        val footerCyan = Color.rgb(0, 151, 167)
        val footerPurple = Color.rgb(181, 55, 242)
        val footerPink = Color.rgb(224, 30, 99)

        linkStatusPill = TextView(this).apply {
            text = "● BUSCANDO LILYXM7..."
            textSize = 11.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpToPx(10), 0, dpToPx(10), 0)
            minHeight = dpToPx(44)
        }
        btnAvatarCtrl = monButton(this, "🎭", "Controles de densidad/color/zoom del Avatar", footerPink) {
            showAvatarControlsDialog()
        }
        btnHldTheme = monButton(this, if (isHldDark) "☀ LIGHT" else "☾ DARK", "Cambiar tema Light/Dark", footerCyan) {
            showPalette(MonPalette.of(!isHldDark), 0L)
        }
        val btnIp = monButton(this, "⚙ IP", "Configurar IP de LilyXM7", footerPink) {
            showHostIpDialog()
        }
        val btnLogs = monButton(this, "📋 LOGS", "Ver logs de enlace", footerCyan) {
            showLinkLogsDialog()
        }
        val btnCarplayLab = monButton(this, "🧪", "Lab de Travesuras CarPlay", footerPink) {
            showCarplayMischiefLabDialog()
        }
        lyricsEnabled = viewModel.state.get("lyrics_enabled")?.toBooleanStrictOrNull() ?: true
        lateinit var btnLyricsToggle: Button
        btnLyricsToggle = monButton(this, if (lyricsEnabled) "🎵 LETRA" else "🎵 OFF", "Toca: ON/OFF · Mantén: Estilo Karaoke", footerCyan) {
            lyricsEnabled = !lyricsEnabled
            viewModel.state.put("lyrics_enabled", lyricsEnabled.toString())
            btnLyricsToggle.text = if (lyricsEnabled) "🎵 LETRA" else "🎵 OFF"
            if (!lyricsEnabled && ::lyricBanner.isInitialized) lyricBanner.visibility = View.GONE
        }.apply {
            setOnLongClickListener {
                showKaraokeOptionsDialog()
                true
            }
        }
        val btnHome = monButton(this, "INICIO ANDROID", "Configurar Mon como inicio de Android", footerPurple) {
            allowTemporaryExternalIntent = true
            if (MonHome.isDefault(this)) {
                MonHome.disableHome(this)
            } else {
                MonHome.setHomeEnabled(this, true)
                runCatching { chooseHome.launch(MonHome.chooseHomeIntent(this)) }.onFailure {
                    allowTemporaryExternalIntent = false
                    MonHome.setHomeEnabled(this, false)
                    dialogueBox.startDialogue(listOf("No pude abrir la selección de inicio de Android."))
                }
            }
        }
        topControlsLayout.addView(
            linkStatusPill,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dpToPx(44)
            ).apply { marginEnd = dpToPx(6) }
        )
        val btnKaraokeStyle = monButton(this, "🎤 ESTILO", "Tamaño, fuente, color y tiempo del karaoke", footerCyan) {
            showKaraokeOptionsDialog()
        }
        val footerButtons = listOf(btnAvatarCtrl, btnHldTheme, btnIp, btnLogs, btnCarplayLab, btnLyricsToggle, btnKaraokeStyle, btnHome)
        topBarButtons.clear()
        topBarButtons.addAll(footerButtons)
        footerButtons.forEach { button ->
            button.setPadding(dpToPx(9), 0, dpToPx(9), 0)
            topControlsLayout.addView(
                button,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dpToPx(44)
                ).apply { marginEnd = dpToPx(6) }
            )
        }
        applyHldTheme(rootLayout)
        applyLoad(viewModel.state.get("load_level") ?: if (limitedMemory) "MID" else "FULL")
        musicPanel.setClockNote(viewModel.state.get("clock_note")?.ifEmpty { null })
        startCarplayLink(music)

        // Larger, high-contrast cyberpunk terminal card for the user's messages so they're clearly legible!
        tvLastMessages = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(dpToPx(4), 0, dpToPx(4), dpToPx(8))
            }
            setTextColor(Color.rgb(232, 250, 255))
            textSize = 16.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setLineSpacing(dpToPx(4).toFloat(), 1f)
            setPadding(dpToPx(12), dpToPx(8), dpToPx(12), dpToPx(8))
            background = GradientDrawable().apply {
                setColor(Color.argb(232, 9, 5, 22))
                setStroke(dpToPx(1), Color.rgb(0, 240, 255))
                cornerRadius = dpToPxf(8f)
            }
            visibility = View.GONE
        }

        val inputBackground = GradientDrawable().apply {
            setColor(Color.rgb(11, 4, 24))
            setStroke(dpToPx(1), Color.rgb(0, 240, 255))
            cornerRadius = dpToPxf(14f)
        }

        val inputContainer = LinearLayout(this).apply {
            visibility = View.GONE
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            background = inputBackground
            setPadding(dpToPx(10), dpToPx(4), dpToPx(6), dpToPx(4))
            gravity = Gravity.CENTER_VERTICAL
        }

        etUserInput = EditText(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                gravity = Gravity.CENTER_VERTICAL
            }
            hint = "Escribe un mensaje..."
            setHintTextColor(Color.parseColor("#9C89C8"))
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dpToPx(8), dpToPx(6), dpToPx(8), dpToPx(6))
            typeface = Typeface.MONOSPACE
            textSize = 16f
            isSingleLine = false
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            maxLines = 2
            filters = arrayOf(android.text.InputFilter.LengthFilter(1024))
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                    triggerSend()
                    true
                } else {
                    false
                }
            }
        }

        val sendButton = Button(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_VERTICAL
                setMargins(dpToPx(6), 0, 0, 0)
            }
            text = "▶"
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.MONOSPACE
            background = GradientDrawable().apply {
                setColor(Color.rgb(112, 16, 158))
                setStroke(dpToPx(1), Color.rgb(255, 42, 133))
                cornerRadius = dpToPxf(10f)
            }
            setPadding(dpToPx(14), dpToPx(10), dpToPx(14), dpToPx(10))
            setOnClickListener { triggerSend() }
        }

        messageBar = inputContainer
        inputContainer.addView(etUserInput)
        inputContainer.addView(sendButton)
        inputContainer.visibility = View.GONE
        tvLastMessages.visibility = View.GONE

        bottomWrapper.addView(tvLastMessages)
        bottomWrapper.addView(topControlsScroll)
        inputContainer.visibility = View.GONE
        bottomWrapper.addView(inputContainer)

        HardwareKeyboardHelper.setupHardwareKeyboard(
            editText = etUserInput,
            onEnterPressed = { triggerSend() },
            forceDisableSoftKeyboard = false
        )

        fallingDialogueView = FallingDialogueView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        obdHudView = CarplayObdHudView(this).apply {
            visibility = View.GONE
            setThemeDark(isHldDark)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        karaokeSizeSp = viewModel.state.get("karaoke_size")?.toFloatOrNull()?.coerceIn(13f, 48f) ?: 20f
        karaokeFont = viewModel.state.get("karaoke_font")?.trim().orEmpty().ifEmpty { "MONO" }
        karaokeColorHex = viewModel.state.get("karaoke_color")?.trim().orEmpty().ifEmpty { "#2DE2E6" }
        karaokeOffsetMs = viewModel.state.get("karaoke_offset_ms")?.toIntOrNull()?.coerceIn(-6000, 6000) ?: 0
        karaokePos = viewModel.state.get("karaoke_pos")?.trim().orEmpty().ifEmpty { "BOTTOM" }
        karaokeGlow = viewModel.state.get("karaoke_glow")?.let { it == "1" || it.equals("true", true) } ?: false
        karaokeExitFx = viewModel.state.get("karaoke_exit_fx")?.trim().orEmpty().ifEmpty { "NONE" }
        karaokePsychedelic = viewModel.state.get("karaoke_psychedelic")?.let { it == "1" || it.equals("true", true) } ?: false
        karaokeFreqAnim = viewModel.state.get("karaoke_freq_anim")?.let { it == "1" || it.equals("true", true) } ?: false
        lyricBanner = KaraokeSubtitleView(this).apply {
            visibility = View.GONE
            elevation = 64f * density
            setThemeDark(isHldDark)
            setStyle(karaokeSizeSp, karaokeFont, karaokeColorHex, karaokePos, karaokeGlow, karaokeExitFx, karaokePsychedelic, karaokeFreqAnim)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        specialFxView = CarplaySpecialFxView(this).apply {
            visibility = View.GONE
            elevation = 70f * density
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        rootLayout.addView(matrixView)
        rootLayout.addView(obdHudView)
        rootLayout.addView(dialogueBox)
        rootLayout.addView(fallingDialogueView)
        rootLayout.addView(bottomWrapper)
        // El cuerpo completo se acomoda arriba de los controles, no detrás.
        bottomWrapper.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            matrixView.bottomInset = if (v.visibility == View.VISIBLE) v.height else 0
        }
        rootLayout.addView(lyricBanner)
        rootLayout.addView(specialFxView)

        fun applyResponsiveGeometry(totalW: Int, totalH: Int) {
            if (totalW <= 0 || totalH <= 0) return
            val wDp = (totalW / density).toInt()
            val hDp = (totalH / density).toInt()
            val wide = totalW > totalH
            isWideLayout = wide

            val panelW = if (wide) {
                val fraction = if (wDp < 700) 0.42f else 0.36f
                val minW = dpToPx(if (wDp < 600) 200 else 230)
                val maxW = (totalW * 0.45f).toInt().coerceAtLeast(minW)
                (totalW * fraction).toInt().coerceIn(minW, maxW)
            } else {
                totalW
            }
            val panelWDp = (panelW / density).toInt()
            val panelHDp = if (wide) hDp else (hDp * if (hDp < 720) 0.56f else 0.52f).toInt()
            val avatarWDp = if (wide) (wDp - panelWDp) else wDp
            val avatarHDp = if (wide) hDp else (hDp - panelHDp)

            dashboard.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            if (wide) {
                if (dashboard.getChildAt(0) !== musicPanel) rootLayout.bringToFront()
                musicPanel.layoutParams = LinearLayout.LayoutParams(panelW, LinearLayout.LayoutParams.MATCH_PARENT)
                rootLayout.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
            } else {
                if (dashboard.getChildAt(0) !== rootLayout) musicPanel.bringToFront()
                val avatarWeight = if (hDp < 720) 0.44f else 0.48f
                rootLayout.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, avatarWeight)
                musicPanel.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f - avatarWeight)
            }

            // Responsive sizing inside the left/bottom music panel
            musicPanel.applyResponsiveLayout(panelWDp, panelHDp, wide)

            // Responsive sizing inside the right/top avatar & chat panel
            val compactAvatar = avatarHDp < 360 || avatarWDp < 420
            dialogueBox.setCompact(compactAvatar)

            val compactFooter = avatarWDp < 450
            val footerH = dpToPx(if (compactFooter) 36 else 44)
            val footerPad = dpToPx(if (compactFooter) 6 else 9)
            val footerText = if (compactFooter) 10.5f else 11.5f
            btnHome.text = if (compactFooter) "INICIO" else "INICIO ANDROID"
            footerButtons.forEach { btn ->
                btn.textSize = footerText
                btn.setPadding(footerPad, 0, footerPad, 0)
                (btn.layoutParams as? LinearLayout.LayoutParams)?.apply {
                    height = footerH
                    marginEnd = dpToPx(if (compactFooter) 4 else 6)
                }
            }
            ttsSwitch.textSize = footerText
            ttsSwitch.minHeight = footerH
            ttsSwitch.setPadding(dpToPx(if (compactFooter) 6 else 8), 0, dpToPx(if (compactFooter) 6 else 8), 0)

            // Scale user message card and bottom wrapper margins cleanly for small screens vs CarPlay
            tvLastMessages.textSize = if (compactAvatar) 13.5f else 16.5f
            tvLastMessages.setPadding(
                dpToPx(if (compactAvatar) 8 else 12),
                dpToPx(if (compactAvatar) 5 else 8),
                dpToPx(if (compactAvatar) 8 else 12),
                dpToPx(if (compactAvatar) 5 else 8)
            )
            (bottomWrapper.layoutParams as? FrameLayout.LayoutParams)?.setMargins(
                dpToPx(if (compactAvatar) 6 else 12),
                0,
                dpToPx(if (compactAvatar) 6 else 12),
                dpToPx(if (compactAvatar) 6 else 12)
            )

            // Scale Matrix ASCII glyph size proportionally so the avatar looks crisp on phones AND CarPlay
            val minAvatarPx = minOf(
                (avatarWDp * density),
                (avatarHDp * density)
            )
            val maxChar = if (limitedMemory) 36f else 32f
            val idealChar = (minAvatarPx / 14f).coerceIn(18f, maxChar)
            matrixView.setCharacterSizePx(idealChar)
        }

        if (isWideLayout) {
            dashboard.addView(musicPanel, LinearLayout.LayoutParams(initialPanelW, LinearLayout.LayoutParams.MATCH_PARENT))
            dashboard.addView(rootLayout, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        } else {
            dashboard.addView(rootLayout, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.45f))
            dashboard.addView(musicPanel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.55f))
        }
        applyResponsiveGeometry(screenW, screenH)

        var lastMeasuredW = screenW
        var lastMeasuredH = screenH
        dashboard.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            val width = right - left
            val height = bottom - top
            if (width <= 0 || height <= 0) return@addOnLayoutChangeListener
            if (width != lastMeasuredW || height != lastMeasuredH) {
                lastMeasuredW = width
                lastMeasuredH = height
                dashboard.post { applyResponsiveGeometry(width, height) }
            }
        }

        // Respect camera notches (displayCutout) on phones while staying 100% edge-to-edge on CarPlay!
        ViewCompat.setOnApplyWindowInsetsListener(dashboard) { _, insets ->
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            dashboard.setPadding(cutout.left, cutout.top, cutout.right, maxOf(cutout.bottom, ime))
            if (!isWideLayout) {
                musicPanel.visibility = if (insets.isVisible(WindowInsetsCompat.Type.ime())) View.GONE else View.VISIBLE
            } else {
                musicPanel.visibility = View.VISIBLE
            }
            insets
        }

        screenContainer.addView(
            dashboard,
            0,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        if (shouldHandleSharedIntent) receiveSharedMp3(intent)
    }

    private enum class MicVisualState { IDLE, PREPARING, READY_LISTENING, PROCESSING, BUSY }

    private fun styleMicButton(state: MicVisualState) {
        if (!::micButton.isInitialized) return
        val density = resources.displayMetrics.density
        val strokePx = (2 * density).toInt().coerceAtLeast(2)
        val (fillColor, strokeColor, label, desc) = when (state) {
            MicVisualState.IDLE -> Quad(Color.rgb(112, 16, 158), Color.rgb(0, 240, 255), "HABLAR", "Hablar con Alice")
            MicVisualState.PREPARING -> Quad(Color.rgb(92, 62, 10), Color.rgb(255, 184, 0), "PREPARANDO...", "Preparando micrófono")
            MicVisualState.READY_LISTENING -> Quad(Color.rgb(12, 86, 26), Color.rgb(57, 255, 20), "● HABLA AHORA", "Escuchando. Habla ahora")
            MicVisualState.PROCESSING -> Quad(Color.rgb(26, 62, 92), Color.rgb(0, 240, 255), "PROCESANDO...", "Procesando voz")
            MicVisualState.BUSY -> Quad(Color.rgb(55, 28, 72), Color.rgb(181, 55, 242), "ESPERA…", "Alice está procesando")
        }
        micButton.text = label
        micButton.contentDescription = desc
        micButton.background = GradientDrawable().apply {
            cornerRadius = 8f * density
            setColor(fillColor)
            setStroke(strokePx, strokeColor)
        }
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    private fun refreshArtwork(panel: Mp3Panel) {
        if (!isAppInForeground || !isBootComplete) return
        val music = viewModel.music
        val uri = music.currentUri
        val title = music.currentTitle
        if (uri == null || title == null) {
            clearTrackArtwork()
            return
        }
        if (carplayLink?.isLinkConnected() == true) {
            artworkTrack = uri
            artworkJob?.cancel()
            artworkJob = null
            return
        }
        if (uri == artworkTrack) return

        artworkTrack = uri
        artworkJob?.cancel()
        panel.clearArtwork()
        val needsGenre = music.currentGenre == "Sin género"
        artworkJob = lifecycleScope.launch {
            val artwork = try {
                var result: AlbumArtwork.Result? = null
                while (isAppInForeground && artworkTrack == uri && result == null) {
                    if (!isListening && !isAiBusy) {
                        result = AutomaticWork.tryRun(applicationContext) {
                            withContext(Dispatchers.IO) { albumArtwork.load(uri, title, needsGenre) }
                        }
                    }
                    if (result == null) delay(5_000L)
                }
                result
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (artworkTrack == uri && isAppInForeground) {
                panel.setArtwork(artwork?.cover)
                artwork?.genre?.let { music.applyFoundGenre(uri, it) }
                if (artwork?.cover == null && !hasOnlineConnection(this@Skull)) artworkTrack = null
            } else {
                artwork?.cover?.recycle()
            }
        }
    }

    private fun clearTrackArtwork() {
        artworkJob?.cancel()
        artworkJob = null
        artworkTrack = null
        if (::musicPanel.isInitialized) musicPanel.clearArtwork()
    }

    private fun finishBootSequence() {
        isBootComplete = true
        bootOverlay?.let { overlay ->
            screenContainer.removeView(overlay)
        }
        bootOverlay = null
        if (isAppInForeground && ::matrixView.isInitialized) {
            viewModel.music.resumeSavedPlayback()
            matrixView.setAnimationRunning(true)
            musicPanel.setPanelActive(true)
            refreshArtwork(musicPanel)
        }
        if (isTtsReady) {
            pendingStartupSpeech?.let { queued ->
                pendingStartupSpeech = null
                if (!isFinishing && !isDestroyed) {
                    speakGirlVoice(queued, releaseInputOnDone = false)
                }
            }
        }
        startBulletins()
        startTrackFacts()
        scheduleStartupGreeting()
        applyImmersiveFullscreen()
    }

    private fun configureLockscreenAndFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            keyguardManager.requestDismissKeyguard(this, null)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun applyImmersiveFullscreen() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveFullscreen()
    }

    private fun registerBackBlocker() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (exitUnlocked) {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                } else if (::musicPanel.isInitialized) {
                    showTempUnlockHint("[LOCK] SALIR: 3x HABLAR + 1x PLAY")
                }
            }
        })
    }

    // === SECRET EXIT SEQUENCE: 3x HABLAR + 1x PLAY ===
    private fun handleHablarClick() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastComboTapMs > comboTimeoutMs) {
            comboHablarCount = 0
        }
        lastComboTapMs = now
        comboHablarCount = (comboHablarCount + 1).coerceAtMost(3)

        when (comboHablarCount) {
            1 -> {
                if (!isAiBusy) {
                    if (isListening) stopListening() else checkPermissionAndStartListening()
                }
            }
            2 -> {
                stopListening()
                showTempUnlockHint("[SEQ 2/3] HABLAR...")
            }
            3 -> {
                stopListening()
                showTempUnlockHint("[SEQ 3/3] PULSA PLAY PARA SALIR")
            }
        }
    }

    private fun handlePlayClickForUnlock(): Boolean {
        val now = SystemClock.elapsedRealtime()
        val armed = comboHablarCount >= 3 && (now - lastComboTapMs) <= comboTimeoutMs
        comboHablarCount = 0
        lastComboTapMs = 0L
        uiHandler.removeCallbacks(clearHintRunnable)
        musicPanel.setUnlockHint(null)

        if (armed) {
            exitUnlocked = true
            announceBot("Secuencia aceptada, Lily. Saliendo de Mon.", unlockInputAfter = false)
            uiHandler.postDelayed({ performControlledExit() }, 650L)
            return true
        }
        return false
    }

    private fun showTempUnlockHint(hint: String) {
        if (!::musicPanel.isInitialized) return
        musicPanel.setUnlockHint(hint)
        uiHandler.removeCallbacks(clearHintRunnable)
        uiHandler.postDelayed(clearHintRunnable, comboTimeoutMs)
    }

    private fun performControlledExit() {
        stopListening()
        viewModel.music.pause()

        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val currentDefault = packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        val isMonDefaultHome = currentDefault?.activityInfo?.packageName == packageName

        if (isMonDefaultHome) {
            val otherHome = packageManager.queryIntentActivities(homeIntent, 0)
                .firstOrNull { it.activityInfo.packageName != packageName }
            if (otherHome != null) {
                val exitIntent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    component = ComponentName(otherHome.activityInfo.packageName, otherHome.activityInfo.name)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { startActivity(exitIntent) }
            } else {
                runCatching {
                    startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            finish()
        } else {
            moveTaskToBack(true)
            finish()
        }
    }

    private fun observeDriveSync() {
        lifecycleScope.launch {
            DriveSyncStatus.state.collect { state ->
                if (::musicPanel.isInitialized) musicPanel.renderSync(state)

                when (state.phase) {
                    DriveSyncStatus.Phase.SEARCHING -> {
                        announcedSearchRunId = state.runId
                    }
                    DriveSyncStatus.Phase.WAITING -> {
                        if (!announcedWaitingOnce && announcedSearchRunId == -1L) {
                            announcedWaitingOnce = true
                            tellDriveNews("Todavía no hay internet. En cuanto conecte busco rolas nuevas.")
                        }
                    }
                    DriveSyncStatus.Phase.COMPLETE -> {
                        if (state.runId > 0L && state.runId != announcedFinishRunId) {
                            announcedFinishRunId = state.runId
                            if (state.downloaded.isNotEmpty()) carplayLink?.sendDriveSynced(state.downloaded)
                            val msg = if (state.downloaded.isNotEmpty()) {
                                val count = state.downloaded.size
                                val sample = state.downloaded.take(2).joinToString(", ")
                                "Listo Lily, descargué $count ${if (count == 1) "rola nueva" else "rolas nuevas"}: $sample."
                            } else {
                                "Ya revisé Drive, Lily. No hay rolas nuevas que descargar, todo al día."
                            }
                            tellDriveNews(msg, state.downloaded.isNotEmpty())
                        }
                    }
                    DriveSyncStatus.Phase.ERROR -> {
                        if (state.runId > 0L && state.runId != announcedFinishRunId) {
                            announcedFinishRunId = state.runId
                            if (state.downloaded.isNotEmpty()) carplayLink?.sendDriveSynced(state.downloaded)
                            val msg = if (state.downloaded.isNotEmpty()) {
                                "Descargué ${state.downloaded.size} rolas, Lily, pero hubo errores en Drive. Revisa la barra de abajo."
                            } else {
                                "Lily, hubo un error al buscar rolas en Drive. Toca la barra de descarga para ver qué falló."
                            }
                            tellDriveNews(msg, state.downloaded.isNotEmpty())
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun scheduleStartupGreeting() {
        if (!isBootComplete || !isAppInForeground || greetedThisSession || greetingJob?.isActive == true) return
        greetingJob = lifecycleScope.launch {
            delay(7_000)
            if (!ttsSwitch.isChecked) return@launch
            val greeting = RoadChat.startupLine()
            val online = hasOnlineConnection(this@Skull)
            val weather = if (online && bulletin.city != null && canAnnounceBulletin()) {
                AutomaticWork.tryRun(applicationContext) { fetchBulletin { radioWeather() } }
            } else null
            repeat(6) {
                if (canAnnounceBulletin()) {
                    greetedThisSession = true
                    val music = viewModel.music
                    val intro = music.currentTitle?.takeIf { music.isActive }?.let { title ->
                        lastRadioTrack = music.currentUri
                        lastTrackIntroAt = SystemClock.elapsedRealtime()
                        "En la música, $title."
                    }
                    sayRadio(listOfNotNull(greeting, radioTime(), weather, intro).joinToString(" "))
                    return@launch
                }
                delay(3_000)
            }
        }
    }

    private fun radioTime(): String {
        val localTime = java.time.LocalTime.now()
        val spokenHour = (localTime.hour % 12).takeUnless { it == 0 } ?: 12
        val minute = if (localTime.minute == 0) "en punto" else "y " + localTime.minute
        val period = when (localTime.hour) {
            in 0..11 -> "de la mañana"
            in 12..18 -> "de la tarde"
            else -> "de la noche"
        }
        val prefix = if (spokenHour == 1) "Es la una" else "Son las $spokenHour"
        return "$prefix $minute $period."
    }

    private fun maybeIntroduceTrack(track: android.net.Uri, title: String) {
        if (!greetedThisSession || !canAnnounceBulletin() || track == lastRadioTrack) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastSpokenAt < 90_000L) return
        val previousIntro = lastTrackIntroAt
        if (previousIntro != null && now - previousIntro < 12 * 60_000L) return
        if (viewModel.music.currentPositionMs > 5_000) return
        lastRadioTrack = track
        lastTrackIntroAt = now
        sayRadio(listOf("Ahora suena $title.", "Vamos con $title.", "Seguimos con $title.").random())
    }

    private fun sayRadio(text: String) {
        MonLogger.d("AliceRadio", text)
        announceBot(text, unlockInputAfter = false)
    }

    private fun startTrackFacts() {
        if (!isBootComplete || !isAppInForeground || factJob?.isActive == true) return
        MonLogger.i("AliceDatos", "Primera comprobación automática en 20 segundos")
        factJob = lifecycleScope.launch {
            delay(20_000L)
            while (true) {
                val complete = canAnnounceBulletin() &&
                    AutomaticWork.tryRun(applicationContext) { announceTrackFactIfQuiet() } == true
                delay(if (complete) 12 * 60_000L else 30_000L)
            }
        }
    }

    private suspend fun announceTrackFactIfQuiet(): Boolean {
        val music = viewModel.music
        val track = music.currentUri
        val title = music.currentTitle
        val reason = when {
            !music.isActive -> "reproductor en pausa"
            track == null || title == null -> "sin pista seleccionada"
            !canAnnounceBulletin() -> "voz desactivada o Alice ocupada"
            SystemClock.elapsedRealtime() - lastSpokenAt < 45_000 -> "Alice habló hace menos de 45 segundos"
            automaticallyAnnounced.get(track) == true -> "ya se anunció un dato de esta pista"
            !hasInternetRoute(this) -> "sin conexión a Internet"
            else -> null
        }
        if (reason != null) {
            MonLogger.d("AliceDatos", "Consulta automática aplazada: $reason")
            return false
        }
        checkNotNull(track)
        checkNotNull(title)
        MonLogger.i("AliceDatos", "Consulta automática para «$title»")
        val fact = try {
            nextTrackFact(track, title)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            MonLogger.w("AliceDatos", "Consulta automática: ${error.javaClass.simpleName} ${error.message.orEmpty()}")
            null
        }
        if (fact == null) {
            MonLogger.i("AliceDatos", "Sin dato automático disponible para «$title»")
            return true
        }
        if (canAnnounceBulletin() && music.isActive && music.currentUri == track &&
            SystemClock.elapsedRealtime() - lastSpokenAt >= 45_000
        ) {
            automaticallyAnnounced.put(track, true)
            announceBot(fact, unlockInputAfter = false)
            return true
        }
        MonLogger.d("AliceDatos", "Anuncio aplazado: cambió la pista o el estado de voz")
        return false
    }

    private suspend fun requestTrackFact(): String {
        MonLogger.d("AliceDatos", "Consulta manual solicitada")
        val music = viewModel.music
        val track = music.currentUri ?: return "Primero selecciona una rola, Lily."
        val title = music.currentTitle ?: return "Primero selecciona una rola, Lily."
        dialogueBox.startDialogue(listOf("Buscando en la web información sobre «$title»…"))
        return try {
            nextTrackFact(track, title) ?: if (hasInternetRoute(this)) {
                "No encontré un dato confiable sobre «$title». Si el archivo tiene otro nombre, revisa el título y el artista."
            } else {
                "No encontré una conexión para buscar datos de «$title». Conecta el estéreo a Internet e inténtalo de nuevo."
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            MonLogger.w("AliceDatos", "Consulta manual: ${error.javaClass.simpleName} ${error.message.orEmpty()}")
            "Falló la búsqueda en Internet. Intenta de nuevo en un momento."
        }
    }

    private suspend fun nextTrackFact(track: android.net.Uri, title: String): String? {
        val facts = factsByTrack.get(track) ?: withContext(Dispatchers.IO) {
            albumArtwork.facts(track, title)
        }.also {
            if (it.isNotEmpty()) factsByTrack.put(track, it)
        }
        if (facts.isEmpty()) return null
        val position = (lastFactIndex.get(track) ?: 0) % facts.size
        lastFactIndex.put(track, position + 1)
        return facts[position].also { MonLogger.i("AliceDatos", "Dato encontrado: $it") }
    }

    private fun startBulletins() {
        if (!isBootComplete || !isAppInForeground || bulletinJob?.isActive == true) return
        bulletinJob = lifecycleScope.launch {
            while (true) {
                delay(17 * 60 * 1_000L)
                if (!canAnnounceBulletin() || SystemClock.elapsedRealtime() - lastSpokenAt < 90_000) continue
                val online = hasOnlineConnection(this@Skull)
                val choice = kotlin.random.Random.nextInt(3)
                val brief = when {
                    online && choice == 0 ->
                        AutomaticWork.tryRun(applicationContext) { fetchBulletin { headlines() } }
                    online && choice == 1 && bulletin.city != null ->
                        AutomaticWork.tryRun(applicationContext) { fetchBulletin { radioWeather() } }
                    else -> null
                }
                if (brief != null && canAnnounceBulletin() && SystemClock.elapsedRealtime() - lastSpokenAt >= 90_000) {
                    sayRadio(if (choice == 1) radioTime() + " " + brief else brief)
                }
            }
        }
    }

    private fun canAnnounceBulletin(): Boolean =
        isAppInForeground && !isListening && !isAiBusy && activeUtteranceId == null && ttsSwitch.isChecked

    private suspend fun fetchBulletin(query: RoadBulletin.() -> String?): String? =
        try {
            withContext(Dispatchers.IO) { bulletin.query() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            MonLogger.w(TAG, "No se pudo consultar el boletín: ${error.javaClass.simpleName}")
            null
        }

    private var driveCheckAsked = false

    /** Las revisiones automáticas no hablan: las rolas nuevas salen solo escritas. Con voz, si Lily pidió revisar. */
    private fun tellDriveNews(text: String, worthShowing: Boolean = false) {
        if (driveCheckAsked) {
            driveCheckAsked = false
            announceBot(text, unlockInputAfter = false)
        } else if (worthShowing && ::dialogueBox.isInitialized) dialogueBox.startDialogue(listOf(text))
    }

    private fun announceBot(text: String, unlockInputAfter: Boolean) {
        if (isFinishing || isDestroyed || !::dialogueBox.isInitialized) return
        if (isListening || isAiBusy) {
            dialogueBox.startDialogue(listOf(text))
            return
        }
        dialogueBox.startDialogue(listOf(text))
        speakGirlVoice(text, releaseInputOnDone = unlockInputAfter)
    }

    private fun initializeSpeechRecognizer() {
        releaseSpeechRecognizer()
        val online = hasOnlineConnection(this)
        val standard = if (online && SpeechRecognizer.isRecognitionAvailable(this)) {
            runCatching { SpeechRecognizer.createSpeechRecognizer(this) }.getOrNull()
        } else null
        val recognizer = standard ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(this)
        ) {
            runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(this) }.getOrNull()
        } else null
        speechRecognizer = recognizer?.apply {
            setRecognitionListener(object : RecognitionListener {
                private var latestPartial = ""
                override fun onReadyForSpeech(params: Bundle?) {
                    if (!isListening || speechRecognizer !== recognizer) return
                    onMicReadyForUser()
                }

                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    if (isListening && speechRecognizer === recognizer) styleMicButton(MicVisualState.PROCESSING)
                }

                override fun onError(error: Int) {
                    MonLogger.w("AliceVoz", "Error del reconocedor Android: código=$error")
                    if (!isListening || speechRecognizer !== recognizer) return
                    if (error != SpeechRecognizer.ERROR_NO_MATCH &&
                        error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT &&
                        error != SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
                    ) {
                        releaseSpeechRecognizer()
                        startOfflineVoice()
                        return
                    }
                    resetMicrophone()
                    if (error == SpeechRecognizer.ERROR_NO_MATCH && submitSpeech(emptyList(), latestPartial)) return
                    val message = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                            "No entendí. Toca Hablar e inténtalo de nuevo."
                        else -> "El reconocimiento de voz no está disponible en este momento."
                    }
                    dialogueBox.startDialogue(listOf(message))
                }

                override fun onResults(results: Bundle?) {
                    if (!isListening || speechRecognizer !== recognizer) return
                    resetMicrophone()
                    val candidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    submitSpeech(candidates, latestPartial)
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    if (!isListening || speechRecognizer !== recognizer) return
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull().orEmpty()
                    if (partial.isNotBlank() && ::dialogueBox.isInitialized) {
                        latestPartial = partial
                        dialogueBox.startDialogue(listOf("🎤 $partial"))
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
    }

    private fun onMicReadyForUser() {
        styleMicButton(MicVisualState.READY_LISTENING)
        if (::etUserInput.isInitialized) etUserInput.hint = "● Habla ahora..."
        if (::dialogueBox.isInitialized) {
            dialogueBox.startDialogue(listOf("● Te escucho, habla ahora..."))
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::etUserInput.isInitialized) {
            HardwareKeyboardHelper.setupHardwareKeyboard(
                editText = etUserInput,
                onEnterPressed = { triggerSend() },
                forceDisableSoftKeyboard = false
            )
        }
        applyImmersiveFullscreen()
    }

    private fun checkPermissionAndStartListening() {
        if (isAiBusy || !isAppInForeground) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startListening()
        } else {
            allowTemporaryExternalIntent = true
            requestPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun startListening() {
        if (isListening || isAiBusy || !isAppInForeground) return
        initializeSpeechRecognizer()
        val recognizer = speechRecognizer
        hideKeyboard()
        // Duck music first, pause Matrix CPU loop while mic is active, and stop TTS
        viewModel.music.setMicDucking(true)
        if (::matrixView.isInitialized) matrixView.setAnimationRunning(false)
        tts?.stop()
        finishUtterance(activeUtteranceId)

        isListening = true
        styleMicButton(MicVisualState.PREPARING)
        if (::dialogueBox.isInitialized) {
            dialogueBox.startDialogue(listOf("Abriendo micrófono..."))
        }

        if (recognizer == null) {
            startOfflineVoice()
            return
        }
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-MX")
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, !hasOnlineConnection(this@Skull))
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            }
            recognizer.startListening(intent)
        } catch (error: Exception) {
            MonLogger.e(TAG, "Error del reconocedor de Android, usando el motor local", error)
            releaseSpeechRecognizer()
            startOfflineVoice()
        }
    }

    private fun startOfflineVoice() {
        MonLogger.i("AliceVoz", "Iniciando reconocimiento local con Vosk")
        styleMicButton(MicVisualState.PREPARING)
        offlineSpeechJob?.cancel()
        offlineSpeechJob = lifecycleScope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    OfflineMonSpeech(applicationContext).listen(
                        // Keep Vosk model warm briefly (auto-unloads after 90s idle or onStop/low-RAM)
                        retainModel = true,
                        onReady = {
                            runOnUiThread {
                                if (isListening) onMicReadyForUser()
                            }
                        },
                        onPartial = { partial ->
                            runOnUiThread {
                                if (isListening && ::dialogueBox.isInitialized) {
                                    dialogueBox.startDialogue(listOf("🎤 $partial"))
                                }
                            }
                        }
                    )
                }
                resetMicrophone()
                if (!submitSpeech(listOf(text)) && isAppInForeground) {
                    dialogueBox.startDialogue(listOf("No entendí. Toca Hablar e inténtalo de nuevo."))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                resetMicrophone()
                dialogueBox.startDialogue(listOf(error.message ?: "No pude abrir el reconocimiento sin conexión."))
                MonLogger.e(TAG, "Error de reconocimiento local", error)
            } catch (error: LinkageError) {
                resetMicrophone()
                dialogueBox.startDialogue(listOf("El estéreo no pudo cargar el motor de voz local. Puedes escribir el comando."))
                MonLogger.e(TAG, "Motor de voz no compatible", error)
            }
        }
    }

    private fun submitSpeech(candidates: List<String>, partial: String = ""): Boolean {
        if (!isAppInForeground || isAiBusy) return false
        val first = candidates.firstOrNull().orEmpty()
        val text = if (awaitingDownloadTitle || weatherCommand.matches(first) || newsCommand.matches(first)) first
            else RoadChat.inferSpeech(candidates, partial)
        if (text.isBlank()) return false
        etUserInput.setText(text)
        triggerSend()
        return true
    }

    private fun stopListening() {
        offlineSpeechJob?.cancel()
        offlineSpeechJob = null
        if (isListening) resetMicrophone() else releaseSpeechRecognizer()
    }

    private fun releaseSpeechRecognizer() {
        val recognizer = speechRecognizer
        speechRecognizer = null
        runCatching { recognizer?.destroy() }
    }

    private fun resetMicrophone() {
        isListening = false
        releaseSpeechRecognizer()
        viewModel.music.setMicDucking(false)
        if (isAppInForeground && isBootComplete && ::matrixView.isInitialized) {
            matrixView.setAnimationRunning(true)
        }
        styleMicButton(if (isAiBusy) MicVisualState.BUSY else MicVisualState.IDLE)
        if (::etUserInput.isInitialized) {
            etUserInput.hint = "Escribe un mensaje..."
        }
    }

    // === FAST FEMALE SPANISH TTS CONFIGURATION ===
    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            MonLogger.e(TAG, "onInit TTS: Falló la inicialización con estado $status")
            runOnUiThread { if (::ttsSwitch.isInitialized) ttsSwitch.text = "VOZ NO DISP." }
            return
        }
        val engine = tts ?: return
        // Use USAGE_MEDIA (same audio channel as MP3 player) so CarPlay head units never route TTS to a muted assistant bus
        engine.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )

        var result = engine.setLanguage(Locale("es", "MX"))
        if (result < TextToSpeech.LANG_AVAILABLE) result = engine.setLanguage(Locale("es", "US"))
        if (result < TextToSpeech.LANG_AVAILABLE) result = engine.setLanguage(Locale("es"))

        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            MonLogger.e(TAG, "onInit TTS: Idioma español no soportado o datos faltantes")
            runOnUiThread { if (::ttsSwitch.isInitialized) ttsSwitch.text = "SIN VOZ ES" }
            return
        }

        // Scan & sort installed TTS voices OFF the main thread so startup never stutters!
        lifecycleScope.launch(Dispatchers.Default) {
            viewModel.state.load()
            val allSpanish = querySpanishVoices(engine)
            val savedName = viewModel.state.get("selected_voice")
            val chosen = allSpanish.firstOrNull { it.name == savedName && isVoiceInstalled(it) }
                ?: pickBestFemaleSpanishVoice(allSpanish)

            withContext(Dispatchers.Main) {
                cachedSpanishVoices = allSpanish
                val explicitFemale = chosen != null && isIdentifiedFemale(chosen)
                var voiceApplied = false
                if (chosen != null) {
                    voiceApplied = runCatching { engine.setVoice(chosen) == TextToSpeech.SUCCESS }.getOrDefault(false)
                    MonLogger.i(TAG, "TTS voz seleccionada: ${chosen.name} (aplicada=$voiceApplied, local=${!chosen.isNetworkConnectionRequired}, female=$explicitFemale)")
                }
                if (!voiceApplied) {
                    // Fallback cleanly to default Spanish language voice if setVoice rejected the voice
                    var langRes = engine.setLanguage(Locale("es", "MX"))
                    if (langRes < TextToSpeech.LANG_AVAILABLE) langRes = engine.setLanguage(Locale("es"))
                    MonLogger.i(TAG, "TTS usando idioma por defecto (res=$langRes)")
                }
                engine.setPitch(if (explicitFemale && voiceApplied) 1.04f else 1.16f)
                engine.setSpeechRate(0.98f)

                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        MonLogger.d("AliceVoz", "TTS onStart: $utteranceId")
                    }
                    override fun onDone(utteranceId: String?) = runOnUiThread { finishUtterance(utteranceId) }
                    override fun onStop(utteranceId: String?, interrupted: Boolean) =
                        runOnUiThread { finishUtterance(utteranceId) }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        MonLogger.e("AliceVoz", "TTS onError: $utteranceId")
                        runOnUiThread { handleTtsError(utteranceId) }
                    }
                    override fun onError(utteranceId: String?, errorCode: Int) {
                        MonLogger.e("AliceVoz", "TTS onError: $utteranceId code=$errorCode")
                        runOnUiThread { handleTtsError(utteranceId) }
                    }
                })

                isTtsReady = true

                if (::ttsSwitch.isInitialized) {
                    pendingStartupSpeech?.let { queued ->
                        pendingStartupSpeech = null
                        if (!isFinishing && !isDestroyed) {
                            speakGirlVoice(queued, releaseInputOnDone = false)
                        }
                    }
                }
            }
        }
    }

    private var lastSpokenText: String? = null
    private var retriedTtsOnce = false

    private fun handleTtsError(utteranceId: String?) {
        val textToRetry = lastSpokenText
        if (utteranceId != null && utteranceId == activeUtteranceId && !retriedTtsOnce && !textToRetry.isNullOrBlank()) {
            retriedTtsOnce = true
            val engine = tts
            if (engine != null) {
                MonLogger.w("AliceVoz", "Reintentando TTS con idioma base es-MX tras error")
                var res = engine.setLanguage(Locale("es", "MX"))
                if (res < TextToSpeech.LANG_AVAILABLE) res = engine.setLanguage(Locale("es"))
                val retryId = "mon-${++utteranceCounter}"
                activeUtteranceId = retryId
                val params = Bundle().apply {
                    putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, viewModel.music.voiceVolumeGain)
                }
                if (engine.speak(textToRetry, TextToSpeech.QUEUE_FLUSH, params, retryId) == TextToSpeech.SUCCESS) {
                    return
                }
            }
        }
        finishUtterance(utteranceId)
    }

    private fun isVoiceInstalled(voice: Voice): Boolean {
        val features = runCatching { voice.features }.getOrNull().orEmpty()
        return features.none {
            it.equals(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED, ignoreCase = true) ||
                it.contains("notInstalled", ignoreCase = true)
        }
    }

    private fun querySpanishVoices(engine: TextToSpeech): List<Voice> =
        runCatching { engine.voices }.getOrNull().orEmpty()
            .filter { it.locale?.language.equals("es", ignoreCase = true) && isVoiceInstalled(it) }
            .sortedWith(
                compareBy<Voice> { it.isNetworkConnectionRequired } // Local installed voices FIRST!
                    .thenByDescending { isIdentifiedFemale(it) }
                    .thenBy { isIdentifiedMale(it) }
                    .thenByDescending { it.locale.country.equals("MX", ignoreCase = true) }
                    .thenByDescending { it.locale.country.equals("US", ignoreCase = true) }
                    .thenByDescending { it.quality }
                    .thenBy { it.name }
            )

    private fun isIdentifiedFemale(voice: Voice): Boolean {
        val signature = (voice.name + " " + voice.features.orEmpty().joinToString(" "))
            .lowercase(Locale.ROOT)
        return femaleVoicePattern.containsMatchIn(signature) && !maleVoicePattern.containsMatchIn(signature)
    }

    private fun isIdentifiedMale(voice: Voice): Boolean {
        val signature = (voice.name + " " + voice.features.orEmpty().joinToString(" "))
            .lowercase(Locale.ROOT)
        return maleVoicePattern.containsMatchIn(signature)
    }

    private fun pickBestFemaleSpanishVoice(voices: List<Voice>): Voice? {
        // 1. Local explicitly-female Spanish voice (fastest + clearest female voice)
        voices.firstOrNull { !it.isNetworkConnectionRequired && isIdentifiedFemale(it) }?.let { return it }
        // 2. Local non-male Spanish voice
        voices.firstOrNull { !it.isNetworkConnectionRequired && !isIdentifiedMale(it) }?.let { return it }
        // 3. Online female Spanish voice only if online and no local female exists
        if (hasOnlineConnection(this)) {
            voices.firstOrNull { isIdentifiedFemale(it) }?.let { return it }
        }
        // 4. Any local Spanish voice
        return voices.firstOrNull { !it.isNetworkConnectionRequired } ?: voices.firstOrNull()
    }

    private fun showVoicePicker() {
        val engine = tts
        val options = if (cachedSpanishVoices.isNotEmpty()) {
            cachedSpanishVoices
        } else if (engine != null) {
            querySpanishVoices(engine).also { cachedSpanishVoices = it }
        } else {
            emptyList()
        }

        if (options.isEmpty() || engine == null) {
            CyberDialogs.showMessageDialog(
                context = this,
                title = "VOZ DE ALICE",
                message = "El motor de voz del estéreo todavía no tiene voces en español. Abre los ajustes de voz de Android para agregarlas.",
                accent = Color.rgb(0, 240, 255),
                actions = listOf(
                    CyberDialogs.Action("CERRAR", Color.rgb(181, 55, 242)),
                    CyberDialogs.Action("AJUSTES DE VOZ", Color.rgb(0, 240, 255)) { openVoiceSettings() }
                )
            )
            return
        }

        val original = engine.voice
        var selected = options.indexOfFirst { it.name == original?.name }.coerceAtLeast(0)
        var saved = false

        val cyberOptions = options.map { voice ->
            val locality = voice.locale.getDisplayName(Locale("es"))
            val gender = when {
                isIdentifiedFemale(voice) -> " · Femenina"
                isIdentifiedMale(voice) -> " · Masculina"
                else -> ""
            }
            val speedTag = if (voice.isNetworkConnectionRequired) " · En línea (lenta)" else " · Local (rápida)"
            CyberDialogs.Option(
                title = "$locality$gender$speedTag",
                subtitle = voice.name
            )
        }

        CyberDialogs.showChoiceDialog(
            context = this,
            title = "SELECCIONAR VOZ DE ALICE",
            options = cyberOptions,
            initialSelected = selected,
            accent = Color.rgb(0, 240, 255),
            onSelectionChanged = { position -> selected = position },
            actions = listOf(
                CyberDialogs.Action("CANCELAR", Color.rgb(181, 55, 242)),
                CyberDialogs.Action("PROBAR", Color.rgb(0, 240, 255), dismissOnClick = false) {
                    val v = options[selected]
                    if (engine.setVoice(v) == TextToSpeech.SUCCESS) {
                        engine.setPitch(1.0f)
                        if (!ttsSwitch.isChecked) ttsSwitch.isChecked = true
                        speakGirlVoice("Hola Lily, soy Alice, tu copiloto.", releaseInputOnDone = false)
                    }
                },
                CyberDialogs.Action("USAR VOZ", Color.rgb(255, 42, 133), dismissOnClick = false) { dialog ->
                    val v = options[selected]
                    if (engine.setVoice(v) == TextToSpeech.SUCCESS) {
                        engine.setPitch(1.0f)
                        viewModel.state.put("selected_voice", v.name)
                        saved = true
                        if (!ttsSwitch.isChecked) ttsSwitch.isChecked = true
                        dialog.dismiss()
                    } else {
                        android.widget.Toast.makeText(this, "Esa voz no está disponible.", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            ),
            onDismiss = {
                if (!saved && original != null) {
                    engine.stop()
                    finishUtterance(activeUtteranceId)
                    engine.setVoice(original)
                }
            }
        )
    }

    private fun openVoiceSettings() {
        allowTemporaryExternalIntent = true
        runCatching { startActivity(Intent("com.android.settings.TTS_SETTINGS")) }.onFailure {
            runCatching { startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)) }.onFailure {
                runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            }
        }
    }

    private fun speakGirlVoice(text: String, releaseInputOnDone: Boolean) {
        if (::dialogueBox.isInitialized) dialogueBox.stopModemSoundLoop()
        if (releaseInputOnDone) {
            runOnUiThread {
                isAiBusy = false
                setInputState(true)
            }
        }
    }

    private val avatarFallbackRunnable = Runnable {
        if (carplayLink?.isLinkConnected() != true && ::matrixView.isInitialized && matrixView.alpha < 0.5f) {
            matrixView.alpha = 1f
            matrixView.replayMaterialize()
            if (::dialogueBox.isInitialized) {
                dialogueBox.startDialogue(listOf("Pasaron 15 minutos sin enlace con tu celular... ¡ni modo, ya aparecí directo en el CarPlay!"))
            }
        }
    }

    private fun startCarplayLink(music: LocalMp3Player) {
        carplayLink?.stop()
        uiHandler.removeCallbacks(avatarFallbackRunnable)
        uiHandler.postDelayed(avatarFallbackRunnable, 15 * 60_000L)
        val appVer = runCatching { packageManager.getPackageInfo(packageName, 0).versionName ?: "2.12.0" }
            .getOrDefault("2.12.0")
        val link = CarplayLinkClient(
            context = applicationContext,
            state = viewModel.state,
            music = music,
            onStatusChange = { isConn, label ->
                isCarplayLinked = isConn
                if (isConn) {
                    uiHandler.removeCallbacks(avatarFallbackRunnable)
                    if (!isAvatarHiddenOnCarplay) {
                        aloneSinceMs = 0L
                        soloFxCount = 0
                        viewModel.state.put("carplay_alone_since_ms", "0")
                    }
                } else {
                    if (aloneSinceMs == 0L) {
                        aloneSinceMs = System.currentTimeMillis()
                        viewModel.state.put("carplay_alone_since_ms", aloneSinceMs.toString())
                    }
                    if (::obdHudView.isInitialized) obdHudView.visibility = View.GONE
                    if (::lyricBanner.isInitialized) lyricBanner.visibility = View.GONE
                }
                if (::musicPanel.isInitialized) {
                    musicPanel.setVisualizerRemoteOff(isConn)
                }
                if (::linkStatusPill.isInitialized) {
                    linkStatusPill.text = "● $label · v$appVer"
                    val accent = if (isConn) {
                        Color.parseColor(if (isHldDark) "#39E5B6" else "#0A9C6D")
                    } else {
                        Color.parseColor(if (isHldDark) "#FF2A6D" else "#E01E63")
                    }
                    linkStatusPill.setTextColor(accent)
                }
            },
            onRemoteSpeech = { active, spokenText ->
                if (::matrixView.isInitialized) {
                    matrixView.setTalking(active)
                    matrixView.setModemSoundActive(active)
                }
                if (active && !spokenText.isNullOrBlank() && ::dialogueBox.isInitialized) {
                    dialogueBox.startDialogue(listOf(spokenText))
                }
            },
            onThemeSync = { dark -> showPalette(MonPalette.of(dark), 0L) },
            onRemoteArtwork = { bmp ->
                if (::musicPanel.isInitialized) {
                    musicPanel.setArtwork(bmp)
                }
                if (::asciiBackdrop.isInitialized) {
                    asciiBackdrop.setAlbumCover(bmp)
                }
            },
            onRemoteFrames = { frames ->
                if (::asciiBackdrop.isInitialized) asciiBackdrop.setAlbumGallery(frames)
            },
            onAvatarVisible = { visible ->
                isAvatarHiddenOnCarplay = !visible
                if (::matrixView.isInitialized) {
                    if (!visible) {
                        if (aloneSinceMs == 0L) {
                            aloneSinceMs = System.currentTimeMillis()
                            viewModel.state.put("carplay_alone_since_ms", aloneSinceMs.toString())
                        }
                        val byePhrases = arrayOf(
                            "Me paso al Galaxy Ultra un rato, ahorita regreso...",
                            "Ahí vengo, voy a invadir tu celular un momento.",
                            "Dejo el estéreo solo un ratito, me voy al escáner."
                        )
                        if (::dialogueBox.isInitialized) {
                            dialogueBox.startDialogue(listOf(byePhrases[(System.currentTimeMillis() % byePhrases.size).toInt()]))
                        }
                        matrixView.playDematerialize {
                            matrixView.alpha = 1f
                            matrixView.setAvatarBodyHidden(true)
                            if (::obdHudView.isInitialized && isCarplayLinked) {
                                obdHudView.visibility = View.VISIBLE
                            }
                        }
                    } else {
                        aloneSinceMs = 0L
                        soloFxCount = 0
                        viewModel.state.put("carplay_alone_since_ms", "0")
                        if (::obdHudView.isInitialized) obdHudView.visibility = View.GONE
                        matrixView.alpha = 1f
                        matrixView.setAvatarBodyHidden(false)
                        matrixView.replayMaterialize()
                        val backPhrases = arrayOf(
                            "¡Ya regresé al CarPlay! ¿Qué rola sigue?",
                            "De vuelta en el estéreo. ¡Todo al cien!",
                            "Aquí estoy otra vez en cabina, ¿qué ponemos?"
                        )
                        if (::dialogueBox.isInitialized) {
                            dialogueBox.startDialogue(listOf(backPhrases[(System.currentTimeMillis() % backPhrases.size).toInt()]))
                        }
                    }
                }
            },
            onBands = { b, m, h ->
                if (::matrixView.isInitialized) matrixView.updateAudioEnergy((b + m + h) / 3f)
                if (::lyricBanner.isInitialized) lyricBanner.setAudioBands(b, m, h)
            },
            onPalette = { p, ms -> showPalette(p, ms) },
            onLoad = { level ->
                viewModel.state.put("load_level", level)
                applyLoad(level)
            },
            onClock = { why ->
                viewModel.state.put("clock_note", why.orEmpty())
                if (::musicPanel.isInitialized) musicPanel.setClockNote(why)
            },
            onAllowedDances = { allowed ->
                if (::matrixView.isInitialized) {
                    matrixView.setAllowedDances(allowed)
                }
            },
            onRemoteMischief = { effect, text ->
                triggerCarplayMischief(effect, text)
            },
            onObdAura = { rpm, speed, coolant, batt, ecu ->
                if (::matrixView.isInitialized) {
                    matrixView.setObdAura(rpm, speed, coolant)
                }
                if (::obdHudView.isInitialized) {
                    obdHudView.setTelemetry(rpm, speed, coolant, batt, ecu)
                    if (isAvatarHiddenOnCarplay && isCarplayLinked && obdHudView.visibility != View.VISIBLE) {
                        obdHudView.visibility = View.VISIBLE
                    }
                }
            },
            onLyricLine = { cur, nxt ->
                if (::lyricBanner.isInitialized && activeCarplayLyrics.isEmpty()) {
                    if (!lyricsEnabled || cur.isBlank()) {
                        lyricBanner.visibility = View.GONE
                    } else {
                        lyricBanner.visibility = View.VISIBLE
                        lyricBanner.setLines(cur, nxt, 0.55f)
                    }
                }
            },
            onKaraokeStyle = { sz, ft, clr, offMs, pos, glow, exitFx, psy, freqAnim ->
                karaokeSizeSp = sz.coerceIn(13f, 48f)
                karaokeFont = ft
                karaokeColorHex = clr
                karaokeOffsetMs = offMs.coerceIn(-6000, 6000)
                karaokePos = pos
                karaokeGlow = glow
                karaokeExitFx = exitFx
                karaokePsychedelic = psy
                karaokeFreqAnim = freqAnim
                viewModel.state.put("karaoke_size", karaokeSizeSp.toInt().toString())
                viewModel.state.put("karaoke_font", karaokeFont)
                viewModel.state.put("karaoke_color", karaokeColorHex)
                viewModel.state.put("karaoke_offset_ms", karaokeOffsetMs.toString())
                viewModel.state.put("karaoke_pos", karaokePos)
                viewModel.state.put("karaoke_glow", if (karaokeGlow) "1" else "0")
                viewModel.state.put("karaoke_exit_fx", karaokeExitFx)
                viewModel.state.put("karaoke_psychedelic", if (karaokePsychedelic) "1" else "0")
                viewModel.state.put("karaoke_freq_anim", if (karaokeFreqAnim) "1" else "0")
                if (::lyricBanner.isInitialized) {
                    lyricBanner.setStyle(karaokeSizeSp, karaokeFont, karaokeColorHex, karaokePos, karaokeGlow, karaokeExitFx, karaokePsychedelic, karaokeFreqAnim)
                }
            },
            onEmojiFx = { pat, em ->
                if (::emojiOverlay.isInitialized) {
                    emojiOverlay.bringToFront()
                    emojiOverlay.launch(pat, em)
                }
            },
            onLyricsSave = { title, lrcText ->
                lyricsDb.saveLyrics(title, lrcText, "SCANNER")
                val curTitle = viewModel.music.currentTitle
                if (curTitle != null && curTitle.equals(title, ignoreCase = true)) {
                    activeCarplayLyrics = lyricsDb.parseLrc(lrcText)
                }
            },
            onLyricsShowToggle = { show ->
                lyricsEnabled = show
                viewModel.state.put("lyrics_enabled", show.toString())
                if (!show && ::lyricBanner.isInitialized) lyricBanner.visibility = View.GONE
            },
            onWeatherMode = { rain, night ->
                if (::asciiBackdrop.isInitialized) {
                    asciiBackdrop.setWeatherMode(rain, night)
                }
            },
            onPingPongText = { txt ->
                if (::fallingDialogueView.isInitialized) {
                    fallingDialogueView.setDarkMode(isHldDark)
                    fallingDialogueView.bringToFront()
                    fallingDialogueView.showPingPongFromScanner("ping-pong <- cel", txt)
                }
            },
            onNoteFly = {
                if (::matrixView.isInitialized) {
                    matrixView.animate().translationX(24f).setDuration(130L).withEndAction {
                        matrixView.animate().translationX(0f).setDuration(220L).start()
                    }.start()
                }
            },
            onGiantMetric = { type, value, sub ->
                if (::specialFxView.isInitialized) {
                    specialFxView.showGiantMetric(type, value, sub)
                }
            },
            onMatrixBreach = { payload ->
                if (::specialFxView.isInitialized) {
                    val lines = payload.split(";").map { it.trim() }.filter { it.isNotEmpty() }
                    specialFxView.startMatrixBreach(lines)
                }
            },
            onTurboVisual = { on ->
                if (::matrixView.isInitialized) {
                    matrixView.setDragonBallAura(on, if (on) 2 else 0)
                    if (on) {
                        matrixView.launchAsciiShape("TURBO", throwOut = false, durationMs = 9_000L)
                    }
                }
            },
            onKaraokeSabotage = { txt ->
                karaokeSabotageText = txt
                karaokeSabotageUntilMs = android.os.SystemClock.uptimeMillis() + 4500L
                if (::lyricBanner.isInitialized) {
                    lyricBanner.visibility = View.VISIBLE
                    lyricBanner.bringToFront()
                    lyricBanner.setLines(txt, "😈 Alice saboteando...", 0.72f)
                }
            },
            onCloneAvatar = { count ->
                if (::matrixView.isInitialized) {
                    matrixView.spawnClones(count)
                }
            },
            onCloneGuess = { count ->
                if (::matrixView.isInitialized) {
                    matrixView.replayMaterialize()
                    matrixView.spawnClones(count, 9_500L)
                }
                if (::fallingDialogueView.isInitialized) {
                    fallingDialogueView.setDarkMode(isHldDark)
                    fallingDialogueView.bringToFront()
                    fallingDialogueView.showPingPongFromScanner("clones", "¡Adivina quién de todas soy la verdadera, Lily!")
                }
            },
            onDbzAura = { on, lvl ->
                if (::matrixView.isInitialized) {
                    matrixView.setDragonBallAura(on, lvl)
                }
            },
            onAvatarHexColor = { hex ->
                viewModel.state.put("custom_avatar_hex", hex)
                if (::matrixView.isInitialized) {
                    matrixView.setCustomHexColor(hex)
                }
            },
            onAvatarColorIdx = { idx ->
                asciiColorIdx = idx.coerceIn(0, 4)
                viewModel.state.put("custom_avatar_hex", "")
                viewModel.state.put("ascii_color_idx", asciiColorIdx.toString())
                applyAvatarPalette()
            },
            onAvatarDensity = { dens ->
                if (::matrixView.isInitialized) {
                    matrixView.setAsciiDensity(dens.coerceIn(1, 10))
                }
            },
            onAsciiCharset = { cs ->
                viewModel.state.put("ascii_charset", cs)
                if (::matrixView.isInitialized) matrixView.setAsciiSymbolPreset(cs)
                if (::asciiBackdrop.isInitialized) asciiBackdrop.setAsciiSymbolPreset(cs)
            },
            onAsciiShape = { _, throwOut, grid ->
                if (::matrixView.isInitialized) {
                    matrixView.launchAsciiShape(grid, throwOut)
                }
            },
            onUiColorShift = { hex, durMs ->
                applyTemporaryHldColorShift(hex, durMs)
            },
            onDriveFetch = { title -> fetchForAlice(title) },
            onSongOffer = { offer -> receiveFromAlice(offer) },
            soloStatusProvider = {
                val now = System.currentTimeMillis()
                val sec = if (aloneSinceMs > 0L) ((now - aloneSinceMs) / 1000L).coerceAtLeast(0L) else 0L
                val hid = if (isAvatarHiddenOnCarplay) "1" else "0"
                val desc = lastSoloFxDesc.replace("|", " ")
                "$sec|$hid|$desc"
            }
        )
        aloneSinceMs = viewModel.state.get("carplay_alone_since_ms")?.toLongOrNull() ?: System.currentTimeMillis()
        if (aloneSinceMs == 0L) aloneSinceMs = System.currentTimeMillis()
        uiHandler.removeCallbacks(soloFxRunnable)
        uiHandler.postDelayed(soloFxRunnable, 12_000L)
        uiHandler.removeCallbacks(localLyricTicker)
        uiHandler.postDelayed(localLyricTicker, 1_000L)
        carplayLink = link
        link.setLogsEnabled(MonLogger.ENABLED)
        val prevOnChange = music.onChange
        music.onChange = {
            prevOnChange?.invoke()
            if (::matrixView.isInitialized) {
                matrixView.setMusicDance(music.isActive, music.currentGenre)
            }
            if (::asciiBackdrop.isInitialized) {
                asciiBackdrop.setMusicState(music.isActive, music.currentTitle ?: "")
            }
            link.sendTracksSnapshot()
            link.sendStateSnapshot()
        }
        link.start()
    }

    private var uiColorRestoreRunnable: Runnable? = null

    private fun applyTemporaryHldColorShift(hex: String, durationMs: Long) {
        val accent = runCatching {
            Color.parseColor(if (hex.startsWith("#")) hex else "#$hex")
        }.getOrNull() ?: return
        val baseBg = palette.bg
        val cardBase = palette.card
        val blendedBg = Color.rgb(
            ((Color.red(baseBg) * 4 + Color.red(accent)) / 5),
            ((Color.green(baseBg) * 4 + Color.green(accent)) / 5),
            ((Color.blue(baseBg) * 4 + Color.blue(accent)) / 5)
        )
        if (::screenContainer.isInitialized) screenContainer.setBackgroundColor(blendedBg)
        val d = resources.displayMetrics.density
        for (b in topBarButtons) {
            b.background = GradientDrawable().apply {
                setColor(cardBase)
                setStroke((2f * d).toInt().coerceAtLeast(2), accent)
                cornerRadius = 0f
            }
            b.setTextColor(accent)
        }
        if (::linkStatusPill.isInitialized) {
            linkStatusPill.background = GradientDrawable().apply {
                setColor(cardBase)
                setStroke((2f * d).toInt().coerceAtLeast(2), accent)
                cornerRadius = 0f
            }
            linkStatusPill.setTextColor(accent)
        }
        if (::musicPanel.isInitialized) {
            musicPanel.background = GradientDrawable().apply {
                setColor(Color.argb(180, Color.red(cardBase), Color.green(cardBase), Color.blue(cardBase)))
                setStroke((2f * d).toInt().coerceAtLeast(2), accent)
                cornerRadius = 0f
            }
        }
        uiColorRestoreRunnable?.let { uiHandler.removeCallbacks(it) }
        val r = Runnable {
            if (::dashboard.isInitialized) {
                val rf = dashboard.getChildAt(if (isWideLayout) 1 else 0) as? FrameLayout
                if (rf != null) applyHldTheme(rf)
            }
            if (::musicPanel.isInitialized) musicPanel.background = null
        }
        uiColorRestoreRunnable = r
        uiHandler.postDelayed(r, durationMs.coerceIn(1000L, 120_000L))
    }

    private fun applyHldTheme(rootLayout: FrameLayout) {
        paintPalette(palette)
        if (::obdHudView.isInitialized) obdHudView.setThemeDark(isHldDark)
        if (::lyricBanner.isInitialized) lyricBanner.setThemeDark(isHldDark)
        if (::fallingDialogueView.isInitialized) fallingDialogueView.setDarkMode(isHldDark)
        if (::dashboard.isInitialized) dashboard.setBackgroundColor(Color.TRANSPARENT)
        rootLayout.setBackgroundColor(Color.TRANSPARENT)
        if (::matrixView.isInitialized) {
            applyAvatarPalette()
            matrixView.setAsciiDensity(asciiDensity)
            val savedCs = viewModel.state.get("ascii_charset")?.trim().orEmpty()
            if (savedCs.isNotEmpty()) matrixView.setAsciiSymbolPreset(savedCs)
            val zoomVals = floatArrayOf(0f, 1.0f, 1.45f, 1.85f, 2.25f)
            matrixView.setZoomLevel(zoomVals[asciiZoomIdx])
        }
        if (::btnHldTheme.isInitialized) {
            btnHldTheme.text = if (isHldDark) "☀ LIGHT" else "☾ DARK"
        }
    }

    /** Solo colores: es lo que se repite en cada paso cuando una paleta se va volviendo otra. */
    private fun paintPalette(p: MonPalette) {
        if (::screenContainer.isInitialized) screenContainer.setBackgroundColor(p.bg)
        if (::asciiBackdrop.isInitialized) asciiBackdrop.setPalette(p)
        if (::matrixView.isInitialized) {
            matrixView.baseColor = p.avatar
            applyAvatarPalette()
        }
        if (::musicPanel.isInitialized) musicPanel.setPalette(p)
        val stroke = resources.displayMetrics.density.toInt().coerceAtLeast(1)
        fun box() = GradientDrawable().apply {
            setColor(p.card)
            setStroke(stroke, p.border)
        }
        for (b in topBarButtons) {
            b.background = box()
            b.setTextColor(p.text)
        }
        if (::linkStatusPill.isInitialized) {
            linkStatusPill.background = box()
            linkStatusPill.setTextColor(p.text)
        }
    }

    /** Pasa a [next] poco a poco en [ms]; con el estéreo en modo ligero cambia de una vez. */
    private fun showPalette(next: MonPalette, ms: Long) {
        paletteFade?.cancel()
        paletteFade = null
        val from = palette
        palette = next
        isHldDark = next.dark
        viewModel.state.put("hld_dark", isHldDark.toString())
        viewModel.state.put("palette", next.encode())
        fun settle() {
            if (!::dashboard.isInitialized) return
            (dashboard.getChildAt(if (isWideLayout) 1 else 0) as? FrameLayout)?.let { applyHldTheme(it) }
        }
        if (ms < 200L || isLight || from == next) {
            settle()
            return
        }
        var shown = -1
        paletteFade = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms.coerceAtMost(6_000L)
            addUpdateListener {
                val step = (it.animatedFraction * 14).toInt()
                if (step == shown) return@addUpdateListener
                shown = step
                if (step < 14) paintPalette(MonPalette.mix(from, next, step / 14f)) else settle()
            }
            start()
        }
    }

    /** Cuánto dibuja el estéreo. Lo decide Alice con la memoria libre que Mon le va avisando. */
    private fun applyLoad(level: String) {
        isLight = level == "LOW"
        if (::matrixView.isInitialized) {
            matrixView.light = isLight
            matrixView.frameIntervalMillis = when (level) {
                "LOW" -> 110L
                "MID" -> 85L
                else -> if (limitedMemory) 75L else 55L
            }
        }
        if (::asciiBackdrop.isInitialized) asciiBackdrop.frameMs = when (level) {
            "LOW" -> 160L
            "MID" -> 100L
            else -> 66L
        }
        if (::emojiOverlay.isInitialized) emojiOverlay.share = when (level) {
            "LOW" -> 0.35f
            "MID" -> 0.7f
            else -> 1f
        }
    }

    private fun applyAvatarPalette() {
        if (!::matrixView.isInitialized) return
        val savedHex = viewModel.state.get("custom_avatar_hex")?.trim().orEmpty()
        if (savedHex.isNotEmpty()) {
            runCatching {
                matrixView.setCustomHexColor(savedHex)
                return
            }
        }
        when (asciiColorIdx) {
            1 -> matrixView.setCustomPalette(if (isHldDark) "#00FF41" else "#007F24", if (isHldDark) "#008F11" else "#00A82D", isHldDark)
            2 -> matrixView.setCustomPalette(if (isHldDark) "#FF2A6D" else "#B80D48", if (isHldDark) "#8A2BE2" else "#9333EA", isHldDark)
            3 -> matrixView.setCustomPalette(if (isHldDark) "#2DE2E6" else "#007B8A", if (isHldDark) "#0575E6" else "#0097A7", isHldDark)
            4 -> matrixView.setCustomPalette(if (isHldDark) "#FFB000" else "#A66300", if (isHldDark) "#9E6A03" else "#C98A00", isHldDark)
            else -> matrixView.setCustomPalette(null, null, isHldDark)
        }
    }

    private fun showKaraokeOptionsDialog() {
        val d = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * d).toInt(), (12 * d).toInt(), (16 * d).toInt(), (8 * d).toInt())
        }
        val szLbl = TextView(this).apply {
            text = "Tamaño letra: ${karaokeSizeSp.toInt()} sp"
            textSize = 13f
        }
        val seek = android.widget.SeekBar(this).apply {
            max = 35 // 13..48 sp
            progress = (karaokeSizeSp.toInt() - 13).coerceIn(0, 35)
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar?, p: Int, fromUser: Boolean) {
                    karaokeSizeSp = (13 + p).toFloat()
                    szLbl.text = "Tamaño letra: ${karaokeSizeSp.toInt()} sp"
                    if (::lyricBanner.isInitialized) {
                        lyricBanner.setStyle(karaokeSizeSp, karaokeFont, karaokeColorHex, karaokePos, karaokeGlow, karaokeExitFx)
                    }
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
                override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {
                    viewModel.state.put("karaoke_size", karaokeSizeSp.toInt().toString())
                }
            })
        }
        val fonts = listOf("MONO", "SANS", "SERIF", "CONDENSED")
        val btnFont = Button(this).apply {
            text = "Fuente: $karaokeFont"
            setOnClickListener {
                karaokeFont = fonts[(fonts.indexOf(karaokeFont) + 1) % fonts.size]
                text = "Fuente: $karaokeFont"
                viewModel.state.put("karaoke_font", karaokeFont)
                if (::lyricBanner.isInitialized) {
                    lyricBanner.setStyle(karaokeSizeSp, karaokeFont, karaokeColorHex, karaokePos, karaokeGlow, karaokeExitFx)
                }
            }
        }
        val colors = listOf("#2DE2E6" to "Cyan", "#FF2A6D" to "Magenta", "#F9C80E" to "Oro", "#00FF41" to "Matrix", "#FFFFFF" to "Blanco")
        val btnClr = Button(this).apply {
            val curName = colors.firstOrNull { it.first.equals(karaokeColorHex, true) }?.second ?: karaokeColorHex
            text = "Color: $curName"
            setOnClickListener {
                val idx = colors.indexOfFirst { it.first.equals(karaokeColorHex, true) }
                val next = colors[(idx + 1) % colors.size]
                karaokeColorHex = next.first
                text = "Color: ${next.second}"
                viewModel.state.put("karaoke_color", karaokeColorHex)
                if (::lyricBanner.isInitialized) {
                    lyricBanner.setStyle(karaokeSizeSp, karaokeFont, karaokeColorHex, karaokePos, karaokeGlow, karaokeExitFx)
                }
            }
        }
        val posOptions = listOf("BOTTOM" to "Abajo", "CENTER" to "Centrada", "TOP" to "Arriba")
        val btnPos = Button(this).apply {
            val curLbl = posOptions.firstOrNull { it.first == karaokePos }?.second ?: "Abajo"
            text = "Posición: $curLbl"
            setOnClickListener {
                val idx = posOptions.indexOfFirst { it.first == karaokePos }
                val next = posOptions[(idx + 1) % posOptions.size]
                karaokePos = next.first
                text = "Posición: ${next.second}"
                viewModel.state.put("karaoke_pos", karaokePos)
                if (::lyricBanner.isInitialized) {
                    lyricBanner.setStyle(karaokeSizeSp, karaokeFont, karaokeColorHex, karaokePos, karaokeGlow, karaokeExitFx)
                }
            }
        }
        val btnGlow = Button(this).apply {
            text = if (karaokeGlow) "✨ Brillo Neón: ON" else "✨ Brillo Neón: OFF"
            setOnClickListener {
                karaokeGlow = !karaokeGlow
                text = if (karaokeGlow) "✨ Brillo Neón: ON" else "✨ Brillo Neón: OFF"
                viewModel.state.put("karaoke_glow", if (karaokeGlow) "1" else "0")
                if (::lyricBanner.isInitialized) {
                    lyricBanner.setStyle(karaokeSizeSp, karaokeFont, karaokeColorHex, karaokePos, karaokeGlow, karaokeExitFx)
                }
            }
        }
        val fxOptions = listOf("NONE" to "Normal", "FALL" to "Caída", "EXPLODE" to "Explosión", "SLIDE" to "Deslizar")
        val btnExitFx = Button(this).apply {
            val curLbl = fxOptions.firstOrNull { it.first == karaokeExitFx }?.second ?: "Normal"
            text = "💥 Efecto salida: $curLbl"
            setOnClickListener {
                val idx = fxOptions.indexOfFirst { it.first == karaokeExitFx }
                val next = fxOptions[(idx + 1) % fxOptions.size]
                karaokeExitFx = next.first
                text = "💥 Efecto salida: ${next.second}"
                viewModel.state.put("karaoke_exit_fx", karaokeExitFx)
                if (::lyricBanner.isInitialized) {
                    lyricBanner.setStyle(karaokeSizeSp, karaokeFont, karaokeColorHex, karaokePos, karaokeGlow, karaokeExitFx)
                }
            }
        }
        val offLbl = TextView(this).apply {
            text = String.format(java.util.Locale.US, "Ajuste tiempo: %+.1f s", karaokeOffsetMs / 1000f)
            textSize = 13f
        }
        val offSeek = android.widget.SeekBar(this).apply {
            max = 24
            progress = ((karaokeOffsetMs + 6000) / 500).coerceIn(0, 24)
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar?, p: Int, fromUser: Boolean) {
                    karaokeOffsetMs = -6000 + p * 500
                    offLbl.text = String.format(java.util.Locale.US, "Ajuste tiempo: %+.1f s", karaokeOffsetMs / 1000f)
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
                override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {
                    viewModel.state.put("karaoke_offset_ms", karaokeOffsetMs.toString())
                }
            })
        }
        val btnPsy = Button(this).apply {
            text = if (karaokePsychedelic) "🌈 Psicodélico: ON" else "🌈 Psicodélico: OFF"
            setOnClickListener {
                karaokePsychedelic = !karaokePsychedelic
                text = if (karaokePsychedelic) "🌈 Psicodélico: ON" else "🌈 Psicodélico: OFF"
                viewModel.state.put("karaoke_psychedelic", if (karaokePsychedelic) "1" else "0")
                if (::lyricBanner.isInitialized) {
                    lyricBanner.setStyle(karaokeSizeSp, karaokeFont, karaokeColorHex, karaokePos, karaokeGlow, karaokeExitFx, karaokePsychedelic, karaokeFreqAnim)
                }
            }
        }
        val btnFreq = Button(this).apply {
            text = if (karaokeFreqAnim) "🎵 Audio Reactivo (estirar/pulso): ON" else "🎵 Audio Reactivo (estirar/pulso): OFF"
            setOnClickListener {
                karaokeFreqAnim = !karaokeFreqAnim
                text = if (karaokeFreqAnim) "🎵 Audio Reactivo (estirar/pulso): ON" else "🎵 Audio Reactivo (estirar/pulso): OFF"
                viewModel.state.put("karaoke_freq_anim", if (karaokeFreqAnim) "1" else "0")
                if (::lyricBanner.isInitialized) {
                    lyricBanner.setStyle(karaokeSizeSp, karaokeFont, karaokeColorHex, karaokePos, karaokeGlow, karaokeExitFx, karaokePsychedelic, karaokeFreqAnim)
                }
            }
        }
        box.addView(szLbl)
        box.addView(seek)
        box.addView(offLbl)
        box.addView(offSeek)
        box.addView(btnFont)
        box.addView(btnClr)
        box.addView(btnPos)
        box.addView(btnGlow)
        box.addView(btnExitFx)
        box.addView(btnPsy)
        box.addView(btnFreq)
        val scroll = android.widget.ScrollView(this).apply { addView(box) }
        android.app.AlertDialog.Builder(this)
            .setTitle("🎤 Opciones de Karaoke")
            .setView(scroll)
            .setPositiveButton("Listo", null)
            .show()
    }

    private fun showAvatarControlsDialog() {
        val colorNames = arrayOf("AUTO", "MATRIX", "MAGENTA", "CYAN", "ÁMBAR")
        val zoomVals = floatArrayOf(0f, 1.0f, 1.45f, 1.85f, 2.25f)
        val zoomNames = arrayOf("AUTO", "1.0x", "1.4x", "1.8x", "2.2x")
        val d = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * d).toInt(), (12 * d).toInt(), (16 * d).toInt(), (8 * d).toInt())
        }
        val lbl = TextView(this).apply {
            text = "Densidad ASCII: $asciiDensity / 10"
            textSize = 14f
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt())
        }
        val btnLess = Button(this).apply {
            text = "[-]"
            setOnClickListener {
                asciiDensity = (asciiDensity - 1).coerceAtLeast(1)
                viewModel.state.put("ascii_density", asciiDensity.toString())
                matrixView.setAsciiDensity(asciiDensity)
                lbl.text = "Densidad ASCII: $asciiDensity / 10"
            }
        }
        val btnMore = Button(this).apply {
            text = "[+]"
            setOnClickListener {
                asciiDensity = (asciiDensity + 1).coerceAtMost(10)
                viewModel.state.put("ascii_density", asciiDensity.toString())
                matrixView.setAsciiDensity(asciiDensity)
                lbl.text = "Densidad ASCII: $asciiDensity / 10"
            }
        }
        val btnColor = Button(this).apply {
            text = "Color: ${colorNames[asciiColorIdx]}"
            setOnClickListener {
                asciiColorIdx = (asciiColorIdx + 1) % colorNames.size
                viewModel.state.put("custom_avatar_hex", "")
                viewModel.state.put("ascii_color_idx", asciiColorIdx.toString())
                text = "Color: ${colorNames[asciiColorIdx]}"
                applyAvatarPalette()
            }
        }
        val btnZoom = Button(this).apply {
            text = "Zoom: ${zoomNames[asciiZoomIdx]}"
            setOnClickListener {
                asciiZoomIdx = (asciiZoomIdx + 1) % zoomVals.size
                viewModel.state.put("ascii_zoom_idx", asciiZoomIdx.toString())
                text = "Zoom: ${zoomNames[asciiZoomIdx]}"
                matrixView.setZoomLevel(zoomVals[asciiZoomIdx])
            }
        }
        row.addView(btnLess)
        row.addView(btnMore)
        box.addView(lbl)
        box.addView(row)
        box.addView(btnColor)
        box.addView(btnZoom)
        android.app.AlertDialog.Builder(this)
            .setTitle("🎭 Controles Avatar CarPlay")
            .setView(box)
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun triggerCarplayMischief(effect: String, text: String?) {
        runCatching {
            if (::dialogueBox.isInitialized && !text.isNullOrBlank()) {
                dialogueBox.startDialogue(listOf(text))
            }
            when (effect) {
                "CARPLAY_GLITCH" -> {
                    if (::matrixView.isInitialized) {
                        matrixView.setModemSoundActive(true)
                        uiHandler.postDelayed({ matrixView.setModemSoundActive(false) }, 2400L)
                    }
                    if (::asciiBackdrop.isInitialized) {
                        val prev = asciiBackdrop.alpha
                        asciiBackdrop.animate().alpha(0.95f).setDuration(200L).start()
                        uiHandler.postDelayed({ asciiBackdrop.animate().alpha(prev).setDuration(450L).start() }, 2200L)
                    }
                    val offsets = floatArrayOf(-26f, 24f, -18f, 16f, -10f, 8f, 0f)
                    offsets.forEachIndexed { idx, x ->
                        uiHandler.postDelayed({
                            if (::musicPanel.isInitialized) musicPanel.animate().translationX(x).setDuration(75L).start()
                            if (::matrixView.isInitialized) matrixView.animate().translationX(-x).setDuration(75L).start()
                        }, idx * 80L)
                    }
                }
                "CARPLAY_PULSE" -> {
                    if (::matrixView.isInitialized) {
                        matrixView.animate().scaleX(1.14f).scaleY(1.14f).setDuration(220L).withEndAction {
                            matrixView.animate().scaleX(0.94f).scaleY(0.94f).setDuration(180L).withEndAction {
                                matrixView.animate().scaleX(1f).scaleY(1f).setDuration(260L).start()
                            }.start()
                        }.start()
                    }
                    if (::musicPanel.isInitialized) {
                        musicPanel.animate().scaleX(1.04f).scaleY(1.04f).setDuration(220L).withEndAction {
                            musicPanel.animate().scaleX(1f).scaleY(1f).setDuration(260L).start()
                        }.start()
                    }
                }
                "CARPLAY_COLOR_FLASH" -> {
                    if (::matrixView.isInitialized) {
                        matrixView.setCustomPalette("#39FF14", "#FF2A6D", isHldDark)
                        uiHandler.postDelayed({ applyAvatarPalette() }, 3200L)
                    }
                }
                "CARPLAY_ROLL" -> {
                    if (::musicPanel.isInitialized) {
                        musicPanel.animate().rotation(720f).scaleX(1.12f).scaleY(1.12f)
                            .setInterpolator(android.view.animation.OvershootInterpolator(1.5f))
                            .setDuration(920L).withEndAction {
                                musicPanel.rotation = 0f
                                musicPanel.animate().scaleX(1f).scaleY(1f).setDuration(220L).start()
                            }.start()
                    }
                }
                "CARPLAY_GRAVITY" -> {
                    if (::musicPanel.isInitialized) {
                        val drop = (resources.displayMetrics.density * 165f)
                        musicPanel.animate().translationY(drop).rotation(12f)
                            .setInterpolator(android.view.animation.BounceInterpolator()).setDuration(680L).start()
                        uiHandler.postDelayed({
                            musicPanel.animate().translationY(0f).rotation(0f)
                                .setInterpolator(android.view.animation.OvershootInterpolator(1.5f)).setDuration(600L).start()
                        }, 3200L)
                    }
                }
                "CARPLAY_TINY" -> {
                    if (::matrixView.isInitialized) matrixView.animate().scaleX(0.45f).scaleY(0.45f).setDuration(350L).start()
                    if (::musicPanel.isInitialized) musicPanel.animate().scaleX(0.72f).scaleY(0.72f).setDuration(350L).start()
                    uiHandler.postDelayed({
                        if (::matrixView.isInitialized) matrixView.animate().scaleX(1f).scaleY(1f).setDuration(420L).start()
                        if (::musicPanel.isInitialized) musicPanel.animate().scaleX(1f).scaleY(1f).setDuration(420L).start()
                    }, 4200L)
                }
                "CARPLAY_UPSIDE_DOWN" -> {
                    if (::musicPanel.isInitialized) {
                        musicPanel.animate().rotation(180f).setDuration(520L).start()
                        uiHandler.postDelayed({
                            musicPanel.animate().rotation(0f).setDuration(520L).start()
                        }, 4200L)
                    }
                }
                "CARPLAY_MIRROR" -> {
                    if (::matrixView.isInitialized) {
                        matrixView.animate().scaleX(-1f).setDuration(280L).start()
                        uiHandler.postDelayed({
                            matrixView.animate().scaleX(1f).setDuration(280L).start()
                        }, 4500L)
                    }
                }
                "CARPLAY_BOUNCE" -> {
                    if (::matrixView.isInitialized) {
                        val d = resources.displayMetrics.density
                        val ys = floatArrayOf(-56f, 24f, -42f, 16f, -22f, 0f)
                        ys.forEachIndexed { idx, y ->
                            uiHandler.postDelayed({
                                matrixView.animate().translationY(y * d).setDuration(160L).start()
                            }, idx * 175L)
                        }
                    }
                }
                "CARPLAY_GHOST" -> {
                    if (::musicPanel.isInitialized) {
                        val alphas = floatArrayOf(0.2f, 1f, 0.2f, 1f, 0.25f, 1f)
                        alphas.forEachIndexed { idx, a ->
                            uiHandler.postDelayed({
                                musicPanel.animate().alpha(a).setDuration(240L).start()
                            }, idx * 300L)
                        }
                    }
                }
                "CARPLAY_TILT" -> {
                    val degs = floatArrayOf(-9f, 9f, -6f, 6f, 0f)
                    degs.forEachIndexed { idx, deg ->
                        uiHandler.postDelayed({
                            if (::musicPanel.isInitialized) musicPanel.animate().rotation(deg).setDuration(420L).start()
                            if (::matrixView.isInitialized) matrixView.animate().rotation(-deg).setDuration(420L).start()
                        }, idx * 450L)
                    }
                }
                "CARPLAY_SPIN_AVATAR" -> {
                    if (::matrixView.isInitialized) {
                        matrixView.animate().rotation(1080f).setInterpolator(android.view.animation.OvershootInterpolator(1.4f)).setDuration(1050L).withEndAction {
                            matrixView.rotation = 0f
                        }.start()
                    }
                }
                "CARPLAY_UI_EXPLODE" -> {
                    val d = resources.displayMetrics.density
                    val rng = kotlin.random.Random
                    val over = android.view.animation.OvershootInterpolator(2.0f)
                    val views = mutableListOf<View>()
                    if (::matrixView.isInitialized) views.add(matrixView)
                    if (::musicPanel.isInitialized) views.add(musicPanel)
                    views.addAll(topBarButtons)
                    views.forEach { v ->
                        v.animate()
                            .translationX(rng.nextInt(-220, 221) * d)
                            .translationY(rng.nextInt(-190, 191) * d)
                            .rotation(rng.nextInt(-280, 281).toFloat())
                            .scaleX(0.58f).scaleY(0.58f)
                            .setInterpolator(over)
                            .setDuration(460L).start()
                    }
                    uiHandler.postDelayed({
                        views.forEach { v ->
                            v.animate().translationX(0f).translationY(0f).rotation(0f).scaleX(1f).scaleY(1f)
                                .setInterpolator(android.view.animation.OvershootInterpolator(1.4f)).setDuration(580L).start()
                        }
                    }, 3600L)
                }
                "CARPLAY_BUTTONS_DROP" -> {
                    val d = resources.displayMetrics.density
                    val rng = kotlin.random.Random
                    val bounce = android.view.animation.BounceInterpolator()
                    topBarButtons.forEachIndexed { idx, b ->
                        b.animate().translationY(rng.nextInt(180, 320) * d).rotation(rng.nextInt(-75, 76).toFloat())
                            .setInterpolator(bounce)
                            .setStartDelay(idx * 25L).setDuration(540L).start()
                    }
                    uiHandler.postDelayed({
                        topBarButtons.forEach { b ->
                            b.animate().translationY(0f).rotation(0f)
                                .setInterpolator(android.view.animation.OvershootInterpolator(1.5f))
                                .setStartDelay(0L).setDuration(520L).start()
                        }
                    }, 3800L)
                }
                "CARPLAY_SWAP_PANELS" -> {
                    val d = resources.displayMetrics.density
                    val over = android.view.animation.OvershootInterpolator(1.6f)
                    if (::musicPanel.isInitialized && ::matrixView.isInitialized) {
                        val dx = 250f * d
                        musicPanel.animate().translationX(dx).setInterpolator(over).setDuration(460L).start()
                        matrixView.animate().translationX(-dx).setInterpolator(over).setDuration(460L).start()
                        uiHandler.postDelayed({
                            musicPanel.animate().translationX(0f).setInterpolator(over).setDuration(500L).start()
                            matrixView.animate().translationX(0f).setInterpolator(over).setDuration(500L).start()
                        }, 4200L)
                    }
                }
                "CARPLAY_VORTEX" -> {
                    val views = listOfNotNull(
                        if (::matrixView.isInitialized) matrixView else null,
                        if (::musicPanel.isInitialized) musicPanel else null
                    )
                    views.forEach { v ->
                        v.animate().rotation(1080f).scaleX(0.15f).scaleY(0.15f).alpha(0.25f).setDuration(780L).start()
                    }
                    uiHandler.postDelayed({
                        views.forEach { v ->
                            v.animate().rotation(0f).scaleX(1f).scaleY(1f).alpha(1f)
                                .setInterpolator(android.view.animation.OvershootInterpolator(1.5f)).setDuration(600L).start()
                        }
                    }, 2200L)
                }
            }
        }
    }

    private fun showCarplayMischiefLabDialog() {
        val d = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (8 * d).toInt())
        }
        var dlg: android.app.AlertDialog? = null

        fun addGroup(title: String, startExpanded: Boolean = false, populate: (LinearLayout) -> Unit) {
            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                visibility = if (startExpanded) View.VISIBLE else View.GONE
                setPadding((6 * d).toInt(), (2 * d).toInt(), 0, (6 * d).toInt())
            }
            val header = Button(this).apply {
                text = (if (startExpanded) "▼ " else "▶ ") + title
                isAllCaps = false
                textSize = 13f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                setTextColor(Color.parseColor("#00E5FF"))
                setBackgroundColor(Color.parseColor("#131F2B"))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (6 * d).toInt() }
                setOnClickListener {
                    val open = inner.visibility != View.VISIBLE
                    inner.visibility = if (open) View.VISIBLE else View.GONE
                    text = (if (open) "▼ " else "▶ ") + title
                }
            }
            populate(inner)
            box.addView(header)
            box.addView(inner)
        }

        fun addBtnTo(target: LinearLayout, label: String, action: () -> Unit) {
            val b = Button(this).apply {
                text = label
                isAllCaps = false
                textSize = 12.5f
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (5 * d).toInt() }
                setOnClickListener {
                    dlg?.dismiss()
                    action()
                }
            }
            target.addView(b)
        }

        addGroup("🚀 NUEVAS & FUERA DE LO COMÚN", startExpanded = true) { g ->
            addBtnTo(g, "🚨 Alerta Gigante: Velocidad (No mames)") {
                if (::specialFxView.isInitialized) {
                    specialFxView.showGiantMetric("SPEED", "124 km/h", "¡No mames we, bájale tantito!")
                }
            }
            addBtnTo(g, "🌡 Alerta Gigante: Temperatura") {
                if (::specialFxView.isInitialized) {
                    specialFxView.showGiantMetric("TEMP", "105 °C", "¡No mames, checa la temperatura!")
                }
            }
            addBtnTo(g, "🟩 Matrix Breach (PIDs OBD Reales)") {
                if (::specialFxView.isInitialized) {
                    specialFxView.startMatrixBreach(listOf("01 0C 22 B0", "01 0D 68", "01 05 69", "01 11 4F", "AT RV 14.3V"))
                }
            }
            addBtnTo(g, "🔥 Turbo Visual (Aura + Forma)") {
                if (::matrixView.isInitialized) {
                    matrixView.setDragonBallAura(true, 2)
                    matrixView.launchAsciiShape("TURBO", throwOut = false, durationMs = 8_000L)
                }
            }
            addBtnTo(g, "🎤 Sabotear Karaoke (Línea broma)") {
                karaokeSabotageText = "♪ Ey Lily, deja de cantar tan feo jaja ♪"
                karaokeSabotageUntilMs = android.os.SystemClock.uptimeMillis() + 4500L
                if (::lyricBanner.isInitialized) {
                    lyricBanner.visibility = View.VISIBLE
                    lyricBanner.bringToFront()
                }
            }
        }

        addGroup("🎭 AVATAR, CLONES & PANTALLA", startExpanded = false) { g ->
            addBtnTo(g, "🪞 Avatar Modo Espejo") {
                triggerCarplayMischief("CARPLAY_MIRROR", "Modo espejo en el estéreo!")
            }
            addBtnTo(g, "🏀 Rebote del Avatar") {
                triggerCarplayMischief("CARPLAY_BOUNCE", "Boing boing en la pantalla!")
            }
            addBtnTo(g, "💫 Giro 720° del Avatar") {
                triggerCarplayMischief("CARPLAY_SPIN_AVATAR", "Doble pirueta!")
            }
            addBtnTo(g, "✨ Re-materializar Avatar") {
                if (::matrixView.isInitialized) matrixView.replayMaterialize()
            }
            addBtnTo(g, "👻 Ocultar / Mostrar Avatar") {
                if (::matrixView.isInitialized) {
                    matrixView.visibility = if (matrixView.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                }
            }
        }

        addGroup("💥 UI, FÍSICA & CAOS", startExpanded = false) { g ->
            addBtnTo(g, "⚡ Glitch ASCII + Sacudida") {
                triggerCarplayMischief("CARPLAY_GLITCH", "Glitch en el tablero del CarPlay!")
            }
            addBtnTo(g, "💓 Pulso Neón de Pantalla") {
                triggerCarplayMischief("CARPLAY_PULSE", "Pulso neón al ritmo de la Vitara!")
            }
            addBtnTo(g, "🎨 Flash de Color Neón") {
                triggerCarplayMischief("CARPLAY_COLOR_FLASH", "Filtro neón activado un ratito!")
            }
            addBtnTo(g, "🌀 Vuelta 360° al Reproductor") {
                triggerCarplayMischief("CARPLAY_ROLL", "Vuelta completa en el estéreo!")
            }
            addBtnTo(g, "📉 Gravedad en Controles") {
                triggerCarplayMischief("CARPLAY_GRAVITY", "Se cayeron los controles... ahí van de regreso!")
            }
            addBtnTo(g, "🐜 Modo Miniatura") {
                triggerCarplayMischief("CARPLAY_TINY", "Todo chiquito en el tablero!")
            }
            addBtnTo(g, "🙃 Voltear Reproductor 180°") {
                triggerCarplayMischief("CARPLAY_UPSIDE_DOWN", "Tablero de cabeza un ratito!")
            }
            addBtnTo(g, "👻 Parpadeo Fantasma") {
                triggerCarplayMischief("CARPLAY_GHOST", "Parpadeo fantasma en el reproductor!")
            }
            addBtnTo(g, "🥴 Tablero Mareado") {
                triggerCarplayMischief("CARPLAY_TILT", "Ando medio mareada en la pantalla!")
            }
            addBtnTo(g, "💥 Explosión Total de UI") {
                triggerCarplayMischief("CARPLAY_UI_EXPLODE", "Explosión en el CarPlay!")
            }
            addBtnTo(g, "🌧 Caída de Botones") {
                triggerCarplayMischief("CARPLAY_BUTTONS_DROP", "Se cayeron los botones!")
            }
            addBtnTo(g, "🔀 Intercambiar Paneles") {
                triggerCarplayMischief("CARPLAY_SWAP_PANELS", "Cambiando paneles de lugar!")
            }
            addBtnTo(g, "🌀 Vórtice Espiral") {
                triggerCarplayMischief("CARPLAY_VORTEX", "Vórtice en pantalla!")
            }
        }
        val scroll = android.widget.ScrollView(this).apply { addView(box) }
        dlg = android.app.AlertDialog.Builder(this)
            .setTitle("🧪 Lab CarPlay (Agrupado)")
            .setView(scroll)
            .setNegativeButton("Cerrar", null)
            .show()
    }

    private fun showHostIpDialog() {
        val input = EditText(this).apply {
            hint = "Ej: 192.168.43.1 (vacío = auto)"
            setText(viewModel.state.get("lily_host_ip"))
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("IP del servidor LilyXM7 (Puerto 8790)")
            .setView(input)
            .setPositiveButton("Guardar") { _, _ ->
                carplayLink?.setManualHost(input.text.toString())
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun showLinkLogsDialog() {
        val link = carplayLink
        val d = resources.displayMetrics.density
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B111A"))
            setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
        }

        val statusTv = TextView(this).apply {
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(Color.parseColor("#00E5FF"))
            setPadding((8 * d).toInt(), (6 * d).toInt(), (8 * d).toInt(), (6 * d).toInt())
            setBackgroundColor(Color.parseColor("#111C2A"))
        }

        val tv = TextView(this).apply {
            textSize = 10.5f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(Color.parseColor("#D8F3DC"))
            setTextIsSelectable(true)
            setPadding((8 * d).toInt(), (6 * d).toInt(), (8 * d).toInt(), (6 * d).toInt())
        }
        val scroll = android.widget.ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#070B12"))
            addView(tv)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (260 * d).toInt()
            ).apply {
                topMargin = (6 * d).toInt()
                bottomMargin = (8 * d).toInt()
            }
        }

        fun refreshLogs(scrollToBottom: Boolean = true) {
            val connected = link?.isLinkConnected() == true
            val ssid = link?.getCurrentWifiSsid() ?: "N/A"
            val host = link?.getTargetHost() ?: "N/A"
            val wavCount = link?.getWavCacheCount() ?: 0
            statusTv.text = "● ${if (connected) "ENLAZADO" else "BUSCANDO"} | WiFi: $ssid | Host: $host | Frases: $wavCount\nVoces guardadas: ${link?.getVoicesSummary() ?: "N/A"}"
            statusTv.setTextColor(Color.parseColor(if (connected) "#00FF9D" else "#F9C80E"))
            tv.text = link?.getLogsText() ?: "Sin enlace iniciado."
            if (scrollToBottom) {
                scroll.post { scroll.fullScroll(android.view.View.FOCUS_DOWN) }
            }
        }
        refreshLogs(true)

        fun makeFlatLogBtn(label: String, strokeHex: String, onClick: (Button) -> Unit): Button {
            return Button(this).apply {
                text = label
                isAllCaps = false
                textSize = 11f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                typeface = android.graphics.Typeface.MONOSPACE
                setTextColor(Color.WHITE)
                minHeight = 0; minimumHeight = 0
                minWidth = 0; minimumWidth = 0
                setPadding((8 * d).toInt(), (6 * d).toInt(), (8 * d).toInt(), (6 * d).toInt())
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                    cornerRadius = 0f
                    setColor(Color.parseColor("#132030"))
                    setStroke((1 * d).toInt(), Color.parseColor(strokeHex))
                }
                setOnClickListener { onClick(this) }
            }
        }

        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, (6 * d).toInt())
        }
        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        val btnCopy = makeFlatLogBtn("📋 Copiar", "#00E5FF") {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("CarPlay Logs", link?.getLogsText() ?: ""))
            android.widget.Toast.makeText(this@Skull, "Logs copiados", android.widget.Toast.LENGTH_SHORT).show()
        }
        val btnExport = makeFlatLogBtn("📤 Exportar", "#00FF9D") {
            val f = link?.exportLogsFile(this@Skull)
            val txt = link?.getLogsText() ?: "Sin logs."
            if (f != null) {
                android.widget.Toast.makeText(this@Skull, "Exportado: ${f.name}", android.widget.Toast.LENGTH_SHORT).show()
            }
            val shareIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(android.content.Intent.EXTRA_SUBJECT, "Logs MonCarPlay ↔ Alice")
                putExtra(android.content.Intent.EXTRA_TEXT, txt)
            }
            runCatching {
                startActivity(android.content.Intent.createChooser(shareIntent, "Exportar logs de MonCarPlay"))
            }
        }
        val btnReconnect = makeFlatLogBtn("🔄 Reconectar", "#F9C80E") {
            link?.reconnect()
            refreshLogs(true)
        }
        val enabledInit = link?.isLogsEnabled() ?: MonLogger.ENABLED
        val btnToggle = makeFlatLogBtn(if (enabledInit) "🔕 Desactivar todos" else "🔔 Activar todos", "#B537F2") { b ->
            val next = !(link?.isLogsEnabled() ?: MonLogger.ENABLED)
            link?.setLogsEnabled(next)
            MonLogger.ENABLED = next
            viewModel.state.put("logs_enabled", next.toString())
            b.text = if (next) "🔕 Desactivar todos" else "🔔 Activar todos"
            android.widget.Toast.makeText(
                this@Skull,
                if (next) "Logs activados" else "Todos los logs desactivados",
                android.widget.Toast.LENGTH_SHORT
            ).show()
            refreshLogs(true)
        }
        val btnClear = makeFlatLogBtn("🗑 Limpiar", "#FF2A6D") {
            link?.clearLogs()
            MonLogger.clearAllDiskLogs(this@Skull)
            refreshLogs(false)
            android.widget.Toast.makeText(this@Skull, "Logs limpiados", android.widget.Toast.LENGTH_SHORT).show()
        }

        listOf(btnCopy, btnExport, btnReconnect).forEachIndexed { idx, b ->
            row1.addView(b, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx < 2) marginEnd = (6 * d).toInt()
            })
        }
        listOf(btnToggle, btnClear).forEachIndexed { idx, b ->
            row2.addView(b, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx < 1) marginEnd = (6 * d).toInt()
            })
        }

        box.addView(statusTv)
        box.addView(scroll)
        box.addView(row1)
        box.addView(row2)

        val liveHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val dlg = android.app.AlertDialog.Builder(this)
            .setTitle("📡 Consola CarPlay ↔ Alice")
            .setView(box)
            .setNegativeButton("Cerrar", null)
            .create()
        val liveTicker = object : Runnable {
            override fun run() {
                if (dlg.isShowing) {
                    refreshLogs(scrollToBottom = true)
                    liveHandler.postDelayed(this, 1000L)
                }
            }
        }
        dlg.setOnDismissListener { liveHandler.removeCallbacks(liveTicker) }
        dlg.show()
        liveHandler.postDelayed(liveTicker, 1000L)
    }

    private fun finishUtterance(id: String?) {
        if (id == null || id != activeUtteranceId) return
        activeUtteranceId = null
        uiHandler.removeCallbacks(resetSpeechVolume)
        if (isAppInForeground) {
            viewModel.music.resumeAfterSpeech()
        }
        if (unlockAfterUtterance) setInputState(true)
        unlockAfterUtterance = false
    }

    override fun onResume() {
        super.onResume()
        isAppInForeground = true
        startBulletins()
        startTrackFacts()
        scheduleStartupGreeting()
        exitUnlocked = false
        allowTemporaryExternalIntent = false
        applyImmersiveFullscreen()
        if (isBootComplete && ::matrixView.isInitialized) {
            viewModel.music.resumeSavedPlayback()
            matrixView.setAnimationRunning(true)
            musicPanel.setPanelActive(true)
            refreshArtwork(musicPanel)
            carplayLink?.start()
        }
        if (::etUserInput.isInitialized) {
            HardwareKeyboardHelper.setupHardwareKeyboard(
                editText = etUserInput,
                onEnterPressed = { triggerSend() },
                forceDisableSoftKeyboard = false
            )
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!exitUnlocked && !allowTemporaryExternalIntent) {
            MonLogger.i(TAG, "Salida bloqueada por modo kiosko (usa 3x Hablar + 1x Play).")
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isAiBusy || !::etUserInput.isInitialized) return super.dispatchKeyEvent(event)

        if (event.action == KeyEvent.ACTION_DOWN) {
            val keyCode = event.keyCode
            val isInputKey = (keyCode in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) ||
                (keyCode in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9) ||
                (keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) ||
                keyCode == KeyEvent.KEYCODE_STAR || keyCode == KeyEvent.KEYCODE_NUMPAD_MULTIPLY ||
                keyCode == KeyEvent.KEYCODE_POUND || keyCode == KeyEvent.KEYCODE_SPACE ||
                keyCode == KeyEvent.KEYCODE_SOFT_RIGHT || keyCode == KeyEvent.KEYCODE_DEL ||
                keyCode == KeyEvent.KEYCODE_CLEAR || keyCode == KeyEvent.KEYCODE_ENTER ||
                keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER || keyCode == KeyEvent.KEYCODE_DPAD_CENTER

            if (isInputKey) {
                if (!etUserInput.isFocused) etUserInput.requestFocus()
                hideKeyboard()
                if (etUserInput.dispatchKeyEvent(event)) return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        carplayLink?.sendMemory()
        if (level >= TRIM_MEMORY_RUNNING_MODERATE) {
            factsByTrack.evictAll()
            lastFactIndex.evictAll()
            cachedSpanishVoices = emptyList()
        }
        if (level >= TRIM_MEMORY_RUNNING_LOW && ::musicPanel.isInitialized) {
            clearTrackArtwork()
            if (::dialogueBox.isInitialized) dialogueBox.releaseAudioResources()
        }
        if (level >= TRIM_MEMORY_RUNNING_LOW && !isListening) {
            OfflineMonSpeech.releaseCachedModel()
        }
    }

    override fun onStop() {
        super.onStop()
        isAppInForeground = false
        bulletinJob?.cancel()
        bulletinJob = null
        factJob?.cancel()
        factJob = null
        greetingJob?.cancel()
        greetingJob = null
        stopListening()
        if (artworkJob?.isActive == true) {
            artworkJob?.cancel()
            artworkJob = null
            artworkTrack = null
        }
        if (::matrixView.isInitialized) matrixView.setAnimationRunning(false)
        if (::musicPanel.isInitialized) musicPanel.setPanelActive(false)
        if (::dialogueBox.isInitialized) dialogueBox.releaseAudioResources()
        if (limitedMemory) OfflineMonSpeech.releaseCachedModel()
        if (::musicPanel.isInitialized) {
            viewModel.music.pauseForBackground(releaseDecoder = limitedMemory)
            if (limitedMemory) clearTrackArtwork()
        }
        carplayLink?.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        carplayLink?.stop()
        isAppInForeground = false
        uiHandler.removeCallbacksAndMessages(null)
        aiJob?.cancel()
        clearTrackArtwork()
        offlineWarmupJob?.cancel()
        OfflineMonSpeech.releaseCachedModel()
        DriveSyncJob.unregisterNetworkObserver(applicationContext)
        if (::musicPanel.isInitialized) viewModel.music.onChange = null
        releaseSpeechRecognizer()
        if (::dialogueBox.isInitialized) dialogueBox.stopModemSoundLoop()
        finishUtterance(activeUtteranceId)
        tts?.stop()
        tts?.shutdown()
    }

    private fun setInputState(enabled: Boolean) {
        if (!::etUserInput.isInitialized) return
        runOnUiThread {
            etUserInput.isEnabled = enabled
            micButton.isEnabled = true
            if (!enabled) {
                stopListening()
                isAiBusy = true
                styleMicButton(MicVisualState.BUSY)
                etUserInput.hint = "Espera..."
            } else {
                isAiBusy = false
                styleMicButton(MicVisualState.IDLE)
                dialogueBox.stopModemSoundLoop()
                etUserInput.hint = "Escribe un mensaje..."
            }
        }
    }

    private fun formatUserDisplayLine(raw: String): String {
        val clean = raw.replaceFirst(Regex("""^lily\[[^\]]*]\$\s*"""), "").trim()
        return "> lily: $clean"
    }

    private fun renderUserMessages() {
        if (!::tvLastMessages.isInitialized) return
        tvLastMessages.visibility = View.GONE
    }

    private fun addMessageToHistory(msg: String) {
        sentMessagesHistory.add(msg)
        if (sentMessagesHistory.size > 12) {
            sentMessagesHistory.removeAt(0)
        }
        runOnUiThread { renderUserMessages() }
    }

    private fun triggerSend() {
        val input = etUserInput.text.toString().trim()
        if (input.isNotEmpty() && !isAiBusy) {
            stopListening()
            hideKeyboard()
            etUserInput.text.clear()

            val lowerInput = input.lowercase(Locale.ROOT)
            if (lowerInput.contains("silencio") || lowerInput.contains("ya no hables") ||
                lowerInput.contains("apaga tu voz") || lowerInput.contains("desactiva tu voz")
            ) {
                ttsSwitch.isChecked = false
            } else if (lowerInput.contains("quiero escuchar") || lowerInput.contains("activa tu voz") ||
                lowerInput.contains("sigue con tu voz") || lowerInput.contains("te voy a marcar")
            ) {
                ttsSwitch.isChecked = true
            }

            val timestamp = timestampFormat.format(Date())
            val linuxLine = "lily[$timestamp]$ $input"

            lifecycleScope.launch {
                viewModel.memoryRepo.saveChatMessage("lily", linuxLine)
            }
            addMessageToHistory(linuxLine)
            respondToInput(input)
        }
    }

    private fun respondToInput(input: String) {
        aiJob?.cancel()
        setInputState(false)

        aiJob = lifecycleScope.launch {
            if (RoadChat.wantsFact(input)) {
                sayDownloadStatus(requestTrackFact())
                return@launch
            }
            val currentSong = RoadChat.wantsNowPlaying(input)
            if (currentSong) {
                val music = viewModel.music
                val title = music.currentTitle
                val message = if (title == null) "Todavía no hay una rola seleccionada."
                else if (music.isActive) "Está sonando «$title»."
                else "Dejaste «$title» en pausa."
                sayDownloadStatus(message)
                return@launch
            }
            val weather = weatherCommand.matchEntire(input)
            if (weather != null || newsCommand.matches(input)) {
                val response = if (!hasOnlineConnection(this@Skull)) {
                    "Necesito Internet para consultar eso, Lily."
                } else {
                    val city = weather?.groupValues?.get(1)?.ifBlank { null }
                    fetchBulletin { if (weather == null) headlines() else this.weather(city) }
                        ?: "No pude consultar la información en este momento."
                }
                sayDownloadStatus(response)
                return@launch
            }
            val command = RoadChat.command(input)
            val query = RoadChat.downloadQuery(input)
            if (query != null || (awaitingDownloadTitle && command == null)) {
                awaitingDownloadTitle = false
                if (query == null && input.equals("cancela", ignoreCase = true)) {
                    sayDownloadStatus("Va, cancelé la descarga.")
                } else {
                    findDownload(query ?: input)
                }
                return@launch
            }
            awaitingDownloadTitle = false
            val music = viewModel.music
            val response = when {
                command == null -> RoadChat.reply(input)
                music.currentTitle == null -> "Agrega un MP3 para empezar, Lily."
                else -> {
                    when (command) {
                        RoadChat.Command.PLAY -> music.play()
                        RoadChat.Command.PAUSE -> music.pause()
                        RoadChat.Command.NEXT -> music.step(1)
                        RoadChat.Command.PREVIOUS -> music.step(-1)
                    }
                    music.error ?: when (command) {
                        RoadChat.Command.PLAY -> listOf("Va, Lily. Que suene la música.", "Ya está sonando.", "Ahí va la música.").random()
                        RoadChat.Command.PAUSE -> listOf("Música en pausa.", "Listo, Lily. Pausé la rola.", "Dejé la música en pausa.").random()
                        RoadChat.Command.NEXT -> listOf("Va la siguiente.", "Cambié de rola.", "Vamos con otra canción.").random()
                        RoadChat.Command.PREVIOUS -> listOf("Volvemos a la anterior.", "Ahí va la rola anterior.", "Regresé una pista.").random()
                    }
                }
            }

            if (isAppInForeground) dialogueBox.startDialogue(listOf(response))
            speakGirlVoice(response, releaseInputOnDone = true)

            val timestamp = timestampFormat.format(Date())
            val line = "mon[$timestamp]$ $response"
            try {
                viewModel.memoryRepo.saveChatMessage("mon", line)
                addMessageToHistory(line)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                MonLogger.e(TAG, "No se pudo guardar la respuesta local", error)
            }
        }
    }

    private suspend fun findDownload(query: String) {
        if (query.isBlank()) {
            awaitingDownloadTitle = true
            sayDownloadStatus("¿Qué canción quieres que descargue, Lily?")
            return
        }
        if (query.lowercase(Locale.ROOT) in setOf("todas", "todo", "todas las canciones", "todas las rolas")) {
            syncDriveNow()
            return
        }
        dialogueBox.startDialogue(listOf("Buscando «$query» en tu carpeta de Drive..."))
        speakGirlVoice("Buscando $query en tu carpeta de Drive, Lily.", releaseInputOnDone = false)
        try {
            val matches = withContext(Dispatchers.IO) { musicDownloads.search(query) }
            when {
                matches.isEmpty() -> sayDownloadStatus("No encontré «$query» en tu carpeta de Drive.")
                matches.size == 1 -> saveDownload(matches.first())
                isAppInForeground -> {
                    setInputState(true)
                    dialogueBox.startDialogue(listOf("Encontré varias pistas. Elige cuál guardar."))
                    CyberDialogs.showChoiceDialog(
                        context = this,
                        title = "¿CUÁL QUIERES DESCARGAR?",
                        options = matches.map { CyberDialogs.Option(it.title) },
                        accent = Color.rgb(0, 240, 255),
                        onItemInstantClick = { choice, dialog ->
                            dialog.dismiss()
                            setInputState(false)
                            aiJob = lifecycleScope.launch { saveDownload(matches[choice]) }
                        },
                        actions = listOf(CyberDialogs.Action("CANCELAR", Color.rgb(181, 55, 242)))
                    )
                }
                else -> setInputState(true)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            MonLogger.e(TAG, "No se pudo buscar en Drive", error)
            sayDownloadStatus("No pude buscar la canción. Revisa la conexión a Internet.")
        }
    }

    private suspend fun syncDriveNow() {
        dialogueBox.startDialogue(listOf("Voy a buscar en Drive si hay nuevas rolas que descargar..."))
        speakGirlVoice("Voy a buscar en Drive si hay nuevas rolas que descargar, Lily.", releaseInputOnDone = false)
        try {
            val complete = withContext(Dispatchers.IO) { musicDownloads.sync() }
            val current = DriveSyncStatus.state.value
            val summaryMsg = when {
                complete && current.downloaded.isNotEmpty() ->
                    "Terminé de revisar Drive. Descargué ${current.downloaded.size} rolas nuevas."
                complete ->
                    "Terminé de revisar Drive. No había rolas nuevas, todo está al día."
                else ->
                    "Algunas pistas fallaron al descargar. Checa la barra de abajo a la izquierda."
            }
            sayDownloadStatus(summaryMsg)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            MonLogger.e(TAG, "No se pudo sincronizar Drive", error)
            sayDownloadStatus("No pude abrir tu carpeta pública de Drive. Revisa la conexión.")
        }
    }

    private suspend fun saveDownload(result: MusicDownloads.Result) {
        dialogueBox.startDialogue(listOf("Descargando «${result.title}»..."))
        try {
            val track = withContext(Dispatchers.IO) { musicDownloads.download(result) }
            viewModel.music.addDownload(track)
            val message = if (track.added) {
                "Guardé «${track.title}» en tu biblioteca."
            } else {
                "«${track.title}» ya está en tu biblioteca."
            }
            sayDownloadStatus(message)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            MonLogger.e(TAG, "No se pudo descargar la pista", error)
            sayDownloadStatus("No pude guardar esa pista. Prueba con otra versión.")
        }
    }

    private val aliceFetches = HashSet<String>()

    /**
     * Alice acaba de subir [title] a Drive: bajarla y avisarle. La app de Drive sube en segundo plano,
     * así que el archivo puede tardar en aparecer en la carpeta pública; se revisa por unos 4 minutos.
     */
    private fun fetchForAlice(title: String) {
        if (!aliceFetches.add(title)) return
        lifecycleScope.launch {
            try {
                if (::dialogueBox.isInitialized) dialogueBox.startDialogue(listOf("Bajando «$title» de Drive..."))
                var lastError: Exception? = null
                for (attempt in 0 until 12) {
                    if (attempt > 0) delay(20_000L)
                    try {
                        val track = withContext(Dispatchers.IO) {
                            musicDownloads.search(title).firstOrNull()?.let { musicDownloads.download(it) }
                        }
                        lastError = null
                        if (track != null) {
                            viewModel.music.addDownload(track)
                            carplayLink?.sendDriveDone(viewModel.music.positionOf(track), track.title, title)
                            return@launch
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        lastError = error
                        MonLogger.e(TAG, "No se pudo bajar la pista que pidió Alice", error)
                    }
                }
                carplayLink?.sendDriveFail(
                    title,
                    if (lastError != null) "Falló la conexión con Drive." else "No aparece en la carpeta pública de música."
                )
            } finally {
                aliceFetches.remove(title)
            }
        }
    }

    /** Alice pasa la rola por el Wi-Fi. Si falla, ella misma pide que se baje de Drive. */
    private fun receiveFromAlice(offer: SongOffer) {
        lifecycleScope.launch {
            try {
                val track = withContext(Dispatchers.IO) { musicDownloads.saveFromAlice(offer) }
                viewModel.music.addDownload(track)
                carplayLink?.sendDriveDone(viewModel.music.positionOf(track), track.title, offer.title)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                MonLogger.e(TAG, "No llegó la pista que pasó Alice", error)
            }
        }
    }

    private fun sayDownloadStatus(message: String) {
        if (isAppInForeground) {
            dialogueBox.startDialogue(listOf(message))
            speakGirlVoice(message, releaseInputOnDone = true)
        } else {
            setInputState(true)
        }
    }

    private fun hideKeyboard() {
        if (!::etUserInput.isInitialized) return
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(etUserInput.windowToken, 0)
    }

    private companion object
}
