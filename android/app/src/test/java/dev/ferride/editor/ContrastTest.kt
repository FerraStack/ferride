package dev.ferride.editor

import androidx.compose.ui.graphics.toArgb
import dev.ferride.theme.BuiltInThemes
import dev.ferride.theme.DarkModern
import dev.ferride.theme.LightModern
import dev.ferride.ui.RowColors
import dev.ferride.ui.paletteRowSurface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The colors snippets put on a selection fill (placeholders, picker rows, popup rows) read at 4.5:1 or more. */
class ContrastTest {
    private fun ratio(fg: androidx.compose.ui.graphics.Color, bg: androidx.compose.ui.graphics.Color) =
        Contrast.ratio(fg.toArgb(), bg.toArgb())

    @Test
    fun theRatioMatchesTheWcagDefinition() {
        assertEquals(21.0, Contrast.ratio(0xFFFFFFFF.toInt(), 0xFF000000.toInt()), 0.001)
        assertEquals(1.0, Contrast.ratio(0xFF336699.toInt(), 0xFF336699.toInt()), 0.001)
        // The light theme's function color on its selection fill: 4.10, the case that failed.
        assertEquals(4.10, Contrast.ratio(0xFF7A5C1E.toInt(), 0xFFADD6FF.toInt()), 0.01)
    }

    @Test
    fun aColorThatAlreadyReadsIsLeftAlone() {
        val ok = 0xFF3B3B3B.toInt()
        assertEquals(ok, Contrast.readable(ok, 0xFFADD6FF.toInt()))
    }

    @Test
    fun aColorThatDoesNotReadMovesTowardTheReadableEndKeepingItsHue() {
        val fill = 0xFFADD6FF.toInt()
        val fixed = Contrast.readable(0xFF7A5C1E.toInt(), fill)
        assertTrue("4.5:1 on the light fill", Contrast.ratio(fixed, fill) >= 4.5)
        // Darker, still brownish: red >= green >= blue.
        val r = (fixed shr 16) and 0xFF
        val g = (fixed shr 8) and 0xFF
        val b = fixed and 0xFF
        assertTrue(r >= g && g >= b)
        val dark = 0xFF264F78.toInt()
        val lifted = Contrast.readable(0xFF1F3FD1.toInt(), dark)
        assertTrue("4.5:1 on the dark fill", Contrast.ratio(lifted, dark) >= 4.5)
    }

    @Test
    fun everySyntaxColorOfBothThemesReadsOnItsSelectionFill() {
        for (theme in BuiltInThemes) {
            val fill = theme.editorSelection.toArgb()
            val colors = theme.tokens.map { (kind, color) -> kind.name to color } + ("foreground" to theme.editorForeground)
            for ((kind, color) in colors) {
                val shown = Contrast.readable(color.toArgb(), fill)
                assertTrue(
                    "${if (theme.isDark) "dark" else "light"} $kind over the selection: ${Contrast.ratio(shown, fill)}",
                    Contrast.ratio(shown, fill) >= Contrast.MIN_TEXT,
                )
            }
        }
    }

    // The rows are tested where they are resolved: RowColors is what EditorArea's completion popup and
    // CommandPalette's rows draw with, so an old rendering put back into it fails here.

    private fun assertReads(what: String, fg: androidx.compose.ui.graphics.Color, bg: androidx.compose.ui.graphics.Color) {
        assertEquals("$what is drawn opaque (a dimmed color is not what the ratio below measures)", 1f, fg.alpha, 0f)
        assertTrue("$what: ${ratio(fg, bg)}", ratio(fg, bg) >= Contrast.MIN_TEXT)
    }

    @Test
    fun everyRowTextOfThePopupAndThePickerReadsOnItsFillInBothThemes() {
        for (c in listOf(DarkModern, LightModern)) {
            val name = if (c.isDark) "dark" else "light"
            for (selected in listOf(true, false)) {
                val row = if (selected) "selected" else "plain"
                val popupFill = RowColors.completionBackground(selected, c)
                assertReads("$name $row popup label", RowColors.completionLabel(selected, c), popupFill)
                assertReads("$name $row popup detail", RowColors.completionDetail(selected, c), popupFill)
                // The surface the picker row paints, translucent coats composited (what its ink is chosen for).
                val pickerFill = c.paletteRowSurface(selected)
                assertReads("$name $row picker label", RowColors.pickerLabel(selected, c), pickerFill)
                assertReads("$name $row picker description", RowColors.pickerSecondary(selected, c), pickerFill)
            }
        }
    }
}
