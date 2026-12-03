package dev.ferride.ui

import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import dev.ferride.editor.CodeEditorView
import dev.ferride.workbench.FakeWorkspaceBackend
import dev.ferride.workbench.InMemorySettingsStore
import dev.ferride.workbench.SampleProject
import dev.ferride.workbench.TabKind
import dev.ferride.workbench.WorkbenchState
import java.time.Duration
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
import org.robolectric.shadows.ShadowSystemClock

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

    @Test
    fun theSideLayoutKeepsTheTopSourceLineWithWordWrap() {
        // Lines that fit at the full editor width but wrap in the half-width split.
        val long = (0 until 300).joinToString("\n") { "Line %03d ".format(it) + "word ".repeat(14).trim() }
        val wrapBackend = FakeWorkspaceBackend(initialFiles = SampleProject.files + mapOf("W.md" to long))
        val state = WorkbenchState(
            wrapBackend,
            CoroutineScope(Dispatchers.Unconfined),
            Dispatchers.Unconfined,
            settingsStore = InMemorySettingsStore("""{ "editor.wordWrap": "on" }"""),
        ).also { it.start("W.md") }
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.waitForIdle()
        assertTrue("a wide window docks the side bar", state.sideBarDocked)
        val view = state.editor as CodeEditorView
        val fullRows = view.visualRowCount
        assertEquals("the lines fit at full width", 300, fullRows)

        view.goToLine(285)
        compose.waitForIdle()
        val top = view.topVisibleLine
        assertTrue("scrolled near the end (top line $top)", top in 200..285)

        state.openMarkdownPreview(toSide = true)
        compose.waitForIdle()
        assertSame(view, state.editor)
        assertTrue("the lines wrap in the split", view.visualRowCount > fullRows)
        assertEquals("opening the side pane keeps the top source line", top, view.topVisibleLine)

        state.openMarkdownPreview(toSide = true)
        compose.waitForIdle()
        assertEquals(fullRows, view.visualRowCount)
        assertEquals("closing the side pane keeps the top source line", top, view.topVisibleLine)
    }

    @Test
    fun togglingTheSidePreviewDuringAFlingKeepsTheTopSourceLineOnTheNextFrame() {
        val long = (0 until 300).joinToString("\n") { "Line %03d ".format(it) + "word ".repeat(14).trim() }
        val state = WorkbenchState(
            FakeWorkspaceBackend(initialFiles = SampleProject.files + mapOf("W.md" to long)),
            CoroutineScope(Dispatchers.Unconfined),
            Dispatchers.Unconfined,
            settingsStore = InMemorySettingsStore("""{ "editor.wordWrap": "on" }"""),
        ).also { it.start("W.md") }
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.waitForIdle()
        val view = state.editor as CodeEditorView
        view.goToLine(100)
        compose.waitForIdle()

        // A fast downward fling, one animation frame in: still running at full-width pixels.
        val start = view.topVisibleLine
        view.startFling(0f, -9000f)
        ShadowSystemClock.advanceBy(Duration.ofMillis(32))
        view.computeScroll()
        assertTrue("the fling is running", view.isFlinging)
        val top = view.topVisibleLine
        assertTrue("the fling moved the view (top line $top from $start)", top > start)

        state.openMarkdownPreview(toSide = true)
        compose.waitForIdle()
        assertEquals("opening the side pane keeps the top source line", top, view.topVisibleLine)

        // The next frame must not write the fling's old-width pixel Y back.
        ShadowSystemClock.advanceBy(Duration.ofMillis(16))
        view.computeScroll()
        assertEquals("the next frame keeps the top source line (opened)", top, view.topVisibleLine)

        view.startFling(0f, -9000f)
        ShadowSystemClock.advanceBy(Duration.ofMillis(32))
        view.computeScroll()
        val splitTop = view.topVisibleLine
        state.openMarkdownPreview(toSide = true)
        compose.waitForIdle()
        assertEquals("closing the side pane keeps the top source line", splitTop, view.topVisibleLine)
        ShadowSystemClock.advanceBy(Duration.ofMillis(16))
        view.computeScroll()
        assertEquals("the next frame keeps the top source line (closed)", splitTop, view.topVisibleLine)
    }
}
