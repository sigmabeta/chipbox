package net.sigmabeta.chipbox.telemetry

/**
 * Records chipbox's own **Events** into **Telemetry**. Every call is non-blocking, never throws,
 * and records nothing while [TelemetryConsent] is off.
 */
interface ChipboxTelemetry {
    /** `app_open`: once per launch, when the app has started. */
    fun recordAppOpen()

    /**
     * `screen_view` for the screen [destination] leads to: a route key such as `Settings` or
     * `GameDetail(id = 42)`. Only the route key's simple class name is sent, never its arguments,
     * and a screen equal to the previous one is not sent again.
     */
    fun recordScreenView(destination: Any)

    /** `crash`: a crash the app recorded locally, drained at the next launch or when seen (browser). */
    fun recordCrash(crash: TelemetryCrash)

    /**
     * `error`: a handled error the app logged. [operation] names the part of the app that logged it
     * (a short tag). The error's text is never sent: it can name the user's tracks and files.
     */
    fun recordError(operation: String)

    /** `play`: one **Recorded play**, with pseudonyms in place of every name. */
    fun recordPlay(play: TelemetryPlay)

    /**
     * `search_performed`: a submitted search and how many results it had. The search text itself
     * is never sent.
     */
    fun recordSearch(resultCount: Int, screen: String)

    /**
     * `action`: one allowlisted user action, with an optional structured [detail]. Actions not in
     * [TelemetryAction] cannot be passed here, and no detail can carry free text.
     */
    fun recordAction(action: TelemetryAction, detail: TelemetryDetail? = null)

    /**
     * `action` with `action` = `rescan_finished`: a library rescan ended, with what it found. Every
     * entry point reports through here so each scan counts once.
     */
    fun recordRescanFinished(games: Int, tracks: Int, failures: Int, skipped: Int)
}
