package net.sigmabeta.chipbox.player.generator.real

import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.cache.real.LoopSearchStore
import net.sigmabeta.chipbox.repository.Repository

/** Saves what a loop search found in the library, which refuses it when the track's file has changed since. */
class RepositoryLoopSearchStore(private val repository: Repository) : LoopSearchStore {
    override suspend fun save(track: Track, detectorVersion: Int, detectedLengthMs: Long?): Boolean =
        repository.saveLoopSearch(track.id, track.fileStamp, detectorVersion, detectedLengthMs)
}
