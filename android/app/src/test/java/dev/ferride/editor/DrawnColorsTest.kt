package dev.ferride.editor

import android.app.Activity
import androidx.compose.ui.graphics.toArgb
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.ferride.core.ViewLine
import dev.ferride.theme.BuiltInThemes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.GraphicsMode

/**
 * What the editor draws text in over the selection: [CodeEditorView.drawnColors] is the function
 * `onDraw` takes its colors from, so a view that stops adjusting them fails here.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DrawnColorsTest {
    private fun view(foreground: Int, selection: Int): CodeEditorView {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        return CodeEditorView(activity).apply {
            magnifierEnabled = false
            style = style.copy(foreground = foreground, selection = selection)
        }
    }

    private val line = ViewLine(0, "abcdef", 0, emptyList(), emptyList())

    @Test
    fun theLightThemesFunctionColorOverItsSelectionFillIsDrawnReadable() {
        // 4.10:1 as the theme has it: the case that failed.
        val function = 0xFF7A5C1E.toInt()
        val fill = 0xFFADD6FF.toInt()
        val drawn = view(function, fill).drawnColors(line, Sel(1, 4))
        for (i in 1..3) {
            assertTrue("column $i: ${Contrast.ratio(drawn[i], fill)}", Contrast.ratio(drawn[i], fill) >= Contrast.MIN_TEXT)
        }
        assertEquals("before the selection the color is the token's", function, drawn[0])
        assertEquals("after it too", function, drawn[4])
        assertEquals(function, drawn[5])
    }

    @Test
    fun everyColorOfBothThemesIsReadableWhereTheSelectionCoversIt() {
        for (theme in BuiltInThemes) {
            val fill = theme.editorSelection.toArgb()
            val colors = theme.tokens.values.map { it.toArgb() } + theme.editorForeground.toArgb()
            for (color in colors) {
                val drawn = view(color, fill).drawnColors(line, Sel(0, 6))
                assertTrue(
                    "${if (theme.isDark) "dark" else "light"} ${Integer.toHexString(color)}: ${Contrast.ratio(drawn[0], fill)}",
                    drawn.all { Contrast.ratio(it, fill) >= Contrast.MIN_TEXT },
                )
            }
        }
    }

    @Test
    fun everyCursorsSelectionIsDrawnReadableNotJustThePrimarys() {
        val function = 0xFF7A5C1E.toInt()
        val fill = 0xFFADD6FF.toInt()
        val drawn = view(function, fill).drawnColors(line, listOf(Sel(0, 2), Sel.caret(3), Sel(4, 6)))
        for (i in listOf(0, 1, 4, 5)) {
            assertTrue("column $i: ${Contrast.ratio(drawn[i], fill)}", Contrast.ratio(drawn[i], fill) >= Contrast.MIN_TEXT)
        }
        assertEquals(function, drawn[2])
        assertEquals(function, drawn[3])
    }

    @Test
    fun withoutASelectionNothingIsAdjusted() {
        val function = 0xFF7A5C1E.toInt()
        val drawn = view(function, 0xFFADD6FF.toInt()).drawnColors(line, Sel.caret(2))
        assertTrue(drawn.all { it == function })
    }
}
