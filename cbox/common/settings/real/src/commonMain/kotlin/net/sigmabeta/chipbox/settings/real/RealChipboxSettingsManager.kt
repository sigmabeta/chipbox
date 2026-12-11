package net.sigmabeta.chipbox.settings.real

import kotlinx.coroutines.flow.Flow
import net.sigmabeta.chipbox.settings.ChipboxSettingsManager
import net.sigmabeta.chipbox.settings.ResamplerMode
import net.sigmabeta.sage.settings.ThemeMode
import net.sigmabeta.sage.storage.common.Storage
import net.sigmabeta.sage.storage.common.booleanFlow
import net.sigmabeta.sage.storage.common.enumFlow
import net.sigmabeta.sage.storage.common.saveBoolean
import net.sigmabeta.sage.storage.common.saveEnum

class RealChipboxSettingsManager(private val storage: Storage) : ChipboxSettingsManager {
    override fun getBrandFont(): Flow<String?> = storage.savedStringFlow(KEY_BRAND_FONT)
    override fun setBrandFont(fontName: String) = storage.saveString(KEY_BRAND_FONT, fontName)

    override fun getPlainFont(): Flow<String?> = storage.savedStringFlow(KEY_PLAIN_FONT)
    override fun setPlainFont(fontName: String) = storage.saveString(KEY_PLAIN_FONT, fontName)

    override fun getThemeMode(): Flow<ThemeMode> = storage.enumFlow(KEY_THEME_MODE, ThemeMode.DEFAULT)

    override fun setThemeMode(mode: ThemeMode) = storage.saveEnum(KEY_THEME_MODE, mode)

    override fun getResamplerMode(): Flow<ResamplerMode> = storage.enumFlow(KEY_RESAMPLER_MODE, ResamplerMode.DEFAULT)

    override fun setResamplerMode(mode: ResamplerMode) = storage.saveEnum(KEY_RESAMPLER_MODE, mode)

    // Defaults to on (no stored value → true): most listeners would rather not get ambushed by a
    // 2-second jingle mid-shuffle, so we opt them in until they say otherwise.
    override fun getShuffleSkipsShortTracks(): Flow<Boolean> = storage.booleanFlow(KEY_SHUFFLE_SKIP_SHORT, default = true)

    override fun setShuffleSkipsShortTracks(value: Boolean) =
        storage.saveBoolean(KEY_SHUFFLE_SKIP_SHORT, value)

    // Defaults to on (no stored value → true): loudness normalization is the expected default so
    // tracks don't lurch in volume across a varied library.
    override fun getVolumeNormalizationEnabled(): Flow<Boolean> = storage.booleanFlow(KEY_VOLUME_NORMALIZATION, default = true)

    override fun setVolumeNormalizationEnabled(value: Boolean) =
        storage.saveBoolean(KEY_VOLUME_NORMALIZATION, value)

    // Defaults to on (no stored value → true): the short fade-in muffles the loud glitchy noises
    // some emulators emit on a track's first frames, so it's on unless the user opts out.
    override fun getFadeInEnabled(): Flow<Boolean> = storage.booleanFlow(KEY_FADE_IN, default = true)

    override fun setFadeInEnabled(value: Boolean) =
        storage.saveBoolean(KEY_FADE_IN, value)

    companion object {
        const val KEY_BRAND_FONT = "setting.font.brand"
        const val KEY_PLAIN_FONT = "setting.font.plain"
        const val KEY_THEME_MODE = "setting.theme.mode"
        const val KEY_RESAMPLER_MODE = "setting.audio.resampler"
        const val KEY_SHUFFLE_SKIP_SHORT = "setting.shuffle.skip_short_tracks"
        const val KEY_VOLUME_NORMALIZATION = "setting.audio.volume_normalization"
        const val KEY_FADE_IN = "setting.audio.fade_in"
    }
}
