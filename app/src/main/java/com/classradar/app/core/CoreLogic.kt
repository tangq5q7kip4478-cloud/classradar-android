package com.classradar.app.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

object CoreLogic {
    const val DEFAULT_BASE_URL = "https://dashscope.aliyuncs.com/compatible-mode/v1"
    const val DEFAULT_CHAT_MODEL = "qwen-plus"
    const val DEFAULT_ASR_MODEL = "qwen3-asr-flash"
    const val DEFAULT_VISION_MODEL = "qwen-vl-plus"

    const val TEMPLATE_EXAM = "exam"
    const val TEMPLATE_STUDY = "study"
    const val TEMPLATE_FORMULA = "formula"
    const val TEMPLATE_BRIEF = "brief"

    val ALL_TEMPLATES = listOf(TEMPLATE_EXAM, TEMPLATE_STUDY, TEMPLATE_FORMULA, TEMPLATE_BRIEF)

    fun templateLabel(template: String): String = when (template) {
        TEMPLATE_STUDY -> "深度笔记"
        TEMPLATE_FORMULA -> "公式推导"
        TEMPLATE_BRIEF -> "极简速览"
        else -> "考前冲刺"
    }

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

    data class LiveChapter(
        val id: String,
        val startSec: Int,
        val endSec: Int,
        val timeRangeLabel: String,
        val title: String,
        val bullets: List<String> = emptyList(),
        val anchorIds: List<String> = emptyList()
    )

