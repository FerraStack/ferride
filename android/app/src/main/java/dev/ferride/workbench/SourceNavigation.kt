// SPDX-License-Identifier: Apache-2.0
package dev.ferride.workbench

import androidx.compose.runtime.mutableStateListOf
import dev.ferride.core.LspLocation
import dev.ferride.editor.CodeEditorView
import dev.ferride.editor.Cursors
import dev.ferride.editor.EditorModel
import dev.ferride.editor.Sel
import dev.ferride.editor.cursors

/** Server results are untrusted. The workspace backend also confines reads after resolving symlinks. */
internal fun LspLocation.inside(root: String): Boolean {
    if (!root.startsWith('/') || !path.startsWith(root.trimEnd('/') + "/")) return false
    if (path.length > 4096 || path.any { it.isISOControl() || it == '\\' }) return false
    if (path.drop(1).split('/').any { it.isEmpty() || it == "." || it == ".." }) return false
    return startLine >= 0 && endLine >= startLine && startColumn >= 0 && endColumn >= 0 &&
        (startLine < endLine || startColumn <= endColumn)
}

private fun LspLocation.selection(model: EditorModel): Sel? {
    // offsetAt normally clamps. Reject stale ranges instead of opening an unrelated line.
    fun offset(line: Int, column: Int): Int? {
        if (line !in 0 until model.lineCount) return null
        val start = model.lineStart(line)
        if (column !in 0..(model.lineEnd(line) - start)) return null
        val exact = start + column
        if (exact in 1 until model.length && model.textRange(exact - 1, exact + 1).let {
                it.length == 2 && it[0].isHighSurrogate() && it[1].isLowSurrogate()
            }) return null
        return exact
    }
    return Sel(offset(startLine, startColumn) ?: return null, offset(endLine, endColumn) ?: return null)
}

/** Go Back is independent of Back to Last Edit. No copy of the file contents is retained. */
internal class SourceNavigation(private val state: WorkbenchState) {
    private val previous = mutableStateListOf<EditPosition>()
    val canGoBack get() = previous.any { resolve(it) != null }

    fun clear() = previous.clear()

    fun retire(model: EditorModel) {
        previous.removeAll { it.tab.model === model }
    }

    private fun resolve(position: EditPosition): EditorTab? {
        val model = position.tab.model ?: return null
        if (model.isClosed || model.version != position.version) return null
        return state.allTabs.firstOrNull { it === position.tab } ?: state.allTabs.firstOrNull { it.model === model }
    }

    private fun show(tab: EditorTab, position: EditPosition) {
        tab.pendingProblem = null
        tab.pendingLine = null
        tab.pendingReturn = position
        tab.model?.setSelections(position.cursors.all, position.cursors.primary)
        if (!state.sideBarDocked) state.sideBarVisible = false
        state.groups.firstOrNull { tab in it.tabs }?.let { group ->
            state.selectTab(group.tabs.indexOf(tab), group)
        }
    }

    fun back() {
        state.lsp.cancelNavigation()
        while (previous.isNotEmpty()) {
            val entry = previous.removeAt(previous.lastIndex)
            val tab = resolve(entry) ?: continue
            state.lsp.dismissHover()
            state.lsp.dismissCompletion()
            show(tab, entry)
            return
        }
    }

    private fun remember(origin: EditPosition) {
        previous.add(origin)
        if (previous.size > 32) previous.removeAt(0)
    }

    fun jumpToLine(line: Int, column: Int) {
        val tab = state.activeTab ?: return
        val model = tab.model?.takeUnless { it.isClosed } ?: return
        val editor = state.editor ?: return
        val view = editor as? CodeEditorView
        if (view != null && view.model !== model) return
        state.lsp.cancelNavigation()
        val origin = EditPosition(tab, model.version, view?.shownCursors() ?: model.cursors(), view?.captureAnchor())
        editor.goToLine(line, column)
        if (model.cursors() != origin.cursors) remember(origin)
    }

    fun visit(location: LspLocation, valid: () -> Boolean) {
        if (!valid() || !location.inside(state.backend.root)) return
        val from = state.activeTab ?: return
        val source = from.model?.takeUnless { it.isClosed } ?: return
        val view = (state.editor as? CodeEditorView)?.takeIf { it.model === source }
        val origin = EditPosition(from, source.version, view?.shownCursors() ?: source.cursors(), view?.captureAnchor())
        fun existing() = (state.tabs + state.allTabs).firstOrNull {
            it.kind == TabKind.File && it.path == location.path && it.model?.isClosed == false
        }

        fun place(tab: EditorTab): Boolean {
            val model = tab.model ?: return false
            val selection = location.selection(model)
            if (selection == null) {
                state.message = "The destination changed. Ask the language server again."
                return false
            }
            if (source === model && origin.cursors.main == selection) {
                state.message = "Already at this location"
                return false
            }
            from.preview = false
            remember(origin)
            show(tab, EditPosition(tab, model.version, Cursors(listOf(selection), 0), null))
            return true
        }
        existing()?.let { place(it); return }
        state.loadTab(location.path) { loaded ->
            if (!valid() || state.activeTab !== from || source.isClosed || source.version != origin.version) {
                return@loadTab false
            }
            // Another request may have opened the file while this read was in flight.
            existing()?.let { place(it); return@loadTab false }
            place(loaded)
        }
    }
}
