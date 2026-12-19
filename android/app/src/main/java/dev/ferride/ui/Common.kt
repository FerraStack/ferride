package dev.ferride.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ferride.core.StyleKind
import dev.ferride.editor.EditorStyle
import dev.ferride.theme.LocalWorkbenchColors
import dev.ferride.theme.WorkbenchColors
import dev.ferride.workbench.Languages
import dev.ferride.workbench.Settings

/** A square, touch-friendly icon button with smooth rounded press feedback. */
@Composable
fun BarIcon(
    icon: ImageVector,
    description: String,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    iconSize: Dp = 22.dp,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val c = LocalWorkbenchColors.current
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .size(size)
            .tactilePressSurface(interaction, c.listHoverBackground, cornerRadius = 8.dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                enabled = enabled,
                onClickLabel = description,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = description, tint = if (enabled) tint else tint.copy(alpha = 0.4f), modifier = Modifier.size(iconSize))
    }
}

/** Semantics metadata exposing the file-type label and resolved WCAG tint on vector [FileIcon]s. */
internal val FileIconLabel = SemanticsPropertyKey<String>("FileIconLabel")
internal val FileIconTint = SemanticsPropertyKey<Color>("FileIconTint")

/** Crisp category vector file icon, tinted to keep WCAG AA contrast against [background]. */
@Composable
fun FileIcon(name: String, background: Color, modifier: Modifier = Modifier) {
    val (label, color) = fileBadge(name)
    val tint = badgeColorOn(color, background)
    Box(
        modifier
            .width(20.dp)
            .semantics {
                this[FileIconLabel] = label
                this[FileIconTint] = tint
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = FileIcons.forName(name),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(16.dp),
        )
    }
}

/**
 * The surfaces a badge can sit on, composited the way they render: the root chrome is opaque, the side bar
 * and the editor column paint over it, and rows/tabs/panels paint over those. A translucent theme colour
 * therefore never contrasts against black or the wrong layer.
 */
internal fun WorkbenchColors.chromeSurface(): Color = workbenchChrome(activityBarBackground)

internal fun WorkbenchColors.sideBarSurface(): Color = sideBarBackground.compositeOver(chromeSurface())

internal fun WorkbenchColors.editorSurface(): Color = editorBackground.compositeOver(chromeSurface())

/** Tabs and breadcrumbs sit in the editor area, which paints the editor background a second time over [editorSurface]. */
internal fun WorkbenchColors.editorContentSurface(): Color = editorBackground.compositeOver(editorSurface())

/**
 * The quick input (command palette) panel is painted on an opaque base, the editor surface, so what its text and
 * badges sit on never depends on the surface under the overlay (a docked side bar, a tab strip) and an editor-matched
 * ink stays readable under a translucent quick input colour. Base, then the panel coat, then each row's own coat.
 * The scrim is drawn before the panel and does not reach it.
 */
internal fun WorkbenchColors.paletteBaseSurface(): Color = editorSurface()

internal fun WorkbenchColors.palettePanelSurface(): Color = quickInputBackground.compositeOver(paletteBaseSurface())

internal fun WorkbenchColors.paletteRowSurface(selected: Boolean): Color =
    (if (selected) listActiveSelectionBackground else quickInputBackground).compositeOver(palettePanelSurface())

/** Small (9 sp) badge lettering is not large text: it needs the WCAG AA ratio for body text. */
internal const val BADGE_MIN_CONTRAST = 4.5f

/** Headroom over a required contrast ratio that absorbs 8-bit rounding of a rendered, layered surface (up to 3 steps per channel, about 4 % of contrast on a mid-grey surface). */
internal const val RENDER_ROUNDING_HEADROOM = 1.05f

/** Keep the file-type hue when it meets [BADGE_MIN_CONTRAST] on this (already composited) surface; otherwise move it toward black or white. */
internal fun badgeColorOn(color: Color, background: Color): Color = readableOn(color, background, BADGE_MIN_CONTRAST)

/** [color] when it reaches [minContrast] on [background] (already composited), else the nearest step toward black or white that does. */
internal fun readableOn(color: Color, background: Color, minContrast: Float = BADGE_MIN_CONTRAST): Color {
    val surface = background.compositeOver(Color.Black).luminance() + 0.05f
    // The frame stores each layer as 8-bit channels: a surface stacked from several translucent coats lands a step or
    // two away from the float composite, which is enough to turn an exact 4.5:1 into 4.49:1 once rendered. Aim a little
    // higher (5 %) so the ratio measured on the rendered pixels still reaches [minContrast].
    val target = minContrast * RENDER_ROUNDING_HEADROOM
    fun passes(candidate: Color): Boolean {
        val ink = candidate.compositeOver(background).compositeOver(Color.Black).luminance() + 0.05f
        return maxOf(ink, surface) / minOf(ink, surface) >= target
    }
    if (passes(color)) return color
    val endpoint = if (surface / 0.05f >= 1.05f / surface) Color.Black else Color.White
    // Take bounded steps to keep enough of the original hue without trusting a fixed tint on every surface.
    for (step in 1..10) {
        val candidate = lerp(color, endpoint, step / 10f)
        if (passes(candidate)) return candidate
    }
    return endpoint
}

