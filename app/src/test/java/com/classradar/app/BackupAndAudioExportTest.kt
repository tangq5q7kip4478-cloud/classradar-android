package com.classradar.app

import com.classradar.app.core.CoreLogic
import com.classradar.app.core.CoreLogic.ClassSession
import com.classradar.app.core.CoreLogic.Flashcard
import com.classradar.app.core.CoreLogic.VisualAnchor
import com.classradar.app.core.PdfSlideSyncEngine
import com.classradar.app.data.PdfFiles
import com.classradar.app.data.SessionJson
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream
import java.io.OutputStream

class BackupAndAudioExportTest {

    @get:Rule val files = TemporaryFolder()

    private val pdf = ClassSession(
        "s", "微积分", "01", "02", pdfPath = "/files/pdfs/lecture.pdf",
        pdfTitle = "导数.pdf", pdfPageCount = 12,
        anchors = listOf(VisualAnchor("p", 65, "01:05", "pdf_page", pageNum = 7))
    )

    @Test
    fun importAcceptsExactlyFortyMiBAndRejectsOneExtraByteWithoutTrustingMetadata() {
        fun stream(size: Long) = object : InputStream() {
            var remaining = size
            override fun read() = error("Expected buffered reads")
            override fun read(buffer: ByteArray, offset: Int, len: Int): Int {
                if (remaining == 0L) return -1
                val size = minOf(remaining, len.toLong()).toInt()
                remaining -= size
                return size
            }
        }
        val bytes = 40L * 1024 * 1024
        var written = 0L
        val sink = object : OutputStream() {
            override fun write(value: Int) = error("Expected buffered writes")
            override fun write(buffer: ByteArray, offset: Int, len: Int) { written += len }
        }
        PdfFiles.copyLimited(stream(bytes), sink) {}
        assertEquals(bytes, written)
        written = 0L
        assertThrows(PdfFiles.TooLarge::class.java) { PdfFiles.copyLimited(stream(bytes + 1), sink) {} }
        assertTrue(written <= bytes)
    }

    @Test
    fun localPdfResolutionRejectsDirectorySiblingAndParentTraversal() {
        val root = files.newFolder("pdfs")
        val file = File(root, "lecture.pdf").apply { writeText("demo") }
        val sibling = File(files.newFolder("pdfs-copy"), file.name).apply { writeText("other") }
        assertEquals(file.canonicalFile, PdfFiles.resolve(root, file.absolutePath))
        assertNull(PdfFiles.resolve(root, root.absolutePath))
        assertNull(PdfFiles.resolve(root, sibling.absolutePath))
        assertNull(PdfFiles.resolve(root, File(root, "../pdfs-copy/lecture.pdf").path))
        assertNull(PdfFiles.resolve(root, File(root, "missing.pdf").path))
    }

    @Test
    fun replacingDifferentFilesWithSameNameKeepsOldSnapshotsOutOfNewCoverage() {
        val old = files.newFile("a.pdf").apply { writeBytes(ByteArray(65537)) }
        val next = files.newFile("b.pdf").apply { writeBytes(old.readBytes()) }
        fun replace() = PdfSlideSyncEngine.attachDocument(
            pdf, next.path, pdf.pdfTitle, pdf.pdfPageCount, PdfFiles.sameContent(old, next)
        )
        assertEquals(pdf.anchors, replace().anchors)
        next.writeBytes(ByteArray(65537).apply { this[lastIndex] = 1 })
        val replaced = replace()
        assertEquals(pdf.anchors.single().copy(kind = "pdf_snapshot"), replaced.anchors.single())
        assertEquals(0, PdfSlideSyncEngine.summarizeCoverage(12, replaced.anchors).totalMarks)
    }

    @Test
    fun pdfMetadataAndMarksRoundTripThroughRepositoryJson() {
        val serialized = SessionJson.sessionToJson(pdf).toString()
        assertEquals(pdf, SessionJson.sessionFromJson(JSONObject(serialized)))
        val legacy = SessionJson.sessionFromJson(JSONObject("""{"id":"s","anchors":[{"kind":"screen_ppt"}]}"""))
        assertEquals("", legacy.pdfPath)
        assertEquals("", legacy.pdfTitle)
        assertEquals(0, legacy.pdfPageCount)
        assertEquals(0, legacy.anchors.single().pageNum)
    }

    @Test
    fun mergingOlderSchemasRetainsPdfAndNewerNotesWithoutMixingDifferentFiles() {
        val legacy = ClassSession("s", "微积分", "01", "03", summary = "新内容")
        fun merged(a: ClassSession, b: ClassSession) =
            CoreLogic.mergeSessions(listOf(a), listOf(b)).merged.single()
        val expected = pdf.copy(updatedAt = "03", summary = "新内容")
        assertEquals(expected, merged(pdf, legacy))
        assertEquals(expected, merged(legacy, pdf))
        assertEquals(expected, merged(pdf, legacy.copy(anchors = listOf(pdf.anchors.single().copy(pageNum = 0)))))
        val replacement = legacy.copy(pdfPath = "other.pdf", pdfTitle = "第二讲", pdfPageCount = 4)
        assertEquals(replacement, merged(pdf, replacement))
        assertEquals(pdf, merged(pdf.copy(anchors = emptyList(), updatedAt = "01"), pdf))
    }

