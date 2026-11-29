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

    private val TAG = "SkullActivity"
    private val viewModel: MainViewModel by viewModels()

    private lateinit var screenContainer: FrameLayout
    private lateinit var dashboard: LinearLayout
    private var bootOverlay: CyberBootOverlay? = null
    private lateinit var matrixView: MatrixSkullView
    private lateinit var musicPanel: Mp3Panel
    private lateinit var dialogueBox: MatrixDialogueBox
    private lateinit var etUserInput: EditText
    private lateinit var bottomWrapper: LinearLayout
    private lateinit var tvLastMessages: TextView
    private lateinit var ttsSwitch: Switch
    private lateinit var micButton: Button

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
        manager.isLowRamDevice || memory.totalMem in 1L..(2L * 1024 * 1024 * 1024)
    }
    private val albumArtwork by lazy {
        AlbumArtwork(applicationContext, maxEdge = if (limitedMemory) 256 else 480)
    }
    private val factsByTrack = object : android.util.LruCache<android.net.Uri, List<String>>(16) {}
    private val lastFactIndex = object : android.util.LruCache<android.net.Uri, Int>(16) {}
    private val bulletin by lazy { RoadBulletin(viewModel.state) }
    private val weatherCommand = Regex("""^(?:(?:alice|mon)[, ]+)?clima(?:\s+en\s+(.+?))?[?!.]*$""", RegexOption.IGNORE_CASE)
    private val newsCommand = Regex("""^(?:(?:alice|mon)[, ]+)?(?:dame\s+las\s+|las\s+)?(?:noticias|titulares)[?!.]*$""", RegexOption.IGNORE_CASE)
    private var isAppInForeground = false
    private var isWideLayout = true
    private var isBootComplete = false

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


        // Start binding TTS IMMEDIATELY at launch (in parallel with the boot screen) so voice loads way faster!
        tts = TextToSpeech(applicationContext, this)

        // Show the lightweight Linux boot terminal IMMEDIATELY so CarPlay NEVER renders a black screen
        screenContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(4, 3, 10))
        }
        val boot = CyberBootOverlay(this).apply {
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
            if (!limitedMemory) preWarmOfflineSpeech()
            delay(if (limitedMemory) 5_000L else 1_000L)
            DriveSyncJob.registerNetworkObserver(applicationContext)
            DriveSyncJob.start(applicationContext)
        }
    }

    private fun preWarmOfflineSpeech() {
        if (offlineWarmupJob?.isActive == true) return
        offlineWarmupJob = lifecycleScope.launch(Dispatchers.IO) {
            runCatching { AutomaticWork.tryRun(applicationContext) { OfflineMonSpeech(applicationContext).warmUp() } }
                .onFailure { MonLogger.w(TAG, "Warmup de voz offline omitido: ${it.message}") }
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
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            frameIntervalMillis = if (limitedMemory) 165L else 105L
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

        // Cyberpunk Hablar button -> placed in the LEFT panel (Mp3Panel)
        micButton = Button(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dpToPx(52)
            )
            text = "HABLAR"
            contentDescription = "Hablar con Alice"
            isAllCaps = false
            textSize = 16f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.WHITE)
            val micIcon = ContextCompat.getDrawable(this@Skull, R.drawable.ic_mic_mon)
            setCompoundDrawablesWithIntrinsicBounds(micIcon, null, null, null)
            compoundDrawablePadding = dpToPx(8)
            gravity = Gravity.CENTER
            setPadding(dpToPx(12), dpToPx(6), dpToPx(12), dpToPx(6))
            setOnClickListener { handleHablarClick() }
        }
        styleMicButton(MicVisualState.IDLE)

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
                announceBot("Revisando Drive ahora mismo para buscar nuevas rolas, Lily.", unlockInputAfter = false)
                DriveSyncJob.start(applicationContext, force = true)
            },
            onMusicChanged = { panel ->
                val uri = music.currentUri
                val name = music.currentTitle
                if (uri != null && name != null && music.isActive && music.durationMs > 0) {
                    maybeIntroduceTrack(uri, name)
                }
                refreshArtwork(panel)
            }
        ) {
            allowTemporaryExternalIntent = true
            importMp3.launch(arrayOf("audio/*", "application/octet-stream"))
        }

        dialogueBox = MatrixDialogueBox(this).apply {
            skullView = matrixView
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.TOP
            }
            typingVolume = 0.12f
            startDialogue(listOf("Alice en línea. Iniciando enlace con Drive..."))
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
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(dpToPx(6), 0, dpToPx(6), dpToPx(6))
            }
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }

        val savedVoiceState = viewModel.state.bool("voice_enabled", true)

        ttsSwitch = Switch(this).apply {
            text = "VOZ DE ALICE"
            setTextColor(Color.rgb(0, 240, 255))
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            isChecked = savedVoiceState
            thumbTintList = ColorStateList.valueOf(Color.rgb(255, 42, 133))
            trackTintList = ColorStateList.valueOf(Color.rgb(70, 22, 110))
            textSize = 11.5f
            setOnCheckedChangeListener { _, isChecked ->
                viewModel.state.put("voice_enabled", isChecked.toString())
            }
        }
        val footerCyan = Color.rgb(0, 240, 255)
        val footerPurple = Color.rgb(181, 55, 242)
        val footerPink = Color.rgb(255, 42, 133)
        val footerButtons = listOf(
            monButton(this, "INICIO ANDROID", "Configurar Mon como inicio de Android", footerPurple) {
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
            },
            monButton(this, "ELEGIR VOZ", "Elegir voz", footerCyan, ::showVoicePicker),
            monButton(this, "ESCRIBIR", "Escribir", footerPurple) {
                val open = messageBar.visibility != View.VISIBLE
                messageBar.visibility = if (open) View.VISIBLE else View.GONE
                if (open) {
                    etUserInput.requestFocus()
                    etUserInput.post {
                        val keyboard = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                        keyboard.showSoftInput(etUserInput, InputMethodManager.SHOW_IMPLICIT)
                    }
                } else {
                    hideKeyboard()
                }
            }
        )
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
        ttsSwitch.apply {
            background = monControlBackground(this@Skull, footerPink)
            setPadding(dpToPx(8), 0, dpToPx(8), 0)
            minHeight = dpToPx(44)
        }
        topControlsLayout.addView(ttsSwitch)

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

        bottomWrapper.addView(tvLastMessages)
        bottomWrapper.addView(topControlsLayout)
        bottomWrapper.addView(inputContainer)

        HardwareKeyboardHelper.setupHardwareKeyboard(
            editText = etUserInput,
            onEnterPressed = { triggerSend() },
            forceDisableSoftKeyboard = false
        )

        rootLayout.addView(matrixView)
        rootLayout.addView(dialogueBox)
        rootLayout.addView(bottomWrapper)

        if (isWideLayout) {
            dashboard.addView(musicPanel, LinearLayout.LayoutParams(initialPanelW, LinearLayout.LayoutParams.MATCH_PARENT))
            dashboard.addView(rootLayout, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        } else {
            dashboard.addView(rootLayout, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.52f))
            dashboard.addView(musicPanel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.48f))
        }

        var previousPanelWidth = if (isWideLayout) initialPanelW else 0
        dashboard.addOnLayoutChangeListener { _, left, top, right, bottom, _, _, _, _ ->
            val width = right - left
            val height = bottom - top
            if (width <= 0 || height <= 0) return@addOnLayoutChangeListener
            val wide = width > height
            val panelWidth = if (wide) {
                (width * 0.36f).toInt().coerceIn(dpToPx(220), (width * 0.44f).toInt().coerceAtLeast(dpToPx(220)))
            } else {
                0
            }
            if (panelWidth != previousPanelWidth || wide != isWideLayout) {
                previousPanelWidth = panelWidth
                isWideLayout = wide
                dashboard.post {
                    dashboard.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                    if (wide) {
                        if (dashboard.getChildAt(0) !== musicPanel) {
                            rootLayout.bringToFront()
                        }
                        musicPanel.layoutParams = LinearLayout.LayoutParams(panelWidth, LinearLayout.LayoutParams.MATCH_PARENT)
                        rootLayout.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                    } else {
                        if (dashboard.getChildAt(0) !== rootLayout) {
                            musicPanel.bringToFront()
                        }
                        rootLayout.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.52f)
                        musicPanel.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.48f)
                    }
                }
            }
        }

        ViewCompat.setOnApplyWindowInsetsListener(dashboard) { _, insets ->
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            dashboard.setPadding(0, 0, 0, ime)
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
                        if (state.runId != announcedSearchRunId) {
                            announcedSearchRunId = state.runId
                            announceBot(
                                "Hola Lily, voy a buscar en Drive si hay nuevas rolas que descargar.",
                                unlockInputAfter = false
                            )
                        }
                    }
                    DriveSyncStatus.Phase.WAITING -> {
                        if (!announcedWaitingOnce && announcedSearchRunId == -1L) {
                            announcedWaitingOnce = true
                            announceBot(
                                "Hola Lily, todavía no hay internet. En cuanto conecte voy a buscar si hay nuevas rolas que descargar.",
                                unlockInputAfter = false
                            )
                        }
                    }
                    DriveSyncStatus.Phase.COMPLETE -> {
                        if (state.runId > 0L && state.runId != announcedFinishRunId) {
                            announcedFinishRunId = state.runId
                            val msg = if (state.downloaded.isNotEmpty()) {
                                val count = state.downloaded.size
                                val sample = state.downloaded.take(2).joinToString(", ")
                                "Listo Lily, descargué $count ${if (count == 1) "rola nueva" else "rolas nuevas"}: $sample."
                            } else {
                                "Ya revisé Drive, Lily. No hay rolas nuevas que descargar, todo al día."
                            }
                            announceBot(msg, unlockInputAfter = false)
                        }
                    }
                    DriveSyncStatus.Phase.ERROR -> {
                        if (state.runId > 0L && state.runId != announcedFinishRunId) {
                            announcedFinishRunId = state.runId
                            val msg = if (state.downloaded.isNotEmpty()) {
                                "Descargué ${state.downloaded.size} rolas, Lily, pero hubo errores en Drive. Revisa la barra de abajo."
                            } else {
                                "Lily, hubo un error al buscar rolas en Drive. Toca la barra de descarga para ver qué falló."
                            }
                            announceBot(msg, unlockInputAfter = false)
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
        // Duck music first, then stop any active TTS so music never blasts into the mic
        viewModel.music.setMicDucking(true)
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
                        retainModel = !limitedMemory,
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
        engine.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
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

        // Scan & sort hundreds of TTS voices OFF the main thread so startup never stutters!
        lifecycleScope.launch(Dispatchers.Default) {
            val allSpanish = querySpanishVoices(engine)
            val savedName = viewModel.state.get("selected_voice")
            val chosen = allSpanish.firstOrNull { it.name == savedName }
                ?: pickBestFemaleSpanishVoice(allSpanish)

            withContext(Dispatchers.Main) {
                cachedSpanishVoices = allSpanish
                val explicitFemale = chosen != null && isIdentifiedFemale(chosen)
                if (chosen != null) {
                    runCatching { engine.voice = chosen }
                    MonLogger.i(TAG, "TTS voz seleccionada: ${chosen.name} (local=${!chosen.isNetworkConnectionRequired}, female=$explicitFemale)")
                }
                engine.setPitch(1.0f)
                engine.setSpeechRate(0.95f)

                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) = runOnUiThread { finishUtterance(utteranceId) }
                    override fun onStop(utteranceId: String?, interrupted: Boolean) =
                        runOnUiThread { finishUtterance(utteranceId) }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) = runOnUiThread { finishUtterance(utteranceId) }
                })

                isTtsReady = true
                // Warm up the TTS synthesis pipeline immediately with 1ms silence so the first real phrase starts faster
                runCatching { engine.playSilentUtterance(1L, TextToSpeech.QUEUE_ADD, "mon-warmup") }

                pendingStartupSpeech?.let { queued ->
                    pendingStartupSpeech = null
                    if (!isFinishing && !isDestroyed) {
                        speakGirlVoice(queued, releaseInputOnDone = false)
                    }
                }
            }
        }
    }

    private fun querySpanishVoices(engine: TextToSpeech): List<Voice> =
        runCatching { engine.voices }.getOrNull().orEmpty()
            .filter { it.locale?.language.equals("es", ignoreCase = true) }
            .sortedWith(
                compareBy<Voice> { it.isNetworkConnectionRequired } // Local voices FIRST (instant, zero network lag!)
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
        if (!::ttsSwitch.isInitialized || !ttsSwitch.isChecked) {
            if (releaseInputOnDone) {
                runOnUiThread {
                    isAiBusy = false
                    setInputState(true)
                }
            }
            return
        }
        if (!isTtsReady) {
            pendingStartupSpeech = text
            if (releaseInputOnDone) setInputState(true)
            return
        }

        lastSpokenAt = SystemClock.elapsedRealtime()
        val utteranceId = "mon-${++utteranceCounter}"
        activeUtteranceId = utteranceId
        unlockAfterUtterance = releaseInputOnDone
        viewModel.music.pauseForSpeech()
        uiHandler.removeCallbacks(resetSpeechVolume)
        uiHandler.postDelayed(resetSpeechVolume, 40_000L)
        val params = Bundle().apply {
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, android.media.AudioManager.STREAM_MUSIC)
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, viewModel.music.voiceVolumeGain)
        }
        val queued = tts?.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
        MonLogger.d("AliceVoz", "Resultado al enviar respuesta a TTS: $queued (vol=${viewModel.music.voiceVolumeGain})")
        if (queued != TextToSpeech.SUCCESS) finishUtterance(utteranceId)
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
        if (level >= TRIM_MEMORY_RUNNING_LOW && ::musicPanel.isInitialized) {
            clearTrackArtwork()
        }
        if (level >= TRIM_MEMORY_RUNNING_CRITICAL && !isListening) {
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
        if (::musicPanel.isInitialized) {
            viewModel.music.pauseForBackground(releaseDecoder = limitedMemory)
            if (limitedMemory) clearTrackArtwork()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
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
        val filtered = sentMessagesHistory.filter { it.startsWith("lily") }.takeLast(2)
        if (filtered.isEmpty()) {
            tvLastMessages.visibility = View.GONE
        } else {
            tvLastMessages.visibility = View.VISIBLE
            tvLastMessages.text = filtered.joinToString("\n", transform = ::formatUserDisplayLine)
        }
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
