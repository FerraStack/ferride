package dev.ferride

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings as AndroidSettings
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import dev.ferride.core.WorkspaceKind
import dev.ferride.host.FerruxConnector
import dev.ferride.scm.KeystoreCredentialStore
import dev.ferride.scm.RustScmProvider
import dev.ferride.storage.SafDocumentTree
import dev.ferride.storage.StoragePaths
import dev.ferride.theme.VsCodeTheme
import dev.ferride.ui.FerrideWorkbench
import dev.ferride.ui.paintColdStartWindow
import dev.ferride.ui.workbenchChrome
import dev.ferride.workbench.RecentFolder
import dev.ferride.workbench.RustLspLauncher
import dev.ferride.workbench.RustTerminalLauncher
import dev.ferride.workbench.RustWorkspaceBackend
import dev.ferride.workbench.SampleProject
import dev.ferride.workbench.SettingsStore
import dev.ferride.ui.routeKeyEvent
import dev.ferride.workbench.SnippetStore
import dev.ferride.workbench.userSnippetWriter
import dev.ferride.workbench.WorkbenchState
import dev.ferride.workbench.WorkspaceBackend
import dev.ferride.workbench.WorkspaceHost
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

class FerrideViewModel(app: Application) : AndroidViewModel(app) {
    // Load libferride_ffi via TerminalNative before any UniFFI/native object initializes.
    @Suppress("unused")
    private val nativeLoadError = FerruxConnector.ensureNativeLoaded()
    private val connector = FerruxConnector(app).apply { register() }

    private val settingsFile = File(app.filesDir, "settings.json")

    /** User themes: VS Code `*-color-theme.json` files dropped into `files/themes/`. */
    private val userThemes = File(app.filesDir, "themes").listFiles { f -> f.extension == "json" }.orEmpty()
        .sortedBy { it.name }
        .mapNotNull { f -> runCatching { VsCodeTheme.parse(f.readText(), f.nameWithoutExtension) }.getOrNull() }

