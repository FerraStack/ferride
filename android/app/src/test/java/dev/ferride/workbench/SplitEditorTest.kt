package dev.ferride.workbench

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.ferride.core.LspCompletion
import dev.ferride.editor.EditorActions
import dev.ferride.editor.EditorModel
import dev.ferride.editor.FakeEditorModel
import dev.ferride.editor.RustEditorModel
import dev.ferride.editor.TopAnchor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** View: Split Editor — two groups sharing one document, model lifetime across groups. */
@RunWith(AndroidJUnit4::class)
class SplitEditorTest {
    private fun state(wide: Boolean = true) =
        WorkbenchState(FakeWorkspaceBackend(), CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined).also {
            it.compactWindow = !wide
            it.start("src/main.rs")
        }

    @Test
    fun splitOpensTheSameDocumentInASecondGroup() {
        val s = state()
        assertTrue(s.commands.execute(CommandIds.SPLIT_EDITOR))
        assertEquals(2, s.groups.size)
        assertEquals("the new group is focused", 1, s.activeGroupIndex)
        val left = s.groups[0].activeTab!!
        val right = s.groups[1].activeTab!!
        assertSame(left.model, right.model)
        assertFalse("at most two groups", s.commands.execute(CommandIds.SPLIT_EDITOR))
        assertTrue(s.commands.execute(CommandIds.FOCUS_FIRST_GROUP))
        assertEquals(0, s.activeGroupIndex)
    }

    @Test
    fun phonesDontSplit() {
        val s = state(wide = false)
        assertFalse(s.commands.execute(CommandIds.SPLIT_EDITOR))
        assertEquals(1, s.groups.size)
    }

    @Test
    fun editsMarkBothTabsDirtyAndClosingOneKeepsTheDocument() {
        val s = state()
        s.splitEditor()
        val left = s.groups[0].activeTab!!
        val right = s.groups[1].activeTab!!
        right.model!!.insert("x", true)
        s.onEditorChanged(right, contentChanged = true)
        assertTrue(left.dirty && right.dirty)
        // Still open on the left: no "Save changes?" prompt, nothing freed.
        s.requestCloseTab(0, s.groups[1])
        assertNull(s.closeRequest)
        assertEquals("the empty group closes", 1, s.groups.size)
        assertEquals(0, s.activeGroupIndex)
        s.disposeRetired(left.model, s.groups[0])
        assertFalse(left.model!!.isClosed)
        assertEquals(0, s.retiredCount)
        // The last tab of a dirty document asks again.
        s.requestCloseTab(0)
        assertSame(left, s.closeRequest)
    }

    @Test
    fun aModelShownByTheOtherGroupIsNeverFreedUnderIt() {
        val s = state()
        val left = s.groups[0]
        left.activeTab!!.model!!.let { s.disposeRetired(it, left) } // the left view shows main.rs
        s.splitEditor()
        val right = s.groups[1]
        s.openFile("${s.backend.root}/web/app.ts", preview = false)
        val appModel = right.activeTab!!.model!!
        s.closeTab(0, right) // the right copy of main.rs
        s.focusGroup(0)
        val mainModel = left.activeTab!!.model!!
        s.closeTab(0, left) // main.rs is now unreferenced, but the left view still shows it
        // The right group recomposes first: it must not free what the left view shows.
        s.disposeRetired(appModel, right)
        assertFalse(mainModel.isClosed)
        // The left view switched away (its group closed): now it's freed.
        s.disposeRetired(null, left)
        assertTrue(mainModel.isClosed)
        assertFalse(appModel.isClosed)
    }

    @Test
    fun savingClearsTheDirtyDotInBothGroups() {
        val s = state()
        s.splitEditor()
        val left = s.groups[0].activeTab!!
        val right = s.groups[1].activeTab!!
        left.model!!.insert("y", true)
        s.onEditorChanged(left, contentChanged = true)
        s.save(right)
        assertFalse(left.dirty)
        assertFalse(right.dirty)
    }

    // ----- groups: focus, opening, closing --------------------------------------------

    private val WorkbenchState.root get() = backend.root

