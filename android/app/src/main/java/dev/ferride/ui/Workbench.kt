package dev.ferride.ui

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ferride.theme.LocalWorkbenchColors
import dev.ferride.workbench.WorkbenchState
import dev.ferrux.terminal.TerminalView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Observe the edge on the parent. A transparent strip above the editor steals ordinary taps. */
private fun Modifier.drawerEdge(width: Float, onMove: (Float) -> Unit, onFinish: (Boolean) -> Unit) =
    pointerInput(width) {
        val edge = 20.dp.toPx()
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.position.x > edge) return@awaitEachGesture
            var dragging = false
            var progress = 0f
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.singleOrNull()
                if (change == null || change.id != down.id) {
                    if (dragging) onFinish(false)
                    break
                }
                if (!change.pressed) {
                    if (dragging) {
                        change.consume()
                        onFinish(progress > 0.35f)
                    }
                    break
                }
                val delta = change.position - down.position
                if (!dragging) {
                    if (abs(delta.y) > slop || delta.x < -slop) break
                    if (delta.x <= slop) continue
                    dragging = true
                }
                change.consume()
                progress = ((delta.x - slop) / width).coerceIn(0f, 1f)
                onMove(progress)
            }
        }
    }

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
    val focusedTerminal = remember(state) { mutableStateOf<TerminalView?>(null) }
    CompositionLocalProvider(
        LocalWorkbenchColors provides colors,
        LocalTextInputFocused provides textInputFocused,
        LocalFocusedTerminal provides focusedTerminal,
    ) {
        MaterialTheme(colorScheme = scheme, typography = FerrideTypography) {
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
                val phoneTab = state.activeTab?.takeIf {
                    compact && state.groups.size == 1 && it.model?.isClosed == false && state.settings.phoneLayout != "classic"
                }
                val focusHeader = useFocusHeader(state.settings.phoneLayout, keyboardUp, state.tabs.size)
                var editorsOpen by remember(compact, state.backend) { mutableStateOf(false) }
                val density = LocalDensity.current
                // Measured here: the inner Box below is a different layout scope and cannot read this one's maxWidth.
                val drawerWidth = minOf(360.dp, maxWidth * 0.85f)
                val drawerWidthPx = with(density) { drawerWidth.toPx() }.coerceAtLeast(1f)
                val scope = rememberCoroutineScope()
                val drawerProgress = remember { Animatable(if (state.sideBarVisible) 1f else 0f) }
                LaunchedEffect(state.sideBarVisible, widthClass) {
                    if (widthClass != WidthClass.Expanded) {
                        drawerProgress.animateTo(if (state.sideBarVisible) 1f else 0f, Motion.DrawerSpring)
                    } else {
                        drawerProgress.snapTo(if (state.sideBarVisible) 1f else 0f)
                    }
                }
                // A phone shows the keys only above the keyboard: its bottom row replaces the second row it had with the
                // keyboard down. Medium and expanded keep the keys row as it was.
                val showSymbols = state.settings.extraKeys && (state.activeModel != null || focusedTerminal.value != null) &&
                    widthClass != WidthClass.Expanded && (if (compact) keyboardUp else keyboardUp || !hasHardwareKeyboard)

                // A context menu is modal: the whole workbench behind it (the main column, the drawer with its
                // Explorer actions, and the Close side bar scrim) leaves the accessibility tree while it is open.
                Box(
                    Modifier.fillMaxSize()
                        .then(if (state.contextMenu != null) Modifier.clearAndSetSemantics {} else Modifier),
                ) {
                    val swipeEnabled = widthClass != WidthClass.Expanded && !state.sideBarVisible &&
                        scrimCount == 0 && state.contextMenu == null
                    val swipe = if (!swipeEnabled) Modifier else Modifier.drawerEdge(
                        drawerWidthPx,
                        onMove = { progress -> scope.launch { drawerProgress.snapTo(progress) } },
                        onFinish = { open ->
                            state.sideBarVisible = open
                            scope.launch { drawerProgress.animateTo(if (open) 1f else 0f, Motion.DrawerSpring) }
                        },
                    )
                    Column(Modifier.fillMaxSize().safeDrawingPadding().then(swipe)) {
                        when {
                            phoneTab == null -> TitleBar(state, wide = widthClass == WidthClass.Expanded)
                            focusHeader -> PhoneEditorHeader(state, phoneTab) { editorsOpen = true }
                            else -> PhoneTabHeader(state) { editorsOpen = true }
                        }
                        Row(Modifier.weight(1f).fillMaxWidth()) {
                            if (!compact) ActivityBar(state)
                            if (widthClass == WidthClass.Expanded) {
                                AnimatedVisibility(
                                    visible = state.sideBarVisible,
                                    enter = expandHorizontally(expandFrom = Alignment.Start) + fadeIn(tween(150)),
                                    exit = shrinkHorizontally(shrinkTowards = Alignment.Start) + fadeOut(tween(120)),
                                ) {
                                    Row(Modifier.fillMaxHeight()) {
                                        SideBar(state, Modifier.width(280.dp).fillMaxHeight())
                                        Box(Modifier.width(1.dp).fillMaxHeight().background(colors.panelBorder))
                                    }
                                }
                            }
                            Column(Modifier.weight(1f).fillMaxHeight().background(colors.editorBackground)) {
                                EditorArea(state, Modifier.weight(1f), focusMode = phoneTab != null)
                                // The message has a row of its own: the editor shrinks instead of being covered. Under a
                                // scrim it is drawn over the workbench instead (below).
                                val msg = state.message
                                AnimatedVisibility(
                                    visible = msg != null && scrimCount == 0 && state.contextMenu == null,
                                    enter = expandVertically(expandFrom = Alignment.Bottom) + fadeIn(tween(150)),
                                    exit = shrinkVertically(shrinkTowards = Alignment.Bottom) + fadeOut(tween(120)),
                                ) {
                                    if (msg != null) {
                                        Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
                                            MessageToast(msg, state)
                                        }
                                    }
                                }
                                ResizablePanel(state, expandedWindow = widthClass == WidthClass.Expanded)
                            }
                        }
                        if (compact) {
                            // A phone has no status bar: the button that opens its items is the row's left item, with the
                            // keys above the keyboard or with the views below it.
                            val openPanel = { phoneSheetOpen = true }
                            // One semantics tree and one measured row throughout the transition.
                            val entering = remember { Animatable(1f) }
                            LaunchedEffect(showSymbols) {
                                entering.snapTo(0f)
                                entering.animateTo(1f, Motion.FastFloatTween)
                            }
                            Box(Modifier.graphicsLayer {
                                alpha = 0.65f + 0.35f * entering.value
                                translationY = (1f - entering.value) * 5.dp.toPx()
                            }) {
                                if (showSymbols) {
                                    SymbolsRow(state, leading = { PhoneStatusButton(state, phoneSheetOpen, openPanel) })
                                } else {
                                    PhoneNavRow(state, phoneSheetOpen, showViews = !keyboardUp, onStatus = openPanel)
                                }
                            }
                        } else {
                            if (showSymbols) SymbolsRow(state)
                            StatusBar(state, wide = widthClass == WidthClass.Expanded)
                        }
                    }

                    if (widthClass != WidthClass.Expanded && (state.sideBarVisible || drawerProgress.value > 0.001f)) {
                        val p = drawerProgress.value.coerceIn(0f, 1f)
                        // Side Bar as an interactive drawer over a dimmed editor; tap or drag left to close.
                        Box(
                            Modifier.fillMaxSize()
                                .background(Color.Black.copy(alpha = SCRIM_ALPHA * p))
                                .pointerInput(drawerWidthPx) {
                                    detectHorizontalDragGestures(
                                        onHorizontalDrag = { _, dragAmount ->
                                            val next = (drawerProgress.value + dragAmount / drawerWidthPx).coerceIn(0f, 1f)
                                            scope.launch { drawerProgress.snapTo(next) }
                                        },
                                        onDragEnd = {
                                            val keepOpen = drawerProgress.value > 0.65f
                                            state.sideBarVisible = keepOpen
                                            scope.launch {
                                                drawerProgress.animateTo(if (keepOpen) 1f else 0f, Motion.DrawerSpring)
                                            }
                                        },
                                        onDragCancel = {
                                            scope.launch {
                                                drawerProgress.animateTo(if (state.sideBarVisible) 1f else 0f, Motion.DrawerSpring)
                                            }
                                        },
                                    )
                                }
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClickLabel = "Close side bar",
                                ) { state.sideBarVisible = false },
                        )
                        SideBar(
                            state,
                            // Opaque base: a translucent side bar must not show the dimmed editor through the drawer.
                            Modifier
                                .safeDrawingPadding()
                                .fillMaxHeight()
                                .width(drawerWidth)
                                .graphicsLayer { translationX = -drawerWidthPx * (1f - p) }
                                .shadow(16.dp * p)
                                .background(chrome)
                                .pointerInput(drawerWidthPx) {
                                    detectHorizontalDragGestures(
                                        onHorizontalDrag = { _, dragAmount ->
                                            val next = (drawerProgress.value + dragAmount / drawerWidthPx).coerceIn(0f, 1f)
                                            scope.launch { drawerProgress.snapTo(next) }
                                        },
                                        onDragEnd = {
                                            val keepOpen = drawerProgress.value > 0.65f
                                            state.sideBarVisible = keepOpen
                                            scope.launch {
                                                drawerProgress.animateTo(if (keepOpen) 1f else 0f, Motion.DrawerSpring)
                                            }
                                        },
                                        onDragCancel = {
                                            scope.launch {
                                                drawerProgress.animateTo(if (state.sideBarVisible) 1f else 0f, Motion.DrawerSpring)
                                            }
                                        },
                                    )
                                },
                        )
                        if (state.sideBarVisible) {
                            BackHandler { state.sideBarVisible = false }
                        }
                    }
                }

                // The status panel (phones): a modal bottom sheet, a dialog window of its own that takes Back and a tap outside.
                if (state.creditsVisible) CreditsWindow { state.creditsVisible = false }
                if (state.extensions.visible) ExtensionsWindow(state)
                if (state.assistant.visible) LocalChatWindow(state)
                state.explanationDraft?.let { LomioDraftSheet(state, it) }
                state.scm.reviews.current?.let { GitChangeSheet(state, it) }
                state.problemReview?.let { (tab, problem) ->
                    if (tab === state.activeTab && tab.model?.isClosed == false) {
                        ProblemReviewSheet(state, tab, problem) { state.problemReview = null }
                    } else {
                        LaunchedEffect(tab) { state.problemReview = null }
                    }
                }
                if (editorsOpen && state.tabs.isNotEmpty()) {
                    OpenEditorsSheet(state) { editorsOpen = false }
                }
                if (compact && phoneSheetOpen) {
                    PhoneStatusSheet(state) { phoneSheetOpen = false }
                }

                AnimatedVisibility(
                    visible = state.paletteOpen,
                    enter = fadeIn(tween(140)),
                    exit = fadeOut(tween(110)),
                ) {
                    CommandPalette(
                        state,
                        maxWidth,
                        cardModifier = Modifier.animateEnterExit(
                            enter = Motion.PaletteCardEnter,
                            exit = Motion.PaletteCardExit,
                        ),
                    )
                    BackHandler { state.paletteOpen = false }
                }

                if (state.terminalToolsOpen) {
                    TerminalToolsSheet(state) { state.terminalToolsOpen = false }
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
                    val edit = state.appliedChatEdit
                    LaunchedEffect(msg, edit) {
                        delay(if (edit == null) 4000L else 9000L)
                        if (state.message == msg && state.appliedChatEdit === edit) state.message = null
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
                            MessageToast(msg, state)
                        }
                    }
                }
            }
        }
    }
}

