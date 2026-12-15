package com.classradar.app

import com.classradar.app.core.CoreLogic.ClassSession
import com.classradar.app.core.CoreLogic.Flashcard
import com.classradar.app.core.StudyForecastEngine
import com.classradar.app.core.StudyForecastEngine.FocusTimerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class StudyForecastEngineTest {
    private val today = LocalDate.of(2026, 12, 29).toEpochDay()
    private val engine = StudyForecastEngine

    @Test
    fun sevenConsecutiveDaysAndLabelsCrossYearBoundary() {
        val days = engine.buildSevenDayForecast(emptyList(), today).days
        assertEquals((today..today + 6).toList(), days.map { it.epochDay })
        assertEquals(listOf("今天", "12/30", "12/31", "01/01", "01/02", "01/03", "01/04"), days.map { it.label })
    }

    @Test
    fun overdueUnscheduledAndDueTodayShareFirstBucket() {
        val summary = forecast(card(today - 2), card(), card(today))
        assertEquals(listOf(3, 0, 0, 0, 0, 0, 0), summary.days.map { it.dueCount })
    }

    @Test
    fun futureCardsAppearOnlyInTheirExactBucketAcrossSessions() {
        val summary = engine.buildSevenDayForecast(
            listOf(session("a", card(today + 1), card(today + 3)), session("b", card(today + 3), card(today + 6), card(today + 7))),
            today
        )
        assertEquals(listOf(0, 1, 0, 2, 0, 0, 1), summary.days.map { it.dueCount })
    }

    @Test
    fun emptyDeckKeepsFullHealthAndZeroUrgency() {
        val summary = forecast()
        assertEquals(100, summary.knowledgeHealthScore)
        assertEquals(0, summary.urgentTodayCount)
        assertTrue(summary.days.all { it.avgRetentionPercent == 100 && it.dueCount == 0 && it.urgentCount == 0 })
    }

    @Test
    fun allCardsContributeToRoundedRetentionFromEachDaysPerspective() {
        val summary = forecast(card(today + 10, last = today, interval = 10), card())
        val retention = summary.days.map { it.avgRetentionPercent }
        assertEquals(listOf(50, 45, 41, 37, 34, 30, 27), retention)
        assertEquals(retention.first(), summary.knowledgeHealthScore)
        assertTrue(retention.zipWithNext().all { (earlier, later) -> earlier > later })
    }

    @Test
    fun urgencyCountsOverdueNewAndFailedReviewsOnlyWhenDue() {
        val summary = forecast(
            card(today - 1, last = today - 2, interval = 20),
            card(today, last = today - 1, interval = 1),
            card(today, last = today - 1, interval = 10).copy(repetitions = 1),
            card(),
            card(today + 2, last = today, interval = 2),
            card(today + 2, last = today, interval = 10).copy(repetitions = 1)
        )
        assertEquals(4, summary.days[0].dueCount)
        assertEquals(3, summary.urgentTodayCount)
        assertEquals(listOf(3, 0, 1, 0, 0, 0, 0), summary.days.map { it.urgentCount })
    }

    @Test
    fun unscheduledCardWithHighRetentionIsDueButNotOverdue() {
        val summary = forecast(card().copy(mastered = true))
        assertEquals(1, summary.days.first().dueCount)
        assertEquals(0, summary.urgentTodayCount)
        assertEquals(75, summary.knowledgeHealthScore)
    }

    @Test
    fun timerStartsStoppedAndClampsDuration() {
        assertEquals(FocusTimerState(1500, 1500, running = false, completed = false), engine.createTimer(25))
        assertEquals(60, engine.createTimer(Int.MIN_VALUE).totalSec)
        assertEquals(7200, engine.createTimer(Int.MAX_VALUE).totalSec)
    }

    @Test
    fun timerPausesAndResumesWithoutLosingRemainingSeconds() {
        val initial = engine.createTimer(1)
        assertEquals(initial, engine.tickTimer(initial))
        val running = engine.toggleTimer(initial)
        assertTrue(running.running)
        val paused = engine.toggleTimer(engine.tickTimer(running, 13))
        assertFalse(paused.running)
        assertEquals(paused, engine.tickTimer(paused, 20))
        assertEquals(46, engine.tickTimer(engine.toggleTimer(paused)).remainingSec)
    }

    @Test
    fun timerCompletesAtZeroAndCannotRestartByToggling() {
        val running = engine.toggleTimer(engine.createTimer(1))
        val completed = FocusTimerState(60, 0, running = false, completed = true)
        assertEquals(completed, engine.tickTimer(running, 60))
        assertEquals(completed, engine.tickTimer(running, Int.MAX_VALUE))
        assertEquals(completed, engine.tickTimer(completed))
        assertEquals(completed, engine.toggleTimer(completed))
    }

    @Test
    fun zeroAndNegativeElapsedTimesDoNotAdvanceTimer() {
        val running = engine.toggleTimer(engine.createTimer(1))
        assertEquals(running, engine.tickTimer(running, 0))
        assertEquals(running, engine.tickTimer(running, Int.MIN_VALUE))
    }

    @Test
    fun timerProgressTracksElapsedFraction() {
        val running = engine.toggleTimer(engine.createTimer(1))
        assertEquals(0f, engine.progressFraction(running), 0f)
        assertEquals(0.25f, engine.progressFraction(engine.tickTimer(running, 15)), 0f)
        assertEquals(1f, engine.progressFraction(engine.tickTimer(running, 60)), 0f)
    }

    @Test
    fun clockPadsMinutesAndSecondsWithoutWrappingAtAnHour() {
        assertEquals("00:00", engine.formatTimerClock(-1))
        assertEquals("00:09", engine.formatTimerClock(9))
        assertEquals("01:05", engine.formatTimerClock(65))
        assertEquals("120:00", engine.formatTimerClock(7200))
    }

    private fun forecast(vararg cards: Flashcard) =
        engine.buildSevenDayForecast(listOf(session("a", *cards)), today)

    private fun session(id: String, vararg cards: Flashcard) =
        ClassSession(id, "复习", "2026-12-29", "2026-12-29", flashcards = cards.toList())

    private fun card(next: Long = 0, last: Long = 0, interval: Int = 0) =
        Flashcard("$next-$last-$interval", "问", "答", intervalDays = interval, nextReviewEpochDay = next, lastReviewedEpochDay = last)
    @Test fun realSm2SchedulesSeparatePriorityFromDueCounts() {
        val cards = listOf(0, 3, 4, 5).map {
            com.classradar.app.core.SpacedRepetitionEngine.applySm2(card(), it, today)
        }
        val days = forecast(*cards.toTypedArray()).days
        assertEquals(3, days[1].dueCount)
        assertEquals(1, days[1].urgentCount)
        assertEquals(1, days[3].dueCount)
        assertEquals(0, days[3].urgentCount)
    }
    @Test fun retainedCountdownPreservesDeadlineAndPausedMilliseconds() {
        val timer = StudyForecastEngine.FocusCountdown(15)
        timer.toggle(1000)
        timer.sync(1750)
        timer.toggle(2250)
        timer.sync(50000)
        assertEquals(898750L, timer.remainingMs)
        timer.toggle(50000)
        assertEquals(null, timer.sync(948749))
        assertEquals(15, timer.sync(950000))
        assertEquals(null, timer.sync(951000))
        assertEquals(null, timer.finish(951000))
    }

    @Test fun earlyCompletionAfterReattachmentIsRecordedOnce() {
        val timer = StudyForecastEngine.FocusCountdown()
        timer.toggle(0)
        assertEquals(2, timer.finish(61000))
        assertEquals(null, timer.sync(1600000))
        timer.reset(45)
        assertEquals(2700000L, timer.remainingMs)
        assertFalse(timer.state.completed)
    }
}
