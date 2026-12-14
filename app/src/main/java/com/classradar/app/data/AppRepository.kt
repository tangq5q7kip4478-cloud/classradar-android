package com.classradar.app.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.classradar.app.core.CoreLogic
import com.classradar.app.core.CoreLogic.AlertHit
import com.classradar.app.core.CoreLogic.AppConfig
import com.classradar.app.core.CoreLogic.ClassSession
import com.classradar.app.core.CoreLogic.Flashcard
import com.classradar.app.core.CoreLogic.LiveChapter
import com.classradar.app.core.CoreLogic.QaMessage
import com.classradar.app.core.CoreLogic.QuizQuestion
import com.classradar.app.core.CoreLogic.TranscriptSegment
import com.classradar.app.core.CoreLogic.VisualAnchor
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

object LiveState {
    val isListening = MutableStateFlow(false)
    val isOverlayActive = MutableStateFlow(false)
    val isScreenCaptureActive = MutableStateFlow(false)
    val currentSession = MutableStateFlow(createBlankSession())
    val micLevel = MutableStateFlow(0)
    val elapsedSec = MutableStateFlow(0)
    val skippedSilenceCount = MutableStateFlow(0)
    val pendingChunks = MutableStateFlow(0)
    val statusText = MutableStateFlow("准备就绪 · 支持息屏后台持续收音")
    val latestCaption = MutableStateFlow("等待语音或点击截PPT/拍板书...")
    val latestLiveChapter = MutableStateFlow("")
    val isGeneratingLiveChapter = MutableStateFlow(false)
    val activeBannerAlert = MutableStateFlow<AlertHit?>(null)
    val toastMessage = MutableStateFlow<String?>(null)
    val liveDb = MutableStateFlow(0)
    val liveRhythmLabel = MutableStateFlow("待机")
    val liveDeskGuardActive = MutableStateFlow(false)
    val liveEmphasisCount = MutableStateFlow(0)

    fun createBlankSession(): ClassSession {
        val now = Date()
        val titleFmt = SimpleDateFormat("MM/dd HH:mm", Locale.getDefault())
        val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        val iso = isoFmt.format(now)
        return ClassSession(
            id = "cls-${now.time}",
            courseTitle = "今日课堂 · ${titleFmt.format(now)}",
            createdAt = iso,
            updatedAt = iso
        )
    }
}

class AppRepository(context: Context) {
    // The foreground service and the activity use separate repository instances.
    private companion object {
        val sessionsLock = Any()
    }

    private val appCtx = context.applicationContext
    private val prefs = appCtx.getSharedPreferences("classradar_prefs", Context.MODE_PRIVATE)
    private val sessionsFile = File(appCtx.filesDir, "sessions.json")

