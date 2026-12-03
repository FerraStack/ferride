package dev.ferride.workbench

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
}
