package com.classradar.app

import com.classradar.app.core.CoreLogic
import com.classradar.app.core.CoreLogic.AlertHit
import com.classradar.app.core.CoreLogic.ClassSession
import com.classradar.app.core.CoreLogic.TranscriptSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CoreLogicTest {

    @Test
    fun parseAndMatchKeywordsHandlesSpecialChars() {
        val kws = CoreLogic.parseKeywords("期末，C++、 (重点)\n期末; 作业")
        assertEquals(listOf("期末", "C++", "(重点)", "作业"), kws)

        val hits = CoreLogic.matchKeywords("下周讲 c++ 和 (重点) 内容，记得交作业！", kws)
        assertEquals(listOf("C++", "(重点)", "作业"), hits)
    }

    @Test
    fun formatClockAndComputeRmsWork() {
        assertEquals("00:00", CoreLogic.formatClock(-3))
        assertEquals("02:05", CoreLogic.formatClock(125))

        val silent = ShortArray(100) { 0 }
        assertEquals(0.0, CoreLogic.computePcm16Rms(silent), 1e-6)

        val loud = ShortArray(100) { 16384 }
        assertEquals(0.5, CoreLogic.computePcm16Rms(loud), 1e-3)
    }

    @Test
    fun encodePcm16ToWavProducesValidHeader() {
        val samples = ShortArray(320) { (it * 10).toShort() }
        val wav = CoreLogic.encodePcm16ToWav(samples, samples.size, 16000)
        assertEquals(44 + 320 * 2, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))

        val dataSize = ByteBuffer.wrap(wav, 40, 4).order(ByteOrder.LITTLE_ENDIAN).int
        assertEquals(320 * 2, dataSize)
    }

    @Test
    fun searchAndExportSessionMarkdown() {
        val s1 = ClassSession(
            id = "s1",
            courseTitle = "计算机网络",
            createdAt = "2026-12-08T01:00:00Z",
            updatedAt = "2026-12-08T01:00:00Z",
            segments = listOf(TranscriptSegment("1", 10, "00:10", "TCP三次握手期末必考", listOf("期末", "必考"))),
            alerts = listOf(AlertHit("a1", 10, "00:10", listOf("期末", "必考"), "TCP三次握手期末必考")),
            summary = "### 📌 考试重点与高频结论\n- 三次握手"
        )
        val s2 = ClassSession(
            id = "s2",
            courseTitle = "大学英语",
            createdAt = "2026-12-08T01:00:00Z",
            updatedAt = "2026-12-08T01:00:00Z"
        )

        val res = CoreLogic.searchSessions(listOf(s1, s2), "三次握手")
        assertEquals(1, res.size)
        assertEquals("s1", res[0].first.id)
        assertTrue(res[0].second.contains("三次握手"))

        val md = CoreLogic.exportSessionMarkdown(s1)
        assertTrue(md.contains("# 计算机网络"))
        assertTrue(md.contains("TCP三次握手期末必考"))
    }
}
