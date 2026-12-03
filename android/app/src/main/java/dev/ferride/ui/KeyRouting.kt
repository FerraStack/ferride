package dev.ferride.ui

import android.view.KeyEvent
import dev.ferride.workbench.WorkbenchState

/**
 * The activity's whole key path: VS Code keybindings and the modal context menu see the key first
 * ([WorkbenchState.dispatchKey]); anything they leave goes to the focused view through [superDispatch].
 * One function for the real activity and for the test activity that proves the path.
 */
internal fun routeKeyEvent(state: WorkbenchState, event: KeyEvent, superDispatch: () -> Boolean): Boolean =
    state.dispatchKey(event) || superDispatch()
