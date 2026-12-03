package dev.ferride.workbench

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.ferride.editor.Sel
import dev.ferride.ui.editDebounceMs
import dev.ferride.ui.isWebLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Markdown: Open Preview — only for Markdown, one preview per file, reads the open editor's text. */
@RunWith(AndroidJUnit4::class)
class MarkdownPreviewTest {
    private fun state(backend: FakeWorkspaceBackend = FakeWorkspaceBackend()) =
        WorkbenchState(backend, CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined)
            .also { it.start("README.md") }

    private val WorkbenchState.readme get() = "${backend.root}/README.md"

    @Test
    fun previewOpensForMarkdownOnly() {
        val s = state()
        assertTrue(s.commands.execute(CommandIds.MARKDOWN_PREVIEW))
        val preview = s.activeTab!!
        assertEquals(TabKind.MarkdownPreview, preview.kind)
        assertEquals("Preview README.md", preview.name)
        // The preview reads the open editor's (unsaved) text.
        val source = s.tabs.first { it.kind == TabKind.File }
        assertSame(source.model, s.previewSourceModel(s.previewSourcePath(preview)))
        // Opening it again focuses the same tab.
        s.activeIndex = 0
        s.commands.execute(CommandIds.MARKDOWN_PREVIEW)
        assertEquals(2, s.tabs.size)
        assertEquals(preview, s.activeTab)
        // Not for other languages, nor from the preview tab itself.
        s.openFile("${s.backend.root}/src/main.rs", preview = false)
        assertFalse(s.commands.execute(CommandIds.MARKDOWN_PREVIEW))
        assertFalse(s.commands.execute(CommandIds.MARKDOWN_PREVIEW_SIDE))
    }

    @Test
    fun previewOfAClosedFileReadsItFromDisk() {
        val s = state()
        s.commands.execute(CommandIds.MARKDOWN_PREVIEW)
        val preview = s.activeTab!!
        s.closeTab(0)
        val source = s.previewSourcePath(preview)
        assertEquals(s.readme, source)
        assertNull(s.previewSourceModel(source))
        assertTrue(s.readPreviewSource(source).startsWith("# hello-ferride"))
        // A file that can't be read previews as empty instead of throwing.
        assertEquals("", s.readPreviewSource("${s.backend.root}/missing.md"))
    }

    @Test
    fun readsTheClosedFileInItsOwnEncoding() {
        // The raw (readFile) text and the encoding-aware (openText) text differ, with
        // non-ASCII characters, so only the encoding-aware read can produce the result.
        val raw = "# grÃ¼Ã\u009Fe"
        val decoded = "# grüße"
        val backend = FakeWorkspaceBackend(
            initialFiles = SampleProject.files + ("README.md" to raw),
            encodingOf = mapOf("README.md" to "windows1252"),
            decodedText = mapOf("README.md" to decoded),
        )
        val s = state(backend)
        s.closeTab(0)
        assertEquals(raw, backend.readFile(s.readme))
        assertEquals(decoded, s.readPreviewSource(s.readme))
    }

    @Test
    fun toTheSideOnAWideWindowDocksThePreviewBesideTheEditor() {
        val s = state()
        s.sideBarDocked = true
        assertTrue(s.commands.execute(CommandIds.MARKDOWN_PREVIEW_SIDE))
        assertEquals(s.readme, s.sidePreview)
        assertEquals("no extra tab", 1, s.tabs.size)
        assertEquals(TabKind.File, s.activeTab!!.kind)
        // The same command again closes it.
        s.commands.execute(CommandIds.MARKDOWN_PREVIEW_SIDE)
        assertNull(s.sidePreview)
        // Open Preview is always a tab, even on a wide window.
        s.commands.execute(CommandIds.MARKDOWN_PREVIEW)
        assertEquals(TabKind.MarkdownPreview, s.activeTab!!.kind)
    }

    @Test
    fun toTheSideOnANarrowWindowOpensATab() {
        val s = state()
        s.sideBarDocked = false
        assertTrue(s.commands.execute(CommandIds.MARKDOWN_PREVIEW_SIDE))
        assertNull(s.sidePreview)
        assertEquals(TabKind.MarkdownPreview, s.activeTab!!.kind)
    }

    @Test
    fun closingTheSourceClosesTheDockedPreview() {
        val s = state()
        s.sideBarDocked = true
        s.commands.execute(CommandIds.MARKDOWN_PREVIEW_SIDE)
        s.closeTab(0)
        assertNull(s.sidePreview)
    }

    @Test
    fun replacingTheSourceEditorClosesTheDockedPreview() {
        val s = state()
        s.sideBarDocked = true
        s.tabs[0].preview = true
        s.commands.execute(CommandIds.MARKDOWN_PREVIEW_SIDE)
        assertEquals(s.readme, s.sidePreview)
        // A preview (italic) tab is replaced by the next file, without closeTab.
        s.openFile("${s.backend.root}/src/main.rs", preview = true)
        assertTrue("README's editor is gone", s.tabs.none { it.path == s.readme })
        assertNull("its docked preview goes with it", s.sidePreview)
    }

