package dev.ferride.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Tag
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Title
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ferride.core.FerruxStatus
import dev.ferride.editor.EditorModel
import dev.ferride.scm.GitCommandIds
import dev.ferride.theme.LocalWorkbenchColors
import dev.ferride.workbench.CommandIds
import dev.ferride.workbench.EditorTab
import dev.ferride.workbench.PanelTab
import dev.ferride.workbench.SideView
import dev.ferride.workbench.TabKind
import dev.ferride.workbench.WorkbenchState
import kotlin.math.min

/** Test tags of the phone's status controls. */
internal const val PHONE_STATUS_BUTTON_TAG = "phone-status-button"
internal const val PHONE_STATUS_SHEET_TAG = "phone-status-sheet"
internal const val PHONE_STATUS_CONTENT_TAG = "phone-status-content"
internal const val PHONE_STATUS_ICON_TAG = "phone-status-icon"
internal const val PHONE_STATUS_BADGE_TAG = "phone-status-badge"

/** The largest font scale the count badge's text follows: a badge beside the icon must stay small (see [DiagnosticsBadge]). */
private const val BADGE_MAX_FONT_SCALE = 1.2f

/** The phone's bottom row (or keys row): a 1 dp rule and a 48 dp row. */
internal val PHONE_BOTTOM_ROW_HEIGHT = 49.dp

/** The status button's icon: 22 dp, centred in its 48 dp target. */
private val ICON_SIZE = 22.dp
private val ICON_RIGHT_EDGE = (48.dp - ICON_SIZE) / 2 + ICON_SIZE

/**
 * The status panel button (variant C «Пульт»): a 48 dp target at the left of the phone's bottom row and of the keys
 * row. Its badge shows the errors, or the warnings when there are none; the accessible name says the counts in words,
 * so the state does not depend on colour.
 */
@Composable
internal fun PhoneStatusButton(state: WorkbenchState, open: Boolean, onClick: () -> Unit) {
    val c = LocalWorkbenchColors.current
    val errors = state.errorCount
    val warnings = state.warningCount
    val name = listOfNotNull(
        "Status panel",
        if (errors > 0) countText(errors, "error") else null,
        if (warnings > 0) countText(warnings, "warning") else null,
    ).joinToString(", ")
    Box(
        Modifier
            .size(48.dp)
            .testTag(PHONE_STATUS_BUTTON_TAG)
            .semantics(mergeDescendants = true) {
                contentDescription = name
                selected = open
            }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(width = 40.dp, height = 36.dp)
                .background(if (open) c.listActiveSelectionBackground else Color.Transparent, RoundedCornerShape(6.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Outlined.Dashboard,
                null,
                tint = c.activityBarForeground,
                modifier = Modifier.size(ICON_SIZE).testTag(PHONE_STATUS_ICON_TAG),
            )
        }
        if (errors > 0 || warnings > 0) {
            // Beside the glyph's top-right corner, not over it: the icon is centred in the 48 dp target, so its right edge
            // is at (48 - 22) / 2 + 22 = 35 dp, and the badge starts 1 dp past it. Its height (14 dp) stays at the top.
            DiagnosticsBadge(errors, warnings, Modifier.align(Alignment.TopStart).offset(x = ICON_RIGHT_EDGE + 1.dp))
        }
    }
}

/**
 * The count pill on the button. Its shape says what it counts (a circle for errors, a triangle for warnings), so it
 * stays readable without colour. Errors win: the warning count is shown only when there are no errors.
 */