    @Test
    fun focusFollowsTheGroupThatWasUsed() {
        val s = state()
        s.splitEditor()
        s.openFile("${s.root}/web/app.ts", preview = false)
        assertEquals(1, s.activeGroupIndex)
        // Selecting a tab of the other group focuses that group, and the shared actions follow it.
        s.selectTab(0, s.groups[0])
        assertEquals(0, s.activeGroupIndex)
        assertEquals("main.rs", s.activeTab!!.name)
        assertTrue(s.commands.execute(CommandIds.FOCUS_SECOND_GROUP))
        assertEquals("app.ts", s.activeTab!!.name)
        // Out-of-range focus and tab indices change nothing.
        s.focusGroup(5)
        s.selectTab(9, s.groups[0])
        assertEquals(1, s.activeGroupIndex)
    }

    @Test
    fun filesOpenIntoTheFocusedGroup() {
        val s = state()
        s.splitEditor()
        s.focusGroup(0)
        s.openFile("${s.root}/web/app.ts", preview = false)
        assertEquals(listOf("main.rs", "app.ts"), s.groups[0].tabs.map { it.name })
        assertEquals(listOf("main.rs"), s.groups[1].tabs.map { it.name })
        s.focusGroup(1)
        s.openFile("${s.root}/README.md", preview = false)
        assertEquals(listOf("main.rs", "README.md"), s.groups[1].tabs.map { it.name })
        assertEquals(listOf("main.rs", "app.ts"), s.groups[0].tabs.map { it.name })
    }

    @Test
    fun aFileOpenInTheOtherGroupOpensAsAnotherViewOfTheSameDocument() {
        val s = state()
        s.splitEditor()
        s.openFile("${s.root}/web/app.ts", preview = false)
        val inRight = s.groups[1].tabs.first { it.name == "app.ts" }
        s.focusGroup(0)
        s.openFile("${s.root}/web/app.ts", preview = false)
        val inLeft = s.groups[0].tabs.first { it.name == "app.ts" }
        assertSame("no second copy of the file is read", inRight.model, inLeft.model)
        assertEquals(inLeft, s.activeTab)
        // Editing in one marks the other dirty too.
        inLeft.model!!.insert("z", true)
        s.onEditorChanged(inLeft, contentChanged = true)
        assertTrue(inRight.dirty)
    }

    @Test
    fun closeEditorGroupClosesItsTabsAndKeepsTheOtherGroup() {
        val s = state()
        s.splitEditor()
        s.openFile("${s.root}/web/app.ts", preview = false)
        val left = s.groups[0]
        assertTrue(s.commands.execute(CommandIds.CLOSE_GROUP))
        assertEquals(listOf(left), s.groups.toList())
        assertEquals(0, s.activeGroupIndex)
        assertEquals(listOf("main.rs"), left.tabs.map { it.name })
        // main.rs is still open on the left: its document lives on.
        s.disposeRetired(left.activeTab!!.model, left)
        assertFalse(left.activeTab!!.model!!.isClosed)
        assertFalse("nothing left to close in one group", s.commands.execute(CommandIds.CLOSE_GROUP))
    }

    @Test
    fun closeEditorGroupRefusesWhileItHoldsUnsavedChanges() {
        val s = state()
        s.splitEditor()
        s.openFile("${s.root}/web/app.ts", preview = false)
        val app = s.activeTab!!
        app.model!!.insert("q", true)
        s.onEditorChanged(app, contentChanged = true)
        s.closeActiveGroup()
        assertEquals(2, s.groups.size)
        assertTrue(s.message!!.contains("unsaved"))
        // Saved, it closes.
        s.save(app)
        s.closeActiveGroup()
        assertEquals(1, s.groups.size)
    }

    @Test
    fun deletingAFileClosesItsTabsInEveryGroup() {
        val s = state()
        s.splitEditor()
        val model = s.groups[0].activeTab!!.model!!
        s.pathRemoved("${s.root}/src/main.rs")
        assertEquals(1, s.groups.size)
        assertTrue(s.allTabs.isEmpty())
        s.disposeRetired(null, s.groups[0])
        assertTrue(model.isClosed)
    }

    @Test
    fun renamingAFileRetargetsItsTabsInEveryGroup() {
        val s = state()
        s.splitEditor()
        val main = "${s.root}/src/main.rs"
        s.toggleDir("${s.root}/src")
        s.startRename(s.tree["${s.root}/src"]!!.first { it.path == main })
        s.commitExplorerEdit("renamed.rs")
        assertEquals(listOf("renamed.rs", "renamed.rs"), s.allTabs.map { it.name })
        assertEquals(listOf("${s.root}/src/renamed.rs", "${s.root}/src/renamed.rs"), s.allTabs.map { it.path })
        assertSame("both still show one document", s.groups[0].activeTab!!.model, s.groups[1].activeTab!!.model)
    }

