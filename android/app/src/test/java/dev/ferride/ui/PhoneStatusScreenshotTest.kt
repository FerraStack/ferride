package dev.ferride.ui

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dev.ferride.core.FerruxStatus
import dev.ferride.core.ScmHead
import dev.ferride.editor.Sel
import dev.ferride.scm.FakeScmProvider
import dev.ferride.scm.FakeScmRepo
import dev.ferride.scm.NoScmProvider
import dev.ferride.scm.ScmOperation
import dev.ferride.scm.ScmProvider
import dev.ferride.workbench.Diagnostic
import dev.ferride.workbench.FakeWorkspaceBackend
import dev.ferride.workbench.InMemorySettingsStore
import dev.ferride.workbench.WorkbenchState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * Waits until the open status sheet has stopped sliding. The sheet animates up into place, so a geometry read or a frame
 * taken while it still moves measures a position it does not keep. Returns when two checks in a row see the same bounds.
 */
internal fun ComposeTestRule.waitForSheetAtRest() {
    var previous: Rect? = null
    repeat(120) {
        waitForIdle()
        val now = onNodeWithTag(PHONE_STATUS_CONTENT_TAG).fetchSemanticsNode().boundsInRoot
        if (now == previous) return
        previous = now
    }
}

/**
 * Frames of the status panel (variant C «Пульт») at the phone widths the design names, in the shipped dark and light
 * themes, at the default and a large font. One frame per state, in the order the user meets them:
 * 1 normal (bottom row), 2 keyboard (keys row with the button pinned), 3 diagnostics (the badge),
 * 4 open panel (the sheet), 5 keyboard with diagnostics. The frames are whole-screen captures, so a sheet is in them.
 *
 * Each width is its own class: the device qualifier is per class. Robolectric's device pixel density is the default.
 */
@OptIn(ExperimentalRoborazziApi::class)
abstract class PhoneStatusFrames {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    /** The activity's font scale, as the user's setting: a dialog takes its density from the activity's resources. */
    private fun setFontScale(scale: Float) {
        val resources = compose.activity.resources
        val configuration = Configuration(resources.configuration).apply { fontScale = scale }
        @Suppress("DEPRECATION")
        resources.updateConfiguration(configuration, resources.displayMetrics)
    }

    /** A workbench with [open] as its first file (null: none), and [scm] as its Git repository source. */
    private fun workbench(
        dark: Boolean,
        backend: FakeWorkspaceBackend,
        scm: ScmProvider = NoScmProvider,
        open: String? = "src/main.rs",
    ): WorkbenchState {
        val state = WorkbenchState(
            backend,
            CoroutineScope(Dispatchers.Unconfined),
            Dispatchers.Unconfined,
            settingsStore = InMemorySettingsStore(null),
            scmProvider = scm,
        )
        state.systemDark = dark
        state.start(open)
        // The caret on `word_counts(text)`: the tile shows a real position, not the first line.
        state.activeModel?.let { m ->
            val at = m.text().indexOf("word_counts(text)")
            m.selection = Sel(at, at + "word_counts".length)
        }
        return state
    }

    /** Two errors and a warning, or (warnings only) two warnings: the badge names whichever the status has. */
    private fun setDiagnostics(state: WorkbenchState, backend: FakeWorkspaceBackend, warningsOnly: Boolean = false) {
        state.diagnostics["${backend.root}/src/main.rs"] = if (warningsOnly) {
            listOf(
                Diagnostic(13, 8, 13, 14, 2, "unused variable: `counts`", "rust-analyzer", "unused_variables"),
                Diagnostic(15, 10, 15, 17, 2, "no method named `sort_by`", "rustc", "E0599"),
            )
        } else {
            listOf(
                Diagnostic(41, 8, 41, 14, 1, "mismatched types", "rustc", "E0308"),
                Diagnostic(13, 8, 13, 14, 2, "unused variable: `counts`", "rust-analyzer", "unused_variables"),
                Diagnostic(15, 10, 15, 17, 1, "no method named `sort_by`", "rustc", "E0599"),
            )
        }
    }

