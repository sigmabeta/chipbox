package net.sigmabeta.chipbox.telemetry.real

import net.sigmabeta.chipbox.telemetry.FavoriteKind
import net.sigmabeta.chipbox.telemetry.SettingName
import net.sigmabeta.chipbox.telemetry.TelemetryDetail
import kotlin.test.Test
import kotlin.test.assertEquals

class TelemetryDetailTest {
    @Test
    fun `of sends the enum's name in lower snake case`() {
        assertEquals("shuffle", TelemetryDetail.of(Sample.SHUFFLE).wireValue)
        assertEquals("camel_case", TelemetryDetail.of(Sample.CamelCase).wireValue)
        assertEquals("a_b_c", TelemetryDetail.of(Sample.A_B_C).wireValue)
    }

    @Test
    fun `kind sends kind and the favorite kind`() {
        assertEquals("kind=track", TelemetryDetail.kind(FavoriteKind.TRACK).wireValue)
        assertEquals("kind=game", TelemetryDetail.kind(FavoriteKind.GAME).wireValue)
        assertEquals("kind=artist", TelemetryDetail.kind(FavoriteKind.ARTIST).wireValue)
    }

    @Test
    fun `setting sends the setting and an enum value`() {
        assertEquals(
            "resampler=cubic",
            TelemetryDetail.setting(SettingName.RESAMPLER, Sample.CUBIC).wireValue,
        )
    }

    @Test
    fun `setting alone sends the bare name`() {
        assertEquals("normalize_volume", TelemetryDetail.setting(SettingName.NORMALIZE_VOLUME).wireValue)
    }

    @Test
    fun `on sends on or off`() {
        assertEquals("on", TelemetryDetail.on(true).wireValue)
        assertEquals("off", TelemetryDetail.on(false).wireValue)
    }

    @Test
    fun `setting combined with a toggle value sends name equals on or off`() {
        assertEquals(
            "normalize_volume=on",
            TelemetryDetail.setting(SettingName.NORMALIZE_VOLUME, TelemetryDetail.on(true)).wireValue,
        )
        assertEquals(
            "telemetry=off",
            TelemetryDetail.setting(SettingName.TELEMETRY, TelemetryDetail.on(false)).wireValue,
        )
    }

    private enum class Sample {
        SHUFFLE,
        CamelCase,
        A_B_C,
        CUBIC,
    }
}