    // ----- phones ---------------------------------------------------------------------

    @Test
    fun aWindowThatBecomesCompactMergesTheGroupsIntoOne() {
        val s = state()
        s.splitEditor()
        s.openFile("${s.root}/web/app.ts", preview = false)
        val app = s.activeTab!!
        s.compactWindow = true
        assertEquals(1, s.groups.size)
        assertEquals(0, s.activeGroupIndex)
        // main.rs was open in both groups: it appears once, and the focused tab stays focused.
        assertEquals(listOf("main.rs", "app.ts"), s.tabs.map { it.name })
        assertSame(app, s.activeTab)
        assertFalse(s.canSplit)
        // Wide again: still one group, and it can be split once more.
        s.compactWindow = false
        assertEquals(1, s.groups.size)
        assertTrue(s.canSplit)
    }

    @Test
    fun mergingKeepsADirtyDocumentAndItsModel() {
        val s = state()
        s.splitEditor()
        val right = s.groups[1].activeTab!!
        right.model!!.insert("x", true)
        s.onEditorChanged(right, contentChanged = true)
        s.compactWindow = true
        assertEquals(1, s.tabs.size)
        assertTrue(s.activeTab!!.dirty)
        assertFalse(s.activeTab!!.model!!.isClosed)
        assertEquals(0, s.retiredCount)
    }

    // ----- Markdown preview -----------------------------------------------------------

    private fun markdownState() =
        WorkbenchState(FakeWorkspaceBackend(), CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined).also {
            it.start("README.md")
            it.sideBarDocked = true
        }

    @Test
    fun previewToTheSideOpensInTheOtherGroupAndKeepsFocusInTheEditor() {
        val s = markdownState()
        s.splitEditor()
        s.focusGroup(0)
        assertTrue(s.commands.execute(CommandIds.MARKDOWN_PREVIEW_SIDE))
        assertNull("the docked preview is not used next to a second group", s.sidePreview)
        assertEquals(0, s.activeGroupIndex)
        val beside = s.groups[1]
        assertEquals(TabKind.MarkdownPreview, beside.activeTab!!.kind)
        assertEquals(listOf("README.md", "Preview README.md"), beside.tabs.map { it.name })
        // The preview reads the document the editor in the first group shows.
        val source = s.groups[0].activeTab!!
        assertSame(source.model, s.previewSourceModel(s.previewSourcePath(beside.activeTab!!)))
        // Running it again reveals the same preview instead of opening another.
        beside.activeIndex = 0
        s.commands.execute(CommandIds.MARKDOWN_PREVIEW_SIDE)
        assertEquals(2, beside.tabs.size)
        assertEquals(1, beside.activeIndex)
        // Edits in the first group reach the preview's re-parse key.
        val before = beside.tabs[0].contentRevision
        source.model!!.insert("x", true)
        s.onEditorChanged(source, contentChanged = true)
        assertEquals(before + 1, beside.tabs[0].contentRevision)
    }

    @Test
    fun previewToTheSideInTheSecondGroupOpensInTheFirst() {
        val s = markdownState()
        s.splitEditor()
        assertEquals(1, s.activeGroupIndex)
        s.openMarkdownPreview(toSide = true)
        assertEquals(1, s.activeGroupIndex)
        assertEquals(listOf("README.md", "Preview README.md"), s.groups[0].tabs.map { it.name })
        assertEquals(listOf("README.md"), s.groups[1].tabs.map { it.name })
    }

    @Test
    fun openPreviewIsATabInTheFocusedGroup() {
        val s = markdownState()
        s.splitEditor()
        s.openMarkdownPreview(toSide = false)
        assertEquals(listOf("README.md", "Preview README.md"), s.groups[1].tabs.map { it.name })
        assertEquals(listOf("README.md"), s.groups[0].tabs.map { it.name })
    }

    @Test
    fun splittingClosesTheDockedPreview() {
        val s = markdownState()
        s.openMarkdownPreview(toSide = true)
        assertEquals("${s.root}/README.md", s.sidePreview)
        s.splitEditor()
        assertNull(s.sidePreview)
        assertEquals(2, s.groups.size)
    }

