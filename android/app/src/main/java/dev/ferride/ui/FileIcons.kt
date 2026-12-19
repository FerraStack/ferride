package dev.ferride.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Crisp 24x24 vector glyphs per file category, tinted at render time with
 * [badgeColorOn] so every theme preserves WCAG AA contrast.
 */
internal object FileIcons {
    fun forName(name: String): ImageVector {
        when (name) {
            ".bashrc", ".zshrc", ".profile", ".bash_profile", "PKGBUILD", "Makefile", "Dockerfile" -> return Terminal
            "Cargo.lock", "package-lock.json", "yarn.lock", "pnpm-lock.yaml" -> return Lock
            ".gitignore", ".gitattributes", ".gitmodules" -> return Git
        }
        return when (name.substringAfterLast('.', "").lowercase()) {
            "rs", "go", "c", "h", "cpp", "cc", "cxx", "hpp", "hh", "hxx", "java", "kt", "kts",
            "ts", "mts", "cts", "tsx", "js", "mjs", "cjs", "jsx", "py", "rb", "zig", "swift" -> Code
            "html", "htm", "xml", "svg", "vue" -> Markup
            "css", "scss", "sass", "less" -> Style
            "json", "jsonc", "yaml", "yml" -> Braces
            "toml", "ini", "conf", "properties", "env", "gradle" -> Config
            "lock" -> Lock
            "md", "markdown", "txt", "rst" -> Document
            "sh", "bash", "zsh", "fish" -> Terminal
            "sql", "db", "sqlite" -> Database
            "png", "jpg", "jpeg", "webp", "gif", "ico", "bmp" -> Image
            else -> GenericFile
        }
    }

    private fun icon(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply(block).build()

    private fun ImageVector.Builder.stroke(width: Float = 1.9f, block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit) =
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = width,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = block,
        )

    private fun ImageVector.Builder.fill(block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit) =
        path(fill = SolidColor(Color.Black), pathBuilder = block)

    private fun ImageVector.Builder.dot(cx: Float, cy: Float, r: Float) =
        fill {
            moveTo(cx + r, cy)
            arcTo(r, r, 0f, true, true, cx - r, cy)
            arcTo(r, r, 0f, true, true, cx + r, cy)
            close()
        }

    /** `< / >` code glyph */
    val Code: ImageVector by lazy {
        icon("FileCode") {
            stroke(2f) {
                moveTo(8f, 7f); lineTo(3f, 12f); lineTo(8f, 17f)
                moveTo(16f, 7f); lineTo(21f, 12f); lineTo(16f, 17f)
                moveTo(13.5f, 5.5f); lineTo(10.5f, 18.5f)
            }
        }
    }

    /** `< >` markup glyph */
    val Markup: ImageVector by lazy {
        icon("FileMarkup") {
            stroke(2f) {
                moveTo(9f, 6.5f); lineTo(3.5f, 12f); lineTo(9f, 17.5f)
                moveTo(15f, 6.5f); lineTo(20.5f, 12f); lineTo(15f, 17.5f)
            }
        }
    }

    /** `#` stylesheet glyph */
    val Style: ImageVector by lazy {
        icon("FileStyle") {
            stroke(2f) {
                moveTo(5f, 9f); lineTo(19f, 9f)
                moveTo(4f, 15f); lineTo(18f, 15f)
                moveTo(10.5f, 4.5f); lineTo(8f, 19.5f)
                moveTo(16.5f, 4.5f); lineTo(14f, 19.5f)
            }
        }
    }

    /** `{ }` structured data glyph */
    val Braces: ImageVector by lazy {
        icon("FileBraces") {
            stroke(2f) {
                moveTo(8.5f, 4.5f)
                curveTo(6.5f, 4.5f, 6f, 5.8f, 6f, 7.5f)
                lineTo(6f, 9.8f)
                curveTo(6f, 11f, 5f, 12f, 3.8f, 12f)
                curveTo(5f, 12f, 6f, 13f, 6f, 14.2f)
                lineTo(6f, 16.5f)
                curveTo(6f, 18.2f, 6.5f, 19.5f, 8.5f, 19.5f)

                moveTo(15.5f, 4.5f)
                curveTo(17.5f, 4.5f, 18f, 5.8f, 18f, 7.5f)
                lineTo(18f, 9.8f)
                curveTo(18f, 11f, 19f, 12f, 20.2f, 12f)
                curveTo(19f, 12f, 18f, 13f, 18f, 14.2f)
                lineTo(18f, 16.5f)
                curveTo(18f, 18.2f, 17.5f, 19.5f, 15.5f, 19.5f)
            }
        }
    }

