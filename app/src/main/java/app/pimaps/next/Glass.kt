package app.pimaps.next

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.dp

internal val LocalEco = staticCompositionLocalOf { false }

@Composable
internal fun Panel(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(20.dp),
    lift: Boolean = false,
    floating: Boolean = false,
    accent: Boolean = false,
    tap: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val animate = lift && !LocalEco.current
    val offset = remember(animate) { Animatable(if (animate) 10f else 0f) }
    LaunchedEffect(animate) { if (animate) offset.animateTo(0f,tween(180)) }
    Surface(modifier = if (animate) modifier.graphicsLayer { translationY = offset.value.dp.toPx() } else modifier,
        shape = shape, border = BorderStroke(1.dp,colors.onSurface.copy(alpha = .18f)),
        color = when {
            accent -> Color(0xFF36EAC0)
            floating && colors.surface.luminance() < .5f -> Color(0xFF303134)
            else -> colors.surface
        }, contentColor = if (accent) Color(0xFF12222C) else colors.onSurface) {
        Box(if (tap != null) Modifier.clickable(onClick = tap) else Modifier) { content() }
    }
}
