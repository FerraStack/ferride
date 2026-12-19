package dev.ferride.ui

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import dev.ferride.workbench.CompletionPopupState
import dev.ferride.workbench.HoverPopupState
import dev.ferride.workbench.PanelTab
import dev.ferride.workbench.Diagnostic
import dev.ferride.workbench.ContextMenuRequest
import dev.ferride.workbench.ContextMenuItem
import dev.ferride.theme.WorkbenchColors
import dev.ferride.theme.LocalWorkbenchColors
import dev.ferride.theme.LightModern
import dev.ferride.theme.DarkModern
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dev.ferride.core.ScmGroup
import dev.ferride.editor.CodeEditorView
import dev.ferride.editor.Sel
import dev.ferride.scm.FakeScmProvider
import dev.ferride.scm.FakeScmRepo
import dev.ferride.workbench.FakeWorkspaceBackend
import dev.ferride.workbench.InMemorySettingsStore
import dev.ferride.workbench.SideView
import dev.ferride.workbench.WorkbenchState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineDispatcher
import kotlin.coroutines.CoroutineContext
import dev.ferride.workbench.PaletteMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

internal fun hasRole(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

/**
 * True when the layout cut the text short: it ran out of lines or a line ends in an ellipsis.
 *
 * Not `hasVisualOverflow`: that compares the node's size with the width the paragraph was laid out at, which is the
 * parent's maximum width. A one-line label narrower than its parent therefore always reported an "overflow" (measured:
 * "Searching…" is 171 px wide in an 852 px constraint, no line cut, no ellipsis), so it could not tell a whole label
 * from a clipped one. What is checked here is what the reader loses: lines, characters, and (below) pixels.
 */
internal fun TextLayoutResult.isCutShort(): Boolean =
    multiParagraph.didExceedMaxLines || (0 until lineCount).any { isLineEllipsized(it) }

/**
 * Check rendered line geometry against unclipped text bounds, not just whether a bit of the node is visible: no
 * line is cut by the text box on any side, no line is ellipsized or dropped (unless [allowEllipsis]), the text box is
 * not shorter than the paragraph, and the box lies inside the window.
 */
internal fun SemanticsNodeInteraction.assertWholeText(allowEllipsis: Boolean = false): Rect {
    assertIsDisplayed()
    val node = fetchSemanticsNode()
    val layouts = mutableListOf<TextLayoutResult>()
    performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
    val result = layouts.single()
    val label = result.layoutInput.text
    val measured = "size=${result.size} paragraph=${result.multiParagraph.width}x${result.multiParagraph.height} " +
        "lines=${result.lineCount} exceededMaxLines=${result.multiParagraph.didExceedMaxLines} " +
        "overflowH=${result.didOverflowHeight} node=${node.size} constraints=${result.layoutInput.constraints} " +
        "fontScale=${result.layoutInput.density.fontScale}"
    assertTrue("text is cut short (ellipsis or dropped lines): $label [$measured]", allowEllipsis || !result.isCutShort())
    // A deliberate ellipsis drops lines on purpose, so the paragraph is taller than its box there; otherwise it must fit.
    if (!allowEllipsis) assertFalse("text box is shorter than its lines: $label [$measured]", result.didOverflowHeight)
    val position = node.positionInRoot
    // boundsInRoot is the node's box clipped by its ancestors (a scroll edge, a fixed-size parent), so a line that
    // reaches past it is really cut on screen; positionInRoot and size are the unclipped box.
    val clip = node.boundsInRoot
    val where = "$measured position=$position clip=$clip"
    for (line in 0 until result.lineCount) {
        assertTrue("$label left is clipped [$where]", position.x + result.getLineLeft(line) >= clip.left - 1)
        assertTrue("$label right is clipped [$where]", position.x + result.getLineRight(line) <= clip.right + 1)
        assertTrue("$label top is clipped [$where]", position.y + result.getLineTop(line) >= clip.top - 1)
        assertTrue("$label bottom is clipped [$where]", position.y + result.getLineBottom(line) <= clip.bottom + 1)
    }
    val window = generateSequence(node) { it.parent }.last().boundsInRoot
    assertTrue("$label $clip is cut by the window $window", clip.left >= window.left - 1 && clip.right <= window.right + 1 &&
        clip.top >= window.top - 1 && clip.bottom <= window.bottom + 1)
    return clip
}

/**
 * A dispatcher the test holds and releases: work runs inline until [hold], is queued while held and runs on
 * [release]. No thread, pool or wall-clock wait is involved, so a "pending" state lasts as long as the test wants.
 */
internal class GatedDispatcher : CoroutineDispatcher() {
    private val held = ArrayDeque<Runnable>()
    private var open = true

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        if (open) block.run() else held.addLast(block)
    }

    fun hold() { open = false }

    fun release() {
        open = true
        while (held.isNotEmpty()) held.removeFirst().run()
    }
}

internal fun contrastRatio(a: Color, b: Color): Float {
    val hi = maxOf(a.luminance(), b.luminance())
    val lo = minOf(a.luminance(), b.luminance())
    return (hi + 0.05f) / (lo + 0.05f)
}

/** True when the text node's single line is cut off with an ellipsis (it did not fit). */
internal fun SemanticsNodeInteraction.isEllipsized(): Boolean {
    val layouts = mutableListOf<TextLayoutResult>()
    performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
    return layouts.single().isCutShort()
}

private const val NARROW = "w320dp-h720dp-port-xhdpi"
private const val DIALOG_PHONE = "w280dp-h720dp-port-xhdpi"
private const val LANDSCAPE = "w640dp-h360dp-land-xhdpi"

