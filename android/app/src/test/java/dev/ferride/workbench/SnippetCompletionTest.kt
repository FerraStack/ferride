package dev.ferride.workbench

import android.app.Activity
import android.os.Looper
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.ferride.editor.CodeEditorView
import dev.ferride.editor.Sel
import dev.ferride.editor.Snippets
import java.util.Calendar
import java.util.GregorianCalendar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

/**
 * Snippets in the completion popup (no language server involved), the Insert
 * Snippet quick pick, the snippet store and the snippet variables.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SnippetCompletionTest {
    private val rust = Snippets.parse(
        """
        {
          "fn": { "prefix": "fn", "body": ["fn ${'$'}{1:name}(${'$'}{2}) {", "\t${'$'}0", "}"], "description": "Function" },
          "pub fn": { "prefix": "pfn", "body": "pub fn ${'$'}{1:name}() {}", "description": "Public function" },
          "for": { "prefix": ["for", "fori"], "body": ["for ${'$'}{1:item} in ${'$'}{2:iter} {", "\t${'$'}0", "}"] },
          "println": { "prefix": "println", "body": "println!(\"${'$'}{1}\");${'$'}0", "description": "println!" }
        }
        """.trimIndent(),
    )
    private val markdown = Snippets.parse(
        """{ "link": { "prefix": "link", "body": "[${'$'}{1:${'$'}{TM_SELECTED_TEXT:text}}](${'$'}{2:https://link})${'$'}0", "description": "Insert link" } }""",
    )

    private fun state(file: String = "a.rs", text: String = ""): WorkbenchState {
        val s = WorkbenchState(
            FakeWorkspaceBackend(initialFiles = mapOf(file to text)),
            CoroutineScope(Dispatchers.Unconfined),
            Dispatchers.Unconfined,
            settingsStore = InMemorySettingsStore(),
        )
        s.snippetLoader = { language ->
            when (language) {
                "rust" -> rust
                "markdown" -> markdown
                else -> emptyList()
            }
        }
        s.start(file)
        return s
    }

    /** Types [text] at the end of the file one character at a time, as the keyboard would. */
    private fun type(s: WorkbenchState, text: String) {
        val tab = s.activeTab!!
        val m = tab.model!!
        for (ch in text) {
            m.selection = Sel.caret(m.length)
            m.insert(ch.toString(), true)
            s.onEditorChanged(tab, true)
        }
    }

    private fun key(s: WorkbenchState, code: Int) = s.onEditorKeyDown(code, KeyEvent(KeyEvent.ACTION_DOWN, code))

    private fun labels(s: WorkbenchState) = s.lsp.completionPopup!!.filteredItems.map { it.label }

    // ----- prefix completion ------------------------------------------------------------------

    @Test
    fun typingAPrefixOffersTheSnippetsThatStartWithIt() {
        val s = state()
        type(s, "f")
        assertEquals("prefix matches first, then names that contain it", listOf("fn", "for", "fori", "pfn"), labels(s))
        val row = s.lsp.completionPopup!!.filteredItems.first()
        assertEquals("Snippet: Function", row.detail)
        assertNotNull(row.snippet)
        type(s, "n")
        assertEquals("an exact match comes first", listOf("fn", "pfn"), labels(s))
    }

    @Test
    fun aSnippetWithoutADescriptionShowsItsName() {
        val s = state()
        type(s, "for")
        assertEquals(listOf("for", "fori"), labels(s))
        assertEquals("Snippet: for", s.lsp.completionPopup!!.filteredItems[0].detail)
    }

    @Test
    fun nothingOpensForAWordNoSnippetStartsWith() {
        val s = state()
        type(s, "x")
        assertNull(s.lsp.completionPopup)
        type(s, " fn") // a new word
        assertNotNull(s.lsp.completionPopup)
    }

    @Test
    fun aLanguageWithoutSnippetsOffersNone() {
        val s = state(file = "a.py")
        type(s, "fn")
        assertNull(s.lsp.completionPopup)
    }

    @Test
    fun deletingDoesNotOpenThePopup() {
        val s = state(text = "fnx")
        val tab = s.activeTab!!
        val m = tab.model!!
        m.selection = Sel.caret(m.length)
        m.backspace()
        s.onEditorChanged(tab, true)
        assertEquals("fn", m.text())
        assertNull(s.lsp.completionPopup)
    }

    @Test
    fun aSelectionDoesNotOpenThePopup() {
        val s = state(text = "f")
        val tab = s.activeTab!!
        val m = tab.model!!
        m.selection = Sel(0, 1)
        m.insert("fn", true)
        m.selection = Sel(0, 2)
        s.onEditorChanged(tab, true)
        assertNull(s.lsp.completionPopup)
    }

    @Test
    fun theFirstKeystrokeInAFreshTabOpensIt() {
        val s = state()
        // The tab was opened empty; its first character is typing.
        type(s, "f")
        assertNotNull(s.lsp.completionPopup)
    }

    @Test
    fun thePopupFollowsWhatIsTypedAndClosesWhenNothingMatches() {
        val s = state()
        type(s, "p")
        assertEquals(listOf("println", "pfn"), labels(s))
        type(s, "r")
        assertEquals(listOf("println"), labels(s))
        type(s, "z")
        assertNull("no snippet prefix starts with prz", s.lsp.completionPopup)
    }

    @Test
    fun aNonWordCharacterClosesIt() {
        val s = state()
        type(s, "fn")
        assertNotNull(s.lsp.completionPopup)
        type(s, "(")
        assertNull(s.lsp.completionPopup)
    }

    @Test
    fun movingTheCaretBeforeTheWordClosesIt() {
        val s = state(text = "x ")
        type(s, "fn")
        val tab = s.activeTab!!
        tab.model!!.selection = Sel.caret(0)
        s.onEditorChanged(tab, false)
        assertNull(s.lsp.completionPopup)
    }

    @Test
    fun triggerSuggestListsTheSnippetsWithoutALanguageServer() {
        val s = state()
        s.lsp.triggerCompletion()
        assertEquals(listOf("fn", "for", "fori", "println", "pfn"), labels(s))
        s.lsp.dismissCompletion()
        type(s, "pr")
        s.lsp.dismissCompletion()
        s.lsp.triggerCompletion()
        assertEquals(listOf("println"), labels(s))
    }

    @Test
    fun triggerSuggestFindsNothingForALanguageWithoutSnippets() {
        val s = state(file = "a.py")
        s.lsp.triggerCompletion()
        assertNull(s.lsp.completionPopup)
    }

    @Test
    fun escapeAndArrowKeysWorkOnTheSnippetPopup() {
        val s = state()
        type(s, "f")
        assertTrue(key(s, KeyEvent.KEYCODE_DPAD_DOWN))
        assertEquals(1, s.lsp.completionPopup!!.selectedIndex)
        assertTrue(key(s, KeyEvent.KEYCODE_DPAD_UP))
        assertEquals(0, s.lsp.completionPopup!!.selectedIndex)
        assertTrue(key(s, KeyEvent.KEYCODE_ESCAPE))
        assertNull(s.lsp.completionPopup)
    }

    // ----- accepting --------------------------------------------------------------------------

    @Test
    fun enterReplacesThePrefixWithTheExpandedSnippet() {
        val s = state()
        type(s, "fn")
        assertTrue(key(s, KeyEvent.KEYCODE_ENTER))
        assertNull(s.lsp.completionPopup)
        val m = s.activeModel!!
        assertEquals("fn name() {\n    \n}", m.text())
        assertEquals("the first stop is selected", "name", m.textRange(m.selection.start, m.selection.end))
    }

    @Test
    fun tabAcceptsAndFollowsTheLineIndentation() {
        val s = state(text = "mod m {\n    ")
        type(s, "fn")
        assertTrue(key(s, KeyEvent.KEYCODE_TAB))
        assertEquals("mod m {\n    fn name() {\n        \n    }", s.activeModel!!.text())
    }

    @Test
    fun theWordBeforeThePrefixIsKept() {
        val s = state(text = "pub ")
        type(s, "fn")
        key(s, KeyEvent.KEYCODE_ENTER)
        assertEquals("pub fn name() {\n    \n}", s.activeModel!!.text())
    }

    @Test
    fun anAcceptedSnippetDoesNotReopenThePopup() {
        val s = state()
        type(s, "pfn")
        key(s, KeyEvent.KEYCODE_ENTER)
        assertEquals("pub fn name() {}", s.activeModel!!.text())
        assertNull(s.lsp.completionPopup)
        // A new word typed afterwards offers snippets again.
        type(s, " f")
        assertNotNull(s.lsp.completionPopup)
    }

    @Test
    fun clickingARowAcceptsIt() {
        val s = state()
        type(s, "pr")
        val row = s.lsp.completionPopup!!.filteredItems.single()
        assertTrue(s.lsp.acceptCompletion(row))
        assertEquals("println!(\"\");", s.activeModel!!.text())
        assertEquals("the caret is in the quotes", 10, s.activeModel!!.selection.head)
    }

    @Test
    fun theEditorViewWalksTheStopsAfterAccepting() {
        val s = state()
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = CodeEditorView(activity).apply { magnifierEnabled = false }
        view.setModel(s.activeModel!!)
        activity.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()
        s.editor = view
        type(s, "fn")
        key(s, KeyEvent.KEYCODE_ENTER)
        val m = s.activeModel!!
        assertEquals("name", m.textRange(m.selection.start, m.selection.end))
        view.indent()
        assertEquals("the empty parameter list", "fn name(".length, m.selection.head)
        view.indent()
        assertEquals("fn name() {\n    ".length, m.selection.head)
    }

    @Test
    fun theSelectedTextIsOnlyUsedWhenInsertingOverASelection() {
        val s = state(file = "a.md", text = "word")
        val m = s.activeModel!!
        m.selection = Sel(0, 4)
        s.insertSnippet(markdown.single())
        assertEquals("[word](https://link)", m.text())
        assertEquals("word", m.textRange(m.selection.start, m.selection.end))

        val t = state(file = "b.md")
        type(t, "li")
        key(t, KeyEvent.KEYCODE_ENTER)
        assertEquals("[text](https://link)", t.activeModel!!.text())
    }

    // ----- Insert Snippet ---------------------------------------------------------------------

    @Test
    fun insertSnippetListsTheLanguagesSnippetsByPrefix() {
        val s = state()
        s.commands.get(CommandIds.INSERT_SNIPPET)!!.run()
        val pick = s.quickPick!!
        assertEquals("Select a snippet", pick.placeholder)
        val items = pick.items()
        assertEquals(listOf("fn", "for", "pfn", "println"), items.map { it.label })
        assertEquals(listOf("Function", "for", "Public function", "println!"), items.map { it.description })
        items.first { it.label == "pfn" }.run()
        assertFalse(s.paletteOpen)
        assertEquals("pub fn name() {}", s.activeModel!!.text())
    }

    @Test
    fun insertSnippetSaysWhenTheLanguageHasNone() {
        val s = state(file = "a.py")
        val items = s.snippetPick().items()
        assertEquals(listOf("No snippets for Python"), items.map { it.label })
        items.single().run()
        assertEquals("", s.activeModel!!.text())
    }

    @Test
    fun insertSnippetIsDisabledWithoutAnEditor() {
        val s = WorkbenchState(FakeWorkspaceBackend(), CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)
        assertFalse(s.commands.get(CommandIds.INSERT_SNIPPET)!!.enabled())
    }

    @Test
    fun aFailingLoaderOffersNoSnippets() {
        val s = state()
        s.snippetLoader = { error("disk gone") }
        s.lsp.triggerCompletion()
        assertNull(s.lsp.completionPopup)
        assertEquals(listOf("No snippets for Rust"), s.snippetPick().items().map { it.label })
    }

    // ----- the store --------------------------------------------------------------------------

    private val builtIn = mapOf(
        "rust" to """{ "fn": { "prefix": "fn", "body": "fn ${'$'}0" } }""",
        "typescript" to """{ "type": { "prefix": "type", "body": "type ${'$'}0" } }""",
    )

    @Test
    fun theStoreJoinsBuiltInAndUserSnippetsAndParsesOncePerLanguage() {
        var reads = 0
        val store = SnippetStore(
            builtIn = { reads++; builtIn[it] },
            user = { if (it == "rust") """{ "mine": { "prefix": "mine", "body": "x" } }""" else null },
        )
        assertEquals(listOf("fn", "mine"), store.forLanguage("rust").map { it.name })
        store.forLanguage("rust")
        assertEquals(1, reads)
        assertEquals(emptyList<String>(), store.forLanguage("python").map { it.name })
        store.reload()
        store.forLanguage("rust")
        assertEquals(3, reads)
    }

    @Test
    fun reactLanguagesShareTheirBaseLanguagesBuiltInFile() {
        val store = SnippetStore(builtIn = { builtIn[it] }, user = { null })
        assertEquals(listOf("type"), store.forLanguage("typescriptreact").map { it.name })
    }

    @Test
    fun aMalformedUserFileIsReportedAndTheBuiltInSnippetsStillLoad() {
        val errors = mutableListOf<String>()
        val store = SnippetStore(
            builtIn = { builtIn[it] },
            user = { "{ not json" },
            onError = { file, message -> errors += "$file: $message" },
        )
        assertEquals(listOf("fn"), store.forLanguage("rust").map { it.name })
        assertEquals(1, errors.size)
        assertTrue(errors.single().startsWith("snippets/rust.json (yours): "))
    }

    @Test
    fun aMalformedBuiltInFileLeavesTheUsersSnippets() {
        val store = SnippetStore(
            builtIn = { "[" },
            user = { """{ "mine": { "prefix": "mine", "body": "x" } }""" },
        )
        assertEquals(listOf("mine"), store.forLanguage("rust").map { it.name })
    }

    @Test
    fun aReadFailureCountsAsNoFile() {
        val store = SnippetStore(builtIn = { error("no asset") }, user = { error("no file") })
        assertEquals(emptyList<String>(), store.forLanguage("rust").map { it.name })
    }

    // ----- variables --------------------------------------------------------------------------

    @Test
    fun theVariablesDescribeTheFileTheLineAndTheTime() {
        val now = GregorianCalendar(2026, Calendar.MARCH, 4, 5, 6, 7)
        val v = snippetVariables(
            name = "main.rs",
            path = "/proj/src/main.rs",
            root = "/proj",
            workspaceName = "proj",
            selected = "sel",
            lineText = "  let x = 1;",
            line = 9,
            now = now,
        )
        assertEquals("main.rs", v["TM_FILENAME"])
        assertEquals("main", v["TM_FILENAME_BASE"])
        assertEquals("/proj/src", v["TM_DIRECTORY"])
        assertEquals("/proj/src/main.rs", v["TM_FILEPATH"])
        assertEquals("src/main.rs", v["RELATIVE_FILEPATH"])
        assertEquals("sel", v["TM_SELECTED_TEXT"])
        assertEquals("sel", v["SELECTION"])
        assertEquals("  let x = 1;", v["TM_CURRENT_LINE"])
        assertEquals("9", v["TM_LINE_INDEX"])
        assertEquals("10", v["TM_LINE_NUMBER"])
        assertEquals("proj", v["WORKSPACE_NAME"])
        assertEquals("2026", v["CURRENT_YEAR"])
        assertEquals("26", v["CURRENT_YEAR_SHORT"])
        assertEquals("03", v["CURRENT_MONTH"])
        assertEquals("04", v["CURRENT_DATE"])
        assertEquals("05", v["CURRENT_HOUR"])
        assertEquals("06", v["CURRENT_MINUTE"])
        assertEquals("07", v["CURRENT_SECOND"])
    }

    @Test
    fun aSnippetUsesTheStateClockAndTheFile() {
        val s = state(text = "")
        s.snippetClock = { GregorianCalendar(2026, Calendar.DECEMBER, 3, 4, 5, 6) }
        val sn = Snippets.parse("""{ "h": { "prefix": "h", "body": "// ${'$'}TM_FILENAME ${'$'}CURRENT_YEAR-${'$'}CURRENT_MONTH-${'$'}CURRENT_DATE ${'$'}{WORKSPACE_NAME}" } }""").single()
        s.insertSnippet(sn)
        assertEquals("// a.rs 2026-12-03 ${SampleProject.NAME}", s.activeModel!!.text())
    }
}
