package dev.ferride.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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

    /**
     * What a picker row's text is drawn in: the theme's ink where it reaches 4.5:1 on the surface the row paints
     * (translucent coats composited, [paletteRowSurface]), else the nearest step that does. The letters a filter
     * matched keep this ink and are only bold, so they read exactly as well as the label.
     */
    fun pickerLabel(selected: Boolean, c: WorkbenchColors): Color = readableOn(c.inputForeground, c.paletteRowSurface(selected))

    /** The grey of a description, on the same surface and with the same guarantee as [pickerLabel]. */
    fun pickerSecondary(selected: Boolean, c: WorkbenchColors): Color =
        readableOn(c.descriptionForeground, c.paletteRowSurface(selected))
}
