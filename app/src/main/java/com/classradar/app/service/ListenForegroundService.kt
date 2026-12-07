package com.classradar.app.service

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.classradar.app.MainActivity
import com.classradar.app.R
import com.classradar.app.core.CoreLogic
import com.classradar.app.core.CoreLogic.AlertHit
import com.classradar.app.core.CoreLogic.TranscriptSegment
import com.classradar.app.data.AppRepository
import com.classradar.app.data.LiveState
import com.classradar.app.net.DashScopeClient
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class ListenForegroundService : Service() {

    companion object {
        const val ACTION_START = "com.classradar.app.START_LISTEN"
        const val ACTION_STOP = "com.classradar.app.STOP_LISTEN"
        const val CHANNEL_ONGOING = "listen_ongoing"
        const val CHANNEL_ALERT = "keyword_alert"
        private const val NOTIF_ONGOING_ID = 1001
        private const val SAMPLE_RATE = 16000
    }

    private lateinit var repo: AppRepository
    private var wakeLock: PowerManager.WakeLock? = null
    private var audioRecord: AudioRecord? = null
    private var recordThread: Thread? = null
    private var asrExecutor: ExecutorService? = null

    @Volatile
    private var running = false
    private var sessionStartMs = 0L

    override fun onCreate() {
        super.onCreate()
        repo = AppRepository(this)
        ensureChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopListening()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                if (!running) {
                    startListening()
                }
            }
        }
        return START_STICKY
    }

    private fun startListening() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            LiveState.toastMessage.value = "缺少麦克风权限，无法开始收音"
            stopSelf()
            return
        }

        val notif = buildOngoingNotification("正在后台收音 · 静音自动跳过")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ONGOING_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ONGOING_ID, notif)
        }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ClassRadar:ListenWakeLock").apply {
            acquire(3 * 60 * 60 * 1000L)
        }

        asrExecutor = Executors.newSingleThreadExecutor()
        running = true
        sessionStartMs = System.currentTimeMillis()
        LiveState.isListening.value = true
        LiveState.statusText.value = "锁屏监听中 · 静音段自动跳过"

        recordThread = Thread({ captureLoop() }, "ClassRadar-AudioCapture").apply { start() }
    }

    private fun captureLoop() {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(SAMPLE_RATE)

        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
        } catch (e: Exception) {
            LiveState.toastMessage.value = "打开麦克风失败：${e.message}"
            stopListening()
            stopSelf()
            return
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            LiveState.toastMessage.value = "麦克风初始化失败"
            stopListening()
            stopSelf()
            return
        }

        audioRecord = recorder
        val readBuf = ShortArray(1600) // 100ms @ 16kHz
        val cfgInitial = repo.loadConfig()
        var chunkCapacity = cfgInitial.chunkSec * SAMPLE_RATE
        var chunkPcm = ShortArray(chunkCapacity)
        var chunkLen = 0
        var peakRms = 0.0
        var chunkStartSec = 0

        try {
            recorder.startRecording()
            while (running) {
                val n = recorder.read(readBuf, 0, readBuf.size)
                if (n <= 0) continue

                val rms = CoreLogic.computePcm16Rms(readBuf, n)
                if (rms > peakRms) peakRms = rms
                LiveState.micLevel.value = (rms * 420.0).roundToInt().coerceIn(0, 100)

                val cfg = repo.loadConfig()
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
                    flushChunk(chunkPcm, chunkLen, peakRms, chunkStartSec, cfg.vadThreshold)
                    chunkLen = 0
                    peakRms = 0.0
                    chunkStartSec = ((System.currentTimeMillis() - sessionStartMs) / 1000L).toInt()
                }
            }

            // Flush final partial tail >= 1.5s
            if (chunkLen >= (SAMPLE_RATE * 3) / 2) {
                val cfg = repo.loadConfig()
                flushChunk(chunkPcm, chunkLen, peakRms, chunkStartSec, cfg.vadThreshold)
            }
        } finally {
            try {
                recorder.stop()
            } catch (_: Exception) {
            }
            recorder.release()
            audioRecord = null
        }
    }

    private fun flushChunk(
        pcm: ShortArray,
        length: Int,
        peakRms: Double,
        timeSec: Int,
        vadThreshold: Double
    ) {
        if (peakRms < vadThreshold) {
            LiveState.skippedSilenceCount.value += 1
            LiveState.statusText.value = "已跳过 ${LiveState.skippedSilenceCount.value} 段静音 · 省额度中"
            return
        }

        val wavBytes = CoreLogic.encodePcm16ToWav(pcm, length, SAMPLE_RATE)
        val exec = asrExecutor ?: return
        LiveState.pendingChunks.value += 1

        exec.execute {
            try {
                val cfg = repo.loadConfig()
                LiveState.statusText.value = "正在转写语音片段（队列 ${LiveState.pendingChunks.value}）..."
                val res = DashScopeClient.transcribeAudio(cfg, wavBytes, "audio/wav")
                res.onSuccess { text ->
                    if (text.isNotBlank()) {
                        appendSegmentAndCheckAlert(text, timeSec)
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
    }

    private fun appendSegmentAndCheckAlert(text: String, timeSec: Int) {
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

        val cur = LiveState.currentSession.value
        val nextSegs = cur.segments + seg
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
            listOf(alert) + cur.alerts
        } else {
            cur.alerts
        }

        val saved = repo.upsertSession(cur.copy(segments = nextSegs, alerts = nextAlerts))
        LiveState.currentSession.value = saved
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
            .setContentTitle("课堂雷达正在听课")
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
            "课堂后台收音",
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

    private fun stopListening() {
        running = false
        LiveState.isListening.value = false
        LiveState.micLevel.value = 0
        LiveState.statusText.value = "已停止收音"
        try {
            recordThread?.join(800)
        } catch (_: Exception) {
        }
        recordThread = null
        asrExecutor?.shutdown()
        asrExecutor = null
        wakeLock?.let {
            if (it.isHeld) it.release()
        }
        wakeLock = null
    }

    override fun onDestroy() {
        stopListening()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
