package com.classradar.app.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

object CoreLogic {
    const val DEFAULT_BASE_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1"
    const val DEFAULT_CHAT_MODEL = "qwen-plus"
    const val DEFAULT_ASR_MODEL = "qwen3-asr-flash"

    val DEFAULT_KEYWORDS = listOf(
        "期末", "考试", "考点", "必考", "重点",
        "作业", "截止", "提问", "思考", "总结", "例题", "公式"
    )

    data class TranscriptSegment(
        val id: String,
        val timeSec: Int,
        val timeLabel: String,
        val text: String,
        val hits: List<String> = emptyList()
    )

    data class AlertHit(
        val id: String,
        val timeSec: Int,
        val timeLabel: String,
        val keywords: List<String>,
        val snippet: String
    )

    data class ClassSession(
        val id: String,
        val courseTitle: String,
        val createdAt: String,
        val updatedAt: String,
        val segments: List<TranscriptSegment> = emptyList(),
        val alerts: List<AlertHit> = emptyList(),
        val extraNotes: String = "",
        val summary: String = ""
    )

    data class AppConfig(
        val apiKey: String = "",
        val baseUrl: String = DEFAULT_BASE_URL,
        val chatModel: String = DEFAULT_CHAT_MODEL,
        val asrModel: String = DEFAULT_ASR_MODEL,
        val chunkSec: Int = 12,
        val vadThreshold: Double = 0.015,
        val keywords: List<String> = DEFAULT_KEYWORDS,
        val vibrate: Boolean = true
    )

    fun formatClock(seconds: Int): String {
        val s = seconds.coerceAtLeast(0)
        val mins = s / 60
        val rem = s % 60
        return "%02d:%02d".format(mins, rem)
    }

    fun parseKeywords(raw: String): List<String> {
        val parts = raw.split(Regex("[\\s,，、;；\\r\\n]+"))
        val seen = HashSet<String>()
        val out = ArrayList<String>()
        for (p in parts) {
            val kw = p.trim()
            if (kw.isEmpty()) continue
            val lower = kw.lowercase()
            if (seen.add(lower)) {
                out.add(kw)
            }
        }
        return out
    }

    fun matchKeywords(text: String, keywords: List<String>): List<String> {
        val hay = text.lowercase()
        if (hay.isEmpty()) return emptyList()
        val seen = HashSet<String>()
        val hits = ArrayList<String>()
        for (raw in keywords) {
            val kw = raw.trim()
            if (kw.isEmpty()) continue
            val lower = kw.lowercase()
            if (!seen.contains(lower) && hay.contains(lower)) {
                seen.add(lower)
                hits.add(kw)
            }
        }
        return hits
    }

    fun computePcm16Rms(pcm: ShortArray, count: Int = pcm.size): Double {
        val n = count.coerceIn(0, pcm.size)
        if (n == 0) return 0.0
        var sumSq = 0.0
        for (i in 0 until n) {
            val norm = pcm[i] / 32768.0
            sumSq += norm * norm
        }
        return sqrt(sumSq / n)
    }

    fun encodePcm16ToWav(pcm: ShortArray, count: Int = pcm.size, sampleRate: Int = 16000): ByteArray {
        val n = count.coerceIn(0, pcm.size)
        val dataBytes = n * 2
        val buf = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)

        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(36 + dataBytes)
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))
        buf.put("fmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16) // PCM chunk size
        buf.putShort(1.toShort()) // PCM format
        buf.putShort(1.toShort()) // Mono
        buf.putInt(sampleRate)
        buf.putInt(sampleRate * 2) // Byte rate
        buf.putShort(2.toShort()) // Block align
        buf.putShort(16.toShort()) // Bits per sample
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(dataBytes)

        for (i in 0 until n) {
            buf.putShort(pcm[i])
        }
        return buf.array()
    }

    fun buildSummaryPrompt(courseTitle: String, transcript: String, extraNotes: String): Pair<String, String> {
        val system = listOf(
            "你是精炼的个人课堂提效助手。",
            "请严格基于用户提供的课堂转写和补充笔记，去除口语重复与冗余表达，提炼结构化的复习笔记。",
            "严禁编造课堂未提及的作业日期或公式；若某项未出现，写“课堂未提及”。",
            "必须严格使用以下 4 个 Markdown 标题：",
            "### 📌 考试重点与高频结论",
            "### 📝 作业、考核与截止时间",
            "### 🧮 核心概念与公式速背",
            "### ⏱️ 3 分钟考前复盘清单"
        ).joinToString("\n")

        val sb = StringBuilder()
        sb.append("课程名称：").append(courseTitle.ifBlank { "未命名课堂" })
        if (transcript.isNotBlank()) {
            sb.append("\n\n【课堂语音转写】\n").append(transcript.trim())
        }
        if (extraNotes.isNotBlank()) {
            sb.append("\n\n【补充 PPT / 个人笔记】\n").append(extraNotes.trim())
        }
        return system to sb.toString()
    }

    fun searchSessions(sessions: List<ClassSession>, query: String): List<Pair<ClassSession, String>> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return sessions.map { it to "" }

        val out = ArrayList<Pair<ClassSession, String>>()
        for (s in sessions) {
            val candidates = ArrayList<String>()
            candidates.add(s.courseTitle)
            candidates.add(s.summary)
            candidates.add(s.extraNotes)
            s.alerts.forEach { candidates.add(it.snippet) }
            s.segments.forEach { candidates.add(it.text) }

            var snippet = ""
            for (text in candidates) {
                val idx = text.lowercase().indexOf(q)
                if (idx >= 0) {
                    val start = (idx - 16).coerceAtLeast(0)
                    val end = (idx + q.length + 32).coerceAtMost(text.length)
                    snippet = (if (start > 0) "…" else "") +
                        text.substring(start, end) +
                        (if (end < text.length) "…" else "")
                    break
                }
            }
            if (snippet.isNotEmpty()) {
                out.add(s to snippet)
            }
        }
        return out
    }

    fun exportSessionMarkdown(session: ClassSession): String {
        val sb = StringBuilder()
        sb.append("# ").append(session.courseTitle.ifBlank { "未命名课堂" }).append("\n\n")
        sb.append("- 记录时间：").append(session.updatedAt.ifBlank { session.createdAt }).append("\n\n")

        if (session.summary.isNotBlank()) {
            sb.append("## AI 智能重点总结\n\n").append(session.summary.trim()).append("\n\n")
        }

        if (session.alerts.isNotEmpty()) {
            sb.append("## 关键词提醒记录\n\n")
            for (a in session.alerts) {
                sb.append("- **[").append(a.timeLabel).append("]**（命中：")
                    .append(a.keywords.joinToString(" / ")).append("）")
                    .append(a.snippet).append("\n")
            }
            sb.append("\n")
        }

        if (session.extraNotes.isNotBlank()) {
            sb.append("## 补充 PPT / 笔记\n\n").append(session.extraNotes.trim()).append("\n\n")
        }

        sb.append("## 课堂转写全文\n\n")
        if (session.segments.isEmpty()) {
            sb.append("（暂无语音转写记录）\n")
        } else {
            for (seg in session.segments) {
                sb.append("- `[").append(seg.timeLabel).append("]` ").append(seg.text).append("\n")
            }
        }
        return sb.toString()
    }
}