    @Test
    fun closingTheOnlyPreviewTabClosesItsGroup() {
        val s = markdownState()
        s.splitEditor()
        s.focusGroup(0)
        s.openMarkdownPreview(toSide = true)
        s.closeTab(1, s.groups[1]) // the preview
        s.closeTab(0, s.groups[1]) // the split copy of README.md
        assertEquals(1, s.groups.size)
        assertEquals(listOf("README.md"), s.tabs.map { it.name })
    }

    @Test
    fun deletingTheSourceClosesPreviewsInBothGroups() {
        val s = markdownState()
        s.splitEditor()
        s.focusGroup(0)
        s.openMarkdownPreview(toSide = true)
        s.pathRemoved("${s.root}/README.md")
        assertTrue(s.allTabs.isEmpty())
        assertEquals(1, s.groups.size)
    }

    @Test
    fun aCompactWindowKeepsThePreviewTab() {
        val s = markdownState()
        s.splitEditor()
        s.focusGroup(0)
        s.openMarkdownPreview(toSide = true)
        s.compactWindow = true
        assertEquals(listOf("README.md", "Preview README.md"), s.tabs.map { it.name })
        assertEquals(TabKind.File, s.activeTab!!.kind)
    }

    // ----- review round 1 -------------------------------------------------------------

    private fun stateOn(backend: WorkspaceBackend, settings: String? = null, first: String = "src/main.rs") =
        WorkbenchState(
            backend,
            CoroutineScope(Dispatchers.Unconfined),
            Dispatchers.Unconfined,
            settingsStore = InMemorySettingsStore(settings),
        ).also {
            it.compactWindow = false
            it.start(first)
        }

    private fun WorkbenchState.dirtyEdit(tab: EditorTab, text: String = "x") {
        tab.model!!.insert(text, true)
        onEditorChanged(tab, contentChanged = true)
    }

    /** A document that records what the language-server sync was told. */
    private class SyncRecordingModel(inner: FakeEditorModel) : EditorModel by inner {
        val syncCalls = mutableListOf<Boolean>()
        override fun enableLspSync(enabled: Boolean) {
            syncCalls += enabled
        }
    }

    private class RecordingEditor : EditorActions {
        val selects = mutableListOf<Pair<Int, Int>>()
        override fun insertText(text: String) {}
        override fun moveCursor(direction: EditorActions.Direction, extend: Boolean) {}
        override fun indent() {}
        override fun undo() {}
        override fun redo() {}
        override fun selectAll() {}
        override fun copy() {}
        override fun cut() {}
        override fun paste() {}
        override fun selectedText() = ""
        override fun goToLine(line: Int, column: Int) {}
        override fun escape() {}
        override fun select(start: Int, end: Int) {
            selects += start to end
        }
        override fun replaceRange(start: Int, end: Int, text: String) {}
    }

    // 1. encoding

    @Test
    fun theSplitCopySavesInTheFilesEncoding() {
        val backend = FakeWorkspaceBackend(encodingOf = mapOf("src/main.rs" to "windows1252"))
        val s = stateOn(backend)
        s.splitEditor()
        val right = s.groups[1].activeTab!!
        assertEquals("windows1252", right.encoding)
        assertEquals("Western (Windows 1252)", right.encodingLabel)
        s.dirtyEdit(right, "é")
        s.save(right)
        assertEquals("saving from the second group keeps the encoding", "windows1252", backend.writtenEncodings["src/main.rs"])
    }

    @Test
    fun saveWithEncodingReachesEveryTabOnTheDocument() {
        val backend = FakeWorkspaceBackend()
        val s = stateOn(backend)
        s.splitEditor()
        val left = s.groups[0].activeTab!!
        val right = s.groups[1].activeTab!!
        s.dirtyEdit(left)
        s.saveWithEncoding(right, "shiftjis", "Japanese (Shift JIS)")
        assertEquals(listOf("shiftjis", "shiftjis"), listOf(left.encoding, right.encoding))
        assertEquals(listOf("Japanese (Shift JIS)", "Japanese (Shift JIS)"), listOf(left.encodingLabel, right.encodingLabel))
        assertFalse(left.dirty)
        assertFalse(right.dirty)
        assertEquals("shiftjis", backend.writtenEncodings["src/main.rs"])
        // Saving from the first group afterwards still writes it in that encoding.
        s.dirtyEdit(left)
        s.save(left)
        assertEquals("shiftjis", backend.writtenEncodings["src/main.rs"])
    }

