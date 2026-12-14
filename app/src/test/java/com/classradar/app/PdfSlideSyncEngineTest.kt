package com.classradar.app

import com.classradar.app.core.CoreLogic
import com.classradar.app.core.CoreLogic.VisualAnchor
import com.classradar.app.core.PdfCoverageSummary
import com.classradar.app.core.PdfSlideSyncEngine.buildPageTimelineIndex
import com.classradar.app.core.PdfSlideSyncEngine.buildSafePdfFileName
import com.classradar.app.core.PdfSlideSyncEngine.findActivePageForTime
import com.classradar.app.core.PdfSlideSyncEngine.shouldAutoAnchor
import com.classradar.app.core.PdfSlideSyncEngine.summarizeCoverage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfSlideSyncEngineTest {
    private fun mark(page: Int, sec: Int, kind: String = "pdf_page") =
        VisualAnchor("$kind-$page-$sec", sec, CoreLogic.formatClock(sec), kind, pageNum = page)

    @Test
    fun firstAndLastPagesAreValidFromTimeZero() {
        assertTrue(shouldAutoAnchor(1, 2, 0, emptyList()))
        assertTrue(shouldAutoAnchor(2, 2, 0, emptyList()))
        for (page in listOf(-1, 0, 3)) assertFalse(shouldAutoAnchor(page, 2, 0, emptyList()))
        for (count in listOf(-1, 0)) assertFalse(shouldAutoAnchor(1, count, 0, emptyList()))
        assertFalse(shouldAutoAnchor(1, 2, -1, emptyList()))
    }

    @Test
    fun rejectsQuickRepeatAndQuickReturnEvenWithOtherEventsInBetween() {
        val marks = listOf(mark(2, 30), mark(1, 2), mark(1, 20), mark(3, 31, "screen_ppt"))
        assertFalse(shouldAutoAnchor(2, 3, 30, marks))
        assertFalse(shouldAutoAnchor(2, 3, 54, marks))
        assertFalse(shouldAutoAnchor(1, 3, 44, marks))
        assertTrue(shouldAutoAnchor(1, 3, 45, marks))
        assertTrue(shouldAutoAnchor(3, 3, 31, marks))
    }

    @Test
    fun repeatGapIsSymmetricAndConfigurable() {
        val marks = listOf(mark(1, 60))
        assertFalse(shouldAutoAnchor(1, 2, 36, marks))
        assertTrue(shouldAutoAnchor(1, 2, 35, marks))
        assertFalse(shouldAutoAnchor(1, 2, 62, marks, 3))
        assertTrue(shouldAutoAnchor(1, 2, 63, marks, 3))
        assertTrue(shouldAutoAnchor(1, 2, 60, marks, 0))
    }

    private val mixed = listOf(mark(2, 70), mark(0, 69), mark(1, 25), mark(2, 5), mark(3, 40, "camera_photo"))

    @Test
    fun indexGroupsOnlyPositivePdfPagesAndOrdersAllVisits() {
        assertTrue(buildPageTimelineIndex(emptyList()).isEmpty())
        val index = buildPageTimelineIndex(mixed)
        assertEquals(setOf(1, 2), index.keys)
        assertEquals(listOf(mark(2, 5), mark(2, 70)), index[2])
        assertEquals(listOf(mark(1, 25)), index[1])
    }

    @Test
    fun playbackLooksBackInclusivelyAndHandlesRevisits() {
        assertNull(findActivePageForTime(emptyList(), 100))
        assertNull(findActivePageForTime(mixed, 4))
        assertEquals(2, findActivePageForTime(mixed, 5))
        assertEquals(1, findActivePageForTime(mixed, 69))
        assertEquals(2, findActivePageForTime(mixed, 100))
    }

    @Test
    fun coverageCountsEachPageOnceAndIgnoresOutOfRangeMarks() {
        assertEquals(PdfCoverageSummary(0, 0, 0, 0), summarizeCoverage(-1, mixed))
        assertEquals(PdfCoverageSummary(0, 0, 0, 0), summarizeCoverage(0, mixed))
        assertEquals(PdfCoverageSummary(0, 5, 0, 0), summarizeCoverage(5, emptyList()))
        assertEquals(PdfCoverageSummary(2, 3, 3, 67), summarizeCoverage(3, mixed + mark(4, 12)))
        assertEquals(PdfCoverageSummary(1, 1, 1, 100), summarizeCoverage(1, mixed))
    }

    @Test
    fun filenameHasOneSuffixAndNoPathComponentsOrControlCharacters() {
        val name = buildSafePdfFileName("../例题\\试卷:*?\"<>|\n.PDF.pdf", "bad/../id-1")
        assertFalse(name.contains(".."))
        assertFalse(name.any { it in "/\\:*?\"<>|" || it.isISOControl() })
        assertTrue(name.contains("例题"))
        assertTrue(name.endsWith("_badid1.pdf"))
        assertEquals(1, Regex("(?i)\\.pdf").findAll(name).count())
        assertEquals("ClassRadar_课堂课件_000000.pdf", buildSafePdfFileName(" ///.pdf ", ".."))
        assertTrue(buildSafePdfFileName("课".repeat(500), "s").toByteArray().size < 255)
    }

    @Test
    fun pdfLabelIncludesPageOnlyWhenPresent() {
        assertEquals("📄 PDF 课件", CoreLogic.anchorKindLabel("pdf_page"))
        assertEquals("📄 PDF 课件 P.8", CoreLogic.anchorLabel(mark(8, 100)))
        assertEquals("🖥️ 屏幕PPT", CoreLogic.anchorLabel(mark(0, 100, "screen_ppt")))
    }
}
