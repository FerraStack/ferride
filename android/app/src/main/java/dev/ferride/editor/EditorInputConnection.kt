package dev.ferride.editor

import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.TextAttribute

/**
 * IME bridge for [CodeEditorView]. Works directly against the [EditorModel]
 * (no `Editable` mirror of the document): composing text, commits and
 * deletions become `typing` edits in UTF-16 offsets, which the Rust buffer
 * coalesces into one undo step per word/composition.
 */
class EditorInputConnection(private val view: CodeEditorView) : BaseInputConnection(view, false) {
    private var batchDepth = 0

    val inBatch: Boolean get() = batchDepth > 0

    override fun beginBatchEdit(): Boolean {
        batchDepth++
        return true
    }

    override fun endBatchEdit(): Boolean {
        batchDepth = (batchDepth - 1).coerceAtLeast(0)
        if (batchDepth == 0) view.onImeBatchFinished()
        return batchDepth > 0
    }

    private fun replaceForIme(text: CharSequence, newCursorPosition: Int, composing: Boolean): Boolean {
        val m = view.liveModel ?: return false
        // The IME acts on the document's selection: make sure it is this view's (a split shows the file twice).
        view.claimSelection()
        val sel = m.selection
        val (start, end) = view.composingRange() ?: (sel.start to sel.end)
        val s = text.toString()
        if (m.selections.size > 1) {
            if (start <= sel.start && end >= sel.end) return replaceAtEveryCursor(m, start, end, s, newCursorPosition, composing)
            // The keyboard is composing away from the primary cursor: it means that one place.
            m.selection = sel
        }
        if (!composing && s == "\n") {
            if (start != end) m.replace(start, end, "", true)
            view.clearComposing()
            m.newline()
            view.afterEdit(fromIme = true)
            return true
        }
        // The core may normalize line endings, so use the end it reports.
        val newEnd = m.replace(start, end, s, true)
        if (composing && s.isNotEmpty()) view.setComposing(start, newEnd) else view.clearComposing()
        // Widened before the clamp: an Int sum with a huge newCursorPosition wraps negative and sends the caret to 0.
        val cursor = if (newCursorPosition > 0) newEnd.toLong() + newCursorPosition - 1 else start.toLong() + newCursorPosition
        m.selection = Sel.caret(cursor.coerceIn(0L, m.length.toLong()).toInt())
        view.afterEdit(fromIme = true)
        return true
    }