    @Test
    fun aFailedSaveWithEncodingRestoresEveryTab() {
        var failing = false
        val backend = FakeWorkspaceBackend(
            encodingOf = mapOf("src/main.rs" to "windows1252"),
            onWrite = { if (failing) error("disk full") },
        )
        val s = stateOn(backend)
        s.splitEditor()
        val left = s.groups[0].activeTab!!
        val right = s.groups[1].activeTab!!
        s.dirtyEdit(right)
        failing = true
        s.saveWithEncoding(left, "shiftjis", "Japanese (Shift JIS)")
        assertEquals(listOf("windows1252", "windows1252"), listOf(left.encoding, right.encoding))
        assertEquals(listOf("Western (Windows 1252)", "Western (Windows 1252)"), listOf(left.encodingLabel, right.encodingLabel))
        assertTrue("nothing was saved, both stay dirty", left.dirty && right.dirty)
        assertTrue(s.message!!.contains("disk full"))
    }

    // 2. settings.json

    @Test
    fun settingsJsonIsOneDocumentInBothGroups() {
        val s = stateOn(FakeWorkspaceBackend())
        s.splitEditor()
        s.openSettingsJson() // in the second group
        val inRight = s.groups[1].activeTab!!
        s.focusGroup(0)
        s.openSettingsJson() // the first group opens it too
        val inLeft = s.groups[0].activeTab!!
        assertEquals(TabKind.SettingsJson, inLeft.kind)
        assertSame("one model, not a second copy", inRight.model, inLeft.model)
        s.dirtyEdit(inLeft, "\n")
        assertTrue(inRight.dirty)
        s.save(inLeft)
        assertFalse(inLeft.dirty)
        assertFalse("Save clears the dirty dot in the other group", inRight.dirty)
    }

    @Test
    fun mergingKeepsTheDirtySettingsJsonEdit() {
        val s = stateOn(FakeWorkspaceBackend())
        s.splitEditor()
        s.openSettingsJson()
        s.focusGroup(0)
        s.openSettingsJson()
        val tab = s.activeTab!!
        s.dirtyEdit(tab, "\n")
        val model = tab.model!!
        s.compactWindow = true
        assertEquals(1, s.groups.size)
        val json = s.tabs.filter { it.kind == TabKind.SettingsJson }
        assertEquals(1, json.size)
        assertTrue(json.single().dirty)
        assertSame(model, json.single().model)
        assertFalse(model.isClosed)
        assertEquals(0, s.retiredCount)
    }

    private fun addGroupWithSettingsJson(s: WorkbenchState, vararg tabs: EditorTab) {
        val group = EditorGroup()
        tabs.forEach { group.tabs += it }
        group.activeIndex = 0
        s.groups.add(group)
    }

    private fun settingsJsonTab(s: WorkbenchState, dirty: Boolean) =
        EditorTab(WorkbenchState.SETTINGS_JSON_PATH, s.backend.createModel("{}", "settings.json"), TabKind.SettingsJson).also {
            it.preview = false
            it.dirty = dirty
        }

    @Test
    fun mergingNeverDropsAnUnsavedModelThatIsNotShared() {
        val s = stateOn(FakeWorkspaceBackend())
        val clean = settingsJsonTab(s, dirty = false)
        val unsaved = settingsJsonTab(s, dirty = true)
        s.groups[0].tabs += clean
        addGroupWithSettingsJson(s, unsaved)
        s.compactWindow = true
        assertTrue("the copy with unsaved edits is the one kept", s.tabs.any { it === unsaved })
        assertFalse(s.tabs.any { it === clean })
        // The dropped copy's document is retired and freed once no view shows it.
        assertEquals(1, s.retiredCount)
        s.disposeRetired(null)
        assertTrue(clean.model!!.isClosed)
        assertFalse(unsaved.model!!.isClosed)
    }

