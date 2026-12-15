package com.classradar.app.core

import com.classradar.app.core.CoreLogic.ClassSession

object NoteFormatter {
    sealed class NoteBlock {
        data class Heading(val level: Int, val text: String) : NoteBlock()
        data class Bullet(val indent: Int, val text: String) : NoteBlock()
        data class Checklist(val checked: Boolean, val text: String, val lineIndex: Int) : NoteBlock()
        data class Paragraph(val text: String) : NoteBlock()
    }

    data class InlineRun(
        val text: String,
        val bold: Boolean = false,
        val code: Boolean = false
    )

    data class MindNode(
        val title: String,
        val children: List<MindNode> = emptyList(),
        val fullTitle: String = title,
        val anchorId: String? = null,
        val chapterId: String? = null
    )

    private val headingRegex = Regex("""^(#{1,4})\s+(.+)$""")
    private val checklistRegex = Regex("""^\s*[-*+]\s+\[([ xX]?)\]\s+(.+)$""")
    private val bulletRegex = Regex("""^(\s*)(?:[-*+•]|\d+[.、)])\s+(.+)$""")
    private val stripInlineRegex = Regex("""\*\*(.+?)\*\*|`([^`]+)`""")

    fun parseBlocks(markdown: String): List<NoteBlock> {
        if (markdown.isBlank()) return emptyList()
        val lines = markdown.split("\n")
        val out = ArrayList<NoteBlock>(lines.size)

        lines.forEachIndexed { idx, rawLine ->
            val trimmedEnd = rawLine.trimEnd('\r')
            val trimmed = trimmedEnd.trim()
            if (trimmed.isEmpty() || trimmed == "---" || trimmed == "***") return@forEachIndexed

            val hm = headingRegex.matchEntire(trimmed)
            if (hm != null) {
                out.add(NoteBlock.Heading(hm.groupValues[1].length, hm.groupValues[2].trim()))
                return@forEachIndexed
            }

            val cm = checklistRegex.matchEntire(trimmedEnd)
            if (cm != null) {
                val checked = cm.groupValues[1].equals("x", ignoreCase = true)
                out.add(NoteBlock.Checklist(checked, cm.groupValues[2].trim(), idx))
                return@forEachIndexed
            }

            val bm = bulletRegex.matchEntire(trimmedEnd)
            if (bm != null) {
                val indent = if (bm.groupValues[1].length >= 2) 1 else 0
                out.add(NoteBlock.Bullet(indent, bm.groupValues[2].trim()))
                return@forEachIndexed
            }

            out.add(NoteBlock.Paragraph(trimmed))
        }
        return out
    }

    fun parseInline(text: String): List<InlineRun> {
        if (text.isEmpty()) return emptyList()
        val runs = ArrayList<InlineRun>()
        var i = 0
        val plainBuf = StringBuilder()

        fun flushPlain() {
            if (plainBuf.isNotEmpty()) {
                runs.add(InlineRun(plainBuf.toString()))
                plainBuf.setLength(0)
            }
        }

        while (i < text.length) {
            if (text[i] == '`') {
                val close = text.indexOf('`', i + 1)
                if (close > i + 1) {
                    flushPlain()
                    runs.add(InlineRun(text.substring(i + 1, close), code = true))
                    i = close + 1
                    continue
                }
            }
            if (i + 1 < text.length && text[i] == '*' && text[i + 1] == '*') {
                val close = text.indexOf("**", i + 2)
                if (close > i + 2) {
                    flushPlain()
                    val inner = text.substring(i + 2, close)
                    // Allow inline code inside bold text by scanning inner cleanly
                    if ('`' in inner) {
                        for (sub in parseInline(inner)) {
                            runs.add(sub.copy(bold = !sub.code))
                        }
                    } else {
                        runs.add(InlineRun(inner, bold = true))
                    }
                    i = close + 2
                    continue
                }
            }
            plainBuf.append(text[i])
            i++
        }
        flushPlain()
        return runs
    }