    /**
     * The badge sits beside the status icon, not over it: the two boxes do not overlap, at any font scale. Also says the
     * badge is there at all.
     */
    private fun assertBadgeClearsIcon() {
        val icon = compose.onNodeWithTag(PHONE_STATUS_ICON_TAG, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val badge = compose.onNodeWithTag(PHONE_STATUS_BADGE_TAG, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertFalse("the badge $badge covers the status icon $icon", badge.overlaps(icon))
    }

    /** Every label of the open sheet, from the unmerged tree: a tile's title and subtitle, the section headers. */
    private fun sheetTexts() = compose.onAllNodes(
        hasAnyAncestor(hasTestTag(PHONE_STATUS_SHEET_TAG)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
        useUnmergedTree = true,
    )

    /**
     * At the default font, every label of the open sheet is whole on first open: each is asserted before the sheet is
     * scrolled, so a label cut by the window's bottom edge fails here, not only after a scroll brought it into view.
     */
    private fun assertSheetTextWholeOnFirstOpen() {
        val texts = sheetTexts()
        val count = texts.fetchSemanticsNodes().size
        assertTrue("the sheet has text", count > 0)
        for (i in 0 until count) texts[i].assertWholeText()
    }

    private fun frame(prefix: String, name: String) = captureScreenRoboImage("build/outputs/roborazzi/$prefix-$name.png")

    /** The five phone states of one theme and font, in one composition (the keyboard and the sheet change in place). */
    protected fun frames(width: Int, dark: Boolean, fontScale: Float) {
        if (fontScale != 1f) setFontScale(fontScale)
        val backend = FakeWorkspaceBackend()
        val state = workbench(dark, backend)
        val keyboard = mutableStateOf(false)
        compose.setContent {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) { FerrideWorkbench(state, imeVisible = keyboard.value, hardwareKeyboard = false) }
                if (keyboard.value) FakeKeyboard(dark)
            }
        }
        compose.waitForIdle()
        val prefix = "phone-status-w$width-${if (dark) "dark" else "light"}-font${if (fontScale == 1f) "100" else "150"}"

        // 1: the bottom row. The button is a whole 48 dp target.
        compose.onNodeWithTag(PHONE_STATUS_BUTTON_TAG).assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        frame(prefix, "1-normal")

        // 2: the keys row above the keyboard, the button pinned at its left.
        compose.runOnIdle { keyboard.value = true }
        compose.waitForIdle()
        compose.onNodeWithTag(PHONE_STATUS_BUTTON_TAG).assertIsDisplayed()
        frame(prefix, "2-keyboard")

        // 3: the badge (keyboard down): two errors, one warning, so the errors win and the name says both.
        compose.runOnIdle {
            keyboard.value = false
            setDiagnostics(state, backend)
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Status panel, 2 errors, 1 warning").assertIsDisplayed()
        assertBadgeClearsIcon()
        frame(prefix, "3-diagnostics")

        // 4: the open panel. Every text is whole, the last tiles reachable by scrolling the sheet.
        compose.onNodeWithTag(PHONE_STATUS_BUTTON_TAG).performClick()
        compose.waitForIdle()
        compose.waitForSheetAtRest()
        compose.onNodeWithTag(PHONE_STATUS_SHEET_TAG).assertIsDisplayed()
        frame(prefix, "4-open")
        // At the default font every label is whole before the sheet is scrolled; a large font scrolls (see 4b).
        if (fontScale == 1f) assertSheetTextWholeOnFirstOpen()
        assertSheetTextWhole()
        // 4b: scrolled to the last label, with every label whole on the way.
        frame(prefix, "4b-open-last-label")

        // 5: the keys row with the badge, after the panel is closed with Back.
        compose.runOnUiThread { ShadowDialog.getLatestDialog().onBackPressed() }
        compose.waitForIdle()
        compose.runOnIdle { keyboard.value = true }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Status panel, 2 errors, 1 warning").assertIsDisplayed()
        assertBadgeClearsIcon()
        frame(prefix, "5-keyboard-diagnostics")
    }

    /**
     * The panel and its badge in the states the review named: the Git sync, publish and syncing tiles, the three Ferrux
     * states, a badge with warnings only, and the panel with no file open. Each state is its own workbench, shown in turn
     * in one composition. Every label of each panel is whole once it is scrolled to its last one.
     */
    protected fun states(width: Int, dark: Boolean, fontScale: Float) {
        if (fontScale != 1f) setFontScale(fontScale)
        val prefix = "phone-status-w$width-${if (dark) "dark" else "light"}-font${if (fontScale == 1f) "100" else "150"}"
        val commit = "0123456789abcdef0123456789abcdef01234567"
        val upstream = ScmHead("main", commit, false, "origin/main", 1, 0, "main")
        val noUpstream = ScmHead("main", commit, false, null, 0, 0, "main")
        val shown = mutableStateOf<WorkbenchState?>(null)
        compose.setContent {
            shown.value?.let { state ->
                key(state) {
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f)) { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
                    }
                }
            }
        }
        // Shows a workbench: [setup] runs on the UI thread, before the workbench is composed.
        fun show(
            backend: FakeWorkspaceBackend,
            scm: ScmProvider = NoScmProvider,
            open: String? = "src/main.rs",
            setup: (WorkbenchState, FakeWorkspaceBackend) -> Unit = { _, _ -> },
        ) {
            val state = workbench(dark, backend, scm, open)
            compose.runOnIdle {
                setup(state, backend)
                shown.value = state
            }
            compose.waitForIdle()
        }
        // Opens the panel, asserts its labels, keeps its frame, and closes it with Back.
        fun openAndFrame(name: String, noFile: Boolean = false) {
            compose.onNodeWithTag(PHONE_STATUS_BUTTON_TAG).performClick()
            compose.waitForIdle()
            compose.waitForSheetAtRest()
            compose.onNodeWithTag(PHONE_STATUS_SHEET_TAG).assertIsDisplayed()
            if (noFile) compose.onNodeWithTag("phone-tile-position", useUnmergedTree = true).assertDoesNotExist()
            assertSheetTextWhole()
            frame(prefix, "state-$name-open")
            compose.runOnUiThread { ShadowDialog.getLatestDialog().onBackPressed() }
            compose.waitForIdle()
        }
        fun repo(backend: FakeWorkspaceBackend, head: ScmHead) =
            FakeScmProvider(FakeScmRepo(backend.root, changes = emptyList(), headState = head))

        val syncing = FakeWorkspaceBackend()
        show(syncing, repo(syncing, upstream)) { state, _ -> state.scm.operation = ScmOperation("Fetching branch") }
        openAndFrame("syncing")

        val sync = FakeWorkspaceBackend()
        show(sync, repo(sync, upstream))
        openAndFrame("sync")

        val publish = FakeWorkspaceBackend()
        show(publish, repo(publish, noUpstream))
        openAndFrame("publish")

        show(FakeWorkspaceBackend(ferruxProvider = { FerruxStatus.Ready("Ferrux 0.1.0 (API v1)") })) { state, _ ->
            state.refreshFerruxStatus()
        }
        openAndFrame("ferrux-ready")

        show(FakeWorkspaceBackend(ferruxProvider = { FerruxStatus.NotPaired })) { state, _ -> state.refreshFerruxStatus() }
        openAndFrame("ferrux-not-paired")

        show(FakeWorkspaceBackend(ferruxProvider = { FerruxStatus.Unavailable("Ferrux is disabled") })) { state, _ ->
            state.refreshFerruxStatus()
        }
        openAndFrame("ferrux-unavailable")

        // Warnings only: the badge counts them (no error badge), and the name says so.
        val warnings = FakeWorkspaceBackend()
        show(warnings) { state, backend -> setDiagnostics(state, backend, warningsOnly = true) }
        compose.onNodeWithContentDescription("Status panel, 2 warnings").assertIsDisplayed()
        assertBadgeClearsIcon()
        frame(prefix, "state-warnings-only-closed")
        openAndFrame("warnings-only")

        // No file open: the sheet keeps its project tiles and drops the file's.
        show(FakeWorkspaceBackend(), open = null)
        compose.onNodeWithTag(PHONE_STATUS_BUTTON_TAG).assertIsDisplayed()
        openAndFrame("no-file", noFile = true)
    }