    @Test
    fun mergingAStaleCleanCopyFreesItsModel() {
        val s = stateOn(FakeWorkspaceBackend())
        val first = settingsJsonTab(s, dirty = true)
        val stale = settingsJsonTab(s, dirty = false)
        s.groups[0].tabs += first
        addGroupWithSettingsJson(s, stale)
        s.compactWindow = true
        assertEquals(1, s.tabs.count { it.kind == TabKind.SettingsJson })
        assertTrue(s.tabs.any { it === first })
        s.disposeRetired(null)
        assertTrue(stale.model!!.isClosed)
        assertFalse(first.model!!.isClosed)
    }

    @Test
    fun mergingTwoUnsavedCopiesKeepsBoth() {
        val s = stateOn(FakeWorkspaceBackend())
        val a = settingsJsonTab(s, dirty = true)
        val b = settingsJsonTab(s, dirty = true)
        s.groups[0].tabs += a
        addGroupWithSettingsJson(s, b)
        s.compactWindow = true
        assertEquals(listOf(a, b), s.tabs.filter { it.kind == TabKind.SettingsJson })
        assertEquals(0, s.retiredCount)
        s.disposeRetired(null)
        assertFalse(a.model!!.isClosed || b.model!!.isClosed)
    }

    // 3. focus

    @Test
    fun theKeyboardFollowsTheFocusedGroupOnlyWhenAnEditorHadIt() {
        val s = stateOn(FakeWorkspaceBackend())
        s.splitEditor()
        s.editorFocused = false
        s.focusGroup(0)
        assertFalse("no editor held the keyboard: nothing to hand over", s.editorFocusPending)
        s.editorFocused = true
        s.focusGroup(1)
        assertTrue(s.editorFocusPending)
        // A group showing no editor (Settings, a preview) has nothing to hand it to.
        s.disposeRetired(null, s.groups[1])
        assertFalse(s.editorFocusPending)
        // The same group again changes nothing.
        s.focusGroup(1)
        assertFalse(s.editorFocusPending)
        // Splitting moves the keyboard to the new group's editor too.
        val t = stateOn(FakeWorkspaceBackend())
        t.editorFocused = true
        t.splitEditor()
        assertTrue(t.editorFocusPending)
    }

    /** An editor had the keyboard, then the focused group became one that shows Settings. */
    private fun parkedState(): WorkbenchState {
        val s = stateOn(FakeWorkspaceBackend())
        s.splitEditor()
        s.focusGroup(0)
        s.openSettings()
        s.focusGroup(1)
        s.editorFocused = true
        s.focusGroup(0)
        assertTrue(s.editorKeyboardParked)
        assertFalse(s.editorFocusPending)
        s.editorFocused = false // what the view reports when it lets go
        return s
    }

    @Test
    fun theParkedKeyboardIsHandedOnOnce() {
        val s = parkedState()
        s.focusGroup(1)
        assertTrue(s.editorFocusPending)
        assertFalse(s.editorKeyboardParked)
    }

    @Test
    fun openingAnotherFolderForgetsTheParkedKeyboard() {
        val s = parkedState()
        assertTrue(s.openWorkspace(FakeWorkspaceBackend()))
        assertFalse(s.editorKeyboardParked)
        assertFalse(s.editorFocusPending)
        s.openFile("${s.root}/src/main.rs", preview = false)
        assertFalse("the new folder's editor is owed nothing", s.editorFocusPending)
    }

    // 5. symbols

    private fun symbolState() = WorkbenchState(
        FakeWorkspaceBackend(
            initialFiles = mapOf("src/main.rs" to LanguageModeTest.sample("main.rs"), "web/app.ts" to LanguageModeTest.sample("app.ts")),
            modelFactory = RustEditorModel::create,
        ),
        CoroutineScope(Dispatchers.Unconfined),
        Dispatchers.Unconfined,
    ).also {
        it.compactWindow = false
        it.start("src/main.rs")
    }

    @Test
    fun eachGroupReadsTheSymbolsOfItsOwnFile() {
        val s = symbolState()
        s.splitEditor()
        s.openFile("${s.root}/web/app.ts", preview = false)
        val main = s.groups[0].activeTab!!.model!!
        val app = s.groups[1].activeTab!!.model!!
        assertNotSame(main, app)
        val mainSymbols = s.symbolsFor(main)
        val appSymbols = s.symbolsFor(app)
        assertTrue(mainSymbols.any { it.name == "Circle" })
        assertFalse("the active group's file has other symbols", appSymbols.any { it.name == "Circle" })
        assertSame("the active file's outline is the active model's", appSymbols, s.activeSymbols())
        // Both stay cached while each group asks for its own.
        assertSame(mainSymbols, s.symbolsFor(main))
        assertSame(appSymbols, s.symbolsFor(app))
        assertTrue(s.symbolsFor(null).isEmpty())
    }

