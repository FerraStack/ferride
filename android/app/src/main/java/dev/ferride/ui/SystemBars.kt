package dev.ferride.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

/**
 * Light bars need dark icons and dark bars light icons. The activity's edge-to-edge setup follows the
 * *system* dark mode, but the workbench theme can differ (a light theme on a dark system, or the other
 * way round), which left the clock and battery icons invisible on the title bar.
 */
fun applySystemBarAppearance(window: Window, view: View, isDark: Boolean) {
    val controller = WindowCompat.getInsetsController(window, view)
    controller.isAppearanceLightStatusBars = !isDark
    controller.isAppearanceLightNavigationBars = !isDark
}

private fun Context.findActivity(): Activity? {
    var context: Context = this
    while (context is ContextWrapper) {
        if (context is Activity) return context
        context = context.baseContext
    }
    return null
}

/** Keeps the status and navigation bar icon colours in step with the workbench theme. */
@Composable
fun SystemBarAppearance(isDark: Boolean) {
    val view = LocalView.current
    if (view.isInEditMode) return
    SideEffect {
        val window = view.context.findActivity()?.window ?: return@SideEffect
        applySystemBarAppearance(window, view, isDark)
    }
}