    /**
     * Multi-cursor input, like VS Code. The IME speaks of the primary cursor:
     * it replaces [start]..[end] (around its selection) with [s]. The same is
     * done at every cursor. Where the others have the same text around them (a
     * composition typed at all of them) the whole range is replaced; where one
     * differs (a keyboard re-composing the word before the primary cursor) only
     * what the keyboard changed is, so that word is never written over theirs.
     * The keyboard's counts are UTF-16 units of the primary cursor's text: they
     * become code points there, then apply at every cursor, as for deletion.
     * The composing region stays the primary cursor's.
     */
    private fun replaceAtEveryCursor(
        m: EditorModel,
        start: Int,
        end: Int,
        typed: String,
        newCursorPosition: Int,
        composing: Boolean,
    ): Boolean {
        val primary = m.selection
        val before = primary.start - start
        val after = end - primary.end
        if (!composing && typed == "\n") {
            if (before > 0 || after > 0) {
                m.replaceCodePointsAroundSelections(
                    codePointsBefore(m, primary.start, before),
                    codePointsAfter(m, primary.end, after),
                    "",
                    true,
                )
            }
            view.clearComposing()
            m.newline()
            view.afterEdit(fromIme = true)
            return true
        }
        // What the document will really hold: a CRLF file turns each "\n" into two units, and every
        // offset below is measured in this text.
        val s = m.normalizeEol(typed)
        // How much of the primary's range stays as it is, at its start and end.
        var head = 0
        var tail = 0
        if ((before > 0 || after > 0) && !sameTextAroundEveryCursor(m, before, after)) {
            val old = m.textRange(start, end)
            head = commonPrefix(old, s, before)
            tail = commonSuffix(old, s, minOf(after, old.length - head, s.length - head))
        }
        m.replaceCodePointsAroundSelections(
            codePointsBefore(m, primary.start, before - head),
            codePointsAfter(m, primary.end, after - tail),
            s.substring(head, s.length - tail),
            true,
        )
        val composedEnd = m.selection.head + tail
        if (composing && s.isNotEmpty()) view.setComposing(composedEnd - s.length, composedEnd) else view.clearComposing()
        // commitText's cursor rules, applied at every cursor.
        val shift = if (newCursorPosition > 0) {
            tail.toLong() + newCursorPosition - 1
        } else {
            tail.toLong() - s.length + newCursorPosition
        }
        if (shift != 0L) moveEveryCursor(m, shift.coerceIn(-Int.MAX_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt())
        view.afterEdit(fromIme = true)
        return true
    }

    /** Moves every cursor past as many code points as the [units] from the primary one hold. */
    private fun moveEveryCursor(m: EditorModel, units: Int) {
        val at = m.selection.head
        val moved = if (units > 0) {
            val count = codePointsAfter(m, at, units)
            m.selections.map { Sel.caret(it.head + unitsAfter(m, it.head, count)) }
        } else {
            val count = codePointsBefore(m, at, -units)
            m.selections.map { Sel.caret(it.head - unitsBefore(m, it.head, count)) }
        }
        m.setSelections(moved, m.primaryIndex)
    }

    private fun sameTextAroundEveryCursor(m: EditorModel, before: Int, after: Int): Boolean {
        val primary = m.selection
        val left = m.textRange(primary.start - before, primary.start)
        val right = m.textRange(primary.end, primary.end + after)
        return m.selections.all {
            it.start >= before && it.end + after <= m.length &&
                m.textRange(it.start - before, it.start) == left && m.textRange(it.end, it.end + after) == right
        }
    }

    /** Characters [a] and [b] share at the start, at most [limit], never half of a surrogate pair. */
    private fun commonPrefix(a: String, b: String, limit: Int): Int {
        val max = minOf(limit, a.length, b.length)
        var n = 0
        while (n < max && a[n] == b[n]) n++
        return if (n > 0 && a[n - 1].isHighSurrogate()) n - 1 else n
    }

    private fun commonSuffix(a: String, b: String, limit: Int): Int {
        val max = limit.coerceAtLeast(0)
        var n = 0
        while (n < max && a[a.length - 1 - n] == b[b.length - 1 - n]) n++
        return if (n > 0 && a[a.length - n].isLowSurrogate()) n - 1 else n
    }

    override fun commitText(text: CharSequence, newCursorPosition: Int) =
        !view.inputInert && replaceForIme(text, newCursorPosition, composing = false)

    /**
     * API 34: replace an arbitrary range (autocorrect and grammar suggestions
     * on Android 14+). Like the platform's default it finishes any composition
     * first, then replaces [start]..[end] as typing and places the cursor
     * relative to the new text with [commitText]'s rules.
     */
    override fun replaceText(
        start: Int,
        end: Int,
        text: CharSequence,
        newCursorPosition: Int,
        textAttribute: TextAttribute?,
    ): Boolean {
        if (view.inputInert) return false
        val m = view.liveModel ?: return false
        view.claimSelection()
        val a = minOf(start, end).coerceIn(0, m.length)
        val b = maxOf(start, end).coerceIn(0, m.length)
        view.clearComposing()
        if (m.selections.size > 1) {
            val primary = m.selection
            if (a <= primary.start && b >= primary.end) {
                return replaceAtEveryCursor(m, a, b, text.toString(), newCursorPosition, composing = false)
            }
            m.selection = primary
        }
        val newEnd = m.replace(a, b, text.toString(), true)
        // Widened before the clamp, as in replaceForIme.
        val cursor = if (newCursorPosition > 0) newEnd.toLong() + newCursorPosition - 1 else a.toLong() + newCursorPosition
        m.selection = Sel.caret(cursor.coerceIn(0L, m.length.toLong()).toInt())
        view.afterEdit(fromIme = true)
        return true
    }

    override fun setComposingText(text: CharSequence, newCursorPosition: Int) =
        !view.inputInert && replaceForIme(text, newCursorPosition, composing = true)

    override fun setComposingRegion(start: Int, end: Int): Boolean {
        if (view.inputInert) return false
        val m = view.liveModel ?: return false
        val a = minOf(start, end).coerceIn(0, m.length)
        val b = maxOf(start, end).coerceIn(0, m.length)
        if (a == b) view.clearComposing() else view.setComposing(a, b)
        view.invalidate()
        return true
    }

    override fun finishComposingText(): Boolean {
        if (view.inputInert) return false
        view.clearComposing()
        view.invalidate()
        return true
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        if (view.inputInert) return false
        val m = view.liveModel ?: return false
        view.claimSelection()
        if (m.selections.size > 1) {
            // Backspace from the keyboard deletes at every cursor. The keyboard counts the UTF-16 units of the
            // primary cursor's text, and another cursor may have an emoji where that one has letters: count the
            // code points there, then delete as many at every cursor.
            val primary = m.selection
            m.deleteCodePointsAroundSelections(
                codePointsBefore(m, primary.start, beforeLength.coerceAtLeast(0)),
                codePointsAfter(m, primary.end, afterLength.coerceAtLeast(0)),
            )
            view.clearComposing()
            view.afterEdit(fromIme = true)
            return true
        }
        val sel = m.selection
        // After first, so the "before" offsets stay valid. A length is clamped to what is there before it
        // is added: a keyboard may pass Int.MAX_VALUE for "everything".
        if (afterLength > 0) m.replace(sel.end, sel.end + minOf(afterLength, m.length - sel.end), "", true)
        if (beforeLength > 0) m.replace(sel.start - minOf(beforeLength, sel.start), sel.start, "", true)
        view.clearComposing()
        view.afterEdit(fromIme = true)
        return true
    }

    /**
     * Code points in the [units] before [at], as the core would delete them: a pair cut in half goes whole.
     * Units past the start of the document count one each, since another cursor may have text there.
     */
    private fun codePointsBefore(m: EditorModel, at: Int, units: Int): Int {
        val there = minOf(units, at)
        val text = m.textRange(at - there, at)
        return text.codePointCount(0, text.length) + (units - there)
    }

    /** Like [codePointsBefore], after [at]: here a pair cut in half stays. */
    private fun codePointsAfter(m: EditorModel, at: Int, units: Int): Int {
        val there = minOf(units, m.length - at)
        val text = m.textRange(at, at + there)
        val whole = if (text.isNotEmpty() && text.last().isHighSurrogate()) text.length - 1 else text.length
        return text.codePointCount(0, whole) + (units - there)
    }

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
        if (view.inputInert) return false
        val m = view.liveModel ?: return false
        view.claimSelection()
        if (m.selections.size > 1) {
            // Each cursor has its own text around it: the core counts the code points at every one.
            m.deleteCodePointsAroundSelections(beforeLength.coerceAtLeast(0), afterLength.coerceAtLeast(0))
            view.clearComposing()
            view.afterEdit(fromIme = true)
            return true
        }
        val sel = m.selection
        return deleteSurroundingText(
            unitsBefore(m, sel.start, beforeLength.coerceAtLeast(0)),
            unitsAfter(m, sel.end, afterLength.coerceAtLeast(0)),
        )
    }