    @Test
    fun aBreadcrumbRevealsInItsOwnGroupAndFocusesIt() {
        val s = symbolState()
        s.splitEditor()
        s.openFile("${s.root}/web/app.ts", preview = false)
        val left = RecordingEditor()
        val right = RecordingEditor()
        s.groups[0].editor = left
        s.groups[1].editor = right
        assertEquals(1, s.activeGroupIndex)
        val circle = s.symbolsFor(s.groups[0].activeTab!!.model).first { it.name == "Circle" }
        s.revealSymbol(circle, s.groups[0])
        assertEquals(0, s.activeGroupIndex)
        assertEquals(listOf(circle.nameStart to circle.nameEnd), left.selects)
        assertTrue("the other group's editor was not touched", right.selects.isEmpty())
    }

    // 6. LSP

    @Test
    fun focusingAnotherGroupDismissesCompletionAndHover() {
        val s = stateOn(FakeWorkspaceBackend())
        s.splitEditor()
        val path = s.groups[1].activeTab!!.path
        s.lsp.showCompletionForTest(CompletionPopupState(path, 0, 0, "", listOf(LspCompletion("alpha", "fn", "alpha()"))))
        s.lsp.showHoverForTest(HoverPopupState(path, 0, "docs"))
        s.focusGroup(0)
        assertNull(s.lsp.completionPopup)
        assertNull(s.lsp.hoverPopup)
    }

    private fun showPopups(s: WorkbenchState, path: String) {
        s.lsp.showCompletionForTest(CompletionPopupState(path, 0, 0, "", listOf(LspCompletion("alpha", "fn", "alpha()"))))
        s.lsp.showHoverForTest(HoverPopupState(path, 0, "docs"))
    }

