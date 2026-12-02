package dev.ferride.workbench

import dev.ferride.editor.Snippet
import dev.ferride.editor.Snippets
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
) {
    private val cache = HashMap<String, List<Snippet>>()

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

    /** Forgets what was loaded, so the next use reads the files again (the user edited theirs). */
    fun reload() = synchronized(cache) { cache.clear() }

    private fun load(file: String, read: () -> String?): List<Snippet> =
        runCatching { read()?.let(Snippets::parse).orEmpty() }
            .onFailure { onError(file, it.message ?: it.toString()) }
            .getOrDefault(emptyList())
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
): Map<String, String> {
    fun two(n: Int) = n.toString().padStart(2, '0')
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
        "CURRENT_YEAR" to now.get(Calendar.YEAR).toString(),
        "CURRENT_YEAR_SHORT" to two(now.get(Calendar.YEAR) % 100),
        "CURRENT_MONTH" to two(now.get(Calendar.MONTH) + 1),
        "CURRENT_DATE" to two(now.get(Calendar.DAY_OF_MONTH)),
        "CURRENT_HOUR" to two(now.get(Calendar.HOUR_OF_DAY)),
        "CURRENT_MINUTE" to two(now.get(Calendar.MINUTE)),
        "CURRENT_SECOND" to two(now.get(Calendar.SECOND)),
    )
}
