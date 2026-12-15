package com.classradar.app.core

object SilenceSkipEngine {
    data class SilenceSpan(val startMs: Int, val endMs: Int)

    fun detectSpansFromRmsBlocks(
        blockRms: IntArray,
        blockDurationMs: Int = 200,
        silenceThresholdRms: Int = AudioRhythmEngine.silenceRmsExclusive,
        minSilenceMs: Int = 1800,
        marginMs: Int = 250
    ): List<SilenceSpan> {
        if (blockDurationMs <= 0 || blockRms.isEmpty()) return emptyList()
        val blockMs = blockDurationMs.toLong()
        val margin = marginMs.coerceAtLeast(0)
        val minimum = minSilenceMs.coerceAtLeast(0)
        val spans = mutableListOf<SilenceSpan>()
        var startBlock = -1

        for (i in 0..blockRms.size) {
            if (i < blockRms.size && blockRms[i] < silenceThresholdRms) {
                if (startBlock < 0) startBlock = i
            } else if (startBlock >= 0) {
                val start = startBlock * blockMs
                val end = (i * blockMs).coerceAtMost(Int.MAX_VALUE.toLong())
                val trimmedStart = start + margin
                val trimmedEnd = end - margin
                if (end - start >= minimum && trimmedEnd - trimmedStart >= 600) {
                    spans.add(SilenceSpan(trimmedStart.toInt(), trimmedEnd.toInt()))
                }
                startBlock = -1
            }
        }
        return spans
    }

    fun nextPlaybackPositionMs(
        currentMs: Int,
        spans: List<SilenceSpan>,
        loopRange: AudioLoopEngine.LoopRange? = null
    ): Int? {
        val target = spans.firstOrNull {
            currentMs >= it.startMs && currentMs < it.endMs.toLong() - 150
        }?.endMs ?: return null
        if (loopRange?.enabled == true &&
            (target < loopRange.startMs || target >= loopRange.endMs.toLong() - 200)
        ) return null
        return target
    }

    fun estimateSavedSeconds(spans: List<SilenceSpan>, durationMs: Int): Int =
        coveredSilenceMs(spans, durationMs) / 1000

    fun computeSpeechRatioPercent(spans: List<SilenceSpan>, durationMs: Int): Int {
        if (durationMs <= 0) return 100
        return ((durationMs - coveredSilenceMs(spans, durationMs)) * 100L / durationMs).toInt()
    }

    private fun coveredSilenceMs(spans: List<SilenceSpan>, durationMs: Int): Int {
        if (durationMs <= 0) return 0
        var total = 0
        var coveredUntil = 0
        for (span in spans.sortedBy { it.startMs }) {
            val start = maxOf(coveredUntil, span.startMs)
            val end = minOf(durationMs, span.endMs)
            if (end > start) {
                total += end - start
                coveredUntil = end
            }
        }
        return total
    }
}
