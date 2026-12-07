package com.classradar.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.Editable
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.classradar.app.core.CoreLogic
import com.classradar.app.core.CoreLogic.AlertHit
import com.classradar.app.core.CoreLogic.AppConfig
import com.classradar.app.core.CoreLogic.ClassSession
import com.classradar.app.core.CoreLogic.TranscriptSegment
import com.classradar.app.data.AppRepository
import com.classradar.app.data.LiveState
import com.classradar.app.net.DashScopeClient
import com.classradar.app.service.ListenForegroundService
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var repo: AppRepository
    private var currentConfig = AppConfig()
    private var selectedChunkSec = 12
    private var activeTab = "listen"
    private var isSyncingFields = false

    private lateinit var courseTitleInput: EditText
    private lateinit var listenStatusPill: TextView
    private lateinit var metaStatsText: TextView
    private lateinit var alertBanner: LinearLayout
    private lateinit var alertBannerTitle: TextView
    private lateinit var alertBannerSnippet: TextView

    private lateinit var tabListenScroll: ScrollView
    private lateinit var tabArchiveContainer: LinearLayout
    private lateinit var tabSettingsScroll: ScrollView

    private lateinit var toggleListenBtn: MaterialButton
    private lateinit var micLevelBar: ProgressBar
    private lateinit var listenDetailText: TextView
    private lateinit var transcriptTextView: TextView
    private lateinit var manualNoteInput: EditText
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
    private lateinit var configFeedbackText: TextView
    private lateinit var cfgKeywordsInput: EditText
    private lateinit var cfgVibrateSwitch: SwitchCompat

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

        toggleListenBtn = findViewById(R.id.toggleListenBtn)
        micLevelBar = findViewById(R.id.micLevelBar)
        listenDetailText = findViewById(R.id.listenDetailText)
        transcriptTextView = findViewById(R.id.transcriptTextView)
        manualNoteInput = findViewById(R.id.manualNoteInput)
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
        configFeedbackText = findViewById(R.id.configFeedbackText)
        cfgKeywordsInput = findViewById(R.id.cfgKeywordsInput)
        cfgVibrateSwitch = findViewById(R.id.cfgVibrateSwitch)

        navListenBtn = findViewById(R.id.navListenBtn)
        navArchiveBtn = findViewById(R.id.navArchiveBtn)
        navSettingsBtn = findViewById(R.id.navSettingsBtn)
    }

    private fun bindListeners() {
        navListenBtn.setOnClickListener { switchTab("listen") }
        navArchiveBtn.setOnClickListener { switchTab("archive") }
        navSettingsBtn.setOnClickListener { switchTab("settings") }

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

        toggleListenBtn.setOnClickListener {
            if (LiveState.isListening.value) {
                stopListenService()
            } else {
                requestStartListening()
            }
        }

        findViewById<MaterialButton>(R.id.importAudioBtn).setOnClickListener {
            currentConfig = repo.loadConfig()
            if (currentConfig.apiKey.isBlank()) {
                toast("请先到「设置」页填入阿里云 API Key")
                switchTab("settings")
                return@setOnClickListener
            }
            pickAudioLauncher.launch(arrayOf("audio/*"))
        }

        findViewById<MaterialButton>(R.id.newSessionBtn).setOnClickListener {
            if (LiveState.isListening.value) {
                stopListenService()
            }
            LiveState.skippedSilenceCount.value = 0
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
            cm.setPrimaryClip(ClipData.newPlainText("课堂考点总结", sum))
            toast("考点总结已复制")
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
            snap.listening -> "监听中"
            snap.pending > 0 -> "转写中"
            else -> "待机"
        }
        listenStatusPill.setBackgroundColor(
            ContextCompat.getColor(this, if (snap.listening) R.color.red_soft else R.color.border)
        )
        listenStatusPill.setTextColor(
            ContextCompat.getColor(this, if (snap.listening) R.color.red else R.color.ink)
        )

        metaStatsText.text = "已记录 ${snap.session.segments.size} 段 · 跳过 ${snap.skipped} 段静音"
        listenDetailText.text = snap.statusText

        toggleListenBtn.text = if (snap.listening) "⏹ 停止听课" else "🎙️ 开始锁屏听课"
        toggleListenBtn.backgroundTintList = ContextCompat.getColorStateList(
            this,
            if (snap.listening) R.color.red else R.color.primary
        )

        if (snap.session.segments.isEmpty()) {
            transcriptTextView.text = "点击「开始锁屏听课」或导入短录音，字幕会实时显示在这里。"
        } else {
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

        alertCountLabel.text = "⚠️ 本节提醒命中（${snap.session.alerts.size}）"
        if (snap.session.alerts.isEmpty()) {
            alertsListText.text = "暂未命中关键词"
        } else {
            alertsListText.text = snap.session.alerts.joinToString("\n\n") { a ->
                "[${a.timeLabel}] 命中：${a.keywords.joinToString(" / ")}\n${a.snippet}"
            }
        }

        summaryOutputText.text = snap.session.summary.ifBlank {
            "课后点击上方按钮，自动提炼核心知识点、作业截止时间与 3 分钟复盘清单。"
        }
    }

    private fun switchTab(tab: String) {
        activeTab = tab
        tabListenScroll.visibility = if (tab == "listen") View.VISIBLE else View.GONE
        tabArchiveContainer.visibility = if (tab == "archive") View.VISIBLE else View.GONE
        tabSettingsScroll.visibility = if (tab == "settings") View.VISIBLE else View.GONE

        val primaryColor = ContextCompat.getColor(this, R.color.primary)
        val mutedColor = ContextCompat.getColor(this, R.color.muted)
        navListenBtn.setTextColor(if (tab == "listen") primaryColor else mutedColor)
        navArchiveBtn.setTextColor(if (tab == "archive") primaryColor else mutedColor)
        navSettingsBtn.setTextColor(if (tab == "settings") primaryColor else mutedColor)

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
        val intent = Intent(this, ListenForegroundService::class.java).apply {
            action = ListenForegroundService.ACTION_STOP
        }
        startService(intent)
        repo.upsertSession(LiveState.currentSession.value)
    }

    private fun appendManualSegment(text: String) {
        currentConfig = repo.loadConfig()
        val cur = LiveState.currentSession.value
        val sec = cur.segments.size * currentConfig.chunkSec
        val label = CoreLogic.formatClock(sec)
        val hits = CoreLogic.matchKeywords(text, currentConfig.keywords)
        val seg = TranscriptSegment("seg-${System.currentTimeMillis()}", sec, label, text, hits)
        val nextSegs = cur.segments + seg
        val nextAlerts = if (hits.isNotEmpty()) {
            val alert = AlertHit("alt-${System.currentTimeMillis()}", sec, label, hits, text)
            LiveState.activeBannerAlert.value = alert
            if (currentConfig.vibrate) triggerQuickVibrate()
            listOf(alert) + cur.alerts
        } else {
            cur.alerts
        }
        val saved = repo.upsertSession(cur.copy(segments = nextSegs, alerts = nextAlerts))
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

        val cur = LiveState.currentSession.value
        val transcript = cur.segments.joinToString("\n") { "[${it.timeLabel}] ${it.text}" }
        val extra = extraNotesInput.text.toString().trim()
        if (transcript.isBlank() && extra.isBlank()) {
            toast("请先录制课堂语音，或在上方粘贴 PPT 文字")
            return
        }

        summarizeBtn.isEnabled = false
        summarizeBtn.text = "⏳ 阿里云正在生成总结..."

        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                DashScopeClient.summarizeClass(currentConfig, cur.courseTitle, transcript, extra)
            }
            summarizeBtn.isEnabled = true
            summarizeBtn.text = "✨ 一键生成重点总结（阿里云）"

            res.onSuccess { summary ->
                val saved = repo.upsertSession(cur.copy(extraNotes = extra, summary = summary))
                LiveState.currentSession.value = saved
                toast("重点总结已生成")
            }.onFailure { err ->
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
                text = "$datePart · ${session.segments.size} 段字幕 · ${session.alerts.size} 次提醒" +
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
        cfgKeywordsInput.setText(currentConfig.keywords.joinToString(", "))
        cfgVibrateSwitch.isChecked = currentConfig.vibrate
        refreshChunkButtons()
    }

    private fun readSettingsDraft(): AppConfig {
        val kws = CoreLogic.parseKeywords(cfgKeywordsInput.text.toString())
        return AppConfig(
            apiKey = cfgApiKeyInput.text.toString().trim(),
            baseUrl = cfgBaseUrlInput.text.toString().trim().ifEmpty { CoreLogic.DEFAULT_BASE_URL },
            chatModel = cfgChatModelInput.text.toString().trim().ifEmpty { CoreLogic.DEFAULT_CHAT_MODEL },
            asrModel = cfgAsrModelInput.text.toString().trim().ifEmpty { CoreLogic.DEFAULT_ASR_MODEL },
            chunkSec = selectedChunkSec,
            vadThreshold = currentConfig.vadThreshold,
            keywords = kws.ifEmpty { CoreLogic.DEFAULT_KEYWORDS },
            vibrate = cfgVibrateSwitch.isChecked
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
