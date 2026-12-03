package dev.ferride.editor

import android.app.Activity
import android.os.Looper
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

/**
 * VS Code snippets on the Kotlin side: the wrapper over the Rust parser and
 * expander (whose own cases live in `ferride-workspace`) and tab-stop
 * navigation in the editor view.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SnippetsTest {
    @Test
    fun parsesVsCodeSnippetFiles() {
        val list = Snippets.parse(
            """
            {
              // comments are allowed
              "For loop": { "prefix": ["for", "fori"], "body": ["for ${'$'}1 in ${'$'}2 {", "\t${'$'}0", "}"], "description": "Loop" },
              "One line": { "prefix": "log", "body": "console.log(${'$'}1);" },
              "Broken": { "prefix": "x" }
            }
            """.trimIndent(),
        )
        assertEquals(listOf("For loop", "One line"), list.map { it.name })
        assertEquals(listOf("for", "fori"), list[0].prefixes)
        assertEquals("for \$1 in \$2 {\n\t\$0\n}", list[0].body)
        assertEquals("Loop", list[0].description)
        assertEquals(null, list[1].description)
    }

    @Test
    fun aMalformedFileIsAnError() {
        assertThrows(Exception::class.java) { Snippets.parse("{ \"a\": ") }
        assertThrows(Exception::class.java) { Snippets.parse("[1]") }
    }

    @Test
    fun expandsPlaceholdersChoicesVariablesAndEscapes() {
        val e = Snippets.expand(
            "fn \${1:name}(\${2}) -> \${3|u32,i64|} {\n\t\$TM_FILENAME \${1} \\$ \$0\n}",
            indent = "    ",
            tab = "    ",
            variables = mapOf("TM_FILENAME" to "main.rs"),
        )
        assertEquals("fn name() -> u32 {\n        main.rs name \$ \n    }", e.text)
        assertEquals(listOf(1, 2, 3, 0), e.stops.map { it.index })
        val first = e.stops[0]
        assertEquals("the placeholder and its mirror", 2, first.ranges.size)
        assertEquals("name", e.text.substring(first.ranges[0].first, first.ranges[0].last + 1))
        assertEquals("name", e.text.substring(first.ranges[1].first, first.ranges[1].last + 1))
        assertEquals(listOf("u32", "i64"), e.stops[2].choices)
        // No $0: the final stop goes at the end.
        assertEquals(3, Snippets.expand("ab\${1:c}").stops.last().ranges.single().first)
    }

    @Test
    fun anEmptyStopIsAnEmptyRange() {
        val e = Snippets.expand("a\$1b")
        val r = e.stops.first().ranges.single()
        assertEquals(1, r.first)
        assertTrue(r.isEmpty())
        assertEquals(0, r.last + 1 - r.first)
    }

    @Test
    fun offsetsAreUtf16() {
        val e = Snippets.expand("😀\${1:é😀}")
        val r = e.stops.first().ranges.single()
        assertEquals("é😀", e.text.substring(r.first, r.last + 1))
        assertEquals(2, r.first)
    }

    @Test
    fun builtInSnippetsParseAndExpand() {
        val assets = ApplicationProvider.getApplicationContext<android.content.Context>().assets
        for (lang in listOf("rust", "python", "javascript", "typescript", "markdown")) {
            val list = assets.open("snippets/$lang.json").bufferedReader().use { Snippets.parse(it.readText()) }
            assertTrue("$lang has snippets", list.size >= 5)
            list.forEach {
                assertTrue("${it.name} has a prefix", it.prefixes.isNotEmpty())
                Snippets.expand(it.body)
            }
        }
    }

    private fun editor(text: String = "\n", file: String = "a.rs"): Pair<CodeEditorView, FakeEditorModel> =
        editorOver(FakeEditorModel(text, file))

    /** A view over [model] (the Rust-backed one for undo, the fake for the rest). */
    private fun <M : EditorModel> editorOver(model: M): Pair<CodeEditorView, M> {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = CodeEditorView(activity).apply { magnifierEnabled = false }
        view.setModel(model)
        activity.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()
        return view to model
    }

    /** The keyboard's connection: what the user types reaches the model through the view, as on a device. */
    private fun CodeEditorView.keyboard(): InputConnection = onCreateInputConnection(EditorInfo())!!

    @Test
    fun tabMovesThroughTheStops() {
        val (view, model) = editor()
        view.insertSnippet(Snippets.expand("fn \${1:name}(\${2:args}) {\n\t\$0\n}", tab = "    "))
        assertEquals("fn name(args) {\n    \n}\n", model.text())
        assertEquals(Sel(3, 7), model.selection)
        view.keyboard().commitText("run_all", 1) // typing replaces the placeholder
        view.indent() // Tab → next stop, shifted by what was typed
        assertEquals("args", model.textRange(model.selection.start, model.selection.end))
        view.indent() // Tab → $0
        assertEquals(model.text().indexOf("\n    \n") + 5, model.selection.head)
        view.indent() // the snippet ended: Tab indents again
        assertTrue(model.text().contains("\n        \n"))
    }

    @Test
    fun typingOverAPlaceholderSkipsTheStopsNestedInIt() {
        val (view, model) = editor()
        view.insertSnippet(Snippets.expand("fn f() \${1:-> \${2:()} }{\$3}\$0"))
        assertEquals("fn f() -> () {}\n", model.text())
        assertEquals("-> () ", model.textRange(model.selection.start, model.selection.end))
        view.keyboard().commitText("-> u8", 1) // replaces the whole placeholder, including stop 2
        view.indent()
        assertEquals("the empty stop between the braces", model.text().indexOf('{') + 1, model.selection.head)
        assertTrue(model.selection.isEmpty)
    }

    @Test
    fun aMirrorBeforeTheStopFollowsAComposingKeyboardWithoutDamagingTheTextAround() {
        val (view, model) = editor("unsnipped trailing text")
        val ic = view.keyboard()
        view.insertSnippet(Snippets.expand("\$1 = \${1:name}\$0"))
        assertEquals("name = nameunsnipped trailing text", model.text())
        ic.setComposingText("x", 1) // the first letter replaces the selected placeholder…
        assertEquals("x = xunsnipped trailing text", model.text())
        assertEquals("the composition moved with the shortened mirror", 4 to 5, view.composingRange())
        ic.commitText("xy", 1) // …and the keyboard then commits the word it composed
        assertEquals("xy = xyunsnipped trailing text", model.text())
        assertEquals(null, view.composingRange())
        ic.setComposingText("z", 1) // the next word replaces nothing it shouldn't
        ic.setComposingText("zw", 1)
        assertEquals("xyzw = xyzwunsnipped trailing text", model.text())
    }

    @Test
    fun aMirrorAfterTheStopNeedsNoRemapping() {
        val (view, model) = editor("tail")
        val ic = view.keyboard()
        view.insertSnippet(Snippets.expand("\${1:name} = \$1;"))
        ic.setComposingText("a", 1)
        ic.setComposingText("ab", 1)
        ic.commitText("abc", 1)
        assertEquals("abc = abc;tail", model.text())
        assertEquals(null, view.composingRange())
    }

    @Test
    fun oneUndoRestoresTheStopAndItsMirrorsTogether() {
        val (view, model) = editorOver(RustEditorModel.create("\n", "a.rs"))
        view.insertSnippet(Snippets.expand("\${1:name} = \$1\$0"))
        assertEquals("name = name\n", model.text())
        view.insertText("value") // a paste: not a typing edit, so it never merges with the mirror's write
        assertEquals("value = value\n", model.text())
        view.undo()
        assertEquals("one Undo reverts the paste in both copies", "name = name\n", model.text())
        view.redo()
        assertEquals("one Redo restores both", "value = value\n", model.text())
        view.undo()
        assertEquals("name = name\n", model.text())
    }

    @Test
    fun typedTextInAStopNeverUndoesWithoutItsMirror() {
        val (view, model) = editorOver(RustEditorModel.create("\n", "a.rs"))
        view.insertSnippet(Snippets.expand("\${1:name} = \$1\$0"))
        val ic = view.keyboard()
        ic.setComposingText("v", 1)
        ic.setComposingText("va", 1)
        ic.commitText("val", 1)
        assertEquals("val = val\n", model.text())
        var steps = 0
        while (model.text() != "name = name\n") {
            assertTrue("Undo reached the snippet as it was inserted", ++steps < 10)
            view.undo()
            val (first, mirror) = model.text().trimEnd().split(" = ")
            assertEquals("the copies agree after every Undo", first, mirror)
        }
    }

    @Test
    fun everyCopyOfANestedStopFollowsItsEdits() {
        val (view, model) = editor()
        view.insertSnippet(Snippets.expand("\${1:a\${2:b}c} = \$1\$0"))
        assertEquals("abc = abc\n", model.text())
        view.indent() // Tab → stop 2
        assertEquals("b", model.textRange(model.selection.start, model.selection.end))
        view.keyboard().commitText("Y", 1)
        assertEquals("both copies of stop 2 changed", "aYc = aYc\n", model.text())
        view.indent() // $0
        assertEquals("aYc = aYc".length, model.selection.head)
    }

    @Test
    fun replacingTheParentOfANestedStopUpdatesTheParentsMirrorWhole() {
        val (view, model) = editor()
        view.insertSnippet(Snippets.expand("\${1:a\${2:b}c} = \$1\$0"))
        view.keyboard().commitText("Z", 1) // replaces stop 1 and the stop nested in it
        assertEquals("Z = Z\n", model.text())
        view.indent() // stop 2 is gone: straight to $0
        assertEquals("Z = Z".length, model.selection.head)
    }

    @Test
    fun keepingAPlaceholderStillVisitsTheStopsInsideIt() {
        val (view, model) = editor()
        view.insertSnippet(Snippets.expand("\${1:a \${2:b}} \$0"))
        view.indent() // nothing typed: on to the nested stop
        assertEquals("b", model.textRange(model.selection.start, model.selection.end))
    }

    @Test
    fun movingAwayEndsTheSnippet() {
        val (view, model) = editor()
        view.insertSnippet(Snippets.expand("\${1:one} \${2:two}\$0"))
        model.selection = Sel.caret(model.length) // the user tapped elsewhere
        view.indent()
        assertTrue("Tab indented instead of visiting a stop", model.text().length > "one two\n".length)
        assertTrue(model.selection.isEmpty)
    }

    @Test
    fun escapeEndsTheSnippet() {
        val (view, model) = editor()
        view.insertSnippet(Snippets.expand("\${1:one} \${2:two}\$0"))
        view.escape()
        view.indent()
        assertTrue("the second stop wasn't visited", model.selection.isEmpty)
    }

    @Test
    fun aSnippetWithOnlyTheFinalStopStartsNoSession() {
        val (view, model) = editor()
        view.insertSnippet(Snippets.expand("println!()"))
        assertEquals(Sel.caret("println!()".length), model.selection)
        view.indent()
        assertTrue(model.text().startsWith("println!()"))
        assertFalse(model.selection.head == "println!()".length)
    }

    @Test
    fun aSnippetReplacesTheSelection() {
        val (view, model) = editor("ab cd\n")
        model.selection = Sel(0, 2)
        view.insertSnippet(Snippets.expand("[\$1]"))
        assertEquals("[] cd\n", model.text())
        assertEquals(Sel.caret(1), model.selection)
    }

    // ----- line endings the model converts -----------------------------------------------------

    private fun CodeEditorView.selected(): String = model!!.let { it.textRange(it.selection.start, it.selection.end) }

    private fun CodeEditorView.press(code: Int, shift: Boolean = false): Boolean =
        onKeyDown(code, KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, code, 0, if (shift) KeyEvent.META_SHIFT_ON else 0))

    @Test
    fun aCrlfBodyInAnLfFileKeepsItsStopsOnTheStoredTextAndTheTextAroundIt() {
        val (view, model) = editorOver(RustEditorModel.create("TAIL", "a.rs"))
        model.selection = Sel.caret(0)
        view.insertSnippet(Snippets.expand("line\r\n\${1:name}\$0"))
        assertEquals("the model stores LF", "line\nnameTAIL", model.text())
        assertEquals("the stop is `name`, not `ameT`", "name", view.selected())
        view.keyboard().commitText("x", 1)
        assertEquals("line\nxTAIL", model.text())
        view.indent() // $0
        assertEquals("line\nx".length, model.selection.head)
    }

    @Test
    fun anLfBodyInACrlfFileKeepsItsStopsOnTheStoredTextAndTheTextAroundIt() {
        val (view, model) = editorOver(RustEditorModel.create("x\r\nTAIL", "a.rs"))
        model.selection = Sel.caret(3)
        view.insertSnippet(Snippets.expand("a\n\${1:one}\n\${2:two}\$0"))
        assertEquals("x\r\na\r\none\r\ntwoTAIL", model.text())
        assertEquals("one", view.selected())
        view.keyboard().commitText("1", 1)
        view.indent()
        assertEquals("two", view.selected())
        view.keyboard().commitText("2", 1)
        assertEquals("x\r\na\r\n1\r\n2TAIL", model.text())
    }

    @Test
    fun mixedLineEndingsInTheBodyLandOnTheFilesEndingWithEveryStopInPlace() {
        val (view, model) = editorOver(RustEditorModel.create("a\nb\r\nTAIL", "a.rs"))
        model.selection = Sel.caret("a\nb\r\n".length)
        view.insertSnippet(Snippets.expand("m1\r\n\${1:A}\n\${2:B}\r\${3:C}\$0"))
        assertEquals("a\nb\r\nm1\r\nA\r\nB\r\nCTAIL", model.text())
        assertEquals("A", view.selected())
        view.indent()
        assertEquals("B", view.selected())
        view.indent()
        assertEquals("C", view.selected())
        view.keyboard().commitText("z", 1)
        assertEquals("a\nb\r\nm1\r\nA\r\nB\r\nzTAIL", model.text())
    }

    @Test
    fun theStopsOfALineEndingFreeBodyDoNotMove() {
        val (view, model) = editorOver(RustEditorModel.create("TAIL", "a.rs"))
        model.selection = Sel.caret(0)
        view.insertSnippet(Snippets.expand("\${1:a}\${2:b}\$0"))
        assertEquals("ab" + "TAIL", model.text())
        assertEquals("a", view.selected())
    }

    @Test
    fun snippetOffsetsFollowTheLineBreaksTheModelConverted() {
        // CRLF stored as LF: the offsets after the break come one earlier.
        assertEquals(listOf(0, 1, 1, 2, 3), snippetOffsets("a\r\nb", "a\nb").toList())
        // LF stored as CRLF: one later.
        assertEquals(listOf(0, 1, 3, 4), snippetOffsets("a\nb", "a\r\nb").toList())
        // A lone CR is a break too, and the kinds mix freely.
        assertEquals(listOf(0, 1, 2, 3), snippetOffsets("x\ry", "x\ny").toList())
        assertEquals(listOf(0, 1, 3, 4, 6, 7), snippetOffsets("a\rb\nc", "a\r\nb\r\nc").toList())
        // Identical texts map to themselves; anything else is kept in step inside the text.
        assertEquals(listOf(0, 1, 2), snippetOffsets("ab", "ab").toList())
        assertEquals(listOf(0, 1, 2), snippetOffsets("ab", "xyz").toList())
        assertEquals("never past the end of the stored text", listOf(0, 1, 1), snippetOffsets("ab", "x").toList())
    }

    // ----- a mirror next to the stop, nested stops, Shift+Tab ------------------------------------

    @Test
    fun anEmptyMirrorNextToTheStopNeverTakesTheCaret() {
        val (view, model) = editor("tail")
        model.selection = Sel.caret(0)
        view.insertSnippet(Snippets.expand("\$1\$1\$0"))
        val ic = view.keyboard()
        ic.commitText("a", 1)
        assertEquals("aatail", model.text())
        assertEquals("the caret stays after the typed text, before its mirror", Sel.caret(1), model.selection)
        ic.commitText("b", 1)
        assertEquals("abab" + "tail", model.text())
        assertEquals(Sel.caret(2), model.selection)
        // Deleting walks back the same way: the mirror follows and the caret stays put.
        view.press(KeyEvent.KEYCODE_DEL)
        assertEquals("aatail", model.text())
        assertEquals(Sel.caret(1), model.selection)
        view.press(KeyEvent.KEYCODE_DEL)
        assertEquals("tail", model.text())
        assertEquals(Sel.caret(0), model.selection)
        ic.commitText("c", 1)
        assertEquals("cctail", model.text())
        view.indent() // Tab: on to $0, after both copies
        assertEquals(Sel.caret(2), model.selection)
    }

    @Test
    fun aNestedStopShowsTheSameTextInEveryCopyAndEditsAllOfThem() {
        val (view, model) = editor()
        view.insertSnippet(Snippets.expand("\${2:z} \${1:a\${2:b}c} = \$1\$0"))
        assertEquals("z azc = azc\n", model.text())
        assertEquals("azc", view.selected())
        view.indent() // stop 2
        assertEquals("z", view.selected())
        assertEquals(Sel(0, 1), model.selection)
        view.keyboard().commitText("Q", 1)
        assertEquals("every copy of stop 2 changed", "Q aQc = aQc\n", model.text())
        view.indent() // $0
        assertEquals("Q aQc = aQc".length, model.selection.head)
    }

    @Test
    fun shiftTabGoesBackToThePreviousStopAndTabForwardAgain() {
        val (view, model) = editor()
        view.insertSnippet(Snippets.expand("\${1:one} \${2:two} \${3:three}\$0"))
        assertEquals("one", view.selected())
        assertTrue(view.press(KeyEvent.KEYCODE_TAB))
        assertEquals("two", view.selected())
        assertTrue(view.press(KeyEvent.KEYCODE_TAB))
        assertEquals("three", view.selected())
        assertTrue(view.press(KeyEvent.KEYCODE_TAB, shift = true))
        assertEquals("Shift+Tab went back, it didn't advance to \$0", "two", view.selected())
        assertTrue(view.snippetActive)
        assertTrue(view.press(KeyEvent.KEYCODE_TAB, shift = true))
        assertEquals("one", view.selected())
        assertTrue(view.press(KeyEvent.KEYCODE_TAB, shift = true))
        assertEquals("at the first stop it stays", "one", view.selected())
        assertEquals("one two three\n", model.text())
        assertTrue(view.press(KeyEvent.KEYCODE_TAB))
        assertEquals("two", view.selected())
    }

    @Test
    fun shiftTabSkipsAStopThatWasOverwritten() {
        val (view, model) = editor()
        view.insertSnippet(Snippets.expand("\${1:a \${2:b}}\${3:c}\$0"))
        view.keyboard().commitText("X", 1) // replaces stop 1 and with it stop 2
        view.press(KeyEvent.KEYCODE_TAB)
        assertEquals("c", view.selected())
        view.press(KeyEvent.KEYCODE_TAB, shift = true)
        assertEquals("stop 2 is gone: back to stop 1", "X", view.selected())
        assertEquals("Xc\n", model.text())
    }

    @Test
    fun shiftTabOutsideASnippetIsNotASnippetMove() {
        val (view, model) = editor("x\n")
        model.selection = Sel.caret(0)
        view.press(KeyEvent.KEYCODE_TAB, shift = true)
        assertFalse(view.snippetActive)
        assertTrue("it indents like Tab did before snippets", model.text().length > "x\n".length)
    }

    @Test
    fun endSnippetLeavesTheTextAndStopsTheWalk() {
        val (view, model) = editor()
        view.insertSnippet(Snippets.expand("\${1:name} = \$1\$0"))
        view.endSnippet()
        assertFalse(view.snippetActive)
        view.keyboard().commitText("v", 1)
        assertEquals("the mirror no longer follows", "v = name\n", model.text())
    }

    // ----- stops that share a boundary: their order in the body, and what is inside what -----------

    @Test
    fun anEmptyStopBeforeTheOneBeingTypedIntoStaysInFrontOfTheText() {
        val (view, model) = editor("tail")
        model.selection = Sel.caret(0)
        view.insertSnippet(Snippets.expand("\$2\$1\$0"))
        view.keyboard().commitText("a", 1) // stop 1
        assertEquals("atail", model.text())
        view.indent() // Tab: stop 2, which comes first in the body
        assertEquals("stop 2 is still in front of what was typed", Sel.caret(0), model.selection)
        view.keyboard().commitText("b", 1)
        assertEquals("ba" + "tail", model.text())
        view.indent() // $0, after both
        assertEquals(Sel.caret(2), model.selection)
    }

    @Test
    fun anEmptyStopAfterTheOneBeingTypedIntoFollowsTheText() {
        val (view, model) = editor("tail")
        model.selection = Sel.caret(0)
        view.insertSnippet(Snippets.expand("\$1\$2\$0"))
        view.keyboard().commitText("a", 1)
        view.indent()
        assertEquals(Sel.caret(1), model.selection)
        view.keyboard().commitText("b", 1)
        assertEquals("ab" + "tail", model.text())
    }

    @Test
    fun replacingTheInnerStopKeepsTheEnclosingStopSoShiftTabLandsOnIt() {
        val (view, model) = editor()
        view.insertSnippet(Snippets.expand("\${1:a} \${2:\${3:x}} = \$2\$0"))
        assertEquals("a x = x\n", model.text())
        view.indent() // stop 2: the same text as stop 3, which it encloses
        view.indent() // stop 3
        assertEquals("x", view.selected())
        view.keyboard().commitText("yy", 1)
        assertEquals("both copies show the new text", "a yy = yy\n", model.text())
        assertTrue(view.press(KeyEvent.KEYCODE_TAB, shift = true))
        assertEquals("Shift+Tab goes to stop 2, not past it to stop 1", Sel(2, 4), model.selection)
        assertTrue(view.press(KeyEvent.KEYCODE_TAB, shift = true))
        assertEquals("then stop 1", Sel(0, 1), model.selection)
        assertTrue(view.press(KeyEvent.KEYCODE_TAB))
        assertEquals("and forward again: stop 2", Sel(2, 4), model.selection)
        assertTrue(view.snippetActive)
    }

    @Test
    fun replacingTheEnclosingStopStillDropsTheStopInsideIt() {
        val (view, model) = editor()
        view.insertSnippet(Snippets.expand("\${1:a} \${2:\${3:x}}\$0"))
        view.indent() // stop 2
        view.keyboard().commitText("zz", 1) // replaces stop 2 whole, stop 3 with it
        view.indent()
        assertEquals("stop 3 is gone: straight to the final cursor", "a zz".length, model.selection.head)
        assertFalse(view.snippetActive)
    }

    // ----- replacing a parent whole takes its empty children with it ---------------------------------

    @Test
    fun anEmptyChildAtTheStartOfAReplacedParentIsGoneSoTabEndsAtTheFinalCursor() {
        val (view, model) = editor()
        view.insertSnippet(Snippets.expand("\${1:\$2a}\$0"))
        assertEquals("a", view.selected())
        view.keyboard().commitText("b", 1)
        assertEquals("b\n", model.text())
        view.indent()
        assertEquals("stop 2 sat inside the replaced text: on to \$0, after b", Sel.caret(1), model.selection)
        assertFalse(view.snippetActive)
    }

    @Test
    fun anEmptyChildAtTheEndOfAReplacedParentIsGoneToo() {
        val (view, model) = editor()
        view.insertSnippet(Snippets.expand("\${1:a\$2}\$0"))
        view.keyboard().commitText("b", 1)
        assertEquals("b\n", model.text())
        view.indent()
        assertEquals(Sel.caret(1), model.selection)
        assertFalse(view.snippetActive)
    }

    @Test
    fun theStopsBesideAReplacedParentStayOnTheWalk() {
        val (view, model) = editor()
        // 5 sits just before the parent, 4 just after it, 2 and 3 are the parent's own edge children.
        view.insertSnippet(Snippets.expand("\$5\${1:\$2a\$3}\$4\$0"))
        assertEquals("a", view.selected())
        view.keyboard().commitText("b", 1)
        assertEquals("b\n", model.text())
        view.indent()
        assertEquals("stop 4, right after the parent", Sel.caret(1), model.selection)
        view.indent()
        assertEquals("stop 5, right before it", Sel.caret(0), model.selection)
        view.indent()
        assertEquals("then \$0", Sel.caret(1), model.selection)
    }

    @Test
    fun anEditInsideAParentLeavesItsEmptyChildrenAlone() {
        val (view, model) = editor()
        view.insertSnippet(Snippets.expand("\${1:\$2ab}\$0"))
        assertEquals("ab", view.selected())
        view.select(1, 2) // only the b is replaced: the parent isn't (through the view, as a touch selection)
        view.keyboard().commitText("c", 1)
        assertEquals("ac\n", model.text())
        view.indent()
        assertEquals("stop 2 is still at the start of the parent", Sel.caret(0), model.selection)
    }

    // ----- mirrors and the size of the snippet ----------------------------------------------------

    private val paste128KiB = ("x".repeat(63) + "\n").repeat(2048)

    @Test
    fun aPasteThatWouldGrowTheCopiesPastTheLimitKeepsTheEditAndEndsTheWalk() {
        val (view, model) = editor()
        val ended = mutableListOf<String>()
        view.onSnippetEnded = { ended += it }
        view.insertSnippet(Snippets.expand("\$1".repeat(4095) + "\$0"))
        assertTrue(view.snippetActive)
        view.keyboard().commitText(paste128KiB, 1) // 4,094 copies of 128 KiB: about 512 MiB
        assertEquals("the user's text is there and no copy was written", paste128KiB + "\n", model.text())
        assertFalse("the walk is over", view.snippetActive)
        assertEquals(1, ended.size)
        assertTrue(ended.single(), ended.single().startsWith("The snippet ended") && "1,048,576" in ended.single())
        assertTrue("one Undo takes the paste back", model.undo())
        assertEquals("\n", model.text())
    }

    @Test
    fun aSmallPasteStillReachesEveryCopy() {
        val (view, model) = editor()
        val ended = mutableListOf<String>()
        view.onSnippetEnded = { ended += it }
        view.insertSnippet(Snippets.expand("\$1".repeat(4095) + "\$0"))
        view.keyboard().commitText("y".repeat(20), 1)
        assertEquals("y".repeat(20 * 4095) + "\n", model.text())
        assertTrue(view.snippetActive)
        assertTrue(ended.isEmpty())
    }

    @Test
    fun theCopiesAreMeasuredAsOneBatchAtAndJustAboveTheLimit() {
        fun session(limit: Int): Pair<SnippetSession, FakeEditorModel> {
            val m = FakeEditorModel("", "a.rs")
            val e = Snippets.expand("\$1 \$1 \$1\$0") // "  ": the stop and two copies
            m.replace(0, 0, e.text, false)
            return SnippetSession.create(m, e, 0, e.text.length, limit) to m
        }
        // Typing "ab" makes 4 characters and its two copies add 4 more: 8.
        val (atLimit, m1) = session(limit = 8)
        m1.selection = Sel.caret(0)
        atLimit.snapshot(m1) // as the view does after it places the caret itself
        m1.insert("ab", true)
        assertTrue(atLimit.onEdit(m1))
        assertEquals("ab ab ab", m1.text())
        assertNull(atLimit.endReason)

        val (over, m2) = session(limit = 7)
        m2.selection = Sel.caret(0)
        over.snapshot(m2)
        m2.insert("ab", true)
        assertFalse("one character over: the walk ends", over.onEdit(m2))
        assertEquals("no copy was written, not even the first", "ab  ", m2.text())
        assertTrue(over.endReason!!.contains("7 characters"))
    }

    // ----- Undo and Redo of a mirrored edit -----------------------------------------------------

    @Test
    fun redoPutsTheCaretWhereTheUserHadItNotAfterTheMirror() {
        val (view, model) = editorOver(RustEditorModel.create("tail", "a.rs"))
        model.selection = Sel.caret(0)
        view.insertSnippet(Snippets.expand("\$1\$1\$0"))
        view.keyboard().commitText("a", 1)
        assertEquals("aatail", model.text())
        assertEquals("the caret is after the typed text, before its mirror", Sel.caret(1), model.selection)

        view.undo()
        assertEquals("tail", model.text())
        view.redo()
        assertEquals("aatail", model.text())
        assertEquals("Redo gives the same caret back", Sel.caret(1), model.selection)

        // Undo and Redo again: still the same.
        view.undo()
        assertEquals("tail", model.text())
        view.redo()
        assertEquals("aatail", model.text())
        assertEquals(Sel.caret(1), model.selection)
    }
}
