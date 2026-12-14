package com.classradar.app

import com.classradar.app.core.ConvolutionKernelReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConvolutionKernelReadingTest {
    private val matrix = """{"kernel":[[-100,-3,-2],[-1,0,1],[2,3,100]]}"""
    private val coefficients = listOf(-100, -3, -2, -1, 0, 1, 2, 3, 100)

    @Test
    fun readsMatrixInDisplayOrderIncludingCoefficientLimits() {
        assertEquals(coefficients, ConvolutionKernelReading.parse(matrix))
    }

    @Test
    fun acceptsJsonFenceAndProseWrappingFromVisionModel() {
        for (reply in listOf(
            "  ```json\n$matrix\n```  ",
            "识别结果：$matrix",
            "$matrix 附加说明",
            "这是板书中的\"卷积核\"：\n```json\n$matrix\n```\n请核对负号。"
        )) {
            assertEquals(reply, coefficients, ConvolutionKernelReading.parse(reply))
        }
    }

    @Test
    fun acceptsStringifiedUnicodeMinusWholeFloatsAndFlatArrays() {
        val withStringsAndMinus = """{"kernel":[["-100","−3","–2"],["—1",0,"+1"],[2.0," 3 ",100.0]]}"""
        assertEquals(coefficients, ConvolutionKernelReading.parse(withStringsAndMinus))

        val flat = """{"kernel":[-100,-3,-2,-1,0,1,2,3,100]}"""
        assertEquals(coefficients, ConvolutionKernelReading.parse(flat))
    }

    @Test
    fun acceptsAlternateKeysBareArrayAndLatexOrPlainTextMatrices() {
        assertEquals(coefficients, ConvolutionKernelReading.parse("""{"matrix":[[-100,-3,-2],[-1,0,1],[2,3,100]]}"""))
        assertEquals(coefficients, ConvolutionKernelReading.parse("""{"weights":[[-100,-3,-2],[-1,0,1],[2,3,100]]}"""))
        assertEquals(coefficients, ConvolutionKernelReading.parse("""{"filter":[[-100,-3,-2],[-1,0,1],[2,3,100]]}"""))
        assertEquals(coefficients, ConvolutionKernelReading.parse("[[-100,-3,-2],[-1,0,1],[2,3,100]]"))

        val latex = """
            板书矩阵如下：
            $$
            K = \begin{bmatrix}
            -100 & -3 & -2 \\
            −1 & 0 & 1 \\
            2 & 3 & 100
            \end{bmatrix}
            $$
        """.trimIndent()
        assertEquals(coefficients, ConvolutionKernelReading.parse(latex))

        val plain = """
            [ -100, -3, -2 ]
            [ -1, 0, 1 ]
            [ 2, 3, 100 ]
        """.trimIndent()
        assertEquals(coefficients, ConvolutionKernelReading.parse(plain))
    }

    @Test
    fun missingOrUnreadableKernelHasNoResult() {
        for (reply in listOf(
            "",
            "null",
            "{}",
            """{"kernel":null}""",
            """{"kernel":null} 说明：旁边的 3×3 像素块为 [[0,0,0],[0,1,0],[0,0,0]]"""
        )) {
            assertNull(reply, ConvolutionKernelReading.parse(reply))
        }
    }

    @Test
    fun rejectsWrongNumberOfRowsAndMalformedRows() {
        for (rows in listOf(
            "[[0,0,0],[0,0,0]]",
            "[[0,0,0],[0,0,0],[0,0,0],[0,0,0]]",
            "[[0,0,0],1,[0,0,0]]",
            "[[0,0,0],[0,0],[0,0,0]]",
            "[[0,0,0],[0,0,0,0],[0,0,0]]"
        )) {
            assertNull(rows, ConvolutionKernelReading.parse("""{"kernel":$rows}"""))
        }
    }

    @Test
    fun rejectsNonIntegerStringFractionsBooleansAndOutOfRangeCoefficients() {
        for (invalid in listOf("0.5", "\"1a\"", "null", "true", "-101", "101", "4294967297")) {
            val reply = """{"kernel":[[0,0,0],[0,$invalid,0],[0,0,0]]}"""
            assertNull(reply, ConvolutionKernelReading.parse(reply))
        }
    }

    @Test
    fun rejectsConflictingMultipleKernelsAndFourRowPlainMatrix() {
        val conflicting = """{"kernel":[[0,0,0],[0,1,0],[0,0,0]]} {"kernel":[[0,0,0],[0,2,0],[0,0,0]]}"""
        assertNull(conflicting, ConvolutionKernelReading.parse(conflicting))

        val fourRows = """
            0 1 0
            1 2 1
            0 1 0
            1 0 1
        """.trimIndent()
        assertNull(fourRows, ConvolutionKernelReading.parse(fourRows))
    }
}
