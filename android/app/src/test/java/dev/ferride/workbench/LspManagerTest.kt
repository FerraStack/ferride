package dev.ferride.workbench

import android.app.Activity
import android.os.Looper
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.ferride.editor.CodeEditorView
import dev.ferride.core.FerruxStatus
import dev.ferride.core.LspCompletion
import dev.ferride.core.LspLocation
import dev.ferride.core.LspQuickFix
import dev.ferride.core.LspTextEdit
import dev.ferride.core.WorkspaceKind
import dev.ferride.editor.EditorModel
import dev.ferride.editor.RustEditorModel
import dev.ferride.editor.Sel
import dev.ferride.editor.Snippets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LspManagerTest {
    private data class SpawnCall(
        val argv: List<String>,
        val cwd: String?,
        val session: FakeLspSession,
        val callbacks: LspCallbacks,
    )

    private class FakeCancellation : LspCancellationToken {
        @Volatile var cancelled = false
        override fun cancel() {
            cancelled = true
        }
    }

    private class FakeLspSession(
        private val serverName: String = "fake-lsp",
        private val triggerChars: List<String> = listOf("."),
        private val formattingSupported: Boolean = true,
    ) : LspSessionHandle {
        val events = CopyOnWriteArrayList<String>()
        var initializedRoot: String? = null
        var nextCompletions: List<LspCompletion> = emptyList()
        var completionError: Throwable? = null
        var nextHover: String? = null
        var nextLocations: List<LspLocation>? = null
        var nextReferences: List<LspLocation>? = null
        var nextFormatting: List<LspTextEdit> = emptyList()
        var nextFixes: List<LspQuickFix> = emptyList()
        var closed = false
        var shutdownCalled = false
        var onInitialize: () -> Unit = {}
        var savedText: String? = null
        val openedLatch = CountDownLatch(1)
        val changeLatch = CountDownLatch(1)
        val saveLatch = CountDownLatch(1)
        val closeDocLatch = CountDownLatch(1)

        override fun initialize(rootPath: String?): String {
            onInitialize()
            initializedRoot = rootPath
            events += "initialize:$rootPath"
            return serverName
        }

        override fun didOpen(path: String, languageId: String, version: Int, text: String) {
            events += "didOpen:$path:$languageId:$version"
            openedLatch.countDown()
        }

        override fun didChangeFull(path: String, version: Int, text: String) {
            events += "didChangeFull:$path:$version"
            changeLatch.countDown()
        }

        override fun didChangeDocument(path: String, version: Int, model: EditorModel): Boolean {
            events += "didChange:$path:$version:${model.text()}"
            changeLatch.countDown()
            return true
        }

        override fun didSave(path: String, text: String) {
            savedText = text
            events += "didSave:$path"
            saveLatch.countDown()
        }

        override fun didClose(path: String) {
            events += "didClose:$path"
            closeDocLatch.countDown()
        }

        override fun completion(path: String, line: Int, column: Int, cancel: LspCancellationToken?): List<LspCompletion> {
            events += "completion:$path:$line:$column"
            completionError?.let { throw it }
            return nextCompletions
        }

        override fun hover(path: String, line: Int, column: Int, cancel: LspCancellationToken?): String? {
            events += "hover:$path:$line:$column"
            return nextHover
        }

        override fun locations(
            path: String, line: Int, column: Int, references: Boolean, cancel: LspCancellationToken,
        ): List<LspLocation>? {
            events += "locations:$references:$path:$line:$column"
            return if (references) nextReferences ?: nextLocations else nextLocations
        }

        override fun formatting(path: String, tabSize: Int, insertSpaces: Boolean, cancel: LspCancellationToken?): List<LspTextEdit> {
            events += "formatting:$path:$tabSize:$insertSpaces"
            return nextFormatting
        }

        override fun quickFixes(path: String, version: Int, context: String, cancel: LspCancellationToken): List<LspQuickFix> {
            events += "fix:$path:$version:$context"
            return nextFixes
        }

        override fun supportsFormatting(): Boolean = formattingSupported
        override fun completionTriggerCharacters(): List<String> = triggerChars

        override fun shutdown() {
            shutdownCalled = true
            events += "shutdown"
        }

        override fun isClosed(): Boolean = closed

        override fun close() {
            closed = true
            events += "close"
        }
    }

    private class FakeLspLauncher(
        private val onSpawn: (argv: List<String>, callbacks: LspCallbacks) -> FakeLspSession,
    ) : LspLauncher {
        val spawns = CopyOnWriteArrayList<SpawnCall>()
        val cancellations = CopyOnWriteArrayList<FakeCancellation>()

        override fun spawn(argv: List<String>, env: Map<String, String>, cwd: String?, callbacks: LspCallbacks): LspSessionHandle {
            val s = onSpawn(argv, callbacks)
            spawns += SpawnCall(argv, cwd, s, callbacks)
            return s
        }

        override fun newCancellation(): LspCancellationToken = FakeCancellation().also { cancellations += it }
    }

    @Test
    fun settingsRoundTripAndApplyToPreserveLspServers() {
        val json = """
            {
              // comment preserved
              "ferride.lsp.enabled": false,
              "ferride.lsp.servers": {
                "rust": ["rust-analyzer", "--log-file", "/tmp/ra.log"],
                "python": "pylsp --verbose"
              }
            }
        """.trimIndent()
        val parsed = Settings.parseResult(json).getOrThrow()
        assertFalse(parsed.lspEnabled)
        assertEquals(listOf("rust-analyzer", "--log-file", "/tmp/ra.log"), parsed.lspServers["rust"])
        assertEquals(listOf("pylsp", "--verbose"), parsed.lspServers["python"])

        val serialized = Settings.parseResult(parsed.toJson()).getOrThrow()
        assertEquals(parsed.lspEnabled, serialized.lspEnabled)
        assertEquals(parsed.lspServers, serialized.lspServers)

        // Changing an unrelated setting leaves ferride.lsp.servers untouched in JSONC.
        val updated = parsed.copy(fontSize = 18)
        val edited = updated.applyTo(json, parsed)
        assertTrue(edited.contains("// comment preserved"))
        assertTrue(edited.contains("\"python\": \"pylsp --verbose\""))
    }

    @Test
    fun unavailableStatusAndCustomServerOverride() {
        val pool = Executors.newCachedThreadPool()
        val io = pool.asCoroutineDispatcher()
        try {
            val launcher = FakeLspLauncher { argv, _ ->
                if (argv == listOf("rust-analyzer")) error("missing primary binary")
                FakeLspSession(serverName = "custom-ra")
            }
            val files = linkedMapOf(
                "src/main.rs" to "fn main() {}\n",
                "notes.txt" to "plain text\n",
            )
            val backend = FakeWorkspaceBackend(
                root = "/data/user/0/dev.ferrux/files/home/proj",
                kind = WorkspaceKind.FERRUX,
                initialFiles = files,
                ferruxProvider = { FerruxStatus.Ready("Ferrux (API v1)") },
                modelFactory = RustEditorModel::create,
            )
            val state = WorkbenchState(
                backend = backend,
                scope = CoroutineScope(Dispatchers.Unconfined),
                io = io,
                lspLauncher = launcher,
            )
            state.start(openFirst = "src/main.rs")
            waitUntil { state.lsp.statusForLanguage("rust") is LspServerStatus.Unavailable }
            assertEquals("unavailable", state.lsp.statusSummary(state.activeTab))
            assertTrue(launcher.spawns.isEmpty())

            // Applying a custom lspServers override starts the configured server.
            state.updateSettings { it.copy(lspServers = mapOf("rust" to listOf("/opt/ra", "--stdio"))) }
            waitUntil { launcher.spawns.size == 1 && launcher.spawns[0].session.openedLatch.count == 0L }
            assertEquals(listOf("/opt/ra", "--stdio"), launcher.spawns.single().argv)
            assertEquals("custom-ra", state.lsp.statusSummary(state.activeTab))
            state.closeLspNow()
        } finally {
            io.close()
            pool.shutdownNow()
        }
    }

    @Test
    fun locationsStayInTheProjectAndBackRestoresTheExactSourceSelection() {
        val root = "/data/user/0/dev.ferrux/files/home/мій проєкт"
        val path = "$root/lib.rs"
        val declaration = LspLocation(path, 1, 7, 1, 13)
        val reference = LspLocation("$root/main.rs", 0, 0, 0, 6)
        val session = FakeLspSession().apply { nextLocations = listOf(declaration) }
        val io = Executors.newCachedThreadPool().asCoroutineDispatcher()
        try {
            val backend = FakeWorkspaceBackend(
                root = root, kind = WorkspaceKind.FERRUX,
                initialFiles = linkedMapOf("main.rs" to "double(2);\n", "lib.rs" to "// twice\npub fn double(x: i32) {}\n"),
                ferruxProvider = { FerruxStatus.Ready("Ferrux") }, modelFactory = RustEditorModel::create,
            )
            val state = WorkbenchState(backend, CoroutineScope(Dispatchers.Unconfined), io,
                lspLauncher = FakeLspLauncher { _, _ -> session })
            state.start(openFirst = "main.rs")
            waitUntil { session.openedLatch.count == 0L }
            val origin = state.activeTab!!
            origin.preview = true
            origin.model!!.selection = Sel.caret(2)
            assertTrue(state.commands.execute(CommandIds.DEFINITION))
            waitUntil { state.activeTab?.path == path }
            assertEquals(Sel(7 + 9, 13 + 9), state.activeModel!!.selection)
            assertFalse(origin.preview)
            assertTrue("locations:false:$root/main.rs:0:2" in session.events)
            assertTrue(state.commands.execute(CommandIds.GO_BACK))
            assertTrue(state.activeTab === origin)
            assertEquals(Sel.caret(2), state.activeModel!!.selection)
            assertFalse(state.navigation.canGoBack)

            session.nextLocations = listOf(reference, declaration, reference, declaration.copy(path = "$root-other/file"))
            state.lsp.navigate(references = true)
            waitUntil { state.paletteOpen }
            val rows = checkNotNull(state.quickPick).items()
            assertEquals(listOf("main.rs:1:1", "lib.rs:2:8"), rows.map { it.label })
            origin.model!!.selection = Sel.caret(3)
            rows.last().run()
            assertTrue(state.activeTab === origin)
            assertFalse(state.paletteOpen)
            assertTrue(state.message.orEmpty().contains("changed"))

            session.nextLocations = listOf(declaration.copy(startLine = 999, endLine = 999))
            state.lsp.navigate(references = false)
            waitUntil { state.message.orEmpty().contains("destination changed") }
            assertTrue(state.activeTab === origin)
            assertFalse(state.navigation.canGoBack)
            state.lsp.closeNow()
        } finally {
            io.close()
        }
    }

    @Test
    fun kotlinFindsReferencesFromTheResolvedDeclarationInsideTheWorkspace() {
        val root = "/data/user/0/dev.ferrux/files/home/Київ"
        val session = FakeLspSession().apply {
            nextLocations = listOf(LspLocation("$root/math.kt", 0, 4, 0, 10))
            nextReferences = listOf(LspLocation("$root/main.kt", 0, 12, 0, 18))
        }
        val io = Executors.newCachedThreadPool().asCoroutineDispatcher()
        try {
            val backend = FakeWorkspaceBackend(
                root = root,
                kind = WorkspaceKind.FERRUX,
                initialFiles = linkedMapOf("main.kt" to "fun main(){ double(21) }\n", "math.kt" to "fun double(n: Int) = 2*n\n"),
                ferruxProvider = { FerruxStatus.Ready("Ferrux") },
                modelFactory = RustEditorModel::create,
            )
            val state = WorkbenchState(backend, CoroutineScope(Dispatchers.Unconfined), io,
                lspLauncher = FakeLspLauncher { _, _ -> session })
            state.start("main.kt")
            waitUntil { session.openedLatch.count == 0L }
            state.activeModel!!.selection = Sel.caret(14)
            state.lsp.navigate(references = true)
            waitUntil { state.paletteOpen }
            assertEquals(
                listOf("locations:false:$root/main.kt:0:14", "locations:true:$root/math.kt:0:4"),
                session.events.filter { it.startsWith("locations:") },
            )
            val rows = checkNotNull(state.quickPick).items()
            assertEquals(listOf("math.kt:1:5", "main.kt:1:13"), rows.map { it.label })
            state.dismissQuickPick()
            session.nextLocations = listOf(LspLocation("/outside/private.kt", 0, 4, 0, 10))
            state.lsp.navigate(references = true)
            waitUntil { state.message.orEmpty().startsWith("No references") }
            assertTrue(session.events.none { "outside" in it })
            state.lsp.closeNow()
        } finally {
            io.close()
        }
    }

    @Test
    fun locationsRejectTraversalInvalidRangesAndStaleFiles() {
        val row = LspLocation("/root/sub/app.py", 1, 0, 2, 1)
        assertTrue(row.inside("/root"))
        assertFalse(row.inside("/root/sub/app"))
        assertFalse(row.copy(startLine = 3).inside("/root"))
        assertFalse(row.copy(startColumn = -1).inside("/root"))
        for (path in listOf("/root2/x", "/root/../a", "/root/./x", "/root//x", "/root/x\u0000.py", "https://example.com")) {
            assertFalse(path, row.copy(path = path).inside("/root"))
        }
        val state = WorkbenchState(
            FakeWorkspaceBackend(root = "/root", initialFiles = linkedMapOf("main.py" to "🚀 test\n")),
            CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined,
        )
        state.start("main.py")
        val tab = checkNotNull(state.activeTab)
        val insidePair = LspLocation("/root/main.py", 0, 1, 0, 2)
        state.navigation.visit(insidePair) { true }
        assertFalse(state.navigation.canGoBack)
        val valid = insidePair.copy(startColumn = 3, endColumn = 7)
        state.navigation.visit(valid) { false }
        assertFalse(state.navigation.canGoBack)
        state.navigation.visit(valid) { true }
        assertEquals(Sel(3, 7), tab.model!!.selection)
        assertTrue(state.navigation.canGoBack)
        tab.model!!.insert("new", true)
        assertFalse(state.navigation.canGoBack)
    }

    @Test
    fun lifecycleSyncDiagnosticsCompletionHoverAndFormatting() {
        val pool = Executors.newCachedThreadPool()
        val io = pool.asCoroutineDispatcher()
        try {
            val launcher = FakeLspLauncher { argv, _ ->
                if (argv.firstOrNull() == "typescript-language-server") error("missing tsserver")
                FakeLspSession(
                    serverName = "mock-${argv.firstOrNull()}",
                    triggerChars = listOf("."),
                    formattingSupported = true,
                ).apply {
                    nextCompletions = listOf(
                        LspCompletion("println!", "macro", "println!(\"\")"),
                        LspCompletion("print!", "macro", "print!()"),
                        LspCompletion("len", "fn(&self) -> usize", "len()"),
                    )
                    nextHover = "fn main()\nEntry point"
                    nextFormatting = listOf(
                        LspTextEdit(0, 0, 0, 12, "fn main() {}"),
                    )
                }
            }
            var ferruxState: FerruxStatus = FerruxStatus.Ready("Ferrux (API v1)")
            val files = linkedMapOf(
                "src/main.rs" to "fn  main(){}\n",
                "src/app.ts" to "const x = 1;\n",
            )
            val backend = FakeWorkspaceBackend(
                root = "/data/user/0/dev.ferrux/files/home/proj",
                kind = WorkspaceKind.FERRUX,
                initialFiles = files,
                ferruxProvider = { ferruxState },
                modelFactory = RustEditorModel::create,
            )
            val state = WorkbenchState(
                backend = backend,
                scope = CoroutineScope(Dispatchers.Unconfined),
                io = io,
                lspLauncher = launcher,
            )
            state.start(openFirst = "src/main.rs")
            waitUntil { launcher.spawns.size == 1 && launcher.spawns[0].session.openedLatch.count == 0L }

            val rsSpawn = launcher.spawns.single()
            assertEquals(listOf("rust-analyzer"), rsSpawn.argv)
            assertEquals(backend.root, rsSpawn.cwd)
            assertEquals(backend.root, rsSpawn.session.initializedRoot)
            assertEquals("mock-rust-analyzer", state.lsp.statusSummary(state.activeTab))

            // Diagnostics callback populates WorkbenchState.diagnostics and counts.
            val mainPath = "${backend.root}/src/main.rs"
            rsSpawn.callbacks.onDiagnostics(
                mainPath,
                1,
                listOf(Diagnostic(0, 0, 0, 2, 1, "syntax error", "rustc")),
            )
            waitUntil { state.errorCount == 1 }
            assertEquals(1, state.diagnostics[mainPath]?.size)

            // Hover request.
            state.activeModel!!.selection = Sel.caret(3)
            state.lsp.requestHover()
            waitUntil { state.lsp.hoverPopup != null }
            assertEquals("fn main()\nEntry point", state.lsp.hoverPopup?.text)

            // Cursor move dismisses hover.
            state.activeModel!!.selection = Sel.caret(4)
            state.onEditorChanged(state.activeTab!!, contentChanged = false)
            assertNull(state.lsp.hoverPopup)

            // Trigger completion and filter by typing prefix.
            val tab = state.activeTab!!
            val model = tab.model!!
            model.selection = Sel.caret(model.length)
            model.insert("pr", true)
            state.onEditorChanged(tab, contentChanged = true)
            state.lsp.triggerCompletion()
            waitUntil { state.lsp.completionPopup != null && !state.lsp.completionPopup!!.loading }
            assertEquals(2, state.lsp.completionPopup!!.filteredItems.size)
            assertEquals("println!", state.lsp.completionPopup!!.filteredItems[0].label)

            // Arrow down selects second filtered item and Enter accepts it.
            assertTrue(state.onEditorKeyDown(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
            assertEquals(1, state.lsp.completionPopup!!.selectedIndex)
            assertTrue(state.onEditorKeyDown(KeyEvent.KEYCODE_ENTER, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
            assertNull(state.lsp.completionPopup)
            assertTrue(model.text().endsWith("print!()"))

            // Debounced didChange eventually reaches the session.
            assertTrue(rsSpawn.session.changeLatch.await(5, TimeUnit.SECONDS))

            // Trigger-character auto-completion fires when typing ".".
            model.insert(".", true)
            state.onEditorChanged(tab, contentChanged = true)
            waitUntil { state.lsp.completionPopup != null && !state.lsp.completionPopup!!.loading }
            // Global key dispatch accepts completion even when the editor doesn't hold view focus
            // (e.g. right after invoking Trigger Suggest from the Command Palette), but not while
            // the Command Palette itself is open.
            state.editorFocused = false
            state.paletteOpen = true
            assertFalse(state.onKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
            state.paletteOpen = false
            assertTrue(state.onKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
            assertNull(state.lsp.completionPopup)

            // Format document replaces line 0 using LspTextEdit.
            state.lsp.formatDocument()
            waitUntil { model.text().startsWith("fn main() {}") }

            // Saving flushes and sends didSave.
            state.save(tab)
            assertTrue(rsSpawn.session.saveLatch.await(5, TimeUnit.SECONDS))

            // Candidate fallback: typescript-language-server throws -> falls back to vtsls.
            state.openFile("${backend.root}/src/app.ts", preview = false)
            waitUntil { launcher.spawns.size == 2 && launcher.spawns[1].session.openedLatch.count == 0L }
            assertEquals(listOf("vtsls", "--stdio"), launcher.spawns[1].argv)

            // Disabling LSP closes sessions and clears diagnostics.
            state.updateSettings { it.copy(lspEnabled = false) }
            waitUntil { rsSpawn.session.closed && state.diagnostics.isEmpty() }
            assertEquals("disabled", state.lsp.statusSummary(tab))

            // Re-enabling opens active tabs again.
            state.updateSettings { it.copy(lspEnabled = true) }
            waitUntil { launcher.spawns.size == 4 }

            // Ferrux disconnect tears down sessions.
            ferruxState = FerruxStatus.NotPaired
            state.refreshFerruxStatus()
            waitUntil { launcher.spawns.all { it.session.closed } }
            assertEquals("off", state.lsp.statusSummary(tab))
        } finally {
            io.close()
            pool.shutdownNow()
        }
    }

    @Test
    fun safWorkspacePathsAreIgnoredByLsp() {
        val pool = Executors.newCachedThreadPool()
        val io = pool.asCoroutineDispatcher()
        try {
            val launcher = FakeLspLauncher { _, _ -> FakeLspSession() }
            val backend = FakeWorkspaceBackend(
                name = "Shared",
                kind = WorkspaceKind.SAF,
                root = "content://com.android.externalstorage/tree/1234",
                initialFiles = linkedMapOf("src/main.rs" to "fn main() {}\n"),
                ferruxProvider = { FerruxStatus.Ready("Ferrux (API v1)") },
                modelFactory = RustEditorModel::create,
            )
            val state = WorkbenchState(
                backend = backend,
                scope = CoroutineScope(Dispatchers.Unconfined),
                io = io,
                lspLauncher = launcher,
            )
            state.start(openFirst = "src/main.rs")
            waitUntil { state.tabs.isNotEmpty() }
            assertEquals("off", state.lsp.statusSummary(state.activeTab))
            assertTrue(launcher.spawns.isEmpty())
            state.closeLspNow()
        } finally {
            io.close()
            pool.shutdownNow()
        }
    }

    private val printSnippets = Snippets.parse(
        """{ "println": { "prefix": "println", "body": "println!(\"${'$'}{1}\");${'$'}0", "description": "println!" } }""",
    )

    /**
     * The `io` dispatcher of the snippet tests: work queued on it runs only when the test calls [runPending], on
     * the test thread. A fake server's answer is therefore released exactly where the test says, and nothing here
     * waits on the clock.
     */
    private class ManualDispatcher : kotlinx.coroutines.CoroutineDispatcher() {
        private val queue = java.util.ArrayDeque<Runnable>()

        override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
            synchronized(queue) { queue.addLast(block) }
        }

        /** Runs the queued work, and what that queues, until none is left. Returns how many blocks ran. */
        fun runPending(): Int {
            var ran = 0
            while (true) {
                val next = synchronized(queue) { queue.pollFirst() } ?: break
                next.run()
                ran++
            }
            return ran
        }
    }

    private fun rustStateWithServer(launcher: FakeLspLauncher, io: ManualDispatcher): WorkbenchState {
        val backend = FakeWorkspaceBackend(
            root = "/data/user/0/dev.ferrux/files/home/proj",
            kind = WorkspaceKind.FERRUX,
            initialFiles = linkedMapOf("src/main.rs" to "fn main() {}\n"),
            ferruxProvider = { FerruxStatus.Ready("Ferrux (API v1)") },
            modelFactory = RustEditorModel::create,
        )
        val state = WorkbenchState(
            backend = backend,
            scope = CoroutineScope(Dispatchers.Unconfined),
            io = io,
            lspLauncher = launcher,
        )
        state.snippetLoader = { if (it == "rust") printSnippets else emptyList() }
        state.start(openFirst = "src/main.rs")
        io.runPending()
        assertEquals("the server was started once", 1, launcher.spawns.size)
        assertEquals("the document was opened on it", 0L, launcher.spawns[0].session.openedLatch.count)
        return state
    }

    @Test
    fun aDeadCandidateCannotUnregisterItsSuccessfulFallback() {
        val io = ManualDispatcher()
        val launcher = FakeLspLauncher { argv, listener ->
            FakeLspSession(serverName = argv.first()).apply {
                if (argv.first() == "basedpyright-langserver") {
                    onInitialize = { listener.onClosed(); error("early EOF") }
                }
            }
        }
        val state = rustStateWithServer(launcher, io)
        // The Languages button can probe a language that has no open file.
        state.lsp.restartLanguage("python", state.allTabs)
        io.runPending()
        assertEquals(3, launcher.spawns.size)
        val failed = launcher.spawns[1]
        assertTrue(failed.session.closed)
        failed.callbacks.onClosed()
        failed.callbacks.onMessage(1, "from a failed candidate", true)
        io.runPending()
        assertEquals(LspServerStatus.Ready("pyright-langserver"), state.lsp.statusForLanguage("python"))
        assertFalse(state.message == "from a failed candidate")
        assertFalse(launcher.spawns[2].session.closed)
        state.closeLspNow()
    }

    @Test
    fun unexpectedExitClearsOldDiagnosticsAndReopensOnceButStopSticks() {
        val io = ManualDispatcher()
        val launcher = FakeLspLauncher { _, _ -> FakeLspSession() }
        val state = rustStateWithServer(launcher, io)
        val first = launcher.spawns.single()
        val path = state.activeTab!!.path
        val problem = Diagnostic(0, 0, 0, 1, 1, "late")
        first.callbacks.onDiagnostics(path, null, listOf(problem))
        first.callbacks.onClosed()
        io.runPending()
        assertEquals(2, launcher.spawns.size)
        assertTrue(first.session.closed)
        val second = launcher.spawns.last()
        assertTrue(second.session.events.any { it.startsWith("didOpen:") })
        first.callbacks.onDiagnostics(path, null, listOf(problem))
        second.callbacks.onDiagnostics(path, state.activeModel!!.version.toInt() - 1, listOf(problem))
        assertNull(state.diagnostics[path])
        second.callbacks.onClosed()
        io.runPending()
        assertEquals(2, launcher.spawns.size)
        assertTrue(state.lsp.statusForLanguage("rust") is LspServerStatus.Unavailable)
        state.lsp.restartLanguage("rust", state.allTabs)
        io.runPending()
        assertEquals(3, launcher.spawns.size)
        state.lsp.stopLanguage("rust")
        state.lsp.syncEnvironment(state.allTabs)
        state.lsp.triggerCompletion()
        io.runPending()
        assertEquals(3, launcher.spawns.size)
        assertEquals(LspServerStatus.Stopped, state.lsp.statusForLanguage("rust"))
        state.closeLspNow()
    }

    @Test
    fun aFailedInitializationReleasesCompletionAndAnOverrideRetiresTheOldProcess() {
        val io = ManualDispatcher()
        val launcher = FakeLspLauncher { argv, _ ->
            FakeLspSession().apply { if (argv.first() == "broken") onInitialize = { error("absent") } }
        }
        val state = rustStateWithServer(launcher, io)
        val first = launcher.spawns.single()
        state.updateSettings { it.copy(lspServers = mapOf("rust" to listOf("broken"))) }
        state.lsp.triggerCompletion()
        io.runPending()
        assertTrue(first.session.closed)
        assertTrue(first.session.shutdownCalled)
        assertFalse(state.lsp.completionPopup?.loading == true)
        assertTrue(state.lsp.statusForLanguage("rust") is LspServerStatus.Unavailable)
        state.updateSettings { it.copy(lspServers = emptyMap()) }
        io.runPending()
        assertEquals(3, launcher.spawns.size)
        val text = state.activeModel!!.text()
        state.save()
        state.activeModel!!.insert("another edit", true)
        io.runPending()
        assertEquals(text, launcher.spawns.last().session.savedText)
        state.closeLspNow()
    }

    /** Types [text] at the end of the active file one character at a time, as the keyboard would. */
    private fun typeAtEnd(state: WorkbenchState, text: String) {
        val tab = state.activeTab!!
        val model = tab.model!!
        for (ch in text) {
            model.selection = Sel.caret(model.length)
            model.insert(ch.toString(), true)
            state.onEditorChanged(tab, contentChanged = true)
        }
    }

    private fun labels(state: WorkbenchState) = state.lsp.completionPopup!!.filteredItems.map { it.label }

    @Test
    fun snippetsJoinTheServersCompletionsInOnePopup() {
        val io = ManualDispatcher()
        val launcher = FakeLspLauncher { _, _ ->
            FakeLspSession().apply {
                nextCompletions = listOf(
                    LspCompletion("println!", "macro", "println!(\"\")"),
                    LspCompletion("print!", "macro", "print!()"),
                )
            }
        }
        val state = rustStateWithServer(launcher, io)
        val model = state.activeModel!!
        typeAtEnd(state, "pr")
        // Typing alone offers the snippet, without asking the server.
        assertEquals(listOf("println"), labels(state))
        assertTrue(launcher.spawns.single().session.events.none { it.startsWith("completion:") })

        state.lsp.triggerCompletion()
        assertTrue("the server's answer is held until the test releases it", state.lsp.completionPopup!!.loading)
        assertEquals("the snippet is on screen meanwhile", listOf("println"), labels(state))
        io.runPending()
        assertFalse(state.lsp.completionPopup!!.loading)
        val rows = state.lsp.completionPopup!!.filteredItems
        assertEquals(listOf("println!", "print!", "println"), rows.map { it.label })
        assertNull(rows[0].snippet)
        assertEquals("Snippet: println!", rows[2].detail)
        assertEquals("macro", rows[0].detail)

        // The server's item inserts its text; the snippet expands.
        assertTrue(state.lsp.acceptCompletion(rows[2]))
        assertEquals("fn main() {}\nprintln!(\"\");", model.text())
        assertNull(state.lsp.completionPopup)
        state.closeLspNow()
    }

    private fun serverWithTwoPrintRows() = FakeLspLauncher { _, _ ->
        FakeLspSession().apply {
            nextCompletions = listOf(
                LspCompletion("println!", "macro", "println!(\"\")"),
                LspCompletion("print!", "macro", "print!()"),
            )
        }
    }

    private fun storeOver(files: MutableMap<String, String>, state: WorkbenchState): SnippetStore {
        val store = SnippetStore(builtIn = { null }, user = { files[it] }, writeUser = { l, t -> files[l] = t })
        state.snippetLoader = store::forLanguage
        state.snippetInstaller = store::install
        return store
    }

    @Test
    fun anImportThatFinishesWhileThePopupIsOpenTakesOnlyTheOldSnippetRowsOut() {
        val io = ManualDispatcher()
        val launcher = serverWithTwoPrintRows()
        val state = rustStateWithServer(launcher, io)
        val files = hashMapOf("rust" to """{ "println": { "prefix": "println", "body": "old" } }""")
        storeOver(files, state)
        typeAtEnd(state, "pr")
        state.lsp.triggerCompletion()
        io.runPending()
        assertEquals(listOf("println!", "print!", "println"), labels(state))

        state.importSnippets("rust.json", """{ "other": { "prefix": "other", "body": "new" } }""")
        assertEquals("the import runs on io, so it hasn't finished", listOf("println!", "print!", "println"), labels(state))
        io.runPending()
        assertEquals("Imported 1 snippet for Rust", state.message)
        assertEquals("the server's rows stay, the old snippet's row is gone", listOf("println!", "print!"), labels(state))
        assertFalse(state.lsp.completionPopup!!.loading)
        state.closeLspNow()
    }

    @Test
    fun theNotificationAfterTheServerAnswerKeepsTheRowsOfTheNewList() {
        // The import wrote the new list, the server's answer (built from it) was handled, and only then
        // the import's own notification arrives: it must not clear the rows it was about.
        val io = ManualDispatcher()
        val launcher = serverWithTwoPrintRows()
        val state = rustStateWithServer(launcher, io)
        val files = hashMapOf("rust" to """{ "println": { "prefix": "println", "body": "old" } }""")
        val store = storeOver(files, state)
        typeAtEnd(state, "pr")
        state.lsp.triggerCompletion()
        assertEquals("the old row meanwhile", listOf("println"), labels(state))

        store.install("rust", """{ "printn": { "prefix": "printn", "body": "new" } }""")
        io.runPending() // the server answers, and the popup is built from the new list
        assertEquals(listOf("println!", "print!", "printn"), labels(state))

        state.lsp.onSnippetsReplaced("rust") // the late notification
        assertEquals("server rows and the new snippet stay", listOf("println!", "print!", "printn"), labels(state))
        assertTrue(state.lsp.completionPopup!!.filteredItems.last().snippet != null)
        assertTrue("and the new row still expands", state.lsp.acceptCompletion(state.lsp.completionPopup!!.filteredItems.last()))
        assertEquals("fn main() {}\nnew", state.activeModel!!.text())
        state.closeLspNow()
    }

    @Test
    fun theNotificationBeforeTheServerAnswerTakesTheOldRowsOutAndTheAnswerBringsTheNewOnes() {
        // The notification arrives while the old rows are on screen and the answer hasn't: they go, the
        // server's items and the new snippet come with the answer.
        val io = ManualDispatcher()
        val launcher = serverWithTwoPrintRows()
        val state = rustStateWithServer(launcher, io)
        val files = hashMapOf("rust" to """{ "println": { "prefix": "println", "body": "old" } }""")
        val store = storeOver(files, state)
        typeAtEnd(state, "pr")
        state.lsp.triggerCompletion()
        io.runPending()
        assertEquals(listOf("println!", "print!", "println"), labels(state))

        store.install("rust", """{ "printn": { "prefix": "printn", "body": "new" } }""")
        state.lsp.onSnippetsReplaced("rust")
        assertEquals("the old row is gone, the server's stay", listOf("println!", "print!"), labels(state))

        state.lsp.triggerCompletion() // a second request, answered with the current list
        io.runPending()
        assertEquals(listOf("println!", "print!", "printn"), labels(state))
        state.lsp.onSnippetsReplaced("rust") // a repeated notification changes nothing
        assertEquals(listOf("println!", "print!", "printn"), labels(state))
        state.closeLspNow()
    }

    @Test
    fun aServerAnswerThatArrivesAfterAnImportCarriesTheNewSnippetsNotTheOldOnes() {
        val io = ManualDispatcher()
        val launcher = serverWithTwoPrintRows()
        val state = rustStateWithServer(launcher, io)
        val files = hashMapOf("rust" to """{ "println": { "prefix": "println", "body": "old" } }""")
        val store = storeOver(files, state)
        typeAtEnd(state, "pr")
        state.lsp.triggerCompletion()
        assertTrue(state.lsp.completionPopup!!.loading)
        assertEquals(listOf("println"), labels(state))

        // The import finishes (and the UI hears of it) before the server has answered.
        store.install("rust", """{ "printn": { "prefix": "printn", "body": "new" } }""")
        state.lsp.onSnippetsReplaced("rust")
        assertTrue("still waiting for the server", state.lsp.completionPopup!!.loading)
        assertTrue("the old row is gone meanwhile", labels(state).isEmpty())

        io.runPending()
        assertFalse(state.lsp.completionPopup!!.loading)
        assertEquals(listOf("println!", "print!", "printn"), labels(state))
        state.closeLspNow()
    }

    @Test
    fun aServerErrorStillLeavesTheSnippetsInThePopup() {
        val io = ManualDispatcher()
        val launcher = FakeLspLauncher { _, _ ->
            FakeLspSession().apply { completionError = IllegalStateException("server crashed") }
        }
        val state = rustStateWithServer(launcher, io)
        typeAtEnd(state, "pr")
        state.lsp.triggerCompletion()
        io.runPending()
        assertTrue(launcher.spawns.single().session.events.any { it.startsWith("completion:") })
        assertFalse(state.lsp.completionPopup!!.loading)
        assertEquals(listOf("println"), labels(state))

        // With nothing matching what was typed, the failed request leaves no popup.
        state.lsp.dismissCompletion()
        typeAtEnd(state, "z")
        state.lsp.triggerCompletion()
        assertNotNull("while the request is out", state.lsp.completionPopup)
        io.runPending()
        assertNull(state.lsp.completionPopup)
        state.closeLspNow()
    }

    @Test
    fun serverRowsKeepTheirOrderWhateverSnippetsJoin() {
        val items = listOf(LspCompletion("profile", "fn", "profile_a()"), LspCompletion("pro", "fn", "pro_b()"))
        val serverOnly = CompletionPopupState("p", 0, 3, "pro", items)
        assertEquals(listOf("profile", "pro"), serverOnly.filteredItems.map { it.label })

        // A snippet typed exactly goes first; the server's rows stay as they were among themselves.
        val snippets = Snippets.parse("""{ "s": { "prefix": "pro", "body": "x" } }""")
        val mixed = serverOnly.copy(snippets = snippets, linePrefix = "pro")
        assertEquals(
            listOf("pro" to true, "profile" to false, "pro" to false),
            mixed.filteredItems.map { it.label to (it.snippet != null) },
        )
    }

    @Test
    fun withoutSnippetsEnterAcceptsTheServersFirstRow() {
        val io = ManualDispatcher()
        val launcher = FakeLspLauncher { _, _ ->
            FakeLspSession().apply {
                nextCompletions = listOf(LspCompletion("profile", "fn", "profile_a()"), LspCompletion("pro", "fn", "pro_b()"))
            }
        }
        val state = rustStateWithServer(launcher, io)
        val model = state.activeModel!!
        typeAtEnd(state, "pro")
        state.lsp.triggerCompletion()
        io.runPending()
        assertFalse(state.lsp.completionPopup!!.loading)
        assertEquals(listOf("profile", "pro"), labels(state))
        assertTrue(state.onEditorKeyDown(KeyEvent.KEYCODE_ENTER, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
        assertEquals("fn main() {}\nprofile_a()", model.text())
        state.closeLspNow()
    }

    @Test
    fun aCaretMoveKeepsTheServersRowsWhenNoSnippetRowIsShown() {
        val io = ManualDispatcher()
        val launcher = FakeLspLauncher { _, _ ->
            FakeLspSession().apply { nextCompletions = listOf(LspCompletion("query", "fn", "query()")) }
        }
        // The language has snippets, but none starts with "qu": the popup holds only the server's row.
        val state = rustStateWithServer(launcher, io)
        val tab = state.activeTab!!
        val model = tab.model!!
        typeAtEnd(state, "qu")
        state.lsp.triggerCompletion()
        io.runPending()
        assertFalse(state.lsp.completionPopup!!.loading)
        assertEquals(listOf("query"), labels(state))

        model.selection = Sel.caret(model.length - 1) // Left: still inside the word
        state.onEditorChanged(tab, contentChanged = false)
        assertEquals(listOf("query"), labels(state))
        assertTrue(state.lsp.acceptCompletion())
        assertEquals("a server row replaces the word up to the caret", "fn main() {}\nquery()u", model.text())
        state.closeLspNow()
    }

    @Test
    fun aCaretMoveDropsOnlyTheStaleSnippetRowsFromAMixedPopup() {
        val io = ManualDispatcher()
        val launcher = FakeLspLauncher { _, _ ->
            FakeLspSession().apply {
                nextCompletions = listOf(
                    LspCompletion("println!", "macro", "println!(\"\")"),
                    LspCompletion("print!", "macro", "print!()"),
                )
            }
        }
        val state = rustStateWithServer(launcher, io)
        val tab = state.activeTab!!
        val model = tab.model!!
        typeAtEnd(state, "pr")
        state.lsp.triggerCompletion()
        io.runPending()
        assertFalse(state.lsp.completionPopup!!.loading)
        assertEquals(listOf("println!", "print!", "println"), labels(state))

        model.selection = Sel.caret(model.length - 1)
        state.onEditorChanged(tab, contentChanged = false)
        val rows = state.lsp.completionPopup!!.filteredItems
        assertEquals("the server's rows stay", listOf("println!", "print!"), rows.map { it.label })
        assertTrue("the snippet row, which replaced text up to the old caret, is gone", rows.all { it.snippet == null })
        state.closeLspNow()
    }

    @Test
    fun aPopupOfSnippetsAloneStillClosesWhenTheCaretMoves() {
        val io = ManualDispatcher()
        val state = rustStateWithServer(FakeLspLauncher { _, _ -> FakeLspSession() }, io)
        val tab = state.activeTab!!
        val model = tab.model!!
        typeAtEnd(state, "pr")
        assertNotNull(state.lsp.completionPopup)
        model.selection = Sel.caret(model.length - 1)
        state.onEditorChanged(tab, contentChanged = false)
        assertNull(state.lsp.completionPopup)
        state.closeLspNow()
    }

    @Test
    fun tabAcceptsTheServersRowOutsideASnippet() {
        val io = ManualDispatcher()
        val launcher = FakeLspLauncher { _, _ ->
            FakeLspSession().apply {
                nextCompletions = listOf(LspCompletion("profile", "fn", "profile_a()"))
            }
        }
        val state = rustStateWithServer(launcher, io)
        val model = state.activeModel!!
        typeAtEnd(state, "pro")
        state.lsp.triggerCompletion()
        io.runPending()
        assertFalse(state.lsp.completionPopup!!.loading)
        assertTrue(state.onEditorKeyDown(KeyEvent.KEYCODE_TAB, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB)))
        assertEquals("fn main() {}\nprofile_a()", model.text())
        state.closeLspNow()
    }

    @Test
    fun tabWalksTheSnippetWhenAServerRowArrivesWhileTypingInAStop() {
        val io = ManualDispatcher()
        val launcher = FakeLspLauncher { _, _ ->
            FakeLspSession().apply { nextCompletions = listOf(LspCompletion("len", "fn", "len()")) }
        }
        val state = rustStateWithServer(launcher, io)
        val view = viewFor(state)
        val model = state.activeModel!!
        model.selection = Sel.caret(model.length)
        state.insertSnippet(twoStops)
        assertEquals("value", view.selectedText())
        view.insertText("thing.") // "." is the server's trigger character
        // The server answers after the keystroke: its row is on screen when Tab is pressed.
        assertTrue("the answer is still held", state.lsp.completionPopup!!.loading)
        io.runPending()
        assertTrue(state.lsp.completionPopup!!.let { !it.loading && it.items.isNotEmpty() })
        assertTrue(view.snippetActive)

        assertTrue(view.tab())
        assertEquals("Tab went to the next stop", "next", view.selectedText())
        assertNull("the stale row is gone", state.lsp.completionPopup)
        assertEquals("fn main() {}\nthing. next", model.text())
        state.closeLspNow()
    }

    @Test
    fun shiftTabGoesBackAndTabForwardWithTheServersPopupOpen() {
        val io = ManualDispatcher()
        val launcher = FakeLspLauncher { _, _ ->
            FakeLspSession().apply { nextCompletions = listOf(LspCompletion("len", "fn", "len()")) }
        }
        val state = rustStateWithServer(launcher, io)
        val view = viewFor(state)
        val model = state.activeModel!!
        model.selection = Sel.caret(model.length)
        state.insertSnippet(twoStops)
        assertEquals("value", view.selectedText())
        assertTrue(view.tab())
        assertEquals("next", view.selectedText())

        // On the second stop with the server's row on screen: Shift+Tab goes back to the first.
        view.insertText("x.")
        io.runPending()
        assertTrue(state.lsp.completionPopup!!.items.isNotEmpty())
        assertTrue(view.shiftTab())
        assertEquals("value", view.selectedText())
        assertNull("the stale row is gone", state.lsp.completionPopup)
        assertTrue(view.snippetActive)
        assertEquals("fn main() {}\nvalue x.", model.text())

        // On the first stop with the row on screen: Tab goes forward to the second.
        view.insertText("a.")
        io.runPending()
        assertTrue(state.lsp.completionPopup!!.items.isNotEmpty())
        assertTrue(view.tab())
        assertEquals("x.", view.selectedText())
        assertNull(state.lsp.completionPopup)
        assertEquals("fn main() {}\na. x.", model.text())
        state.closeLspNow()
    }

    // ----- a late answer from the server ---------------------------------------------------------

    private val choiceAfterAStop = Snippets.parse(
        """{ "c": { "prefix": "cc", "body": "${'$'}{1:q}${'$'}{2|,x|}${'$'}0" } }""",
    ).single()

    @Test
    fun aLateServerAnswerDoesNotReplaceTheOptionsOfAChoiceStop() {
        val io = ManualDispatcher()
        val launcher = FakeLspLauncher { _, _ ->
            FakeLspSession().apply { nextCompletions = listOf(LspCompletion("query", "fn", "query()")) }
        }
        val state = rustStateWithServer(launcher, io)
        val view = viewFor(state)
        val model = state.activeModel!!
        model.selection = Sel.caret(model.length)
        state.insertSnippet(choiceAfterAStop)
        assertEquals("q", view.selectedText())
        view.moveCursor(dev.ferride.editor.EditorActions.Direction.Right, false) // the caret after `q`
        assertTrue(view.snippetActive)

        // No snippet starts with "q": the popup holds nothing but the request, which the test holds.
        state.lsp.triggerCompletion()
        assertTrue(state.lsp.completionPopup!!.loading)
        assertTrue(state.lsp.completionPopup!!.filteredItems.isEmpty())

        assertTrue(view.tab()) // on to the choice stop: its options open
        val choice = state.lsp.completionPopup!!
        assertTrue(choice.isChoice)
        assertEquals(2, choice.filteredItems.size)

        io.runPending() // the held answer for "q" arrives
        val after = state.lsp.completionPopup
        assertNotNull("the options are still there", after)
        assertTrue("and are still the choice's, not the server's rows", after!!.isChoice)
        assertTrue(after.filteredItems.none { it.label == "query" })
        assertEquals(2, after.filteredItems.size)

        // The option is still actionable: picking the second one writes it into the stop.
        assertTrue(state.lsp.acceptCompletion(after.filteredItems[1]))
        assertEquals("fn main() {}\nqx", model.text())
        assertNull(state.lsp.completionPopup)
        state.closeLspNow()
    }

    private val fenced = Snippets.parse(
        """{ "fenced": { "prefix": "fenced codeblock", "body": "```${'$'}0```", "description": "Fenced code block" } }""",
    )

    private fun rustStateWithFencedSnippet(io: ManualDispatcher, launcher: FakeLspLauncher): WorkbenchState {
        val state = rustStateWithServer(launcher, io)
        state.snippetLoader = { if (it == "rust") fenced else emptyList() }
        return state
    }

    @Test
    fun aLateServerAnswerLeavesAValidMultiwordSnippetPopupOpen() {
        val io = ManualDispatcher()
        val launcher = FakeLspLauncher { _, _ ->
            FakeLspSession().apply { nextCompletions = listOf(LspCompletion("fenced_item", "fn", "fenced_item()")) }
        }
        val state = rustStateWithFencedSnippet(io, launcher)
        typeAtEnd(state, "fenced")
        assertEquals(listOf("fenced codeblock"), labels(state))
        state.lsp.triggerCompletion() // the server is asked about "fenced"; its answer is not released yet
        assertTrue(state.lsp.completionPopup!!.loading)

        typeAtEnd(state, " codeblock")
        assertEquals("the snippet whose prefix holds the space stays", listOf("fenced codeblock"), labels(state))

        io.runPending() // the answer for "fenced" arrives late
        val popup = state.lsp.completionPopup
        assertNotNull("a late answer must not dismiss a valid snippet popup", popup)
        assertEquals(listOf("fenced codeblock"), labels(state))
        assertFalse(popup!!.loading)
        assertTrue("the server's rows were for the old word", popup.items.isEmpty())
        // Enter still expands it over what was typed.
        assertTrue(state.onEditorKeyDown(KeyEvent.KEYCODE_ENTER, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
        assertEquals("fn main() {}\n``````", state.activeModel!!.text())
        state.closeLspNow()
    }

    @Test
    fun aLateServerAnswerForAnEditorNotToldOfTheTypingStillKeepsTheSnippetRow() {
        val io = ManualDispatcher()
        val launcher = FakeLspLauncher { _, _ ->
            FakeLspSession().apply { nextCompletions = listOf(LspCompletion("fenced_item", "fn", "fenced_item()")) }
        }
        val state = rustStateWithFencedSnippet(io, launcher)
        typeAtEnd(state, "fenced")
        state.lsp.triggerCompletion()
        // The text moves on without a change notification (the answer is the first to see it).
        val model = state.activeModel!!
        model.selection = Sel.caret(model.length)
        model.insert(" codeblock", true)
        io.runPending()
        val popup = state.lsp.completionPopup
        assertNotNull(popup)
        assertEquals(listOf("fenced codeblock"), labels(state))
        assertTrue(popup!!.items.isEmpty())
        state.closeLspNow()
    }

    @Test
    fun aLateServerAnswerForAWordThatNoSnippetSpansStillDismissesThePopup() {
        val io = ManualDispatcher()
        val launcher = FakeLspLauncher { _, _ ->
            FakeLspSession().apply { nextCompletions = listOf(LspCompletion("println!", "macro", "println!()")) }
        }
        val state = rustStateWithServer(launcher, io)
        typeAtEnd(state, "pr")
        state.lsp.triggerCompletion()
        typeAtEnd(state, " x") // past the boundary, and no snippet prefix has a space
        assertNull(state.lsp.completionPopup)
        io.runPending()
        assertNull("the stale answer opens nothing", state.lsp.completionPopup)
        state.closeLspNow()
    }

    @Test
    fun quickFixPreviewsTheFullLineAndUndoReturnsToThePreviousText() {
        val io = ManualDispatcher()
        val launcher = FakeLspLauncher { _, _ -> FakeLspSession() }
        val state = rustStateWithServer(launcher, io)
        val view = viewFor(state)
        val tab = state.activeTab!!
        val model = state.activeModel!!
        val start = model.text()
        val diagnostic = Diagnostic(0, 3, 0, 7, 1, "Missing visibility", lspContext = "ctx")
        launcher.spawns.single().callbacks.onDiagnostics(tab.path, model.version.toInt(), listOf(diagnostic))
        val problem = state.diagnostics.getValue(tab.path).single()
        val session = launcher.spawns.single().session
        session.nextFixes = listOf(
            LspQuickFix("Public", LspTextEdit(0, 0, 0, 0, "pub ")),
            LspQuickFix("Outside", LspTextEdit(0, 99, 0, 100, "x")),
            LspQuickFix("Backwards", LspTextEdit(0, 7, 0, 3, "x")),
            LspQuickFix("Invisible", LspTextEdit(0, 7, 0, 7, "\u202e")),
        )
        var proposals = emptyList<FixPreview>()
        val dismiss = state.lsp.requestQuickFixes(tab, problem) { proposals = it }
        io.runPending()
        assertEquals("fix:${tab.path}:${model.version}:ctx", session.events.last())
        val preview = proposals.single()
        assertEquals("fn main() {}", preview.before)
        assertEquals("pub fn main() {}", preview.after)
        assertEquals(start, model.text())
        assertTrue(state.applyFix(preview, problem))
        dismiss!!.invoke()
        assertEquals("pub $start", model.text())
        assertFalse(state.applyFix(preview, problem))
        view.undo()
        assertEquals(start, model.text())
        state.closeLspNow()
    }

    @Test
    fun unversionedQuickFixExpiresWhenTheUserEditsBeforeOpeningTheSheet() {
        val io = ManualDispatcher()
        val launcher = FakeLspLauncher { _, _ -> FakeLspSession() }
        val state = rustStateWithServer(launcher, io)
        val tab = state.activeTab!!
        val diagnostic = Diagnostic(0, 0, 0, 2, 1, "Example", lspContext = "ctx")
        launcher.spawns.single().callbacks.onDiagnostics(tab.path, null, listOf(diagnostic))
        val problem = state.diagnostics.getValue(tab.path).single()
        val model = requireNotNull(tab.model)
        assertTrue(problem.isCurrentFor(model))
        typeAtEnd(state, " ")
        assertFalse(problem.isCurrentFor(model))
        assertNull(state.lsp.requestQuickFixes(tab, problem) { error("stale suggestion") })
        state.closeLspNow()
    }

    @Test
    fun dismissingQuickFixCancelsTheRequestAndStaleDiagnosticsAreIgnored() {
        val io = ManualDispatcher()
        val launcher = FakeLspLauncher { _, _ -> FakeLspSession() }
        val state = rustStateWithServer(launcher, io)
        val tab = state.activeTab!!
        val version = state.activeModel!!.version.toInt()
        val diagnostic = Diagnostic(0, 0, 0, 2, 1, "Example", lspContext = "ctx")
        launcher.spawns.single().callbacks.onDiagnostics(tab.path, version, listOf(diagnostic))
        val problem = state.diagnostics.getValue(tab.path).single()
        var deliveries = 0
        val dismiss = state.lsp.requestQuickFixes(tab, problem) { deliveries++ }
        val cancel = launcher.cancellations.last()
        dismiss!!.invoke()
        io.runPending()
        assertTrue(cancel.cancelled)
        assertEquals(0, deliveries)
        val old = problem.copy(documentVersion = version - 1)
        state.diagnostics[tab.path] = listOf(old)
        assertNull(state.lsp.requestQuickFixes(tab, old) { deliveries++ })
        val foreign = problem.copy(serverGeneration = -1)
        state.diagnostics[tab.path] = listOf(foreign)
        assertNull(state.lsp.requestQuickFixes(tab, foreign) { deliveries++ })
        state.closeLspNow()
    }

    // ----- Format Document while a snippet is being walked ---------------------------------------

    private val mirrored = Snippets.parse(
        """{ "m": { "prefix": "m", "body": "${'$'}1 | X | ${'$'}{1:aa}${'$'}0" } }""",
    ).single()

    @Test
    fun formatDocumentWithAnActiveMirroredStopLandsEveryEditOnItsOriginalTarget() {
        val io = ManualDispatcher()
        val launcher = FakeLspLauncher { _, _ -> FakeLspSession() }
        val state = rustStateWithServer(launcher, io)
        val view = viewFor(state)
        val model = state.activeModel!!
        model.selection = Sel.caret(model.length)
        state.insertSnippet(mirrored)
        assertEquals("fn main() {}\naa | X | aa", model.text())
        assertTrue(view.snippetActive)
        assertEquals("Tab selects the placeholder, the second copy", Sel(22, 24), model.selection)

        // UTF-16 columns of line 1, in the document as it is when the formatter answers.
        launcher.spawns.single().session.nextFormatting = listOf(
            LspTextEdit(1, 9, 1, 11, "long"),
            LspTextEdit(1, 5, 1, 6, "Y"),
        )
        state.lsp.formatDocument()
        io.runPending()
        assertEquals("each edit lands on the text it was computed for", "fn main() {}\naa | Y | long", model.text())
        assertFalse("the snippet's walk ended with the batch", view.snippetActive)
        view.undo()
        assertEquals("fn main() {}\naa | X | aa", model.text())
        assertEquals(Sel(22, 24), model.selection)
        view.redo()
        assertEquals("fn main() {}\naa | Y | long", model.text())
        state.closeLspNow()
    }

    @Test
    fun formatDocumentWithoutASnippetStillAppliesItsEditsInOrder() {
        val io = ManualDispatcher()
        val launcher = FakeLspLauncher { _, _ -> FakeLspSession() }
        val state = rustStateWithServer(launcher, io)
        val view = viewFor(state)
        val model = state.activeModel!!
        model.selection = Sel.caret(model.length)
        view.insertText("aa | X | aa")
        launcher.spawns.single().session.nextFormatting = listOf(
            LspTextEdit(1, 9, 1, 11, "long"),
            LspTextEdit(1, 5, 1, 6, "Y"),
        )
        state.lsp.formatDocument()
        io.runPending()
        assertEquals("fn main() {}\naa | Y | long", model.text())
        view.undo()
        assertEquals("fn main() {}\naa | X | aa", model.text())
        view.redo()
        assertEquals("fn main() {}\naa | Y | long", model.text())
        state.closeLspNow()
    }

    @Test
    fun malformedFormattingLeavesTheDocumentSnippetAndUndoHistoryIntact() {
        val io = ManualDispatcher()
        val launcher = FakeLspLauncher { _, _ -> FakeLspSession() }
        val state = rustStateWithServer(launcher, io)
        val view = viewFor(state)
        val model = state.activeModel!!
        model.selection = Sel.caret(model.length)
        state.insertSnippet(mirrored)
        val version = model.version
        val first = LspTextEdit(1, 0, 1, 2, "aa")
        val replace = LspTextEdit(1, 5, 1, 6, "Y")
        for (invalid in listOf(
            LspTextEdit(1, 1, 1, 3, "overlap with no-op"),
            LspTextEdit(1, 5, 1, 5, "insert after replacement"),
            LspTextEdit(1, 6, 1, 5, "reversed"),
            LspTextEdit(0, -1, 0, 0, "negative"),
            LspTextEdit(1, 7, 40, 0, "outside"),
        )) {
            launcher.spawns.single().session.nextFormatting = listOf(first, replace, invalid)
            state.lsp.formatDocument()
            io.runPending()
            assertEquals("The language server returned invalid formatting edits", state.message)
            assertEquals(version, model.version)
            assertEquals("fn main() {}\naa | X | aa", model.text())
            assertTrue(view.snippetActive)
        }
        view.undo()
        assertEquals("fn main() {}\n", model.text())
        state.closeLspNow()
    }

    @Test
    fun formattingHonoursUtf16AndInsertionOrderAndClampsColumnsToLineEnd() {
        val io = ManualDispatcher()
        val launcher = FakeLspLauncher { _, _ -> FakeLspSession() }
        val state = rustStateWithServer(launcher, io)
        val view = viewFor(state)
        val model = state.activeModel!!
        model.selection = Sel.caret(model.length)
        view.insertText("😀abcd")
        val session = launcher.spawns.single().session
        session.nextFormatting = listOf(LspTextEdit(1, 1, 1, 2, "split surrogate"))
        state.lsp.formatDocument()
        io.runPending()
        assertEquals("fn main() {}\n😀abcd", model.text())
        session.nextFormatting = listOf(
            LspTextEdit(1, 4, 1, Int.MAX_VALUE, "!"),
            LspTextEdit(1, 2, 1, 2, "a"),
            LspTextEdit(1, 2, 1, 2, "b"),
            LspTextEdit(1, 2, 1, 4, "X"),
        )
        state.lsp.formatDocument()
        io.runPending()
        assertEquals("fn main() {}\n😀abX!", model.text())
        view.undo()
        assertEquals("fn main() {}\n😀abcd", model.text())
        state.closeLspNow()
    }

    private val twoStops = Snippets.parse(
        """{ "two": { "prefix": "two", "body": "${'$'}{1:value} ${'$'}{2:next}${'$'}0" } }""",
    ).single()

    private fun viewFor(state: WorkbenchState): CodeEditorView {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val tab = state.activeTab!!
        val view = CodeEditorView(activity).apply { magnifierEnabled = false }
        view.setModel(state.activeModel!!)
        view.onChange = { changed -> state.onEditorChanged(tab, changed) }
        view.onSnippetStop = { start, end, choices -> state.onSnippetStop(tab, start, end, choices) }
        view.onInterceptKeyDown = { code, event -> state.onEditorKeyDown(code, event) }
        activity.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()
        state.editor = view
        return view
    }

    private fun CodeEditorView.tab() = onKeyDown(KeyEvent.KEYCODE_TAB, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB))

    private fun CodeEditorView.shiftTab() = onKeyDown(
        KeyEvent.KEYCODE_TAB,
        KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TAB, 0, KeyEvent.META_SHIFT_ON),
    )

    private fun CodeEditorView.selectedText(): String = model!!.let { it.textRange(it.selection.start, it.selection.end) }

    private fun waitUntil(timeoutMs: Long = 5000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate()) {
            if (System.currentTimeMillis() >= deadline) {
                throw AssertionError("Condition not met within ${timeoutMs}ms")
            }
            Thread.sleep(10)
        }
    }
}
