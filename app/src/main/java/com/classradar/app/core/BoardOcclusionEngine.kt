package com.classradar.app.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

object BoardOcclusionEngine {
    data class OcclusionBox(
        val id: String,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val revealed: Boolean = false
    )

    fun normalizeBox(
        id: String, x1: Float, y1: Float, x2: Float, y2: Float, minSide: Float = 0.025f
    ): OcclusionBox? = validatedBox(
        id, minOf(x1, x2), minOf(y1, y2), maxOf(x1, x2), maxOf(y1, y2), minSide
    )

    fun hitTest(boxes: List<OcclusionBox>, normX: Float, normY: Float): String? =
        boxes.asReversed().firstOrNull { box ->
            normX in box.left..box.right && normY in box.top..box.bottom
        }?.id

    fun toggleReveal(boxes: List<OcclusionBox>, id: String): List<OcclusionBox> =
        boxes.map { if (it.id == id) it.copy(revealed = !it.revealed) else it }

    fun setAllRevealed(boxes: List<OcclusionBox>, revealed: Boolean): List<OcclusionBox> =
        boxes.map { it.copy(revealed = revealed) }

    fun countHidden(boxes: List<OcclusionBox>): Int = boxes.count { !it.revealed }

    fun toJson(boxes: List<OcclusionBox>): String = JSONArray().apply {
        for (box in boxes) {
            if (!box.left.isFinite() || !box.top.isFinite() ||
                !box.right.isFinite() || !box.bottom.isFinite()
            ) continue
            put(JSONObject().apply {
                put("id", box.id)
                put("left", box.left.toDouble())
                put("top", box.top.toDouble())
                put("right", box.right.toDouble())
                put("bottom", box.bottom.toDouble())
            })
        }
    }.toString()

    fun fromJson(raw: String): List<OcclusionBox> = parse(raw, strict = false).orEmpty()

    // Saved geometry must be read completely before it can be edited or overwritten.
    internal fun parse(raw: String, strict: Boolean = true): List<OcclusionBox>? {
        val array = try {
            val tokens = JSONTokener(raw.trim())
            val value = tokens.nextValue() as? JSONArray ?: return null
            if (tokens.more()) return null
            value
        } catch (_: JSONException) {
            return null
        } catch (_: StackOverflowError) {
            // The platform parser can recurse on deeply nested input.
            return null
        }
        val ids = HashSet<String>()
        val boxes = buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val id = item.opt("id") as? String ?: continue
                if (id.isBlank()) continue
                val box = validatedBox(
                    id,
                    item.optDouble("left").toFloat(),
                    item.optDouble("top").toFloat(),
                    item.optDouble("right").toFloat(),
                    item.optDouble("bottom").toFloat(),
                    minSide = 0.01f
                ) ?: continue
                if (ids.add(id)) add(box)
            }
        }
        return boxes.takeIf { !strict || it.size == array.length() }
    }

    private fun validatedBox(
        id: String, left: Float, top: Float, right: Float, bottom: Float, minSide: Float
    ): OcclusionBox? {
        if (!left.isFinite() || !top.isFinite() || !right.isFinite() || !bottom.isFinite() ||
            !minSide.isFinite() || minSide < 0f
        ) return null
        val box = OcclusionBox(
            id, left.coerceIn(0f, 1f), top.coerceIn(0f, 1f),
            right.coerceIn(0f, 1f), bottom.coerceIn(0f, 1f)
        )
        val width = box.right - box.left
        val height = box.bottom - box.top
        return box.takeIf { width > 0f && height > 0f && width >= minSide && height >= minSide }
    }
}
