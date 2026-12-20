package dev.ferride.editor

import android.os.Handler
import android.os.Looper
import dev.ferride.core.Document
import dev.ferride.core.DocumentListener
import dev.ferride.core.DocumentSymbol
import dev.ferride.core.RangeReplacement
import dev.ferride.core.SelectionRange
import dev.ferride.core.ViewLine

/** A selection in UTF-16 offsets. */
data class Sel(val anchor: Int, val head: Int) {
    val start: Int get() = minOf(anchor, head)
    val end: Int get() = maxOf(anchor, head)
    val isEmpty: Boolean get() = anchor == head

    companion object {
        fun caret(pos: Int) = Sel(pos, pos)
    }
}

/** Every cursor of an editor: [all] selections, sorted by position, and which one is [primary]. */
data class Cursors(val all: List<Sel>, val primary: Int) {
    val main: Sel get() = all[primary]
}

/** The document's cursors as they are now. */
fun EditorModel.cursors(): Cursors {
    val all = selections
    return Cursors(all, primaryIndex.coerceIn(0, all.lastIndex))
}

/**
 * What [CodeEditorView] needs from a document. All offsets are UTF-16 code
 * units, like Android's `String` and `InputConnection`.
 *
 * [RustEditorModel] is the real implementation (Rust buffer + tree-sitter via
 * UniFFI). [FakeEditorModel] is pure Kotlin, for Compose previews and JVM
 * screenshot tests where the native library can't be loaded.
 */
interface EditorModel {
    val fileName: String
    /**
     * VS Code language id of the active grammar (`null` = Plain Text).
     * Setting it is Change Language Mode: an unknown id means plain text.
     */
    var language: String?
    /** Re-detects the language from the file name and `#!` line ("Auto Detect"). */
    fun detectLanguage(): String?

    /**
     * Outline symbols in document order (pre-order), each with its parent's
     * index (-1 for top level); empty without a grammar.
     */
    fun symbols(): List<DocumentSymbol> = emptyList()
    /** Bumped by every content change. */
    val version: Long
    /** Bumped whenever syntax highlighting or symbols update (including background reparses). */
    val syntaxVersion: Long get() = version
    /** Called on the main thread when a background syntax reparse completes. */
    var onSyntaxUpdated: (() -> Unit)?
        get() = null
        set(_) {}
    val lineCount: Int
    val length: Int
    val isDirty: Boolean
    /** The primary selection (the IME, scrolling and single-cursor actions follow it). */
    var selection: Sel
    /** All selections, sorted by position (multi-cursor); contains [selection]. */
    val selections: List<Sel>
    /** Index of [selection] in [selections]. */
    val primaryIndex: Int
    /** Replaces all selections; overlapping ones merge. [primary] indexes into [sels]. */
    fun setSelections(sels: List<Sel>, primary: Int)
    /**
     * Sets the cursors the edit just made leaves, for Redo to restore; [setSelections] alone leaves Redo the
     * cursors that edit started with. Call it only right after an edit that recorded a step.
     */
    fun setSelectionsAfterEdit(sels: List<Sel>, primary: Int) = setSelections(sels, primary)
    val canUndo: Boolean
    val canRedo: Boolean

    fun text(): String
    fun viewport(firstLine: Int, count: Int): List<ViewLine>
    fun lineOfOffset(offset: Int): Int
    fun lineStart(line: Int): Int
    /** End of [line] before its terminator. */
    fun lineEnd(line: Int): Int
    fun offsetAt(line: Int, column: Int): Int
    fun textRange(start: Int, end: Int): String
    fun wordAt(offset: Int): Sel

    /**
     * Grapheme cluster boundaries (cursor Left/Right): never inside an emoji
     * sequence, a flag, `e` + combining accent or `\r\n`.
     */
    fun graphemeBefore(offset: Int): Int
    fun graphemeAfter(offset: Int): Int

