package net.sigmabeta.chipbox.ui.theme.api

import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.FontFamily
import net.sigmabeta.sage.ui.typography.sageTypography

/**
 * Build a Material3 [Typography] on SAGE's shared type scale with caller-supplied font families.
 * Android passes families derived from a `ChipboxFont`; the JVM/desktop entry may pass
 * `FontFamily.Default`. The scale itself (sizes, weights, line heights, tracking) is SAGE's;
 * Chipbox contributes only the fonts and the font scale.
 *
 * `scale` is caller-supplied so each platform can apply a user-facing font scale uniformly
 * (system accessibility scale on Android; passed through on JVM).
 */
fun buildChipboxTypography(
    brand: FontFamily = FontFamily.Default,
    plain: FontFamily = FontFamily.Default,
    scale: Float = 1.0f,
): Typography = sageTypography(brand = brand, plain = plain, scale = scale)
