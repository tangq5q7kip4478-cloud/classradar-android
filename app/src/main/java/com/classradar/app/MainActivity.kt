package com.classradar.app

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.text.Editable
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.classradar.app.core.CoreLogic
import com.classradar.app.core.CoreLogic.AlertHit
import com.classradar.app.core.CoreLogic.AppConfig
import com.classradar.app.core.CoreLogic.ClassSession
import com.classradar.app.core.CoreLogic.TranscriptSegment
import com.classradar.app.core.CoreLogic.VisualAnchor
import com.classradar.app.data.AppRepository
import com.classradar.app.data.LiveState
import com.classradar.app.net.DashScopeClient
import com.classradar.app.service.ListenForegroundService
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_OPEN_CAMERA = "open_camera"
    }

    private lateinit var repo: AppRepository
    private var currentConfig = AppConfig()
    private var selectedChunkSec = 12
    private var activeTab = "listen"
    private var activeSubTab = "transcript" // transcript | anchors | summary
    private var isSyncingFields = false
    private var pendingCameraFile: File? = null
    private var renderedAnchorsKey = ""

    private lateinit var courseTitleInput: EditText
    private lateinit var listenStatusPill: TextView
    private lateinit var metaStatsText: TextView
    private lateinit var alertBanner: LinearLayout
    private lateinit var alertBannerTitle: TextView
    private lateinit var alertBannerSnippet: TextView

    private lateinit var tabListenScroll: ScrollView
    private lateinit var tabArchiveContainer: LinearLayout
    private lateinit var tabSettingsScroll: ScrollView

    private lateinit var heroTimerText: TextView
    private lateinit var recordButton: LinearLayout
    private lateinit var recordButtonIcon: TextView
    private lateinit var recordButtonLabel: TextView
    private lateinit var tileOverlay: LinearLayout
    private lateinit var tileOverlayLabel: TextView
    private lateinit var tileOverlaySub: TextView
    private lateinit var tileScreenPpt: LinearLayout
    private lateinit var tileScreenPptLabel: TextView
    private lateinit var tileScreenPptSub: TextView
    private lateinit var micLevelBar: ProgressBar
    private lateinit var listenDetailText: TextView

    private lateinit var subTabTranscriptBtn: TextView
    private lateinit var subTabAnchorsBtn: TextView
    private lateinit var subTabSummaryBtn: TextView
    private lateinit var subPanelTranscript: LinearLayout
    private lateinit var subPanelAnchors: LinearLayout
    private lateinit var subPanelSummary: LinearLayout

    private lateinit var anchorsHeaderLabel: TextView
    private lateinit var anchorsEmptyState: LinearLayout
    private lateinit var anchorsEmptyText: TextView
    private lateinit var anchorsListLayout: LinearLayout
    private lateinit var transcriptCountChip: TextView
    private lateinit var transcriptEmptyState: LinearLayout
    private lateinit var transcriptTextView: TextView
    private lateinit var manualNoteInput: EditText
    private lateinit var alertsCard: LinearLayout
    private lateinit var alertCountLabel: TextView
    private lateinit var alertsListText: TextView
    private lateinit var extraNotesInput: EditText
    private lateinit var summarizeBtn: MaterialButton
    private lateinit var summaryOutputText: TextView

    private lateinit var archiveSearchInput: EditText
    private lateinit var archiveListLayout: LinearLayout

    private lateinit var cfgApiKeyInput: EditText
    private lateinit var cfgBaseUrlInput: EditText
    private lateinit var cfgChatModelInput: EditText
    private lateinit var cfgAsrModelInput: EditText
    private lateinit var cfgVisionModelInput: EditText
    private lateinit var configFeedbackText: TextView
    private lateinit var cfgKeywordsInput: EditText
    private lateinit var cfgVibrateSwitch: SwitchCompat
    private lateinit var cfgAutoPptSwitch: SwitchCompat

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
        if (!success || rawFile == null || !rawFile.exists()) return@registerForActivityResult

        lifecycleScope.launch {
            val savedFile = withContext(Dispatchers.IO) {
                val bmp = decodeSampledBitmap(rawFile.absolutePath, maxSide = 1600) ?: return@withContext null
                val compressed = repo.saveBitmapAsJpeg(bmp, "camera")
                bmp.recycle()
                rawFile.delete()
                compressed
            }
            if (savedFile != null) {
                attachVisualAnchor(savedFile, kind = "camera_photo")
            } else {
                toast("读取照片失败")
            }
        }
    }

    private val pickImageLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val savedFile = withContext(Dispatchers.IO) {
                val bmp = contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                } ?: return@withContext null
                val compressed = repo.saveBitmapAsJpeg(bmp, "gallery")
                bmp.recycle()
                compressed
            }
            if (savedFile != null) {
                attachVisualAnchor(savedFile, kind = "gallery_photo")
            } else {
                toast("读取图片失败")
            }
        }
    }

    private val pickAudioLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            importAudioFile(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        repo = AppRepository(this)
        currentConfig = repo.loadConfig()
        selectedChunkSec = currentConfig.chunkSec

        bindViews()
        bindListeners()
        loadSettingsIntoViews()
        observeLiveState()
        switchTab("listen")
        switchSubTab("transcript")
        handleIncomingIntent(intent)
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

    private fun bindViews() {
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
        recordButtonIcon = findViewById(R.id.recordButtonIcon)
        recordButtonLabel = findViewById(R.id.recordButtonLabel)
        tileOverlay = findViewById(R.id.tileOverlay)
        tileOverlayLabel = findViewById(R.id.tileOverlayLabel)
        tileOverlaySub = findViewById(R.id.tileOverlaySub)
        tileScreenPpt = findViewById(R.id.tileScreenPpt)
        tileScreenPptLabel = findViewById(R.id.tileScreenPptLabel)
        tileScreenPptSub = findViewById(R.id.tileScreenPptSub)
        micLevelBar = findViewById(R.id.micLevelBar)
        listenDetailText = findViewById(R.id.listenDetailText)

        subTabTranscriptBtn = findViewById(R.id.subTabTranscriptBtn)
        subTabAnchorsBtn = findViewById(R.id.subTabAnchorsBtn)
        subTabSummaryBtn = findViewById(R.id.subTabSummaryBtn)
        subPanelTranscript = findViewById(R.id.subPanelTranscript)
        subPanelAnchors = findViewById(R.id.subPanelAnchors)
        subPanelSummary = findViewById(R.id.subPanelSummary)

        anchorsHeaderLabel = findViewById(R.id.anchorsHeaderLabel)
        anchorsEmptyState = findViewById(R.id.anchorsEmptyState)
        anchorsEmptyText = findViewById(R.id.anchorsEmptyText)
        anchorsListLayout = findViewById(R.id.anchorsListLayout)
        transcriptCountChip = findViewById(R.id.transcriptCountChip)
        transcriptEmptyState = findViewById(R.id.transcriptEmptyState)
        transcriptTextView = findViewById(R.id.transcriptTextView)
        manualNoteInput = findViewById(R.id.manualNoteInput)
        alertsCard = findViewById(R.id.alertsCard)
        alertCountLabel = findViewById(R.id.alertCountLabel)
        alertsListText = findViewById(R.id.alertsListText)
        extraNotesInput = findViewById(R.id.extraNotesInput)
        summarizeBtn = findViewById(R.id.summarizeBtn)
        summaryOutputText = findViewById(R.id.summaryOutputText)

        archiveSearchInput = findViewById(R.id.archiveSearchInput)
        archiveListLayout = findViewById(R.id.archiveListLayout)

        cfgApiKeyInput = findViewById(R.id.cfgApiKeyInput)
        cfgBaseUrlInput = findViewById(R.id.cfgBaseUrlInput)
        cfgChatModelInput = findViewById(R.id.cfgChatModelInput)
        cfgAsrModelInput = findViewById(R.id.cfgAsrModelInput)
        cfgVisionModelInput = findViewById(R.id.cfgVisionModelInput)
        configFeedbackText = findViewById(R.id.configFeedbackText)
        cfgKeywordsInput = findViewById(R.id.cfgKeywordsInput)
        cfgVibrateSwitch = findViewById(R.id.cfgVibrateSwitch)
        cfgAutoPptSwitch = findViewById(R.id.cfgAutoPptSwitch)

        navListenBtn = findViewById(R.id.navListenBtn)
        navArchiveBtn = findViewById(R.id.navArchiveBtn)
        navSettingsBtn = findViewById(R.id.navSettingsBtn)
    }

    private fun bindListeners() {
        navListenBtn.setOnClickListener { switchTab("listen") }
        navArchiveBtn.setOnClickListener { switchTab("archive") }
        navSettingsBtn.setOnClickListener { switchTab("settings") }

        subTabTranscriptBtn.setOnClickListener { switchSubTab("transcript") }
        subTabAnchorsBtn.setOnClickListener { switchSubTab("anchors") }
        subTabSummaryBtn.setOnClickListener { switchSubTab("summary") }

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
            }
        })

        extraNotesInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (isSyncingFields) return
                val cur = LiveState.currentSession.value
                LiveState.currentSession.value = cur.copy(extraNotes = s?.toString() ?: "")
            }
        })

        recordButton.setOnClickListener {
            if (LiveState.isListening.value) {
                stopListenService()
            } else {
                requestStartListening()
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

        findViewById<LinearLayout>(R.id.tileCamera).setOnClickListener {
            launchCameraCapture()
        }

        findViewById<LinearLayout>(R.id.tileImport).setOnClickListener {
            showImportPickerDialog()
        }

        findViewById<TextView>(R.id.newSessionBtn).setOnClickListener {
            if (LiveState.isListening.value) {
                stopListenService()
            }
            LiveState.skippedSilenceCount.value = 0
            LiveState.elapsedSec.value = 0
            LiveState.activeBannerAlert.value = null
            LiveState.currentSession.value = LiveState.createBlankSession()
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

        archiveSearchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                renderArchiveList()
            }
        })

        // Settings
        findViewById<MaterialButton>(R.id.presetTurboBtn).setOnClickListener { cfgChatModelInput.setText("qwen-turbo") }
        findViewById<MaterialButton>(R.id.presetPlusBtn).setOnClickListener { cfgChatModelInput.setText("qwen-plus") }
        findViewById<MaterialButton>(R.id.presetMaxBtn).setOnClickListener { cfgChatModelInput.setText("qwen-max") }
        findViewById<MaterialButton>(R.id.presetVlPlusBtn).setOnClickListener { cfgVisionModelInput.setText("qwen-vl-plus") }
        findViewById<MaterialButton>(R.id.presetVlMaxBtn).setOnClickListener { cfgVisionModelInput.setText("qwen-vl-max") }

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
                    configFeedbackText.text = "✓ 连接成功（${cfg.chatModel}）：$reply"
                    toast("连接成功！")
                }.onFailure { err ->
                    configFeedbackText.text = "✗ 连接失败：${err.message}"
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
        val options = arrayOf("🖼️ 从相册选图（绑定PPT/板书）", "🎙️ 导入短录音转写（≤ 7 MB）")
        AlertDialog.Builder(this)
            .setTitle("选择导入类型")
            .setItems(options) { _, which ->
                if (which == 0) {
                    pickImageLauncher.launch("image/*")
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
                tileOverlay.setBackgroundResource(if (overlay) R.drawable.bg_tile_active else 0)
                tileOverlayLabel.setTextColor(
                    ContextCompat.getColor(this@MainActivity, if (overlay) R.color.primary else R.color.ink)
                )
                tileOverlaySub.text = if (overlay) "已开启" else "未开启"
                tileOverlaySub.setTextColor(
                    ContextCompat.getColor(this@MainActivity, if (overlay) R.color.primary else R.color.muted)
                )

                tileScreenPpt.setBackgroundResource(if (screen) R.drawable.bg_tile_active else 0)
                tileScreenPptLabel.setTextColor(
                    ContextCompat.getColor(this@MainActivity, if (screen) R.color.primary else R.color.ink)
                )
                tileScreenPptSub.text = if (screen) "已联动" else "未联动"
                tileScreenPptSub.setTextColor(
                    ContextCompat.getColor(this@MainActivity, if (screen) R.color.primary else R.color.muted)
                )
            }
        }

        lifecycleScope.launch {
            LiveState.elapsedSec.collect { sec ->
                heroTimerText.text = CoreLogic.formatClock(sec)
            }
        }

        lifecycleScope.launch {
            LiveState.micLevel.collect { lvl ->
                micLevelBar.progress = lvl
            }
        }

        lifecycleScope.launch {
            LiveState.activeBannerAlert.collect { alert ->
                if (alert == null) {
                    alertBanner.visibility = View.GONE
                } else {
                    alertBannerTitle.text = "⚠️ 命中关键词：${alert.keywords.joinToString(" / ")}"
                    alertBannerSnippet.text = alert.snippet
                    alertBanner.visibility = View.VISIBLE
                }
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
            snap.listening -> "● 录音中"
            snap.pending > 0 -> "转写中"
            else -> "待机"
        }
        listenStatusPill.setBackgroundResource(
            if (snap.listening) R.drawable.bg_pill_live_glass else R.drawable.bg_pill_glass
        )
        listenStatusPill.setTextColor(Color.WHITE)

        metaStatsText.text =
            "${snap.session.segments.size} 段字幕 · ${snap.session.anchors.size} 处图/PPT · 静音跳过 ${snap.skipped}"
        listenDetailText.text = snap.statusText

        recordButton.setBackgroundResource(
            if (snap.listening) R.drawable.bg_record_live else R.drawable.bg_record_idle
        )
        recordButtonIcon.text = if (snap.listening) "⏹" else "🎙️"
        recordButtonLabel.text = if (snap.listening) "停止听课" else "开始听课"

        subTabAnchorsBtn.text = "图/PPT (${snap.session.anchors.size})"
        renderAnchorsList(snap.session.anchors)

        transcriptCountChip.text = "${snap.session.segments.size} 段"
        if (snap.session.segments.isEmpty()) {
            transcriptEmptyState.visibility = View.VISIBLE
            transcriptTextView.visibility = View.GONE
            transcriptTextView.text = ""
        } else {
            transcriptEmptyState.visibility = View.GONE
            transcriptTextView.visibility = View.VISIBLE
            val ssb = SpannableStringBuilder()
            snap.session.segments.forEachIndexed { idx, seg ->
                if (idx > 0) ssb.append("\n\n")
                val prefix = "[${seg.timeLabel}] "
                val startPrefix = ssb.length
                ssb.append(prefix)
                ssb.setSpan(
                    ForegroundColorSpan(ContextCompat.getColor(this, R.color.primary)),
                    startPrefix,
                    ssb.length,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )

                val bodyStart = ssb.length
                ssb.append(seg.text)
                val lowerText = seg.text.lowercase()
                for (kw in seg.hits) {
                    val idxHit = lowerText.indexOf(kw.lowercase())
                    if (idxHit >= 0) {
                        ssb.setSpan(
                            BackgroundColorSpan(Color.parseColor("#FDE047")),
                            bodyStart + idxHit,
                            bodyStart + idxHit + kw.length,
                            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                        )
                    }
                }
            }
            transcriptTextView.text = ssb
        }

        if (snap.session.alerts.isEmpty()) {
            alertsCard.visibility = View.GONE
        } else {
            alertsCard.visibility = View.VISIBLE
            alertCountLabel.text = "⚠️ 本节提醒命中（${snap.session.alerts.size}）"
            alertsListText.text = snap.session.alerts.joinToString("\n\n") { a ->
                "[${a.timeLabel}] 命中：${a.keywords.joinToString(" / ")}\n${a.snippet}"
            }
        }

        summaryOutputText.text = snap.session.summary.ifBlank {
            "课后点击上方按钮，自动提炼核心知识点、作业截止时间与 3 分钟复盘清单。"
        }
    }

    private fun renderAnchorsList(anchors: List<VisualAnchor>) {
        anchorsHeaderLabel.text = "音-图-PPT 锚定时间轴（${anchors.size}）"
        val key = anchors.joinToString("|") { "${it.id}:${it.caption.length}:${it.linkedTranscript.length}" }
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
                    }
                    top.addView(iv)
                }
            }

            val infoCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            infoCol.addView(TextView(this).apply {
                text = "${CoreLogic.anchorKindLabel(anc.kind)} · ${anc.timeLabel}"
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
                    text = "🎙️ 关联讲解：${anc.linkedTranscript}"
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.muted))
                    setPadding(0, 10, 0, 0)
                })
            }

            val btnBar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 10, 0, 0)
            }
            if (anc.imagePath.isNotBlank()) {
                val ocrBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = if (anc.caption.isBlank()) "🔍 AI识图" else "🔄 重新识图"
                    textSize = 11.5f
                    setOnClickListener { analyzeAnchorManually(anc) }
                }
                btnBar.addView(ocrBtn)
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
            row.addView(btnBar)

            anchorsListLayout.addView(row)
        }
    }

    private fun launchCameraCapture() {
        val rawFile = File(cacheDir, "cam_${System.currentTimeMillis()}.jpg")
        pendingCameraFile = rawFile
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", rawFile)
        takePictureLauncher.launch(uri)
    }

    private fun attachVisualAnchor(imageFile: File, kind: String) {
        val cur = LiveState.currentSession.value
        val timeSec = if (LiveState.isListening.value) {
            LiveState.elapsedSec.value
        } else {
            cur.segments.lastOrNull()?.timeSec ?: 0
        }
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
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                DashScopeClient.analyzeImage(currentConfig, f.readBytes(), anchor.kind)
            }
            res.onSuccess { caption ->
                if (caption.isNotBlank()) {
                    val cur = LiveState.currentSession.value
                    val updated = cur.anchors.map {
                        if (it.id == anchor.id) it.copy(caption = caption) else it
                    }
                    LiveState.currentSession.value = repo.upsertSession(cur.copy(anchors = updated))
                    if (!silentWhenNoKey) toast("识图完成")
                }
            }.onFailure { err ->
                if (!silentWhenNoKey) toast("识图失败：${err.message}")
            }
        }
    }

    private fun decodeSampledBitmap(path: String, maxSide: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        val longest = maxOf(opts.outWidth, opts.outHeight)
        var sample = 1
        while (longest / sample > maxSide) {
            sample *= 2
        }
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun sendServiceAction(action: String) {
        val intent = Intent(this, ListenForegroundService::class.java).apply { this.action = action }
        startService(intent)
    }

    private fun switchSubTab(sub: String) {
        activeSubTab = sub
        subPanelTranscript.visibility = if (sub == "transcript") View.VISIBLE else View.GONE
        subPanelAnchors.visibility = if (sub == "anchors") View.VISIBLE else View.GONE
        subPanelSummary.visibility = if (sub == "summary") View.VISIBLE else View.GONE

        val primaryColor = ContextCompat.getColor(this, R.color.primary)
        val mutedColor = ContextCompat.getColor(this, R.color.muted)
        val map = mapOf(
            "transcript" to subTabTranscriptBtn,
            "anchors" to subTabAnchorsBtn,
            "summary" to subTabSummaryBtn
        )
        map.forEach { (key, btn) ->
            val selected = key == sub
            btn.setBackgroundResource(if (selected) R.drawable.bg_segment_active else 0)
            btn.setTextColor(if (selected) Color.WHITE else mutedColor)
        }
    }

    private fun switchTab(tab: String) {
        activeTab = tab
        tabListenScroll.visibility = if (tab == "listen") View.VISIBLE else View.GONE
        tabArchiveContainer.visibility = if (tab == "archive") View.VISIBLE else View.GONE
        tabSettingsScroll.visibility = if (tab == "settings") View.VISIBLE else View.GONE

        val primaryColor = ContextCompat.getColor(this, R.color.primary)
        val mutedColor = ContextCompat.getColor(this, R.color.muted)
        val navMap = mapOf(
            "listen" to navListenBtn,
            "archive" to navArchiveBtn,
            "settings" to navSettingsBtn
        )
        navMap.forEach { (key, btn) ->
            val selected = key == tab
            btn.setBackgroundResource(if (selected) R.drawable.bg_nav_active else 0)
            btn.setTextColor(if (selected) primaryColor else mutedColor)
            btn.setTypeface(null, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }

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
        repo.upsertSession(LiveState.currentSession.value)
        val intent = Intent(this, ListenForegroundService::class.java).apply {
            action = ListenForegroundService.ACTION_START
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopListenService() {
        sendServiceAction(ListenForegroundService.ACTION_STOP)
        repo.upsertSession(LiveState.currentSession.value)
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
            cur = cur.copy(anchors = enrichedAnchors, extraNotes = extra)

            val res = withContext(Dispatchers.IO) {
                DashScopeClient.summarizeClass(currentConfig, cur.courseTitle, transcript, extra, enrichedAnchors)
            }
            summarizeBtn.isEnabled = true
            summarizeBtn.text = "✨ 一键融合总结（音 + 图 + PPT）"

            res.onSuccess { summary ->
                val saved = repo.upsertSession(cur.copy(summary = summary))
                LiveState.currentSession.value = saved
                switchSubTab("summary")
                toast("音-图-PPT 融合总结已生成")
            }.onFailure { err ->
                LiveState.currentSession.value = repo.upsertSession(cur)
                toast("生成总结失败：${err.message}")
            }
        }
    }

    private fun renderArchiveList() {
        archiveListLayout.removeAllViews()
        val query = archiveSearchInput.text.toString()
        val matched = CoreLogic.searchSessions(repo.listSessions(), query)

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
                text = "$datePart · ${session.segments.size} 段字幕 · ${session.anchors.size} 处图/PPT" +
                    if (session.summary.isNotBlank()) " · 已生成总结" else ""
                textSize = 12f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.muted))
                setPadding(0, 8, 0, 10)
            }
            card.addView(titleTv)
            card.addView(metaTv)

            if (snippet.isNotBlank()) {
                val hitTv = TextView(this).apply {
                    text = "命中：$snippet"
                    textSize = 12.5f
                    setTextColor(Color.parseColor("#1E40AF"))
                    setBackgroundColor(Color.parseColor("#EFF6FF"))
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
                    LiveState.currentSession.value = session
                    switchTab("listen")
                    toast("已加载「${session.courseTitle}」")
                }
            }
            val shareBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "分享 .md"
                textSize = 12f
                setOnClickListener { shareMarkdown(session) }
            }
            val delBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "删除"
                textSize = 12f
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.red))
                setOnClickListener {
                    repo.deleteSession(session.id)
                    renderArchiveList()
                    toast("已删除归档")
                }
            }
            btnRow.addView(openBtn)
            btnRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(16, 1) })
            btnRow.addView(shareBtn)
            btnRow.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(16, 1) })
            btnRow.addView(delBtn)

            card.addView(btnRow)
            archiveListLayout.addView(card)
        }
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
        refreshChunkButtons()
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
            autoCapturePpt = cfgAutoPptSwitch.isChecked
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
