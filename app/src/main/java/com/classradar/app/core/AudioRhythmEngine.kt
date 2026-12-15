package com.classradar.app.core

import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 毫秒级纯离线声学节奏分析引擎。
 * 不依赖任何 android.* 类型，可直接在 JVM 单元测试中运行。
 */
class AudioRhythmEngine(private val bucketSeconds: Int = 5) {

    data class RhythmFrame(
        val db: Double,
        val normalizedLevel: Int,
        val stateLabel: String,
        val isEmphasisSpike: Boolean,
        val speechRatio: Double
    )

    companion object {
        private const val MIN_DB = 25.0
        private const val MAX_DB = 95.0
        private const val BASELINE_ALPHA = 0.08
        private const val MIN_BASELINE_FRAMES = 6
        private const val SPIKE_DELTA_DB = 6.5
        private const val SPIKE_MIN_DB = 62.0
        private const val SPIKE_MIN_GAP_SEC = 12
        private const val SILENCE_DB = 38.0
        // Round down so that a block straddling the live pause threshold is preserved.
        internal val silenceRmsExclusive = (32768 * (10.0.pow((SILENCE_DB - 90.0) / 20.0) - 1e-6)).toInt()
        private const val SPEECH_DB = 45.0
        private const val SPEECH_RATIO_THRESHOLD = 0.45
        private const val ACTIVITY_WINDOW = 20
        private const val MAX_BUCKETS = 1440
    }

    private val safeBucketSeconds = bucketSeconds.coerceAtLeast(1)
    private val timeline = ArrayList<Int>()
    private val emphasisMarks = ArrayList<Int>()
    private val activityWindow = ArrayDeque<Boolean>()

    private var baselineDb = 0.0
    private var baselineFrames = 0
    private var lastEmphasisSec = Int.MIN_VALUE / 2

    fun analyzePcm16(pcm: ShortArray, count: Int, elapsedSec: Int): RhythmFrame {
        val n = count.coerceIn(0, pcm.size)
        val rms = computeRms(pcm, n)
        val db = (20.0 * log10(rms + 1e-6) + 90.0).coerceIn(MIN_DB, MAX_DB)
        val normalizedLevel = (((db - MIN_DB) / (MAX_DB - MIN_DB)) * 100.0)
            .roundToInt()
            .coerceIn(0, 100)

        val hasBaseline = baselineFrames >= MIN_BASELINE_FRAMES
        val isSpeech = db >= SPEECH_DB

        activityWindow.addLast(isSpeech)
        while (activityWindow.size > ACTIVITY_WINDOW) {
            activityWindow.removeFirst()
        }
        val speechRatio = if (activityWindow.isEmpty()) {
            0.0
        } else {
            activityWindow.count { it }.toDouble() / activityWindow.size.toDouble()
        }

        val isEmphasisSpike = hasBaseline &&
            db >= baselineDb + SPIKE_DELTA_DB &&
            db >= SPIKE_MIN_DB &&
            elapsedSec - lastEmphasisSec >= SPIKE_MIN_GAP_SEC

        if (isEmphasisSpike) {
            emphasisMarks.add(elapsedSec)
            lastEmphasisSec = elapsedSec
        }

        if (baselineFrames == 0) {
            baselineDb = db
        } else {
            baselineDb += BASELINE_ALPHA * (db - baselineDb)
        }
        baselineFrames++

        val stateLabel = when {
            isEmphasisSpike -> "高能强调"
            db < SILENCE_DB -> "板书停顿"
            speechRatio >= SPEECH_RATIO_THRESHOLD -> "平稳讲解"
            else -> "轻声环境"
        }

        writeTimelineSlot(elapsedSec, normalizedLevel)

        return RhythmFrame(
            db = db,
            normalizedLevel = normalizedLevel,
            stateLabel = stateLabel,
            isEmphasisSpike = isEmphasisSpike,
            speechRatio = speechRatio
        )
    }

    fun snapshotEnergyTimeline(): List<Int> = timeline.toList()

    fun snapshotEmphasisMarks(): List<Int> = emphasisMarks.toList()

    fun reset(initialTimeline: List<Int> = emptyList(), initialEmphasis: List<Int> = emptyList()) {
        timeline.clear()
        timeline.addAll(initialTimeline.take(MAX_BUCKETS).map { it.coerceIn(0, 100) })
        emphasisMarks.clear()
        emphasisMarks.addAll(initialEmphasis)
        activityWindow.clear()
        baselineDb = 0.0
        baselineFrames = 0
        lastEmphasisSec = Int.MIN_VALUE / 2
    }

    private fun writeTimelineSlot(elapsedSec: Int, level: Int) {
        val slot = elapsedSec.coerceAtLeast(0) / safeBucketSeconds
        if (slot >= MAX_BUCKETS) return
        while (timeline.size <= slot) {
            timeline.add(0)
        }
        if (level > timeline[slot]) {
            timeline[slot] = level
        }
    }

    private fun computeRms(pcm: ShortArray, count: Int): Double {
        if (count <= 0) return 0.0
        var sumSq = 0.0
        for (i in 0 until count) {
            val norm = pcm[i] / 32768.0
            sumSq += norm * norm
        }
        return sqrt(sumSq / count)
    }
}
