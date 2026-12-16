package net.sigmabeta.chipbox.uitest.harness

import android.app.Activity
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.IntoSet
import dev.zacsweers.metro.Provides
import net.sigmabeta.sage.di.AppScope

/**
 * Configures Compose's bare test activity the way the app's own `MainActivity` configures its window:
 * edge-to-edge, so the window reports real IME insets instead of resizing or panning its content.
 * `androidx.compose.ui:ui-test-manifest`'s host activity is not edge-to-edge by default, so without
 * this the keyboard would move the whole scene rather than showing up in [WindowInsetsCompat].
 */
@BindingContainer
@ContributesTo(AppScope::class)
object DeviceImeWindow {
    @Provides
    @IntoSet
    fun provideImeWindowSetUp(): UiTestSetUp = UiTestSetUp(::configureTestWindowForIme)
}

internal fun configureTestWindowForIme() {
    onMainThread {
        val activity = requireActivity()
        check(activity is ComponentActivity) {
            "Expected the Compose test host activity to be a ComponentActivity, but it was ${activity.javaClass.name}"
        }
        activity.enableEdgeToEdge()
    }
}

/** The window's real IME geometry in window pixels. */
internal data class ImeState(
    val windowWidth: Int,
    val windowHeight: Int,
    val imeVisible: Boolean,
    val imeBottom: Int,
) {
    /** Top of the keyboard in window coordinates, derived from the window height and bottom inset. */
    val imeTop: Int get() = windowHeight - imeBottom

    override fun toString(): String =
        "IME inset bottom=${imeBottom}px (visible=$imeVisible), window=${windowWidth}x$windowHeight, " +
            "keyboard top=${imeTop}px"
}

/** Reads the activity's root window insets and window size on the main thread. */
internal fun imeState(): ImeState = onMainThread {
    val decor = requireActivity().window.decorView
    val insets = ViewCompat.getRootWindowInsets(decor)
    val ime: Insets = insets?.getInsets(WindowInsetsCompat.Type.ime()) ?: Insets.NONE
    ImeState(
        windowWidth = decor.width,
        windowHeight = decor.height,
        imeVisible = insets?.isVisible(WindowInsetsCompat.Type.ime()) == true,
        imeBottom = ime.bottom,
    )
}

internal fun testWindowHasFocus(): Boolean = onMainThread { requireActivity().window.decorView.hasWindowFocus() }

private fun requireActivity(): Activity {
    val monitor = ActivityLifecycleMonitorRegistry.getInstance()
    return requireNotNull(
        monitor.getActivitiesInStage(Stage.RESUMED).firstOrNull()
            ?: monitor.getActivitiesInStage(Stage.STARTED).firstOrNull(),
    ) { "No Compose test activity is running" }
}

private fun <T> onMainThread(block: () -> T): T {
    if (Looper.myLooper() == Looper.getMainLooper()) return block()
    var result: Result<T>? = null
    InstrumentationRegistry.getInstrumentation().runOnMainSync { result = runCatching(block) }
    return requireNotNull(result).getOrThrow()
}
