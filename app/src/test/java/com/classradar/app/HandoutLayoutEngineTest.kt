package com.classradar.app

import com.classradar.app.core.CoreLogic.ClassSession
import com.classradar.app.core.CoreLogic.Flashcard
import com.classradar.app.core.CoreLogic.LiveChapter
import com.classradar.app.core.CoreLogic.VisualAnchor
import com.classradar.app.core.HandoutLayoutEngine
import com.classradar.app.core.HandoutLayoutEngine.BlockKind
import com.classradar.app.core.HandoutLayoutEngine.HandoutPage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HandoutLayoutEngineTest {
    private val empty = ClassSession("lesson", "", "", "")

    @Test
    fun emptySessionStillProducesOnePage() {
        val page = HandoutLayoutEngine.paginate(empty).single()
        assertEquals(1, page.pageNumber)
        assertEquals(1, page.totalPages)
        assertEquals("本节课堂", page.blocks.first().lines.single())
    }

    @Test
    fun blankLinesAreIgnored() {
        assertEquals(emptyList<String>(), HandoutLayoutEngine.wrapText(" \n\t\r\n"))
        assertEquals(listOf("甲", "beta"), HandoutLayoutEngine.wrapText("甲\r\n\nbeta"))
    }

    @Test
    fun mixedTextWrapsAtWeightedBoundary() {
        assertEquals(listOf("AB中文", "CD"), HandoutLayoutEngine.wrapText("AB中文CD", 6))
        assertEquals(listOf("hello", "world"), HandoutLayoutEngine.wrapText("hello world", 8))
        assertEquals(listOf("abcd", "efgh"), HandoutLayoutEngine.wrapText("abcdefgh", 4))
    }

    @Test
    fun tinyWidthsAlwaysAdvanceWithoutSplittingCodePoints() {
        val expected = listOf("A", "😀", "中", "B")
        for (width in listOf(Int.MIN_VALUE, -3, 0, 1)) {
            assertEquals(expected, HandoutLayoutEngine.wrapText("A😀中 B", width))
        }
    }

    @Test
    fun extremePositiveLimitsDoNotOverflow() {
        assertEquals(listOf("中😀"), HandoutLayoutEngine.wrapText("中😀", Int.MAX_VALUE))
        assertEquals(1, HandoutLayoutEngine.paginate(empty, Int.MAX_VALUE, Int.MAX_VALUE).size)
    }

    @Test
    fun nonPositivePageBudgetIsClampedAndContentSurvives() {
        val session = empty.copy(summary = "ABCD", anchors = listOf(anchor()))
        for (budget in listOf(-4, 0, 1)) {
            val pages = HandoutLayoutEngine.paginate(session, budget, 1)
            assertTrue(pages.all { it.blocks.sumOf { block -> block.lineCost } == 1 })
            val blocks = pages.flatMap { it.blocks }
            assertTrue(blocks.flatMap { it.lines }.joinToString("").contains("ABCD"))
            assertEquals(1, blocks.count { it.imagePath == "/captures/slide.jpg" })
        }
    }

    @Test
    fun longSingleParagraphSpansPagesWithoutLosingText() {
        val summary = "课堂ABCD".repeat(250)
        val pages = HandoutLayoutEngine.paginate(empty.copy(summary = summary))
        assertTrue(pages.size > 1)
        assertEquals(summary, pages.flatMap { it.blocks }.drop(3).flatMap { it.lines }.joinToString(""))
        assertTrue(pages.all { it.blocks.sumOf { block -> block.lineCost } <= 42 })
    }

    @Test
    fun metadataAndSummaryStylesArePreserved() {
        val session = empty.copy(
            courseTitle = "编译原理", createdAt = "2026-12-15T10:20:00Z", audioDurationSec = 125,
            pdfTitle = "语法分析", pdfPageCount = 12, summary = "## 概念\n**语法树**\n- `AST`\n- [x] 复习"
        )
        val blocks = HandoutLayoutEngine.paginate(session).single().blocks
        assertEquals("编译原理", blocks.first().lines.single())
        assertTrue(blocks[1].lines.single().contains("2026-12-15 · 时长：02:05"))
        assertEquals("PDF 课件：语法分析 · 12 页", blocks[2].lines.single())
        assertEquals(listOf(BlockKind.SECTION, BlockKind.HEADING, BlockKind.PARAGRAPH, BlockKind.BULLET, BlockKind.BULLET),
            blocks.drop(3).map { it.kind })
        assertEquals(listOf("AI 纪要", "概念", "语法树", "• AST", "☑ 复习"), blocks.drop(3).flatMap { it.lines })
    }

    @Test
    fun chaptersFlashcardsAndAnchorDetailsAreCollectedInOrder() {
        val session = empty.copy(
            chapters = listOf(LiveChapter("ch", 3, 95, "00:03-01:35", "语法分析", listOf("**语法树**"))),
            flashcards = listOf(Flashcard("f", "什么是 AST？", "抽象语法树")),
            anchors = listOf(anchor())
        )
        val blocks = HandoutLayoutEngine.paginate(session).single().blocks
        assertEquals(listOf("课中即时小结", "复习闪卡", "音频 / 图像 / PPT 锚点"),
            blocks.filter { it.kind == BlockKind.SECTION }.flatMap { it.lines })
        assertTrue(blocks.flatMap { it.lines }.containsAll(listOf("[00:03-01:35] 语法分析", "• 语法树")))
        assertEquals(listOf("1. 问：什么是 AST？", "答：抽象语法树"), blocks.single { it.kind == BlockKind.CARD }.lines)
        val entry = blocks.single { it.kind == BlockKind.ANCHOR }
        assertEquals("/captures/slide.jpg", entry.imagePath)
        assertEquals("01:02", entry.timeLabel)
        assertTrue(entry.lines.first().contains("第 4 页"))
        assertEquals(listOf("语法示例", "关联字幕：自顶向下"), entry.lines.drop(1))
        assertTrue(entry.lineCost > entry.lines.size)
    }

    @Test
    fun longAnchorOnlyEmbedsImageOnFirstFragment() {
        val pages = HandoutLayoutEngine.paginate(empty.copy(anchors = listOf(anchor().copy(caption = "示例".repeat(100)))), 8, 20)
        val blocks = pages.flatMap { it.blocks }.filter { it.kind == BlockKind.ANCHOR }
        assertTrue(blocks.size > 1)
        assertEquals("/captures/slide.jpg", blocks.first().imagePath)
        assertTrue(blocks.drop(1).all { it.imagePath.isEmpty() })
        assertTrue(blocks.all { it.timeLabel == "01:02" })
        assertTrue(pages.all { it.blocks.sumOf { block -> block.lineCost } <= 8 })
    }

    @Test
    fun sectionIsKeptWithItsContentWhenBothFitOnOnePage() {
        val pages = HandoutLayoutEngine.paginate(empty.copy(summary = "核心内容"), maxLinesPerPage = 3)
        assertFalse(pages.first().blocks.any { it.kind == BlockKind.SECTION })
        assertEquals(listOf("AI 纪要", "核心内容"), pages.last().blocks.flatMap { it.lines })
    }

    @Test
    fun pageNumbersAndTotalsAreContinuousAndDeterministic() {
        val session = empty.copy(summary = (1..30).joinToString("\n") { "- 内容 $it" })
        val pages = HandoutLayoutEngine.paginate(session, 5)
        assertEquals(pages, HandoutLayoutEngine.paginate(session, 5))
        assertEquals((1..pages.size).toList(), pages.map(HandoutPage::pageNumber))
        assertTrue(pages.all { it.totalPages == pages.size && it.blocks.isNotEmpty() })
    }

    private fun anchor() = VisualAnchor("anchor", 62, "01:02", "pdf_page", "/captures/slide.jpg", "语法示例", "自顶向下", 4)
    @Test fun notesAndTranscriptRequireIndependentConsentAndSupplyMissingBody() {
        val session = empty.copy(
            extraNotes = "私有笔记",
            segments = listOf(com.classradar.app.core.CoreLogic.TranscriptSegment("s", 10, "00:10", "字幕内容"))
        )
        for (notes in listOf(true, false)) for (transcript in listOf(true, false)) {
            val extras = HandoutLayoutEngine.Extras(notes, transcript)
            assertEquals(notes || transcript, HandoutLayoutEngine.hasBody(session, extras))
            val lines = HandoutLayoutEngine.paginate(session, extras = extras).flatMap { it.blocks }.flatMap { it.lines }
            assertEquals(notes, "私有笔记" in lines)
            assertEquals(transcript, "[00:10] 字幕内容" in lines)
        }
        assertFalse(HandoutLayoutEngine.hasBody(empty.copy(summary = "---")))
        assertTrue(HandoutLayoutEngine.hasBody(empty.copy(summary = "纪要")))
    }
}
