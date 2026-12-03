package dev.ferride.workbench

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/** One entry of a context menu (VS Code's labels; [keybinding] shown dimmed on the right). */
data class ContextMenuItem(
    val label: String,
    val keybinding: String? = null,
    val enabled: Boolean = true,
    /** Draws a separator above this entry (VS Code's menu groups). */
    val separatorBefore: Boolean = false,
    val onClick: () -> Unit,
)

/**
 * A context menu opened at ([x], [y]) in window pixels (long press position).
 *
 * The keyboard cursor [active] lives here, not in Compose focus: a clickable row refuses focus in touch mode, so a
 * menu opened by a long press could never own the keyboard. [WorkbenchState.onKeyEvent] moves it and activates the row.
 */
class ContextMenuRequest(val x: Float, val y: Float, val items: List<ContextMenuItem>) {
    /** Index of the keyboard-highlighted row, -1 when no row is enabled. */
    var active by mutableIntStateOf(items.indexOfFirst { it.enabled })
        private set

    /** Moves [active] to the next ([delta] > 0) or previous enabled row, wrapping around; disabled rows are skipped. */
    fun move(delta: Int) {
        val enabled = items.indices.filter { items[it].enabled }
        if (enabled.isEmpty()) return
        val at = enabled.indexOf(active)
        val next = if (at < 0) (if (delta > 0) 0 else enabled.lastIndex) else Math.floorMod(at + delta, enabled.size)
        active = enabled[next]
    }

    /** The highlighted row when it can be activated. */
    fun activeItem(): ContextMenuItem? = items.getOrNull(active)?.takeIf { it.enabled }
}
