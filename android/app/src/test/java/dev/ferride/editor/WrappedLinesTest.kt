package dev.ferride.editor

import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class WrappedLinesTest {
    private val measured = mutableListOf<String>()

    private fun rows(source: String, old: WrappedLines? = null, width: Float = 11f): WrappedLines {
        measured.clear()
        return wrapLines(source, (old?.version ?: 0L) + 1, width, old) { line, w ->
            measured += line
            val breaks = (0 until line.length.coerceAtLeast(1) step w.toInt()).toList().toIntArray()
            breaks to line.takeWhile { it == ' ' }.length.toFloat()
        }
    }

    @Test fun typingInALargeFileOnlyMeasuresTheEditedLine() {
        val source = (1..6000).joinToString("\n") { "    // value $it" }
        val first = rows(source)
        assertEquals(6000, measured.size)
        val second = rows(source.replace("value 3000", "value changed here"), first)
        assertEquals(listOf("    // value changed here"), measured)
        assertSame(first.breaks[5999], second.breaks[5999])
        assertSame(first.texts[0], second.texts[0])
        assertEquals(2L, second.version)
        assertEquals(first.rowStart.last() + 1, second.rowStart.last())
    }

    @Test fun insertingOrRemovingLinesReusesShiftedRowsAndRebuildsOffsets() {
        val a = "one\r\n  two is very long\r\n🚀\r\n"
        val b = "one\r\nextra\r\nand more\r\n  two is very long\r\n🚀\r\n"
        val first = rows(a)
        val second = rows(b, first)
        assertEquals(listOf("extra", "and more"), measured)
        assertSame(first.breaks[1], second.breaks[3])
        assertEquals(2f, second.indent[3], 0f)
        assertArrayEquals(intArrayOf(0, 1, 2, 3, 5, 6, 7), second.rowStart)
        val undone = rows(a, second)
        assertEquals(emptyList<String>(), measured)
        assertArrayEquals(first.rowStart, undone.rowStart)
        assertEquals(listOf("one", "  two is very long", "🚀", ""), undone.texts)
        rows(a, undone, width = 17f)
        assertEquals(undone.texts, measured)
    }

    @Test fun repeatedLinesAndDisjointEditsMatchFreshLayout() {
        val random = Random(42)
        val parts = listOf("", "a", "  ", "🚀", "\tlong line with a tab", " x", "e\u0301", "\r", "a\rb")
        var old = rows("")
        repeat(200) {
            val source = (0..random.nextInt(25)).joinToString(if (random.nextBoolean()) "\n" else "\r\n") {
                parts.random(random)
            }
            val width = if (random.nextInt(4) == 0) 6f else 11f
            val updated = rows(source, old, width)
            val fresh = rows(source, width = width)
            assertEquals(source.split('\n').map { it.removeSuffix("\r") }, updated.texts)
            assertArrayEquals(fresh.rowStart, updated.rowStart)
            assertArrayEquals(fresh.indent, updated.indent, 0f)
            fresh.breaks.forEachIndexed { i, expected -> assertArrayEquals(expected, updated.breaks[i]) }
            old = updated
        }
    }
}
