package net.sigmabeta.chipbox.features.folderpicker

import android.content.Context
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.library.screens.AndroidStorageVolumeProvider
import net.sigmabeta.sage.library.screens.StorageVolumeProvider

/** The phone's own storage and its cards, as the picker's volumes. */
@BindingContainer
@ContributesTo(AppScope::class)
object AndroidStorageVolumeBindings {
    @Provides
    fun provideStorageVolumeProvider(context: Context): StorageVolumeProvider = AndroidStorageVolumeProvider(context)
}
