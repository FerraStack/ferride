package dev.ferride.ui

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ferride.theme.LocalWorkbenchColors
import dev.ferride.workbench.WorkbenchState
import kotlinx.coroutines.delay

/** Window size classes, by width (Material breakpoints). */
enum class WidthClass { Compact, Medium, Expanded }

/** Dim behind overlays (drawer, palette), like VS Code's modal backdrop. */
const val SCRIM_ALPHA = 0.4f

/**
 * The VS Code-style workbench: title bar (menus + command center) → Activity
 * Bar → Side Bar → editor area (tabs, breadcrumbs, editor) → Panel → Status Bar.
 *
 * - **Compact** (phones, portrait): one bottom row (the status panel button, Files, Search,
 *   Source Control, Terminal) instead of the status bar and the Activity Bar; the status panel
 *   is a bottom sheet; Side Bar as a drawer; the keys row above the keyboard, with the button
 *   pinned at its left.
 * - **Medium**: Activity Bar becomes a left rail; Side Bar is still a drawer.
 * - **Expanded** (tablets, landscape, DeX): desktop layout with a docked Side Bar.
 *
 * [imeVisible] and [hardwareKeyboard] override detection (screenshot tests).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FerrideWorkbench(
    state: WorkbenchState,
    modifier: Modifier = Modifier,
    imeVisible: Boolean? = null,
    hardwareKeyboard: Boolean? = null,
) {
    val colors = state.colors
    val scheme = if (colors.isDark) {
        darkColorScheme(
            primary = colors.focusBorder,
            background = colors.editorBackground,
            surface = colors.quickInputBackground,
            onSurface = colors.inputForeground,
        )
    } else {
        lightColorScheme(
            primary = colors.focusBorder,
            background = colors.editorBackground,
            surface = colors.quickInputBackground,
            onSurface = colors.inputForeground,
        )
    }
    val clipboard = LocalClipboardManager.current
    SideEffect {
        state.setClipboard = { clipboard.setText(AnnotatedString(it)) }
        state.getClipboard = { clipboard.getText()?.text }
    }
    val config = LocalConfiguration.current
    val keyboardUp = imeVisible ?: WindowInsets.isImeVisible
    val hasHardwareKeyboard = hardwareKeyboard ?: (
        config.keyboard != Configuration.KEYBOARD_NOKEYS &&
            config.hardKeyboardHidden != Configuration.HARDKEYBOARDHIDDEN_YES
        )
    val chrome = workbenchChrome(colors.activityBarBackground)
    val textInputFocused: () -> Unit = remember(state) { state::forgetOwedKeyboard }
    CompositionLocalProvider(LocalWorkbenchColors provides colors, LocalTextInputFocused provides textInputFocused) {
        MaterialTheme(colorScheme = scheme) {
            BoxWithConstraints(modifier.fillMaxSize().background(chrome)) {
                val widthClass = when {
                    maxWidth >= 840.dp -> WidthClass.Expanded
                    maxWidth >= 600.dp -> WidthClass.Medium
                    else -> WidthClass.Compact
                }
                // Both safe-drawing gutters are painted by the root chrome. Full-window scrims
                // dim those surfaces too, including on a light custom activity bar.
                val scrimCount = listOf(
                    widthClass != WidthClass.Expanded && state.sideBarVisible,
                    state.paletteOpen,
                    state.scm.quickPick != null,
                    state.scm.inputBox != null,
                ).count { it }
                var barSurface = chrome
                repeat(scrimCount) { barSurface = Color.Black.copy(alpha = SCRIM_ALPHA).compositeOver(barSurface) }
                SystemBarAppearance(status = barSurface, navigation = barSurface)
                val compact = widthClass == WidthClass.Compact
                // The status panel sheet (phones only). Held here, not in the button, so it survives the keys row and
                // the bottom row swapping places when the keyboard opens or closes.
                var phoneSheetOpen by remember { mutableStateOf(false) }
                LaunchedEffect(widthClass) {
                    val wasDocked = state.sideBarDocked
                    state.compactWindow = compact
                    state.sideBarDocked = widthClass == WidthClass.Expanded
                    if (state.sideBarDocked) {
                        state.sideBarVisible = true
                    } else if (wasDocked) {
                        // Leaving the docked layout (a rotation back to portrait): the Side Bar was always showing there, so
                        // without this it would reappear as a drawer over the editor, and over an open Find.
                        state.sideBarVisible = false
                    }
                    // Leaving the phone layout closes the status panel: its sheet is not part of the wide layout.
                    if (!compact) phoneSheetOpen = false
                }
                val panelHeight = if (widthClass == WidthClass.Expanded) 220.dp else maxHeight * 0.38f
                // Measured here: the inner Box below is a different layout scope and cannot read this one's maxWidth.
                val drawerWidth = minOf(360.dp, maxWidth * 0.85f)
                // A phone shows the keys only above the keyboard: its bottom row replaces the second row it had with the
                // keyboard down. Medium and expanded keep the keys row as it was.
                val showSymbols = state.settings.extraKeys && state.activeModel != null &&
                    widthClass != WidthClass.Expanded && (if (compact) keyboardUp else keyboardUp || !hasHardwareKeyboard)

                // A context menu is modal: the whole workbench behind it (the main column, the drawer with its
                // Explorer actions, and the Close side bar scrim) leaves the accessibility tree while it is open.
                Box(
                    Modifier.fillMaxSize()
                        .then(if (state.contextMenu != null) Modifier.clearAndSetSemantics {} else Modifier),
                ) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                        TitleBar(state, wide = widthClass == WidthClass.Expanded)
                        Row(Modifier.weight(1f).fillMaxWidth()) {
                            if (!compact) ActivityBar(state)
                            if (widthClass == WidthClass.Expanded && state.sideBarVisible) {
                                SideBar(state, Modifier.width(280.dp).fillMaxHeight())
                                Box(Modifier.width(1.dp).fillMaxHeight().background(colors.panelBorder))
                            }
                            Column(Modifier.weight(1f).fillMaxHeight().background(colors.editorBackground)) {
                                EditorArea(state, Modifier.weight(1f))
                                // The message has a row of its own: the editor shrinks instead of being covered. Under a
                                // scrim it is drawn over the workbench instead (below).
                                val msg = state.message
                                if (msg != null && scrimCount == 0 && state.contextMenu == null) {
                                    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                        MessageToast(msg) { state.message = null }
                                    }
                                }
                                if (state.panelVisible) Panel(state, Modifier.height(panelHeight))
                            }
                        }
                        if (compact) {
                            // A phone has no status bar: the button that opens its items is the row's left item, with the
                            // keys above the keyboard or with the views below it.
                            val openPanel = { phoneSheetOpen = true }
                            if (showSymbols) {
                                SymbolsRow(state, leading = { PhoneStatusButton(state, phoneSheetOpen, openPanel) })
                            } else {
                                PhoneNavRow(state, phoneSheetOpen, showViews = !keyboardUp, onStatus = openPanel)
                            }
                        } else {
                            if (showSymbols) SymbolsRow(state)
                            StatusBar(state, wide = widthClass == WidthClass.Expanded)
                        }
                    }

                    if (widthClass != WidthClass.Expanded && state.sideBarVisible) {
                        // Side Bar as a drawer over a dimmed editor; tap outside to close.
                        Box(
                            Modifier.fillMaxSize().background(Color.Black.copy(alpha = SCRIM_ALPHA)).clickable(
                                interactionSource = MutableInteractionSource(),
                                indication = null,
                                onClickLabel = "Close side bar",
                            ) { state.sideBarVisible = false },
                        )
                        SideBar(
                            state,
                            // Opaque base: a translucent side bar must not show the dimmed editor through the drawer.
                            Modifier.safeDrawingPadding().fillMaxHeight().width(drawerWidth).background(chrome),
                        )
                        BackHandler { state.sideBarVisible = false }
                    }
                }

                // The status panel (phones): a modal bottom sheet, a dialog window of its own that takes Back and a tap outside.
                if (compact && phoneSheetOpen) {
                    PhoneStatusSheet(state) { phoneSheetOpen = false }
                }

                if (state.paletteOpen) {
                    CommandPalette(state, maxWidth)
                    BackHandler { state.paletteOpen = false }
                }

                state.contextMenu?.let { menu ->
                    ContextMenuOverlay(menu, onDismiss = { state.contextMenu = null })
                }

                state.deleteRequest?.let { node ->
                    AlertDialog(
                        onDismissRequest = { state.deleteRequest = null },
                        containerColor = colors.quickInputBackground,
                        title = {
                            Text(
                                if (node.isDir) {
                                    "Are you sure you want to permanently delete '${node.name}' and its contents?"
                                } else {
                                    "Are you sure you want to permanently delete '${node.name}'?"
                                },
                                color = colors.inputForeground,
                                fontSize = 16.sp,
                            )
                        },
                        text = { Text("This action is irreversible!", color = colors.descriptionForeground, fontSize = 13.sp) },
                        confirmButton = { TextButton({ state.confirmDelete() }) { Text("Delete") } },
                        dismissButton = { TextButton({ state.deleteRequest = null }) { Text("Cancel") } },
                    )
                }

                ScmOverlays(state.scm, maxWidth)

                state.closeRequest?.let { tab ->
                    AlertDialog(
                        onDismissRequest = { state.resolveCloseRequest(null) },
                        containerColor = colors.quickInputBackground,
                        title = { Text("Do you want to save the changes you made to ${tab.name}?", color = colors.inputForeground, fontSize = 16.sp) },
                        text = { Text("Your changes will be lost if you don't save them.", color = colors.descriptionForeground, fontSize = 13.sp) },
                        // One wrapping row: three buttons side by side overflow the dialog at large font scales.
                        confirmButton = {
                            DialogButtonRow {
                                TextButton({ state.resolveCloseRequest(false) }) { Text("Don't Save") }
                                TextButton({ state.resolveCloseRequest(null) }) { Text("Cancel") }
                                TextButton({ state.resolveCloseRequest(true) }) { Text("Save") }
                            }
                        },
                    )
                }

                state.message?.let { msg ->
                    LaunchedEffect(msg) {
                        delay(4000)
                        if (state.message == msg) state.message = null
                    }
                    // Over a scrim (the drawer, the palette, a Git quick input) the editor is covered already, and the
                    // message must not be hidden behind it: above the bottom row (a phone's), or above the status and
                    // activity bars and the symbols row (45 dp) when it is shown. Otherwise it sits in its own row (above).
                    val above = when {
                        compact -> PHONE_BOTTOM_ROW_HEIGHT + 8.dp
                        showSymbols -> 80.dp + 45.dp
                        else -> 80.dp
                    }
                    // Not drawn while a context menu is open: the menu is modal, so the toast neither takes the outside
                    // tap nor is announced behind it. The timer above keeps running.
                    if (scrimCount > 0 && state.contextMenu == null) {
                        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(bottom = above), contentAlignment = Alignment.BottomCenter) {
                            MessageToast(msg) { state.message = null }
                        }
                    }
                }
            }
        }
    }
}

/** The workbench's passing message; tapping it dismisses it. */
@Composable
private fun MessageToast(message: String, onDismiss: () -> Unit) {
    val colors = LocalWorkbenchColors.current
    Text(
        message,
        color = colors.inputForeground,
        fontSize = 13.sp,
        modifier = Modifier
            // Announced by screen readers when it appears (it disappears after 4 s).
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = 16.dp)
            .background(colors.quickInputBackground, RoundedCornerShape(6.dp))
            .clickable(onClick = onDismiss)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    )
}
