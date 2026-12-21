package net.sigmabeta.chipbox.ui.previews

import androidx.compose.runtime.Composable
import net.sigmabeta.chipbox.common.strings.real.generated.resources.Res
import net.sigmabeta.chipbox.common.strings.real.generated.resources.allStringResources
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.testing.screenshot.rememberPreviewStringProvider
import net.sigmabeta.sage.ui.SageComponentStringId
import net.sigmabeta.sage.ui.SageSettingsStringId
import net.sigmabeta.sage.ui.StringProvider
import net.sigmabeta.sage.ui.stringResourceKey
import org.jetbrains.compose.resources.stringResource

/**
 * Compose-side preview [StringProvider] for `@Preview` / Paparazzi (Android only). Reads each string
 * through the `@Composable` `stringResource` API — the same Compose-resource source the apps use —
 * so previews resolve real text without a `suspend`/`runBlocking` preload, and the recorded goldens
 * stay byte-identical (the values are unchanged).
 *
 * SAGE's [rememberPreviewStringProvider] supplies the classpath `LocalResourceReader` that
 * `stringResource` needs under Paparazzi, where the auto-init `ContentProvider` that hands
 * Compose's default Android resource reader a `Context` never runs. It also probes the classpath
 * ONCE and falls back to each id's name when the resources aren't reachable (Android Studio
 * Layoutlib previews, whose classloader hides the strings:real AAR's java-resources); Paparazzi's
 * JVM test classpath does expose the `.cvr` files, so its snapshots still resolve real text.
 * Runtime apps never reach this function; they preload via SAGE's `loadStringTable`.
 */
@Composable
fun rememberChipboxStringProvider(): StringProvider =
    rememberPreviewStringProvider(
        probePath = SENTINEL_RESOURCE_PATH,
        ids = ChipboxStringId.entries + SageComponentStringId.entries + SageSettingsStringId.entries,
    ) { id ->
        stringResource(Res.allStringResources.getValue(id.stringResourceKey()))
    }

/** Single .cvr we probe before composition decides which provider to install. If this one isn't
 *  reachable via the classloader, none of the others are either — pick a stable file that has
 *  been around since the migration to Compose resources. */
private const val SENTINEL_RESOURCE_PATH =
    "composeResources/net.sigmabeta.chipbox.common.strings.real.generated.resources/" +
        "values/strings-accessibility.commonMain.cvr"
