package dev.ferride.extensions

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal const val MAX_VSIX_BYTES = 8 * 1024 * 1024
internal val digestPattern = Regex("[0-9a-f]{64}")
private val partPattern = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,79}")
private val versionPattern = Regex("[0-9][A-Za-z0-9.+_-]{0,63}")

internal data class Release(val publisher: String, val name: String, val version: String) {
    init {
        require(partPattern.matches(publisher) && partPattern.matches(name) && versionPattern.matches(version)) {
            "Invalid extension identifier or version"
        }
    }
    val id get() = "$publisher.$name".lowercase()
    val apiPath get() = "/api/$publisher/$name/$version"
}

internal data class Listing(
    val release: Release,
    val title: String,
    val description: String,
    val pinnedDigest: String? = null,
)

internal data class SearchPage(val entries: List<Listing>, val moreAt: Int?)

internal enum class Category {
    Themes, Snippets;

    // Metadata only. A VSIX is fetched when the user requests its preview.
    val picks: List<Listing> get() = when (this) {
        Themes -> listOf(
            Listing(Release("GitHub", "github-vscode-theme", "6.7.0"), "GitHub Theme",
                "Nine light and dark themes, including high contrast.",
                "39e0062ad5159d175a773cf65ec5c895cccd1c808d1ffc7527ac691f2c74ccdf"),
            Listing(Release("jdinhlife", "gruvbox", "1.29.2"), "Gruvbox",
                "Six warm palettes with soft, medium and hard contrast.",
                "9961716a5636b6f4c5725bd9c01873dded8c2f667ccb2227e8d11e12dc964d7b"),
        )
        Snippets -> listOf(
            Listing(Release("EricSia", "pythonsnippets3", "3.3.18"), "Python Snippets 3",
                "Python functions, collections and common operations.",
                "2e7f358648639620ee7f8cc58b9d0dd9c10ff6c250d0460940b9af2650169ece"),
            Listing(Release("robole", "javascript-snippets", "0.8.0"), "JavaScript Snippets",
                "Reusable JavaScript and TypeScript patterns.",
                "00ebeb1ae361ca2783f195524adaf461852ea74e9925ab89e0075fc56c563d19"),
        )
    }
}

internal fun InputStream.readLimited(limit: Int, message: String = "File exceeds the size limit"): ByteArray {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(16384)
    while (true) {
        val n = read(buffer, 0, minOf(buffer.size, limit - bytes.size() + 1))
        if (n < 0) return bytes.toByteArray()
        require(n > 0 && n <= limit - bytes.size()) { message }
        bytes.write(buffer, 0, n)
    }
}

internal fun ByteArray.sha256(): String =
    MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(it.toInt() and 255) }

internal fun String.label(max: Int): String = replace(Regex("[\\p{Cc}\\p{Cf}]+"), " ").trim().take(max)

/** The registry and its file CDN. Never dereference URLs supplied by a VSIX or an arbitrary publisher. */
internal class OpenVsx(private val load: (URI, Int) -> ByteArray = ::readHttps) {
    fun search(category: Category, query: String, offset: Int = 0): SearchPage {
        val q = URLEncoder.encode(query.trim().take(100), "UTF-8")
        val uri = URI("https://open-vsx.org/api/-/search?category=$category&size=20&offset=$offset&query=$q")
        val json = checkedJson(load(uri, 512 * 1024).decodeToString())
        val rows = json.getJSONArray("extensions")
        val found = buildList {
            for (i in 0 until minOf(rows.length(), 20)) {
                val row = rows.optJSONObject(i) ?: continue
                if (row.optBoolean("deprecated") || row.optBoolean("preRelease")) continue
                val release = runCatching {
                    Release(row.getString("namespace"), row.getString("name"), row.getString("version"))
                }.getOrNull() ?: continue
                val title = row.optString("displayName").label(96).ifEmpty { release.name }
                if (category == Category.Themes && title.contains("icon", true)) continue
                add(Listing(release, title, row.optString("description").label(196)))
            }
        }
        val next = offset + rows.length()
        return SearchPage(found, next.takeIf { it > offset && it < json.optInt("totalSize") })
    }

