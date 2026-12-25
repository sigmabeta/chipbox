package net.sigmabeta.chipbox.telemetry

import net.sigmabeta.sage.telemetry.TelemetryAction

/**
 * The only **Actions** chipbox reports; an action that is not an entry cannot be sent. `rescan_finished` is not
 * here because it carries counts and has its own call, [recordRescanFinished].
 */
enum class ChipboxAction(override val wireName: String) : TelemetryAction {
    /** The detail is `kind=<track|game|artist>` ([ChipboxDetailName.KIND]), never which one. */
    FAVORITE_TOGGLED("favorite_toggled"),
    PLAYLIST_CREATED("playlist_created"),
    PLAYLIST_TRACKS_ADDED("playlist_tracks_added"),
    PLAYLIST_TRACK_REMOVED("playlist_track_removed"),
    RESCAN_STARTED("rescan_started"),
    FOLDER_ADDED("folder_added"),
    FOLDER_REMOVED("folder_removed"),

    /** The detail is `<setting>=<value>`, with a [ChipboxSetting] and one of its closed set of values. */
    SETTING_CHANGED("setting_changed"),
}

/** The name in front of a [ChipboxAction]'s detail, sent in lower case (`kind=track`). */
enum class ChipboxDetailName {
    /** With a [FavoriteKind]. */
    KIND,
}

/**
 * The settings a [ChipboxAction.SETTING_CHANGED] can name, sent in lower case (`large_font`). The hidden debug
 * switches are not entries: they are not reported.
 */
enum class ChipboxSetting {
    THEME,
    RESAMPLER,
    LARGE_FONT,
    SMALL_FONT,
    SHUFFLE_SKIPS_SHORT_TRACKS,
    NORMALIZE_VOLUME,
    MUFFLE_GLITCHES,
    TELEMETRY,
}