    private val settingsStore = object : SettingsStore {
        override fun read(): String? = settingsFile.takeIf { it.exists() }?.readText()
        override fun write(text: String) {
            // Atomic replace so a crash mid-write can't truncate the user's settings.
            val tmp = File(settingsFile.parentFile, "settings.json.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(settingsFile)) error("couldn't replace settings.json")
        }
    }

    private val prefs = app.getSharedPreferences("workspace", Context.MODE_PRIVATE)
    private val projectsDir = File(app.filesDir, "projects")

    /** Set by the activity: launches the system folder picker. */
    var pickFolderRequest: (() -> Unit)? = null

    /** The picked snippets file (Snippets: Import Snippets File): its name and text, read off the main thread. */
    fun importSnippetsFile(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val read = runCatching {
                val resolver = getApplication<Application>().contentResolver
                val name = resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                    ?: uri.lastPathSegment.orEmpty()
                val bytes = resolver.openInputStream(uri)?.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    while (true) {
                        val n = input.read(chunk)
                        if (n < 0) break
                        out.write(chunk, 0, n)
                        check(out.size() <= MAX_SNIPPETS_FILE) { "the file is larger than ${MAX_SNIPPETS_FILE / 1024} KB" }
                    }
                    out.toByteArray()
                } ?: error("couldn't open the file")
                name to bytes.toString(Charsets.UTF_8)
            }
            withContext(Dispatchers.Main) {
                read.onSuccess { (name, text) -> state.importSnippets(name, text) }
                    .onFailure { state.message = "Couldn't read the snippets file: ${it.message}" }
            }
        }
    }

    private val host = object : WorkspaceHost {
        override val projectsDir: String = this@FerrideViewModel.projectsDir.absolutePath
        override fun pickFolder() {
            if (BuildConfig.ALL_FILES_ACCESS && !Environment.isExternalStorageManager()) {
                state.message = "Tip: run \"Allow Access to All Files\" so folders in device storage get Git and fast search."
            }
            pickFolderRequest?.invoke()
        }
        override fun openLocal(path: String): WorkspaceBackend = RustWorkspaceBackend.open(path)
        override fun openFerruxHome(): WorkspaceBackend? {
            val (home, tree) = runBlocking { connector.openHomeTree() } ?: return null
            return RustWorkspaceBackend.openFerruxTree(home, tree)
        }

        override fun openFerruxProject(path: String): WorkspaceBackend? {
            val (root, tree) = runBlocking { connector.openHomeTree(path) } ?: return null
            return RustWorkspaceBackend.openFerruxTree(root, tree, root.substringAfterLast('/'))
        }

        override fun openRecent(recent: RecentFolder): WorkspaceBackend = when (recent.kind) {
            WorkspaceKind.SAF -> {
                val uri = Uri.parse(recent.root)
                check(getApplication<Application>().contentResolver.persistedUriPermissions.any { it.uri == uri }) {
                    "access to this folder was revoked"
                }
                backendFor(uri)
            }
            WorkspaceKind.FERRUX -> openFerruxHome() ?: error("Ferrux is not connected")
            else -> RustWorkspaceBackend.open(recent.root)
        }

        override fun loadRecents(): List<RecentFolder> = runCatching {
            val arr = org.json.JSONArray(prefs.getString(KEY_RECENTS, "[]"))
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                RecentFolder(WorkspaceKind.valueOf(o.getString("kind")), o.getString("root"), o.getString("name"))
            }
        }.getOrDefault(emptyList())

        override fun saveRecents(recents: List<RecentFolder>) {
            val arr = org.json.JSONArray()
            recents.forEach { r ->
                arr.put(org.json.JSONObject().put("kind", r.kind.name).put("root", r.root).put("name", r.name))
            }
            prefs.edit().putString(KEY_RECENTS, arr.toString()).apply()
        }
    }

    // The last local folder reopens directly; the sample project otherwise.
    private val last: String? = prefs.getString(KEY_LAST, null)
    private val restoredLocal: WorkspaceBackend? = last?.removePrefix("path:")?.takeIf { last.startsWith("path:") }
        ?.let { runCatching { RustWorkspaceBackend.open(it) }.getOrNull() }

    /** Built-in snippets from the assets, the user's from `files/snippets/<language>.json`. */
    private val snippets = SnippetStore(
        builtIn = { file -> runCatching { app.assets.open("snippets/$file.json").bufferedReader().use { it.readText() } }.getOrNull() },
        user = { language -> File(app.filesDir, "snippets/$language.json").takeIf { it.isFile }?.readText() },
        onError = { file, message -> Log.w("Ferride", "Ignoring $file: $message") },
        writeUser = userSnippetWriter(File(app.filesDir, "snippets")),
    )

    val state: WorkbenchState = WorkbenchState(
        backend = restoredLocal ?: RustWorkspaceBackend.open(SampleProject.seed(projectsDir).absolutePath),
        scope = viewModelScope,
        io = Dispatchers.IO,
        settingsStore = settingsStore,
        extraThemes = userThemes,
        extensionRoot = File(app.noBackupFilesDir, "extensions"),
        host = host,
        scmProvider = RustScmProvider,
        credentialStore = KeystoreCredentialStore(app),
        terminalLauncher = RustTerminalLauncher,
        lspLauncher = RustLspLauncher,
    ).also {
        connector.onStatusChanged = { it.refreshFerruxStatus() }
        connector.setWorkspaceOpen(true)
        it.onWorkspaceOpened = ::remember
        it.scm.projectsDir = projectsDir.absolutePath
        it.snippetLoader = snippets::forLanguage
        it.snippetInstaller = snippets::install
        it.extensions.restore()
        it.start(openFirst = if (restoredLocal == null) "src/main.rs" else null, showWelcome = true)
    }

    init {
        // A system-picker folder needs its persisted grant; reopen it off the main thread.
        val saf = last?.removePrefix("saf:")?.takeIf { last.startsWith("saf:") }?.let(Uri::parse)
        if (saf != null && app.contentResolver.persistedUriPermissions.any { it.uri == saf }) openFolder(saf)
    }

    fun onForeground(visible: Boolean) {
        connector.setVisible(visible)
    }

    /** Result of the system folder picker (or a restored grant). */
    fun openFolder(uri: Uri) {
        val resolver = getApplication<Application>().contentResolver
        runCatching {
            resolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        viewModelScope.launch {
            val backend = withContext(Dispatchers.IO) { runCatching { backendFor(uri) } }
            backend.onSuccess { state.openWorkspace(it) }
                .onFailure { state.message = "Couldn't open the folder: ${it.message}" }
        }
    }

    /** foss + all-files access + a folder in device storage → a real path; anything else → SAF. */
    private fun backendFor(uri: Uri): WorkspaceBackend {
        val docId = DocumentsContract.getTreeDocumentId(uri)
        if (BuildConfig.ALL_FILES_ACCESS && Environment.isExternalStorageManager()) {
            val path = StoragePaths.treeUriToPath(uri.authority, docId)
            if (path != null && File(path).isDirectory) return RustWorkspaceBackend.open(path)
        }
        val tree = SafDocumentTree(getApplication<Application>().contentResolver, uri)
        return RustWorkspaceBackend.openSaf(uri.toString(), tree)
    }

    private fun remember(backend: WorkspaceBackend) {
        val value = when (backend.kind) {
            WorkspaceKind.LOCAL -> "path:${backend.root}"
            WorkspaceKind.SAF -> "saf:${backend.root}"
            WorkspaceKind.FERRUX -> return
        }
        prefs.edit().putString(KEY_LAST, value).apply()
    }

    override fun onCleared() {
        state.closeLspNow()
        state.closeTerminalNow()
        connector.close()
        super.onCleared()
    }

    companion object {
        private const val KEY_LAST = "last"
        private const val KEY_RECENTS = "recents"
        private const val MAX_SNIPPETS_FILE = 1024 * 1024
    }
}

