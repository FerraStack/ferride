package dev.ferride.ui

import android.content.res.Configuration
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.click
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.view.WindowCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import dev.ferride.core.FileNode
import dev.ferride.core.LspCompletion
import dev.ferride.scm.FakeScmProvider
import dev.ferride.scm.FakeScmRepo
import dev.ferride.scm.ScmOperation
import dev.ferride.theme.DarkModern
import dev.ferride.theme.LocalWorkbenchColors
import dev.ferride.theme.LightModern
import dev.ferride.theme.VsCodeTheme
import dev.ferride.workbench.FakeWorkspaceBackend
import dev.ferride.workbench.HoverPopupState
import dev.ferride.workbench.CompletionPopupState
import dev.ferride.workbench.ContextMenuItem
import dev.ferride.workbench.ContextMenuRequest
import dev.ferride.workbench.PanelTab
import dev.ferride.workbench.RecentFolder
import dev.ferride.workbench.SideView
import dev.ferride.workbench.WorkbenchState
import dev.ferride.workbench.WorkspaceHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

    private fun settingsWorkbench(): WorkbenchState {
        val state = workbench()
        state.start("src/main.rs")
        state.openSettings()
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.waitForIdle()
        return state
    }

    @Test
    fun fontSizeCanBeTypedOneDigitAtATimeIntoTheSameField() {
        val state = settingsWorkbench()
        val before = state.settings.fontSize
        val field = compose.onNodeWithContentDescription("Font Size")

        // "1" on the way to "17" is not a valid size: it stays visible, nothing is clamped or applied.
        field.performTextReplacement("1")
        compose.waitForIdle()
        field.assertTextEquals("1")
        assertEquals(before, state.settings.fontSize)

        // The second digit goes into the same focused field and completes a valid value.
        field.performTextInput("7")
        compose.waitForIdle()
        field.assertTextEquals("17")
        assertEquals(17, state.settings.fontSize)

        field.performTextReplacement("")
        compose.waitForIdle()
        field.assertTextEquals("")
        assertEquals("an empty box is not applied", 17, state.settings.fontSize)
        field.performTextInput("2")
        field.performTextInput("0")
        compose.waitForIdle()
        field.assertTextEquals("20")
        assertEquals(20, state.settings.fontSize)
    }

    @Test
    fun tabSizeKeepsAnOutOfRangeEditVisibleAndRestoresTheSavedValueOnBlur() {
        val state = settingsWorkbench()
        val tab = compose.onNodeWithContentDescription("Tab Size")

        tab.performTextReplacement("2")
        compose.waitForIdle()
        assertEquals(2, state.settings.tabSize)
        tab.performTextInput("0")
        compose.waitForIdle()
        tab.assertTextEquals("20")
        assertEquals("20 is above the 1..16 range, so the saved value is untouched", 2, state.settings.tabSize)

        // Moving focus to another field restores the saved value in the box.
        compose.onNodeWithContentDescription("Search settings").performSemanticsAction(SemanticsActions.RequestFocus)
        compose.waitForIdle()
        tab.assertTextEquals("2")
        assertEquals(2, state.settings.tabSize)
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

    private val badgeNames = listOf(
        "a.rs", "a.py", "a.ts", "a.tsx", "a.js", "a.jsx", "a.json", "a.md", "a.toml", "a.c", "a.h", "a.cpp",
        "a.go", "a.java", "a.kt", "a.html", "a.css", "a.yaml", "a.sh", "a.sql", "a.txt", ".bashrc", "Cargo.lock",
    )

    private fun assertBadgesReadable(theme: dev.ferride.theme.WorkbenchColors, selected: Boolean) {
        val surface = explorerRowSurface(theme, selected)
        assertEquals("the rendered surface is opaque", 1f, surface.alpha, 0f)
        for (name in badgeNames) {
            val (_, raw) = fileBadge(name)
            val ratio = contrast(badgeColorOn(raw, surface), surface)
            assertTrue("${theme.name} selected=$selected $name contrast $ratio", ratio >= BADGE_MIN_CONTRAST)
        }
    }

    @Test
    fun fileBadgesMeetContrastOnSelectedAndUnselectedRowsInBothThemes() {
        for (theme in listOf(DarkModern, LightModern)) for (selected in listOf(false, true)) assertBadgesReadable(theme, selected)
        assertTrue(contrast(fileBadge("a.ts").second, explorerRowSurface(DarkModern, true)) < 3f)
        assertTrue(contrast(fileBadge("a.js").second, explorerRowSurface(LightModern, false)) < 3f)
    }

    /** A translucent side bar and selection paint over the opaque chrome; contrast is measured on that stack, not on black. */
    @Test
    fun fileBadgesMeetContrastOnTranslucentThemes() {
        val whiteChrome = LightModern.copy(
            name = "Translucent White",
            activityBarBackground = Color.White,
            sideBarBackground = Color.Transparent,
            listActiveSelectionBackground = Color(0x330060C0),
        )
        val glassOnDark = DarkModern.copy(
            name = "Translucent Dark",
            activityBarBackground = Color(0xFF101010),
            sideBarBackground = Color(0x1AFFFFFF),
            listActiveSelectionBackground = Color(0x4D0078D4),
        )
        for (theme in listOf(whiteChrome, glassOnDark)) for (selected in listOf(false, true)) assertBadgesReadable(theme, selected)

        // The docked Explorer of the white theme really is white: over black the yellow JS looked fine (13.96:1).
        assertEquals(Color.White, explorerRowSurface(whiteChrome, selected = false))
        val js = fileBadge("a.js").second
        assertTrue("raw JS yellow is unreadable on the rendered white surface", contrast(js, Color.White) < 1.6f)
        assertTrue(badgeColorOn(js, explorerRowSurface(whiteChrome, false)) != js)
        // Selected = selection layer over the side bar layer over the chrome, painted once.
        assertEquals(
            whiteChrome.listActiveSelectionBackground.compositeOver(Color.White),
            explorerRowSurface(whiteChrome, selected = true),
        )
    }

    private fun assertReadableOn(label: String, theme: dev.ferride.theme.WorkbenchColors, surface: Color) {
        assertEquals("$label surface is opaque", 1f, surface.alpha, 0f)
        for (name in badgeNames) {
            val ratio = contrast(badgeColorOn(fileBadge(name).second, surface), surface)
            assertTrue("${theme.name} $label $name contrast $ratio", ratio >= BADGE_MIN_CONTRAST)
        }
    }

    private val translucentChrome = LightModern.copy(
        name = "Translucent Editor",
        activityBarBackground = Color(0xFF202020),
        editorBackground = Color(0x66FFFFFF),
        editorGroupHeaderBackground = Color(0x33FFFFFF),
        tabActiveBackground = Color(0x4DFFFFFF),
        tabInactiveBackground = Color(0x33000000),
        quickInputBackground = Color(0xB3303030),
        listActiveSelectionBackground = Color(0x660078D4),
    )

    /** 9 sp lettering needs 4.5:1: the built-in light Python blue was 3.45:1 and passed the old 3:1 floor. */
    @Test
    fun badgeInkNeedsBodyTextContrastNotTheLargeTextFloor() {
        val py = fileBadge("a.py").second
        val lightRow = explorerRowSurface(LightModern, selected = false)
        assertTrue("raw Python blue sits between the two floors: ${contrast(py, lightRow)}", contrast(py, lightRow) in 3f..4.5f)
        assertTrue(badgeColorOn(py, lightRow) != py)
        assertTrue(contrast(badgeColorOn(py, lightRow), lightRow) >= BADGE_MIN_CONTRAST)
    }

    /** The Languages badge sits in a 36 dp box painted with the input background, not on the bare side bar. */
    @Test
    fun languagesBadgeIsMeasuredOnTheInputBackgroundItIsPaintedOn() {
        for (theme in listOf(DarkModern, LightModern, translucentChrome)) {
            val painted = theme.inputBackground.compositeOver(theme.sideBarSurface())
            assertReadableOn("Languages box", theme, painted)
        }
        // Dark Modern: TypeScript blue clears 3:1 on the bare side bar but not on the real input background.
        val ts = fileBadge("a.ts").second
        val painted = DarkModern.inputBackground.compositeOver(DarkModern.sideBarSurface())
        assertTrue(painted != DarkModern.sideBarSurface())
        assertTrue(badgeColorOn(ts, painted) != ts)
    }

    /** Tabs and breadcrumbs sit under two editor-background coats; the palette's rows under scrim + panel + row coat. */
    @Test
    fun badgesAreMeasuredOnTheTabBreadcrumbAndPaletteStacks() {
        for (theme in listOf(DarkModern, LightModern, translucentChrome)) {
            assertReadableOn("breadcrumb", theme, theme.editorContentSurface())
            for (tabBg in listOf(theme.tabActiveBackground, theme.tabInactiveBackground)) {
                assertReadableOn("tab", theme, tabBg.compositeOver(theme.editorGroupHeaderBackground.compositeOver(theme.editorContentSurface())))
            }
            for (selected in listOf(false, true)) assertReadableOn("palette selected=$selected", theme, theme.paletteRowSurface(selected))
        }
        // The second editor coat really changes a translucent theme's surface.
        assertTrue(translucentChrome.editorContentSurface() != translucentChrome.editorSurface())
        // And the palette's unselected row carries its own quick input coat on top of the panel's.
        assertTrue(translucentChrome.paletteRowSurface(false) != translucentChrome.palettePanelSurface())
    }

    /**
     * Quick Open over a docked side bar: the panel is painted on its own opaque base, so the badge surface does not
     * depend on what is under the overlay. With a black editor and a white side bar the old stack assumed the dimmed
     * editor (about #7B7B7B once the white side bar really showed through: 1.97:1 for Rust orange).
     */
    @Test
    fun quickOpenBadgesDoNotDependOnTheSurfaceUnderTheOverlay() {
        val blackWithWhiteSidebar = DarkModern.copy(
            name = "Black With White Side Bar",
            activityBarBackground = Color.Black,
            editorBackground = Color.Black,
            sideBarBackground = Color.White,
            quickInputBackground = Color(0x1A000000),
            listActiveSelectionBackground = Color(0x1A000000),
        )
        val whiteUnder = blackWithWhiteSidebar
        val blackUnder = blackWithWhiteSidebar.copy(sideBarBackground = Color.Black)
        for (selected in listOf(false, true)) {
            assertEquals(blackUnder.paletteRowSurface(selected), whiteUnder.paletteRowSurface(selected))
            assertReadableOn("quick open selected=$selected", whiteUnder, whiteUnder.paletteRowSurface(selected))
        }
        // The same checks on the other built-in themes and a translucent one.
        for (theme in listOf(DarkModern, LightModern, translucentChrome)) {
            for (selected in listOf(false, true)) assertReadableOn("quick open selected=$selected", theme, theme.paletteRowSurface(selected))
        }
    }

    // ----- UI-019/021/023/025: Search toggles, toast announcement, popup close targets, Languages actions --

    @Test
    fun messageToastIsAPoliteLiveRegion() {
        val state = workbench()
        state.start("src/main.rs")
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.runOnIdle { state.message = "Couldn't open the folder" }
        compose.waitForIdle()
        compose.onNode(hasText("Couldn't open the folder")).assertIsDisplayed()
        compose.onNode(
            hasText("Couldn't open the folder") and SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
        ).assertExists()
    }

    @Test
    fun popupCloseControlsAreNamedButtonsWithA32dpTarget() {
        var dismissed = 0
        compose.setContent {
            androidx.compose.foundation.layout.Column {
                PopupCloseButton("Dismiss hover", Color.Gray, iconSize = 16.dp) { dismissed += 1 }
                PopupCloseButton("Dismiss suggestions", Color.Gray, iconSize = 14.dp) { dismissed += 10 }
            }
        }
        val density = compose.activity.resources.displayMetrics.density
        for (name in listOf("Dismiss hover", "Dismiss suggestions")) {
            val node = compose.onNode(hasContentDescription(name) and hasRole(Role.Button))
            node.assertHasClickAction()
            val bounds = node.fetchSemanticsNode().boundsInRoot
            assertTrue("$name is ${bounds.width / density} x ${bounds.height / density} dp", bounds.width >= 32 * density - 1 && bounds.height >= 32 * density - 1)
            node.performClick()
        }
        assertEquals(11, dismissed)
    }

    private fun workbenchWithEditor(): WorkbenchState {
        val state = workbench()
        state.start("src/main.rs")
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.waitForIdle()
        return state
    }

    private fun assertDismissButton(name: String) {
        val density = compose.activity.resources.displayMetrics.density
        val node = compose.onNode(hasContentDescription(name) and hasRole(Role.Button))
        node.assertHasClickAction()
        val bounds = node.fetchSemanticsNode().boundsInRoot
        assertTrue("$name is ${bounds.width / density} x ${bounds.height / density} dp", bounds.width >= 32 * density - 1 && bounds.height >= 32 * density - 1)
        val root = compose.onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue("$name $bounds stays inside the window $root", bounds.left >= root.left && bounds.right <= root.right && bounds.top >= root.top && bounds.bottom <= root.bottom)
    }

    /** The real completion popup, in its loading and its empty state: a named 32 dp button closes it and nothing else. */
    private fun completionPopupClosesFromItsButton(loading: Boolean, message: String) {
        val state = workbenchWithEditor()
        val path = state.activeTab!!.path
        val hover = HoverPopupState(path, 0, "fn main()")
        compose.runOnIdle {
            state.lsp.showHoverForTest(hover)
            state.lsp.showCompletionForTest(
                CompletionPopupState(path = path, anchorOffset = 0, caretOffset = 0, prefix = "", items = emptyList(), loading = loading),
            )
        }
        compose.waitForIdle()
        compose.onNode(hasText(message)).assertIsDisplayed()
        // The hover card yields to the completion popup, so exactly one dismiss button is on screen.
        compose.onAllNodes(hasContentDescription("Dismiss hover")).assertCountEquals(0)
        assertDismissButton("Dismiss suggestions")
        val tabs = state.tabs.size

        compose.onNode(hasContentDescription("Dismiss suggestions") and hasRole(Role.Button)).performClick()
        compose.waitForIdle()
        compose.runOnIdle {
            assertNull("the completion popup is closed", state.lsp.completionPopup)
            assertEquals("the hover card state is untouched", hover, state.lsp.hoverPopup)
            assertEquals(tabs, state.tabs.size)
        }
        compose.onAllNodes(hasText(message)).assertCountEquals(0)
    }

    @Test
    fun loadingCompletionPopupClosesFromItsDismissButton() = completionPopupClosesFromItsButton(loading = true, message = "Loading suggestions…")

    @Test
    fun emptyCompletionPopupClosesFromItsDismissButton() = completionPopupClosesFromItsButton(loading = false, message = "No suggestions")

    @Test
    fun hoverCardClosesFromItsDismissButton() {
        val state = workbenchWithEditor()
        val path = state.activeTab!!.path
        compose.runOnIdle { state.lsp.showHoverForTest(HoverPopupState(path, 0, "fn main()")) }
        compose.waitForIdle()
        compose.onNode(hasText("fn main()")).assertIsDisplayed()
        assertDismissButton("Dismiss hover")
        compose.onAllNodes(hasContentDescription("Dismiss suggestions")).assertCountEquals(0)

        compose.onNode(hasContentDescription("Dismiss hover") and hasRole(Role.Button)).performClick()
        compose.waitForIdle()
        compose.runOnIdle {
            assertNull("the hover card is closed", state.lsp.hoverPopup)
            assertNull(state.lsp.completionPopup)
        }
        compose.onAllNodes(hasText("fn main()")).assertCountEquals(0)
    }

    @Test
    fun searchTogglesAreSwitchesWithAStateAndAFullSizeTarget() {
        val state = workbench()
        state.start("src/main.rs")
        state.showView(SideView.Search)
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        val density = compose.activity.resources.displayMetrics.density
        for (name in listOf("Match Case", "Match Whole Word", "Use Regular Expression")) {
            val toggle = compose.onNode(hasContentDescription(name) and hasRole(Role.Switch))
            toggle.assertHasClickAction()
            toggle.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Off"))
            // The semantics node and the click target are the whole 28 dp slot; only the painted chip inside is inset.
            val bounds = toggle.fetchSemanticsNode().boundsInRoot
            assertEquals("$name width", 28 * density, bounds.width, 1f)
            assertEquals("$name height", 28 * density, bounds.height, 1f)
        }
        val regex = compose.onNode(hasContentDescription("Use Regular Expression"))
        // A tap in the 2 dp margin of the slot (outside the painted 24 dp chip) still toggles it.
        regex.performTouchInput { click(Offset(density * 1f, height / 2f)) }
        compose.waitForIdle()
        regex.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "On"))
        compose.runOnIdle { assertTrue(state.searchRegex) }
        regex.performClick()
        compose.waitForIdle()
        regex.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Off"))
        compose.runOnIdle { assertFalse(state.searchRegex) }
    }

    @Test
    fun languageServerActionsAreButtonsWhenFerruxIsReady() {
        val backend = FakeWorkspaceBackend(ferruxProvider = { dev.ferride.core.FerruxStatus.Ready("Ferrux (API v1)") })
        val state = WorkbenchState(backend, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)
        state.start("src/main.rs")
        state.showView(SideView.Languages)
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.waitForIdle()
        val start = compose.onAllNodes(hasText("Start") and hasRole(Role.Button))
        assertTrue("a stopped language server offers a Start button", start.fetchSemanticsNodes().isNotEmpty())
        start[0].assertHasClickAction()
    }

    /** A running or starting server offers Stop and Restart, both real buttons with a click action. */
    private fun languageServerActionsWhile(status: dev.ferride.workbench.LspServerStatus) {
        val backend = FakeWorkspaceBackend(ferruxProvider = { dev.ferride.core.FerruxStatus.Ready("Ferrux (API v1)") })
        val state = WorkbenchState(backend, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)
        state.start("src/main.rs")
        state.showView(SideView.Languages)
        val language = state.activeTab!!.model!!.language
        val spec = state.lsp.serverSpecFor(language)!!
        state.lsp.statuses[spec.key] = status
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.waitForIdle()
        for (label in listOf("Stop", "Restart")) {
            val action = compose.onAllNodes(hasText(label) and hasRole(Role.Button))
            assertTrue("a $status server offers a $label button", action.fetchSemanticsNodes().isNotEmpty())
            action[0].assertHasClickAction()
        }
        compose.onAllNodes(hasText("Start") and hasRole(Role.Button)).assertCountEquals(0)
    }

    @Test
    fun languageServerStopAndRestartAreButtonsWhileReady() =
        languageServerActionsWhile(dev.ferride.workbench.LspServerStatus.Ready("rust-analyzer"))

    @Test
    fun languageServerStopAndRestartAreButtonsWhileStarting() =
        languageServerActionsWhile(dev.ferride.workbench.LspServerStatus.Starting)

    // ----- UI-026: the Explorer context menu is modal for the keyboard --------------------------

    private fun showMenu(items: List<ContextMenuItem>, onDismiss: () -> Unit): ContextMenuRequest {
        val request = ContextMenuRequest(300f, 80f, items)
        compose.setContent {
            CompositionLocalProvider(LocalWorkbenchColors provides DarkModern) {
                Box(Modifier.fillMaxSize()) {
                    ContextMenuOverlay(request, onDismiss = onDismiss)
                }
            }
        }
        compose.waitForIdle()
        return request
    }

    private fun menuRow(label: String) = compose.onNode(hasText(label) and hasRole(Role.Button))

    private fun press(state: WorkbenchState, code: Int, meta: Int = 0): Boolean {
        var consumed = false
        compose.runOnIdle { consumed = state.dispatchKey(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, meta)) }
        compose.waitForIdle()
        return consumed
    }

    @Test
    fun contextMenuHighlightsTheKeyboardRowAndSkipsDisabledOnes() {
        var dismissed = 0
        val request = showMenu(
            listOf(
                ContextMenuItem("New File…") {},
                ContextMenuItem("Rename…", enabled = false) {},
                ContextMenuItem("Delete") {},
            ),
        ) { dismissed++ }
        menuRow("New File…").assertIsSelected()
        menuRow("Delete").assertIsNotSelected()
        menuRow("Rename…").assertIsNotSelected()

        compose.runOnIdle { request.move(1) }
        menuRow("Delete").assertIsSelected()
        menuRow("New File…").assertIsNotSelected()
        compose.runOnIdle { request.move(1) }
        menuRow("New File…").assertIsSelected()
        compose.runOnIdle { request.move(-1) }
        menuRow("Delete").assertIsSelected()
        menuRow("Rename…").assertIsNotSelected()
        assertEquals("highlighting never closes the menu", 0, dismissed)
    }

    @Test
    fun contextMenuOutsideTapAndRowActivationDismissIt() {
        val picked = mutableListOf<String>()
        var dismissed = 0
        showMenu(listOf(ContextMenuItem("Copy Path") { picked += "Copy Path" })) { dismissed++ }
        compose.onRoot().performTouchInput { click(Offset(4f, 4f)) }
        compose.runOnIdle { assertEquals("a tap outside the menu closes it", 1, dismissed) }
        assertTrue(picked.isEmpty())

        menuRow("Copy Path").performClick()
        compose.runOnIdle {
            assertEquals(2, dismissed)
            assertEquals(listOf("Copy Path"), picked)
        }
    }

    // ----- UI-026 on the real workbench: the drawer, its actions and the scrim are inert behind the menu ----------

    private val closeSideBarScrim = SemanticsMatcher("has the Close side bar click label") {
        it.config.getOrNull(SemanticsActions.OnClick)?.label == "Close side bar"
    }

    private fun menuOverARealWorkbench(): WorkbenchState {
        val state = workbench()
        state.start("src/main.rs")
        state.showView(SideView.Explorer)
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.waitForIdle()
        // Before the menu: the drawer is open and its Explorer actions and Close side bar scrim are reachable.
        compose.onNode(hasContentDescription("New File…") and hasRole(Role.Button)).assertExists()
        compose.onNode(closeSideBarScrim).assertExists()
        compose.runOnIdle {
            state.openExplorerMenu(FileNode(state.backend.name, state.backend.root, "", true, false), 40f, 40f)
        }
        compose.waitForIdle()
        return state
    }

    private fun assertBackgroundIsInert() {
        compose.onAllNodes(hasContentDescription("New File…")).assertCountEquals(0)
        compose.onAllNodes(closeSideBarScrim).assertCountEquals(0)
        compose.onAllNodesWithContentDescription("Notifications").assertCountEquals(0)
        compose.onAllNodes(hasText("main.rs")).assertCountEquals(0)
        menuRow("New File…").assertExists()
    }

    private fun menuStaysModalOverTheDrawer() {
        val state = menuOverARealWorkbench()
        assertBackgroundIsInert()
        menuRow("New File…").assertIsSelected()

        // Tab, Shift+Tab and the arrows move inside the menu only, through the activity's own key path.
        assertTrue(press(state, KeyEvent.KEYCODE_TAB))
        menuRow("New Folder…").assertIsSelected()
        assertTrue(press(state, KeyEvent.KEYCODE_TAB, KeyEvent.META_SHIFT_ON))
        menuRow("New File…").assertIsSelected()
        assertTrue(press(state, KeyEvent.KEYCODE_DPAD_DOWN))
        menuRow("New Folder…").assertIsSelected()
        compose.runOnIdle { assertTrue(state.sideBarVisible); assertNotNull(state.contextMenu) }

        // Escape closes the menu and nothing else; the drawer, its actions and the tab are still there.
        assertTrue(press(state, KeyEvent.KEYCODE_ESCAPE))
        compose.runOnIdle { assertNull(state.contextMenu); assertTrue(state.sideBarVisible); assertEquals(1, state.tabs.size) }
        compose.onNode(hasContentDescription("New File…") and hasRole(Role.Button)).assertExists()
        compose.onNode(closeSideBarScrim).assertExists()

        // An outside tap closes only the menu too.
        compose.runOnIdle {
            state.openExplorerMenu(FileNode(state.backend.name, state.backend.root, "", true, false), 40f, 40f)
        }
        compose.waitForIdle()
        assertBackgroundIsInert()
        compose.onRoot().performTouchInput { click(Offset(width - 4f, height - 4f)) }
        compose.waitForIdle()
        compose.runOnIdle { assertNull(state.contextMenu); assertTrue(state.sideBarVisible); assertEquals(1, state.tabs.size) }
        compose.onNode(hasContentDescription("New File…") and hasRole(Role.Button)).assertExists()
    }

    @Test
    fun contextMenuIsolatesTheDrawerOnAPhone() = menuStaysModalOverTheDrawer()

    @Test @Config(qualifiers = "w320dp-h720dp-port-xhdpi")
    fun contextMenuIsolatesTheDrawerAt320dp() = menuStaysModalOverTheDrawer()

    @Test @Config(qualifiers = "w480dp-h720dp-port-xhdpi")
    fun contextMenuIsolatesTheDrawerAt480dp() = menuStaysModalOverTheDrawer()

    @Test @Config(qualifiers = "w640dp-h360dp-land-xhdpi")
    fun contextMenuIsolatesTheDrawerInLandscape() = menuStaysModalOverTheDrawer()

    /**
     * The menu is opened the way a user opens it, by a long press on a drawer folder row with the editor holding
     * focus (touch mode: the menu's rows never take Compose focus). Tab, the arrows, Enter and a printable key then
     * go through the activity's key path: they move or activate menu rows, never edit the file behind it.
     */
    @Test
    fun longPressOpenedMenuKeepsEveryKeyOutOfTheEditor() {
        val state = workbench()
        state.start("src/main.rs")
        state.showView(SideView.Explorer)
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = true) }
        compose.waitForIdle()
        val text = state.activeModel!!.text()
        val tabs = state.tabs.size

        compose.onNode(hasText("src") and hasRole(Role.Button)).performTouchInput { longClick() }
        compose.waitForIdle()
        compose.runOnIdle { assertNotNull("a long press on a folder row opens the menu", state.contextMenu) }
        menuRow("New File…").assertIsSelected()

        assertTrue(press(state, KeyEvent.KEYCODE_TAB))
        menuRow("New Folder…").assertIsSelected()
        assertTrue(press(state, KeyEvent.KEYCODE_DPAD_DOWN))
        menuRow("Copy Path").assertIsSelected()
        assertTrue(press(state, KeyEvent.KEYCODE_DPAD_LEFT))
        assertTrue(press(state, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertTrue(press(state, KeyEvent.KEYCODE_DPAD_UP))
        menuRow("New Folder…").assertIsSelected()
        assertTrue("a printable key is swallowed", press(state, KeyEvent.KEYCODE_A))
        assertTrue("so is a chord", press(state, KeyEvent.KEYCODE_W, KeyEvent.META_CTRL_ON))
        compose.runOnIdle {
            assertNotNull(state.contextMenu)
            assertEquals("the file behind the menu is untouched", text, state.activeModel!!.text())
            assertEquals(tabs, state.tabs.size)
        }

        // Enter activates the highlighted row (New Folder… starts the inline editor) and closes the menu.
        assertTrue(press(state, KeyEvent.KEYCODE_ENTER))
        compose.runOnIdle {
            assertNull(state.contextMenu)
            assertEquals(text, state.activeModel!!.text())
        }
    }

    /** UI-026: a workbench toast neither takes the outside tap nor is announced while the modal menu is open. */
    @Test
    fun toastStaysInertWhileTheContextMenuIsOpen() {
        val state = menuOverARealWorkbench()
        val toast = "Could not create file: name already exists"
        compose.runOnIdle { state.message = toast }
        compose.waitForIdle()
        // The menu is open, so the toast is neither in the accessibility tree nor a click target.
        compose.onAllNodes(hasText(toast)).assertCountEquals(0)
        compose.runOnIdle { assertEquals(toast, state.message) }

        // An outside tap lands on the menu's scrim: it closes the menu (and only the menu).
        compose.onRoot().performTouchInput { click(Offset(width - 4f, height - 80f)) }
        compose.waitForIdle()
        compose.runOnIdle { assertNull(state.contextMenu) }
    }

    @Test
    fun pendingCompletionDoesNotReceiveTheMenusNavigationKeys() {
        val state = workbench()
        state.start("src/main.rs")
        state.showView(SideView.Explorer)
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.waitForIdle()
        val text = state.activeModel!!.text()
        val popup = CompletionPopupState(
            path = state.activeTab!!.path, anchorOffset = 0, caretOffset = 0, prefix = "",
            items = listOf(LspCompletion("alpha", "fn", "alpha()"), LspCompletion("beta", "fn", "beta()")),
        )
        compose.runOnIdle {
            state.lsp.showCompletionForTest(popup)
            state.openExplorerMenu(FileNode(state.backend.name, state.backend.root, "", true, false), 40f, 40f)
        }
        compose.waitForIdle()
        menuRow("New File…").assertIsSelected()
        assertTrue(press(state, KeyEvent.KEYCODE_TAB))
        menuRow("New Folder…").assertIsSelected()
        assertTrue(press(state, KeyEvent.KEYCODE_DPAD_UP))
        menuRow("New File…").assertIsSelected()
        compose.runOnIdle {
            assertEquals("the completion list was not driven by the menu's keys", 0, state.lsp.completionPopup!!.selectedIndex)
            assertEquals("nothing was accepted into the editor", text, state.activeModel!!.text())
        }
    }

    // ----- UI-028: Find/Replace keep focus when the window crosses the wide breakpoint (rotation) -----

    private class RecordingKeyboard : SoftwareKeyboardController {
        var shown = 0
        var hidden = 0
        override fun show() { shown++ }
        override fun hide() { hidden++ }
    }

    private fun selectionOf(field: String) =
        compose.onNodeWithContentDescription(field).fetchSemanticsNode().config.getOrNull(SemanticsProperties.TextSelectionRange)

    private fun select(field: String, start: Int, end: Int) {
        compose.onNodeWithContentDescription(field).performSemanticsAction(SemanticsActions.SetSelection) { it(start, end, true) }
        compose.waitForIdle()
    }

    /**
     * Crosses the wide breakpoint with real focus, a real (non-end) selection and the keyboard either up or dismissed:
     * focus and selection come back, a dismissed keyboard stays dismissed, a visible one stays visible.
     */
    private fun findKeepsFocusAcrossTheBreakpoint(field: String, keyboardUp: Boolean) {
        val state = workbench()
        state.start("src/main.rs")
        state.find.replaceVisible = true
        var width by mutableStateOf(360.dp)
        val keyboard = RecordingKeyboard()
        compose.setContent {
            CompositionLocalProvider(LocalWorkbenchColors provides DarkModern, LocalSoftwareKeyboardController provides keyboard) {
                FindWidget(state, 0, width, imeVisible = keyboardUp)
            }
        }
        compose.waitForIdle()
        val input = compose.onNodeWithContentDescription(field)
        input.performClick()
        input.performTextInput("abc")
        input.assertIsFocused()
        select(field, 1, 2)
        assertEquals(TextRange(1, 2), selectionOf(field))

        for ((target, label) in listOf(640.dp to "wide", 360.dp to "compact")) {
            keyboard.shown = 0
            keyboard.hidden = 0
            compose.runOnIdle { width = target }
            compose.waitForIdle()
            compose.onNodeWithContentDescription(field).assertIsFocused()
            assertEquals("$label: the selection survives the layout switch", TextRange(1, 2), selectionOf(field))
            if (keyboardUp) {
                assertTrue("$label: a visible keyboard stays up", keyboard.shown > 0)
                assertEquals(0, keyboard.hidden)
            } else {
                assertEquals("$label: a dismissed keyboard is not raised again", 0, keyboard.shown)
                assertTrue("$label: focus restored without leaving the keyboard up", keyboard.hidden > 0)
            }
        }
        // Typing replaces the selected "b" in the middle of the text, in the field that kept focus.
        compose.onNodeWithContentDescription(field).performTextInput("X")
        compose.onNodeWithContentDescription(field).assertTextEquals("aXc")
        compose.runOnIdle {
            assertEquals("aXc", if (field == "Find") state.find.query else state.find.replacement)
        }
    }

    @Test
    fun findFieldKeepsFocusSelectionAndAVisibleKeyboardAcrossTheWideBreakpoint() = findKeepsFocusAcrossTheBreakpoint("Find", keyboardUp = true)

    @Test
    fun findFieldKeepsFocusSelectionAndADismissedKeyboardAcrossTheWideBreakpoint() = findKeepsFocusAcrossTheBreakpoint("Find", keyboardUp = false)

    @Test
    fun replaceFieldKeepsFocusSelectionAndAVisibleKeyboardAcrossTheWideBreakpoint() = findKeepsFocusAcrossTheBreakpoint("Replace", keyboardUp = true)

    @Test
    fun replaceFieldKeepsFocusSelectionAndADismissedKeyboardAcrossTheWideBreakpoint() = findKeepsFocusAcrossTheBreakpoint("Replace", keyboardUp = false)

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

    // ----- UI-020: Source Control while the repository opens ---------------------------------------

    @Test
    fun sourceControlShowsActivityWhileTheRepositoryOpens() {
        val state = workbench() // never started: the repository is still being opened
        assertEquals(dev.ferride.scm.ScmMode.Loading, state.scm.mode)
        compose.setContent {
            androidx.compose.runtime.CompositionLocalProvider(dev.ferride.theme.LocalWorkbenchColors provides DarkModern) {
                SourceControlView(state)
            }
        }
        compose.waitForIdle()
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).assertExists()
    }

    // ----- UI-022: the window is painted before Compose has any content ------------------------------

    @Test
    fun coldStartWindowIsPaintedBeforeComposeContentExists() {
        val window = compose.activity.window
        val content = compose.activity.findViewById<android.view.ViewGroup>(android.R.id.content)
        for ((theme, lightIcons) in listOf(LightModern to true, DarkModern to false)) {
            val chrome = workbenchChrome(theme.activityBarBackground)
            compose.runOnUiThread {
                assertEquals("no Compose content has been set yet", 0, content.childCount)
                paintColdStartWindow(window, chrome)
            }
            val painted = window.decorView.background as android.graphics.drawable.ColorDrawable
            assertEquals("${theme.name} window background", chrome.toArgb(), painted.color)
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            assertEquals("${theme.name} status bar icons", lightIcons, controller.isAppearanceLightStatusBars)
            assertEquals("${theme.name} navigation bar icons", lightIcons, controller.isAppearanceLightNavigationBars)
        }
    }
}
