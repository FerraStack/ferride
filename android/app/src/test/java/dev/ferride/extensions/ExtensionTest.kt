package dev.ferride.extensions

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.ferride.editor.RustEditorModel
import dev.ferride.theme.VsCodeTheme
import dev.ferride.workbench.FakeWorkspaceBackend
import dev.ferride.workbench.WorkbenchState
import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

internal fun sampleVsix(
    extra: Pair<String, String>? = null,
    manifest: String = "",
    source: String = "./themes/blue.json",
    version: String = "1.0.0",
): ByteArray {
    val files = linkedMapOf(
        "extension/package.json" to """
            {"publisher":"test","name":"test-pack","version":"$version",$manifest
             "displayName":"Skyline","license":"MIT","contributes":{
             "themes":[{"label":"Sky Light","uiTheme":"vs","path":"$source"}],
             "snippets":[{"path":"./snippets/extra.code-snippets"}]}}
        """,
        "extension/themes/blue.json" to """
            { // light theme without an explicit type
             "colors":{"editor.background":"#dfefff","editor.foreground":"#242a33",},
            }
        """,
        "extension/snippets/extra.code-snippets" to """
            {"starter":{"scope":"rust,typescript","prefix":"starter","body":["fn main() {}","$0"]}}
        """,
        "extension/LICENSE.txt" to "MIT test notice",
        "extension/ignored.js" to "do not install this",
        "extension/ignored.json" to "do not persist unrelated files",
    )
    extra?.let { files[it.first] = it.second }
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
        for ((path, data) in files) {
            zip.putNextEntry(ZipEntry(path))
            zip.write(data.encodeToByteArray())
            zip.closeEntry()
        }
    }
    return out.toByteArray()
}

