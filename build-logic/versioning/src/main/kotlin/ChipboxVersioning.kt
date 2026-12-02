import net.sigmabeta.sage.plugins.versioning.AppVersioning
import net.sigmabeta.sage.plugins.versioning.BranchRules
import net.sigmabeta.sage.plugins.versioning.CommitCounting
import net.sigmabeta.sage.plugins.versioning.PrereleaseBand
import net.sigmabeta.sage.plugins.versioning.PrereleaseTier
import net.sigmabeta.sage.plugins.versioning.TagParsing
import net.sigmabeta.sage.plugins.versioning.VersionLayout
import org.gradle.api.provider.ProviderFactory

/**
 * Chipbox's release version code and name, on SAGE's versioning helper. The name is
 * "<tag>.<commits-since-tag>"; the code packs, least significant first: branch, platform, commits
 * since the latest tag, the pre-release slot, patch, minor, major. Published codes must never go
 * down, so the layout below is fixed: change it only if every past tag keeps its code
 * (`ChipboxVersioningTest`).
 *
 * Call these from inside the `overrideVersionCode`/`overrideVersionName` lambdas: a script-level value
 * would make the lambda capture the build script, which the configuration cache can't serialize.
 */
object ChipboxVersioning {
    val layout: VersionLayout = VersionLayout(
        minorCapacity = 10,
        patchCapacity = 10,
        // Tags look like "2.1.1", "3.0", "3.0-alpha01", or "3.0.0-rc1". Every alpha ranks below every
        // beta, every beta below every rc, and every rc below the final release of the same x.y.z:
        // Android refuses to install a lower versionCode over a higher one. Beta sits at 30+ although
        // 3.0.0-beta03..beta11 shipped at their bare numbers (3..11) under the old digits-only scheme:
        // that only moves later betas up, never down, so it's still safe.
        prerelease = PrereleaseTier(
            capacity = 100,
            bands = listOf(
                PrereleaseBand("alpha", first = 0, endExclusive = 30),
                PrereleaseBand("beta", first = 30, endExclusive = 70),
                PrereleaseBand("rc", first = 70, endExclusive = 99),
            ),
        ),
        commitCapacity = 100,
        // Only the mobile APK ships today.
        platform = 1,
        platformCapacity = 10,
        branchCapacity = 10,
        tagParsing = TagParsing.Lenient,
        // A new tag of a line always takes a higher pre-release slot, which outranks any commit count,
        // so counting from the latest tag never lowers the code within a line.
        counting = CommitCounting.FromLatestTag,
        // Actions sets GITHUB_REF_NAME to the branch on a branch push (e.g. "beta") and to the tag on a
        // tag push. Tag, PR and local builds fall through to the default (7), matching the prior
        // CircleCI behaviour, where CIRCLE_BRANCH was empty on tag builds.
        branches = BranchRules(
            variables = listOf("GITHUB_REF_NAME"),
            codes = mapOf("release" to 9, "beta" to 8),
            default = 7,
        ),
    )

    fun versionCode(rawTagName: String, commitsSinceLatestTag: Int, providers: ProviderFactory): Int =
        AppVersioning.versionCode(layout, rawTagName, commitsSinceLatestTag, providers)

    fun versionName(rawTagName: String, commitsSinceLatestTag: Int): String =
        AppVersioning.versionName(rawTagName, commitsSinceLatestTag)
}