/** Light/dark workbench evidence. The emulator job covers the real keyboard and Android system bars. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)
class UiAuditScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun show(
        dark: Boolean,
        backend: FakeWorkspaceBackend = FakeWorkspaceBackend(),
        openFirst: String? = "src/main.rs",
        fontScale: Float = 1f,
        settings: String? = null,
        repo: FakeScmRepo? = null,
        extraThemes: List<WorkbenchColors> = emptyList(),
        keyboard: Boolean = false,
        io: CoroutineDispatcher = Dispatchers.Unconfined,
        setup: (WorkbenchState) -> Unit = {},
    ): WorkbenchState {
        if (fontScale != 1f) {
            // The real configuration, not a Density provided inside the content: a dialog or popup is its own window and
            // takes its density from the activity's resources, so a provided Density never reached it (their text
            // measured at fontScale 1.0 while the test said 2.0).
            val resources = compose.activity.resources
            val configuration = Configuration(resources.configuration).apply { this.fontScale = fontScale }
            @Suppress("DEPRECATION")
            resources.updateConfiguration(configuration, resources.displayMetrics)
            assertEquals("the activity runs at the font scale under test", fontScale, compose.activity.resources.configuration.fontScale, 0f)
        }
        val state = WorkbenchState(
            backend,
            CoroutineScope(Dispatchers.Unconfined),
            io,
            settingsStore = InMemorySettingsStore(settings),
            scmProvider = FakeScmProvider(repo),
            extraThemes = extraThemes,
        )
        state.systemDark = dark
        state.start(openFirst)
        setup(state)
        compose.setContent {
            assertEquals("the content runs at the font scale under test", fontScale, LocalDensity.current.fontScale, 0f)
            if (keyboard) {
                // Robolectric has no IME: the workbench gets the shorter area a shown keyboard leaves it.
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f)) { FerrideWorkbench(state, imeVisible = true, hardwareKeyboard = false) }
                    FakeKeyboard(dark)
                }
            } else {
                FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false)
            }
        }
        compose.waitForIdle()
        return state
    }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun extensionTemplatesOpenInAnInertPreview() {
        val pack = dev.ferride.extensions.Vsix.read(dev.ferride.extensions.sampleVsix()).pack
        val state = WorkbenchState(FakeWorkspaceBackend(), CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)
        compose.setContent { SnippetBrowser(pack, state.extensions, true) {} }
        compose.onNodeWithText("starter", useUnmergedTree = false).performClick()
        text("Snippet template").assertExists()
        capture("extension_template_phone", dark = true, wholeScreen = true)
    }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun offlineCreditsCanBeOpenedFromHelp() {
        show(dark = true) { it.commands.execute(dev.ferride.workbench.CommandIds.CREDITS) }
        text("Rust components and sources").assertExists()
        capture("credits_phone", dark = true, wholeScreen = true)
        text("App, icons and contributors").performClick()
        compose.waitForIdle()
        capture("credits_acknowledgments_phone", dark = true, wholeScreen = true)
    }

    private fun capture(name: String, dark: Boolean, wholeScreen: Boolean = false) {
        val path = "build/outputs/roborazzi/${name}_${if (dark) "dark" else "light"}.png"
        if (wholeScreen) captureScreenRoboImage(path) else compose.onRoot().captureRoboImage(path)
    }

    private fun text(label: String) = compose.onNodeWithText(label, useUnmergedTree = true)

    /** The phone's status items are the status panel's tiles: the panel is opened from the bottom row. */
    private fun openStatusPanel() {
        compose.onNodeWithTag(PHONE_STATUS_BUTTON_TAG).performClick()
        compose.waitForIdle()
        compose.waitForSheetAtRest()
    }

    private fun statusLongBranch(dark: Boolean) {
        val branch = "feature/a-very-long-branch-name-for-the-status-bar"
        show(dark, backend = FakeWorkspaceBackend(branch = branch), fontScale = 1.5f)
        openStatusPanel()
        // The tile wraps the branch name at a larger font: whole, not cut short with an ellipsis.
        // The file tiles sit below the project tiles: scroll each one into view before reading it.
        text(branch).performScrollTo().assertWholeText()
        text("Ln 1, Col 1").performScrollTo().assertWholeText()
        text("Rust").performScrollTo().assertWholeText()
        compose.onNodeWithContentDescription("Notifications, Output").assertIsDisplayed()
        capture("ui_status_long_branch_font150", dark, wholeScreen = true)
    }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun statusLongBranchDark() = statusLongBranch(dark = true)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun statusLongBranchLight() = statusLongBranch(dark = false)

    /**
     * Several cursors with a larger font: the caret is the tile's title and the cursor count its subtitle, both whole.
     */
    private fun statusSeveralCursors(dark: Boolean) {
        val state = show(dark, fontScale = 1.5f)
        compose.runOnIdle { (state.editor as CodeEditorView).insertCursor(above = false) }
        compose.waitForIdle()
        openStatusPanel()
        text("Ln 2, Col 1").performScrollTo().assertWholeText()
        text("2 cursors").performScrollTo().assertWholeText()
        text("Rust").performScrollTo().assertWholeText()
        compose.onNodeWithContentDescription("Notifications, Output").assertIsDisplayed()
        capture("ui_status_multi_cursor_font150", dark, wholeScreen = true)
    }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun statusSeveralCursorsDark() = statusSeveralCursors(dark = true)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun statusSeveralCursorsLight() = statusSeveralCursors(dark = false)

    private fun assertWrapped(vararg labels: String) {
        val bounds = labels.map { text(it).assertWholeText() }
        assertTrue("actions must occupy multiple rows: $bounds", bounds.maxOf { it.center.y } - bounds.minOf { it.center.y } > 10)
        labels.forEach { compose.onNode(hasText(it) and hasClickAction()).assertIsEnabled() }
    }

    private fun closeDialog(dark: Boolean) {
        val writes = mutableListOf<String>()
        val state = show(dark, backend = FakeWorkspaceBackend(onWrite = { writes.add(it) }), fontScale = 2f)
        val tab = state.activeTab!!
        val original = tab.model!!.text()
        compose.runOnIdle {
            val model = tab.model
            model.selection = Sel.caret(0)
            model.insert("// unsaved edit\n", true)
            state.onEditorChanged(tab, contentChanged = true)
            state.requestCloseTab(state.activeIndex)
        }
        assertWrapped("Don't Save", "Cancel", "Save")
        capture("ui_close_dialog_wrapped", dark, wholeScreen = true)
        compose.onNode(hasText("Cancel") and hasClickAction()).performClick()
        compose.runOnIdle {
            assertNull(state.closeRequest)
            assertTrue(tab.dirty)
            assertEquals(tab, state.activeTab)
            assertTrue(writes.isEmpty())
            state.requestCloseTab(state.activeIndex)
        }
        compose.onNode(hasText("Don't Save") and hasClickAction()).performClick()
        compose.runOnIdle {
            assertTrue(state.tabs.isEmpty())
            assertTrue(writes.isEmpty())
            state.openFile(tab.path, preview = false)
            val reopened = state.activeTab!!
            assertEquals(original, reopened.model!!.text())
            reopened.model.selection = Sel.caret(0)
            reopened.model.insert("// save this edit\n", true)
            state.onEditorChanged(reopened, contentChanged = true)
            state.requestCloseTab(state.activeIndex)
        }
        compose.onNode(hasText("Save") and hasClickAction()).performClick()
        compose.runOnIdle {
            assertTrue(state.tabs.isEmpty())
            assertEquals(listOf(tab.path), writes)
        }
    }

    @Test @Config(qualifiers = DIALOG_PHONE)
    fun closeDialogLargeFontDark() = closeDialog(dark = true)

    @Test @Config(qualifiers = DIALOG_PHONE)
    fun closeDialogLargeFontLight() = closeDialog(dark = false)

    private fun scmConfirm(dark: Boolean) {
        val backend = FakeWorkspaceBackend()
        val repo = FakeScmRepo(backend.root, changes = FakeScmRepo.SAMPLE_CHANGES.filter { it.group == ScmGroup.WORKING_TREE })
        val state = show(
            dark, backend = backend, fontScale = 2f, repo = repo,
            settings = """{"git.user.name":"Example","git.user.email":"example@example.invalid"}""",
        ) {
            it.showView(SideView.SourceControl)
            it.scm.commitMessage = "Stage sample changes"
            it.scm.commit()
        }
        val before = repo.commits.size
        text("There are no staged changes to commit.").assertWholeText()
        assertWrapped("Cancel", "Yes", "Always")
        capture("ui_scm_confirm_wrapped", dark, wholeScreen = true)
        compose.onNode(hasText("Cancel") and hasClickAction()).performClick()
        compose.runOnIdle {
            assertNull(state.scm.confirm)
            assertEquals(before, repo.commits.size)
            assertFalse(state.settings.gitEnableSmartCommit)
            state.scm.commit()
        }
        compose.onNode(hasText("Yes") and hasClickAction()).performClick()
        compose.runOnIdle {
            assertEquals(before + 1, repo.commits.size)
            assertFalse(state.settings.gitEnableSmartCommit)
            repo.changes.addAll(FakeScmRepo.SAMPLE_CHANGES.filter { it.group == ScmGroup.WORKING_TREE })
            state.scm.refresh()
            state.scm.commitMessage = "Stage all again"
            state.scm.commit()
        }
        compose.onNode(hasText("Always") and hasClickAction()).performClick()
        compose.runOnIdle {
            assertEquals(before + 2, repo.commits.size)
            assertTrue(state.settings.gitEnableSmartCommit)
        }
    }

    @Test @Config(qualifiers = DIALOG_PHONE)
    fun scmConfirmDark() = scmConfirm(dark = true)

    @Test @Config(qualifiers = DIALOG_PHONE)
    fun scmConfirmLight() = scmConfirm(dark = false)

    private fun emptyLandscape(dark: Boolean) {
        val state = show(dark, openFirst = null)
        // The empty editor keeps its original tagline; unifying it with the Welcome page is out of scope.
        text("A code editor for your phone").assertWholeText()
        text("Go to File…").assertWholeText()
        capture("ui_empty_landscape", dark)
        val clone = "Clone Git Repository…"
        val settings = "Open Settings"
        compose.onNode(hasText(settings) and hasRole(Role.Button)).performScrollTo()
        text(clone).assertWholeText()
        text(settings).assertWholeText()
        capture("ui_empty_landscape_scrolled", dark)
        compose.onNode(hasText(settings) and hasRole(Role.Button)).performClick()
        compose.runOnIdle { assertEquals("Settings", state.activeTab!!.name) }
    }

    @Test @Config(qualifiers = LANDSCAPE)
    fun emptyEditorLandscapeDark() = emptyLandscape(dark = true)

    @Test @Config(qualifiers = LANDSCAPE)
    fun emptyEditorLandscapeLight() = emptyLandscape(dark = false)

    // ----- Search: a rejected regex after a successful query, and a query still running ----------

    private val searchSummaryNode = SemanticsMatcher("is a search summary") { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.any { Regex("""\d+ results? in \d+ files?""").containsMatchIn(it.text) } == true
    }

    private fun searchRejected(dark: Boolean) {
        val backend = FakeWorkspaceBackend(onSearch = { q, _ -> require(q != "[") { "Invalid regular expression: unclosed bracket" } })
        val state = show(dark, backend = backend) {
            it.showView(SideView.Search)
            it.searchQuery = "fn"
            it.runSearch()
        }
        compose.onNode(searchSummaryNode).assertIsDisplayed()
        compose.runOnIdle {
            state.searchRegex = true
            state.searchQuery = "["
            state.runSearch()
        }
        compose.waitForIdle()
        text("Invalid regular expression: unclosed bracket").assertWholeText()
        compose.onAllNodes(searchSummaryNode).assertCountEquals(0)
        compose.onAllNodes(hasText("fn", substring = true) and hasClickAction()).assertCountEquals(0)
        capture("ui_search_regex_error", dark)
    }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun searchRejectedRegexLight() = searchRejected(dark = false)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun searchRejectedRegexDark() = searchRejected(dark = true)

    private fun searchPending(dark: Boolean) {
        // The "slow" query runs on a dispatcher the test holds: it is pending until released, however slow the runner is.
        val gate = GatedDispatcher()
        val state = show(dark, io = gate) { it.showView(SideView.Search) }
        try {
            compose.runOnIdle {
                state.searchQuery = "fn"
                state.runSearch()
            }
            compose.waitForIdle()
            assertFalse(state.searching)
            compose.onNode(searchSummaryNode).assertIsDisplayed()
            compose.onAllNodes(hasText("fn", substring = true) and hasClickAction()).onFirst().assertIsDisplayed()

            compose.runOnIdle {
                gate.hold()
                state.searchQuery = "slow"
                state.runSearch()
            }
            compose.waitForIdle()
            assertTrue("the search is still running", state.searching)
            text("Searching…").assertWholeText()
            compose.onAllNodes(searchSummaryNode).assertCountEquals(0)
            compose.onAllNodes(hasText("fn", substring = true) and hasClickAction()).assertCountEquals(0)
            capture("ui_search_pending", dark)
        } finally {
            compose.runOnUiThread { gate.release() }
        }
        compose.waitForIdle()
        assertFalse("releasing the gate lets the search finish", state.searching)
        text("Searching…").assertDoesNotExist()
    }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun searchPendingLight() = searchPending(dark = false)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun searchPendingDark() = searchPending(dark = true)

    private fun explorerBadges(dark: Boolean) {
        show(dark) {
            it.openFile("${it.backend.root}/web/app.ts", preview = true)
            it.toggleDir("${it.backend.root}/web")
            it.showView(SideView.Explorer)
        }
        compose.onNode(hasText("app.ts") and hasRole(Role.Button)).assertIsDisplayed()
        capture("ui_explorer_badges", dark)
    }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun explorerBadgesLight() = explorerBadges(dark = false)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun explorerBadgesDark() = explorerBadges(dark = true)

    private fun explorerMenu(dark: Boolean, viewport: String) {
        show(dark) { it.showView(SideView.Explorer) }
        compose.onNode(hasText("web") and hasRole(Role.Button)).performTouchInput { longClick() }
        val menu = compose.onNodeWithTag("context-menu").fetchSemanticsNode().boundsInRoot
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val margin = compose.activity.resources.displayMetrics.density * 8
        assertTrue("menu must fit with a safe margin: $menu inside $root", menu.left >= root.left + margin &&
            menu.top >= root.top + margin && menu.right <= root.right - margin && menu.bottom <= root.bottom - margin)
        for (label in listOf("New File…", "New Folder…", "Copy Path", "Copy Relative Path", "Rename…", "Delete")) {
            // The label inside the menu row: "Delete" is also the row's keybinding, so a bare text lookup finds two nodes.
            val bounds = compose.onNode(hasText(label) and hasTestTag(MENU_LABEL_TAG), useUnmergedTree = true).assertWholeText()
            assertTrue("$label falls outside the menu", bounds.left >= menu.left && bounds.right <= menu.right &&
                bounds.top >= menu.top && bounds.bottom <= menu.bottom)
        }
        capture("ui_explorer_menu_$viewport", dark)
    }

    @Test @Config(qualifiers = NARROW)
    fun explorerMenuNarrowLight() = explorerMenu(false, "320dp")

    @Test @Config(qualifiers = NARROW)
    fun explorerMenuNarrowDark() = explorerMenu(true, "320dp")

    @Test @Config(qualifiers = "w480dp-h720dp-port-xhdpi")
    fun explorerMenuMiddleLight() = explorerMenu(false, "480dp")

    @Test @Config(qualifiers = "w480dp-h720dp-port-xhdpi")
    fun explorerMenuMiddleDark() = explorerMenu(true, "480dp")

    @Test @Config(qualifiers = LANDSCAPE)
    fun explorerMenuLandscapeLight() = explorerMenu(false, "landscape")

    @Test @Config(qualifiers = LANDSCAPE)
    fun explorerMenuLandscapeDark() = explorerMenu(true, "landscape")

    private fun tabs(dark: Boolean) {
        val longName = "a-very-long-editor-tab-filename-that-needs-to-ellipsize.rs"
        val backend = FakeWorkspaceBackend(initialFiles = linkedMapOf(
            longName to "fn sample() {}", "src/main.rs" to "fn main() {}", "lib.rs" to "pub fn sample() {}",
        ))
        val state = show(dark, backend = backend) {
            it.openFile("${backend.root}/lib.rs", preview = false)
            it.openFile("${backend.root}/$longName", preview = false)
            it.selectTab(0)
        }
        val shortTab = hasText("main.rs") and hasRole(Role.Tab)
        val short = compose.onNode(shortTab)
        val neighbor = compose.onNode(hasText("lib.rs") and hasRole(Role.Tab))
        short.assertIsSelected()
        neighbor.assertIsDisplayed()
        val shortBounds = short.fetchSemanticsNode().boundsInRoot
        val maxPx = compose.activity.resources.displayMetrics.density * 240
        assertTrue("short tab should measure to its label and close button", shortBounds.width < maxPx * 0.75)
        assertTrue(neighbor.fetchSemanticsNode().boundsInRoot.left >= shortBounds.right)
        capture("ui_tabs_short_selected", dark)
        compose.runOnIdle { state.selectTab(2) }
        val longTab = hasText(longName) and hasRole(Role.Tab)
        val long = compose.onNode(longTab)
        long.assertIsSelected()
        val longBounds = long.fetchSemanticsNode().boundsInRoot
        assertEquals(maxPx, longBounds.width, 1f)
        compose.onNode(hasText(longName) and hasAnyAncestor(hasRole(Role.Tab)), useUnmergedTree = true)
            .assertWholeText(allowEllipsis = true)
        val close = compose.onNode(hasContentDescription("Close") and hasRole(Role.Button) and hasAnyAncestor(longTab))
        close.assertIsDisplayed()
        val closeBounds = close.fetchSemanticsNode().boundsInRoot
        assertTrue(closeBounds.left > longBounds.left && closeBounds.right <= longBounds.right)
        assertEquals(compose.activity.resources.displayMetrics.density * 32, closeBounds.width, 1f)
        capture("ui_tabs_long_selected", dark)
        close.performClick()
        compose.runOnIdle { assertEquals(listOf("main.rs", "lib.rs"), state.tabs.map { it.name }) }
    }

    @Test @Config(qualifiers = NARROW)
    fun tabsLight() = tabs(dark = false)

    @Test @Config(qualifiers = NARROW)
    fun tabsDark() = tabs(dark = true)

    private fun symbolsPopup(dark: Boolean) {
        val state = show(dark, keyboard = true)
        val original = state.activeModel!!.text()
        val key = compose.onNode(hasContentDescription("(") and hasRole(Role.Button))
        key.performTouchInput { longClick() }
        val popup = compose.onNode(isPopup()).fetchSemanticsNode()
        val popupOrigin = popup.positionOnScreen
        val keyOrigin = key.fetchSemanticsNode().positionOnScreen
        assertTrue("alternates must sit above the key", popupOrigin.y + popup.size.height <= keyOrigin.y)
        val density = compose.activity.resources.displayMetrics.density
        val keyboardTop = compose.activity.resources.displayMetrics.heightPixels - 260 * density
        assertTrue("the key row sits above the shown keyboard", keyOrigin.y + key.fetchSemanticsNode().size.height <= keyboardTop + 1)
        assertTrue("alternates must not cover the keyboard", popupOrigin.y + popup.size.height <= keyboardTop)
        val viewport = compose.activity.resources.displayMetrics.widthPixels
        assertTrue("alternates must not leave the viewport", popupOrigin.x >= 0f && popupOrigin.x + popup.size.width <= viewport)
        val alternate = compose.onNode(hasText("()") and hasAnyAncestor(isPopup()), useUnmergedTree = true)
        alternate.assertWholeText()
        capture("ui_symbols_alternates", dark, wholeScreen = true)
        compose.onNode(hasText("()") and hasRole(Role.Button)).performClick()
        compose.onNode(isPopup()).assertDoesNotExist()
        compose.runOnIdle { assertEquals("()$original", state.activeModel!!.text()) }
    }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun symbolsPopupLight() = symbolsPopup(dark = false)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun symbolsPopupDark() = symbolsPopup(dark = true)

    /** The dropdown grows with its label: the text must be whole, inside the box, at any width and font scale. */
    private fun assertDropdownHolds(label: String) {
        // The settings list scrolls: at a large font the control can sit under the list's bottom edge (measured: the text
        // box was 93 px tall and cut at the edge 58 px down), so bring it into view first, as a reader would.
        compose.onNode(hasText(label) and hasRole(Role.DropdownList)).performScrollTo()
        val textBounds = text(label).assertWholeText()
        val box = compose.onNode(hasText(label) and hasRole(Role.DropdownList)).fetchSemanticsNode().boundsInRoot
        assertTrue(
            "$label $textBounds must sit inside its dropdown $box",
            textBounds.top >= box.top && textBounds.bottom <= box.bottom && textBounds.left >= box.left && textBounds.right <= box.right,
        )
    }

    private fun settingsTheme(dark: Boolean, fontScale: Float = 1f, tag: String = "") {
        val state = show(dark, fontScale = fontScale) { it.openSettings() }
        compose.onNodeWithContentDescription("Search settings").performTextReplacement("Color Theme")
        val system = "Automatic (System)"
        val explicit = if (dark) "Ferride Light Modern" else "Ferride Dark Modern"
        assertDropdownHolds(system)
        capture("ui_settings_automatic$tag", dark)
        compose.runOnIdle { state.updateSettings { it.copy(autoDetectColorScheme = false) } }
        val unset = "System Default (No Override)"
        assertDropdownHolds(unset)
        capture("ui_settings_no_override$tag", dark)
        compose.onNode(hasText(unset) and hasRole(Role.DropdownList)).performClick()
        compose.onNode(hasText(explicit) and hasClickAction()).performClick()
        assertDropdownHolds(explicit)
        capture("ui_settings_explicit$tag", dark = !dark)
        compose.runOnIdle {
            assertFalse(state.settings.autoDetectColorScheme)
            assertEquals(explicit, state.colors.name)
        }
    }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun automaticThemeOnLightSystem() = settingsTheme(dark = false)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun automaticThemeOnDarkSystem() = settingsTheme(dark = true)

    // ----- narrow width and large font: the same dropdown labels ------------------------------

    @Test @Config(qualifiers = NARROW)
    fun automaticThemeLargeFontNarrowLight() = settingsTheme(dark = false, fontScale = 2f, tag = "_320dp_font200")

    @Test @Config(qualifiers = NARROW)
    fun automaticThemeLargeFontNarrowDark() = settingsTheme(dark = true, fontScale = 2f, tag = "_320dp_font200")

    // ----- UI-001: a number typed digit by digit, phone and tablet ----------------------------

    private fun settingsNumbers(dark: Boolean, viewport: String) {
        val state = show(dark) { it.openSettings() }
        val font = compose.onNodeWithContentDescription("Font Size")
        font.performTextReplacement("1")
        font.assertTextEquals("1")
        assertEquals("a half-typed size is not applied", 14, state.settings.fontSize)
        font.performTextInput("8")
        font.assertTextEquals("18")
        val tab = compose.onNodeWithContentDescription("Tab Size")
        tab.performTextReplacement("2")
        tab.assertTextEquals("2")
        compose.runOnIdle {
            assertEquals(18, state.settings.fontSize)
            assertEquals(2, state.settings.tabSize)
        }
        capture("ui_settings_numbers_$viewport", dark)
    }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun settingsNumbersPhoneLight() = settingsNumbers(false, "phone")

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun settingsNumbersPhoneDark() = settingsNumbers(true, "phone")

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun settingsNumbersTabletLight() = settingsNumbers(false, "tablet")

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun settingsNumbersTabletDark() = settingsNumbers(true, "tablet")

    // ----- Find on a narrow window, default and large font, with the keyboard shown -------------

    private fun findNarrow(dark: Boolean, fontScale: Float, tag: String) {
        val state = show(dark, fontScale = fontScale, keyboard = true)
        compose.runOnIdle { state.openFind(replace = true) }
        compose.waitForIdle()
        val density = compose.activity.resources.displayMetrics.density
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        fun reachable(label: String, node: SemanticsNodeInteraction) {
            node.assertIsDisplayed()
            val b = node.fetchSemanticsNode().boundsInRoot
            assertTrue("$label $b must stay inside the window $root", b.left >= root.left && b.right <= root.right)
        }

        val find = compose.onNodeWithContentDescription("Find")
        find.performTextInput("counts")
        compose.waitForIdle()
        find.assertTextEquals("counts")
        val field = find.fetchSemanticsNode().boundsInRoot
        assertTrue("the query field keeps room to type: ${field.width / density} dp", field.width >= 120 * density)
        reachable("Find field", find)
        val replace = compose.onNodeWithContentDescription("Replace")
        replace.performTextInput("x")
        replace.assertTextEquals("x")
        assertTrue("the replace field keeps room to type", replace.fetchSemanticsNode().boundsInRoot.width >= 120 * density)

        for (label in listOf("Toggle Replace", "Previous Match", "Next Match", "Close Find")) {
            reachable(label, compose.onNodeWithContentDescription(label))
        }
        for (glyph in listOf("Aa", "ab", ".*", "Replace", "All")) {
            reachable(glyph, compose.onNode(hasText(glyph) and hasClickAction()))
        }
        // The lettering of the option toggles is whole, not cut by its chip, even at a 200 % font.
        for (glyph in listOf("Aa", "ab", ".*")) text(glyph).assertWholeText()
        capture("ui_find_narrow$tag", dark)

        compose.onNodeWithContentDescription("Next Match").performClick()
        compose.runOnIdle { assertTrue("Next Match reaches a match", state.find.current >= 0) }
        // Find ignores case, so the current match can be "Counts" in the doc comment: assert on Find's own matches and on
        // the exact range that was replaced, not on a case-sensitive substring count.
        lateinit var textBefore: String
        lateinit var currentRange: IntRange
        compose.runOnIdle {
            textBefore = state.activeModel!!.text()
            currentRange = state.findMatchesInActive()[state.find.current]
        }
        val matchesBefore = compose.runOnIdle { state.findMatchesInActive().size }
        compose.onNode(hasText("Replace") and hasClickAction()).performClick()
        compose.runOnIdle {
            assertEquals(
                "Replace edits exactly the current match",
                textBefore.replaceRange(currentRange.first, currentRange.last + 1, "x"),
                state.activeModel!!.text(),
            )
            assertEquals("one match fewer", matchesBefore - 1, state.findMatchesInActive().size)
        }
        val tabsBefore = state.tabs.size
        compose.onNodeWithContentDescription("Close Find").performClick()
        compose.runOnIdle {
            assertFalse(state.find.visible)
            assertEquals("closing Find leaves the editor tab open", tabsBefore, state.tabs.size)
        }
    }

    @Test @Config(qualifiers = DIALOG_PHONE)
    fun findNarrowLight() = findNarrow(false, 1f, "_280dp")

    @Test @Config(qualifiers = DIALOG_PHONE)
    fun findNarrowDark() = findNarrow(true, 1f, "_280dp")

    @Test @Config(qualifiers = DIALOG_PHONE)
    fun findNarrowLargeFontLight() = findNarrow(false, 2f, "_280dp_font200")

    @Test @Config(qualifiers = DIALOG_PHONE)
    fun findNarrowLargeFontDark() = findNarrow(true, 2f, "_280dp_font200")

    // ----- UI-026: a tall menu inside a known safe inset scrolls and keeps its last action usable --

    private fun menuInsideSafeInset(dark: Boolean) {
        val picked = mutableListOf<String>()
        val items = (1..14).map { i -> ContextMenuItem("Action $i") { picked += "Action $i" } }
        val colors = if (dark) DarkModern else LightModern
        val topInset = 24.dp
        val bottomInset = 48.dp
        val request = ContextMenuRequest(300f, 40f, items)
        compose.setContent {
            CompositionLocalProvider(LocalWorkbenchColors provides colors) {
                Box(Modifier.fillMaxSize().background(colors.editorBackground)) {
                    ContextMenuOverlay(
                        request,
                        onDismiss = {},
                        safe = WindowInsets(top = topInset, bottom = bottomInset),
                    )
                }
            }
        }
        compose.waitForIdle()
        val density = compose.activity.resources.displayMetrics.density
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val margin = 8 * density
        val menu = compose.onNodeWithTag("context-menu").fetchSemanticsNode().boundsInRoot
        val safeTop = root.top + topInset.value * density + margin
        val safeBottom = root.bottom - bottomInset.value * density - margin
        assertTrue("menu $menu must start below the top inset ($safeTop)", menu.top >= safeTop - 1)
        assertTrue("menu $menu must end above the bottom inset ($safeBottom)", menu.bottom <= safeBottom + 1)
        assertTrue("the fixture must be taller than the safe area, so the menu scrolls", 14 * 36 * density > safeBottom - safeTop)
        capture("ui_menu_safe_inset_top", dark)

        val last = compose.onNode(hasText("Action 14") and hasRole(Role.Button))
        last.performScrollTo()
        val bounds = text("Action 14").assertWholeText()
        val after = compose.onNodeWithTag("context-menu").fetchSemanticsNode().boundsInRoot
        assertTrue("the last action is inside the menu and the safe area", bounds.bottom <= after.bottom && bounds.bottom <= safeBottom + 1)
        capture("ui_menu_safe_inset_scrolled", dark)
        last.performClick()
        compose.runOnIdle { assertEquals(listOf("Action 14"), picked) }

        // The keyboard cursor: each step, wrapping included, leaves the highlighted row whole inside the visible menu.
        fun assertHighlightedRowVisible(label: String, direction: String) {
            compose.waitForIdle()
            val row = compose.onNode(hasText(label) and hasRole(Role.Button))
            row.assertIsSelected()
            val viewport = compose.onNodeWithTag("context-menu").fetchSemanticsNode().boundsInRoot
            val rowBounds = row.fetchSemanticsNode().boundsInRoot
            val labelBounds = text(label).assertWholeText()
            assertTrue("$direction: $label row $rowBounds must be whole inside the menu $viewport",
                rowBounds.top >= viewport.top - 1 && rowBounds.bottom <= viewport.bottom + 1)
            assertTrue("$direction: $label ($labelBounds) must be whole inside the safe area ($safeTop..$safeBottom)",
                labelBounds.top >= safeTop - 1 && labelBounds.bottom <= safeBottom + 1 &&
                    labelBounds.top >= viewport.top - 1 && labelBounds.bottom <= viewport.bottom + 1)
        }
        compose.runOnIdle { request.move(-1) } // Up from the first row wraps to the last one, far below the fold
        assertHighlightedRowVisible("Action 14", "wrap up")
        compose.runOnIdle { request.move(1) } // Down from the last row wraps back to the first
        assertHighlightedRowVisible("Action 1", "wrap down")
        repeat(9) { compose.runOnIdle { request.move(1) } } // and walks down one row at a time
        assertHighlightedRowVisible("Action 10", "walking down")
        compose.runOnIdle { request.move(-1) }
        assertHighlightedRowVisible("Action 9", "walking up")
        picked.clear()
        compose.runOnIdle { request.activeItem()!!.onClick() }
        compose.runOnIdle { assertEquals("Enter activates the row that is on screen", listOf("Action 9"), picked) }
    }

    @Test @Config(qualifiers = LANDSCAPE)
    fun menuInsideSafeInsetLight() = menuInsideSafeInset(false)

    @Test @Config(qualifiers = LANDSCAPE)
    fun menuInsideSafeInsetDark() = menuInsideSafeInset(true)

    // ----- UI-005: a translucent side bar and selection on the docked Explorer -------------------

    private val translucentLight = LightModern.copy(
        name = "Translucent Light",
        activityBarBackground = Color.White,
        sideBarBackground = Color.Transparent,
        listActiveSelectionBackground = Color(0x33007ACC),
    )
    private val translucentDark = DarkModern.copy(
        name = "Translucent Dark",
        activityBarBackground = Color(0xFF101010),
        sideBarBackground = Color(0x1AFFFFFF),
        listActiveSelectionBackground = Color(0x4D0078D4),
    )

    private fun explorerBadgesTranslucent(dark: Boolean) {
        val theme = if (dark) translucentDark else translucentLight
        show(
            dark,
            settings = """{ "window.autoDetectColorScheme": false, "workbench.colorTheme": "${theme.name}" }""",
            extraThemes = listOf(theme),
        ) {
            it.openFile("${it.backend.root}/web/app.ts", preview = true)
            it.toggleDir("${it.backend.root}/web")
            it.showView(SideView.Explorer)
        }
        // At 900 dp the Explorer is docked on the painted chrome, not in a drawer.
        compose.onNode(hasText("app.ts") and hasRole(Role.Button)).assertIsDisplayed()
        compose.onNode(hasText("Cargo.toml") and hasRole(Role.Button)).assertIsDisplayed()
        capture("ui_explorer_badges_translucent", dark)
    }

    @Test @Config(qualifiers = "w900dp-h700dp-land-xhdpi")
    fun explorerBadgesTranslucentLight() = explorerBadgesTranslucent(dark = false)

    @Test @Config(qualifiers = "w900dp-h700dp-land-xhdpi")
    fun explorerBadgesTranslucentDark() = explorerBadgesTranslucent(dark = true)

    // ----- edge states of fixed rows ----------------------------------------------------------

    private fun longCommandCenter(dark: Boolean) {
        val name = "a-very-long-project-folder-name-that-cannot-fit-in-the-command-center"
        show(dark, backend = FakeWorkspaceBackend(name = name), settings = """{"ferride.phoneLayout":"classic"}""")
        val title = compose.onAllNodesWithText(name, useUnmergedTree = true).onFirst()
        val bounds = title.assertWholeText(allowEllipsis = true)
        val pill = compose.onNode(hasClickAction() and hasAnyDescendant(hasText(name)), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue("the title $bounds stays inside the command center $pill", bounds.left >= pill.left && bounds.right <= pill.right)
        capture("ui_command_center_long_title", dark)
    }

    @Test @Config(qualifiers = NARROW)
    fun longCommandCenterLight() = longCommandCenter(false)

    @Test @Config(qualifiers = NARROW)
    fun longCommandCenterDark() = longCommandCenter(true)

    @Test @Config(qualifiers = NARROW)
    fun longWorkspaceInCompactHeader() {
        val name = "a-very-long-project-folder-name-that-cannot-fit-in-the-phone-header"
        show(dark = true, backend = FakeWorkspaceBackend(name = name))
        val title = text("$name / src").assertWholeText(allowEllipsis = true)
        val button = compose.onNodeWithTag("phone-open-editors").fetchSemanticsNode().boundsInRoot
        assertTrue("the path stays within the editor button", title.left >= button.left && title.right <= button.right)
        text("main.rs").assertWholeText()
        capture("ui_phone_header_long_title", dark = true)
    }

    @Test @Config(qualifiers = NARROW)
    fun narrowMarkdownTabKeepsCloseAndPreviewVisible() {
        val file = "how-to-configure-the-workbench-from-a-phone.md"
        val backend = FakeWorkspaceBackend(initialFiles = mapOf("src/main.rs" to "fn main() {}", file to "## Guide"))
        show(dark = true, backend = backend) { it.openFile("${backend.root}/$file", preview = false) }
        val tab = hasText(file) and hasRole(Role.Tab)
        compose.onNode(tab).assertIsSelected()
        compose.onNode(hasText(file) and hasAnyAncestor(hasRole(Role.Tab)), useUnmergedTree = true)
            .assertWholeText(allowEllipsis = true)
        val close = compose.onNode(hasContentDescription("Close") and hasRole(Role.Button) and hasAnyAncestor(tab))
        val bounds = close.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(compose.activity.resources.displayMetrics.density * 32, bounds.width, 1f)
        compose.onNode(hasContentDescription("Open Preview to the Side")).assertIsDisplayed()
        capture("ui_phone_markdown_tab", dark = true)
    }

    private fun longProblems(dark: Boolean) {
        val file = "a-very-long-source-file-name-that-does-not-fit-the-problems-panel.rs"
        val message = "mismatched types: expected `HashMap<String, Vec<usize>>`, found `Vec<(&str, &usize)>` in this expression"
        show(dark) {
            val root = it.backend.root
            it.diagnostics["$root/src/$file"] = listOf(Diagnostic(41, 8, 41, 14, 1, message, "rustc", "E0308"))
            it.showPanel(PanelTab.Problems)
        }
        text(file).assertWholeText(allowEllipsis = true)
        compose.onNode(hasText(message, substring = true), useUnmergedTree = true).assertWholeText(allowEllipsis = true)
        val position = text("[Ln 42, Col 9]")
        position.assertWholeText()
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue("the position stays in the window", position.fetchSemanticsNode().boundsInRoot.right <= root.right)
        capture("ui_problems_long_row", dark)
    }

    @Test @Config(qualifiers = NARROW)
    fun longProblemsLight() = longProblems(false)

    @Test @Config(qualifiers = NARROW)
    fun longProblemsDark() = longProblems(true)

    // ----- UI-019: long file names, paths and hit lines in the Search view ------------------------------

    private fun searchLongResults(dark: Boolean, tag: String, docked: Boolean) {
        val dir = "a-very-long-directory-name-for-search-results/another-quite-long-nested-directory/third-level-directory"
        val file = "a-very-long-source-file-name-that-does-not-fit-the-search-view.rs"
        val line = "    let a_deliberately_long_statement = compute_something_with_needle(argument_one, argument_two, argument_three);"
        val backend = FakeWorkspaceBackend(initialFiles = linkedMapOf("$dir/$file" to "fn first() {}\n$line\n"))
        val state = show(dark, backend = backend, openFirst = null) {
            it.showView(SideView.Search)
            it.searchQuery = "needle"
            it.runSearch()
        }
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        text("1 result in 1 file").assertWholeText()
        val name = text(file)
        val path = text(dir)
        val hit = compose.onNode(hasText("let a_deliberately_long_statement", substring = true) and hasClickAction())
        for ((label, node) in listOf("file name" to name, "folder path" to path, "hit line" to hit)) {
            node.assertWholeText(allowEllipsis = true)
            assertTrue("$label is cut with an ellipsis, not clipped silently", node.isEllipsized())
            val b = node.fetchSemanticsNode().boundsInRoot
            assertTrue("$label $b stays inside the window $root", b.left >= root.left && b.right <= root.right)
        }
        // The count badge keeps its place at the end of the file row instead of being pushed out.
        val badge = text("1")
        badge.assertIsDisplayed()
        assertTrue(badge.fetchSemanticsNode().boundsInRoot.right <= root.right)
        capture("ui_search_long$tag", dark)

        hit.performClick()
        compose.runOnIdle {
            assertEquals(file, state.activeTab?.name)
            assertEquals("a drawer closes after opening a hit, a docked side bar stays", docked, state.sideBarVisible)
        }
    }

    @Test @Config(qualifiers = NARROW)
    fun searchLongResultsPhoneLight() = searchLongResults(false, "_320dp", docked = false)

    @Test @Config(qualifiers = NARROW)
    fun searchLongResultsPhoneDark() = searchLongResults(true, "_320dp", docked = false)

    @Test @Config(qualifiers = "w900dp-h700dp-land-xhdpi")
    fun searchLongResultsTabletLight() = searchLongResults(false, "_900dp", docked = true)

    @Test @Config(qualifiers = "w900dp-h700dp-land-xhdpi")
    fun searchLongResultsTabletDark() = searchLongResults(true, "_900dp", docked = true)

    /**
     * UI-019 regression: an empty or short folder column gives its width back to the file name. A root file with a
     * name wider than half the lane (but narrower than the whole lane) and a file with a short folder both keep
     * their whole name, and the count badge stays at the end of the row.
     */
    private fun searchRootAndShortPathNames(dark: Boolean, tag: String) {
        val rootFile = "root_file_for_search.rs"
        val shortFile = "short_folder_file_name.rs"
        val backend = FakeWorkspaceBackend(
            initialFiles = linkedMapOf(rootFile to "fn needle() {}\n", "src/$shortFile" to "fn needle() {}\n"),
        )
        show(dark, backend = backend, openFirst = null) {
            it.showView(SideView.Search)
            it.searchQuery = "needle"
            it.runSearch()
        }
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        for (name in listOf(rootFile, shortFile)) {
            val node = text(name)
            node.assertWholeText()
            assertTrue("$name is shown whole, not cut with an ellipsis", !node.isEllipsized())
            val b = node.fetchSemanticsNode().boundsInRoot
            assertTrue("$name $b stays inside the window $root", b.left >= root.left && b.right <= root.right)
        }
        // The short folder is still shown next to its file, and both rows keep their count badge.
        text("src").assertWholeText()
        compose.onAllNodes(hasText("1")).assertCountEquals(2)
        capture("ui_search_root_and_short_path$tag", dark)
    }

    @Test @Config(qualifiers = NARROW)
    fun searchRootAndShortPathNamesPhoneLight() = searchRootAndShortPathNames(false, "_320dp")

    @Test @Config(qualifiers = NARROW)
    fun searchRootAndShortPathNamesPhoneDark() = searchRootAndShortPathNames(true, "_320dp")

    @Test @Config(qualifiers = "w900dp-h700dp-land-xhdpi")
    fun searchRootAndShortPathNamesTabletLight() = searchRootAndShortPathNames(false, "_900dp")

    @Test @Config(qualifiers = "w900dp-h700dp-land-xhdpi")
    fun searchRootAndShortPathNamesTabletDark() = searchRootAndShortPathNames(true, "_900dp")

    // ----- UI-005: badges on translucent surfaces, measured on the rendered frame -----------------------

    private fun glassTheme(dark: Boolean): WorkbenchColors = if (dark) {
        DarkModern.copy(
            name = "Glass Dark",
            activityBarBackground = Color(0xFF101010),
            sideBarBackground = Color(0x1AFFFFFF),
            editorBackground = Color(0x66303030),
            editorGroupHeaderBackground = Color(0x33FFFFFF),
            tabActiveBackground = Color(0x4D000000),
            tabInactiveBackground = Color(0x1AFFFFFF),
            quickInputBackground = Color(0x1AFFFFFF),
            inputBackground = Color(0x1AFFFFFF),
            listActiveSelectionBackground = Color(0x4D0078D4),
        )
    } else {
        LightModern.copy(
            name = "Glass Light",
            activityBarBackground = Color.White,
            sideBarBackground = Color.Transparent,
            editorBackground = Color(0x66FFFFFF),
            editorGroupHeaderBackground = Color(0x33000000),
            tabActiveBackground = Color(0x4DFFFFFF),
            tabInactiveBackground = Color(0x1A000000),
            quickInputBackground = Color(0x1A000000),
            inputBackground = Color(0x1A000000),
            listActiveSelectionBackground = Color(0x33007ACC),
        )
    }

    private fun showGlass(dark: Boolean, backend: FakeWorkspaceBackend = FakeWorkspaceBackend(), setup: (WorkbenchState) -> Unit): WorkbenchColors {
        val theme = glassTheme(dark)
        show(
            dark,
            backend = backend,
            openFirst = null,
            settings = """{ "window.autoDetectColorScheme": false, "workbench.colorTheme": "${theme.name}" }""",
            extraThemes = listOf(theme),
            setup = setup,
        )
        return theme
    }

    private val rawBadgeByLabel: Map<String, Color> =
        (dev.ferride.workbench.Languages.all.map { fileBadge(it.iconFile) } + fileBadge("main.rs") + fileBadge("app.ts")).toMap()

    /** Reads the colour painted just left of a badge's lettering (inside its own box) from the rendered frame. */
    private fun renderedBackdrop(frame: PixelMap, node: SemanticsNode): Color {
        val b = node.boundsInRoot
        return frame[(b.left - 2f).toInt().coerceAtLeast(0), b.center.y.toInt()]
    }

    /** The colour the node's text or vector icon was actually drawn with, not a recomputed one. */
    private fun renderedInk(node: SemanticsNode): Color {
        node.config.getOrNull(FileIconTint)?.let { return it }
        val layouts = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)!!.action!!(layouts)
        return layouts.single().layoutInput.style.color
    }

    /** The file icon or text badge node held by [box] (the box itself carries neither). */
    private fun badgeLabelNode(box: SemanticsNode): SemanticsNode {
        fun find(n: SemanticsNode): SemanticsNode? =
            if (n.config.getOrNull(FileIconTint) != null || n.config.getOrNull(SemanticsProperties.Text) != null) n
            else n.children.firstNotNullOfOrNull { find(it) }
        return find(box) ?: error("the badge box ${box.boundsInRoot} holds no lettering or icon")
    }

    private fun assertRenderedBadge(label: String, frame: PixelMap, node: SemanticsNode, expected: Color, sample: Offset? = null) {
        val painted = sample?.let { frame[it.x.toInt(), it.y.toInt()] } ?: renderedBackdrop(frame, node)
        val tolerance = 3f / 255f
        assertEquals("$label red", expected.red, painted.red, tolerance)
        assertEquals("$label green", expected.green, painted.green, tolerance)
        assertEquals("$label blue", expected.blue, painted.blue, tolerance)
        val text = node.config.getOrNull(FileIconLabel)
            ?: node.config.getOrNull(SemanticsProperties.Text)!!.joinToString("") { it.text }
        // The ink FileIcon really used, against the surface really painted behind it.
        val ink = renderedInk(node)
        val ratio = contrastRatio(ink, painted)
        assertTrue("$label '$text' ink $ink on $painted has contrast $ratio", ratio >= BADGE_MIN_CONTRAST)
    }

    /**
     * The check above reads the ink FileIcon drew, so a wrong background argument fails it: ink picked for black
     * (the raw hue) has no contrast on a light row, and ink picked for white has none on a dark one.
     */
    @Test
    fun renderedBadgeCheckFailsForInkPickedAgainstTheWrongBackground() {
        val light = glassTheme(dark = false).paletteRowSurface(selected = false)
        val dark = glassTheme(dark = true).paletteRowSurface(selected = false)
        for ((raw, background, wrong) in listOf(Triple(fileBadge("main.rs").second, light, Color.Black), Triple(Color(0xFF3178C6), dark, Color.White))) {
            val inkForWrongBackground = badgeColorOn(raw, wrong)
            val inkForRightBackground = badgeColorOn(raw, background)
            assertTrue(
                "ink for the wrong background ($wrong) must fail on $background",
                contrastRatio(inkForWrongBackground, background) < BADGE_MIN_CONTRAST,
            )
            assertTrue(contrastRatio(inkForRightBackground, background) >= BADGE_MIN_CONTRAST)
        }
    }

    private fun badgeNodes(label: String) = compose.onAllNodes(
        SemanticsMatcher.expectValue(FileIconLabel, label) or hasText(label),
        useUnmergedTree = true,
    ).fetchSemanticsNodes()

    private fun quickOpenOverDockedSideBar(dark: Boolean) {
        val backend = FakeWorkspaceBackend(initialFiles = linkedMapOf("src/alpha.rs" to "fn a() {}\n", "src/beta.rs" to "fn b() {}\n"))
        val theme = showGlass(dark, backend) {
            it.showView(SideView.Explorer)
            it.openPalette(PaletteMode.Files)
        }
        compose.waitUntil(5000) { badgeNodes("RS").size >= 2 }
        compose.waitForIdle()
        val frame = compose.onRoot().captureToImage().toPixelMap()
        // Both Rust files are listed in Quick Open over the docked Explorer: the first row is selected, the second is not.
        val rows = badgeNodes("RS").sortedBy { it.boundsInRoot.top }
        assertEquals("the Explorer behind the palette lists no Rust file", 2, rows.size)
        rows.forEachIndexed { i, node ->
            assertRenderedBadge("quick open selected=${i == 0}", frame, node, theme.paletteRowSurface(selected = i == 0))
        }
        capture("ui_quick_open_translucent", dark)
    }

    @Test @Config(qualifiers = "w900dp-h700dp-land-xhdpi")
    fun quickOpenTranslucentLight() = quickOpenOverDockedSideBar(dark = false)

    @Test @Config(qualifiers = "w900dp-h700dp-land-xhdpi")
    fun quickOpenTranslucentDark() = quickOpenOverDockedSideBar(dark = true)

    // A theme whose activity bar is the opposite of its editor and whose quick input colour is translucent: the
    // panel's backing surface must be the one the theme's ordinary ink was chosen for (the editor), not the bar.
    private fun opposedTheme(dark: Boolean): WorkbenchColors = if (dark) {
        DarkModern.copy(
            name = "Opposed Dark",
            editorBackground = Color.Black,
            activityBarBackground = Color.White,
            quickInputBackground = Color(0x1A000000),
        )
    } else {
        LightModern.copy(
            name = "Opposed Light",
            editorBackground = Color.White,
            activityBarBackground = Color.Black,
            quickInputBackground = Color(0x1AFFFFFF),
        )
    }

    /** Title and detail ink as drawn, against the row surface as rendered, in both light and dark directions. */
    private fun quickOpenKeepsOrdinaryTextReadable(dark: Boolean) {
        val theme = opposedTheme(dark)
        val backend = FakeWorkspaceBackend(initialFiles = linkedMapOf("src/alpha.rs" to "fn a() {}\n", "src/beta.rs" to "fn b() {}\n"))
        show(
            dark,
            backend = backend,
            openFirst = null,
            settings = """{ "window.autoDetectColorScheme": false, "workbench.colorTheme": "${theme.name}" }""",
            extraThemes = listOf(theme),
        ) { it.openPalette(PaletteMode.Files) }
        compose.waitUntil(5000) { badgeNodes("RS").size >= 2 }
        compose.waitForIdle()
        val frame = compose.onRoot().captureToImage().toPixelMap()
        val details = compose.onAllNodes(hasText("src"), useUnmergedTree = true).fetchSemanticsNodes().sortedBy { it.boundsInRoot.top }
        assertEquals("one folder detail per result", 2, details.size)
        listOf("alpha.rs", "beta.rs").forEachIndexed { i, name ->
            val row = compose.onNode(hasClickAction() and hasAnyDescendant(hasText(name)), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            val painted = frame[(row.left + 3f).toInt(), row.center.y.toInt()]
            val expected = theme.paletteRowSurface(selected = i == 0)
            assertEquals("row $name red", expected.red, painted.red, 3f / 255f)
            assertEquals("row $name green", expected.green, painted.green, 3f / 255f)
            assertEquals("row $name blue", expected.blue, painted.blue, 3f / 255f)
            val title = contrastRatio(renderedInk(compose.onNode(hasText(name), useUnmergedTree = true).fetchSemanticsNode()), painted)
            val detail = contrastRatio(renderedInk(details[i]), painted)
            assertTrue("title of $name has contrast $title on $painted", title >= BADGE_MIN_CONTRAST)
            assertTrue("detail of $name has contrast $detail on $painted", detail >= BADGE_MIN_CONTRAST)
        }
        capture("ui_quick_open_opposed_theme", dark)
    }

    @Test @Config(qualifiers = "w411dp-h800dp-port-xhdpi")
    fun quickOpenOpposedThemeLight() = quickOpenKeepsOrdinaryTextReadable(dark = false)

    @Test @Config(qualifiers = "w411dp-h800dp-port-xhdpi")
    fun quickOpenOpposedThemeDark() = quickOpenKeepsOrdinaryTextReadable(dark = true)

    /**
     * The fuzzy-matched letters of a Quick Open title are marked in bold with the row's own ink. A highlight colour of
     * its own (the focus border) is as light as a translucent row in some themes and erased the letters it marked.
     * Non-empty query, resolved span colours, and the pixels the letters sit on.
     */
    private fun quickOpenMatchedLettersStayReadable(dark: Boolean) {
        val base = if (dark) DarkModern else LightModern
        val theme = base.copy(
            name = "Pale Focus ${if (dark) "Dark" else "Light"}",
            quickInputBackground = Color(0x1AFFFFFF),
            focusBorder = Color(0xFFD0D0D0),
        )
        val backend = FakeWorkspaceBackend(initialFiles = linkedMapOf("src/alpha.rs" to "fn a() {}\n", "src/beta.rs" to "fn b() {}\n"))
        show(
            dark,
            backend = backend,
            openFirst = null,
            settings = """{ "window.autoDetectColorScheme": false, "workbench.colorTheme": "${theme.name}" }""",
            extraThemes = listOf(theme),
        ) {
            it.openPalette(PaletteMode.Files)
            it.paletteQuery = "alpha"
        }
        compose.waitForIdle()
        compose.waitUntil(5000) { compose.onAllNodes(hasText("alpha.rs", substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        val frame = compose.onRoot().captureToImage().toPixelMap()
        val title = compose.onNode(hasText("alpha.rs"), useUnmergedTree = true).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        title.config.getOrNull(SemanticsActions.GetTextLayoutResult)!!.action!!(layouts)
        val layout = layouts.single()
        val bold = layout.layoutInput.text.spanStyles.filter { it.item.fontWeight == androidx.compose.ui.text.font.FontWeight.Bold }
        assertTrue("the query highlights letters of the title: ${layout.layoutInput.text.spanStyles}", bold.isNotEmpty())
        assertEquals("every letter of 'alpha' is marked", "alpha", bold.joinToString("") { layout.layoutInput.text.text.substring(it.start, it.end) })
        val surface = theme.paletteRowSurface(selected = true)
        val b = title.boundsInRoot
        val backdrop = frame[(b.left - 2f).toInt().coerceAtLeast(0), b.center.y.toInt()]
        assertEquals("selected row red", surface.red, backdrop.red, 3f / 255f)
        assertEquals("selected row green", surface.green, backdrop.green, 3f / 255f)
        assertEquals("selected row blue", surface.blue, backdrop.blue, 3f / 255f)
        val baseInk = layout.layoutInput.style.color
        bold.forEach { span ->
            val resolved = if (span.item.color == Color.Unspecified) baseInk else span.item.color
            val ratio = contrastRatio(resolved, backdrop)
            assertTrue("matched letters ink $resolved on $backdrop has contrast $ratio", ratio >= BADGE_MIN_CONTRAST)
        }
        capture("ui_quick_open_matched_letters", dark)
    }

    @Test @Config(qualifiers = "w900dp-h700dp-land-xhdpi")
    fun quickOpenMatchedLettersStayReadableLight() = quickOpenMatchedLettersStayReadable(dark = false)

    @Test @Config(qualifiers = "w900dp-h700dp-land-xhdpi")
    fun quickOpenMatchedLettersStayReadableDark() = quickOpenMatchedLettersStayReadable(dark = true)

    private fun translucentTabsBreadcrumbsAndLanguages(dark: Boolean) {
        val theme = showGlass(dark) {
            it.openFile("${it.backend.root}/web/app.ts", preview = false)
            it.showView(SideView.Languages)
        }
        compose.waitForIdle()
        val frame = compose.onRoot().captureToImage().toPixelMap()
        val density = compose.activity.resources.displayMetrics.density
        val editorLeft = 340 * density

        val editorBadges = badgeNodes("TS").filter { it.boundsInRoot.left > editorLeft }.sortedBy { it.boundsInRoot.top }
        assertEquals("one badge in the active tab and one in the breadcrumbs", 2, editorBadges.size)
        assertRenderedBadge(
            "active tab", frame, editorBadges[0],
            theme.tabActiveBackground.compositeOver(theme.editorGroupHeaderBackground.compositeOver(theme.editorContentSurface())),
        )
        assertRenderedBadge("breadcrumb", frame, editorBadges[1], theme.editorContentSurface())

        // Every Languages row has a 36 dp box painted with the input background over the side bar, holding the badge in a
        // narrower, unpainted icon box. Find the boxes by their row (a language *name* such as "C" shares its text with a
        // badge label but sits outside any box), sample the padding between the box edge and the icon, and check the
        // badge's own ink against what is really painted there.
        val rootBounds = compose.onRoot().fetchSemanticsNode().boundsInRoot
        // LazyColumn can retain a precomposed row outside the viewport. Compose
        // clips the bounds of those nodes, so sample fully visible boxes only.
        val rows = compose.onAllNodesWithTag("language-badge", useUnmergedTree = true).fetchSemanticsNodes()
            .filter { it.boundsInRoot.height >= 36 * density - 1f }
            .filter { it.boundsInRoot.top >= rootBounds.top && it.boundsInRoot.bottom <= rootBounds.bottom }
        assertTrue("expected 3+ fully visible Languages badges, got ${rows.size}", rows.size >= 3)
        rows.forEach { box ->
            val b = box.boundsInRoot
            assertTrue("a Languages badge box is 36 dp wide: $b", kotlin.math.abs(b.width - 36 * density) <= 1f)
            val badge = badgeLabelNode(box)
            val sample = Offset(b.left + 3 * density, b.center.y)
            assertRenderedBadge("languages box", frame, badge, theme.inputBackground.compositeOver(theme.sideBarSurface()), sample)
        }
        capture("ui_badges_translucent_tabs_languages", dark)
    }

    @Test @Config(qualifiers = "w900dp-h700dp-land-xhdpi")
    fun translucentTabsBreadcrumbsAndLanguagesLight() = translucentTabsBreadcrumbsAndLanguages(dark = false)

    @Test @Config(qualifiers = "w900dp-h700dp-land-xhdpi")
    fun translucentTabsBreadcrumbsAndLanguagesDark() = translucentTabsBreadcrumbsAndLanguages(dark = true)

    // ----- UI-023/UI-024: the completion popup's loading and empty states and the hover card, each with its close button -----

    private fun popupFrame(dark: Boolean, name: String, hover: Boolean, loading: Boolean, message: String, dismiss: String) {
        val state = show(dark)
        val path = state.activeTab!!.path
        compose.runOnIdle {
            if (hover) {
                state.lsp.showHoverForTest(HoverPopupState(path, 0, message))
            } else {
                state.lsp.showCompletionForTest(
                    CompletionPopupState(path = path, anchorOffset = 0, caretOffset = 0, prefix = "", items = emptyList(), loading = loading),
                )
            }
        }
        compose.waitForIdle()
        compose.onNode(hasText(message)).assertIsDisplayed()
        val density = compose.activity.resources.displayMetrics.density
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        val button = compose.onNode(hasContentDescription(dismiss) and hasRole(Role.Button))
        button.assertIsDisplayed()
        val b = button.fetchSemanticsNode().boundsInRoot
        assertTrue("$dismiss ${b.width / density} x ${b.height / density} dp must be a 32 dp target", b.width >= 32 * density - 1 && b.height >= 32 * density - 1)
        assertTrue("$dismiss $b stays inside the window $root", b.left >= root.left && b.right <= root.right && b.top >= root.top && b.bottom <= root.bottom)
        val shown = compose.onNode(hasText(message)).fetchSemanticsNode().boundsInRoot
        assertTrue("the message $shown stays inside the window $root", shown.left >= root.left && shown.right <= root.right)
        capture(name, dark)
    }

    private val loadingMessage = "Loading suggestions…"
    private val emptyMessage = "No suggestions"
    private val hoverMessage = "fn main()"

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun hoverSplitsRealSignatureFromDocumentation() {
        val state = show(true)
        val signature = "function double(quantity: number): number"
        val text = "```typescript\n$signature\n```\n\nTwice the **original** `quantity`."
        compose.runOnIdle { state.lsp.showHoverForTest(HoverPopupState(state.activeTab!!.path, 0, text)) }
        compose.onNodeWithText(signature).assertIsDisplayed()
        compose.onNodeWithText("Twice the original quantity.").assertIsDisplayed()
        capture("ui_hover_typescript", true)
    }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun completionLoadingPhoneLight() = popupFrame(false, "ui_completion_loading_phone", false, true, loadingMessage, "Dismiss suggestions")

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun completionLoadingPhoneDark() = popupFrame(true, "ui_completion_loading_phone", false, true, loadingMessage, "Dismiss suggestions")

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun completionEmptyPhoneLight() = popupFrame(false, "ui_completion_empty_phone", false, false, emptyMessage, "Dismiss suggestions")

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun completionEmptyPhoneDark() = popupFrame(true, "ui_completion_empty_phone", false, false, emptyMessage, "Dismiss suggestions")

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun hoverCardPhoneLight() = popupFrame(false, "ui_hover_phone", true, false, hoverMessage, "Dismiss hover")

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun hoverCardPhoneDark() = popupFrame(true, "ui_hover_phone", true, false, hoverMessage, "Dismiss hover")

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun completionLoadingTabletLight() = popupFrame(false, "ui_completion_loading_tablet", false, true, loadingMessage, "Dismiss suggestions")

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun completionLoadingTabletDark() = popupFrame(true, "ui_completion_loading_tablet", false, true, loadingMessage, "Dismiss suggestions")

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun completionEmptyTabletLight() = popupFrame(false, "ui_completion_empty_tablet", false, false, emptyMessage, "Dismiss suggestions")

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun completionEmptyTabletDark() = popupFrame(true, "ui_completion_empty_tablet", false, false, emptyMessage, "Dismiss suggestions")

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun hoverCardTabletLight() = popupFrame(false, "ui_hover_tablet", true, false, hoverMessage, "Dismiss hover")

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun hoverCardTabletDark() = popupFrame(true, "ui_hover_tablet", true, false, hoverMessage, "Dismiss hover")
}
