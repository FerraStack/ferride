package dev.ferride.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dev.ferride.editor.Sel
import dev.ferride.workbench.FakeWorkspaceBackend
import dev.ferride.workbench.InMemorySettingsStore
import dev.ferride.workbench.SideView
import dev.ferride.workbench.WorkbenchState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Screenshots of the states fixed by the interface audit (docs/ui-audit-2026-12.md), light and dark:
 * `ui_<state>_<light|dark>.png` in `app/build/outputs/roborazzi/`.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)
class UiAuditScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private fun shoot(
        name: String,
        dark: Boolean,
        backend: FakeWorkspaceBackend = FakeWorkspaceBackend(),
        openFirst: String? = "src/main.rs",
        wholeScreen: Boolean = false,
        fontScale: Float = 1f,
        setup: (WorkbenchState) -> Unit = {},
    ) {
        val state = WorkbenchState(
            backend,
            CoroutineScope(Dispatchers.Unconfined),
            Dispatchers.Unconfined,
            settingsStore = InMemorySettingsStore(null),
        )
        state.systemDark = dark
        state.start(openFirst)
        setup(state)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false)
            }
        }
        compose.waitForIdle()
        val path = "build/outputs/roborazzi/${name}_${if (dark) "dark" else "light"}.png"
        if (wholeScreen) captureScreenRoboImage(path) else compose.onRoot().captureRoboImage(path)
    }

    /** A long branch name is shortened with an ellipsis; the cursor position and language stay visible. */
    private val longBranch get() = FakeWorkspaceBackend(branch = "feature/a-very-long-branch-name-for-the-status-bar")

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun statusLongBranchDark() = shoot("ui_status_long_branch", dark = true, backend = longBranch)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun statusLongBranchLight() = shoot("ui_status_long_branch", dark = false, backend = longBranch)

    /** Three-button save dialog at 150% font scale: the buttons wrap instead of running off the dialog. */
    private fun closeDialog(s: WorkbenchState) {
        val tab = s.activeTab!!
        val m = tab.model!!
        m.selection = Sel.caret(0)
        m.insert("// edit\n", true)
        s.onEditorChanged(tab, contentChanged = true)
        s.requestCloseTab(s.activeIndex)
    }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun closeDialogLargeFontDark() =
        shoot("ui_close_dialog_font150", dark = true, wholeScreen = true, fontScale = 1.5f, setup = ::closeDialog)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun closeDialogLargeFontLight() =
        shoot("ui_close_dialog_font150", dark = false, wholeScreen = true, fontScale = 1.5f, setup = ::closeDialog)

    /** No tab open, landscape phone: the start links scroll instead of being cut off. */
    @Test @Config(qualifiers = "w640dp-h360dp-land-xhdpi")
    fun emptyEditorLandscapeDark() = shoot("ui_empty_landscape", dark = true, openFirst = null)

    @Test @Config(qualifiers = "w640dp-h360dp-land-xhdpi")
    fun emptyEditorLandscapeLight() = shoot("ui_empty_landscape", dark = false, openFirst = null)

    /** File badges on the light side bar (darkened) and the dark one (unchanged). */
    private fun explorerWithBadges(s: WorkbenchState) {
        s.openFile("${s.backend.root}/web/app.ts", preview = true)
        s.toggleDir("${s.backend.root}/web")
        s.showView(SideView.Explorer)
    }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun explorerBadgesLight() = shoot("ui_explorer_badges", dark = false, setup = ::explorerWithBadges)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun explorerBadgesDark() = shoot("ui_explorer_badges", dark = true, setup = ::explorerWithBadges)
}
