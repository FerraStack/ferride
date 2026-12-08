package dev.ferride.editor

import android.app.Activity
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

/**
 * Split editor: two real [CodeEditorView]s on one document. The document holds one selection, so it
 * belongs to the view that last acted on it; a scroll in the other pane must not take it, and every
 * keyboard / accessibility action acts on its own view's caret.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SplitViewsTest {
    private val text = (1..120).joinToString("\n") { "line $it of the shared document" } + "\n"
    private lateinit var left: CodeEditorView
    private lateinit var right: CodeEditorView
    private lateinit var model: FakeEditorModel

    @Before
    fun setUp() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        left = CodeEditorView(activity).apply { magnifierEnabled = false }
        right = CodeEditorView(activity).apply { magnifierEnabled = false }
        model = FakeEditorModel(text, "main.rs")
        left.setModel(model)
        right.setModel(model)
        row.addView(left, LinearLayout.LayoutParams(600, 900))
        row.addView(right, LinearLayout.LayoutParams(600, 900))
        activity.setContentView(row, ViewGroup.LayoutParams(1200, 900))
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private var downTime = 0L

    private fun touch(view: CodeEditorView, action: Int, x: Float, y: Float) {
        if (action == MotionEvent.ACTION_DOWN) downTime = SystemClock.uptimeMillis()
        val e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
        view.dispatchTouchEvent(e)
        e.recycle()
    }

    private fun tap(view: CodeEditorView, offset: Int) {
        val p = view.pointOf(offset)
        touch(view, MotionEvent.ACTION_DOWN, p.x, p.y)
        touch(view, MotionEvent.ACTION_UP, p.x, p.y)
        idle()
    }

    private fun scrollDrag(view: CodeEditorView) {
        val p = view.pointOf(0)
        touch(view, MotionEvent.ACTION_DOWN, p.x + 100f, p.y + 400f)
        touch(view, MotionEvent.ACTION_MOVE, p.x + 100f, p.y + 200f)
        touch(view, MotionEvent.ACTION_MOVE, p.x + 100f, p.y + 40f)
        touch(view, MotionEvent.ACTION_UP, p.x + 100f, p.y + 40f)
        idle()
    }

    /** Carets inside "line 2" and "line 6" (mid-word, so a tap there can only mean that offset). */
    private val lineTwo get() = text.indexOf("line 2 ") + 2
    private val lineSix get() = text.indexOf("line 6 ") + 2

    @Test
    fun aScrollOnlyDragInTheOtherPaneKeepsTheSelectionWhereItWas() {
        left.select(lineTwo, lineTwo)
        scrollDrag(right)
        assertEquals("the document's selection is still the left view's", Sel.caret(lineTwo), model.selection)
        assertEquals(Sel.caret(lineTwo), left.shownSelection())
        // Keyboard text from the left view still lands at its caret.
        left.requestFocus()
        left.onCreateInputConnection(EditorInfo()).commitText("X", 1)
        assertEquals('X', model.text()[lineTwo])
    }

    @Test
    fun aTapInAPaneMovesTheSelectionThereAndTheOtherViewKeepsItsOwn() {
        left.select(lineTwo, lineTwo)
        tap(right, lineSix)
        assertEquals(Sel.caret(lineSix), model.selection)
        assertEquals(Sel.caret(lineSix), right.shownSelection())
        assertEquals("the left view remembers its caret", Sel.caret(lineTwo), left.shownSelection())
    }

    @Test
    fun keyboardTextFromTheOtherViewsConnectionLandsAtItsOwnCaret() {
        left.select(lineTwo, lineTwo)
        tap(right, lineSix) // the right view owns the selection now
        val ic = left.onCreateInputConnection(EditorInfo()) // the keyboard is attached to the left view
        // The commit acts on the left view's caret, not the right one's.
        assertTrue(ic.commitText("X", 1))
        assertEquals('X', model.text()[lineTwo])
        assertEquals(Sel.caret(lineTwo + 1), model.selection)
        assertEquals(Sel.caret(lineTwo + 1), left.shownSelection())
    }

    @Test
    fun imeDeletionAndSelectionActOnTheCallingViewsCaret() {
        left.select(lineTwo, lineTwo)
        tap(right, lineSix)
        val ic = left.onCreateInputConnection(EditorInfo())
        // One character before the left caret goes ("li|ne 2" loses the "i").
        assertTrue(ic.deleteSurroundingText(1, 0))
        assertEquals("lne 2 of the shared document", model.text().substring(lineTwo - 2).lineSequence().first())
        // The right view takes the selection back through its own connection.
        tap(right, lineSix - 1)
        val icRight = right.onCreateInputConnection(EditorInfo())
        assertTrue(ic.setSelection(0, 0))
        assertEquals("a selection set through the left connection is the left view's", Sel.caret(0), left.shownSelection())
        assertTrue(icRight.setSelection(3, 3))
        assertEquals(Sel.caret(3), model.selection)
        assertEquals(Sel.caret(3), right.shownSelection())
    }

    @Test
    fun theViewThatLeavesTheDocumentHandsItsSelectionToTheOther() {
        left.select(lineTwo, lineTwo)
        tap(right, lineSix) // right owns it; left remembers lineTwo
        right.setModel(null) // the right group switched to another file or closed
        assertEquals("the left view's own caret is the document's again", Sel.caret(lineTwo), model.selection)
        assertEquals(Sel.caret(lineTwo), left.shownSelection())
        // Then the left view owns it outright: typing needs no hand-over.
        left.requestFocus()
        left.onCreateInputConnection(EditorInfo()).commitText("Y", 1)
        assertEquals('Y', model.text()[lineTwo])
    }

    @Test
    fun eachViewKeepsItsOwnCursorsAndTypesAtThemOnly() {
        left.select(lineTwo, lineTwo)
        left.insertCursor(above = false)
        tap(right, lineSix)
        assertEquals("the right view has one caret of its own", listOf(Sel.caret(lineSix)), model.selections)
        assertEquals(2, left.shownCursors()!!.all.size)
        right.insertCursor(above = false)
        right.insertCursor(above = false)
        assertEquals(3, right.shownCursors()!!.all.size)
        // The keyboard attached to the left view types at the left view's two cursors.
        assertTrue(left.onCreateInputConnection(EditorInfo()).commitText("X", 1))
        assertEquals(listOf(2, 3), model.text().lines().withIndex().filter { 'X' in it.value }.map { it.index + 1 })
        assertEquals(2, left.shownCursors()!!.all.size)
        assertEquals(3, right.shownCursors()!!.all.size)
    }

    @Test
    fun theViewThatLeavesHandsAllTheOtherViewsCursorsBack() {
        left.select(lineTwo, lineTwo)
        left.insertCursor(above = false)
        val mine = model.selections
        tap(right, lineSix)
        right.setModel(null)
        assertEquals(mine, model.selections)
        assertEquals(mine, left.shownCursors()!!.all)
    }

    @Test
    fun aNonOwnerLeavingKeepsTheOwnersSelection() {
        left.select(lineTwo, lineTwo)
        tap(right, lineSix)
        left.setModel(null)
        assertEquals(Sel.caret(lineSix), model.selection)
        assertEquals(Sel.caret(lineSix), right.shownSelection())
    }

    @Test
    fun takingFocusTakesTheSelection() {
        left.select(lineTwo, lineTwo)
        tap(right, lineSix)
        left.requestFocus()
        assertEquals(Sel.caret(lineTwo), model.selection)
        assertEquals(Sel.caret(lineTwo), left.shownSelection())
        // The other view now draws its own remembered caret.
        assertEquals(Sel.caret(lineSix), right.shownSelection())
    }

    @Test
    fun accessibilityReadsItsOwnSelectionAndActionsClaimFirst() {
        left.select(lineTwo, lineTwo)
        tap(right, lineSix)
        val info = left.createAccessibilityNodeInfo()
        assertEquals("reading doesn't take the document's selection", Sel.caret(lineSix), model.selection)
        assertEquals(lineTwo, info.textSelectionStart)
        val args = Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, lineTwo + 3)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, lineTwo + 3)
        }
        assertTrue(left.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args))
        assertEquals(Sel.caret(lineTwo + 3), model.selection)
        assertEquals(Sel.caret(lineTwo + 3), left.shownSelection())
    }
}
