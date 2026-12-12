package net.sigmabeta.chipbox.telemetry.real

/**
 * Where **Telemetry** goes: the collector's OTLP/HTTP logs [url] and its write [token], both
 * supplied at build time. A blank [url] (a dev build or a fork) turns reporting off entirely.
 * [toString] never shows the token.
 */
class TelemetryEndpoint(val url: String, val token: String) {
    /** True when no endpoint was configured, which binds the no-op reporter. */
    val isBlank: Boolean get() = url.isBlank()

    override fun toString(): String =
        "TelemetryEndpoint(url=${url.ifBlank { "<blank>" }}, token=${if (token.isBlank()) "<blank>" else "***"})"
}
