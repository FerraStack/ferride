package dev.ferride.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

/** Shared motion specifications for smooth, crisp transitions across the workbench. */
internal object Motion {
    val DrawerSpring = spring<Float>(dampingRatio = 0.88f, stiffness = 420f)
    val PanelSpring = spring<IntSize>(dampingRatio = 0.9f, stiffness = 460f)
    val ColorTween = tween<Color>(durationMillis = 140, easing = FastOutSlowInEasing)
    val FastFloatTween = tween<Float>(durationMillis = 140, easing = FastOutSlowInEasing)

    val OverlayEnter: EnterTransition =
        fadeIn(tween(150, easing = FastOutSlowInEasing)) +
            scaleIn(tween(160, easing = FastOutSlowInEasing), initialScale = 0.96f)

    val OverlayExit: ExitTransition =
        fadeOut(tween(110, easing = FastOutLinearInEasing)) +
            scaleOut(tween(110, easing = FastOutLinearInEasing), targetScale = 0.97f)

    val SlideDownEnter: EnterTransition =
        fadeIn(tween(140, easing = FastOutSlowInEasing)) +
            slideInVertically(tween(160, easing = FastOutSlowInEasing)) { -it / 3 }

    val SlideUpExit: ExitTransition =
        fadeOut(tween(100, easing = FastOutLinearInEasing)) +
            slideOutVertically(tween(100, easing = FastOutLinearInEasing)) { -it / 3 }

    val PaletteCardEnter: EnterTransition =
        slideInVertically(tween(160, easing = FastOutSlowInEasing)) { -it / 8 } +
            scaleIn(tween(160, easing = FastOutSlowInEasing), initialScale = 0.97f)

    val PaletteCardExit: ExitTransition =
        slideOutVertically(tween(110, easing = FastOutLinearInEasing)) { -it / 10 } +
            scaleOut(tween(110, easing = FastOutLinearInEasing), targetScale = 0.98f)
}

/**
 * Smooth rounded press surface driven by [interactionSource]. Avoids jarring square
 * highlights while keeping touch feedback immediate and subtle.
 */
@Composable
internal fun Modifier.tactilePressSurface(
    interactionSource: InteractionSource,
    pressedColor: Color,
    cornerRadius: Dp = 8.dp,
    restColor: Color = Color.Transparent,
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val bg by animateColorAsState(
        targetValue = if (pressed) pressedColor else restColor,
        animationSpec = tween(durationMillis = if (pressed) 55 else 140, easing = FastOutSlowInEasing),
        label = "pressSurface",
    )
    return this.clip(RoundedCornerShape(cornerRadius)).background(bg)
}

/** Lightweight one-shot fade + scale entry for floating overlays (menus, popups, toolbars). */
internal fun Modifier.floatingEntry(
    transformOrigin: TransformOrigin = TransformOrigin.Center,
    initialScale: Float = 0.95f,
    durationMs: Int = 130,
): Modifier = composed {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        progress.animateTo(1f, tween(durationMs, easing = FastOutSlowInEasing))
    }
    this.graphicsLayer {
        val p = progress.value
        val s = initialScale + (1f - initialScale) * p
        alpha = p
        scaleX = s
        scaleY = s
        this.transformOrigin = transformOrigin
    }
}
