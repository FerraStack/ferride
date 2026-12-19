package dev.ferride.workbench

import dev.ferride.core.LspQuickFix
import dev.ferride.editor.CodeEditorView
import dev.ferride.editor.EditorModel
import dev.ferride.editor.Sel

/** A proposal is valid only in this buffer at the revision the user inspected. */
internal data class FixPreview(
    val tab: EditorTab,
    val version: Long,
    val range: Sel,
    val original: String,
    val replacement: String,
    val title: String,
    val before: String = original,
    val after: String = replacement,
    val position: String? = null,
)

internal fun Diagnostic.isCurrentFor(model: EditorModel) =
    documentVersion == null || documentVersion == model.version.toInt()

/** LSP coordinates are UTF-16. Never snap an invalid position into a nearby edit. */
private fun EditorModel.exactOffset(line: Int, column: Int): Int? {
    if (line !in 0 until lineCount || column < 0) return null
    val start = lineStart(line)
    if (column > lineEnd(line) - start) return null
    val offset = start + column
    if (offset != start && graphemeAfter(graphemeBefore(offset)) != offset) return null
    return offset
}

private fun String.canPreview(): Boolean = length <= 1024 && count { it == '\n' } <= 12 &&
    none { (it.isISOControl() && it !in "\n\r\t") || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' } &&
    '\r' !in replace("\r\n", "")

/** Show the surrounding source for insertions and deletions, including fixes on a different line. */
internal fun LspQuickFix.previewIn(tab: EditorTab): FixPreview? {
    val model = tab.model?.takeUnless { it.isClosed } ?: return null
    val start = model.exactOffset(edit.startLine, edit.startColumn) ?: return null
    val end = model.exactOffset(edit.endLine, edit.endColumn) ?: return null
    if (end < start || !title.canPreview() || !edit.newText.canPreview()) return null
    val lineStart = model.lineStart(edit.startLine)
    val lineEnd = model.lineEnd(edit.endLine)
    if (lineEnd - lineStart > 1024) return null
    val original = model.textRange(start, end)
    if (original == edit.newText) return null
    val before = model.textRange(lineStart, lineEnd)
    val after = before.replaceRange(start - lineStart, end - lineStart, edit.newText)
    if (!before.canPreview() || !after.canPreview()) return null
    return FixPreview(
        tab, model.version, Sel(start, end), original, edit.newText, title,
        before, after, "LSP · ${edit.startLine + 1}:${edit.startColumn + 1}",
    )
}

internal fun Diagnostic.rangeIn(model: EditorModel): Sel {
    val start = model.offsetAt(line.coerceAtLeast(0), startColumn.coerceAtLeast(0))
    val end = model.offsetAt(endLine.coerceAtLeast(0), endColumn.coerceAtLeast(0))
    return Sel(start, end.coerceAtLeast(start))
}

internal fun WorkbenchState.problemAtCaret(): Diagnostic? {
    val tab = activeTab ?: return null
    val model = tab.model?.takeUnless { it.isClosed } ?: return null
    val problems = diagnostics[tab.path] ?: return null
    tab.revision
    val caret = (editor as? CodeEditorView)?.takeIf { it.model === model }?.shownSelection()?.head
        ?: model.selection.head
    val row = model.lineOfOffset(caret)
    val column = caret - model.lineStart(row)
    return problems.asSequence().filter {
        row in it.line..it.endLine && it.isCurrentFor(model) && (row > it.line || column >= it.startColumn) &&
            (row < it.endLine || column <= it.endColumn)
    }.minByOrNull { it.severity }
}

/** Only propose a local spelling change when exactly one declaration is one edit away. */
internal fun spellingCandidate(word: String, names: Sequence<String>): String? {
    if (word.length !in 3..128 || !word.all { it == '_' || it.isLetterOrDigit() }) return null
    var match: String? = null
    for (name in names) {
        if (name == word) return null
        if (name == match || kotlin.math.abs(name.length - word.length) > 1) continue
        if (!name.all { it == '_' || it.isLetterOrDigit() }) continue
        val short = if (word.length <= name.length) word else name
        val long = if (word.length <= name.length) name else word
        val i = short.indices.firstOrNull { short[it] != long[it] } ?: short.length
        val next = if (short.length == long.length) i + 1 else i
        if (!short.regionMatches(next, long, i + 1, short.length - next)) continue
        if (match != null) return null
        match = name
    }
    return match
}

internal fun WorkbenchState.spellingFix(tab: EditorTab, problem: Diagnostic): FixPreview? {
    val model = tab.model?.takeIf { !it.isClosed } ?: return null
    if (tab !== activeTab || !problem.isCurrentFor(model) || problem !in diagnostics[tab.path].orEmpty()) return null
    if (problem.code !in setOf("E0425", "2304", "2552", "unresolved_reference", "reportUndefinedVariable") &&
        !unresolved.containsMatchIn(problem.message)
    ) return null
    val range = problem.rangeIn(model)
    if (range.end - range.start !in 3..128 || problem.line != problem.endLine) return null
    if (model.wordAt(range.start) != range) return null
    val word = model.textRange(range.start, range.end)
    val replacement = spellingCandidate(word, symbolsFor(model).asSequence().map { it.name }) ?: return null
    return FixPreview(tab, model.version, range, word, replacement, "Use local symbol ‘$replacement’")
}

private val unresolved = Regex("cannot find|unresolved (reference|name)|undefined (name|variable)|not defined", RegexOption.IGNORE_CASE)

internal fun WorkbenchState.applyFix(preview: FixPreview, problem: Diagnostic): Boolean {
    val model = preview.tab.model ?: return false
    val view = editor ?: return false
    if (activeTab !== preview.tab || model.isClosed || model.version != preview.version) return false
    if (view is CodeEditorView && view.model !== model) return false
    if (!problem.isCurrentFor(model) || problem !in diagnostics[preview.tab.path].orEmpty()) return false
    val range = preview.range
    if (range.end > model.length || model.textRange(range.start, range.end) != preview.original) return false
    view.endSnippet()
    view.replaceRange(range.start, range.end, preview.replacement)
    return true
}