    fun toggleChecklistLine(markdown: String, lineIndex: Int): String {
        val lines = markdown.split("\n").toMutableList()
        if (lineIndex !in lines.indices) return markdown
        val raw = lines[lineIndex]
        val m = checklistRegex.matchEntire(raw.trimEnd('\r')) ?: return markdown
        val wasChecked = m.groupValues[1].equals("x", ignoreCase = true)
        val prefix = raw.substringBefore("[")
        val content = m.groupValues[2].trim()
        lines[lineIndex] = if (wasChecked) "$prefix[ ] $content" else "$prefix[x] $content"
        return lines.joinToString("\n")
    }

    fun stripMarkdown(text: String): String =
        text.replace(stripInlineRegex) { m ->
            m.groupValues[1].ifEmpty { m.groupValues[2] }
        }.trim()

    fun buildMindMap(session: ClassSession): MindNode {
        val root = mindNode(session.courseTitle.ifBlank { "本节课堂" }, 18)

        if (session.summary.isNotBlank()) {
            val blocks = parseBlocks(session.summary)
            val branches = ArrayList<MindNode>()
            var currentTitle: String? = null
            var currentLeaves = ArrayList<MindNode>()

            fun flushBranch() {
                val t = currentTitle
                if (!t.isNullOrBlank()) {
                    branches.add(mindNode(stripLeadingEmoji(t), 16, currentLeaves.take(6)))
                }
                currentLeaves = ArrayList()
            }

            for (block in blocks) {
                when (block) {
                    is NoteBlock.Heading -> {
                        flushBranch()
                        currentTitle = stripMarkdown(block.text)
                    }
                    is NoteBlock.Bullet -> {
                        if (currentTitle == null) currentTitle = "核心要点"
                        val clean = stripMarkdown(block.text)
                        if (clean.isNotBlank() && !clean.contains("课堂未提及")) {
                            currentLeaves.add(mindNode(clean, 24))
                        }
                    }
                    is NoteBlock.Checklist -> {
                        if (currentTitle == null) currentTitle = "考前复盘"
                        val clean = stripMarkdown(block.text)
                        if (clean.isNotBlank()) {
                            currentLeaves.add(mindNode(clean, 24))
                        }
                    }
                    is NoteBlock.Paragraph -> {
                        val clean = stripMarkdown(block.text)
                        if (clean.isNotBlank() && !clean.contains("课堂未提及")) {
                            if (currentTitle == null) currentTitle = "本节概览"
                            currentLeaves.add(mindNode(clean, 24))
                        }
                    }
                }
            }
            flushBranch()
            if (branches.isNotEmpty()) {
                return root.copy(children = branches.take(6))
            }
        }

        if (session.chapters.isNotEmpty()) {
            return root.copy(children = session.chapters.take(6).map { chapter ->
                mindNode(
                    "[${chapter.timeRangeLabel}] ${chapter.title}",
                    18,
                    chapter.bullets.take(4).map { mindNode(stripMarkdown(it), 24) }
                ).copy(chapterId = chapter.id)
            })
        }

        if (session.anchors.isNotEmpty()) {
            return root.copy(children = session.anchors.take(6).map { anchor ->
                val label = anchor.caption.ifBlank { CoreLogic.anchorKindLabel(anchor.kind) }
                val page = if (anchor.pageNum > 0) "P.${anchor.pageNum} " else ""
                mindNode("[${anchor.timeLabel}] $page${stripMarkdown(label)}", 20).copy(anchorId = anchor.id)
            })
        }

        return root.copy(children = listOf(
            MindNode("实时字幕与抓图", listOf(MindNode("开始听课后自动构建"))),
            MindNode("即时小结 / AI 纪要", listOf(MindNode("生成后自动展开整课脑图")))
        ))
    }

    private fun mindNode(title: String, maxChars: Int, children: List<MindNode> = emptyList()): MindNode =
        MindNode(ellipsize(title, maxChars), children, fullTitle = title)

    private fun stripLeadingEmoji(text: String): String =
        text.replace(Regex("""^[\p{So}\p{Cn}\uFE0F\s]+"""), "").trim().ifBlank { text }

    private fun ellipsize(text: String, maxChars: Int): String {
        val clean = text.replace(Regex("""\s+"""), " ").trim()
        if (clean.codePointCount(0, clean.length) <= maxChars) return clean
        return clean.substring(0, clean.offsetByCodePoints(0, maxChars - 1)).trimEnd() + "…"
    }
}