class MainActivity : ComponentActivity() {
    private val vm: FerrideViewModel by viewModels()

    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.openFolder(uri)
    }

    private val snippetsPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importSnippetsFile(uri)
    }

    private val vsixPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri?.scheme == "content") {
            val resolver = applicationContext.contentResolver
            vm.state.extensions.importLocal { resolver.openInputStream(uri) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        // Seed the saved theme before Compose instead of painting a default-theme frame first.
        vm.state.systemDark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
            Configuration.UI_MODE_NIGHT_YES
        val chrome = workbenchChrome(vm.state.colors.activityBarBackground)
        paintColdStartWindow(window, chrome)
        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) = vm.onForeground(true)
                override fun onStop(owner: LifecycleOwner) = vm.onForeground(false)
            },
        )
        vm.pickFolderRequest = { folderPicker.launch(null) }
        vm.state.pickSnippetsFile = { snippetsPicker.launch(arrayOf("*/*")) }
        vm.state.extensions.picker = { vsixPicker.launch(arrayOf("*/*")) }
        if (BuildConfig.ALL_FILES_ACCESS) {
            vm.state.commands.register(
                dev.ferride.workbench.Command(
                    id = "ferride.storage.allowAllFiles",
                    title = "Allow Access to All Files",
                    category = "Ferride",
                    enabled = { !Environment.isExternalStorageManager() },
                ) {
                    startActivity(
                        Intent(AndroidSettings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")),
                    )
                },
            )
        }
        setContent {
            val dark = isSystemInDarkTheme()
            SideEffect { vm.state.systemDark = dark }
            FerrideWorkbench(vm.state)
        }
    }

    override fun onDestroy() {
        vm.pickFolderRequest = null
        vm.state.pickSnippetsFile = null
        vm.state.extensions.picker = null
        super.onDestroy()
    }

    /** VS Code keybindings for hardware keyboards go through the command registry first. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        routeKeyEvent(vm.state, event) { super.dispatchKeyEvent(event) }
}
