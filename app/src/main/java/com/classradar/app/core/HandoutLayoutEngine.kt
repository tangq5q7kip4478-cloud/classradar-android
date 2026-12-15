package com.classradar.app.core

import com.classradar.app.core.CoreLogic.ClassSession
import com.classradar.app.core.NoteFormatter.NoteBlock

object HandoutLayoutEngine {
    enum class BlockKind { SECTION, HEADING, PARAGRAPH, BULLET, CARD, ANCHOR }

    data class HandoutBlock(
        val kind: BlockKind,
        val lines: List<String>,
        val imagePath: String = "",
        val timeLabel: String = "",
        val lineCost: Int = lines.size
    )

    data class HandoutPage(val pageNumber: Int, val totalPages: Int, val blocks: List<HandoutBlock>)

    data class Extras(val notes: Boolean = false, val transcript: Boolean = false)

    fun hasBody(session: ClassSession, extras: Extras = Extras()): Boolean =
        session.chapters.isNotEmpty() || session.flashcards.isNotEmpty() || session.anchors.isNotEmpty() ||
            NoteFormatter.parseBlocks(session.summary).isNotEmpty() ||
            (extras.notes && session.extraNotes.isNotBlank()) ||
            (extras.transcript && session.segments.any { it.text.isNotBlank() })

    private const val THUMBNAIL_LINES = 6

    fun wrapText(text: String, maxCharsPerLine: Int = 40): List<String> {
        val limit = maxCharsPerLine.coerceAtLeast(1)
        return buildList {
            for (line in text.lineSequence()) {
                var start = 0
                while (start < line.length) {
                    while (start < line.length && line[start].isWhitespace()) start++
                    if (start == line.length) break

                    var end = start
                    var width = 0
                    var breakAt = start
                    while (end < line.length) {
                        val point = line.codePointAt(end)
                        val next = end + Character.charCount(point)
                        val wide = point > 0x7F
                        val cost = if (wide) 2 else 1
                        if (line[end].isWhitespace()) breakAt = end
                        if (end > start && cost > limit - width) break
                        width += cost
                        end = next
                        if (wide) breakAt = end
                    }
                    if (end < line.length && breakAt > start) end = breakAt
                    add(line.substring(start, end).trimEnd())
                    start = end
                }
            }
        }
    }

