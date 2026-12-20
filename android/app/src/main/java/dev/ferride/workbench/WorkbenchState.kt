package dev.ferride.workbench

import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.setValue
import dev.ferride.core.DocumentSymbol
import dev.ferride.core.EnvEntry
import dev.ferride.core.FerruxStatus
import dev.ferride.core.FileHit
import dev.ferride.core.FileNode
import dev.ferride.core.MdBlock
import dev.ferride.core.SearchReport
import dev.ferride.core.SymbolHit
import dev.ferride.core.TerminalSession
import dev.ferride.core.WorkspaceKind
import dev.ferrux.terminal.TerminalNative
import dev.ferride.core.markdownBlocks
import dev.ferride.editor.CodeEditorView
import dev.ferride.editor.Cursors
import dev.ferride.editor.cursors
import dev.ferride.editor.EditorActions
import dev.ferride.editor.EditorModel
import dev.ferride.editor.Sel
import dev.ferride.editor.Snippet
import dev.ferride.editor.Snippets
import dev.ferride.editor.TopAnchor
import dev.ferride.editor.readableMessage
import dev.ferride.editor.snippetOffsets
import dev.ferride.scm.CredentialStore
import dev.ferride.scm.InMemoryCredentialStore
import dev.ferride.scm.NoScmProvider
import dev.ferride.scm.ScmProvider
import dev.ferride.scm.ScmState
import dev.ferride.theme.BuiltInThemes
import dev.ferride.theme.FerraStackDawn
import dev.ferride.theme.FerraStackEmber
import dev.ferride.theme.WorkbenchColors
import java.io.Closeable
import java.util.Calendar
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Activity Bar views (the gear opens the Settings editor instead). */
enum class SideView(val title: String) {
    Explorer("Explorer"),
    Search("Search"),
    SourceControl("Source Control"),
    Languages("Languages"),
}

enum class PanelTab(val title: String) { Problems("Problems"), Output("Output"), Terminal("Terminal") }

enum class TabKind { File, Settings, SettingsJson, Welcome, MarkdownPreview }

/**
 * An editor group (VS Code): its own tabs and active tab, shown side by side
 * after Split Editor on wide screens. Tabs in different groups may share one
 * [EditorModel] (the same file split), each view keeping its own selection.
 */
class EditorGroup {
    val tabs = mutableStateListOf<EditorTab>()
    var activeIndex by mutableIntStateOf(-1)
    val activeTab: EditorTab? get() = tabs.getOrNull(activeIndex)
    /** Whether the active tab is shown in an editor view (not a preview, Settings, Welcome or nothing). */
    val showsEditor: Boolean get() = activeTab?.model?.isClosed == false
    /** The editor view showing this group's active tab (set by the UI). */
    var editor: EditorActions? = null
    /**
     * Where this group's editor was scrolled, as a source position (top line), by model: an editor
     * view that is rebuilt (a preview tab took its place, the window rotated) resumes on the same line.
     * Each group keeps its own, so a file split in two remembers two positions.
     */
    internal val scrollAnchors = HashMap<EditorModel, TopAnchor>()
    /** The width of this group's editor in dp, as measured by the UI (0 until it is). */
    var paneWidthDp by mutableFloatStateOf(0f)
}

/** A folder on the Welcome page's Recent list (newest first). */
data class RecentFolder(val kind: WorkspaceKind, val root: String, val name: String) {
    /** The path line under the name: a file path, or where a picked folder lives. */
    val location: String
        get() = when (kind) {
            WorkspaceKind.SAF -> "System file picker"
            WorkspaceKind.FERRUX -> "Ferrux"
            WorkspaceKind.LOCAL -> root.substringBeforeLast('/')
        }
}

/**
 * An open editor tab. [preview] tabs (italic) are replaced by the next file
 * opened. Settings tabs have no [model].
 */
class EditorTab(val path: String, val model: EditorModel?, val kind: TabKind = TabKind.File) {
    val name: String = when (kind) {
        TabKind.Settings -> "Settings"
        TabKind.Welcome -> "Welcome"
        TabKind.MarkdownPreview -> "Preview " + path.substringAfterLast('/')
        else -> path.substringAfterLast('/')
    }
    var preview by mutableStateOf(kind == TabKind.File)
    var dirty by mutableStateOf(false)
    /** VS Code's `files.encoding` id the file was read in and is saved in. */
    var encoding by mutableStateOf("utf8")
    var encodingLabel by mutableStateOf("UTF-8")
    /** Bumped on every edit/selection change so Compose re-reads model-derived state. */
    var revision by mutableIntStateOf(0)
    /** Bumped only when the text changes (not for caret moves): what the Markdown preview re-parses on. */
    var contentRevision by mutableIntStateOf(0)
    // A pending jump belongs to this tab, never the view still showing the preceding tab.
    internal var pendingProblem by mutableStateOf<Diagnostic?>(null)
    internal var pendingLine by mutableStateOf<Int?>(null)
    internal var pendingReturn by mutableStateOf<EditPosition?>(null)
}

internal class EditPosition(
    val tab: EditorTab,
    val version: Long,
    val cursors: Cursors,
    val anchor: TopAnchor?,
)

/**
 * The Explorer's inline name box (VS Code edits names in the tree itself):
 * a new file or folder inside [parent], or renaming [target].
 */
data class ExplorerEdit(val kind: Kind, val parent: String, val target: FileNode? = null) {
    enum class Kind { NewFile, NewFolder, Rename }

    val initial: String get() = target?.name ?: ""
}

enum class PaletteMode(val prefix: String, val placeholder: String) {
    Files("", "Search files by name or path:line:column"),
    Commands(">", "Search commands"),
    GotoLine(":", "Line or line:column"),
    Symbols("@", "Go to symbol in editor"),
    WorkspaceSymbols("#", "Go to symbol in workspace"),
    /** A command's own list ([WorkbenchState.quickPick]), e.g. Change Language Mode. */
    QuickPick("", ""),
}

/**
 * A command-specific quick pick (VS Code's `showQuickPick`): the palette
 * shows [items] filtered by the typed text, under [placeholder].
 */
class QuickPick(val placeholder: String, val items: () -> List<PaletteItem>)

/**
 * One row in the palette. [label] is shown with [category] dimmed in front
 * (`File: Save`); [matches] are char indices of [label] to bold. [section] is
 * a group header shown above the row ("recently used", "other commands").
 */
data class PaletteItem(
    val label: String,
    val category: String? = null,
    val detail: String? = null,
    /** Dimmed text right after the label (VS Code's quick pick `description`). */
    val description: String? = null,
    val keybinding: KeyChord? = null,
    val matches: List<Int> = emptyList(),
    val section: String? = null,
    /** LSP `SymbolKind` of a Go to Symbol row (drawn as its codicon). */
    val symbolKind: Int? = null,
    val run: () -> Unit,
)

/**
 * What opening folders needs from the platform: the system folder picker,
 * Ferride's private projects directory and opening a local folder. The
 * activity implements it; tests pass a fake.
 */
interface WorkspaceHost {
    /** `files/projects`: the default home of new, copied and cloned projects. */
    val projectsDir: String
    /** Shows the system folder picker; the result comes back through [WorkbenchState.openWorkspace]. */
    fun pickFolder()
    /** Opens a real directory (blocks; called on the IO dispatcher). */
    fun openLocal(path: String): WorkspaceBackend
    /** Opens Ferrux's `$HOME` directory when connected (blocks; called on the IO dispatcher). */
    fun openFerruxHome(): WorkspaceBackend? = null
    /** Absolute path of a selected directory below Ferrux Home. */
    fun openFerruxProject(path: String): WorkspaceBackend? = null
    /** Reopens a Recent entry (blocks; called on the IO dispatcher). Fails if its grant is gone. */
    fun openRecent(recent: RecentFolder): WorkspaceBackend = openLocal(recent.root)
    fun loadRecents(): List<RecentFolder> = emptyList()
    fun saveRecents(recents: List<RecentFolder>) {}
}

/** A live PTY session hosted in Ferrux and attached to `ferrux-jni-core`. */
interface TerminalSessionHandle : Closeable {
    val sessionId: Long
    fun resize(rows: Int, cols: Int)
    fun signal(signo: Int)
    fun screenText(): String? = null
    fun paste(text: String): Boolean = false
    fun kill()
    /** Blocks until the remote process exits; returns exit code (`0..255`) or `-signal`. */
    fun waitForExit(): Int
}

/** Spawns PTY terminal sessions (backed by Rust's [TerminalSession] in production, fake in tests). */
interface TerminalLauncher {
    fun spawn(argv: List<String>, env: Map<String, String>, cwd: String?, rows: Int, cols: Int): TerminalSessionHandle
}

object RustTerminalLauncher : TerminalLauncher {
    override fun spawn(argv: List<String>, env: Map<String, String>, cwd: String?, rows: Int, cols: Int): TerminalSessionHandle {
        val entries = env.map { (k, v) -> EnvEntry(k, v) }
        val session = TerminalSession.spawn(argv, entries, cwd, rows, cols)
        return object : TerminalSessionHandle {
            override val sessionId: Long get() = session.sessionId()
            override fun resize(rows: Int, cols: Int) = session.resize(rows, cols)
            override fun signal(signo: Int) = session.signal(signo)
            override fun screenText(): String? = TerminalNative.screenText(sessionId)
            override fun paste(text: String): Boolean {
                TerminalNative.paste(sessionId, text)
                return true
            }
            override fun kill() = session.kill()
            override fun waitForExit(): Int = session.wait()
            override fun close() {
                session.shutdown()
                session.close()
            }
        }
    }
}

/** Where `settings.json` lives (a file in the app; memory in tests). */
interface SettingsStore {
    fun read(): String?
    fun write(text: String)
}

class InMemorySettingsStore(private var text: String? = null) : SettingsStore {
    override fun read(): String? = text
    override fun write(text: String) {
        this.text = text
    }
}

/**
 * Workbench state and actions, VS Code style. UI-independent: the Compose
 * shell renders it, commands mutate it. All blocking work goes to [io].
 */