    /** UTF-16 units of the [count] code points before [at], or of all there are. */
    private fun unitsBefore(m: EditorModel, at: Int, count: Int): Int {
        // A code point is one or two units: a count this high takes everything, unread. Doubled in Long.
        if (count >= at) return at
        val text = m.textRange(at - minOf(count * 2L, at.toLong()).toInt(), at)
        return text.length - text.offsetByCodePointsSafe(text.length, -count)
    }

    /** Like [unitsBefore], after [at]. */
    private fun unitsAfter(m: EditorModel, at: Int, count: Int): Int {
        val there = m.length - at
        if (count >= there) return there
        val text = m.textRange(at, at + minOf(count * 2L, there.toLong()).toInt())
        return text.offsetByCodePointsSafe(0, count)
    }

    private fun String.offsetByCodePointsSafe(index: Int, count: Int): Int {
        var i = index
        var n = count
        while (n > 0 && i < length) {
            i += Character.charCount(codePointAt(i))
            n--
        }
        while (n < 0 && i > 0) {
            i -= Character.charCount(codePointBefore(i))
            n++
        }
        return i
    }

    override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence {
        if (view.inputInert) return ""
        val m = view.liveModel ?: return ""
        view.claimSelection()
        val s = m.selection.start
        // Widened before the clamp: s - n wraps for an extreme n.
        return m.textRange((s.toLong() - n).coerceIn(0L, s.toLong()).toInt(), s)
    }

