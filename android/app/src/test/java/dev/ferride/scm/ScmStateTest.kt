package dev.ferride.scm

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.ferride.core.GitException
import dev.ferride.core.ScmChange
import dev.ferride.core.ScmGroup
import dev.ferride.editor.Sel
import dev.ferride.workbench.EditorTab
import dev.ferride.workbench.FakeWorkspaceBackend
import dev.ferride.workbench.InMemorySettingsStore
import dev.ferride.workbench.SampleProject
import dev.ferride.workbench.Settings
import dev.ferride.workbench.TabKind
import dev.ferride.workbench.WorkbenchState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScmStateTest {
    private val settings = InMemorySettingsStore()

    private fun state(repo: FakeScmRepo? = FakeScmRepo("/sample/sample")): WorkbenchState {
        val s = WorkbenchState(
            FakeWorkspaceBackend(),
            CoroutineScope(Dispatchers.Unconfined),
            Dispatchers.Unconfined,
            settingsStore = settings,
            scmProvider = FakeScmProvider(repo),
        )
        s.start(openFirst = null)
        return s
    }

    @Test
    fun loadsStatusHeadAndBadge() {
        val scm = state().scm
        assertEquals(ScmMode.Ready, scm.mode)
        assertEquals(6, scm.count)
        assertEquals(2, scm.staged.size)
        assertEquals(4, scm.unstaged.size)
        assertEquals("main*+", scm.headLabel)
    }

    @Test
    fun stageUnstageAndDiscardWithConfirmation() {
        val scm = state().scm
        val readme = scm.unstaged.first { it.path == "README.md" }
        scm.stage(readme)
        assertTrue(scm.staged.any { it.path == "README.md" && it.letter == "M" })
        scm.unstage(scm.staged.first { it.path == "README.md" })
        assertTrue(scm.unstaged.any { it.path == "README.md" })

        val untracked = scm.unstaged.first { it.letter == "U" }
        scm.discard(untracked)
        assertEquals("Are you sure you want to DELETE todo.md?", scm.confirm?.message)
        assertEquals("Delete File", scm.confirm?.buttons?.single()?.first)
        scm.discard(readme)
        assertEquals("Are you sure you want to discard changes in README.md?", scm.confirm?.message)
        scm.confirm!!.buttons.single().second()
        assertFalse(scm.unstaged.any { it.path == "README.md" })

        scm.discardAll()
        assertEquals("Discard All 3 Files", scm.confirm?.buttons?.single()?.first)
    }

    /** A workspace whose untracked `notes/todo.md` is open with its tab preview and docked preview. */
    private fun withOpenUntrackedMarkdown(): WorkbenchState {
        val backend = FakeWorkspaceBackend(SampleProject.files + mapOf("notes/todo.md" to "# Todo\n"))
        val s = WorkbenchState(
            backend,
            CoroutineScope(Dispatchers.Unconfined),
            Dispatchers.Unconfined,
            settingsStore = settings,
            scmProvider = FakeScmProvider(FakeScmRepo(backend.root)),
        )
        s.start(openFirst = null)
        s.sideBarDocked = true
        s.openFile("${backend.root}/notes/todo.md", preview = false)
        s.openMarkdownPreview(toSide = true)
        s.openMarkdownPreview(toSide = false)
        assertEquals("${s.backend.root}/notes/todo.md", s.sidePreview)
        assertTrue(s.tabs.any { it.kind == TabKind.MarkdownPreview })
        return s
    }

    @Test
    fun deletingAnUntrackedMarkdownSourceFromSourceControlClosesItsPreviews() {
        val s = withOpenUntrackedMarkdown()
        s.scm.discard(s.scm.unstaged.first { it.letter == "U" })
        s.scm.confirm!!.buttons.single().second()
        assertTrue("editor and preview tab are gone", s.tabs.none { it.path.endsWith("todo.md") })
        assertNull("the docked preview is gone", s.sidePreview)
    }

    @Test
    fun discardingAllChangesClosesThePreviewsOfTheDeletedUntrackedFiles() {
        val s = withOpenUntrackedMarkdown()
        s.scm.discardAll()
        s.scm.confirm!!.buttons.single().second()
        assertTrue(s.tabs.none { it.path.endsWith("todo.md") })
        assertNull(s.sidePreview)
    }

    @Test
    fun discardingTrackedChangesKeepsTheOpenPreview() {
        val s = withOpenUntrackedMarkdown()
        s.scm.discard(s.scm.unstaged.first { it.path == "README.md" })
        s.scm.confirm!!.buttons.single().second()
        assertEquals("${s.backend.root}/notes/todo.md", s.sidePreview)
        assertTrue(s.tabs.any { it.path.endsWith("todo.md") })
    }

    // ----- Source Control cleanup in a workspace below the repository root -------------------

    /**
     * A repository at `/repo` whose workspace is its `docs` folder. Git reports `docs/notes.md`
     * (relative to `/repo`), which is the workspace's `notes.md`; the workspace's own `docs/notes.md`
     * is a different file, at `/repo/docs/docs/notes.md`.
     */
    private class Nested {
        val backend = FakeWorkspaceBackend(
            initialFiles = mapOf("notes.md" to "# Notes\n", "docs/notes.md" to "# Other\n"),
            name = "docs",
            root = "/repo/docs",
        )
        val deleted = ScmChange("docs/notes.md", ScmGroup.WORKING_TREE, "U", "Untracked", false)
        val repo = FakeScmRepo("/repo", listOf(deleted))
        val provider = FakeScmProvider(repo)
        val s = WorkbenchState(
            backend,
            CoroutineScope(Dispatchers.Unconfined),
            Dispatchers.Unconfined,
            settingsStore = InMemorySettingsStore(),
            scmProvider = provider,
        ).also { it.start(openFirst = null) }

        val deletedPath = "/repo/docs/notes.md"
        val otherPath = "/repo/docs/docs/notes.md"

        /** The deleted file's editor, tab preview and docked preview. */
        fun openDeletedWithPreviews() {
            s.sideBarDocked = true
            s.openFile(deletedPath, preview = false)
            s.openMarkdownPreview(toSide = true)
            s.openMarkdownPreview(toSide = false)
        }

        fun openOtherUnsaved(): EditorTab = openUnsaved(s, otherPath)
    }

    private fun WorkbenchState.hasEditor(path: String) = tabs.any { it.kind == TabKind.File && it.path == path }
    private fun WorkbenchState.hasPreviewOf(path: String) =
        tabs.any { it.kind == TabKind.MarkdownPreview && previewSourcePath(it) == path }

    private fun confirmDelete(s: WorkbenchState) = s.scm.confirm!!.buttons.single().second()

    @Test
    fun deleteFileInANestedWorkspaceClosesOnlyTheDeletedFile() {
        val n = Nested()
        n.openDeletedWithPreviews()
        val unrelated = n.openOtherUnsaved()
        assertEquals(n.deletedPath, n.s.sidePreview)

        n.s.scm.discard(n.deleted)
        confirmDelete(n.s)

        assertFalse("the deleted file's editor closed", n.s.hasEditor(n.deletedPath))
        assertFalse("its preview tab closed", n.s.hasPreviewOf(n.deletedPath))
        assertNull("its docked preview closed", n.s.sidePreview)
        assertTrue("the other file's editor stays", n.s.hasEditor(n.otherPath))
        assertTrue("with its unsaved edit", unrelated.dirty)
        assertTrue(n.repo.changes.isEmpty())
    }

    @Test
    fun discardAllInANestedWorkspaceClosesOnlyTheDeletedFile() {
        val n = Nested()
        n.openDeletedWithPreviews()
        val unrelated = n.openOtherUnsaved()

        n.s.scm.discardAll()
        confirmDelete(n.s)

        assertFalse(n.s.hasEditor(n.deletedPath))
        assertFalse(n.s.hasPreviewOf(n.deletedPath))
        assertNull(n.s.sidePreview)
        assertTrue(n.s.hasEditor(n.otherPath))
        assertTrue(unrelated.dirty)
    }

    /** A workspace with untracked `a.md`, `b.md`, `c.md`, each open with its editor and its tab preview. */
    private class ThreeUntracked {
        val names = listOf("a.md", "b.md", "c.md")
        // `late.md` is on disk too; git only reports it after the confirmation is raised.
        val backend = FakeWorkspaceBackend(SampleProject.files + (names + "late.md").associateWith { "# $it\n" })
        val repo = FakeScmRepo(backend.root, names.map { ScmChange(it, ScmGroup.WORKING_TREE, "U", "Untracked", false) })
        val s = WorkbenchState(
            backend,
            CoroutineScope(Dispatchers.Unconfined),
            Dispatchers.Unconfined,
            settingsStore = InMemorySettingsStore(),
            scmProvider = FakeScmProvider(repo),
        ).also { it.start(openFirst = null) }

        fun path(name: String) = "${backend.root}/$name"

        fun openWithPreviews() {
            for (n in names) {
                s.openFile(path(n), preview = false)
                s.openMarkdownPreview(toSide = false)
            }
        }
    }

    @Test
    fun discardAllHandsGitExactlyTheFilesItConfirmedAndLeavesALateFileAlone() {
        val t = ThreeUntracked()
        t.openWithPreviews()
        t.s.scm.discardAll()
        assertEquals("Discard All 3 Files", t.s.scm.confirm?.buttons?.single()?.first)

        // A file shows up (and is opened) after the confirmation was raised.
        t.repo.changes += ScmChange("late.md", ScmGroup.WORKING_TREE, "U", "Untracked", false)
        t.s.openFile(t.path("late.md"), preview = false)
        t.s.openMarkdownPreview(toSide = false)

        confirmDelete(t.s)

        assertEquals("git got exactly the confirmed paths", t.names, t.repo.discarded)
        assertTrue("the late file was not discarded", t.repo.changes.any { it.path == "late.md" })
        assertTrue("its editor is still open", t.s.hasEditor(t.path("late.md")))
        assertTrue("and its preview", t.s.hasPreviewOf(t.path("late.md")))
        for (n in t.names) {
            assertFalse("$n's editor closed", t.s.hasEditor(t.path(n)))
            assertFalse("$n's preview closed", t.s.hasPreviewOf(t.path(n)))
        }
        assertNull(t.s.message)
    }

    @Test
    fun aDiscardAllThatFailsMidwayClosesOnlyWhatWasDeletedAndReportsTheError() {
        val t = ThreeUntracked()
        t.openWithPreviews()
        val unsavedB = t.s.tabs.first { it.kind == TabKind.File && it.path == t.path("b.md") }
        unsavedB.model!!.selection = Sel.caret(0)
        unsavedB.model.insert("typed ", true)
        t.s.onEditorChanged(unsavedB, contentChanged = true)
        val disk = t.s.diskRevision
        t.repo.onDiscardPath = { if (it == "c.md") throw GitException.Failed("Permission denied: c.md") }

        t.s.scm.discardAll()
        confirmDelete(t.s)

        // a.md was deleted before the failure: clean editor and preview are gone.
        assertFalse(t.s.hasEditor(t.path("a.md")))
        assertFalse(t.s.hasPreviewOf(t.path("a.md")))
        // b.md was deleted too, but its editor holds unsaved text: it stays, with its preview.
        assertTrue(t.s.hasEditor(t.path("b.md")))
        assertTrue(unsavedB.dirty)
        assertTrue(t.s.hasPreviewOf(t.path("b.md")))
        // c.md is still on disk: nothing of it closes.
        assertTrue(t.s.hasEditor(t.path("c.md")))
        assertTrue(t.s.hasPreviewOf(t.path("c.md")))
        assertEquals(listOf("c.md"), t.repo.changes.map { it.path })
        assertTrue("the error is reported: ${t.s.message}", t.s.message!!.contains("Permission denied: c.md"))
        assertTrue("files may have been rewritten: previews read them again", t.s.diskRevision > disk)
    }

    @Test
    fun aDiscardAllKeepsAnUnsavedEditorOpenAndSaysSo() {
        val t = ThreeUntracked()
        t.openWithPreviews()
        val unsaved = openUnsaved(t.s, t.path("a.md"))

        t.s.scm.discardAll()
        confirmDelete(t.s)

        assertTrue(t.s.hasEditor(t.path("a.md")))
        assertTrue(unsaved.dirty)
        assertTrue(t.s.message!!.contains("unsaved"))
        assertFalse(t.s.hasEditor(t.path("b.md")))
        assertFalse(t.s.hasPreviewOf(t.path("c.md")))
    }

    @Test
    fun openingAChangeInANestedWorkspaceOpensTheFileGitMeans() {
        val n = Nested()
        n.s.scm.open(n.deleted)
        assertEquals(n.deletedPath, n.s.activeTab!!.path)
    }

    @Test
    fun aDeletedFileWithUnsavedChangesStaysOpenWithItsPreview() {
        val n = Nested()
        n.openDeletedWithPreviews()
        val own = n.s.tabs.first { it.kind == TabKind.File && it.path == n.deletedPath }
        own.model!!.selection = Sel.caret(0)
        own.model.insert("typed ", true)
        n.s.onEditorChanged(own, contentChanged = true)

        n.s.scm.discard(n.deleted)
        confirmDelete(n.s)

        assertTrue("an unsaved editor is never closed silently", n.s.hasEditor(n.deletedPath))
        assertTrue(own.dirty)
        assertTrue("so its preview stays too", n.s.hasPreviewOf(n.deletedPath))
        assertEquals(n.deletedPath, n.s.sidePreview)
        assertTrue(n.s.message!!.contains("unsaved"))
    }

    @Test
    fun aConfirmationRaisedBeforeAWorkspaceSwitchDoesNothingInTheNewOne() {
        val n = Nested()
        n.s.scm.discard(n.deleted)
        val delete = n.s.scm.confirm!!.buttons.single().second
        // Another workspace with a file of the same relative name, and its own pending change.
        n.provider.repo = FakeScmRepo("/other", listOf(ScmChange("docs/notes.md", ScmGroup.WORKING_TREE, "U", "Untracked", false)))
        val other = FakeWorkspaceBackend(
            initialFiles = mapOf("docs/notes.md" to "# B\n"),
            name = "other",
            root = "/other",
        )
        assertTrue(n.s.openWorkspace(other))
        val newRepo = n.provider.repo!!

        delete()

        assertTrue("the old repository is untouched", n.repo.changes.contains(n.deleted))
        assertEquals("the new repository is untouched", 1, newRepo.changes.size)
        assertTrue(n.s.message!!.contains("workspace changed"))
    }

    @Test
    fun aDeletionFinishingAfterAWorkspaceSwitchLeavesTheNewWorkspaceAlone() {
        val n = Nested()
        n.openDeletedWithPreviews()
        lateinit var survivor: EditorTab
        // The git operation is running when the user opens another folder; its file has the same
        // relative name and an unsaved edit.
        var failure: Throwable? = null
        n.repo.onDiscard = {
            try {
                n.provider.repo = FakeScmRepo("/other", emptyList())
                val other = FakeWorkspaceBackend(
                    initialFiles = mapOf("notes.md" to "# B\n", "docs/notes.md" to "# B2\n"),
                    name = "other",
                    root = "/other",
                )
                assertTrue(n.s.openWorkspace(other))
                // Tabs are added directly: a file opened from inside this callback would only load after it returns.
                for (path in listOf("/other/docs/notes.md", "/other/notes.md")) {
                    val tab = EditorTab(path, other.createModel("# B\n", "notes.md"))
                    tab.dirty = true
                    n.s.tabs.add(tab)
                    if (path.endsWith("docs/notes.md")) survivor = tab
                }
            } catch (t: Throwable) {
                failure = t
            }
        }

        n.s.scm.discard(n.deleted)
        confirmDelete(n.s)

        // The git operation swallows what its callback throws; look at it first.
        assertNull(failure?.stackTraceToString(), failure)

        assertTrue(n.s.hasEditor("/other/notes.md"))
        assertTrue(n.s.hasEditor("/other/docs/notes.md"))
        assertTrue(survivor.dirty)
        assertTrue(n.s.tabs.filter { it.kind == TabKind.File }.all { it.dirty })
    }

    @Test
    fun commitAsksForIdentityThenUsesSettings() {
        val wb = state()
        val scm = wb.scm
        scm.commitMessage = "Add things"
        scm.commit()
        // No identity yet: two input boxes, saved to settings.json, then the commit goes through.
        assertEquals("Name", scm.inputBox?.placeholder)
        scm.inputBox!!.onAccept("Ada Lovelace")
        assertEquals("Email", scm.inputBox?.placeholder)
        scm.inputBox!!.onAccept("ada@example.com")
        assertEquals("Ada Lovelace", wb.settings.gitUserName)
        assertTrue(settings.read()!!.contains("git.user.email"))
        assertTrue(settings.read()!!.contains("ada@example.com"))
        assertEquals("", scm.commitMessage)
        assertTrue(scm.staged.isEmpty())
        assertEquals("Add things", (scm.repo as FakeScmRepo).commits.first().summary)
    }

    @Test
    fun smartCommitPromptsWhenNothingIsStaged() {
        val wb = state()
        wb.updateSettings { it.copy(gitUserName = "Ada", gitUserEmail = "ada@example.com") }
        val scm = wb.scm
        scm.unstageAll()
        assertTrue(scm.staged.isEmpty())
        scm.commitMessage = "Everything"
        scm.commit()
        assertEquals("There are no staged changes to commit.", scm.confirm?.message)
        assertEquals(listOf("Yes", "Always"), scm.confirm!!.buttons.map { it.first })
        scm.confirm!!.buttons[1].second() // Always
        assertTrue(wb.settings.gitEnableSmartCommit)
        assertTrue(scm.changes.none { it.group == ScmGroup.WORKING_TREE })
    }

    @Test
    fun emptyMessageAndNoChanges() {
        val wb = state(FakeScmRepo("/sample/sample", emptyList()))
        wb.scm.commit()
        assertEquals("Please provide a commit message.", wb.message)
        wb.scm.commitMessage = "x"
        wb.scm.commit()
        assertEquals("There are no changes to commit.", wb.message)
    }

    @Test
    fun branchPickerListsLocalThenRemoteAndChecksOut() {
        val scm = state().scm
        scm.showBranchPicker()
        val pick = scm.quickPick!!
        assertEquals("Select a branch or tag to checkout", pick.placeholder)
        assertEquals(
            listOf("Create new branch...", "feature/python", "main", "origin/main", "origin/release"),
            pick.items.map { it.label },
        )
        assertEquals("branches", pick.items[1].section)
        assertEquals("remote branches", pick.items[3].section)
        pick.query = "rel"
        assertEquals(listOf("origin/release"), pick.filtered().map { it.label })
        pick.filtered().single().run()
        assertEquals("release", scm.head?.branch)
        assertNull(scm.quickPick)
    }

    @Test
    fun pushWithoutUpstreamOffersToPublish() {
        val scm = state().scm
        scm.checkout("feature/python")
        scm.push()
        assertEquals("The branch 'feature/python' has no remote branch. Would you like to publish this branch?", scm.confirm?.message)
        scm.confirm!!.buttons.single().second()
        assertEquals("origin/feature/python", scm.head?.upstream)
    }

    @Test
    fun noRepositoryOffersInitAndClone() {
        val wb = state(repo = null)
        assertEquals(ScmMode.NoRepository, wb.scm.mode)
        assertTrue(wb.commands.get(GitCommandIds.INIT)!!.enabled())
        // The Welcome page's Start section shows "Clone Git Repository…" when this command exists.
        assertNotNull(wb.commands.get(dev.ferride.workbench.CommandIds.GIT_CLONE))
        assertFalse(wb.commands.get(GitCommandIds.COMMIT)!!.enabled())
        wb.commands.execute(GitCommandIds.INIT)
        assertEquals(ScmMode.Ready, wb.scm.mode)
        assertEquals("main", wb.scm.headLabel)
    }

    @Test
    fun cloneValidatesTheUrlAndNamesTheFolder() {
        val wb = state(repo = null)
        wb.scm.projectsDir = "/nonexistent/projects"
        wb.scm.promptClone()
        val box = wb.scm.inputBox
        assertNotNull(box)
        assertEquals("Provide repository URL", box!!.prompt)
        assertEquals("Only HTTPS URLs are supported.", box.validate("git@github.com:o/r.git"))
        assertNull(box.validate("https://github.com/o/r.git"))
        assertEquals("r", repoNameFromUrl("https://github.com/o/r.git"))
        assertEquals("ferride", repoNameFromUrl("https://github.com/FerraStack/ferride/"))
        assertEquals("https://github.com", hostKey("https://user@github.com/o/r.git"))
    }

    @Test
    fun gitSettingsRoundTrip() {
        val s = Settings.parse("""{ "git.user.name": "Ada", "git.user.email": "a@b.c", "git.enableSmartCommit": true }""")
        assertEquals("Ada", s.gitUserName)
        assertEquals("a@b.c", s.gitUserEmail)
        assertTrue(s.gitEnableSmartCommit)
        assertEquals(s, Settings.parse(s.toJson()))
    }

    @Test
    fun safFoldersAreUnsupportedAndSwitchingFoldersRestartsGit() {
        val wb = WorkbenchState(
            FakeWorkspaceBackend(kind = dev.ferride.core.WorkspaceKind.SAF),
            CoroutineScope(Dispatchers.Unconfined),
            Dispatchers.Unconfined,
            scmProvider = FakeScmProvider(FakeScmRepo("/sample/sample")),
        )
        wb.start(openFirst = null)
        assertEquals(ScmMode.Unsupported, wb.scm.mode)
        assertTrue(wb.openWorkspace(FakeWorkspaceBackend()))
        assertEquals(ScmMode.Ready, wb.scm.mode)
        assertEquals(6, wb.scm.count)
    }
}

/** Opens [path] and types into it: its tab is dirty. */
private fun openUnsaved(s: WorkbenchState, path: String): EditorTab {
    s.openFile(path, preview = false)
    val tab = s.tabs.first { it.kind == TabKind.File && it.path == path }
    tab.model!!.selection = Sel.caret(0)
    tab.model.insert("unsaved ", true)
    s.onEditorChanged(tab, contentChanged = true)
    assertTrue("$path is dirty", tab.dirty)
    return tab
}
