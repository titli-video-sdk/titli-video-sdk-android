package com.titliapp.videosdk.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope

/** Light, dark, or follow the system. Affects the audio, permission and ended screens; the video screen is always dark. */
enum class TitliAppearance { SYSTEM, LIGHT, DARK }

/** Brand colour and appearance for the prebuilt call UI. */
@Immutable
data class TitliTheme(
    val brandColor: Color = Color(0xFF6D4AFF),
    val appearance: TitliAppearance = TitliAppearance.SYSTEM,
)

@Immutable
internal data class TitliPalette(
    val dark: Boolean,
    val bg: Color,
    val card: Color,
    val ink: Color,
    val muted: Color,
    val line: Color,
    val brand: Color,
)

internal object TitliColors {
    val Pink = Color(0xFFFF4D7E)
    val Orange = Color(0xFFFF9A3C)
    val Violet = Color(0xFF7C5CFF)
    val Blue = Color(0xFF3B82F6)
    val Danger = Color(0xFFE5484D)
    val Amber = Color(0xFFFFB224)
    val Night = Color(0xFF0A0B1F)
    val NightCard = Color(0xFF11132F)
    val Gradient = listOf(Pink, Orange, Violet, Blue, Pink)
}

@Composable
internal fun TitliTheme.palette(forceDark: Boolean = false): TitliPalette {
    val dark = forceDark || when (appearance) {
        TitliAppearance.SYSTEM -> isSystemInDarkTheme()
        TitliAppearance.LIGHT -> false
        TitliAppearance.DARK -> true
    }
    return if (dark) {
        TitliPalette(true, TitliColors.Night, TitliColors.NightCard, Color(0xFFEEF0FF), Color(0xFFA6A9C8), Color(0x1FFFFFFF), brandColor)
    } else {
        TitliPalette(false, Color(0xFFF7F6FC), Color.White, Color(0xFF0F1033), Color(0xFF565978), Color(0xFFE8E8F1), brandColor)
    }
}

/** A soft radial glow (the site's gradient-mesh look). */
internal fun DrawScope.glow(color: Color, center: Offset, radius: Float) =
    drawCircle(Brush.radialGradient(listOf(color, Color.Transparent), center = center, radius = radius), radius = radius, center = center)

/** Light (dark icons) or dark (light icons) status/navigation bar icons while a call screen is shown; restored after. */
@Composable
internal fun SystemBarIcons(lightBackground: Boolean) {
    val view = androidx.compose.ui.platform.LocalView.current
    if (view.isInEditMode) return
    androidx.compose.runtime.DisposableEffect(lightBackground) {
        var c: android.content.Context? = view.context
        while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
        val window = (c as? android.app.Activity)?.window
        val controller = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
        val prevStatus = controller?.isAppearanceLightStatusBars
        val prevNav = controller?.isAppearanceLightNavigationBars
        controller?.isAppearanceLightStatusBars = lightBackground
        controller?.isAppearanceLightNavigationBars = lightBackground
        onDispose {
            prevStatus?.let { controller.isAppearanceLightStatusBars = it }
            prevNav?.let { controller.isAppearanceLightNavigationBars = it }
        }
    }
}