    override fun getTextAfterCursor(n: Int, flags: Int): CharSequence {
        if (view.inputInert) return ""
        val m = view.liveModel ?: return ""
        view.claimSelection()
        val e = m.selection.end
        // Widened before the clamp: e + n wraps negative for a large n, and then the text comes back empty.
        return m.textRange(e, (e.toLong() + n).coerceIn(e.toLong(), m.length.toLong()).toInt())
    }

    override fun getSelectedText(flags: Int): CharSequence? {
        if (view.inputInert) return null
        val m = view.liveModel ?: return null
        view.claimSelection()
        val s = m.selection
        return if (s.isEmpty) null else m.textRange(s.start, s.end)
    }

    override fun setSelection(start: Int, end: Int): Boolean {
        if (view.inputInert) return false
        val m = view.liveModel ?: return false
        view.claimSelection()
        val next = Sel(start.coerceIn(0, m.length), end.coerceIn(0, m.length))
        // A keyboard repeating where the primary cursor already is must not drop the other cursors.
        if (next == m.selection && m.selections.size > 1) return true
        // The keyboard moved the cursor (e.g. Gboard's space-bar swipe): touch handles go away.
        if (next != m.selection) view.hideSelectionControls()
        m.selection = next
        view.afterSelectionChange(fromIme = true)
        return true
    }

    /** A window of text around the selection; with `GET_EXTRACTED_TEXT_MONITOR` the view keeps it updated. */
    override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? {
        if (view.inputInert) return null
        view.claimSelection()
        return view.extractedText(request, monitor = flags and InputConnection.GET_EXTRACTED_TEXT_MONITOR != 0)
    }

    override fun getCursorCapsMode(reqModes: Int): Int = 0

    /** CursorAnchorInfo for candidate windows, handwriting and the floating cursor. */
    override fun requestCursorUpdates(cursorUpdateMode: Int): Boolean = !view.inputInert && view.requestCursorUpdates(cursorUpdateMode)

    /** API 33+: the filter only narrows what the keyboard needs; we always send everything. */
    override fun requestCursorUpdates(cursorUpdateMode: Int, cursorUpdateFilter: Int): Boolean =
        !view.inputInert && view.requestCursorUpdates(cursorUpdateMode)

    override fun sendKeyEvent(event: KeyEvent): Boolean {
        if (view.inputInert) return true
        view.dispatchKeyEvent(event)
        return true
    }

    override fun performEditorAction(actionCode: Int): Boolean {
        if (view.inputInert) return false
        view.claimSelection()
        view.liveModel?.newline() ?: return false
        view.afterEdit(fromIme = true)
        return true
    }

    override fun performContextMenuAction(id: Int): Boolean {
        if (view.inputInert) return false
        when (id) {
            android.R.id.selectAll -> view.selectAll()
            android.R.id.cut -> view.cut()
            android.R.id.copy -> view.copy()
            android.R.id.paste -> view.paste()
            else -> return false
        }
        return true
    }

    override fun closeConnection() {
        view.clearComposing()
        view.stopExtractedTextMonitor()
        batchDepth = 0
        super.closeConnection()
    }
}
