package net.sigmabeta.chipbox.settings.real

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.settings.ResamplerMode
import net.sigmabeta.sage.settings.ThemeMode
import net.sigmabeta.sage.testing.FakeStorage
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What users already have on disk must keep parsing: the keys, the stored text of every enum and
 * boolean, and the fallback for anything else.
 */
class RealChipboxSettingsManagerTest {
    @Test
    fun `theme mode is stored under its key as the entry name`() = runTest {
        ThemeMode.entries.forEach { mode ->
            val storage = FakeStorage()
            RealChipboxSettingsManager(storage).setThemeMode(mode)

            assertEquals(mode.name, storage.raw("setting.theme.mode"))
        }
    }

    @Test
    fun `every stored theme mode reads back`() = runTest {
        mapOf("LIGHT" to ThemeMode.LIGHT, "DARK" to ThemeMode.DARK, "SYSTEM" to ThemeMode.SYSTEM)
            .forEach { (stored, expected) ->
                val manager = RealChipboxSettingsManager(FakeStorage(mapOf("setting.theme.mode" to stored)))

                assertEquals(expected, manager.getThemeMode().first(), "stored $stored")
            }
    }

    @Test
    fun `a missing or unreadable theme mode reads as the default`() = runTest {
        listOf(null, "", "garbage", "dark", "Dark", "1", " DARK").forEach { stored ->
            val initial = if (stored == null) emptyMap() else mapOf("setting.theme.mode" to stored)
            val manager = RealChipboxSettingsManager(FakeStorage(initial))

            assertEquals(ThemeMode.SYSTEM, manager.getThemeMode().first(), "stored $stored")
        }
    }

    @Test
    fun `every stored resampler mode reads back and anything else is cubic`() = runTest {
        ResamplerMode.entries.forEach { mode ->
            val manager = RealChipboxSettingsManager(FakeStorage(mapOf("setting.audio.resampler" to mode.name)))
            assertEquals(mode, manager.getResamplerMode().first())
        }
        listOf(null, "garbage", "linear").forEach { stored ->
            val initial = if (stored == null) emptyMap() else mapOf("setting.audio.resampler" to stored)
            assertEquals(
                ResamplerMode.CUBIC,
                RealChipboxSettingsManager(FakeStorage(initial)).getResamplerMode().first(),
                "stored $stored",
            )
        }
        val storage = FakeStorage()
        RealChipboxSettingsManager(storage).setResamplerMode(ResamplerMode.LINEAR)
        assertEquals("LINEAR", storage.raw("setting.audio.resampler"))
    }

    @Test
    fun `boolean settings default to on and store true or false`() = runTest {
        val cases = listOf(
            "setting.shuffle.skip_short_tracks" to RealChipboxSettingsManager::getShuffleSkipsShortTracks,
            "setting.audio.volume_normalization" to RealChipboxSettingsManager::getVolumeNormalizationEnabled,
            "setting.audio.fade_in" to RealChipboxSettingsManager::getFadeInEnabled,
        )
        cases.forEach { (key, read) ->
            assertEquals(true, read(RealChipboxSettingsManager(FakeStorage())).first(), key)
            assertEquals(false, read(RealChipboxSettingsManager(FakeStorage(mapOf(key to "false")))).first(), key)
            assertEquals(true, read(RealChipboxSettingsManager(FakeStorage(mapOf(key to "true")))).first(), key)
            listOf("garbage", "TRUE", "False", "1", "").forEach { stored ->
                assertEquals(true, read(RealChipboxSettingsManager(FakeStorage(mapOf(key to stored)))).first(), "$key=$stored")
            }
        }
        val storage = FakeStorage()
        val manager = RealChipboxSettingsManager(storage)
        manager.setShuffleSkipsShortTracks(false)
        manager.setVolumeNormalizationEnabled(true)
        manager.setFadeInEnabled(false)
        assertEquals("false", storage.raw("setting.shuffle.skip_short_tracks"))
        assertEquals("true", storage.raw("setting.audio.volume_normalization"))
        assertEquals("false", storage.raw("setting.audio.fade_in"))
    }

    @Test
    fun `fonts keep their keys`() = runTest {
        val storage = FakeStorage()
        val manager = RealChipboxSettingsManager(storage)
        manager.setBrandFont("Brand")
        manager.setPlainFont("Plain")

        assertEquals("Brand", storage.raw("setting.font.brand"))
        assertEquals("Plain", storage.raw("setting.font.plain"))
        assertEquals("Brand", manager.getBrandFont().first())
    }
}
