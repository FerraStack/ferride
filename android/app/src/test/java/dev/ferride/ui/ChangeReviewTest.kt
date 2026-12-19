package dev.ferride.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dev.ferride.editor.Sel
import dev.ferride.scm.GitCommandIds
import dev.ferride.scm.RustScmProvider
import dev.ferride.workbench.InMemorySettingsStore
import dev.ferride.workbench.RustWorkspaceBackend
import dev.ferride.workbench.SampleProject
import dev.ferride.workbench.WorkbenchState
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Exercises the Rust index implementation in an isolated, disposable repository. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h800dp-port-xhdpi")
class ChangeReviewTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temp = TemporaryFolder()

    private val path = "src/main.rs"
    private val sample = SampleProject.files.getValue(path)
    private val original = sample.replace("= word_counts(text);", "= word_count(text);")
    private val modified = sample + "\n// End of example\n"

    private fun workbench(dark: Boolean = true): WorkbenchState {
        val root = temp.newFolder("hello-ferride")
        val file = File(root, path)
        file.parentFile!!.mkdirs()
        file.writeText(original)
        val repo = RustScmProvider.init(root.absolutePath)
        repo.stage(listOf(path))
        repo.commit("Initial", "CI", "ci@example.com", amend = false, stageAllIfEmpty = false)
        file.writeText(modified)
        File(root, "Cargo.toml").writeText(SampleProject.files.getValue("Cargo.toml"))
        val state = WorkbenchState(
            RustWorkspaceBackend.open(root.absolutePath),
            CoroutineScope(Dispatchers.Unconfined),
            Dispatchers.Unconfined,
            settingsStore = InMemorySettingsStore(),
            scmProvider = RustScmProvider,
        )
        state.systemDark = dark
        state.start("Cargo.toml")
        state.openFile(file.absolutePath, preview = false)
        state.activeModel!!.let { it.selection = Sel.caret(it.offsetAt(13, 20)) }
        return state
    }

    private fun reviewAndStage(dark: Boolean) {
        val state = workbench(dark)
        val scm = state.scm
        val repo = scm.repo!!
        assertTrue(state.commands.execute(GitCommandIds.REVIEW))
        assertEquals(2, scm.reviews.current!!.diff!!.hunks.size)
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        val tone = if (dark) "dark" else "light"
        fun capture(step: String) {
            compose.waitForIdle()
            captureScreenRoboImage("build/outputs/roborazzi/phone_git_${step}_$tone.png")
        }
        compose.onNodeWithText("Stage change").assertIsDisplayed()
        capture("review")
        compose.onNodeWithContentDescription("Next change").performClick()
        compose.onNodeWithText("2 / 2").assertIsDisplayed()
        capture("next")
        compose.onNodeWithContentDescription("Previous change").performClick()
        compose.onNodeWithText("Stage change").performClick()
        compose.runOnIdle {
            assertEquals(sample, repo.diff(path, true).modified)
            assertEquals(modified, File(repo.root, path).readText())
            assertEquals(1, scm.reviews.current!!.diff!!.hunks.size)
        }
        compose.onNodeWithText("1 / 1").assertIsDisplayed()
        compose.onNodeWithText("Stage change").assertIsDisplayed()
        capture("remaining")
        compose.runOnIdle {
            scm.reviews.close()
            scm.reviews.open(scm.staged.single { it.path == path })
        }
        compose.onNodeWithText("Unstage change").assertIsDisplayed()
        capture("staged")
        compose.onNodeWithText("Unstage change").performClick()
        compose.runOnIdle {
            assertEquals(original, repo.diff(path, true).modified)
            assertEquals(modified, File(repo.root, path).readText())
            assertNull(scm.reviews.current)
        }
    }

    @Test fun changeReviewDark() = reviewAndStage(true)
    @Test fun changeReviewLight() = reviewAndStage(false)

    @Test fun sameSizeEditInvalidatesThePreview() {
        val state = workbench()
        val scm = state.scm
        val repo = scm.repo!!
        scm.reviews.open(scm.unstaged.single { it.path == path })
        val snapshot = scm.reviews.current!!
        File(repo.root, path).writeText(modified.replace("= word_counts(text);", "= word_totals(text);"))
        scm.reviews.apply(snapshot)
        assertNotNull(scm.reviews.current!!.error)
        assertEquals(original, repo.diff(path, true).modified)
    }

    @Test fun dirtyEditorInEitherGroupAndOldButtonsCannotStage() {
        val state = workbench()
        val scm = state.scm
        val repo = scm.repo!!
        state.splitEditor()
        assertEquals(2, state.groups.size)
        scm.reviews.open(scm.unstaged.single { it.path == path })
        val snapshot = scm.reviews.current!!
        state.groups.first().activeTab!!.dirty = true
        assertFalse(scm.reviews.canApply(snapshot))
        scm.reviews.apply(snapshot)
        assertEquals(original, repo.diff(path, true).modified)
        state.groups.first().activeTab!!.dirty = false
        scm.reviews.move(snapshot, 1)
        scm.reviews.apply(snapshot)
        assertEquals(original, repo.diff(path, true).modified)
        val beforeSwitch = scm.reviews.current!!
        scm.start()
        scm.reviews.apply(beforeSwitch)
        assertNull(scm.reviews.current)
        assertEquals(original, repo.diff(path, true).modified)
    }
}
