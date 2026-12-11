package net.sigmabeta.chipbox.uitest.harness

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A phone's screen, for running the desktop specs at a phone's layout size: [widthPx] x [heightPx]
 * at [density]. Set with `-Pchipbox.uitest.viewport=1080x2400@2.625` (Pixel 7) or
 * `1440x2960@3.5` (Pixel 3 XL); subtract the system bars from the height to match what a device's
 * test activity really gets.
 *
 * The desktop test scene is a fixed 1024x768 px, too small for a phone at its real density, so the
 * content is laid out at the phone's size in dp and drawn at a smaller density that fits the scene.
 * Every layout decision (breakpoints, what scrolls, what is off screen) is the phone's; only pixels
 * differ. Device runs ignore it: their activity already has the phone's size.
 */
internal data class PhoneViewport(val widthPx: Int, val heightPx: Int, val density: Float) {
    val sizeDp: DpSize get() = DpSize((widthPx / density).dp, (heightPx / density).dp)

    companion object {
        private const val PROPERTY = "chipbox.uitest.viewport"
        private val FORMAT = Regex("""(\d+)x(\d+)@([\d.]+)""")

        /** The viewport the desktop run was given, or null to use the whole scene. */
        fun fromProperty(): PhoneViewport? = System.getProperty(PROPERTY)?.takeIf(String::isNotBlank)?.let(::parse)

        fun parse(spec: String): PhoneViewport {
            val match = requireNotNull(FORMAT.matchEntire(spec.trim())) {
                "$PROPERTY must look like 1080x2400@2.625, not '$spec'"
            }
            val (width, height, density) = match.destructured
            return PhoneViewport(width.toInt(), height.toInt(), density.toFloat())
        }
    }
}

/** Lays [content] out at [viewport]'s size in dp, or as is when it is null. */
@Composable
internal fun PhoneViewport(viewport: PhoneViewport?, content: @Composable () -> Unit) {
    if (viewport == null) {
        content()
        return
    }
    val window = LocalWindowInfo.current
    val scene = window.containerSize
    val size = viewport.sizeDp
    val scale = min(scene.width / size.width.value, scene.height / size.height.value)
    val density = Density(scale, LocalDensity.current.fontScale)
    val containerSize = IntSize((size.width.value * scale).roundToInt(), (size.height.value * scale).roundToInt())
    // Width classes read the window, not the constraints, so the window has to look like the phone too.
    val phoneWindow = object : WindowInfo by window {
        override val containerSize: IntSize get() = containerSize
        override val containerDpSize: DpSize get() = size
    }
    CompositionLocalProvider(LocalDensity provides density, LocalWindowInfo provides phoneWindow) {
        Box(Modifier.requiredSize(size)) { content() }
    }
}
