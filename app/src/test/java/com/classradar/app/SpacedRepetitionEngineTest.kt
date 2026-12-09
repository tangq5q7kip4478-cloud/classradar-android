package com.classradar.app

import com.classradar.app.core.CoreLogic.ClassSession
import com.classradar.app.core.CoreLogic.Flashcard
import com.classradar.app.core.CoreLogic.VisualAnchor
import com.classradar.app.core.SpacedRepetitionEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import kotlin.math.exp

class SpacedRepetitionEngineTest {

    private fun card(
        id: String = "fc-1",
        mastered: Boolean = false,
        ease: Double = 2.5,
        interval: Int = 0,
        reps: Int = 0,
        next: Long = 0L,
        last: Long = 0L
    ) = Flashcard(
        id = id,
        front = "front",
        back = "back",
        mastered = mastered,
        easeFactor = ease,
        intervalDays = interval,
        repetitions = reps,
        nextReviewEpochDay = next,
        lastReviewedEpochDay = last
    )

    @Test
    fun againResetsRepetitionAndLowersEase() {
        val result = SpacedRepetitionEngine.applySm2(
            card(ease = 2.5, interval = 12, reps = 4, mastered = true),
            SpacedRepetitionEngine.QUALITY_AGAIN,
            todayEpochDay = 100L
        )
        assertEquals(2.3, result.easeFactor, 1e-9)
        assertEquals(1, result.intervalDays)
        assertEquals(0, result.repetitions)
        assertEquals(101L, result.nextReviewEpochDay)
        assertEquals(100L, result.lastReviewedEpochDay)
        assertFalse(result.mastered)
    }

    @Test
    fun easeFactorNeverDropsBelowFloor() {
        val result = SpacedRepetitionEngine.applySm2(
            card(ease = 1.35, reps = 2),
            SpacedRepetitionEngine.QUALITY_AGAIN,
            todayEpochDay = 0L
        )
        assertEquals(1.3, result.easeFactor, 1e-9)
    }

    @Test
    fun goodQualityFollowsStandardSm2Progression() {
        val first = SpacedRepetitionEngine.applySm2(
            card(), SpacedRepetitionEngine.QUALITY_GOOD, 0L
        )
        assertEquals(1, first.repetitions)
        assertEquals(1, first.intervalDays)
        assertEquals(2.5, first.easeFactor, 1e-9)
        assertFalse(first.mastered)

        val second = SpacedRepetitionEngine.applySm2(
            first, SpacedRepetitionEngine.QUALITY_GOOD, 1L
        )
        assertEquals(2, second.repetitions)
        assertEquals(6, second.intervalDays)
        assertEquals(7L, second.nextReviewEpochDay)
        assertTrue(second.mastered)

        val third = SpacedRepetitionEngine.applySm2(
            second, SpacedRepetitionEngine.QUALITY_GOOD, 7L
        )
        assertEquals(3, third.repetitions)
        assertEquals(15, third.intervalDays)
        assertEquals(22L, third.nextReviewEpochDay)
        assertTrue(third.mastered)
    }

    @Test
    fun easyAndHardQualitiesAdjustIntervals() {
        val easy1 = SpacedRepetitionEngine.applySm2(
            card(), SpacedRepetitionEngine.QUALITY_EASY, 0L
        )
        assertEquals(3, easy1.intervalDays)

        val easy2 = SpacedRepetitionEngine.applySm2(
            easy1, SpacedRepetitionEngine.QUALITY_EASY, 3L
        )
        assertEquals(8, easy2.intervalDays)
        assertTrue(easy2.mastered)

        val hard1 = SpacedRepetitionEngine.applySm2(
            card(), SpacedRepetitionEngine.QUALITY_HARD, 0L
        )
        assertEquals(1, hard1.intervalDays)

        val hard2 = SpacedRepetitionEngine.applySm2(
            hard1, SpacedRepetitionEngine.QUALITY_HARD, 1L
        )
        assertEquals(4, hard2.intervalDays)
        assertFalse(hard2.mastered)
    }

