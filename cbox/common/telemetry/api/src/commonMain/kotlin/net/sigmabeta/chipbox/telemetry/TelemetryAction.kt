package net.sigmabeta.chipbox.telemetry

/**
 * The allowlisted **Actions** an `action` Event can report. [wireName] is the name sent on the wire.
 *
 * This is a default-deny list: an action that is not an entry sends nothing. `rescan_finished`
 * is not here because it carries counts and has its own call
 * ([ChipboxTelemetry.recordRescanFinished]).
 */
enum class TelemetryAction(val wireName: String) {
    FAVORITE_TOGGLED("favorite_toggled"),
    PLAYLIST_CREATED("playlist_created"),
    PLAYLIST_TRACKS_ADDED("playlist_tracks_added"),
    PLAYLIST_TRACK_REMOVED("playlist_track_removed"),
    RESCAN_STARTED("rescan_started"),
    FOLDER_ADDED("folder_added"),
    FOLDER_REMOVED("folder_removed"),
    SETTING_CHANGED("setting_changed"),
}