    @Test
    fun markdownAndSummaryKeepCoursewareContextAndPageReferences() {
        val markdown = CoreLogic.exportSessionMarkdown(pdf)
        val prompt = CoreLogic.buildSummaryPrompt(
            pdf.courseTitle, "", "", pdf.anchors, pdfTitle = pdf.pdfTitle,
            pdfPageCount = pdf.pdfPageCount, pdfPath = pdf.pdfPath
        ).second
        for (text in listOf(markdown, prompt)) {
            assertTrue(text.contains("导数.pdf"))
            assertTrue(text.contains("12 页"))
            assertTrue(text.contains("[01:05] 📄 PDF 课件 P.7"))
        }
        assertTrue(markdown.contains(pdf.pdfPath))
        assertFalse(prompt.contains(pdf.pdfPath))
    }

    @Test
    fun buildSafeAudioFileNameSanitizesIllegalCharsAndFallback() {
        val name = CoreLogic.buildSafeAudioFileName("今日课堂 · 12/09 11:07 / Linux*", "cls-1796785717960")
        assertTrue(name.startsWith("ClassRadar_"))
        assertTrue(name.endsWith(".wav"))
        assertFalse(name.contains('/'))
        assertFalse(name.contains(':'))
        assertFalse(name.contains('*'))

        val fallback = CoreLogic.buildSafeAudioFileName("   ///   ", "id-99")
        assertEquals("ClassRadar_课堂录音_id99.wav", fallback)
    }

    @Test
    fun mergeSessionsPreservesLocalNewerAndMergesIncomingWithoutDataLoss() {
        val localOld = ClassSession(
            id = "s1",
            courseTitle = "操作系统",
            createdAt = "2026-12-08T01:00:00Z",
            updatedAt = "2026-12-08T02:00:00Z",
            summary = "旧总结"
        )
        val localNewer = ClassSession(
            id = "s2",
            courseTitle = "计算机网络",
            createdAt = "2026-12-08T03:00:00Z",
            updatedAt = "2026-12-09T09:00:00Z",
            summary = "本地最新总结"
        )
        val incomingNewerForS1 = localOld.copy(
            updatedAt = "2026-12-09T08:00:00Z",
            summary = "更新后的总结"
        )
        val incomingOlderForS2 = localNewer.copy(
            updatedAt = "2026-12-08T04:00:00Z",
            summary = "过期版本"
        )
        val incomingBrandNew = ClassSession(
            id = "s3",
            courseTitle = "概率论",
            createdAt = "2026-12-09T10:00:00Z",
            updatedAt = "2026-12-09T10:00:00Z",
            summary = "新导入课堂"
        )

        val result = CoreLogic.mergeSessions(
            existing = listOf(localOld, localNewer),
            incoming = listOf(incomingNewerForS1, incomingOlderForS2, incomingBrandNew)
        )

        assertEquals(1, result.added)
        assertEquals(1, result.updated)
        assertEquals(3, result.merged.size)
        assertEquals(listOf("s3", "s2", "s1"), result.merged.map { it.id })
        assertEquals("本地最新总结", result.merged.first { it.id == "s2" }.summary)
        assertEquals("更新后的总结", result.merged.first { it.id == "s1" }.summary)
    }

    @Test
    fun mergeDailyReviewCountsTakesMaxAndSkipsNonPositive() {
        val existing = mapOf(
            100L to 3,
            101L to 0,
            102L to -2,
            103L to 5,
            105L to -1
        )
        val incoming = mapOf(
            100L to 1,
            101L to 4,
            102L to 2,
            104L to 7,
            105L to 0
        )

        val merged = CoreLogic.mergeDailyReviewCounts(existing, incoming)

        assertEquals(3, merged[100L])
        assertEquals(4, merged[101L])
        assertEquals(2, merged[102L])
        assertEquals(5, merged[103L])
        assertEquals(7, merged[104L])
        assertFalse(merged.containsKey(105L))
        assertTrue(merged.values.all { it > 0 })
    }

    @Test
    fun mergeSessionsUpdatesFlashcardProgressWhenUpdatedAtAdvances() {
        val oldCard = Flashcard(
            id = "fc-1",
            front = "什么是时间复杂度",
            back = "衡量算法运行时间随输入规模增长的渐进上界",
            easeFactor = 2.5,
            intervalDays = 1,
            repetitions = 1,
            nextReviewEpochDay = 100L,
            lastReviewedEpochDay = 99L
        )
        val local = ClassSession(
            id = "s1",
            courseTitle = "算法导论",
            createdAt = "2026-12-09T01:00:00Z",
            updatedAt = "2026-12-09T01:00:00Z",
            flashcards = listOf(oldCard)
        )
        val reviewedCard = oldCard.copy(
            easeFactor = 2.7,
            intervalDays = 6,
            repetitions = 2,
            nextReviewEpochDay = 106L,
            lastReviewedEpochDay = 100L
        )
        val incoming = local.copy(
            updatedAt = "2026-12-09T02:00:00Z",
            flashcards = listOf(reviewedCard)
        )

        val result = CoreLogic.mergeSessions(existing = listOf(local), incoming = listOf(incoming))

        assertEquals(1, result.updated)
        assertEquals(0, result.added)
        val mergedCard = result.merged.first { it.id == "s1" }.flashcards.first { it.id == "fc-1" }
        assertEquals(6, mergedCard.intervalDays)
        assertEquals(2, mergedCard.repetitions)
        assertEquals(2.7, mergedCard.easeFactor, 1e-9)
        assertEquals(106L, mergedCard.nextReviewEpochDay)
    }
}
