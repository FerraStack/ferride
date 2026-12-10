package dev.ferride.editor

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

/**
 * Multi-cursor gaps left by the first multi-cursor change: the keyboard's UTF-16 deletion, the clipboard, Ctrl+D from
 * a bare caret, Alt+click next to a plain click, and the fake model's deletion around selections.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MultiCursorFollowupTest {
    private lateinit var activity: Activity
    private lateinit var view: CodeEditorView
    private lateinit var model: EditorModel

    private fun host(m: EditorModel) {
        if (::model.isInitialized) freeTheDocument()
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        view = CodeEditorView(activity).apply { magnifierEnabled = false }
        model = m
        view.setModel(m)
        view.imeSink = RecordingImeSink()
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

    // ----- deleteSurroundingText: the keyboard counts the primary cursor's UTF-16 units ----------

    @Test
    fun aDeleteMeantForAnEmojiAtThePrimaryCursorTakesOneCharacterElsewhere() {
        native("x😀y\nabcd")
        carets(3, 8, primary = 0)
        keyboard().deleteSurroundingText(2, 0)
        assertEquals("xy\nabd", model.text())
        assertEquals(listOf(1, 5), heads)
    }

    @Test
    fun aDeleteMeantForTwoCharactersAtThePrimaryCursorTakesTwoCodePointsElsewhere() {
        native("x😀y\nabcd")
        carets(3, 8, primary = 1)
        keyboard().deleteSurroundingText(2, 0)
        assertEquals("y\nad", model.text())
        assertEquals(listOf(0, 3), heads)
    }

    @Test
    fun aForwardDeleteIsCountedAtThePrimaryCursorToo() {
        native("a😀b\ncdef")
        carets(1, 6, primary = 0)
        keyboard().deleteSurroundingText(0, 2)
        assertEquals("ab\ncef", model.text())
        assertEquals(listOf(1, 4), heads)
    }

    @Test
    fun halfASurrogatePairBeforeThePrimaryCursorIsThatOneCharacter() {
        native("x😀y\nabcd")
        carets(3, 8, primary = 0)
        keyboard().deleteSurroundingText(1, 0) // the core takes the whole pair
        assertEquals("xy\nabd", model.text())
    }

    @Test
    fun unitsPastTheStartOfThePrimaryCursorsTextStillCountElsewhere() {
        native("a\nbcdef")
        carets(1, 7, primary = 0)
        keyboard().deleteSurroundingText(3, 0) // the primary only has one character before it
        assertEquals("\nbc", model.text())
    }

    // ----- clipboard -----------------------------------------------------------------------------

    private val clipboard get() = activity.getSystemService(ClipboardManager::class.java)

    private var clip: String
        get() = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        set(value) = clipboard.setPrimaryClip(ClipData.newPlainText("test", value))

    @Test
    fun copyJoinsEverySelectionInDocumentOrder() {
        native("one two three")
        model.setSelections(listOf(Sel(8, 13), Sel(0, 3), Sel(7, 4)), 0)
        view.copy()
        assertEquals("one\ntwo\nthree", clip)
        assertEquals("copying changes nothing", listOf("one", "two", "three"), texts)
    }

    @Test
    fun copyInACrlfFileJoinsWithItsLineEnding() {
        native("ab\r\ncd")
        model.setSelections(listOf(Sel(0, 2), Sel(4, 6)), 1)
        view.copy()
        assertEquals("ab\r\ncd", clip)
    }

    @Test
    fun cutRemovesEverySelectionAsOneUndoStep() {
        native("one two three")
        model.setSelections(listOf(Sel(0, 3), Sel(4, 7), Sel(8, 13)), 1)
        view.cut()
        assertEquals("one\ntwo\nthree", clip)
        assertEquals("  ", model.text())
        assertEquals(listOf(0, 1, 2), heads)
        view.undo()
        assertEquals("one two three", model.text())
        assertEquals(listOf("one", "two", "three"), texts)
        assertFalse("one step", model.canUndo)
        view.redo()
        assertEquals("  ", model.text())
        assertEquals(listOf(0, 1, 2), heads)
    }

    @Test
    fun copyAndCutWithBareCursorsTakeTheirLinesOnce() {
        native("aa\nbb\ncc\ndd")
        carets(1, 2, 7) // two on the first line, one on the third
        view.copy()
        assertEquals("aa\ncc\n", clip)
        view.cut()
        assertEquals("aa\ncc\n", clip)
        assertEquals("bb\ndd", model.text())
        view.undo()
        assertEquals("aa\nbb\ncc\ndd", model.text())
        assertEquals("the cursors come back where they were", listOf(1, 2, 7), heads)
        assertFalse(model.canUndo)
    }

    // With any selection, a cursor without one adds nothing: the clipboard holds exactly what Cut removes.

    private class Mixed(val text: String, val selections: List<Sel>, val taken: String, val left: String)

    private val selectionThenCaret = Mixed("one two\nnext", listOf(Sel(0, 3), Sel.caret(6)), "one", " two\nnext")
    private val caretThenSelection = Mixed("one two\nnext", listOf(Sel.caret(0), Sel(4, 7)), "two", "one \nnext")
    private val caretOnTheLastSelectedLine =
        Mixed("one two\nthree four\nfive", listOf(Sel(4, 11), Sel.caret(15)), "two\nthr", "one ee four\nfive")
    private val caretOnTheLastSelectedCrlfLine =
        Mixed("one\r\ntwo\r\nsix", listOf(Sel(1, 7), Sel.caret(8)), "ne\r\ntw", "oo\r\nsix")
    private val caretBetweenTwoSelections =
        Mixed("one two three", listOf(Sel(0, 3), Sel.caret(5), Sel(8, 13)), "one\nthree", " two ")

    private fun assertCopyTakesOnlyTheSelections(case: Mixed) {
        for (primary in case.selections.indices) {
            native(case.text)
            model.setSelections(case.selections, primary)
            clip = "stale"
            view.copy()
            assertEquals(case.taken, clip)
            assertEquals(case.text, model.text())
            assertEquals(case.selections, model.selections)
        }
    }

    private fun assertCutThenPasteRestores(case: Mixed) {
        for (primary in case.selections.indices) {
            native(case.text)
            model.setSelections(case.selections, primary)
            clip = "stale"
            view.cut()
            assertEquals(case.taken, clip)
            assertEquals(case.left, model.text())
            val selected = case.selections.filterNot { it.isEmpty }
            assertEquals("only the cursors that cut stay", selected.size, model.selections.size)
            assertEquals(selected.indexOf(case.selections[primary]).coerceAtLeast(0), model.primaryIndex)
            view.paste()
            assertEquals(case.text, model.text())
            view.undo()
            assertEquals("the paste is one step", case.left, model.text())
            view.undo()
            assertEquals("the cut is one step", case.text, model.text())
            // The cut's undo step starts from every cursor it had, the bare ones included.
            assertEquals("undo brings back every cursor the cut started with", case.selections, model.selections)
            assertFalse(model.canUndo)
            view.redo()
            assertEquals("redo leaves the cursors the cut left", case.left, model.text())
            assertEquals("redo leaves only the cursors that cut", selected.size, model.selections.size)
            view.paste()
            assertEquals("the paste after a redo restores the text too", case.text, model.text())
        }
    }

    @Test
    fun copyOfASelectionAndACaretLaterOnItsLine() = assertCopyTakesOnlyTheSelections(selectionThenCaret)

    @Test
    fun cutOfASelectionAndACaretLaterOnItsLine() = assertCutThenPasteRestores(selectionThenCaret)

    @Test
    fun copyOfACaretAndASelectionLaterOnItsLine() = assertCopyTakesOnlyTheSelections(caretThenSelection)

    @Test
    fun cutOfACaretAndASelectionLaterOnItsLine() = assertCutThenPasteRestores(caretThenSelection)

    @Test
    fun copyOfAMultiLineSelectionAndACaretOnItsLastLine() =
        assertCopyTakesOnlyTheSelections(caretOnTheLastSelectedLine)

    @Test
    fun cutOfAMultiLineSelectionAndACaretOnItsLastLine() = assertCutThenPasteRestores(caretOnTheLastSelectedLine)

    @Test
    fun copyOfAMultiLineCrlfSelectionAndACaretOnItsLastLine() =
        assertCopyTakesOnlyTheSelections(caretOnTheLastSelectedCrlfLine)

    @Test
    fun cutOfAMultiLineCrlfSelectionAndACaretOnItsLastLine() =
        assertCutThenPasteRestores(caretOnTheLastSelectedCrlfLine)

    @Test
    fun copyOfTwoSelectionsAndACaretBetweenThem() = assertCopyTakesOnlyTheSelections(caretBetweenTwoSelections)

    @Test
    fun cutOfTwoSelectionsAndACaretBetweenThem() = assertCutThenPasteRestores(caretBetweenTwoSelections)

    @Test
    fun cuttingOneLineSharedByTwoBareCursorsKeepsBothForUndo() {
        native("aa\nbb")
        carets(0, 2)
        view.cut()
        assertEquals("aa\n", clip)
        assertEquals("bb", model.text())
        view.undo()
        assertEquals("aa\nbb", model.text())
        assertEquals(listOf(0, 2), heads)
    }

    @Test
    fun pasteWithOneLinePerCursorSpreadsTheLinesAsOneUndoStep() {
        // A trailing line break ends the last line; it is not one line more.
        for (pasted in listOf("1\n2\n3", "1\n2\n3\n", "1\r\n2\r\n3\r\n")) {
            native("a\nb\nc")
            carets(1, 3, 5, primary = 0)
            clip = pasted
            view.paste()
            assertEquals("a1\nb2\nc3", model.text())
            assertEquals(listOf(2, 5, 8), heads)
            assertEquals(0, model.primaryIndex)
            view.undo()
            assertEquals("a\nb\nc", model.text())
            assertEquals(listOf(1, 3, 5), heads)
            assertFalse("one step", model.canUndo)
            view.redo()
            assertEquals("a1\nb2\nc3", model.text())
            assertEquals(listOf(2, 5, 8), heads)
        }
    }

    @Test
    fun pasteReplacesEachSelectionWithItsOwnLineAlsoOnTheFakeModel() {
        editor("aa bb")
        model.setSelections(listOf(Sel(0, 2), Sel(3, 5)), 0)
        clip = "x\nyyy"
        view.paste()
        assertEquals("x yyy", model.text())
        assertEquals(listOf(1, 5), heads)
        view.undo()
        assertEquals("aa bb", model.text())
    }

    @Test
    fun pasteWithAnotherNumberOfLinesPutsTheWholeTextAtEveryCursor() {
        for (pasted in listOf("1\n2\n3", "1")) {
            native("a\nb")
            carets(1, 3)
            clip = pasted
            view.paste()
            assertEquals("a$pasted\nb$pasted", model.text())
            view.undo()
            assertEquals("a\nb", model.text())
            assertFalse("one step", model.canUndo)
        }
    }

    @Test
    fun pasteWithAnEmptyClipboardChangesNothing() {
        native("a\nb")
        carets(1, 3)
        view.paste()
        clip = ""
        view.paste()
        assertEquals("a\nb", model.text())
        assertFalse(model.canUndo)
    }

    // ----- Cut, then Paste: the text comes back byte for byte ----------------------------------------

    @Test
    fun separatedBareLinesGetTheirLineEndingsBack() {
        native("a\nx\nb\ny")
        carets(0, 4)
        view.cut()
        assertEquals("a\nb\n", clip)
        assertEquals("x\ny", model.text())
        assertEquals(listOf(0, 2), heads)
        view.paste()
        assertEquals("a\nx\nb\ny", model.text())
        view.undo()
        assertEquals("x\ny", model.text())
        assertEquals(listOf(0, 2), heads)
    }

    @Test
    fun adjacentBareLinesAreOnePieceAndComeBack() {
        native("a\nb\nc")
        carets(0, 2)
        view.cut()
        assertEquals("a\nb\n", clip)
        assertEquals("c", model.text())
        view.paste()
        assertEquals("a\nb\nc", model.text())
    }

    @Test
    fun aLineSharedByTwoBareCursorsComesBackOnce() {
        native("aa\nbb")
        carets(0, 1)
        view.cut()
        assertEquals("aa\n", clip)
        view.paste()
        assertEquals("aa\nbb", model.text())
    }

    @Test
    fun aBareCursorOnALastLineWithoutAFinalNewlineComesBackWithoutOne() {
        native("a\nb")
        carets(2)
        view.cut()
        assertEquals("b\n", clip)
        assertEquals("a\n", model.text())
        view.paste()
        assertEquals("a\nb", model.text())
    }

    @Test
    fun touchingSelectionsAreOneCutAndComeBackAsOneText() {
        native("abcdef")
        model.setSelections(listOf(Sel(0, 3), Sel(3, 6)), 1)
        val original = model.selections
        view.cut()
        assertEquals("abcdef", clip)
        assertEquals("", model.text())
        assertEquals(listOf(0), heads)
        view.paste()
        assertEquals("abcdef", model.text())
        view.undo()
        assertEquals("", model.text())
        view.undo()
        assertEquals("abcdef", model.text())
        assertEquals(original, model.selections)
    }

    @Test
    fun multiLineAndMixedSelectionsWithABareCursorComeBackAndRedoAgrees() {
        native("ab\ncd\nef\ngh")
        model.setSelections(listOf(Sel(1, 4), Sel(6, 8), Sel.caret(10)), 0)
        val original = model.selections
        view.cut()
        assertEquals("b\nc\nef", clip)
        assertEquals("ad\n\ngh", model.text())
        assertEquals("the bare cursor takes nothing", 2, model.selections.size)
        view.undo()
        assertEquals("ab\ncd\nef\ngh", model.text())
        assertEquals("undo brings back all three cursors", original, model.selections)
        view.redo()
        assertEquals("ad\n\ngh", model.text())
        assertEquals("redo leaves the two cursors the cut left", 2, model.selections.size)
        view.paste()
        assertEquals("ab\ncd\nef\ngh", model.text())
    }

    @Test
    fun crlfBareLinesGetTheirLineEndingsBack() {
        native("a\r\nx\r\nb\r\ny")
        carets(0, 6)
        view.cut()
        assertEquals("a\r\nb\r\n", clip)
        assertEquals("x\r\ny", model.text())
        view.paste()
        assertEquals("a\r\nx\r\nb\r\ny", model.text())
    }

    @Test
    fun crlfBareCursorOnALastLineWithoutAFinalNewlineComesBackWithoutOne() {
        native("a\r\nb")
        carets(3)
        view.cut()
        assertEquals("b\r\n", clip)
        assertEquals("a\r\n", model.text())
        view.paste()
        assertEquals("a\r\nb", model.text())
    }

    // A last line with no line break after it: the clip ends a line, and Paste puts it back unterminated only at the end.

    @Test
    fun aLastLineCutFromTheEndGoesElsewhereOnItsOwnLine() {
        native("a\nb\nc")
        carets(4)
        view.cut()
        assertEquals("c\n", clip)
        assertEquals("a\nb\n", model.text())
        carets(0)
        view.paste()
        assertEquals("c\na\nb\n", model.text())
    }

    @Test
    fun severalBareCursorsIncludingTheLastLineComeBackInPlace() {
        native("a\nb\nc")
        carets(0, 4)
        view.cut()
        assertEquals("a\nc\n", clip)
        assertEquals("b\n", model.text())
        assertEquals(listOf(0, 2), heads)
        view.paste()
        assertEquals("a\nb\nc", model.text())
    }

    @Test
    fun severalBareCursorsIncludingTheLastLineGoElsewhereWithTheirLineBreaks() {
        native("a\nb\nc")
        carets(0, 4)
        view.cut()
        assertEquals("a\nc\n", clip)
        model.replace(0, model.length, "x\ny", false) // another text; the clip of the cut is still there
        carets(0, 2) // the last cursor is not at the end of this text
        view.paste()
        assertEquals("a\nx\nc\ny", model.text())
    }

    @Test
    fun crlfLastLineCutFromTheEndGoesElsewhereOnItsOwnLine() {
        native("a\r\nb\r\nc")
        carets(6)
        view.cut()
        assertEquals("c\r\n", clip)
        assertEquals("a\r\nb\r\n", model.text())
        carets(0)
        view.paste()
        assertEquals("c\r\na\r\nb\r\n", model.text())
    }

    @Test
    fun crlfSeveralBareCursorsIncludingTheLastLineComeBackInPlace() {
        native("a\r\nb\r\nc")
        carets(0, 6)
        view.cut()
        assertEquals("a\r\nc\r\n", clip)
        assertEquals("b\r\n", model.text())
        view.paste()
        assertEquals("a\r\nb\r\nc", model.text())
    }

    // An empty cut takes nothing: the clipboard keeps what it had.

    @Test
    fun cuttingAnEmptyLastLineLeavesTheClipboardAlone() {
        native("a\n")
        clip = "kept"
        carets(2)
        view.cut()
        assertEquals("kept", clip)
        assertEquals("a\n", model.text())
    }

    @Test
    fun cuttingAnEmptyDocumentLeavesTheClipboardAlone() {
        native("")
        clip = "kept"
        carets(0)
        view.cut()
        assertEquals("kept", clip)
        assertEquals("", model.text())
    }

    // ----- Paste of text that is not a Cut's record -----------------------------------------------

    @Test
    fun aForeignTextWithTheSameWordsIsPastedByItsLinesNotByThePiecesOfACut() {
        native("a\nx\nb\ny")
        carets(0, 4)
        view.cut()
        clip = "a\nb\n" // the words of the cut, but a plain clip
        view.paste()
        assertEquals("ax\nby", model.text())
    }

    @Test
    fun aRecordThatDoesNotFitItsTextIsIgnored() {
        native("x\ny")
        carets(0, 2)
        clipboard.setPrimaryClip(ClipData.newPlainText("test", "a\nb").also {
            CutClipboard.attach(it, "other text", listOf(0 to 2, 2 to 3), tailBreak = 0)
        })
        view.paste()
        assertEquals("ax\nby", model.text())
    }

    @Test
    fun aRecordThatFitsItsTextIsUsedForItsPieces() {
        native("x\ny")
        carets(0, 2)
        clipboard.setPrimaryClip(ClipData.newPlainText("test", "a\nb").also {
            CutClipboard.attach(it, "a\nb", listOf(0 to 2, 2 to 3), tailBreak = 0)
        })
        view.paste()
        assertEquals("a\nx\nby", model.text())
    }

    @Test
    fun aCutPastedWithOneCursorGoesInWholeAsItsText() {
        native("a\nx\nb\ny")
        carets(0, 4)
        view.cut()
        carets(1)
        view.paste()
        assertEquals("xa\nb\n\ny", model.text())
    }

    // ----- Huge counts from the keyboard: the caret arithmetic is widened before it is clamped ----

    @Test
    fun aHugeCountAfterTheCaretReachesTheEnd() {
        native("abc")
        carets(1)
        assertEquals("bc", keyboard().getTextAfterCursor(Int.MAX_VALUE, 0).toString())
    }

    @Test
    fun aHugeCursorPositionAfterCommitTextPutsTheCaretAtTheEnd() {
        native("abc")
        carets(1)
        keyboard().commitText("x", Int.MAX_VALUE)
        assertEquals("axbc", model.text())
        assertEquals(listOf(4), heads)
    }

    @Test
    fun aHugeCursorPositionAfterReplaceTextPutsTheCaretAtTheEnd() {
        native("abc")
        carets(1)
        keyboard().replaceText(1, 1, "x", Int.MAX_VALUE, null)
        assertEquals("axbc", model.text())
        assertEquals(listOf(4), heads)
    }

    // ----- Ctrl+D --------------------------------------------------------------------------------

    @Test
    fun theFirstCtrlDOnABareCaretSelectsTheWordUnderIt() {
        for (caret in listOf(4, 6, 8)) { // start, middle and end of "word"
            native("the word, word")
            view.select(caret, caret)
            view.addSelectionToNextFindMatch()
            assertEquals(listOf(Sel(4, 8)), model.selections)
            view.addSelectionToNextFindMatch()
            assertEquals(listOf("word", "word"), texts)
        }
        native("a  b")
        view.select(2, 2) // no word touches the caret
        view.addSelectionToNextFindMatch()
        assertEquals(listOf(Sel.caret(2)), model.selections)
    }

    // ----- Alt+click and double tap --------------------------------------------------------------

    private var tapTime = 0L

    /** A tap, 100 ms after the one before it: inside the double-tap window. */
    private fun tap(offset: Int, alt: Boolean = false) {
        tapTime = if (tapTime == 0L) SystemClock.uptimeMillis() else tapTime + 100
        val p = view.pointOf(offset)
        val meta = if (alt) KeyEvent.META_ALT_ON else 0
        val down = MotionEvent.obtain(tapTime, tapTime, MotionEvent.ACTION_DOWN, p.x, p.y, meta)
        val up = MotionEvent.obtain(tapTime, tapTime + 10, MotionEvent.ACTION_UP, p.x, p.y, meta)
        view.dispatchTouchEvent(down)
        view.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
    }

    @Test
    fun aClickThenAnAltClickBesideItAddsACursor() {
        editor("alpha beta\ngamma delta")
        tap(1)
        tap(4, alt = true)
        assertEquals(listOf(Sel.caret(1), Sel.caret(4)), model.selections)
    }

    @Test
    fun aClickThenAnAltClickOnTheLineBelowAddsACursorNotACaretHandleDrag() {
        editor("alpha beta\ngamma delta")
        tap(1)
        tap(12, alt = true) // where the first click's caret handle hangs
        assertEquals(listOf(Sel.caret(1), Sel.caret(12)), model.selections)
    }

    @Test
    fun anAltClickThenAClickIsAnOrdinaryClick() {
        editor("alpha beta\ngamma delta")
        view.select(0, 0)
        tap(2, alt = true)
        tap(4)
        assertEquals(listOf(Sel.caret(4)), model.selections)
    }

    @Test
    fun clicksOnEitherSideOfAnAltClickAreNotADoubleTap() {
        editor("alpha beta\ngamma delta")
        tap(1)
        tap(8, alt = true)
        tap(2)
        assertEquals(listOf(Sel.caret(2)), model.selections)
    }

    @Test
    fun twoPlainClicksStillSelectTheWord() {
        editor("alpha beta\ngamma delta")
        tap(2, alt = true)
        tap(1)
        tapTime += 1000 // not a pair with the click before
        tap(7)
        tap(7)
        assertEquals(listOf(Sel(6, 10)), model.selections)
    }

    // ----- the fake model edits around selections like the core ----------------------------------

    private class Case(val text: String, val selections: List<Sel>, val before: Int, val after: Int)

    private fun sels(vararg at: Int) = at.map { Sel.caret(it) }

    private val cases = listOf(
        Case("a_bcdef", sels(1, 2), 1, 1),
        Case("abcdefgh", sels(2, 4), 3, 3),
        Case("abcdef", listOf(Sel(1, 3), Sel(3, 5)), 2, 2),
        Case("abcdefgh", listOf(Sel(1, 2), Sel(4, 6)), 1, 4),
        Case("abcdef", listOf(Sel(3, 1), Sel.caret(5)), 0, 2), // a backward selection meets a caret
        Case("a😀b😀c", sels(1, 4), 0, 1), // half a pair after each caret
        Case("a😀b😀c", sels(3, 6), 1, 0), // half a pair before each caret
        Case("ab\r\ncd\r\nef", sels(4, 8), 1, 0),
        Case("ab\r\ncd\r\nef", sels(2, 6), 0, 1),
        Case("abc", sels(0, 3), 5, 5),
        Case("abc", sels(1, 2), 0, 0),
    )

    private fun assertFakeMatchesTheCore(edit: (EditorModel, Int, Int) -> Unit) {
        for (case in cases) {
            for (primary in case.selections.indices) {
                val fake = FakeEditorModel(case.text, "a.txt")
                val core = RustEditorModel.create(case.text, "a.txt")
                try {
                    val name = "${case.text} ${case.selections} -${case.before} +${case.after} primary $primary"
                    for (m in listOf(fake, core)) {
                        m.setSelections(case.selections, primary)
                        edit(m, case.before, case.after)
                    }
                    assertEquals(name, state(core), state(fake))
                    assertEquals("$name: undo", core.undo(), fake.undo())
                    assertEquals("$name: after undo", state(core), state(fake))
                } finally {
                    core.close()
                    fake.close()
                }
            }
        }
    }

    private fun state(m: EditorModel) = Triple(m.text(), m.selections, m.primaryIndex)

    @Test
    fun theFakeDeletesUtf16UnitsAroundSelectionsLikeTheCore() =
        assertFakeMatchesTheCore { m, before, after -> m.deleteAroundSelections(before, after) }

    @Test
    fun theFakeDeletesCodePointsAroundSelectionsLikeTheCore() =
        assertFakeMatchesTheCore { m, before, after -> m.deleteCodePointsAroundSelections(before, after) }

    @Test
    fun theFakeReplacesCodePointsAroundSelectionsLikeTheCore() =
        assertFakeMatchesTheCore { m, before, after -> m.replaceCodePointsAroundSelections(before, after, "-", true) }
}
