package dev.ferride.extensions

import android.util.JsonReader
import android.util.JsonToken
import dev.ferride.editor.Snippet
import dev.ferride.editor.Snippets
import dev.ferride.theme.VsCodeTheme
import dev.ferride.theme.WorkbenchColors
import dev.ferride.workbench.Jsonc
import dev.ferride.workbench.Languages
import java.io.StringReader
import java.util.zip.ZipInputStream
import org.json.JSONArray
import org.json.JSONObject

internal data class Pack(
    val release: Release,
    val title: String,
    val fromRegistry: Boolean,
    val digest: String,
    val license: String,
    val notices: String,
    val themes: List<WorkbenchColors>,
    val snippets: Map<String, List<Snippet>>,
    val enabled: Boolean = true,
) {
    val id get() = release.id
    val snippetCount get() = snippets.values.flatten().distinct().size
}

internal class Candidate(val pack: Pack, val record: ByteArray)

/** Bound depth before constructing a tree. JSONC comments and trailing commas are common in themes. */
internal fun checkedJson(raw: String): JSONObject {
    require(raw.length <= 1024 * 1024 && raw.count { it in "[]{}:," } <= 160_000) { "JSON file is too large" }
    val text = Jsonc.strip(raw.removePrefix("\uFEFF"))
    JsonReader(StringReader(text)).use { reader ->
        var count = 0
        fun read(depth: Int): Any {
            count++
            require(depth <= 40 && count <= 90_000) { "Extension JSON is too complex" }
            return when (reader.peek()) {
                JsonToken.BEGIN_OBJECT -> {
                    reader.beginObject()
                    val obj = JSONObject()
                    while (reader.hasNext()) {
                        val key = reader.nextName()
                        require(!obj.has(key)) { "Duplicate JSON key" }
                        obj.put(key, read(depth + 1))
                    }
                    reader.endObject()
                    obj
                }
                JsonToken.BEGIN_ARRAY -> {
                    reader.beginArray()
                    val items = JSONArray()
                    while (reader.hasNext()) items.put(read(depth + 1))
                    reader.endArray()
                    items
                }
                JsonToken.STRING -> reader.nextString()
                JsonToken.BOOLEAN -> reader.nextBoolean()
                JsonToken.NUMBER -> reader.nextDouble()
                JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
                else -> error("Unexpected JSON token")
            }
        }
        val root = read(0)
        require(root is JSONObject && reader.peek() == JsonToken.END_DOCUMENT) { "Expected one JSON object" }
        return root
    }
}

internal fun requireStaticContributions(manifest: JSONObject): JSONObject {
    require(!manifest.has("main") && !manifest.has("browser")) {
        "This extension needs a VS Code runtime. Choose a standalone color theme or snippet pack."
    }
    val data = manifest.optJSONObject("contributes")
    val count = (data?.optJSONArray("themes")?.length() ?: 0) + (data?.optJSONArray("snippets")?.length() ?: 0)
    require(data != null && count > 0) { "This extension has no color themes or snippets." }
    require(count <= 96) { "Too many contributions in this extension" }
    return data
}

/** No archive path is used as a filesystem path. Only referenced JSON and notices survive installation. */
internal object Vsix {
    private const val MANIFEST = "package.json"
    private const val TRANSLATIONS = "package.nls.json"
    private val notice = Regex("(?:licen[cs]e|notice|copyright)(?:[.](?:md|txt))?", RegexOption.IGNORE_CASE)
    private val supported = Languages.all.map { it.id }.toSet() + Languages.PLAIN_TEXT_ID
    const val MAX_RECORD = 6 * 1024 * 1024

    private fun path(name: String): String {
        require(name.length in 1..512 && name.none { it == '\\' || it == ':' || it.code < 32 } &&
            name.split('/').none { it == "." || it == ".." || it.isEmpty() }) { "Invalid VSIX path" }
        return name
    }

