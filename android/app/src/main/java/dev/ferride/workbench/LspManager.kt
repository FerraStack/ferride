package dev.ferride.workbench

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.ferride.core.EnvEntry
import dev.ferride.core.FerruxStatus
import dev.ferride.core.LspCancellation
import dev.ferride.core.LspCompletion
import dev.ferride.core.LspDiagnostic
import dev.ferride.core.LspListener
import dev.ferride.core.LspLocation
import dev.ferride.core.LspQuickFix
import dev.ferride.core.LspSession
import dev.ferride.core.LspTextEdit
import dev.ferride.core.WorkspaceKind
import dev.ferride.editor.EditorModel
import dev.ferride.editor.Sel
import dev.ferride.editor.Snippet
import java.io.Closeable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Server-initiated LSP callbacks dispatched from Rust's reader thread. */
interface LspCallbacks {
    fun onDiagnostics(path: String, version: Int?, diagnostics: List<Diagnostic>)
    fun onMessage(level: Int, message: String, show: Boolean)
    fun onClosed()
}

/** Cancellable token for blocking LSP requests (`completion`, `hover`, `formatting`). */
interface LspCancellationToken {
    fun cancel()
}

/** Active language server session over stdio pipes or socket fds. */
interface LspSessionHandle : Closeable {
    fun initialize(rootPath: String?): String
    fun didOpen(path: String, languageId: String, version: Int, text: String)
    fun didChangeFull(path: String, version: Int, text: String)
    fun didChangeDocument(path: String, version: Int, model: EditorModel): Boolean
    fun didSave(path: String, text: String)
    fun didClose(path: String)
    fun completion(path: String, line: Int, column: Int, cancel: LspCancellationToken?): List<LspCompletion>
    fun hover(path: String, line: Int, column: Int, cancel: LspCancellationToken?): String?
    fun locations(path: String, line: Int, column: Int, references: Boolean, cancel: LspCancellationToken): List<LspLocation>?
    fun formatting(path: String, tabSize: Int, insertSpaces: Boolean, cancel: LspCancellationToken?): List<LspTextEdit>
    fun quickFixes(path: String, version: Int, context: String, cancel: LspCancellationToken): List<LspQuickFix>
    fun supportsFormatting(): Boolean
    fun completionTriggerCharacters(): List<String>
    fun shutdown()
    fun isClosed(): Boolean
    override fun close()
}

/** Spawns language server sessions (backed by Rust's [LspSession] in production, fake in tests). */
interface LspLauncher {
    fun spawn(argv: List<String>, env: Map<String, String>, cwd: String?, callbacks: LspCallbacks): LspSessionHandle
    fun newCancellation(): LspCancellationToken
}

object RustLspLauncher : LspLauncher {
    override fun spawn(argv: List<String>, env: Map<String, String>, cwd: String?, callbacks: LspCallbacks): LspSessionHandle {
        val entries = env.map { (k, v) -> EnvEntry(k, v) }
        val listener = object : LspListener {
            override fun onDiagnostics(path: String, version: Int?, diagnostics: List<LspDiagnostic>) {
                val mapped = diagnostics.map { d ->
                    Diagnostic(
                        line = d.startLine,
                        startColumn = d.startColumn,
                        endLine = d.endLine,
                        endColumn = d.endColumn,
                        severity = d.severity,
                        message = d.message,
                        source = d.source,
                        code = d.code,
                        lspContext = d.context,
                        documentVersion = version,
                    )
                }
                callbacks.onDiagnostics(path, version, mapped)
            }

            override fun onMessage(level: Int, message: String, show: Boolean) {
                callbacks.onMessage(level, message, show)
            }

            override fun onClosed() {
                callbacks.onClosed()
            }
        }
        val session = LspSession.spawn(argv, entries, cwd, listener)
        return object : LspSessionHandle {
            override fun initialize(rootPath: String?): String = session.initialize(rootPath)
            override fun didOpen(path: String, languageId: String, version: Int, text: String) =
                session.didOpen(path, languageId, version, text)

            override fun didChangeFull(path: String, version: Int, text: String) =
                session.didChangeFull(path, version, text)

            override fun didChangeDocument(path: String, version: Int, model: EditorModel): Boolean {
                val doc = model.nativeDocument ?: run {
                    session.didChangeFull(path, version, model.text())
                    return false
                }
                return session.didChangeDocument(path, version, doc)
            }

            override fun didSave(path: String, text: String) = session.didSave(path, text)
            override fun didClose(path: String) = session.didClose(path)

            override fun completion(path: String, line: Int, column: Int, cancel: LspCancellationToken?): List<LspCompletion> =
                session.completion(path, line, column, (cancel as? RustCancellationToken)?.token)

            override fun hover(path: String, line: Int, column: Int, cancel: LspCancellationToken?): String? =
                session.hover(path, line, column, (cancel as? RustCancellationToken)?.token)

            override fun locations(
                path: String,
                line: Int,
                column: Int,
                references: Boolean,
                cancel: LspCancellationToken,
            ): List<LspLocation>? = session.locations(path, line, column, references, (cancel as RustCancellationToken).token)

            override fun formatting(
                path: String,
                tabSize: Int,
                insertSpaces: Boolean,
                cancel: LspCancellationToken?,
            ): List<LspTextEdit> = session.formatting(path, tabSize, insertSpaces, (cancel as? RustCancellationToken)?.token)

            override fun quickFixes(path: String, version: Int, context: String, cancel: LspCancellationToken): List<LspQuickFix> =
                session.quickFixes(path, version, context, (cancel as RustCancellationToken).token)

            override fun supportsFormatting(): Boolean = session.supportsFormatting()
            override fun completionTriggerCharacters(): List<String> = session.completionTriggerCharacters()
            override fun shutdown() = session.shutdown()
            override fun isClosed(): Boolean = session.isClosed()
            override fun close() = session.close()
        }
    }

    override fun newCancellation(): LspCancellationToken = RustCancellationToken(LspCancellation())

    private class RustCancellationToken(val token: LspCancellation) : LspCancellationToken {
        override fun cancel() = token.cancel()
    }
}

sealed interface LspServerStatus {
    data object Stopped : LspServerStatus
    data object Starting : LspServerStatus
    data class Ready(val serverName: String) : LspServerStatus
    data class Unavailable(val reason: String) : LspServerStatus
}

data class LspServerSpec(
    val key: String,
    val displayName: String,
    val commands: List<List<String>>,
)

/** One row of the completion popup: a language-server item, a snippet or a choice of a snippet's tab stop. */
data class CompletionEntry(
    val label: String,
    val detail: String?,
    val insertText: String,
    /** Set for a snippet row: accepting it expands the snippet (tab stops, placeholders). */
    val snippet: Snippet? = null,
    /**
     * For a snippet row typed past a word boundary (`fenced codeblock`): how many characters before the
     * caret are the typed part of its prefix, which accepting replaces. Null: the word at the caret.
     */
    val typedLength: Int? = null,
)

