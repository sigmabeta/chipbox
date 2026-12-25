package net.sigmabeta.chipbox.benchresults

import kotlin.test.Test
import kotlin.test.assertEquals

/** The benchmark APK's build-info asset yields the commits it was built from. */
class BuildCommitsTest {

    @Test
    fun readsBothCommitsFromTheAsset() {
        val commits = BuildCommits.parse("chipboxCommit=abc1234\nsageCommit=def5678\n")

        assertEquals(BuildCommits(chipboxCommit = "abc1234", sageCommit = "def5678"), commits)
    }

    @Test
    fun aMissingCommitIsUnknown() {
        assertEquals(BuildCommits("abc1234", "unknown"), BuildCommits.parse("chipboxCommit=abc1234\n"))
    }

    @Test
    fun aMissingAssetLeavesBothUnknown() {
        assertEquals(BuildCommits("unknown", "unknown"), BuildCommits.parse(null))
    }
}
