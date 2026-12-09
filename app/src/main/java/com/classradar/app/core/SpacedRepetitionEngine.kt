package com.classradar.app.core

import com.classradar.app.core.CoreLogic.ClassSession
import com.classradar.app.core.CoreLogic.Flashcard
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.exp
import kotlin.math.round

/**
 * 纯离线多天遗忘曲线与 SM-2 记忆调度引擎。
 * 不依赖任何 android.* 类型，可直接在 JVM 单元测试中运行。
 */
object SpacedRepetitionEngine {

    const val QUALITY_AGAIN = 0
    const val QUALITY_HARD = 3
    const val QUALITY_GOOD = 4
    const val QUALITY_EASY = 5

    private const val MIN_EASE_FACTOR = 1.3
    private const val MIN_RETENTION = 0.05
    private const val MAX_RETENTION = 1.0
    private const val MASTERED_RETENTION = 0.75

    private val DATE_LABEL_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("MM/dd")

    data class DueCardItem(
        val sessionId: String,
        val courseTitle: String,
        val card: Flashcard,
        val retention: Double,
        val overdueDays: Int
    )

    data class DailyStudyCell(
        val epochDay: Long,
        val dateLabel: String,
        val studyMinutes: Int,
        val sessionCount: Int,
        val reviewCount: Int,
        val level: Int,
        val courseTitles: List<String> = emptyList()
    )

    data class CourseMasteryRow(
        val courseName: String,
        val sessionCount: Int,
        val totalMinutes: Int,
        val confusedCount: Int,
        val totalCards: Int,
        val dueCards: Int,
        val avgRetentionPercent: Int
    )

    data class StudyGrowthSnapshot(
        val streakDays: Int,
        val weekMinutes: Int,
        val totalDueCards: Int,
        val cells: List<DailyStudyCell>,
        val courseRows: List<CourseMasteryRow>
    )

    /**
     * 标准 SM-2 调度：根据本次自评质量计算下一次复习时间与难度因子。
     */
    fun applySm2(card: Flashcard, quality: Int, todayEpochDay: Long): Flashcard {
        val q = quality.coerceIn(0, 5)

        if (q < 3) {
            return card.copy(
                easeFactor = (card.easeFactor - 0.2).coerceAtLeast(MIN_EASE_FACTOR),
                intervalDays = 1,
                repetitions = 0,
                nextReviewEpochDay = todayEpochDay + 1,
                lastReviewedEpochDay = todayEpochDay,
                mastered = false
            )
        }

        val newEf = (
            card.easeFactor + (0.1 - (5 - q) * (0.08 + (5 - q) * 0.02))
            ).coerceAtLeast(MIN_EASE_FACTOR)
        val newReps = card.repetitions + 1

        val newInterval = when {
            newReps == 1 -> if (q == QUALITY_EASY) 3 else 1
            newReps == 2 -> when (q) {
                QUALITY_EASY -> 8
                QUALITY_HARD -> 4
                else -> 6
            }
            else -> {
                val base = round(card.intervalDays.coerceAtLeast(1) * newEf).toInt()
                val adjusted = when (q) {
                    QUALITY_HARD -> (base * 0.85).toInt()
                    QUALITY_EASY -> (base * 1.25).toInt()
                    else -> base
                }
                adjusted.coerceAtLeast(1)
            }
        }

        return card.copy(
            easeFactor = newEf,
            intervalDays = newInterval,
            repetitions = newReps,
            nextReviewEpochDay = todayEpochDay + newInterval,
            lastReviewedEpochDay = todayEpochDay,
            mastered = newReps >= 2 && newInterval >= 6
        )
    }

    /**
     * 预览某个自评质量对应的复习间隔文案，例如「明天」「3天后」。
     */
    fun previewIntervalLabel(card: Flashcard, quality: Int, todayEpochDay: Long): String {
        val next = applySm2(card, quality, todayEpochDay)
        val days = (next.nextReviewEpochDay - todayEpochDay).toInt().coerceAtLeast(0)
        return when (days) {
            0 -> "今天"
            1 -> "明天"
            else -> "${days}天后"
        }
    }

