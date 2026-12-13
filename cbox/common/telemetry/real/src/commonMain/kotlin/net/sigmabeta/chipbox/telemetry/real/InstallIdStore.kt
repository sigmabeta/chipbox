package net.sigmabeta.chipbox.telemetry.real

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.sigmabeta.sage.storage.common.Storage
import kotlin.uuid.Uuid

/**
 * The **Install id**: a random UUID created on the first read and kept in [storage] under
 * [KEY], so every later read and launch gets the same one. It names an installation, never a
 * person or a device: clearing the app's or the site's data deletes it, and the next read makes
 * a new one.
 */
class InstallIdStore(private val storage: Storage) {
    private val mutex = Mutex()

    /** The stored id, created and stored first if there is none. */
    suspend fun installId(): String = mutex.withLock {
        storage.savedStringFlow(KEY).first()?.takeIf(String::isNotBlank)
            ?: newId().also { storage.saveString(KEY, it) }
    }

    companion object {
        const val KEY = "telemetry.install_id"
    }
}

/** A random version-4 UUID as lowercase hex with dashes; the Install id and Session id format. */
internal fun newId(): String = Uuid.random().toString()
