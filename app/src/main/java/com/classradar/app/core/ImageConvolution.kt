package com.classradar.app.core

object ImageConvolution {
    val EDGE_KERNEL = listOf(-1, -1, -1, -1, 8, -1, -1, -1, -1)
    val SHARPEN_KERNEL = listOf(-1, -1, -1, -1, 9, -1, -1, -1, -1)
    val CROSS_SHARPEN_KERNEL = listOf(0, -1, 0, -1, 5, -1, 0, -1, 0)

    data class PixelEvaluation(val values: List<Int>, val rawValue: Int, val outputValue: Int)

    fun apply(grayscale: IntArray, width: Int, height: Int, kernel: List<Int>): IntArray {
        validate(grayscale, width, height, kernel)
        val output = IntArray(grayscale.size)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val raw = evaluate(grayscale, width, height, kernel, x, y)
                output[y * width + x] = raw.coerceIn(0, 255)
            }
        }
        return output
    }

    fun inspect(
        grayscale: IntArray, width: Int, height: Int, kernel: List<Int>, x: Int, y: Int
    ): PixelEvaluation {
        validate(grayscale, width, height, kernel)
        require(x in 0 until width && y in 0 until height) { "Pixel outside image" }
        val values = ArrayList<Int>(9)
        val raw = evaluate(grayscale, width, height, kernel, x, y, values)
        return PixelEvaluation(values, raw, raw.coerceIn(0, 255))
    }

    private fun validate(grayscale: IntArray, width: Int, height: Int, kernel: List<Int>) {
        require(width > 0 && height > 0 && width.toLong() * height == grayscale.size.toLong()) {
            "Image dimensions must match the grayscale buffer"
        }
        require(grayscale.all { it in 0..255 }) { "Grayscale values must be in 0..255" }
        require(kernel.size == 9 && kernel.all { it in -100..100 }) {
            "Expected nine kernel coefficients in -100..100"
        }
    }

    // Apply weights as shown in the editor, from top left to bottom right.
    // Pixels beyond an edge take the value of the nearest pixel on that edge.
    private fun evaluate(
        grayscale: IntArray, width: Int, height: Int, kernel: List<Int>, x: Int, y: Int,
        values: MutableList<Int>? = null
    ): Int {
        var sum = 0
        var weightIndex = 0
        for (dy in -1..1) {
            val row = (y + dy).coerceIn(0, height - 1) * width
            for (dx in -1..1) {
                val value = grayscale[row + (x + dx).coerceIn(0, width - 1)]
                values?.add(value)
                sum += value * kernel[weightIndex++]
            }
        }
        return sum
    }
}
