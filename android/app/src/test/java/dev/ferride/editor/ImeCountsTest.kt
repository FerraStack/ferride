package dev.ferride.editor

import android.app.Activity
import android.os.Looper
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

/**
 * The counts a keyboard passes: lengths far past the document, and, with several cursors, counts that are UTF-16 units
 * of the primary cursor's text while another cursor has emoji where that one has letters. Over the Rust core.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImeCountsTest {
    private lateinit var view: CodeEditorView
    private lateinit var model: EditorModel
    private lateinit var ic: InputConnection

    private fun native(text: String) {
        freeTheDocument()
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        view = CodeEditorView(activity).apply { magnifierEnabled = false }
        model = RustEditorModel.create(text, "a.txt")
        view.setModel(model)
        view.imeSink = RecordingImeSink()
        activity.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()
        ic = view.onCreateInputConnection(EditorInfo())
    }

    @After
    fun freeTheDocument() {
        if (::model.isInitialized) {
            view.setModel(null)
            model.close()
        }
    }

    private val heads get() = model.selections.map { it.head }

    private fun carets(vararg at: Int, primary: Int) = model.setSelections(at.map { Sel.caret(it) }, primary)

    // ----- lengths past the document -------------------------------------------------------------

    private class Delete(val before: Int, val after: Int, val left: String, val caret: Int)

    /** On [text] with the selection [from]..[to], each deletion leaves what it says. */
    private fun assertDeletes(text: String, from: Int, to: Int, inCodePoints: Boolean, vararg cases: Delete) {
        for (case in cases) {
            native(text)
            model.selection = Sel(from, to)
            val name = "before=${case.before} after=${case.after} inCodePoints=$inCodePoints"
            val done = if (inCodePoints) {
                ic.deleteSurroundingTextInCodePoints(case.before, case.after)
            } else {
                ic.deleteSurroundingText(case.before, case.after)
            }
            assertTrue(name, done)
            assertEquals(name, case.left, model.text())
            assertEquals(name, case.caret, model.selection.start)
        }
    }

    @Test
    fun aHugeLengthAfterTheCursorDeletesToTheEnd() = assertDeletes(
        "abc", 1, 1, inCodePoints = false,
        Delete(0, Int.MAX_VALUE, "a", 1),
        Delete(0, Int.MAX_VALUE - 1, "a", 1),
        Delete(0, 3, "a", 1),
        Delete(0, 2, "a", 1),
        Delete(0, 1, "ac", 1),
    )

    @Test
    fun aHugeLengthBeforeTheCursorDeletesToTheStart() = assertDeletes(
        "abc", 2, 2, inCodePoints = false,
        Delete(Int.MAX_VALUE, 0, "c", 0),
        Delete(Int.MAX_VALUE - 1, 0, "c", 0),
        Delete(3, 0, "c", 0),
        Delete(Int.MAX_VALUE, Int.MAX_VALUE, "", 0),
    )

    @Test
    fun hugeLengthsKeepTheSelectedText() = assertDeletes(
        "abcdef", 2, 4, inCodePoints = false,
        Delete(Int.MAX_VALUE, Int.MAX_VALUE, "cd", 0),
        Delete(0, Int.MAX_VALUE, "abcd", 2),
        Delete(Int.MAX_VALUE, 0, "cdef", 0),
    )

    @Test
    fun aHugeCodePointCountAfterTheCursorDeletesToTheEnd() = assertDeletes(
        "a😀b😀c", 3, 3, inCodePoints = true,
        Delete(0, Int.MAX_VALUE, "a😀", 3),
        Delete(0, Int.MAX_VALUE / 2 + 1, "a😀", 3), // twice this is past Int
        Delete(0, Int.MAX_VALUE / 2, "a😀", 3),
        Delete(0, 2, "a😀c", 3),
    )

    @Test
    fun aHugeCodePointCountBeforeTheCursorDeletesToTheStart() = assertDeletes(
        "a😀b😀c", 4, 4, inCodePoints = true,
        Delete(Int.MAX_VALUE, 0, "😀c", 0),
        Delete(Int.MAX_VALUE / 2 + 1, 0, "😀c", 0),
        Delete(Int.MAX_VALUE / 2, 0, "😀c", 0),
        Delete(Int.MAX_VALUE, Int.MAX_VALUE, "", 0),
        Delete(2, 0, "a😀c", 1),
    )

    @Test
    fun negativeLengthsDeleteNothing() {
        for (inCodePoints in listOf(false, true)) {
            assertDeletes(
                "abc", 1, 1, inCodePoints,
                Delete(-1, -1, "abc", 1),
                Delete(Int.MIN_VALUE, Int.MIN_VALUE, "abc", 1),
                Delete(0, 0, "abc", 1),
            )
        }
    }

    @Test
    fun hugeLengthsWithSeveralCursorsDeleteEverythingAfterTheFirst() {
        for (inCodePoints in listOf(false, true)) {
            for (primary in listOf(0, 1)) {
                native("ab😀\ncd")
                carets(1, 6, primary = primary)
                if (inCodePoints) {
                    ic.deleteSurroundingTextInCodePoints(0, Int.MAX_VALUE)
                } else {
                    ic.deleteSurroundingText(0, Int.MAX_VALUE)
                }
                // The first cursor reaches as far as the second one, which takes the rest.
                assertEquals("inCodePoints=$inCodePoints primary=$primary", "a", model.text())
                assertEquals(listOf(1), heads)
            }
        }
    }

    // ----- replacement with several cursors: counts are those of the primary cursor's text -------

    @Test
    fun replaceTextTakesAsManyCharactersBeforeEveryCursor() {
        native("teh\nab😀")
        carets(3, 8, primary = 0)
        ic.replaceText(0, 3, "the", 1, null) // "eh" becomes "he"
        assertEquals("the\nahe", model.text())
        assertEquals(listOf(3, 7), heads)
    }

    @Test
    fun aCommitOverTheComposingRangeTakesAsManyCharactersBeforeEveryCursor() {
        native("teh\nab😀")
        carets(3, 8, primary = 0)
        ic.setComposingRegion(0, 3)
        ic.commitText("the", 1)
        assertEquals("the\nahe", model.text())
        assertEquals(listOf(3, 7), heads)
    }

    @Test
    fun aCompositionOverAnEmojiAtThePrimaryCursorTakesTwoCharactersElsewhere() {
        native("wxyz\na😀")
        carets(4, 8, primary = 1)
        ic.setComposingRegion(5, 8) // three units, two characters
        ic.setComposingText("ok", 1)
        assertEquals("wxok\nok", model.text())
        assertEquals(listOf(4, 7), heads)
        assertEquals(5 to 7, view.composingRange())
    }

    @Test
    fun enterOverTheComposingRangeTakesAsManyCharactersAtEveryCursor() {
        native("ab😀\nteh")
        carets(4, 8, primary = 1)
        ic.setComposingRegion(5, 8)
        ic.commitText("\n", 1)
        assertEquals("\n\n\n", model.text())
    }

    @Test
    fun aReplacementAfterTheCursorTakesAsManyCharactersAtEveryCursor() {
        native("abcd\n😀xy")
        carets(0, 5, primary = 0)
        ic.replaceText(0, 2, "Z", 1, null)
        assertEquals("Zcd\nZy", model.text())
        assertEquals(listOf(1, 5), heads)
    }

    @Test
    fun theCursorPassesAsManyKeptCharactersAtEveryCursor() {
        // "abc" becomes "Xbc": only "a" changes, and the cursor goes past the two characters that stay.
        for ((other, replaced) in listOf("😀uv" to "Xuv", "z😀😀" to "X😀😀")) {
            native("abc\n$other")
            carets(0, 4, primary = 0)
            ic.replaceText(0, 3, "Xbc", 1, null)
            assertEquals("Xbc\n$replaced", model.text())
            assertEquals(replaced, listOf(3, 4 + replaced.length), heads)
        }
    }

    @Test
    fun aCursorPositionAfterTheTextCountsCharactersAtEveryCursor() {
        native("ab\n😀c")
        carets(0, 3, primary = 0)
        ic.commitText("x", 2) // one character past the inserted text
        assertEquals("xab\nx😀c", model.text())
        assertEquals(listOf(2, 7), heads)
    }

    @Test
    fun aCursorPositionBeforeTheTextCountsCharactersAtEveryCursor() {
        native("a😀\ncd")
        carets(3, 6, primary = 1)
        ic.commitText("x", -2) // two characters before the inserted text
        assertEquals("a😀x\ncdx", model.text())
        assertEquals(listOf(0, 5), heads)
    }

    @Test
    fun aCursorPositionPastTheDocumentStopsAtItsEnds() {
        native("ab\n😀c")
        carets(0, 3, primary = 0)
        ic.commitText("x", Int.MAX_VALUE)
        assertEquals(listOf(model.length), heads)

        native("ab\n😀c")
        carets(2, 6, primary = 1)
        ic.commitText("x", Int.MIN_VALUE)
        assertEquals(listOf(0), heads)
    }
}
