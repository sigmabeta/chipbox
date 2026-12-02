package net.sigmabeta.chipbox.strings.real

import net.sigmabeta.chipbox.common.strings.real.generated.resources.Res
import net.sigmabeta.chipbox.common.strings.real.generated.resources.allStringResources
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.ui.SageComponentStringId
import net.sigmabeta.sage.ui.SageStringId
import org.jetbrains.compose.resources.getString

/**
 * Preload every [ChipboxStringId]'s text from the Compose resources. String values live in one place
 * (`src/commonMain/composeResources/values/`) and Compose Multiplatform generates the accessors.
 *
 * Call once at startup (it's `suspend`) and hand the result to SAGE's `MapStringProvider`, so the
 * synchronous `StringProvider` calls non-composable view models make resolve without suspension. Each
 * id maps to the resource whose name is the lowercased enum name (matching the `<string name=...>` keys
 * in the XML).
 */
suspend fun loadChipboxStrings(): Map<SageStringId, String> {
    val strings = mutableMapOf<SageStringId, String>()
    for (id in ChipboxStringId.entries) {
        strings[id] = getString(Res.allStringResources.getValue(id.name.lowercase()))
    }
    // SAGE's shared renderers resolve these eight accessibility labels through the same provider;
    // the XML keys already exist, so map them by the same lowercased name.
    for (id in SageComponentStringId.entries) {
        strings[id] = getString(Res.allStringResources.getValue(id.name.lowercase()))
    }
    return strings
}
