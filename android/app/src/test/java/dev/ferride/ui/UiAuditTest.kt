package dev.ferride.ui

import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.core.view.WindowCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import dev.ferride.workbench.FakeWorkspaceBackend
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
import org.robolectric.Robolectric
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

    // ----- UI-004: system bar icon colours follow the workbench theme ------------------------

    @Test
    fun systemBarIconsFollowTheWorkbenchTheme() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val decor = activity.window.decorView
        val controller = WindowCompat.getInsetsController(activity.window, decor)

        applySystemBarAppearance(activity.window, decor, isDark = false)
        assertTrue("light theme: dark icons", controller.isAppearanceLightStatusBars)
        assertTrue(controller.isAppearanceLightNavigationBars)

        applySystemBarAppearance(activity.window, decor, isDark = true)
        assertFalse("dark theme: light icons", controller.isAppearanceLightStatusBars)
        assertFalse(controller.isAppearanceLightNavigationBars)
    }

    // ----- UI-005: file badge contrast on light themes ---------------------------------------

    private fun contrast(a: Color, b: Color): Float {
        val hi = maxOf(a.luminance(), b.luminance())
        val lo = minOf(a.luminance(), b.luminance())
        return (hi + 0.05f) / (lo + 0.05f)
    }

    @Test
    fun fileBadgesStayLegibleOnTheLightSideBar() {
        val lightSideBar = Color(0xFFF8F8F8)
        val names = listOf(
            "a.rs", "a.py", "a.ts", "a.tsx", "a.js", "a.jsx", "a.json", "a.md", "a.toml", "a.c", "a.h", "a.cpp",
            "a.go", "a.java", "a.kt", "a.html", "a.css", "a.yaml", "a.sh", "a.sql", "a.txt", ".bashrc", "Cargo.lock",
        )
        for (name in names) {
            val (_, raw) = fileBadge(name)
            val shown = badgeColorOnLight(raw)
            assertTrue("$name badge contrast ${contrast(shown, lightSideBar)}", contrast(shown, lightSideBar) >= 3f)
        }
        // The raw yellow of .js was the worst offender (about 1.5:1).
        assertTrue(contrast(fileBadge("a.js").second, lightSideBar) < 3f)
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
