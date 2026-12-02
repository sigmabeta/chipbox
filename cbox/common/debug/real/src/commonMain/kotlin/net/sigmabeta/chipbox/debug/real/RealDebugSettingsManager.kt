package net.sigmabeta.chipbox.debug.real

import kotlinx.coroutines.flow.Flow
import net.sigmabeta.chipbox.debug.DebugSettingsManager
import net.sigmabeta.chipbox.debug.FavoritesSource
import net.sigmabeta.chipbox.debug.GeneratorSource
import net.sigmabeta.chipbox.debug.HistorySource
import net.sigmabeta.chipbox.debug.ImageLoaderSource
import net.sigmabeta.chipbox.debug.PlaylistsSource
import net.sigmabeta.chipbox.debug.RepositorySource
import net.sigmabeta.chipbox.debug.SpeakerSource
import net.sigmabeta.sage.storage.common.Storage
import net.sigmabeta.sage.storage.common.booleanFlow
import net.sigmabeta.sage.storage.common.enumFlow
import net.sigmabeta.sage.storage.common.saveBoolean
import net.sigmabeta.sage.storage.common.saveEnum

class RealDebugSettingsManager(private val storage: Storage) : DebugSettingsManager {
    override fun getShouldShowDebug(): Flow<Boolean> = storage.booleanFlow(KEY_DEBUG_ENABLED, default = false)

    override fun setShouldShowDebug(value: Boolean) = storage.saveBoolean(KEY_DEBUG_ENABLED, value)

    override fun getRepositorySource(): Flow<RepositorySource> = storage.enumFlow(KEY_REPOSITORY_SOURCE, RepositorySource.DEFAULT)

    override fun setRepositorySource(source: RepositorySource) =
        storage.saveEnum(KEY_REPOSITORY_SOURCE, source)

    override fun getGeneratorSource(): Flow<GeneratorSource> = storage.enumFlow(KEY_GENERATOR_SOURCE, GeneratorSource.DEFAULT)

    override fun setGeneratorSource(source: GeneratorSource) =
        storage.saveEnum(KEY_GENERATOR_SOURCE, source)

    override fun getSpeakerSource(): Flow<SpeakerSource> = storage.enumFlow(KEY_SPEAKER_SOURCE, SpeakerSource.DEFAULT)

    override fun setSpeakerSource(source: SpeakerSource) =
        storage.saveEnum(KEY_SPEAKER_SOURCE, source)

    override fun getImageLoaderSource(): Flow<ImageLoaderSource> = storage.enumFlow(KEY_IMAGE_LOADER_SOURCE, ImageLoaderSource.DEFAULT)

    override fun setImageLoaderSource(source: ImageLoaderSource) =
        storage.saveEnum(KEY_IMAGE_LOADER_SOURCE, source)

    override fun getFavoritesSource(): Flow<FavoritesSource> = storage.enumFlow(KEY_FAVORITES_SOURCE, FavoritesSource.DEFAULT)

    override fun setFavoritesSource(source: FavoritesSource) =
        storage.saveEnum(KEY_FAVORITES_SOURCE, source)

    override fun getHistorySource(): Flow<HistorySource> = storage.enumFlow(KEY_HISTORY_SOURCE, HistorySource.DEFAULT)

    override fun setHistorySource(source: HistorySource) =
        storage.saveEnum(KEY_HISTORY_SOURCE, source)

    override fun getPlaylistsSource(): Flow<PlaylistsSource> = storage.enumFlow(KEY_PLAYLISTS_SOURCE, PlaylistsSource.DEFAULT)

    override fun setPlaylistsSource(source: PlaylistsSource) =
        storage.saveEnum(KEY_PLAYLISTS_SOURCE, source)

    companion object {
        const val KEY_DEBUG_ENABLED = "setting.debug.enabled"
        const val KEY_REPOSITORY_SOURCE = "setting.debug.repository_source"
        const val KEY_GENERATOR_SOURCE = "setting.debug.generator_source"
        const val KEY_SPEAKER_SOURCE = "setting.debug.speaker_source"
        const val KEY_IMAGE_LOADER_SOURCE = "setting.debug.image_loader_source"
        const val KEY_FAVORITES_SOURCE = "setting.debug.favorites_source"
        const val KEY_HISTORY_SOURCE = "setting.debug.history_source"
        const val KEY_PLAYLISTS_SOURCE = "setting.debug.playlists_source"
    }
}
