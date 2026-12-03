package dev.ferride.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ferride.theme.LocalWorkbenchColors
import dev.ferride.workbench.ContextMenuItem
import dev.ferride.workbench.ContextMenuRequest

/**
 * A VS Code context menu (`menu.*` colors, separators between groups,
 * keybindings on the right) opened by a long press. Drawn in the workbench
 * window, not a popup, so it shows in screenshots and UI Automator. Tapping
 * outside, Back or Escape closes it. While it is open it is modal: focus moves
 * into the menu and Tab / arrows cycle its enabled rows only, and
 * [dev.ferride.workbench.WorkbenchState.onKeyEvent] swallows the other chords.
 */
@Composable
fun ContextMenuOverlay(
    request: ContextMenuRequest,
    onDismiss: () -> Unit,
    /** The system-bar and cutout area the menu stays out of (a parameter so tests can use a known inset). */
    safe: WindowInsets = WindowInsets.safeDrawing,
) {
    BackHandler(onBack = onDismiss)
    Box(
        Modifier.fillMaxSize().clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClickLabel = "Close menu",
            onClick = onDismiss,
        ),
    )
    Layout(content = { MenuBody(request.items, onDismiss) }, modifier = Modifier.fillMaxSize()) { measurables, constraints ->
        val margin = 8.dp.roundToPx()
        val left = (safe.getLeft(this, layoutDirection) + margin).coerceAtMost(constraints.maxWidth)
        val right = (constraints.maxWidth - safe.getRight(this, layoutDirection) - margin).coerceAtLeast(left)
        val top = (safe.getTop(this) + margin).coerceAtMost(constraints.maxHeight)
        val bottom = (constraints.maxHeight - safe.getBottom(this) - margin).coerceAtLeast(top)
        val menu = measurables.single().measure(constraints.copy(
            minWidth = 0, maxWidth = right - left,
            minHeight = 0, maxHeight = bottom - top,
        ))
        val x = request.x.toInt().coerceIn(left, right - menu.width)
        // Prefer below the finger, then above, then the closest safe fit. Tall menus can scroll.
        val anchor = request.y.toInt()
        val y = (if (anchor + menu.height <= bottom) anchor else anchor - menu.height)
            .coerceIn(top, bottom - menu.height)
        layout(constraints.maxWidth, constraints.maxHeight) { menu.place(x, y) }
    }
}

@Composable
private fun MenuBody(items: List<ContextMenuItem>, onDismiss: () -> Unit) {
    val c = LocalWorkbenchColors.current
    val shape = RoundedCornerShape(5.dp)
    val enabled = items.indices.filter { items[it].enabled }
    val requesters = remember(items) { items.map { FocusRequester() } }
    var focused by remember(items) { mutableIntStateOf(-1) }
    // Focus enters the menu as soon as it opens, so the keyboard never reaches the controls behind it.
    LaunchedEffect(items) { enabled.firstOrNull()?.let { requesters[it].requestFocus() } }
    fun move(delta: Int) {
        if (enabled.isEmpty()) return
        val at = enabled.indexOf(focused)
        val next = if (at < 0) (if (delta > 0) 0 else enabled.lastIndex) else Math.floorMod(at + delta, enabled.size)
        requesters[enabled[next]].requestFocus()
    }
    Column(
        Modifier
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) {
                    e.key in MENU_KEYS
                } else when (e.key) {
                    Key.Escape -> { onDismiss(); true }
                    Key.Tab -> { move(if (e.isShiftPressed) -1 else 1); true }
                    Key.DirectionDown -> { move(1); true }
                    Key.DirectionUp -> { move(-1); true }
                    else -> false
                }
            }
            .testTag("context-menu")
            .widthIn(min = 220.dp, max = 320.dp)
            .shadow(8.dp, shape, ambientColor = c.widgetShadow, spotColor = c.widgetShadow)
            .background(c.menuBackground, shape)
            .border(1.dp, c.menuBorder, shape)
            .padding(4.dp)
            .verticalScroll(rememberScrollState())
            // Swallow taps on the menu's padding so they don't close it.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
    ) {
        items.forEachIndexed { index, item ->
            if (item.separatorBefore) {
                Box(Modifier.fillMaxWidth().padding(vertical = 4.dp, horizontal = 0.dp).height(1.dp).background(c.menuSeparator))
            }
            MenuRow(item, requesters[index], { if (it) focused = index else if (focused == index) focused = -1 }) {
                onDismiss()
                item.onClick()
            }
        }
    }
}

@Composable
private fun MenuRow(item: ContextMenuItem, requester: FocusRequester, onFocus: (Boolean) -> Unit, onClick: () -> Unit) {
    val c = LocalWorkbenchColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    var hasFocus by remember { mutableStateOf(false) }
    val active = (pressed || hasFocus) && item.enabled
    val fg = when {
        !item.enabled -> c.descriptionForeground
        active -> c.menuSelectionForeground
        else -> c.menuForeground
    }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 36.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(if (active) c.menuSelectionBackground else Color.Transparent)
            .focusRequester(requester)
            .onFocusChanged { hasFocus = it.isFocused; onFocus(it.isFocused) }
            .clickable(interaction, indication = null, enabled = item.enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(item.label, color = fg, fontSize = 13.sp, modifier = Modifier.weight(1f))
        item.keybinding?.let {
            Box(Modifier.width(16.dp))
            Text(it, color = fg.copy(alpha = 0.7f), fontSize = 12.sp, maxLines = 1)
        }
    }
}

/** Keys the menu consumes while it is open, so their key-up never reaches the editor behind it. */
private val MENU_KEYS = setOf(Key.Escape, Key.Tab, Key.DirectionUp, Key.DirectionDown)