@Composable
private fun DiagnosticsBadge(errors: Int, warnings: Int, modifier: Modifier) {
    val c = LocalWorkbenchColors.current
    val isError = errors > 0
    val background = if (isError) c.errorForeground else c.warningForeground
    // Whichever of dark or white text has the higher contrast (the two are equal near a relative luminance of 0.18).
    val content = if (background.luminance() > 0.18f) Color(0xFF1F1F1F) else Color.White
    val density = LocalDensity.current
    // Bounded at large text: the badge's text follows the font scale only up to 1.2, so the 14 dp pill keeps its height
    // and the count fits in it. The accessible name still says the counts in full.
    CompositionLocalProvider(
        LocalDensity provides Density(density.density, min(density.fontScale, BADGE_MAX_FONT_SCALE)),
    ) {
        Row(
            modifier
                .testTag(PHONE_STATUS_BADGE_TAG)
                .height(14.dp)
                .background(background, RoundedCornerShape(7.dp))
                .padding(horizontal = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (isError) Icons.Outlined.ErrorOutline else Icons.Outlined.WarningAmber,
                null,
                tint = content,
                modifier = Modifier.size(9.dp),
            )
            Spacer(Modifier.width(2.dp))
            // Its own line height: the text does not inherit the 24 sp line of the bar's text style.
            Text(
                (if (isError) errors else warnings).toString(),
                color = content,
                fontSize = 10.sp,
                lineHeight = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

/**
 * The phone's bottom row while the keyboard is down: the status panel button, then Files, Search, Source Control and
 * Terminal, each with its existing action. It replaces the status bar and the bottom Activity Bar. With the keyboard
 * up and no keys to show ([showViews] false), only the button is drawn, so the panel stays reachable.
 */
@Composable
fun PhoneNavRow(state: WorkbenchState, open: Boolean, showViews: Boolean, onStatus: () -> Unit) {
    val c = LocalWorkbenchColors.current
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.panelBorder))
        Row(
            Modifier.fillMaxWidth().height(48.dp).background(c.activityBarBackground),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PhoneStatusButton(state, open, onStatus)
            if (showViews) {
                Box(Modifier.width(1.dp).height(24.dp).background(c.panelBorder))
                PhoneViewItem(state, SideView.Explorer)
                PhoneViewItem(state, SideView.Search)
                PhoneViewItem(state, SideView.SourceControl)
                ActivityItem(
                    Icons.Outlined.Terminal,
                    "Terminal",
                    active = state.panelVisible && state.panelTab == PanelTab.Terminal,
                    vertical = false,
                    modifier = Modifier.weight(1f),
                ) { state.commands.execute(CommandIds.TOGGLE_TERMINAL) }
            }
        }
    }
}

/** One view of the phone's bottom row, marked like the Activity Bar marks it. */
@Composable
private fun RowScope.PhoneViewItem(state: WorkbenchState, view: SideView) {
    val active = state.activeView == view && state.sideBarVisible && state.activeTab?.kind != TabKind.Settings
    val badge = if (view == SideView.SourceControl) state.scm.count else 0
    // "Files" is the name the phone row uses for the Explorer view.
    val label = if (view == SideView.Explorer) "Files" else view.title
    ActivityItem(view.icon(), label, active, vertical = false, modifier = Modifier.weight(1f), badge = badge) {
        state.showView(view)
    }
}

/**
 * The status panel: a standard modal bottom sheet with the project's tiles, then the active file's (as in variant C).
 * A tile closes the sheet before its action runs, so the panel, drawer or dialog it opens is not hidden behind it.
 * The sheet is a dialog window, so the workbench behind it takes no touches, focus or key events; Back and a tap
 * outside close it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhoneStatusSheet(state: WorkbenchState, onDismiss: () -> Unit) {
    val c = LocalWorkbenchColors.current
    val tab = state.activeTab
    val model = tab?.model?.takeIf { !it.isClosed }
    // Larger text: two tiles a row, so every label has room to wrap (not to be cut).
    val columns = if (LocalDensity.current.fontScale >= 1.3f) 2 else 3
    // The tile grid is opened whole, not half-expanded: a half-expanded sheet is placed at half the window, and its tiles
    // then run off the bottom edge where they cannot be reached.
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.testTag(PHONE_STATUS_SHEET_TAG),
        containerColor = c.quickInputBackground,
        contentColor = c.inputForeground,
    ) {
        // Capped at 90% of the window: at the default font the tiles of a phone (360x800 to 412x915) fit without scrolling,
        // and at a large font the rest scrolls inside the sheet. The bottom space is inside the scroll region, so it counts
        // against the cap.
        val maxSheetHeight = LocalConfiguration.current.screenHeightDp.dp * 0.9f
        Column(
            Modifier
                .testTag(PHONE_STATUS_CONTENT_TAG)
                .fillMaxWidth()
                .heightIn(max = maxSheetHeight)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            SectionHeader("PROJECT")
            TileGrid(projectTiles(state, onDismiss), columns)
            if (tab != null && model != null) {
                SectionHeader(tab.name.uppercase())
                TileGrid(fileTiles(state, tab, model, onDismiss), columns)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** One tile of the sheet. [onClick] null: shown, not a button (a running Git operation). */
private class PhoneTile(
    val tag: String,
    val title: String,
    val subtitle: String?,
    val icon: ImageVector?,
    /** Errors and warnings, drawn as two counts instead of an icon. */
    val counts: Pair<Int, Int>? = null,
    val onClick: (() -> Unit)? = null,
)

/** Project tiles: the problems, Ferrux, the branch and its sync, notifications, extensions and settings. */
private fun projectTiles(state: WorkbenchState, dismiss: () -> Unit): List<PhoneTile> = buildList {
    val errors = state.errorCount
    val warnings = state.warningCount
    add(
        PhoneTile(
            tag = "problems",
            title = "Problems",
            subtitle = problemsText(errors, warnings),
            icon = null,
            counts = errors to warnings,
            onClick = { dismiss(); state.commands.execute(CommandIds.VIEW_PROBLEMS) },
        ),
    )
    add(
        PhoneTile(
            tag = "terminal",
            title = "Terminal",
            subtitle = ferruxTileText(state.ferrux),
            icon = Icons.Outlined.Terminal,
            onClick = { dismiss(); state.commands.execute(CommandIds.TOGGLE_TERMINAL) },
        ),
    )
    val head = state.scm.head
    val label = state.scm.headLabel
    if (head != null && label != null) {
        add(
            PhoneTile(
                tag = "branch",
                title = label,
                subtitle = "Switch branch",
                icon = Codicons.sourceControl,
                onClick = { dismiss(); state.commands.execute(GitCommandIds.CHECKOUT) },
            ),
        )
        when {
            state.scm.operation != null -> add(PhoneTile("sync", "Syncing", null, Codicons.sync))
            head.upstream != null -> add(
                PhoneTile(
                    tag = "sync",
                    title = "Sync",
                    subtitle = "${head.behind}↓ ${head.ahead}↑",
                    icon = Codicons.sync,
                    onClick = { dismiss(); state.commands.execute(GitCommandIds.SYNC) },
                ),
            )
            head.branch != null && head.commit != null -> add(
                PhoneTile(
                    tag = "publish",
                    title = "Publish",
                    subtitle = "No upstream branch",
                    icon = Codicons.cloudUpload,
                    onClick = { dismiss(); state.commands.execute(GitCommandIds.PUBLISH) },
                ),
            )
        }
    } else {
        // Not a Git repository, or no HEAD yet: the name is still known, so it opens the Source Control view.
        state.branch?.let { name ->
            add(
                PhoneTile(
                    tag = "branch",
                    title = name,
                    subtitle = "Source Control",
                    icon = Codicons.sourceControl,
                    onClick = { dismiss(); state.showView(SideView.SourceControl) },
                ),
            )
        }
    }
    add(
        PhoneTile(
            tag = "notifications",
            title = "Notifications",
            subtitle = "Output",
            icon = Icons.Outlined.Notifications,
            onClick = { dismiss(); state.showPanel(PanelTab.Output) },
        ),
    )
    add(
        PhoneTile(
            tag = "extensions",
            title = "Extensions",
            subtitle = "Languages",
            icon = Icons.Outlined.Extension,
            onClick = { dismiss(); state.showView(SideView.Languages) },
        ),
    )
    add(
        PhoneTile(
            tag = "settings",
            title = "Settings",
            subtitle = "All options",
            icon = Icons.Outlined.Settings,
            onClick = { dismiss(); state.commands.execute(CommandIds.OPEN_SETTINGS) },
        ),
    )
}

/**
 * The active file's tiles: caret or cursors, language, language server, indentation and encoding. Shown only with a
 * file open; the caret and the cursors come from the focused editor, as the status bar used to read them.
 */
private fun fileTiles(state: WorkbenchState, tab: EditorTab, model: EditorModel, dismiss: () -> Unit): List<PhoneTile> =
    buildList {
        val cursors = focusedCursors(state, model)
        val count = cursors.all.size
        add(
            PhoneTile(
                tag = "position",
                title = caretText(model, cursors.main.head),
                subtitle = if (count > 1) "$count cursors" else "Go to line",
                icon = Icons.Outlined.Tag,
                onClick = { dismiss(); state.commands.execute(CommandIds.GOTO_LINE) },
            ),
        )
        add(
            PhoneTile(
                tag = "language",
                title = languageDisplayName(model.language),
                subtitle = "Language",
                icon = Icons.Outlined.Code,
                onClick = { dismiss(); state.commands.execute(CommandIds.CHANGE_LANGUAGE_MODE) },
            ),
        )
        add(
            PhoneTile(
                tag = "lsp",
                title = state.lsp.statusSummary(tab),
                subtitle = "Language server",
                icon = Icons.Outlined.DataObject,
                onClick = { dismiss(); state.showView(SideView.Languages) },
            ),
        )
        val s = state.settings
        add(
            PhoneTile(
                tag = "indent",
                title = if (s.insertSpaces) "Spaces: ${s.tabSize}" else "Tab Size: ${s.tabSize}",
                subtitle = "Indentation",
                icon = Icons.Outlined.Tune,
                onClick = { dismiss(); state.openSettings() },
            ),
        )
        // VS Code's short form: "UTF-8", "Windows 1252". The line ending is read-only: Ferride has no picker for it.
        val enc = tab.encodingLabel.substringAfter('(').substringBefore(')')
        add(
            PhoneTile(
                tag = "encoding",
                title = "$enc · LF",
                subtitle = "Encoding",
                icon = Icons.Outlined.Title,
                onClick = { dismiss(); state.commands.execute(CommandIds.CHANGE_ENCODING) },
            ),
        )
    }

private fun problemsText(errors: Int, warnings: Int): String = when {
    errors == 0 && warnings == 0 -> "No problems"
    else -> listOfNotNull(
        if (errors > 0) countText(errors, "error") else null,
        if (warnings > 0) countText(warnings, "warning") else null,
    ).joinToString(", ")
}

private fun countText(n: Int, noun: String): String = if (n == 1) "1 $noun" else "$n ${noun}s"

/** The Ferrux line of the Terminal tile: the four states the status bar named on a wide window. */
internal fun ferruxTileText(s: FerruxStatus): String = when (s) {
    FerruxStatus.NotInstalled -> "Ferrux not installed"
    FerruxStatus.NotPaired -> "Ferrux not paired"
    is FerruxStatus.Unavailable -> "Ferrux unavailable"
    is FerruxStatus.Ready -> "Ferrux ready"
}

@Composable
private fun SectionHeader(text: String) {
    val c = LocalWorkbenchColors.current
    Text(
        text,
        color = c.descriptionForeground,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 16.dp, bottom = 8.dp),
    )
}

