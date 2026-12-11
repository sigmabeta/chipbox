package net.sigmabeta.chipbox.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import net.sigmabeta.chipbox.ui.theme.api.buildChipboxTypography
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Pins the type scale Chipbox renders with, slot by slot: the Paparazzi goldens depend on it, so
 * a change to the shared scale that reaches Chipbox shows up here first.
 */
class ChipboxTypographyTest {

    private class Slot(
        val name: String,
        val style: (Typography) -> TextStyle,
        val size: Float,
        val lineHeight: Float,
        val tracking: Float,
        val weight: FontWeight,
        val brand: Boolean,
    )

    private val slots = listOf(
        Slot("displayLarge", { it.displayLarge }, 57f, 64f, -0.2f, FontWeight.Normal, brand = true),
        Slot("displayMedium", { it.displayMedium }, 45f, 52f, 0f, FontWeight.Normal, brand = true),
        Slot("displaySmall", { it.displaySmall }, 36f, 44f, 0f, FontWeight.Normal, brand = true),
        Slot("headlineLarge", { it.headlineLarge }, 32f, 40f, 0f, FontWeight.Normal, brand = true),
        Slot("headlineMedium", { it.headlineMedium }, 28f, 36f, 0f, FontWeight.Normal, brand = true),
        Slot("headlineSmall", { it.headlineSmall }, 24f, 32f, 0f, FontWeight.Normal, brand = true),
        Slot("titleLarge", { it.titleLarge }, 22f, 28f, 0f, FontWeight.Normal, brand = true),
        Slot("titleMedium", { it.titleMedium }, 16f, 24f, 0.2f, FontWeight.Medium, brand = false),
        Slot("titleSmall", { it.titleSmall }, 14f, 20f, 0.1f, FontWeight.Medium, brand = false),
        Slot("bodyLarge", { it.bodyLarge }, 16f, 24f, 0.5f, FontWeight.Normal, brand = false),
        Slot("bodyMedium", { it.bodyMedium }, 14f, 20f, 0.2f, FontWeight.Normal, brand = false),
        Slot("bodySmall", { it.bodySmall }, 12f, 16f, 0.4f, FontWeight.Normal, brand = false),
        Slot("labelLarge", { it.labelLarge }, 14f, 20f, 0.1f, FontWeight.Medium, brand = false),
        Slot("labelMedium", { it.labelMedium }, 12f, 16f, 0.5f, FontWeight.Medium, brand = false),
        Slot("labelSmall", { it.labelSmall }, 11f, 16f, 0.5f, FontWeight.Medium, brand = false),
    )

    @Test
    fun `every slot keeps its size, line height, tracking and weight at scale one`() {
        val typography = buildChipboxTypography(brand = BRAND, plain = PLAIN, scale = 1f)

        slots.forEach { slot ->
            val style = slot.style(typography)
            assertEquals(slot.size.sp, style.fontSize, "${slot.name} size")
            assertEquals(slot.lineHeight.sp, style.lineHeight, "${slot.name} line height")
            assertEquals(slot.tracking.sp, style.letterSpacing, "${slot.name} tracking")
            assertEquals(slot.weight, style.fontWeight, "${slot.name} weight")
        }
    }

    @Test
    fun `display, headline and large title use the brand font, the rest the plain one`() {
        val typography = buildChipboxTypography(brand = BRAND, plain = PLAIN)

        slots.forEach { slot ->
            assertEquals(if (slot.brand) BRAND else PLAIN, slot.style(typography).fontFamily, "${slot.name} family")
        }
    }

    @Test
    fun `the font scale stretches sizes and line heights but not tracking`() {
        val typography = buildChipboxTypography(brand = BRAND, plain = PLAIN, scale = SCALE)

        slots.forEach { slot ->
            val style = slot.style(typography)
            assertEquals((slot.size * SCALE).sp, style.fontSize, "${slot.name} size")
            assertEquals((slot.lineHeight * SCALE).sp, style.lineHeight, "${slot.name} line height")
            assertEquals(slot.tracking.sp, style.letterSpacing, "${slot.name} tracking")
        }
    }

    private companion object {
        const val SCALE = 1.5f
        val BRAND: FontFamily = FontFamily.Serif
        val PLAIN: FontFamily = FontFamily.Monospace
    }
}
