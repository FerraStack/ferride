package dev.ferride.ui

import android.content.Intent
import android.os.Bundle
import dev.ferrastack.local.LocalChat as Wire
import dev.ferride.workbench.ModelConnection
import dev.ferride.workbench.applyChatEdit
import dev.ferride.workbench.captureCode
import dev.ferride.workbench.ChatEdit
import dev.ferride.workbench.codeProposal
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dev.ferride.editor.RustEditorModel
import dev.ferride.editor.Sel
import dev.ferride.workbench.CommandIds
import dev.ferride.workbench.Diagnostic
import dev.ferride.workbench.FakeWorkspaceBackend
import dev.ferride.workbench.WorkbenchState
import dev.ferride.workbench.applyFix
import dev.ferride.workbench.spellingFix
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalRoborazziApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h800dp-port-xhdpi")
class PhoneEditorScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun setup(): WorkbenchState {
        val backend = FakeWorkspaceBackend(
            initialFiles = mapOf(
                "src/main.rs" to "fn word_counts() {}\nfn main() {\n    word_count();\n}",
                "example/main.rs" to "fn main() {}",
            ),
            modelFactory = RustEditorModel::create,
        )
        val state = WorkbenchState(backend, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)
        state.start("src/main.rs")
        val model = state.activeModel!!
        model.selection = Sel.caret(model.offsetAt(2, 14))
        state.diagnostics[state.activeTab!!.path] = listOf(
            Diagnostic(2, 4, 2, 14, 1, "Cannot find function word_count in this scope.", "rustc", "E0425"),
        )
        return state
    }

    @Test
    fun reviewStaticExtensionAndUseItsThemeWithoutReplacingUserSnippets() {
        val dir = java.nio.file.Files.createTempDirectory("extension-test").toFile()
        try {
            val state = WorkbenchState(
                FakeWorkspaceBackend(modelFactory = RustEditorModel::create),
                CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined, extensionRoot = dir,
            )
            state.start("src/main.rs")
            state.commands.execute(CommandIds.VIEW_EXTENSIONS)
            compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
            compose.onNodeWithText("GitHub Theme").assertIsDisplayed()
            captureScreenRoboImage("build/outputs/roborazzi/phone_extensions_catalog_dark.png")
            compose.runOnIdle { state.extensions.importLocal { dev.ferride.extensions.sampleVsix().inputStream() } }
            compose.onNodeWithText("Skyline").assertIsDisplayed()
            compose.onNodeWithText("Install").performClick()
            compose.onNodeWithText("Use").performClick()
            compose.runOnIdle {
                assertEquals("Sky Light · test.test-pack", state.colors.name)
                assertFalse(state.extensions.visible)
                assertEquals("starter", state.snippetsFor(state.activeTab).single().name)
                state.extensions.open()
            }
            compose.onNodeWithText("Active").assertIsDisplayed()
            captureScreenRoboImage("build/outputs/roborazzi/phone_extensions_installed_light.png")
            compose.onNodeWithTag("enabled-test.test-pack").performClick()
            compose.runOnIdle {
                assertFalse(state.extensions.installed.single().enabled)
                assertTrue(state.snippetsFor(state.activeTab).isEmpty())
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun fixPreviewAndOneUndoInTheSameEditor() {
        val state = setup()
        val keyboard = mutableStateOf(false)
        val before = state.activeModel!!.text()
        compose.setContent { FerrideWorkbench(state, imeVisible = keyboard.value, hardwareKeyboard = false) }
        compose.waitForIdle()
        val view = state.editor
        compose.runOnIdle { keyboard.value = true }
        compose.onNodeWithTag("phone-focus-header").assertIsDisplayed()
        compose.runOnIdle { assertSame(view, state.editor) }
        compose.onNodeWithContentDescription("Review problem").performClick()
        compose.onNodeWithText("Apply fix").assertIsDisplayed()
        compose.waitForIdle()
        captureScreenRoboImage("build/outputs/roborazzi/phone_quick_fix_dark.png")
        compose.onNodeWithText("Apply fix").performClick()
        compose.runOnIdle {
            assertEquals(before.replace("word_count()", "word_counts()"), state.activeModel!!.text())
            assertTrue(state.activeTab!!.dirty)
        }
        compose.onNodeWithContentDescription("Undo").performClick()
        compose.runOnIdle {
            assertEquals(before, state.activeModel!!.text())
            assertFalse(state.activeTab!!.dirty)
            assertFalse(state.activeModel!!.isDirty)
        }
    }

    @Test
    fun lateResponseKeepsTheReviewOnScreenWithActionsOutsideTheScrollingText() {
        val ready = mutableStateOf(false)
        var applied = false
        compose.setContent {
            ReviewSheet(
                tag = "async-review",
                dismiss = {},
                reservedHeight = 330.dp,
                actions = {
                    if (ready.value) Button(onClick = { applied = true }) { Text("Apply") }
                },
            ) {
                Text("Review")
                if (ready.value) {
                    repeat(36) { Text("Line $it") }
                } else {
                    Text("Waiting")
                }
            }
        }
        compose.onNodeWithText("Waiting").assertIsDisplayed()
        val title = compose.onNodeWithText("Review").fetchSemanticsNode().boundsInRoot
        compose.runOnIdle { ready.value = true }
        compose.onNodeWithText("Line 0").assertIsDisplayed()
        assertEquals(title.top, compose.onNodeWithText("Review").fetchSemanticsNode().boundsInRoot.top, 1f)
        val button = compose.onNodeWithText("Apply").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText("Line 35").performScrollTo().assertIsDisplayed()
        val lastLine = compose.onNodeWithText("Line 35").fetchSemanticsNode().boundsInRoot
        assertTrue(lastLine.bottom <= button.top)
        assertEquals(button, compose.onNodeWithText("Apply").fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithText("Apply").performClick()
        assertTrue(applied)
    }

    @Test
    fun movingOutOfAProblemKeepsUndoAndTheCursorKeysInPlace() {
        val state = setup()
        compose.setContent {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f)) { FerrideWorkbench(state, imeVisible = true, hardwareKeyboard = false) }
                FakeKeyboard(dark = true)
            }
        }
        fun keys() = listOf("Undo", "Redo", "Cursor left", "Cursor right").map {
            compose.onNodeWithContentDescription(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        }
        compose.onNodeWithContentDescription("Review problem").assertIsDisplayed()
        val before = keys()
        captureScreenRoboImage("build/outputs/roborazzi/phone_fix_key_dark.png")
        compose.runOnIdle { state.editor!!.select(0, 0) }
        compose.onNodeWithContentDescription("Review problem").assertDoesNotExist()
        assertEquals(before, keys())
    }

    @Test
    fun duplicateNamesKeepPathsAndTheSheetSurvivesImeDismissal() {
        val state = setup()
        state.openFile("${state.backend.root}/example/main.rs", preview = false)
        val keyboard = mutableStateOf(true)
        compose.setContent { FerrideWorkbench(state, imeVisible = keyboard.value, hardwareKeyboard = false) }
        compose.onNodeWithTag("phone-open-editors").performClick()
        compose.runOnIdle { keyboard.value = false }
        compose.onNodeWithText("${state.backend.name} / src").assertIsDisplayed()
        compose.onNodeWithText("${state.backend.name} / example").assertIsDisplayed()
        compose.waitForIdle()
        captureScreenRoboImage("build/outputs/roborazzi/phone_open_editors_dark.png")
        compose.onNodeWithText("${state.backend.name} / src").performClick()
        compose.runOnIdle { assertEquals("${state.backend.root}/src/main.rs", state.activeTab!!.path) }
    }

    @Test
    fun leftEdgeTapsReachTheFileListAndSwipesStillOpenTheDrawer() {
        val state = setup()
        state.openFile("${state.backend.root}/example/main.rs", preview = false)
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.onNodeWithTag("phone-tab-header").assertIsDisplayed()
        compose.onNodeWithContentDescription("Open editors in ${state.backend.name}").assertIsDisplayed()
        compose.onNodeWithTag("phone-open-editors").performTouchInput { click(Offset(10f, center.y)) }
        compose.onNodeWithContentDescription("Dismiss open editors").performClick()
        compose.waitForIdle()
        compose.onRoot().performTouchInput { swipe(Offset(8f, center.y), Offset(width * 0.7f, center.y), 300L) }
        compose.runOnIdle { assertTrue(state.sideBarVisible) }
    }

    @Test
    fun backToLastEditRestoresTheSelectionEvenFromAnotherFile() {
        val state = setup()
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        val file = state.activeTab!!
        val selection = compose.runOnIdle {
            state.editor!!.insertText("s")
            file.model!!.selection
        }
        compose.runOnIdle {
            state.editor!!.select(0, 0)
            state.openFile("${state.backend.root}/example/main.rs", preview = false)
        }
        compose.onNodeWithTag("phone-tab-header").assertIsDisplayed()
        compose.runOnIdle { state.openWelcome() }
        compose.onNodeWithText("Continue editing").performClick()
        compose.runOnIdle {
            assertSame(file, state.activeTab)
            assertEquals(selection, file.model!!.selection)
            state.editor!!.select(0, 0)
            assertTrue(state.commands.execute(CommandIds.LAST_EDIT))
        }
        compose.runOnIdle { assertEquals(selection, file.model!!.selection) }
    }

    @Test
    fun jumpToLineWaitsUntilTheTargetDocumentIsBound() {
        val state = setup()
        val first = state.activeTab!!
        state.openFile("${state.backend.root}/example/main.rs", preview = false)
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.runOnIdle { state.openFile(first.path, line = 2) }
        compose.runOnIdle {
            assertSame(first, state.activeTab)
            val model = requireNotNull(first.model)
            assertEquals(Sel.caret(model.lineStart(2)), model.selection)
        }
    }

    @Test
    fun explainOnlyPreviewsTheSelectedCodeAndCancelLeavesTheFileAlone() {
        val state = setup()
        val original = state.activeModel!!.text()
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.runOnIdle {
            state.editor!!.select(0, original.indexOf('\n'))
            assertTrue(state.commands.execute(CommandIds.EXPLAIN_SELECTION))
        }
        compose.onNodeWithText("Open draft in Lomio").assertIsDisplayed()
        val draft = requireNotNull(state.explanationDraft)
        assertEquals("Explain this code:\n\nfn word_counts() {}", draft)
        val intent = lomioIntent(draft, debug = false)
        assertEquals("dev.lomio", intent.`package`)
        assertEquals("dev.lomio.debug", lomioIntent(draft, debug = true).`package`)
        assertEquals("text/plain", intent.type)
        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals(setOf(Intent.EXTRA_TEXT), intent.extras!!.keySet())
        assertEquals(draft, intent.getStringExtra(Intent.EXTRA_TEXT))
        assertNull(intent.data)
        assertNull(intent.clipData)
        compose.waitForIdle()
        captureScreenRoboImage("build/outputs/roborazzi/phone_explain_draft_dark.png")
        compose.onNodeWithContentDescription("Cancel explanation").performClick()
        compose.runOnIdle {
            assertNull(state.explanationDraft)
            assertEquals(original, state.activeModel!!.text())
        }
    }

    @Test
    fun explainCountsUtf8BytesBeforeOfferingToOpenADraft() {
        val state = setup()
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.runOnIdle {
            state.editor!!.insertText("ё".repeat(3_001))
            state.editor!!.selectAll()
            state.commands.execute(CommandIds.EXPLAIN_SELECTION)
            assertNull(state.explanationDraft)
            assertTrue(state.message!!.contains("smaller"))
        }
    }

    @Test
    fun changedBufferRejectsStaleProposal() {
        val state = setup()
        compose.setContent { FerrideWorkbench(state, imeVisible = true) }
        compose.runOnIdle {
            val tab = state.activeTab!!
            val problem = state.diagnostics.getValue(tab.path).single()
            val preview = requireNotNull(state.spellingFix(tab, problem))
            state.editor!!.insertText("x")
            val modified = state.activeModel!!.text()
            assertFalse(state.applyFix(preview, problem))
            assertEquals(modified, state.activeModel!!.text())
        }
    }

    @Test
    fun assistantShowsAProposedEditAndAppliesOnlyAfterReview() {
        val state = setup()
        val before = state.activeModel!!.text()
        val chat = state.assistant
        val sent = mutableListOf<Bundle>()
        val transport = object : ModelConnection {
            override fun post(operation: Int, data: Bundle) {
                when (operation) {
                    Wire.STATUS -> chat.accept(Wire.MODELS, Bundle().apply {
                        putStringArrayList("ids", arrayListOf("m1"))
                        putStringArrayList("names", arrayListOf("Local Coder · Q4_K_M"))
                        putString("model", "m1")
                    })
                    Wire.ASK -> {
                        sent += data
                        chat.accept(Wire.PARTIAL, Bundle().apply { putString("text", "writing") })
                        chat.accept(Wire.RESULT, Bundle().apply { putString("text", "```rust\nfn counts() {}\n```") })
                    }
                    else -> error("Unexpected operation $operation")
                }
            }
            override fun stop() = Unit
        }
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.waitForIdle()
        compose.runOnIdle { state.editor!!.select(0, before.indexOf('\n')) }
        compose.onNodeWithContentDescription("Open Local Chat").performClick()
        compose.waitForIdle()
        compose.runOnIdle {
            chat.connection = transport
            chat.refresh()
            chat.draft = "Rename to counts"
        }
        compose.onNodeWithText("Edit").performClick()
        compose.onNodeWithContentDescription("Send locally").performClick()
        compose.runOnIdle {
            assertTrue(sent.single().getBoolean("edit"))
            val prompt = sent.single().getStringArrayList("turns")!!.single()
            assertTrue(prompt.contains(before.substringBefore('\n')))
            assertFalse(prompt.contains("fn main"))
            assertFalse(prompt.contains("src/main.rs"))
            assertEquals(before, state.activeModel!!.text())
        }
        compose.onNodeWithText("Review changes").performClick()
        compose.onNodeWithText("Apply change").assertIsDisplayed()
        captureScreenRoboImage("build/outputs/roborazzi/phone_local_review_dark.png")
        compose.onNodeWithText("Apply change").performClick()
        compose.runOnIdle {
            assertEquals("fn counts() {}\n" + before.substringAfter('\n'), state.activeModel!!.text())
        }
        compose.onNodeWithText("Undo").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(before, state.activeModel!!.text())
            assertFalse(state.activeModel!!.isDirty)
        }
    }

    @Test
    fun separateBlocksAtLineBoundariesAndNeverUndoAnotherEdit() {
        val state = setup()
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.waitForIdle()
        compose.runOnIdle {
            val view = state.editor!!
            val model = state.activeModel!!
            val block = "fn sum() {\n}"
            view.select(0, 0)
            val start = state.captureCode()!!
            assertEquals("answer", start.prepare("answer").replacement)
            assertEquals("$block\n", start.prepare(block).replacement)
            val end = model.lineEnd(0)
            view.select(end, end)
            assertEquals("\n$block", state.captureCode()!!.prepare(block).replacement)
            view.select(4, 4)
            assertEquals(block, state.captureCode()!!.prepare(block).replacement)
            assertTrue(state.applyChatEdit(start.prepare(block)))
            val action = state.appliedChatEdit!!
            assertTrue(action.available(state))
            assertTrue(model.text().startsWith("$block\nfn word_"))
            view.insertText("// note")
            val afterTyping = model.text()
            assertFalse(action.available(state))
            action.undo(state)
            assertEquals(afterTyping, model.text())
        }
    }

    @Test
    fun chatCodeHighlightsTheSameTextTheUserCanCopy() {
        val code = "fn main() {\n    let label = \"🌱\";\n}\n"
        val note = "## Title\nUse **bold** with `sum()`, `unfinished"
        val formatted = formatExplanation(note, androidx.compose.ui.graphics.Color.Cyan)
        assertEquals("Title\nUse bold with sum(), `unfinished", formatted.text)
        assertEquals(3, formatted.spanStyles.size)
        val lines = chatSyntax(code, "rs")
        assertTrue(lines.any { it.spans.isNotEmpty() })
        for (line in lines) assertTrue(code.startsWith(line.text, line.startOffset))
        assertTrue(chatSyntax("unchanged", "unrecognized").isEmpty())
        assertTrue(chatSyntax("x\n".repeat(700), "rust").isEmpty())
        assertEquals(3..6, changedRange("fn main() {}", "fn a() {}"))
        assertEquals("🌱", "x🌱y".substring(changedRange("x🌱y", "x🌲y")))
        assertTrue(changedRange("ax", "abx").isEmpty())
    }

    @Test
    fun assistantRejectsAmbiguousAnswersAndExpiredEditorSnapshots() {
        assertNull(codeProposal("no code block", ""))
        val doc = "/// ```rust\n/// let value = 1;\n/// ```\nfn example() {}"
        assertEquals(doc, codeProposal("Here is an example.\n```rust\n$doc\n```\nReview it.", ""))
        assertNull(codeProposal("```rust\n$doc", ""))
        assertNull(codeProposal("```rust\n$doc\n```\n```sh\nunfinished", ""))
        val sections = dev.ferride.workbench.replySections("Use inline ``` here.\n```rust\n$doc\n```")
        assertEquals(listOf(null, "rust"), sections.map { it.language })
        assertEquals(doc, sections.last().text)
        assertNull(codeProposal("```\na\n```\n```\nb\n```", ""))
        assertNull(codeProposal("```\nbad\u202etext\n```", ""))
        assertNull(codeProposal("```diff\n+ x\n```", ""))
        assertEquals("  ok\n", codeProposal("```ts\n  ok\n```", "before\n"))
        val state = setup()
        compose.setContent { FerrideWorkbench(state, imeVisible = false, hardwareKeyboard = false) }
        compose.waitForIdle()
        compose.runOnIdle {
            val target = state.captureCode()!!
            state.editor!!.insertText("a")
            val newer = state.activeModel!!.text()
            assertFalse(state.applyChatEdit(ChatEdit(target, "code")))
            assertEquals(newer, state.activeModel!!.text())
        }
    }
}