data class CompletionPopupState(
    val path: String,
    val anchorOffset: Int,
    val caretOffset: Int,
    val prefix: String,
    val items: List<LspCompletion>,
    val selectedIndex: Int = 0,
    val loading: Boolean = false,
    /** The language's snippets, offered next to the server's items by their prefixes. */
    val snippets: List<Snippet> = emptyList(),
    /** The text of the caret's line before the caret (capped): snippet prefixes may contain spaces and punctuation. */
    val linePrefix: String = "",
    /** The options of a snippet's `${1|a,b|}` stop: the popup then lists exactly these, replacing the selected stop. */
    val choices: List<String> = emptyList(),
) {
    /** Whether this lists the options of a snippet choice stop rather than completions. */
    val isChoice: Boolean get() = choices.isNotEmpty()

    /**
     * The rows to show. A snippet whose prefix is exactly what was typed comes first; then (as before)
     * prefix, substring and fuzzy matches, server items before snippets in each group.
     */
    val filteredItems: List<CompletionEntry>
        get() = ranked().map { it.first }

    private fun ranked(): List<Pair<CompletionEntry, Int>> {
        if (isChoice) {
            // A blank option (a space) would show as an empty row.
            return choices.map { CompletionEntry(it.ifBlank { BLANK_CHOICE }, CHOICE_LABEL, it) to RANK_STARTS }
        }
        val all = items.map { CompletionEntry(it.label, it.detail, it.insertText) } +
            snippets.flatMap { sn ->
                sn.prefixes.map { CompletionEntry(it, "$SNIPPET_LABEL: ${sn.description ?: sn.name}", sn.body, sn, typedLength(it)) }
            }
        val q = prefix.trim()
        if (q.isEmpty() && linePrefix.isEmpty()) return all.map { it to RANK_STARTS }
        return all.mapNotNull { e ->
            val rank = when {
                e.snippet != null && e.typedLength != null ->
                    if (e.typedLength == e.label.length) RANK_EXACT else RANK_STARTS
                e.snippet != null && e.label.equals(q, ignoreCase = true) -> RANK_EXACT
                e.label.startsWith(q, ignoreCase = true) -> RANK_STARTS
                e.label.contains(q, ignoreCase = true) -> RANK_CONTAINS
                fuzzyScore(q, e.label) != null -> RANK_FUZZY
                else -> null
            }
            rank?.let { e to it }
        }.sortedBy { it.second } // stable: the order within a group is the order of the lists
    }

    /**
     * How much of [snippetPrefix] is what the line ends with, or null: a snippet prefix may hold spaces and
     * punctuation (`fenced codeblock`), which the word at the caret doesn't cover. Never starts mid-word.
     * A prefix longer than [MAX_SNIPPET_PREFIX] (an import refuses those; a hand-edited file can still hold
     * one) is never matched here: the window of [linePrefix] is one character longer than the longest
     * prefix, so the character before a match is always seen and a typed prefix is replaced whole. Such a
     * row is the word-at-the-caret kind (null), which replaces the whole word.
     */
    private fun typedLength(snippetPrefix: String): Int? {
        if (snippetPrefix.length > MAX_SNIPPET_PREFIX) return null
        for (k in minOf(snippetPrefix.length, linePrefix.length) downTo 1) {
            if (!linePrefix.regionMatches(linePrefix.length - k, snippetPrefix, 0, k, ignoreCase = true)) continue
            val before = linePrefix.getOrNull(linePrefix.length - k - 1)
            if (before != null && isWordChar(before) && isWordChar(snippetPrefix[0])) continue
            return k
        }
        return null
    }

    /** Whether some row starts with what was typed (a fuzzy or substring match alone doesn't count). */
    fun hasPrefixMatch(): Boolean = ranked().any { it.second <= RANK_STARTS }

    /** Whether a snippet row matches what the line ends with past a word boundary. */
    fun hasSpanningSnippet(): Boolean = filteredItems.any { it.snippet != null && it.typedLength != null }

    companion object {
        /** What a snippet row's detail starts with: the text that tells it from a server item. */
        const val SNIPPET_LABEL = "Snippet"

        /** What a choice row's detail says. */
        const val CHOICE_LABEL = "Choice"
        private const val BLANK_CHOICE = "(space)"
        private const val RANK_EXACT = 0
        private const val RANK_STARTS = 1
        private const val RANK_CONTAINS = 2
        private const val RANK_FUZZY = 3

        /**
         * The longest snippet prefix (UTF-16 units) matched past a word boundary; the import refuses longer
         * ones (`MAX_PREFIX` of the snippets crate: keep the two equal).
         */
        const val MAX_SNIPPET_PREFIX = 64

        /** One more than [MAX_SNIPPET_PREFIX]: the character before the longest prefix is in the window too. */
        private const val MAX_LINE_PREFIX = MAX_SNIPPET_PREFIX + 1

        fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_'

        /** [model]'s text of the line before [caret] (capped), for [linePrefix]. */
        fun linePrefixOf(model: EditorModel, caret: Int): String {
            val lineStart = model.lineStart(model.lineOfOffset(caret))
            return model.textRange(maxOf(lineStart, caret - MAX_LINE_PREFIX), caret)
        }
    }
}

data class HoverPopupState(
    val path: String,
    val offset: Int,
    val text: String,
)

/**
 * Coordinates LSP server lifecycles, document synchronization, diagnostics,
 * completion, hover and formatting across [WorkbenchState].
 */
