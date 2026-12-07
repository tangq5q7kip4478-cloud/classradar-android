package com.classradar.app.data

import android.content.Context
import com.classradar.app.core.CoreLogic
import com.classradar.app.core.CoreLogic.AlertHit
import com.classradar.app.core.CoreLogic.AppConfig
import com.classradar.app.core.CoreLogic.ClassSession
import com.classradar.app.core.CoreLogic.TranscriptSegment
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object LiveState {
    val isListening = MutableStateFlow(false)
    val currentSession = MutableStateFlow(createBlankSession())
    val micLevel = MutableStateFlow(0)
    val skippedSilenceCount = MutableStateFlow(0)
    val pendingChunks = MutableStateFlow(0)
    val statusText = MutableStateFlow("准备就绪 · 支持息屏后台持续收音")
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
    private val prefs = context.applicationContext.getSharedPreferences("classradar_prefs", Context.MODE_PRIVATE)
    private val sessionsFile = File(context.applicationContext.filesDir, "sessions.json")

    fun loadConfig(): AppConfig {
        val kwRaw = prefs.getString("keywords", null)
        val keywords = if (kwRaw != null) CoreLogic.parseKeywords(kwRaw) else CoreLogic.DEFAULT_KEYWORDS
        return AppConfig(
            apiKey = prefs.getString("apiKey", "") ?: "",
            baseUrl = (prefs.getString("baseUrl", CoreLogic.DEFAULT_BASE_URL) ?: CoreLogic.DEFAULT_BASE_URL)
                .trim().trimEnd('/'),
            chatModel = prefs.getString("chatModel", CoreLogic.DEFAULT_CHAT_MODEL) ?: CoreLogic.DEFAULT_CHAT_MODEL,
            asrModel = prefs.getString("asrModel", CoreLogic.DEFAULT_ASR_MODEL) ?: CoreLogic.DEFAULT_ASR_MODEL,
            chunkSec = prefs.getInt("chunkSec", 12).coerceIn(5, 30),
            vadThreshold = prefs.getFloat("vadThreshold", 0.015f).toDouble(),
            keywords = keywords.ifEmpty { CoreLogic.DEFAULT_KEYWORDS },
            vibrate = prefs.getBoolean("vibrate", true)
        )
    }

    fun saveConfig(cfg: AppConfig) {
        prefs.edit()
            .putString("apiKey", cfg.apiKey.trim())
            .putString("baseUrl", cfg.baseUrl.trim().trimEnd('/').ifEmpty { CoreLogic.DEFAULT_BASE_URL })
            .putString("chatModel", cfg.chatModel.trim().ifEmpty { CoreLogic.DEFAULT_CHAT_MODEL })
            .putString("asrModel", cfg.asrModel.trim().ifEmpty { CoreLogic.DEFAULT_ASR_MODEL })
            .putInt("chunkSec", cfg.chunkSec.coerceIn(5, 30))
            .putFloat("vadThreshold", cfg.vadThreshold.toFloat())
            .putString("keywords", cfg.keywords.joinToString(", "))
            .putBoolean("vibrate", cfg.vibrate)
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

        return JSONObject()
            .put("id", s.id)
            .put("courseTitle", s.courseTitle)
            .put("createdAt", s.createdAt)
            .put("updatedAt", s.updatedAt)
            .put("segments", segs)
            .put("alerts", alerts)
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

        return ClassSession(
            id = obj.optString("id"),
            courseTitle = obj.optString("courseTitle", "未命名课堂"),
            createdAt = obj.optString("createdAt"),
            updatedAt = obj.optString("updatedAt"),
            segments = segments,
            alerts = alerts,
            extraNotes = obj.optString("extraNotes"),
            summary = obj.optString("summary")
        )
    }
}
