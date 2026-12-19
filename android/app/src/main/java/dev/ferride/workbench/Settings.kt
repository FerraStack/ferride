package dev.ferride.workbench

import org.json.JSONObject
import java.io.File

/**
 * User settings, stored as `settings.json` with VS Code's key names where one
 * exists, so users can paste their own settings. Unknown keys are preserved.
 */
data class Settings(
    val fontSize: Int = 14,
    val fontFamily: String = FONT_JETBRAINS_MONO,
    /** Line-height multiplier (`1.1f..2.0f`). */
    val lineHeight: Float = 1.2f,
    val tabSize: Int = 4,
    val insertSpaces: Boolean = true,
    /** `null` = default: on for compact (phone) windows, off otherwise. */
    val wordWrap: Boolean? = null,
    val lineNumbers: Boolean = true,
    /** `null` = default: on for wide windows (tablets), off on phones. */
    val minimap: Boolean? = null,
    /** `editor.stickyScroll.enabled`: enclosing scopes stay at the top while scrolling. */
    val stickyScroll: Boolean = true,
    val renderIndentGuides: Boolean = true,
    val highlightActiveLine: Boolean = true,
    val bracketPairColorization: Boolean = true,
    val autoSave: String = "off",
    /** Theme name, or empty to follow the system light/dark mode. */
    val colorTheme: String = "",
    val autoDetectColorScheme: Boolean = true,
    val extraKeys: Boolean = true,
    /** Auto keeps the tabs until the keyboard opens. Wide windows always show tabs. */
    val phoneLayout: String = "auto",
    /** `workbench.startupEditor`: `welcomePage` (default) or `none`. */
    val startupEditor: String = "welcomePage",
    /** Commit author name; empty = the repository's `user.name`. */
    val gitUserName: String = "",
    /** Commit author email; empty = the repository's `user.email`. */
    val gitUserEmail: String = "",
    /** Commit all changes when nothing is staged (VS Code's smart commit). */
    val gitEnableSmartCommit: Boolean = false,
    /** Enable Language Server Protocol integration via Ferrux. */
    val lspEnabled: Boolean = true,
    /** Optional per-language server command overrides (`languageId` -> argv). */
    val lspServers: Map<String, List<String>> = emptyMap(),
    private val unknown: Map<String, Any?> = emptyMap(),
) {
    /** Known keys → JSON-ready values (`null` = leave the key out). */
    fun values(): Map<String, Any?> = mapOf(
        EDITOR_FONT_SIZE to fontSize,
        EDITOR_FONT_FAMILY to fontFamily,
        EDITOR_LINE_HEIGHT to lineHeight,
        EDITOR_TAB_SIZE to tabSize,
        EDITOR_INSERT_SPACES to insertSpaces,
        EDITOR_WORD_WRAP to wordWrap?.let { if (it) "on" else "off" },
        EDITOR_LINE_NUMBERS to if (lineNumbers) "on" else "off",
        EDITOR_MINIMAP to minimap,
        EDITOR_STICKY_SCROLL to stickyScroll,
        EDITOR_INDENT_GUIDES to renderIndentGuides,
        EDITOR_LINE_HIGHLIGHT to if (highlightActiveLine) "line" else "none",
        EDITOR_BRACKET_PAIRS to bracketPairColorization,
        FILES_AUTO_SAVE to autoSave,
        WORKBENCH_COLOR_THEME to colorTheme.ifEmpty { null },
        WINDOW_AUTO_DETECT to autoDetectColorScheme,
        FERRIDE_EXTRA_KEYS to extraKeys,
        FERRIDE_PHONE_LAYOUT to phoneLayout,
        WORKBENCH_STARTUP_EDITOR to startupEditor,
        GIT_USER_NAME to gitUserName.ifEmpty { null },
        GIT_USER_EMAIL to gitUserEmail.ifEmpty { null },
        GIT_SMART_COMMIT to gitEnableSmartCommit,
        FERRIDE_LSP_ENABLED to lspEnabled,
        FERRIDE_LSP_SERVERS to lspServers.takeIf { it.isNotEmpty() },
    )

    /**
     * Applies the keys that differ from [old] to the existing JSONC [text] as
     * minimal edits, preserving comments, ordering and unknown keys.
     */
    fun applyTo(text: String, old: Settings): String {
        var out = text.ifBlank { "{\n}\n" }
        val before = old.values()
        values().forEach { (k, v) ->
            if (before[k] != v) out = Jsonc.setProperty(out, k, jsonValue(v))
        }
        return out
    }

    fun toJson(): String {
        val o = JSONObject()
        unknown.forEach { (k, v) -> o.put(k, v) }
        o.put(EDITOR_FONT_SIZE, fontSize)
        o.put(EDITOR_FONT_FAMILY, fontFamily)
        o.put(EDITOR_LINE_HEIGHT, lineHeight.toDouble())
        o.put(EDITOR_TAB_SIZE, tabSize)
        o.put(EDITOR_INSERT_SPACES, insertSpaces)
        wordWrap?.let { o.put(EDITOR_WORD_WRAP, if (it) "on" else "off") }
        o.put(EDITOR_LINE_NUMBERS, if (lineNumbers) "on" else "off")
        minimap?.let { o.put(EDITOR_MINIMAP, it) }
        o.put(EDITOR_STICKY_SCROLL, stickyScroll)
        o.put(EDITOR_INDENT_GUIDES, renderIndentGuides)
        o.put(EDITOR_LINE_HIGHLIGHT, if (highlightActiveLine) "line" else "none")
        o.put(EDITOR_BRACKET_PAIRS, bracketPairColorization)
        o.put(FILES_AUTO_SAVE, autoSave)
        if (colorTheme.isNotEmpty()) o.put(WORKBENCH_COLOR_THEME, colorTheme)
        o.put(WINDOW_AUTO_DETECT, autoDetectColorScheme)
        o.put(FERRIDE_EXTRA_KEYS, extraKeys)
        o.put(FERRIDE_PHONE_LAYOUT, phoneLayout)
        o.put(WORKBENCH_STARTUP_EDITOR, startupEditor)
        if (gitUserName.isNotEmpty()) o.put(GIT_USER_NAME, gitUserName)
        if (gitUserEmail.isNotEmpty()) o.put(GIT_USER_EMAIL, gitUserEmail)
        o.put(GIT_SMART_COMMIT, gitEnableSmartCommit)
        o.put(FERRIDE_LSP_ENABLED, lspEnabled)
        if (lspServers.isNotEmpty()) o.put(FERRIDE_LSP_SERVERS, lspServersToJsonObject(lspServers))
        return o.toString(2)
    }

    companion object {
        const val EDITOR_FONT_SIZE = "editor.fontSize"
        const val EDITOR_FONT_FAMILY = "editor.fontFamily"
        const val EDITOR_LINE_HEIGHT = "editor.lineHeight"
        const val FONT_JETBRAINS_MONO = "JetBrains Mono"
        const val FONT_SYSTEM_MONOSPACE = "System Monospace"
        const val EDITOR_TAB_SIZE = "editor.tabSize"
        const val EDITOR_INSERT_SPACES = "editor.insertSpaces"
        const val EDITOR_WORD_WRAP = "editor.wordWrap"
        const val EDITOR_LINE_NUMBERS = "editor.lineNumbers"
        const val EDITOR_MINIMAP = "editor.minimap.enabled"
        const val EDITOR_STICKY_SCROLL = "editor.stickyScroll.enabled"
        const val EDITOR_INDENT_GUIDES = "editor.guides.indentation"
        const val EDITOR_LINE_HIGHLIGHT = "editor.renderLineHighlight"
        const val EDITOR_BRACKET_PAIRS = "editor.bracketPairColorization.enabled"
        const val FILES_AUTO_SAVE = "files.autoSave"
        const val WORKBENCH_COLOR_THEME = "workbench.colorTheme"
        const val WINDOW_AUTO_DETECT = "window.autoDetectColorScheme"
        const val FERRIDE_EXTRA_KEYS = "ferride.extraKeys.enabled"
        const val FERRIDE_PHONE_LAYOUT = "ferride.phoneLayout"
        val PHONE_LAYOUTS = listOf("auto", "focus", "tabs", "classic")
        const val WORKBENCH_STARTUP_EDITOR = "workbench.startupEditor"
        const val GIT_USER_NAME = "git.user.name"
        const val GIT_USER_EMAIL = "git.user.email"
        const val GIT_SMART_COMMIT = "git.enableSmartCommit"
        const val FERRIDE_LSP_ENABLED = "ferride.lsp.enabled"
        const val FERRIDE_LSP_SERVERS = "ferride.lsp.servers"

        private val KNOWN = setOf(
            EDITOR_FONT_SIZE, EDITOR_FONT_FAMILY, EDITOR_LINE_HEIGHT, EDITOR_TAB_SIZE, EDITOR_INSERT_SPACES, EDITOR_WORD_WRAP, EDITOR_LINE_NUMBERS,
            EDITOR_MINIMAP, EDITOR_STICKY_SCROLL, EDITOR_INDENT_GUIDES, EDITOR_LINE_HIGHLIGHT, EDITOR_BRACKET_PAIRS, FILES_AUTO_SAVE,
            WORKBENCH_COLOR_THEME, WINDOW_AUTO_DETECT, FERRIDE_EXTRA_KEYS, FERRIDE_PHONE_LAYOUT, WORKBENCH_STARTUP_EDITOR,
            GIT_USER_NAME, GIT_USER_EMAIL, GIT_SMART_COMMIT, FERRIDE_LSP_ENABLED, FERRIDE_LSP_SERVERS,
        )

        /** Parses settings; malformed input falls back to defaults (use [parseResult] to detect it). */
        fun parse(json: String): Settings = parseResult(json).getOrElse { Settings() }

        /** Parses settings, failing on malformed JSONC instead of silently resetting. */
        fun parseResult(json: String): Result<Settings> = runCatching {
            if (json.isBlank()) return@runCatching Settings()
            val o = JSONObject(Jsonc.strip(json))
            fromJson(o)
        }

        private fun fromJson(o: JSONObject): Settings {
            val d = Settings()
            val unknown = o.keys().asSequence().filter { it !in KNOWN }.associateWith { o.opt(it) }
            return Settings(
                fontSize = o.optInt(EDITOR_FONT_SIZE, d.fontSize).coerceIn(6, 48),
                fontFamily = o.optString(EDITOR_FONT_FAMILY, d.fontFamily).ifBlank { d.fontFamily },
                lineHeight = o.optDouble(EDITOR_LINE_HEIGHT, d.lineHeight.toDouble()).toFloat().takeIf { it.isFinite() }?.coerceIn(1.1f, 2.0f) ?: d.lineHeight,
                tabSize = o.optInt(EDITOR_TAB_SIZE, d.tabSize).coerceIn(1, 16),
                insertSpaces = o.optBoolean(EDITOR_INSERT_SPACES, d.insertSpaces),
                wordWrap = if (o.has(EDITOR_WORD_WRAP)) o.optString(EDITOR_WORD_WRAP) != "off" else null,
                lineNumbers = o.optString(EDITOR_LINE_NUMBERS, "on") != "off",
                minimap = if (o.has(EDITOR_MINIMAP)) o.optBoolean(EDITOR_MINIMAP, true) else null,
                stickyScroll = o.optBoolean(EDITOR_STICKY_SCROLL, d.stickyScroll),
                renderIndentGuides = o.optBoolean(EDITOR_INDENT_GUIDES, d.renderIndentGuides),
                highlightActiveLine = o.optString(EDITOR_LINE_HIGHLIGHT, "line") != "none",
                bracketPairColorization = o.optBoolean(EDITOR_BRACKET_PAIRS, d.bracketPairColorization),
                autoSave = o.optString(FILES_AUTO_SAVE, d.autoSave),
                colorTheme = o.optString(WORKBENCH_COLOR_THEME, ""),
                autoDetectColorScheme = o.optBoolean(WINDOW_AUTO_DETECT, d.autoDetectColorScheme),
                extraKeys = o.optBoolean(FERRIDE_EXTRA_KEYS, d.extraKeys),
                phoneLayout = o.optString(FERRIDE_PHONE_LAYOUT).takeIf { it in PHONE_LAYOUTS } ?: d.phoneLayout,
                startupEditor = o.optString(WORKBENCH_STARTUP_EDITOR, d.startupEditor),
                gitUserName = o.optString(GIT_USER_NAME, ""),
                gitUserEmail = o.optString(GIT_USER_EMAIL, ""),
                gitEnableSmartCommit = o.optBoolean(GIT_SMART_COMMIT, d.gitEnableSmartCommit),
                lspEnabled = o.optBoolean(FERRIDE_LSP_ENABLED, d.lspEnabled),
                lspServers = parseLspServers(o.optJSONObject(FERRIDE_LSP_SERVERS)),
                unknown = unknown,
            )
        }

        private fun parseLspServers(obj: JSONObject?): Map<String, List<String>> {
            if (obj == null) return emptyMap()
            val out = LinkedHashMap<String, List<String>>()
            for (lang in obj.keys()) {
                val raw = obj.opt(lang) ?: continue
                val argv = when (raw) {
                    is org.json.JSONArray -> (0 until raw.length()).mapNotNull { i ->
                        raw.optString(i).takeIf { it.isNotBlank() }
                    }
                    is String -> raw.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                    else -> emptyList()
                }
                if (argv.isNotEmpty()) out[lang] = argv
            }
            return out
        }

        private fun lspServersToJsonObject(map: Map<String, List<String>>): JSONObject {
            val out = JSONObject()
            for ((lang, argv) in map) {
                val arr = org.json.JSONArray()
                argv.forEach(arr::put)
                out.put(lang, arr)
            }
            return out
        }

        fun load(file: File): Settings = if (file.exists()) parse(file.readText()) else Settings()

        fun jsonValue(v: Any?): String? = when (v) {
            null -> null
            is String -> Jsonc.quote(v)
            is JSONObject -> v.toString()
            is Map<*, *> -> JSONObject().also { obj ->
                v.forEach { (k, item) ->
                    if (k != null && item is List<*>) {
                        obj.put(k.toString(), org.json.JSONArray().also { arr -> item.forEach(arr::put) })
                    }
                }
            }.toString()
            else -> v.toString()
        }
    }
}
