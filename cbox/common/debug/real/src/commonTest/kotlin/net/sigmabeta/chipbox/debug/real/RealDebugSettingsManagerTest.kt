package net.sigmabeta.chipbox.debug.real

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.debug.FavoritesSource
import net.sigmabeta.chipbox.debug.GeneratorSource
import net.sigmabeta.chipbox.debug.HistorySource
import net.sigmabeta.chipbox.debug.ImageLoaderSource
import net.sigmabeta.chipbox.debug.PlaylistsSource
import net.sigmabeta.chipbox.debug.RepositorySource
import net.sigmabeta.chipbox.debug.SpeakerSource
import net.sigmabeta.sage.testing.FakeStorage
import kotlin.test.Test
import kotlin.test.assertEquals

/** The stored text and keys of the debug settings are user data and must keep parsing. */
class RealDebugSettingsManagerTest {
    @Test
    fun `debug flag defaults to off and stores true or false`() = runTest {
        assertEquals(false, RealDebugSettingsManager(FakeStorage()).getShouldShowDebug().first())
        listOf("true" to true, "false" to false, "TRUE" to false, "garbage" to false).forEach { (stored, expected) ->
            val manager = RealDebugSettingsManager(FakeStorage(mapOf("setting.debug.enabled" to stored)))
            assertEquals(expected, manager.getShouldShowDebug().first(), "stored $stored")
        }
        val storage = FakeStorage()
        RealDebugSettingsManager(storage).setShouldShowDebug(true)
        assertEquals("true", storage.raw("setting.debug.enabled"))
    }

    @Test
    fun `every source enum round-trips under its key and falls back to its default`() = runTest {
        checkEnum(
            "setting.debug.repository_source",
            RepositorySource.entries,
            RepositorySource.DEFAULT,
            RealDebugSettingsManager::getRepositorySource,
            RealDebugSettingsManager::setRepositorySource
        )
        checkEnum(
            "setting.debug.generator_source",
            GeneratorSource.entries,
            GeneratorSource.DEFAULT,
            RealDebugSettingsManager::getGeneratorSource,
            RealDebugSettingsManager::setGeneratorSource
        )
        checkEnum(
            "setting.debug.speaker_source",
            SpeakerSource.entries,
            SpeakerSource.DEFAULT,
            RealDebugSettingsManager::getSpeakerSource,
            RealDebugSettingsManager::setSpeakerSource
        )
        checkEnum(
            "setting.debug.image_loader_source",
            ImageLoaderSource.entries,
            ImageLoaderSource.DEFAULT,
            RealDebugSettingsManager::getImageLoaderSource,
            RealDebugSettingsManager::setImageLoaderSource
        )
        checkEnum(
            "setting.debug.favorites_source",
            FavoritesSource.entries,
            FavoritesSource.DEFAULT,
            RealDebugSettingsManager::getFavoritesSource,
            RealDebugSettingsManager::setFavoritesSource
        )
        checkEnum(
            "setting.debug.history_source",
            HistorySource.entries,
            HistorySource.DEFAULT,
            RealDebugSettingsManager::getHistorySource,
            RealDebugSettingsManager::setHistorySource
        )
        checkEnum(
            "setting.debug.playlists_source",
            PlaylistsSource.entries,
            PlaylistsSource.DEFAULT,
            RealDebugSettingsManager::getPlaylistsSource,
            RealDebugSettingsManager::setPlaylistsSource
        )
    }

    private suspend fun <E : Enum<E>> checkEnum(
        key: String,
        entries: List<E>,
        default: E,
        read: (RealDebugSettingsManager) -> kotlinx.coroutines.flow.Flow<E>,
        write: (RealDebugSettingsManager, E) -> Unit,
    ) {
        entries.forEach { entry ->
            assertEquals(entry, read(RealDebugSettingsManager(FakeStorage(mapOf(key to entry.name)))).first(), key)
            val storage = FakeStorage()
            write(RealDebugSettingsManager(storage), entry)
            assertEquals(entry.name, storage.raw(key), key)
        }
        listOf(null, "garbage", "real", "").forEach { stored ->
            val initial = if (stored == null) emptyMap() else mapOf(key to stored)
            assertEquals(default, read(RealDebugSettingsManager(FakeStorage(initial))).first(), "$key=$stored")
        }
    }
}
