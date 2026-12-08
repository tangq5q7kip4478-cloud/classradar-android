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
    fun dHashAndSurroundingTranscriptWork() {
        val leftBright = IntArray(72) { idx -> 200 - (idx % 9) * 10 }
        val leftBright2 = IntArray(72) { idx -> 202 - (idx % 9) * 10 }
        val rightBright = IntArray(72) { idx -> (idx % 9) * 10 }

        val h1 = CoreLogic.computeDHash64(leftBright)
        val h2 = CoreLogic.computeDHash64(leftBright2)
        val h3 = CoreLogic.computeDHash64(rightBright)
        assertEquals(0, CoreLogic.hammingDistance64(h1, h2))
        assertTrue(CoreLogic.hammingDistance64(h1, h3) > 30)

        val segs = listOf(
            TranscriptSegment("1", 10, "00:10", "先看第一页定义"),
            TranscriptSegment("2", 65, "01:05", "这里卷积定理很重要"),
            TranscriptSegment("3", 140, "02:20", "下面看例题")
        )
        val around = CoreLogic.findSurroundingTranscript(segs, 70, windowSec = 35)
        assertTrue(around.contains("卷积定理"))
        assertTrue(!around.contains("第一页定义"))
    }

    @Test
    fun searchAndExportWithAnchorsAndSummaryPrompt() {
        val anchor = CoreLogic.VisualAnchor(
            id = "a1",
            timeSec = 65,
            timeLabel = "01:05",
            kind = "screen_ppt",
            caption = "时域卷积定理：y(t)=x(t)*h(t)",
            linkedTranscript = "[01:05] 这里卷积定理很重要"
        )
        val s1 = ClassSession(
            id = "s1",
            courseTitle = "计算机网络",
            createdAt = "2026-12-08T01:00:00Z",
            updatedAt = "2026-12-08T01:00:00Z",
            segments = listOf(TranscriptSegment("1", 10, "00:10", "TCP三次握手期末必考", listOf("期末", "必考"))),
            alerts = listOf(AlertHit("a1", 10, "00:10", listOf("期末", "必考"), "TCP三次握手期末必考")),
            anchors = listOf(anchor),
            summary = "### 📌 考试重点与高频结论\n- 三次握手"
        )
        val s2 = ClassSession(
            id = "s2",
            courseTitle = "大学英语",
            createdAt = "2026-12-08T01:00:00Z",
            updatedAt = "2026-12-08T01:00:00Z"
        )

        val res = CoreLogic.searchSessions(listOf(s1, s2), "时域卷积")
        assertEquals(1, res.size)
        assertEquals("s1", res[0].first.id)
        assertTrue(res[0].second.contains("时域卷积"))

        val (_, usrPrompt) = CoreLogic.buildSummaryPrompt("信号与系统", "[01:05] 卷积", "", listOf(anchor))
        assertTrue(usrPrompt.contains("屏幕PPT"))
        assertTrue(usrPrompt.contains("时域卷积定理"))

        val md = CoreLogic.exportSessionMarkdown(s1)
        assertTrue(md.contains("# 计算机网络"))
        assertTrue(md.contains("音-图-PPT 联合锚定时间轴"))
        assertTrue(md.contains("时域卷积定理"))
    }
}
