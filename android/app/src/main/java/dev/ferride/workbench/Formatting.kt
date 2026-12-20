package dev.ferride.workbench

import dev.ferride.core.LspTextEdit
import dev.ferride.core.RangeReplacement
import dev.ferride.editor.EditorModel

/** Resolve a TextEdit[] against the original snapshot. Null rejects the entire response. */
internal fun EditorModel.formattingPlan(edits: List<LspTextEdit>): List<RangeReplacement>? {
    val lines = lineCount
    fun offset(line: Int, column: Int): Int? {
        if (line == lines && column == 0) return length // Some formatters use (last line + 1, 0) for EOF.
        if (line !in 0 until lines || column < 0) return null
        val start = lineStart(line)
        // LSP clamps oversized columns to EOL. A split surrogate must never round to a neighbour.
        val col = minOf(column, lineEnd(line) - start)
        return (start + col).takeIf { offsetAt(line, col) == it }
    }
    val sorted = edits.map { e ->
        if (e.startLine > e.endLine || (e.startLine == e.endLine && e.startColumn > e.endColumn)) return null
        val a = offset(e.startLine, e.startColumn) ?: return null
        val b = offset(e.endLine, e.endColumn) ?: return null
        RangeReplacement(a, b, e.newText)
    }.sortedBy { it.start }

    // The spec allows several inserts in array order followed by one replace at the same start.
    // Check for overlap before dropping no-ops, including replacements identical to the source.
    val plan = mutableListOf<RangeReplacement>()
    var i = 0
    var end = 0
    while (i < sorted.size) {
        val start = sorted[i].start
        val text = StringBuilder()
        do {
            val edit = sorted[i++]
            if (start < end || edit.end < start) return null
            text.append(edit.text)
            end = edit.end
        } while (i < sorted.size && sorted[i].start == start)
        val replacement = normalizeEol(text.toString())
        if (replacement != textRange(start, end)) plan += RangeReplacement(start, end, replacement)
    }
    return plan
}