@RunWith(AndroidJUnit4::class)
class ExtensionTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun staticArchiveRetainsOnlyContributionsAndNotices() {
        val bytes = sampleVsix()
        val candidate = Vsix.read(bytes)
        val pack = candidate.pack
        assertFalse(pack.themes.single().isDark)
        assertEquals("Sky Light · test.test-pack", pack.themes.single().name)
        assertEquals(setOf("rust", "typescript"), pack.snippets.keys)
        assertEquals("starter", pack.snippets.getValue("rust").single().name)
        assertEquals("MIT test notice", pack.notices)
        assertFalse(pack.fromRegistry)
        assertFalse(candidate.record.decodeToString().contains("do not"))
        val store = ExtensionStore(tmp.root)
        store.install(candidate)
        store.enable(pack.id, false)
        val persisted = store.installed { error("Invalid $it") }.single()
        assertFalse(persisted.enabled)
        assertEquals(pack.digest, persisted.digest)
        assertEquals(pack.snippets, persisted.snippets)
        assertEquals(pack.notices, persisted.notices)
        store.enable(pack.id, true)
        assertTrue(store.installed { error(it) }.single().enabled)
        store.remove(pack.id)
        assertTrue(store.installed { error(it) }.isEmpty())
    }

    @Test
    fun applyingDisablingAndRemovingAPackPreservesPersonalFilesAndOtherSettings() {
        val state = WorkbenchState(
            FakeWorkspaceBackend(modelFactory = RustEditorModel::create),
            CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined, extensionRoot = tmp.root,
        )
        state.start("src/main.rs")
        val own = dev.ferride.editor.Snippet("mine", listOf("mine"), "text", null)
        state.snippetLoader = { listOf(own) }
        state.updateSettings { it.copy(fontSize = 20) }
        val manager = state.extensions
        manager.importLocal { sampleVsix().inputStream() }
        assertNull(manager.error)
        assertTrue(state.extraThemes.isEmpty())
        assertEquals(listOf(own), state.snippetsFor(state.activeTab))
        manager.install()
        assertNull(manager.error)
        val pack = manager.installed.single()
        val name = state.extraThemes.single().name
        manager.applyTheme(name)
        assertEquals(name, state.colors.name)
        assertEquals(listOf("mine", "starter"), state.snippetsFor(state.activeTab).map { it.name })
        manager.importLocal { sampleVsix(manifest = "\"main\":\"index.js\",").inputStream() }
        assertNotNull(manager.error)
        assertEquals(pack, manager.installed.single())
        manager.enable(pack)
        assertTrue(state.extraThemes.isEmpty())
        assertTrue(state.settings.autoDetectColorScheme)
        assertEquals(20, state.settings.fontSize)
        assertEquals(listOf(own), state.snippetsFor(state.activeTab))
        manager.remove(manager.installed.single())
        assertTrue(manager.installed.isEmpty())
    }

    @Test
    fun onlyInstalledEnabledMatchingTemplatesCanBeInsertedFromTheirPreview() {
        val state = WorkbenchState(
            FakeWorkspaceBackend(modelFactory = RustEditorModel::create),
            CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined, extensionRoot = tmp.root,
        )
        state.start("src/main.rs")
        val editor = checkNotNull(state.activeModel)
        val original = editor.text()
        val manager = state.extensions
        manager.importLocal { sampleVsix().inputStream() }
        val pack = checkNotNull(manager.preview).pack
        val snippet = pack.snippets.getValue("rust").single()
        manager.insert(pack, snippet)
        assertEquals(original, editor.text())
        manager.install()
        assertEquals("main.rs", manager.insertionFile(pack, snippet))
        assertNull(manager.insertionFile(pack, snippet.copy(fromExtension = false)))
        assertNull(manager.insertionFile(pack, snippet.copy(body = "different")))
        editor.selection = dev.ferride.editor.Sel(0, 2)
        manager.insert(pack, snippet)
        assertEquals(original, editor.text())
        editor.selection = dev.ferride.editor.Sel(0, 0)
        manager.insert(pack, snippet)
        assertEquals("fn main() {}\n" + original, editor.text())
        assertFalse(manager.visible)
        manager.enable(pack)
        assertNull(manager.insertionFile(pack, snippet))
        assertNull(manager.insertionFile(manager.installed.single(), snippet))
    }

    @Test
    fun extensionSnippetsDoNotReadTheClipboard() {
        val state = WorkbenchState(
            FakeWorkspaceBackend(modelFactory = RustEditorModel::create),
            CoroutineScope(Dispatchers.Unconfined), Dispatchers.Unconfined, extensionRoot = tmp.root,
        )
        state.start("src/main.rs")
        val json = """{"clip":{"scope":"rust","prefix":"clip","body":"[${'$'}{CLIPBOARD:empty}]"}}"""
        val candidate = Vsix.read(sampleVsix("extension/snippets/extra.code-snippets" to json))
        val snippet = candidate.pack.snippets.getValue("rust").single()
        var reads = 0
        state.getClipboard = { reads++; "private" }
        state.insertSnippet(snippet)
        assertEquals(0, reads)
        assertTrue(state.activeModel!!.text().contains("[empty]"))
        state.insertSnippet(snippet.copy(fromExtension = false))
        assertEquals(1, reads)
        assertTrue(state.activeModel!!.text().contains("[private]"))
    }

    @Test
    fun themeInheritanceStaysInsideThePackAndSurvivesRestart() {
        val child = "extension/more/sky.json"
        val file = """{"include":"../themes/blue.json","colors":{"editor.foreground":"#111111"}}"""
        val candidate = Vsix.read(sampleVsix(child to file, source = "./more/sky.json"))
        val store = ExtensionStore(tmp.root)
        store.install(candidate)
        val theme = store.installed { error(it) }.single().themes.single()
        assertEquals(VsCodeTheme.parseColor("#dfefff"), theme.editorBackground)
        assertEquals(VsCodeTheme.parseColor("#111111"), theme.editorForeground)
        for (invalid in listOf("sky.json", "../../themes/blue.json", "https://example.org/blue.json",
            "/themes/blue.json", "file:theme.json", "../ignored.js", "./missing.json")) {
            val bytes = sampleVsix(child to file.replace("../themes/blue.json", invalid), source = "more/sky.json")
            assertTrue(invalid, runCatching { Vsix.read(bytes) }.isFailure)
        }
    }

    @Test
    fun refusesTraversalExecutablesBombsAndMalformedJson() {
        for (bad in listOf(
            sampleVsix("../outside" to "x"),
            sampleVsix("extension/dir/../themes/blue.json" to "x"),
            sampleVsix("extension/THEMES/BLUE.JSON" to "x"),
            sampleVsix("extension/large.json" to "x".repeat(1024 * 1024 + 1)),
            sampleVsix(manifest = "\"browser\":\"main.js\","),
            sampleVsix(manifest = "\"main\":\"index.js\","),
            sampleVsix(source = "../themes/blue.json"),
            sampleVsix(version = "../../a"),
            sampleVsix("extension/themes/blue.json" to "{\"colors\":" + "[".repeat(2000)),
            sampleVsix("extension/themes/blue.json" to "{\"colors\":{},\"colors\":{\"a\":\"#222\"}}"),
            byteArrayOf(2, 4),
        )) assertTrue(runCatching { Vsix.read(bad) }.isFailure)
        assertTrue(runCatching { ByteArray(21).inputStream().readLimited(20) }.isFailure)
    }

    @Test
    fun registryChecksChecksumIdentityAndRedirects() {
        val base = "https://open-vsx.org/api/test/test-pack/1.0.0/file/"
        val cdn = "https://openvsx.eclipsecontent.org/test/test-pack/1.0.0/"
        val origin = URI(base + "pack.vsix")
        assertEquals(URI(cdn + "pack.vsix"), verifiedCdnRedirect(origin, cdn + "pack.vsix"))
        for (url in listOf("http://openvsx.eclipsecontent.org/test/test-pack/1.0.0/pack.vsix",
            "https://openvsx.eclipsecontent.org.other.org/", "https://user@openvsx.eclipsecontent.org/", cdn + "other")) {
            assertTrue(runCatching { verifiedCdnRedirect(origin, url) }.isFailure)
        }
        val meta = """{"namespace":"test","name":"test-pack","version":"1.0.0","files":{
            "manifest":"${base}package.json","sha256":"${base}pack.sha256","download":"${base}pack.vsix"}}"""
        var bytes = sampleVsix()
        var expected = bytes.sha256()
        val registry = OpenVsx { url, _ ->
            when {
                url.rawPath.endsWith(".vsix") -> bytes
                url.rawPath.endsWith(".sha256") -> expected.encodeToByteArray()
                url.rawPath.endsWith(".json") -> """{"contributes":{"themes":[{}]}}""".encodeToByteArray()
                else -> meta.encodeToByteArray()
            }
        }
        val item = Listing(Release("test", "test-pack", "1.0.0"), "", "")
        assertTrue(registry.preview(item).pack.fromRegistry)
        bytes = sampleVsix(version = "1.0.1")
        assertTrue(runCatching { registry.preview(item) }.isFailure)
        expected = bytes.sha256()
        assertTrue(runCatching { registry.preview(item) }.isFailure)
    }

    @Test
    fun realCatalogSearchAndPinnedPackages() {
        org.junit.Assume.assumeTrue(System.getenv("FERRIDE_LIVE_CATALOG") == "true")
        val client = OpenVsx()
        val hits = client.search(Category.Themes, "github")
        assertTrue(hits.entries.any { it.release.id == "github.github-vscode-theme" })
        val store = ExtensionStore(tmp.root)
        for (group in Category.entries) {
            for (item in group.picks) {
                val candidate = client.preview(item)
                assertTrue(candidate.pack.fromRegistry)
                assertEquals(item.pinnedDigest, candidate.pack.digest)
                if (group == Category.Themes) assertTrue(candidate.pack.themes.isNotEmpty())
                else assertTrue(candidate.pack.snippetCount > 0)
                store.install(candidate)
            }
        }
        assertEquals(4, store.installed { error("Cannot reload $it") }.size)
    }
}
