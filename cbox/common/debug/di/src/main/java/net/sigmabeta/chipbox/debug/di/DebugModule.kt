package net.sigmabeta.chipbox.debug.di

import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.chipbox.debug.DebugSettingsManager
import net.sigmabeta.chipbox.debug.real.RealDebugSettingsManager
import net.sigmabeta.chipbox.debug.real.migratedDebugSettingsManager
import net.sigmabeta.sage.coroutines.SageDispatchers
import net.sigmabeta.sage.debug.ListItemOverlayProvider
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.settings.DebugSettingsManager as SageDebugSettingsManager
import net.sigmabeta.sage.storage.common.Storage

@BindingContainer
@ContributesTo(AppScope::class)
object DebugModule {
    @Provides
    @SingleIn(AppScope::class)
    fun provideChipboxDebugSettingsManager(storage: Storage): DebugSettingsManager =
        RealDebugSettingsManager(storage)

    @Provides
    @SingleIn(AppScope::class)
    fun provideSageDebugSettingsManager(
        storage: Storage,
        capabilities: AppCapabilities,
    ): SageDebugSettingsManager =
        migratedDebugSettingsManager(storage, developerOptionsVisible = capabilities.showDebugSection)

    @Provides
    @SingleIn(AppScope::class)
    fun provideListItemOverlayProvider(
        debugSettingsManager: SageDebugSettingsManager,
        coroutineScope: CoroutineScope,
        dispatchers: SageDispatchers,
    ): ListItemOverlayProvider = ListItemOverlayProvider(
        debugSettingsManager = debugSettingsManager,
        coroutineScope = coroutineScope,
        dispatchers = dispatchers,
    )
}
