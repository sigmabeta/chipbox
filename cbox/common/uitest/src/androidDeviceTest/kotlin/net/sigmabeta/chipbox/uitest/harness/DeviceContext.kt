package net.sigmabeta.chipbox.uitest.harness

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import net.sigmabeta.sage.di.AppScope

/**
 * The Android [Context] that Android-only bindings on the device-test classpath need (for example the
 * folder picker's storage-volume provider). The desktop graph has no such bindings, so this exists only
 * in the device tree. It is the instrumentation's target context, which is the test APK itself.
 */
@BindingContainer
@ContributesTo(AppScope::class)
object DeviceContext {
    @Provides
    fun provideContext(): Context = InstrumentationRegistry.getInstrumentation().targetContext
}
