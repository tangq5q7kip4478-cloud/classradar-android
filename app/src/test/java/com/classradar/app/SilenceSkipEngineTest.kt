package com.classradar.app

import com.classradar.app.core.AudioLoopEngine.LoopRange
import com.classradar.app.core.SilenceSkipEngine as Skip
import com.classradar.app.core.SilenceSkipEngine.SilenceSpan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SilenceSkipEngineTest {
    @Test fun mergesConsecutiveBlocksAndKeepsBothMargins() {
        val blocks = intArrayOf(800, 800) + IntArray(9) { 81 } + intArrayOf(800)
        assertEquals(listOf(SilenceSpan(650, 1950)), Skip.detectSpansFromRmsBlocks(blocks))
    }

    @Test fun ignoresSilenceShorterThanTheMinimum() {
        assertTrue(Skip.detectSpansFromRmsBlocks(IntArray(8)).isEmpty())
    }

    @Test fun thresholdBlockSeparatesSilentRuns() {
        val blocks = IntArray(9) + intArrayOf(82) + IntArray(9)
        assertEquals(
            listOf(SilenceSpan(250, 1550), SilenceSpan(2250, 3550)),
            Skip.detectSpansFromRmsBlocks(blocks)
        )
    }

    @Test fun discardsFragmentsUnderSixHundredMsAfterTrimming() {
        assertTrue(Skip.detectSpansFromRmsBlocks(IntArray(9), marginMs = 601).isEmpty())
        assertEquals(
            listOf(SilenceSpan(600, 1200)),
            Skip.detectSpansFromRmsBlocks(IntArray(9), marginMs = 600)
        )
    }

    @Test fun jumpsFromInclusiveStartButNotWithinTheFinalOneHundredFiftyMs() {
        val spans = listOf(SilenceSpan(400, 1400))
        assertNull(Skip.nextPlaybackPositionMs(399, spans))
        assertEquals(1400, Skip.nextPlaybackPositionMs(400, spans))
        assertEquals(1400, Skip.nextPlaybackPositionMs(1249, spans))
        assertNull(Skip.nextPlaybackPositionMs(1250, spans))
        assertNull(Skip.nextPlaybackPositionMs(1400, spans))
    }

    @Test fun enabledLoopRejectsTargetsAtOrBeyondTheWrapGuard() {
        val loop = LoopRange(1000, 4000)
        assertEquals(3799, Skip.nextPlaybackPositionMs(2000, listOf(SilenceSpan(1800, 3799)), loop))
        assertNull(Skip.nextPlaybackPositionMs(2000, listOf(SilenceSpan(1800, 3800)), loop))
        assertNull(Skip.nextPlaybackPositionMs(2000, listOf(SilenceSpan(1800, 4300)), loop))
    }

    @Test fun enabledLoopRejectsTargetsBeforeAAndAllowsAItself() {
        val loop = LoopRange(1000, 4000)
        assertNull(Skip.nextPlaybackPositionMs(500, listOf(SilenceSpan(300, 999)), loop))
        assertEquals(1000, Skip.nextPlaybackPositionMs(500, listOf(SilenceSpan(300, 1000)), loop))
    }

    @Test fun disabledLoopDoesNotRestrictTargets() {
        val loop = LoopRange(1000, 4000, enabled = false)
        assertEquals(4300, Skip.nextPlaybackPositionMs(2000, listOf(SilenceSpan(1800, 4300)), loop))
    }

    @Test fun reportsWholeSavedSecondsAndSpeechPercentage() {
        val spans = listOf(SilenceSpan(500, 2000), SilenceSpan(3500, 4500))
        assertEquals(2, Skip.estimateSavedSeconds(spans, 5000))
        assertEquals(50, Skip.computeSpeechRatioPercent(spans, 5000))
    }

    @Test fun statisticsClipToDurationAndCountOverlapsOnlyOnce() {
        val spans = listOf(SilenceSpan(4000, 6000), SilenceSpan(500, 2000), SilenceSpan(-500, 1000))
        assertEquals(3, Skip.estimateSavedSeconds(spans, 5000))
        assertEquals(40, Skip.computeSpeechRatioPercent(spans, 5000))
    }

    @Test fun allSilentRecordingStillKeepsStartAndEndMargins() {
        val spans = Skip.detectSpansFromRmsBlocks(IntArray(10))
        assertEquals(listOf(SilenceSpan(250, 1750)), spans)
        assertEquals(1, Skip.estimateSavedSeconds(spans, 2000))
        assertEquals(25, Skip.computeSpeechRatioPercent(spans, 2000))
        assertEquals(0, Skip.computeSpeechRatioPercent(listOf(SilenceSpan(0, 2000)), 2000))
    }

    @Test fun allSpeechRecordingHasNoSkips() {
        val spans = Skip.detectSpansFromRmsBlocks(IntArray(20) { 420 })
        assertTrue(spans.isEmpty())
        assertEquals(0, Skip.estimateSavedSeconds(spans, 4000))
        assertEquals(100, Skip.computeSpeechRatioPercent(spans, 4000))
        assertNull(Skip.nextPlaybackPositionMs(0, spans))
    }

    @Test fun emptyInputAndNonPositiveDurationsAreSafe() {
        assertTrue(Skip.detectSpansFromRmsBlocks(intArrayOf()).isEmpty())
        val spans = listOf(SilenceSpan(250, 1750))
        for (duration in listOf(-1, 0)) {
            assertEquals(0, Skip.estimateSavedSeconds(spans, duration))
            assertEquals(100, Skip.computeSpeechRatioPercent(spans, duration))
        }
    }

    @Test fun invalidBlockDurationsAreRejected() {
        assertTrue(Skip.detectSpansFromRmsBlocks(IntArray(10), blockDurationMs = 0).isEmpty())
        assertTrue(Skip.detectSpansFromRmsBlocks(IntArray(10), blockDurationMs = -200).isEmpty())
    }
    @Test fun liveSpeechAndQuietSpeechAreProtectedDuringReplay() {
        val engine = com.classradar.app.core.AudioRhythmEngine()
        val pcm = ShortArray(3200) { (500 * kotlin.math.sin(2 * Math.PI * 220 * it / 16000)).toInt().toShort() }
        val rms = kotlin.math.sqrt(pcm.map { it * it }.average()).toInt()
        assertEquals("平稳讲解", engine.analyzePcm16(pcm, pcm.size, 0).stateLabel)
        for (level in listOf(82, 83, 185, rms, 419)) {
            assertTrue(Skip.detectSpansFromRmsBlocks(IntArray(10) { level }).isEmpty())
        }
        assertTrue(Skip.detectSpansFromRmsBlocks(IntArray(8) + intArrayOf(rms) + IntArray(8)).isEmpty())
    }
}