    fun capturesDir(): File {
        val dir = File(appCtx.filesDir, "captures")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun pdfsDir(): File = File(appCtx.filesDir, "pdfs").apply { mkdirs() }

    fun localPdf(path: String): File? {
        if (path.isBlank()) return null
        return PdfFiles.resolve(pdfsDir(), path)
    }

    fun removeUnusedPdf(path: String) = synchronized(sessionsLock) {
        val file = localPdf(path) ?: return@synchronized
        if (listSessions().none { localPdf(it.pdfPath) == file }) file.delete()
    }

    fun audioDir(): File {
        val dir = File(appCtx.filesDir, "audio")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun audioFileForSession(sessionId: String): File {
        val safe = sessionId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        return File(audioDir(), "$safe.wav")
    }

    fun exportAudioToPublicDownloads(
        sourceFile: File,
        courseTitle: String,
        sessionId: String
    ): Result<String> {
        if (!sourceFile.exists() || sourceFile.length() <= 44L) {
            return Result.failure(IllegalStateException("暂无可导出的有效录音文件"))
        }
        val displayName = CoreLogic.buildSafeAudioFileName(courseTitle, sessionId)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = appCtx.contentResolver
                val relPath = "${Environment.DIRECTORY_DOWNLOADS}/ClassRadar/"
                val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI

                var existingUri: android.net.Uri? = null
                val projection = arrayOf(MediaStore.MediaColumns._ID)
                val selection = "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?"
                resolver.query(collection, projection, selection, arrayOf(displayName, relPath), null)?.use { c ->
                    if (c.moveToFirst()) {
                        val id = c.getLong(0)
                        existingUri = android.content.ContentUris.withAppendedId(collection, id)
                    }
                }

                if (existingUri != null) {
                    resolver.openOutputStream(existingUri!!, "wt")?.use { out ->
                        sourceFile.inputStream().use { inp -> inp.copyTo(out) }
                    } ?: return Result.failure(IllegalStateException("无法写入下载目录"))
                } else {
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                        put(MediaStore.MediaColumns.MIME_TYPE, "audio/wav")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    val uri = resolver.insert(collection, values)
                        ?: return Result.failure(IllegalStateException("无法创建下载目录音频文件"))
                    try {
                        resolver.openOutputStream(uri)?.use { out ->
                            sourceFile.inputStream().use { inp -> inp.copyTo(out) }
                        } ?: throw IllegalStateException("无法打开下载目录输出流")
                        val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                        resolver.update(uri, done, null, null)
                    } catch (e: Throwable) {
                        resolver.delete(uri, null, null)
                        throw e
                    }
                }
                Result.success("Download/ClassRadar/$displayName")
            } else {
                val outDir = File(appCtx.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: appCtx.filesDir, "ClassRadar")
                if (!outDir.exists()) outDir.mkdirs()
                val outFile = File(outDir, displayName)
                sourceFile.inputStream().use { inp ->
                    FileOutputStream(outFile).use { out -> inp.copyTo(out) }
                }
                Result.success(outFile.absolutePath)
            }
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    @Synchronized
    fun exportBackupJson(extraSession: ClassSession? = null): String {
        val existing = listSessions()
        val hasExtraContent = extraSession != null && (
            extraSession.segments.isNotEmpty() ||
                extraSession.anchors.isNotEmpty() ||
                extraSession.chapters.isNotEmpty() ||
                extraSession.summary.isNotBlank() ||
                extraSession.extraNotes.isNotBlank() ||
                extraSession.flashcards.isNotEmpty() ||
                extraSession.pdfPath.isNotBlank()
            )
        val all = if (hasExtraContent) {
            CoreLogic.mergeSessions(existing, listOf(extraSession)).merged
        } else {
            existing
        }
        val arr = JSONArray()
        all.forEach { arr.put(SessionJson.sessionToJson(it)) }
        val countsObj = JSONObject()
        loadDailyReviewCounts().forEach { (day, count) ->
            countsObj.put(day.toString(), count)
        }
        val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        return JSONObject()
            .put("app", "ClassRadar")
            .put("schemaVersion", 1)
            .put("exportedAt", isoFmt.format(Date()))
            .put("sessions", arr)
            .put("dailyReviewCounts", countsObj)
            .toString(2)
    }

    @Synchronized
    fun importBackupJson(rawJson: String): Result<CoreLogic.BackupMergeResult> {
        if (rawJson.isBlank()) {
            return Result.failure(IllegalArgumentException("备份文件为空"))
        }
        return try {
            val trimmed = rawJson.trim()
            var incomingCounts: Map<Long, Int>? = null
            val arr = when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                trimmed.startsWith('\u007B') -> {
                    val root = JSONObject(trimmed)
                    root.optJSONObject("dailyReviewCounts")?.let { countsObj ->
                        val parsed = LinkedHashMap<Long, Int>()
                        val keys = countsObj.keys()
                        while (keys.hasNext()) {
                            val key = keys.next()
                            val day = key.toLongOrNull() ?: continue
                            val value = countsObj.optInt(key, 0)
                            if (value > 0) parsed[day] = value
                        }
                        incomingCounts = parsed
                    }
                    root.optJSONArray("sessions")
                        ?: return Result.failure(IllegalArgumentException("备份文件缺少 sessions 字段"))
                }
                else -> return Result.failure(IllegalArgumentException("不是有效的 JSON 备份文件"))
            }
            val incoming = ArrayList<ClassSession>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val parsed = SessionJson.sessionFromJson(obj)
                if (parsed.id.isNotBlank()) {
                    incoming.add(parsed)
                }
            }
            if (incoming.isEmpty()) {
                return Result.failure(IllegalArgumentException("备份文件中未发现可恢复的课堂记录"))
            }
            val result = synchronized(sessionsLock) {
                CoreLogic.mergeSessions(listSessions(), incoming).also { writeSessions(it.merged) }
            }
            incomingCounts?.let { counts ->
                val mergedCounts = CoreLogic.mergeDailyReviewCounts(loadDailyReviewCounts(), counts)
                saveDailyReviewCounts(mergedCounts)
            }
            Result.success(result)
        } catch (e: Exception) {
            Result.failure(IllegalArgumentException("备份文件解析失败：${e.message}"))
        }
    }