    @Test
    fun deselectingTheSourceTabKeepsTheDockedPreview() {
        val s = state()
        s.sideBarDocked = true
        s.tabs[0].preview = false
        s.commands.execute(CommandIds.MARKDOWN_PREVIEW_SIDE)
        s.openFile("${s.backend.root}/src/main.rs", preview = false)
        assertEquals("main.rs is active", "main.rs", s.activeTab!!.name)
        assertEquals(s.readme, s.sidePreview)
        s.selectTab(0)
        assertEquals(s.readme, s.sidePreview)
    }

    @Test
    fun openingAnotherWorkspaceClosesTheDockedPreview() {
        val s = state()
        s.sideBarDocked = true
        s.commands.execute(CommandIds.MARKDOWN_PREVIEW_SIDE)
        assertEquals(s.readme, s.sidePreview)
        assertTrue(s.openWorkspace(FakeWorkspaceBackend()))
        assertTrue(s.tabs.none { it.kind == TabKind.File && it.path == s.readme })
        assertNull("no preview of the previous workspace's file", s.sidePreview)
    }

    @Test
    fun deletingTheSourceFromTheExplorerClosesTheDockedPreview() {
        val s = state()
        s.sideBarDocked = true
        s.commands.execute(CommandIds.MARKDOWN_PREVIEW_SIDE)
        s.requestDelete(s.tree[s.backend.root]!!.first { it.path == s.readme })
        s.confirmDelete()
        assertNull(s.sidePreview)
    }

    @Test
    fun deletingTheSourceClosesItsPreviewTab() {
        val s = state()
        s.commands.execute(CommandIds.MARKDOWN_PREVIEW)
        assertEquals(2, s.tabs.size)
        s.requestDelete(s.tree[s.backend.root]!!.first { it.path == s.readme })
        s.confirmDelete()
        assertTrue("the editor and its preview are gone", s.tabs.none { it.path.endsWith("README.md") })
    }

    @Test
    fun deletingAFileInTheExplorerNeverClosesItsUnsavedEditor() {
        val s = state()
        s.commands.execute(CommandIds.MARKDOWN_PREVIEW)
        val source = s.tabs.first { it.kind == TabKind.File }
        source.model!!.selection = Sel.caret(0)
        source.model.insert("typed ", true)
        s.onEditorChanged(source, contentChanged = true)
        s.requestDelete(s.tree[s.backend.root]!!.first { it.path == s.readme })
        s.confirmDelete()
        assertTrue("the unsaved editor stays", s.tabs.any { it.kind == TabKind.File && it.path == s.readme })
        assertTrue("and its preview", s.tabs.any { it.kind == TabKind.MarkdownPreview })
        assertTrue(s.message!!.contains("unsaved"))
    }

    @Test
    fun onlyTextChangesCountAsContentRevisions() {
        val s = state()
        val tab = s.tabs.first { it.kind == TabKind.File }
        val before = tab.contentRevision
        val revision = tab.revision
        s.onEditorChanged(tab, contentChanged = false)
        s.onEditorChanged(tab, contentChanged = false)
        assertEquals("caret moves don't change the content revision", before, tab.contentRevision)
        assertEquals("but they still refresh the status bar", revision + 2, tab.revision)
        s.onEditorChanged(tab, contentChanged = true)
        assertEquals(before + 1, tab.contentRevision)
    }

    @Test
    fun typingWaitsLongerBeforeParsingABiggerDocument() {
        assertEquals(150L, editDebounceMs(0))
        assertTrue(editDebounceMs(1_000_000) > editDebounceMs(1_000))
        assertEquals("never more than a second and a half", 1_500L, editDebounceMs(100_000_000))
    }

    @Test
    fun renamingTheSourceMovesItsPreviewTab() {
        val s = state()
        s.commands.execute(CommandIds.MARKDOWN_PREVIEW)
        s.startRename(s.tree[s.backend.root]!!.first { it.path == s.readme })
        s.commitExplorerEdit("GUIDE.md")
        val preview = s.tabs.first { it.kind == TabKind.MarkdownPreview }
        assertEquals("${s.backend.root}/GUIDE.md", s.previewSourcePath(preview))
        assertEquals("Preview GUIDE.md", preview.name)
        assertSame(s.tabs.first { it.kind == TabKind.File }.model, s.previewSourceModel("${s.backend.root}/GUIDE.md"))
    }

    @Test
    fun onlyWebLinksOpen() {
        assertTrue(isWebLink("https://example.com/a"))
        assertTrue(isWebLink("http://example.com"))
        assertTrue(isWebLink("HTTPS://example.com"))
        for (inert in listOf("javascript:alert(1)", "file:///etc/passwd", "content://x/y", "intent://x#Intent;end", "data:text/html,x", "ftp://x", "./other.md", "#anchor", "")) {
            assertFalse(inert, isWebLink(inert))
        }
    }
}
