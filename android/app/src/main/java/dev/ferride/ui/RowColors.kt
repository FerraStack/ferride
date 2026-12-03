package dev.ferride.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ferride.editor.Contrast
import dev.ferride.theme.WorkbenchColors

/** The smallest height of a row that is tapped (Material and Android accessibility guidance). */
internal val MinTouchTarget: Dp = 48.dp

/**
 * The colors of the rows of the completion popup (snippets, choices and server items) and of the
 * quick pick (Insert Snippet), resolved in one place: the composables draw with exactly these, and
 * the tests read what is drawn from here (text on a selected row keeps 4.5:1 and is not dimmed).
 */
internal object RowColors {
    fun completionBackground(selected: Boolean, c: WorkbenchColors): Color =
        if (selected) c.menuSelectionBackground else c.menuBackground

    fun completionLabel(selected: Boolean, c: WorkbenchColors): Color =
        if (selected) c.menuSelectionForeground else c.menuForeground

    /** Full strength on the selected row: a dimmed foreground falls under 4.5:1 on the blue fill. */
    fun completionDetail(selected: Boolean, c: WorkbenchColors): Color =
        if (selected) c.menuSelectionForeground else c.descriptionForeground

    fun pickerBackground(selected: Boolean, c: WorkbenchColors): Color =
        if (selected) c.listActiveSelectionBackground else c.quickInputBackground

    fun pickerLabel(c: WorkbenchColors): Color = c.inputForeground

    /**
     * The ink of the letters a filter matched (drawn bold): the theme's focus blue where it reads on the
     * row's fill at 4.5:1, else the nearest color of its hue that does ([Contrast.readable]). The dark
     * theme's blue on its selection fill is 3.56:1 as it comes.
     */
    fun pickerMatch(selected: Boolean, c: WorkbenchColors): Color =
        Color(Contrast.readable(c.focusBorder.toArgb(), pickerBackground(selected, c).toArgb()))

    /** The grey of a description is for the plain row: on the selection fill it is under 4.5:1 in both themes. */
    fun pickerSecondary(selected: Boolean, c: WorkbenchColors): Color =
        if (selected) c.inputForeground else c.descriptionForeground
}
