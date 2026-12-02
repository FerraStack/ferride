package dev.ferride.editor

import android.app.Activity
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private fun editor(text: String = "\n", file: String = "a.rs"): Pair<CodeEditorView, FakeEditorModel> {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = CodeEditorView(activity).apply { magnifierEnabled = false }
        val model = FakeEditorModel(text, file)
        view.setModel(model)
        activity.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()
        return view to model
    }

    @Test
    fun tabMovesThroughTheStops() {
        val (view, model) = editor()
        view.insertSnippet(Snippets.expand("fn \${1:name}(\${2:args}) {\n\t\$0\n}", tab = "    "))
        assertEquals("fn name(args) {\n    \n}\n", model.text())
        assertEquals(Sel(3, 7), model.selection)
        model.insert("run_all", true) // typing replaces the placeholder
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
        model.insert("-> u8", true) // replaces the whole placeholder, including stop 2
        view.indent()
        assertEquals("the empty stop between the braces", model.text().indexOf('{') + 1, model.selection.head)
        assertTrue(model.selection.isEmpty)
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
}
