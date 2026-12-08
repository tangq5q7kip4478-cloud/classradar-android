package com.classradar.app

import com.classradar.app.core.ClassroomTopics
import com.classradar.app.core.CoreLogic.ClassSession
import com.classradar.app.core.CoreLogic.TranscriptSegment
import com.classradar.app.core.CoreLogic.VisualAnchor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClassroomTopicsTest {
    private val session = ClassSession("test", "概率论", "", "")

    @Test
    fun summaryUsesConceptSectionAndDeduplicatesSourceMaterial() {
        val saved = session.copy(
            summary = """
                ### 📝 作业、考核与截止时间
                - 周五交作业
                ### 🧮 核心概念与公式速背
                - **条件概率**：给定事件 B 后，事件 A 的概率。
                - 课堂未提及。
                ### ⏱️ 3 分钟考前复盘清单
                - 查阅教材
            """.trimIndent(),
            anchors = listOf(
                VisualAnchor("a1", 25, "00:25", "screen_ppt", caption = "课件标题：条件概率"),
                VisualAnchor("a2", 20, "00:20", "camera_photo", caption = "方差：E[(X−E[X])²]")
            )
        )
        val topics = ClassroomTopics.forSession(saved)
        assertEquals(listOf("条件概率", "方差"), topics.map { it.title })
        assertEquals(listOf("融合总结", "板书识图 · 00:20"), topics.map { it.source })
        assertTrue(topics.first().detail.contains("给定事件 B"))
    }

    @Test
    fun markedTimeUsesNearestLectureExcerptAndUnmarkedQuotesNeedEmphasis() {
        val saved = session.copy(
            anchors = listOf(VisualAnchor("a1", 35, "00:35", "key_mark", caption = "重点时刻标记")),
            segments = listOf(
                TranscriptSegment("s1", 8, "00:08", "马上下课，记得做作业。", listOf("作业")),
                TranscriptSegment("s2", 34, "00:34", "条件概率：先限定事件 B。"),
                TranscriptSegment("s3", 45, "00:45", "现在休息。"),
                TranscriptSegment("s4", 58, "00:58", "这一题难点在于全概率公式。先对互斥事件分组。")
            )
        )
        val topics = ClassroomTopics.forSession(saved)
        assertEquals(listOf("条件概率", "全概率公式"), topics.map { it.title })
        assertEquals(listOf("课堂标记 · 00:35", "课堂字幕 · 00:58"), topics.map { it.source })
    }

    @Test
    fun topicLimitAndExampleStateStaySeparate() {
        assertTrue(ClassroomTopics.forSession(session).isEmpty())
        assertTrue(ClassroomTopics.examples.all { it.source.startsWith("示例") })
        val notes = (1..10).joinToString("\n") { "概念 $it：课堂解释" }
        assertEquals(7, ClassroomTopics.forSession(session.copy(extraNotes = notes)).size)
    }
}
