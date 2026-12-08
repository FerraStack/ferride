package dev.ferride.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged

/** Told when a text input outside the editors takes the keyboard (the workbench provides it). */
internal val LocalTextInputFocused = staticCompositionLocalOf<() -> Unit> { {} }

/**
 * For every text field that is not an editor: once it holds the keyboard, a later change of editor
 * group must not pull the keyboard into an editor.
 */
@Composable
internal fun Modifier.reportsTextInputFocus(): Modifier {
    val report = LocalTextInputFocused.current
    return onFocusChanged { if (it.isFocused) report() }
}
