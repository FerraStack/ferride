package dev.ferride.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.text.TextLayoutResult

/** The text layout of a node that shows text (to ask whether it was cut, ellipsized or wrapped). */
internal fun SemanticsNodeInteraction.textLayout(): TextLayoutResult {
    val out = mutableListOf<TextLayoutResult>()
    fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out)
    return out.first()
}

/**
 * The node is on screen and whole: displayed, its box inside [root] on every side, and, if it shows
 * text, one that is neither ellipsized nor cut by its width.
 */
internal fun SemanticsNodeInteraction.assertWhole(root: SemanticsNodeInteraction, text: Boolean = true) {
    assertIsDisplayed()
    val b = getBoundsInRoot()
    val r = root.getBoundsInRoot()
    check(b.left >= r.left && b.top >= r.top && b.right <= r.right && b.bottom <= r.bottom) {
        "outside the window: $b in $r"
    }
    if (text) {
        // Measured from the text ranges: every character is on a line that is neither ellipsized nor
        // wider than the node (`didOverflowWidth` alone flags a fractional-pixel rounding).
        val layout = textLayout()
        val last = layout.lineCount - 1
        val shown = layout.getLineEnd(last, visibleEnd = true)
        val full = layout.layoutInput.text.length
        val ellipsized = (0..last).any { layout.isLineEllipsized(it) }
        val widest = (0..last).maxOf { layout.getLineRight(it) }
        check(!ellipsized && !layout.didOverflowHeight && shown == full && widest <= layout.size.width + 0.5f) {
            "text is cut: ${layout.layoutInput.text} (shown $shown of $full, ellipsized $ellipsized, " +
                "widest line $widest in ${layout.size}, bounds $b)"
        }
    }
}

/** A table with [cols] columns: headers `Col00`…, a row of `value00`… and a row whose first cell is long. */
internal fun wideTableMarkdown(cols: Int = 24): String {
    fun row(f: (Int) -> String) = (0 until cols).joinToString(" | ", "| ", " |") { f(it) }
    return listOf(
        "# Wide table", "",
        row { "Col%02d".format(it) },
        row { "---" },
        row { "value%02d".format(it) },
        row { if (it == 0) WIDE_TABLE_LONG_CELL else "x%02d".format(it) },
    ).joinToString("\n") + "\n"
}

internal const val WIDE_TABLE_LONG_CELL = "A long explanation that has to wrap inside its own column instead of squeezing every other column"
