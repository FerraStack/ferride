package dev.ferride.extensions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.ferride.editor.Snippet
import dev.ferride.workbench.TabKind
import dev.ferride.workbench.WorkbenchState
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ExtensionManager(
    private val state: WorkbenchState,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    root: File?,
    private val registry: OpenVsx = OpenVsx(),
) {
    private val store = root?.let(::ExtensionStore)
    private var request: Job? = null
    private var nextOffset: Int? = null

    var installed by mutableStateOf(emptyList<Pack>())
        private set
    val themes get() = installed.filter { it.enabled }.flatMap { it.themes }
    fun snippets(language: String) = installed.filter { it.enabled }.flatMap { it.snippets[language].orEmpty() }
    var visible by mutableStateOf(false)
        private set
    var picker: (() -> Unit)? = null
    var busy by mutableStateOf<String?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var category by mutableStateOf(Category.Themes)
        private set
    var query by mutableStateOf("")
        private set
    var results by mutableStateOf<List<Listing>?>(null)
        private set
    var preview by mutableStateOf<Candidate?>(null)
        private set
    var showInstalled by mutableStateOf(false)
        private set
    val hasMore get() = nextOffset != null

    private fun <T> operate(label: String, cancellable: Boolean = false, work: () -> T, done: (T) -> Unit) {
        if (busy != null) return
        error = null
        message = null
        busy = label
        val job = scope.launch {
            try {
                val data = withContext(io) { work() }
                done(data)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = when (e) {
                    is java.net.UnknownHostException, is java.net.ConnectException -> "Could not reach Open VSX. Check your connection or import a VSIX."
                    is java.net.SocketTimeoutException -> "Open VSX timed out. Try again."
                    is java.util.zip.ZipException -> "This is not a readable VSIX archive"
                    else -> e.message?.label(200)?.takeIf { it.isNotBlank() } ?: "Could not read this extension"
                }
            } finally {
                busy = null
                request = null
            }
        }
        if (cancellable && job.isActive) request = job
    }

    fun restore() {
        val disk = store ?: return
        operate("Reading extensions…", work = {
            val bad = mutableListOf<String>()
            val packs = disk.installed { bad += it }
            packs to bad
        }) { (packs, bad) ->
            replace(packs)
            if (bad.isNotEmpty()) error = "Could not load ${bad.joinToString().take(160)}"
        }
    }

    fun open() {
        state.paletteOpen = false
        if (!state.sideBarDocked) state.sideBarVisible = false
        visible = true
    }

    fun close() {
        request?.cancel()
        preview = null
        visible = false
    }

    fun tab(installed: Boolean) {
        if (busy != null) return
        preview = null
        message = null
        error = null
        showInstalled = installed
    }

    fun filters(type: Category, text: String) {
        if (busy != null) return
        query = text.take(100)
        category = type
        results = null
        nextOffset = null
        error = null
        message = null
    }

    fun search(more: Boolean = false) {
        val text = query
        val type = category
        val offset = if (more) nextOffset ?: return else 0
        operate("Searching Open VSX…", true, { registry.search(type, text, offset) }) { page ->
            results = ((if (more) results.orEmpty() else emptyList()) + page.entries).distinctBy { it.release.id }
            nextOffset = if (offset < 180) page.moreAt else null
        }
    }

    fun review(item: Listing) {
        operate("Checking ${item.title}…", true, { registry.preview(item) }) { preview = it }
    }

    fun importLocal(stream: () -> InputStream?) {
        open()
        operate("Reading VSIX…", true, {
            val bytes = checkNotNull(stream()) { "Could not open the selected file" }
                .use { it.readLimited(MAX_VSIX_BYTES, "Choose a VSIX file of up to 8 MiB") }
            Vsix.read(bytes)
        }) { preview = it }
    }

    fun dismissPreview() {
        if (busy == null) {
            preview = null
            error = null
        }
    }

    private fun replace(newList: List<Pack>) {
        val old = installed
        val before = themes
        installed = newList
        (old + installed).flatMap { it.snippets.keys }.distinct().forEach(state.lsp::onSnippetsReplaced)
        val current = state.settings.colorTheme
        if (before.any { it.name == current } && themes.none { it.name == current }) {
            state.updateSettings { it.copy(colorTheme = "", autoDetectColorScheme = true) }
        }
    }

    fun install() {
        val candidate = preview ?: return
        val pack = candidate.pack
        operate("Installing…", work = { checkNotNull(store).install(candidate) }) {
            replace(listOf(pack) + installed.filterNot { it.id == pack.id })
            preview = null
            showInstalled = true
            message = "Installed ${pack.title}"
        }
    }

    fun enable(pack: Pack) {
        operate("Updating…", work = { checkNotNull(store).enable(pack.id, !pack.enabled) }) {
            replace(installed.map { if (it.id == pack.id) it.copy(enabled = !pack.enabled) else it })
        }
    }

    fun remove(pack: Pack) {
        operate("Removing…", work = { checkNotNull(store).remove(pack.id) }) {
            replace(installed.filterNot { it.id == pack.id })
            message = "Removed ${pack.title}"
        }
    }

    /** A downloaded template must still belong to the exact active, installed pack. */
    fun insertionFile(pack: Pack, snippet: Snippet): String? {
        if (busy != null || !snippet.fromExtension || !pack.enabled || installed.none { it === pack }) return null
        val tab = state.activeTab?.takeIf { it.kind == TabKind.File } ?: return null
        val model = tab.model?.takeUnless { it.isClosed } ?: return null
        val language = model.language ?: dev.ferride.workbench.Languages.PLAIN_TEXT_ID
        if (!model.selection.isEmpty || snippet !in pack.snippets[language].orEmpty()) return null
        return tab.name
    }

    fun insert(pack: Pack, snippet: Snippet) {
        if (insertionFile(pack, snippet) == null) return
        close()
        state.insertSnippet(snippet)
        state.editorFocusPending = true
    }

    fun applyTheme(name: String) {
        if (themes.none { it.name == name }) return
        state.updateSettings { it.copy(colorTheme = name, autoDetectColorScheme = false) }
        if (state.colors.name == name) close() else error = state.message ?: "Could not apply this theme"
    }
}