    @Test
    fun previewLabelsDescribeUpcomingInterval() {
        val fresh = card()
        assertEquals("明天", SpacedRepetitionEngine.previewIntervalLabel(
            fresh, SpacedRepetitionEngine.QUALITY_GOOD, 0L
        ))
        assertEquals("3天后", SpacedRepetitionEngine.previewIntervalLabel(
            fresh, SpacedRepetitionEngine.QUALITY_EASY, 0L
        ))

        val reviewed = SpacedRepetitionEngine.applySm2(
            fresh, SpacedRepetitionEngine.QUALITY_GOOD, 0L
        )
        assertEquals("6天后", SpacedRepetitionEngine.previewIntervalLabel(
            reviewed, SpacedRepetitionEngine.QUALITY_GOOD, 1L
        ))
        assertEquals("15天后", SpacedRepetitionEngine.previewIntervalLabel(
            SpacedRepetitionEngine.applySm2(reviewed, SpacedRepetitionEngine.QUALITY_GOOD, 1L),
            SpacedRepetitionEngine.QUALITY_GOOD,
            7L
        ))
    }

    @Test
    fun retentionUsesEbbinghausCurveAndFallbacks() {
        assertEquals(
            0.0,
            SpacedRepetitionEngine.estimateRetention(card(mastered = false), 10L),
            1e-9
        )
        assertEquals(
            0.75,
            SpacedRepetitionEngine.estimateRetention(card(mastered = true), 10L),
            1e-9
        )

        val reviewedToday = card(interval = 6, last = 10L, mastered = true)
        assertEquals(1.0, SpacedRepetitionEngine.estimateRetention(reviewedToday, 10L), 1e-9)

        val sixDaysAgo = card(interval = 6, last = 4L, mastered = true)
        assertEquals(
            exp(-1.0),
            SpacedRepetitionEngine.estimateRetention(sixDaysAgo, 10L),
            1e-6
        )

        val longOverdue = card(interval = 1, last = 1L, mastered = true)
        assertEquals(0.05, SpacedRepetitionEngine.estimateRetention(longOverdue, 100L), 1e-9)
    }

    @Test
    fun collectDueCardsSortsByOverdueThenRetention() {
        val today = 105L
        val s1 = ClassSession(
            id = "s1",
            courseTitle = "高等数学",
            createdAt = "2026-12-09T01:00:00Z",
            updatedAt = "2026-12-09T01:00:00Z",
            flashcards = listOf(
                card(id = "a", interval = 6, last = 94L, next = 100L),
                card(id = "b")
            )
        )
        val s2 = ClassSession(
            id = "s2",
            courseTitle = "线性代数",
            createdAt = "2026-12-09T01:00:00Z",
            updatedAt = "2026-12-09T01:00:00Z",
            flashcards = listOf(
                card(id = "c", interval = 6, last = 97L, next = 103L),
                card(id = "d", next = 200L)
            )
        )

        val due = SpacedRepetitionEngine.collectDueCards(listOf(s1, s2), today)
        assertEquals(listOf("a", "c", "b"), due.map { it.card.id })
        assertEquals(5, due[0].overdueDays)
        assertEquals(2, due[1].overdueDays)
        assertEquals(0, due[2].overdueDays)
    }

    @Test
    fun parseSessionEpochDayHandlesPrefixAndGarbage() {
        val expected = LocalDate.of(2026, 12, 9).toEpochDay()
        assertEquals(expected, SpacedRepetitionEngine.parseSessionEpochDay("2026-12-09T14:30:00Z"))
        assertEquals(expected, SpacedRepetitionEngine.parseSessionEpochDay("2026-12-09"))
        assertNull(SpacedRepetitionEngine.parseSessionEpochDay("not-a-date"))
        assertNull(SpacedRepetitionEngine.parseSessionEpochDay("2026/12/09"))
        assertNull(SpacedRepetitionEngine.parseSessionEpochDay(""))
    }

