package dev.ferride.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

// This is also the fallback for translucent custom chrome, matching the launch window.
internal fun workbenchChrome(background: Color): Color = background.compositeOver(Color(0xFF1F1F1F))

internal fun applySystemBarAppearance(window: Window, view: View, status: Color, navigation: Color) {
    val controller = WindowCompat.getInsetsController(window, view)
    // Choose the higher contrast of black and white separately against the surface under each bar.
    fun darkIcons(surface: Color): Boolean {
        val luminance = surface.luminance() + 0.05f
        return luminance / 0.05f >= 1.05f / luminance
    }
    controller.isAppearanceLightStatusBars = darkIcons(status)
    controller.isAppearanceLightNavigationBars = darkIcons(navigation)
}

/**
 * The handoff before Compose draws: the activity window gets the saved workbench's chrome colour and the
 * matching bar icon contrast, so there is no frame in a different theme while the first composition runs.
 */
internal fun paintColdStartWindow(window: Window, chrome: Color) {
    window.setBackgroundDrawable(ColorDrawable(chrome.toArgb()))
    applySystemBarAppearance(window, window.decorView, chrome, chrome)
}

private fun Context.findActivity(): Activity? {
    var context: Context = this
    while (context is ContextWrapper) {
        if (context is Activity) return context
        context = context.baseContext
    }
    return null
}

/** Compose dialogs own a different window. Do not recolor the activity underneath. */
internal fun View.appearanceWindow(): Window? {
    var ancestor: View? = this
    while (ancestor != null) {
        if (ancestor is DialogWindowProvider) return ancestor.window
        ancestor = ancestor.parent as? View
    }
    return context.findActivity()?.window
}

/** Keeps the Android icon appearance in step with the surfaces drawn behind the bars. */
@Composable
internal fun SystemBarAppearance(status: Color, navigation: Color) {
    val view = LocalView.current
    if (view.isInEditMode) return
    SideEffect {
        val window = view.appearanceWindow() ?: return@SideEffect
        applySystemBarAppearance(window, view, status, navigation)
    }
}
