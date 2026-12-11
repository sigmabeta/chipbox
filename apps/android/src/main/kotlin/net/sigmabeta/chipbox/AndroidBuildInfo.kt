package net.sigmabeta.chipbox

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import net.sigmabeta.sage.appinfo.AppInfo

/**
 * The app's [AppInfo], read at runtime: the version from the installed package, the build identity
 * from the `build-info.properties` asset the build writes (`apps/android/build.gradle.kts`).
 *
 * None of it is compiled in. The release version and the branch/commit time change with every
 * commit, so as generated code they would make every commit recompile, re-shrink and re-lint the
 * app; as package metadata and an asset they only touch packaging.
 */
internal object AndroidBuildInfo {
    /** The asset the build writes; `key=value` lines. */
    const val ASSET_NAME = "build-info.properties"

    private const val BRANCH = "branch"
    private const val COMMIT_TIME_MS = "commitTimeMs"
    private const val UNKNOWN = "unknown"

    fun appInfo(context: Context): AppInfo {
        val packageInfo = packageInfo(context)
        return appInfo(
            isDebug = BuildFlags.DEBUG,
            versionName = packageInfo.versionName.orEmpty(),
            versionCode = PackageInfoCompat.getLongVersionCode(packageInfo).toInt(),
            buildInfo = readAsset(context),
        )
    }

    private fun readAsset(context: Context): String? = runCatching {
        context.assets.open(ASSET_NAME).bufferedReader().use { it.readText() }
    }.getOrNull()

    /**
     * [AppInfo] from the version and the asset's text ([buildInfo], null when the asset is missing).
     * A missing branch reads as `unknown`; a missing or blank commit time (no `.git` and no override)
     * reads as no build time.
     */
    fun appInfo(isDebug: Boolean, versionName: String, versionCode: Int, buildInfo: String?): AppInfo {
        val entries = parse(buildInfo.orEmpty())
        return AppInfo(
            isDebug = isDebug,
            versionName = versionName,
            versionCode = versionCode,
            buildTimeMs = entries[COMMIT_TIME_MS]?.toLongOrNull(),
            buildBranch = entries[BRANCH]?.takeIf(String::isNotBlank) ?: UNKNOWN,
        )
    }

    private fun parse(text: String): Map<String, String> = text.lineSequence()
        .filter { '=' in it }
        .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }

    private fun packageInfo(context: Context): PackageInfo {
        val packageManager = context.packageManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(context.packageName, 0)
        }
    }
}