    /** `>_` shell / script glyph */
    val Terminal: ImageVector by lazy {
        icon("FileTerminal") {
            stroke(2f) {
                moveTo(4.5f, 7.5f); lineTo(10f, 12f); lineTo(4.5f, 16.5f)
                moveTo(12f, 16.5f); lineTo(19.5f, 16.5f)
            }
        }
    }

    /** Config gear-like sliders glyph */
    val Config: ImageVector by lazy {
        icon("FileConfig") {
            stroke(1.9f) {
                moveTo(4f, 8f); lineTo(20f, 8f)
                moveTo(4f, 16f); lineTo(20f, 16f)
            }
            dot(9f, 8f, 2.3f)
            dot(15f, 16f, 2.3f)
        }
    }

    /** Lockfile glyph */
    val Lock: ImageVector by lazy {
        icon("FileLock") {
            stroke(1.9f) {
                moveTo(6.5f, 11f); lineTo(17.5f, 11f)
                quadTo(19f, 11f, 19f, 12.5f); lineTo(19f, 18.5f)
                quadTo(19f, 20f, 17.5f, 20f); lineTo(6.5f, 20f)
                quadTo(5f, 20f, 5f, 18.5f); lineTo(5f, 12.5f)
                quadTo(5f, 11f, 6.5f, 11f); close()
                moveTo(8.5f, 11f); lineTo(8.5f, 8f)
                arcTo(3.5f, 3.5f, 0f, false, true, 15.5f, 8f); lineTo(15.5f, 11f)
            }
        }
    }

    /** Git branch glyph */
    val Git: ImageVector by lazy {
        icon("FileGit") {
            stroke(1.9f) {
                moveTo(7f, 6f); lineTo(7f, 18f)
                moveTo(17f, 6f); curveTo(17f, 13f, 7f, 11f, 7f, 18f)
            }
            dot(7f, 6f, 2.2f)
            dot(17f, 6f, 2.2f)
            dot(7f, 18f, 2.2f)
        }
    }

    /** Database cylinder glyph */
    val Database: ImageVector by lazy {
        icon("FileDatabase") {
            stroke(1.8f) {
                moveTo(5f, 7f)
                curveTo(5f, 5.2f, 8.1f, 4f, 12f, 4f)
                curveTo(15.9f, 4f, 19f, 5.2f, 19f, 7f)
                curveTo(19f, 8.8f, 15.9f, 10f, 12f, 10f)
                curveTo(8.1f, 10f, 5f, 8.8f, 5f, 7f); close()
                moveTo(5f, 7f); lineTo(5f, 17f)
                curveTo(5f, 18.8f, 8.1f, 20f, 12f, 20f)
                curveTo(15.9f, 20f, 19f, 18.8f, 19f, 17f); lineTo(19f, 7f)
                moveTo(5f, 12f)
                curveTo(5f, 13.8f, 8.1f, 15f, 12f, 15f)
                curveTo(15.9f, 15f, 19f, 13.8f, 19f, 12f)
            }
        }
    }

    /** Markdown / text document glyph */
    val Document: ImageVector by lazy {
        icon("FileDocument") {
            stroke(1.8f) {
                moveTo(6f, 4f); lineTo(14f, 4f); lineTo(19f, 9f); lineTo(19f, 20f); lineTo(6f, 20f); close()
                moveTo(14f, 4f); lineTo(14f, 9f); lineTo(19f, 9f)
                moveTo(9f, 13f); lineTo(16f, 13f)
                moveTo(9f, 16.5f); lineTo(14f, 16.5f)
            }
        }
    }

    /** Image frame glyph */
    val Image: ImageVector by lazy {
        icon("FileImage") {
            stroke(1.8f) {
                moveTo(4.5f, 6f); lineTo(19.5f, 6f); lineTo(19.5f, 18f); lineTo(4.5f, 18f); close()
                moveTo(5f, 16.5f); lineTo(9.5f, 12f); lineTo(13f, 15f); lineTo(16f, 12.5f); lineTo(19f, 16.5f)
            }
            dot(8.5f, 10f, 1.5f)
        }
    }

    /** Clean folded page fallback */
    val GenericFile: ImageVector by lazy {
        icon("FileGeneric") {
            stroke(1.8f) {
                moveTo(6f, 4f); lineTo(14f, 4f); lineTo(19f, 9f); lineTo(19f, 20f); lineTo(6f, 20f); close()
                moveTo(14f, 4f); lineTo(14f, 9f); lineTo(19f, 9f)
            }
        }
    }
}