    fun paginate(
        session: ClassSession,
        maxLinesPerPage: Int = 42,
        maxCharsPerLine: Int = 40,
        extras: Extras = Extras()
    ): List<HandoutPage> {
        val budget = maxLinesPerPage.coerceAtLeast(1)
        val blocks = buildList {
            fun addText(kind: BlockKind, text: String, imagePath: String = "", timeLabel: String = "") {
                val lines = wrapText(text, maxCharsPerLine)
                val thumbnailCost = if (imagePath.isNotBlank()) minOf(THUMBNAIL_LINES, budget) else 0
                if (lines.isNotEmpty()) {
                    add(HandoutBlock(kind, lines, imagePath, timeLabel, maxOf(lines.size, thumbnailCost)))
                }
            }

            val duration = maxOf(
                0,
                session.audioDurationSec,
                session.segments.maxOfOrNull { it.timeSec } ?: 0,
                session.chapters.maxOfOrNull { it.endSec } ?: 0,
                session.anchors.maxOfOrNull { it.timeSec } ?: 0
            )
            val date = session.createdAt.ifBlank { session.updatedAt }.take(10).ifBlank { "未记录" }
            val clock = "${(duration / 60).toString().padStart(2, '0')}:${(duration % 60).toString().padStart(2, '0')}"
            addText(BlockKind.HEADING, NoteFormatter.stripMarkdown(session.courseTitle).ifBlank { "本节课堂" })
            addText(BlockKind.PARAGRAPH, "日期：$date · 时长：$clock")
            if (session.pdfTitle.isNotBlank() || session.pdfPath.isNotBlank() || session.pdfPageCount > 0) {
                val title = session.pdfTitle.ifBlank { "课堂课件" }
                val pages = if (session.pdfPageCount > 0) " · ${session.pdfPageCount} 页" else ""
                addText(BlockKind.PARAGRAPH, "PDF 课件：$title$pages")
            }

            val summary = NoteFormatter.parseBlocks(session.summary)
            if (summary.isNotEmpty()) {
                addText(BlockKind.SECTION, "AI 纪要")
                for (block in summary) {
                    when (block) {
                        is NoteBlock.Heading -> addText(BlockKind.HEADING, NoteFormatter.stripMarkdown(block.text))
                        is NoteBlock.Paragraph -> addText(BlockKind.PARAGRAPH, NoteFormatter.stripMarkdown(block.text))
                        is NoteBlock.Bullet -> {
                            val mark = if (block.indent > 0) "◦" else "•"
                            addText(BlockKind.BULLET, "$mark ${NoteFormatter.stripMarkdown(block.text)}")
                        }
                        is NoteBlock.Checklist -> {
                            val mark = if (block.checked) "☑" else "☐"
                            addText(BlockKind.BULLET, "$mark ${NoteFormatter.stripMarkdown(block.text)}")
                        }
                    }
                }
            }
            if (session.chapters.isNotEmpty()) {
                addText(BlockKind.SECTION, "课中即时小结")
                for (chapter in session.chapters) {
                    addText(BlockKind.HEADING, "[${chapter.timeRangeLabel}] ${NoteFormatter.stripMarkdown(chapter.title)}")
                    chapter.bullets.forEach { addText(BlockKind.BULLET, "• ${NoteFormatter.stripMarkdown(it)}") }
                }
            }
            if (session.flashcards.isNotEmpty()) {
                addText(BlockKind.SECTION, "复习闪卡")
                for ((index, card) in session.flashcards.withIndex()) {
                    addText(BlockKind.CARD, "${index + 1}. 问：${NoteFormatter.stripMarkdown(card.front)}\n答：${NoteFormatter.stripMarkdown(card.back)}")
                }
            }
            if (session.anchors.isNotEmpty()) {
                addText(BlockKind.SECTION, "音频 / 图像 / PPT 锚点")
                for (anchor in session.anchors) {
                    val page = if (anchor.pageNum > 0) " · 第 ${anchor.pageNum} 页" else ""
                    val label = CoreLogic.anchorKindLabel(anchor.kind).substringAfter(' ')
                    val text = buildString {
                        append("[${anchor.timeLabel}] $label$page")
                        if (anchor.caption.isNotBlank()) append("\n${NoteFormatter.stripMarkdown(anchor.caption)}")
                        if (anchor.linkedTranscript.isNotBlank()) {
                            append("\n关联字幕：${NoteFormatter.stripMarkdown(anchor.linkedTranscript)}")
                        }
                    }
                    addText(BlockKind.ANCHOR, text, anchor.imagePath, anchor.timeLabel)
                }
            }
            if (extras.notes && session.extraNotes.isNotBlank()) {
                addText(BlockKind.SECTION, "个人笔记")
                addText(BlockKind.PARAGRAPH, session.extraNotes)
            }
            if (extras.transcript && session.segments.any { it.text.isNotBlank() }) {
                addText(BlockKind.SECTION, "课堂字幕")
                for (segment in session.segments) {
                    if (segment.text.isNotBlank()) addText(BlockKind.PARAGRAPH, "[${segment.timeLabel}] ${segment.text}")
                }
            }
        }

        val pages = mutableListOf<List<HandoutBlock>>()
        var page = mutableListOf<HandoutBlock>()
        var remaining = budget
        fun finishPage() {
            if (page.isEmpty()) return
            pages.add(page)
            page = mutableListOf()
            remaining = budget
        }
        fun place(block: HandoutBlock) {
            if (block.lineCost > remaining) finishPage()
            page.add(block)
            remaining -= block.lineCost
        }

        for ((index, block) in blocks.withIndex()) {
            if (block.kind == BlockKind.SECTION || block.kind == BlockKind.HEADING) {
                val next = blocks.getOrNull(index + 1)
                if (next != null) {
                    val nextCost = if (next.lineCost > budget) {
                        if (next.imagePath.isBlank()) 1 else minOf(THUMBNAIL_LINES, budget)
                    } else next.lineCost
                    if (nextCost <= budget - block.lineCost && nextCost > remaining - block.lineCost) finishPage()
                }
            }
            if (block.lineCost <= budget) {
                place(block)
            } else {
                var offset = 0
                while (offset < block.lines.size) {
                    val minimum = if (offset == 0 && block.imagePath.isNotBlank()) minOf(THUMBNAIL_LINES, budget) else 1
                    if (remaining < minimum) finishPage()
                    val count = minOf(remaining, block.lines.size - offset)
                    place(block.copy(
                        lines = block.lines.subList(offset, offset + count),
                        imagePath = if (offset == 0) block.imagePath else "",
                        lineCost = maxOf(count, minimum)
                    ))
                    offset += count
                }
            }
        }
        finishPage()
        return pages.mapIndexed { index, content -> HandoutPage(index + 1, pages.size, content) }
    }
}
