package net.sigmabeta.chipbox

import net.sigmabeta.sage.appinfo.AppInfo
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The runtime reader yields the same [AppInfo] the BuildConfig fields used to: the version as
 * given, the branch and the build time from the generated asset.
 */
class AndroidBuildInfoTest {

    @Test
    fun `the asset supplies the branch and the commit time`() {
        val info = AndroidBuildInfo.appInfo(
            isDebug = false,
            versionName = "1.2.0.42",
            versionCode = 1_020_042,
            buildInfo = "branch=feature/runtime-info\ncommitTimeMs=1765000000000\n",
        )

        assertEquals(
            AppInfo(
                isDebug = false,
                versionName = "1.2.0.42",
                versionCode = 1_020_042,
                buildTimeMs = 1_765_000_000_000L,
                buildBranch = "feature/runtime-info",
            ),
            info,
        )
    }

    @Test
    fun `a detached head's short commit is reported as the branch`() {
        val info = AndroidBuildInfo.appInfo(true, "0.1.0", 1, "branch=0123456\ncommitTimeMs=1\n")

        assertEquals("0123456", info.buildBranch)
        assertEquals(1L, info.buildTimeMs)
        assertEquals(true, info.isDebug)
    }

    @Test
    fun `an unknown commit time reads as no build time`() {
        val info = AndroidBuildInfo.appInfo(false, "0.1.0", 1, "branch=unknown\ncommitTimeMs=\n")

        assertEquals("unknown", info.buildBranch)
        assertEquals(null, info.buildTimeMs)
    }

    @Test
    fun `a missing asset reads as unknown branch and no build time`() {
        val info = AndroidBuildInfo.appInfo(false, "0.1.0", 1, null)

        assertEquals("unknown", info.buildBranch)
        assertEquals(null, info.buildTimeMs)
    }
}