    fun saveBitmapAsJpeg(bitmap: Bitmap, prefix: String, maxSide: Int = 1280, quality: Int = 78): File {
        val w = bitmap.width
        val h = bitmap.height
        val longest = maxOf(w, h)
        val scaled = if (longest > maxSide) {
            val ratio = maxSide.toFloat() / longest.toFloat()
            Bitmap.createScaledBitmap(
                bitmap,
                (w * ratio).roundToInt().coerceAtLeast(1),
                (h * ratio).roundToInt().coerceAtLeast(1),
                true
            )
        } else {
            bitmap
        }

        val outFile = File(capturesDir(), "${prefix}_${System.currentTimeMillis()}.jpg")
        try {
            FileOutputStream(outFile).use { fos ->
                if (!scaled.compress(Bitmap.CompressFormat.JPEG, quality, fos)) throw IOException()
            }
            return outFile
        } catch (e: Exception) {
            outFile.delete()
            throw e
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    fun loadConfig(): AppConfig {
        val kwRaw = prefs.getString("keywords", null)
        val keywords = if (kwRaw != null) CoreLogic.parseKeywords(kwRaw) else CoreLogic.DEFAULT_KEYWORDS
        return AppConfig(
            apiKey = prefs.getString("apiKey", "") ?: "",
            baseUrl = (prefs.getString("baseUrl", CoreLogic.DEFAULT_BASE_URL) ?: CoreLogic.DEFAULT_BASE_URL)
                .trim().trimEnd('/'),
            chatModel = prefs.getString("chatModel", CoreLogic.DEFAULT_CHAT_MODEL) ?: CoreLogic.DEFAULT_CHAT_MODEL,
            asrModel = prefs.getString("asrModel", CoreLogic.DEFAULT_ASR_MODEL) ?: CoreLogic.DEFAULT_ASR_MODEL,
            visionModel = prefs.getString("visionModel", CoreLogic.DEFAULT_VISION_MODEL)
                ?: CoreLogic.DEFAULT_VISION_MODEL,
            chunkSec = prefs.getInt("chunkSec", 12).coerceIn(5, 30),
            vadThreshold = prefs.getFloat("vadThreshold", 0.015f).toDouble(),
            keywords = keywords.ifEmpty { CoreLogic.DEFAULT_KEYWORDS },
            vibrate = prefs.getBoolean("vibrate", true),
            autoCapturePpt = prefs.getBoolean("autoCapturePpt", false),
            liveSummaryEnabled = prefs.getBoolean("liveSummaryEnabled", true),
            liveSummaryIntervalMin = prefs.getInt("liveSummaryIntervalMin", 3).coerceIn(1, 15),
            themeMode = prefs.getString("themeMode", CoreLogic.THEME_SYSTEM) ?: CoreLogic.THEME_SYSTEM,
            shakeToMarkEnabled = prefs.getBoolean("shakeToMarkEnabled", true),
            deskGuardEnabled = prefs.getBoolean("deskGuardEnabled", true)
        )
    }

    fun saveConfig(cfg: AppConfig) {
        prefs.edit()
            .putString("apiKey", cfg.apiKey.trim())
            .putString("baseUrl", cfg.baseUrl.trim().trimEnd('/').ifEmpty { CoreLogic.DEFAULT_BASE_URL })
            .putString("chatModel", cfg.chatModel.trim().ifEmpty { CoreLogic.DEFAULT_CHAT_MODEL })
            .putString("asrModel", cfg.asrModel.trim().ifEmpty { CoreLogic.DEFAULT_ASR_MODEL })
            .putString("visionModel", cfg.visionModel.trim().ifEmpty { CoreLogic.DEFAULT_VISION_MODEL })
            .putInt("chunkSec", cfg.chunkSec.coerceIn(5, 30))
            .putFloat("vadThreshold", cfg.vadThreshold.toFloat())
            .putString("keywords", cfg.keywords.joinToString(", "))
            .putBoolean("vibrate", cfg.vibrate)
            .putBoolean("autoCapturePpt", cfg.autoCapturePpt)
            .putBoolean("liveSummaryEnabled", cfg.liveSummaryEnabled)
            .putInt("liveSummaryIntervalMin", cfg.liveSummaryIntervalMin.coerceIn(1, 15))
            .putString("themeMode", cfg.themeMode.ifBlank { CoreLogic.THEME_SYSTEM })
            .putBoolean("shakeToMarkEnabled", cfg.shakeToMarkEnabled)
            .putBoolean("deskGuardEnabled", cfg.deskGuardEnabled)
            .apply()
    }

    fun listSessions(): List<ClassSession> = synchronized(sessionsLock) {
        if (!sessionsFile.exists()) return emptyList()
        return try {
            val arr = JSONArray(sessionsFile.readText(Charsets.UTF_8))
            val list = ArrayList<ClassSession>(arr.length())
            for (i in 0 until arr.length()) {
                list.add(SessionJson.sessionFromJson(arr.getJSONObject(i)))
            }
            list.sortedByDescending { it.updatedAt }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun upsertSession(session: ClassSession): ClassSession = synchronized(sessionsLock) {
        val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        val updated = session.copy(updatedAt = isoFmt.format(Date()))
        val existing = listSessions().filter { it.id != updated.id }
        val all = listOf(updated) + existing
        writeSessions(all)
        return updated
    }

    /**
     * Atomically update a persisted session by id. Resolves the freshest persisted copy,
     * falls back to [fallback] or the current live session, then re-saves via [upsertSession]
     * so [ClassSession.updatedAt] is refreshed.
     */
    fun updateSessionById(
        sessionId: String,
        fallback: ClassSession? = null,
        transform: (ClassSession) -> ClassSession
    ): ClassSession? = synchronized(sessionsLock) {
        val base = listSessions().firstOrNull { it.id == sessionId }
            ?: fallback?.takeIf { it.id == sessionId }
            ?: LiveState.currentSession.value.takeIf { it.id == sessionId }
            ?: return null
        val saved = upsertSession(transform(base))
        if (LiveState.currentSession.value.id == sessionId) {
            LiveState.currentSession.value = saved
        }
        return saved
    }

    fun deleteSession(id: String) = synchronized(sessionsLock) {
        val all = listSessions()
        val target = all.firstOrNull { it.id == id }
        target?.audioPath?.takeIf { it.isNotBlank() }?.let { path ->
            try {
                File(path).delete()
            } catch (_: Exception) {
            }
        }
        if (target != null) {
            val capturesRoot = try {
                capturesDir().canonicalFile
            } catch (_: Exception) {
                null
            }
            if (capturesRoot != null) {
                val rootPrefix = capturesRoot.path + File.separator
                target.anchors.forEach { anchor ->
                    val imagePath = anchor.imagePath
                    if (imagePath.isNotBlank()) {
                        try {
                            val file = File(imagePath)
                            val canonical = file.canonicalFile
                            if (canonical.path.startsWith(rootPrefix)) {
                                val sidecar = File("${file.path}.occ.json")
                                val canonicalSidecar = sidecar.canonicalFile
                                if (canonicalSidecar.path.startsWith(rootPrefix) &&
                                    canonicalSidecar.parentFile == canonical.parentFile && sidecar.isFile
                                ) {
                                    sidecar.delete()
                                }
                                if (file.isFile) file.delete()
                            }
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        }
        val next = all.filter { it.id != id }
        writeSessions(next)
        if (target != null) removeUnusedPdf(target.pdfPath)
    }

    private fun writeSessions(list: List<ClassSession>) {
        val arr = JSONArray()
        list.forEach { arr.put(SessionJson.sessionToJson(it)) }
        val payload = arr.toString()
        val tmp = File(sessionsFile.parentFile, "sessions.json.tmp")
        tmp.writeText(payload, Charsets.UTF_8)
        if (!tmp.renameTo(sessionsFile)) {
            tmp.copyTo(sessionsFile, overwrite = true)
            tmp.delete()
        }
    }

    @Synchronized
    fun loadDailyReviewCounts(): Map<Long, Int> {
        val raw = prefs.getString("daily_review_counts_json", null) ?: return emptyMap()
        return try {
            val obj = JSONObject(raw)
            val out = LinkedHashMap<Long, Int>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val epochDay = key.toLongOrNull() ?: continue
                val value = obj.optInt(key, 0)
                if (value > 0) out[epochDay] = value
            }
            out
        } catch (_: Exception) {
            emptyMap()
        }
    }

    @Synchronized
    fun recordReviewEvent(epochDay: Long, delta: Int = 1): Map<Long, Int> {
        val counts = LinkedHashMap(loadDailyReviewCounts())
        val next = ((counts[epochDay] ?: 0) + delta).coerceAtLeast(0)
        if (next > 0) {
            counts[epochDay] = next
        } else {
            counts.remove(epochDay)
        }
        val obj = JSONObject()
        counts.forEach { (day, value) -> obj.put(day.toString(), value) }
        prefs.edit().putString("daily_review_counts_json", obj.toString()).apply()
        return counts
    }

    private fun saveDailyReviewCounts(counts: Map<Long, Int>) {
        val obj = JSONObject()
        counts.forEach { (day, value) -> obj.put(day.toString(), value) }
        prefs.edit().putString("daily_review_counts_json", obj.toString()).apply()
    }

    @Synchronized
    fun updateFlashcardInSession(sessionId: String, updatedCard: Flashcard): ClassSession? {
        return updateSessionById(sessionId) { session ->
            val cardIndex = session.flashcards.indexOfFirst { it.id == updatedCard.id }
            if (cardIndex < 0) {
                session
            } else {
                val newCards = session.flashcards.toMutableList()
                newCards[cardIndex] = updatedCard
                session.copy(flashcards = newCards)
            }
        }
    }
}

internal object PdfFiles {
    const val MAX_BYTES = 40L * 1024 * 1024
    class TooLarge : IOException()

    fun sameContent(a: File, b: File): Boolean {
        if (a.length() != b.length()) return false
        DataInputStream(a.inputStream()).use { first ->
            DataInputStream(b.inputStream()).use { second ->
                val left = ByteArray(64 * 1024)
                val right = ByteArray(left.size)
                var remaining = a.length()
                while (remaining > 0) {
                    val size = minOf(remaining, left.size.toLong()).toInt()
                    first.readFully(left, 0, size)
                    second.readFully(right, 0, size)
                    if (!left.contentEquals(right)) return false
                    remaining -= size
                }
            }
        }
        return true
    }

    fun copyLimited(input: InputStream, output: OutputStream, checkActive: () -> Unit) {
        val buffer = ByteArray(64 * 1024)
        var bytes = 0L
        while (true) {
            checkActive()
            val size = input.read(buffer)
            if (size < 0) break
            bytes += size
            if (bytes > MAX_BYTES) throw TooLarge()
            output.write(buffer, 0, size)
        }
    }

    fun resolve(directory: File, path: String): File? = runCatching {
        val prefix = directory.canonicalFile.path + File.separator
        File(path).canonicalFile.takeIf { it.path.startsWith(prefix) && it.isFile }
    }.getOrNull()
}

internal object SessionJson {
    fun sessionToJson(s: ClassSession): JSONObject {
        val segs = JSONArray()
        s.segments.forEach { seg ->
            val hits = JSONArray()
            seg.hits.forEach { hits.put(it) }
            segs.put(
                JSONObject()
                    .put("id", seg.id)
                    .put("timeSec", seg.timeSec)
                    .put("timeLabel", seg.timeLabel)
                    .put("text", seg.text)
                    .put("hits", hits)
            )
        }

        val alerts = JSONArray()
        s.alerts.forEach { alt ->
            val kws = JSONArray()
            alt.keywords.forEach { kws.put(it) }
            alerts.put(
                JSONObject()
                    .put("id", alt.id)
                    .put("timeSec", alt.timeSec)
                    .put("timeLabel", alt.timeLabel)
                    .put("keywords", kws)
                    .put("snippet", alt.snippet)
            )
        }

        val anchors = JSONArray()
        s.anchors.forEach { anc ->
            anchors.put(
                JSONObject()
                    .put("id", anc.id)
                    .put("timeSec", anc.timeSec)
                    .put("timeLabel", anc.timeLabel)
                    .put("kind", anc.kind)
                    .put("imagePath", anc.imagePath)
                    .put("caption", anc.caption)
                    .put("linkedTranscript", anc.linkedTranscript)
                    .put("pageNum", anc.pageNum)
            )
        }

        val chapters = JSONArray()
        s.chapters.forEach { ch ->
            val bullets = JSONArray()
            ch.bullets.forEach { bullets.put(it) }
            val aIds = JSONArray()
            ch.anchorIds.forEach { aIds.put(it) }
            chapters.put(
                JSONObject()
                    .put("id", ch.id)
                    .put("startSec", ch.startSec)
                    .put("endSec", ch.endSec)
                    .put("timeRangeLabel", ch.timeRangeLabel)
                    .put("title", ch.title)
                    .put("bullets", bullets)
                    .put("anchorIds", aIds)
            )
        }

        val qaArr = JSONArray()
        s.qaHistory.forEach { q ->
            qaArr.put(
                JSONObject()
                    .put("id", q.id)
                    .put("role", q.role)
                    .put("content", q.content)
                    .put("timeLabel", q.timeLabel)
            )
        }

        val fcArr = JSONArray()
        s.flashcards.forEach { fc ->
            fcArr.put(
                JSONObject()
                    .put("id", fc.id)
                    .put("front", fc.front)
                    .put("back", fc.back)
                    .put("sourceHint", fc.sourceHint)
                    .put("mastered", fc.mastered)
                    .put("easeFactor", fc.easeFactor)
                    .put("intervalDays", fc.intervalDays)
                    .put("repetitions", fc.repetitions)
                    .put("nextReviewEpochDay", fc.nextReviewEpochDay)
                    .put("lastReviewedEpochDay", fc.lastReviewedEpochDay)
            )
        }

        val energyArr = JSONArray()
        s.energyTimeline.forEach { energyArr.put(it) }

        val emphasisArr = JSONArray()
        s.emphasisMarksSec.forEach { emphasisArr.put(it) }

        val quizArr = JSONArray()
        s.quizQuestions.forEach { q ->
            val opts = JSONArray()
            q.options.forEach { opts.put(it) }
            quizArr.put(
                JSONObject()
                    .put("id", q.id)
                    .put("question", q.question)
                    .put("options", opts)
                    .put("correctIndex", q.correctIndex)
                    .put("explanation", q.explanation)
                    .put("selectedIndex", q.selectedIndex)
            )
        }

        return JSONObject()
            .put("id", s.id)
            .put("courseTitle", s.courseTitle)
            .put("createdAt", s.createdAt)
            .put("updatedAt", s.updatedAt)
            .put("segments", segs)
            .put("alerts", alerts)
            .put("anchors", anchors)
            .put("extraNotes", s.extraNotes)
            .put("summary", s.summary)
            .put("chapters", chapters)
            .put("audioPath", s.audioPath)
            .put("audioDurationSec", s.audioDurationSec)
            .put("pdfPath", s.pdfPath)
            .put("pdfTitle", s.pdfTitle)
            .put("pdfPageCount", s.pdfPageCount)
            .put("summaryTemplate", s.summaryTemplate)
            .put("qaHistory", qaArr)
            .put("flashcards", fcArr)
            .put("quizQuestions", quizArr)
            .put("energyTimeline", energyArr)
            .put("emphasisMarksSec", emphasisArr)
    }

    fun sessionFromJson(obj: JSONObject): ClassSession {
        val segArr = obj.optJSONArray("segments") ?: JSONArray()
        val segments = ArrayList<TranscriptSegment>(segArr.length())
        for (i in 0 until segArr.length()) {
            val o = segArr.getJSONObject(i)
            val hitsArr = o.optJSONArray("hits") ?: JSONArray()
            val hits = (0 until hitsArr.length()).map { hitsArr.getString(it) }
            segments.add(
                TranscriptSegment(
                    id = o.optString("id"),
                    timeSec = o.optInt("timeSec"),
                    timeLabel = o.optString("timeLabel", "00:00"),
                    text = o.optString("text"),
                    hits = hits
                )
            )
        }

        val altArr = obj.optJSONArray("alerts") ?: JSONArray()
        val alerts = ArrayList<AlertHit>(altArr.length())
        for (i in 0 until altArr.length()) {
            val o = altArr.getJSONObject(i)
            val kwArr = o.optJSONArray("keywords") ?: JSONArray()
            val kws = (0 until kwArr.length()).map { kwArr.getString(it) }
            alerts.add(
                AlertHit(
                    id = o.optString("id"),
                    timeSec = o.optInt("timeSec"),
                    timeLabel = o.optString("timeLabel", "00:00"),
                    keywords = kws,
                    snippet = o.optString("snippet")
                )
            )
        }

        val ancArr = obj.optJSONArray("anchors") ?: JSONArray()
        val anchors = ArrayList<VisualAnchor>(ancArr.length())
        for (i in 0 until ancArr.length()) {
            val o = ancArr.getJSONObject(i)
            anchors.add(
                VisualAnchor(
                    id = o.optString("id"),
                    timeSec = o.optInt("timeSec"),
                    timeLabel = o.optString("timeLabel", "00:00"),
                    kind = o.optString("kind", "key_mark"),
                    imagePath = o.optString("imagePath"),
                    caption = o.optString("caption"),
                    linkedTranscript = o.optString("linkedTranscript"),
                    pageNum = o.optInt("pageNum", 0).coerceAtLeast(0)
                )
            )
        }

        val chArr = obj.optJSONArray("chapters") ?: JSONArray()
        val chapters = ArrayList<LiveChapter>(chArr.length())
        for (i in 0 until chArr.length()) {
            val o = chArr.getJSONObject(i)
            val bArr = o.optJSONArray("bullets") ?: JSONArray()
            val bullets = (0 until bArr.length()).map { bArr.getString(it) }
            val aArr = o.optJSONArray("anchorIds") ?: JSONArray()
            val anchorIds = (0 until aArr.length()).map { aArr.getString(it) }
            chapters.add(
                LiveChapter(
                    id = o.optString("id"),
                    startSec = o.optInt("startSec"),
                    endSec = o.optInt("endSec"),
                    timeRangeLabel = o.optString("timeRangeLabel", "00:00-00:00"),
                    title = o.optString("title"),
                    bullets = bullets,
                    anchorIds = anchorIds
                )
            )
        }

        val qaArr = obj.optJSONArray("qaHistory") ?: JSONArray()
        val qaHistory = ArrayList<QaMessage>(qaArr.length())
        for (i in 0 until qaArr.length()) {
            val o = qaArr.getJSONObject(i)
            qaHistory.add(
                QaMessage(
                    id = o.optString("id"),
                    role = o.optString("role", "assistant"),
                    content = o.optString("content"),
                    timeLabel = o.optString("timeLabel")
                )
            )
        }

        val fcArr = obj.optJSONArray("flashcards") ?: JSONArray()
        val flashcards = ArrayList<Flashcard>(fcArr.length())
        for (i in 0 until fcArr.length()) {
            val o = fcArr.getJSONObject(i)
            flashcards.add(
                Flashcard(
                    id = o.optString("id"),
                    front = o.optString("front"),
                    back = o.optString("back"),
                    sourceHint = o.optString("sourceHint"),
                    mastered = o.optBoolean("mastered", false),
                    easeFactor = o.optDouble("easeFactor", 2.5),
                    intervalDays = o.optInt("intervalDays", 0),
                    repetitions = o.optInt("repetitions", 0),
                    nextReviewEpochDay = o.optLong("nextReviewEpochDay", 0L),
                    lastReviewedEpochDay = o.optLong("lastReviewedEpochDay", 0L)
                )
            )
        }

        val quizArr = obj.optJSONArray("quizQuestions") ?: JSONArray()
        val quizQuestions = ArrayList<QuizQuestion>(quizArr.length())
        for (i in 0 until quizArr.length()) {
            val o = quizArr.getJSONObject(i)
            val optArr = o.optJSONArray("options") ?: JSONArray()
            val options = (0 until optArr.length()).map { optArr.getString(it) }
            quizQuestions.add(
                QuizQuestion(
                    id = o.optString("id"),
                    question = o.optString("question"),
                    options = options,
                    correctIndex = o.optInt("correctIndex", 0),
                    explanation = o.optString("explanation"),
                    selectedIndex = o.optInt("selectedIndex", -1)
                )
            )
        }

        val energyArr = obj.optJSONArray("energyTimeline") ?: JSONArray()
        val energyTimeline = (0 until energyArr.length()).map { energyArr.optInt(it, 0) }

        val emphasisArr = obj.optJSONArray("emphasisMarksSec") ?: JSONArray()
        val emphasisMarksSec = (0 until emphasisArr.length()).map { emphasisArr.optInt(it, 0) }

        return ClassSession(
            id = obj.optString("id"),
            courseTitle = obj.optString("courseTitle", "未命名课堂"),
            createdAt = obj.optString("createdAt"),
            updatedAt = obj.optString("updatedAt"),
            segments = segments,
            alerts = alerts,
            anchors = anchors,
            extraNotes = obj.optString("extraNotes"),
            summary = obj.optString("summary"),
            chapters = chapters,
            audioPath = obj.optString("audioPath"),
            audioDurationSec = obj.optInt("audioDurationSec"),
            pdfPath = obj.optString("pdfPath", ""),
            pdfTitle = obj.optString("pdfTitle", ""),
            pdfPageCount = obj.optInt("pdfPageCount", 0).coerceAtLeast(0),
            summaryTemplate = obj.optString("summaryTemplate", CoreLogic.TEMPLATE_EXAM),
            qaHistory = qaHistory,
            flashcards = flashcards,
            quizQuestions = quizQuestions,
            energyTimeline = energyTimeline,
            emphasisMarksSec = emphasisMarksSec
        )
    }
}
