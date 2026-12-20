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
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ferride.theme.LocalWorkbenchColors
import dev.ferride.workbench.ContextMenuItem
import dev.ferride.workbench.ContextMenuRequest

/** Marks a row's label, so it is told apart from the keybinding on its right ("Delete" is both). */
internal const val MENU_LABEL_TAG = "context-menu-label"

/**
 * A VS Code context menu (`menu.*` colors, separators between groups,
 * keybindings on the right) opened by a long press. Drawn in the workbench
 * window, not a popup, so it shows in screenshots and UI Automator. Tapping
 * outside, Back or Escape closes it. While it is open it is modal: the activity
 * routes every key to [dev.ferride.workbench.WorkbenchState.onKeyEvent], which
 * moves the highlighted row ([ContextMenuRequest.active]) with Tab / Up / Down,
 * activates it with Enter and swallows everything else, whatever the input mode
 * or the native view that holds focus.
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
    Layout(content = { MenuBody(request, onDismiss) }, modifier = Modifier.fillMaxSize()) { measurables, constraints ->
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
private fun MenuBody(request: ContextMenuRequest, onDismiss: () -> Unit) {
    val c = LocalWorkbenchColors.current
    val shape = RoundedCornerShape(10.dp)
    Column(
        Modifier
            .testTag("context-menu")
            .floatingEntry(initialScale = 0.94f, durationMs = 125)
            .widthIn(min = 220.dp, max = 320.dp)
            .shadow(14.dp, shape, ambientColor = c.widgetShadow, spotColor = c.widgetShadow)
            .background(c.menuBackground, shape)
            .border(1.dp, c.menuBorder, shape)
            .padding(6.dp)
            .verticalScroll(rememberScrollState())
            // Swallow taps on the menu's padding so they don't close it.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
    ) {
        request.items.forEachIndexed { index, item ->
            if (item.separatorBefore) {
                Box(Modifier.fillMaxWidth().padding(vertical = 4.dp, horizontal = 0.dp).height(1.dp).background(c.menuSeparator))
            }
            MenuRow(item, highlighted = request.active == index) {
                onDismiss()
                item.onClick()
            }
        }
    }
}

@Composable
private fun MenuRow(item: ContextMenuItem, highlighted: Boolean, onClick: () -> Unit) {
    val c = LocalWorkbenchColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val active = (pressed || highlighted) && item.enabled
    // The keyboard cursor never rests on a row that is scrolled out of view: a tall menu scrolls to it, wrapping included.
    val reveal = remember { BringIntoViewRequester() }
    LaunchedEffect(highlighted) { if (highlighted) reveal.bringIntoView() }
    val fg = when {
        !item.enabled -> c.descriptionForeground
        active -> c.menuSelectionForeground
        else -> c.menuForeground
    }
    Row(
        Modifier
            .fillMaxWidth()
            .bringIntoViewRequester(reveal)
            .heightIn(min = 36.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (active) c.menuSelectionBackground else Color.Transparent)
            .semantics { selected = highlighted && item.enabled }
            .clickable(interaction, indication = null, enabled = item.enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(item.label, color = fg, fontSize = 13.sp, modifier = Modifier.weight(1f).testTag(MENU_LABEL_TAG))
        item.keybinding?.let {
            Box(Modifier.width(16.dp))
            Text(it, color = fg.copy(alpha = 0.7f), fontSize = 12.sp, maxLines = 1)
        }
    }
}
