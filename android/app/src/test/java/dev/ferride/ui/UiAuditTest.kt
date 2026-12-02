package dev.ferride.ui

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.view.WindowCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import dev.ferride.scm.FakeScmProvider
import dev.ferride.scm.FakeScmRepo
import dev.ferride.scm.ScmOperation
import dev.ferride.theme.DarkModern
import dev.ferride.theme.LightModern
import dev.ferride.theme.VsCodeTheme
import dev.ferride.workbench.FakeWorkspaceBackend
import dev.ferride.workbench.PanelTab
import dev.ferride.workbench.RecentFolder
import dev.ferride.workbench.SideView
import dev.ferride.workbench.WorkbenchState
import dev.ferride.workbench.WorkspaceHost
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

/**
 * Regression tests for the interface audit (docs/ui-audit-2026-12.md): behaviour and semantics that a
 * screenshot can't show. The visual states are in [UiAuditScreenshotTest].
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
class UiAuditTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun workbench(): WorkbenchState =
        WorkbenchState(FakeWorkspaceBackend(), CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)

    // ----- UI-001: settings number box ------------------------------------------------------

    @Test
    fun numberInputAppliesOnlyValuesInsideTheRange() {
        assertNull("a lone 1 is below the font size range", acceptedNumber("1", 6..48))
        assertEquals(14, acceptedNumber("14", 6..48))
        assertNull(acceptedNumber("49", 6..48))
        assertNull(acceptedNumber("", 6..48))
        assertEquals(1, acceptedNumber("1", 1..16))
    }

    @Test
    fun fontSizeCanBeTypedWithATransientOutOfRangeDigit() {
        val state = workbench()
        state.start("src/main.rs")
        state.openSettings()
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.waitForIdle()
        val before = state.settings.fontSize

        // "1" on the way to "20" is not a valid size: it must not be clamped and applied.
        compose.onNodeWithContentDescription("Font Size").performTextReplacement("1")
        compose.waitForIdle()
        assertEquals(before, state.settings.fontSize)

        compose.onNodeWithContentDescription("Font Size").performTextReplacement("20")
        compose.waitForIdle()
        assertEquals(20, state.settings.fontSize)
    }

    // ----- UI-002 / UI-003: Find widget keyboard action and Back -----------------------------

    @Test
    fun findFieldSearchKeyMovesToTheNextMatch() {
        val state = workbench()
        state.start("src/main.rs")
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.waitForIdle()
        state.openFind(replace = false)
        state.find.query = "counts"
        compose.waitForIdle()
        assertEquals(-1, state.find.current)

        compose.onNodeWithContentDescription("Find").performImeAction()
        compose.waitForIdle()
        assertTrue("the keyboard's search key steps to a match", state.find.current >= 0)
    }

    @Test
    fun backClosesTheFindWidgetBeforeLeavingTheApp() {
        val state = workbench()
        state.start("src/main.rs")
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.waitForIdle()
        state.openFind(replace = false)
        compose.waitForIdle()
        assertTrue(state.find.visible)

        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertFalse("Back closes Find", state.find.visible)
    }

    @Test
    fun replaceFieldSearchActionEditsTheCurrentMatchBeforeBackClosesFind() {
        val state = workbench()
        state.start("src/main.rs")
        val original = state.activeModel!!.text()
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.runOnIdle { state.openFind(replace = true) }
        val find = compose.onNodeWithContentDescription("Find")
        val replace = compose.onNodeWithContentDescription("Replace")
        find.performTextReplacement("HashMap")
        find.performImeAction()
        replace.performTextReplacement("Table")
        replace.performImeAction()
        compose.runOnIdle {
            assertEquals(original.replaceFirst("HashMap", "Table"), state.activeModel!!.text())
            assertEquals(2, state.findMatchesInActive().size)
            assertTrue(state.find.visible)
            compose.activity.onBackPressedDispatcher.onBackPressed()
            assertFalse(state.find.visible)
        }
    }

    private fun assertDarkIcons(expectedStatus: Boolean, expectedNavigation: Boolean = expectedStatus) {
        val window = compose.activity.window
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        assertEquals(expectedStatus, controller.isAppearanceLightStatusBars)
        assertEquals(expectedNavigation, controller.isAppearanceLightNavigationBars)
    }

    private fun assertMismatchedTheme(appTheme: String, iconsDark: Boolean, systemNight: Int) {
        assertEquals(systemNight, compose.activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK)
        val state = workbench()
        state.systemDark = systemNight == Configuration.UI_MODE_NIGHT_YES
        state.updateSettings { it.copy(colorTheme = appTheme, autoDetectColorScheme = false) }
        state.start()
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.runOnIdle { assertDarkIcons(iconsDark) }
    }

    @Test @Config(qualifiers = "w411dp-h914dp-normal-long-notround-any-notnight-420dpi-keyshidden-nonav")
    fun forcedDarkThemeOnLightSystemHasLightIcons() =
        assertMismatchedTheme(DarkModern.name, iconsDark = false, Configuration.UI_MODE_NIGHT_NO)

    @Test @Config(qualifiers = "w411dp-h914dp-normal-long-notround-any-night-420dpi-keyshidden-nonav")
    fun forcedLightThemeOnDarkSystemHasDarkIcons() =
        assertMismatchedTheme(LightModern.name, iconsDark = true, Configuration.UI_MODE_NIGHT_YES)

    @Test
    fun darkTypedCustomThemeCanHaveDarkIconsOnWhiteChrome() {
        val custom = VsCodeTheme.parse("""{"name":"White Chrome","type":"dark","colors":{"activityBar.background":"#FFFFFF"}}""")
        val state = WorkbenchState(FakeWorkspaceBackend(), CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined,
            extraThemes = listOf(custom))
        state.systemDark = false
        state.updateSettings { it.copy(colorTheme = custom.name, autoDetectColorScheme = false) }
        state.start()
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.runOnIdle {
            assertTrue(state.colors.isDark)
            assertDarkIcons(true)
            // Independently verify the platform flags when the two painted surfaces differ.
            val window = compose.activity.window
            applySystemBarAppearance(window, window.decorView, status = Color.White, navigation = Color.Black)
            assertDarkIcons(expectedStatus = true, expectedNavigation = false)
        }
    }

    private fun contrast(a: Color, b: Color): Float {
        val hi = maxOf(a.luminance(), b.luminance())
        val lo = minOf(a.luminance(), b.luminance())
        return (hi + 0.05f) / (lo + 0.05f)
    }

    @Test
    fun fileBadgesMeetContrastOnSelectedAndUnselectedRowsInBothThemes() {
        val names = listOf(
            "a.rs", "a.py", "a.ts", "a.tsx", "a.js", "a.jsx", "a.json", "a.md", "a.toml", "a.c", "a.h", "a.cpp",
            "a.go", "a.java", "a.kt", "a.html", "a.css", "a.yaml", "a.sh", "a.sql", "a.txt", ".bashrc", "Cargo.lock",
        )
        for (theme in listOf(DarkModern, LightModern)) for (selected in listOf(false, true)) {
            val background = explorerRowBackground(theme, selected)
            for (name in names) {
                val (_, raw) = fileBadge(name)
                val ratio = contrast(badgeColorOn(raw, background), background)
                assertTrue("${theme.name} selected=$selected $name contrast $ratio", ratio >= 3f)
            }
        }
        assertTrue(contrast(fileBadge("a.ts").second, explorerRowBackground(DarkModern, true)) < 3f)
        assertTrue(contrast(fileBadge("a.js").second, explorerRowBackground(LightModern, false)) < 3f)
    }

    @Test
    fun settingsCheckboxExposesRoleAndTogglesViaSemantics() {
        val state = workbench()
        state.start()
        state.openSettings()
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.onNodeWithContentDescription("Search settings").performTextReplacement("Auto Detect Color Scheme")
        val checkbox = compose.onNode(hasRole(Role.Checkbox) and hasText("Follow the system light/dark mode with Ferride Light/Dark Modern."))
        checkbox.assertIsOn().assertHasClickAction().performClick()
        checkbox.assertIsOff().performClick()
        checkbox.assertIsOn()
        compose.runOnIdle { assertTrue(state.settings.autoDetectColorScheme) }
    }

    @Test
    fun statusIconsExposeRealActionsAndSyncProgressDoesNotPretendToBeAButton() {
        val backend = FakeWorkspaceBackend()
        val repo = FakeScmRepo(backend.root)
        val state = WorkbenchState(backend, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined,
            scmProvider = FakeScmProvider(repo))
        state.start()
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.onNode(hasRole(Role.Button) and hasContentDescription("Notifications")).performClick()
        compose.runOnIdle { assertTrue(state.panelVisible); assertEquals(PanelTab.Output, state.panelTab) }
        compose.onNode(hasRole(Role.Button) and hasContentDescription("Sync Changes")).assertHasClickAction()
        compose.runOnIdle {
            state.scm.operation = ScmOperation("Fetching branch")
        }
        compose.onNodeWithContentDescription("Syncing").assertHasNoClickAction()
        compose.runOnIdle {
            state.scm.operation = null
            repo.headState = repo.headState.copy(upstream = null)
            state.scm.refresh()
        }
        compose.onNode(hasRole(Role.Button) and hasContentDescription("Publish Branch")).performClick()
        compose.runOnIdle { assertEquals("origin/main", state.scm.head?.upstream) }
    }

    @Test
    fun explorerRowsExposeStateAndActivateFromTheAccessibilityTree() {
        val state = workbench()
        state.start()
        state.showView(SideView.Explorer)
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        val folder = compose.onNode(hasRole(Role.Button) and hasText("web"))
        folder.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed")).performClick()
        folder.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        compose.onNode(hasRole(Role.Button) and hasText("app.ts")).performClick()
        compose.runOnIdle {
            assertEquals("app.ts", state.activeTab?.name)
            assertFalse(state.sideBarVisible)
        }
    }

    @Test
    fun recentFolderActivatesViaSemantics() {
        val next = FakeWorkspaceBackend(name = "Sample project")
        val recent = RecentFolder(next.kind, next.root, next.name)
        val host = object : WorkspaceHost {
            override val projectsDir = "/sample"
            override fun pickFolder() = error("not needed")
            override fun openLocal(path: String) = next.also { assertEquals(it.root, path) }
            override fun loadRecents() = listOf(recent)
        }
        val state = WorkbenchState(FakeWorkspaceBackend(), CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined,
            host = host)
        state.start(openFirst = null, showWelcome = true)
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.onNode(hasRole(Role.Button) and hasText(next.name)).assertHasClickAction().performClick()
        compose.runOnIdle { assertEquals(next.root, state.backend.root) }
    }

    @Test
    fun codiconsExposeOnlyIntentionalDescriptionsInTheMergedTree() {
        val state = workbench()
        state.start()
        state.showView(SideView.Explorer)
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.onNode(hasRole(Role.Button) and hasContentDescription("New File…")).assertHasClickAction()
        val privateUseText = SemanticsMatcher("has a private-use glyph as readable text") { node ->
            node.config.getOrElse(SemanticsProperties.Text) { emptyList() }
                .any { label -> label.text.any { it in ''..'' } }
        }
        assertTrue(compose.onAllNodes(privateUseText).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun symbolsAlternatesStayInsideTheVisibleWindowNearEitherEdge() {
        val position = KeyAlternatesPosition(gap = 8)
        val content = IntSize(416, 96)
        val window = IntSize(640, 800)
        fun place(key: IntRect) = position.calculatePosition(key, window, LayoutDirection.Ltr, content)
        assertEquals(IntOffset(0, 596), place(IntRect(0, 700, 96, 796)))
        assertEquals(IntOffset(224, 596), place(IntRect(544, 700, 640, 796)))
        assertEquals(IntOffset(224, 112), place(IntRect(544, 8, 640, 104)))
    }

    // ----- UI-006 / UI-007: wording ----------------------------------------------------------

    @Test
    fun searchSummaryUsesTheSingular() {
        assertEquals("1 result in 1 file", searchSummary(1, 1, false))
        assertEquals("3 results in 1 file", searchSummary(3, 1, false))
        assertEquals("3 results in 2 files", searchSummary(3, 2, false))
        assertEquals("0 results in 0 files (truncated)", searchSummary(0, 0, true))
    }

    @Test
    fun gitStatusLettersAreSpelledOutForScreenReaders() {
        assertEquals("Modified", changeStatusName("M"))
        assertEquals("Untracked", changeStatusName("U"))
        assertEquals("Deleted", changeStatusName("D"))
        assertEquals("Conflict", changeStatusName("!"))
        assertEquals("X", changeStatusName("X"))
    }
}
