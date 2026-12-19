package dev.ferride.workbench

import dev.ferride.editor.CodeEditorView
import dev.ferride.editor.Sel

private const val MAX_SOURCE = 12_000

/** This is a snapshot, not a live range. It expires on any edit or when the tab changes. */
internal data class ChatTarget(
    val tab: EditorTab,
    val version: Long,
    val range: Sel,
    val original: String,
    val language: String,
    val line: Int,
    val wholeFile: Boolean,
    val beforeLine: Boolean,
    val afterLine: Boolean,
) {
    /** Separate a new block from existing code. Never alter inline or selected text. */
    fun prepare(replacement: String): ChatEdit {
        val block = when {
            '\n' !in replacement -> replacement
            beforeLine && !replacement.endsWith('\n') -> "$replacement\n"
            afterLine && !replacement.startsWith('\n') -> "\n$replacement"
            else -> replacement
        }
        return ChatEdit(this, block)
    }

    val label: String get() = when {
        wholeFile -> "File · ${tab.name}"
        range.isEmpty -> "Cursor · ${tab.name}:$line"
        else -> "Selection · ${tab.name}:$line"
    }

    fun current(state: WorkbenchState): Boolean {
        val model = tab.model ?: return false
        return state.activeTab === tab && !model.isClosed && model.version == version &&
            range.end <= model.length && model.textRange(range.start, range.end) == original
    }

    fun prompt(question: String): String {
        if (original.isEmpty()) return question
        return "$question\n\n$language source (${original.length} UTF-16 units):\n$original"
    }
}

internal fun WorkbenchState.captureCode(file: Boolean = false): ChatTarget? {
    val tab = activeTab?.takeIf { it.kind == TabKind.File } ?: return null
    val model = tab.model?.takeUnless { it.isClosed } ?: return null
    val view = (editor as? CodeEditorView)?.takeIf { it.model === model }
    val range = if (file) Sel(0, model.length) else view?.shownCursors()?.main ?: model.selection
    if (range.start < 0 || range.end > model.length || range.end - range.start > MAX_SOURCE) return null
    val line = model.lineOfOffset(range.start)
    val insertAtBoundary = range.isEmpty && !file && model.lineStart(line) < model.lineEnd(line)
    return ChatTarget(
        tab, model.version, range, model.textRange(range.start, range.end),
        model.language ?: "text", line + 1, file,
        beforeLine = insertAtBoundary && range.start == model.lineStart(line),
        afterLine = insertAtBoundary && range.start == model.lineEnd(line),
    )
}

internal data class ReplySection(val text: String, val language: String? = null, val complete: Boolean = true)

/** A fence must occupy its own line. A Rust doc example or a string literal can contain backticks. */
internal fun replySections(raw: String): List<ReplySection> {
    val sections = mutableListOf<ReplySection>()
    val body = StringBuilder()
    var language: String? = null
    val marker = "```"
    fun finish(closed: Boolean) {
        val text = body.toString().removeSuffix("\n")
        if (language != null || text.isNotBlank()) sections += ReplySection(text, language, closed)
        body.setLength(0)
    }
    for (line in raw.replace("\r\n", "\n").split('\n')) {
        val trimmed = line.trim()
        when {
            language != null && trimmed == marker -> {
                finish(true)
                language = null
            }
            language == null && trimmed.startsWith(marker) && sections.size < 64 -> {
                val tag = trimmed.removePrefix(marker).trim()
                if (tag.length <= 36 && tag.all { it.isLetterOrDigit() || it in ".-+#_" }) {
                    finish(true)
                    language = tag
                } else body.appendLine(line)
            }
            else -> body.appendLine(line)
        }
    }
    finish(language == null)
    return sections
}

/** Only a single complete fenced block can enter the review. Never interpret shell commands or patches. */
internal fun codeProposal(raw: String, original: String): String? {
    val reply = replySections(raw)
    val block = reply.singleOrNull { it.language != null } ?: return null
    if (!block.complete || block.language.orEmpty().lowercase() in setOf("diff", "patch")) return null
    if (block.text.lineSequence().any { it.trimStart().startsWith("```") }) return null
    if (reply.any { it.language == null && "```" in it.text }) return null
    val result = block.text + if (original.endsWith('\n')) "\n" else ""
    if (result.isBlank() || result.length > 16_384 || result == original.replace("\r\n", "\n")) return null
    if (result.any { (it.isISOControl() && it != '\n' && it != '\t') || it in '\u202a'..'\u202e' ||
            it in '\u2066'..'\u2069' || it == '\u200e' || it == '\u200f' }) return null
    return result
}

internal data class ChatEdit(val target: ChatTarget, val replacement: String)

/** A short-lived Undo action may only affect the exact edit shown in the message. */
internal class AppliedChatEdit(private val tab: EditorTab, private val version: Long) {
    fun available(state: WorkbenchState): Boolean {
        if (state.appliedChatEdit !== this || state.activeTab !== tab) return false
        val model = tab.model ?: return false
        val view = state.editor ?: return false
        return !model.isClosed && model.version == version && model.canUndo &&
            (view !is CodeEditorView || view.model === model)
    }

    fun undo(state: WorkbenchState) {
        if (!available(state)) return
        state.message = null
        state.editor?.undo()
    }
}

internal fun WorkbenchState.applyChatEdit(change: ChatEdit): Boolean {
    val target = change.target
    if (!target.current(this)) return false
    val view = editor ?: return false
    val model = target.tab.model ?: return false
    if (view is CodeEditorView && view.model !== model) return false
    view.endSnippet()
    model.sealUndoGroup()
    view.replaceRange(target.range.start, target.range.end, model.normalizeEol(change.replacement))
    model.sealUndoGroup()
    editorFocusPending = true
    message = "Local edit applied"
    appliedChatEdit = AppliedChatEdit(target.tab, model.version)
    return true
}
