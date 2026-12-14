package net.sigmabeta.chipbox.uitest.harness

import android.Manifest
import android.app.Instrumentation
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import dev.zacsweers.metro.BindingContainer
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
@BindingContainer
@ContributesTo(AppScope::class)
object DeviceStorageAccess {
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

// Set only while a spec opts out of the up-front grant to exercise the picker's own permission
// prompt; see [withUpFrontStorageGrantSuspended].
@Volatile
private var upFrontStorageGrantSuspended = false

/**
 * Runs [block] with the up-front storage-access grant skipped, so the folder picker's own
 * permission prompt is shown. The graph is built inside [block], which is where the grant would
 * otherwise run.
 */
internal inline fun <T> withUpFrontStorageGrantSuspended(block: () -> T): T {
    check(!upFrontStorageGrantSuspended) { "Storage access grant is already suspended" }
    upFrontStorageGrantSuspended = true
    try {
        return block()
    } finally {
        upFrontStorageGrantSuspended = false
    }
}

internal fun isStorageAccessGranted(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Environment.isExternalStorageManager()
    } else {
        context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }

/**
 * Grants or revokes the storage access the folder picker checks, through the shell so a spec can
 * exercise both permission paths without tapping the API 30+ All Files Access settings toggle.
 * Revoking the legacy permission also clears its "asked"/"don't ask again" flags so the runtime
 * dialog appears again on API < 30.
 */
internal fun setStorageAccessGranted(instrumentation: Instrumentation, granted: Boolean) {
    val context = instrumentation.targetContext
    val packageName = context.packageName
    val output = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val mode = if (granted) "allow" else "default"
        runShellCommand(instrumentation, "appops set $packageName MANAGE_EXTERNAL_STORAGE $mode")
    } else if (granted) {
        runShellCommand(instrumentation, "pm grant $packageName ${Manifest.permission.READ_EXTERNAL_STORAGE}")
    } else {
        runShellCommand(instrumentation, "pm revoke $packageName ${Manifest.permission.READ_EXTERNAL_STORAGE}") +
            runShellCommand(
                instrumentation,
                "pm clear-permission-flags $packageName ${Manifest.permission.READ_EXTERNAL_STORAGE} " +
                    "user-set user-fixed",
            )
    }.trim()
    val nowGranted = isStorageAccessGranted(context)
    check(nowGranted == granted) {
        "Could not set $packageName storage access to $granted (it is $nowGranted); " +
            "is the permission declared in the test manifest? Shell output: $output"
    }
}

/** Puts a spec's original storage grant back and keeps the up-front grant's cache in step. */
internal fun restoreStorageAccessGrant(instrumentation: Instrumentation, wasGranted: Boolean) {
    setStorageAccessGranted(instrumentation, wasGranted)
    storageAccessGranted = wasGranted
}

private fun runShellCommand(instrumentation: Instrumentation, command: String): String =
    // Reading the output to its end waits for the command to finish.
    ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
        .use { it.readBytes().decodeToString() }

private fun grantStorageAccess() {
    if (upFrontStorageGrantSuspended || storageAccessGranted) return
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    setStorageAccessGranted(instrumentation, granted = true)
    storageAccessGranted = true
}