    /**
     * Replaces [start]..[end]; `typing` edits are coalesced for undo. Returns
     * where the inserted text ends (it may differ from `start + text.length`:
     * line endings are normalized to the file's and CRLF pairs are never split).
     */
    fun replace(start: Int, end: Int, text: String, typing: Boolean): Int
    /** All ranges use pre-edit UTF-16 offsets. Reject the whole batch on failure, otherwise record one undo step. */
    fun replaceBatch(edits: List<RangeReplacement>): Boolean
    /**
     * Like [replace], as a follow-up of the edit just made: it joins that edit's
     * undo step, so one Undo (and one Redo) covers both (a snippet's mirrored copies).
     */
    fun replaceJoined(start: Int, end: Int, text: String): Int
    /**
     * [replaceJoined] for several ranges in one call and one step: each of [ranges] (offsets before the
     * batch; none overlaps another, but ranges empty at one offset take their copies there in turn) takes
     * [text]. Returns the length [text] takes in the document. Refused, and changing nothing, otherwise.
     */
    fun replaceEachJoined(ranges: List<Sel>, text: String): Int
    /**
     * Sets the selection as the one the edit just made (and the edits joined to it) leaves: Redo of
     * that step restores it, where [selection] alone would be forgotten by the next Undo/Redo.
     */
    fun setSelectionAfterEdit(sel: Sel)
    /** Types at every selection (multi-cursor ready). */
    fun insert(text: String, typing: Boolean)
    /**
     * Multi-cursor IME input: at every selection, replaces the selection plus
     * [before] code points before and [after] after it, each cursor over its
     * own text, with [text].
     */
    fun replaceCodePointsAroundSelections(before: Int, after: Int, text: String, typing: Boolean)
    /** [before]/[after] UTF-16 units around every selection go, the selected text stays. */
    fun deleteAroundSelections(before: Int, after: Int)
    /** [deleteAroundSelections] counting code points, each cursor over its own text (the keyboard's deletions). */
    fun deleteCodePointsAroundSelections(before: Int, after: Int)
    /** One of [texts] replaces each selection, in document order; as many texts as selections. One undo step. */
    fun insertEach(texts: List<String>)
    /** Deletes [ranges] (any order, overlaps allowed) as one undo step; the cursors move with the text. */
    fun deleteRanges(ranges: List<Sel>)
    /** [text] with the file's line endings: what an edit would really insert. */
    fun normalizeEol(text: String): String
    /** Newline with auto-indent. */
    fun newline()
    fun backspace()
    fun deleteForward()
    fun undo(): Boolean
    fun redo(): Boolean
    fun sealUndoGroup()
    /** Stable history position for an asynchronous save, even after an undo. */
    fun captureSavePoint(): Long = version
    /** Mark the captured save point only once its text has reached disk. */
    fun markSaved(version: Long = captureSavePoint())
    /** True after [close]; a closed model must not be touched. */
    val isClosed: Boolean
    /** Native Rust document for incremental LSP sync; null for fakes and previews. */
    val nativeDocument: Document? get() = null
    fun enableLspSync(enabled: Boolean) {}

    /** Frees the underlying document. Idempotent. */
    fun close()
}

class RustEditorModel(private val doc: Document, override val fileName: String) : EditorModel {
    override val nativeDocument: Document get() = doc
    override fun enableLspSync(enabled: Boolean) {
        if (!isClosed) doc.enableLspSync(enabled)
    }

    override var language: String?
        get() = doc.language()
        set(value) = doc.setLanguage(value)

    override fun detectLanguage(): String? = doc.detectLanguage()

    override fun symbols(): List<DocumentSymbol> = doc.symbols()
    override val version: Long get() = doc.version()
    override val syntaxVersion: Long get() = doc.syntaxVersion()

    private var mainHandler: Handler? = null
    private val syntaxListener = object : DocumentListener {
        override fun onSyntaxUpdated() {
            val cb = onSyntaxUpdated ?: return
            if (Looper.myLooper() == Looper.getMainLooper()) {
                if (!isClosed) cb()
            } else {
                val handler = mainHandler ?: Handler(Looper.getMainLooper()).also { mainHandler = it }
                handler.post {
                    if (!isClosed) onSyntaxUpdated?.invoke()
                }
            }
        }
    }

    override var onSyntaxUpdated: (() -> Unit)? = null
        set(value) {
            field = value
            if (!isClosed) {
                if (value != null) {
                    if (mainHandler == null) mainHandler = Handler(Looper.getMainLooper())
                    doc.setListener(syntaxListener)
                } else {
                    doc.clearListener()
                }
            }
        }
    override val lineCount: Int get() = doc.lineCount()
    override val length: Int get() = doc.lenUtf16()
    override val isDirty: Boolean get() = doc.isDirty()
    override val canUndo: Boolean get() = doc.canUndo()
    override val canRedo: Boolean get() = doc.canRedo()

