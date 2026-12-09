package com.classradar.app

import com.classradar.app.core.AudioRhythmEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioRhythmEngineTest {

    private fun pcm(amplitude: Int, size: Int = 320): ShortArray =
        ShortArray(size) { amplitude.toShort() }

    @Test
    fun silenceIsClassifiedAsBoardPause() {
        val engine = AudioRhythmEngine()
        val frame = engine.analyzePcm16(ShortArray(320), 320, 0)

        assertEquals(25.0, frame.db, 1e-9)
        assertEquals(0, frame.normalizedLevel)
        assertEquals("板书停顿", frame.stateLabel)
        assertFalse(frame.isEmphasisSpike)
        assertEquals(0.0, frame.speechRatio, 1e-9)
    }

    @Test
    fun loudSpikeAfterBaselineIsFlaggedAndDeduplicated() {
        val engine = AudioRhythmEngine(bucketSeconds = 5)
        repeat(6) { i ->
            val frame = engine.analyzePcm16(pcm(1000), 320, i)
            assertFalse(frame.isEmphasisSpike)
        }

        val spike = engine.analyzePcm16(pcm(16384), 320, 6)
        assertTrue(spike.isEmphasisSpike)
        assertEquals("高能强调", spike.stateLabel)
        assertTrue(spike.db > 80.0)

        // 距上一次强调峰仅 4 秒，不重复触发
        val tooSoon = engine.analyzePcm16(pcm(16384), 320, 10)
        assertFalse(tooSoon.isEmphasisSpike)

        // 间隔超过 12 秒后再次触发
        val later = engine.analyzePcm16(pcm(16384), 320, 20)
        assertTrue(later.isEmphasisSpike)

        assertEquals(listOf(6, 20), engine.snapshotEmphasisMarks())
    }

    @Test
    fun timelineKeepsPeakLevelPerBucket() {
        val engine = AudioRhythmEngine(bucketSeconds = 5)
        engine.analyzePcm16(pcm(1000), 320, 0)
        engine.analyzePcm16(pcm(16384), 320, 2)
        engine.analyzePcm16(pcm(2000), 320, 5)

        val timeline = engine.snapshotEnergyTimeline()
        assertEquals(2, timeline.size)
        assertEquals(84, timeline[0])
        assertEquals(58, timeline[1])
    }

    @Test
    fun speechRatioDrivesSteadyLectureAndQuietEnvironment() {
        val steady = AudioRhythmEngine()
        var steadyFrame = steady.analyzePcm16(pcm(1000), 320, 0)
        repeat(19) { i ->
            steadyFrame = steady.analyzePcm16(pcm(1000), 320, i + 1)
        }
        assertEquals(1.0, steadyFrame.speechRatio, 1e-9)
        assertEquals("平稳讲解", steadyFrame.stateLabel)
        assertTrue(steadyFrame.normalizedLevel in 40..60)

        val quiet = AudioRhythmEngine()
        val quietFrame = quiet.analyzePcm16(pcm(104), 320, 0)
        assertTrue(quietFrame.db > 38.0)
        assertTrue(quietFrame.speechRatio < 0.45)
        assertEquals("轻声环境", quietFrame.stateLabel)
    }

    @Test
    fun timelineIsCappedAtTwoHours() {
        val engine = AudioRhythmEngine(bucketSeconds = 5)
        engine.analyzePcm16(pcm(1000), 320, 7195)
        assertEquals(1440, engine.snapshotEnergyTimeline().size)

        engine.analyzePcm16(pcm(1000), 320, 7200)
        assertEquals(1440, engine.snapshotEnergyTimeline().size)
    }

    @Test
    fun resetRestoresSeededState() {
        val engine = AudioRhythmEngine(bucketSeconds = 5)
        engine.reset(
            initialTimeline = listOf(10, 20),
            initialEmphasis = listOf(3, 4)
        )

        assertEquals(listOf(10, 20), engine.snapshotEnergyTimeline())
        assertEquals(listOf(3, 4), engine.snapshotEmphasisMarks())

        engine.analyzePcm16(ShortArray(320), 320, 0)
        assertEquals(10, engine.snapshotEnergyTimeline()[0])
        assertEquals(2, engine.snapshotEnergyTimeline().size)
    }
}