class WorkbenchState(
    backend: WorkspaceBackend,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val settingsStore: SettingsStore = InMemorySettingsStore(),
    extraThemes: List<WorkbenchColors> = emptyList(),
    var host: WorkspaceHost? = null,
    scmProvider: ScmProvider = NoScmProvider,
    credentialStore: CredentialStore = InMemoryCredentialStore(),
    var terminalLauncher: TerminalLauncher? = null,
    lspLauncher: LspLauncher? = null,
    extensionRoot: java.io.File? = null,
) {
    private val personalThemes = extraThemes
    internal val extensions = dev.ferride.extensions.ExtensionManager(this, scope, io, extensionRoot)
    val extraThemes: List<WorkbenchColors> get() = personalThemes + extensions.themes

    internal var creditsVisible by mutableStateOf(false)
    val commands = CommandRegistry()

    /** Language Server Protocol manager (diagnostics, completion, hover, formatting). */
    val lsp = LspManager(this, scope, io, lspLauncher)

    /** Source Control (git) for the workspace folder. */
    val scm = ScmState(this, scmProvider, scope, io, credentialStore)

    /** The open folder; replaced by [openWorkspace]. */
    var backend: WorkspaceBackend by mutableStateOf(backend)
        private set

    /** Recently opened folders, newest first (the Welcome page's Recent list). */
    val recentFolders = mutableStateListOf<RecentFolder>().also { list ->
        host?.let { h -> list += runCatching { h.loadRecents() }.getOrDefault(emptyList()) }
    }

    private fun rememberRecent(b: WorkspaceBackend) {
        if (b.kind == WorkspaceKind.FERRUX) return
        val entry = RecentFolder(b.kind, b.root, b.name)
        recentFolders.removeAll { it.root == entry.root }
        recentFolders.add(0, entry)
        while (recentFolders.size > MAX_RECENT_FOLDERS) recentFolders.removeAt(recentFolders.lastIndex)
        host?.saveRecents(recentFolders.toList())
    }

    fun removeRecent(recent: RecentFolder) {
        recentFolders.remove(recent)
        host?.saveRecents(recentFolders.toList())
    }

    /** Welcome › Recent: reopens a folder (drops it from the list if it can't be opened anymore). */
    fun openRecent(recent: RecentFolder) {
        val h = host ?: return
        if (recent.root == backend.root) {
            message = "${recent.name} is already open"
            return
        }
        scope.launch {
            val r = withContext(io) { runCatching { h.openRecent(recent) } }
            r.onSuccess { openWorkspace(it) }.onFailure {
                removeRecent(recent)
                message = "Couldn't open ${recent.name}: ${it.message}. It was removed from Recent."
            }
        }
    }

    private var previousFile: EditorTab? = null
    private var lastEdit by mutableStateOf<EditPosition?>(null)
    internal val navigation = SourceNavigation(this)

    // The same document can stay open in another group after the original tab closes.
    internal val lastEditedTab: EditorTab?
        get() {
            val position = lastEdit ?: return null
            val model = position.tab.model?.takeUnless { it.isClosed } ?: return null
            if (model.version != position.version) return null
            return allTabs.firstOrNull { it === position.tab } ?: allTabs.firstOrNull { it.model === model }
        }

    internal val resumeTab: EditorTab?
        get() = lastEditedTab ?: tabs.firstOrNull { it === previousFile } ?: tabs.lastOrNull { it.kind == TabKind.File }

    internal fun resumeEditing(tab: EditorTab) {
        val group = groups.firstOrNull { tab in it.tabs } ?: return
        val index = group.tabs.indexOf(tab)
        if (tab === lastEditedTab) {
            tab.pendingProblem = null
            tab.pendingLine = null
            tab.pendingReturn = lastEdit
        }
        if (!sideBarDocked) sideBarVisible = false
        selectTab(index, group)
    }

    /** Help: Welcome — the Get Started page as an editor tab. */
    fun openWelcome() {
        activeTab?.takeIf { it.kind == TabKind.File }?.let { previousFile = it }
        val i = tabs.indexOfFirst { it.kind == TabKind.Welcome }
        if (i >= 0) activeIndex = i else addTab(EditorTab(WELCOME_PATH, null, TabKind.Welcome).also { it.preview = false })
    }

    /** Called after [openWorkspace] switched folders (the app remembers the last one). */
    var onWorkspaceOpened: ((WorkspaceBackend) -> Unit)? = null

    /** Progress text while a folder is being copied into Ferride projects. */
    var copyProgress by mutableStateOf<String?>(null)
        private set

    /** Parse error of the user's settings.json, if any (then we never overwrite it). */
    var settingsError by mutableStateOf<String?>(null)
        private set

    var settings by mutableStateOf(loadSettings())
        private set

    private fun loadSettings(): Settings {
        val text = runCatching { settingsStore.read() }.getOrNull() ?: return Settings()
        return Settings.parseResult(text).fold(
            onSuccess = { settingsError = null; it },
            onFailure = { settingsError = it.message ?: "invalid JSON"; Settings() },
        )
    }

    /** True while the editor view has focus (keybinding context, like `editorTextFocus`). */
    var editorFocused by mutableStateOf(false)

    /** A dirty tab waiting for "Save / Don't Save / Cancel". */
    var closeRequest by mutableStateOf<EditorTab?>(null)

    /** Models of closed tabs, freed once the editor view has switched away from them. */
    private val retired = mutableListOf<EditorModel>()
    var systemDark by mutableStateOf(true)
    /** Set by the UI from the window width class (compact = phone portrait). */
    var compactWindow: Boolean
        get() = compactState
        set(value) {
            compactState = value
            if (value) mergeGroups()
        }
    private var compactState by mutableStateOf(false)

    var activeView by mutableStateOf(SideView.Explorer)
    var sideBarVisible by mutableStateOf(false)
    /** True when the Side Bar is docked next to the editor (expanded width) rather than a drawer. */
    var sideBarDocked by mutableStateOf(false)
    var panelVisible by mutableStateOf(false)
    var panelTab by mutableStateOf(PanelTab.Problems)

    /** Directory path → children, loaded lazily. */
    val tree = mutableStateMapOf<String, List<FileNode>>()
    val expanded = mutableStateListOf<String>()

    /** Editor groups, left to right (at most [MAX_GROUPS]); never empty. */
    val groups = mutableStateListOf(EditorGroup())
    var activeGroupIndex by mutableIntStateOf(0)
    val activeGroup: EditorGroup get() = groups[activeGroupIndex.coerceIn(0, groups.lastIndex)]

    /** Tabs of the active group (most actions work on the focused group, like VS Code). */
    val tabs: SnapshotStateList<EditorTab> get() = activeGroup.tabs
    var activeIndex: Int
        get() = activeGroup.activeIndex
        set(value) {
            activeGroup.activeIndex = value
            syncEditorKeyboard()
        }
    val activeTab: EditorTab? get() = tabs.getOrNull(activeIndex)

    /** Every open tab in every group. */
    val allTabs: List<EditorTab> get() = groups.flatMap { it.tabs }

    /** Split Editor needs room for two editors side by side (not on phones in portrait). */
    val canSplit: Boolean get() = !compactWindow && groups.size < MAX_GROUPS
    val activeModel: EditorModel? get() = activeTab?.model

    var paletteOpen by mutableStateOf(false)
    var paletteQuery by mutableStateOf("")
    /** Set while the palette shows a command's own list instead of a prefix mode. */
    var quickPick by mutableStateOf<QuickPick?>(null)
        private set
    /** Most recently run command ids, newest first. */
    val recentCommands = mutableStateListOf<String>()

    val find = FindState()

    var searchQuery by mutableStateOf("")
    var searchCaseSensitive by mutableStateOf(false)
    var searchWholeWord by mutableStateOf(false)
    var searchRegex by mutableStateOf(false)
    var searchResult by mutableStateOf<SearchReport?>(null)
    var searchError by mutableStateOf<String?>(null)

    /** File path → problems (from language servers; injected in tests). */
    val diagnostics = mutableStateMapOf<String, List<Diagnostic>>()
    internal var assistant by mutableStateOf(LocalAssistant())
        private set
    internal var explanationDraft by mutableStateOf<String?>(null)
    internal var problemReview by mutableStateOf<Pair<EditorTab, Diagnostic>?>(null)
    val errorCount: Int get() = diagnostics.values.sumOf { d -> d.count { it.severity == 1 } }
    val warningCount: Int get() = diagnostics.values.sumOf { d -> d.count { it.severity == 2 } }

    val output = mutableStateListOf<String>()
    internal var appliedChatEdit by mutableStateOf<AppliedChatEdit?>(null)
    private var currentMessage by mutableStateOf<String?>(null)
    var message: String?
        get() = currentMessage
        set(value) {
            appliedChatEdit = null
            currentMessage = value
        }
    var ferrux by mutableStateOf<FerruxStatus>(FerruxStatus.NotInstalled)
        private set
    var branch by mutableStateOf<String?>(null)
        private set

    internal var terminalToolsOpen by mutableStateOf(false)
    internal var terminalPastePending by mutableStateOf(false)
        private set
    internal var terminalRoot by mutableStateOf<String?>(null)
        private set
    var terminalSession by mutableStateOf<TerminalSessionHandle?>(null)
        private set
    var terminalStarting by mutableStateOf(false)
        private set
    var terminalExitCode by mutableStateOf<Int?>(null)
        private set
    var terminalError by mutableStateOf<String?>(null)
        private set
    var terminalTitle by mutableStateOf<String?>(null)
        private set
    var terminalRows by mutableIntStateOf(DEFAULT_TERMINAL_ROWS)
        private set
    var terminalCols by mutableIntStateOf(DEFAULT_TERMINAL_COLS)
        private set
    private var terminalGeneration = 0

    /** The editor view of the active group (set by the UI). */
    var editor: EditorActions?
        get() = activeGroup.editor
        set(value) {
            activeGroup.editor = value
        }

    // ----- symbols: Outline, breadcrumbs, Go to Symbol, sticky scroll -------------

    /** The Explorer's OUTLINE section is expanded (VS Code shows it collapsed at first). */
    var outlineExpanded by mutableStateOf(false)
    /** Outline rows the user collapsed, by symbol path ("Circle/area"). */
    val outlineCollapsed = mutableStateListOf<String>()
    private class SymbolCache(
        val model: EditorModel,
        val version: Long,
        val syntaxVersion: Long,
        val symbols: List<DocumentSymbol>,
    )

    /** One entry per document recently asked for: a split shows two (each group reads its own file's symbols). */
    private val symbolCaches = LinkedHashMap<EditorModel, SymbolCache>()

    /** Symbols of [model], recomputed when its text or syntax tree changes. */
    fun symbolsFor(model: EditorModel?): List<DocumentSymbol> {
        val m = model?.takeIf { !it.isClosed } ?: return emptyList()
        val v = m.version
        val sv = m.syntaxVersion
        symbolCaches[m]?.let { if (it.version == v && it.syntaxVersion == sv) return it.symbols }
        val list = runCatching { m.symbols() }.getOrDefault(emptyList())
        symbolCaches.keys.removeAll { it.isClosed }
        symbolCaches.remove(m)
        while (symbolCaches.size >= SYMBOL_CACHE_MAX) symbolCaches.remove(symbolCaches.keys.first())
        symbolCaches[m] = SymbolCache(m, v, sv, list)
        return list
    }

    /** Symbols of the active editor (Outline, Go to Symbol). */
    fun activeSymbols(): List<DocumentSymbol> = symbolsFor(activeModel)

    /** "Circle/area": the names from the outermost symbol down to [index]. */
    fun symbolPath(symbols: List<DocumentSymbol>, index: Int): String {
        val names = ArrayDeque<String>()
        var i = index
        while (i >= 0) {
            names.addFirst(symbols[i].name)
            i = symbols[i].parent
        }
        return names.joinToString("/")
    }

    /** Indices of the symbols enclosing [offset], outermost first (the breadcrumbs). */
    fun symbolChainAt(symbols: List<DocumentSymbol>, offset: Int): List<Int> {
        var deepest = -1
        symbols.forEachIndexed { i, s ->
            if (offset >= s.start && offset <= s.end && (deepest < 0 || s.depth >= symbols[deepest].depth)) deepest = i
        }
        val chain = ArrayDeque<Int>()
        var i = deepest
        while (i >= 0) {
            chain.addFirst(i)
            i = symbols[i].parent
        }
        return chain
    }

    /**
     * Selects a symbol's name in the editor and scrolls to it (Outline, `@`, breadcrumbs). A breadcrumb
     * passes its own [group]: the tap focuses that group and reveals in its editor.
     */
    fun revealSymbol(symbol: DocumentSymbol, group: EditorGroup = activeGroup) {
        paletteOpen = false
        if (!sideBarDocked) sideBarVisible = false
        focusGroup(groups.indexOf(group))
        group.editor?.select(symbol.nameStart, symbol.nameEnd)
    }

    val colors: WorkbenchColors
        get() {
            val named = (BuiltInThemes + extraThemes).firstOrNull { it.name == settings.colorTheme }
            return when {
                named != null && !settings.autoDetectColorScheme -> named
                else -> if (systemDark) FerraStackEmber else FerraStackDawn
            }
        }

    /** An editor narrower than a compact window (phone portrait) is as cramped as one: unknown width follows the window. */
    private fun narrowPane(paneWidthDp: Float) = if (paneWidthDp > 0f) paneWidthDp < NARROW_PANE_DP else compactWindow

    /** `editor.wordWrap` for an editor [paneWidthDp] wide: the user's value, else on for narrow panes (phones, split halves). */
    fun wordWrapFor(paneWidthDp: Float): Boolean = settings.wordWrap ?: narrowPane(paneWidthDp)

    /** `editor.minimap.enabled` for an editor [paneWidthDp] wide: the user's value, else off for narrow panes. */
    fun minimapFor(paneWidthDp: Float): Boolean = settings.minimap ?: !narrowPane(paneWidthDp)

    val wordWrap: Boolean get() = wordWrapFor(activeGroup.paneWidthDp)

    val minimapEnabled: Boolean get() = minimapFor(activeGroup.paneWidthDp)

    init {
        registerCommands()
        scm.registerCommands()
        log("Opened workspace ${backend.name} (${backend.root})")
    }

    /**
     * First load. With [showWelcome] (the app, not tests) the Welcome page
     * opens too, per `workbench.startupEditor`.
     */
    fun start(openFirst: String? = "src/main.rs", showWelcome: Boolean = false) {
        rememberRecent(backend)
        if (showWelcome && settings.startupEditor == "welcomePage") openWelcome()
        settingsError?.let {
            message = "Couldn't parse settings.json ($it). It was left untouched; fix it and save."
            openSettingsJson()
        }
        scope.launch {
            ferrux = withContext(io) { runCatching { backend.ferrux() }.getOrDefault(FerruxStatus.NotInstalled) }
            branch = withContext(io) { runCatching { backend.gitBranch() }.getOrNull() }
            scm.start()
            loadDir(backend.root)
            if (openFirst != null) openFile("${backend.root}/$openFirst", preview = false)
            if (ferrux is FerruxStatus.Ready) lsp.syncEnvironment(allTabs)
        }
    }

    /**
     * Switches to another folder (VS Code's File: Open Folder): closes all
     * editors and resets the Explorer and Search. Refuses while an editor has
     * unsaved changes. Returns whether it switched.
     */
    fun openWorkspace(next: WorkspaceBackend): Boolean {
        if (allTabs.any { it.dirty }) {
            message = "Save or close editors with unsaved changes before opening another folder"
            return false
        }
        lsp.closeAll()
        navigation.clear()
        terminalToolsOpen = false
        terminalPastePending = false
        quickPick = null
        paletteOpen = false
        allTabs.forEach { retire(it.model) }
        val closing = groups.toList()
        while (groups.size > 1) groups.removeAt(groups.lastIndex)
        groups[0].tabs.clear()
        groups[0].activeIndex = -1
        activeGroupIndex = 0
        // The other folder's editors are gone: none of them keeps, or is owed, the keyboard.
        closing.forEach { it.editorView?.takesKeyboard = false }
        forgetOwedKeyboard()
        sidePreview = null
        tree.clear()
        expanded.clear()
        searchResult = null
        searchError = null
        diagnostics.clear()
        assistant = LocalAssistant()
        explanationDraft = null
        backend = next
        log("Opened workspace ${next.name} (${next.root})")
        rememberRecent(next)
        onWorkspaceOpened?.invoke(next)
        scm.start()
        if (settings.startupEditor == "welcomePage") openWelcome()
        scope.launch {
            branch = withContext(io) { runCatching { next.gitBranch() }.getOrNull() }
            loadDir(next.root)
            lsp.syncEnvironment(allTabs)
        }
        return true
    }

    /**
     * Copies a system-picker (SAF) folder into `files/projects/<name>` and
     * opens the copy, so Git and fast search work on it.
     */
    fun copyIntoProjects() {
        val h = host ?: return
        val source = backend
        if (copyProgress != null) return
        copyProgress = "Copying ${source.name} into Ferride projects…"
        scope.launch {
            val result = withContext(io) {
                runCatching {
                    val dest = uniqueDir(h.projectsDir, source.name)
                    h.openLocal(source.copyInto(dest))
                }
            }
            copyProgress = null
            result.onSuccess { local ->
                if (openWorkspace(local)) message = "Copied to ${local.root}. Git and search now work on this copy."
            }.onFailure { message = "Couldn't copy the folder: ${it.message}" }
        }
    }

    /** Re-queries Ferrux availability from the backend and updates [ferrux]. */
    fun refreshFerruxStatus() {
        scope.launch {
            val next = withContext(io) { runCatching { backend.ferrux() }.getOrDefault(FerruxStatus.NotInstalled) }
            val prev = ferrux
            ferrux = next
            if (prev is FerruxStatus.Ready && next !is FerruxStatus.Ready) {
                closeTerminal()
                lsp.closeAll()
            } else if (next is FerruxStatus.Ready) {
                if (panelVisible && panelTab == PanelTab.Terminal) startTerminalIfNeeded()
                lsp.syncEnvironment(allTabs)
            }
        }
    }

    /** Opens Ferrux's `$HOME` directory as the workspace when connected. */
    fun openFerruxHome() = openFerruxFolder(null)

    private fun openFerruxFolder(project: String?) {
        val h = host ?: return
        val previous = backend
        if (project != null && (previous.kind != WorkspaceKind.FERRUX ||
                !project.startsWith(previous.root.trimEnd('/') + "/"))) return
        scope.launch {
            val r = withContext(io) {
                runCatching { if (project == null) h.openFerruxHome() else h.openFerruxProject(project) }
            }
            if (backend !== previous) return@launch
            r.onSuccess { b ->
                if (b == null) message = "Couldn't connect to Ferrux"
                else if (openWorkspace(b) && project != null) {
                    activeView = SideView.Explorer
                    sideBarVisible = true
                }
            }.onFailure { message = "Couldn't open Ferrux folder: ${it.message}" }
        }
    }

    fun startTerminalIfNeeded() {
        if (ferrux !is FerruxStatus.Ready) return
        if (terminalSession == null && !terminalStarting && terminalExitCode == null && terminalError == null) {
            startTerminal()
        }
    }

    fun startTerminal() {
        val launcher = terminalLauncher ?: return
        if (terminalStarting || ferrux !is FerruxStatus.Ready) return
        val previous = terminalSession
        terminalSession = null
        terminalPastePending = false
        terminalRoot = null
        terminalExitCode = null
        terminalError = null
        terminalTitle = null
        terminalStarting = true
        val generation = ++terminalGeneration
        val rows = terminalRows.coerceAtLeast(1)
        val cols = terminalCols.coerceAtLeast(1)
        val cwd = if (backend.kind == WorkspaceKind.FERRUX && backend.root.startsWith('/')) backend.root else null
        val env = mapOf("TERM" to "xterm-256color")
        val argv = listOf("/system/bin/sh")
        scope.launch {
            if (previous != null) withContext(io) { runCatching { previous.close() } }
            val spawned = withContext(io) {
                runCatching { launcher.spawn(argv, env, cwd, rows, cols) }
            }
            if (generation != terminalGeneration) {
                spawned.getOrNull()?.let { withContext(io) { runCatching { it.close() } } }
                return@launch
            }
            terminalStarting = false
            spawned.onSuccess { session ->
                terminalRoot = cwd
                terminalSession = session
                log("Started terminal shell (/system/bin/sh)")
                launchTerminalWait(generation, session)
            }.onFailure { err ->
                terminalError = err.message ?: "Couldn't start terminal"
                log("Terminal failed: $terminalError")
            }
        }
    }

    /** Only paste a reviewed single line into the same terminal, without adding Enter. */
    internal fun pasteProjectCommand(session: TerminalSessionHandle, line: String): Boolean {
        if (!terminalToolsOpen || session !== terminalSession || terminalExitCode != null || terminalError != null ||
            backend.kind != WorkspaceKind.FERRUX || terminalRoot != backend.root ||
            ferrux !is FerruxStatus.Ready || !ProjectCommands.valid(line)) return false
        if (!runCatching { session.paste(line) }.getOrDefault(false)) return false
        forgetOwedKeyboard()
        terminalPastePending = true
        return true
    }

    /** Claim the keyboard once, after the review window has returned focus to the activity. */
    internal fun takeTerminalPasteFocus(session: TerminalSessionHandle): Boolean {
        if (!terminalPastePending || terminalToolsOpen || session !== terminalSession) return false
        terminalPastePending = false
        return terminalExitCode == null && terminalError == null && panelVisible && panelTab == PanelTab.Terminal
    }

    fun restartTerminal() {
        terminalStarting = false
        terminalExitCode = null
        terminalError = null
        startTerminal()
    }

    fun onTerminalGridResized(rows: Int, cols: Int) {
        if (rows <= 0 || cols <= 0) return
        if (rows == terminalRows && cols == terminalCols) return
        terminalRows = rows
        terminalCols = cols
        val session = terminalSession ?: return
        if (terminalExitCode != null) return
        scope.launch(io) {
            runCatching { session.resize(rows, cols) }
        }
    }

    fun onTerminalTitle(title: String) {
        terminalTitle = title
    }

    fun onTerminalNativeError(errorMessage: String) {
        terminalError = errorMessage
    }

    fun closeTerminal() {
        terminalGeneration++
        val old = terminalSession
        terminalSession = null
        terminalPastePending = false
        terminalRoot = null
        terminalStarting = false
        terminalExitCode = null
        terminalError = null
        terminalTitle = null
        if (old != null) {
            scope.launch(io) { runCatching { old.close() } }
        }
    }

    /** Synchronous terminal teardown for lifecycle shutdown when [scope] is being cancelled. */
    fun closeTerminalNow() {
        terminalGeneration++
        val old = terminalSession
        terminalSession = null
        terminalPastePending = false
        terminalRoot = null
        terminalStarting = false
        terminalExitCode = null
        terminalError = null
        terminalTitle = null
        if (old != null) runCatching { old.close() }
    }

    fun closeLspNow() {
        lsp.closeNow()
    }

    private fun launchTerminalWait(generation: Int, session: TerminalSessionHandle) {
        scope.launch {
            val result = withContext(io) { runCatching { session.waitForExit() } }
            if (generation != terminalGeneration) return@launch
            result.onSuccess { code ->
                terminalExitCode = code
                when {
                    code == -9 -> log("Terminal killed by signal 9 (Android phantom-process limit?)")
                    code < 0 -> log("Terminal exited with signal ${-code}")
                    else -> log("Terminal exited with code $code")
                }
            }.onFailure { err ->
                terminalError = err.message ?: "Terminal connection lost"
                log("Terminal ended: $terminalError")
            }
        }
    }

    fun log(line: String) {
        synchronized(output) {
            output += line
        }
    }

    /**
     * Changes settings and writes only the changed keys into settings.json as
     * minimal text edits (comments and unknown keys survive). Refuses while the
     * file has a parse error, so a typo never wipes the user's settings.
     */
    fun updateSettings(transform: (Settings) -> Settings) {
        if (settingsError != null) {
            message = "settings.json has errors; fix them first"
            openSettingsJson()
            return
        }
        val old = settings
        val new = transform(old)
        if (new == old) return
        val result = runCatching {
            val text = settingsStore.read() ?: ""
            settingsStore.write(new.applyTo(text, old))
        }
        result.onSuccess {
            settings = new
            if (new.lspEnabled != old.lspEnabled || new.lspServers != old.lspServers) {
                lsp.syncEnvironment(allTabs)
            }
        }.onFailure { message = "Couldn't save settings: ${it.message}" }
    }

    // ----- explorer --------------------------------------------------------

    fun loadDir(path: String) {
        scope.launch {
            val children = withContext(io) { runCatching { backend.listDir(path) } }
            children.onSuccess { tree[path] = it }.onFailure { message = it.message }
        }
    }

    fun toggleDir(path: String) {
        if (path in expanded) {
            expanded -= path
        } else {
            expanded += path
            if (path !in tree) loadDir(path)
        }
    }

    // ----- explorer actions ----------------------------------------------------

    /** The inline new-file / new-folder / rename box, if open. */
    var explorerEdit by mutableStateOf<ExplorerEdit?>(null)
        private set
    /** "Delete 'x'?" confirmation. */
    var deleteRequest by mutableStateOf<FileNode?>(null)
    /** The open context menu (long press), drawn by the workbench. */
    var contextMenu by mutableStateOf<ContextMenuRequest?>(null)
    /** A path the Explorer should scroll to (Reveal Active File). */
    var revealRequest by mutableStateOf<String?>(null)
    /** Copies text to the system clipboard (set by the UI). */
    var setClipboard: (String) -> Unit = {}

    /** The system clipboard's text, or null when it is empty or can't be read (set by the UI; `$CLIPBOARD` of a snippet). */
    var getClipboard: () -> String? = { null }

    private val rootNode: FileNode get() = FileNode(backend.name, backend.root, "", true, false)

    /** Folder that new files go into: the given one, else the active file's folder, else the root. */
    private fun targetDir(dir: String?): String =
        dir ?: activeTab?.takeIf { it.kind == TabKind.File && it.path.startsWith(backend.root) }?.path?.substringBeforeLast('/')
            ?: backend.root

    fun startNewFile(dir: String? = null) = startEdit(ExplorerEdit(ExplorerEdit.Kind.NewFile, targetDir(dir)))
    fun startNewFolder(dir: String? = null) = startEdit(ExplorerEdit(ExplorerEdit.Kind.NewFolder, targetDir(dir)))
    fun startRename(node: FileNode) = startEdit(ExplorerEdit(ExplorerEdit.Kind.Rename, node.path.substringBeforeLast('/'), node))

    private fun startEdit(edit: ExplorerEdit) {
        activeView = SideView.Explorer
        sideBarVisible = true
        // The box shows inside its folder, so open the folder (and its parents).
        expandTo(edit.parent)
        explorerEdit = edit
    }

    fun cancelExplorerEdit() {
        explorerEdit = null
    }

    /** VS Code's validation messages for the name box; null when [name] is acceptable. */
    fun validateName(edit: ExplorerEdit, name: String): String? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return "A file or folder name must be provided."
        if (trimmed.startsWith('/') || trimmed.endsWith('/') || trimmed.split('/').any { it == ".." || it == "." || it.isEmpty() }) {
            return "The name **$trimmed** is not valid as a file or folder name. Please choose a different name."
        }
        if (edit.kind == ExplorerEdit.Kind.Rename && trimmed == edit.target?.name) return null
        val siblings = tree[edit.parent].orEmpty()
        if (siblings.any { it.name == trimmed.substringBefore('/') && !trimmed.contains('/') }) {
            return "A file or folder **$trimmed** already exists at this location. Please choose a different name."
        }
        return null
    }

    /** Applies the name box (Enter). Names may contain `/` to create nested folders, like VS Code. */
    fun commitExplorerEdit(name: String) {
        val edit = explorerEdit ?: return
        val trimmed = name.trim()
        if (validateName(edit, trimmed) != null) return
        explorerEdit = null
        if (edit.kind == ExplorerEdit.Kind.Rename && trimmed == edit.target?.name) return
        val path = "${edit.parent}/$trimmed"
        scope.launch {
            val result = withContext(io) {
                runCatching {
                    when (edit.kind) {
                        ExplorerEdit.Kind.NewFile -> backend.createFile(path)
                        ExplorerEdit.Kind.NewFolder -> backend.createDir(path)
                        ExplorerEdit.Kind.Rename -> backend.rename(edit.target!!.path, path)
                    }
                }
            }
            result.onFailure { message = it.message }.onSuccess { created ->
                refreshDir(edit.parent)
                when (edit.kind) {
                    ExplorerEdit.Kind.NewFile -> {
                        trimmed.substringBeforeLast('/', "").takeIf { it.isNotEmpty() }?.let { expandTo("${edit.parent}/$it") }
                        openFile(created, preview = false)
                    }
                    ExplorerEdit.Kind.NewFolder -> expandTo(created)
                    ExplorerEdit.Kind.Rename -> retarget(edit.target!!.path, created)
                }
            }
        }
    }

    private fun isUnder(path: String, root: String) = path == root || path.startsWith("$root/")

    /** Open editors follow a renamed file or folder. */
    private fun retarget(from: String, to: String) {
        for (group in groups) {
            group.tabs.forEachIndexed { i, tab ->
                if (tab.kind == TabKind.File && (tab.path == from || tab.path.startsWith("$from/"))) {
                    lsp.onTabClosed(tab)
                    val moved = EditorTab(to + tab.path.removePrefix(from), tab.model, tab.kind)
                    moved.preview = tab.preview
                    moved.dirty = tab.dirty
                    moved.encoding = tab.encoding
                    moved.encodingLabel = tab.encodingLabel
                    group.tabs[i] = moved
                    lsp.onTabOpened(moved)
                } else if (tab.kind == TabKind.MarkdownPreview && isUnder(previewSourcePath(tab), from)) {
                    group.tabs[i] = EditorTab(MARKDOWN_PREVIEW_PREFIX + to + previewSourcePath(tab).removePrefix(from), null, tab.kind)
                        .also { it.preview = false }
                }
            }
        }
        sidePreview?.takeIf { isUnder(it, from) }?.let { sidePreview = to + it.removePrefix(from) }
        if (expanded.remove(from)) expanded += to
        tree.remove(from)
    }

    fun requestDelete(node: FileNode) {
        deleteRequest = node
    }

    /** Confirmed delete: removes the file or folder and closes its editors. */
    fun confirmDelete() {
        val node = deleteRequest ?: return
        deleteRequest = null
        scope.launch {
            val r = withContext(io) { runCatching { backend.delete(node.path) } }
            r.onFailure { message = it.message }.onSuccess { pathRemoved(node.path) }
        }
    }

    /**
     * A file or folder was deleted from inside the app (Explorer delete, or Source
     * Control's Delete File / Discard All on untracked files): closes its editors and
     * previews (tab and docked side pane) and drops it from the Explorer. [path] is
     * absolute. An editor with unsaved changes is never closed here: it stays open (and
     * so does the preview of it), so Save can bring the file back.
     */
    fun pathRemoved(path: String) {
        val unsaved = allTabs.filter { it.kind == TabKind.File && it.dirty && isUnder(it.path, path) }.map { it.path }.toSet()
        for (group in groups.toList()) {
            for (i in group.tabs.indices.reversed()) {
                val t = group.tabs[i]
                val source = if (t.kind == TabKind.MarkdownPreview) previewSourcePath(t) else t.path
                if ((t.kind == TabKind.File || t.kind == TabKind.MarkdownPreview) && isUnder(source, path) && source !in unsaved) closeTab(i, group)
            }
        }
        if (sidePreview?.let { isUnder(it, path) && it !in unsaved } == true) sidePreview = null
        if (unsaved.isNotEmpty()) {
            message = if (unsaved.size == 1) {
                "${unsaved.first().substringAfterLast('/')} was deleted but has unsaved changes: its editor stays open"
            } else {
                "${unsaved.size} deleted files have unsaved changes: their editors stay open"
            }
        }
        // The Explorer only shows the open folder; a path outside it (another workspace) is no concern.
        if (!isUnder(path, backend.root)) return
        expanded.removeAll { it == path || it.startsWith("$path/") }
        tree.keys.filter { it == path || it.startsWith("$path/") }.forEach { tree.remove(it) }
        refreshDir(path.substringBeforeLast('/'))
    }

    /**
     * Bumped when the app rewrote files on disk (Source Control restored them): a Markdown
     * preview of a file that has no open editor reads it again.
     */
    var diskRevision by mutableIntStateOf(0)
        private set

    fun filesRestored() {
        diskRevision++
    }

    fun copyPath(node: FileNode, relative: Boolean) {
        setClipboard(if (relative) node.relPath else node.path)
    }

    /** Re-reads one folder (after a change made here or outside). */
    fun refreshDir(dir: String) {
        backend.refresh(dir)
        loadDir(dir)
    }

    /** Refresh Explorer: re-reads the root and every expanded folder. */
    fun refreshExplorer() {
        backend.refresh(backend.root)
        loadDir(backend.root)
        expanded.toList().forEach(::loadDir)
    }

    fun collapseExplorer() {
        expanded.clear()
    }

    /** Expands [dir] and every folder above it (loading them as needed). */
    private fun expandTo(dir: String) {
        val root = backend.root
        if (!dir.startsWith(root)) return
        var path = root
        for (part in dir.removePrefix(root).trim('/').split('/').filter { it.isNotEmpty() }) {
            path = "$path/$part"
            if (path !in expanded) expanded += path
            if (path !in tree) loadDir(path)
        }
    }

    /** File: Reveal Active File in Explorer View. */
    fun revealActiveFile() {
        val path = activeTab?.takeIf { it.kind == TabKind.File }?.path ?: return
        activeView = SideView.Explorer
        sideBarVisible = true
        expandTo(path.substringBeforeLast('/'))
        revealRequest = path
    }

    /** Long press on an Explorer row: VS Code's context menu for files and folders. */
    fun openExplorerMenu(node: FileNode, x: Float, y: Float) {
        val dir = if (node.isDir) node.path else node.path.substringBeforeLast('/')
        val items = buildList {
            if (node.isDir) {
                add(ContextMenuItem("New File…") { startNewFile(dir) })
                add(ContextMenuItem("New Folder…") { startNewFolder(dir) })
                if (host != null && backend.kind == WorkspaceKind.FERRUX && dir != backend.root) {
                    add(ContextMenuItem("Open as Project") { openFerruxFolder(dir) })
                }
            }
            add(ContextMenuItem("Copy Path", keybinding = "Shift+Alt+C", separatorBefore = node.isDir) { copyPath(node, relative = false) })
            add(ContextMenuItem("Copy Relative Path") { copyPath(node, relative = true) })
            val isRoot = node.path == backend.root
            add(ContextMenuItem("Rename…", keybinding = "F2", enabled = !isRoot, separatorBefore = true) { startRename(node) })
            add(ContextMenuItem("Delete", keybinding = "Delete", enabled = !isRoot) { requestDelete(node) })
        }
        contextMenu = ContextMenuRequest(x, y, items)
    }

    // ----- markdown preview -------------------------------------------------------

    /**
     * Markdown: Open Preview (Ctrl+Shift+V) / Open Preview to the Side: a
     * rendered view of the active Markdown file that follows its edits. Open
     * Preview is a tab. To the Side shows the preview next to the editor when
     * the window is wide enough to dock the side bar ([sideBarDocked]; see
     * [sidePreview]), and falls back to a tab on narrower windows. With two
     * editor groups it is a tab in the other group.
     */
    fun openMarkdownPreview(toSide: Boolean) {
        val source = activeTab?.takeIf { it.kind == TabKind.File } ?: return
        val path = MARKDOWN_PREVIEW_PREFIX + source.path
        if (toSide && groups.size > 1) {
            // Beside the editor means the other group; focus stays in the editor being written.
            val beside = groups.first { it !== activeGroup }
            val j = beside.tabs.indexOfFirst { it.path == path }
            if (j >= 0) {
                beside.activeIndex = j
                syncEditorKeyboard()
            } else {
                addTab(EditorTab(path, null, TabKind.MarkdownPreview).also { it.preview = false }, beside)
            }
            return
        }
        if (toSide && sideBarDocked) {
            sidePreview = if (sidePreview == source.path) null else source.path
            return
        }
        val i = tabs.indexOfFirst { it.path == path }
        if (i >= 0) selectTab(i) else addTab(EditorTab(path, null, TabKind.MarkdownPreview).also { it.preview = false })
    }

    /** Parses a Markdown file for the preview (tests count the calls). */
    internal var markdownParser: (String) -> List<MdBlock> = { markdownBlocks(it) }

    /** Copies an open document's text for the preview (tests count the calls). */
    internal var markdownSnapshot: (EditorModel) -> String = { it.text() }

    /** Where the preview's snapshot and parse run (tests hold the work and release it). */
    internal var markdownWorker: CoroutineDispatcher = Dispatchers.Default

    /**
     * Where each Markdown preview was scrolled (list item, offset px), by source path: a preview
     * that leaves composition (the docked pane on a narrow window, a closed tab) resumes there.
     */
    internal val previewScroll = HashMap<String, Pair<Int, Int>>()

    /** Path of the Markdown file whose preview is docked beside its editor (wide windows only). */
    var sidePreview by mutableStateOf<String?>(null)

    /** The file a preview tab renders. */
    fun previewSourcePath(preview: EditorTab): String = preview.path.removePrefix(MARKDOWN_PREVIEW_PREFIX)

    /** The Markdown source a preview shows: the open editor's model if any. */
    fun previewSourceModel(sourcePath: String): EditorModel? =
        allTabs.firstOrNull { it.path == sourcePath && it.kind == TabKind.File }?.model?.takeIf { !it.isClosed }

    /** Reads a preview's source from disk, in the file's own encoding, when it isn't open (blocks). */
    fun readPreviewSource(sourcePath: String): String =
        runCatching { backend.openText(sourcePath).text }.getOrDefault("")

    // ----- editors ---------------------------------------------------------

    /** Activates tab [index] of [group] (the focused one by default) and focuses that group. */
    fun selectTab(index: Int, group: EditorGroup = activeGroup) {
        if (group.tabs.getOrNull(index) !== activeTab) lsp.cancelNavigation()
        if (index !in group.tabs.indices) return
        if (group.activeIndex != index) {
            lsp.dismissCompletion()
            lsp.dismissHover()
            group.activeIndex = index
        }
        // The tab first, then the group: the keyboard's hand-over must see what the group is about to show.
        val target = groups.indexOf(group)
        if (target >= 0 && target != activeGroupIndex) focusGroup(target) else syncEditorKeyboard()
    }

    fun openFile(path: String, preview: Boolean = true, line: Int? = null, problem: Diagnostic? = null) {
        val existing = tabs.indexOfFirst { it.path == path }
        if (existing >= 0) {
            selectTab(existing)
            if (!preview) tabs[existing].preview = false
            val target = tabs[existing]
            if (problem != null || line != null) {
                target.pendingReturn = null
                target.pendingProblem = problem
                target.pendingLine = null
                if (problem == null && line != null) {
                    // During a tab switch AndroidView may still be showing another document.
                    val view = editor
                    if (view is CodeEditorView && view.model !== target.model) target.pendingLine = line
                    else if (view != null) view.goToLine(line)
                    else target.pendingLine = line
                }
            }
            return
        }
        // The file is open in the other group: a new tab here shares that document (VS Code).
        val shared = allTabs.firstOrNull { it.kind == TabKind.File && it.path == path && it.model?.isClosed == false }
        if (shared != null) {
            // Placed before the new view binds the document, so it starts there (as for a file read here).
            if (line != null) shared.model?.let { m -> m.selection = Sel.caret(m.offsetAt(line, 0)) }
            addTab(
                EditorTab(path, shared.model).also {
                    it.preview = preview
                    it.pendingProblem = problem
                    it.dirty = shared.dirty
                    it.encoding = shared.encoding
                    it.encodingLabel = shared.encodingLabel
                },
            )
            return
        }
        loadTab(path) { tab ->
            if (line != null) tab.model?.let { it.selection = Sel.caret(it.offsetAt(line, 0)) }
            tab.preview = preview
            tab.pendingProblem = problem
            true
        }
    }

    /** A navigation request may expire before opening and parsing the destination finishes. */
    internal fun loadTab(path: String, accept: (EditorTab) -> Boolean) {
        val source = backend
        scope.launch {
            // Reading and the initial parse both happen off the main thread.
            val loaded = withContext(io) {
                runCatching {
                    val opened = source.openText(path)
                    opened to source.createModel(opened.text, path.substringAfterLast('/'))
                }
            }
            if (source !== backend) {
                loaded.getOrNull()?.second?.close()
                return@launch
            }
            loaded.onFailure { message = it.message }.onSuccess { (opened, model) ->
                val tab = EditorTab(path, model).also {
                    it.encoding = opened.encoding
                    it.encodingLabel = opened.encodingLabel
                }
                if (!accept(tab)) {
                    model.close()
                    return@onSuccess
                }
                addTab(tab)
                if (opened.lossy) {
                    message = "${path.substringAfterLast('/')} was opened as ${opened.encodingLabel}, but some bytes " +
                        "couldn't be decoded. Pick another with Reopen with Encoding (status bar)."
                }
            }
        }
    }

    /** Adds [tab] to [group] (the focused one by default); a preview tab replaces that group's previous one. */
    private fun addTab(tab: EditorTab, group: EditorGroup = activeGroup) {
        lsp.dismissCompletion()
        lsp.dismissHover()
        val previewIndex = group.tabs.indexOfFirst { it.preview && !it.dirty }
        if (tab.preview && previewIndex >= 0) {
            val replaced = group.tabs[previewIndex]
            group.tabs[previewIndex] = tab
            tabClosed(replaced)
            group.activeIndex = previewIndex
        } else {
            group.tabs += tab
            group.activeIndex = group.tabs.lastIndex
        }
        syncEditorKeyboard()
        lsp.onTabOpened(tab)
    }

    /** Opens (or focuses) the Settings editor tab. */
    fun openSettings() {
        val i = tabs.indexOfFirst { it.kind == TabKind.Settings }
        if (i >= 0) selectTab(i) else addTab(EditorTab(SETTINGS_PATH, null, TabKind.Settings))
        if (!sideBarDocked) sideBarVisible = false
    }

    /** Opens `settings.json` as a text editor tab ("Open Settings (JSON)"). */
    fun openSettingsJson() {
        val i = tabs.indexOfFirst { it.kind == TabKind.SettingsJson }
        if (i >= 0) {
            selectTab(i)
            return
        }
        // Open in the other group: this tab shows the same document, so edits and Save reach both.
        val shared = allTabs.firstOrNull { it.kind == TabKind.SettingsJson && it.model?.isClosed == false }
        val model = shared?.model ?: backend.createModel(settingsStore.read() ?: settings.toJson(), "settings.json")
        addTab(
            EditorTab(SETTINGS_JSON_PATH, model, TabKind.SettingsJson).also {
                it.preview = false
                it.dirty = shared?.dirty ?: false
            },
        )
    }

    /**
     * A tab left its group (closed, or replaced by the next preview tab): the language
     * server, the docked preview and the model go only once no other group shows the file.
     */
    private fun tabClosed(tab: EditorTab) {
        val stillOpen = allTabs.any { it.kind == tab.kind && it.path == tab.path }
        if (!stillOpen) {
            lsp.onTabClosed(tab)
            if (tab.kind == TabKind.File && sidePreview == tab.path) sidePreview = null
        }
        retireIfUnused(tab.model)
    }

    private fun retire(model: EditorModel?) {
        if (model != null) navigation.retire(model)
        if (model != null && lastEdit?.tab?.model === model) lastEdit = null
        if (model != null && previousFile?.model === model) previousFile = null
        if (model != null && retired.none { it === model }) retired += model
    }

    /** A split file's model lives until its last tab (in any group) closes. */
    private fun retireIfUnused(model: EditorModel?) {
        if (model != null && allTabs.none { it.model === model }) retire(model)
    }

    /** What each group's editor view currently shows (never freed under it). */
    private val displayed = HashMap<EditorGroup, EditorModel?>()

    /**
     * Frees models of closed tabs. Each group's UI calls this after its editor
     * view switched to [inUse], so no view ever touches a freed native document.
     */
    fun disposeRetired(inUse: EditorModel?, group: EditorGroup = activeGroup) {
        displayed[group] = inUse
        // A group with no editor view has nothing to hand the keyboard to.
        if (inUse == null && group === activeGroup) editorFocusPending = false
        // A closed group's view may still be on screen until it recomposes; forget it once released.
        displayed.entries.removeAll { (g, m) -> m == null && groups.none { it === g } }
        val shown = displayed.values.filterNotNull()
        val it = retired.iterator()
        while (it.hasNext()) {
            val m = it.next()
            if (shown.none { s -> s === m } && allTabs.none { t -> t.model === m }) {
                m.close()
                it.remove()
            }
        }
    }

    /** Number of closed-but-not-yet-freed models (tests). */
    val retiredCount: Int get() = retired.size

    /** Close with VS Code's unsaved-changes prompt for dirty tabs. */
    fun requestCloseTab(index: Int, group: EditorGroup = activeGroup) {
        val tab = group.tabs.getOrNull(index) ?: return
        // A dirty file still open in the other group closes without asking (VS Code).
        val elsewhere = allTabs.any { it !== tab && it.model != null && it.model === tab.model }
        if (tab.dirty && !elsewhere) closeRequest = tab else closeTab(index, group)
    }

    fun resolveCloseRequest(save: Boolean?) {
        val tab = closeRequest ?: return
        closeRequest = null
        when (save) {
            null -> {}
            true -> save(tab) { closeTab(tab) }
            false -> closeTab(tab)
        }
    }

    private fun closeTab(tab: EditorTab) {
        val group = groups.firstOrNull { g -> g.tabs.any { it === tab } } ?: return
        closeTab(group.tabs.indexOfFirst { it === tab }, group)
    }

    fun closeTab(index: Int, group: EditorGroup = activeGroup) {
        val tab = group.tabs.getOrNull(index) ?: return
        // A popup belongs to the focused group's active editor and goes with it, even when the file stays
        // open in the other group (tabClosed tells the language server only when the last copy closes).
        if (group === activeGroup && index == group.activeIndex) {
            lsp.dismissCompletion()
            lsp.dismissHover()
        }
        group.tabs.removeAt(index)
        group.activeIndex = when {
            group.tabs.isEmpty() -> -1
            group.activeIndex >= group.tabs.size -> group.tabs.lastIndex
            index < group.activeIndex -> group.activeIndex - 1
            else -> group.activeIndex
        }
        tabClosed(tab)
        // Empty groups close (VS Code's workbench.editor.closeEmptyGroups), except the last one.
        if (group.tabs.isEmpty() && groups.size > 1) closeGroup(group) else syncEditorKeyboard()
    }

    private fun closeGroup(group: EditorGroup) {
        val i = groups.indexOf(group)
        if (i < 0 || groups.size == 1) return
        val before = activeGroup
        val activeWasAfter = activeGroupIndex > i
        groups.removeAt(i)
        activeGroupIndex = (if (activeWasAfter) activeGroupIndex - 1 else activeGroupIndex).coerceIn(0, groups.lastIndex)
        if (activeGroup !== before) activeGroupChanged(listOf(group)) else group.editorView?.takesKeyboard = false
    }

    /**
     * View: Split Editor: opens the active editor again in a new group to the
     * right, sharing the document. Wide windows only, two groups at most.
     */
    fun splitEditor() {
        val tab = activeTab ?: return
        if (!canSplit) return
        val copy = EditorTab(tab.path, tab.model, tab.kind).also {
            it.preview = false
            it.dirty = tab.dirty
            // The copy saves the same document, so it saves in the same encoding.
            it.encoding = tab.encoding
            it.encodingLabel = tab.encodingLabel
        }
        tab.preview = false
        // Two groups already share the width: the preview opens as a tab in the other group instead.
        sidePreview = null
        val group = EditorGroup()
        group.tabs += copy
        group.activeIndex = 0
        groups.add(activeGroupIndex + 1, group)
        activeGroupIndex += 1
        activeGroupChanged()
    }

    fun focusGroup(index: Int) {
        if (index !in groups.indices || index == activeGroupIndex) return
        activeGroupIndex = index
        activeGroupChanged()
    }

    /**
     * Set when the focused group's editor is owed the keyboard: the group changed while an editor held
     * it, or an editor came back after a page. The editor takes the keyboard and the document's
     * selection (the UI consumes it), so typing and the Status Bar follow the group the user moved to.
     */
    var editorFocusPending by mutableStateOf(false)

    /**
     * The keyboard an editor had when the focused group came to show a page without an editor (a
     * preview, Settings, Welcome), with two groups open: the next editor shown there or in a newly
     * focused group gets it back.
     */
    internal var editorKeyboardParked = false

    /** An editor or a text input holds the keyboard now, or its editors are gone: none is owed it. */
    fun forgetOwedKeyboard() {
        editorKeyboardParked = false
        editorFocusPending = false
    }

    private val EditorGroup.editorView: CodeEditorView? get() = editor as? CodeEditorView

    private fun activeGroupChanged(removed: List<EditorGroup> = emptyList()) {
        // A popup belongs to the editor it was opened in.
        lsp.dismissCompletion()
        lsp.dismissHover()
        syncEditorKeyboard(groupChanged = true, removed = removed)
    }

    /**
     * Only the focused group's editor may hold the keyboard. Called with every change of the focused
     * group or of a group's active tab, so it is in place before the UI releases any editor view: the
     * framework's search for a new focus target then never finds another group's editor.
     * [removed] are groups that just closed.
     */
    private fun syncEditorKeyboard(groupChanged: Boolean = false, removed: List<EditorGroup> = emptyList()) {
        // Read before any view lets go, which clears editorFocused.
        val handOver = editorKeyboardParked || (groupChanged && editorFocused)
        val owed = editorKeyboardParked || editorFocused || editorFocusPending
        val active = activeGroup
        // The others first: the focused group's editor is not yet a candidate when one of them lets go.
        for (group in removed + groups) if (group !== active) group.editorView?.takesKeyboard = false
        active.editorView?.takesKeyboard = active.showsEditor
        // Set last: whatever took the Android focus while a view let go does not count as the user's choice.
        if (active.showsEditor) {
            if (handOver) editorFocusPending = true
            editorKeyboardParked = false
        } else {
            editorFocusPending = false
            if (owed && groups.size > 1) editorKeyboardParked = true
        }
    }

    /**
     * A window too narrow for two editors (a phone in portrait) shows one group: the second
     * group's tabs move into the first (a file open in both stays once) and the active tab stays active.
     */
    private fun mergeGroups() {
        if (groups.size < 2) return
        val before = activeGroup
        val active = activeTab
        val first = groups[0]
        val dropped = mutableListOf<EditorTab>()
        for (group in groups.drop(1)) {
            for (t in group.tabs) {
                val i = first.tabs.indexOfFirst { it.kind == t.kind && it.path == t.path }
                val kept = first.tabs.getOrNull(i)
                when {
                    kept == null -> first.tabs += t
                    // The same document (or a tab without one, like a preview): it stays once.
                    kept.model === t.model -> dropped += t
                    // Two separate copies of the file: a copy without unsaved edits never wins over one with.
                    !t.dirty -> dropped += t
                    !kept.dirty -> {
                        lsp.onTabClosed(kept)
                        first.tabs[i] = t
                        lsp.onTabOpened(t)
                        dropped += kept
                    }
                    // Both hold unsaved edits: neither is dropped, so no edit is lost.
                    else -> first.tabs += t
                }
            }
        }
        // The first group's scroll positions stay; the others only add documents it never showed.
        for (group in groups.drop(1)) for ((m, a) in group.scrollAnchors) first.scrollAnchors.putIfAbsent(m, a)
        val removed = groups.drop(1)
        while (groups.size > 1) groups.removeAt(groups.lastIndex)
        activeGroupIndex = 0
        // A model nobody shows any more goes with its dropped tab.
        dropped.forEach { tabClosed(it) }
        first.activeIndex = active?.let { a -> first.tabs.indexOfFirst { it === a || (it.kind == a.kind && it.path == a.path) } }
            ?.takeIf { it >= 0 } ?: first.activeIndex.coerceIn(-1, first.tabs.lastIndex)
        // The focused group went away: its keyboard moves to the remaining one.
        if (activeGroup !== before) activeGroupChanged(removed) else removed.forEach { it.editorView?.takesKeyboard = false }
    }

    /**
     * View: Close Editor Group: closes the focused group's editors (a file also open in the other
     * group stays there). Refuses while an editor only this group has unsaved changes.
     */
    fun closeActiveGroup() {
        if (groups.size < 2) return
        val group = activeGroup
        val unsaved = group.tabs.any { t -> t.dirty && allTabs.none { it !== t && it.model != null && it.model === t.model } }
        if (unsaved) {
            message = "Save or close editors with unsaved changes before closing the editor group"
            return
        }
        for (i in group.tabs.indices.reversed()) closeTab(i, group)
    }

    /** Called by the editor view after each edit or cursor move. */
    fun onEditorChanged(tab: EditorTab, contentChanged: Boolean) {
        if (contentChanged) {
            tab.preview = false
            val model = tab.model
            if (tab.kind == TabKind.File && model != null && !model.isClosed) {
                val view = activeGroup.editorView?.takeIf { it.model === model }
                lastEdit = EditPosition(tab, model.version, model.cursors(), view?.captureAnchor())
            }
        }
        // Every tab showing this document (split editors) redraws, shows the dirty dot and
        // re-parses a Markdown preview of it.
        for (t in allTabs) {
            if (t === tab || (t.model != null && t.model === tab.model)) {
                if (contentChanged) t.contentRevision++
                t.dirty = t.model?.isDirty == true
                t.revision++
            }
        }
        lsp.onEditorChanged(tab, contentChanged)
    }

    /**
     * Saves a tab. Its history position is captured before the write, so edits
     * typed while writing stay dirty. [then] runs after a successful save.
     */
    fun save(tab: EditorTab? = activeTab, then: () -> Unit = {}) {
        tab ?: return
        val model = tab.model ?: return
        val savePoint = model.captureSavePoint()
        val text = model.text()
        if (tab.kind == TabKind.SettingsJson) {
            runCatching { settingsStore.write(text) }
                .onSuccess {
                    Settings.parseResult(text).fold(
                        onSuccess = {
                            settings = it
                            settingsError = null
                            lsp.syncEnvironment(allTabs)
                        },
                        onFailure = { settingsError = it.message; message = "settings.json has errors: ${it.message}" },
                    )
                    if (!model.isClosed) {
                        model.markSaved(savePoint)
                        allTabs.filter { it.model === model }.forEach { it.dirty = model.isDirty }
                    }
                    log("Saved settings.json")
                    then()
                }
                .onFailure { message = "Couldn't save settings.json: ${it.message}" }
            return
        }
        scope.launch {
            val r = withContext(io) { runCatching { backend.writeText(tab.path, text, tab.encoding) } }
            r.onSuccess {
                if (!model.isClosed) {
                    model.markSaved(savePoint)
                    allTabs.filter { it.model === model }.forEach { it.dirty = model.isDirty }
                }
                log("Saved ${tab.name}")
                lsp.onSaved(tab, text)
                scm.refresh()
                then()
            }.onFailure { message = "Couldn't save ${tab.name}: ${it.message}" }
        }
    }

    // ----- find / replace (in the active editor) --------------------------------

    fun openFind(replace: Boolean) {
        val selected = editor?.selectedText()?.takeIf { it.isNotEmpty() && '\n' !in it }
        if (selected != null) find.query = selected
        find.visible = true
        find.replaceVisible = replace
        find.current = -1
    }

    fun closeFind() {
        find.visible = false
        find.current = -1
    }

    fun findMatchesInActive(): List<IntRange> {
        val m = activeModel ?: return emptyList()
        if (!find.visible) return emptyList()
        return find.matches(m.text())
    }

    /** Moves to the next (or previous) match after the caret and selects it. */
    fun findNext(backwards: Boolean = false) {
        val m = activeModel ?: return
        val matches = find.matches(m.text())
        if (matches.isEmpty()) {
            find.current = -1
            return
        }
        val caret = m.selection.start
        val i = if (find.current in matches.indices) {
            (find.current + if (backwards) -1 else 1).mod(matches.size)
        } else if (backwards) {
            matches.indexOfLast { it.first < caret }.let { if (it < 0) matches.lastIndex else it }
        } else {
            matches.indexOfFirst { it.first >= caret }.let { if (it < 0) 0 else it }
        }
        find.current = i
        editor?.select(matches[i].first, matches[i].last + 1)
    }

    fun replaceCurrent() {
        val m = activeModel ?: return
        val matches = find.matches(m.text())
        val i = find.current
        if (i !in matches.indices) {
            findNext()
            return
        }
        editor?.replaceRange(matches[i].first, matches[i].last + 1, find.replacement)
        find.current = i - 1
        findNext()
    }

    fun replaceAll() {
        val m = activeModel ?: return
        val matches = find.matches(m.text())
        if (matches.isEmpty()) return
        // The matches are positions in the text as it is now: a snippet that is still being walked would
        // rewrite its mirrors between the edits and shift every later position (as it does for Format
        // Document, the walk ends before the batch; the text stays as it is).
        editor?.endSnippet()
        // Back to front so offsets stay valid.
        matches.asReversed().forEach { r -> editor?.replaceRange(r.first, r.last + 1, find.replacement) }
        message = "Replaced ${matches.size} occurrences"
        find.current = -1
    }

    // ----- search ----------------------------------------------------------

    /** The running search, cancelled when a newer one starts. */
    private var searchToken: SearchToken? = null
    private var searchGeneration = 0

    /** True while a search is running (the Search view shows progress). */
    var searching by mutableStateOf(false)
        private set

    /**
     * Runs the Search view's query. A newer query cancels the running search,
     * and results from an older one are dropped even if it finishes last (#9).
     */
    fun runSearch() {
        val q = searchQuery
        searchToken?.cancel()
        val generation = ++searchGeneration
        // System-picker (SAF) folders have no real path for ripgrep; the view explains that.
        if (!backend.supportsTextSearch) {
            searching = false
            return
        }
        if (q.isEmpty()) {
            searchToken = null
            searchResult = null
            searchError = null
            searching = false
            return
        }
        val token = SearchToken().also { searchToken = it }
        val regex = searchRegex
        val caseSensitive = searchCaseSensitive
        val wholeWord = searchWholeWord
        searching = true
        scope.launch {
            val r = withContext(io) {
                runCatching { backend.searchText(q, regex, caseSensitive, wholeWord, token) }
            }
            if (generation != searchGeneration) return@launch
            searching = false
            r.onSuccess {
                searchResult = it
                searchError = null
            }.onFailure {
                // A rejected query (a bad regex) must not leave the previous query's matches under its error.
                searchResult = null
                searchError = it.message ?: "Search failed"
            }
        }
    }

    // ----- views -------------------------------------------------------------

    fun showView(view: SideView) {
        if (sideBarVisible && activeView == view) {
            sideBarVisible = false
        } else {
            activeView = view
            sideBarVisible = true
        }
    }

    fun showPanel(tab: PanelTab) {
        if (panelVisible && panelTab == tab) {
            panelVisible = false
        } else {
            panelTab = tab
            panelVisible = true
            if (tab == PanelTab.Terminal) startTerminalIfNeeded()
        }
    }

    fun openPalette(mode: PaletteMode) {
        quickPick = null
        paletteQuery = mode.prefix
        paletteOpen = true
    }

    internal fun dismissQuickPick() {
        paletteOpen = false
        quickPick = null
    }

    fun showQuickPick(pick: QuickPick) {
        quickPick = pick
        paletteQuery = ""
        paletteOpen = true
    }

    /** Placeholder of the palette's input for the current mode. */
    fun palettePlaceholder(): String = quickPick?.placeholder ?: paletteMode().placeholder

    /** Esc: close the innermost overlay, then the find widget, then collapse the selection. */
    fun escape() {
        when {
            paletteOpen -> paletteOpen = false
            lsp.hoverPopup != null -> lsp.dismissHover()
            lsp.completionPopup != null -> lsp.dismissCompletion()
            sideBarVisible && !sideBarDocked -> sideBarVisible = false
            find.visible -> closeFind()
            else -> editor?.escape()
        }
    }

    fun paletteMode(): PaletteMode = when {
        quickPick != null -> PaletteMode.QuickPick
        paletteQuery.startsWith(">") -> PaletteMode.Commands
        paletteQuery.startsWith(":") -> PaletteMode.GotoLine
        paletteQuery.startsWith("@") -> PaletteMode.Symbols
        paletteQuery.startsWith("#") -> PaletteMode.WorkspaceSymbols
        else -> PaletteMode.Files
    }

    private fun runFromPalette(c: Command) {
        paletteOpen = false
        recordRecent(c.id)
        // Return the keyboard as the palette closes. A later server response must never steal
        // focus from a terminal or text field the user moved to while waiting for formatting.
        if (c.id == CommandIds.FORMAT && activeGroup.showsEditor) editorFocusPending = true
        c.run()
    }

    private fun recordRecent(id: String) {
        recentCommands.remove(id)
        recentCommands.add(0, id)
        while (recentCommands.size > MAX_RECENT) recentCommands.removeAt(recentCommands.lastIndex)
    }

    /** Palette rows for the current query. */
    fun paletteItems(fileHits: List<FileHit>, symbolHits: List<SymbolHit> = emptyList()): List<PaletteItem> {
        val mode = paletteMode()
        val q = paletteQuery.removePrefix(mode.prefix).trim()
        return when (mode) {
            PaletteMode.Commands -> {
                val enabled = commands.search(q).filter { it.enabled() }
                val recent = recentCommands.mapNotNull { id -> enabled.firstOrNull { it.id == id } }
                val ordered = if (q.isEmpty()) recent + enabled.filter { it !in recent } else enabled
                ordered.mapIndexed { i, c ->
                    PaletteItem(
                        label = c.title,
                        category = c.category,
                        detail = c.id,
                        keybinding = c.keybinding,
                        matches = fuzzyPositions(q, c.label).map { it - (c.label.length - c.title.length) }
                            .filter { it >= 0 },
                        section = when {
                            recent.isEmpty() -> null
                            i == 0 && c in recent -> "recently used"
                            i == recent.size && q.isEmpty() -> "other commands"
                            else -> null
                        },
                    ) { runFromPalette(c) }
                }
            }
            PaletteMode.GotoLine -> {
                val model = activeModel ?: return listOf(PaletteItem("Open a file first") {})
                val parts = q.split(':', limit = 2)
                val line = parts.first().trim().toIntOrNull()
                val column = if (parts.size == 1) 1 else parts[1].trim().toIntOrNull()
                if (line == null || line !in 1..model.lineCount) {
                    listOf(PaletteItem("Line 1–${model.lineCount} or line:column") {})
                } else {
                    val max = model.lineEnd(line - 1) - model.lineStart(line - 1) + 1
                    if (column == null || column !in 1..max) {
                        listOf(PaletteItem("Line $line · column 1–$max") {})
                    } else {
                        val label = if (parts.size == 1) "Go to line $line" else "Go to line $line, column $column"
                        listOf(PaletteItem(label) {
                            paletteOpen = false
                            if (activeModel === model && !model.isClosed) navigation.jumpToLine(line - 1, column - 1)
                        })
                    }
                }
            }
            PaletteMode.Symbols -> {
                // Go to Symbol in Editor: document order, the container as description.
                val symbols = activeSymbols()
                val rows = symbols.mapIndexedNotNull { i, s ->
                    val m = if (q.isEmpty()) emptyList() else fuzzyPositions(q, s.name)
                    if (q.isNotEmpty() && m.isEmpty()) return@mapIndexedNotNull null
                    PaletteItem(
                        label = s.name,
                        description = symbols.getOrNull(s.parent)?.name,
                        matches = m,
                        symbolKind = s.kind,
                    ) { revealSymbol(s) }
                }
                when {
                    activeModel == null -> listOf(PaletteItem("Open a file to go to its symbols") {})
                    symbols.isEmpty() -> listOf(PaletteItem("No editor symbols") {})
                    else -> rows.mapIndexed { i, r -> if (i == 0) r.copy(section = "symbols (${rows.size})") else r }
                }
            }
            PaletteMode.WorkspaceSymbols -> symbolHits.map { h ->
                // VS Code: name, then the container and file dimmed.
                PaletteItem(
                    label = h.name,
                    description = listOfNotNull(h.container, h.relPath).joinToString(" · "),
                    matches = h.positions,
                    symbolKind = h.kind,
                ) {
                    paletteOpen = false
                    openFile(h.path, preview = true, line = h.line)
                }
            }
            PaletteMode.QuickPick -> {
                val all = quickPick?.items?.invoke().orEmpty()
                if (q.isEmpty()) {
                    all
                } else {
                    // Keep the original order (VS Code doesn't re-sort a quick pick) and drop section headers.
                    all.mapNotNull { item ->
                        val m = fuzzyPositions(q, item.label)
                        if (m.isEmpty()) null else item.copy(matches = m, section = null)
                    }
                }
            }
            PaletteMode.Files -> {
                val source = backend
                val point = ProjectPosition.parse(q, source.root)
                fileHits.map { hit ->
                    val name = hit.relPath.substringAfterLast('/')
                    PaletteItem(
                        label = name,
                        description = point?.let { "${it.line}:${it.column}" },
                        detail = hit.relPath.substringBeforeLast('/', ""),
                        matches = fuzzyPositions(point?.relative?.substringAfterLast('/') ?: q, name),
                    ) {
                        paletteOpen = false
                        if (source === backend) {
                            if (point != null) navigation.openHit(hit, point) else openFile(hit.path, preview = true)
                        }
                    }
                }
            }
        }
    }

    // ----- keybindings -------------------------------------------------------

    /**
     * Whether the activity hands [event] to [onKeyEvent] before the focused view sees it: chords (Ctrl/Alt,
     * Escape, F-keys), and the completion list's keys while it is showing. An open context menu is modal and
     * takes every key, including printable ones, so the editor behind it (which may hold native focus after a
     * touch gesture) never sees them; only system keys such as Back and the volume keys pass through.
     */
    fun routesToKeybindings(event: KeyEvent): Boolean {
        if (contextMenu != null) return !event.isSystem
        val chord = event.isCtrlPressed || event.isAltPressed || event.keyCode == KeyEvent.KEYCODE_ESCAPE ||
            event.keyCode in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12
        val completionKey = !paletteOpen && lsp.completionPopup != null && event.keyCode in COMPLETION_KEYS
        return chord || completionKey
    }

    /** The activity's whole key path: keybindings and the modal menu first, the focused view otherwise. */
    fun dispatchKey(event: KeyEvent): Boolean = routesToKeybindings(event) && onKeyEvent(event)

    /** Global keybinding dispatch for hardware keyboards. */
    fun onKeyEvent(event: KeyEvent): Boolean {
        // The context menu is modal: it owns the keyboard, and no key reaches the workbench behind it.
        contextMenu?.let { menu ->
            // Only the plain key does what the menu says (Shift+Tab is the one modified key, going backwards). A chord such
            // as Ctrl+Enter or Alt+Tab is swallowed like any other key: it neither moves nor activates a row.
            val modified = event.isCtrlPressed || event.isAltPressed || event.isMetaPressed
            val plain = !modified && !event.isShiftPressed
            if (event.action == KeyEvent.ACTION_DOWN && !modified) when (event.keyCode) {
                KeyEvent.KEYCODE_ESCAPE -> contextMenu = null
                KeyEvent.KEYCODE_TAB -> menu.move(if (event.isShiftPressed) -1 else 1)
                KeyEvent.KEYCODE_DPAD_DOWN -> if (plain) menu.move(1)
                KeyEvent.KEYCODE_DPAD_UP -> if (plain) menu.move(-1)
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_CENTER ->
                    if (plain && event.repeatCount == 0) menu.activeItem()?.let { contextMenu = null; it.onClick() }
            }
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_ESCAPE && event.action == KeyEvent.ACTION_DOWN &&
            (paletteOpen || lsp.hoverPopup != null || lsp.completionPopup != null || find.visible || (sideBarVisible && !sideBarDocked))
        ) {
            escape()
            return true
        }
        if (!paletteOpen && !find.visible && !(sideBarVisible && !sideBarDocked) &&
            lsp.completionPopup != null && !event.isCtrlPressed && !event.isAltPressed &&
            onEditorKeyDown(event.keyCode, event)
        ) {
            return true
        }
        val cmd = commands.forKey(event, editorFocused) ?: return false
        if (!cmd.enabled()) return false
        cmd.run()
        return true
    }

    /** Intercepts navigation/accept keys inside the editor while LSP popups are showing. */
    fun onEditorKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return false
        val popup = lsp.completionPopup
        if (popup != null) {
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    lsp.moveCompletionSelection(-1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    lsp.moveCompletionSelection(1)
                    return true
                }
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (popup.filteredItems.isNotEmpty()) {
                        lsp.acceptCompletion()
                        return true
                    }
                    lsp.dismissCompletion()
                }
                KeyEvent.KEYCODE_TAB -> {
                    // On a choice stop Tab keeps the shown option and goes on to the next stop.
                    if (!event.isCtrlPressed && !popup.isChoice && popup.filteredItems.isNotEmpty()) {
                        if (editor?.snippetActive == true) {
                            // Tab and Shift+Tab walk the snippet's stops (Enter accepts a row): the stale rows go, the key goes on.
                            lsp.dismissCompletion()
                            return false
                        }
                        lsp.acceptCompletion()
                        return true
                    }
                }
                KeyEvent.KEYCODE_ESCAPE -> {
                    lsp.dismissCompletion()
                    return true
                }
            }
        }
        if (keyCode == KeyEvent.KEYCODE_ESCAPE && lsp.hoverPopup != null) {
            lsp.dismissHover()
            return true
        }
        return false
    }

    private fun registerCommands() {
        val r = commands
        fun cmd(
            id: String,
            title: String,
            category: String?,
            key: KeyChord? = null,
            enabled: () -> Boolean = { true },
            run: () -> Unit,
        ) = r.register(Command(id, title, category, key, enabled, run = run))
        val hasEditor = { activeModel != null }

        cmd(CommandIds.SHOW_COMMANDS, "Show All Commands", null, KeyChord.ctrl(KeyEvent.KEYCODE_P, shift = true)) {
            openPalette(PaletteMode.Commands)
        }
        cmd(CommandIds.QUICK_OPEN, "Go to File…", null, KeyChord.ctrl(KeyEvent.KEYCODE_P)) { openPalette(PaletteMode.Files) }
        cmd(CommandIds.OPEN_FOLDER, "Open Folder…", "File", enabled = { host != null }) { host?.pickFolder() }
        cmd(CommandIds.EXPLORER_NEW_FILE, "New File…", "File") { startNewFile() }
        cmd(CommandIds.WELCOME, "Welcome", "Help") { openWelcome() }
        cmd(CommandIds.CREDITS, "Credits and Licenses", "Help") { creditsVisible = true }
        cmd(CommandIds.SPLIT_EDITOR, "Split Editor", "View", KeyChord.ctrl(KeyEvent.KEYCODE_BACKSLASH), { canSplit && activeTab != null }) {
            splitEditor()
        }
        cmd(CommandIds.CLOSE_GROUP, "Close Editor Group", "View", enabled = { groups.size > 1 }) { closeActiveGroup() }
        cmd(CommandIds.FOCUS_FIRST_GROUP, "Focus First Editor Group", "View", KeyChord.ctrl(KeyEvent.KEYCODE_1)) { focusGroup(0) }
        cmd(CommandIds.FOCUS_SECOND_GROUP, "Focus Second Editor Group", "View", KeyChord.ctrl(KeyEvent.KEYCODE_2), { groups.size > 1 }) {
            focusGroup(1)
        }
        cmd(CommandIds.EXPLORER_NEW_FOLDER, "New Folder…", "File") { startNewFolder() }
        cmd(CommandIds.REFRESH_EXPLORER, "Refresh Explorer", "File") { refreshExplorer() }
        cmd(CommandIds.COLLAPSE_EXPLORER, "Collapse Folders in Explorer", "File") { collapseExplorer() }
        val hasFile = { activeTab?.kind == TabKind.File }
        cmd(CommandIds.REVEAL_IN_EXPLORER, "Reveal Active File in Explorer View", "File", enabled = hasFile) { revealActiveFile() }
        cmd(CommandIds.COPY_PATH, "Copy Path of Active File", "File", KeyChord(KeyEvent.KEYCODE_C, shift = true, alt = true), hasFile) {
            activeTab?.let { setClipboard(it.path) }
        }
        cmd(CommandIds.COPY_RELATIVE_PATH, "Copy Relative Path of Active File", "File", enabled = hasFile) {
            activeTab?.let { setClipboard(it.path.removePrefix(backend.root).trimStart('/')) }
        }
        cmd(
            CommandIds.COPY_INTO_PROJECTS,
            "Copy Folder into Ferride Projects",
            "File",
            enabled = { host != null && backend.kind == WorkspaceKind.SAF },
        ) { copyIntoProjects() }
        cmd(
            CommandIds.OPEN_FERRUX_HOME,
            "Open Ferrux Home…",
            "File",
            enabled = { host != null && ferrux is FerruxStatus.Ready },
        ) { openFerruxHome() }
        cmd(CommandIds.GO_BACK, "Go Back", "Go", KeyChord(KeyEvent.KEYCODE_DPAD_LEFT, alt = true), { navigation.canGoBack }) {
            navigation.back()
        }
        cmd(CommandIds.DEFINITION, "Go to Definition", "Go", KeyChord(KeyEvent.KEYCODE_F12), hasEditor) {
            lsp.navigate(references = false)
        }
        cmd(CommandIds.REFERENCES, "Find All References", "Go", KeyChord(KeyEvent.KEYCODE_F12, shift = true), hasEditor) {
            lsp.navigate(references = true)
        }
        cmd(CommandIds.LAST_EDIT, "Back to Last Edit", "Go", enabled = { lastEditedTab != null }) {
            lastEditedTab?.let(::resumeEditing)
        }
        cmd(CommandIds.GOTO_LINE, "Go to Line/Column…", "Go", KeyChord.ctrl(KeyEvent.KEYCODE_G), hasEditor) {
            openPalette(PaletteMode.GotoLine)
        }
        cmd(CommandIds.GOTO_SYMBOL, "Go to Symbol in Editor…", "Go", KeyChord.ctrl(KeyEvent.KEYCODE_O, shift = true), hasEditor) {
            openPalette(PaletteMode.Symbols)
        }
        cmd(CommandIds.SHOW_ALL_SYMBOLS, "Go to Symbol in Workspace…", "Go", KeyChord.ctrl(KeyEvent.KEYCODE_T)) {
            openPalette(PaletteMode.WorkspaceSymbols)
        }
        cmd(CommandIds.CHANGE_ENCODING, "Change File Encoding", null, enabled = { activeTab?.kind == TabKind.File }) {
            showQuickPick(encodingActionPick())
        }
        cmd(CommandIds.INSERT_SNIPPET, "Insert Snippet", "Snippets", enabled = hasEditor) {
            showQuickPick(snippetPick())
        }
        cmd(
            CommandIds.IMPORT_SNIPPETS,
            "Import Snippets File…",
            "Snippets",
            enabled = { pickSnippetsFile != null && snippetInstaller != null },
        ) { pickSnippetsFile?.invoke() }
        val isMarkdown = { activeTab?.kind == TabKind.File && activeModel?.language == "markdown" }
        cmd(CommandIds.MARKDOWN_PREVIEW, "Open Preview", "Markdown", KeyChord.ctrl(KeyEvent.KEYCODE_V, shift = true), isMarkdown) {
            openMarkdownPreview(toSide = false)
        }
        cmd(CommandIds.MARKDOWN_PREVIEW_SIDE, "Open Preview to the Side", "Markdown", enabled = isMarkdown) {
            openMarkdownPreview(toSide = true)
        }
        cmd(CommandIds.CHANGE_LANGUAGE_MODE, "Change Language Mode", null, enabled = hasEditor) {
            showQuickPick(languagePick())
        }
        cmd(CommandIds.SAVE, "Save", "File", KeyChord.ctrl(KeyEvent.KEYCODE_S), hasEditor) { save() }
        cmd(CommandIds.SAVE_ALL, "Save All", "File", KeyChord(KeyEvent.KEYCODE_S, ctrl = true, alt = true)) {
            // A document open in both groups is written once.
            val saved = mutableListOf<EditorModel>()
            for (t in allTabs.filter { it.dirty }) {
                val m = t.model
                if (m != null && saved.any { it === m }) continue
                if (m != null) saved += m
                save(t)
            }
        }
        cmd(CommandIds.CLOSE_EDITOR, "Close Editor", "View", KeyChord.ctrl(KeyEvent.KEYCODE_W), { activeTab != null }) {
            requestCloseTab(activeIndex)
        }
        cmd(CommandIds.NEXT_EDITOR, "Open Next Editor", "View", KeyChord.ctrl(KeyEvent.KEYCODE_PAGE_DOWN), { tabs.isNotEmpty() }) {
            selectTab((activeIndex + 1) % tabs.size)
        }
        cmd(CommandIds.PREVIOUS_EDITOR, "Open Previous Editor", "View", KeyChord.ctrl(KeyEvent.KEYCODE_PAGE_UP), { tabs.isNotEmpty() }) {
            selectTab((activeIndex - 1 + tabs.size) % tabs.size)
        }
        cmd(CommandIds.TOGGLE_SIDEBAR, "Toggle Primary Side Bar Visibility", "View", KeyChord.ctrl(KeyEvent.KEYCODE_B)) {
            sideBarVisible = !sideBarVisible
        }
        cmd(CommandIds.TOGGLE_PANEL, "Toggle Panel Visibility", "View", KeyChord.ctrl(KeyEvent.KEYCODE_J)) {
            panelVisible = !panelVisible
        }
        cmd(CommandIds.VIEW_EXPLORER, "Show Explorer", "View", KeyChord.ctrl(KeyEvent.KEYCODE_E, shift = true)) {
            showView(SideView.Explorer)
        }
        cmd(CommandIds.VIEW_SEARCH, "Show Search", "View", KeyChord.ctrl(KeyEvent.KEYCODE_F, shift = true)) {
            showView(SideView.Search)
        }
        cmd(CommandIds.VIEW_SCM, "Show Source Control", "View", KeyChord.ctrl(KeyEvent.KEYCODE_G, shift = true)) {
            showView(SideView.SourceControl)
        }
        cmd(CommandIds.VIEW_EXTENSIONS, "Show Extensions", "View", KeyChord.ctrl(KeyEvent.KEYCODE_X, shift = true)) {
            extensions.open()
        }
        cmd(CommandIds.INSTALL_VSIX, "Install from VSIX…", "Extensions", enabled = { extensions.picker != null }) {
            extensions.open()
            extensions.picker?.invoke()
        }
        cmd(CommandIds.VIEW_LANGUAGES, "Show Languages", "View") {
            showView(SideView.Languages)
        }
        cmd(CommandIds.VIEW_PROBLEMS, "Focus Problems", "View", KeyChord.ctrl(KeyEvent.KEYCODE_M, shift = true)) {
            showPanel(PanelTab.Problems)
        }
        cmd(CommandIds.VIEW_OUTPUT, "Toggle Output", "View", KeyChord.ctrl(KeyEvent.KEYCODE_U, shift = true)) {
            showPanel(PanelTab.Output)
        }
        cmd(CommandIds.TOGGLE_TERMINAL, "Toggle Terminal", "View", KeyChord.ctrl(KeyEvent.KEYCODE_GRAVE)) {
            showPanel(PanelTab.Terminal)
        }
        cmd(CommandIds.TERMINAL_TOOLS, "Terminal Tools", "View", enabled = {
            backend.kind == WorkspaceKind.FERRUX && ferrux is FerruxStatus.Ready && terminalLauncher != null
        }) {
            panelVisible = true
            panelTab = PanelTab.Terminal
            startTerminalIfNeeded()
            terminalToolsOpen = true
        }
        cmd(CommandIds.OPEN_SETTINGS, "Open Settings", "Preferences", KeyChord.ctrl(KeyEvent.KEYCODE_COMMA)) {
            openSettings()
        }
        cmd(CommandIds.OPEN_SETTINGS_JSON, "Open User Settings (JSON)", "Preferences") { openSettingsJson() }
        cmd(CommandIds.TOGGLE_THEME, "Toggle between Light/Dark Themes", "Preferences") {
            val next = if (colors.isDark) FerraStackDawn else FerraStackEmber
            updateSettings { it.copy(colorTheme = next.name, autoDetectColorScheme = false) }
        }
        // Text-editing chords only fire while the editor has focus, so Ctrl+C/V/X/A/Z
        // keep working normally in the palette, search box and settings fields.
        fun editCmd(id: String, title: String, category: String, key: KeyChord, inPalette: Boolean = true, run: () -> Unit) =
            r.register(Command(id, title, category, key, hasEditor, inPalette = inPalette, keyWhenEditorFocus = true, run = run))
        editCmd(CommandIds.UNDO, "Undo", "Edit", KeyChord.ctrl(KeyEvent.KEYCODE_Z)) { editor?.undo() }
        editCmd(CommandIds.REDO, "Redo", "Edit", KeyChord.ctrl(KeyEvent.KEYCODE_Y)) { editor?.redo() }
        editCmd("redo.alt", "Redo", "Edit", KeyChord.ctrl(KeyEvent.KEYCODE_Z, shift = true), inPalette = false) { editor?.redo() }
        editCmd(CommandIds.SELECT_ALL, "Select All", "Selection", KeyChord.ctrl(KeyEvent.KEYCODE_A)) { editor?.selectAll() }
        cmd(CommandIds.LOCAL_CHAT, "Open Local Chat", "Lomio") { assistant.open(this) }
        cmd(CommandIds.EXPLAIN_SELECTION, "Explain Selection…", "Lomio", enabled = hasFile) { previewExplanation() }
        editCmd(CommandIds.COPY, "Copy", "Edit", KeyChord.ctrl(KeyEvent.KEYCODE_C)) { editor?.copy() }
        editCmd(CommandIds.ADD_NEXT_MATCH, "Add Selection to Next Find Match", "Selection", KeyChord.ctrl(KeyEvent.KEYCODE_D)) {
            editor?.addSelectionToNextFindMatch()
        }
        editCmd(CommandIds.SELECT_HIGHLIGHTS, "Select All Occurrences of Find Match", "Selection", KeyChord.ctrl(KeyEvent.KEYCODE_L, shift = true)) {
            editor?.selectAllOccurrences()
        }
        editCmd(CommandIds.CURSOR_ABOVE, "Add Cursor Above", "Selection", KeyChord(KeyEvent.KEYCODE_DPAD_UP, ctrl = true, alt = true)) {
            editor?.insertCursor(above = true)
        }
        editCmd(CommandIds.CURSOR_BELOW, "Add Cursor Below", "Selection", KeyChord(KeyEvent.KEYCODE_DPAD_DOWN, ctrl = true, alt = true)) {
            editor?.insertCursor(above = false)
        }
        editCmd(CommandIds.CUT, "Cut", "Edit", KeyChord.ctrl(KeyEvent.KEYCODE_X)) { editor?.cut() }
        editCmd(CommandIds.PASTE, "Paste", "Edit", KeyChord.ctrl(KeyEvent.KEYCODE_V)) { editor?.paste() }
        editCmd(CommandIds.TRIGGER_SUGGEST, "Trigger Suggest", "Edit", KeyChord.ctrl(KeyEvent.KEYCODE_SPACE)) {
            lsp.triggerCompletion()
        }
        editCmd(CommandIds.SHOW_HOVER, "Show Hover", "Edit", KeyChord(KeyEvent.KEYCODE_I, ctrl = true, alt = true)) {
            lsp.requestHover()
        }
        cmd(CommandIds.FORMAT, "Format Document", null, KeyChord(KeyEvent.KEYCODE_F, shift = true, alt = true), hasEditor) {
            lsp.formatDocument()
        }
        cmd(
            CommandIds.RESTART_LSP,
            "Restart Language Server",
            "LSP",
            enabled = { ferrux is FerruxStatus.Ready && settings.lspEnabled },
        ) {
            lsp.restartActive(activeTab, allTabs)
        }
        cmd(CommandIds.FIND, "Find", "Edit", KeyChord.ctrl(KeyEvent.KEYCODE_F), hasEditor) { openFind(replace = false) }
        cmd(CommandIds.REPLACE, "Replace", "Edit", KeyChord.ctrl(KeyEvent.KEYCODE_H), hasEditor) { openFind(replace = true) }
        cmd(CommandIds.FIND_NEXT, "Find Next", "Edit", KeyChord(KeyEvent.KEYCODE_F3), { find.visible }) { findNext() }
        cmd(CommandIds.FIND_PREVIOUS, "Find Previous", "Edit", KeyChord(KeyEvent.KEYCODE_F3, shift = true), { find.visible }) {
            findNext(backwards = true)
        }
        cmd(CommandIds.TOGGLE_WORD_WRAP, "Toggle Word Wrap", "View", KeyChord(KeyEvent.KEYCODE_Z, alt = true)) {
            updateSettings { it.copy(wordWrap = !wordWrap) }
        }
        cmd(CommandIds.ZOOM_IN, "Increase Editor Font Size", "Editor", KeyChord.ctrl(KeyEvent.KEYCODE_EQUALS)) {
            updateSettings { it.copy(fontSize = (it.fontSize + 1).coerceAtMost(48)) }
        }
        cmd(CommandIds.ZOOM_OUT, "Decrease Editor Font Size", "Editor", KeyChord.ctrl(KeyEvent.KEYCODE_MINUS)) {
            updateSettings { it.copy(fontSize = (it.fontSize - 1).coerceAtLeast(6)) }
        }
    }

    // ----- file encoding (#15) ---------------------------------------------------------

    /** VS Code's first step: "Reopen with Encoding" or "Save with Encoding". */
    fun encodingActionPick(): QuickPick = QuickPick("Select Action") {
        listOf(
            PaletteItem("Reopen with Encoding") { showQuickPick(encodingPick(reopen = true)) },
            PaletteItem("Save with Encoding") { showQuickPick(encodingPick(reopen = false)) },
        )
    }

    /** Every encoding by label with its id; the current one is marked. */
    fun encodingPick(reopen: Boolean): QuickPick =
        QuickPick(if (reopen) "Select File Encoding to Reopen File" else "Select File Encoding to Save with") {
            val tab = activeTab
            val list = runCatching { backend.encodings() }.getOrDefault(emptyList())
            list.map { e ->
                PaletteItem(e.label, description = if (e.id == tab?.encoding) "${e.id} - Current" else e.id) {
                    paletteOpen = false
                    quickPick = null
                    if (tab != null) {
                        if (reopen) reopenWithEncoding(tab, e.id) else saveWithEncoding(tab, e.id, e.label)
                    }
                }
            }
        }

    /** Reloads a file decoded as [encoding] (refused while it has unsaved changes). */
    fun reopenWithEncoding(tab: EditorTab, encoding: String) {
        if (tab.dirty) {
            message = "Save or revert ${tab.name} before reopening it with another encoding"
            return
        }
        scope.launch {
            val r = withContext(io) {
                runCatching {
                    val opened = backend.openText(tab.path, encoding)
                    opened to backend.createModel(opened.text, tab.name)
                }
            }
            r.onFailure { message = it.message }.onSuccess { (opened, model) ->
                if (allTabs.none { it === tab }) return@onSuccess
                lsp.onTabClosed(tab)
                // Every group's tab on this document moves to the re-decoded one.
                for (group in groups) {
                    for (i in group.tabs.indices) {
                        val old = group.tabs[i]
                        if (old !== tab && (old.model == null || old.model !== tab.model)) continue
                        group.tabs[i] = EditorTab(old.path, model, old.kind).also {
                            it.preview = false
                            it.encoding = opened.encoding
                            it.encodingLabel = opened.encodingLabel
                        }
                    }
                }
                retire(tab.model)
                allTabs.firstOrNull { it.model === model }?.let { lsp.onTabOpened(it) }
                log("Reopened ${tab.name} with ${opened.encodingLabel}")
            }
        }
    }

    /** Switches the file's encoding and saves; the old one stays if the text can't be represented. */
    fun saveWithEncoding(tab: EditorTab, encoding: String, label: String) {
        val model = tab.model ?: return
        // Every tab on this document (a split shows it twice) saves in the new encoding.
        val sharing = allTabs.filter { it === tab || it.model === model }
        val previous = sharing.map { Triple(it, it.encoding, it.encodingLabel) }
        sharing.forEach {
            it.encoding = encoding
            it.encodingLabel = label
        }
        val savePoint = model.captureSavePoint()
        val text = model.text()
        scope.launch {
            val r = withContext(io) { runCatching { backend.writeText(tab.path, text, encoding) } }
            r.onSuccess {
                if (!model.isClosed) {
                    model.markSaved(savePoint)
                    allTabs.filter { it.model === model }.forEach { it.dirty = model.isDirty }
                }
                log("Saved ${tab.name} as $label")
            }.onFailure {
                previous.forEach { (t, e, l) ->
                    t.encoding = e
                    t.encodingLabel = l
                }
                message = it.message
            }
        }
    }

    // ----- snippets ---------------------------------------------------------------

    /**
     * Snippets for a language id (VS Code snippet JSON): the app reads the
     * built-in ones from assets and the user's from `files/snippets/` (see
     * [SnippetStore]); tests pass their own.
     */
    var snippetLoader: (String) -> List<Snippet> = { emptyList() }

    /** The clock behind `CURRENT_YEAR` and friends. */
    var snippetClock: () -> Calendar = { Calendar.getInstance() }

    /**
     * Installs a user snippets file for a language id and returns how many snippets it holds (set by the
     * app: [SnippetStore.install]). Null where user snippets can't be stored.
     */
    var snippetInstaller: ((language: String, json: String) -> Int)? = null

    /** Shows the system file picker for Snippets: Import Snippets File (set by the app); the file comes back to [importSnippets]. */
    var pickSnippetsFile: (() -> Unit)? = null

    /**
     * Installs the picked snippets file [fileName] with [text]. Its language is its name (`rust.json`,
     * `rust.code-snippets`) when that is a language id, else the active file's language. It replaces
     * the user's snippets of that language; a file that isn't a snippets file changes nothing.
     */
    fun importSnippets(fileName: String, text: String) {
        val install = snippetInstaller ?: run {
            message = "User snippets can't be imported here"
            return
        }
        val language = fileName.substringBefore('.').takeIf { Languages.get(it) != null }
            ?: activeModel?.language?.takeIf { Languages.get(it) != null }
        if (language == null) {
            message = "Name the file after its language (rust.json) or open a file of that language first"
            return
        }
        // Checking every entry (each body is expanded once) and writing the file is not main-thread work.
        scope.launch {
            withContext(io) { runCatching { install(language, text) } }
                .onSuccess { count ->
                    // A popup that is open keeps the rows it was built with: they go, the server's stay.
                    lsp.onSnippetsReplaced(language)
                    message = "Imported $count snippet${if (count == 1) "" else "s"} for ${Languages.displayName(language)}"
                    log("Imported $fileName as the $language snippets ($count)")
                }
                .onFailure { message = "Couldn't import $fileName: ${it.readableMessage()}" }
        }
    }

    /** The editor selected a snippet tab stop (see [LspManager.onSnippetStop]). */
    fun onSnippetStop(tab: EditorTab, start: Int, end: Int, choices: List<String>) =
        lsp.onSnippetStop(tab, start, end, choices)

    /** The snippets that apply to [tab]'s language, offered by prefix as the user types. */
    fun snippetsFor(tab: EditorTab?): List<Snippet> {
        val model = tab?.model?.takeIf { !it.isClosed && tab.kind == TabKind.File } ?: return emptyList()
        val language = model.language ?: Languages.PLAIN_TEXT_ID
        val own = runCatching { snippetLoader(language) }.getOrDefault(emptyList())
        return own + extensions.snippets(language)
    }

    /** Snippets: Insert Snippet — the active language's snippets by prefix and name. */
    fun snippetPick(): QuickPick = QuickPick("Select a snippet") {
        val tab = activeTab
        val model = tab?.model?.takeIf { !it.isClosed }
        val list = snippetsFor(tab)
        if (list.isEmpty()) {
            listOf(PaletteItem("No snippets for ${Languages.displayName(model?.language)}") {})
        } else {
            list.sortedBy { it.prefixes.firstOrNull() ?: it.name }.map { sn ->
                PaletteItem(
                    label = sn.prefixes.firstOrNull() ?: sn.name,
                    description = sn.description ?: sn.name,
                ) {
                    paletteOpen = false
                    quickPick = null
                    insertSnippet(sn)
                }
            }
        }
    }

    /**
     * Expands [snippet] for the active editor (indentation, tabs, variables)
     * and inserts it, selecting its first tab stop. It replaces the selection,
     * or the text from [replaceFrom] to the caret (the prefix just typed).
     */
    fun insertSnippet(snippet: Snippet, replaceFrom: Int? = null) {
        val tab = activeTab ?: return
        val model = tab.model?.takeIf { !it.isClosed } ?: return
        val sel = model.selection
        val start = if (replaceFrom != null) replaceFrom.coerceIn(0, sel.head) else sel.start
        val end = if (replaceFrom != null) sel.head else sel.end
        val line = model.lineOfOffset(start)
        val lineText = model.textRange(model.lineStart(line), model.lineEnd(line))
        val indent = lineText.takeWhile { it == ' ' || it == '\t' }
        val tabText = if (settings.insertSpaces) " ".repeat(settings.tabSize) else "\t"
        val selected = if (replaceFrom != null) "" else model.textRange(start, end)
        val column = (start - model.lineStart(line)).coerceIn(0, lineText.length)
        var wordStart = column
        while (wordStart > 0 && CompletionPopupState.isWordChar(lineText[wordStart - 1])) wordStart--
        var wordEnd = column
        while (wordEnd < lineText.length && CompletionPopupState.isWordChar(lineText[wordEnd])) wordEnd++
        val variables = snippetVariables(
            tab.name, tab.path, backend.root, backend.name, selected, lineText, line, snippetClock(),
            currentWord = lineText.substring(wordStart, wordEnd),
            clipboard = if (!snippet.fromExtension && "CLIPBOARD" in snippet.body) {
                runCatching { getClipboard() }.getOrNull().orEmpty()
            } else "",
            workspaceFolder = backend.root.takeIf { it.startsWith('/') }.orEmpty(),
        )
        // A body past the expansion limits is refused before anything is written: the document stays as it is.
        val expanded = runCatching { Snippets.expand(snippet.body, indent, tabText, variables) }
            .getOrElse {
                message = "Can't insert \"${snippet.name}\": ${it.readableMessage()}"
                lsp.dismissCompletion()
                return
            }
        val editor = editor
        if (editor != null) {
            model.selection = Sel(start, end)
            editor.insertSnippet(expanded)
        } else {
            // No editor view yet: insert the text and select the first stop (no Tab navigation).
            model.sealUndoGroup()
            val inserted = model.replace(start, end, expanded.text, false)
            model.sealUndoGroup()
            // The model may have converted line endings: place the stop on the text it holds.
            val offsets = snippetOffsets(expanded.text, model.textRange(start, inserted.coerceIn(start, model.length)))
            val first = expanded.stops.first().ranges.first()
            model.selection = Sel(start + offsets[first.first], start + offsets[first.last + 1])
            onEditorChanged(tab, true)
        }
    }

    /**
     * VS Code's "Select Language Mode" list: Auto Detect, then every language
     * by name with its id, the current one marked "Configured Language".
     */
    fun languagePick(): QuickPick = QuickPick("Select Language Mode") {
        val tab = activeTab
        val model = tab?.model?.takeIf { !it.isClosed }
        val current = model?.language ?: Languages.PLAIN_TEXT_ID
        fun choose(apply: (EditorModel) -> Unit) {
            paletteOpen = false
            quickPick = null
            if (model == null || model.isClosed) return
            apply(model)
            // Every tab on this document (a split shows it twice) redraws with the new mode.
            allTabs.filter { it === tab || it.model === model }.forEach { it.revision++ }
            lsp.onLanguageChanged(tab)
            log("Language mode of ${tab.name}: ${Languages.displayName(model.language)}")
        }
        val languages = (Languages.all.map { it.id to it.name } + (Languages.PLAIN_TEXT_ID to Languages.PLAIN_TEXT_NAME))
            .sortedBy { it.second.lowercase() }
        listOf(PaletteItem("Auto Detect") { choose { it.detectLanguage() } }) +
            languages.mapIndexed { i, (id, name) ->
                PaletteItem(
                    label = name,
                    description = if (id == current) "($id) - Configured Language" else "($id)",
                    section = if (i == 0) "languages (identifier)" else null,
                ) { choose { it.language = id.takeIf { id != Languages.PLAIN_TEXT_ID } } }
            }
    }

    companion object {
        const val SETTINGS_PATH = "ferride:settings"
        const val SETTINGS_JSON_PATH = "ferride:settings.json"
        const val WELCOME_PATH = "ferride:welcome"
        private const val MAX_RECENT_FOLDERS = 10
        const val MARKDOWN_PREVIEW_PREFIX = "ferride:preview:"
        const val MAX_GROUPS = 2
        private const val SYMBOL_CACHE_MAX = 4
        /** VS Code's compact breakpoint: below it an editor behaves like a phone's. */
        const val NARROW_PANE_DP = 600f
        private const val MAX_RECENT = 5
        private const val DEFAULT_TERMINAL_ROWS = 24
        private const val DEFAULT_TERMINAL_COLS = 80
        private val COMPLETION_KEYS = intArrayOf(
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_TAB,
        )
    }
}

/** `<parent>/<name>`, or `<name> 2`, `<name> 3`… if that already exists. */
fun uniqueDir(parent: String, name: String): String {
    val safe = name.replace('/', '_').ifBlank { "folder" }
    var candidate = java.io.File(parent, safe)
    var n = 2
    while (candidate.exists()) candidate = java.io.File(parent, "$safe ${n++}")
    return candidate.path
}
