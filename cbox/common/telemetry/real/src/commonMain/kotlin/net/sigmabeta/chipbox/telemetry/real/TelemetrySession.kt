package net.sigmabeta.chipbox.telemetry.real

/**
 * The **Session**: one run of the app, from launch (a process start, or a page load in the
 * browser) to exit. Its random [id] is minted when the session is created, kept only in memory,
 * and sent with every **Event** of the run as the `session.id` resource attribute. The app graph
 * creates one per launch.
 */
class TelemetrySession(val id: String = newId())
