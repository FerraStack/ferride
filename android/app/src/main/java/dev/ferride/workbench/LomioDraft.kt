package dev.ferride.workbench

import dev.ferride.editor.CodeEditorView

// Lomio accepts at most 6,000 UTF-8 bytes via LaunchIntents. Avoid silently truncating code.
private const val SHARE_BYTES = 6_000
private const val EXPLAIN_PREFIX = "Explain this code:\n\n"

internal fun WorkbenchState.previewExplanation() {
    val tab = activeTab ?: return
    val model = tab.model?.takeUnless { it.isClosed } ?: return
    if (tab.kind != TabKind.File) return
    val view = (editor as? CodeEditorView)?.takeIf { it.model === model }
    val selection = view?.shownCursors()?.main ?: model.selection
    if (selection.start == selection.end) {
        message = "Select code to explain first."
        return
    }
    if (selection.end - selection.start > SHARE_BYTES) {
        message = "Select a smaller block of code for Lomio."
        return
    }
    val code = model.textRange(selection.start, selection.end)
    if (code.isBlank()) {
        message = "Select code to explain first."
        return
    }
    val draft = EXPLAIN_PREFIX + code
    if (draft.toByteArray(Charsets.UTF_8).size > SHARE_BYTES) {
        message = "Select a smaller block of code for Lomio."
        return
    }
    view?.hideSelectionControls()
    explanationDraft = draft
}
