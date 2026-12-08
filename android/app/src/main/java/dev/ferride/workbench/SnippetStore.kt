package dev.ferride.workbench

import dev.ferride.editor.Snippet
import dev.ferride.editor.Snippets
import java.io.File
import java.util.Calendar

/**
 * The snippets of each language: the built-in ones (`assets/snippets/<file>.json`)
 * followed by the user's (`files/snippets/<language>.json`), both in VS Code's
 * format and parsed once per language. A missing or malformed file contributes
 * nothing (the other one still loads); a malformed one is reported to [onError].
 */
class SnippetStore(
    /** The text of a built-in snippets file (`rust`, `typescript`, …), or null when there is none. */
    private val builtIn: (file: String) -> String?,
    /** The text of the user's snippets file for a language id, or null when there is none. */
    private val user: (language: String) -> String?,
    private val onError: (file: String, message: String) -> Unit = { _, _ -> },
    /** Stores the user's snippets file for a language id (replacing the one there); see [install]. */
    private val writeUser: (language: String, text: String) -> Unit = { _, _ -> error("user snippets can't be written here") },
) {
    private val cache = HashMap<String, List<Snippet>>()

    /**
     * One lock per language: two imports of the same language publish one after the other (the file, its
     * backup and the reload are one step), while imports of different languages don't wait for each other.
     */
    private val publishLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    fun forLanguage(language: String): List<Snippet> = synchronized(cache) {
        cache.getOrPut(language) {
            val shared = when (language) {
                "typescriptreact" -> "typescript"
                "javascriptreact" -> "javascript"
                else -> language
            }
            load("snippets/$shared.json") { builtIn(shared) } + load("snippets/$language.json (yours)") { user(language) }
        }
    }

    /**
     * Installs [json] (a VS Code snippets file) as the user's snippets of [language] and reloads, so the
     * picker and the completion popup offer them at once. Returns how many snippets it holds. The whole
     * file is checked first ([Snippets.parseStrict]): a file that isn't made of snippets (an unrelated
     * JSON file, a body that isn't text, no entries) throws and changes nothing, so the snippets that
     * work are never replaced by a wrong file. The check runs outside the lock (it is the slow part);
     * the publication (backup, write, reload) of one language runs one import at a time.
     */
    fun install(language: String, json: String): Int {
        val count = Snippets.parseStrict(json).size
        synchronized(publishLocks.computeIfAbsent(language) { Any() }) {
            writeUser(language, json)
            reload()
        }
        return count
    }

    /** Forgets what was loaded, so the next use reads the files again (the user edited theirs). */
    fun reload() = synchronized(cache) { cache.clear() }

    private fun load(file: String, read: () -> String?): List<Snippet> =
        runCatching { read()?.let(Snippets::parse).orEmpty() }
            .onFailure { onError(file, it.message ?: it.toString()) }
            .getOrDefault(emptyList())
}

/**
 * Keeps the user's snippet files in [dir] as `<language>.json`. A file it replaces stays beside it as
 * `<language>.json.bak`. Publication is staged so a failure leaves the file and its backup as they
 * were: the new text and a copy of the current file are first written to temporary files of their own
 * ([createTemp]: a name no other import uses, so two writers never share one), then the new text is
 * renamed over the file and the copy over the backup; if the second rename fails the first is undone
 * (a rename that throws counts as one that returns false, and each rename is taken to be atomic: it
 * happened or it didn't). When the rename that puts the old file back fails too, the old bytes are
 * copied over the new ones; when even that fails, the file is removed so the refused text is not left
 * installed, and the old bytes stay in the temporary file the error names. The error's cause is the
 * first exception thrown, with the later ones suppressed in it. The backup is never touched before the
 * new text is safely on disk. The caller serializes the writers of one language
 * ([SnippetStore.install]); the other temporary files of a failure are removed.
 * [createTemp], [writeTemp], [rename] and [copyBack] are the steps a test makes fail.
 */
fun userSnippetWriter(
    dir: File,
    createTemp: (dir: File, language: String) -> File = { d, language -> File.createTempFile(".install-$language-", ".tmp", d) },
    writeTemp: (file: File, text: String) -> Unit = { file, text -> file.writeText(text) },
    rename: (from: File, to: File) -> Boolean = { from, to -> from.renameTo(to) },
    copyBack: (from: File, to: File) -> Unit = { from, to -> from.copyTo(to, overwrite = true) },
): (language: String, text: String) -> Unit = { language, text ->
    dir.mkdirs()
    val target = File(dir, "$language.json")
    val backup = File(dir, "$language.json.bak")
    val staged = ArrayList<File>()
    // A step that throws instead of returning false is a failure like any other: it is undone the
    // same way. The first exception is the cause of the error that is reported; a later one (of the
    // undoing) is added to it as suppressed and never takes its place.
    var cause: Exception? = null
    fun note(e: Exception) {
        val first = cause
        if (first == null) cause = e else first.addSuppressed(e)
    }
    fun move(from: File, to: File): Boolean = try {
        rename(from, to)
    } catch (e: Exception) {
        note(e)
        false
    }
    fun putBack(previous: File): Boolean = move(previous, target) || try {
        copyBack(previous, target)
        true
    } catch (e: Exception) {
        note(e)
        false
    }
    fun fail(what: String): Nothing = throw IllegalStateException(what, cause)
    try {
        val fresh = createTemp(dir, language).also { staged += it }
        writeTemp(fresh, text)
        val previous = if (target.isFile) {
            createTemp(dir, language).also { staged += it }.also { target.copyTo(it, overwrite = true) }
        } else {
            null
        }
        // Everything that can fail without touching the installed files has run; now publish.
        if (!move(fresh, target)) fail("couldn't replace $language.json")
        if (previous != null && !move(previous, backup)) {
            // Put the file back as it was; the backup was not touched.
            if (!putBack(previous)) {
                target.delete() // neither the refused text nor half a copy stays installed
                staged -= previous // its bytes are the only copy of the old file: keep them
                fail("couldn't back up $language.json, and couldn't put the old one back (it is in ${previous.name})")
            }
            fail("couldn't back up $language.json")
        }
    } finally {
        staged.forEach { it.delete() } // gone after a rename; the leftovers of a failure otherwise
    }
}

