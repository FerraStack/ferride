package dev.ferride.ui

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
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
import dev.ferride.workbench.Diagnostic
import dev.ferride.workbench.FakeWorkspaceBackend
import dev.ferride.workbench.InMemorySettingsStore
import dev.ferride.workbench.WorkbenchState
import dev.ferride.editor.Sel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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

    private fun workbench(dark: Boolean, backend: FakeWorkspaceBackend): WorkbenchState {
        val state = WorkbenchState(
            backend,
            CoroutineScope(Dispatchers.Unconfined),
            Dispatchers.Unconfined,
            settingsStore = InMemorySettingsStore(null),
        )
        state.systemDark = dark
        state.start("src/main.rs")
        // The caret on `word_counts(text)`: the tile shows a real position, not the first line.
        state.activeModel?.let { m ->
            val at = m.text().indexOf("word_counts(text)")
            m.selection = Sel(at, at + "word_counts".length)
        }
        return state
    }

    private fun setDiagnostics(state: WorkbenchState, backend: FakeWorkspaceBackend) {
        state.diagnostics["${backend.root}/src/main.rs"] = listOf(
            Diagnostic(41, 8, 41, 14, 1, "mismatched types", "rustc", "E0308"),
            Diagnostic(13, 8, 13, 14, 2, "unused variable: `counts`", "rust-analyzer", "unused_variables"),
            Diagnostic(15, 10, 15, 17, 1, "no method named `sort_by`", "rustc", "E0599"),
        )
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
        frame(prefix, "3-diagnostics")

        // 4: the open panel. Every text is whole, the last tiles reachable by scrolling the sheet.
        compose.onNodeWithTag(PHONE_STATUS_BUTTON_TAG).performClick()
        compose.waitForIdle()
        compose.waitForSheetAtRest()
        compose.onNodeWithTag(PHONE_STATUS_SHEET_TAG).assertIsDisplayed()
        frame(prefix, "4-open")
        assertSheetTextWhole()

        // 5: the keys row with the badge, after the panel is closed with Back.
        compose.runOnUiThread { ShadowDialog.getLatestDialog().onBackPressed() }
        compose.waitForIdle()
        compose.runOnIdle { keyboard.value = true }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Status panel, 2 errors, 1 warning").assertIsDisplayed()
        frame(prefix, "5-keyboard-diagnostics")
    }

    /** Scrolls the open sheet to each text and asserts the text is whole (no ellipsis, no cut lines). */
    private fun assertSheetTextWhole() {
        // The sheet itself must lie inside the window; reported with its bounds so a failure shows how far it runs over.
        val sheet = compose.onNodeWithTag(PHONE_STATUS_SHEET_TAG).fetchSemanticsNode()
        val window = generateSequence(sheet) { it.parent }.last().boundsInRoot
        assertTrue("the sheet ${sheet.boundsInRoot} runs past the window $window", sheet.boundsInRoot.bottom <= window.bottom + 1)
        val content = compose.onNodeWithTag(PHONE_STATUS_CONTENT_TAG).fetchSemanticsNode()
        assertTrue(
            "the sheet content ${content.boundsInRoot} runs past the sheet ${sheet.boundsInRoot}",
            content.boundsInRoot.bottom <= sheet.boundsInRoot.bottom + 1,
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
