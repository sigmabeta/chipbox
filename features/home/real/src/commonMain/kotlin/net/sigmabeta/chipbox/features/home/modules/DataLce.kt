package net.sigmabeta.chipbox.features.home.modules

import net.sigmabeta.chipbox.repository.Data
import net.sigmabeta.sage.appcomm.LCE
import net.sigmabeta.sage.home.HomeModuleSection

/**
 * Maps a repository [Data] result to a Home section state. The empty operation names are
 * placeholders: the module's `asSectionStates(id)` replaces them with the module's operation before
 * the state reaches Home.
 */
internal fun <T> Data<T>.toHomeSectionState(
    onSucceeded: (T) -> LCE<HomeModuleSection>,
): LCE<HomeModuleSection> = when (this) {
    Data.Loading -> LCE.Loading("")
    Data.Empty -> LCE.Uninitialized
    is Data.Failed -> LCE.Error("", IllegalStateException(message))
    is Data.Succeeded -> onSucceeded(data)
}