    /**
     * 艾宾浩斯保持率估算：exp(-elapsedDays / stabilityDays)。
     */
    fun estimateRetention(card: Flashcard, todayEpochDay: Long): Double {
        if (card.lastReviewedEpochDay <= 0L) {
            return if (card.mastered) MASTERED_RETENTION else 0.0
        }
        val stabilityDays = card.intervalDays.coerceAtLeast(1).toDouble()
        val elapsedDays = (todayEpochDay - card.lastReviewedEpochDay).coerceAtLeast(0L).toDouble()
        return exp(-elapsedDays / stabilityDays).coerceIn(MIN_RETENTION, MAX_RETENTION)
    }

    /**
     * 收集今天到期的闪卡，按超期天数降序、保持率升序排列。
     */
    fun collectDueCards(sessions: List<ClassSession>, todayEpochDay: Long): List<DueCardItem> {
        val items = ArrayList<DueCardItem>()
        for (session in sessions) {
            for (card in session.flashcards) {
                val due = card.nextReviewEpochDay == 0L || card.nextReviewEpochDay <= todayEpochDay
                if (!due) continue
                val overdueDays = if (card.nextReviewEpochDay == 0L) {
                    0
                } else {
                    (todayEpochDay - card.nextReviewEpochDay).toInt().coerceAtLeast(0)
                }
                items.add(
                    DueCardItem(
                        sessionId = session.id,
                        courseTitle = session.courseTitle,
                        card = card,
                        retention = estimateRetention(card, todayEpochDay),
                        overdueDays = overdueDays
                    )
                )
            }
        }
        return items.sortedWith(
            compareByDescending<DueCardItem> { it.overdueDays }
                .thenBy { it.retention }
        )
    }

