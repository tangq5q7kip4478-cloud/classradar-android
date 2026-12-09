package com.classradar.app.core

import com.classradar.app.core.CoreLogic.ClassSession
import kotlin.math.abs

object ClassroomTopics {
    data class Topic(val title: String, val detail: String, val source: String)

    private const val MAX_TOPICS = 7
    private const val EXAMPLE_SOURCE = "示例 · 概率论"

    val examples = listOf(
        Topic("贝叶斯公式", "用新证据更新原来的判断。P(A|B) = P(B|A) × P(A) / P(B)，其中 P(B) > 0。", EXAMPLE_SOURCE),
        Topic("条件概率", "已知事件 B 发生时，A 发生的概率是 P(A|B) = P(A∩B) / P(B)，其中 P(B) > 0。", EXAMPLE_SOURCE),
        Topic("事件独立", "若 P(A∩B) = P(A) × P(B)，则 A 和 B 独立。互斥表示二者不能同时发生。", EXAMPLE_SOURCE),
        Topic("数学期望", "离散随机变量的期望是取值按概率加权后的和。期望本身可以不在随机变量的取值范围内。", EXAMPLE_SOURCE),
        Topic("全概率公式", "按互斥且覆盖全部情况的事件 Bᵢ 分组，再把各组的 P(A∩Bᵢ) 加起来。", EXAMPLE_SOURCE),
        Topic("随机变量", "随机变量把试验结果映射为数值。抛两次硬币时，可以用正面次数表示结果。", EXAMPLE_SOURCE),
        Topic("方差", "方差度量取值与均值的偏离，Var(X) = E[(X − E[X])²]。", EXAMPLE_SOURCE)
    )

    private val heading = Regex("""^#{1,3}\s+""")
    private val markdownPrefix = Regex("""^(?:#{1,6}\s+|[-*+•]\s+|\d+\.\s+|\d+[、）)]\s*)+""")
    private val boldText = Regex("""\*\*(.+?)\*\*""")
    private val conceptPrefix = Regex("""^(?:页面标题|课件标题|标题|核心概念|知识点|要点|课堂难点|易错点|注意|公式)[：:]\s*""")
    private val conceptBoundary = Regex("""[：:，,。；;！？!?]""")
    private val sentenceBoundary = Regex("""[。！？!?；;\n]""")
    private const val TOPIC_INTRO = "难点在于|难点是|难点[：:]|重点在于|重点是|(?:本节|本章)重点[：:]"
    private val emphasis = Regex("""容易混淆|容易出错|最难理解|容易误解|$TOPIC_INTRO""")
    private val emphasisIntroduction = Regex("""^.{0,12}?(?:$TOPIC_INTRO)\s*""")
    private val linkedTime = Regex("""\[\d+:\d{2}\]\s*""")
    private val spaces = Regex("""\s+""")
    private val emptyValues = setOf("无", "暂无", "略", "未提及", "课堂未提及", "本节课未提及", "重点时刻标记")

    fun forSession(session: ClassSession): List<Topic> {
        val candidates = sequence {
            yieldAll(summaryTopics(session.summary))
            for (chapter in session.chapters.asReversed()) {
                val detail = chapter.bullets.joinToString("\n").ifBlank { chapter.title }
                yield(makeTopic(chapter.title, "即时小结 · ${chapter.timeRangeLabel}", detail))
            }
            for (anchor in session.anchors) {
                if (anchor.kind == "key_mark") {
                    val closestSegment = session.segments.minByOrNull { abs(it.timeSec.toLong() - anchor.timeSec) }
                    val markedExcerpt = closestSegment
                        ?.takeIf { abs(it.timeSec.toLong() - anchor.timeSec) <= 35 && it.text.isNotBlank() }
                        ?.text ?: anchor.linkedTranscript.replace(linkedTime, " ").trim()
                    yield(makeTopic(markedExcerpt, "课堂标记 · ${anchor.timeLabel}"))
                } else {
                    val kind = if (anchor.kind == "camera_photo") "板书识图" else "课件识图"
                    yield(makeTopic(anchor.caption, "$kind · ${anchor.timeLabel}"))
                }
            }
            yieldAll(session.extraNotes.lineSequence().map { makeTopic(it, "补充笔记") })
            for (segment in session.segments.asReversed()) {
                val excerpt = sentenceBoundary.split(segment.text).firstOrNull(emphasis::containsMatchIn)
                if (excerpt != null) yield(makeTopic(excerpt, "课堂字幕 · ${segment.timeLabel}", segment.text))
            }
        }
        return candidates.filterNotNull()
            .distinctBy { it.title.lowercase() }
            .take(MAX_TOPICS)
            .toList()
    }

    private fun summaryTopics(summary: String): Sequence<Topic?> = sequence {
        var inConceptSection = false
        for (raw in summary.lineSequence()) {
            val line = raw.trim()
            if (heading.containsMatchIn(line)) {
                inConceptSection = line.contains("核心概念") ||
                    line.contains("重难点") || line.contains("课堂难点") || line.contains("公式速背")
            } else if (inConceptSection) {
                yield(makeTopic(line, "融合总结"))
            }
        }
    }

    private fun makeTopic(text: String, source: String, fullText: String = text): Topic? {
        val topicText = clean(text.trim().substringBefore('\n'))
            .replace(emphasisIntroduction, "")
            .replace(conceptPrefix, "")
        val label = topicText.split(conceptBoundary, limit = 2).first().trim().ifBlank { topicText }
        if (label.length < 2 || label in emptyValues) return null

        val limit = if (label.any { it.code >= 0x2E80 }) 11 else 20
        val detail = fullText.lineSequence().map(::clean).filter(String::isNotBlank).joinToString("\n")
        return Topic(ellipsize(label, limit), ellipsize(detail, 360), source)
    }

    private fun clean(text: String): String = text.trim()
        .replace(markdownPrefix, "")
        .replace(boldText, "$1")
        .trim(' ', '`')
        .replace(spaces, " ")

    private fun ellipsize(text: String, limit: Int): String {
        if (text.codePointCount(0, text.length) <= limit) return text
        return text.substring(0, text.offsetByCodePoints(0, limit - 1)).trimEnd() + "…"
    }
}