    /** Scrolls the open sheet to each text and asserts the text is whole (no ellipsis, no cut lines). */
    private fun assertSheetTextWhole() {
        // The scroll region must lie inside the window, so its last tiles can be scrolled on screen. (The sheet's own
        // node is not used here: its bounds are reported before the slide offset, so they do not give the sheet's place.)
        val content = compose.onNodeWithTag(PHONE_STATUS_CONTENT_TAG).fetchSemanticsNode()
        val window = generateSequence(content) { it.parent }.last().boundsInRoot
        assertTrue(
            "the sheet content ${content.boundsInRoot} runs past the window $window",
            content.boundsInRoot.bottom <= window.bottom + 1,
        )
        val texts = compose.onAllNodes(
            hasAnyAncestor(hasTestTag(PHONE_STATUS_SHEET_TAG)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Text),
            useUnmergedTree = true,
        )
        val count = texts.fetchSemanticsNodes().size
        assertTrue("the sheet has text", count > 0)
        for (i in 0 until count) texts[i].performScrollTo().assertWholeText()
    }

    /** A wide window keeps its status bar and rail, and no status button: the wide layout is unchanged. */
    protected fun wideFrames(width: Int, dark: Boolean) {
        val backend = FakeWorkspaceBackend()
        val state = workbench(dark, backend)
        val keyboard = mutableStateOf(false)
        compose.setContent {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) { FerrideWorkbench(state, imeVisible = keyboard.value, hardwareKeyboard = false) }
                if (keyboard.value) FakeKeyboard(dark)
            }
        }
        compose.waitForIdle()
        val prefix = "phone-status-w$width-${if (dark) "dark" else "light"}-font100"
        compose.onNodeWithTag(PHONE_STATUS_BUTTON_TAG).assertDoesNotExist()
        compose.onNodeWithContentDescription("Notifications").assertIsDisplayed()
        frame(prefix, "1-normal")
        compose.runOnIdle { keyboard.value = true }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Notifications").assertIsDisplayed()
        frame(prefix, "2-keyboard")
    }
}

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h800dp-normal-long-notround-any-notnight-420dpi-keyshidden-nonav")
class PhoneStatusW360ScreenshotTest : PhoneStatusFrames() {
    @Test fun darkFont100() = frames(360, dark = true, fontScale = 1f)
    @Test fun darkFont150() = frames(360, dark = true, fontScale = 1.5f)
    @Test fun lightFont100() = frames(360, dark = false, fontScale = 1f)
    @Test fun lightFont150() = frames(360, dark = false, fontScale = 1.5f)
    @Test fun darkFont100States() = states(360, dark = true, fontScale = 1f)
    @Test fun darkFont150States() = states(360, dark = true, fontScale = 1.5f)
    @Test fun lightFont100States() = states(360, dark = false, fontScale = 1f)
    @Test fun lightFont150States() = states(360, dark = false, fontScale = 1.5f)
}

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w375dp-h812dp-normal-long-notround-any-notnight-420dpi-keyshidden-nonav")
class PhoneStatusW375ScreenshotTest : PhoneStatusFrames() {
    @Test fun darkFont100() = frames(375, dark = true, fontScale = 1f)
    @Test fun darkFont150() = frames(375, dark = true, fontScale = 1.5f)
    @Test fun lightFont100() = frames(375, dark = false, fontScale = 1f)
    @Test fun lightFont150() = frames(375, dark = false, fontScale = 1.5f)
}

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w390dp-h844dp-normal-long-notround-any-notnight-420dpi-keyshidden-nonav")
class PhoneStatusW390ScreenshotTest : PhoneStatusFrames() {
    @Test fun darkFont100() = frames(390, dark = true, fontScale = 1f)
    @Test fun darkFont150() = frames(390, dark = true, fontScale = 1.5f)
    @Test fun lightFont100() = frames(390, dark = false, fontScale = 1f)
    @Test fun lightFont150() = frames(390, dark = false, fontScale = 1.5f)
}

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w401dp-h914dp-normal-long-notround-any-notnight-420dpi-keyshidden-nonav")
class PhoneStatusW401ScreenshotTest : PhoneStatusFrames() {
    @Test fun darkFont100() = frames(401, dark = true, fontScale = 1f)
    @Test fun darkFont150() = frames(401, dark = true, fontScale = 1.5f)
    @Test fun lightFont100() = frames(401, dark = false, fontScale = 1f)
    @Test fun lightFont150() = frames(401, dark = false, fontScale = 1.5f)
}

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-normal-long-notround-any-notnight-420dpi-keyshidden-nonav")
class PhoneStatusW412ScreenshotTest : PhoneStatusFrames() {
    @Test fun darkFont100() = frames(412, dark = true, fontScale = 1f)
    @Test fun darkFont150() = frames(412, dark = true, fontScale = 1.5f)
    @Test fun lightFont100() = frames(412, dark = false, fontScale = 1f)
    @Test fun lightFont150() = frames(412, dark = false, fontScale = 1.5f)
    @Test fun darkFont100States() = states(412, dark = true, fontScale = 1f)
    @Test fun darkFont150States() = states(412, dark = true, fontScale = 1.5f)
    @Test fun lightFont100States() = states(412, dark = false, fontScale = 1f)
    @Test fun lightFont150States() = states(412, dark = false, fontScale = 1.5f)
}

/** Wide regression: a medium window (600 dp) keeps its status bar and rail. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w600dp-h960dp-normal-long-notround-any-notnight-420dpi-keyshidden-nonav")
class PhoneStatusWide600ScreenshotTest : PhoneStatusFrames() {
    @Test fun dark() = wideFrames(600, dark = true)
    @Test fun light() = wideFrames(600, dark = false)
}

/** Wide regression: an expanded window (840 dp) keeps its docked layout. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w840dp-h1200dp-normal-long-notround-any-notnight-420dpi-keyshidden-nonav")
class PhoneStatusWide840ScreenshotTest : PhoneStatusFrames() {
    @Test fun dark() = wideFrames(840, dark = true)
    @Test fun light() = wideFrames(840, dark = false)
}
