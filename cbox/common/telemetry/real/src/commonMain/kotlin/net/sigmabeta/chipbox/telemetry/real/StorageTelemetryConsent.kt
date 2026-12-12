package net.sigmabeta.chipbox.telemetry.real

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import net.sigmabeta.chipbox.telemetry.TelemetryConsent
import net.sigmabeta.sage.storage.common.Storage
import net.sigmabeta.sage.storage.common.booleanFlow
import net.sigmabeta.sage.storage.common.saveBoolean

/**
 * [TelemetryConsent] kept in [storage] under [KEY] as `true` or `false`. Nothing stored (or
 * anything else stored) reads as on: Telemetry is on by default.
 *
 * The stored value is read on [scope], so [isEnabled] is false until that first read lands. A
 * write shows in [isEnabled] at once; a backend that lands saves later (DataStore) may still
 * re-emit the old value first, which is ignored until the written one arrives.
 */
class StorageTelemetryConsent(
    private val storage: Storage,
    scope: CoroutineScope,
) : TelemetryConsent {
    private val current = MutableStateFlow<Boolean?>(null)
    private val pendingWrite = MutableStateFlow<Boolean?>(null)

    init {
        scope.launch {
            storage.booleanFlow(KEY, default = true).collect { stored ->
                val pending = pendingWrite.value
                if (pending == null || pending == stored) {
                    pendingWrite.value = null
                    current.value = stored
                }
            }
        }
    }

    override val enabled: Flow<Boolean> = current.filterNotNull()

    override fun isEnabled(): Boolean = current.value == true

    override fun setEnabled(enabled: Boolean) {
        pendingWrite.value = enabled
        current.value = enabled
        storage.saveBoolean(KEY, enabled)
    }

    companion object {
        const val KEY = "setting.telemetry.enabled"
    }
}
