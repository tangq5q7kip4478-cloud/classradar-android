package com.classradar.app.service

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.ImageReader
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.classradar.app.MainActivity
import com.classradar.app.R
import com.classradar.app.core.AudioRhythmEngine
import com.classradar.app.core.CoreLogic
import com.classradar.app.core.CoreLogic.AlertHit
import com.classradar.app.core.CoreLogic.TranscriptSegment
import com.classradar.app.core.CoreLogic.VisualAnchor
import com.classradar.app.data.AppRepository
import com.classradar.app.data.LiveState
import com.classradar.app.net.DashScopeClient
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class ListenForegroundService : Service() {

    companion object {
        const val ACTION_START = "com.classradar.app.START_LISTEN"
        const val ACTION_STOP = "com.classradar.app.STOP_LISTEN"
        const val ACTION_ATTACH_PROJECTION = "com.classradar.app.ATTACH_PROJECTION"
        const val ACTION_STOP_PROJECTION = "com.classradar.app.STOP_PROJECTION"
        const val ACTION_CAPTURE_SCREEN_PPT = "com.classradar.app.CAPTURE_SCREEN_PPT"
        const val ACTION_MARK_KEY_MOMENT = "com.classradar.app.MARK_KEY_MOMENT"
        const val ACTION_MARK_CONFUSED = "com.classradar.app.MARK_CONFUSED"
        const val ACTION_TOGGLE_OVERLAY = "com.classradar.app.TOGGLE_OVERLAY"
        const val ACTION_SHOW_OVERLAY = "com.classradar.app.SHOW_OVERLAY"
        const val ACTION_TRIGGER_LIVE_CHAPTER = "com.classradar.app.TRIGGER_LIVE_CHAPTER"

        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        const val CHANNEL_ONGOING = "listen_ongoing"
        const val CHANNEL_ALERT = "keyword_alert"
        private const val NOTIF_ONGOING_ID = 1001
        private const val SAMPLE_RATE = 16000
    }

    private lateinit var repo: AppRepository
    private val mainHandler = Handler(Looper.getMainLooper())
    private var screenThread: HandlerThread? = null
    private var screenHandler: Handler? = null

    private var wakeLock: PowerManager.WakeLock? = null
    private var audioRecord: AudioRecord? = null
    @Volatile
    private var recordThread: Thread? = null
    @Volatile
    private var asrExecutor: ExecutorService? = null
    private var visionExecutor: ExecutorService? = null
    private var chapterExecutor: ExecutorService? = null

    private var overlayController: FloatingOverlayController? = null
    private var rhythmEngine: AudioRhythmEngine? = null
    private var sensorController: ClassroomSensorController? = null
    private var lastRhythmUiMs = 0L
    private var lastRhythmPersistMs = 0L
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    @Volatile
    private var latestFrameBitmap: Bitmap? = null
    private val frameLock = Any()
    private var lastFrameProcessMs = 0L
    private var lastAutoPptCheckMs = 0L
    private var lastAutoPptHash: Long? = null

    @Volatile
    private var running = false
    private var sessionStartMs = 0L
    private var baseElapsedSec = 0

    private val tickerRunnable = object : Runnable {
        override fun run() {
            if (running && sessionStartMs > 0L) {
                LiveState.elapsedSec.value =
                    baseElapsedSec + ((System.currentTimeMillis() - sessionStartMs) / 1000L).toInt()
            }
            refreshOverlayStatus()
            if (running || overlayController?.isShowing == true || mediaProjection != null) {
                mainHandler.postDelayed(this, 1000L)
            }
        }
    }

    private fun refreshOverlayStatus() {
        val overlay = overlayController?.takeIf { it.isShowing } ?: return
        overlay.updateStatus(
            isListening = running,
            elapsedSec = LiveState.elapsedSec.value,
            screenLinked = mediaProjection != null,
            caption = LiveState.latestCaption.value,
            liveChapter = LiveState.latestLiveChapter.value,
            liveDb = LiveState.liveDb.value,
            rhythmLabel = LiveState.liveRhythmLabel.value,
            deskGuard = LiveState.liveDeskGuardActive.value
        )
    }

    override fun onCreate() {
        super.onCreate()
        repo = AppRepository(this)
        ensureChannels()
        visionExecutor = Executors.newSingleThreadExecutor()
        chapterExecutor = Executors.newSingleThreadExecutor()
        screenThread = HandlerThread("ClassRadar-ScreenReader").apply { start() }
        screenHandler = Handler(screenThread!!.looper)
        overlayController = FloatingOverlayController(
            context = this,
            onCapturePpt = { captureScreenPptAnchor() },
            onOpenCamera = { openMainForCamera() },
            onMarkKey = { markKeyMomentAnchor() },
            onOpenHome = { openMainHome() },
            onCloseOverlay = { hideOverlayAndStopIfIdle() },
            onMarkConfused = { markConfusedMomentAnchor() }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopListening()
                if (mediaProjection != null) {
                    startForegroundWithTypes(includeMic = false, includeProjection = true)
                } else {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                }
                if (recordThread == null && mediaProjection == null && overlayController?.isShowing != true) {
                    stopSelf()
                }
            }
            ACTION_ATTACH_PROJECTION -> {
                val code = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                @Suppress("DEPRECATION")
                val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                if (code == Activity.RESULT_OK && data != null) {
                    attachMediaProjection(code, data)
                }
            }
            ACTION_STOP_PROJECTION -> {
                stopScreenCapture()
                if (!running && overlayController?.isShowing != true) {
                    stopSelf()
                }
            }
            ACTION_CAPTURE_SCREEN_PPT -> captureScreenPptAnchor()
            ACTION_MARK_KEY_MOMENT -> markKeyMomentAnchor()
            ACTION_MARK_CONFUSED -> markConfusedMomentAnchor()
            ACTION_TOGGLE_OVERLAY -> {
                if (overlayController?.isShowing == true) {
                    hideOverlayAndStopIfIdle()
                } else {
                    showOverlayInternal()
                }
            }
            ACTION_SHOW_OVERLAY -> showOverlayInternal()
            ACTION_TRIGGER_LIVE_CHAPTER -> maybeTriggerLiveChapter(force = true)
            ACTION_START -> {
                if (!running) {
                    startListening()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun hideOverlayAndStopIfIdle() {
        overlayController?.hide()
        LiveState.isOverlayActive.value = false
        if (!running && mediaProjection == null) {
            stopSelf()
        }
    }

    private fun startForegroundWithTypes(includeMic: Boolean, includeProjection: Boolean): Boolean {
        val hasMicPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        val msg = when {
            includeMic && includeProjection -> "正在听课 · 屏幕 PPT 已联动"
            includeProjection -> "屏幕 PPT 已联动 · 点悬浮窗抓图"
            else -> "正在后台收音 · 静音自动跳过"
        }
        val notif = buildOngoingNotification(msg)

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                var types = 0
                if (includeMic && hasMicPerm) {
                    types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                }
                if (includeProjection) {
                    types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                }
                if (types == 0) return false
                startForeground(NOTIF_ONGOING_ID, notif, types)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                if (includeProjection) {
                    startForeground(NOTIF_ONGOING_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
                } else if (includeMic && hasMicPerm) {
                    startForeground(NOTIF_ONGOING_ID, notif, 0)
                } else {
                    return false
                }
            } else {
                startForeground(NOTIF_ONGOING_ID, notif)
            }
            true
        } catch (t: Throwable) {
            LiveState.toastMessage.value = "前台服务启动受限：${t.message}"
            false
        }
    }

    private fun startListening() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            LiveState.toastMessage.value = "缺少麦克风权限，无法开始收音"
            if (mediaProjection == null && overlayController?.isShowing != true) stopSelf()
            return
        }

        if (!startForegroundWithTypes(includeMic = true, includeProjection = mediaProjection != null)) {
            return
        }

        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ClassRadar:ListenWakeLock").apply {
            acquire(3 * 60 * 60 * 1000L)
        }

        val localAsrExec = Executors.newSingleThreadExecutor()
        asrExecutor = localAsrExec
        val cur = LiveState.currentSession.value
        val audioFile = repo.audioFileForSession(cur.id)
        val existingSec = if (audioFile.exists() && audioFile.length() > 44L) {
            ((audioFile.length() - 44L) / (SAMPLE_RATE * 2L)).toInt()
        } else {
            0
        }
        baseElapsedSec = existingSec
        val updatedCur = if (cur.audioPath != audioFile.absolutePath || cur.audioDurationSec != existingSec) {
            repo.upsertSession(cur.copy(audioPath = audioFile.absolutePath, audioDurationSec = existingSec))
        } else {
            cur
        }
        LiveState.currentSession.value = updatedCur

        val cfg = repo.loadConfig()
        val engine = rhythmEngine ?: AudioRhythmEngine(bucketSeconds = 5).also { rhythmEngine = it }
        engine.reset(
            initialTimeline = updatedCur.energyTimeline,
            initialEmphasis = updatedCur.emphasisMarksSec
        )
        LiveState.liveDb.value = 0
        LiveState.liveRhythmLabel.value = "平稳讲解"
        LiveState.liveEmphasisCount.value = updatedCur.emphasisMarksSec.size
        lastRhythmUiMs = 0L
        lastRhythmPersistMs = System.currentTimeMillis()

        sensorController?.stop()
        sensorController = ClassroomSensorController(
            context = this,
            onShakeBlindMark = {
                mainHandler.post {
                    markConfusedMomentAnchor(vibrate = false)
                    triggerShakeVibrate()
                    LiveState.toastMessage.value =
                        "📳 摇一摇已盲标不懂（${CoreLogic.formatClock(currentElapsedSec())}）"
                }
            },
            onDeskGuardChanged = { active ->
                mainHandler.post {
                    LiveState.liveDeskGuardActive.value = active
                    refreshOverlayStatus()
                }
            }
        ).also {
            it.start(cfg.shakeToMarkEnabled, cfg.deskGuardEnabled)
        }

        running = true
        sessionStartMs = System.currentTimeMillis()
        LiveState.elapsedSec.value = baseElapsedSec
        LiveState.isListening.value = true
        LiveState.statusText.value = "锁屏监听中 · 静音段自动跳过"

        mainHandler.removeCallbacks(tickerRunnable)
        mainHandler.post(tickerRunnable)
        recordThread = Thread(
            { captureLoop(audioFile, updatedCur.id, localAsrExec) },
            "ClassRadar-AudioCapture"
        ).apply { start() }
    }

    private fun showOverlayInternal() {
        val ok = overlayController?.show() == true
        LiveState.isOverlayActive.value = ok
        if (ok) {
            mainHandler.removeCallbacks(tickerRunnable)
            mainHandler.post(tickerRunnable)
            refreshOverlayStatus()
        } else {
            LiveState.toastMessage.value = "请先授予「显示在其他应用上层」悬浮窗权限"
        }
    }

    private fun attachMediaProjection(resultCode: Int, data: Intent) {
        stopScreenCapture()

        // Only include MICROPHONE type if mic is actually running AND permitted
        if (!startForegroundWithTypes(includeMic = running, includeProjection = true)) {
            LiveState.toastMessage.value = "无法启动屏幕联动前台服务"
            return
        }

        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = mpm.getMediaProjection(resultCode, data) ?: run {
                LiveState.toastMessage.value = "未获取到屏幕投影权限"
                return
            }

            mediaProjection = projection
            projection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    mainHandler.post {
                        stopScreenCapture()
                        LiveState.toastMessage.value = "屏幕 PPT 联动已结束"
                    }
                }
            }, mainHandler)

            val dm = resources.displayMetrics
            val targetW = 720.coerceAtMost(dm.widthPixels.coerceAtLeast(360))
            val targetH = ((dm.heightPixels.toFloat() / dm.widthPixels.coerceAtLeast(1)) * targetW)
                .roundToInt().coerceAtLeast(640)
            val densityDpi = dm.densityDpi.coerceAtLeast(160)

            val reader = ImageReader.newInstance(targetW, targetH, PixelFormat.RGBA_8888, 2)
            imageReader = reader
            val readerHandler = screenHandler ?: mainHandler

            reader.setOnImageAvailableListener({ ir ->
                val img = try {
                    ir.acquireLatestImage()
                } catch (_: Throwable) {
                    null
                } ?: return@setOnImageAvailableListener

                try {
                    val now = System.currentTimeMillis()
                    if (now - lastFrameProcessMs < 1100L) return@setOnImageAvailableListener
                    lastFrameProcessMs = now

                    val plane = img.planes.firstOrNull() ?: return@setOnImageAvailableListener
                    val buffer = plane.buffer
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    if (pixelStride <= 0) return@setOnImageAvailableListener

                    val rowPadding = (rowStride - pixelStride * img.width).coerceAtLeast(0)
                    val rawBitmap = Bitmap.createBitmap(
                        img.width + rowPadding / pixelStride,
                        img.height,
                        Bitmap.Config.ARGB_8888
                    )
                    rawBitmap.copyPixelsFromBuffer(buffer)
                    val cropped = Bitmap.createBitmap(rawBitmap, 0, 0, img.width, img.height)
                    if (rawBitmap !== cropped) rawBitmap.recycle()

                    synchronized(frameLock) {
                        latestFrameBitmap?.recycle()
                        latestFrameBitmap = cropped
                    }

                    maybeAutoCapturePpt(cropped, now)
                } catch (_: Throwable) {
                } finally {
                    try {
                        img.close()
                    } catch (_: Throwable) {
                    }
                }
            }, readerHandler)

            virtualDisplay = projection.createVirtualDisplay(
                "ClassRadar-ScreenPPT",
                targetW,
                targetH,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                readerHandler
            )

            LiveState.isScreenCaptureActive.value = true
            LiveState.latestCaption.value = "🖥️ 已联动屏幕 PPT · 点「截PPT」随时抓图绑定"
            showOverlayInternal()
        } catch (t: Throwable) {
            stopScreenCapture()
            LiveState.toastMessage.value = "屏幕联动失败：${t.message ?: "系统限制"}"
        }
    }

    private fun maybeAutoCapturePpt(frame: Bitmap, nowMs: Long) {
        if (frame.isRecycled) return
        val cfg = repo.loadConfig()
        if (!cfg.autoCapturePpt) return
        if (nowMs - lastAutoPptCheckMs < 4000L) return
        lastAutoPptCheckMs = nowMs

        val thumb = Bitmap.createScaledBitmap(frame, 9, 8, true)
        val gray = IntArray(72)
        var sumLuma = 0L
        for (y in 0 until 8) {
            for (x in 0 until 9) {
                val px = thumb.getPixel(x, y)
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                val luma = (r * 30 + g * 59 + b * 11) / 100
                gray[y * 9 + x] = luma
                sumLuma += luma
            }
        }
        thumb.recycle()
        if (sumLuma / 72 < 12) return

        val hash = CoreLogic.computeDHash64(gray)
        val prev = lastAutoPptHash
        if (prev == null || CoreLogic.hammingDistance64(prev, hash) >= 10) {
            lastAutoPptHash = hash
            saveBitmapAsAnchor(frame, kind = "screen_ppt", feedbackPrefix = "自动感知新PPT页")
        }
    }

    private fun captureScreenPptAnchor() {
        val snapshot = synchronized(frameLock) {
            latestFrameBitmap?.takeIf { !it.isRecycled }?.let { bmp ->
                bmp.config?.let { cfg -> bmp.copy(cfg, false) } ?: bmp.copy(Bitmap.Config.ARGB_8888, false)
            }
        }
        if (snapshot == null) {
            val tip = if (mediaProjection == null) {
                "请先回主页点「录屏PPT」授权屏幕共享"
            } else {
                "正在等待第一帧屏幕画面，请 1 秒后再试"
            }
            LiveState.toastMessage.value = tip
            LiveState.latestCaption.value = "⚠️ $tip"
            return
        }
        saveBitmapAsAnchor(snapshot, kind = "screen_ppt", feedbackPrefix = "已锚定屏幕PPT")
        snapshot.recycle()
    }

    private fun markKeyMomentAnchor() {
        val snapshot = synchronized(frameLock) {
            latestFrameBitmap?.takeIf { !it.isRecycled }?.let { bmp ->
                bmp.config?.let { cfg -> bmp.copy(cfg, false) } ?: bmp.copy(Bitmap.Config.ARGB_8888, false)
            }
        }
        if (snapshot != null) {
            saveBitmapAsAnchor(snapshot, kind = "screen_ppt", feedbackPrefix = "已标重点 + PPT")
            snapshot.recycle()
            return
        }

        val timeSec = currentElapsedSec()
        val label = CoreLogic.formatClock(timeSec)
        val sessionId = LiveState.currentSession.value.id
        val anchor = VisualAnchor(
            id = "anc-${System.currentTimeMillis()}",
            timeSec = timeSec,
            timeLabel = label,
            kind = "key_mark",
            caption = "重点时刻标记",
            linkedTranscript = ""
        )
        repo.updateSessionById(sessionId) { latest ->
            val linked = CoreLogic.findSurroundingTranscript(latest.segments, timeSec)
            latest.copy(anchors = listOf(anchor.copy(linkedTranscript = linked)) + latest.anchors)
        }
        LiveState.latestCaption.value = "🔖 已标记重点时刻 @ $label"
        triggerShortVibrate()
    }

    private fun markConfusedMomentAnchor(vibrate: Boolean = true) {
        val timeSec = currentElapsedSec()
        val label = CoreLogic.formatClock(timeSec)
        val sessionId = LiveState.currentSession.value.id

        val snapshot = if (mediaProjection != null) {
            synchronized(frameLock) {
                latestFrameBitmap?.takeIf { !it.isRecycled }?.let { bmp ->
                    bmp.config?.let { cfg -> bmp.copy(cfg, false) } ?: bmp.copy(Bitmap.Config.ARGB_8888, false)
                }
            }
        } else {
            null
        }

        var imagePath = ""
        if (snapshot != null) {
            try {
                imagePath = repo.saveBitmapAsJpeg(snapshot, "confused_mark").absolutePath
            } catch (_: Throwable) {
            } finally {
                snapshot.recycle()
            }
        }

        val anchor = VisualAnchor(
            id = "anc-${System.currentTimeMillis()}",
            timeSec = timeSec,
            timeLabel = label,
            kind = "confused_mark",
            imagePath = imagePath,
            caption = "没听懂 · 待课后重点拆解",
            linkedTranscript = ""
        )
        repo.updateSessionById(sessionId) { latest ->
            val linked = CoreLogic.findSurroundingTranscript(latest.segments, timeSec)
            latest.copy(anchors = listOf(anchor.copy(linkedTranscript = linked)) + latest.anchors)
        }
        LiveState.latestCaption.value = "❓ 已标记不懂时刻 @ $label"
        if (vibrate) triggerShortVibrate()
    }

    private fun saveBitmapAsAnchor(bitmap: Bitmap, kind: String, feedbackPrefix: String) {
        val file = repo.saveBitmapAsJpeg(bitmap, kind)
        val timeSec = currentElapsedSec()
        val label = CoreLogic.formatClock(timeSec)
        val targetSessionId = LiveState.currentSession.value.id
        val anchor = VisualAnchor(
            id = "anc-${System.currentTimeMillis()}",
            timeSec = timeSec,
            timeLabel = label,
            kind = kind,
            imagePath = file.absolutePath,
            caption = "",
            linkedTranscript = ""
        )
        repo.updateSessionById(targetSessionId) { latest ->
            val linked = CoreLogic.findSurroundingTranscript(latest.segments, timeSec)
            latest.copy(anchors = listOf(anchor.copy(linkedTranscript = linked)) + latest.anchors)
        }
        LiveState.latestCaption.value = "✓ $feedbackPrefix @ $label（正在识图...）"
        triggerShortVibrate()

        analyzeAnchorInBackground(targetSessionId, anchor.id, file, kind, label, feedbackPrefix)
    }

    private fun analyzeAnchorInBackground(
        sessionId: String,
        anchorId: String,
        imageFile: File,
        kind: String,
        label: String,
        feedbackPrefix: String
    ) {
        val exec = visionExecutor ?: return
        exec.execute {
            val cfg = repo.loadConfig()
            if (cfg.apiKey.isBlank()) return@execute
            val bytes = try {
                imageFile.readBytes()
            } catch (_: Exception) {
                return@execute
            }
            val res = DashScopeClient.analyzeImage(cfg, bytes, kind)
            res.onSuccess { caption ->
                if (caption.isNotBlank()) {
                    repo.updateSessionById(sessionId) { latest ->
                        val updatedAnchors = latest.anchors.map {
                            if (it.id == anchorId) it.copy(caption = caption) else it
                        }
                        latest.copy(anchors = updatedAnchors)
                    }
                    LiveState.latestCaption.value = "✓ $feedbackPrefix @ $label：${caption.take(40)}"
                    maybeTriggerLiveChapter(force = false)
                }
            }
        }
    }

    private fun openMainForCamera() {
        val i = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(MainActivity.EXTRA_OPEN_CAMERA, true)
        }
        startActivity(i)
    }

    private fun openMainHome() {
        val i = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(i)
    }

    private fun currentElapsedSec(): Int {
        if (running && sessionStartMs > 0L) {
            return baseElapsedSec + ((System.currentTimeMillis() - sessionStartMs) / 1000L).toInt()
        }
        val cur = LiveState.currentSession.value
        return maxOf(cur.audioDurationSec, cur.segments.lastOrNull()?.timeSec ?: 0)
    }

    private fun captureLoop(audioFile: File, sessionId: String, asrExec: ExecutorService) {
        val selfThread = Thread.currentThread()
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(SAMPLE_RATE)

        val recorder = try {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                throw SecurityException("缺少麦克风权限")
            }
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
        } catch (e: Exception) {
            LiveState.toastMessage.value = "打开麦克风失败：${e.message}"
            asrExec.shutdown()
            if (asrExecutor === asrExec) asrExecutor = null
            if (recordThread === selfThread) recordThread = null
            stopListening()
            return
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            LiveState.toastMessage.value = "麦克风初始化失败"
            asrExec.shutdown()
            if (asrExecutor === asrExec) asrExecutor = null
            if (recordThread === selfThread) recordThread = null
            stopListening()
            return
        }

        audioRecord = recorder
        val wavWriter = WavStreamWriter(audioFile, SAMPLE_RATE)
        val readBuf = ShortArray(1600)
        var cfg = repo.loadConfig()
        var lastCfgRefreshMs = System.currentTimeMillis()
        var chunkCapacity = cfg.chunkSec * SAMPLE_RATE
        var chunkPcm = ShortArray(chunkCapacity)
        var chunkLen = 0
        var peakRms = 0.0
        var chunkStartSec = baseElapsedSec

        try {
            recorder.startRecording()
            while (running) {
                val n = recorder.read(readBuf, 0, readBuf.size)
                if (n <= 0) continue

                wavWriter.writeSamples(readBuf, n)
                val rms = CoreLogic.computePcm16Rms(readBuf, n)
                if (rms > peakRms) peakRms = rms
                LiveState.micLevel.value = (rms * 420.0).roundToInt().coerceIn(0, 100)

                val now = System.currentTimeMillis()
                val rhythm = rhythmEngine
                if (rhythm != null) {
                    val frame = rhythm.analyzePcm16(readBuf, n, currentElapsedSec())
                    if (frame.isEmphasisSpike || now - lastRhythmUiMs >= 180L) {
                        lastRhythmUiMs = now
                        LiveState.liveDb.value = frame.db.roundToInt()
                        LiveState.liveRhythmLabel.value = frame.stateLabel
                        LiveState.liveEmphasisCount.value = rhythm.snapshotEmphasisMarks().size
                        if (LiveState.isOverlayActive.value) mainHandler.post { refreshOverlayStatus() }
                    }
                    persistRhythmSnapshot(sessionId)
                }

                if (now - lastCfgRefreshMs >= 4000L) {
                    cfg = repo.loadConfig()
                    lastCfgRefreshMs = now
                }
                val desiredCapacity = cfg.chunkSec * SAMPLE_RATE
                if (chunkLen == 0 && desiredCapacity != chunkCapacity) {
                    chunkCapacity = desiredCapacity
                    chunkPcm = ShortArray(chunkCapacity)
                }

                val toCopy = n.coerceAtMost(chunkCapacity - chunkLen)
                if (toCopy > 0) {
                    System.arraycopy(readBuf, 0, chunkPcm, chunkLen, toCopy)
                    chunkLen += toCopy
                }

                if (chunkLen >= chunkCapacity) {
                    flushChunk(chunkPcm, chunkLen, peakRms, chunkStartSec, cfg.vadThreshold, sessionId, asrExec)
                    chunkLen = 0
                    peakRms = 0.0
                    chunkStartSec = baseElapsedSec + ((System.currentTimeMillis() - sessionStartMs) / 1000L).toInt()
                }
            }

            if (chunkLen >= (SAMPLE_RATE * 3) / 2) {
                flushChunk(chunkPcm, chunkLen, peakRms, chunkStartSec, cfg.vadThreshold, sessionId, asrExec)
            }
        } finally {
            try {
                recorder.stop()
            } catch (_: Exception) {
            }
            recorder.release()
            audioRecord = null
            try {
                persistRhythmSnapshot(sessionId, force = true)
            } catch (_: Throwable) {
            }
            wavWriter.close()
            val finalDur = wavWriter.durationSec()
            if (finalDur > 0) {
                val saved = repo.updateSessionById(sessionId) { latest ->
                    latest.copy(audioDurationSec = finalDur)
                }
                if (saved != null) {
                    val exported = repo.exportAudioToPublicDownloads(audioFile, saved.courseTitle, saved.id)
                    exported.onSuccess { dest ->
                        LiveState.statusText.value = "已停止收音 · 录音已留存 $dest"
                    }
                }
            }
            asrExec.shutdown()
            if (asrExecutor === asrExec) asrExecutor = null
            mainHandler.post {
                if (recordThread === selfThread) recordThread = null
                if (!running && mediaProjection == null && overlayController?.isShowing != true) {
                    stopSelf()
                }
            }
        }
    }

    private fun flushChunk(
        pcm: ShortArray,
        length: Int,
        peakRms: Double,
        timeSec: Int,
        vadThreshold: Double,
        sessionId: String,
        exec: ExecutorService
    ) {
        if (peakRms < vadThreshold) {
            LiveState.skippedSilenceCount.value += 1
            LiveState.statusText.value = "已跳过 ${LiveState.skippedSilenceCount.value} 段静音 · 省额度中"
            return
        }

        val wavBytes = CoreLogic.encodePcm16ToWav(pcm, length, SAMPLE_RATE)
        LiveState.pendingChunks.value += 1

        try {
            exec.execute {
                try {
                    val cfg = repo.loadConfig()
                    LiveState.statusText.value = "正在转写语音片段（队列 ${LiveState.pendingChunks.value}）..."
                    val res = DashScopeClient.transcribeAudio(cfg, wavBytes, "audio/wav")
                    res.onSuccess { text ->
                        if (text.isNotBlank()) {
                            appendSegmentAndCheckAlert(text, timeSec, sessionId)
                        }
                    }.onFailure { err ->
                        LiveState.toastMessage.value = "转写失败：${err.message}"
                        LiveState.statusText.value = "转写异常：${err.message}"
                    }
                } finally {
                    LiveState.pendingChunks.value = (LiveState.pendingChunks.value - 1).coerceAtLeast(0)
                    if (LiveState.pendingChunks.value == 0 && running) {
                        LiveState.statusText.value = "锁屏监听中 · 静音段自动跳过"
                    }
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            LiveState.pendingChunks.value = (LiveState.pendingChunks.value - 1).coerceAtLeast(0)
        }
    }

    private fun appendSegmentAndCheckAlert(text: String, timeSec: Int, sessionId: String) {
        val cfg = repo.loadConfig()
        val timeLabel = CoreLogic.formatClock(timeSec)
        val hits = CoreLogic.matchKeywords(text, cfg.keywords)
        val seg = TranscriptSegment(
            id = "seg-${System.currentTimeMillis()}",
            timeSec = timeSec,
            timeLabel = timeLabel,
            text = text,
            hits = hits
        )

        LiveState.latestCaption.value = "[$timeLabel] $text"

        repo.updateSessionById(sessionId) { latest ->
            val nextSegs = latest.segments + seg
            val nextAnchors = latest.anchors.map { anc ->
                if (kotlin.math.abs(timeSec - anc.timeSec) <= 35) {
                    anc.copy(linkedTranscript = CoreLogic.findSurroundingTranscript(nextSegs, anc.timeSec))
                } else {
                    anc
                }
            }

            val nextAlerts = if (hits.isNotEmpty()) {
                val recent = nextSegs.takeLast(2).joinToString(" ") { it.text }.takeLast(140)
                val alert = AlertHit(
                    id = "alt-${System.currentTimeMillis()}",
                    timeSec = timeSec,
                    timeLabel = timeLabel,
                    keywords = hits,
                    snippet = recent
                )
                LiveState.activeBannerAlert.value = alert
                triggerSystemAlert(hits, recent, cfg.vibrate)
                listOf(alert) + latest.alerts
            } else {
                latest.alerts
            }

            latest.copy(segments = nextSegs, alerts = nextAlerts, anchors = nextAnchors)
        }
        maybeTriggerLiveChapter(force = false)
    }

    private fun maybeTriggerLiveChapter(force: Boolean, minTailChars: Int = 0) {
        val cfg = repo.loadConfig()
        if (!force && !cfg.liveSummaryEnabled) return
        if (cfg.apiKey.isBlank()) {
            if (force) LiveState.toastMessage.value = "请先在「设置」页配置阿里云 API Key"
            return
        }

        val cur = LiveState.currentSession.value
        val lastEndSec = cur.chapters.lastOrNull()?.endSec ?: -1
        val pendingSegs = if (lastEndSec < 0) cur.segments else cur.segments.filter { it.timeSec > lastEndSec }
        val pendingAnchors = if (lastEndSec < 0) cur.anchors else cur.anchors.filter { it.timeSec > lastEndSec }

        val newChars = pendingSegs.sumOf { it.text.length }
        val captionedAnchors = pendingAnchors.count { it.caption.isNotBlank() }
        val startSec = pendingSegs.firstOrNull()?.timeSec
            ?: pendingAnchors.minOfOrNull { it.timeSec }
            ?: lastEndSec.coerceAtLeast(0)
        val endSec = maxOf(
            pendingSegs.lastOrNull()?.timeSec ?: startSec,
            pendingAnchors.maxOfOrNull { it.timeSec } ?: startSec
        )
        val spanSec = (endSec - startSec).coerceAtLeast(0)
        val intervalSec = cfg.liveSummaryIntervalMin.coerceIn(1, 15) * 60

        val ready = if (force) {
            if (minTailChars > 0) newChars >= minTailChars
            else newChars >= 16 || pendingAnchors.isNotEmpty()
        } else {
            (newChars >= 220 && spanSec >= intervalSec) ||
                newChars >= 550 ||
                (captionedAnchors >= 2 && newChars >= 80)
        }
        if (!ready) {
            if (force && minTailChars == 0) {
                LiveState.toastMessage.value = "当前暂无足够新增字幕或画面可生成小结"
            }
            return
        }

        if (!LiveState.isGeneratingLiveChapter.compareAndSet(false, true)) return
        val exec = chapterExecutor ?: run {
            LiveState.isGeneratingLiveChapter.value = false
            return
        }

        val sessionId = cur.id
        val courseTitle = cur.courseTitle
        val prevTitles = cur.chapters.map { it.title }
        val anchorIds = pendingAnchors.map { it.id }

        exec.execute {
            try {
                val res = DashScopeClient.summarizeLiveChapter(
                    config = cfg,
                    courseTitle = courseTitle,
                    startSec = startSec,
                    endSec = endSec,
                    segments = pendingSegs,
                    anchors = pendingAnchors,
                    previousTitles = prevTitles
                )
                res.onSuccess { raw ->
                    val chapter = CoreLogic.parseLiveChapterResponse(raw, startSec, endSec, anchorIds)
                    if (chapter != null) {
                        val saved = repo.updateSessionById(sessionId) { latest ->
                            latest.copy(chapters = latest.chapters + chapter)
                        }
                        if (saved != null) {
                            val summaryLine = "✨ [${chapter.timeRangeLabel}] ${chapter.title}" +
                                (chapter.bullets.firstOrNull()?.let { " · $it" } ?: "")
                            LiveState.latestLiveChapter.value = summaryLine
                            if (force && minTailChars == 0) {
                                LiveState.toastMessage.value = "已生成即时小结：${chapter.title}"
                            }
                        }
                    }
                }.onFailure { err ->
                    if (force && minTailChars == 0) {
                        LiveState.toastMessage.value = "即时小结失败：${err.message}"
                    }
                }
            } finally {
                LiveState.isGeneratingLiveChapter.value = false
            }
        }
    }

    private fun persistRhythmSnapshot(sessionId: String, force: Boolean = false) {
        val engine = rhythmEngine ?: return
        val now = System.currentTimeMillis()
        if (!force && now - lastRhythmPersistMs < 15000L) return
        lastRhythmPersistMs = now

        val energy = engine.snapshotEnergyTimeline()
        val emphasis = engine.snapshotEmphasisMarks()
        val latest = repo.listSessions().firstOrNull { it.id == sessionId }
            ?: LiveState.currentSession.value.takeIf { it.id == sessionId }
            ?: return
        if (latest.energyTimeline == energy && latest.emphasisMarksSec == emphasis) return

        repo.updateSessionById(sessionId) { current ->
            current.copy(energyTimeline = energy, emphasisMarksSec = emphasis)
        }
    }

    private fun triggerShakeVibrate() {
        val pattern = longArrayOf(0, 45, 70, 65)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vm.defaultVibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
        } else {
            @Suppress("DEPRECATION")
            val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            v.vibrate(VibrationEffect.createWaveform(pattern, -1))
        }
    }

    private fun triggerShortVibrate() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vm.defaultVibrator.vibrate(VibrationEffect.createOneShot(70, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            @Suppress("DEPRECATION")
            val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            v.vibrate(VibrationEffect.createOneShot(70, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }

    private fun triggerSystemAlert(keywords: List<String>, snippet: String, vibrate: Boolean) {
        if (vibrate) {
            val pattern = longArrayOf(0, 220, 100, 220)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
            } else {
                @Suppress("DEPRECATION")
                val v = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                v.vibrate(VibrationEffect.createWaveform(pattern, -1))
            }
        }

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_ALERT)
            .setSmallIcon(R.drawable.ic_notif_mic)
            .setContentTitle("⚠️ 课堂命中：${keywords.joinToString(" / ")}")
            .setContentText(snippet)
            .setStyle(NotificationCompat.BigTextStyle().bigText(snippet))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()
        nm.notify((System.currentTimeMillis() % 100000).toInt() + 2000, notif)
    }

    private fun buildOngoingNotification(text: String) =
        NotificationCompat.Builder(this, CHANNEL_ONGOING)
            .setSmallIcon(R.drawable.ic_notif_mic)
            .setContentTitle("课堂雷达正在运行")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            )
            .build()

    private fun ensureChannels() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ongoing = NotificationChannel(
            CHANNEL_ONGOING,
            "课堂后台收音与屏幕联动",
            NotificationManager.IMPORTANCE_LOW
        )
        val alert = NotificationChannel(
            CHANNEL_ALERT,
            "关键词震动提醒",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 220, 100, 220)
        }
        nm.createNotificationChannel(ongoing)
        nm.createNotificationChannel(alert)
    }

    private fun stopScreenCapture() {
        try {
            virtualDisplay?.release()
        } catch (_: Throwable) {
        }
        virtualDisplay = null
        try {
            imageReader?.close()
        } catch (_: Throwable) {
        }
        imageReader = null
        try {
            mediaProjection?.stop()
        } catch (_: Throwable) {
        }
        mediaProjection = null
        synchronized(frameLock) {
            latestFrameBitmap?.recycle()
            latestFrameBitmap = null
        }
        lastAutoPptHash = null
        LiveState.isScreenCaptureActive.value = false
    }

    private fun stopListening() {
        val wasRunning = running
        running = false
        sensorController?.stop()
        sensorController = null
        LiveState.liveDeskGuardActive.value = false
        LiveState.liveDb.value = 0
        LiveState.liveRhythmLabel.value = "待机"
        LiveState.isListening.value = false
        LiveState.micLevel.value = 0
        LiveState.statusText.value = "已停止收音"
        wakeLock?.let {
            if (it.isHeld) it.release()
        }
        wakeLock = null
        if (wasRunning && repo.loadConfig().liveSummaryEnabled) {
            maybeTriggerLiveChapter(force = true, minTailChars = 120)
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(tickerRunnable)
        overlayController?.hide()
        LiveState.isOverlayActive.value = false
        sensorController?.stop()
        sensorController = null
        LiveState.liveDeskGuardActive.value = false
        LiveState.liveDb.value = 0
        LiveState.liveRhythmLabel.value = "待机"
        stopScreenCapture()
        stopListening()
        screenThread?.quitSafely()
        screenThread = null
        screenHandler = null
        visionExecutor?.shutdown()
        visionExecutor = null
        chapterExecutor?.shutdown()
        chapterExecutor = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private class WavStreamWriter(private val file: File, private val sampleRate: Int) {
        private var raf: RandomAccessFile? = null
        private var dataBytes: Long = 0L
        private var byteBuf = ByteArray(4096)
        private var lastPatchMs = 0L

        init {
            try {
                file.parentFile?.mkdirs()
                val r = RandomAccessFile(file, "rw")
                if (r.length() > 44L) {
                    dataBytes = r.length() - 44L
                    r.seek(r.length())
                } else {
                    r.setLength(0L)
                    r.write(CoreLogic.buildWavHeader(0, sampleRate))
                    dataBytes = 0L
                }
                raf = r
                lastPatchMs = System.currentTimeMillis()
            } catch (_: Throwable) {
                close()
            }
        }

        fun writeSamples(pcm: ShortArray, count: Int) {
            val r = raf ?: return
            if (count <= 0) return
            val needed = count * 2
            if (byteBuf.size < needed) byteBuf = ByteArray(needed)
            var bi = 0
            for (i in 0 until count) {
                val s = pcm[i].toInt()
                byteBuf[bi++] = (s and 0xFF).toByte()
                byteBuf[bi++] = ((s ushr 8) and 0xFF).toByte()
            }
            try {
                r.write(byteBuf, 0, needed)
                dataBytes += needed
                val now = System.currentTimeMillis()
                if (now - lastPatchMs >= 5000L) {
                    patchHeader(r)
                    lastPatchMs = now
                }
            } catch (_: Throwable) {
            }
        }

        fun durationSec(): Int = (dataBytes / (sampleRate.toLong() * 2L)).toInt()

        private fun patchHeader(r: RandomAccessFile) {
            val pos = r.filePointer
            val clamped = dataBytes.coerceAtMost(Int.MAX_VALUE.toLong() - 36L).toInt()
            r.seek(0L)
            r.write(CoreLogic.buildWavHeader(clamped, sampleRate))
            r.seek(pos)
        }

        fun close() {
            val r = raf ?: return
            raf = null
            try {
                patchHeader(r)
            } catch (_: Throwable) {
            }
            try {
                r.close()
            } catch (_: Throwable) {
            }
        }
    }
}
