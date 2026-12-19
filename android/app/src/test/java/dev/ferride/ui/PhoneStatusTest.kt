package dev.ferride.ui

import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.click
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import dev.ferride.core.FerruxStatus
import dev.ferride.editor.CodeEditorView
import dev.ferride.workbench.Diagnostic
import dev.ferride.workbench.FakeWorkspaceBackend
import dev.ferride.workbench.InMemorySettingsStore
import dev.ferride.workbench.PanelTab
import dev.ferride.workbench.WorkbenchState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * The phone's status panel (variant C «Пульт»): one bottom row, a bottom sheet of tiles, and the keys row with the
 * button pinned at its left. Runs on a Pixel 7 (a compact window); the medium window is in [PhoneStatusMediumTest].
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class PhoneStatusTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun workbench(
        backend: FakeWorkspaceBackend = FakeWorkspaceBackend(),
        start: String? = "src/main.rs",
        keyboard: Boolean = false,
        setup: (WorkbenchState) -> Unit = {},
    ): WorkbenchState {
        val state = WorkbenchState(
            backend,
            CoroutineScope(Dispatchers.Unconfined),
            Dispatchers.Unconfined,
            settingsStore = InMemorySettingsStore(null),
        )
        state.start(start)
        setup(state)
        compose.setContent { FerrideWorkbench(state, imeVisible = keyboard, hardwareKeyboard = false) }
        compose.waitForIdle()
        return state
    }

    private fun openPanel() {
        compose.onNodeWithTag(PHONE_STATUS_BUTTON_TAG).performClick()
        compose.waitForIdle()
    }

    /** Back, the keyboard's and the system's way out of a dialog window. */
    /** A finger down and up on the scrim, the top edge of the dialog window, delivered to the dialog's view tree. */
    private fun tapTheScrim() {
        compose.runOnUiThread {
            val decor = ShadowDialog.getLatestDialog().window!!.decorView
            val x = compose.activity.resources.displayMetrics.widthPixels / 2f
            val down = SystemClock.uptimeMillis()
            decor.dispatchTouchEvent(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, 1f, 0))
            decor.dispatchTouchEvent(MotionEvent.obtain(down, down + 50, MotionEvent.ACTION_UP, x, 1f, 0))
        }
        compose.waitForIdle()
    }

    private fun pressBack() {
        compose.runOnUiThread { ShadowDialog.getLatestDialog().onBackPressed() }
        compose.waitForIdle()
    }

    private fun setDiagnostics(state: WorkbenchState, backend: FakeWorkspaceBackend, errors: Int, warnings: Int) {
        val path = "${backend.root}/src/main.rs"
        state.diagnostics[path] = List(errors) { Diagnostic(1, 0, 1, 1, 1, "error $it", "rustc", "E0308") } +
            List(warnings) { Diagnostic(2, 0, 2, 1, 2, "warning $it", "rust-analyzer", "unused_variables") }
    }

    @Test
    fun theBottomRowHasTheStatusPanelAndTheViewsAndNoStatusBar() {
        workbench()
        compose.onNodeWithTag(PHONE_STATUS_BUTTON_TAG).assertIsDisplayed()
        // Every target is at least 48 dp.
        compose.onNodeWithTag(PHONE_STATUS_BUTTON_TAG).assertWidthIsAtLeast(48.dp)
        compose.onNodeWithTag(PHONE_STATUS_BUTTON_TAG).assertHeightIsAtLeast(48.dp)
        for (label in listOf("Files", "Search", "Source Control", "Terminal")) {
            compose.onNodeWithContentDescription(label).assertHasClickAction()
        }
        // The status bar's items are not drawn on a phone: they are tiles of the panel.
        compose.onNodeWithContentDescription("Errors").assertDoesNotExist()
        compose.onNodeWithContentDescription("Notifications").assertDoesNotExist()
    }

    @Test
    fun theStatusPanelOpensAsASheetWithTheProjectAndTheFileGroups() {
        workbench()
        openPanel()
        compose.onNodeWithTag(PHONE_STATUS_SHEET_TAG).assertIsDisplayed()
        compose.onNodeWithText("PROJECT").assertIsDisplayed()
        compose.onNodeWithText("MAIN.RS").assertIsDisplayed()
        compose.onNodeWithTag("phone-tile-problems").assertIsDisplayed()
        compose.onNodeWithTag("phone-tile-position").assertIsDisplayed()
    }

    @Test
    fun backAndATapOutsideDismissTheSheet() {
        workbench()
        openPanel()
        compose.onNodeWithTag(PHONE_STATUS_SHEET_TAG).assertIsDisplayed()
        pressBack()
        compose.onNodeWithTag(PHONE_STATUS_SHEET_TAG).assertDoesNotExist()

        openPanel()
        // The scrim is the dialog window above the sheet: a touch there, outside the sheet, closes it.
        tapTheScrim()
        compose.onNodeWithTag(PHONE_STATUS_SHEET_TAG).assertDoesNotExist()
    }

    @Test
    fun theStatusButtonIsKeyboardReachableAndBackClosesTheSheet() {
        workbench()
        // Enter cannot be injected into a dialog window in Robolectric, so keyboard reachability is asserted through the
        // semantics the keyboard uses: a click action and a focus request.
        compose.onNodeWithTag(PHONE_STATUS_BUTTON_TAG).assertHasClickAction()
        compose.onNode(hasTestTag(PHONE_STATUS_BUTTON_TAG) and SemanticsMatcher.keyIsDefined(SemanticsActions.RequestFocus))
            .assertExists()
        openPanel()
        compose.onNodeWithTag(PHONE_STATUS_SHEET_TAG).assertIsDisplayed()
        pressBack()
        compose.onNodeWithTag(PHONE_STATUS_SHEET_TAG).assertDoesNotExist()
    }

    @Test
    fun aTileClosesTheSheetAndThenRunsItsAction() {
        val backend = FakeWorkspaceBackend()
        val state = workbench(backend) { setDiagnostics(it, backend, errors = 2, warnings = 1) }
        openPanel()
        compose.onNodeWithTag("phone-tile-problems").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(PHONE_STATUS_SHEET_TAG).assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(state.panelVisible)
            assertEquals(PanelTab.Problems, state.panelTab)
        }
    }

    @Test
    fun theTerminalTileShowsTheFerruxStateInWords() {
        var ferrux: FerruxStatus = FerruxStatus.NotPaired
        val state = workbench(backend = FakeWorkspaceBackend(ferruxProvider = { ferrux }))
        compose.runOnIdle { state.refreshFerruxStatus() }
        openPanel()
        compose.onNodeWithContentDescription("Terminal, Ferrux not paired").assertHasClickAction()
        compose.onNodeWithTag(PHONE_STATUS_SHEET_TAG).performTouchInput { click(Offset(center.x, -20f)) }
        compose.waitForIdle()
        compose.runOnIdle {
            ferrux = FerruxStatus.Ready("Ferrux (API v1)")
            state.refreshFerruxStatus()
        }
        openPanel()
        compose.onNodeWithContentDescription("Terminal, Ferrux ready").assertHasClickAction()
    }

    @Test
    fun theButtonNamesErrorsAndWarningsInWords() {
        val backend = FakeWorkspaceBackend()
        val state = workbench(backend)
        compose.runOnIdle { setDiagnostics(state, backend, errors = 1, warnings = 1) }
        compose.onNodeWithContentDescription("Status panel, 1 error, 1 warning").assertIsDisplayed()
    }

    @Test
    fun aWarningOnlyBadgeNamesTheWarningsAndNoError() {
        val backend = FakeWorkspaceBackend()
        val state = workbench(backend)
        compose.runOnIdle { setDiagnostics(state, backend, errors = 0, warnings = 2) }
        compose.onNodeWithContentDescription("Status panel, 2 warnings").assertIsDisplayed()
    }

    @Test
    fun withoutAFileTheFileTilesAreHiddenAndSettingsAndExtensionsStayReachable() {
        workbench(start = null)
        openPanel()
        compose.onNodeWithTag("phone-tile-position").assertDoesNotExist()
        compose.onNodeWithTag("phone-tile-encoding").assertDoesNotExist()
        compose.onNodeWithTag("phone-tile-settings").assertIsDisplayed()
        compose.onNodeWithTag("phone-tile-extensions").assertIsDisplayed()
    }

    @Test
    fun severalCursorsShowTheCountUnderTheCaret() {
        val state = workbench()
        compose.runOnIdle { (state.editor as CodeEditorView).insertCursor(above = false) }
        openPanel()
        compose.onNodeWithContentDescription("Ln 2, Col 1, 2 cursors").assertIsDisplayed()
    }

    @Test
    fun theKeysRowKeepsStatusAndHistoryPinnedAndItsAlternatesWork() {
        workbench(keyboard = true)
        // The button stays at the left while the keys scroll under it.
        compose.onNodeWithTag(PHONE_STATUS_BUTTON_TAG).assertIsDisplayed()
        compose.onNodeWithContentDescription("Undo").assertHasClickAction()
        compose.onNodeWithContentDescription("Redo").assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithContentDescription(",").performScrollTo()
        compose.onNodeWithContentDescription("Undo").assertIsDisplayed()
        compose.onNodeWithContentDescription("Redo").assertIsDisplayed()
        openPanel()
        compose.onNodeWithTag(PHONE_STATUS_SHEET_TAG).assertIsDisplayed()
        pressBack()

        // Long press on "(" opens its alternates in a popup. Choosing one (which inserts "()") is covered by the
        // symbols audit in UiAuditScreenshotTest, so this test only proves the popup opens from the keys row.
        // The keys row was scrolled to the comma above, so "(" is off-screen until it is scrolled back into view.
        compose.onNodeWithContentDescription("(").performScrollTo().performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNode(isPopup()).assertExists()
        compose.onNode(hasText("()") and hasAnyAncestor(isPopup()), useUnmergedTree = true).assertExists()
    }
}
