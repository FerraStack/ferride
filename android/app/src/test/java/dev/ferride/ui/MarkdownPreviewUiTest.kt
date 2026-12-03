package dev.ferride.ui

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import dev.ferride.workbench.FakeWorkspaceBackend
import dev.ferride.workbench.SampleProject
import dev.ferride.workbench.TabKind
import dev.ferride.workbench.WorkbenchState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Markdown preview composition: which document a preview tab shows, and the docked layout. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
class MarkdownPreviewUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val backend = FakeWorkspaceBackend(
        initialFiles = SampleProject.files + mapOf("A.md" to "# Alpha heading\n", "B.md" to "# Bravo heading\n"),
    )

    private fun newState() = WorkbenchState(backend, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)
        .also { it.start("A.md") }

    /** A rendered node with [text] inside the preview pane (not the editor, not the tab strip). */
    private fun inPreview(text: String): SemanticsMatcher = hasText(text) and hasAnyAncestor(hasTestTag(MARKDOWN_PREVIEW_TAG))

    private fun count(text: String) = compose.onAllNodes(inPreview(text)).fetchSemanticsNodes().size

    /** Fails (timeout) unless the heading is rendered; the parse runs off the main thread. */
    private fun awaitInPreview(text: String) = compose.waitUntil(10_000) { count(text) > 0 }

    private fun selectPreviewOf(state: WorkbenchState, file: String) {
        val i = state.tabs.indexOfFirst { it.kind == TabKind.MarkdownPreview && state.previewSourcePath(it) == "${backend.root}/$file" }
        assertTrue("preview tab for $file", i >= 0)
        state.selectTab(i)
        compose.waitForIdle()
    }

    @Test
    fun switchingBetweenPreviewsOfClosedFilesShowsTheSelectedDocument() {
        val state = newState()
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        state.openMarkdownPreview(toSide = false)
        state.openFile("${backend.root}/B.md", preview = false)
        state.openMarkdownPreview(toSide = false)
        compose.waitForIdle()
        // Close both source editors, so each preview reads its file from disk.
        for (i in state.tabs.indices.reversed()) if (state.tabs[i].kind == TabKind.File) state.closeTab(i)
        compose.waitForIdle()
        assertEquals(2, state.tabs.size)

        selectPreviewOf(state, "B.md")
        awaitInPreview("Bravo heading")
        assertEquals(0, count("Alpha heading"))

        selectPreviewOf(state, "A.md")
        // The previous document is never shown under the new tab while its own parse is pending.
        assertEquals("Bravo must not linger", 0, count("Bravo heading"))
        awaitInPreview("Alpha heading")
        assertEquals(0, count("Bravo heading"))

        selectPreviewOf(state, "B.md")
        assertEquals(0, count("Alpha heading"))
        awaitInPreview("Bravo heading")
    }

    @Test
    fun aPreviewFollowsAnExplorerRenameOfItsClosedSource() {
        val state = newState()
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        state.openMarkdownPreview(toSide = false)
        state.openFile("${backend.root}/B.md", preview = false)
        state.openMarkdownPreview(toSide = false)
        compose.waitForIdle()
        for (i in state.tabs.indices.reversed()) if (state.tabs[i].kind == TabKind.File) state.closeTab(i)
        compose.waitForIdle()

        selectPreviewOf(state, "B.md")
        awaitInPreview("Bravo heading")

        // Rename A.md (closed) in the Explorer: its preview tab follows to the new path.
        state.startRename(state.tree[backend.root]!!.first { it.path == "${backend.root}/A.md" })
        state.commitExplorerEdit("C.md")
        compose.waitForIdle()
        selectPreviewOf(state, "C.md")
        assertEquals(0, count("Bravo heading"))
        awaitInPreview("Alpha heading")
        assertEquals("Preview C.md", state.activeTab!!.name)

        selectPreviewOf(state, "B.md")
        assertEquals(0, count("Alpha heading"))
        awaitInPreview("Bravo heading")
    }

    @Test
    fun openingAndClosingThePreviewToTheSideKeepsTheSameEditorView() {
        val state = newState()
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.waitForIdle()
        assertTrue("a wide window docks the side bar", state.sideBarDocked)
        val before = state.editor
        assertNotNull(before)

        state.openMarkdownPreview(toSide = true)
        compose.waitForIdle()
        awaitInPreview("Alpha heading")
        assertSame("the editor view survives opening the preview", before, state.editor)

        state.openMarkdownPreview(toSide = true)
        compose.waitForIdle()
        assertEquals(0, count("Alpha heading"))
        assertSame("the editor view survives closing the preview", before, state.editor)
    }
}
