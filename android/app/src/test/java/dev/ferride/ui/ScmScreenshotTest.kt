package dev.ferride.ui

import android.os.Looper
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dev.ferride.scm.CredentialPrompt
import dev.ferride.scm.FakeScmProvider
import dev.ferride.scm.FakeScmRepo
import dev.ferride.scm.ScmOperation
import dev.ferride.workbench.FakeWorkspaceBackend
import dev.ferride.workbench.InMemorySettingsStore
import dev.ferride.workbench.SideView
import dev.ferride.workbench.WorkbenchState
import java.util.concurrent.CompletableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Source Control screens on the JVM with a fake repository (no native library): the view with staged and
 * unstaged changes, the branch quick pick, the "no repository" welcome, the sign-in prompt and a clone in
 * progress. Phone (Pixel 7) and tablet, dark and light.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)
class ScmScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private fun shoot(
        name: String,
        dark: Boolean,
        repo: Boolean = true,
        saf: Boolean = false,
        openFirst: String? = "src/main.rs",
        /** Phones run in touch mode, where Android gives no view initial focus (Robolectric doesn't by default). */
        touchMode: Boolean = false,
        /** Capture every window (dialogs), not just the Compose root. */
        wholeScreen: Boolean = false,
        afterContent: (WorkbenchState) -> Unit = {},
        setup: (WorkbenchState) -> Unit = {},
    ) {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(touchMode)
        val backend = if (saf) FakeWorkspaceBackend(kind = dev.ferride.core.WorkspaceKind.SAF) else FakeWorkspaceBackend()
        val provider = FakeScmProvider(if (repo) FakeScmRepo(backend.root) else null)
        val state = WorkbenchState(
            backend,
            CoroutineScope(Dispatchers.Unconfined),
            Dispatchers.Unconfined,
            settingsStore = InMemorySettingsStore(),
            scmProvider = provider,
        )
        state.systemDark = dark
        state.scm.projectsDir = "/sample/projects"
        state.start(openFirst)
        setup(state)
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.waitForIdle()
        compose.runOnIdle { afterContent(state) }
        // A dialog window keeps Compose from ever going idle on the phone (its layout and focus work and the field's cursor
        // blink keep scheduling frames), so the clock is driven by hand while it is up: `waitForIdle` then waits for
        // composition and layout only. Every action below is followed by an explicit advance.
        if (wholeScreen) compose.mainClock.autoAdvance = false
        try {
            if (wholeScreen) {
                val title = "Sign in to example.invalid"
                // With the clock driven by hand nothing runs the looper and the frames the dialog window needs for its first
                // layout: run both until the dialog's own root is in the semantics tree.
                var shown = false
                for (step in 0 until 60) {
                    if (shown) break
                    shadowOf(Looper.getMainLooper()).idle()
                    compose.mainClock.advanceTimeByFrame()
                    shown = compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty()
                }
                compose.mainClock.advanceTimeBy(500)
                assertTrue("the dialog never reached the semantics tree, roots: ${compose.onAllNodes(isRoot()).fetchSemanticsNodes().size}", shown)
                val titleBounds = compose.onNodeWithText(title).fetchSemanticsNode().boundsInRoot
                assertTrue("the dialog title has a size: $titleBounds", titleBounds.width > 0f && titleBounds.height > 0f)
                val label = "Remember on this device"
                val checkbox = compose.onNode(hasText(label) and hasRole(Role.Checkbox))
                checkbox.assertIsOn()
                // The toggleable row reserves a 48 dp target of its own, clear of the token field above it.
                val density = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().resources.displayMetrics.density
                val row = compose.onNodeWithTag("scm-remember-row").fetchSemanticsNode().boundsInRoot
                assertTrue("remember row is ${row.height / density} dp tall", row.height >= 48 * density - 1)
                val token = compose.onNodeWithContentDescription("Personal access token").fetchSemanticsNode().boundsInRoot
                assertTrue("token field $token must end above the row $row", token.bottom <= row.top + 1)
                // Tap the text itself, not the checkbox glyph.
                val labelNode = compose.onNodeWithText(label, useUnmergedTree = true)
                labelNode.performTouchInput { click() }
                compose.mainClock.advanceTimeBy(200)
                checkbox.assertIsOff()
                labelNode.performTouchInput { click() }
                compose.mainClock.advanceTimeBy(200)
                checkbox.assertIsOn()
            }
            val path = "build/outputs/roborazzi/${name}_${if (dark) "dark" else "light"}.png"
            if (wholeScreen) captureScreenRoboImage(path) else compose.onRoot().captureRoboImage(path)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    private fun view(s: WorkbenchState) {
        s.showView(SideView.SourceControl)
        s.scm.commitMessage = "Count words with a HashMap"
    }

    private fun branches(s: WorkbenchState) {
        s.scm.showBranchPicker()
    }

    private fun signIn(s: WorkbenchState) {
        s.scm.credentialPrompt = CredentialPrompt("https://example.invalid/sample.git", CompletableFuture()).apply {
            username = "sample-user"
        }
    }

    private fun cloning(s: WorkbenchState) {
        s.scm.operation = ScmOperation(
            "Cloning git repository 'https://github.com/ferrastack/sample.git'...",
            "Receiving objects",
            current = 1342,
            total = 2210,
        )
    }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneScmDark() = shoot("phone_scm", true, setup = ::view)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneScmLight() = shoot("phone_scm", false, setup = ::view)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletScmDark() = shoot("tablet_scm", true, setup = ::view)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletScmLight() = shoot("tablet_scm", false, setup = ::view)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneScmBranchesDark() = shoot("phone_scm_branches", true, setup = ::branches)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneScmBranchesLight() = shoot("phone_scm_branches", false, setup = ::branches)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletScmBranchesDark() = shoot("tablet_scm_branches", true, setup = ::branches)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletScmBranchesLight() = shoot("tablet_scm_branches", false, setup = ::branches)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneScmSafDark() = shoot("phone_scm_saf", true, saf = true) { it.showView(SideView.SourceControl) }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneScmSafLight() = shoot("phone_scm_saf", false, saf = true) { it.showView(SideView.SourceControl) }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletScmSafDark() = shoot("tablet_scm_saf", true, saf = true) { it.showView(SideView.SourceControl) }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletScmSafLight() = shoot("tablet_scm_saf", false, saf = true) { it.showView(SideView.SourceControl) }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneScmEmptyDark() = shoot("phone_scm_empty", true, repo = false) { it.showView(SideView.SourceControl) }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneScmEmptyLight() = shoot("phone_scm_empty", false, repo = false) { it.showView(SideView.SourceControl) }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletScmEmptyDark() = shoot("tablet_scm_empty", true, repo = false) { it.showView(SideView.SourceControl) }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletScmEmptyLight() = shoot("tablet_scm_empty", false, repo = false) { it.showView(SideView.SourceControl) }

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneScmSignInDark() = shoot("phone_scm_signin", true, touchMode = true, wholeScreen = true, afterContent = ::signIn)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneScmSignInLight() = shoot("phone_scm_signin", false, touchMode = true, wholeScreen = true, afterContent = ::signIn)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletScmSignInDark() = shoot("tablet_scm_signin", true, touchMode = true, wholeScreen = true, afterContent = ::signIn)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletScmSignInLight() = shoot("tablet_scm_signin", false, touchMode = true, wholeScreen = true, afterContent = ::signIn)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneScmCloneDark() = shoot("phone_scm_clone", true, setup = ::cloning)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun phoneScmCloneLight() = shoot("phone_scm_clone", false, setup = ::cloning)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletScmCloneDark() = shoot("tablet_scm_clone", true, setup = ::cloning)

    @Test @Config(qualifiers = RobolectricDeviceQualifiers.MediumTablet)
    fun tabletScmCloneLight() = shoot("tablet_scm_clone", false, setup = ::cloning)
}