    @Test
    fun closingTheActiveTabDismissesItsPopupsThoughTheOtherGroupKeepsTheFile() {
        val s = stateOn(FakeWorkspaceBackend())
        s.splitEditor()
        s.openFile("${s.root}/web/app.ts", preview = false)
        s.selectTab(0) // main.rs, open in both groups
        val main = s.activeTab!!
        val text = main.model!!.text()
        showPopups(s, main.path)
        s.requestCloseTab(0)
        assertEquals("the focused group stays, on its other tab", "app.ts", s.activeTab!!.name)
        assertNull(s.lsp.completionPopup)
        assertNull(s.lsp.hoverPopup)
        for (key in listOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_TAB)) {
            assertFalse(s.onEditorKeyDown(key, KeyEvent(KeyEvent.ACTION_DOWN, key)))
        }
        assertEquals("the other group's copy is untouched", text, s.groups[0].activeTab!!.model!!.text())
    }

    @Test
    fun closingATabThatIsNotTheFocusedEditorKeepsThePopups() {
        val s = stateOn(FakeWorkspaceBackend())
        s.splitEditor()
        s.openFile("${s.root}/web/app.ts", preview = false)
        showPopups(s, s.activeTab!!.path)
        s.closeTab(0, s.groups[1]) // a background tab of the focused group
        assertNotNull(s.lsp.completionPopup)
        assertNotNull(s.lsp.hoverPopup)
        s.closeTab(0, s.groups[0]) // the other group's active tab
        assertNotNull(s.lsp.completionPopup)
        assertNotNull(s.lsp.hoverPopup)
    }

    @Test
    fun mergingAwayTheFocusedGroupHandsItsKeyboardOn() {
        val s = stateOn(FakeWorkspaceBackend())
        s.splitEditor()
        s.editorFocused = true
        showPopups(s, s.activeTab!!.path)
        assertFalse(s.editorFocusPending)
        s.compactWindow = true
        assertTrue(s.editorFocusPending)
        assertNull(s.lsp.completionPopup)
        assertNull(s.lsp.hoverPopup)
    }

    @Test
    fun mergingIntoTheFocusedGroupMovesNoKeyboard() {
        val s = stateOn(FakeWorkspaceBackend())
        s.splitEditor()
        s.focusGroup(0)
        s.editorFocused = true
        s.compactWindow = true
        assertEquals(1, s.groups.size)
        assertFalse(s.editorFocusPending)
    }

    @Test
    fun acceptingACompletionFindsTheTabInTheOtherGroup() {
        val s = stateOn(FakeWorkspaceBackend())
        s.splitEditor()
        s.openFile("${s.root}/web/app.ts", preview = false) // only in the second group
        val app = s.activeTab!!
        s.focusGroup(0)
        s.lsp.showCompletionForTest(
            CompletionPopupState(app.path, 0, 0, "", listOf(LspCompletion("const", "keyword", "const "))),
        )
        assertTrue(s.lsp.acceptCompletion())
        assertTrue(app.model!!.text().startsWith("const "))
        assertTrue(app.dirty)
    }

    @Test
    fun closingTheServersStopsTheSyncOfEveryGroupsDocuments() {
        val models = mutableListOf<SyncRecordingModel>()
        val backend = FakeWorkspaceBackend(modelFactory = { text, name -> SyncRecordingModel(FakeEditorModel(text, name)).also { models += it } })
        val s = stateOn(backend)
        s.splitEditor()
        s.openFile("${s.root}/web/app.ts", preview = false) // only in the second group
        s.focusGroup(0)
        assertEquals(2, models.size)
        s.lsp.closeAll()
        assertTrue("the unfocused group's document too", models.all { false in it.syncCalls })
    }

    // 7. pane width

    @Test
    fun narrowPanesGetThePhoneDefaultsUnlessTheUserChose() {
        val s = stateOn(FakeWorkspaceBackend())
        assertTrue("half of a 700 dp window", s.wordWrapFor(325f))
        assertFalse(s.minimapFor(325f))
        assertFalse(s.wordWrapFor(900f))
        assertTrue(s.minimapFor(900f))
        assertFalse("unmeasured follows the window class", s.wordWrapFor(0f))
        s.groups[0].paneWidthDp = 325f
        assertTrue(s.wordWrap)
        assertFalse(s.minimapEnabled)
        val explicit = stateOn(FakeWorkspaceBackend(), """{ "editor.wordWrap": "off", "editor.minimap.enabled": true }""")
        assertFalse(explicit.wordWrapFor(325f))
        assertTrue(explicit.minimapFor(325f))
        val wrapOn = stateOn(FakeWorkspaceBackend(), """{ "editor.wordWrap": "on", "editor.minimap.enabled": false }""")
        assertTrue(wrapOn.wordWrapFor(900f))
        assertFalse(wrapOn.minimapFor(900f))
    }

    // 8. scroll positions

    @Test
    fun eachGroupKeepsItsOwnScrollPositions() {
        val s = stateOn(FakeWorkspaceBackend())
        val main = s.groups[0].activeTab!!.model!!
        s.splitEditor()
        assertNotSame(s.groups[0].scrollAnchors, s.groups[1].scrollAnchors)
        s.groups[0].scrollAnchors[main] = TopAnchor(1, 0, 0f)
        s.groups[1].scrollAnchors[main] = TopAnchor(40, 0, 0f)
        assertEquals(1, s.groups[0].scrollAnchors[main]!!.line)
        s.openFile("${s.root}/web/app.ts", preview = false)
        val app = s.groups[1].activeTab!!.model!!
        s.groups[1].scrollAnchors[app] = TopAnchor(7, 0, 0f)
        s.compactWindow = true
        assertEquals("the first group's position is kept", 1, s.groups[0].scrollAnchors[main]!!.line)
        assertEquals("a document only the second group showed keeps its position", 7, s.groups[0].scrollAnchors[app]!!.line)
    }

    // 9. language mode

    @Test
    fun changingTheLanguageRedrawsEveryTabOnTheDocument() {
        val s = stateOn(FakeWorkspaceBackend())
        s.splitEditor()
        val left = s.groups[0].activeTab!!
        val right = s.groups[1].activeTab!!
        val before = left.revision
        assertTrue(s.commands.execute(CommandIds.CHANGE_LANGUAGE_MODE))
        s.paletteItems(emptyList()).first { it.label == "Plain Text" }.run()
        assertNull(left.model!!.language)
        assertTrue("the other group's tab is told too", left.revision > before)
        assertNotNull(right.model)
    }
}