    private fun collect(bytes: ByteArray): Map<String, String> {
        require(bytes.size in 1..MAX_VSIX_BYTES) { "Choose a VSIX file of up to 8 MiB" }
        val files = mutableMapOf<String, String>()
        val names = mutableSetOf<String>()
        var remaining = 24 * 1024 * 1024
        var retained = 0
        ZipInputStream(bytes.inputStream()).use { zip ->
            val buffer = ByteArray(16_384)
            while (true) {
                val entry = zip.nextEntry ?: break
                val full = path(entry.name.removeSuffix("/"))
                require(names.size < 2048 && names.add(full.lowercase())) { "Duplicate or excessive VSIX entries" }
                val name = full.removePrefix("extension/")
                val keep = !entry.isDirectory && full.startsWith("extension/") &&
                    (notice.matches(name) || name.substringAfterLast('.').lowercase() in setOf("json", "jsonc", "code-snippets"))
                if (keep) {
                    val limit = if (notice.matches(name)) 256 * 1024 else 1024 * 1024
                    val content = zip.readLimited(minOf(limit, remaining), "Extension file is too large")
                    retained += content.size
                    require(retained <= 4 * 1024 * 1024) { "Too much extension data" }
                    files[name] = content.decodeToString(throwOnInvalidSequence = true)
                    remaining -= content.size
                } else {
                    // closeEntry may inflate an ignored file in full, so account for every byte here.
                    while (true) {
                        val n = zip.read(buffer)
                        if (n < 0) break
                        require(n > 0 && n <= remaining) { "VSIX expands beyond 24 MiB" }
                        remaining -= n
                    }
                }
            }
        }
        require(MANIFEST in files) { "No extension/package.json found in the VSIX" }
        return files
    }

    fun read(bytes: ByteArray, fromRegistry: Boolean = false): Candidate {
        val files = collect(bytes)
        val used = mutableSetOf<String>()
        val pack = parse(files, fromRegistry, bytes.sha256(), used)
        val record = JSONObject()
            .put("files", JSONObject(files.filterKeys { it in used }))
            .put("registry", fromRegistry)
            .put("sha256", pack.digest)
            .put("enabled", true)
            .toString().encodeToByteArray()
        require(record.size <= MAX_RECORD) { "This extension is too large to install" }
        return Candidate(pack, record)
    }

    fun restore(record: JSONObject): Pack {
        val data = record.getJSONObject("files")
        val files = data.keys().asSequence().associateWith { data.getString(it) }
        val digest = record.getString("sha256")
        require(digestPattern.matches(digest))
        return parse(files, record.getBoolean("registry"), digest, mutableSetOf())
            .copy(enabled = record.getBoolean("enabled"))
    }

