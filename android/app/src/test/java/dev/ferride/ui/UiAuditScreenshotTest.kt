package dev.ferride.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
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
import dev.ferride.editor.Sel
import dev.ferride.scm.FakeScmProvider
import dev.ferride.scm.FakeScmRepo
import dev.ferride.workbench.FakeWorkspaceBackend
import dev.ferride.workbench.InMemorySettingsStore
import dev.ferride.workbench.SideView
import dev.ferride.workbench.WorkbenchState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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

/** Check rendered line geometry against unclipped text bounds, not just whether a bit of the node is visible. */
internal fun SemanticsNodeInteraction.assertWholeText(allowEllipsis: Boolean = false): Rect {
    assertIsDisplayed()
    val node = fetchSemanticsNode()
    val layouts = mutableListOf<TextLayoutResult>()
    performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
    val result = layouts.single()
    assertTrue("text should not overflow: ${result.layoutInput.text}", allowEllipsis || !result.hasVisualOverflow)
    val position = node.positionInRoot
    val clip = node.boundsInRoot
    for (line in 0 until result.lineCount) {
        val label = result.layoutInput.text
        assertTrue("$label left is clipped", position.x + result.getLineLeft(line) >= clip.left - 1)
        assertTrue("$label right is clipped", position.x + result.getLineRight(line) <= clip.right + 1)
        assertTrue("$label top is clipped", position.y + result.getLineTop(line) >= clip.top - 1)
        assertTrue("$label bottom is clipped", position.y + result.getLineBottom(line) <= clip.bottom + 1)
    }
    return clip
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
        setup: (WorkbenchState) -> Unit = {},
    ): WorkbenchState {
        val state = WorkbenchState(
            backend,
            CoroutineScope(Dispatchers.Unconfined),
            Dispatchers.Unconfined,
            settingsStore = InMemorySettingsStore(settings),
            scmProvider = FakeScmProvider(repo),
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
        return state
    }

    private fun capture(name: String, dark: Boolean, wholeScreen: Boolean = false) {
        val path = "build/outputs/roborazzi/${name}_${if (dark) "dark" else "light"}.png"
        if (wholeScreen) captureScreenRoboImage(path) else compose.onRoot().captureRoboImage(path)
    }

    private fun text(label: String) = compose.onNodeWithText(label, useUnmergedTree = true)

    private fun statusLongBranch(dark: Boolean) {
        val branch = "feature/a-very-long-branch-name-for-the-status-bar"
        show(dark, backend = FakeWorkspaceBackend(branch = branch), fontScale = 1.5f)
        text(branch).assertWholeText(allowEllipsis = true)
        text("Ln 1, Col 1").assertWholeText()
        text("Rust").assertWholeText()
        compose.onNodeWithContentDescription("Notifications").assertIsDisplayed()
        capture("ui_status_long_branch_font150", dark)
    }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun statusLongBranchDark() = statusLongBranch(dark = true)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun statusLongBranchLight() = statusLongBranch(dark = false)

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
            val model = tab.model!!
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
            reopened.model!!.selection = Sel.caret(0)
            reopened.model!!.insert("// save this edit\n", true)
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
            val bounds = text(label).assertWholeText()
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
        val state = show(dark)
        val original = state.activeModel!!.text()
        val key = compose.onNode(hasContentDescription("(") and hasRole(Role.Button))
        key.performTouchInput { longClick() }
        val popup = compose.onNode(isPopup()).fetchSemanticsNode()
        val popupOrigin = popup.positionOnScreen
        val keyOrigin = key.fetchSemanticsNode().positionOnScreen
        assertTrue("alternates must sit above the key", popupOrigin.y + popup.size.height <= keyOrigin.y)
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

    private fun settingsTheme(dark: Boolean) {
        val state = show(dark) { it.openSettings() }
        compose.onNodeWithContentDescription("Search settings").performTextReplacement("Color Theme")
        val system = "Automatic (System)"
        val explicit = if (dark) "Ferride Light Modern" else "Ferride Dark Modern"
        text(system).assertWholeText()
        capture("ui_settings_automatic", dark)
        compose.runOnIdle { state.updateSettings { it.copy(autoDetectColorScheme = false) } }
        val unset = "System Default (No Override)"
        text(unset).assertWholeText()
        capture("ui_settings_no_override", dark)
        compose.onNode(hasText(unset) and hasRole(Role.DropdownList)).performClick()
        compose.onNode(hasText(explicit) and hasClickAction()).performClick()
        text(explicit).assertWholeText()
        capture("ui_settings_explicit", dark = !dark)
        compose.runOnIdle {
            assertFalse(state.settings.autoDetectColorScheme)
            assertEquals(explicit, state.colors.name)
        }
    }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun automaticThemeOnLightSystem() = settingsTheme(dark = false)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun automaticThemeOnDarkSystem() = settingsTheme(dark = true)
}
