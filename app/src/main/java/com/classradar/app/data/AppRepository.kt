package com.classradar.app.data

import android.content.Context
import android.graphics.Bitmap
import com.classradar.app.core.CoreLogic
import com.classradar.app.core.CoreLogic.AlertHit
import com.classradar.app.core.CoreLogic.AppConfig
import com.classradar.app.core.CoreLogic.ClassSession
import com.classradar.app.core.CoreLogic.TranscriptSegment
import com.classradar.app.core.CoreLogic.VisualAnchor
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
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
    val activeBannerAlert = MutableStateFlow<AlertHit?>(null)
    val toastMessage = MutableStateFlow<String?>(null)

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
    private val appCtx = context.applicationContext
    private val prefs = appCtx.getSharedPreferences("classradar_prefs", Context.MODE_PRIVATE)
    private val sessionsFile = File(appCtx.filesDir, "sessions.json")

    fun capturesDir(): File {
        val dir = File(appCtx.filesDir, "captures")
        if (!dir.exists()) dir.mkdirs()
        return dir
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
        FileOutputStream(outFile).use { fos ->
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, fos)
        }
        if (scaled !== bitmap) {
            scaled.recycle()
        }
        return outFile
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
            autoCapturePpt = prefs.getBoolean("autoCapturePpt", false)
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
            .apply()
    }

    @Synchronized
    fun listSessions(): List<ClassSession> {
        if (!sessionsFile.exists()) return emptyList()
        return try {
            val arr = JSONArray(sessionsFile.readText(Charsets.UTF_8))
            val list = ArrayList<ClassSession>(arr.length())
            for (i in 0 until arr.length()) {
                list.add(sessionFromJson(arr.getJSONObject(i)))
            }
            list.sortedByDescending { it.updatedAt }
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun upsertSession(session: ClassSession): ClassSession {
        val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        val updated = session.copy(updatedAt = isoFmt.format(Date()))
        val existing = listSessions().filter { it.id != updated.id }
        val all = listOf(updated) + existing
        writeSessions(all)
        return updated
    }

    @Synchronized
    fun deleteSession(id: String) {
        val next = listSessions().filter { it.id != id }
        writeSessions(next)
    }

    private fun writeSessions(list: List<ClassSession>) {
        val arr = JSONArray()
        list.forEach { arr.put(sessionToJson(it)) }
        sessionsFile.writeText(arr.toString(), Charsets.UTF_8)
    }

    private fun sessionToJson(s: ClassSession): JSONObject {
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
    }

    private fun sessionFromJson(obj: JSONObject): ClassSession {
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
                    linkedTranscript = o.optString("linkedTranscript")
                )
            )
        }

        return ClassSession(
            id = obj.optString("id"),
            courseTitle = obj.optString("courseTitle", "未命名课堂"),
            createdAt = obj.optString("createdAt"),
            updatedAt = obj.optString("updatedAt"),
            segments = segments,
            alerts = alerts,
            anchors = anchors,
            extraNotes = obj.optString("extraNotes"),
            summary = obj.optString("summary")
        )
    }
}
