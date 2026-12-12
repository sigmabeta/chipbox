package net.sigmabeta.chipbox.telemetry

/**
 * Every Settings entry a user can change, named as it goes on the wire. The hidden debug switches
 * are not entries: they are not reported.
 */
enum class SettingName(val wireName: String) {
    THEME("theme"),
    RESAMPLER("resampler"),
    LARGE_FONT("large_font"),
    SMALL_FONT("small_font"),
    SHUFFLE_SKIPS_SHORT_TRACKS("shuffle_skips_short_tracks"),
    NORMALIZE_VOLUME("normalize_volume"),
    MUFFLE_GLITCHES("muffle_glitches"),
    TELEMETRY("telemetry"),
}
