// SPDX-License-Identifier: Apache-2.0
package dev.ferride.workbench

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.ferride.core.WorkspaceKind
import dev.ferride.editor.Sel
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProjectPositionTest {
    private val root = "/home/my project"

    @Test fun parsesOnlyLocalCoordinatesAndIgnoresRepeatedOrUnrelatedOutput() {
        val screen = """
            --> src/main.rs:2:6
            ./src/main.rs:2:6: error in call
            $root/src/two words.cc:10:3: warning
            File "$root/src/київ.py", line 4, in helper
            https://example.org:443
            $ echo ./app.py:1
            /home/my project outside/private:1
            ../secret.py:1
            ./a/../secret.py:2
            app.py:0:1
            app.py:2:0
            app.py:1:2147483648
        """.trimIndent()
        assertEquals(
            listOf("src/main.rs:2:6", "src/two words.cc:10:3", "src/київ.py:4:1"),
            ProjectPosition.visible(screen, root).map { it.label },
        )
        assertNull(ProjectPosition.parse("app.py:1:2:3", root))
        assertEquals(ProjectPosition("src/a.kt", 7, 1), ProjectPosition.parse("src/a.kt:7", root))
    }

    @Test fun quickOpenResolvesThePickedFileAndReturnsToTheOriginalSelection() {
        val backend = FakeWorkspaceBackend(mapOf("a.rs" to "origin", "src/b.rs" to "header\n  fn main() {}"))
        val state = WorkbenchState(backend, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)
        state.start("a.rs")
        state.activeModel!!.selection = Sel(1, 3)
        state.openPalette(PaletteMode.Files)
        state.paletteQuery = "b.rs:2:3"
        val item = state.paletteItems(backend.findFiles("b.rs", 10)).single()
        assertEquals("2:3", item.description)
        item.run()
        assertEquals("${backend.root}/src/b.rs", state.activeTab!!.path)
        assertEquals(Sel.caret(9), state.activeModel!!.selection)
        state.navigation.back()
        assertEquals("${backend.root}/a.rs", state.activeTab!!.path)
        assertEquals(Sel(1, 3), state.activeModel!!.selection)
        state.openPalette(PaletteMode.Files)
        state.paletteQuery = "b.rs:5"
        state.paletteItems(backend.findFiles("b.rs", 10)).single().run()
        assertEquals("${backend.root}/a.rs", state.activeTab!!.path)
        assertFalse(state.navigation.canGoBack)
    }

    @Test fun aPickerGrantCanOpenAtAColumnWithNoPreviousEditor() {
        val backend = FakeWorkspaceBackend(mapOf("main.kt" to "αβ"), kind = WorkspaceKind.SAF)
        val state = WorkbenchState(backend, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)
        state.start(openFirst = null, showWelcome = true)
        state.openPalette(PaletteMode.Files)
        state.paletteQuery = "main.kt:1:2"
        state.paletteItems(backend.findFiles("main.kt", 10)).single().run()
        assertEquals(Sel.caret(1), state.activeModel!!.selection)
        assertFalse(state.navigation.canGoBack)
    }

    @Test fun commandShortcutsArePrivateToTheProjectAndDoNotAcceptControlCodes() {
        val dir = Files.createTempDirectory("commands").toFile()
        try {
            val store = ProjectCommands(File(dir, "commands"), root)
            assertEquals(emptyList<String>(), store.read())
            val valid = listOf("python main.py", "printf 'Привіт'")
            store.write(valid)
            assertEquals(valid, ProjectCommands(File(dir, "commands"), root).read())
            assertEquals(emptyList<String>(), ProjectCommands(File(dir, "commands"), "$root/other").read())
            for (line in listOf(" ", "echo x\r", "cd src\n", "\u001b[1m", "\t", "abc\u202e", "x".repeat(1025))) {
                assertFalse(ProjectCommands.valid(line))
                assertTrue(runCatching { store.write(listOf(line)) }.isFailure)
            }
            assertEquals(valid, store.read())
            store.write(emptyList())
            assertEquals(emptyList<String>(), store.read())
        } finally {
            dir.deleteRecursively()
        }
    }
}
