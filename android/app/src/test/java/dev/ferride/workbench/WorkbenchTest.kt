package dev.ferride.workbench

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.ferride.core.FileNode
import dev.ferride.core.LspCompletion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorkbenchTest {
    private fun state() = WorkbenchState(FakeWorkspaceBackend(), CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)

    private fun key(code: Int, meta: Int) = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, meta)

    @Test
    fun keybindingsMatchVsCodeDefaults() {
        val s = state()
        assertFalse(s.paletteOpen)
        assertTrue(s.onKeyEvent(key(KeyEvent.KEYCODE_P, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON)))
        assertTrue(s.paletteOpen)
        assertEquals(PaletteMode.Commands, s.paletteMode())
        assertTrue(s.onKeyEvent(key(KeyEvent.KEYCODE_P, KeyEvent.META_CTRL_ON)))
        assertEquals(PaletteMode.Files, s.paletteMode())
        assertTrue(s.onKeyEvent(key(KeyEvent.KEYCODE_B, KeyEvent.META_CTRL_ON)))
        assertTrue(s.sideBarVisible)
        assertTrue(s.onKeyEvent(key(KeyEvent.KEYCODE_GRAVE, KeyEvent.META_CTRL_ON)))
        assertEquals(PanelTab.Terminal, s.panelTab)
        assertTrue(s.panelVisible)
        // Unbound chord.
        assertFalse(s.onKeyEvent(key(KeyEvent.KEYCODE_Q, KeyEvent.META_CTRL_ON)))
        // Editor commands are disabled without an editor.
        assertFalse(s.onKeyEvent(key(KeyEvent.KEYCODE_S, KeyEvent.META_CTRL_ON)))
        assertEquals("Ctrl+Shift+P", s.commands.get(CommandIds.SHOW_COMMANDS)?.keybinding?.label)
    }

    /** An Explorer context menu is modal: chords stop at it, Escape closes it, and the editor tab behind it stays open. */
    @Test
    fun contextMenuSwallowsChordsAndEscapeClosesIt() {
        val s = state()
        s.start("src/main.rs")
        val tabs = s.tabs.size
        assertTrue(tabs > 0)
        val folder = FileNode(s.backend.name, s.backend.root, "", true, false)
        s.openExplorerMenu(folder, 40f, 40f)
        assertNotNull(s.contextMenu)

        // Ctrl+W would close the clean tab behind the menu; Ctrl+B / Ctrl+P would toggle the side bar and open the palette.
        assertTrue(s.onKeyEvent(key(KeyEvent.KEYCODE_W, KeyEvent.META_CTRL_ON)))
        assertTrue(s.onKeyEvent(key(KeyEvent.KEYCODE_P, KeyEvent.META_CTRL_ON)))
        assertEquals("the tab behind the menu is still open", tabs, s.tabs.size)
        assertFalse(s.paletteOpen)
        assertNotNull("other chords leave the menu open", s.contextMenu)

        assertTrue(s.onKeyEvent(key(KeyEvent.KEYCODE_ESCAPE, 0)))
        assertNull(s.contextMenu)
        assertEquals(tabs, s.tabs.size)

        // Without a menu the same chord works again.
        assertTrue(s.onKeyEvent(key(KeyEvent.KEYCODE_W, KeyEvent.META_CTRL_ON)))
        assertEquals(tabs - 1, s.tabs.size)
    }

    @Test
    fun keybindingPartsAreOneKeycapEach() {
        assertEquals(listOf("Ctrl", "Shift", "P"), KeyChord.ctrl(KeyEvent.KEYCODE_P, shift = true).parts)
        // Punctuation keys keep their glyph (these used to render as a truncated "Ctrl+", #16).
        assertEquals(listOf("Ctrl", "`"), KeyChord.ctrl(KeyEvent.KEYCODE_GRAVE).parts)
        assertEquals(listOf("Ctrl", "-"), KeyChord.ctrl(KeyEvent.KEYCODE_MINUS).parts)
        assertEquals(listOf("Ctrl", "PageDown"), KeyChord.ctrl(KeyEvent.KEYCODE_PAGE_DOWN).parts)
        val s = state()
        s.openPalette(PaletteMode.Commands)
        val item = s.paletteItems(emptyList()).first { it.detail == CommandIds.TOGGLE_TERMINAL }
        assertEquals(listOf("Ctrl", "`"), item.keybinding?.parts)
    }

    @Test
    fun paletteFiltersCommandsFuzzily() {
        val s = state()
        val labels = s.commands.search("tgl term").map { it.id }
        assertEquals(CommandIds.TOGGLE_TERMINAL, labels.first())
        assertTrue(s.commands.search("zzzz").isEmpty())
        assertNotNull(fuzzyScore("fs", "File: Save"))
        assertNull(fuzzyScore("sf", "Save"))
    }

    /**
     * With a completion list showing, Tab / arrows / Enter belong to the open menu, not to the list behind it: the
     * menu takes every key (the activity routes them all to [WorkbenchState.onKeyEvent]), the list is untouched,
     * and once the menu is gone the list owns its keys again.
     */
    @Test
    fun contextMenuOwnsEveryKeyOverAPendingCompletion() {
        val s = state()
        s.start("src/main.rs")
        val tabs = s.tabs.size
        s.lsp.showCompletionForTest(
            CompletionPopupState(
                path = s.activeTab!!.path, anchorOffset = 0, caretOffset = 0, prefix = "",
                items = listOf(LspCompletion("alpha", "fn", "alpha()"), LspCompletion("beta", "fn", "beta()")),
            ),
        )
        val navigation = listOf(KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_ENTER)
        for (code in navigation) {
            assertTrue("the completion list owns key $code without a menu", s.routesToKeybindings(key(code, 0)))
        }

        s.openExplorerMenu(FileNode(s.backend.name, s.backend.root, "", true, false), 40f, 40f)
        assertNotNull(s.contextMenu)
        for (code in listOf(KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)) {
            assertTrue("key $code is the menu's", s.dispatchKey(key(code, 0)))
        }
        assertNotNull("navigation keeps the menu open", s.contextMenu)
        assertEquals("the completion list was not driven by the menu's keys", 0, s.lsp.completionPopup!!.selectedIndex)
        // Chords and Escape stop at the menu too: Ctrl+W leaves the tab open, Escape closes only the menu.
        s.openExplorerMenu(FileNode(s.backend.name, s.backend.root, "", true, false), 40f, 40f)
        assertTrue(s.dispatchKey(key(KeyEvent.KEYCODE_W, KeyEvent.META_CTRL_ON)))
        assertEquals(tabs, s.tabs.size)
        assertTrue(s.dispatchKey(key(KeyEvent.KEYCODE_ESCAPE, 0)))
        assertNull(s.contextMenu)
        assertNotNull("the completion list is untouched", s.lsp.completionPopup)

        // With the menu gone the list owns its keys again.
        for (code in navigation) assertTrue(s.routesToKeybindings(key(code, 0)))
    }

    /** UI-026 through the activity's own key path: nothing, printable keys included, reaches the editor behind a menu. */
    @Test
    fun contextMenuKeyboardMovesActivatesAndSwallowsEverythingElse() {
        val s = state()
        s.start("src/main.rs")
        val text = s.activeModel!!.text()
        val picked = mutableListOf<String>()
        fun open() {
            s.contextMenu = ContextMenuRequest(
                0f, 0f,
                listOf(
                    ContextMenuItem("New File…") { picked += "New File…" },
                    ContextMenuItem("Rename…", enabled = false) { picked += "Rename…" },
                    ContextMenuItem("Delete") { picked += "Delete" },
                ),
            )
        }
        open()
        val menu = s.contextMenu!!
        assertEquals("the first enabled row is highlighted on open", 0, menu.active)
        fun press(code: Int, meta: Int = 0) = assertTrue("key $code is consumed", s.dispatchKey(key(code, meta)))

        press(KeyEvent.KEYCODE_TAB); assertEquals(2, menu.active)
        press(KeyEvent.KEYCODE_TAB); assertEquals(0, menu.active)
        press(KeyEvent.KEYCODE_TAB, KeyEvent.META_SHIFT_ON); assertEquals(2, menu.active)
        press(KeyEvent.KEYCODE_DPAD_UP); assertEquals(0, menu.active)
        press(KeyEvent.KEYCODE_DPAD_DOWN); assertEquals(2, menu.active)
        // Left/Right and printable keys are swallowed without moving or editing anything.
        press(KeyEvent.KEYCODE_DPAD_LEFT); press(KeyEvent.KEYCODE_DPAD_RIGHT); press(KeyEvent.KEYCODE_A); press(KeyEvent.KEYCODE_SPACE)
        assertEquals(2, menu.active)
        assertEquals("the editor behind the menu is untouched", text, s.activeModel!!.text())
        // Key-up and auto-repeat do not activate.
        assertTrue(s.dispatchKey(KeyEvent(0, 0, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0, 0)))
        assertTrue(s.dispatchKey(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 1, 0)))
        assertNotNull(s.contextMenu)
        assertTrue(picked.isEmpty())
        // System keys keep working (Back is the menu's own dismissal).
        assertFalse(s.dispatchKey(key(KeyEvent.KEYCODE_BACK, 0)))
        assertFalse(s.dispatchKey(key(KeyEvent.KEYCODE_VOLUME_UP, 0)))

        press(KeyEvent.KEYCODE_ENTER)
        assertEquals(listOf("Delete"), picked)
        assertNull("activating a row closes the menu", s.contextMenu)

        // A menu whose rows are all disabled swallows Enter without activating anything.
        s.contextMenu = ContextMenuRequest(0f, 0f, listOf(ContextMenuItem("Rename…", enabled = false) { picked += "Rename…" }))
        assertEquals(-1, s.contextMenu!!.active)
        press(KeyEvent.KEYCODE_TAB); press(KeyEvent.KEYCODE_ENTER)
        assertEquals(listOf("Delete"), picked)
        assertNotNull(s.contextMenu)
        // With the menu gone a printable key is the focused view's again.
        press(KeyEvent.KEYCODE_ESCAPE)
        assertNull(s.contextMenu)
        assertFalse(s.dispatchKey(key(KeyEvent.KEYCODE_A, 0)))
    }

    @Test
    fun previewTabsAreReplacedUntilEdited() {
        val s = state()
        val root = s.backend.root
        s.openFile("$root/README.md")
        s.openFile("$root/Cargo.toml")
        assertEquals(1, s.tabs.size)
        assertTrue(s.tabs[0].preview)
        val tab = s.tabs[0]
        tab.model!!.insert("x", true)
        s.onEditorChanged(tab, contentChanged = true)
        assertFalse(tab.preview)
        assertTrue(tab.dirty)
        s.openFile("$root/src/lib.rs")
        assertEquals(2, s.tabs.size)
        s.save(tab)
        assertFalse(tab.dirty)
        s.closeTab(1)
        assertEquals(0, s.activeIndex)
        // Closed/replaced models are retired, then freed once the UI lets go of them.
        assertEquals(2, s.retiredCount)
        s.disposeRetired(s.activeModel)
        assertEquals(0, s.retiredCount)
    }

    @Test
    fun editingChordsOnlyFireWithEditorFocus() {
        val s = state()
        s.openFile("${s.backend.root}/README.md")
        s.editorFocused = false
        assertFalse(s.onKeyEvent(key(KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON)))
        s.editorFocused = true
        assertTrue(s.onKeyEvent(key(KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON)))
        // Global chords work regardless of focus.
        s.editorFocused = false
        assertTrue(s.onKeyEvent(key(KeyEvent.KEYCODE_B, KeyEvent.META_CTRL_ON)))
    }

    @Test
    fun editsDuringSaveStayDirty() {
        lateinit var s: WorkbenchState
        val backend = FakeWorkspaceBackend(onWrite = { s.activeModel!!.insert("typed during save", true) })
        s = WorkbenchState(backend, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)
        s.openFile("${backend.root}/README.md")
        val tab = s.activeTab!!
        tab.model!!.insert("x", true)
        s.onEditorChanged(tab, true)
        s.save(tab)
        assertTrue("the edit made while writing must stay unsaved", tab.dirty)
    }

    @Test
    fun savingAfterUndoAndTypingDuringTheWriteTracksTheSavedContentInBothGroups() {
        lateinit var state: WorkbenchState
        val backend = FakeWorkspaceBackend(onWrite = { state.activeModel!!.insert("next", true) })
        state = WorkbenchState(backend, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)
        state.compactWindow = false
        state.openFile("${backend.root}/README.md")
        val first = state.activeTab!!
        val model = requireNotNull(first.model)
        model.insert("draft", false)
        val draft = model.text()
        model.insert("fix", false)
        assertTrue(model.undo())
        state.onEditorChanged(first, true)
        assertTrue(first.dirty)
        state.splitEditor()
        val second = state.activeTab!!
        assertTrue(first !== second && second.model === model)
        state.save(second)
        assertTrue(first.dirty && second.dirty)
        assertTrue(model.undo())
        state.onEditorChanged(second, true)
        assertEquals(draft, model.text())
        assertFalse(first.dirty)
        assertFalse(second.dirty)
        assertTrue(model.redo())
        state.onEditorChanged(second, true)
        assertTrue(first.dirty && second.dirty)
    }

    @Test
    fun closingADirtyTabAsks() {
        val s = state()
        s.openFile("${s.backend.root}/README.md")
        val tab = s.activeTab!!
        tab.model!!.insert("x", true)
        s.onEditorChanged(tab, true)
        s.requestCloseTab(0)
        assertEquals(tab, s.closeRequest)
        assertEquals(1, s.tabs.size)
        s.resolveCloseRequest(null) // Cancel
        assertEquals(1, s.tabs.size)
        s.requestCloseTab(0)
        s.resolveCloseRequest(false) // Don't Save
        assertTrue(s.tabs.isEmpty())
    }

    @Test
    fun brokenSettingsAreNeverOverwritten() {
        val broken = "{ \"editor.fontSize\": 16, oops }"
        val store = InMemorySettingsStore(broken)
        val s = WorkbenchState(FakeWorkspaceBackend(), CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined, store)
        assertNotNull(s.settingsError)
        s.updateSettings { it.copy(fontSize = 20) }
        assertEquals(broken, store.read())
    }

    @Test
    fun settingsEditsKeepComments() {
        val original = """
            {
              // my font
              "editor.fontSize": 16,
              "my.extension.flag": true, // keep me
            }
        """.trimIndent()
        val store = InMemorySettingsStore(original)
        val s = WorkbenchState(FakeWorkspaceBackend(), CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined, store)
        s.updateSettings { it.copy(fontSize = 18, tabSize = 2) }
        val text = store.read()!!
        assertTrue(text, text.contains("// my font"))
        assertTrue(text, text.contains("// keep me"))
        assertTrue(text, text.contains("\"editor.fontSize\": 18"))
        assertTrue(text, text.contains("\"editor.tabSize\": 2"))
        assertEquals(18, Settings.parse(text).fontSize)
        assertEquals(2, Settings.parse(text).tabSize)
    }

    @Test
    fun findAndReplace() {
        val s = state()
        s.openFile("${s.backend.root}/src/main.rs", preview = false)
        s.openFind(replace = true)
        s.find.query = "counts"
        assertEquals(8, s.findMatchesInActive().size) // includes "Counts" in the doc comment
        s.find.wholeWord = true
        assertEquals(6, s.findMatchesInActive().size) // not "word_counts"
        s.find.caseSensitive = true
        assertEquals(5, s.findMatchesInActive().size)
        assertTrue(findMatches("a(b", "(", caseSensitive = false, wholeWord = false, regex = true).isEmpty())
    }

    @Test
    fun explorerLoadsLazily() {
        val s = state()
        s.start(openFirst = null)
        val root = s.backend.root
        assertEquals(listOf("scripts", "src", "web", "Cargo.toml", "README.md"), s.tree[root]?.map { it.name })
        s.toggleDir("$root/src")
        assertEquals(listOf("lib.rs", "main.rs"), s.tree["$root/src"]?.map { it.name })
    }

    @Test
    fun settingsRoundTripKeepsUnknownKeys() {
        val parsed = Settings.parse(
            """
            {
              // comments are fine
              "editor.fontSize": 16,
              "editor.wordWrap": "on",
              "workbench.colorTheme": "Ferride Light Modern",
              "my.extension.flag": true,
            }
            """.trimIndent(),
        )
        assertEquals(16, parsed.fontSize)
        assertEquals(true, parsed.wordWrap)
        assertEquals("Ferride Light Modern", parsed.colorTheme)
        val again = Settings.parse(parsed.toJson())
        assertEquals(parsed, again)
        assertTrue(parsed.toJson().contains("my.extension.flag"))
    }
}
