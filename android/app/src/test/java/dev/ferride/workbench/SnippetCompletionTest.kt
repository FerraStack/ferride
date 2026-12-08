package dev.ferride.workbench

import android.app.Activity
import android.os.Looper
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.ferride.editor.CodeEditorView
import dev.ferride.editor.Sel
import dev.ferride.editor.Snippet
import dev.ferride.editor.Snippets
import java.io.File
import java.util.Calendar
import java.util.GregorianCalendar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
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

    private fun state(file: String = "a.rs", text: String = ""): WorkbenchState =
        stateOver(FakeWorkspaceBackend(initialFiles = mapOf(file to text)), file)

    private fun stateOver(backend: FakeWorkspaceBackend, file: String): WorkbenchState {
        val s = WorkbenchState(
            backend,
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
    fun severalCursorsOfferNoSuggestionsSoEnterReachesEveryCursor() {
        val s = state(text = "f\nf")
        val tab = s.activeTab!!
        val m = tab.model!!
        m.setSelections(listOf(Sel.caret(1), Sel.caret(3)), 1)
        m.insert("n", true)
        s.onEditorChanged(tab, true)
        assertEquals("fn\nfn", m.text())
        assertNull(s.lsp.completionPopup)
        s.lsp.triggerCompletion()
        assertNull("not on request either: a row would go in at one cursor", s.lsp.completionPopup)
    }

    @Test
    fun aSecondCursorClosesAnOpenPopup() {
        val s = state()
        type(s, "x\nfn")
        assertNotNull(s.lsp.completionPopup)
        val tab = s.activeTab!!
        val m = tab.model!!
        m.setSelections(listOf(Sel.caret(0), Sel.caret(m.length)), 1)
        s.onEditorChanged(tab, false)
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

    // ----- a stale popup never edits other text -------------------------------------------------

    private fun typeAt(s: WorkbenchState, offset: Int, text: String) {
        val tab = s.activeTab!!
        val m = tab.model!!
        m.selection = Sel.caret(offset)
        m.insert(text, true)
        s.onEditorChanged(tab, true)
    }

    @Test
    fun movingTheCaretToAnotherLineClosesThePopupSoEnterLeavesTheTextAlone() {
        val s = state(text = "\nlet keep = 1;")
        val tab = s.activeTab!!
        val m = tab.model!!
        typeAt(s, 0, "fn")
        assertNotNull(s.lsp.completionPopup)
        m.selection = Sel.caret(m.length) // a tap or an arrow key: no edit
        s.onEditorChanged(tab, false)
        assertNull(s.lsp.completionPopup)
        assertFalse(key(s, KeyEvent.KEYCODE_ENTER))
        assertFalse(key(s, KeyEvent.KEYCODE_TAB))
        assertEquals("fn\nlet keep = 1;", m.text())
    }

    @Test
    fun acceptingRefusesWhenTheCaretMovedWithoutTheEditorSayingSo() {
        val s = state(text = "\nlet keep = 1;")
        val m = s.activeModel!!
        typeAt(s, 0, "fn")
        m.selection = Sel.caret(m.length) // no onEditorChanged
        assertFalse(s.lsp.acceptCompletion())
        assertNull(s.lsp.completionPopup)
        assertEquals("fn\nlet keep = 1;", m.text())

        typeAt(s, 0, "f") // reopen, then select text instead of moving
        m.selection = Sel(0, m.length)
        assertFalse(s.lsp.acceptCompletion(s.lsp.completionPopup!!.filteredItems.first()))
        assertEquals("ffn\nlet keep = 1;", m.text())
    }

    // ----- real editor view: stops follow the edits ---------------------------------------------

    private fun viewFor(s: WorkbenchState): CodeEditorView {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val tab = s.activeTab!!
        val view = CodeEditorView(activity).apply { magnifierEnabled = false }
        view.setModel(s.activeModel!!)
        view.onChange = { changed -> s.onEditorChanged(tab, changed) }
        view.onSnippetStop = { start, end, choices -> s.onSnippetStop(tab, start, end, choices) }
        view.onSnippetEnded = { reason -> s.message = reason }
        view.onInterceptKeyDown = { code, event -> s.onEditorKeyDown(code, event) }
        activity.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()
        s.editor = view
        return view
    }

    private fun CodeEditorView.tab() = onKeyDown(KeyEvent.KEYCODE_TAB, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB))

    private fun CodeEditorView.selected(): String = model!!.let { it.textRange(it.selection.start, it.selection.end) }

    @Test
    fun typingIntoAPlaceholderDoesNotOpenAPopupThatStealsTab() {
        val s = state()
        val view = viewFor(s)
        type(s, "fn")
        key(s, KeyEvent.KEYCODE_ENTER)
        assertEquals("name", view.selected())
        assertTrue(view.snippetActive)
        view.insertText("f")
        view.insertText("o") // the text grows: this used to open the "for" suggestion
        assertNull(s.lsp.completionPopup)
        val m = s.activeModel!!
        assertEquals("fn fo() {\n    \n}", m.text())
        assertTrue(view.tab())
        assertEquals("the parameter list is stop 2", "fn fo(".length, m.selection.head)
        assertEquals("fn fo() {\n    \n}", m.text())
    }

    private val nested = Snippets.parse(
        """{ "n": { "prefix": "nn", "body": "${'$'}{1:a${'$'}{2:bc}} ${'$'}{3:done}${'$'}0" } }""",
    ).single()

    @Test
    fun replacingAParentWithTheSameLengthSkipsItsOverwrittenChild() {
        val s = state()
        val view = viewFor(s)
        s.insertSnippet(nested)
        assertEquals("abc", view.selected())
        view.insertText("xyz")
        assertTrue(view.tab())
        assertEquals("done", view.selected())
        assertEquals("xyz done", s.activeModel!!.text())
        assertTrue(view.tab())
        assertEquals("the final cursor", "xyz done".length, s.activeModel!!.selection.head)
    }

    @Test
    fun replacingAParentWithADifferentLengthSkipsItsOverwrittenChildToo() {
        val s = state()
        val view = viewFor(s)
        s.insertSnippet(nested)
        view.insertText("wxyz")
        assertTrue(view.tab())
        assertEquals("done", view.selected())
        assertEquals("wxyz done", s.activeModel!!.text())
    }

    @Test
    fun editingAChildKeepsItsParentAndTheStopsAfterThem() {
        val s = state()
        val view = viewFor(s)
        s.insertSnippet(nested)
        assertTrue(view.tab())
        assertEquals("bc", view.selected())
        view.insertText("12345")
        assertTrue(view.tab())
        assertEquals("done", view.selected())
        assertEquals("a12345 done", s.activeModel!!.text())
    }

    private val mirrored = Snippets.parse(
        """{ "m": { "prefix": "mm", "body": "${'$'}{1:name} = ${'$'}1${'$'}0" } }""",
    ).single()

    @Test
    fun aRepeatedStopStaysEqualAsItIsEdited() {
        val s = state()
        val view = viewFor(s)
        s.insertSnippet(mirrored)
        assertEquals("name = name", s.activeModel!!.text())
        view.insertText("value")
        assertEquals("value = value", s.activeModel!!.text())
        view.insertText("s")
        view.insertText("!")
        assertEquals("values! = values!", s.activeModel!!.text())
        assertEquals("the caret stays in the first one", "values!".length, s.activeModel!!.selection.head)
        view.onKeyDown(KeyEvent.KEYCODE_DEL, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
        assertEquals("values = values", s.activeModel!!.text())
        assertTrue(view.tab())
        assertEquals("Tab reaches the shifted final cursor", "values = values".length, s.activeModel!!.selection.head)
        assertFalse(view.snippetActive)
    }

    @Test
    fun leavingTheSnippetEndsTheWalk() {
        val s = state(text = "x\n")
        val view = viewFor(s)
        s.activeModel!!.selection = Sel.caret(2)
        s.insertSnippet(nested)
        assertTrue(view.snippetActive)
        view.moveCursor(dev.ferride.editor.EditorActions.Direction.Up, false)
        assertFalse(view.snippetActive)
        s.activeModel!!.selection = Sel.caret(s.activeModel!!.length)
        view.insertText("a") // not a stop any more: Tab is an indent
        assertTrue(view.tab())
        assertEquals("x\nabc donea   ", s.activeModel!!.text())
    }

    // ----- choices ----------------------------------------------------------------------------

    private val task = Snippets.parse(
        """{ "task": { "prefix": "task", "body": ["- [${'$'}{1| ,x|}] ${'$'}{2:text}", "${'$'}{0}"] } }""",
    ).single()

    @Test
    fun theOptionsOfAChoiceStopAreOfferedAndOneCanBePicked() {
        val s = state(file = "a.md")
        val view = viewFor(s)
        s.insertSnippet(task)
        val m = s.activeModel!!
        assertEquals("- [ ] text\n", m.text())
        assertEquals(" ", view.selected())
        val popup = s.lsp.completionPopup!!
        assertTrue(popup.isChoice)
        assertEquals(listOf("(space)", "x"), popup.filteredItems.map { it.label })
        assertEquals(listOf("Choice", "Choice"), popup.filteredItems.map { it.detail })

        assertTrue(s.lsp.acceptCompletion(popup.filteredItems[1]))
        assertEquals("- [x] text\n", m.text())
        assertNull(s.lsp.completionPopup)
        assertTrue(view.tab())
        assertEquals("the rest of the expansion goes on to the next stop", "text", view.selected())
    }

    @Test
    fun aChoiceCanBePickedWithTheKeysAndTabKeepsTheDefault() {
        val s = state(file = "a.md")
        viewFor(s)
        s.insertSnippet(task)
        assertTrue(key(s, KeyEvent.KEYCODE_DPAD_DOWN))
        assertEquals(1, s.lsp.completionPopup!!.selectedIndex)
        assertTrue(key(s, KeyEvent.KEYCODE_ENTER))
        assertEquals("- [x] text\n", s.activeModel!!.text())

        val t = state(file = "b.md")
        val second = viewFor(t)
        t.insertSnippet(task)
        assertTrue("Tab is not taken by the popup", second.tab())
        assertEquals("text", second.selected())
        assertNull("the popup went with the stop", t.lsp.completionPopup)
        assertEquals("- [ ] text\n", t.activeModel!!.text())
    }

    @Test
    fun typingOverAChoiceStopClosesItsOptions() {
        val s = state(file = "a.md")
        val view = viewFor(s)
        s.insertSnippet(task)
        view.insertText("y")
        assertNull(s.lsp.completionPopup)
        assertEquals("- [y] text\n", s.activeModel!!.text())
        assertTrue(view.tab())
        assertEquals("text", view.selected())
    }

    // ----- prefixes that hold spaces and punctuation ------------------------------------------

    private val fenced = Snippets.parse(
        """
        {
          "Insert fenced code block": { "prefix": ["fenced codeblock", "c-b"], "body": ["```${'$'}{1|python,rust|}", "${'$'}0", "```"] },
          "Insert link": { "prefix": "link", "body": "[${'$'}{1:text}](${'$'}{2:url})${'$'}0" }
        }
        """.trimIndent(),
    )

    private fun markdownState(text: String = ""): WorkbenchState {
        val s = state(file = "a.md", text = text)
        s.snippetLoader = { if (it == "markdown") fenced else emptyList() }
        return s
    }

    @Test
    fun aPrefixWithASpaceIsExpandedWhole() {
        val s = markdownState("intro ")
        type(s, "fenced codeblock")
        assertEquals("fenced codeblock", labels(s).first())
        assertTrue(key(s, KeyEvent.KEYCODE_ENTER))
        assertEquals("intro ```python\n\n```", s.activeModel!!.text())
    }

    @Test
    fun theSpaceDoesNotCloseThePopupWhileThePrefixStillMatches() {
        val s = markdownState()
        type(s, "fenced")
        assertNotNull(s.lsp.completionPopup)
        type(s, " ")
        assertEquals(listOf("fenced codeblock"), labels(s))
        type(s, "x")
        assertNull("nothing starts with 'fenced x'", s.lsp.completionPopup)
    }

    @Test
    fun explicitCompletionReplacesTheWholeTypedPrefix() {
        val s = markdownState("x\n")
        val tab = s.activeTab!!
        val m = tab.model!!
        m.selection = Sel.caret(m.length)
        m.insert("fenced codeblock", true) // typed without the editor reporting each key
        s.lsp.triggerCompletion()
        assertEquals("fenced codeblock", labels(s).first())
        assertTrue(s.lsp.acceptCompletion())
        assertEquals("x\n```python\n\n```", m.text())
    }

    @Test
    fun aPrefixWithPunctuationIsTypedAndExpandedWhole() {
        val s = markdownState()
        type(s, "c-b")
        assertEquals(listOf("c-b"), labels(s))
        assertTrue(key(s, KeyEvent.KEYCODE_ENTER))
        assertEquals("```python\n\n```", s.activeModel!!.text())

        val t = markdownState("see c-b")
        val m = t.activeModel!!
        m.selection = Sel.caret(m.length)
        t.lsp.triggerCompletion()
        assertEquals("c-b", labels(t).first())
        assertTrue(t.lsp.acceptCompletion())
        assertEquals("see ```python\n\n```", m.text())
    }

    @Test
    fun aPrefixIsNotMatchedInTheMiddleOfAWord() {
        val s = markdownState("xlink")
        s.activeModel!!.selection = Sel.caret(5)
        s.lsp.triggerCompletion()
        assertNull("'xlink' is a word of its own, not 'x' then 'link'", s.lsp.completionPopup)
    }

    // ----- prefixes at and above the length limit ---------------------------------------------------

    private val limit = CompletionPopupState.MAX_SNIPPET_PREFIX

    private fun longPrefixState(prefix: String): WorkbenchState {
        val list = Snippets.parse("""{ "Long": { "prefix": "$prefix", "body": "BODY" } }""")
        val s = state(file = "a.md")
        s.snippetLoader = { if (it == "markdown") list else emptyList() }
        return s
    }

    /** Types [before] and then the whole [prefix] in one go, asks for suggestions and accepts the first row. */
    private fun acceptAfterTyping(prefix: String, before: String = ""): Pair<String, Int?> {
        val s = longPrefixState(prefix)
        val m = s.activeModel!!
        m.selection = Sel.caret(m.length)
        m.insert(before + prefix, true)
        s.lsp.triggerCompletion()
        val typedLength = s.lsp.completionPopup!!.filteredItems.first().typedLength
        assertTrue(s.lsp.acceptCompletion())
        return m.text() to typedLength
    }

    @Test
    fun aPrefixAtTheLimitIsReplacedWholeWithTheCharacterBeforeItKept() {
        val spanning = "x".repeat(31) + " " + "y".repeat(32) // a space: matched past a word boundary
        for (prefix in listOf("a".repeat(limit), spanning)) {
            assertEquals(limit, prefix.length)
            assertEquals("BODY" to limit, acceptAfterTyping(prefix))
            assertEquals("( stays", "(BODY" to limit, acceptAfterTyping(prefix, before = "("))
            assertEquals("a line before it stays", "one\nBODY" to limit, acceptAfterTyping(prefix, before = "one\n"))
        }
    }

    @Test
    fun aPrefixOneAboveTheLimitIsRefusedByAnImportAndReplacedWholeIfAFileStillHoldsIt() {
        val over = "a".repeat(limit + 1)
        val file = """{ "Long": { "prefix": "$over", "body": "BODY" } }"""
        assertThrowsAny { Snippets.parseStrict(file) }
        assertEquals(1, Snippets.parseStrict("""{ "Long": { "prefix": "${"a".repeat(limit)}", "body": "BODY" } }""").size)
        // A hand-edited file that holds it still works, and the typed prefix is replaced whole: this used
        // to leave `a` behind (the window dropped one character and took its start for a word boundary).
        assertEquals("BODY" to null, acceptAfterTyping(over))
        assertEquals("( stays", "(BODY" to null, acceptAfterTyping(over, before = "("))
        assertEquals("a line before it stays", "one\nBODY" to null, acceptAfterTyping(over, before = "one\n"))
        assertEquals("a longer one too", "(BODY" to null, acceptAfterTyping("a".repeat(500), before = "("))
    }

    @Test
    fun aRefusedLongPrefixImportLeavesTheInstalledFilesAlone() {
        val dir = temp.newFolder("snippets")
        val store = fileStore(dir)
        store.install("rust", helloFile)
        store.install("rust", secondFile)
        val before = dir.listFiles()!!.associate { it.name to it.readText() }
        assertThrowsAny { store.install("rust", """{ "Long": { "prefix": "${"a".repeat(limit + 1)}", "body": "x" } }""") }
        assertEquals(before, dir.listFiles()!!.associate { it.name to it.readText() })
    }

    // ----- punctuation prefixes ---------------------------------------------------------------

    private val arrow = Snippets.parse(
        """{ "arrow": { "prefix": "->", "body": "-> ${'$'}{1:Type}${'$'}0", "description": "Return type" } }""",
    )

    private fun arrowState(text: String = ""): WorkbenchState {
        val s = state(text = text)
        s.snippetLoader = { if (it == "rust") arrow else emptyList() }
        return s
    }

    @Test
    fun aPrefixOfPunctuationOpensAsItIsTypedAndIsReplacedWhole() {
        val s = arrowState("fn f() ")
        type(s, "-")
        assertEquals(listOf("->"), labels(s))
        type(s, ">")
        assertEquals(listOf("->"), labels(s))
        assertTrue(key(s, KeyEvent.KEYCODE_ENTER))
        assertEquals("the typed prefix is gone, not left beside the body", "fn f() -> Type", s.activeModel!!.text())
    }

    @Test
    fun punctuationThatStartsNoPrefixOpensNothing() {
        val s = arrowState("fn f()")
        for (ch in listOf("(", ";", ".", "}", " ")) {
            type(s, ch)
            assertNull("'$ch' starts no snippet prefix", s.lsp.completionPopup)
        }
        type(s, "-")
        assertNotNull(s.lsp.completionPopup)
        type(s, "x") // no longer a prefix of "->"
        assertNull(s.lsp.completionPopup)
    }

    @Test
    fun punctuationThatEndsAWordStillOffersAPrefixThatStartsWithIt() {
        val s = arrowState("let x")
        type(s, "-")
        assertEquals(listOf("->"), labels(s))
    }

    // ----- variables that need the editor's context --------------------------------------------

    private fun variableSnippet(body: String) =
        Snippets.parse("""{ "v": { "prefix": "v", "body": ${org.json.JSONObject.quote(body)} } }""").single()

    @Test
    fun selectionIsAVariableWhetherOrNotTextIsSelected() {
        val s = state(text = "pick")
        val m = s.activeModel!!
        val snippet = variableSnippet("BEGIN ${'$'}SELECTION END")
        m.selection = Sel.caret(0)
        s.insertSnippet(snippet)
        assertEquals("nothing selected: nothing inserted, not the word SELECTION", "BEGIN  ENDpick", m.text())
        m.undo()
        m.selection = Sel(0, 4)
        s.insertSnippet(snippet)
        assertEquals("BEGIN pick END", m.text())
    }

    @Test
    fun theCurrentWordIsTheWordAroundTheCaret() {
        val s = state(text = "foobar baz")
        val m = s.activeModel!!
        val snippet = variableSnippet("[${'$'}{TM_CURRENT_WORD:missing}]")
        m.selection = Sel.caret(3) // inside "foobar"
        s.insertSnippet(snippet)
        assertEquals("foo[foobar]bar baz", m.text())
        m.undo()
        m.selection = Sel.caret(6) // at the end of "foobar"
        s.insertSnippet(snippet)
        assertEquals("foobar[foobar] baz", m.text())
        m.undo()
        m.selection = Sel.caret("foobar ".length) // between the space and "baz": the next word
        s.insertSnippet(snippet)
        assertEquals("foobar [baz]baz", m.text())
    }

    @Test
    fun withNoWordAtTheCaretTheDefaultIsUsed() {
        val s = state(text = "a  b")
        val m = s.activeModel!!
        m.selection = Sel.caret(2) // between two spaces
        s.insertSnippet(variableSnippet("[${'$'}{TM_CURRENT_WORD:missing}]"))
        assertEquals("a [missing] b", m.text())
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
    fun theCurrentWordIsOneOfTheVariables() {
        val v = snippetVariables("a.rs", "/p/a.rs", "/p", "p", "", "let total = 1;", 0, GregorianCalendar(), currentWord = "total")
        assertEquals("total", v["TM_CURRENT_WORD"])
    }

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

    // ----- $CLIPBOARD and $WORKSPACE_FOLDER ----------------------------------------------------

    private val clipboardAndFolder = "[${'$'}{CLIPBOARD:no clipboard}] [${'$'}{WORKSPACE_FOLDER:no folder}]"

    @Test
    fun theClipboardAndTheWorkspaceFolderAreFilledIn() {
        val s = state(text = "")
        s.getClipboard = { "copied text" }
        s.insertSnippet(variableSnippet(clipboardAndFolder))
        assertEquals("[copied text] [/sample/${SampleProject.NAME}]", s.activeModel!!.text())
    }

    @Test
    fun withoutAClipboardOrAFolderPathTheDefaultsAreUsed() {
        // A storage-access-framework tree has no path; an empty or unreadable clipboard has no text.
        val saf = FakeWorkspaceBackend(kind = dev.ferride.core.WorkspaceKind.SAF, initialFiles = mapOf("a.rs" to ""))
        val s = stateOver(saf, "a.rs")
        s.getClipboard = { null }
        s.insertSnippet(variableSnippet(clipboardAndFolder))
        assertEquals("[no clipboard] [no folder]", s.activeModel!!.text())
        s.activeModel!!.undo()
        s.getClipboard = { "" }
        s.insertSnippet(variableSnippet(clipboardAndFolder))
        assertEquals("an empty clipboard is no clipboard", "[no clipboard] [no folder]", s.activeModel!!.text())
        s.activeModel!!.undo()
        s.getClipboard = { error("clipboard access denied") }
        s.insertSnippet(variableSnippet(clipboardAndFolder))
        assertEquals("an unreadable clipboard is no clipboard", "[no clipboard] [no folder]", s.activeModel!!.text())
    }

    @Test
    fun theOtherVariablesVsCodeDefinesAreFilledIn() {
        val gmt530 = GregorianCalendar(java.util.TimeZone.getTimeZone("GMT+05:30")).apply {
            clear()
            set(2026, Calendar.MARCH, 4, 5, 6, 7)
        }
        val v = snippetVariables(
            "a.rs", "/p/a.rs", "/p", "p", "", "", 0, gmt530,
            clipboard = "clip", workspaceFolder = "/p", random = java.util.Random(7),
        )
        assertEquals("clip", v["CLIPBOARD"])
        assertEquals("/p", v["WORKSPACE_FOLDER"])
        assertEquals("March", v["CURRENT_MONTH_NAME"])
        assertEquals("Mar", v["CURRENT_MONTH_NAME_SHORT"])
        assertEquals("Wednesday", v["CURRENT_DAY_NAME"])
        assertEquals("Wed", v["CURRENT_DAY_NAME_SHORT"])
        assertEquals("+05:30", v["CURRENT_TIMEZONE_OFFSET"])
        assertEquals((gmt530.timeInMillis / 1000).toString(), v["CURRENT_SECONDS_UNIX"])
        assertEquals("0", v["CURSOR_INDEX"])
        assertEquals("1", v["CURSOR_NUMBER"])
        assertTrue(v["RANDOM"]!!.matches(Regex("\\d{6}")))
        assertTrue(v["RANDOM_HEX"]!!.matches(Regex("[0-9a-f]{6}")))
        assertTrue(v["UUID"]!!.matches(Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")))
        val west = GregorianCalendar(java.util.TimeZone.getTimeZone("GMT-03:00")).apply { clear(); set(2026, Calendar.MARCH, 4) }
        assertEquals("-03:00", snippetVariables("a", "/a", "/", "p", "", "", 0, west)["CURRENT_TIMEZONE_OFFSET"])
    }

    // ----- importing a user snippets file ----------------------------------------------------

    private val helloFile = """{ "Hello": { "prefix": "hello", "body": "println!(\"hi\");", "description": "Say hi" } }"""

    private fun importingState(files: MutableMap<String, String>, file: String = "a.rs"): WorkbenchState {
        val store = SnippetStore(builtIn = { null }, user = { files[it] }, writeUser = { language, json -> files[language] = json })
        val s = state(file = file)
        s.snippetLoader = store::forLanguage
        s.snippetInstaller = store::install
        return s
    }

    @Test
    fun anImportedFileShowsInThePickerAndInCompletionAtOnce() {
        val files = HashMap<String, String>()
        val s = importingState(files)
        assertEquals(listOf("No snippets for Rust"), s.snippetPick().items().map { it.label })
        type(s, "hel")
        assertNull("nothing to offer before the import", s.lsp.completionPopup)

        s.importSnippets("rust.json", helloFile)
        assertEquals("Imported 1 snippet for Rust", s.message)
        assertEquals(helloFile, files["rust"])
        val items = s.snippetPick().items()
        assertEquals(listOf("hello"), items.map { it.label })
        assertEquals(listOf("Say hi"), items.map { it.description })

        s.lsp.dismissCompletion()
        s.activeModel!!.let { it.replace(0, it.length, "", false) }
        type(s, "hel")
        assertEquals(listOf("hello"), labels(s))
        assertTrue(key(s, KeyEvent.KEYCODE_ENTER))
        assertEquals("println!(\"hi\");", s.activeModel!!.text())
    }

    @Test
    fun aFileNotNamedAfterALanguageGoesToTheActiveFilesLanguage() {
        val files = HashMap<String, String>()
        val s = importingState(files)
        s.importSnippets("my-snippets.code-snippets", helloFile)
        assertEquals(setOf("rust"), files.keys)
        assertEquals(listOf("hello"), s.snippetPick().items().map { it.label })
    }

    @Test
    fun aFileThatIsNotASnippetsFileChangesNothingAndSaysWhy() {
        val files = HashMap<String, String>()
        val s = importingState(files)
        s.importSnippets("rust.json", "{ not json")
        assertTrue(s.message!!.startsWith("Couldn't import rust.json: "))
        assertTrue("nothing was written", files.isEmpty())
        assertEquals(listOf("No snippets for Rust"), s.snippetPick().items().map { it.label })
    }

    @Test
    fun withoutAnOpenFileOfThatLanguageAnUnnamedFileHasNoPlace() {
        val files = HashMap<String, String>()
        val s = importingState(files, file = "notes.txt") // Plain Text: no language to take
        s.importSnippets("mine.json", helloFile)
        assertTrue(s.message!!.startsWith("Name the file after its language"))
        assertTrue(files.isEmpty())
    }

    @Test
    fun whereNothingCanBeWrittenImportingSaysSo() {
        val s = state()
        s.importSnippets("rust.json", helloFile)
        assertEquals("User snippets can't be imported here", s.message)
    }

    @Test
    fun theImportCommandNeedsTheFilePickerAndAnInstaller() {
        val s = importingState(HashMap())
        val command = s.commands.get(CommandIds.IMPORT_SNIPPETS)!!
        assertEquals("Import Snippets File…", command.title)
        assertFalse("no picker yet", command.enabled())
        var picked = 0
        s.pickSnippetsFile = { picked++ }
        assertTrue(command.enabled())
        command.run()
        assertEquals(1, picked)
    }

    @Test
    fun installingReplacesTheUsersFileAndTheStoreReloadsIt() {
        val files = HashMap<String, String>()
        val store = SnippetStore(builtIn = { builtIn[it] }, user = { files[it] }, writeUser = { l, t -> files[l] = t })
        assertEquals(listOf("fn"), store.forLanguage("rust").map { it.name })
        assertEquals(1, store.install("rust", helloFile))
        assertEquals(listOf("fn", "Hello"), store.forLanguage("rust").map { it.name })
        assertEquals(2, store.install("rust", """{ "a": { "prefix": "a", "body": "x" }, "b": { "prefix": "b", "body": "y" } }"""))
        assertEquals(listOf("fn", "a", "b"), store.forLanguage("rust").map { it.name })
        assertThrowsAny { store.install("rust", "[") }
        assertEquals("a failed install keeps the file", listOf("fn", "a", "b"), store.forLanguage("rust").map { it.name })
    }

    @get:Rule
    val temp = TemporaryFolder()

    /** A store over real files, as the app keeps them (`<language>.json` and `.bak` in one folder). */
    private fun fileStore(dir: File) = SnippetStore(
        builtIn = { null },
        user = { language -> File(dir, "$language.json").takeIf { it.isFile }?.readText() },
        writeUser = userSnippetWriter(dir),
    )

    private val secondFile = """{ "Bye": { "prefix": "bye", "body": "println!(\"bye\");", "description": "Say bye" } }"""

    @Test
    fun aFileThatIsNotMadeOfSnippetsNeverReplacesTheInstalledOnes() {
        val dir = temp.newFolder("snippets")
        val store = fileStore(dir)
        val s = state()
        s.snippetLoader = store::forLanguage
        s.snippetInstaller = store::install
        s.importSnippets("rust.json", helloFile)
        s.importSnippets("rust.json", secondFile) // the first one is now the backup
        val active = File(dir, "rust.json")
        val backup = File(dir, "rust.json.bak")
        assertEquals(secondFile, active.readText())
        assertEquals(helloFile, backup.readText())

        val refused = mapOf(
            "an unrelated settings file" to """{ "editor.tabSize": 4 }""",
            "a body line that is not text" to """{ "Odd": { "prefix": "odd", "body": ["fine", 2] } }""",
            "a prefix that is not text" to """{ "Odd": { "prefix": ["odd", 1], "body": "x" } }""",
            "a good snippet beside a stray value" to """{ "Odd": { "prefix": "odd", "body": "x" }, "stray": 3 }""",
            "an empty object" to "{}",
            "a list" to "[]",
            "a body that expands without bound" to """{ "Huge": { "prefix": "hg", "body": "${exponentialBody(27)}" } }""",
        )
        for ((what, text) in refused) {
            s.importSnippets("rust.json", text)
            assertTrue("$what: ${s.message}", s.message!!.startsWith("Couldn't import rust.json: "))
            assertEquals("$what leaves the active file", secondFile, active.readText())
            assertEquals("$what leaves the backup", helloFile, backup.readText())
            assertFalse("$what leaves no temporary file", File(dir, "rust.json.tmp").exists())
            assertEquals("$what leaves the snippets that work", listOf("bye"), s.snippetPick().items().map { it.label })
        }
        // And the one that works still expands.
        type(s, "by")
        assertEquals(listOf("bye"), labels(s))
        assertTrue(key(s, KeyEvent.KEYCODE_ENTER))
        assertEquals("println!(\"bye\");", s.activeModel!!.text())
    }

    @Test
    fun aRefusedImportNamesTheEntryAndWhy() {
        val files = HashMap<String, String>()
        val s = importingState(files)
        s.importSnippets("rust.json", """{ "fine": { "body": "x" }, "Broken one": { "prefix": "b", "body": ["a", 2] } }""")
        val message = s.message!!
        assertTrue(message, message.contains("Broken one") && message.contains("not text"))
        assertFalse("the reason is plain text, not the binding's `msg=` form", message.contains("msg="))
        assertTrue(files.isEmpty())
    }

    // ----- a snippet that would expand without bound -----------------------------------------------

    /** `${1:$2$2}${2:$3$3}…${n:x}`: stop `i` shows stop `i + 1` twice, 2^(n-1) copies for stop 1 alone. */
    private fun exponentialBody(n: Int): String = buildString {
        for (i in 1 until n) append("\${$i:\$${i + 1}\$${i + 1}}")
        append("\${$n:x}")
    }

    @Test
    fun aSnippetThatWouldExpandWithoutBoundIsRefusedAndTheDocumentStaysAsItWas() {
        val huge = Snippet("huge", listOf("hg"), exponentialBody(27), null)
        assertTrue("about 300 bytes", huge.body.length < 400)
        val s = state(text = "keep\n")
        val view = viewFor(s)
        val m = s.activeModel!!
        m.selection = Sel.caret(m.length)
        s.insertSnippet(huge)
        assertEquals("keep\n", m.text())
        assertFalse("no edit was made", m.canUndo)
        assertFalse(view.snippetActive)
        assertTrue(s.message!!, s.message!!.startsWith("Can't insert \"huge\": it "))
        assertEquals("the caret stays where it was", Sel.caret(m.length), m.selection)
    }

    @Test
    fun acceptingASnippetThatWouldExpandWithoutBoundKeepsWhatWasTyped() {
        val huge = Snippet("huge", listOf("hg"), exponentialBody(27), null)
        val s = state()
        s.snippetLoader = { if (it == "rust") listOf(huge) else emptyList() }
        type(s, "hg")
        assertEquals(listOf("hg"), labels(s))
        assertTrue(key(s, KeyEvent.KEYCODE_ENTER))
        assertEquals("the typed prefix is not replaced", "hg", s.activeModel!!.text())
        assertTrue(s.message!!.startsWith("Can't insert \"huge\": "))
        assertNull("the popup is gone", s.lsp.completionPopup)
    }

    @Test
    fun theLimitsLeaveRealSnippetsAlone() {
        val deep = Snippet("deep", listOf("dp"), "\${1:\${2:\${3:\${4:a}}}} \$1 \$2 \$3 \$0", null)
        val s = state()
        s.insertSnippet(deep)
        assertEquals("a a a a ", s.activeModel!!.text())
        assertNull(s.message)
    }

    // ----- Replace All while a snippet is being walked -------------------------------------------

    private val mirroredFirst = Snippets.parse(
        """{ "m": { "prefix": "mm", "body": "${'$'}1 | X | ${'$'}{1:aa}${'$'}0" } }""",
    ).single()

    @Test
    fun replaceAllWhileAMirroredStopIsActiveLandsEveryReplacementOnItsMatch() {
        val s = state()
        val view = viewFor(s)
        s.insertSnippet(mirroredFirst)
        val m = s.activeModel!!
        assertEquals("aa | X | aa", m.text())
        assertEquals("the stop is the last aa", Sel(9, 11), m.selection)
        assertTrue(view.snippetActive)

        s.find.query = "aa"
        s.find.replacement = "long"
        s.replaceAll()
        assertEquals("long | X | long", m.text())
        assertEquals("Replaced 2 occurrences", s.message)
        assertFalse("the walk ended before the batch", view.snippetActive)
    }

    @Test
    fun aBodyThatPassesTheImportButMultipliesWithTheLinesIndentationIsRefusedBeforeItIsBuilt() {
        // 16,384 line breaks: about 32 KB of file, empty indentation, so the import accepts it.
        val body = "x" + "\\n".repeat(16_384)
        val file = """{ "Lines": { "prefix": "ln", "body": "$body" } }"""
        val lines = Snippets.parseStrict(file).single()
        // Each line break would repeat the indentation of the line it goes on: 16,384 x 65,536 units.
        val indent = " ".repeat(65_536)
        val s = state(text = indent + "ab")
        val m = s.activeModel!!
        m.selection = Sel.caret(m.length)
        m.insert("c", true)
        val text = m.text()
        val caret = m.selection
        s.insertSnippet(lines)
        assertEquals(text, m.text())
        assertEquals("the caret stays where it was", caret, m.selection)
        assertTrue(s.message!!, s.message!!.startsWith("Can't insert \"Lines\": it expands to more than 1048576 characters"))
        assertTrue("the undo history is the user's own", m.undo())
        assertEquals("only the typed c went", indent + "ab", m.text())
        assertFalse(m.canUndo)
    }

    // ----- an import that is not a snippets file, two imports at once, an open popup ------------------

    @Test
    fun anUnterminatedCommentNeverReplacesTheInstalledFileOrItsBackup() {
        val dir = temp.newFolder("snippets")
        val store = fileStore(dir)
        store.install("rust", helloFile)
        store.install("rust", secondFile) // the first one is now the backup
        val active = File(dir, "rust.json")
        val backup = File(dir, "rust.json.bak")
        val activeBytes = active.readBytes()
        val backupBytes = backup.readBytes()
        val names = dir.list()!!.sorted()

        for (tail in listOf("\n/* never closed", "\n/*", "\n/* never closed *")) {
            assertThrowsAny { store.install("rust", helloFile + tail) }
        }
        assertTrue("the active file is byte for byte as it was", activeBytes.contentEquals(active.readBytes()))
        assertTrue("so is the backup", backupBytes.contentEquals(backup.readBytes()))
        assertEquals("and nothing else was left in the folder", names, dir.list()!!.sorted())
        assertEquals(listOf("Bye"), store.forLanguage("rust").map { it.name })
    }

    @Test
    fun aKeyWrittenTwiceNeverReplacesTheInstalledFileOrItsBackup() {
        val dir = temp.newFolder("snippets")
        val store = fileStore(dir)
        store.install("rust", helloFile)
        store.install("rust", secondFile) // the first one is now the backup
        val active = File(dir, "rust.json")
        val backup = File(dir, "rust.json.bak")
        val activeBytes = active.readBytes()
        val backupBytes = backup.readBytes()
        val names = dir.list()!!.sorted()

        val twice = mapOf(
            "a" to """{"a":4,"a":{"body":"new"}}""", // the later value used to hide the wrong one
            "prefix" to """{"a":{"prefix":4,"prefix":"r","body":"new"}}""",
        )
        for ((key, source) in twice) {
            val e = assertThrowsAny { store.install("rust", source) }
            assertTrue(e.message.orEmpty(), "the key \"$key\" is written twice in the same object" in e.message.orEmpty())
        }
        assertTrue("the active file is byte for byte as it was", activeBytes.contentEquals(active.readBytes()))
        assertTrue("so is the backup", backupBytes.contentEquals(backup.readBytes()))
        assertEquals("and nothing else was left in the folder", names, dir.list()!!.sorted())
        assertEquals(listOf("Bye"), store.forLanguage("rust").map { it.name })
    }

    @Test
    fun malformedJsoncNeverReplacesTheInstalledFileOrItsBackup() {
        val dir = temp.newFolder("snippets")
        val store = fileStore(dir)
        store.install("rust", helloFile)
        store.install("rust", secondFile) // the first one is now the backup
        val active = File(dir, "rust.json")
        val backup = File(dir, "rust.json.bak")
        val activeBytes = active.readBytes()
        val backupBytes = backup.readBytes()
        val names = dir.list()!!.sorted()

        val malformed = listOf(
            """{"Replacement":{"prefix":[,],"body":"new"}}""",
            """{"Replacement":{"prefix":"r","body":"new","flag":tr/**/ue}}""",
            """{"Replacement":{"prefix":["r",,],"body":"new"}}""",
        )
        for (source in malformed) assertThrowsAny { store.install("rust", source) }
        assertTrue("the active file is byte for byte as it was", activeBytes.contentEquals(active.readBytes()))
        assertTrue("so is the backup", backupBytes.contentEquals(backup.readBytes()))
        assertEquals("and nothing else was left in the folder", names, dir.list()!!.sorted())
        assertEquals(listOf("Bye"), store.forLanguage("rust").map { it.name })

        // Valid JSONC, with comments and trailing commas, still imports.
        val valid = "{ // mine\n \"Ok\": { \"prefix\": [\"ok\", /* two */ ], \"body\": [\"x\",], }, /* end */ }"
        assertEquals(1, store.install("rust", valid))
        assertEquals(valid, active.readText())
        assertEquals(secondFile, backup.readText())
    }

    /** A folder holding an installed file and its backup, and the writer's three steps made to fail on demand. */
    private inner class FailingWrites {
        val dir: File = temp.newFolder("failing-" + System.nanoTime())
        val active = File(dir, "rust.json")
        val backup = File(dir, "rust.json.bak")
        var failCreate = 0 // the nth temporary file created fails (1-based), 0 = never
        var failWrite = false
        var failRename = 0 // the nth rename fails (1-based), 0 = never
        var throwRenames = emptySet<Int>() // these renames (1-based) throw instead of returning false
        var failCopyBack = false // the copy that puts the old file back when its rename fails
        private var creates = 0
        private var renames = 0
        val write = userSnippetWriter(
            dir,
            createTemp = { d, language ->
                if (++creates == failCreate) throw java.io.IOException("no temp file")
                File.createTempFile(".install-$language-", ".tmp", d)
            },
            writeTemp = { file, text ->
                if (failWrite) {
                    file.writeText(text.take(3)) // a short write, as a full disk leaves
                    throw java.io.IOException("disk full")
                }
                file.writeText(text)
            },
            rename = { from, to ->
                val n = ++renames
                if (n in throwRenames) throw java.io.IOException("rename $n threw")
                n != failRename && from.renameTo(to)
            },
            copyBack = { from, to ->
                if (failCopyBack) {
                    to.writeText(from.readText().take(3)) // a short write again
                    throw java.io.IOException("copy back threw")
                }
                from.copyTo(to, overwrite = true)
            },
        )

        init {
            write("rust", helloFile)
            write("rust", secondFile) // helloFile is now the backup
            creates = 0
            renames = 0
        }
    }

    private fun assertNothingChanged(w: FailingWrites) {
        assertEquals("the active file is byte for byte as it was", secondFile, w.active.readText())
        assertEquals("so is the backup", helloFile, w.backup.readText())
        assertEquals("and no temporary file is left", setOf("rust.json", "rust.json.bak"), w.dir.list()!!.toSet())
    }

    @Test
    fun aFailureCreatingATemporaryFileLeavesTheFileAndItsBackupAlone() {
        for (nth in 1..2) { // the file for the new text, then the one for the copy of the old
            val w = FailingWrites()
            w.failCreate = nth
            assertThrowsAny { w.write("rust", byeInstalled) }
            assertNothingChanged(w)
        }
    }

    @Test
    fun aFailureWritingTheNewTextLeavesTheFileAndItsBackupAlone() {
        val w = FailingWrites()
        w.failWrite = true
        assertThrowsAny { w.write("rust", byeInstalled) }
        assertNothingChanged(w)
    }

    @Test
    fun aFailureRenamingLeavesTheFileAndItsBackupAlone() {
        for (nth in 1..2) { // the new text over the file, then the copy of the old over the backup
            val w = FailingWrites()
            w.failRename = nth
            assertThrowsAny { w.write("rust", byeInstalled) }
            assertNothingChanged(w)
        }
    }

    @Test
    fun aRenameThatThrowsLeavesTheFileAndItsBackupAlone() {
        for (nth in 1..2) { // the new text over the file, then the copy of the old over the backup
            val w = FailingWrites()
            w.throwRenames = setOf(nth)
            val e = assertThrowsAny { w.write("rust", byeInstalled) }
            assertEquals("rename $nth threw", e.cause?.message)
            assertNothingChanged(w)
        }
    }

    @Test
    fun whenBothTheBackupRenameAndTheRenameBackThrowTheOldFileIsStillPutBack() {
        val w = FailingWrites()
        w.throwRenames = setOf(2, 3) // the backup, then putting the old file back
        val e = assertThrowsAny { w.write("rust", byeInstalled) }
        assertNothingChanged(w) // the active path holds the old file again, not the refused text
        assertEquals("the first failure stays the cause", "rename 2 threw", e.cause?.message)
        assertEquals(listOf("rename 3 threw"), e.cause?.suppressed?.map { it.message })
    }

    @Test
    fun aRenameBackThatOnlyReturnsFalseIsMadeUpForByTheCopyToo() {
        val w = FailingWrites()
        w.throwRenames = setOf(2)
        w.failRename = 3
        val e = assertThrowsAny { w.write("rust", byeInstalled) }
        assertNothingChanged(w)
        assertEquals("rename 2 threw", e.cause?.message)
    }

    @Test
    fun whenTheOldFileCantBePutBackAtAllTheRefusedTextIsNotLeftInstalled() {
        val w = FailingWrites()
        w.throwRenames = setOf(2, 3)
        w.failCopyBack = true
        val e = assertThrowsAny { w.write("rust", byeInstalled) }
        assertTrue(e.message.orEmpty(), "couldn't put the old one back" in e.message.orEmpty())
        assertFalse("neither the refused text nor half a copy is active", w.active.exists())
        val kept = w.dir.listFiles()!!.filter { it.name.endsWith(".tmp") }
        assertEquals("the only copy of the old file is kept", listOf(secondFile), kept.map { it.readText() })
        assertTrue("and the error names it: ${e.message}", kept.single().name in e.message.orEmpty())
        assertEquals("the backup is as it was", helloFile, w.backup.readText())
        assertEquals("rename 2 threw", e.cause?.message)
        assertEquals(listOf("rename 3 threw", "copy back threw"), e.cause?.suppressed?.map { it.message })
    }

    @Test
    fun aFailedFirstImportLeavesNoFileAndNoTemporaryFile() {
        val dir = temp.newFolder("first")
        val write = userSnippetWriter(dir, rename = { _, _ -> false })
        assertThrowsAny { write("rust", helloFile) }
        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test
    fun twoImportsOfOneLanguagePublishOneAfterTheOther() {
        val rustWriters = java.util.concurrent.atomic.AtomicInteger()
        val rustPeak = java.util.concurrent.atomic.AtomicInteger()
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val written = java.util.concurrent.CopyOnWriteArrayList<String>()
        val store = SnippetStore(
            builtIn = { null },
            user = { null },
            writeUser = { language, text ->
                if (language == "rust") rustPeak.accumulateAndGet(rustWriters.incrementAndGet()) { a, b -> maxOf(a, b) }
                if (language == "rust" && text == helloFile) {
                    entered.countDown()
                    assertTrue(release.await(10, java.util.concurrent.TimeUnit.SECONDS))
                }
                written += "$language:${text.length}"
                if (language == "rust") rustWriters.decrementAndGet()
            },
        )
        val first = Thread { store.install("rust", helloFile) }.apply { start() }
        assertTrue(entered.await(10, java.util.concurrent.TimeUnit.SECONDS))
        val second = Thread { store.install("rust", secondFile) }.apply { start() }
        awaitState(second, Thread.State.BLOCKED) // it is waiting for the first publication
        assertEquals("the second import hasn't started writing", 1, rustWriters.get())

        // Another language doesn't wait for rust.
        val other = Thread { store.install("python", helloFile) }.apply { start() }
        other.join(10_000)
        assertFalse("python was not held up by rust", other.isAlive)

        release.countDown()
        first.join(10_000)
        second.join(10_000)
        assertFalse(first.isAlive || second.isAlive)
        assertEquals("rust had one writer at a time", 1, rustPeak.get())
        assertEquals(
            "in the order the imports arrived",
            listOf("rust:${helloFile.length}", "rust:${secondFile.length}"),
            written.filter { it.startsWith("rust:") },
        )
        assertTrue(written.contains("python:${helloFile.length}"))
    }

    private fun awaitState(thread: Thread, state: Thread.State) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (thread.state != state && System.nanoTime() < deadline) Thread.sleep(1)
        assertEquals(state, thread.state)
    }

    @Test
    fun everyWriteGetsATemporaryFileOfItsOwn() {
        val dir = temp.newFolder("snippets")
        val foreign = File(dir, "rust.json.tmp").apply { writeText("another import's bytes") }
        val names = ArrayList<String>()
        val write = userSnippetWriter(dir, createTemp = { d, language ->
            File.createTempFile(".install-$language-", ".tmp", d).also { names += it.name }
        })
        repeat(5) { write("rust", if (it % 2 == 0) helloFile else secondFile) }
        assertEquals("no two writes shared a name", names.size, names.toSet().size)
        assertEquals("the old fixed name is not used", "another import's bytes", foreign.readText())
        assertEquals("the last write is the file", helloFile, File(dir, "rust.json").readText())
        assertEquals("and the one before it the backup", secondFile, File(dir, "rust.json.bak").readText())
        assertEquals(setOf("rust.json", "rust.json.bak", "rust.json.tmp"), dir.list()!!.toSet())
    }

    @Test
    fun aWriteThatCannotReplaceTheFileLeavesNoTemporaryFile() {
        val dir = temp.newFolder("snippets")
        // A folder where the file belongs: the rename must fail.
        File(dir, "rust.json").apply { mkdirs() }.resolve("keep").writeText("x")
        assertThrowsAny { userSnippetWriter(dir)("rust", helloFile) }
        assertEquals(listOf("rust.json"), dir.list()!!.sorted())
    }

    private val byeInstalled = """{ "Bye": { "prefix": "bye", "body": "bye" } }"""

    @Test
    fun anImportWhileAPopupIsOpenTakesTheOldSnippetRowsOut() {
        val files = HashMap<String, String>()
        val s = importingState(files)
        s.importSnippets("rust.json", helloFile)
        type(s, "hel")
        assertEquals(listOf("hello"), labels(s))
        val old = s.lsp.completionPopup!!.filteredItems.single()

        s.importSnippets("rust.json", byeInstalled)
        assertEquals("Imported 1 snippet for Rust", s.message)
        assertNull("the popup held only the old snippet", s.lsp.completionPopup)
        assertFalse("the old row does nothing now", s.lsp.acceptCompletion(old))
        assertEquals("hel", s.activeModel!!.text())
    }

    @Test
    fun aRowOfAReplacedListIsRefusedEvenIfNothingToldThePopup() {
        val files = HashMap<String, String>()
        val store = SnippetStore(builtIn = { null }, user = { files[it] }, writeUser = { l, t -> files[l] = t })
        val s = state()
        s.snippetLoader = store::forLanguage
        store.install("rust", helloFile)
        type(s, "hel")
        val old = s.lsp.completionPopup!!.filteredItems.single()
        store.install("rust", byeInstalled) // another import finished; the UI hasn't heard yet
        assertFalse(s.lsp.acceptCompletion(old))
        assertEquals("nothing was expanded", "hel", s.activeModel!!.text())
        assertNull(s.lsp.completionPopup)
    }

    private fun assertThrowsAny(block: () -> Unit): Throwable {
        val failure = runCatching(block).exceptionOrNull()
        assertNotNull("expected an exception", failure)
        return failure!!
    }
}