@Composable
private fun TileGrid(tiles: List<PhoneTile>, columns: Int) {
    tiles.chunked(columns).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { StatusTile(it, Modifier.weight(1f)) }
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun StatusTile(tile: PhoneTile, modifier: Modifier) {
    val c = LocalWorkbenchColors.current
    val name = listOfNotNull(tile.title, tile.subtitle).joinToString(", ")
    val action = tile.onClick?.let { onClick -> Modifier.clickable(role = Role.Button, onClick = onClick) } ?: Modifier
    Column(
        modifier
            .testTag("phone-tile-${tile.tag}")
            .heightIn(min = 80.dp)
            .background(c.inputBackground, RoundedCornerShape(8.dp))
            .border(1.dp, c.panelBorder, RoundedCornerShape(8.dp))
            .semantics(mergeDescendants = true) { contentDescription = name }
            .then(action)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        val counts = tile.counts
        if (counts != null) {
            // The count is body text (contrast 4.5:1 at least, in every theme); the colour sits on the icon, whose shape
            // (circle or triangle) names the kind as well.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.ErrorOutline, null, tint = c.errorForeground, modifier = Modifier.size(20.dp))
                Text("${counts.first}", color = c.inputForeground, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 1)
                Spacer(Modifier.width(10.dp))
                Icon(Icons.Outlined.WarningAmber, null, tint = c.warningForeground, modifier = Modifier.size(20.dp))
                Text("${counts.second}", color = c.inputForeground, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 1)
            }
        } else if (tile.icon != null) {
            Icon(tile.icon, null, tint = c.inputForeground, modifier = Modifier.size(24.dp))
        }
        Spacer(Modifier.height(6.dp))
        // Centred text fills the tile: a centred line measured narrower than its paragraph would be drawn off-centre.
        Text(
            tile.title,
            modifier = Modifier.fillMaxWidth(),
            color = c.inputForeground,
            fontSize = 14.sp,
            lineHeight = 18.sp,
            textAlign = TextAlign.Center,
        )
        if (tile.subtitle != null) {
            Text(
                tile.subtitle,
                modifier = Modifier.fillMaxWidth(),
                color = c.descriptionForeground,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                textAlign = TextAlign.Center,
            )
        }
    }
}
