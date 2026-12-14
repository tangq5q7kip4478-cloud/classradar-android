package com.classradar.app.core

import java.util.Locale

object AudioLoopEngine {
    data class LoopRange(val startMs: Int, val endMs: Int, val enabled: Boolean = true)

    const val MIN_SPAN_MS = 2_000

    fun normalize(startMs: Int, endMs: Int, durationMs: Int, enabled: Boolean = true): LoopRange? {
        if (durationMs < MIN_SPAN_MS) return null
        val start = minOf(startMs, endMs).coerceIn(0, durationMs - MIN_SPAN_MS)
        val end = maxOf(startMs, endMs).coerceIn(start + MIN_SPAN_MS, durationMs)
        return LoopRange(start, end, enabled)
    }

    fun anchorWindow(anchorSec: Int, durationMs: Int, leadSec: Int = 10, tailSec: Int = 20): LoopRange? {
        if (durationMs < MIN_SPAN_MS) return null
        val lead = leadSec.coerceAtLeast(0) * 1000L
        val span = (lead + tailSec.coerceAtLeast(0) * 1000L)
            .coerceIn(MIN_SPAN_MS.toLong(), durationMs.toLong())
        val start = (anchorSec * 1000L - lead).coerceIn(0L, durationMs - span)
        return LoopRange(start.toInt(), (start + span).toInt())
    }

    fun shouldWrap(positionMs: Int, range: LoopRange?): Boolean =
        range != null && range.enabled && positionMs >= range.endMs - 120

    fun formatRangeLabel(range: LoopRange): String {
        fun clock(ms: Int) = String.format(Locale.ROOT, "%02d:%02d", ms / 60000, ms / 1000 % 60)
        val seconds = (range.endMs - range.startMs) / 1000
        return "A ${clock(range.startMs)} ⇄ B ${clock(range.endMs)} · ${seconds}s"
    }
}
