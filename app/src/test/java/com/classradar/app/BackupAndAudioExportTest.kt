package com.classradar.app

import com.classradar.app.core.CoreLogic
import com.classradar.app.core.CoreLogic.ClassSession
import com.classradar.app.core.CoreLogic.Flashcard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupAndAudioExportTest {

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
