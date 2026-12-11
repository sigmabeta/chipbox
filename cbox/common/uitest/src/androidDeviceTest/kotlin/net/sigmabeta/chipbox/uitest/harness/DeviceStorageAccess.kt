package net.sigmabeta.chipbox.uitest.harness

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntoSet
import dev.zacsweers.metro.Provides
import net.sigmabeta.chipbox.features.folderpicker.AndroidStorageVolumeProvider
import net.sigmabeta.chipbox.features.folderpicker.StorageVolumeInfo
import net.sigmabeta.chipbox.features.folderpicker.StorageVolumeProvider
import net.sigmabeta.sage.di.AppScope

/**
 * Grants the test APK the storage access Android's folder picker checks before it shows the picker
 * (All Files Access from API 30, the read permission below), so the specs see the picker's controls
 * rather than its permission prompt. The access check calls the platform directly and cannot be
 * bound to a fake, so the device is granted it instead; the picker still browses the fake filesystem.
 */
@ContributesTo(AppScope::class)
interface DeviceStorageAccess {
    @Provides
    @IntoSet
    fun provideStorageAccessGrant(): UiTestSetUp = UiTestSetUp(::grantStorageAccess)
}

/**
 * The single volume the picker offers: external storage, which [DeviceDirectories] creates in the
 * fake filesystem. Replaces the real provider so a phone with an SD card still opens the picker on
 * that folder rather than on the volume chooser.
 */
@Inject
@ContributesBinding(AppScope::class, replaces = [AndroidStorageVolumeProvider::class])
class FakeStorageVolumeProvider : StorageVolumeProvider {
    override fun volumes(): List<StorageVolumeInfo> =
        listOf(StorageVolumeInfo(label = "Internal storage", path = externalStoragePath()))
}

internal fun externalStoragePath(): String = Environment.getExternalStorageDirectory().absolutePath

@Volatile
private var storageAccessGranted = false

private fun grantStorageAccess() {
    if (storageAccessGranted) return
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    val packageName = context.packageName
    val command = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        "appops set $packageName MANAGE_EXTERNAL_STORAGE allow"
    } else {
        "pm grant $packageName ${Manifest.permission.READ_EXTERNAL_STORAGE}"
    }
    // Reading the output to its end waits for the command to finish.
    ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
        .use { it.readBytes() }
    val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
    } else {
        context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }
    check(granted) { "'$command' did not grant $packageName storage access; is it declared in the test manifest?" }
    storageAccessGranted = true
}