    data class QaMessage(
        val id: String,
        val role: String, // user | assistant
        val content: String,
        val timeLabel: String = ""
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
        val summary: String = "",
        val chapters: List<LiveChapter> = emptyList(),
        val audioPath: String = "",
        val audioDurationSec: Int = 0,
        val summaryTemplate: String = TEMPLATE_EXAM,
        val qaHistory: List<QaMessage> = emptyList()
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
        val autoCapturePpt: Boolean = false,
        val liveSummaryEnabled: Boolean = true,
        val liveSummaryIntervalMin: Int = 3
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

    fun buildWavHeader(dataBytes: Int, sampleRate: Int = 16000): ByteArray {
        val safeBytes = dataBytes.coerceAtLeast(0)
        val buf = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(36 + safeBytes)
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
        buf.putInt(safeBytes)
        return buf.array()
    }

    fun encodePcm16ToWav(pcm: ShortArray, count: Int = pcm.size, sampleRate: Int = 16000): ByteArray {
        val n = count.coerceIn(0, pcm.size)
        val dataBytes = n * 2
        val buf = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(buildWavHeader(dataBytes, sampleRate))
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
        anchors: List<VisualAnchor> = emptyList(),
        template: String = TEMPLATE_EXAM,
        chapters: List<LiveChapter> = emptyList()
    ): Pair<String, String> {
        val headings = when (template) {
            TEMPLATE_STUDY -> listOf(
                "### 🎯 本节知识主线",
                "### 📘 核心概念与原理解析",
                "### 💡 课堂案例与易错点",
                "### ⏱️ 课后复盘清单"
            )
            TEMPLATE_FORMULA -> listOf(
                "### 🧮 核心公式与符号定义",
                "### 🔄 推导步骤与适用条件",
                "### ⚠️ 常见计算与理解陷阱",
                "### ⏱️ 公式速背自测"
            )
            TEMPLATE_BRIEF -> listOf(
                "### ⚡ 1 分钟核心结论",
                "### 📌 关键任务与提醒",
                "### ⏱️ 3 个必会自测题"
            )
            else -> listOf(
                "### 📌 考试重点与高频结论",
                "### 📝 作业、考核与截止时间",
                "### 🧮 核心概念与公式速背",
                "### ⏱️ 3 分钟考前复盘清单"
            )
        }
        val system = buildList {
            add("你是精炼的个人课堂提效助手。")
            add("请严格基于用户提供的课堂转写、屏幕PPT/板书识图要点、阶段小结与补充笔记，去除口语重复与冗余表达，提炼结构化的复习笔记。")
            add("严禁编造课堂未提及的作业日期或公式；若某项未出现，写“课堂未提及”。")
            add("复盘清单项请使用 `- [ ] 内容` 格式，命令、函数或符号请用行内反引号包裹。")
            add("必须严格使用以下 ${headings.size} 个 Markdown 标题：")
            addAll(headings)
        }.joinToString("\n")

        val sb = StringBuilder()
        sb.append("课程名称：").append(courseTitle.ifBlank { "未命名课堂" })
        if (chapters.isNotEmpty()) {
            sb.append("\n\n【课中即时分段小结】\n")
            for (ch in chapters) {
                sb.append("- [").append(ch.timeRangeLabel).append("] ").append(ch.title)
                if (ch.bullets.isNotEmpty()) {
                    sb.append("：").append(ch.bullets.joinToString("；"))
                }
                sb.append("\n")
            }
        }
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

    fun buildLiveChapterPrompt(
        courseTitle: String,
        startSec: Int,
        endSec: Int,
        segments: List<TranscriptSegment>,
        anchors: List<VisualAnchor>,
        previousTitles: List<String> = emptyList()
    ): Pair<String, String> {
        val rangeLabel = "${formatClock(startSec)}-${formatClock(endSec)}"
        val system = listOf(
            "你是课堂实时速记助手，正在听课过程中做极简阶段小结。",
            "请严格基于这一小段的新增课堂语音与画面要点，提炼 1 个 12 字以内的阶段小标题和 2~3 条极简要点（每条不超过 30 字）。",
            "不要重复之前阶段已经总结过的标题；命令或公式用反引号包裹；严禁编造未提及的内容。",
            "严格按如下纯文本格式输出，不要输出任何额外说明：",
            "TITLE: 阶段小标题",
            "- 要点1",
            "- 要点2",
            "- 要点3"
        ).joinToString("\n")

        val sb = StringBuilder()
        sb.append("课程：").append(courseTitle.ifBlank { "未命名课堂" })
        sb.append("\n时间段：").append(rangeLabel)
        if (previousTitles.isNotEmpty()) {
            sb.append("\n已有前序章节：").append(previousTitles.takeLast(5).joinToString(" / "))
        }
        if (segments.isNotEmpty()) {
            sb.append("\n\n【本阶段语音转写】\n")
            for (seg in segments) {
                sb.append("[").append(seg.timeLabel).append("] ").append(seg.text).append("\n")
            }
        }
        if (anchors.isNotEmpty()) {
            sb.append("\n【本阶段画面/PPT】\n")
            for (a in anchors) {
                sb.append("- [").append(a.timeLabel).append("] ").append(anchorKindLabel(a.kind))
                if (a.caption.isNotBlank()) sb.append("：").append(a.caption.trim())
                sb.append("\n")
            }
        }
        return system to sb.toString()
    }

    fun parseLiveChapterResponse(
        raw: String,
        startSec: Int,
        endSec: Int,
        anchorIds: List<String> = emptyList(),
        id: String = "ch-${System.currentTimeMillis()}"
    ): LiveChapter? {
        val lines = raw.lineSequence().map { it.trim() }.filter { it.isNotBlank() }.toList()
        if (lines.isEmpty()) return null

        val titleRegex = Regex("""^(?:TITLE|标题|小标题|章节)[：:\s]+(.+)$""", RegexOption.IGNORE_CASE)
        val bulletRegex = Regex("""^(?:[-*+•]|\d+[.、)])\s+(.+)$""")
        val headingRegex = Regex("""^#{1,4}\s+(.+)$""")

        var title = ""
        val bullets = ArrayList<String>()
        for (line in lines) {
            val tm = titleRegex.matchEntire(line)
            if (tm != null && title.isEmpty()) {
                title = tm.groupValues[1].trim().removeSurrounding("**")
                continue
            }
            val hm = headingRegex.matchEntire(line)
            if (hm != null && title.isEmpty()) {
                title = hm.groupValues[1].trim().removeSurrounding("**")
                continue
            }
            val bm = bulletRegex.matchEntire(line)
            if (bm != null) {
                val b = bm.groupValues[1].trim()
                if (b.isNotBlank()) bullets.add(b)
                continue
            }
            if (title.isEmpty()) {
                title = line.removeSurrounding("**").take(24)
            } else if (bullets.size < 4) {
                bullets.add(line)
            }
        }
        if (title.isBlank() && bullets.isEmpty()) return null
        if (title.isBlank()) title = bullets.first().take(16)
        val safeEnd = maxOf(startSec, endSec)
        return LiveChapter(
            id = id,
            startSec = startSec.coerceAtLeast(0),
            endSec = safeEnd,
            timeRangeLabel = "${formatClock(startSec)}-${formatClock(safeEnd)}",
            title = title.take(26),
            bullets = bullets.take(4),
            anchorIds = anchorIds
        )
    }

    fun buildFollowUpPrompt(
        session: ClassSession,
        userPrompt: String,
        editMode: Boolean
    ): Pair<String, String> {
        val system = if (editMode) {
            listOf(
                "你是课堂笔记精修助手。请根据用户修改要求，严格基于本节课的真实记录重写或修订整份 Markdown 课堂纪要。",
                "保留清晰结构（使用 `### ` 标题、`- ` 要点、`- [ ] ` 复盘项与行内反引号），不要输出多余解释，直接输出修订后的完整 Markdown 纪要。"
            ).joinToString("\n")
        } else {
            listOf(
                "你是本节课堂的专属 AI 助教。请严格基于本节课的语音转写、PPT/板书识图要点与已有纪要回答学生追问。",
                "回答尽量简洁透彻，能指出对应时间戳 `[MM:SS]` 或画面来源时请标注；如果课堂确实未提及，请直说“课堂未提及”，再用一句常识补充并注明。"
            ).joinToString("\n")
        }

        val sb = StringBuilder()
        sb.append("课程名称：").append(session.courseTitle.ifBlank { "未命名课堂" })
        if (session.summary.isNotBlank()) {
            sb.append("\n\n【当前 AI 纪要】\n").append(session.summary.take(3600))
        }
        if (session.chapters.isNotEmpty()) {
            sb.append("\n\n【阶段小结】\n")
            session.chapters.forEach { ch ->
                sb.append("- [").append(ch.timeRangeLabel).append("] ").append(ch.title)
                if (ch.bullets.isNotEmpty()) sb.append("：").append(ch.bullets.joinToString("；"))
                sb.append("\n")
            }
        }
        if (session.anchors.isNotEmpty()) {
            sb.append("\n\n【PPT/板书识图要点】\n")
            session.anchors.take(12).forEach { a ->
                sb.append("- [").append(a.timeLabel).append("] ").append(anchorKindLabel(a.kind))
                if (a.caption.isNotBlank()) sb.append("：").append(a.caption.trim())
                sb.append("\n")
            }
        }
        if (session.segments.isNotEmpty()) {
            val rawTranscript = session.segments.joinToString("\n") { "[${it.timeLabel}] ${it.text}" }
            sb.append("\n\n【课堂转写】\n").append(rawTranscript.takeLast(6000))
        }
        if (!editMode && session.qaHistory.isNotEmpty()) {
            sb.append("\n\n【近期追问上下文】\n")
            session.qaHistory.takeLast(4).forEach { msg ->
                sb.append(if (msg.role == "user") "学生：" else "助教：")
                    .append(msg.content.take(300)).append("\n")
            }
        }
        sb.append("\n\n").append(if (editMode) "【修改要求】\n" else "【学生提问】\n").append(userPrompt.trim())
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
            s.chapters.forEach { ch ->
                candidates.add(ch.title)
                ch.bullets.forEach { candidates.add(it) }
            }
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

        if (session.chapters.isNotEmpty()) {
            sb.append("## 课中即时分段章节\n\n")
            for (ch in session.chapters) {
                sb.append("- **[").append(ch.timeRangeLabel).append("] ").append(ch.title).append("**\n")
                for (b in ch.bullets) {
                    sb.append("  - ").append(b).append("\n")
                }
            }
            sb.append("\n")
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
