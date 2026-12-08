package com.classradar.app.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

object CoreLogic {
    const val DEFAULT_BASE_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1"
    const val DEFAULT_CHAT_MODEL = "qwen-plus"
    const val DEFAULT_ASR_MODEL = "qwen3-asr-flash"
    const val DEFAULT_VISION_MODEL = "qwen-vl-plus"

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

    data class VisualAnchor(
        val id: String,
        val timeSec: Int,
        val timeLabel: String,
        val kind: String, // screen_ppt | camera_photo | gallery_photo | key_mark
        val imagePath: String = "",
        val caption: String = "",
        val linkedTranscript: String = ""
    )

    data class ClassSession(
        val id: String,
        val courseTitle: String,
        val createdAt: String,
        val updatedAt: String,
        val segments: List<TranscriptSegment> = emptyList(),
        val alerts: List<AlertHit> = emptyList(),
        val anchors: List<VisualAnchor> = emptyList(),
        val extraNotes: String = "",
        val summary: String = ""
    )

    data class AppConfig(
        val apiKey: String = "",
        val baseUrl: String = DEFAULT_BASE_URL,
        val chatModel: String = DEFAULT_CHAT_MODEL,
        val asrModel: String = DEFAULT_ASR_MODEL,
        val visionModel: String = DEFAULT_VISION_MODEL,
        val chunkSec: Int = 12,
        val vadThreshold: Double = 0.015,
        val keywords: List<String> = DEFAULT_KEYWORDS,
        val vibrate: Boolean = true,
        val autoCapturePpt: Boolean = false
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

    fun anchorKindLabel(kind: String): String = when (kind) {
        "screen_ppt" -> "🖥️ 屏幕PPT"
        "camera_photo" -> "📷 实拍板书"
        "gallery_photo" -> "🖼️ 相册课件"
        else -> "🔖 重点时刻"
    }

    /**
     * Extract surrounding transcript segments within [timeSec - windowSec, timeSec + windowSec].
     */
    fun findSurroundingTranscript(
        segments: List<TranscriptSegment>,
        timeSec: Int,
        windowSec: Int = 35
    ): String {
        if (segments.isEmpty()) return ""
        val minT = timeSec - windowSec
        val maxT = timeSec + windowSec
        val matched = segments.filter { it.timeSec in minT..maxT }
        val target = matched.ifEmpty { segments.takeLast(2) }
        return target.joinToString(" ") { "[${it.timeLabel}] ${it.text}" }.take(320)
    }

    /**
     * Compute 64-bit difference hash (dHash) over a 9x8 grayscale sample array (length >= 72).
     */
    fun computeDHash64(gray9x8: IntArray): Long {
        if (gray9x8.size < 72) return 0L
        var hash = 0L
        var bit = 0
        for (row in 0 until 8) {
            val rowOffset = row * 9
            for (col in 0 until 8) {
                if (gray9x8[rowOffset + col] > gray9x8[rowOffset + col + 1]) {
                    hash = hash or (1L shl bit)
                }
                bit++
            }
        }
        return hash
    }

    fun hammingDistance64(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    fun buildSummaryPrompt(
        courseTitle: String,
        transcript: String,
        extraNotes: String,
        anchors: List<VisualAnchor> = emptyList()
    ): Pair<String, String> {
        val system = listOf(
            "你是精炼的个人课堂提效助手。",
            "请严格基于用户提供的课堂转写、屏幕PPT/板书识图要点与补充笔记，去除口语重复与冗余表达，提炼结构化的复习笔记。",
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
        if (anchors.isNotEmpty()) {
            sb.append("\n\n【音-图-PPT 联合锚定记录】\n")
            for (a in anchors) {
                sb.append("- [").append(a.timeLabel).append("] ").append(anchorKindLabel(a.kind))
                if (a.caption.isNotBlank()) {
                    sb.append("\n  画面提取要点：").append(a.caption.trim())
                }
                if (a.linkedTranscript.isNotBlank()) {
                    sb.append("\n  对应老师讲解：").append(a.linkedTranscript.trim())
                }
                sb.append("\n")
            }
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
            s.anchors.forEach {
                candidates.add(it.caption)
                candidates.add(it.linkedTranscript)
            }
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

        if (session.anchors.isNotEmpty()) {
            sb.append("## 音-图-PPT 联合锚定时间轴\n\n")
            for (a in session.anchors) {
                sb.append("- **[").append(a.timeLabel).append("] ").append(anchorKindLabel(a.kind)).append("**\n")
                if (a.caption.isNotBlank()) {
                    sb.append("  - 画面内容：").append(a.caption.trim()).append("\n")
                }
                if (a.linkedTranscript.isNotBlank()) {
                    sb.append("  - 对应原声：").append(a.linkedTranscript.trim()).append("\n")
                }
            }
            sb.append("\n")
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
