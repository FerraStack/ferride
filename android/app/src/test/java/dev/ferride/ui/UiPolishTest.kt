package dev.ferride.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import dev.ferride.theme.BuiltInThemes
import dev.ferride.theme.CatppuccinLatte
import dev.ferride.theme.FerraStackEmber
import dev.ferride.theme.TokyoNight
import dev.ferride.workbench.Settings
import dev.ferride.workbench.spellingCandidate
import dev.ferride.editor.softBreakBefore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class UiPolishTest {
    @Test
    fun memberCallsWrapAtTheDotAndLongWordsKeepMoving() {
        val line = "        *counts.entry(word).or_insert(0) += 1;"
        assertEquals(line.indexOf(".or_insert"), softBreakBefore(line, 0, line.indexOf("ert(")))
        assertEquals(15, softBreakBefore("        some_long_identifier", 0, 15))
        assertEquals(6, softBreakBefore("123.45678", 0, 6))
        assertEquals(4, softBreakBefore("a..bcdef", 0, 4))
    }

    @Test
    fun onlyUnambiguousNearbySymbolsAreSuggested() {
        assertEquals("word_counts", spellingCandidate("word_count", sequenceOf("main", "word_counts", "word_counts")))
        assertEquals(null, spellingCandidate("word_count", sequenceOf("word_count", "word_counts")))
        assertEquals(null, spellingCandidate("word_count", sequenceOf("word_counts", "word_mount")))
        assertEquals(null, spellingCandidate("word_count", sequenceOf("word_length")))
    }

    @Test
    fun focusIsAdaptiveAndKeepsTheExplicitChoice() {
        assertTrue(!useFocusHeader("auto", false))
        assertTrue(useFocusHeader("auto", true))
        assertTrue(useFocusHeader("focus", false))
        assertTrue(!useFocusHeader("tabs", true))
        assertTrue(useFocusHeader("auto", keyboardUp = false, tabCount = 1))
        assertTrue(!useFocusHeader("classic", keyboardUp = true, tabCount = 1))
        assertEquals("classic", Settings.parse(Settings(phoneLayout = "classic").toJson()).phoneLayout)
        assertEquals("tabs", Settings.parse(Settings(phoneLayout = "tabs").toJson()).phoneLayout)
        assertEquals("auto", Settings.parse("""{"ferride.phoneLayout":"other"}""").phoneLayout)
    }

    private fun contrast(a: Color, b: Color): Float {
        val la = a.compositeOver(Color.Black).luminance() + 0.05f
        val lb = b.compositeOver(Color.Black).luminance() + 0.05f
        return maxOf(la, lb) / minOf(la, lb)
    }

    @Test
    fun allBuiltInThemesKeepFileBadgeContrast() {
        assertTrue(BuiltInThemes.containsAll(listOf(FerraStackEmber, TokyoNight, CatppuccinLatte)))
        val files = listOf("main.rs", "app.ts", "index.js", "script.py", "Main.kt", "README.md", "Cargo.lock", "config.json")
        for (theme in BuiltInThemes) {
            val surfaces = listOf(
                explorerRowSurface(theme, false),
                explorerRowSurface(theme, true),
                theme.tabActiveBackground.compositeOver(theme.editorGroupHeaderBackground.compositeOver(theme.editorContentSurface())),
                theme.tabInactiveBackground.compositeOver(theme.editorGroupHeaderBackground.compositeOver(theme.editorContentSurface())),
                theme.editorContentSurface(),
                theme.paletteRowSurface(false),
                theme.paletteRowSurface(true),
            )
            for (surface in surfaces) {
                for (name in files) {
                    val ink = badgeColorOn(fileBadge(name).second, surface)
                    val ratio = contrast(ink, surface)
                    assertTrue("${theme.name} / $name contrast $ratio < $BADGE_MIN_CONTRAST", ratio >= BADGE_MIN_CONTRAST)
                }
            }
        }
    }

    @Test
    fun allBuiltInThemesKeepReadableEditorAndRowText() {
        for (theme in BuiltInThemes) {
            assertTrue(
                "${theme.name} editor ink contrast",
                contrast(theme.editorForeground, theme.editorBackground) >= 4.5f,
            )
            assertTrue(
                "${theme.name} selected explorer ink contrast",
                contrast(theme.sideBarForeground, explorerRowSurface(theme, true)) >= 4.5f,
            )
            assertTrue(
                "${theme.name} palette row ink contrast",
                contrast(RowColors.pickerLabel(true, theme), theme.paletteRowSurface(true)) >= 4.5f,
            )
        }
    }

    @Test
    fun fileIconsMapCategoriesCleanly() {
        val names = listOf(
            "main.rs", "Main.kt", "index.tsx", "app.js", "script.py",
            "index.html", "style.css", "config.json", "Cargo.toml",
            "Cargo.lock", "README.md", "run.sh", ".gitignore", "schema.sql", "logo.png", "notes.bin",
        )
        for (name in names) {
            assertNotNull("icon for $name", FileIcons.forName(name))
        }
    }

    @Test
    fun commonSourceTypesCanBeToldApartWithoutColour() {
        val types = listOf("rs", "kt", "tsx", "js", "py", "java", "go", "c", "cpp", "h", "md", "txt")
        assertEquals(types.size, types.map { FileIcons.forName("a.$it").name }.toSet().size)
        for ((a, b) in listOf("ts" to "MTS", "js" to "jsx", "kt" to "kts", "cc" to "hpp", "md" to "markdown")) {
            assertEquals(FileIcons.forName("a.$a"), FileIcons.forName("file.b.$b"))
        }
    }

    @Test
    fun fontFamilyAndLineHeightSettingsRoundTripAndClamp() {
        val custom = Settings(fontFamily = Settings.FONT_SYSTEM_MONOSPACE, lineHeight = 1.6f)
        val parsed = Settings.parse(custom.toJson())
        assertEquals(Settings.FONT_SYSTEM_MONOSPACE, parsed.fontFamily)
        assertEquals(1.6f, parsed.lineHeight, 0.001f)

        val clampedHigh = Settings.parse("""{"editor.lineHeight": 9.0, "editor.fontFamily": ""}""")
        assertEquals(2.0f, clampedHigh.lineHeight, 0.001f)
        assertEquals(Settings.FONT_JETBRAINS_MONO, clampedHigh.fontFamily)

        val clampedLow = Settings.parse("""{"editor.lineHeight": 0.4}""")
        assertEquals(1.1f, clampedLow.lineHeight, 0.001f)
    }
}