class LspManager(
    private val state: WorkbenchState,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val launcher: LspLauncher?,
) {
    private data class OpenDoc(
        val path: String,
        val serverKey: String,
        val languageId: String,
    )

    private class ServerSlot(
        val spec: LspServerSpec,
        @Volatile var generation: Int,
        val channel: Channel<suspend () -> Unit>,
        val stopped: CompletableDeferred<Unit> = CompletableDeferred(),
        var worker: Job? = null,
        @Volatile var session: LspSessionHandle? = null,
        @Volatile var triggerChars: Set<String> = emptySet(),
        @Volatile var supportsFormatting: Boolean = false,
        @Volatile var declarationReferences: Boolean = false,
    )

    val statuses = mutableStateMapOf<String, LspServerStatus>()
    var completionPopup by mutableStateOf<CompletionPopupState?>(null)
        private set
    var hoverPopup by mutableStateOf<HoverPopupState?>(null)
        private set
    var lspRevision by mutableIntStateOf(0)
        private set

    private val slots = LinkedHashMap<String, ServerSlot>()
    private val openDocs = LinkedHashMap<String, OpenDoc>()
    private val changeJobs = LinkedHashMap<String, Job>()

    private var completionCancel: LspCancellationToken? = null
    private var completionGen = 0
    private var hoverCancel: LspCancellationToken? = null
    private var hoverGen = 0
    private var locationsCancel: LspCancellationToken? = null
    private var locationsGen = 0
    private var locationsSelection: Sel? = null
    internal var navigationProgress by mutableStateOf<String?>(null)
        private set
    private var formatCancel: LspCancellationToken? = null
    private var formatGen = 0
    private var nextGeneration = 1
    private val paused = mutableSetOf<String>()
    private val retried = mutableSetOf<String>()
    /** Each open file's length at the last edit, to tell typing from deleting. */
    private val lastLengths = HashMap<String, Int>()
    private var suppressSnippetSuggest = false

    fun serverSpecFor(languageId: String?): LspServerSpec? {
        if (languageId.isNullOrBlank() || languageId == Languages.PLAIN_TEXT_ID) return null
        val custom = state.settings.lspServers[languageId]?.takeIf { it.isNotEmpty() }
        if (custom != null) {
            return LspServerSpec(
                key = "custom:$languageId:${custom.joinToString("\u0000")}",
                displayName = custom.first(),
                commands = listOf(custom),
            )
        }
        val info = Languages.get(languageId) ?: return null
        if (info.serverCommands.isEmpty()) return null
        return LspServerSpec(key = info.server, displayName = info.server, commands = info.serverCommands)
    }

    fun statusForLanguage(languageId: String?): LspServerStatus {
        val spec = serverSpecFor(languageId) ?: return LspServerStatus.Stopped
        return statuses[spec.key] ?: LspServerStatus.Stopped
    }

    fun statusSummary(tab: EditorTab?): String {
        if (!state.settings.lspEnabled) return "disabled"
        if (state.ferrux !is FerruxStatus.Ready || launcher == null) return "off"
        if (!isEligibleTab(tab)) return "off"
        val spec = serverSpecFor(tab?.model?.takeIf { !it.isClosed }?.language) ?: return "off"
        return when (val s = statuses[spec.key]) {
            LspServerStatus.Starting -> "starting…"
            is LspServerStatus.Ready -> s.serverName.ifBlank { spec.displayName }
            is LspServerStatus.Unavailable -> "unavailable"
            LspServerStatus.Stopped, null -> "off"
        }
    }

    fun isEligibleTab(tab: EditorTab?): Boolean =
        tab != null && tab.kind == TabKind.File && tab.path.startsWith('/')

    private fun canRun(): Boolean =
        launcher != null && state.settings.lspEnabled && state.ferrux is FerruxStatus.Ready

    fun onTabOpened(tab: EditorTab) {
        tab.model?.takeIf { !it.isClosed }?.let { lastLengths[tab.path] = it.length }
        if (!canRun() || !isEligibleTab(tab)) return
        val model = tab.model?.takeIf { !it.isClosed } ?: return
        val lang = model.language ?: return
        val spec = serverSpecFor(lang) ?: return
        if (spec.key in paused || statuses[spec.key] is LspServerStatus.Unavailable) return

        val prev = openDocs[tab.path]
        if (prev != null && prev.serverKey == spec.key && prev.languageId == lang) return
        if (prev != null) closeTrackedDoc(tab.path, model)

        openTrackedDoc(tab, model, lang, spec)
    }

    fun onTabClosed(tab: EditorTab) {
        cancelNavigation()
        lastLengths.remove(tab.path)
        if (completionPopup?.path == tab.path) dismissCompletion()
        if (hoverPopup?.path == tab.path) dismissHover()
        closeTrackedDoc(tab.path, tab.model)
    }

    fun onLanguageChanged(tab: EditorTab) {
        if (!isEligibleTab(tab)) return
        val model = tab.model?.takeIf { !it.isClosed } ?: return
        val newLang = model.language
        val newSpec = serverSpecFor(newLang)
        val prev = openDocs[tab.path]
        if (prev?.languageId == newLang && prev?.serverKey == newSpec?.key) return

        if (prev != null) closeTrackedDoc(tab.path, model)
        if (canRun() && newLang != null && newSpec != null && newSpec.key !in paused &&
            statuses[newSpec.key] !is LspServerStatus.Unavailable
        ) {
            openTrackedDoc(tab, model, newLang, newSpec)
        }
    }

    fun onEditorChanged(tab: EditorTab, contentChanged: Boolean) {
        val model = tab.model?.takeIf { !it.isClosed }
        if (state.activeTab === tab && locationsSelection != null &&
            (contentChanged || model?.selection != locationsSelection)
        ) cancelNavigation()
        // A suggestion is inserted at one place: with several cursors none is offered, so that Enter and Tab
        // act at every cursor.
        val severalCursors = model != null && model.selections.size > 1
        if (!contentChanged) {
            if (severalCursors) dismissCompletion()
            hoverPopup?.let { if (it.path == tab.path && model?.selection?.head != it.offset) dismissHover() }
            completionPopup?.let { popup ->
                if (popup.path == tab.path && model != null) {
                    val sel = model.selection
                    val caret = sel.head
                    if (caret < popup.anchorOffset || caret > popup.caretOffset + 64) {
                        dismissCompletion()
                    } else if (popup.isChoice) {
                        // The options belong to one selected stop.
                        if (sel.start != popup.anchorOffset || sel.end != popup.caretOffset) dismissCompletion()
                    } else if (popup.snippets.isNotEmpty() && (!sel.isEmpty || caret != popup.caretOffset)) {
                        // A snippet row replaces the text from its prefix to the caret: a caret that moved on its
                        // own leaves that text unknown, so the snippet rows go. The server's rows stay (they are
                        // valid anywhere in the window above), and a popup without a snippet row is left as it is.
                        if (popup.filteredItems.any { it.snippet != null }) withoutSnippetRows(popup)
                    }
                }
            }
            return
        }

        dismissHover()
        if (model == null) {
            dismissCompletion()
            return
        }

        val doc = if (canRun() && isEligibleTab(tab)) openDocs[tab.path] else null
        if (doc != null) {
            scheduleDidChange(tab, doc)
        }

        val caret = model.selection.head
        val grew = model.length > (lastLengths[tab.path] ?: model.length)
        lastLengths[tab.path] = model.length
        if (severalCursors) {
            dismissCompletion()
            return
        }
        val popup = completionPopup
        if (popup != null && popup.path == tab.path) {
            if (caret < popup.anchorOffset || popup.isChoice) {
                dismissCompletion()
            } else {
                val typedPrefix = model.textRange(popup.anchorOffset, caret)
                var next = popup.copy(
                    caretOffset = caret,
                    prefix = typedPrefix,
                    linePrefix = CompletionPopupState.linePrefixOf(model, caret),
                    selectedIndex = 0,
                )
                if (typedPrefix.any { !isWordChar(it) }) {
                    // Past a word boundary only a snippet whose prefix holds it ("fenced codeblock") goes on.
                    next = next.copy(items = emptyList(), loading = false)
                    if (next.hasSpanningSnippet()) {
                        // The server's request was for the word before the boundary: its answer is stale.
                        retireServerRequest()
                        completionPopup = next
                    } else {
                        dismissCompletion()
                    }
                } else if (next.items.isEmpty() && !next.loading && !next.hasPrefixMatch()) {
                    // A popup of snippets alone closes once no snippet prefix starts with what was typed.
                    dismissCompletion()
                } else {
                    completionPopup = next
                }
            }
        } else if (grew && !suppressSnippetSuggest) {
            suggestSnippets(tab, model)
        }

        if (doc != null && caret > 0) {
            val slot = slots[doc.serverKey]
            val lastChar = model.textRange(caret - 1, caret)
            if (slot != null && lastChar in slot.triggerChars) {
                triggerCompletion(tab)
            }
        }
    }

    /**
     * While typing a word that starts a snippet prefix, offers the language's
     * snippets (no language server needed). Only typing opens it: a selection
     * (a snippet's placeholder), a deletion or an accepted completion doesn't.
     */
    private fun suggestSnippets(tab: EditorTab, model: EditorModel) {
        if (!model.selection.isEmpty) return
        // Typing into a snippet's placeholder is editing it, not starting a word: Tab must reach the next stop.
        if (state.editor?.snippetActive == true) return
        val caret = model.selection.head
        if (caret == 0) return
        val last = model.textRange(caret - 1, caret).first()
        if (last.isWhitespace()) return
        val snippets = state.snippetsFor(tab)
        if (snippets.isEmpty()) return
        val linePrefix = CompletionPopupState.linePrefixOf(model, caret)
        if (!isWordChar(last)) {
            // A prefix made of punctuation (`->`, `#!`): offered while what the line ends with starts one
            // of them, from where that text starts. Punctuation that starts none of them opens nothing.
            val probe = CompletionPopupState(tab.path, caret, caret, "", emptyList(), snippets = snippets, linePrefix = linePrefix)
            val typed = probe.filteredItems.mapNotNull { it.typedLength }.maxOrNull() ?: return
            val anchor = (caret - typed).coerceAtLeast(0)
            completionPopup = probe.copy(anchorOffset = anchor, prefix = model.textRange(anchor, caret))
            return
        }
        val anchor = wordStartBefore(model, caret)
        val next = CompletionPopupState(
            path = tab.path,
            anchorOffset = anchor,
            caretOffset = caret,
            prefix = model.textRange(anchor, caret),
            items = emptyList(),
            snippets = snippets,
            linePrefix = linePrefix,
        )
        if (next.hasPrefixMatch()) completionPopup = next
    }

    fun onSaved(tab: EditorTab, savedText: String) {
        if (!canRun() || !isEligibleTab(tab)) return
        val doc = openDocs[tab.path] ?: return
        val slot = slots[doc.serverKey] ?: return
        flushDidChange(tab, doc, slot)
        enqueue(slot) { session ->
            runCatching { session.didSave(tab.path, savedText) }
        }
    }

    fun syncEnvironment(tabs: List<EditorTab>) {
        if (!canRun()) {
            closeAll()
            return
        }
        // Close docs whose language/override spec changed or no longer eligible.
        val byPath = tabs.associateBy { it.path }
        for ((path, tracked) in openDocs.toList()) {
            val tab = byPath[path]
            val model = tab?.model?.takeIf { !it.isClosed }
            val spec = if (tab != null && isEligibleTab(tab)) serverSpecFor(model?.language) else null
            if (tab == null || model == null || spec == null || spec.key != tracked.serverKey || model.language != tracked.languageId) {
                closeTrackedDoc(path, model)
            }
        }
        // A custom command can be replaced while the previous process is still
        // initializing. Retire the old key, retaining servers shared by other languages.
        val ids = Languages.all.map { it.id } + state.settings.lspServers.keys
        val valid = ids.mapNotNull { serverSpecFor(it)?.key }.toSet()
        (statuses.keys.toSet() - valid).forEach { key ->
            stopServerKey(key)
            statuses.remove(key)
            paused.remove(key)
            retried.remove(key)
        }
        tabs.forEach { onTabOpened(it) }
    }

    fun restartLanguage(languageId: String?, tabs: List<EditorTab>) {
        val spec = serverSpecFor(languageId) ?: return
        stopServerKey(spec.key)
        statuses.remove(spec.key)
        paused.remove(spec.key)
        retried.remove(spec.key)
        if (!canRun()) return
        // Start from Languages also probes a server before a file of its type
        // has been opened. Subsequent tabs reuse this session.
        getOrCreateSlot(spec)
        tabs.forEach(::onTabOpened)
    }

    fun stopLanguage(languageId: String?) {
        val spec = serverSpecFor(languageId) ?: return
        paused.add(spec.key)
        stopServerKey(spec.key)
    }

    fun restartActive(tab: EditorTab?, tabs: List<EditorTab>) {
        val lang = tab?.model?.takeIf { !it.isClosed }?.language
        if (lang != null) {
            restartLanguage(lang, tabs)
        } else {
            val keys = slots.keys.toList()
            keys.forEach { stopServerKey(it) }
            paused.clear()
            retried.clear()
            statuses.clear()
            syncEnvironment(tabs)
        }
    }

    fun triggerCompletion(tab: EditorTab? = state.activeTab) {
        val active = tab ?: return
        if (active.kind != TabKind.File) return
        val model = active.model?.takeIf { !it.isClosed } ?: return
        if (model.selections.size > 1) return
        val snippets = state.snippetsFor(active)
        val doc = if (canRun() && isEligibleTab(active)) ensureTracked(active, model) else null
        val slot = doc?.let { slots[it.serverKey] }

        val caret = model.selection.head
        val anchor = wordStartBefore(model, caret)
        val prefix = model.textRange(anchor, caret)
        if (doc == null || slot == null) {
            // No language server for this file: the snippets alone.
            val popup = CompletionPopupState(
                active.path, anchor, caret, prefix, emptyList(),
                snippets = snippets, linePrefix = CompletionPopupState.linePrefixOf(model, caret),
            )
            if (popup.filteredItems.isNotEmpty()) completionPopup = popup
            return
        }
        val line = model.lineOfOffset(caret)
        val col = caret - model.lineStart(line)

        completionCancel?.cancel()
        val cancel = launcher?.newCancellation()
        completionCancel = cancel
        val gen = ++completionGen

        val existing = completionPopup?.takeIf { it.path == active.path && it.anchorOffset == anchor }
        completionPopup = CompletionPopupState(
            path = active.path,
            anchorOffset = anchor,
            caretOffset = caret,
            prefix = prefix,
            items = existing?.items.orEmpty(),
            selectedIndex = 0,
            loading = true,
            snippets = snippets,
            linePrefix = CompletionPopupState.linePrefixOf(model, caret),
        )

        val barrier = flushAndBarrier(active, doc, slot)
        scope.launch {
            val result = withContext(io) {
                runCatching {
                    val session = barrier.await() ?: return@runCatching emptyList()
                    session.completion(active.path, line, col, cancel)
                }
            }
            if (gen != completionGen) return@launch
            result.onSuccess { items ->
                val currentModel = model.takeIf { !it.isClosed }
                val currentCaret = currentModel?.selection?.head ?: caret
                if (state.activeTab !== active || currentCaret < anchor) {
                    dismissCompletion()
                    return@onSuccess
                }
                val latestPrefix = currentModel?.textRange(anchor, currentCaret) ?: prefix
                val next = CompletionPopupState(
                    path = active.path,
                    anchorOffset = anchor,
                    caretOffset = currentCaret,
                    prefix = latestPrefix,
                    items = items,
                    selectedIndex = 0,
                    loading = false,
                    // The list as it is now: an import may have replaced it while the server was answering.
                    snippets = state.snippetsFor(active),
                    linePrefix = currentModel?.let { CompletionPopupState.linePrefixOf(it, currentCaret) }.orEmpty(),
                )
                if (latestPrefix.any { !isWordChar(it) }) {
                    // Typed past a word boundary while the server was answering: its items are for the old
                    // word, but a snippet whose prefix holds the boundary ("fenced codeblock") stays valid.
                    val snippetsOnly = next.copy(items = emptyList())
                    if (snippetsOnly.hasSpanningSnippet()) completionPopup = snippetsOnly else dismissCompletion()
                } else if (items.isEmpty() && next.filteredItems.isEmpty()) {
                    dismissCompletion()
                } else {
                    completionPopup = next
                }
            }.onFailure {
                val current = completionPopup
                if (current == null || (current.items.isEmpty() && current.filteredItems.isEmpty())) dismissCompletion()
                else completionPopup = current.copy(loading = false)
            }
        }
    }

    fun moveCompletionSelection(delta: Int) {
        val popup = completionPopup ?: return
        val list = popup.filteredItems
        if (list.isEmpty()) return
        val next = (popup.selectedIndex + delta).mod(list.size)
        completionPopup = popup.copy(selectedIndex = next)
    }

    /**
     * A snippet tab stop was selected: lists its options (`${1|a,b|}`) to pick from, replacing the
     * selected text. No [choices] means no choice stop is selected: a choice popup goes away.
     */
    fun onSnippetStop(tab: EditorTab, start: Int, end: Int, choices: List<String>) {
        val options = choices.distinct()
        if (options.isEmpty()) {
            if (completionPopup?.isChoice == true) dismissCompletion()
            return
        }
        val model = tab.model?.takeIf { !it.isClosed } ?: return
        if (state.activeTab !== tab || start < 0 || end > model.length) return
        val shown = model.textRange(start, end)
        // A request for suggestions that is still out was made for the text before this stop: its reply
        // would replace these options with items for another place, so it is retired first.
        retireServerRequest()
        completionPopup = CompletionPopupState(
            path = tab.path,
            anchorOffset = start,
            caretOffset = end,
            prefix = shown,
            items = emptyList(),
            selectedIndex = options.indexOf(shown).coerceAtLeast(0),
            choices = options,
        )
    }

    fun acceptCompletion(item: CompletionEntry? = null): Boolean {
        val popup = completionPopup ?: return false
        val filtered = popup.filteredItems
        val chosen = item ?: filtered.getOrNull(popup.selectedIndex) ?: filtered.firstOrNull()
        if (chosen == null) {
            dismissCompletion()
            return false
        }
        // The popup belongs to the focused group's editor; the file may also be open in the other group.
        val tab = state.activeTab?.takeIf { it.path == popup.path } ?: state.allTabs.firstOrNull { it.path == popup.path } ?: return false
        val model = tab.model?.takeIf { !it.isClosed } ?: return false
        val sel = model.selection
        val end = sel.head.coerceIn(popup.anchorOffset, model.length)
        var start = popup.anchorOffset.coerceIn(0, end)
        // A snippet or choice row replaces text that was valid when the popup last saw the caret: if the
        // selection has moved on since, that text isn't what the row was offered for.
        val stale = when {
            popup.isChoice -> sel.start != popup.anchorOffset || sel.end != popup.caretOffset
            // A row of a snippet list that was replaced since (an import) is not offered any more.
            chosen.snippet != null ->
                !sel.isEmpty || sel.head != popup.caretOffset || chosen.snippet !in state.snippetsFor(tab)
            else -> false
        }
        if (stale) {
            dismissCompletion()
            return false
        }
        chosen.typedLength?.let { start = (end - it).coerceAtLeast(0) }
        dismissCompletion()
        // The edit below reports a change: it must not open a new snippet popup.
        suppressSnippetSuggest = true
        try {
            val snippet = chosen.snippet
            if (snippet != null) {
                if (state.activeTab !== tab) return false
                state.insertSnippet(snippet, replaceFrom = start)
                return true
            }
            val editor = state.editor
            if (editor != null && state.activeTab === tab) {
                editor.replaceRange(start, end, chosen.insertText)
            } else {
                model.sealUndoGroup()
                val newPos = model.replace(start, end, chosen.insertText, false)
                model.selection = Sel.caret(newPos)
                model.sealUndoGroup()
                state.onEditorChanged(tab, true)
            }
        } finally {
            suppressSnippetSuggest = false
        }
        return true
    }

    /** Test seam: shows a completion list without a language server behind it. */
    internal fun showCompletionForTest(popup: CompletionPopupState) {
        completionPopup = popup
    }

    /** Test seam: shows a hover card without a language server behind it. */
    internal fun showHoverForTest(popup: HoverPopupState) {
        hoverPopup = popup
    }

    fun dismissCompletion() {
        retireServerRequest()
        completionPopup = null
    }

    /** Takes the snippet rows out of [popup]: the server's rows stay, and a popup left with none closes. */
    private fun withoutSnippetRows(popup: CompletionPopupState) {
        val rest = popup.copy(snippets = emptyList(), selectedIndex = 0)
        if (rest.filteredItems.isEmpty() && !rest.loading) dismissCompletion() else completionPopup = rest
    }

    /**
     * The user's snippets of [language] were replaced (an import): an open popup of a file in that language
     * holds rows of the old list, which would still expand. They go; the server's rows and the popups of
     * other languages and a popup built from the list now installed are left as they are. A request that
     * is still out is answered with the new list ([triggerCompletion] reads it when the answer comes).
     */
    fun onSnippetsReplaced(language: String) {
        val popup = completionPopup ?: return
        if (popup.snippets.isEmpty() && popup.filteredItems.none { it.snippet != null }) return
        val tab = state.tabs.firstOrNull { it.path == popup.path } ?: return
        if ((tab.model?.language ?: Languages.PLAIN_TEXT_ID) != language) return
        // The notification can come after a server answer that already read the new list (the two
        // continuations run in either order): a popup built from the current list is not stale.
        if (popup.snippets == state.snippetsFor(tab)) return
        withoutSnippetRows(popup)
    }

    /** Drops the server's pending completion request: its answer, when it comes, is ignored. */
    private fun retireServerRequest() {
        completionGen++
        completionCancel?.cancel()
        completionCancel = null
    }

    internal fun cancelNavigation() {
        locationsGen++
        locationsCancel?.cancel()
        locationsCancel = null
        locationsSelection = null
        navigationProgress = null
    }

    /** Never follow a reply after a different editor, workspace, cursor, or server took over. */
    fun navigate(references: Boolean) {
        dismissHover()
        dismissCompletion()
        cancelNavigation()
        val tab = state.activeTab ?: return
        val model = tab.model?.takeUnless { it.isClosed } ?: return
        val doc = if (canRun() && isEligibleTab(tab)) ensureTracked(tab, model) else null
        val slot = doc?.let { slots[it.serverKey] }
        if (doc == null || slot == null) {
            state.message = "Open a project in Ferrux and start a server under Languages."
            return
        }
        val path = tab.path
        val version = model.version
        val selection = model.selection
        val line = model.lineOfOffset(selection.start)
        val column = selection.start - model.lineStart(line)
        val cancel = launcher?.newCancellation() ?: return
        val gen = locationsGen
        locationsCancel = cancel
        locationsSelection = selection
        val label = if (references) "references" else "definitions"
        val barrier = flushAndBarrier(tab, doc, slot)
        fun current(): Boolean =
            locationsGen == gen && canRun() && state.activeTab === tab && tab.path == path &&
                tab.model === model && !model.isClosed && model.version == version && model.selection == selection &&
                openDocs[path] === doc && slots[doc.serverKey] === slot
        scope.launch {
            val progress = launch {
                delay(350)
                if (current()) navigationProgress = "Finding $label…"
            }
            val hits = try {
                val session = withTimeoutOrNull(15_000) { barrier.await() }
                if (!current()) return@launch
                if (session == null) {
                    state.message = "Language server is unavailable. Check Languages."
                    return@launch
                }
                // fwcd's references implementation starts at a declaration.
                // At a call site passing the original cursor can return usages
                // of the containing function instead of the intended callee.
                val declaration = if (references && slot.declarationReferences) {
                    withContext(io) { session.locations(path, line, column, false, cancel) }?.singleOrNull()
                } else null
                if (!current()) return@launch
                when {
                    declaration == null -> withContext(io) { session.locations(path, line, column, references, cancel) }
                    !declaration.inside(state.backend.root) -> emptyList()
                    else -> withContext(io) {
                        session.locations(declaration.path, declaration.startLine, declaration.startColumn, true, cancel)
                    }?.let { listOf(declaration) + it }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (current()) {
                    state.log("[LSP ${slot.spec.displayName}] $label failed: ${e.message}")
                    state.message = "Could not find $label. See Output."
                }
                return@launch
            } finally {
                progress.cancel()
                if (locationsGen == gen) {
                    locationsCancel = null
                    locationsSelection = null
                    navigationProgress = null
                }
            }
            if (!current() || state.paletteOpen) return@launch
            if (hits == null) {
                state.message = "This server does not support $label."
                return@launch
            }
            val root = state.backend.root
            val rows = hits.take(500).filter { it.inside(root) }.distinct()
            when {
                rows.isEmpty() -> state.message = "No $label found in this project."
                !references && rows.size == 1 -> state.navigation.visit(rows.single(), ::current)
                else -> {
                    val title = if (hits.size > 500) "Showing up to 500 $label" else "Select a result · $label (${rows.size})"
                    state.showQuickPick(QuickPick(title) {
                        rows.map { row ->
                            PaletteItem(
                                label = "${row.path.removePrefix(root).trimStart('/')}:${row.startLine + 1}:${row.startColumn + 1}",
                            ) {
                                state.dismissQuickPick()
                                if (current()) state.navigation.visit(row, ::current)
                                else state.message = "The editor changed. Request $label again."
                            }
                        }
                    })
                }
            }
        }
    }

    fun requestHover(tab: EditorTab? = state.activeTab) {
        if (!canRun() || !isEligibleTab(tab)) {
            state.message = "Hover requires an active language server (Ferrux)"
            return
        }
        val active = tab ?: return
        val model = active.model?.takeIf { !it.isClosed } ?: return
        val doc = ensureTracked(active, model) ?: run {
            state.message = "No language server configured for ${Languages.displayName(model.language)}"
            return
        }
        val slot = slots[doc.serverKey] ?: return

        val offset = model.selection.head
        val line = model.lineOfOffset(offset)
        val col = offset - model.lineStart(line)

        hoverCancel?.cancel()
        val cancel = launcher?.newCancellation()
        hoverCancel = cancel
        val gen = ++hoverGen

        val barrier = flushAndBarrier(active, doc, slot)
        scope.launch {
            val result = withContext(io) {
                runCatching {
                    val session = barrier.await() ?: return@runCatching null
                    session.hover(active.path, line, col, cancel)
                }
            }
            if (gen != hoverGen) return@launch
            result.onSuccess { text ->
                val clean = text?.trim()?.takeIf { it.isNotEmpty() }
                if (clean != null && state.activeTab === active && active.model === model &&
                    !model.isClosed && model.selection.head == offset && openDocs[active.path] === doc
                ) {
                    hoverPopup = HoverPopupState(active.path, offset, clean)
                } else {
                    hoverPopup = null
                }
            }.onFailure { err ->
                state.log("[LSP ${slot.spec.displayName}] hover failed: ${err.message}")
            }
        }
    }

    fun dismissHover() {
        hoverGen++
        hoverCancel?.cancel()
        hoverCancel = null
        hoverPopup = null
    }

    /** Only a running server may answer. Dismissing the sheet cancels queued and in-flight work. */
    internal fun requestQuickFixes(
        tab: EditorTab,
        problem: Diagnostic,
        deliver: (List<FixPreview>) -> Unit,
    ): (() -> Unit)? {
        val context = problem.lspContext ?: return null
        val model = tab.model?.takeUnless { it.isClosed } ?: return null
        val version = model.version
        val path = tab.path
        val doc = openDocs[path] ?: return null
        val slot = slots[doc.serverKey] ?: return null
        fun current(): Boolean = canRun() && state.activeTab === tab && tab.path == path && tab.model === model &&
            !model.isClosed && model.version == version && problem.isCurrentFor(model) &&
            openDocs[path] === doc && slots[doc.serverKey] === slot && problem in state.diagnostics[path].orEmpty()

        if (!current() || slot.session == null || problem.serverGeneration != slot.generation) return null
        val cancel = launcher?.newCancellation() ?: return null
        val barrier = flushAndBarrier(tab, doc, slot)
        val job = scope.launch {
            val fixes = try {
                val session = withTimeoutOrNull(3000) { barrier.await() }
                if (session != null && current()) {
                    withContext(io) { session.quickFixes(path, version.toInt(), context, cancel) }
                } else emptyList()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.log("[LSP ${slot.spec.displayName}] Quick fix unavailable: ${e.message}")
                emptyList()
            }
            deliver(if (current()) fixes.mapNotNull { it.previewIn(tab) } else emptyList())
        }
        return {
            cancel.cancel()
            job.cancel()
        }
    }

    fun formatDocument(tab: EditorTab? = state.activeTab) {
        val active = tab ?: return
        val model = active.model?.takeIf { !it.isClosed } ?: return
        if (!state.settings.lspEnabled) {
            state.message = "LSP is disabled in Settings"
            return
        }
        if (!canRun()) {
            state.message = "Formatting needs a language server (requires Ferrux)"
            return
        }
        if (!isEligibleTab(active)) {
            state.message = "Formatting requires a file with a real path"
            return
        }
        val doc = ensureTracked(active, model) ?: run {
            state.message = "No language server configured for ${Languages.displayName(model.language)}"
            return
        }
        val slot = slots[doc.serverKey] ?: return

        formatCancel?.cancel()
        val cancel = launcher?.newCancellation()
        formatCancel = cancel
        val gen = ++formatGen
        val startVersion = model.version
        val tabSize = state.settings.tabSize
        val insertSpaces = state.settings.insertSpaces

        val barrier = flushAndBarrier(active, doc, slot)
        scope.launch {
            val result = withContext(io) {
                runCatching {
                    val session = barrier.await() ?: error("Language server unavailable")
                    if (!session.supportsFormatting()) {
                        error("${slot.spec.displayName} does not support document formatting")
                    }
                    session.formatting(active.path, tabSize, insertSpaces, cancel)
                }
            }
            if (gen != formatGen) return@launch
            result.onSuccess { edits ->
                if (model.isClosed || model.version != startVersion || openDocs[active.path] !== doc) return@onSuccess
                if (edits.isEmpty()) return@onSuccess
                applyFormattingEdits(active, model, edits)
            }.onFailure { err ->
                state.message = err.message ?: "Formatting failed"
                state.log("[LSP ${slot.spec.displayName}] formatting failed: ${err.message}")
            }
        }
    }

    private fun applyFormattingEdits(tab: EditorTab, model: EditorModel, edits: List<LspTextEdit>) {
        // Convert (line, col) to UTF-16 offsets against the pre-edit document and apply back-to-front.
        val resolved = edits.map { e ->
            val start = model.offsetAt(e.startLine.coerceAtLeast(0), e.startColumn.coerceAtLeast(0))
            val end = model.offsetAt(e.endLine.coerceAtLeast(0), e.endColumn.coerceAtLeast(0))
            Triple(minOf(start, end), maxOf(start, end), e.newText)
        }.sortedWith(compareByDescending<Triple<Int, Int, String>> { it.first }.thenByDescending { it.second })

        val editor = state.editor
        if (editor != null && state.activeTab === tab) {
            // The offsets above are positions in the text before the batch: an active snippet would rewrite
            // its mirrors between two edits and move every later one off its target.
            editor.endSnippet()
            resolved.forEach { (start, end, text) -> editor.replaceRange(start, end, text) }
        } else {
            model.sealUndoGroup()
            resolved.forEach { (start, end, text) -> model.replace(start, end, text, false) }
            model.sealUndoGroup()
            state.onEditorChanged(tab, true)
        }
    }

    fun closeAll() {
        cancelNavigation()
        dismissCompletion()
        dismissHover()
        formatGen++
        formatCancel?.cancel()
        changeJobs.values.forEach { it.cancel() }
        changeJobs.clear()
        openDocs.clear()
        state.allTabs.forEach { it.model?.takeIf { m -> !m.isClosed }?.enableLspSync(false) }
        val existing = slots.values.toList()
        slots.clear()
        statuses.clear()
        state.diagnostics.clear()
        lspRevision++
        paused.clear()
        retried.clear()
        existing.forEach { retire(it, graceful = true) }
    }

    /** Synchronous teardown when lifecycle [scope] is being cancelled. */
    fun closeNow() {
        cancelNavigation()
        completionGen++
        completionCancel?.cancel()
        hoverGen++
        hoverCancel?.cancel()
        formatGen++
        formatCancel?.cancel()
        changeJobs.values.forEach { it.cancel() }
        changeJobs.clear()
        openDocs.clear()
        val existing = slots.values.toList()
        slots.clear()
        statuses.clear()
        paused.clear()
        retried.clear()
        existing.forEach { retire(it, graceful = false) }
    }

    private fun retire(slot: ServerSlot, graceful: Boolean) {
        val session = synchronized(slot) {
            slot.generation++
            slot.session.also { slot.session = null }
        }
        slot.stopped.complete(Unit)
        slot.channel.cancel()
        slot.worker?.cancel()
        session ?: return
        if (graceful) {
            scope.launch(io) { runCatching { session.shutdown() } }
                .invokeOnCompletion { runCatching { session.close() } }
        } else {
            runCatching { session.close() }
        }
    }

    private fun stopServerKey(key: String, failure: String? = null) {
        val slot = slots.remove(key)
        val docs = openDocs.values.filter { it.serverKey == key }.map { it.path }
        docs.forEach { path ->
            changeJobs.remove(path)?.cancel()
            openDocs.remove(path)
            if (completionPopup?.path == path) dismissCompletion()
            if (hoverPopup?.path == path) dismissHover()
            state.diagnostics.remove(path)
            state.allTabs.filter { it.path == path }.forEach { it.model?.takeIf { m -> !m.isClosed }?.enableLspSync(false) }
        }
        if (slot != null) {
            val generation = slot.generation
            state.diagnostics.filterValues { items -> items.any { it.serverGeneration == generation } }.keys
                .forEach { state.diagnostics.remove(it) }
            retire(slot, graceful = failure == null)
        }
        statuses[key] = if (failure == null) LspServerStatus.Stopped else LspServerStatus.Unavailable(failure)
        lspRevision++
    }

    private fun ensureTracked(tab: EditorTab, model: EditorModel): OpenDoc? {
        openDocs[tab.path]?.let { return it }
        val lang = model.language ?: return null
        val spec = serverSpecFor(lang) ?: return null
        if (spec.key in paused || statuses[spec.key] is LspServerStatus.Unavailable) return null
        return openTrackedDoc(tab, model, lang, spec)
    }

    private fun openTrackedDoc(tab: EditorTab, model: EditorModel, languageId: String, spec: LspServerSpec): OpenDoc {
        val text = model.text()
        val version = model.version.toInt()
        model.enableLspSync(true)
        val doc = OpenDoc(tab.path, spec.key, languageId)
        openDocs[tab.path] = doc
        val slot = getOrCreateSlot(spec)
        enqueue(slot) { session ->
            runCatching { session.didOpen(tab.path, languageId, version, text) }
        }
        return doc
    }

    private fun closeTrackedDoc(path: String, model: EditorModel?) {
        changeJobs.remove(path)?.cancel()
        val tracked = openDocs.remove(path) ?: return
        model?.takeIf { !it.isClosed }?.enableLspSync(false)
        state.diagnostics.remove(path)
        val slot = slots[tracked.serverKey] ?: return
        enqueue(slot) { session ->
            runCatching { session.didClose(path) }
        }
    }

    private fun scheduleDidChange(tab: EditorTab, doc: OpenDoc) {
        changeJobs.remove(tab.path)?.cancel()
        val slot = slots[doc.serverKey] ?: return
        val model = tab.model?.takeIf { !it.isClosed } ?: return
        changeJobs[tab.path] = scope.launch {
            delay(CHANGE_DEBOUNCE_MS)
            changeJobs.remove(tab.path)
            if (model.isClosed || openDocs[tab.path] !== doc) return@launch
            val version = model.version.toInt()
            enqueue(slot) { session ->
                if (!model.isClosed) {
                    runCatching { session.didChangeDocument(tab.path, version, model) }
                }
            }
        }
    }

    private fun flushDidChange(tab: EditorTab, doc: OpenDoc, slot: ServerSlot) {
        val pending = changeJobs.remove(tab.path)
        if (pending != null) {
            pending.cancel()
            val model = tab.model?.takeIf { !it.isClosed } ?: return
            val version = model.version.toInt()
            enqueue(slot) { session ->
                if (!model.isClosed) {
                    runCatching { session.didChangeDocument(tab.path, version, model) }
                }
            }
        }
    }

    private fun flushAndBarrier(tab: EditorTab, doc: OpenDoc, slot: ServerSlot): CompletableDeferred<LspSessionHandle?> {
        flushDidChange(tab, doc, slot)
        val deferred = CompletableDeferred<LspSessionHandle?>()
        // The worker may exit before draining its channel (failed initialize,
        // process death, Stop, workspace change). Never strand a pending request.
        val cleanup = slot.stopped.invokeOnCompletion { deferred.complete(null) }
        deferred.invokeOnCompletion { cleanup.dispose() }
        val sent = slot.channel.trySend { deferred.complete(slot.session) }
        if (sent.isFailure) deferred.complete(null)
        return deferred
    }

    private fun getOrCreateSlot(spec: LspServerSpec): ServerSlot {
        slots[spec.key]?.let { return it }
        val gen = nextGeneration++
        val channel = Channel<suspend () -> Unit>(Channel.UNLIMITED)
        val slot = ServerSlot(spec = spec, generation = gen, channel = channel)
        slots[spec.key] = slot
        statuses[spec.key] = LspServerStatus.Starting
        lspRevision++

        val cwd = if (state.backend.kind == WorkspaceKind.FERRUX && state.backend.root.startsWith('/')) {
            state.backend.root
        } else {
            null
        }
        val rootPath = state.backend.root.takeIf { it.startsWith('/') }
        val l = launcher!!
        // Each candidate owns its callbacks. A dying primary (for example
        // pyright without Node) cannot tear down the next successful process.
        class Attempt : LspCallbacks {
            private var closed = false
            @Volatile private var selected = false

            fun claim(session: LspSessionHandle): Boolean = synchronized(slot) {
                if (closed || slot.generation != gen || session.isClosed()) return@synchronized false
                slot.session = session
                selected = true
                true
            }

            private fun current() = slots[spec.key] === slot && slot.generation == gen

            override fun onDiagnostics(path: String, version: Int?, diagnostics: List<Diagnostic>) {
                if (!selected) return
                scope.launch {
                    if (!current()) return@launch
                    val tracked = openDocs[path]
                    if (tracked != null && tracked.serverKey != spec.key) return@launch
                    val localVersion = state.allTabs.firstOrNull { it.path == path && it.kind == TabKind.File }
                        ?.model?.takeUnless { it.isClosed }?.version?.toInt()
                    if (version != null && localVersion != null && version < localVersion) return@launch
                    if (diagnostics.isEmpty()) {
                        if (state.diagnostics[path].orEmpty().all { it.serverGeneration == gen }) {
                            state.diagnostics.remove(path)
                        }
                    } else {
                        state.diagnostics[path] = diagnostics.map { d ->
                            d.copy(documentVersion = version ?: localVersion, serverGeneration = gen)
                        }
                    }
                }
            }

            override fun onMessage(level: Int, message: String, show: Boolean) {
                scope.launch {
                    if (!current()) return@launch
                    state.log("[LSP ${spec.displayName}] $message")
                    if (selected && show && level <= 2) state.message = "${spec.displayName}: $message"
                }
            }

            override fun onClosed() {
                val active = synchronized(slot) {
                    closed = true
                    selected
                }
                if (!active) return
                scope.launch {
                    if (!current()) return@launch
                    val retry = openDocs.values.any { it.serverKey == spec.key } && retried.add(spec.key)
                    stopServerKey(spec.key, "Server exited. Check Output or restart.")
                    state.log("[LSP ${spec.displayName}] server closed")
                    if (retry && canRun()) {
                        statuses.remove(spec.key)
                        state.allTabs.forEach(::onTabOpened)
                    }
                }
            }
        }

        slot.worker = scope.launch(io) {
            val errors = mutableListOf<String>()
            for (argv in spec.commands) {
                if (slot.generation != gen) return@launch
                val attempt = Attempt()
                val session = try {
                    l.spawn(argv, emptyMap(), cwd, attempt)
                } catch (e: Exception) {
                    errors += "${argv.first()}: ${e.message.orEmpty().take(180)}"
                    continue
                }
                val name = try {
                    val initialized = session.initialize(rootPath)
                    check(attempt.claim(session)) { "Exited during startup" }
                    initialized.ifBlank { argv.first().substringAfterLast('/') }
                } catch (e: Exception) {
                    runCatching { session.close() }
                    errors += "${argv.first()}: ${e.message.orEmpty().take(180)}"
                    continue
                }
                slot.declarationReferences = argv.first().substringAfterLast('/') == "kotlin-language-server"
                slot.triggerChars = runCatching { session.completionTriggerCharacters().toSet() }.getOrDefault(emptySet())
                slot.supportsFormatting = runCatching { session.supportsFormatting() }.getOrDefault(false)
                scope.launch {
                    if (slots[spec.key] === slot && slot.generation == gen) {
                        statuses[spec.key] = LspServerStatus.Ready(name)
                        lspRevision++
                        state.log("[LSP ${spec.displayName}] ready ($name)")
                    }
                }
                for (task in channel) {
                    if (slot.generation != gen || session.isClosed()) break
                    task()
                }
                return@launch
            }
            val reason = errors.joinToString("\n").ifBlank { "${spec.displayName} unavailable" }
            scope.launch {
                if (slots[spec.key] === slot && slot.generation == gen) {
                    stopServerKey(spec.key, reason)
                    state.log("[LSP ${spec.displayName}] unavailable: $reason")
                }
            }
        }.also { worker ->
            worker.invokeOnCompletion { slot.stopped.complete(Unit) }
        }

        return slot
    }

    private fun enqueue(slot: ServerSlot, block: suspend (LspSessionHandle) -> Unit) {
        slot.channel.trySend {
            val s = slot.session ?: return@trySend
            if (!s.isClosed()) block(s)
        }
    }

    private fun wordStartBefore(model: EditorModel, offset: Int): Int {
        var i = offset.coerceIn(0, model.length)
        while (i > 0) {
            val ch = model.textRange(i - 1, i).firstOrNull() ?: break
            if (!isWordChar(ch)) break
            i--
        }
        return i
    }

    companion object {
        private const val CHANGE_DEBOUNCE_MS = 150L
        private fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_'
    }
}
