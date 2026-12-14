package com.classradar.app.core

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger

object ConvolutionKernelReading {
    private val kernelKeys = listOf("kernel", "matrix", "weights", "filter", "convolution_kernel")
    private val intRegex = Regex("^[+-]?\\d+$")
    private val latexEnvRegex = Regex("""\\(?:begin|end)\s*\{[^}]*\}""")
    private val latexDelimRegex = Regex("""\\(?:left|right)(?:[.\[\]()|]|\\[{}|])?""")
    private val plainSplitRegex = Regex("""[\s,&|;]+""")

    fun parse(reply: String): List<Int>? {
        val trimmed = reply.trim()
        if (trimmed.isEmpty()) return null

        // Pass 1: JSON objects anywhere in the reply (fences, prose, or raw JSON)
        val validFromObjects = mutableListOf<List<Int>>()
        var sawExplicitNull = false
        var sawMalformedObject = false
        for (block in extractBalancedBlocks(trimmed, '{', '}')) {
            val obj = runCatching { JSONObject(block) }.getOrNull() ?: continue
            val matchedKey = kernelKeys.firstOrNull { obj.has(it) } ?: continue
            if (obj.isNull(matchedKey)) {
                sawExplicitNull = true
                continue
            }
            val arr = obj.opt(matchedKey) as? JSONArray
            if (arr == null) {
                sawMalformedObject = true
                continue
            }
            val parsed = extractFromArray(arr)
            if (parsed == null) {
                sawMalformedObject = true
            } else {
                validFromObjects.add(parsed)
            }
        }
        if (sawExplicitNull || sawMalformedObject) return null
        if (validFromObjects.isNotEmpty()) {
            val unique = validFromObjects.distinct()
            return if (unique.size == 1) unique.first() else null
        }

        // Pass 2: Bare JSON arrays anywhere in the reply
        val validFromArrays = mutableListOf<List<Int>>()
        var sawMalformed2dArray = false
        for (block in extractBalancedBlocks(trimmed, '[', ']')) {
            val arr = runCatching { JSONArray(block) }.getOrNull() ?: continue
            val parsed = extractFromArray(arr)
            if (parsed != null) {
                validFromArrays.add(parsed)
            } else if (arr.length() in 2..4 && (0 until arr.length()).any { arr.opt(it) is JSONArray }) {
                sawMalformed2dArray = true
            }
        }
        if (sawMalformed2dArray) return null
        if (validFromArrays.isNotEmpty()) {
            val unique = validFromArrays.distinct()
            return if (unique.size == 1) unique.first() else null
        }

        // Pass 3: Plain-text or LaTeX 3x3 integer matrix fallback
        val cleaned = normalizeMinus(trimmed)
            .replace(latexEnvRegex, "\n")
            .replace(latexDelimRegex, " ")
            .replace("$", " ")
            .replace(Regex("""\\\\\s*"""), "\n")

        val runs = mutableListOf<List<Int>>()
        var currentRun = mutableListOf<List<Int>>()
        for (rawLine in cleaned.lineSequence()) {
            val line = rawLine.trim { it.isWhitespace() || it in "[]()|,;" }
            val row = if (line.isEmpty()) null else parsePlainRow(line)
            if (row != null) {
                currentRun.add(row)
            } else if (currentRun.isNotEmpty()) {
                if (currentRun.size == 3) runs.add(currentRun.flatten())
                currentRun = mutableListOf()
            }
        }
        if (currentRun.size == 3) runs.add(currentRun.flatten())

        if (runs.isEmpty()) return null
        val unique = runs.distinct()
        return if (unique.size == 1) unique.first() else null
    }

    private fun parsePlainRow(line: String): List<Int>? {
        val tokens = line.split(plainSplitRegex).filter { it.isNotEmpty() }
        if (tokens.size != 3) return null
        val ints = ArrayList<Int>(3)
        for (token in tokens) {
            val v = parseCoeff(token) ?: return null
            ints.add(v)
        }
        return ints
    }

    private fun extractFromArray(arr: JSONArray): List<Int>? {
        if (arr.length() == 3 && (0 until 3).all { arr.opt(it) is JSONArray }) {
            val result = ArrayList<Int>(9)
            for (r in 0 until 3) {
                val row = arr.optJSONArray(r) ?: return null
                if (row.length() != 3) return null
                for (c in 0 until 3) {
                    val v = parseCoeff(row.opt(c)) ?: return null
                    result.add(v)
                }
            }
            return result
        }
        if (arr.length() == 9 && (0 until 9).none { arr.opt(it) is JSONArray }) {
            val result = ArrayList<Int>(9)
            for (i in 0 until 9) {
                val v = parseCoeff(arr.opt(i)) ?: return null
                result.add(v)
            }
            return result
        }
        return null
    }

    private fun parseCoeff(value: Any?): Int? {
        if (value == null || value === JSONObject.NULL || value is Boolean) return null
        return when (value) {
            is Int -> value.takeIf { it in -100..100 }
            is Long -> value.takeIf { it in -100L..100L }?.toInt()
            is Double -> if (value.isFinite() && value % 1.0 == 0.0 && value in -100.0..100.0) value.toInt() else null
            is Float -> if (value.isFinite() && value % 1f == 0f && value in -100f..100f) value.toInt() else null
            is BigDecimal -> {
                val stripped = value.stripTrailingZeros()
                if (stripped.scale() <= 0 &&
                    stripped >= BigDecimal(-100) &&
                    stripped <= BigDecimal(100)
                ) stripped.toInt() else null
            }
            is BigInteger -> {
                if (value >= BigInteger.valueOf(-100L) && value <= BigInteger.valueOf(100L)) value.toInt() else null
            }
            is Number -> {
                val parsed = value.toString().trim().toLongOrNull() ?: return null
                parsed.takeIf { it in -100L..100L }?.toInt()
            }
            is String -> {
                val normalized = normalizeMinus(value).trim()
                if (!intRegex.matches(normalized)) return null
                val parsed = normalized.toLongOrNull() ?: return null
                parsed.takeIf { it in -100L..100L }?.toInt()
            }
            else -> null
        }
    }

    private fun normalizeMinus(text: String): String =
        text.replace('\u2212', '-')
            .replace('\u2013', '-')
            .replace('\u2014', '-')
            .replace('\uFF0D', '-')

    private fun extractBalancedBlocks(text: String, open: Char, close: Char): List<String> {
        val blocks = mutableListOf<String>()
        var depth = 0
        var start = -1
        var inString = false
        var escaped = false
        for (i in text.indices) {
            val ch = text[i]
            if (depth > 0 && inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                continue
            }
            if (depth > 0 && ch == '"') {
                inString = true
                continue
            }
            if (ch == open) {
                if (depth == 0) start = i
                depth++
            } else if (ch == close && depth > 0) {
                depth--
                if (depth == 0 && start >= 0) {
                    blocks.add(text.substring(start, i + 1))
                    start = -1
                    inString = false
                    escaped = false
                }
            }
        }
        return blocks
    }
}
