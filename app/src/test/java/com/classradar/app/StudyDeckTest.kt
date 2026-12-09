package com.classradar.app

import com.classradar.app.core.CoreLogic
import com.classradar.app.core.CoreLogic.ClassSession
import com.classradar.app.core.CoreLogic.Flashcard
import com.classradar.app.core.CoreLogic.VisualAnchor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StudyDeckTest {

    private val standardJson = """
        {
          "flashcards": [
            {"front": "什么是卷积定理？", "back": "时域卷积对应频域乘积", "sourceHint": "02:15 / PPT"},
            {"front": "采样定理的临界频率？", "back": "奈奎斯特频率", "sourceHint": "05:30 / 板书"}
          ],
          "quiz": [
            {"question": "卷积定理描述的是？", "options": ["时域相乘", "时域卷积对应频域乘积", "频域相加", "无关"], "correctIndex": 1, "explanation": "卷积定理核心结论"},
            {"question": "奈奎斯特频率是采样率的？", "options": ["1 倍", "2 倍", "一半", "四分之一"], "correctIndex": 2, "explanation": "采样率至少为信号最高频率的两倍"}
          ]
        }
    """.trimIndent()

    @Test
    fun parseStandardJsonExtractsFlashcardsAndQuiz() {
        val deck = CoreLogic.parseStudyDeckResponse(standardJson)
        assertEquals(2, deck.flashcards.size)
        assertEquals(2, deck.quizQuestions.size)
        assertEquals("什么是卷积定理？", deck.flashcards[0].front)
        assertEquals("02:15 / PPT", deck.flashcards[0].sourceHint)
        assertEquals(1, deck.quizQuestions[0].correctIndex)
        assertEquals(4, deck.quizQuestions[0].options.size)
        assertFalse(deck.flashcards[0].mastered)
    }

    @Test
    fun parseJsonWithCodeFenceIsHandled() {
        val fenced = "```json\n$standardJson\n```"
        val deck = CoreLogic.parseStudyDeckResponse(fenced)
        assertEquals(2, deck.flashcards.size)
        assertEquals(2, deck.quizQuestions.size)
    }

    @Test
    fun parseInvalidOrEmptyReturnsEmptyDeckWithoutCrash() {
        val empty = CoreLogic.parseStudyDeckResponse("")
        assertTrue(empty.flashcards.isEmpty())
        assertTrue(empty.quizQuestions.isEmpty())

        val garbage = CoreLogic.parseStudyDeckResponse("这不是 JSON，模型胡言乱语")
        assertTrue(garbage.flashcards.isEmpty())
        assertTrue(garbage.quizQuestions.isEmpty())

        val broken = CoreLogic.parseStudyDeckResponse("{\"flashcards\": [}")
        assertTrue(broken.flashcards.isEmpty())
        assertTrue(broken.quizQuestions.isEmpty())
    }

    @Test
    fun parseClampsOutOfRangeCorrectIndex() {
        val raw = """
            {
              "flashcards": [{"front": "Q", "back": "A"}],
              "quiz": [
                {"question": "越界上界", "options": ["A", "B", "C", "D"], "correctIndex": 9},
                {"question": "越界下界", "options": ["A", "B"], "correctIndex": -5}
              ]
            }
        """.trimIndent()
        val deck = CoreLogic.parseStudyDeckResponse(raw)
        assertEquals(2, deck.quizQuestions.size)
        assertEquals(3, deck.quizQuestions[0].correctIndex)
        assertEquals(0, deck.quizQuestions[1].correctIndex)
    }

    @Test
    fun parseFiltersBlankFlashcardsAndThinQuestions() {
        val raw = """
            {
              "flashcards": [
                {"front": "", "back": "空正面"},
                {"front": "有效问题", "back": "有效答案"}
              ],
              "quiz": [
                {"question": "", "options": ["A", "B"], "correctIndex": 0},
                {"question": "只有一个选项", "options": ["A"], "correctIndex": 0},
                {"question": "正常题目", "options": ["A", "B", "C", "D"], "correctIndex": 2}
              ]
            }
        """.trimIndent()
        val deck = CoreLogic.parseStudyDeckResponse(raw)
        assertEquals(1, deck.flashcards.size)
        assertEquals("有效问题", deck.flashcards[0].front)
        assertEquals(1, deck.quizQuestions.size)
        assertEquals("正常题目", deck.quizQuestions[0].question)
    }

    @Test
    fun buildFollowUpPromptSupportsAllThreeModes() {
        val session = ClassSession(
            id = "s-mode",
            courseTitle = "信号与系统",
            createdAt = "",
            updatedAt = "",
            summary = "### 📌 考试重点与高频结论\n- 卷积定理",
            flashcards = listOf(Flashcard("fc1", "卷积定理", "时域卷积=频域乘积"))
        )

        val (askSys, askUsr) = CoreLogic.buildFollowUpPrompt(session, "卷积定理是什么？", CoreLogic.QA_MODE_ASK)
        assertTrue(askSys.contains("助教"))
        assertTrue(askUsr.contains("【学生提问】"))
        assertTrue(askUsr.contains("卷积定理"))

        val (socraticSys, socraticUsr) =
            CoreLogic.buildFollowUpPrompt(session, "为什么卷积这么重要？", CoreLogic.QA_MODE_SOCRATIC)
        assertTrue(socraticSys.contains("苏格拉底"))
        assertTrue(socraticSys.contains("类比"))
        assertTrue(socraticUsr.contains("为什么卷积这么重要？"))

        val (editSys, editUsr) = CoreLogic.buildFollowUpPrompt(session, "精简到 3 条", CoreLogic.QA_MODE_EDIT)
        assertTrue(editSys.contains("重写或修订"))
        assertTrue(editUsr.contains("【修改要求】"))
    }

    @Test
    fun booleanOverloadStaysBackwardCompatible() {
        val session = ClassSession("s-bool", "编译原理", "", "", summary = "- NFA")

        val (askSys, _) = CoreLogic.buildFollowUpPrompt(session, "NFA 和 DFA 区别？", editMode = false)
        val (askSysMode, _) = CoreLogic.buildFollowUpPrompt(session, "NFA 和 DFA 区别？", CoreLogic.QA_MODE_ASK)
        assertEquals(askSysMode, askSys)

        val (editSys, editUsr) = CoreLogic.buildFollowUpPrompt(session, "精简到 3 条", editMode = true)
        val (editSysMode, _) = CoreLogic.buildFollowUpPrompt(session, "精简到 3 条", CoreLogic.QA_MODE_EDIT)
        assertEquals(editSysMode, editSys)
        assertTrue(editUsr.contains("精简到 3 条"))
    }

    @Test
    fun confusedMarkFlowsThroughLabelPromptSearchAndExport() {
        assertEquals("❓ 待攻克难点", CoreLogic.anchorKindLabel("confused_mark"))

        val confusedAnchor = VisualAnchor(
            id = "c1",
            timeSec = 125,
            timeLabel = "02:05",
            kind = "confused_mark",
            caption = "没听懂 · 待课后重点拆解",
            linkedTranscript = "[02:05] 这里积分换元没跟上"
        )

        val (summarySys, summaryUsr) = CoreLogic.buildSummaryPrompt(
            courseTitle = "高等数学",
            transcript = "[02:05] 这里积分换元没跟上",
            extraNotes = "",
            anchors = listOf(confusedAnchor)
        )
        assertTrue(summarySys.contains("待攻克难点"))
        assertTrue(summaryUsr.contains("待攻克难点"))

        val session = ClassSession(
            id = "s-confused",
            courseTitle = "高等数学",
            createdAt = "2026-12-08T01:00:00Z",
            updatedAt = "2026-12-08T01:00:00Z",
            anchors = listOf(confusedAnchor),
            flashcards = listOf(
                Flashcard("fc1", "积分换元的关键步骤？", "先换元再调整积分上下限", "02:05 / 板书")
            )
        )

        val search = CoreLogic.searchSessions(listOf(session), "积分换元")
        assertEquals(1, search.size)
        assertTrue(search[0].second.contains("积分换元"))

        val md = CoreLogic.exportSessionMarkdown(session)
        assertTrue(md.contains("## 复习闪卡"))
        assertTrue(md.contains("积分换元的关键步骤？"))
        assertTrue(md.contains("先换元再调整积分上下限"))
        assertTrue(md.contains("待攻克难点"))
    }
}
