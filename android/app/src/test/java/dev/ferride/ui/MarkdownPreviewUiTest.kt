package dev.ferride.ui

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidedValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import dev.ferride.core.GitException
import dev.ferride.core.ScmChange
import dev.ferride.core.ScmGroup
import dev.ferride.core.markdownBlocks
import dev.ferride.editor.CodeEditorView
import dev.ferride.editor.Sel
import dev.ferride.scm.FakeScmProvider
import dev.ferride.scm.FakeScmRepo
import dev.ferride.workbench.FakeWorkspaceBackend
import dev.ferride.workbench.InMemorySettingsStore
import dev.ferride.workbench.SampleProject
import dev.ferride.workbench.TabKind
import dev.ferride.workbench.WorkbenchState
import java.time.Duration
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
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

    // ----- helpers for the cases below ------------------------------------------------

    /** The window width the workbench is laid out in: narrow, medium (below the dock breakpoint) or docked. */
    private val windowWidth = mutableStateOf(1280.dp)

    private fun show(state: WorkbenchState, uri: UriHandler? = null) = compose.setContent {
        val provided = if (uri != null) arrayOf<ProvidedValue<*>>(LocalUriHandler provides uri) else emptyArray()
        CompositionLocalProvider(*provided) {
            FerrideWorkbench(state, Modifier.width(windowWidth.value), imeVisible = false, hardwareKeyboard = false)
        }
    }

    private fun awaitSettled(width: Dp, docked: Boolean, state: WorkbenchState) {
        windowWidth.value = width
        compose.waitForIdle()
        compose.waitUntil(5_000) { state.sideBarDocked == docked }
        compose.waitForIdle()
    }

    private fun inTable(text: String): SemanticsMatcher = hasText(text) and hasAnyAncestor(hasTestTag(MARKDOWN_TABLE_TAG))

    // ----- the preview's off-thread work, held by the test ------------------------------

    /** Queues the preview's snapshot-and-parse jobs until the test runs them, on its own thread. */
    private class HeldWorker : CoroutineDispatcher() {
        private val queue = ArrayDeque<Runnable>()

        /** Jobs run so far: a job that was queued and not wanted shows up here. */
        var ran = 0
            private set

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            synchronized(queue) { queue.addLast(block) }
        }

        fun runPending() {
            while (true) {
                val job = synchronized(queue) { queue.removeFirstOrNull() } ?: return
                ran++
                job.run()
            }
        }
    }

    /** Lets every edit debounce expire on the test clock, runs what that queued, and applies the result. */
    private fun settle(worker: HeldWorker) {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(2_000) // the longest debounce is 1.5 s
        compose.waitForIdle()
        worker.runPending()
        compose.waitForIdle()
    }

    // ----- caret movement doesn't re-parse (finding: whole-document snapshot per caret move) ------------

    @Test
    fun movingTheCaretDoesNotSnapshotOrParseTheDocumentButEditingDoes() {
        val state = newState()
        val worker = HeldWorker()
        var snapshots = 0
        var parses = 0
        state.markdownWorker = worker
        state.markdownSnapshot = { model -> snapshots++; model.text() }
        state.markdownParser = { text -> parses++; markdownBlocks(text) }
        fun work() = "jobs ${worker.ran}, snapshots $snapshots, parses $parses"
        show(state)
        compose.waitForIdle()
        assertTrue("a wide window docks the preview", state.sideBarDocked)
        state.openMarkdownPreview(toSide = true)
        compose.waitForIdle()
        assertEquals("nothing is read before the worker runs", "jobs 0, snapshots 0, parses 0", work())
        settle(worker)
        awaitInPreview("Alpha heading")
        assertEquals("opening takes one snapshot and one parse", "jobs 1, snapshots 1, parses 1", work())
        val tab = state.activeTab!!
        val model = tab.model!!

        // Holding an arrow key: many selection changes, no edit.
        repeat(25) { i ->
            model.selection = Sel.caret(i % 6)
            state.onEditorChanged(tab, contentChanged = false)
            settle(worker)
            assertEquals("caret move $i does no preview work", "jobs 1, snapshots 1, parses 1", work())
        }

        // One edit: exactly one snapshot and one parse, and the preview follows it.
        model.selection = Sel.caret(model.length)
        model.insert("\n# Bravo heading\n", true)
        state.onEditorChanged(tab, contentChanged = true)
        settle(worker)
        awaitInPreview("Bravo heading")
        assertEquals("one edit, one snapshot, one parse", "jobs 2, snapshots 2, parses 2", work())

        // After an edit the caret still costs nothing.
        model.selection = Sel.caret(0)
        state.onEditorChanged(tab, contentChanged = false)
        settle(worker)
        assertEquals("a caret move after an edit", "jobs 2, snapshots 2, parses 2", work())
    }

    @Test
    fun theSidePreviewDocksFrom840DpAndNotBelow() {
        val state = newState()
        windowWidth.value = 839.dp
        show(state)
        awaitSettled(839.dp, docked = false, state = state)
        state.openMarkdownPreview(toSide = true)
        compose.waitForIdle()
        assertEquals("below 840 dp it is a tab", TabKind.MarkdownPreview, state.activeTab!!.kind)
        state.closeTab(state.activeIndex)

        awaitSettled(840.dp, docked = true, state = state)
        state.openMarkdownPreview(toSide = true)
        compose.waitForIdle()
        assertEquals("at 840 dp the editor stays active", TabKind.File, state.activeTab!!.kind)
        assertEquals("and the preview docks beside it", state.activeTab!!.path, state.sidePreview)
        awaitInPreview("Alpha heading")
    }

    // ----- Source Control: restored files (finding: stale preview of a closed file) -------------------

    private class Restore(val state: WorkbenchState, val backend: FakeWorkspaceBackend, val worker: HeldWorker)

    private fun restoreFixture(onDiscard: (WorkbenchState, FakeWorkspaceBackend) -> Unit): Restore {
        val b = FakeWorkspaceBackend(initialFiles = SampleProject.files + mapOf("A.md" to "# Edited heading\n"))
        val repo = FakeScmRepo(b.root, listOf(ScmChange("A.md", ScmGroup.WORKING_TREE, "M", "Modified", false)))
        val state = WorkbenchState(b, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined, scmProvider = FakeScmProvider(repo))
            .also { it.start("A.md") }
        repo.onDiscard = { onDiscard(state, b) }
        val worker = HeldWorker()
        state.markdownWorker = worker
        show(state)
        state.openMarkdownPreview(toSide = false)
        compose.waitForIdle()
        // The source editor is closed: the preview reads the file from disk.
        for (i in state.tabs.indices.reversed()) if (state.tabs[i].kind == TabKind.File) state.closeTab(i)
        settle(worker)
        awaitInPreview("Edited heading")
        return Restore(state, b, worker)
    }

    @Test
    fun aGitRestoreRefreshesThePreviewOfAClosedFile() {
        val fixture = restoreFixture { _, backend -> backend.changeOnDisk("${backend.root}/A.md", "# Restored heading\n") }
        val state = fixture.state
        val b = fixture.backend
        val ran = fixture.worker.ran
        state.scm.discard(state.scm.unstaged.single { it.path == "A.md" })
        state.scm.confirm!!.buttons.single().second()
        settle(fixture.worker)
        assertTrue("the restore queued a re-read", fixture.worker.ran > ran)
        awaitInPreview("Restored heading")
        assertEquals("the discarded heading is gone from the same tab", 0, count("Edited heading"))
        assertEquals(TabKind.MarkdownPreview, state.activeTab!!.kind)
        assertEquals("# Restored heading\n", b.readFile("${b.root}/A.md"))
    }

    @Test
    fun aFailedDiscardKeepsThePreviewAndReportsTheError() {
        val fixture = restoreFixture { _, _ -> throw GitException.Failed("the file is locked") }
        val state = fixture.state
        val disk = state.diskRevision
        val ran = fixture.worker.ran
        state.scm.discard(state.scm.unstaged.single { it.path == "A.md" })
        state.scm.confirm!!.buttons.single().second()
        settle(fixture.worker)
        assertEquals("no re-read was queued", ran, fixture.worker.ran)
        assertTrue("the error is reported: ${state.message}", state.message!!.contains("the file is locked"))
        assertEquals("nothing was restored, so nothing is re-read", disk, state.diskRevision)
        assertEquals("the preview still shows the prior content", 1, count("Edited heading"))
    }

    // ----- Source Control: checkout (finding: a closed file's preview kept the old branch's content) -----

    @Test
    fun aCheckoutRefreshesThePreviewOfAClosedFileInTheSameTab() {
        val fixture = restoreFixture { _, _ -> }
        val state = fixture.state
        val b = fixture.backend
        val repo = state.scm.repo as FakeScmRepo
        val tab = state.activeTab!!
        val disk = state.diskRevision
        repo.onCheckout = { b.changeOnDisk("${b.root}/A.md", "# Other branch heading\n") }

        state.scm.checkout("feature/python")
        settle(fixture.worker)

        awaitInPreview("Other branch heading")
        assertEquals("the old branch's heading is gone", 0, count("Edited heading"))
        assertSame("the same visible preview tab", tab, state.activeTab)
        assertEquals(TabKind.MarkdownPreview, state.activeTab!!.kind)
        assertTrue("the checkout invalidated the disk-backed previews", state.diskRevision > disk)
    }

    @Test
    fun aRefusedCheckoutKeepsThePreviewAndReportsWhy() {
        val fixture = restoreFixture { _, _ -> }
        val state = fixture.state
        val repo = state.scm.repo as FakeScmRepo
        val disk = state.diskRevision
        val ran = fixture.worker.ran
        repo.onCheckout = { throw GitException.WouldOverwrite("Your local changes would be overwritten by checkout.") }

        state.scm.checkout("feature/python")
        settle(fixture.worker)
        assertEquals("no re-read was queued", ran, fixture.worker.ran)

        assertTrue("reported: ${state.message}", state.message!!.contains("would be overwritten"))
        assertEquals("a refused checkout re-reads nothing", disk, state.diskRevision)
        assertEquals("the preview still shows the same content", 1, count("Edited heading"))
        assertEquals("still on the same branch", "main", repo.head().branch)
    }

    // ----- scroll positions (finding: a preview tab resets the source scroll) ---------------------------

    private val longDoc = (0 until 200).joinToString("\n\n") { "## Section %03d\n\nParagraph %03d keeps the file long enough to scroll.".format(it, it) }

    private fun longDocState(wrap: Boolean): WorkbenchState {
        val b = FakeWorkspaceBackend(initialFiles = SampleProject.files + mapOf("W.md" to longDoc))
        return WorkbenchState(
            b,
            CoroutineScope(Dispatchers.Unconfined),
            Dispatchers.Unconfined,
            settingsStore = InMemorySettingsStore("""{ "editor.wordWrap": "${if (wrap) "on" else "off"}" }"""),
        ).also { it.start("W.md") }
    }

    private fun roundTripThroughAPreviewTab(wrap: Boolean) {
        val state = longDocState(wrap)
        windowWidth.value = 411.dp
        show(state)
        compose.waitForIdle()
        assertFalse("a phone-width window doesn't dock", state.sideBarDocked)
        val view = state.editor as CodeEditorView
        view.goToLine(300)
        compose.waitForIdle()
        // The caret stays at the top while the view is scrolled far away.
        state.activeModel!!.selection = Sel.caret(0)
        val top = view.topVisibleLine
        assertTrue("scrolled down (top line $top)", top in 200..300)

        // The Markdown title action falls back to a preview tab on this width.
        compose.onNodeWithContentDescription("Open Preview to the Side").performClick()
        compose.waitForIdle()
        assertEquals(TabKind.MarkdownPreview, state.activeTab!!.kind)
        state.selectTab(state.tabs.indexOfFirst { it.kind == TabKind.File })
        compose.waitForIdle()
        val back = state.editor as CodeEditorView
        assertNotSame("the editor view was rebuilt", view, back)
        assertEquals("the round trip keeps the top source line", top, back.topVisibleLine)
    }

    @Test
    fun aPreviewTabRoundTripKeepsTheSourceScroll() = roundTripThroughAPreviewTab(wrap = false)

    @Test
    fun aPreviewTabRoundTripKeepsTheSourceScrollWithWordWrap() = roundTripThroughAPreviewTab(wrap = true)

    private fun topSection(): String {
        val nodes = compose.onAllNodes(hasText("Section", substring = true) and hasAnyAncestor(hasTestTag(MARKDOWN_PREVIEW_TAG)))
            .fetchSemanticsNodes()
        return nodes.minByOrNull { it.boundsInRoot.top }!!.config[SemanticsProperties.Text].first().text
    }

    @Test
    fun rotatingAcrossTheDockBreakpointKeepsBothScrollPositions() {
        val state = longDocState(wrap = true)
        windowWidth.value = 900.dp
        show(state)
        awaitSettled(900.dp, docked = true, state = state)
        val view = state.editor as CodeEditorView
        view.goToLine(250)
        compose.waitForIdle()
        state.activeModel!!.selection = Sel.caret(0)
        val top = view.topVisibleLine

        state.openMarkdownPreview(toSide = true)
        compose.waitForIdle()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Section", substring = true) and hasAnyAncestor(hasTestTag(MARKDOWN_PREVIEW_TAG))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(MARKDOWN_PREVIEW_TAG).performScrollToIndex(60)
        compose.waitForIdle()
        val before = topSection()

        // Portrait: the docked preview leaves composition; the editor view stays.
        awaitSettled(500.dp, docked = false, state = state)
        assertSame(view, state.editor)
        assertEquals("narrow layout keeps the top source line", top, view.topVisibleLine)
        assertNotNull("the preview is still wanted", state.sidePreview)

        // Landscape again: both panes resume where they were.
        awaitSettled(900.dp, docked = true, state = state)
        compose.waitUntil(10_000) { runCatching { topSection() == before }.getOrDefault(false) }
        assertEquals("the editor resumes on the same top line", top, view.topVisibleLine)
    }

    // ----- wide tables (finding: zero text width) ---------------------------------------------------------

    @Test
    fun aWideTableScrollsSidewaysAndEveryCellIsReadable() {
        val cols = 24
        val md = wideTableMarkdown(cols)
        val b = FakeWorkspaceBackend(initialFiles = SampleProject.files + mapOf("T.md" to md))
        val state = WorkbenchState(b, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined).also { it.start("T.md") }
        show(state)
        compose.waitForIdle()
        state.openMarkdownPreview(toSide = true)
        compose.waitForIdle()
        awaitInPreview("Wide table")

        for (i in 0 until cols) {
            for (text in listOf("Col%02d".format(i), "value%02d".format(i), if (i == 0) "" else "x%02d".format(i))) {
                if (text.isEmpty()) continue
                val node = compose.onNode(inTable(text))
                node.performScrollTo()
                node.assertIsDisplayed()
                val layout = node.textLayout()
                assertFalse("$text isn't cut off", layout.didOverflowWidth)
                assertEquals("$text stays on one line", 1, layout.lineCount)
                assertTrue("$text has room to read (${node.getBoundsInRoot().width})", node.getBoundsInRoot().width >= 60.dp)
            }
        }
        // A long value wraps inside its column and is shown whole.
        val long = compose.onNode(inTable(WIDE_TABLE_LONG_CELL))
        long.performScrollTo()
        long.assertIsDisplayed()
        val layout = long.textLayout()
        assertTrue("it wraps (${layout.lineCount} lines)", layout.lineCount > 1)
        assertFalse(layout.didOverflowHeight)
        assertFalse(layout.didOverflowWidth)
        assertTrue("its column is capped", long.getBoundsInRoot().width <= 280.dp)
    }

    @Test
    fun aColumnIsNeverWiderThanTheDockedPane() {
        val b = FakeWorkspaceBackend(initialFiles = SampleProject.files + mapOf("T.md" to wideTableMarkdown()))
        val state = WorkbenchState(b, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined).also { it.start("T.md") }
        windowWidth.value = 840.dp
        show(state)
        awaitSettled(840.dp, docked = true, state = state)
        state.openMarkdownPreview(toSide = true)
        compose.waitForIdle()
        awaitInPreview("Wide table")

        // At 840 dp the pane is narrower than the 280 dp column cap: the long cell wraps to the pane instead.
        val table = compose.onNodeWithTag(MARKDOWN_TABLE_TAG).fetchSemanticsNode()
        val long = compose.onNode(inTable(WIDE_TABLE_LONG_CELL))
        val cell = long.fetchSemanticsNode()
        val pane = with(compose.density) { table.size.width.toDp() }
        assertTrue("the pane is narrower than the cap ($pane)", pane < 280.dp)
        assertTrue(
            "the cell's lines end inside the pane (${cell.positionInRoot.x} + ${cell.size.width} in $pane)",
            cell.positionInRoot.x + cell.size.width <= table.positionInRoot.x + table.size.width,
        )
        assertTrue("it still wraps", long.textLayout().lineCount > 1)
        assertFalse(long.textLayout().didOverflowHeight)
    }

    // ----- linked image badges (finding: the link was lost) ------------------------------------------------

    private class RecordingUriHandler : UriHandler {
        val opened = mutableListOf<String>()
        override fun openUri(uri: String) {
            opened += uri
        }
    }

    @Test
    fun aLinkedImageBadgeOpensItsWebLinkAndANonWebOneStaysInert() {
        val md = "[![Build status](badge.svg)](https://example.com/ci)\n\n[![Local docs](docs.svg)](./other.md)\n\n" +
            "[![Script](x.svg)](javascript:alert(1))\n\n![Plain](plain.png)\n"
        val b = FakeWorkspaceBackend(initialFiles = SampleProject.files + mapOf("B.md" to md))
        val state = WorkbenchState(b, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined).also { it.start("B.md") }
        val uri = RecordingUriHandler()
        show(state, uri)
        compose.waitForIdle()
        state.openMarkdownPreview(toSide = true)
        compose.waitForIdle()
        awaitInPreview("🖼 Build status")

        compose.onNode(inPreview("🖼 Build status")).performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(listOf("https://example.com/ci"), uri.opened)

        for (inert in listOf("🖼 Local docs", "🖼 Script", "🖼 Plain")) {
            compose.onNode(inPreview(inert)).performTouchInput { click() }
            compose.waitForIdle()
        }
        assertEquals("relative, javascript: and unlinked placeholders open nothing", 1, uri.opened.size)
    }
}
