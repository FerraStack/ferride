package dev.ferride.editor

import android.app.Activity
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

/**
 * Multi-cursor: Ctrl+D, select all occurrences, cursors above/below, Alt+click, typing through the IME, undo and
 * snippets. [editor] is over the fake model; [native] over the Rust core, which decides what one undo step is.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MultiCursorTest {
    private lateinit var view: CodeEditorView
    private lateinit var model: EditorModel
    private val sink = RecordingImeSink()

    private fun host(m: EditorModel) {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        view = CodeEditorView(activity).apply { magnifierEnabled = false }
        model = m
        view.setModel(m)
        view.imeSink = sink
        activity.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun editor(text: String) = host(FakeEditorModel(text, "a.txt"))

    private fun native(text: String) = host(RustEditorModel.create(text, "a.txt"))

    @After
    fun freeTheDocument() {
        if (::model.isInitialized) {
            view.setModel(null)
            model.close()
        }
    }

    private val texts get() = model.selections.map { model.textRange(it.start, it.end) }
    private val heads get() = model.selections.map { it.head }

    private fun carets(vararg at: Int, primary: Int = at.lastIndex) = model.setSelections(at.map { Sel.caret(it) }, primary)

    private fun keyboard(): InputConnection = view.onCreateInputConnection(EditorInfo())

    @Test
    fun ctrlDSelectsTheWordThenAddsNextOccurrences() {
        editor("foo bar foo baz foo")
        view.select(1, 1)
        view.addSelectionToNextFindMatch()
        assertEquals(listOf(Sel(0, 3)), model.selections)
        view.addSelectionToNextFindMatch()
        view.addSelectionToNextFindMatch()
        assertEquals(listOf("foo", "foo", "foo"), texts)
        assertEquals("the newest is primary", 16, model.selection.start)
        view.addSelectionToNextFindMatch()
        assertEquals("no more occurrences", 3, model.selections.size)
    }

    @Test
    fun imeCompositionIsMirroredAtEveryCursor() {
        editor("foo bar foo baz foo")
        view.select(0, 3)
        view.selectAllOccurrences()
        assertEquals(3, model.selections.size)
        val ic = keyboard()
        ic.setComposingText("q", 1)
        ic.setComposingText("qu", 1)
        ic.commitText("qux", 1)
        assertEquals("qux bar qux baz qux", model.text())
        // Keyboard backspace deletes before every cursor.
        ic.deleteSurroundingText(1, 0)
        assertEquals("qu bar qu baz qu", model.text())
        assertEquals(3, model.selections.size)
    }

    @Test
    fun aCompositionAtEveryCursorIsOneUndoStepAndRedoes() {
        native("foo bar foo")
        view.select(0, 3)
        view.selectAllOccurrences()
        val ic = keyboard()
        ic.setComposingText("q", 1)
        // The keyboard is told the primary cursor's composing region only.
        assertEquals(RecordingImeSink.Selection(1, 1, 0, 1), sink.selections.last())
        ic.setComposingText("qu", 1)
        ic.setComposingText("quux", 1)
        ic.commitText("quux", 1)
        assertEquals("quux bar quux", model.text())
        assertEquals(listOf(4, 13), heads)
        view.undo()
        assertEquals("one step", "foo bar foo", model.text())
        assertEquals("the cursors come back", listOf("foo", "foo"), texts)
        assertFalse(model.canUndo)
        view.redo()
        assertEquals("quux bar quux", model.text())
        assertEquals(listOf(4, 13), heads)
    }

    @Test
    fun hardwareTypingAndEnterActAtEveryCursor() {
        native("a\nb")
        carets(1, 3)
        view.requestFocus()
        view.onKeyDown(KeyEvent.KEYCODE_ENTER, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
        assertEquals("a\n\nb\n", model.text())
        assertEquals(2, model.selections.size)
        view.onKeyDown(KeyEvent.KEYCODE_DEL, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
        assertEquals("a\nb", model.text())
        assertEquals(listOf(1, 3), heads)
    }

    @Test
    fun recomposingTheWordBeforeThePrimaryCursorNeverWritesItOverTheOthers() {
        native("foo\nbar")
        carets(3, 7)
        val ic = keyboard()
        // A keyboard picking up the word before the primary cursor, then typing and deleting in it.
        ic.setComposingRegion(4, 7)
        ic.setComposingText("barx", 1)
        assertEquals("foox\nbarx", model.text())
        ic.setComposingText("ba", 1)
        assertEquals("fo\nba", model.text())
        ic.finishComposingText()
        assertEquals(2, model.selections.size)
    }

    @Test
    fun keyboardDeletionAroundSelectionsKeepsTheSelectedText() {
        native("xaby xaby")
        model.setSelections(listOf(Sel(1, 3), Sel(6, 8)), 1)
        keyboard().deleteSurroundingText(1, 1)
        assertEquals("ab ab", model.text())
        assertEquals(listOf("ab", "ab"), texts)
    }

    @Test
    fun theKeyboardsCursorPositionRulesApplyAtEveryCursor() {
        native("a\nb")
        carets(1, 3)
        keyboard().commitText("()", 0) // the cursor goes before the inserted text
        assertEquals("a()\nb()", model.text())
        assertEquals(listOf(1, 5), heads)
    }

    @Test
    fun composingAwayFromThePrimaryCursorMeansThatOnePlace() {
        native("one two three")
        carets(3, 7)
        val ic = keyboard()
        ic.setComposingRegion(8, 13)
        ic.setComposingText("3", 1)
        assertEquals("one two 3", model.text())
        assertEquals(1, model.selections.size)
    }

    @Test
    fun replaceTextBeforeThePrimaryCursorIsMirrored() {
        native("teh\nteh")
        carets(3, 7)
        keyboard().replaceText(4, 7, "the", 1, null)
        assertEquals("the\nthe", model.text())
        assertEquals(listOf(3, 7), heads)
    }

    @Test
    fun aKeyboardRepeatingTheSelectionKeepsTheCursorsAndMovingItDropsThem() {
        native("abc\nabc")
        carets(1, 5)
        val ic = keyboard()
        assertTrue(ic.setSelection(5, 5))
        assertEquals(listOf(1, 5), heads)
        assertTrue(ic.setSelection(2, 2))
        assertEquals(listOf(2), heads)
    }

    @Test
    fun cursorsBelowMoveTogetherAndEscReturnsToThePrimary() {
        editor("abc\nabc\nabc")
        view.select(1, 1)
        view.insertCursor(above = false)
        view.insertCursor(above = false)
        assertEquals(listOf(1, 5, 9), heads)
        view.moveCursor(EditorActions.Direction.Right)
        assertEquals(listOf(2, 6, 10), heads)
        view.insertText("!")
        assertEquals("ab!c\nab!c\nab!c", model.text())
        view.escape()
        assertEquals(listOf(Sel.caret(model.text().lastIndexOf('!') + 1)), model.selections)
    }

    @Test
    fun ctrlDNeverAddsAMatchOverlappingASelection() {
        editor("---")
        view.select(0, 2)
        view.addSelectionToNextFindMatch() // the only other "--" is 1..3, over the selected one
        assertEquals(listOf(Sel(0, 2)), model.selections)

        view.setModel(null)
        model.close()
        editor("aaaa")
        model.setSelections(listOf(Sel(0, 2), Sel(2, 4)), 1)
        view.addSelectionToNextFindMatch() // 1..3 lies over both
        assertEquals(listOf(Sel(0, 2), Sel(2, 4)), model.selections)
    }

    @Test
    fun ctrlDSkipsAnOverlappingMatchAndDoesNotSwallowACaret() {
        editor("aaaaaa")
        model.setSelections(listOf(Sel(0, 2), Sel.caret(4)), 0)
        // 1..3 overlaps the selection; 2..4 and 3..5 and 4..6 would swallow or start at the caret.
        view.addSelectionToNextFindMatch()
        assertEquals(listOf(Sel(0, 2), Sel.caret(4)), model.selections)
        model.setSelections(listOf(Sel(0, 2)), 0)
        view.addSelectionToNextFindMatch() // touching is not overlapping
        assertEquals(listOf(Sel(0, 2), Sel(2, 4)), model.selections)
    }

    private val fiveLines = "abcd\nefgh\nijkl\nmnop\nqrst" // lines start at 0, 5, 10, 15, 20

    @Test
    fun aCursorAboveAForwardMultiLineSelectionGoesAboveItsStart() {
        editor(fiveLines)
        view.select(6, 17) // line 1 column 1 to line 3 column 2
        view.insertCursor(above = true)
        assertEquals(listOf(Sel.caret(1), Sel(6, 17)), model.selections)
    }

    @Test
    fun aCursorBelowABackwardMultiLineSelectionGoesBelowItsEnd() {
        editor(fiveLines)
        view.select(17, 6)
        view.insertCursor(above = false)
        assertEquals(listOf(Sel(17, 6), Sel.caret(22)), model.selections)
    }

    @Test
    fun aMultiLineCommitInACrlfFileCanLeaveEveryCursorBeforeIt() {
        native("a\r\nb")
        carets(1, 4)
        keyboard().commitText("(\n)", 0)
        assertEquals("a(\r\n)\r\nb(\r\n)", model.text())
        assertEquals(listOf(1, 8), heads)
    }

    @Test
    fun aMultiLineCompositionInACrlfFileCoversTheWholeInsertedText() {
        native("a\r\nb")
        carets(1, 4)
        val ic = keyboard()
        ic.setComposingText("(\n)", 1)
        assertEquals(listOf(5, 12), heads)
        assertEquals("the primary's composing region", 8 to 12, view.composingRange())
        ic.setComposingText("x", 1)
        assertEquals("ax\r\nbx", model.text())
    }

    @Test
    fun deletingCodePointsCountsThemAtEveryCursor() {
        // The primary caret sits after "c", the other one after an emoji, then the other way round.
        for (primary in listOf(0, 1)) {
            native("x😀y\nabc")
            carets(3, 8, primary = primary)
            keyboard().deleteSurroundingTextInCodePoints(1, 0)
            assertEquals("xy\nab", model.text())
            assertEquals(listOf(1, 5), heads)
            view.setModel(null)
            model.close()
        }
        native("a😀b\ncde")
        carets(1, 6)
        keyboard().deleteSurroundingTextInCodePoints(0, 1)
        assertEquals("ab\nce", model.text())
        assertEquals(listOf(1, 4), heads)
    }

    @Test
    fun cursorsAboveStopAtTheFirstLine() {
        editor("ab\nab")
        view.select(4, 4)
        view.insertCursor(above = true)
        view.insertCursor(above = true)
        assertEquals(listOf(1, 4), heads)
    }

    private var tapTime = 0L

    private fun altTap(offset: Int) {
        val p = view.pointOf(offset)
        val down = MotionEvent.obtain(tapTime, tapTime, MotionEvent.ACTION_DOWN, p.x, p.y, KeyEvent.META_ALT_ON)
        val up = MotionEvent.obtain(tapTime, tapTime + 10, MotionEvent.ACTION_UP, p.x, p.y, KeyEvent.META_ALT_ON)
        view.dispatchTouchEvent(down)
        view.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
    }

    @Test
    fun altClickAddsACursor() {
        editor("one\ntwo\nthree")
        view.select(0, 0)
        tapTime = SystemClock.uptimeMillis()
        altTap(5)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(0, 5), heads)
    }

    @Test
    fun twoQuickAltClicksCloseTogetherAreTwoCursorsNotADoubleTap() {
        editor("one\ntwo\nthree")
        view.select(0, 0)
        tapTime = SystemClock.uptimeMillis()
        altTap(5)
        tapTime += 100 // inside the double-tap window, before the looper confirms a single tap
        altTap(9)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(0, 5, 9), heads)
    }

    // ----- snippets ----------------------------------------------------------------------------

    @Test
    fun aSecondCursorEndsTheSnippetWalkAndTabActsAtEveryCursor() {
        native("\n\n")
        view.insertSnippet(Snippets.expand("\${1:name} = \${2:value}\$0"))
        assertTrue(view.snippetActive)
        view.insertCursor(above = false)
        assertFalse("the stops cannot follow two edits at once", view.snippetActive)
        assertEquals(2, model.selections.size)
        view.escape()
        view.select(0, 0)
        view.insertCursor(above = false)
        view.indent()
        assertEquals("    name = value\n    \n", model.text())
    }

    @Test
    fun snippetStopsAndMirrorsStillWorkAfterMultiCursorEditing() {
        native("a\na\n")
        carets(1, 3)
        view.insertText("b")
        view.escape()
        view.select(model.length, model.length)
        view.insertSnippet(Snippets.expand("\${1:x} = \$1; \${2:y}\$0"))
        keyboard().commitText("n", 1)
        assertEquals("ab\nab\nn = n; y", model.text())
        view.indent() // Tab → stop 2
        assertEquals("y", model.textRange(model.selection.start, model.selection.end))
        assertEquals(1, model.selections.size)
    }

    @Test
    fun aSnippetInsertedWithSeveralCursorsGoesAtThePrimaryOne() {
        native("a\nb")
        carets(1, 3)
        view.insertSnippet(Snippets.expand("(\${1:x})\$0"))
        assertEquals("a\nb(x)", model.text())
        assertEquals(1, model.selections.size)
        assertEquals("x", model.textRange(model.selection.start, model.selection.end))
        assertTrue(view.snippetActive)
    }
}
