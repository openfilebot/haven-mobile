package haven.mobile.core.design

import androidx.compose.foundation.LocalIndication
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.text.TextStyle
import haven.mobile.core.design.color.HavenAccents
import haven.mobile.core.design.color.HavenVoidScheme
import haven.mobile.core.design.color.LocalHavenAccents

/**
 * Golden theme: Material 3 Expressive, dark only, brand-fixed colour.
 *
 * Expressive gives springy motion ([MotionScheme.expressive]) and the larger,
 * morph-ready shape scale in [HavenShapes]; every screen inherits both without
 * per-screen wiring. Colour stays brand-fixed (no Material You wallpaper
 * tint): cache residency, attestation and network hues encode meaning, so the
 * wallpaper must never repaint them.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HavenTheme(
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalHavenAccents provides HavenAccents.Void,
        LocalHavenTextStyles provides HavenTextStyles.Default,
        LocalIndication provides ripple(),
    ) {
        MaterialExpressiveTheme(
            colorScheme = HavenVoidScheme,
            motionScheme = MotionScheme.expressive(),
            shapes = HavenShapes,
            typography = HavenTypography,
            content = content,
        )
    }
}

object HavenTheme {
    val accents: HavenAccents
        @Composable @ReadOnlyComposable get() = LocalHavenAccents.current

    val text: HavenTextStyles
        @Composable @ReadOnlyComposable get() = LocalHavenTextStyles.current

    val spacing: HavenSpacing get() = HavenSpacing

    val elevation: HavenElevation get() = HavenElevation

    val monoMuted: TextStyle
        @Composable @ReadOnlyComposable
        get() = LocalHavenTextStyles.current.mono.copy(
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
}
