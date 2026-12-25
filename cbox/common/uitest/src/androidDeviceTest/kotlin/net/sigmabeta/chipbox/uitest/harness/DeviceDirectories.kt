package net.sigmabeta.chipbox.uitest.harness

import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.IntoSet
import dev.zacsweers.metro.Provides
import net.sigmabeta.sage.di.AppScope

/**
 * The directory Android's folder picker opens in (external storage, `/storage/emulated/0` on most
 * phones), made to exist in the fake filesystem the way `user.home` is on the desktop. Without it
 * the picker on a device lands in a directory the fake filesystem lacks and shows the unreadable
 * error state, which has no "Add this folder".
 */
@BindingContainer
@ContributesTo(AppScope::class)
object DeviceDirectories {
    @Provides
    @IntoSet
    fun provideExternalStorageDirectory(): FakeFileSystemDirectory =
        FakeFileSystemDirectory(externalStoragePath())
}