    fun preview(item: Listing): Candidate {
        val release = item.release
        val url = "https://open-vsx.org${release.apiPath}"
        val info = checkedJson(load(URI(url), 512 * 1024).decodeToString())
        val actual = Release(info.getString("namespace"), info.getString("name"), info.getString("version"))
        require(actual.id == release.id && actual.version == release.version && info.optBoolean("downloadable", true)) {
            "This version is no longer available on Open VSX"
        }
        val files = info.getJSONObject("files")
        fun file(key: String, suffix: String): URI {
            val uri = URI(files.getString(key))
            require(uri.scheme == "https" && uri.rawAuthority == "open-vsx.org" &&
                uri.rawQuery == null && uri.rawFragment == null &&
                uri.rawPath.substringBeforeLast('/').equals("${actual.apiPath}/file", true) &&
                uri.rawPath.substringAfterLast('/').matches(Regex("[a-zA-Z0-9_.+-]+")) && uri.rawPath.endsWith(suffix)) {
                "Unexpected Open VSX file location"
            }
            return uri
        }
        val sizes = info.optJSONObject("downloadSizes")
        require((sizes?.optLong("universal") ?: 0L) <= MAX_VSIX_BYTES) { "This extension is larger than 8 MiB" }
        // Inspect the manifest before a potentially large download. Validate again from the verified archive.
        val manifest = load(file("manifest", ".json"), 512 * 1024)
        requireStaticContributions(checkedJson(manifest.decodeToString()))
        require(files.has("sha256")) { "This release has no SHA-256 checksum" }
        val expected = load(file("sha256", ".sha256"), 256).decodeToString().trim().lowercase()
        require(digestPattern.matches(expected) && (item.pinnedDigest == null || expected == item.pinnedDigest)) {
            "Unexpected Open VSX checksum"
        }
        val bytes = load(file("download", ".vsix"), MAX_VSIX_BYTES)
        require(bytes.sha256() == expected) { "Download failed the SHA-256 check. Try again." }
        val candidate = Vsix.read(bytes, fromRegistry = true)
        val packed = candidate.pack.release
        require(packed.id == release.id && packed.version == release.version) { "Extension identity changed" }
        return candidate
    }
}

internal fun verifiedCdnRedirect(origin: URI, location: String): URI {
    val next = origin.resolve(location)
    require(origin.host == "open-vsx.org" && origin.rawPath.startsWith("/api/") && origin.rawPath.contains("/file/") &&
        next.scheme == "https" && next.rawAuthority == "openvsx.eclipsecontent.org" &&
        next.rawQuery == null && next.rawFragment == null &&
        next.rawPath == origin.rawPath.removePrefix("/api").replace("/file/", "/")) {
        "Open VSX redirected to an unexpected location"
    }
    return next
}

private fun readHttps(uri: URI, limit: Int): ByteArray {
    require(uri.scheme == "https" && uri.rawAuthority == "open-vsx.org")
    var next = uri
    repeat(2) {
        val http = next.toURL().openConnection() as HttpsURLConnection
        http.instanceFollowRedirects = false
        http.connectTimeout = 10_000
        http.readTimeout = 15_000
        http.setRequestProperty("User-Agent", "Ferride/Android")
        http.setRequestProperty("Accept-Encoding", "identity")
        try {
            when (val code = http.responseCode) {
                in 200..299 -> {
                    require(http.contentLengthLong <= limit) { "This file is too large for Ferride" }
                    return http.inputStream.use { stream -> stream.readLimited(limit) }
                }
                301, 302, 303, 307, 308 -> next = verifiedCdnRedirect(next, http.getHeaderField("Location").orEmpty())
                429 -> error("Open VSX is busy. Try again later.")
                else -> error("Open VSX returned HTTP $code")
            }
        } finally {
            http.disconnect()
        }
    }
    error("Too many Open VSX redirects")
}