fun fileBadge(name: String): Pair<String, Color> {
    when (name) {
        ".bashrc", ".zshrc", ".profile", ".bash_profile", "PKGBUILD" -> return ">_" to Color(0xFF8DC149)
        "Cargo.lock" -> return "⚙" to Color(0xFF9C9C9C)
    }
    return when (name.substringAfterLast('.', "").lowercase()) {
        "rs" -> "RS" to Color(0xFFDEA584)
        "py" -> "PY" to Color(0xFF4B8BBE)
        "ts", "mts", "cts" -> "TS" to Color(0xFF3178C6)
        "tsx" -> "TSX" to Color(0xFF3178C6)
        "js", "mjs", "cjs" -> "JS" to Color(0xFFE8D44D)
        "jsx" -> "JSX" to Color(0xFFE8D44D)
        "json" -> "{}" to Color(0xFFCBCB41)
        "md", "markdown" -> "M↓" to Color(0xFF519ABA)
        "toml" -> "⚙" to Color(0xFF9C9C9C)
        "c" -> "C" to Color(0xFF519ABA)
        "h" -> "H" to Color(0xFFA074C4)
        "cpp", "cc", "cxx", "hpp", "hh", "hxx" -> "C++" to Color(0xFF519ABA)
        "go" -> "GO" to Color(0xFF519ABA)
        "java" -> "J" to Color(0xFFCC3E44)
        "kt", "kts" -> "K" to Color(0xFFA074C4)
        "html", "htm" -> "<>" to Color(0xFFE37933)
        "css" -> "#" to Color(0xFF519ABA)
        "yaml", "yml" -> "!" to Color(0xFFA074C4)
        "sh", "bash", "zsh" -> ">_" to Color(0xFF8DC149)
        "sql" -> "DB" to Color(0xFFF55385)
        else -> "≡" to Color(0xFF9C9C9C)
    }
}

/** The status bar's language mode label for a language id (`null` = Plain Text). */
fun languageDisplayName(id: String?): String = Languages.displayName(id)

/** Workbench colors + settings → what the editor view draws with. */
fun editorStyle(
    colors: WorkbenchColors,
    settings: Settings,
    wordWrap: Boolean = settings.wordWrap ?: false,
    minimap: Boolean = settings.minimap ?: false,
) = EditorStyle(
    background = colors.editorBackground.toArgb(),
    foreground = colors.editorForeground.toArgb(),
    lineHighlight = colors.editorLineHighlight.toArgb(),
    selection = colors.editorSelection.toArgb(),
    cursor = colors.editorCursor.toArgb(),
    lineNumber = colors.editorLineNumber.toArgb(),
    lineNumberActive = colors.editorLineNumberActive.toArgb(),
    indentGuide = colors.editorIndentGuide.toArgb(),
    tokens = StyleKind.entries.associateWith { colors.token(it).toArgb() },
    tokenStyles = colors.tokenStyles,
    kindColors = colors.kindColors || !colors.tokenStyles.available,
    findMatch = colors.findMatchBackground.toArgb(),
    findMatchCurrent = colors.findMatchCurrentBackground.toArgb(),
    error = colors.errorSquiggle.toArgb(),
    warning = colors.warningSquiggle.toArgb(),
    info = colors.infoSquiggle.toArgb(),
    scrollbar = colors.scrollbarSlider.toArgb(),
    handle = colors.focusBorder.toArgb(),
    wordWrap = wordWrap,
    minimap = minimap,
    minimapSlider = colors.minimapSliderBackground.toArgb(),
    fontSizeSp = settings.fontSize.toFloat(),
    fontFamily = settings.fontFamily,
    lineHeight = settings.lineHeight,
    tabSize = settings.tabSize,
    insertSpaces = settings.insertSpaces,
    lineNumbers = settings.lineNumbers,
    indentGuides = settings.renderIndentGuides,
    highlightActiveLine = settings.highlightActiveLine,
    bracketPairs = settings.bracketPairColorization,
    bracketColors = if (colors.isDark) {
        listOf(0xFFFFD700.toInt(), 0xFFDA70D6.toInt(), 0xFF179FFF.toInt())
    } else {
        listOf(0xFF0431FA.toInt(), 0xFF319331.toInt(), 0xFF7B3814.toInt())
    },
)

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    val c = LocalWorkbenchColors.current
    Text(
        text.uppercase(),
        color = c.sideBarTitleForeground,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.6.sp,
        modifier = modifier,
    )
}

/** Small rounded count badge (problems, search results). */
@Composable
fun CountBadge(count: Int, modifier: Modifier = Modifier) {
    val c = LocalWorkbenchColors.current
    Box(
        modifier.background(c.badgeBackground, RoundedCornerShape(50)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            count.toString(),
            color = c.badgeForeground,
            fontSize = 10.sp,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
        )
    }
}

/**
 * Dialog buttons that wrap onto a new line instead of running past the dialog edge (a three-button
 * dialog at a large font scale), right-aligned like Material's own button row.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DialogButtonRow(content: @Composable () -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
    ) { content() }
}