    /**
     * 解析 "yyyy-MM-dd" 前缀为 epochDay，异常返回 null。
     */
    fun parseSessionEpochDay(isoDate: String): Long? {
        val trimmed = isoDate.trim()
        if (trimmed.length < 10) return null
        return try {
            LocalDate.parse(trimmed.take(10), DateTimeFormatter.ISO_LOCAL_DATE).toEpochDay()
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 去掉标题末尾的「 · MM/dd HH:mm」等时间戳后缀，便于跨天聚合同一门课。
     */
    fun normalizeCourseGroupName(title: String): String {
        if (title.isBlank()) return "未分类课程"
        val stripped = title
            .replace(Regex("""\s*[·•]\s*\d{1,2}/\d{1,2}(\s+\d{1,2}:\d{2})?\s*$"""), "")
            .trim()
        return stripped.ifBlank { "未分类课程" }
    }

    /**
     * 构建多天学习成长快照：日历热力、连续打卡、近 7 天投入与课程掌握度。
     */
    fun buildGrowthSnapshot(
        sessions: List<ClassSession>,
        dailyReviewCounts: Map<Long, Int>,
        todayEpochDay: Long,
        days: Int = 84
    ): StudyGrowthSnapshot {
        val safeDays = days.coerceAtLeast(1)

        // 预聚合每个 epochDay 的课堂信息
        val dayMinutes = HashMap<Long, Int>()
        val daySessions = HashMap<Long, Int>()
        val dayTitles = HashMap<Long, MutableList<String>>()
        for (session in sessions) {
            val epochDay = parseSessionEpochDay(session.createdAt)
                ?: parseSessionEpochDay(session.updatedAt)
                ?: continue
            val minutes = session.audioDurationSec.coerceAtLeast(0) / 60
            dayMinutes[epochDay] = (dayMinutes[epochDay] ?: 0) + minutes
            daySessions[epochDay] = (daySessions[epochDay] ?: 0) + 1
            val titles = dayTitles.getOrPut(epochDay) { ArrayList() }
            val groupName = normalizeCourseGroupName(session.courseTitle)
            if (groupName.isNotBlank() && !titles.contains(groupName)) {
                titles.add(groupName)
            }
        }

        val cells = ArrayList<DailyStudyCell>(safeDays)
        for (offset in safeDays - 1 downTo 0) {
            val epochDay = todayEpochDay - offset
            val minutes = dayMinutes[epochDay] ?: 0
            val sessionCount = daySessions[epochDay] ?: 0
            val reviewCount = dailyReviewCounts[epochDay] ?: 0
            val level = computeLevel(minutes, sessionCount, reviewCount)
            cells.add(
                DailyStudyCell(
                    epochDay = epochDay,
                    dateLabel = LocalDate.ofEpochDay(epochDay).format(DATE_LABEL_FORMATTER),
                    studyMinutes = minutes,
                    sessionCount = sessionCount,
                    reviewCount = reviewCount,
                    level = level,
                    courseTitles = dayTitles[epochDay]?.toList() ?: emptyList()
                )
            )
        }

        // 连续打卡：今天没活动时从昨天往前算，避免清晨断签
        var streakDays = 0
        var cursor = cells.size - 1
        if (cursor >= 0 && cells[cursor].level == 0) {
            cursor -= 1
        }
        while (cursor >= 0 && cells[cursor].level > 0) {
            streakDays++
            cursor--
        }

        val weekMinutes = cells.takeLast(7).sumOf { it.studyMinutes }
        val totalDueCards = collectDueCards(sessions, todayEpochDay).size

        val courseRows = buildCourseRows(sessions, todayEpochDay)

        return StudyGrowthSnapshot(
            streakDays = streakDays,
            weekMinutes = weekMinutes,
            totalDueCards = totalDueCards,
            cells = cells,
            courseRows = courseRows
        )
    }

    private fun computeLevel(minutes: Int, sessionCount: Int, reviewCount: Int): Int {
        if (minutes <= 0 && sessionCount <= 0 && reviewCount <= 0) return 0
        val score = minutes + reviewCount * 3
        return when {
            score < 15 -> 1
            score < 35 -> 2
            score < 70 -> 3
            else -> 4
        }
    }

    private fun buildCourseRows(
        sessions: List<ClassSession>,
        todayEpochDay: Long
    ): List<CourseMasteryRow> {
        val grouped = LinkedHashMap<String, MutableList<ClassSession>>()
        for (session in sessions) {
            val name = normalizeCourseGroupName(session.courseTitle)
            grouped.getOrPut(name) { ArrayList() }.add(session)
        }

        val rows = ArrayList<CourseMasteryRow>(grouped.size)
        for ((name, group) in grouped) {
            var totalMinutes = 0
            var confusedCount = 0
            var totalCards = 0
            var dueCards = 0
            var retentionSum = 0.0

            for (session in group) {
                totalMinutes += session.audioDurationSec.coerceAtLeast(0) / 60
                confusedCount += session.anchors.count { it.kind == "confused_mark" }
                for (card in session.flashcards) {
                    totalCards++
                    if (card.nextReviewEpochDay == 0L || card.nextReviewEpochDay <= todayEpochDay) {
                        dueCards++
                    }
                    retentionSum += estimateRetention(card, todayEpochDay)
                }
            }

            val avgPercent = if (totalCards > 0) {
                ((retentionSum / totalCards) * 100.0).toInt().coerceIn(0, 100)
            } else {
                0
            }

            rows.add(
                CourseMasteryRow(
                    courseName = name,
                    sessionCount = group.size,
                    totalMinutes = totalMinutes,
                    confusedCount = confusedCount,
                    totalCards = totalCards,
                    dueCards = dueCards,
                    avgRetentionPercent = avgPercent
                )
            )
        }

        return rows.sortedWith(
            compareByDescending<CourseMasteryRow> { it.dueCards }
                .thenBy { it.avgRetentionPercent }
        )
    }
}