/** The workbench's passing message; tapping or swiping it dismisses it. */
@Composable
private fun MessageToast(message: String, state: WorkbenchState) {
    val colors = LocalWorkbenchColors.current
    val onDismiss = { state.message = null }
    state.activeTab?.revision
    val edit = state.appliedChatEdit
    if (edit?.available(state) == true) {
        Row(
            Modifier.padding(horizontal = 12.dp)
                .background(colors.quickInputBackground, RoundedCornerShape(8.dp))
                .border(1.dp, colors.panelBorder, RoundedCornerShape(8.dp))
                .padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                message, color = colors.inputForeground, fontSize = 13.sp,
                modifier = Modifier.weight(1f, fill = false)
                    .semantics { liveRegion = LiveRegionMode.Polite }.clickable(onClick = onDismiss),
            )
            TextButton(onClick = { edit.undo(state) }) { Text("Undo", color = colors.textLinkForeground) }
        }
        return
    }
    val scope = rememberCoroutineScope()
    val offsetX = remember { Animatable(0f) }
    val shape = RoundedCornerShape(8.dp)
    Text(
        message,
        color = colors.inputForeground,
        fontSize = 13.sp,
        modifier = Modifier
            // Announced by screen readers when it appears (it disappears after 4 s).
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = 16.dp)
            .graphicsLayer {
                translationX = offsetX.value
                alpha = (1f - abs(offsetX.value) / 280f).coerceIn(0f, 1f)
            }
            .shadow(6.dp, shape, ambientColor = colors.widgetShadow, spotColor = colors.widgetShadow)
            .background(colors.quickInputBackground, shape)
            .border(1.dp, colors.panelBorder, shape)
            .pointerInput(message) {
                detectHorizontalDragGestures(
                    onHorizontalDrag = { _, dragAmount ->
                        scope.launch { offsetX.snapTo(offsetX.value + dragAmount) }
                    },
                    onDragEnd = {
                        if (abs(offsetX.value) > 120f) onDismiss()
                        else scope.launch { offsetX.animateTo(0f, Motion.DrawerSpring) }
                    },
                    onDragCancel = {
                        scope.launch { offsetX.animateTo(0f, Motion.DrawerSpring) }
                    },
                )
            }
            .clickable(onClick = onDismiss)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    )
}

