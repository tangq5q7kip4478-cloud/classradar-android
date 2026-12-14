package com.classradar.app.core

import com.classradar.app.core.CoreLogic.ClassSession
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

object StudyForecastEngine {
    private val dateLabel = DateTimeFormatter.ofPattern("MM/dd", Locale.ROOT)

    data class DayForecast(
        val epochDay: Long,
        val label: String,
        val dueCount: Int,
        val urgentCount: Int,
        val avgRetentionPercent: Int
    )

    data class ForecastSummary(
        val days: List<DayForecast>,
        val knowledgeHealthScore: Int,
        val urgentTodayCount: Int
    )

    fun buildSevenDayForecast(sessions: List<ClassSession>, todayEpochDay: Long): ForecastSummary {
        val cards = sessions.flatMap { it.flashcards }
        val days = List(7) { offset ->
            val day = todayEpochDay + offset
            var retentionSum = 0.0
            var dueCount = 0
            var urgentCount = 0
            for (card in cards) {
                val retention = SpacedRepetitionEngine.estimateRetention(card, day)
                retentionSum += retention
                val next = card.nextReviewEpochDay
                val due = if (offset == 0) next == 0L || next <= day else next != 0L && next == day
                if (due) {
                    dueCount++
                    if (retention < 0.50 || (next != 0L && next < day)) urgentCount++
                }
            }
            DayForecast(
                day,
                if (offset == 0) "今天" else LocalDate.ofEpochDay(day).format(dateLabel),
                dueCount,
                urgentCount,
                if (cards.isEmpty()) 100 else (retentionSum * 100 / cards.size).roundToInt().coerceIn(0, 100)
            )
        }
        return ForecastSummary(days, days.first().avgRetentionPercent, days.first().urgentCount)
    }

    data class FocusTimerState(
        val totalSec: Int,
        val remainingSec: Int,
        val running: Boolean,
        val completed: Boolean
    )

    fun createTimer(minutes: Int): FocusTimerState {
        val seconds = minutes.coerceIn(1, 120) * 60
        return FocusTimerState(seconds, seconds, running = false, completed = false)
    }

    fun tickTimer(state: FocusTimerState, elapsedSec: Int = 1): FocusTimerState {
        if (!state.running || state.completed || elapsedSec <= 0) return state
        val remaining = (state.remainingSec - elapsedSec).coerceAtLeast(0)
        return state.copy(remainingSec = remaining, running = remaining > 0, completed = remaining == 0)
    }

    fun toggleTimer(state: FocusTimerState): FocusTimerState =
        if (state.completed) state else state.copy(running = !state.running)

    fun progressFraction(state: FocusTimerState): Float =
        (1f - state.remainingSec.toFloat() / state.totalSec.coerceAtLeast(1)).coerceIn(0f, 1f)

    fun formatTimerClock(sec: Int): String {
        val seconds = sec.coerceAtLeast(0)
        return (seconds / 60).toString().padStart(2, '0') + ":" +
            (seconds % 60).toString().padStart(2, '0')
    }
}
