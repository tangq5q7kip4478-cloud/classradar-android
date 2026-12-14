package com.classradar.app.core

import com.classradar.app.core.CoreLogic.ClassSession
import com.classradar.app.core.CoreLogic.VisualAnchor
import kotlin.math.abs
import kotlin.math.roundToInt

data class PdfCoverageSummary(
    val anchoredPages: Int,
    val totalPages: Int,
    val totalMarks: Int,
    val coveragePercent: Int
)

object PdfSlideSyncEngine {
    // Keep the previous snapshots playable without associating them with an unrelated document.
    fun attachDocument(
        session: ClassSession, path: String, title: String, count: Int, sameDocument: Boolean
    ): ClassSession {
        val replacing = session.pdfPath.isNotBlank() && !sameDocument
        return session.copy(
            pdfPath = path, pdfTitle = title, pdfPageCount = count,
            anchors = if (!replacing) session.anchors else session.anchors.map {
                if (it.kind == "pdf_page") it.copy(kind = "pdf_snapshot") else it
            }
        )
    }

    fun shouldAutoAnchor(
        pageNum: Int,
        totalPages: Int,
        timeSec: Int,
        existingAnchors: List<VisualAnchor>,
        minRepeatGapSec: Int = 25
    ): Boolean {
        if (timeSec < 0 || pageNum !in 1..totalPages) return false
        // Includes the latest page and quick returns, even for unsorted/imported marks.
        return existingAnchors.none {
            it.kind == "pdf_page" && it.pageNum == pageNum &&
                abs(it.timeSec.toLong() - timeSec) < minRepeatGapSec
        }
    }

    fun buildPageTimelineIndex(anchors: List<VisualAnchor>): Map<Int, List<VisualAnchor>> =
        anchors.filter { it.kind == "pdf_page" && it.pageNum > 0 }
            .groupBy { it.pageNum }
            .mapValues { (_, marks) -> marks.sortedBy { it.timeSec } }

    fun findActivePageForTime(anchors: List<VisualAnchor>, timeSec: Int): Int? =
        anchors.asSequence()
            .filter { it.kind == "pdf_page" && it.pageNum > 0 && it.timeSec <= timeSec }
            .maxByOrNull { it.timeSec }?.pageNum

    fun summarizeCoverage(totalPages: Int, anchors: List<VisualAnchor>): PdfCoverageSummary {
        if (totalPages <= 0) return PdfCoverageSummary(0, 0, 0, 0)
        val marks = anchors.filter { it.kind == "pdf_page" && it.pageNum in 1..totalPages }
        val pages = marks.mapTo(mutableSetOf()) { it.pageNum }.size
        return PdfCoverageSummary(pages, totalPages, marks.size, (pages * 100.0 / totalPages).roundToInt())
    }

    fun buildSafePdfFileName(displayName: String, sessionId: String): String {
        val title = displayName.trim().replace(Regex("(?i)(\\.pdf)+$"), "")
            .replace(Regex("""[\\/:*?"<>|\p{Cc}\s]+|\.{2,}"""), "_")
            .trim('_', '.').take(48).ifBlank { "课堂课件" }
        val suffix = sessionId.replace(Regex("[^a-zA-Z0-9]"), "").takeLast(12).ifBlank { "000000" }
        return "ClassRadar_${title}_$suffix.pdf"
    }
}
