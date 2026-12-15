package com.classradar.app

import com.classradar.app.core.ClassroomTopics
import com.classradar.app.core.CoreLogic
import com.classradar.app.core.CoreLogic.ClassSession
import com.classradar.app.core.CoreLogic.LiveChapter
import com.classradar.app.core.CoreLogic.TranscriptSegment
import com.classradar.app.core.NoteFormatter
import com.classradar.app.core.NoteFormatter.NoteBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class NoteFormatterAndChaptersTest {

    @Test
    fun parseBlocksAndToggleChecklistWork() {
        val md = """
            ### 📌 考试重点与高频结论
            - **Makefile 规范**：默认读取 `Makefile`
              - 命令需以 Tab 开头
            - [] 能默写四阶段流程
            - [x] 已复习动态链接
        """.trimIndent()

        val blocks = NoteFormatter.parseBlocks(md)
        assertEquals(5, blocks.size)
        assertTrue(blocks[0] is NoteBlock.Heading)
        assertEquals(0, (blocks[1] as NoteBlock.Bullet).indent)
        assertEquals(1, (blocks[2] as NoteBlock.Bullet).indent)

        val unchecked = blocks[3] as NoteBlock.Checklist
        assertEquals(false, unchecked.checked)
        assertEquals("能默写四阶段流程", unchecked.text)

        val toggled = NoteFormatter.toggleChecklistLine(md, unchecked.lineIndex)
        assertTrue(toggled.contains("- [x] 能默写四阶段流程"))
        val toggledBack = NoteFormatter.toggleChecklistLine(toggled, unchecked.lineIndex)
        assertTrue(toggledBack.contains("- [ ] 能默写四阶段流程"))
    }

    @Test
    fun parseInlineSeparatesBoldAndInlineCodeCleanly() {
        val runs = NoteFormatter.parseInline("执行 `make -f demo.mk` 并掌握 **伪目标 `.PHONY`** 机制")
        assertTrue(runs.any { it.code && it.text == "make -f demo.mk" })
        assertTrue(runs.any { it.code && it.text == ".PHONY" })
        assertTrue(runs.any { it.bold && it.text.contains("伪目标") })
    }

    @Test
    fun parseLiveChapterAndBuildMindMapAndTopicsWork() {
        val raw = """
            TITLE: Makefile 规则
            - `.PHONY` 声明避免与同名文件冲突
            - `make clean` 强制执行清理命令
        """.trimIndent()

        val chapter = CoreLogic.parseLiveChapterResponse(raw, 120, 315, listOf("a1"), id = "ch-1")
        assertNotNull(chapter)
        assertEquals("02:00-05:15", chapter!!.timeRangeLabel)
        assertEquals("Makefile 规则", chapter.title)
        assertEquals(2, chapter.bullets.size)
        assertNull(CoreLogic.parseLiveChapterResponse("   ", 0, 10))

        val session = ClassSession(
            id = "s-linux",
            courseTitle = "Linux 内核模块",
            createdAt = "",
            updatedAt = "",
            chapters = listOf(chapter),
            segments = listOf(TranscriptSegment("1", 125, "02:05", "伪目标声明"))
        )
        val tree = NoteFormatter.buildMindMap(session)
        assertEquals("Linux 内核模块", tree.title)
        assertEquals(1, tree.children.size)
        assertEquals(2, tree.children[0].children.size)

        val topics = ClassroomTopics.forSession(session)
        assertEquals("Makefile 规则", topics.first().title)
        assertTrue(topics.first().source.startsWith("即时小结"))
    }

    @Test
    fun mindMapRetainsFullTextAndTimestampsBeyondTheDisplayLimit() {
        val title = "编译器前端与抽象语法树生成过程的课堂研讨"
        val leaf = "语法分析得到的抽象语法树可以保留完整节点内容并指向录音 [03:25]"
        val session = ClassSession("s-map", title, "", "", summary = "## 语法分析\n- $leaf")
        val tree = NoteFormatter.buildMindMap(session)
        assertTrue(tree.title.endsWith("…"))
        assertEquals(title, tree.fullTitle)
        val node = tree.children.single().children.single()
        assertTrue(node.title.endsWith("…"))
        assertEquals(leaf, node.fullTitle)
    }

    @Test
    fun templatesFollowUpPromptAndWavHeaderAreConsistent() {
        for (tpl in CoreLogic.ALL_TEMPLATES) {
            val (sys, _) = CoreLogic.buildSummaryPrompt("微积分", "[00:10] 极限定义", "", template = tpl)
            assertTrue("Missing headings for template $tpl", sys.contains("### "))
        }

        val session = ClassSession(
            id = "s2",
            courseTitle = "编译原理",
            createdAt = "",
            updatedAt = "",
            chapters = listOf(LiveChapter("c1", 0, 180, "00:00-03:00", "词法分析", listOf("正则转 NFA"))),
            summary = "### 📌 考试重点与高频结论\n- NFA 确定化"
        )
        val (askSys, askUsr) = CoreLogic.buildFollowUpPrompt(session, "NFA 和 DFA 区别？", editMode = false)
        assertTrue(askSys.contains("助教"))
        assertTrue(askUsr.contains("NFA 确定化"))

        val (editSys, editUsr) = CoreLogic.buildFollowUpPrompt(session, "精简到 3 条", editMode = true)
        assertTrue(editSys.contains("重写或修订"))
        assertTrue(editUsr.contains("精简到 3 条"))

        val header = CoreLogic.buildWavHeader(dataBytes = 32000, sampleRate = 16000)
        assertEquals(44, header.size)
        assertEquals("RIFF", String(header, 0, 4, Charsets.US_ASCII))
        assertEquals(32036, ByteBuffer.wrap(header, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int)
        assertEquals(32000, ByteBuffer.wrap(header, 40, 4).order(ByteOrder.LITTLE_ENDIAN).int)
    }
    @Test fun duplicateTimeAndCaptionPreserveEachPdfPageAndSourceId() {
        val anchors = listOf(1, 2, 2).mapIndexed { i, page ->
            CoreLogic.VisualAnchor("a$i", 0, "00:00", "pdf_page", caption = "内容", pageNum = page)
        }
        val nodes = NoteFormatter.buildMindMap(ClassSession("s", "", "", "", anchors = anchors)).children
        assertEquals(anchors.map { it.id }, nodes.map { it.anchorId })
        assertTrue(nodes[0].title.contains("P.1"))
        assertTrue(nodes[1].title.contains("P.2"))
        assertTrue(nodes[1] != nodes[2])
    }
}