/** Measured inside safe drawing insets, after the IME, title bar and bottom row take their space. */
@Composable
private fun ResizablePanel(state: WorkbenchState, expandedWindow: Boolean) {
    val defaultFraction = if (expandedWindow) 0.30f else 0.38f
    var fraction by rememberSaveable { mutableFloatStateOf(defaultFraction) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val maxPanel = maxHeight * 0.72f
        val minPanel = minOf(140.dp, maxPanel)
        val height = (maxHeight * fraction).coerceIn(minPanel, maxPanel)
        val density = LocalDensity.current
        val available = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val closeAt = with(density) { minPanel.toPx() } * 0.78f
        AnimatedVisibility(
            visible = state.panelVisible,
            enter = expandVertically(expandFrom = Alignment.Bottom) + fadeIn(tween(150)),
            exit = shrinkVertically(shrinkTowards = Alignment.Bottom) + fadeOut(tween(120)),
        ) {
            var startPx by remember { mutableFloatStateOf(0f) }
            Panel(
                state,
                Modifier.height(height),
                onResizeStart = { startPx = with(density) { height.toPx() } },
                onResizeDrag = { total ->
                    // Use the finger's accumulated distance, including travel below the visual minimum.
                    val next = startPx - total
                    if (state.panelVisible) {
                        if (next < closeAt) {
                            state.panelVisible = false
                            fraction = defaultFraction
                        } else {
                            fraction = (next / available).coerceIn(0f, 0.72f)
                        }
                    }
                },
                onToggleExpand = { fraction = if (fraction > 0.50f) 0.34f else 0.62f },
            )
        }
    }
}
