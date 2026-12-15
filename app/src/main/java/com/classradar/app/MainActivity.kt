package com.classradar.app

import android.Manifest
import android.app.Activity
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.media.MediaPlayer
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.Editable
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.TextPaint
import android.text.TextWatcher
import android.text.method.LinkMovementMethod
import android.text.style.BackgroundColorSpan
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.widget.TextViewCompat
import androidx.lifecycle.lifecycleScope
import com.classradar.app.ui.UiStyle
import com.classradar.app.core.AudioLoopEngine
import com.classradar.app.core.AudioLoopEngine.LoopRange
import com.classradar.app.core.ClassroomTopics
import com.classradar.app.core.CoreLogic
import com.classradar.app.core.CoreLogic.AlertHit
import com.classradar.app.core.CoreLogic.AppConfig
import com.classradar.app.core.CoreLogic.ClassSession
import com.classradar.app.core.CoreLogic.LiveChapter
import com.classradar.app.core.CoreLogic.QaMessage
import com.classradar.app.core.CoreLogic.TranscriptSegment
import com.classradar.app.core.CoreLogic.VisualAnchor
import com.classradar.app.core.HandoutLayoutEngine
import com.classradar.app.core.HandoutLayoutEngine.Extras
import com.classradar.app.core.NoteFormatter
import com.classradar.app.core.PdfSlideSyncEngine
import com.classradar.app.core.SilenceSkipEngine
import com.classradar.app.core.SilenceSkipEngine.SilenceSpan
import com.classradar.app.core.SpacedRepetitionEngine
import com.classradar.app.core.StudyForecastEngine
import com.classradar.app.data.AppRepository
import com.classradar.app.data.LiveState
import com.classradar.app.data.PdfFiles
import com.classradar.app.net.DashScopeClient
import com.classradar.app.service.ListenForegroundService
import com.classradar.app.ui.AudioTimelineScrubberView
import com.classradar.app.ui.BoardAnnotateDialog
import com.classradar.app.ui.BoardScannerDialog
import com.classradar.app.ui.DailyReviewDialog
import com.classradar.app.ui.FocusTimerDialog
import com.classradar.app.ui.FocusTimerModel
import com.classradar.app.ui.LiveWaveformView
import com.classradar.app.ui.MarkdownNoteRenderer
import com.classradar.app.ui.MindMapView
import com.classradar.app.ui.PdfCoursewareDialog
import com.classradar.app.ui.RetentionForecastView
import com.classradar.app.ui.StudyHeatmapView
import com.classradar.app.ui.StudySheetPdfExporter
import com.classradar.app.ui.decodeOrientedBitmap
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.util.UUID
import kotlin.math.sqrt

class MainActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_OPEN_CAMERA = "open_camera"
        private const val SILENCE_BLOCK_MS = 200
        private val MIND_TIMESTAMP = Regex("""\[(\d+):([0-5]\d)(?:[-–—]\d+:[0-5]\d)?]""")
    }

    private lateinit var repo: AppRepository
    private var currentConfig = AppConfig()
    private var selectedChunkSec = 12
    private var activeTab = "listen"
    private var activeSubTab = "transcript" // transcript | chapters | anchors | summary
    private var summaryViewMode = "doc" // doc | mind | deck
    private var qaMode = CoreLogic.QA_MODE_ASK
    private var deckCardIndex = 0
    private var deckCardFlipped = false
    private var renderedDeckKey = ""
    private var isSyncingFields = false
    private var pendingCameraFile: File? = null
    private var boardScanner: BoardScannerDialog? = null
    private var pdfDialog: PdfCoursewareDialog? = null
    private var importingPdf = false
    private var pendingExtras = Extras()
    private var pendingPdfExportSession: ClassSession? = null
    private var pendingPdfExportSessionId: String? = null
    private var exportingPdfHandout = false
    private val archivePdfHandoutButtons = mutableListOf<MaterialButton>()
    private var renderedAnchorsKey = ""
    private var renderedChaptersKey = ""
    private var renderedSummaryKey = ""
    private var renderedQaKey = ""
    private var renderedMindKey = ""
    private var topicSession: ClassSession? = null
    private var displayedTopics = emptyList<ClassroomTopics.Topic>()

    private var mediaPlayer: MediaPlayer? = null
    private var loadedAudioPath = ""
    private var loadedAudioSessionId = ""
    private var silenceAnalysisJob: Job? = null
    private var silenceSpans: List<SilenceSpan> = emptyList()
    private var skipSilenceEnabled = false
    private var silenceSavedSeconds = 0
    private var audioLoop: LoopRange? = null
    private var draftA: Int? = null
    private var draftB: Int? = null
    private var audioSpeedIdx = 0
    private val audioSpeeds = floatArrayOf(1.0f, 1.25f, 1.5f, 2.0f)
    private var isUserSeekingAudio = false
    private val audioUiHandler = Handler(Looper.getMainLooper())
    private val audioTicker = object : Runnable {
        override fun run() {
            val mp = mediaPlayer ?: return
            try {
                if (mp.isPlaying) {
                    var posMs = mp.currentPosition.coerceAtLeast(0)
                    val durMs = mp.duration.coerceAtLeast(1)
                    val range = audioLoop
                    if (!isUserSeekingAudio) {
                        val jumpMs = when {
                            range != null && AudioLoopEngine.shouldWrap(posMs, range) -> range.startMs
                            skipSilenceEnabled -> SilenceSkipEngine.nextPlaybackPositionMs(posMs, silenceSpans, range)
                            else -> null
                        }
                        if (jumpMs != null) {
                            mp.seekTo(jumpMs.toLong(), MediaPlayer.SEEK_CLOSEST)
                            posMs = jumpMs
                        }
                        audioScrubber.setProgressMs(posMs)
                        audioTimeText.text =
                            getString(R.string.audio_clock_pair, CoreLogic.formatClock(posMs / 1000), CoreLogic.formatClock(durMs / 1000))
                    }
                    pdfDialog?.onPlayback(posMs / 1000, playing = true)
                    audioUiHandler.postDelayed(this, if (range?.enabled == true || skipSilenceEnabled) 120L else 250L)
                }
            } catch (_: IllegalStateException) {
            }
        }
    }

    private val fieldSaveHandler = Handler(Looper.getMainLooper())
    private val fieldSaveRunnable = Runnable { persistInlineFieldsIfNeeded() }

    private lateinit var courseTitleInput: EditText
    private lateinit var listenStatusPill: TextView
    private lateinit var metaStatsText: TextView
    private lateinit var alertBanner: LinearLayout
    private lateinit var alertBannerTitle: TextView
    private lateinit var alertBannerSnippet: TextView

    private lateinit var tabListenScroll: ScrollView
    private lateinit var tabArchiveContainer: ScrollView
    private lateinit var tabSettingsScroll: ScrollView

    private lateinit var heroTimerText: TextView
    private lateinit var recordButton: MaterialButton
    private lateinit var tileOverlay: Button
    private lateinit var tileScreenPpt: Button
    private lateinit var knowledgeMap: KnowledgeMapView
    private lateinit var knowledgeSourceText: TextView
    private lateinit var micLevelBar: LiveWaveformView
    private lateinit var liveRhythmStrip: LinearLayout
    private lateinit var liveDbPill: TextView
    private lateinit var liveEmphasisPill: TextView
    private lateinit var liveSensorPill: TextView
    private lateinit var markConfusedBtn: MaterialButton
    private lateinit var listenDetailText: TextView

    private lateinit var audioPlayerCard: LinearLayout
    private lateinit var audioScrubber: AudioTimelineScrubberView
    private lateinit var audioTimeText: TextView
    private lateinit var audioBack5Btn: TextView
    private lateinit var audioPlayPauseBtn: TextView
    private lateinit var audioFwd5Btn: TextView
    private lateinit var audioSpeedBtn: TextView
    private lateinit var audioSkipSilenceBtn: TextView
    private lateinit var audioLoopToggleBtn: TextView
    private lateinit var audioLoopStatusText: TextView

    private lateinit var subTabTranscriptBtn: TextView
    private lateinit var subTabChaptersBtn: TextView
    private lateinit var subTabAnchorsBtn: TextView
    private lateinit var subTabSummaryBtn: TextView
    private lateinit var subPanelTranscript: LinearLayout
    private lateinit var subPanelChapters: LinearLayout
    private lateinit var subPanelAnchors: LinearLayout
    private lateinit var subPanelSummary: LinearLayout

    private lateinit var chaptersHeaderLabel: TextView
    private lateinit var triggerLiveChapterBtn: MaterialButton
    private lateinit var chaptersEmptyState: LinearLayout
    private lateinit var chaptersListLayout: LinearLayout

    private lateinit var anchorsHeaderLabel: TextView
    private lateinit var pdfCoursewareBtn: MaterialButton
    private lateinit var replacePdfBtn: MaterialButton
    private lateinit var anchorsEmptyState: LinearLayout
    private lateinit var anchorsEmptyText: TextView
    private lateinit var anchorsListLayout: LinearLayout
    private lateinit var transcriptCountChip: TextView
    private lateinit var transcriptSearchInput: EditText
    private lateinit var transcriptEmptyState: LinearLayout
    private lateinit var transcriptTextView: TextView
    private lateinit var manualNoteInput: EditText
    private lateinit var alertsCard: LinearLayout
    private lateinit var alertCountLabel: TextView
    private lateinit var alertsListText: TextView

    private lateinit var summaryTemplateBtn: TextView
    private lateinit var summaryModeDocBtn: TextView
    private lateinit var summaryModeMindBtn: TextView
    private lateinit var summaryModeDeckBtn: TextView
    private lateinit var summaryOverviewCard: LinearLayout
    private lateinit var summaryOverviewTitle: TextView
    private lateinit var summaryOverviewStats: TextView
    private lateinit var summaryDeckContainer: LinearLayout
    private lateinit var deckStatsText: TextView
    private lateinit var generateDeckBtn: MaterialButton
    private lateinit var deckEmptyState: TextView
    private lateinit var flashcardSection: LinearLayout
    private lateinit var flashcardCard: LinearLayout
    private lateinit var flashcardFaceChip: TextView
    private lateinit var flashcardContentText: TextView
    private lateinit var flashcardSourceText: TextView
    private lateinit var flashcardPrevBtn: TextView
    private lateinit var flashcardProgressText: TextView
    private lateinit var flashcardMasterBtn: TextView
    private lateinit var flashcardNextBtn: TextView
    private lateinit var fcRateAgainBtn: TextView
    private lateinit var fcRateHardBtn: TextView
    private lateinit var fcRateGoodBtn: TextView
    private lateinit var fcRateEasyBtn: TextView
    private lateinit var quizHeaderLabel: TextView
    private lateinit var quizListLayout: LinearLayout
    private lateinit var summaryTimelineScroll: HorizontalScrollView
    private lateinit var summaryTimelineRow: LinearLayout
    private lateinit var summaryDocContainer: LinearLayout
    private lateinit var extraNotesInput: EditText
    private lateinit var summarizeBtn: MaterialButton
    private lateinit var summaryRichContainer: LinearLayout
    private lateinit var summaryMindContainer: LinearLayout
    private lateinit var mindMapView: MindMapView
    private lateinit var mindMapNodeDetailText: TextView
    private lateinit var exportPdfHandoutBtn: MaterialButton
    private lateinit var qaModeAskBtn: TextView
    private lateinit var qaModeSocraticBtn: TextView
    private lateinit var qaModeEditBtn: TextView
    private lateinit var qaHistoryLayout: LinearLayout
    private lateinit var qaInput: EditText
    private lateinit var qaSendBtn: MaterialButton

    private lateinit var archiveSearchInput: EditText
    private lateinit var archiveListLayout: LinearLayout
    private lateinit var archiveDashboardStats: TextView
    private lateinit var dashStreakValue: TextView
    private lateinit var dashDueValue: TextView
    private lateinit var dashWeekMinValue: TextView
    private lateinit var startDailyReviewBtn: MaterialButton
    private lateinit var startFocusTimerBtn: MaterialButton
    private lateinit var retentionForecastView: RetentionForecastView
    private lateinit var forecastDetailText: TextView
    private var focusTimerDialog: FocusTimerDialog? = null
    private val focusModel by lazy { androidx.lifecycle.ViewModelProvider(this)[FocusTimerModel::class.java] }
    private lateinit var studyHeatmapView: StudyHeatmapView
    private lateinit var heatmapDetailText: TextView
    private lateinit var courseMasteryCard: LinearLayout
    private lateinit var courseMasteryRowsLayout: LinearLayout

    private lateinit var themeSystemBtn: TextView
    private lateinit var themeLightBtn: TextView
    private lateinit var themeDarkBtn: TextView

    private lateinit var cfgApiKeyInput: EditText
    private lateinit var cfgBaseUrlInput: EditText
    private lateinit var cfgChatModelInput: EditText
    private lateinit var cfgAsrModelInput: EditText
    private lateinit var cfgVisionModelInput: EditText
    private lateinit var configFeedbackText: TextView
    private lateinit var cfgKeywordsInput: EditText
    private lateinit var cfgVibrateSwitch: SwitchCompat
    private lateinit var cfgAutoPptSwitch: SwitchCompat
    private lateinit var cfgLiveSummarySwitch: SwitchCompat
    private lateinit var cfgShakeMarkSwitch: SwitchCompat
    private lateinit var cfgDeskGuardSwitch: SwitchCompat

    private lateinit var navListenBtn: Button
    private lateinit var navArchiveBtn: Button
    private lateinit var navSettingsBtn: Button

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val micOk = grants[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (micOk) {
            startListenService()
        } else {
            toast("需要麦克风权限才能课堂听记")
        }
    }

    private val overlayPermLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (Settings.canDrawOverlays(this)) {
            sendServiceAction(ListenForegroundService.ACTION_SHOW_OVERLAY)
        } else {
            toast("未获得悬浮窗权限")
        }
    }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val intent = Intent(this, ListenForegroundService::class.java).apply {
                action = ListenForegroundService.ACTION_ATTACH_PROJECTION
                putExtra(ListenForegroundService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ListenForegroundService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, intent)
            toast("已联动屏幕 PPT，悬浮窗可随时抓图")
        } else {
            toast("已取消屏幕 PPT 联动")
        }
    }

    private val takePictureLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success ->
        val rawFile = pendingCameraFile
        pendingCameraFile = null
        if (rawFile == null) return@registerForActivityResult
        if (!success || !rawFile.isFile) {
            rawFile.delete()
            return@registerForActivityResult
        }
        scanNewBoard("camera_photo") {
            try {
                decodeSampledBitmap(rawFile.absolutePath, maxSide = 1800)
            } finally {
                rawFile.delete()
            }
        }
    }

    private val pickImageLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        scanNewBoard("gallery_photo") { decodeSampledBitmapFromUri(uri, 1800) }
    }

    private val convolutionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data ?: return@registerForActivityResult
        val session = LiveState.currentSession.value
        if (result.resultCode == RESULT_OK &&
            session.id == data.getStringExtra(ConvolutionActivity.EXTRA_SESSION_ID) &&
            data.hasExtra(ConvolutionActivity.EXTRA_REPLAY_TIME)
        ) {
            seekAndPlayAudio(data.getIntExtra(ConvolutionActivity.EXTRA_REPLAY_TIME, 0))
        }
    }

    private val pickAudioLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            importAudioFile(uri)
        }
    }

    private val pickPdfLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) importPdfFromUri(uri)
    }

    private val createPdfHandoutLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        val requestedId = pendingPdfExportSessionId
        val extras = pendingExtras
        pendingExtras = Extras()
        val snapshot = pendingPdfExportSession
        pendingPdfExportSessionId = null
        pendingPdfExportSession = null
        if (uri == null) {
            updateHandoutButtons()
            return@registerForActivityResult
        }
        val session = requestedId?.let { id ->
            snapshot?.takeIf { it.id == id }
                ?: LiveState.currentSession.value.takeIf { it.id == id }
                ?: repo.listSessions().firstOrNull { it.id == id }
        }
        if (session == null) {
            updateHandoutButtons()
            toast("找不到待导出的课节，请重试")
            return@registerForActivityResult
        }
        if (!HandoutLayoutEngine.hasBody(session, extras)) {
            updateHandoutButtons()
            toast("讲义内容已变更，请重新选择导出内容")
            return@registerForActivityResult
        }
        exportPdfHandout(uri, session, extras)
    }

    private val createBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            exportBackupToUri(uri)
        }
    }

    private val openBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            importBackupFromUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UiStyle.applyNavigationBarContrast(window)
        repo = AppRepository(this)
        pendingCameraFile = savedInstanceState?.getString("pendingCameraName")?.let { File(cacheDir, it) }
        pendingPdfExportSessionId = savedInstanceState?.getString("pendingPdfExportSessionId")
        pendingExtras = Extras(
            savedInstanceState?.getBoolean("pdfIncludeNotes") == true,
            savedInstanceState?.getBoolean("pdfIncludeTranscript") == true
        )
        currentConfig = repo.loadConfig()
        applyThemeMode(currentConfig.themeMode)
        setContentView(R.layout.activity_main)

        selectedChunkSec = currentConfig.chunkSec

        bindViews()
        applyUiStyle()
        bindListeners()
        loadSettingsIntoViews()
        observeLiveState()
        if (savedInstanceState != null) {
            switchTab(savedInstanceState.getString("activeTab") ?: "listen")
            switchSubTab(savedInstanceState.getString("activeSubTab") ?: "transcript")
            setSummaryViewMode(savedInstanceState.getString("summaryViewMode") ?: "doc")
        } else {
            switchTab("listen")
            switchSubTab("transcript")
        }
        handleIncomingIntent(intent)
        if (focusModel.countdown != null) startFocusTimer()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("activeTab", activeTab)
        outState.putString("activeSubTab", activeSubTab)
        outState.putString("summaryViewMode", summaryViewMode)
        outState.putString("pendingCameraName", pendingCameraFile?.name)
        outState.putString("pendingPdfExportSessionId", pendingPdfExportSessionId)
        outState.putBoolean("pdfIncludeNotes", pendingExtras.notes)
        outState.putBoolean("pdfIncludeTranscript", pendingExtras.transcript)
    }

    private fun applyThemeMode(mode: String) {
        val nightMode = when (mode) {
            CoreLogic.THEME_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            CoreLogic.THEME_DARK -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        if (AppCompatDelegate.getDefaultNightMode() != nightMode) {
            AppCompatDelegate.setDefaultNightMode(nightMode)
        }
    }

    override fun onPause() {
        fieldSaveHandler.removeCallbacks(fieldSaveRunnable)
        persistInlineFieldsIfNeeded()
        super.onPause()
    }

    override fun onDestroy() {
        fieldSaveHandler.removeCallbacks(fieldSaveRunnable)
        pdfDialog?.dismiss()
        boardScanner?.dismiss()
        focusTimerDialog?.setOnDismissListener(null)
        focusTimerDialog?.dismiss()
        focusTimerDialog = null
        releaseAudioPlayer()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(i: Intent?) {
        if (i?.getBooleanExtra(EXTRA_OPEN_CAMERA, false) == true) {
            i.removeExtra(EXTRA_OPEN_CAMERA)
            switchTab("listen")
            launchCameraCapture()
        }
    }

    private fun resetTransientSessionUi(session: ClassSession) {
        deckCardIndex = 0
        deckCardFlipped = false
        renderedDeckKey = ""
        renderedAnchorsKey = ""
        renderedChaptersKey = ""
        transcriptSearchInput.setText("")
        LiveState.elapsedSec.value = session.audioDurationSec
        LiveState.liveEmphasisCount.value = session.emphasisMarksSec.size
    }

    private fun persistInlineFieldsIfNeeded() {
        val cur = LiveState.currentSession.value
        val hasContent = cur.segments.isNotEmpty() ||
            cur.pdfPath.isNotBlank() ||
            cur.anchors.isNotEmpty() ||
            cur.chapters.isNotEmpty() ||
            cur.summary.isNotBlank() ||
            cur.extraNotes.isNotBlank() ||
            cur.flashcards.isNotEmpty()
        val persisted = repo.listSessions().any { it.id == cur.id }
        if (!hasContent && !persisted) return
        repo.updateSessionById(cur.id, fallback = cur) { latest ->
            latest.copy(courseTitle = cur.courseTitle, extraNotes = cur.extraNotes)
        }
    }

    private fun bindViews() {
        ViewCompat.setAccessibilityHeading(findViewById(R.id.homeHeroTitle), true)
        courseTitleInput = findViewById(R.id.courseTitleInput)
        listenStatusPill = findViewById(R.id.listenStatusPill)
        metaStatsText = findViewById(R.id.metaStatsText)
        alertBanner = findViewById(R.id.alertBanner)
        alertBannerTitle = findViewById(R.id.alertBannerTitle)
        alertBannerSnippet = findViewById(R.id.alertBannerSnippet)

        tabListenScroll = findViewById(R.id.tabListenScroll)
        tabArchiveContainer = findViewById(R.id.tabArchiveContainer)
        tabSettingsScroll = findViewById(R.id.tabSettingsScroll)

        heroTimerText = findViewById(R.id.heroTimerText)
        recordButton = findViewById(R.id.recordButton)
        tileOverlay = findViewById(R.id.tileOverlay)
        tileScreenPpt = findViewById(R.id.tileScreenPpt)
        knowledgeMap = findViewById(R.id.knowledgeMap)
        knowledgeSourceText = findViewById(R.id.knowledgeSourceText)
        micLevelBar = findViewById(R.id.micLevelBar)
        liveRhythmStrip = findViewById(R.id.liveRhythmStrip)
        liveDbPill = findViewById(R.id.liveDbPill)
        liveEmphasisPill = findViewById(R.id.liveEmphasisPill)
        liveSensorPill = findViewById(R.id.liveSensorPill)
        markConfusedBtn = findViewById(R.id.markConfusedBtn)
        listenDetailText = findViewById(R.id.listenDetailText)

        audioPlayerCard = findViewById(R.id.audioPlayerCard)
        audioScrubber = findViewById(R.id.audioScrubber)
        audioTimeText = findViewById(R.id.audioTimeText)
        audioBack5Btn = findViewById(R.id.audioBack5Btn)
        audioPlayPauseBtn = findViewById(R.id.audioPlayPauseBtn)
        audioFwd5Btn = findViewById(R.id.audioFwd5Btn)
        audioSpeedBtn = findViewById(R.id.audioSpeedBtn)
        audioSkipSilenceBtn = findViewById(R.id.audioSkipSilenceBtn)
        updateSkipSilenceButton()
        audioLoopToggleBtn = findViewById(R.id.audioLoopToggleBtn)
        audioLoopStatusText = findViewById(R.id.audioLoopStatusText)

        subTabTranscriptBtn = findViewById(R.id.subTabTranscriptBtn)
        subTabChaptersBtn = findViewById(R.id.subTabChaptersBtn)
        subTabAnchorsBtn = findViewById(R.id.subTabAnchorsBtn)
        subTabSummaryBtn = findViewById(R.id.subTabSummaryBtn)
        subPanelTranscript = findViewById(R.id.subPanelTranscript)
        subPanelChapters = findViewById(R.id.subPanelChapters)
        subPanelAnchors = findViewById(R.id.subPanelAnchors)
        subPanelSummary = findViewById(R.id.subPanelSummary)

        chaptersHeaderLabel = findViewById(R.id.chaptersHeaderLabel)
        triggerLiveChapterBtn = findViewById(R.id.triggerLiveChapterBtn)
        chaptersEmptyState = findViewById(R.id.chaptersEmptyState)
        chaptersListLayout = findViewById(R.id.chaptersListLayout)

        anchorsHeaderLabel = findViewById(R.id.anchorsHeaderLabel)
        pdfCoursewareBtn = findViewById(R.id.pdfCoursewareBtn)
        replacePdfBtn = findViewById(R.id.replacePdfBtn)
        anchorsEmptyState = findViewById(R.id.anchorsEmptyState)
        anchorsEmptyText = findViewById(R.id.anchorsEmptyText)
        anchorsListLayout = findViewById(R.id.anchorsListLayout)
        transcriptCountChip = findViewById(R.id.transcriptCountChip)
        transcriptSearchInput = findViewById(R.id.transcriptSearchInput)
        transcriptEmptyState = findViewById(R.id.transcriptEmptyState)
        transcriptTextView = findViewById(R.id.transcriptTextView)
        manualNoteInput = findViewById(R.id.manualNoteInput)
        alertsCard = findViewById(R.id.alertsCard)
        alertCountLabel = findViewById(R.id.alertCountLabel)
        alertsListText = findViewById(R.id.alertsListText)

        summaryTemplateBtn = findViewById(R.id.summaryTemplateBtn)
        summaryModeDocBtn = findViewById(R.id.summaryModeDocBtn)
        summaryModeMindBtn = findViewById(R.id.summaryModeMindBtn)
        summaryModeDeckBtn = findViewById(R.id.summaryModeDeckBtn)
        summaryOverviewCard = findViewById(R.id.summaryOverviewCard)
        summaryOverviewTitle = findViewById(R.id.summaryOverviewTitle)
        summaryOverviewStats = findViewById(R.id.summaryOverviewStats)
        summaryDeckContainer = findViewById(R.id.summaryDeckContainer)
        deckStatsText = findViewById(R.id.deckStatsText)
        generateDeckBtn = findViewById(R.id.generateDeckBtn)
        deckEmptyState = findViewById(R.id.deckEmptyState)
        flashcardSection = findViewById(R.id.flashcardSection)
        flashcardCard = findViewById(R.id.flashcardCard)
        flashcardFaceChip = findViewById(R.id.flashcardFaceChip)
        flashcardContentText = findViewById(R.id.flashcardContentText)
        flashcardSourceText = findViewById(R.id.flashcardSourceText)
        flashcardPrevBtn = findViewById(R.id.flashcardPrevBtn)
        flashcardProgressText = findViewById(R.id.flashcardProgressText)
        flashcardMasterBtn = findViewById(R.id.flashcardMasterBtn)
        flashcardNextBtn = findViewById(R.id.flashcardNextBtn)
        fcRateAgainBtn = findViewById(R.id.fcRateAgainBtn)
        fcRateHardBtn = findViewById(R.id.fcRateHardBtn)
        fcRateGoodBtn = findViewById(R.id.fcRateGoodBtn)
        fcRateEasyBtn = findViewById(R.id.fcRateEasyBtn)
        quizHeaderLabel = findViewById(R.id.quizHeaderLabel)
        quizListLayout = findViewById(R.id.quizListLayout)
        summaryTimelineScroll = findViewById(R.id.summaryTimelineScroll)
        summaryTimelineRow = findViewById(R.id.summaryTimelineRow)
        summaryDocContainer = findViewById(R.id.summaryDocContainer)
        extraNotesInput = findViewById(R.id.extraNotesInput)
        summarizeBtn = findViewById(R.id.summarizeBtn)
        summaryRichContainer = findViewById(R.id.summaryRichContainer)
        summaryMindContainer = findViewById(R.id.summaryMindContainer)
        mindMapView = findViewById(R.id.mindMapView)
        mindMapNodeDetailText = findViewById(R.id.mindMapNodeDetailText)
        exportPdfHandoutBtn = findViewById(R.id.exportPdfHandoutBtn)
        updateHandoutButtons()
        qaModeAskBtn = findViewById(R.id.qaModeAskBtn)
        qaModeSocraticBtn = findViewById(R.id.qaModeSocraticBtn)
        qaModeEditBtn = findViewById(R.id.qaModeEditBtn)
        qaHistoryLayout = findViewById(R.id.qaHistoryLayout)
        qaInput = findViewById(R.id.qaInput)
        qaSendBtn = findViewById(R.id.qaSendBtn)

        archiveSearchInput = findViewById(R.id.archiveSearchInput)
        archiveListLayout = findViewById(R.id.archiveListLayout)
        archiveDashboardStats = findViewById(R.id.archiveDashboardStats)
        dashStreakValue = findViewById(R.id.dashStreakValue)
        dashDueValue = findViewById(R.id.dashDueValue)
        dashWeekMinValue = findViewById(R.id.dashWeekMinValue)
        startDailyReviewBtn = findViewById(R.id.startDailyReviewBtn)
        startFocusTimerBtn = findViewById(R.id.startFocusTimerBtn)
        retentionForecastView = findViewById(R.id.retentionForecastView)
        forecastDetailText = findViewById(R.id.forecastDetailText)
        studyHeatmapView = findViewById(R.id.studyHeatmapView)
        heatmapDetailText = findViewById(R.id.heatmapDetailText)
        courseMasteryCard = findViewById(R.id.courseMasteryCard)
        courseMasteryRowsLayout = findViewById(R.id.courseMasteryRowsLayout)

        themeSystemBtn = findViewById(R.id.themeSystemBtn)
        themeLightBtn = findViewById(R.id.themeLightBtn)
        themeDarkBtn = findViewById(R.id.themeDarkBtn)

        cfgApiKeyInput = findViewById(R.id.cfgApiKeyInput)
        cfgBaseUrlInput = findViewById(R.id.cfgBaseUrlInput)
        cfgChatModelInput = findViewById(R.id.cfgChatModelInput)
        cfgAsrModelInput = findViewById(R.id.cfgAsrModelInput)
        cfgVisionModelInput = findViewById(R.id.cfgVisionModelInput)
        configFeedbackText = findViewById(R.id.configFeedbackText)
        cfgKeywordsInput = findViewById(R.id.cfgKeywordsInput)
        cfgVibrateSwitch = findViewById(R.id.cfgVibrateSwitch)
        cfgAutoPptSwitch = findViewById(R.id.cfgAutoPptSwitch)
        cfgLiveSummarySwitch = findViewById(R.id.cfgLiveSummarySwitch)
        cfgShakeMarkSwitch = findViewById(R.id.cfgShakeMarkSwitch)
        cfgDeskGuardSwitch = findViewById(R.id.cfgDeskGuardSwitch)

        navListenBtn = findViewById(R.id.navListenBtn)
        navArchiveBtn = findViewById(R.id.navArchiveBtn)
        navSettingsBtn = findViewById(R.id.navSettingsBtn)
    }

    private fun bindListeners() {
        navListenBtn.setOnClickListener { switchTab("listen") }
        navArchiveBtn.setOnClickListener { switchTab("archive") }
        navSettingsBtn.setOnClickListener { switchTab("settings") }

        subTabTranscriptBtn.setOnClickListener { switchSubTab("transcript") }
        subTabChaptersBtn.setOnClickListener { switchSubTab("chapters") }
        subTabAnchorsBtn.setOnClickListener { switchSubTab("anchors") }
        subTabSummaryBtn.setOnClickListener { switchSubTab("summary") }
        findViewById<MaterialButton>(R.id.convolutionDemoBtn).setOnClickListener {
            convolutionLauncher.launch(Intent(this, ConvolutionActivity::class.java))
        }
        pdfCoursewareBtn.setOnClickListener {
            val current = LiveState.currentSession.value
            if (current.pdfPath.isBlank()) choosePdf() else openPdfCourseware(current)
        }
        replacePdfBtn.setOnClickListener { choosePdf() }

        audioPlayPauseBtn.setOnClickListener { toggleAudioPlayPause() }
        audioBack5Btn.setOnClickListener { nudgeAudioByMs(-5000) }
        audioFwd5Btn.setOnClickListener { nudgeAudioByMs(5000) }
        audioSpeedBtn.setOnClickListener { cycleAudioSpeed() }
        audioSkipSilenceBtn.setOnClickListener {
            if (ensurePlayerPrepared(LiveState.currentSession.value.audioPath) != null) {
                skipSilenceEnabled = !skipSilenceEnabled
                updateSkipSilenceButton()
            }
        }
        findViewById<TextView>(R.id.audioLoopSetABtn).setOnClickListener { markLoopPoint(isStart = true) }
        findViewById<TextView>(R.id.audioLoopSetBBtn).setOnClickListener { markLoopPoint(isStart = false) }
        audioLoopToggleBtn.setOnClickListener { toggleAudioLoop() }
        findViewById<TextView>(R.id.audioLoopClearBtn).setOnClickListener { setAudioLoop(null) }
        findViewById<TextView>(R.id.audioExportBtn).setOnClickListener { exportCurrentAudioToDownloads() }
        findViewById<TextView>(R.id.audioShareBtn).setOnClickListener { shareCurrentAudioFile() }
        findViewById<MaterialButton>(R.id.exportBackupBtn).setOnClickListener {
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date())
            createBackupLauncher.launch("ClassRadar-backup-$stamp.json")
        }
        findViewById<MaterialButton>(R.id.importBackupBtn).setOnClickListener {
            openBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }
        audioScrubber.onScrubbingChanged = { positionMs, isDragging ->
            isUserSeekingAudio = isDragging
            if (isDragging) {
                val session = LiveState.currentSession.value
                val estMs = (session.audioDurationSec * 1000).takeIf { it > 0 }
                    ?: ((File(session.audioPath).length() - 44L).coerceAtLeast(0L) / 32L).toInt()
                val durMs = mediaPlayer?.duration?.takeIf { it > 0 } ?: estMs.coerceAtLeast(1000)
                audioTimeText.text =
                    getString(R.string.audio_clock_pair, CoreLogic.formatClock(positionMs / 1000), CoreLogic.formatClock(durMs / 1000))
            }
        }
        audioScrubber.onSeekCommitted = { positionMs ->
            isUserSeekingAudio = false
            val mp = ensurePlayerPrepared(LiveState.currentSession.value.audioPath)
            if (mp != null) {
                try {
                    disableLoopOutside(positionMs)
                    mp.seekTo(positionMs.toLong(), MediaPlayer.SEEK_CLOSEST)
                    audioScrubber.setProgressMs(positionMs)
                    audioTimeText.text =
                        getString(R.string.audio_clock_pair, CoreLogic.formatClock(positionMs / 1000), CoreLogic.formatClock(mp.duration / 1000))
                } catch (_: IllegalStateException) {
                }
            }
        }

        transcriptSearchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                renderTranscript(LiveState.currentSession.value)
            }
        })

        triggerLiveChapterBtn.setOnClickListener { triggerLiveChapterNow() }

        summaryTemplateBtn.setOnClickListener { showSummaryTemplateDialog() }
        summaryModeDocBtn.setOnClickListener { setSummaryViewMode("doc") }
        summaryModeMindBtn.setOnClickListener { setSummaryViewMode("mind") }
        summaryModeDeckBtn.setOnClickListener { setSummaryViewMode("deck") }
        bindMindMapDetails(mindMapView, mindMapNodeDetailText, { LiveState.currentSession.value })
        findViewById<MaterialButton>(R.id.mindMapResetBtn).setOnClickListener { mindMapView.resetViewport() }
        findViewById<MaterialButton>(R.id.mindMapFullscreenBtn).setOnClickListener { openFullscreenMindMap() }

        generateDeckBtn.setOnClickListener { runGenerateDeck() }
        flashcardCard.setOnClickListener { toggleFlashcardFace() }
        flashcardPrevBtn.setOnClickListener { stepFlashcard(-1) }
        flashcardNextBtn.setOnClickListener { stepFlashcard(1) }
        flashcardMasterBtn.setOnClickListener { toggleFlashcardMastered() }
        fcRateAgainBtn.setOnClickListener { rateCurrentFlashcard(SpacedRepetitionEngine.QUALITY_AGAIN) }
        fcRateHardBtn.setOnClickListener { rateCurrentFlashcard(SpacedRepetitionEngine.QUALITY_HARD) }
        fcRateGoodBtn.setOnClickListener { rateCurrentFlashcard(SpacedRepetitionEngine.QUALITY_GOOD) }
        fcRateEasyBtn.setOnClickListener { rateCurrentFlashcard(SpacedRepetitionEngine.QUALITY_EASY) }

        startDailyReviewBtn.setOnClickListener { startDailyReview() }
        startFocusTimerBtn.setOnClickListener { startFocusTimer() }

        qaModeAskBtn.setOnClickListener { setQaMode(CoreLogic.QA_MODE_ASK) }
        qaModeSocraticBtn.setOnClickListener { setQaMode(CoreLogic.QA_MODE_SOCRATIC) }
        qaModeEditBtn.setOnClickListener { setQaMode(CoreLogic.QA_MODE_EDIT) }
        qaSendBtn.setOnClickListener { runAskOrEdit() }

        themeSystemBtn.setOnClickListener { selectThemeMode(CoreLogic.THEME_SYSTEM) }
        themeLightBtn.setOnClickListener { selectThemeMode(CoreLogic.THEME_LIGHT) }
        themeDarkBtn.setOnClickListener { selectThemeMode(CoreLogic.THEME_DARK) }

        findViewById<Button>(R.id.ackAlertBtn).setOnClickListener {
            LiveState.activeBannerAlert.value = null
        }

        courseTitleInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (isSyncingFields) return
                val cur = LiveState.currentSession.value
                LiveState.currentSession.value = cur.copy(courseTitle = s?.toString() ?: "")
                fieldSaveHandler.removeCallbacks(fieldSaveRunnable)
                fieldSaveHandler.postDelayed(fieldSaveRunnable, 600L)
            }
        })

        extraNotesInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (isSyncingFields) return
                val cur = LiveState.currentSession.value
                LiveState.currentSession.value = cur.copy(extraNotes = s?.toString() ?: "")
                fieldSaveHandler.removeCallbacks(fieldSaveRunnable)
                fieldSaveHandler.postDelayed(fieldSaveRunnable, 600L)
            }
        })

        recordButton.setOnClickListener {
            if (LiveState.isListening.value) {
                stopListenService()
            } else {
                requestStartListening()
            }
        }

        markConfusedBtn.setOnClickListener {
            if (LiveState.isListening.value) {
                sendServiceAction(ListenForegroundService.ACTION_MARK_CONFUSED)
            } else {
                markConfusedOffline()
            }
        }

        tileOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                toast("请开启「显示在其他应用上层」以边看 PPT 边录音")
                val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                overlayPermLauncher.launch(i)
            } else {
                sendServiceAction(ListenForegroundService.ACTION_TOGGLE_OVERLAY)
            }
        }

        tileScreenPpt.setOnClickListener {
            if (LiveState.isScreenCaptureActive.value) {
                sendServiceAction(ListenForegroundService.ACTION_STOP_PROJECTION)
                toast("已关闭屏幕 PPT 联动")
                return@setOnClickListener
            }
            if (!Settings.canDrawOverlays(this)) {
                toast("请先开启悬浮窗权限，再联动屏幕 PPT")
                val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                overlayPermLauncher.launch(i)
                return@setOnClickListener
            }
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                mpm.createScreenCaptureIntent()
            }
            screenCaptureLauncher.launch(captureIntent)
        }

        findViewById<Button>(R.id.tileCamera).setOnClickListener {
            launchCameraCapture()
        }

        findViewById<Button>(R.id.tileImport).setOnClickListener {
            showImportPickerDialog()
        }

        findViewById<Button>(R.id.newSessionBtn).setOnClickListener {
            if (LiveState.isListening.value) {
                stopListenService()
            }
            releaseAudioPlayer()
            LiveState.skippedSilenceCount.value = 0
            LiveState.elapsedSec.value = 0
            LiveState.latestLiveChapter.value = ""
            LiveState.activeBannerAlert.value = null
            courseTitleInput.clearFocus()
            val blank = LiveState.createBlankSession()
            LiveState.currentSession.value = blank
            resetTransientSessionUi(blank)
            toast("已新建空白课堂")
        }

        findViewById<MaterialButton>(R.id.addManualNoteBtn).setOnClickListener {
            val txt = manualNoteInput.text.toString().trim()
            if (txt.isEmpty()) return@setOnClickListener
            manualNoteInput.setText("")
            appendManualSegment(txt)
        }

        summarizeBtn.setOnClickListener { runSummarize() }

        findViewById<MaterialButton>(R.id.copySummaryBtn).setOnClickListener {
            val sum = LiveState.currentSession.value.summary
            if (sum.isBlank()) {
                toast("暂无可复制的总结")
                return@setOnClickListener
            }
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("课堂重点总结", sum))
            toast("重点总结已复制")
        }

        findViewById<MaterialButton>(R.id.shareSummaryBtn).setOnClickListener {
            shareMarkdown(LiveState.currentSession.value)
        }
        exportPdfHandoutBtn.setOnClickListener { requestPdfHandout(LiveState.currentSession.value) }

        archiveSearchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                renderArchiveList()
            }
        })

        // Settings
        findViewById<MaterialButton>(R.id.presetTurboBtn).setOnClickListener { cfgChatModelInput.setText(R.string.preset_turbo_btn) }
        findViewById<MaterialButton>(R.id.presetPlusBtn).setOnClickListener { cfgChatModelInput.setText(R.string.preset_plus_btn) }
        findViewById<MaterialButton>(R.id.presetMaxBtn).setOnClickListener { cfgChatModelInput.setText(R.string.preset_max_btn) }
        findViewById<MaterialButton>(R.id.presetVlPlusBtn).setOnClickListener { cfgVisionModelInput.setText(R.string.preset_vl_plus_btn) }
        findViewById<MaterialButton>(R.id.presetVlMaxBtn).setOnClickListener { cfgVisionModelInput.setText(R.string.preset_vl_max_btn) }

        findViewById<MaterialButton>(R.id.chunk8Btn).setOnClickListener { selectedChunkSec = 8; refreshChunkButtons() }
        findViewById<MaterialButton>(R.id.chunk12Btn).setOnClickListener { selectedChunkSec = 12; refreshChunkButtons() }
        findViewById<MaterialButton>(R.id.chunk20Btn).setOnClickListener { selectedChunkSec = 20; refreshChunkButtons() }

        findViewById<MaterialButton>(R.id.saveConfigBtn).setOnClickListener {
            saveSettingsFromViews()
            configFeedbackText.visibility = View.VISIBLE
            configFeedbackText.text = "✓ 阿里云配置已保存至手机本地"
            toast("配置已保存")
        }

        findViewById<MaterialButton>(R.id.testConfigBtn).setOnClickListener {
            val cfg = readSettingsDraft()
            configFeedbackText.visibility = View.VISIBLE
            configFeedbackText.text = "正在连接阿里云百炼..."
            lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) { DashScopeClient.testConnection(cfg) }
                res.onSuccess { reply ->
                    configFeedbackText.text = getString(R.string.config_connected, cfg.chatModel, reply)
                    toast("连接成功！")
                }.onFailure { err ->
                    configFeedbackText.text = getString(R.string.config_failed, err.message)
                    toast(err.message ?: "连接失败")
                }
            }
        }

        findViewById<MaterialButton>(R.id.saveAlertPrefsBtn).setOnClickListener {
            saveSettingsFromViews()
            toast("提醒设置已保存")
        }

        findViewById<MaterialButton>(R.id.testAlertBtn).setOnClickListener {
            saveSettingsFromViews()
            val sample = AlertHit(
                id = "test-${System.currentTimeMillis()}",
                timeSec = 0,
                timeLabel = "00:00",
                keywords = listOf("期末", "作业"),
                snippet = "【测试提醒】下周三期末划重点，实验作业周五前提交。"
            )
            LiveState.activeBannerAlert.value = sample
            if (currentConfig.vibrate) {
                triggerQuickVibrate()
            }
            toast("已触发震动与顶部提醒横幅")
        }
    }

    private fun showImportPickerDialog() {
        val options = arrayOf("从相册选择课件或板书", "导入短录音转写（≤ 7 MB）", "导入 PDF 课件（翻页自动锚定录音）")
        AlertDialog.Builder(this)
            .setTitle("选择导入类型")
            .setItems(options) { _, which ->
                if (which == 0) {
                    pickImageLauncher.launch("image/*")
                } else if (which == 2) {
                    choosePdf()
                } else {
                    currentConfig = repo.loadConfig()
                    if (currentConfig.apiKey.isBlank()) {
                        toast("请先到「设置」页填入阿里云 API Key")
                        switchTab("settings")
                    } else {
                        pickAudioLauncher.launch(arrayOf("audio/*"))
                    }
                }
            }
            .show()
    }

    private fun observeLiveState() {
        lifecycleScope.launch {
            combine(
                LiveState.isListening,
                LiveState.currentSession,
                LiveState.skippedSilenceCount,
                LiveState.pendingChunks,
                LiveState.statusText
            ) { listening, session, skipped, pending, status ->
                UiSnapshot(listening, session, skipped, pending, status)
            }.collect { snap ->
                renderListenSnapshot(snap)
            }
        }

        lifecycleScope.launch {
            combine(LiveState.isOverlayActive, LiveState.isScreenCaptureActive) { overlay, screen ->
                overlay to screen
            }.collect { (overlay, screen) ->
                tileOverlay.isActivated = overlay
                ViewCompat.setStateDescription(tileOverlay, if (overlay) "已开启" else "未开启")
                tileScreenPpt.isActivated = screen
                ViewCompat.setStateDescription(tileScreenPpt, if (screen) "已联动" else "未联动")
            }
        }

        lifecycleScope.launch {
            LiveState.elapsedSec.collect { sec ->
                heroTimerText.text = CoreLogic.formatClock(sec)
            }
        }

        lifecycleScope.launch {
            LiveState.micLevel.collect { lvl ->
                micLevelBar.pushLevel(lvl)
            }
        }

        lifecycleScope.launch {
            combine(
                LiveState.isListening,
                LiveState.liveDb,
                LiveState.liveRhythmLabel,
                LiveState.liveDeskGuardActive,
                LiveState.liveEmphasisCount
            ) { listening, db, label, guard, emphasis ->
                LiveRhythmSnapshot(listening, db, label, guard, emphasis)
            }.collect { rhythm ->
                liveRhythmStrip.visibility = if (rhythm.listening) View.VISIBLE else View.GONE
                if (!rhythm.listening) return@collect
                liveDbPill.text = getString(R.string.live_db_status, rhythm.db, rhythm.label)
                liveDbPill.setTextColor(
                    getColor(if (rhythm.label == "高能强调") R.color.amber else R.color.home_primary)
                )
                liveEmphasisPill.text = getString(R.string.live_emphasis_count, rhythm.emphasis)
                liveSensorPill.text =
                    if (rhythm.deskGuard) "🛡️ 桌面护盾中" else "📳 摇一摇盲标"
            }
        }

        lifecycleScope.launch {
            LiveState.activeBannerAlert.collect { alert ->
                if (alert == null) {
                    alertBanner.visibility = View.GONE
                } else {
                    alertBannerTitle.text = getString(R.string.keyword_match, alert.keywords.joinToString(" / "))
                    alertBannerSnippet.text = alert.snippet
                    alertBanner.visibility = View.VISIBLE
                }
            }
        }

        lifecycleScope.launch {
            LiveState.isGeneratingLiveChapter.collect { generating ->
                triggerLiveChapterBtn.isEnabled = !generating
                triggerLiveChapterBtn.text = if (generating) "小结中..." else "✨ 立即小结"
            }
        }

        lifecycleScope.launch {
            LiveState.toastMessage.collect { msg ->
                if (!msg.isNullOrBlank()) {
                    toast(msg)
                    LiveState.toastMessage.value = null
                }
            }
        }
    }

    private data class UiSnapshot(
        val listening: Boolean,
        val session: ClassSession,
        val skipped: Int,
        val pending: Int,
        val statusText: String
    )

    private data class LiveRhythmSnapshot(
        val listening: Boolean,
        val db: Int,
        val label: String,
        val deskGuard: Boolean,
        val emphasis: Int
    )

    private fun renderListenSnapshot(snap: UiSnapshot) {
        isSyncingFields = true
        if (courseTitleInput.text.toString() != snap.session.courseTitle && !courseTitleInput.hasFocus()) {
            courseTitleInput.setText(snap.session.courseTitle)
        }
        if (extraNotesInput.text.toString() != snap.session.extraNotes && !extraNotesInput.hasFocus()) {
            extraNotesInput.setText(snap.session.extraNotes)
        }
        isSyncingFields = false

        listenStatusPill.text = when {
            snap.listening -> "录音中"
            snap.pending > 0 -> "转写中"
            else -> "待机"
        }
        listenStatusPill.setBackgroundResource(
            if (snap.listening) R.drawable.bg_home_live_badge else R.drawable.bg_home_badge
        )
        listenStatusPill.setTextColor(getColor(if (snap.listening) R.color.red else R.color.home_primary))

        val stats = "${snap.session.segments.size} 段字幕 · ${snap.session.anchors.size} 处图/PPT"
        metaStatsText.text = if (snap.skipped > 0) "$stats · 跳过 ${snap.skipped} 段静音" else stats
        listenDetailText.text = snap.statusText
            .replace("准备就绪 · 支持息屏后台持续收音", "支持息屏后台收音")

        applyRecordButtonStyle(snap.listening)
        recordButton.setIconResource(if (snap.listening) R.drawable.ic_home_stop else R.drawable.ic_home_mic)
        recordButton.text = if (snap.listening) "停止听课" else "开始听课"
        micLevelBar.visibility = if (snap.listening) View.VISIBLE else View.GONE
        if (!snap.listening) micLevelBar.reset()

        renderKnowledgeMap(snap.session)
        syncAudioPlayerVisibility(snap.session, snap.listening)
        subTabChaptersBtn.text = if (snap.session.chapters.isEmpty()) "即时小结" else "小结 (${snap.session.chapters.size})"
        subTabAnchorsBtn.text = getString(R.string.anchors_tab_count, snap.session.anchors.size)
        renderChaptersList(snap.session)
        renderAnchorsList(snap.session)
        renderTranscript(snap.session)
        renderSummaryOverview(snap.session)
        renderStudyDeck(snap.session)

        if (snap.session.alerts.isEmpty()) {
            alertsCard.visibility = View.GONE
        } else {
            alertsCard.visibility = View.VISIBLE
            alertCountLabel.text = getString(R.string.alert_hit_count, snap.session.alerts.size)
            alertsListText.text = snap.session.alerts.joinToString("\n\n") { a ->
                "[${a.timeLabel}] 命中：${a.keywords.joinToString(" / ")}\n${a.snippet}"
            }
        }

        renderRichSummaryAndMindMap(snap.session)
        renderQaHistory(snap.session)
    }

    private fun renderTranscript(session: ClassSession) {
        val query = transcriptSearchInput.text.toString().trim()
        val filtered = if (query.isEmpty()) {
            session.segments
        } else {
            val qLower = query.lowercase()
            session.segments.filter {
                it.text.lowercase().contains(qLower) || it.timeLabel.contains(qLower)
            }
        }
        transcriptCountChip.text = if (query.isEmpty()) "${session.segments.size} 段" else "${filtered.size}/${session.segments.size}"
        if (session.segments.isEmpty()) {
            transcriptEmptyState.visibility = View.VISIBLE
            transcriptTextView.visibility = View.GONE
            transcriptTextView.text = ""
            return
        }
        transcriptEmptyState.visibility = View.GONE
        transcriptTextView.visibility = View.VISIBLE
        if (filtered.isEmpty()) {
            transcriptTextView.text = getString(R.string.transcript_query_empty, query)
            return
        }

        val hasAudio = hasLocalAudio(session)
        val ssb = SpannableStringBuilder()
        val primaryColor = ContextCompat.getColor(this, R.color.home_primary)
        filtered.forEachIndexed { idx, seg ->
            if (idx > 0) ssb.append("\n\n")
            val prefix = "[${seg.timeLabel}] "
            val startPrefix = ssb.length
            ssb.append(prefix)
            if (hasAudio) {
                ssb.setSpan(
                    object : ClickableSpan() {
                        override fun onClick(widget: View) {
                            seekAndPlayAudio(seg.timeSec)
                        }
                        override fun updateDrawState(ds: TextPaint) {
                            ds.color = primaryColor
                            ds.isUnderlineText = true
                        }
                    },
                    startPrefix,
                    ssb.length - 1,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            } else {
                ssb.setSpan(
                    ForegroundColorSpan(primaryColor),
                    startPrefix,
                    ssb.length,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }

            val bodyStart = ssb.length
            ssb.append(seg.text)
            val lowerText = seg.text.lowercase()
            val keywordBg = ContextCompat.getColor(this, R.color.highlighter)
            val highlightFg = Color.parseColor("#22201C")
            for (kw in seg.hits) {
                val kwLower = kw.lowercase()
                if (kwLower.isEmpty()) continue
                var from = 0
                while (true) {
                    val idxHit = lowerText.indexOf(kwLower, from)
                    if (idxHit < 0) break
                    val start = bodyStart + idxHit
                    val end = (start + kw.length).coerceAtMost(ssb.length)
                    ssb.setSpan(
                        BackgroundColorSpan(keywordBg),
                        start,
                        end,
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    ssb.setSpan(
                        ForegroundColorSpan(highlightFg),
                        start,
                        end,
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    from = idxHit + kwLower.length
                }
            }
            if (query.isNotEmpty()) {
                val qLower = query.lowercase()
                val queryBg = ContextCompat.getColor(this, R.color.home_mint)
                val queryFg = ContextCompat.getColor(this, R.color.primary_dark)
                var from = 0
                while (true) {
                    val hitIdx = lowerText.indexOf(qLower, from)
                    if (hitIdx < 0) break
                    val start = bodyStart + hitIdx
                    val end = (start + query.length).coerceAtMost(ssb.length)
                    ssb.setSpan(
                        BackgroundColorSpan(queryBg),
                        start,
                        end,
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    ssb.setSpan(
                        ForegroundColorSpan(queryFg),
                        start,
                        end,
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                    from = hitIdx + qLower.length
                }
            }
        }
        transcriptTextView.text = ssb
        transcriptTextView.movementMethod = LinkMovementMethod.getInstance()
        transcriptTextView.highlightColor = Color.TRANSPARENT
    }

    private fun renderChaptersList(session: ClassSession) {
        val chapters = session.chapters
        chaptersHeaderLabel.text = getString(R.string.chapter_count_heading, chapters.size)
        val key = session.id + "|" + hasLocalAudio(session) + "|" +
            chapters.joinToString("|") { "${it.id}:${it.title}:${it.bullets.size}:${it.anchorIds.size}" }
        if (key == renderedChaptersKey) return
        renderedChaptersKey = key

        chaptersListLayout.removeAllViews()
        summaryTimelineRow.removeAllViews()

        if (chapters.isEmpty()) {
            chaptersEmptyState.visibility = View.VISIBLE
            summaryTimelineScroll.visibility = View.GONE
            return
        }
        chaptersEmptyState.visibility = View.GONE
        summaryTimelineScroll.visibility = View.VISIBLE

        val hasAudio = hasLocalAudio(session)
        val anchorMap = session.anchors.associateBy { it.id }

        chapters.forEachIndexed { idx, ch ->
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(ContextCompat.getColor(this@MainActivity, R.color.home_mint))
                    cornerRadius = dpPx(12).toFloat()
                    setStroke(dpPx(1), ContextCompat.getColor(this@MainActivity, R.color.home_border))
                }
                setPadding(dpPx(11), dpPx(7), dpPx(11), dpPx(7))
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = dpPx(8)
                }
                setOnClickListener {
                    if (hasAudio) seekAndPlayAudio(ch.startSec)
                    else switchSubTab("chapters")
                }
            }
            chip.addView(TextView(this).apply {
                text = if (hasAudio) "▶ ${ch.timeRangeLabel}" else ch.timeRangeLabel
                textSize = 10.5f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.home_primary))
                setTypeface(null, android.graphics.Typeface.BOLD)
            })
            chip.addView(TextView(this).apply {
                text = ch.title
                textSize = 12f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.home_ink))
                setTypeface(null, android.graphics.Typeface.BOLD)
                maxLines = 1
            })
            summaryTimelineRow.addView(chip)

            val card = LinearLayout(this).apply {
                tag = ch.id
                orientation = LinearLayout.VERTICAL
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_input)
                setPadding(dpPx(12), dpPx(10), dpPx(12), dpPx(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dpPx(10)
                }
            }

            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val timePill = TextView(this).apply {
                text = if (hasAudio) "▶ ${ch.timeRangeLabel}" else ch.timeRangeLabel
                textSize = 11f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.home_primary))
                setTypeface(null, android.graphics.Typeface.BOLD)
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_home_badge)
                setPadding(dpPx(8), dpPx(3), dpPx(8), dpPx(3))
                if (hasAudio) {
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { seekAndPlayAudio(ch.startSec) }
                }
            }
            val titleTv = TextView(this).apply {
                text = getString(R.string.numbered_item, idx + 1, ch.title)
                textSize = 14f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.home_ink))
                setTypeface(null, android.graphics.Typeface.BOLD)
                setPadding(dpPx(8), 0, 0, 0)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            topRow.addView(timePill)
            topRow.addView(titleTv)
            card.addView(topRow)

            for (bullet in ch.bullets) {
                val bRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(dpPx(2), dpPx(4), 0, 0)
                }
                bRow.addView(TextView(this).apply {
                    text = "• "
                    textSize = 13.5f
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.home_primary))
                    setTypeface(null, android.graphics.Typeface.BOLD)
                })
                bRow.addView(TextView(this).apply {
                    text = MarkdownNoteRenderer.formatInline(this@MainActivity, bullet)
                    textSize = 13f
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.home_ink))
                    setLineSpacing(0f, 1.35f)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                card.addView(bRow)
            }

            val thumbs = ch.anchorIds.mapNotNull { anchorMap[it] }
                .filter { it.imagePath.isNotBlank() && File(it.imagePath).exists() }
                .take(3)
            if (thumbs.isNotEmpty()) {
                val thumbRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, dpPx(8), 0, 0)
                }
                for (anc in thumbs) {
                    val bmp = decodeSampledBitmap(anc.imagePath, maxSide = 220) ?: continue
                    val iv = ImageView(this).apply {
                        setImageBitmap(bmp)
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        layoutParams = LinearLayout.LayoutParams(dpPx(84), dpPx(56)).apply {
                            marginEnd = dpPx(8)
                        }
                        setOnClickListener { switchSubTab("anchors") }
                    }
                    thumbRow.addView(iv)
                }
                card.addView(thumbRow)
            }

            chaptersListLayout.addView(card)
        }
    }

    private fun renderRichSummaryAndMindMap(session: ClassSession) {
        summaryTemplateBtn.text = getString(R.string.summary_template_label, CoreLogic.templateLabel(session.summaryTemplate))
        val sumKey = "${session.id}:${session.summary.hashCode()}:${session.summary.length}"
        if (sumKey != renderedSummaryKey) {
            renderedSummaryKey = sumKey
            MarkdownNoteRenderer.render(
                context = this,
                container = summaryRichContainer,
                markdown = session.summary,
                onToggleChecklist = { lineIdx ->
                    val cur = LiveState.currentSession.value
                    val toggled = NoteFormatter.toggleChecklistLine(cur.summary, lineIdx)
                    if (toggled != cur.summary) {
                        val saved = repo.upsertSession(cur.copy(summary = toggled))
                        LiveState.currentSession.value = saved
                    }
                }
            )
        }

        val mindKey = "${session.id}:${session.courseTitle}:${session.summary.hashCode()}:" +
            if (session.summary.isNotBlank()) "summary" else if (session.chapters.isNotEmpty()) {
                session.chapters.take(6).hashCode().toString()
            } else session.anchors.take(6).hashCode().toString()
        if (mindKey != renderedMindKey) {
            renderedMindKey = mindKey
            if (mindMapView.setMindNode(NoteFormatter.buildMindMap(session))) clearMindMapDetails(mindMapNodeDetailText)
        }
    }

    private fun renderSummaryOverview(session: ClassSession) {
        val hasData = session.chapters.isNotEmpty() || session.summary.isNotBlank()
        summaryOverviewCard.visibility = if (hasData) View.VISIBLE else View.GONE
        if (!hasData) return

        val overviewTitle = session.courseTitle.ifBlank { "本节课堂" }
        summaryOverviewTitle.text = getString(R.string.summary_overview_label, overviewTitle)
        val stats = ArrayList<String>()
        stats.add("${session.chapters.size} 章节")
        stats.add("${session.segments.size} 段字幕")
        stats.add("${session.anchors.size} 处图/PPT")
        if (session.flashcards.isNotEmpty()) {
            stats.add("闪卡 ${session.flashcards.count { it.mastered }}/${session.flashcards.size}")
        }
        summaryOverviewStats.text = stats.joinToString(" · ")
    }

    private fun renderStudyDeck(session: ClassSession) {
        val cards = session.flashcards
        val questions = session.quizQuestions
        val masteredCount = cards.count { it.mastered }
        val answeredCount = questions.count { it.selectedIndex >= 0 }
        deckStatsText.text = getString(R.string.study_deck_stats, masteredCount, cards.size, answeredCount, questions.size)

        val key = "${session.id}|${cards.size}|${questions.size}|" +
            cards.joinToString(",") {
                "${it.id}:${if (it.mastered) 1 else 0}:${it.intervalDays}:${it.lastReviewedEpochDay}"
            } + "|" +
            questions.joinToString(",") { it.selectedIndex.toString() } + "|" +
            deckCardIndex + "|" + deckCardFlipped
        if (key == renderedDeckKey) return
        renderedDeckKey = key

        deckEmptyState.visibility = if (cards.isEmpty() && questions.isEmpty()) View.VISIBLE else View.GONE

        if (cards.isEmpty()) {
            flashcardSection.visibility = View.GONE
        } else {
            flashcardSection.visibility = View.VISIBLE
            deckCardIndex = deckCardIndex.coerceIn(0, cards.size - 1)
            val card = cards[deckCardIndex]
            flashcardFaceChip.text = if (deckCardFlipped) "背面 · 解答" else "正面 · 问题"
            flashcardContentText.text = if (deckCardFlipped) card.back else card.front
            val baseSource =
                if (card.sourceHint.isNotBlank()) "来源 · ${card.sourceHint}" else "来源 · 本节课堂"
            val todayEpochDay = LocalDate.now().toEpochDay()
            flashcardSourceText.text = if (card.lastReviewedEpochDay > 0L) {
                val percent = (SpacedRepetitionEngine.estimateRetention(card, todayEpochDay) * 100.0)
                    .toInt().coerceIn(0, 100)
                "$baseSource · 记忆保持率 $percent% · 间隔 ${card.intervalDays} 天"
            } else {
                baseSource
            }
            updateSm2RatingButtons(card, todayEpochDay)
            flashcardProgressText.text = getString(R.string.count_pair, deckCardIndex + 1, cards.size)
            flashcardMasterBtn.text = if (card.mastered) "已掌握" else "待复习"
            flashcardMasterBtn.setTextColor(
                ContextCompat.getColor(this, if (card.mastered) R.color.green else R.color.home_primary)
            )
        }

        renderQuizQuestions(session)
    }

    private fun updateSm2RatingButtons(card: CoreLogic.Flashcard, todayEpochDay: Long) {
        fcRateAgainBtn.text = getString(
            R.string.review_rating_stacked, getString(R.string.review_again), SpacedRepetitionEngine.previewIntervalLabel(card, SpacedRepetitionEngine.QUALITY_AGAIN, todayEpochDay)
        )
        fcRateHardBtn.text = getString(
            R.string.review_rating_stacked, getString(R.string.review_hard), SpacedRepetitionEngine.previewIntervalLabel(card, SpacedRepetitionEngine.QUALITY_HARD, todayEpochDay)
        )
        fcRateGoodBtn.text = getString(
            R.string.review_rating_stacked, getString(R.string.review_good), SpacedRepetitionEngine.previewIntervalLabel(card, SpacedRepetitionEngine.QUALITY_GOOD, todayEpochDay)
        )
        fcRateEasyBtn.text = getString(
            R.string.review_rating_stacked, getString(R.string.review_easy), SpacedRepetitionEngine.previewIntervalLabel(card, SpacedRepetitionEngine.QUALITY_EASY, todayEpochDay)
        )
    }

    private fun rateCurrentFlashcard(quality: Int) {
        val cur = LiveState.currentSession.value
        if (cur.flashcards.isEmpty()) return
        val index = deckCardIndex.coerceIn(0, cur.flashcards.size - 1)
        val card = cur.flashcards[index]
        val todayEpochDay = LocalDate.now().toEpochDay()
        val nextLabel = SpacedRepetitionEngine.previewIntervalLabel(card, quality, todayEpochDay)
        val updated = SpacedRepetitionEngine.applySm2(card, quality, todayEpochDay)
        val nextCards = cur.flashcards.toMutableList()
        nextCards[index] = updated
        val saved = repo.upsertSession(cur.copy(flashcards = nextCards))
        repo.recordReviewEvent(todayEpochDay)
        LiveState.currentSession.value = saved
        deckCardFlipped = false
        deckCardIndex = if (saved.flashcards.isEmpty()) 0 else (index + 1) % saved.flashcards.size
        renderedDeckKey = ""
        renderStudyDeck(saved)
        toast("已记录 · 下次复习：$nextLabel")
    }

    private fun renderQuizQuestions(session: ClassSession) {
        quizListLayout.removeAllViews()
        val questions = session.quizQuestions
        if (questions.isEmpty()) {
            quizHeaderLabel.visibility = View.GONE
            return
        }
        quizHeaderLabel.visibility = View.VISIBLE
        quizHeaderLabel.text = getString(R.string.quiz_question_count, questions.size)

        val letters = listOf("A", "B", "C", "D")
        val inkColor = ContextCompat.getColor(this, R.color.home_ink)
        val mutedColor = ContextCompat.getColor(this, R.color.home_muted)
        val greenColor = ContextCompat.getColor(this, R.color.green)
        val redColor = ContextCompat.getColor(this, R.color.red)

        questions.forEachIndexed { qIndex, question ->
            val block = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_input)
                setPadding(dpPx(11), dpPx(9), dpPx(11), dpPx(9))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dpPx(8)
                }
            }

            block.addView(TextView(this).apply {
                text = getString(R.string.numbered_item, qIndex + 1, question.question)
                textSize = 13f
                setTextColor(inkColor)
                setTypeface(null, android.graphics.Typeface.BOLD)
                setLineSpacing(0f, 1.35f)
            })

            val revealed = question.selectedIndex >= 0
            question.options.forEachIndexed { oIndex, option ->
                val isCorrect = oIndex == question.correctIndex
                val isPicked = oIndex == question.selectedIndex
                val fillColor = when {
                    revealed && isCorrect -> tintColor(R.color.green, 46)
                    revealed && isPicked -> tintColor(R.color.red, 46)
                    else -> Color.TRANSPARENT
                }
                val labelColor = when {
                    revealed && isCorrect -> greenColor
                    revealed && isPicked -> redColor
                    else -> mutedColor
                }
                val letter = letters.getOrNull(oIndex) ?: "•"
                block.addView(TextView(this).apply {
                    text = getString(R.string.quiz_option_label, letter, option)
                    textSize = 12.5f
                    setTextColor(if (revealed && (isCorrect || isPicked)) labelColor else inkColor)
                    setLineSpacing(0f, 1.3f)
                    background = GradientDrawable().apply {
                        setColor(fillColor)
                        cornerRadius = dpPx(9).toFloat()
                    }
                    setPadding(dpPx(8), dpPx(6), dpPx(8), dpPx(6))
                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                    lp.topMargin = dpPx(5)
                    layoutParams = lp
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { selectQuizOption(qIndex, oIndex) }
                })
            }

            if (revealed) {
                val correctLetter = letters.getOrNull(question.correctIndex) ?: "?"
                val verdict = if (question.selectedIndex == question.correctIndex) {
                    "✓ 回答正确"
                } else {
                    "✗ 正确答案是 $correctLetter"
                }
                val detail = if (question.explanation.isNotBlank()) " · ${question.explanation}" else ""
                block.addView(TextView(this).apply {
                    text = getString(R.string.quiz_verdict_detail, verdict, detail)
                    textSize = 12f
                    setTextColor(if (question.selectedIndex == question.correctIndex) greenColor else redColor)
                    setLineSpacing(0f, 1.32f)
                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                    lp.topMargin = dpPx(7)
                    layoutParams = lp
                })
            }

            quizListLayout.addView(block)
        }
    }

    private fun selectQuizOption(questionIndex: Int, optionIndex: Int) {
        val cur = LiveState.currentSession.value
        if (questionIndex !in cur.quizQuestions.indices) return
        val next = cur.quizQuestions.toMutableList()
        val question = next[questionIndex]
        next[questionIndex] = question.copy(selectedIndex = optionIndex)
        val saved = repo.upsertSession(cur.copy(quizQuestions = next))
        LiveState.currentSession.value = saved
        renderedDeckKey = ""
        renderStudyDeck(saved)
    }

    private fun toggleFlashcardFace() {
        deckCardFlipped = !deckCardFlipped
        renderedDeckKey = ""
        renderStudyDeck(LiveState.currentSession.value)
    }

    private fun stepFlashcard(delta: Int) {
        val cards = LiveState.currentSession.value.flashcards
        if (cards.isEmpty()) return
        deckCardIndex = ((deckCardIndex + delta) % cards.size + cards.size) % cards.size
        deckCardFlipped = false
        renderedDeckKey = ""
        renderStudyDeck(LiveState.currentSession.value)
    }

    private fun toggleFlashcardMastered() {
        val cur = LiveState.currentSession.value
        if (cur.flashcards.isEmpty()) return
        val index = deckCardIndex.coerceIn(0, cur.flashcards.size - 1)
        val next = cur.flashcards.toMutableList()
        next[index] = next[index].copy(mastered = !next[index].mastered)
        val saved = repo.upsertSession(cur.copy(flashcards = next))
        LiveState.currentSession.value = saved
        renderedDeckKey = ""
        renderStudyDeck(saved)
    }

    private fun runGenerateDeck() {
        currentConfig = repo.loadConfig()
        if (currentConfig.apiKey.isBlank()) {
            toast("请先在「设置」页配置阿里云 API Key")
            switchTab("settings")
            return
        }
        val cur = LiveState.currentSession.value
        if (cur.summary.isBlank() && cur.segments.isEmpty() && cur.chapters.isEmpty() && cur.anchors.isEmpty()) {
            toast("请先录制课堂、抓拍 PPT 或生成纪要，再生成闪卡")
            return
        }
        generateDeckBtn.isEnabled = false
        generateDeckBtn.text = "✨ 生成中..."
        val sessionId = cur.id
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                DashScopeClient.generateStudyDeck(currentConfig, cur)
            }
            generateDeckBtn.isEnabled = true
            generateDeckBtn.text = "✨ 生成闪卡与自测"
            res.onSuccess { deck ->
                if (LiveState.currentSession.value.id != sessionId) return@onSuccess
                val latest = LiveState.currentSession.value
                deckCardIndex = 0
                deckCardFlipped = false
                val saved = repo.upsertSession(
                    latest.copy(flashcards = deck.flashcards, quizQuestions = deck.quizQuestions)
                )
                LiveState.currentSession.value = saved
                renderedDeckKey = ""
                renderStudyDeck(saved)
                toast("已生成 ${deck.flashcards.size} 张闪卡与 ${deck.quizQuestions.size} 道自测")
            }.onFailure { err ->
                toast("生成失败：${err.message}")
            }
        }
    }

    private fun tintColor(resId: Int, alpha: Int): Int {
        val color = ContextCompat.getColor(this, resId)
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun markConfusedOffline() {
        val cur = LiveState.currentSession.value
        val timeSec = cur.segments.lastOrNull()?.timeSec ?: 0
        val label = CoreLogic.formatClock(timeSec)
        val anchor = VisualAnchor(
            id = "anc-${System.currentTimeMillis()}",
            timeSec = timeSec,
            timeLabel = label,
            kind = "confused_mark",
            imagePath = "",
            caption = "没听懂 · 待课后重点拆解",
            linkedTranscript = CoreLogic.findSurroundingTranscript(cur.segments, timeSec)
        )
        val saved = repo.upsertSession(cur.copy(anchors = listOf(anchor) + cur.anchors))
        LiveState.currentSession.value = saved
        toast("已标记不懂时刻 @ $label")
    }

    private fun selectThemeMode(mode: String) {
        saveSettingsFromViews()
        val cfg = repo.loadConfig().copy(themeMode = mode)
        repo.saveConfig(cfg)
        currentConfig = cfg
        refreshThemeButtons(mode)
        applyThemeMode(mode)
        toast("外观主题已切换")
    }

    private fun applySegmentPills(buttons: Map<String, TextView>, selectedKey: String) {
        val selectedText = ContextCompat.getColor(this, R.color.primary_dark)
        val mutedText = ContextCompat.getColor(this, R.color.home_muted)
        buttons.forEach { (key, btn) ->
            val selected = key == selectedKey
            btn.setBackgroundResource(if (selected) R.drawable.bg_segment_active else 0)
            btn.setTextColor(if (selected) selectedText else mutedText)
        }
    }

    private fun refreshThemeButtons(mode: String) {
        applySegmentPills(
            mapOf(
                CoreLogic.THEME_SYSTEM to themeSystemBtn,
                CoreLogic.THEME_LIGHT to themeLightBtn,
                CoreLogic.THEME_DARK to themeDarkBtn
            ),
            mode
        )
    }

    private fun renderQaHistory(session: ClassSession) {
        val qaKey = "${session.id}:${session.qaHistory.size}:${session.qaHistory.lastOrNull()?.id.orEmpty()}"
        if (qaKey == renderedQaKey) return
        renderedQaKey = qaKey

        qaHistoryLayout.removeAllViews()
        if (session.qaHistory.isEmpty()) return

        for (msg in session.qaHistory.takeLast(8)) {
            val isUser = msg.role == "user"
            val bubble = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    setColor(
                        ContextCompat.getColor(
                            this@MainActivity,
                            if (isUser) R.color.home_mint else R.color.home_card
                        )
                    )
                    cornerRadius = dpPx(12).toFloat()
                    setStroke(dpPx(1), ContextCompat.getColor(this@MainActivity, R.color.home_border))
                }
                setPadding(dpPx(10), dpPx(8), dpPx(10), dpPx(8))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dpPx(7)
                    if (isUser) marginStart = dpPx(28) else marginEnd = dpPx(12)
                }
            }
            bubble.addView(TextView(this).apply {
                text = if (isUser) "你 · ${msg.timeLabel}" else "课堂助教 · ${msg.timeLabel}"
                textSize = 11f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.home_muted))
                setTypeface(null, android.graphics.Typeface.BOLD)
            })
            if (isUser) {
                bubble.addView(TextView(this).apply {
                    text = msg.content
                    textSize = 13.5f
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.home_ink))
                    setPadding(0, dpPx(3), 0, 0)
                })
            } else {
                val replyBox = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, dpPx(2), 0, 0)
                }
                MarkdownNoteRenderer.render(this, replyBox, msg.content, emptyPlaceholder = "")
                bubble.addView(replyBox)
            }
            qaHistoryLayout.addView(bubble)
        }
    }

    private fun renderKnowledgeMap(session: ClassSession) {
        if (topicSession === session) return
        topicSession = session
        val topics = ClassroomTopics.forSession(session)
        knowledgeSourceText.text = if (topics.isEmpty()) {
            "概率论示例 · 点按知识点查看"
        } else {
            "本节复盘 · 点按知识点查看来源"
        }
        val items = topics.ifEmpty { ClassroomTopics.examples }
        if (items == displayedTopics) return
        displayedTopics = items
        knowledgeMap.setTopics(items.map { it.title }) { index ->
            showTopicSheet(items[index])
        }
    }

    private fun showTopicSheet(topic: ClassroomTopics.Topic) {
        val sheet = BottomSheetDialog(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_card)
            setPadding(dpPx(18), dpPx(16), dpPx(18), dpPx(16))
        }

        content.addView(TextView(this).apply {
            text = topic.title
            textSize = 17f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.home_ink))
            setTypeface(null, android.graphics.Typeface.BOLD)
        })

        content.addView(TextView(this).apply {
            text = getString(R.string.topic_source_label, topic.source)
            textSize = 11f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.home_primary))
            setTypeface(null, android.graphics.Typeface.BOLD)
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_home_badge)
            setPadding(dpPx(8), dpPx(3), dpPx(8), dpPx(3))
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = dpPx(8)
            layoutParams = lp
        })

        val detailBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = dpPx(10)
            layoutParams = lp
        }
        MarkdownNoteRenderer.render(
            context = this,
            container = detailBox,
            markdown = topic.detail,
            emptyPlaceholder = "课堂未提及更多细节"
        )
        content.addView(detailBox)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = dpPx(14)
            layoutParams = lp
        }
        val deepBtn = MaterialButton(this).apply {
            text = "🧠 启发式深挖"
            textSize = 13f
            backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this@MainActivity, R.color.home_primary)
            )
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.surface))
            cornerRadius = dpPx(12)
            insetTop = 0
            insetBottom = 0
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                sheet.dismiss()
                deepDiveTopic(topic)
            }
        }
        val closeBtn = MaterialButton(
            this,
            null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = "关闭"
            textSize = 13f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.home_primary))
            insetTop = 0
            insetBottom = 0
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.marginStart = dpPx(8)
            layoutParams = lp
            setOnClickListener { sheet.dismiss() }
        }
        btnRow.addView(deepBtn)
        btnRow.addView(closeBtn)
        content.addView(btnRow)

        val scroll = ScrollView(this).apply {
            addView(content)
        }
        sheet.setContentView(scroll)
        sheet.show()
    }

    private fun deepDiveTopic(topic: ClassroomTopics.Topic) {
        switchTab("listen")
        switchSubTab("summary")
        setQaMode(CoreLogic.QA_MODE_SOCRATIC)
        qaInput.setText(getString(R.string.topic_qa_prompt, topic.title))
        runAskOrEdit()
    }

    private fun choosePdf() {
        if (importingPdf) return toast("课件正在导入，请稍候")
        pickPdfLauncher.launch(arrayOf("application/pdf"))
    }

    private fun importPdfFromUri(uri: Uri) {
        if (importingPdf) return
        val target = LiveState.currentSession.value
        importingPdf = true
        pdfCoursewareBtn.isEnabled = false
        replacePdfBtn.isEnabled = false
        lifecycleScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    val name = runCatching {
                        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                            ?.use { if (it.moveToFirst()) it.getString(0) else null }
                    }.getOrNull().orEmpty().substringAfterLast('/').substringAfterLast('\\')
                        .filterNot { it.isISOControl() }.trim().ifBlank { "课堂课件.pdf" }
                    val safeName = PdfSlideSyncEngine.buildSafePdfFileName(name, target.id)
                    // Never overwrite the current document while validating a replacement.
                    val file = File.createTempFile(safeName.removeSuffix(".pdf") + "-", ".pdf", repo.pdfsDir())
                    var committed = false
                    try {
                        val stream = contentResolver.openInputStream(uri) ?: throw IOException()
                        stream.use { input ->
                            file.outputStream().use { output ->
                                PdfFiles.copyLimited(input, output) { ensureActive() }
                            }
                        }
                        val count = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                            PdfRenderer(fd).use { it.pageCount }
                        }
                        require(count > 0)
                        val oldFile = repo.localPdf(target.pdfPath)
                        val sameDocument = if (oldFile != null) {
                            PdfFiles.sameContent(oldFile, file)
                        } else {
                            // The JSON backup may have been restored without the PDF itself.
                            target.pdfTitle == name && target.pdfPageCount == count
                        }
                        ensureActive()
                        val updated = repo.updateSessionById(target.id) { latest ->
                            if (LiveState.currentSession.value.id != target.id || latest.pdfPath != target.pdfPath) {
                                throw CancellationException("课堂或课件已切换")
                            }
                            PdfSlideSyncEngine.attachDocument(latest, file.absolutePath, name, count, sameDocument)
                        } ?: throw CancellationException("课堂已切换")
                        committed = true
                        repo.removeUnusedPdf(target.pdfPath)
                        updated
                    } finally {
                        if (!committed) file.delete()
                    }
                }
                if (LiveState.currentSession.value.id == saved.id) {
                    switchTab("listen")
                    switchSubTab("anchors")
                    openPdfCourseware(saved, 1)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: PdfFiles.TooLarge) {
                toast("PDF 超过 40 MB，请压缩或拆分后再导入")
            } catch (_: Exception) {
                toast("无法导入，请检查 PDF 是否完整、未加密，以及设备剩余空间")
            } finally {
                importingPdf = false
                pdfCoursewareBtn.isEnabled = true
                replacePdfBtn.isEnabled = true
            }
        }
    }

    private fun pdfTimeSec(session: ClassSession): Int {
        if (LiveState.isListening.value) return LiveState.elapsedSec.value
        if (loadedAudioPath == session.audioPath) {
            runCatching { mediaPlayer?.currentPosition }.getOrNull()?.let { return it / 1000 }
        }
        return session.segments.lastOrNull()?.timeSec ?: 0
    }

    private fun openPdfCourseware(session: ClassSession, requestedPage: Int? = null) {
        if (pdfDialog != null || isFinishing || isDestroyed) return
        val file = repo.localPdf(session.pdfPath)
        if (file == null) {
            toast("本机未找到课件，请重新导入 PDF")
            choosePdf()
            return
        }
        val initial = requestedPage
            ?: PdfSlideSyncEngine.findActivePageForTime(session.anchors, pdfTimeSec(session)) ?: 1
        pdfDialog = PdfCoursewareDialog(
            this, session, file, initial,
            followPlayback = requestedPage == null,
            onAnchorPage = { page, bitmap, isAuto -> anchorPdfPage(session, page, bitmap, isAuto) },
            onAnnotatePage = { page, bitmap ->
                anchorPdfPage(session, page, bitmap, isAuto = false)?.let { openBoardAnnotate(it) }
            },
            onOpenConvolution = { page, bitmap ->
                val current = LiveState.currentSession.value
                val time = current.anchors.firstOrNull { it.kind == "pdf_page" && it.pageNum == page }?.timeSec
                    ?: pdfTimeSec(current)
                val snapshot = withContext(Dispatchers.IO) {
                    val temp = File(cacheDir, "pdf_convolution.jpg")
                    temp.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 94, it)) }
                    temp
                }
                convolutionLauncher.launch(Intent(this, ConvolutionActivity::class.java).apply {
                    putExtra(ConvolutionActivity.EXTRA_BOARD, snapshot.absolutePath)
                    putExtra(ConvolutionActivity.EXTRA_SOURCE, "${session.pdfTitle} · P.$page")
                    putExtra(ConvolutionActivity.EXTRA_SESSION_ID, session.id)
                    if (hasLocalAudio(current) && !LiveState.isListening.value) {
                        putExtra(ConvolutionActivity.EXTRA_REPLAY_TIME, time)
                    }
                })
            },
            onSeekToTime = ::seekAndPlayAudio,
            onTogglePlayback = ::toggleAudioPlayPause,
            onClosed = {
                pdfDialog = null
                if (!isFinishing && !isDestroyed) renderAnchorsList(LiveState.currentSession.value)
            }
        ).also { it.show() }
    }

    private fun saveCaptureBitmap(bitmap: Bitmap): File =
        repo.saveBitmapAsJpeg(bitmap, "pdf_${UUID.randomUUID()}", maxSide = 1800, quality = 92)

    private suspend fun anchorPdfPage(
        session: ClassSession,
        pageNum: Int,
        renderedBitmap: Bitmap,
        isAuto: Boolean
    ): VisualAnchor? {
        val timeSec = pdfTimeSec(LiveState.currentSession.value)
        val label = CoreLogic.formatClock(timeSec)
        val mark = withContext(Dispatchers.IO) {
            val snapshot = saveCaptureBitmap(renderedBitmap)
            var committed = false
            try {
                ensureActive()
                val anchor = VisualAnchor(
                    id = "anc-${UUID.randomUUID()}", timeSec = timeSec, timeLabel = label,
                    kind = "pdf_page", imagePath = snapshot.absolutePath, pageNum = pageNum
                )
                val updated = repo.updateSessionById(session.id) { latest ->
                    if (LiveState.currentSession.value.id != session.id || latest.pdfPath != session.pdfPath) {
                        throw CancellationException("课件已切换")
                    }
                    if (isAuto && (!LiveState.isListening.value ||
                            !PdfSlideSyncEngine.shouldAutoAnchor(pageNum, latest.pdfPageCount, timeSec, latest.anchors))
                    ) throw CancellationException("已停止听课或该页已锚定")
                    val linked = CoreLogic.findSurroundingTranscript(latest.segments, timeSec)
                    latest.copy(anchors = listOf(anchor.copy(linkedTranscript = linked)) + latest.anchors)
                } ?: return@withContext null
                committed = true
                updated.anchors.first()
            } finally {
                if (!committed) snapshot.delete()
            }
        } ?: return null
        LiveState.latestCaption.value = "✓ PDF P.$pageNum 已锚定 @ $label"
        if (!isAuto) toast("已锚定 P.$pageNum · $label")
        return mark
    }

    private fun renderAnchorsList(session: ClassSession) {
        // Avoid decoding the entire hidden thumbnail list on every automatic page mark.
        if (pdfDialog?.isShowing == true) return
        val anchors = session.anchors
        val hasAudio = hasLocalAudio(session)
        val hasPdf = session.pdfPath.isNotBlank()
        pdfCoursewareBtn.text = if (hasPdf) "📄 打开 PDF 对照台" else "📄 导入 PDF 课件"
        replacePdfBtn.visibility = if (hasPdf) View.VISIBLE else View.GONE
        anchorsHeaderLabel.text = getString(R.string.anchor_count_heading, anchors.size)
        val key = "${session.id}|$hasAudio|${session.pdfPath}|" + anchors.joinToString("|") {
            "${it.id}:${it.kind}:${it.pageNum}:${it.caption.length}:${it.linkedTranscript.length}"
        }
        if (key == renderedAnchorsKey) return
        renderedAnchorsKey = key

        anchorsListLayout.removeAllViews()
        if (anchors.isEmpty()) {
            anchorsEmptyState.visibility = View.VISIBLE
            return
        }
        anchorsEmptyState.visibility = View.GONE

        for (anc in anchors) {
            val row = LinearLayout(this).apply {
                tag = anc.id
                orientation = LinearLayout.VERTICAL
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_input)
                setPadding(24, 20, 24, 20)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.bottomMargin = 18
                layoutParams = lp
            }

            val top = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }

            if (anc.imagePath.isNotBlank() && File(anc.imagePath).exists()) {
                val thumbBmp = decodeSampledBitmap(anc.imagePath, maxSide = 320)
                if (thumbBmp != null) {
                    val iv = ImageView(this).apply {
                        setImageBitmap(thumbBmp)
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        val ilp = LinearLayout.LayoutParams(190, 140)
                        ilp.marginEnd = 20
                        layoutParams = ilp
                        isClickable = true
                        isFocusable = true
                        setOnClickListener { openBoardAnnotate(anc) }
                    }
                    top.addView(iv)
                }
            }

            val infoCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            infoCol.addView(TextView(this).apply {
                text = getString(R.string.anchor_time_label, CoreLogic.anchorLabel(anc), anc.timeLabel)
                textSize = 13.5f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.primary))
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            infoCol.addView(TextView(this).apply {
                text = if (anc.caption.isNotBlank()) anc.caption else "（待 AI 识图：点下方「识图」或总结时自动识别）"
                textSize = 12.5f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
                setPadding(0, 6, 0, 0)
            })
            top.addView(infoCol)
            row.addView(top)

            if (anc.linkedTranscript.isNotBlank()) {
                row.addView(TextView(this).apply {
                    text = getString(R.string.anchor_transcript_label, anc.linkedTranscript)
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.muted))
                    setPadding(0, 10, 0, 0)
                })
            }

            val btnBar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 10, 0, 0)
            }
            if (hasAudio) {
                val playBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = "▶ 回听"
                    textSize = 11.5f
                    setOnClickListener { seekAndPlayAudio(anc.timeSec) }
                }
                btnBar.addView(playBtn)
                btnBar.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(10, 1) })
                btnBar.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = "🔁 精听"
                    textSize = 11.5f
                    setOnClickListener { playAnchorLoop(anc.timeSec) }
                }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dpPx(5) })
            }
            if (anc.imagePath.isNotBlank()) {
                val ocrBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = if (anc.caption.isBlank()) "🔍 AI识图" else "🔄 重新识图"
                    textSize = 11.5f
                    setOnClickListener { analyzeAnchorManually(anc) }
                }
                btnBar.addView(ocrBtn)
                if (File(anc.imagePath).exists()) {
                    btnBar.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(10, 1) })
                    val annotateBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                        text = "✏️ 批注"
                        textSize = 11.5f
                        setTextColor(ContextCompat.getColor(this@MainActivity, R.color.home_primary))
                        setOnClickListener { openBoardAnnotate(anc) }
                    }
                    btnBar.addView(annotateBtn)
                    if (anc.kind in setOf("camera_photo", "gallery_photo", "screen_ppt")) {
                        btnBar.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                            text = "📐 矫正增强"
                            textSize = 11.5f
                            setOnClickListener { correctBoard(anc) }
                        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dpPx(5) })
                    }
                }
                btnBar.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(14, 1) })
            }
            val delBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "移除"
                textSize = 11.5f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.red))
                setOnClickListener {
                    val cur = LiveState.currentSession.value
                    val next = cur.copy(anchors = cur.anchors.filter { it.id != anc.id })
                    LiveState.currentSession.value = repo.upsertSession(next)
                }
            }
            btnBar.addView(delBtn)
            row.addView(HorizontalScrollView(this).apply { addView(btnBar) })
            if (anc.kind == "pdf_page" && anc.pageNum > 0) {
                row.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = "📄 打开对应页"
                    setOnClickListener { openPdfCourseware(LiveState.currentSession.value, anc.pageNum) }
                })
            }
            if (anc.imagePath.isNotBlank() && File(anc.imagePath).isFile) {
                row.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = "用这页板书做卷积实验"
                    setOnClickListener {
                        convolutionLauncher.launch(Intent(this@MainActivity, ConvolutionActivity::class.java).apply {
                            putExtra(ConvolutionActivity.EXTRA_BOARD, anc.imagePath)
                            putExtra(ConvolutionActivity.EXTRA_SOURCE, "${session.courseTitle} · ${anc.timeLabel}")
                            putExtra(ConvolutionActivity.EXTRA_SESSION_ID, session.id)
                            if (hasAudio && !LiveState.isListening.value) {
                                putExtra(ConvolutionActivity.EXTRA_REPLAY_TIME, anc.timeSec)
                            }
                        })
                    }
                })
            }

            anchorsListLayout.addView(row)
        }
    }

    private fun openBoardAnnotate(anc: VisualAnchor) {
        if (anc.imagePath.isBlank() || !File(anc.imagePath).exists()) {
            toast("图片文件不存在，无法批注")
            return
        }
        BoardAnnotateDialog.show(
            this,
            anc.imagePath,
            "${CoreLogic.anchorLabel(anc)} · ${anc.timeLabel}"
        ) {
            refreshBoardThumbnails()
            toast("已保存板书批注")
        }
    }

    private fun launchCameraCapture() {
        val rawFile = File(cacheDir, "cam_${System.currentTimeMillis()}.jpg")
        pendingCameraFile = rawFile
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", rawFile)
        takePictureLauncher.launch(uri)
    }

    private fun refreshBoardThumbnails() {
        renderedAnchorsKey = ""
        renderedChaptersKey = ""
        renderAnchorsList(LiveState.currentSession.value)
        renderChaptersList(LiveState.currentSession.value)
    }

    private fun showScanner(
        load: () -> Bitmap?,
        save: suspend (source: Bitmap, output: Bitmap) -> Unit
    ) {
        val sessionId = LiveState.currentSession.value.id
        lifecycleScope.launch {
            val source = withContext(Dispatchers.IO) { load() }
            if (source == null) {
                toast("读取图片失败")
                return@launch
            }
            if (isFinishing || isDestroyed || LiveState.currentSession.value.id != sessionId) return@launch
            boardScanner?.dismiss()
            boardScanner = BoardScannerDialog(this@MainActivity, source) { output ->
                check(LiveState.currentSession.value.id == sessionId)
                save(source, output)
            }.also { scanner ->
                scanner.setOnDismissListener { if (boardScanner === scanner) boardScanner = null }
                scanner.show()
            }
        }
    }

    private fun scanNewBoard(kind: String, load: () -> Bitmap?) {
        val cur = LiveState.currentSession.value
        // Capture the timestamp before the user spends time adjusting corners.
        val timeSec = if (LiveState.isListening.value) LiveState.elapsedSec.value
            else cur.segments.lastOrNull()?.timeSec ?: 0
        showScanner(load) { _, output ->
            val file = withContext(Dispatchers.IO) {
                repo.saveBitmapAsJpeg(output, kind.substringBefore('_'), maxSide = 1800, quality = 92)
            }
            if (LiveState.currentSession.value.id == cur.id) {
                attachVisualAnchor(file, kind, timeSec)
            } else {
                file.delete()
                toast("课节已切换，未添加图片")
            }
        }
    }

    private fun correctBoard(anchor: VisualAnchor) {
        val file = File(anchor.imagePath)
        showScanner({ decodeSampledBitmap(file.absolutePath, 1800) }) { source, output ->
            // Skipping an existing capture must leave the original JPEG byte-for-byte intact.
            if (source !== output) {
                withContext(Dispatchers.IO) {
                    check(file.isFile && file.canonicalFile.parentFile == repo.capturesDir().canonicalFile)
                    val temp = File.createTempFile("board_", ".tmp", file.parentFile)
                    try {
                        temp.outputStream().use { stream ->
                            check(output.compress(Bitmap.CompressFormat.JPEG, 92, stream))
                            stream.fd.sync()
                        }
                        ensureActive()
                        Files.move(temp.toPath(), file.toPath(),
                            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    } finally {
                        temp.delete()
                    }
                }
                refreshBoardThumbnails()
                toast("已保存矫正后的板书")
            }
        }
    }

    private fun attachVisualAnchor(imageFile: File, kind: String, timeSec: Int) {
        val cur = LiveState.currentSession.value
        val label = CoreLogic.formatClock(timeSec)
        val linked = CoreLogic.findSurroundingTranscript(cur.segments, timeSec)
        val anchor = VisualAnchor(
            id = "anc-${System.currentTimeMillis()}",
            timeSec = timeSec,
            timeLabel = label,
            kind = kind,
            imagePath = imageFile.absolutePath,
            caption = "",
            linkedTranscript = linked
        )
        val saved = repo.upsertSession(cur.copy(anchors = listOf(anchor) + cur.anchors))
        LiveState.currentSession.value = saved
        LiveState.latestCaption.value = "✓ 已绑定${CoreLogic.anchorKindLabel(kind)} @ $label"
        switchSubTab("anchors")
        toast("已锚定至 $label")
        analyzeAnchorManually(anchor, silentWhenNoKey = true)
    }

    private fun analyzeAnchorManually(anchor: VisualAnchor, silentWhenNoKey: Boolean = false) {
        currentConfig = repo.loadConfig()
        if (currentConfig.apiKey.isBlank()) {
            if (!silentWhenNoKey) {
                toast("请先在「设置」页配置阿里云 API Key")
                switchTab("settings")
            }
            return
        }
        val f = File(anchor.imagePath)
        if (!f.exists()) {
            toast("图片文件不存在")
            return
        }
        val sessionId = LiveState.currentSession.value.id
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                DashScopeClient.analyzeImage(currentConfig, f.readBytes(), anchor.kind)
            }
            res.onSuccess { caption ->
                if (caption.isNotBlank()) {
                    repo.updateSessionById(sessionId) { latest ->
                        latest.copy(anchors = latest.anchors.map {
                            if (it.id == anchor.id) it.copy(caption = caption) else it
                        })
                    }
                    if (!silentWhenNoKey) toast("识图完成")
                }
            }.onFailure { err ->
                if (!silentWhenNoKey) toast("识图失败：${err.message}")
            }
        }
    }

    private fun decodeSampledBitmap(path: String, maxSide: Int): Bitmap? =
        decodeOrientedBitmap(contentResolver, Uri.fromFile(File(path)), maxSide)

    private fun decodeSampledBitmapFromUri(uri: Uri, maxSide: Int = 1800): Bitmap? =
        decodeOrientedBitmap(contentResolver, uri, maxSide)

    private fun sendServiceAction(action: String) {
        val intent = Intent(this, ListenForegroundService::class.java).apply { this.action = action }
        startService(intent)
    }

    private fun switchSubTab(sub: String) {
        activeSubTab = sub
        subPanelTranscript.visibility = if (sub == "transcript") View.VISIBLE else View.GONE
        subPanelChapters.visibility = if (sub == "chapters") View.VISIBLE else View.GONE
        subPanelAnchors.visibility = if (sub == "anchors") View.VISIBLE else View.GONE
        subPanelSummary.visibility = if (sub == "summary") View.VISIBLE else View.GONE

        applySegmentPills(
            mapOf(
                "transcript" to subTabTranscriptBtn,
                "chapters" to subTabChaptersBtn,
                "anchors" to subTabAnchorsBtn,
                "summary" to subTabSummaryBtn
            ),
            sub
        )
    }

    private fun setSummaryViewMode(mode: String) {
        summaryViewMode = mode
        summaryDocContainer.visibility = if (mode == "doc") View.VISIBLE else View.GONE
        summaryMindContainer.visibility = if (mode == "mind") View.VISIBLE else View.GONE
        summaryDeckContainer.visibility = if (mode == "deck") View.VISIBLE else View.GONE
        applySegmentPills(
            mapOf(
                "doc" to summaryModeDocBtn,
                "mind" to summaryModeMindBtn,
                "deck" to summaryModeDeckBtn
            ),
            mode
        )
        if (mode == "mind" && mindMapView.setMindNode(NoteFormatter.buildMindMap(LiveState.currentSession.value))) {
            clearMindMapDetails(mindMapNodeDetailText)
        }
        if (mode == "deck") {
            renderedDeckKey = ""
            renderStudyDeck(LiveState.currentSession.value)
        }
    }

    private fun setQaMode(mode: String) {
        qaMode = mode
        applySegmentPills(
            mapOf(
                CoreLogic.QA_MODE_ASK to qaModeAskBtn,
                CoreLogic.QA_MODE_SOCRATIC to qaModeSocraticBtn,
                CoreLogic.QA_MODE_EDIT to qaModeEditBtn
            ),
            mode
        )
        qaInput.hint = when (mode) {
            CoreLogic.QA_MODE_EDIT -> "输入修改要求（如：把命令总结得更精简，增加易错点对比）"
            CoreLogic.QA_MODE_SOCRATIC -> "说说哪里没想通（如：为什么这里要换元？）"
            else -> "向本课提问（如：为什么需要 .PHONY？）"
        }
    }

    private fun showSummaryTemplateDialog() {
        val cur = LiveState.currentSession.value
        val labels = CoreLogic.ALL_TEMPLATES.map { CoreLogic.templateLabel(it) }.toTypedArray()
        val checked = CoreLogic.ALL_TEMPLATES.indexOf(cur.summaryTemplate).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("选择 AI 纪要模板")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                val chosen = CoreLogic.ALL_TEMPLATES[which]
                val saved = repo.upsertSession(cur.copy(summaryTemplate = chosen))
                LiveState.currentSession.value = saved
                dialog.dismiss()
                toast("已切换为「${CoreLogic.templateLabel(chosen)}」模板，点「生成课堂融合纪要」生效")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun clearMindMapDetails(detail: TextView) {
        detail.text = "点击节点查看全文；再次点击同一分支可折叠或展开。"
        detail.setOnClickListener(null)
        detail.isClickable = false
        (detail.parent as? ScrollView)?.scrollTo(0, 0)
    }

    private fun bindMindMapDetails(
        map: MindMapView,
        detail: TextView,
        sessionProvider: () -> ClassSession,
        onNavigate: () -> Unit = {}
    ) {
        detail.textSize = 12f
        detail.setTextColor(getColor(R.color.home_ink))
        detail.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        clearMindMapDetails(detail)
        map.onNodeTapped = { node, depth, collapsed ->
            val session = sessionProvider()
            val title = node.fullTitle
            val linked = node.anchorId != null || node.chapterId != null
            val stamp = if (linked) null else MIND_TIMESTAMP.find(title)
            val explicitSec = stamp?.let { match ->
                match.groupValues[1].toIntOrNull()?.let { minutes ->
                    (minutes * 60L + match.groupValues[2].toInt()).takeIf { it <= Int.MAX_VALUE }?.toInt()
                }
            }
            val plainTitle = title.trim()
            val namedAnchor = if (linked) {
                session.anchors.firstOrNull { it.id == node.anchorId }
            } else if (depth == 0) null else session.anchors.firstOrNull {
                val label = NoteFormatter.stripMarkdown(it.caption.ifBlank { CoreLogic.anchorKindLabel(it.kind) })
                plainTitle == label || plainTitle == "[${it.timeLabel}] $label"
            }
            val chapter = if (linked) {
                session.chapters.firstOrNull { it.id == node.chapterId }
            } else if (depth != 0 && namedAnchor == null) {
                session.chapters.firstOrNull {
                    plainTitle == NoteFormatter.stripMarkdown(it.title) || plainTitle == "[${it.timeRangeLabel}] ${it.title}"
                } ?: if (explicitSec != null) session.chapters.firstOrNull { it.startSec == explicitSec } else null
            } else null
            val anchor = namedAnchor ?: explicitSec?.let { sec -> session.anchors.firstOrNull { it.timeSec == sec } }
            val targetSec = explicitSec ?: chapter?.startSec ?: anchor?.timeSec
            val current = LiveState.currentSession.value.id == session.id
            val listening = LiveState.isListening.value
            val replaySec = targetSec?.takeIf { current && !listening && hasLocalAudio(session) }
            val destination = when {
                chapter != null -> "chapters"
                anchor != null -> "anchors"
                else -> null
            }
            val jumpLabel = when {
                replaySec != null -> "点击回听 ${CoreLogic.formatClock(replaySec)}"
                current && destination == "chapters" -> "点击查看对应章节"
                current && destination == "anchors" -> "点击查看对应锚点"
                targetSec != null && listening -> "录音结束后可按 ${CoreLogic.formatClock(targetSec)} 回听"
                targetSec != null -> "时间 ${CoreLogic.formatClock(targetSec)} · 暂无本地录音"
                else -> null
            }
            val branchLabel = when (collapsed) {
                true -> "分支已折叠 · 再点展开"
                false -> "分支已展开 · 再点折叠"
                null -> null
            }
            detail.text = listOfNotNull(title, branchLabel, jumpLabel).joinToString("\n")
            (detail.parent as? ScrollView)?.scrollTo(0, 0)
            detail.setOnClickListener(null)
            detail.isClickable = false
            if (current && (replaySec != null || destination != null)) {
                detail.setOnClickListener {
                    if (LiveState.currentSession.value.id != session.id) {
                        toast("课节已切换，请重新选择节点")
                        return@setOnClickListener
                    }
                    onNavigate()
                    if (replaySec != null) {
                        seekAndPlayAudio(replaySec)
                        if (!LiveState.isListening.value) audioPlayerCard.requestRectangleOnScreen(
                            Rect(0, 0, audioPlayerCard.width, audioPlayerCard.height), false
                        )
                    } else if (destination != null) {
                        switchSubTab(destination)
                        val list = if (destination == "chapters") chaptersListLayout else anchorsListLayout
                        val view = list.findViewWithTag<View>(chapter?.id ?: anchor?.id)
                        view?.post { view.requestRectangleOnScreen(Rect(0, 0, view.width, view.height), false) }
                    }
                }
            }
        }
    }

    private fun openFullscreenMindMap() {
        val session = LiveState.currentSession.value
        val dialog = Dialog(this, R.style.Theme_ClassRadar)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.home_chrome))
        }
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpPx(14), dpPx(12), dpPx(14), dpPx(10))
        }
        val title = TextView(this).apply {
            text = getString(R.string.mind_map_title, session.courseTitle.ifBlank { "课堂" })
            textSize = 16f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.home_ink))
            setTypeface(null, android.graphics.Typeface.BOLD)
            maxLines = 1
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val fullMind = MindMapView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            setMindNode(NoteFormatter.buildMindMap(session))
        }
        val detail = TextView(this).apply { setPadding(dpPx(14), dpPx(8), dpPx(14), dpPx(8)) }
        val detailScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dpPx(88))
            background = AppCompatResources.getDrawable(this@MainActivity, R.drawable.bg_input)
            isFillViewport = true
            addView(detail)
        }
        bindMindMapDetails(fullMind, detail, { session }) { dialog.dismiss() }
        val resetBtn = TextView(this).apply {
            text = "重置"
            textSize = 13f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.home_primary))
            setTypeface(null, android.graphics.Typeface.BOLD)
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_home_badge)
            setPadding(dpPx(12), dpPx(6), dpPx(12), dpPx(6))
            setOnClickListener { fullMind.resetViewport() }
        }
        val closeBtn = TextView(this).apply {
            text = "关闭"
            textSize = 13f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.surface))
            setTypeface(null, android.graphics.Typeface.BOLD)
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_home_brand)
            setPadding(dpPx(12), dpPx(6), dpPx(12), dpPx(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dpPx(8) }
            setOnClickListener { dialog.dismiss() }
        }
        topBar.addView(title)
        topBar.addView(resetBtn)
        topBar.addView(closeBtn)
        root.addView(topBar)
        root.addView(fullMind)
        root.addView(detailScroll)
        dialog.setContentView(root)
        dialog.show()
        dialog.window?.setLayout(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT)
    }

    private fun triggerLiveChapterNow() {
        currentConfig = repo.loadConfig()
        if (currentConfig.apiKey.isBlank()) {
            toast("请先在「设置」页配置阿里云 API Key")
            switchTab("settings")
            return
        }
        if (LiveState.isListening.value) {
            sendServiceAction(ListenForegroundService.ACTION_TRIGGER_LIVE_CHAPTER)
            return
        }
        val cur = LiveState.currentSession.value
        val lastEndSec = cur.chapters.lastOrNull()?.endSec ?: -1
        val pendingSegs = if (lastEndSec < 0) cur.segments else cur.segments.filter { it.timeSec > lastEndSec }
        val pendingAnchors = if (lastEndSec < 0) cur.anchors else cur.anchors.filter { it.timeSec > lastEndSec }
        if (pendingSegs.sumOf { it.text.length } < 16 && pendingAnchors.isEmpty()) {
            toast("当前暂无足够新增字幕或画面可生成小结")
            return
        }
        if (!LiveState.isGeneratingLiveChapter.compareAndSet(false, true)) return
        val startSec = pendingSegs.firstOrNull()?.timeSec
            ?: pendingAnchors.minOfOrNull { it.timeSec }
            ?: lastEndSec.coerceAtLeast(0)
        val endSec = maxOf(
            pendingSegs.lastOrNull()?.timeSec ?: startSec,
            pendingAnchors.maxOfOrNull { it.timeSec } ?: startSec,
            cur.audioDurationSec
        )
        val sessionId = cur.id
        lifecycleScope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    DashScopeClient.summarizeLiveChapter(
                        config = currentConfig,
                        courseTitle = cur.courseTitle,
                        startSec = startSec,
                        endSec = endSec,
                        segments = pendingSegs,
                        anchors = pendingAnchors,
                        previousTitles = cur.chapters.map { it.title }
                    )
                }
                res.onSuccess { raw ->
                    val ch = CoreLogic.parseLiveChapterResponse(raw, startSec, endSec, pendingAnchors.map { it.id })
                    if (ch != null && LiveState.currentSession.value.id == sessionId) {
                        val latest = LiveState.currentSession.value
                        val saved = repo.upsertSession(latest.copy(chapters = latest.chapters + ch))
                        LiveState.currentSession.value = saved
                        toast("已生成小结：${ch.title}")
                    }
                }.onFailure { err ->
                    toast("即时小结失败：${err.message}")
                }
            } finally {
                LiveState.isGeneratingLiveChapter.value = false
            }
        }
    }

    private fun runAskOrEdit() {
        currentConfig = repo.loadConfig()
        if (currentConfig.apiKey.isBlank()) {
            toast("请先在「设置」页配置阿里云 API Key")
            switchTab("settings")
            return
        }
        val prompt = qaInput.text.toString().trim()
        if (prompt.isEmpty()) return
        val cur = LiveState.currentSession.value
        if (cur.segments.isEmpty() && cur.anchors.isEmpty() && cur.summary.isBlank() && cur.extraNotes.isBlank()) {
            toast("请先录制课堂、抓拍 PPT 或填入笔记后再提问")
            return
        }

        val mode = qaMode
        val editMode = mode == CoreLogic.QA_MODE_EDIT
        qaInput.setText("")
        qaSendBtn.isEnabled = false
        qaSendBtn.text = "..."

        val sessionId = cur.id
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                DashScopeClient.askOrEditSession(currentConfig, cur, prompt, mode)
            }
            qaSendBtn.isEnabled = true
            qaSendBtn.text = "发送"
            res.onSuccess { reply ->
                if (reply.isBlank() || LiveState.currentSession.value.id != sessionId) return@onSuccess
                val latest = LiveState.currentSession.value
                if (editMode) {
                    val saved = repo.upsertSession(latest.copy(summary = reply))
                    LiveState.currentSession.value = saved
                    setSummaryViewMode("doc")
                    toast("AI 纪要已按要求更新")
                } else {
                    val nowLabel = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                        .format(java.util.Date())
                    val nextQa = latest.qaHistory + listOf(
                        QaMessage("q-${System.currentTimeMillis()}", "user", prompt, nowLabel),
                        QaMessage("a-${System.currentTimeMillis() + 1}", "assistant", reply, nowLabel)
                    )
                    val saved = repo.upsertSession(latest.copy(qaHistory = nextQa))
                    LiveState.currentSession.value = saved
                }
            }.onFailure { err ->
                toast("请求失败：${err.message}")
            }
        }
    }

    private fun hasLocalAudio(session: ClassSession): Boolean {
        if (session.audioPath.isBlank()) return false
        val f = File(session.audioPath)
        return f.exists() && f.length() > 44L
    }

    private fun syncAudioPlayerVisibility(session: ClassSession, isListening: Boolean) {
        val available = !isListening && hasLocalAudio(session)
        if (mediaPlayer != null && (!available || loadedAudioPath != session.audioPath ||
                loadedAudioSessionId != session.id)) {
            releaseAudioPlayer()
        }
        if (!available) {
            audioPlayerCard.visibility = View.GONE
            return
        }
        audioPlayerCard.visibility = View.VISIBLE
        val mp = mediaPlayer
        val estSec = session.audioDurationSec.takeIf { it > 0 }
            ?: ((File(session.audioPath).length() - 44L).coerceAtLeast(0L) / 32000L).toInt()
        val durationMs = mp?.duration?.takeIf { it > 0 } ?: (estSec * 1000).coerceAtLeast(1000)
        audioScrubber.setTimelineData(durationMs, session.energyTimeline, buildMarkerPins(session))
        if (mp == null) {
            audioScrubber.setProgressMs(0)
            audioTimeText.text = getString(R.string.audio_clock_pair, "00:00", CoreLogic.formatClock(estSec))
            showPlaybackState(playing = false)
        }
    }

    private fun applyUiStyle() {
        if (UiStyle.isBraun(this)) {
            val yellow = ColorStateList.valueOf(UiStyle.BRAUN_YELLOW)
            for (button in listOf(
                pdfCoursewareBtn, startDailyReviewBtn, summarizeBtn,
                findViewById<MaterialButton>(R.id.saveAlertPrefsBtn),
                findViewById<MaterialButton>(R.id.exportBackupBtn)
            )) {
                button.backgroundTintList = yellow
                button.setTextColor(UiStyle.BRAUN_INK)
                button.iconTint = ColorStateList.valueOf(UiStyle.BRAUN_INK)
                button.cornerRadius = dpPx(8)
            }
            exportPdfHandoutBtn.cornerRadius = dpPx(8)
            startFocusTimerBtn.backgroundTintList = ColorStateList.valueOf(UiStyle.braunWindowColor(this))
            startFocusTimerBtn.strokeColor = yellow
            startFocusTimerBtn.setTextColor(UiStyle.BRAUN_YELLOW)
            startFocusTimerBtn.cornerRadius = dpPx(8)
            audioPlayPauseBtn.backgroundTintList = yellow
            audioPlayPauseBtn.setTextColor(UiStyle.BRAUN_INK)
            for (value in listOf(dashStreakValue, dashDueValue, dashWeekMinValue)) {
                value.typeface = Typeface.MONOSPACE
            }
            findViewById<TextView>(R.id.homeHeroTitle)?.typeface =
                Typeface.create("sans-serif-medium", Typeface.NORMAL)
            val cream = Color.parseColor("#F2F0EA")
            heroTimerText.background = GradientDrawable().apply {
                setColor(UiStyle.braunWindowColor(this@MainActivity))
                setStroke(dpPx(1), Color.parseColor("#3A3936"))
                cornerRadius = dpPx(8).toFloat()
            }
            heroTimerText.setTextColor(cream)
            TextViewCompat.setCompoundDrawableTintList(heroTimerText, ColorStateList.valueOf(cream))
        }
        applyRecordButtonStyle(LiveState.isListening.value)
    }

    private fun applyRecordButtonStyle(listening: Boolean) {
        val bg = when {
            listening -> getColor(R.color.red)
            UiStyle.isBraun(this) -> UiStyle.BRAUN_YELLOW
            else -> getColor(R.color.home_primary)
        }
        val fg = when {
            listening && UiStyle.isBraun(this) -> Color.parseColor("#F8F7F4")
            UiStyle.isBraun(this) -> UiStyle.BRAUN_INK
            else -> getColor(R.color.surface)
        }
        recordButton.backgroundTintList = ColorStateList.valueOf(bg)
        recordButton.setTextColor(fg)
        recordButton.iconTint = ColorStateList.valueOf(fg)
        if (UiStyle.isBraun(this)) {
            recordButton.cornerRadius = dpPx(12)
        }
    }

    private fun buildMarkerPins(session: ClassSession): List<AudioTimelineScrubberView.MarkerPin> {
        val braun = UiStyle.isBraun(this)
        val amber = if (braun) UiStyle.BRAUN_YELLOW else ContextCompat.getColor(this, R.color.amber)
        val purple = if (braun) Color.parseColor("#EDEBE6") else Color.parseColor("#7A4E73")
        val sky = if (braun) UiStyle.BRAUN_LED_GREEN else Color.parseColor("#4F6D5A")
        val pins = ArrayList<AudioTimelineScrubberView.MarkerPin>()
        session.emphasisMarksSec.forEach {
            pins.add(AudioTimelineScrubberView.MarkerPin(it, amber))
        }
        session.alerts.forEach {
            pins.add(AudioTimelineScrubberView.MarkerPin(it.timeSec, amber))
        }
        session.anchors.forEach { anchor ->
            when {
                anchor.kind == "confused_mark" ->
                    pins.add(AudioTimelineScrubberView.MarkerPin(anchor.timeSec, purple))
                anchor.kind == "screen_ppt" ||
                    anchor.kind == "pdf_page" ||
                    anchor.kind == "pdf_snapshot" ||
                    anchor.kind == "camera_photo" ||
                    anchor.kind == "gallery_photo" ->
                    pins.add(AudioTimelineScrubberView.MarkerPin(anchor.timeSec, sky))
            }
        }
        return pins
    }

    private fun ensurePlayerPrepared(path: String): MediaPlayer? {
        if (path.isBlank() || !File(path).exists()) return null
        val session = LiveState.currentSession.value
        if (mediaPlayer != null && loadedAudioPath == path && loadedAudioSessionId == session.id) return mediaPlayer
        releaseAudioPlayer()
        return try {
            MediaPlayer().apply {
                setDataSource(path)
                prepare()
                setOnCompletionListener { player ->
                    if (player !== mediaPlayer) return@setOnCompletionListener
                    // At higher playback speeds the final tick can fall after the end of the file.
                    val range = audioLoop
                    if (range?.enabled == true) {
                        playAudioFrom(player, range.startMs)
                        return@setOnCompletionListener
                    }
                    pdfDialog?.onPlayback(0, playing = false)
                    showPlaybackState(playing = false)
                    audioScrubber.setProgressMs(0)
                    audioTimeText.text = getString(R.string.audio_clock_pair, "00:00", CoreLogic.formatClock(duration / 1000))
                    audioUiHandler.removeCallbacks(audioTicker)
                }
                audioScrubber.setTimelineData(
                    duration.coerceAtLeast(1),
                    LiveState.currentSession.value.energyTimeline,
                    buildMarkerPins(LiveState.currentSession.value)
                )
                audioTimeText.text = getString(R.string.audio_clock_pair, "00:00", CoreLogic.formatClock(duration / 1000))
                mediaPlayer = this
                loadedAudioPath = path
                loadedAudioSessionId = session.id
                analyzeAudioSilence(path, session.id, duration)
            }
        } catch (e: Exception) {
            toast("音频加载失败：${e.message}")
            null
        }
    }

    private fun analyzeAudioSilence(path: String, sessionId: String, durationMs: Int) {
        silenceAnalysisJob = lifecycleScope.launch {
            val spans = withContext(Dispatchers.IO) {
                try {
                    readWavSilenceSpans(File(path))
                } catch (_: IOException) {
                    emptyList()
                }
            }
            val session = LiveState.currentSession.value
            if (loadedAudioPath != path || loadedAudioSessionId != sessionId ||
                session.audioPath != path || session.id != sessionId
            ) return@launch
            silenceSpans = spans
            silenceSavedSeconds = SilenceSkipEngine.estimateSavedSeconds(spans, durationMs)
            audioScrubber.setSilenceSpans(spans)
            updateSkipSilenceButton()
        }
    }

    private suspend fun readWavSilenceSpans(file: File): List<SilenceSpan> {
        val context = currentCoroutineContext()
        DataInputStream(file.inputStream().buffered()).use { input ->
            val headerBytes = ByteArray(44)
            input.readFully(headerBytes)
            val header = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
            val channels = header.getShort(22).toInt()
            val sampleRate = header.getInt(24)
            if (String(headerBytes, 0, 4, Charsets.US_ASCII) != "RIFF" ||
                String(headerBytes, 8, 8, Charsets.US_ASCII) != "WAVEfmt " ||
                String(headerBytes, 36, 4, Charsets.US_ASCII) != "data" ||
                header.getInt(16) != 16 || header.getShort(20).toInt() != 1 ||
                header.getShort(34).toInt() != 16 || channels !in 1..2 ||
                sampleRate !in 8_000..384_000 || sampleRate % 5 != 0 ||
                header.getShort(32).toInt() != channels * 2
            ) return emptyList()

            val dataBytes = (header.getInt(40).toLong() and 0xFFFF_FFFFL)
                .coerceAtMost((file.length() - headerBytes.size).coerceAtLeast(0L))
            val samplesPerBlock = sampleRate * SILENCE_BLOCK_MS / 1000 * channels
            val block = ByteArray(samplesPerBlock * 2)
            val pcm = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            // A partial final block must not extend a span beyond the audio it represents.
            val rms = IntArray((dataBytes / block.size).toInt()) {
                context.ensureActive()
                input.readFully(block)
                var sumSquares = 0L
                for (i in 0 until samplesPerBlock) {
                    val sample = pcm.get(i).toInt()
                    sumSquares += sample * sample
                }
                sqrt(sumSquares.toDouble() / samplesPerBlock).toInt()
            }
            return SilenceSkipEngine.detectSpansFromRmsBlocks(rms, blockDurationMs = SILENCE_BLOCK_MS)
        }
    }

    private fun updateSkipSilenceButton() {
        val enabled = skipSilenceEnabled
        val saved = silenceSavedSeconds
        val braun = UiStyle.isBraun(this)
        audioSkipSilenceBtn.apply {
            isSelected = enabled
            text = if (enabled && silenceSpans.isNotEmpty()) {
                val amount = if (saved >= 60) "${saved / 60}m${saved % 60}s" else "${saved}s"
                getString(R.string.audio_skip_silence_saved, amount)
            } else {
                getString(R.string.audio_skip_silence)
            }
            ViewCompat.setStateDescription(this, getString(
                if (enabled) R.string.audio_skip_silence_on else R.string.audio_skip_silence_off
            ))
            backgroundTintList = if (enabled) {
                ColorStateList.valueOf(if (braun) UiStyle.BRAUN_YELLOW else getColor(R.color.home_primary))
            } else {
                null
            }
            setTextColor(when {
                !enabled -> getColor(R.color.home_primary)
                braun -> UiStyle.BRAUN_INK
                else -> getColor(R.color.surface)
            })
        }
    }

    private fun setAudioLoop(range: LoopRange?, a: Int? = null, b: Int? = null) {
        audioLoop = range
        draftA = a
        draftB = b
        val enabled = range?.enabled == true
        audioScrubber.setLoopRange(range?.startMs ?: a, range?.endMs ?: b, enabled)
        audioLoopStatusText.text = when {
            range != null -> AudioLoopEngine.formatRangeLabel(range)
            a != null -> "A ${CoreLogic.formatClock(a / 1000)} · 待设 B"
            b != null -> "B ${CoreLogic.formatClock(b / 1000)} · 待设 A"
            else -> "选取 A、B 两点"
        }
        val braun = UiStyle.isBraun(this)
        audioLoopToggleBtn.apply {
            isSelected = enabled
            text = if (enabled) "关闭" else "精听"
            contentDescription = if (enabled) "关闭 A-B 精听" else "开启 A-B 精听"
            setBackgroundResource(if (enabled) R.drawable.bg_home_brand else R.drawable.bg_home_badge)
            backgroundTintList = if (enabled && braun) ColorStateList.valueOf(UiStyle.BRAUN_YELLOW) else null
            setTextColor(when {
                !enabled -> getColor(R.color.home_primary)
                braun -> UiStyle.BRAUN_INK
                else -> getColor(R.color.surface)
            })
        }
    }

    private fun markLoopPoint(isStart: Boolean) {
        val mp = ensurePlayerPrepared(LiveState.currentSession.value.audioPath) ?: return
        if (mp.duration < AudioLoopEngine.MIN_SPAN_MS) {
            toast("录音不足 2 秒，无法精听")
            return
        }
        val here = mp.currentPosition.coerceIn(0, mp.duration)
        val a = if (isStart) here else audioLoop?.startMs ?: draftA
        val b = if (!isStart) here else audioLoop?.endMs ?: draftB
        if (a == null || b == null) {
            setAudioLoop(null, a, b)
            return
        }
        val range = AudioLoopEngine.normalize(a, b, mp.duration) ?: return
        setAudioLoop(range)
        if (mp.isPlaying) playAudioFrom(mp, range.startMs)
    }

    private fun toggleAudioLoop() {
        val range = audioLoop
        when {
            range?.enabled == true -> setAudioLoop(range.copy(enabled = false))
            range != null -> {
                val mp = mediaPlayer ?: return
                setAudioLoop(range.copy(enabled = true))
                playAudioFrom(mp, range.startMs)
            }
            draftA != null || draftB != null -> toast("请先设好 A、B 两点")
            else -> playAnchorLoop((mediaPlayer?.currentPosition ?: 0) / 1000)
        }
    }

    private fun playAnchorLoop(timeSec: Int) {
        if (LiveState.isListening.value) {
            toast("请先停止当前听课录音，再回放原声")
            return
        }
        val mp = ensurePlayerPrepared(LiveState.currentSession.value.audioPath) ?: return
        val range = AudioLoopEngine.anchorWindow(timeSec, mp.duration)
        if (range == null) {
            toast("录音不足 2 秒，无法精听")
            return
        }
        setAudioLoop(range)
        playAudioFrom(mp, range.startMs)
    }

    private fun disableLoopOutside(positionMs: Int) {
        val range = audioLoop ?: return
        if (range.enabled && positionMs !in range.startMs until range.endMs) {
            setAudioLoop(range.copy(enabled = false))
        }
    }

    private fun showPlaybackState(playing: Boolean) {
        // Monochrome bars keep the theme's foreground color on devices with color emoji fonts.
        audioPlayPauseBtn.text = if (playing) "❚❚" else "▶"
        audioPlayPauseBtn.contentDescription = if (playing) "暂停录音回放" else "播放录音"
    }

    private fun toggleAudioPlayPause() {
        val session = LiveState.currentSession.value
        val mp = ensurePlayerPrepared(session.audioPath) ?: run {
            toast("本节暂无本地录音文件")
            return
        }
        try {
            if (mp.isPlaying) {
                mp.pause()
                pdfDialog?.onPlayback(mp.currentPosition / 1000, playing = false)
                showPlaybackState(playing = false)
                audioUiHandler.removeCallbacks(audioTicker)
            } else {
                val loop = audioLoop
                if (loop?.enabled == true &&
                    (mp.currentPosition < loop.startMs || AudioLoopEngine.shouldWrap(mp.currentPosition, loop))) {
                    mp.seekTo(loop.startMs.toLong(), MediaPlayer.SEEK_CLOSEST)
                }
                mp.start()
                applyPlaybackSpeed(mp)
                showPlaybackState(playing = true)
                audioUiHandler.removeCallbacks(audioTicker)
                audioUiHandler.post(audioTicker)
            }
        } catch (_: IllegalStateException) {
        }
    }

    private fun seekAndPlayAudio(timeSec: Int) {
        if (LiveState.isListening.value) {
            toast("请先停止当前听课录音，再回放原声")
            return
        }
        val session = LiveState.currentSession.value
        val mp = ensurePlayerPrepared(session.audioPath) ?: run {
            toast("本节暂无本地录音文件")
            return
        }
        if (audioLoop?.enabled == true) setAudioLoop(audioLoop?.copy(enabled = false))
        val targetMs = (timeSec * 1000L).coerceIn(0L, (mp.duration - 200L).coerceAtLeast(0L)).toInt()
        playAudioFrom(mp, targetMs)
    }

    private fun playAudioFrom(mp: MediaPlayer, targetMs: Int) {
        try {
            mp.seekTo(targetMs.toLong(), MediaPlayer.SEEK_CLOSEST)
            if (!mp.isPlaying) {
                mp.start()
            }
            applyPlaybackSpeed(mp)
            showPlaybackState(playing = true)
            audioScrubber.setProgressMs(targetMs)
            audioTimeText.text = getString(R.string.audio_clock_pair, CoreLogic.formatClock(targetMs / 1000), CoreLogic.formatClock(mp.duration / 1000))
            audioUiHandler.removeCallbacks(audioTicker)
            audioUiHandler.postDelayed(audioTicker, if (audioLoop?.enabled == true) 120L else 250L)
        } catch (_: IllegalStateException) {
        }
    }

    private fun nudgeAudioByMs(deltaMs: Int) {
        val mp = ensurePlayerPrepared(LiveState.currentSession.value.audioPath) ?: return
        try {
            val next = (mp.currentPosition + deltaMs).coerceIn(0, mp.duration.coerceAtLeast(0))
            disableLoopOutside(next)
            mp.seekTo(next.toLong(), MediaPlayer.SEEK_CLOSEST)
            audioScrubber.setProgressMs(next)
            audioTimeText.text = getString(R.string.audio_clock_pair, CoreLogic.formatClock(next / 1000), CoreLogic.formatClock(mp.duration / 1000))
        } catch (_: IllegalStateException) {
        }
    }

    private fun cycleAudioSpeed() {
        audioSpeedIdx = (audioSpeedIdx + 1) % audioSpeeds.size
        val spd = audioSpeeds[audioSpeedIdx]
        audioSpeedBtn.text = getString(R.string.playback_speed_value, spd.toString())
        mediaPlayer?.let { mp ->
            if (mp.isPlaying) applyPlaybackSpeed(mp)
        }
    }

    private fun applyPlaybackSpeed(mp: MediaPlayer) {
        try {
            mp.playbackParams = mp.playbackParams.setSpeed(audioSpeeds[audioSpeedIdx])
        } catch (_: Throwable) {
        }
    }

    private fun releaseAudioPlayer() {
        audioUiHandler.removeCallbacks(audioTicker)
        silenceAnalysisJob?.cancel()
        silenceAnalysisJob = null
        try {
            mediaPlayer?.stop()
        } catch (_: Throwable) {
        }
        try {
            mediaPlayer?.release()
        } catch (_: Throwable) {
        }
        mediaPlayer = null
        loadedAudioPath = ""
        loadedAudioSessionId = ""
        isUserSeekingAudio = false
        skipSilenceEnabled = false
        silenceSavedSeconds = 0
        silenceSpans = emptyList()
        audioScrubber.setSilenceSpans(emptyList())
        updateSkipSilenceButton()
        setAudioLoop(null)
    }

    private fun dpPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    private fun switchTab(tab: String) {
        activeTab = tab
        tabListenScroll.visibility = if (tab == "listen") View.VISIBLE else View.GONE
        tabArchiveContainer.visibility = if (tab == "archive") View.VISIBLE else View.GONE
        tabSettingsScroll.visibility = if (tab == "settings") View.VISIBLE else View.GONE

        navListenBtn.isSelected = tab == "listen"
        navArchiveBtn.isSelected = tab == "archive"
        navSettingsBtn.isSelected = tab == "settings"

        if (tab == "archive") renderArchiveList()
        if (tab == "settings") loadSettingsIntoViews()
    }

    private fun requestStartListening() {
        currentConfig = repo.loadConfig()
        if (currentConfig.apiKey.isBlank()) {
            toast("请先在「设置」页填入阿里云 API Key")
            switchTab("settings")
            return
        }

        val needed = ArrayList<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }

        if (needed.isNotEmpty()) {
            permLauncher.launch(needed.toTypedArray())
        } else {
            startListenService()
        }
    }

    private fun startListenService() {
        releaseAudioPlayer()
        repo.upsertSession(LiveState.currentSession.value)
        val intent = Intent(this, ListenForegroundService::class.java).apply {
            action = ListenForegroundService.ACTION_START
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopListenService() {
        sendServiceAction(ListenForegroundService.ACTION_STOP)
        persistInlineFieldsIfNeeded()
    }

    private fun appendManualSegment(text: String) {
        currentConfig = repo.loadConfig()
        val cur = LiveState.currentSession.value
        val sec = if (LiveState.isListening.value) LiveState.elapsedSec.value else cur.segments.size * currentConfig.chunkSec
        val label = CoreLogic.formatClock(sec)
        val hits = CoreLogic.matchKeywords(text, currentConfig.keywords)
        val seg = TranscriptSegment("seg-${System.currentTimeMillis()}", sec, label, text, hits)
        val nextSegs = cur.segments + seg
        val nextAnchors = cur.anchors.map { anc ->
            if (kotlin.math.abs(sec - anc.timeSec) <= 35) {
                anc.copy(linkedTranscript = CoreLogic.findSurroundingTranscript(nextSegs, anc.timeSec))
            } else {
                anc
            }
        }
        val nextAlerts = if (hits.isNotEmpty()) {
            val alert = AlertHit("alt-${System.currentTimeMillis()}", sec, label, hits, text)
            LiveState.activeBannerAlert.value = alert
            if (currentConfig.vibrate) triggerQuickVibrate()
            listOf(alert) + cur.alerts
        } else {
            cur.alerts
        }
        LiveState.latestCaption.value = "[$label] $text"
        val saved = repo.upsertSession(cur.copy(segments = nextSegs, alerts = nextAlerts, anchors = nextAnchors))
        LiveState.currentSession.value = saved
    }

    private fun importAudioFile(uri: Uri) {
        currentConfig = repo.loadConfig()
        LiveState.statusText.value = "正在读取录音文件..."
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: return@withContext Result.failure<String>(IllegalStateException("无法读取音频文件"))
                if (bytes.size > 7 * 1024 * 1024) {
                    return@withContext Result.failure<String>(
                        IllegalArgumentException("单次导入建议 ≤ 7 MB（约 3 分钟内）")
                    )
                }
                val mime = contentResolver.getType(uri)?.substringBefore(';') ?: "audio/mp4"
                DashScopeClient.transcribeAudio(currentConfig, bytes, mime)
            }

            result.onSuccess { text ->
                if (text.isNotBlank()) {
                    appendManualSegment(text)
                    toast("导入转写完成")
                } else {
                    toast("未识别到有效语音内容")
                }
                LiveState.statusText.value = "准备就绪 · 支持息屏后台持续收音"
            }.onFailure { err ->
                LiveState.statusText.value = "导入转写失败：${err.message}"
                toast(err.message ?: "导入失败")
            }
        }
    }

    private fun runSummarize() {
        currentConfig = repo.loadConfig()
        if (currentConfig.apiKey.isBlank()) {
            toast("请先在「设置」页配置阿里云 API Key")
            switchTab("settings")
            return
        }

        var cur = LiveState.currentSession.value
        val sessionId = cur.id
        val transcript = cur.segments.joinToString("\n") { "[${it.timeLabel}] ${it.text}" }
        val extra = extraNotesInput.text.toString().trim()
        if (transcript.isBlank() && extra.isBlank() && cur.anchors.isEmpty()) {
            toast("请先录制语音、截取 PPT 或上传板书照片")
            return
        }

        summarizeBtn.isEnabled = false
        summarizeBtn.text = "⏳ 正在识别画面并融合总结..."

        lifecycleScope.launch {
            val enrichedAnchors = withContext(Dispatchers.IO) {
                var pendingVisionCount = 0
                cur.anchors.map { anc ->
                    if (anc.imagePath.isNotBlank() && anc.caption.isBlank() && pendingVisionCount < 6) {
                        val f = File(anc.imagePath)
                        if (f.exists()) {
                            pendingVisionCount++
                            val cap = DashScopeClient.analyzeImage(currentConfig, f.readBytes(), anc.kind).getOrNull()
                            if (!cap.isNullOrBlank()) anc.copy(caption = cap) else anc
                        } else {
                            anc
                        }
                    } else {
                        anc
                    }
                }
            }
            val recognizedCaptions = enrichedAnchors
                .filter { it.caption.isNotBlank() }
                .associate { it.id to it.caption }
            cur = cur.copy(anchors = enrichedAnchors, extraNotes = extra)

            val res = withContext(Dispatchers.IO) {
                DashScopeClient.summarizeClass(
                    config = currentConfig,
                    courseTitle = cur.courseTitle,
                    transcript = transcript,
                    extraNotes = extra,
                    anchors = enrichedAnchors,
                    template = cur.summaryTemplate,
                    chapters = cur.chapters,
                    pdfTitle = cur.pdfTitle.ifBlank { File(cur.pdfPath).name },
                    pdfPageCount = cur.pdfPageCount
                )
            }
            summarizeBtn.isEnabled = true
            summarizeBtn.text = "生成课堂融合纪要"

            fun mergeCaptions(latest: ClassSession): ClassSession {
                val mergedAnchors = latest.anchors.map { anc ->
                    val newCaption = recognizedCaptions[anc.id]
                    if (!newCaption.isNullOrBlank() && anc.caption.isBlank()) {
                        anc.copy(caption = newCaption)
                    } else {
                        anc
                    }
                }
                return latest.copy(anchors = mergedAnchors)
            }

            res.onSuccess { summary ->
                val saved = repo.updateSessionById(sessionId, fallback = cur) { latest ->
                    mergeCaptions(latest).copy(summary = summary, extraNotes = extra)
                }
                if (saved != null) {
                    switchSubTab("summary")
                    setSummaryViewMode("doc")
                }
                toast("音-图-PPT 融合纪要已生成")
            }.onFailure { err ->
                repo.updateSessionById(sessionId, fallback = cur) { latest ->
                    mergeCaptions(latest).copy(extraNotes = extra)
                }
                toast("生成总结失败：${err.message}")
            }
        }
    }

    private fun renderArchiveList() {
        archiveListLayout.removeAllViews()
        archivePdfHandoutButtons.clear()
        val query = archiveSearchInput.text.toString()
        val allSessions = repo.listSessions()
        renderArchiveDashboard(allSessions)
        val matched = CoreLogic.searchSessions(allSessions, query)

        if (matched.isEmpty()) {
            val empty = TextView(this).apply {
                text = "暂无匹配的课堂归档"
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.muted))
                setPadding(16, 24, 16, 24)
            }
            archiveListLayout.addView(empty)
            return
        }

        for ((session, snippet) in matched) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_card)
                setPadding(32, 28, 32, 28)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.bottomMargin = 24
                layoutParams = lp
            }

            val titleTv = TextView(this).apply {
                text = session.courseTitle
                textSize = 15f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
            val metaTv = TextView(this).apply {
                val datePart = session.updatedAt.take(16).replace('T', ' ')
                val durationMin = session.audioDurationSec.coerceAtLeast(0) / 60
                val masteredCards = session.flashcards.count { it.mastered }
                val deckPart = if (session.flashcards.isNotEmpty()) {
                    " · 闪卡 $masteredCards/${session.flashcards.size}"
                } else {
                    ""
                }
                text = getString(
                    R.string.archive_session_meta, datePart, durationMin, session.chapters.size, session.segments.size, session.anchors.size, deckPart, if (session.summary.isNotBlank()) getString(R.string.archive_summary_ready) else ""
                )
                textSize = 12f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.muted))
                setPadding(0, 8, 0, 10)
            }
            card.addView(titleTv)
            card.addView(metaTv)

            if (snippet.isNotBlank()) {
                val hitTv = TextView(this).apply {
                    text = getString(R.string.archive_search_match, snippet)
                    textSize = 12.5f
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.home_primary))
                    setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.home_mint))
                    setPadding(16, 12, 16, 12)
                }
                card.addView(hitTv)
            }

            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 14, 0, 0)
            }
            val openBtn = MaterialButton(this).apply {
                text = "打开"
                textSize = 12f
                setOnClickListener {
                    if (LiveState.isListening.value) stopListenService()
                    releaseAudioPlayer()
                    LiveState.latestLiveChapter.value = session.chapters.lastOrNull()?.let {
                        "✨ [${it.timeRangeLabel}] ${it.title}"
                    }.orEmpty()
                    LiveState.currentSession.value = session
                    resetTransientSessionUi(session)
                    switchTab("listen")
                    toast("已加载「${session.courseTitle}」")
                }
            }
            val shareBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = getString(R.string.share_markdown)
                textSize = 12f
                setOnClickListener { shareMarkdown(session) }
            }
            val delBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "删除"
                textSize = 12f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.red))
                setOnClickListener {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("删除课堂归档")
                        .setMessage("删除「${session.courseTitle}」？将同时移除该课笔记与私有录音（Download/ClassRadar 备份不受影响）")
                        .setNegativeButton("取消", null)
                        .setPositiveButton("删除") { _, _ ->
                            val isCurrent = LiveState.currentSession.value.id == session.id
                            if (isCurrent) {
                                if (LiveState.isListening.value) stopListenService()
                                releaseAudioPlayer()
                            }
                            repo.deleteSession(session.id)
                            if (isCurrent) {
                                val blank = LiveState.createBlankSession()
                                LiveState.currentSession.value = blank
                                resetTransientSessionUi(blank)
                            }
                            renderArchiveList()
                            toast("已删除归档")
                        }
                        .show()
                }
            }
            btnRow.addView(openBtn)
            btnRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(16, 1) })
            btnRow.addView(shareBtn)
            btnRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(16, 1) })
            btnRow.addView(delBtn)

            val handoutBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = exportPdfHandoutBtn.text
                textSize = 12f
                setTextColor(getColor(R.color.home_primary))
                if (UiStyle.isBraun(this@MainActivity)) cornerRadius = dpPx(8)
                isEnabled = exportPdfHandoutBtn.isEnabled
                setOnClickListener { requestPdfHandout(session) }
            }
            archivePdfHandoutButtons.add(handoutBtn)
            card.addView(HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false
                addView(btnRow)
            })
            card.addView(handoutBtn)
            archiveListLayout.addView(card)
        }
    }

    private fun renderArchiveDashboard(sessions: List<ClassSession>) {
        val todayEpochDay = LocalDate.now().toEpochDay()
        val snapshot = SpacedRepetitionEngine.buildGrowthSnapshot(
            sessions,
            repo.loadDailyReviewCounts(),
            todayEpochDay,
            days = 84
        )
        val totalMinutes = sessions.sumOf { it.audioDurationSec.coerceAtLeast(0) } / 60
        val masteredCards = sessions.sumOf { s -> s.flashcards.count { it.mastered } }
        val totalCards = sessions.sumOf { s -> s.flashcards.size }
        val chapterCount = sessions.sumOf { it.chapters.size }
        archiveDashboardStats.text = getString(
            R.string.archive_dashboard_stats_live, sessions.size, totalMinutes, masteredCards, totalCards, chapterCount
        )

        dashStreakValue.text = getString(R.string.streak_day_count, snapshot.streakDays)
        dashDueValue.text = getString(R.string.due_card_count, snapshot.totalDueCards)
        dashWeekMinValue.text = getString(R.string.study_minute_count, snapshot.weekMinutes)

        studyHeatmapView.onDaySelected = { cell ->
            heatmapDetailText.text = buildHeatmapDetail(cell)
        }
        studyHeatmapView.setCells(snapshot.cells)
        val todayCell = snapshot.cells.lastOrNull { it.epochDay == todayEpochDay }
        heatmapDetailText.text = if (todayCell != null) {
            buildHeatmapDetail(todayCell)
        } else {
            "点按热力图格子查看当天明细"
        }

        val forecast = StudyForecastEngine.buildSevenDayForecast(sessions, todayEpochDay)
        retentionForecastView.onDaySelected = { day ->
            forecastDetailText.text = getString(
                R.string.forecast_detail, day.label, day.dueCount, day.urgentCount, day.avgRetentionPercent, forecast.knowledgeHealthScore
            )
        }
        retentionForecastView.setForecast(forecast.days)

        renderCourseMastery(snapshot.courseRows)
    }

    private fun buildHeatmapDetail(cell: SpacedRepetitionEngine.DailyStudyCell): String {
        val courses = if (cell.courseTitles.isEmpty()) {
            ""
        } else {
            " · ${cell.courseTitles.joinToString("、")}"
        }
        return "${cell.dateLabel} · 听课 ${cell.studyMinutes} 分钟 · 复习记录 ${cell.reviewCount} 次$courses"
    }

    private fun renderCourseMastery(rows: List<SpacedRepetitionEngine.CourseMasteryRow>) {
        courseMasteryRowsLayout.removeAllViews()
        if (rows.isEmpty()) {
            courseMasteryCard.visibility = View.GONE
            return
        }
        courseMasteryCard.visibility = View.VISIBLE
        val primary = ContextCompat.getColor(this, R.color.home_primary)
        val border = ContextCompat.getColor(this, R.color.home_border)
        val ink = ContextCompat.getColor(this, R.color.home_ink)
        val muted = ContextCompat.getColor(this, R.color.home_muted)
        val amber = ContextCompat.getColor(this, R.color.amber)

        rows.forEachIndexed { index, row ->
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dpPx(7), 0, dpPx(7))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(TextView(this).apply {
                text = row.courseName
                textSize = 12.5f
                setTextColor(ink)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            header.addView(TextView(this).apply {
                text = getString(R.string.course_due_card_count, row.dueCards)
                textSize = 10f
                setTextColor(amber)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_home_badge)
                setPadding(dpPx(7), dpPx(3), dpPx(7), dpPx(3))
            })
            item.addView(header)

            item.addView(TextView(this).apply {
                text = getString(
                    R.string.course_mastery_detail, row.sessionCount, row.totalMinutes, row.confusedCount, row.totalCards
                )
                textSize = 10.5f
                setTextColor(muted)
                setPadding(0, dpPx(3), 0, dpPx(5))
            })

            val barRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            barRow.addView(android.widget.ProgressBar(
                this,
                null,
                android.R.attr.progressBarStyleHorizontal
            ).apply {
                max = 100
                progress = row.avgRetentionPercent
                progressTintList = ColorStateList.valueOf(primary)
                progressBackgroundTintList = ColorStateList.valueOf(border)
                layoutParams = LinearLayout.LayoutParams(0, dpPx(6), 1f)
            })
            barRow.addView(TextView(this).apply {
                text = getString(R.string.retention_percent, row.avgRetentionPercent)
                textSize = 10.5f
                setTextColor(primary)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                gravity = Gravity.END
                val lp = LinearLayout.LayoutParams(dpPx(42), LinearLayout.LayoutParams.WRAP_CONTENT)
                lp.marginStart = dpPx(8)
                layoutParams = lp
            })
            item.addView(barRow)

            if (index < rows.size - 1) {
                item.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        1
                    ).apply { topMargin = dpPx(7) }
                    setBackgroundColor(border)
                })
            }
            courseMasteryRowsLayout.addView(item)
        }
    }

    private fun startFocusTimer() {
        if (focusTimerDialog?.isShowing == true) return
        val countdown = focusModel.countdown ?: StudyForecastEngine.FocusCountdown().also { focusModel.countdown = it }
        val dialog = FocusTimerDialog(this, countdown) { minutes ->
            repo.recordReviewEvent(LocalDate.now().toEpochDay(), 1)
            renderArchiveDashboard(repo.listSessions())
            toast("专注复习 $minutes 分钟 · 已计入今日复习")
        }
        focusTimerDialog = dialog
        dialog.setOnDismissListener {
            if (focusTimerDialog === dialog) {
                focusTimerDialog = null
                focusModel.countdown = null
            }
        }
        dialog.show()
    }

    private fun startDailyReview() {
        val todayEpochDay = LocalDate.now().toEpochDay()
        val dueItems = SpacedRepetitionEngine.collectDueCards(repo.listSessions(), todayEpochDay)
        if (dueItems.isEmpty()) {
            toast("今日暂无到期闪卡，先在课后生成闪卡吧")
            return
        }
        DailyReviewDialog.show(
            this,
            dueItems,
            todayEpochDay,
            onCardRated = { sessionId, updatedCard ->
                repo.updateFlashcardInSession(sessionId, updatedCard)
                repo.recordReviewEvent(todayEpochDay)
                val cur = LiveState.currentSession.value
                if (cur.id == sessionId) {
                    val nextCards = cur.flashcards.map {
                        if (it.id == updatedCard.id) updatedCard else it
                    }
                    LiveState.currentSession.value = cur.copy(flashcards = nextCards)
                }
            },
            onFinished = {
                renderArchiveList()
            }
        )
    }

    private fun loadSettingsIntoViews() {
        currentConfig = repo.loadConfig()
        selectedChunkSec = currentConfig.chunkSec
        cfgApiKeyInput.setText(currentConfig.apiKey)
        cfgBaseUrlInput.setText(currentConfig.baseUrl)
        cfgChatModelInput.setText(currentConfig.chatModel)
        cfgAsrModelInput.setText(currentConfig.asrModel)
        cfgVisionModelInput.setText(currentConfig.visionModel)
        cfgKeywordsInput.setText(currentConfig.keywords.joinToString(", "))
        cfgVibrateSwitch.isChecked = currentConfig.vibrate
        cfgAutoPptSwitch.isChecked = currentConfig.autoCapturePpt
        cfgLiveSummarySwitch.isChecked = currentConfig.liveSummaryEnabled
        cfgShakeMarkSwitch.isChecked = currentConfig.shakeToMarkEnabled
        cfgDeskGuardSwitch.isChecked = currentConfig.deskGuardEnabled
        refreshChunkButtons()
        refreshThemeButtons(currentConfig.themeMode)
    }

    private fun readSettingsDraft(): AppConfig {
        val kws = CoreLogic.parseKeywords(cfgKeywordsInput.text.toString())
        return AppConfig(
            apiKey = cfgApiKeyInput.text.toString().trim(),
            baseUrl = cfgBaseUrlInput.text.toString().trim().ifEmpty { CoreLogic.DEFAULT_BASE_URL },
            chatModel = cfgChatModelInput.text.toString().trim().ifEmpty { CoreLogic.DEFAULT_CHAT_MODEL },
            asrModel = cfgAsrModelInput.text.toString().trim().ifEmpty { CoreLogic.DEFAULT_ASR_MODEL },
            visionModel = cfgVisionModelInput.text.toString().trim().ifEmpty { CoreLogic.DEFAULT_VISION_MODEL },
            chunkSec = selectedChunkSec,
            vadThreshold = currentConfig.vadThreshold,
            keywords = kws.ifEmpty { CoreLogic.DEFAULT_KEYWORDS },
            vibrate = cfgVibrateSwitch.isChecked,
            autoCapturePpt = cfgAutoPptSwitch.isChecked,
            liveSummaryEnabled = cfgLiveSummarySwitch.isChecked,
            liveSummaryIntervalMin = currentConfig.liveSummaryIntervalMin,
            themeMode = currentConfig.themeMode,
            shakeToMarkEnabled = cfgShakeMarkSwitch.isChecked,
            deskGuardEnabled = cfgDeskGuardSwitch.isChecked
        )
    }

    private fun saveSettingsFromViews() {
        val draft = readSettingsDraft()
        repo.saveConfig(draft)
        currentConfig = repo.loadConfig()
    }

    private fun refreshChunkButtons() {
        val activeBg = ContextCompat.getColorStateList(this, R.color.primary)
        val white = ContextCompat.getColor(this, R.color.surface)
        val ink = ContextCompat.getColor(this, R.color.ink)
        val map = mapOf(
            8 to findViewById<MaterialButton>(R.id.chunk8Btn),
            12 to findViewById<MaterialButton>(R.id.chunk12Btn),
            20 to findViewById<MaterialButton>(R.id.chunk20Btn)
        )
        map.forEach { (sec, btn) ->
            val active = sec == selectedChunkSec
            btn.backgroundTintList = if (active) activeBg else null
            btn.setTextColor(if (active) white else ink)
        }
    }

    private fun shareMarkdown(session: ClassSession) {
        val md = CoreLogic.exportSessionMarkdown(session)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, session.courseTitle)
            putExtra(Intent.EXTRA_TEXT, md)
        }
        startActivity(Intent.createChooser(sendIntent, "分享或导出课堂笔记"))
    }

    private fun exportCurrentAudioToDownloads() {
        val session = LiveState.currentSession.value
        if (!hasLocalAudio(session)) {
            toast("本节暂无本地录音文件")
            return
        }
        val source = File(session.audioPath)
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                repo.exportAudioToPublicDownloads(source, session.courseTitle, session.id)
            }
            res.onSuccess { dest ->
                toast("已保存至文件管理：$dest")
            }.onFailure { err ->
                toast("导出录音失败：${err.message}")
            }
        }
    }

    private fun shareCurrentAudioFile() {
        val session = LiveState.currentSession.value
        if (!hasLocalAudio(session)) {
            toast("本节暂无本地录音文件")
            return
        }
        val file = File(session.audioPath)
        try {
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "audio/wav"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, session.courseTitle)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(sendIntent, "分享课堂录音 (.wav)"))
        } catch (e: Exception) {
            toast("无法分享录音：${e.message}")
        }
    }

    private fun updateHandoutButtons() {
        val enabled = pendingPdfExportSessionId == null && !exportingPdfHandout
        exportPdfHandoutBtn.isEnabled = enabled
        archivePdfHandoutButtons.forEach { it.isEnabled = enabled }
    }

    private fun requestPdfHandout(session: ClassSession) {
        if (pendingPdfExportSessionId != null || exportingPdfHandout) return
        if (session.id.isBlank()) {
            toast("当前课节无法导出，请重新打开后重试")
            return
        }
        val hasBody = HandoutLayoutEngine.hasBody(session)
        val options = mutableListOf<String>()
        val notesIndex = if (session.extraNotes.isNotBlank()) {
            options.add("个人笔记")
            options.lastIndex
        } else -1
        val transcriptIndex = if (session.segments.any { it.text.isNotBlank() }) {
            options.add("完整课堂字幕")
            options.lastIndex
        } else -1
        if (options.isEmpty()) {
            if (hasBody) launchHandoutPicker(session, Extras()) else toast("暂无可导出的讲义正文")
            return
        }
        val checked = BooleanArray(options.size)
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (hasBody) "讲义附加内容（可不选）" else "请选择讲义正文（至少一项）")
            .setMultiChoiceItems(options.toTypedArray(), checked) { d, index, selected ->
                checked[index] = selected
                (d as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = hasBody || checked.any { it }
            }
            .setNegativeButton("取消", null)
            .setPositiveButton("继续导出") { _, _ ->
                val extras = Extras(
                    notes = checked.getOrNull(notesIndex) == true,
                    transcript = checked.getOrNull(transcriptIndex) == true
                )
                launchHandoutPicker(session, extras)
            }.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = hasBody
    }

    private fun launchHandoutPicker(session: ClassSession, extras: Extras) {
        if (pendingPdfExportSessionId != null || exportingPdfHandout) return
        val audioName = CoreLogic.buildSafeAudioFileName(session.courseTitle, session.id)
        pendingExtras = extras
        pendingPdfExportSession = session
        pendingPdfExportSessionId = session.id
        updateHandoutButtons()
        try {
            createPdfHandoutLauncher.launch("${audioName.removeSuffix(".wav")}_讲义.pdf")
        } catch (_: ActivityNotFoundException) {
            pendingPdfExportSession = null
            pendingPdfExportSessionId = null
            updateHandoutButtons()
            toast("此设备无法打开系统文件选择器")
        }
    }

    private fun exportPdfHandout(uri: Uri, session: ClassSession, extras: Extras) {
        exportingPdfHandout = true
        updateHandoutButtons()
        lifecycleScope.launch {
            try {
                val pages = withContext(Dispatchers.IO) {
                    val output = contentResolver.openOutputStream(uri, "wt") ?: throw IOException("无法打开目标文件")
                    output.use { StudySheetPdfExporter.exportSessionPdf(this@MainActivity, session, it, extras) }
                }
                toast("已导出 PDF 讲义 · $pages 页")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                toast("导出 PDF 讲义失败，请确认目标位置可写后重试")
            } finally {
                exportingPdfHandout = false
                updateHandoutButtons()
            }
        }
    }

    private fun exportBackupToUri(uri: Uri) {
        val cur = LiveState.currentSession.value
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val json = repo.exportBackupJson(cur)
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                    } ?: throw IllegalStateException("无法打开目标文件")
                }
            }
            res.onSuccess {
                toast("已导出全部课堂归档备份")
            }.onFailure { err ->
                toast("导出备份失败：${err.message}")
            }
        }
    }

    private fun importBackupFromUri(uri: Uri) {
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                val raw = contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
                    ?: return@withContext Result.failure<CoreLogic.BackupMergeResult>(
                        IllegalStateException("无法读取所选文件")
                    )
                repo.importBackupJson(raw)
            }
            res.onSuccess { merged ->
                renderArchiveList()
                toast("已恢复归档：新增 ${merged.added} 节，更新 ${merged.updated} 节（共 ${merged.merged.size} 节）")
            }.onFailure { err ->
                toast(err.message ?: "导入备份失败")
            }
        }
    }

    private fun triggerQuickVibrate() {
        val pattern = longArrayOf(0, 200, 90, 200)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vm.defaultVibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
        } else {
            @Suppress("DEPRECATION")
            val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            v.vibrate(VibrationEffect.createWaveform(pattern, -1))
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
