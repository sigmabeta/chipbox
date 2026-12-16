package net.sigmabeta.chipbox.ui.theme.api

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.text.font.FontFamily
import net.sigmabeta.sage.ui.theme.SageTheme

/**
 * Multiplatform Chipbox theme. Delegates scheme selection and the Material3 wrapper to SAGE's
 * [SageTheme] with the Chipbox [net.sigmabeta.chipbox.ui.theme.ChipboxLight] /
 * [net.sigmabeta.chipbox.ui.theme.ChipboxDark] color schemes and a Chipbox-shaped
 * [androidx.compose.material3.Typography] built from caller-supplied font families. Defaults to
 * [FontFamily.Default] so the JVM/desktop entry can use it directly; the Android `AppTheme()`
 * wraps this one with ChipboxFont-derived families.
 *
 * [darkTheme] picks the scheme: `true` forces dark, `false` forces light, and `null` (the
 * default) follows the OS. The Settings "Theme" picker drives this through `ChipboxAppUi`.
 *
 * [swapPrimaryAndSecondary] exchanges the primary and secondary color roles (see
 * [withPrimarySecondarySwapped]). `ChipboxAppUi` sets it to `AppInfo.isDebug` so debug builds —
 * Android debug, and the always-debug desktop/web targets — are instantly distinguishable from a
 * release build at a glance.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChipboxTheme(
    brand: FontFamily = FontFamily.Default,
    plain: FontFamily = FontFamily.Default,
    scale: Float = 1.0f,
    darkTheme: Boolean? = null,
    swapPrimaryAndSecondary: Boolean = false,
    content: @Composable () -> Unit,
) {
    val lightColors = if (swapPrimaryAndSecondary) ChipboxLight.withPrimarySecondarySwapped() else ChipboxLight
    val darkColors = if (swapPrimaryAndSecondary) ChipboxDark.withPrimarySecondarySwapped() else ChipboxDark
    SageTheme(
        lightColors = lightColors,
        darkColors = darkColors,
        typography = buildChipboxTypography(brand, plain, scale),
        darkTheme = darkTheme,
    ) {
        // Recolors the state-layer overlay the default ripple paints on focus/hover/press for every
        // clickable. Change this color to restyle the focus state app-wide.
        val rippleConfiguration = RippleConfiguration(color = MaterialTheme.colorScheme.primary)
        CompositionLocalProvider(LocalRippleConfiguration provides rippleConfiguration) {
            content()
        }
    }
}
