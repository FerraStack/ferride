package dev.ferride.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import dev.ferride.theme.BuiltInThemes
import dev.ferride.theme.CatppuccinLatte
import dev.ferride.theme.FerraStackEmber
import dev.ferride.theme.TokyoNight
import dev.ferride.workbench.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class UiPolishTest {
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