    @Test
    fun normalizeCourseGroupNameStripsTimestampSuffix() {
        assertEquals(
            "高等数学",
            SpacedRepetitionEngine.normalizeCourseGroupName("高等数学 · 12/09 14:30")
        )
        assertEquals(
            "线性代数",
            SpacedRepetitionEngine.normalizeCourseGroupName("线性代数 · 12/09")
        )
        assertEquals(
            "大学物理",
            SpacedRepetitionEngine.normalizeCourseGroupName("大学物理")
        )
        assertEquals("未分类课程", SpacedRepetitionEngine.normalizeCourseGroupName(""))
        assertEquals("未分类课程", SpacedRepetitionEngine.normalizeCourseGroupName("   "))
    }

    @Test
    fun growthSnapshotAggregatesDaysStreakAndCourses() {
        val today = LocalDate.of(2026, 12, 9).toEpochDay()
        val yesterday = today - 1

        val todaySession = ClassSession(
            id = "s-today",
            courseTitle = "高等数学 · 12/09 14:30",
            createdAt = "2026-12-09T14:30:00Z",
            updatedAt = "2026-12-09T14:30:00Z",
            audioDurationSec = 1800,
            anchors = listOf(
                VisualAnchor("a1", 60, "01:00", "confused_mark"),
                VisualAnchor("a2", 90, "01:30", "screen_ppt")
            ),
            flashcards = listOf(
                card(id = "due"),
                card(id = "later", mastered = true, interval = 10, last = today, next = today + 10)
            )
        )
        val yesterdaySession = ClassSession(
            id = "s-yesterday",
            courseTitle = "高等数学 · 12/08 10:00",
            createdAt = "2026-12-08T10:00:00Z",
            updatedAt = "2026-12-08T10:00:00Z",
            audioDurationSec = 600
        )

        val snapshot = SpacedRepetitionEngine.buildGrowthSnapshot(
            sessions = listOf(todaySession, yesterdaySession),
            dailyReviewCounts = mapOf(yesterday to 2),
            todayEpochDay = today,
            days = 84
        )

        assertEquals(84, snapshot.cells.size)
        assertEquals(today, snapshot.cells.last().epochDay)
        assertEquals(2, snapshot.streakDays)
        assertEquals(40, snapshot.weekMinutes)
        assertEquals(1, snapshot.totalDueCards)

        val todayCell = snapshot.cells.last()
        assertEquals(30, todayCell.studyMinutes)
        assertEquals(1, todayCell.sessionCount)
        assertTrue(todayCell.level > 0)

        val yesterdayCell = snapshot.cells[snapshot.cells.size - 2]
        assertEquals(10, yesterdayCell.studyMinutes)
        assertEquals(2, yesterdayCell.reviewCount)

        assertEquals(1, snapshot.courseRows.size)
        val row = snapshot.courseRows.first()
        assertEquals("高等数学", row.courseName)
        assertEquals(2, row.sessionCount)
        assertEquals(40, row.totalMinutes)
        assertEquals(1, row.confusedCount)
        assertEquals(2, row.totalCards)
        assertEquals(1, row.dueCards)
        assertEquals(50, row.avgRetentionPercent)
    }

    @Test
    fun streakFallsBackToYesterdayBeforeAnyActivityToday() {
        val today = LocalDate.of(2026, 12, 9).toEpochDay()
        val yesterdaySession = ClassSession(
            id = "s-yesterday",
            courseTitle = "线性代数",
            createdAt = "2026-12-08T08:00:00Z",
            updatedAt = "2026-12-08T08:00:00Z",
            audioDurationSec = 1200
        )

        val snapshot = SpacedRepetitionEngine.buildGrowthSnapshot(
            sessions = listOf(yesterdaySession),
            dailyReviewCounts = emptyMap(),
            todayEpochDay = today,
            days = 7
        )

        assertEquals(7, snapshot.cells.size)
        assertEquals(0, snapshot.cells.last().level)
        assertEquals(1, snapshot.streakDays)
        assertEquals(20, snapshot.weekMinutes)
        assertNotNull(snapshot.courseRows.firstOrNull())
    }
}