    private fun parse(files: Map<String, String>, registry: Boolean, digest: String, used: MutableSet<String>): Pack {
        fun file(name: String): String {
            used += path(name)
            return files[name] ?: error("Missing file in this extension")
        }
        val manifest = checkedJson(file(MANIFEST))
        val contributes = requireStaticContributions(manifest)
        val release = Release(manifest.getString("publisher"), manifest.getString("name"), manifest.getString("version"))
        val translations = if (TRANSLATIONS in files) checkedJson(file(TRANSLATIONS)) else JSONObject()
        fun localized(s: String) = if (s.startsWith('%') && s.endsWith('%')) translations.optString(s.trim('%'), s) else s
        val title = localized(manifest.optString("displayName")).label(96).ifBlank { release.name }
        val themes = mutableListOf<WorkbenchColors>()
        val themeRows = contributes.optJSONArray("themes") ?: JSONArray()
        require(themeRows.length() <= 24) { "At most 24 themes per extension" }
        var themeBytes = 0

        // Resolve JSON theme inheritance only in the in-memory archive. Never open a URL,
        // a filesystem file or an external TextMate bundle from an extension.
        fun themeFile(source: String, chain: Set<String>): JSONObject {
            require(source !in chain && chain.size < 8) { "Circular or deeply nested theme includes" }
            val text = file(source)
            themeBytes += text.length
            require(themeBytes <= 2 * 1024 * 1024) { "Theme data is too large" }
            val child = checkedJson(text)
            require(child.opt("tokenColors") !is String) { "This theme requires an external TextMate file" }
            if (!child.has("include")) return child
            val include = child.remove("include") as? String ?: error("Invalid theme include")
            require(include.length in 1..512 && (include.endsWith(".json", true) || include.endsWith(".jsonc", true))) {
                "Expected an included JSON theme"
            }
            val dir = source.split('/').dropLast(1).toMutableList()
            for (part in include.split('/')) {
                when (part) {
                    "." -> Unit
                    ".." -> {
                        require(dir.isNotEmpty()) { "Theme include escapes the extension" }
                        dir.removeAt(dir.lastIndex)
                    }
                    else -> dir.add(path(part))
                }
            }
            val parent = themeFile(path(dir.joinToString("/")), chain + source)
            val colors = parent.optJSONObject("colors") ?: JSONObject()
            child.optJSONObject("colors")?.let { own ->
                for (key in own.keys()) colors.put(key, own.get(key))
            }
            val rules = parent.optJSONArray("tokenColors") ?: JSONArray()
            child.optJSONArray("tokenColors")?.let { own ->
                for (i in 0 until own.length()) rules.put(own.get(i))
            }
            if (!child.has("type") && parent.has("type")) child.put("type", parent.get("type"))
            return child.put("colors", colors).put("tokenColors", rules)
        }

        for (index in 0 until themeRows.length()) {
            val row = themeRows.getJSONObject(index)
            val source = row.getString("path").removePrefix("./")
            val json = themeFile(source, emptySet())
            require((json.optJSONObject("colors")?.length() ?: 0) > 0 || (json.optJSONArray("tokenColors")?.length() ?: 0) > 0) {
                "This file has no theme colors"
            }
            val name = localized(row.optString("label", json.optString("name", title))).label(80).ifBlank { title }
            json.put("name", "$name · ${release.id}")
            if (row.has("uiTheme")) {
                json.put("type", if (row.getString("uiTheme") in setOf("vs", "hc-light")) "light" else "dark")
            }
            val theme = VsCodeTheme.parse(json.toString())
            require(themes.none { it.name == theme.name }) { "Duplicate color theme name" }
            themes += theme
        }

        val snippetRows = contributes.optJSONArray("snippets") ?: JSONArray()
        val snippets = linkedMapOf<String, MutableSet<Snippet>>()
        val languagesByPath = linkedMapOf<String, MutableSet<String>>()
        for (index in 0 until snippetRows.length()) {
            val row = snippetRows.getJSONObject(index)
            val targets = when (val lang = row.opt("language")) {
                is String -> setOf(lang)
                is JSONArray -> (0 until lang.length()).map { lang.getString(it) }.toSet()
                null -> supported
                else -> emptySet()
            }.intersect(supported)
            if (targets.isNotEmpty()) languagesByPath.getOrPut(row.getString("path").removePrefix("./")) { mutableSetOf() }.addAll(targets)
        }
        var count = 0
        for ((source, languages) in languagesByPath) {
            val text = file(source).removePrefix("\uFEFF")
            val meta = checkedJson(text)
            val items = Snippets.parse(text).map { it.copy(fromExtension = true) }
            count += items.size
            require(count <= 2048) { "At most 2048 snippets per extension" }
            for (snippet in items) {
                val scope = meta.optJSONObject(snippet.name)?.optString("scope").orEmpty()
                val targets = if (scope.isBlank()) languages else scope.split(',').map { it.trim() }.intersect(languages)
                require(snippet.prefixes.size <= 64 && snippet.prefixes.all { it.length <= 256 }) { "Snippet prefix is too large" }
                for (lang in targets) snippets.getOrPut(lang) { linkedSetOf() }.add(snippet)
            }
        }
        require(themes.isNotEmpty() || snippets.isNotEmpty()) { "No snippets for Ferride’s languages or supported color themes" }
        val notices = files.keys.filter { notice.matches(it) }.sorted().joinToString("\n\n") { file(it) }
        return Pack(
            release, title, registry, digest, manifest.optString("license").label(100).ifBlank { "See publisher terms" },
            notices, themes, snippets.mapValues { it.value.toList() },
        )
    }
}