/**
 * The values of the VS Code snippet variables for an insertion (`$TM_FILENAME`,
 * `${CURRENT_YEAR}`, …): the file, the workspace, the selection, the word and the line
 * the snippet goes into, and the time [now].
 */
fun snippetVariables(
    name: String,
    path: String,
    root: String,
    workspaceName: String,
    selected: String,
    lineText: String,
    line: Int,
    now: Calendar,
    /** The word the caret is in or touches (empty when there is none). */
    currentWord: String = "",
    /** The system clipboard's text (`$CLIPBOARD`); empty when there is none or it can't be read. */
    clipboard: String = "",
    /**
     * The workspace folder's path (`$WORKSPACE_FOLDER`); empty when the workspace has no path (a
     * storage-access-framework tree), which leaves the variable unset.
     */
    workspaceFolder: String = "",
    /** The text the `$RANDOM` and `$UUID` variables draw from. */
    random: java.util.Random = java.util.Random(),
): Map<String, String> {
    fun two(n: Int) = n.toString().padStart(2, '0')
    val offsetMinutes = (now.get(Calendar.ZONE_OFFSET) + now.get(Calendar.DST_OFFSET)) / 60_000
    val offset = "%s%s:%s".format(
        if (offsetMinutes < 0) "-" else "+",
        two(kotlin.math.abs(offsetMinutes) / 60),
        two(kotlin.math.abs(offsetMinutes) % 60),
    )
    val monthName = now.getDisplayName(Calendar.MONTH, Calendar.LONG, java.util.Locale.ENGLISH).orEmpty()
    val dayName = now.getDisplayName(Calendar.DAY_OF_WEEK, Calendar.LONG, java.util.Locale.ENGLISH).orEmpty()
    return mapOf(
        "TM_FILENAME" to name,
        "TM_FILENAME_BASE" to name.substringBeforeLast('.'),
        "TM_DIRECTORY" to path.substringBeforeLast('/'),
        "TM_FILEPATH" to path,
        "RELATIVE_FILEPATH" to path.removePrefix(root).trimStart('/'),
        "TM_SELECTED_TEXT" to selected,
        "SELECTION" to selected,
        "TM_CURRENT_LINE" to lineText,
        "TM_CURRENT_WORD" to currentWord,
        "TM_LINE_INDEX" to line.toString(),
        "TM_LINE_NUMBER" to (line + 1).toString(),
        "WORKSPACE_NAME" to workspaceName,
        "WORKSPACE_FOLDER" to workspaceFolder,
        "CLIPBOARD" to clipboard,
        "CURSOR_INDEX" to "0",
        "CURSOR_NUMBER" to "1",
        "CURRENT_YEAR" to now.get(Calendar.YEAR).toString(),
        "CURRENT_YEAR_SHORT" to two(now.get(Calendar.YEAR) % 100),
        "CURRENT_MONTH" to two(now.get(Calendar.MONTH) + 1),
        "CURRENT_DATE" to two(now.get(Calendar.DAY_OF_MONTH)),
        "CURRENT_HOUR" to two(now.get(Calendar.HOUR_OF_DAY)),
        "CURRENT_MINUTE" to two(now.get(Calendar.MINUTE)),
        "CURRENT_SECOND" to two(now.get(Calendar.SECOND)),
        "CURRENT_MONTH_NAME" to monthName,
        "CURRENT_MONTH_NAME_SHORT" to monthName.take(3),
        "CURRENT_DAY_NAME" to dayName,
        "CURRENT_DAY_NAME_SHORT" to dayName.take(3),
        "CURRENT_SECONDS_UNIX" to (now.timeInMillis / 1000).toString(),
        "CURRENT_TIMEZONE_OFFSET" to offset,
        "RANDOM" to (0 until 6).joinToString("") { random.nextInt(10).toString() },
        "RANDOM_HEX" to (0 until 6).joinToString("") { random.nextInt(16).toString(16) },
        "UUID" to java.util.UUID(random.nextLong(), random.nextLong()).toString(),
    )
}