    override var selection: Sel
        get() = doc.selection().let { Sel(it.anchor, it.head) }
        set(value) = doc.setSelection(value.anchor, value.head)
    override val selections: List<Sel> get() = doc.selections().map { Sel(it.anchor, it.head) }
    override val primaryIndex: Int get() = doc.primarySelectionIndex()
    override fun setSelections(sels: List<Sel>, primary: Int) =
        doc.setSelections(sels.map { SelectionRange(it.anchor, it.head) }, primary)

    override fun setSelectionsAfterEdit(sels: List<Sel>, primary: Int) =
        doc.setSelectionsAfterEdit(sels.map { SelectionRange(it.anchor, it.head) }, primary)

    override fun text(): String = doc.text()
    override fun viewport(firstLine: Int, count: Int): List<ViewLine> = doc.viewport(firstLine, count)
    override fun lineOfOffset(offset: Int): Int = doc.lineOfOffset(offset)
    override fun lineStart(line: Int): Int = doc.lineStartOffset(line)
    override fun lineEnd(line: Int): Int = doc.lineEndOffset(line)
    override fun offsetAt(line: Int, column: Int): Int = doc.offsetAt(line, column)
    override fun textRange(start: Int, end: Int): String = doc.textRange(start, end)
    override fun wordAt(offset: Int): Sel = doc.wordAt(offset).let { Sel(it.anchor, it.head) }
    override fun graphemeBefore(offset: Int): Int = doc.graphemeBefore(offset)
    override fun graphemeAfter(offset: Int): Int = doc.graphemeAfter(offset)

    override fun replace(start: Int, end: Int, text: String, typing: Boolean): Int =
        doc.replace(start, end, text, typing).end

    override fun replaceBatch(edits: List<RangeReplacement>): Boolean = doc.replaceBatch(edits)

    override fun replaceJoined(start: Int, end: Int, text: String): Int =
        doc.replaceJoined(start, end, text).end

    override fun replaceEachJoined(ranges: List<Sel>, text: String): Int =
        doc.replaceEachJoined(ranges.map { SelectionRange(it.anchor, it.head) }, text)

    override fun setSelectionAfterEdit(sel: Sel) = doc.setSelectionAfterEdit(sel.anchor, sel.head)

    override fun insert(text: String, typing: Boolean) {
        doc.insert(text, typing)
    }

    override fun replaceCodePointsAroundSelections(before: Int, after: Int, text: String, typing: Boolean) {
        doc.replaceCodePointsAroundSelections(before, after, text, typing)
    }

    override fun deleteAroundSelections(before: Int, after: Int) {
        doc.deleteAroundSelections(before, after)
    }

    override fun deleteCodePointsAroundSelections(before: Int, after: Int) {
        doc.deleteCodePointsAroundSelections(before, after)
    }

    override fun insertEach(texts: List<String>) {
        doc.insertEach(texts)
    }

    override fun deleteRanges(ranges: List<Sel>) {
        doc.deleteRanges(ranges.map { SelectionRange(it.anchor, it.head) })
    }

    override fun normalizeEol(text: String): String = doc.normalizeEol(text)

    override fun newline() {
        doc.newline()
    }

    override fun backspace() {
        doc.backspace()
    }

    override fun deleteForward() {
        doc.deleteForward()
    }

    override fun undo(): Boolean = doc.undo().changed
    override fun redo(): Boolean = doc.redo().changed
    override fun sealUndoGroup() = doc.sealUndoGroup()
    override fun captureSavePoint(): Long = doc.savePoint()
    override fun markSaved(version: Long) = doc.markSavedVersion(version)

    override var isClosed: Boolean = false
        private set

    override fun close() {
        if (isClosed) return
        isClosed = true
        onSyntaxUpdated = null
        mainHandler?.removeCallbacksAndMessages(null)
        doc.clearListener()
        doc.close()
    }

    companion object {
        fun create(text: String, fileName: String): RustEditorModel =
            RustEditorModel(Document(text, fileName), fileName)
    }
}
