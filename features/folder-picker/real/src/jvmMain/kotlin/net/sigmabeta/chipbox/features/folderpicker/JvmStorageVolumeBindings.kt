package net.sigmabeta.chipbox.features.folderpicker

import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.library.screens.StorageVolumeProvider

/** A desktop has no volumes to choose between: every folder is reached from "/". */
@BindingContainer
@ContributesTo(AppScope::class)
object JvmStorageVolumeBindings {
    @Provides
    fun provideStorageVolumeProvider(): StorageVolumeProvider = StorageVolumeProvider.None
}
