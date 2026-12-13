package net.sigmabeta.chipbox.telemetry

/**
 * The detail of an `action` Event: a short, structured string such as `kind=track` or
 * `normalize_volume=on`.
 *
 * The type is closed. Its only constructors take enums (or a [Boolean] through [on]), so free text
 * — a track name, a folder path, a query — can never be sent as a detail. [of] sends one enum's
 * name, for an action whose detail is a single value; [kind] sends `kind=<favorite kind>`;
 * [setting] sends `"<setting>=<value>"`, or `"<setting>=on"` / `"<setting>=off"` for a toggle.
 * Details compare by the string they send.
 */
sealed class TelemetryDetail {
    /** The string this detail sends as the `detail` attribute. */
    abstract val wireValue: String

    override fun equals(other: Any?): Boolean = other is TelemetryDetail && other.wireValue == wireValue

    override fun hashCode(): Int = wireValue.hashCode()

    override fun toString(): String = wireValue

    private class Encoded(override val wireValue: String) : TelemetryDetail()

    companion object {
        /** The detail for a single enum value: its [Enum.name] in lower snake case, nothing else. */
        fun of(enumValue: Enum<*>): TelemetryDetail = Encoded(enumValue.name.toWireName())

        /** `kind=<track|game|artist>`: what a `favorite_toggled` action changed. */
        fun kind(kind: FavoriteKind): TelemetryDetail = Encoded("kind=" + kind.name.toWireName())

        /**
         * `"<setting>=<value>"` when [value] is given, else the bare `"<setting>"` name, for a
         * toggle whose value is unknown at this point.
         */
        fun setting(name: SettingName, value: Enum<*>? = null): TelemetryDetail {
            val encoded = value?.let { "=" + it.name.toWireName() }.orEmpty()
            return Encoded(name.wireName + encoded)
        }

        /** `on` or `off`, the value side of a boolean setting: [setting] then combines them. */
        fun on(value: Boolean): TelemetryDetail = Encoded(if (value) "on" else "off")

        /** `"<setting>=<value>"` from a [setting] name and a [value] such as [on]'s result. */
        fun setting(name: SettingName, value: TelemetryDetail): TelemetryDetail =
            Encoded(name.wireName + "=" + value.wireValue)
    }
}

/** `SHUFFLE_SKIPS_SHORT_TRACKS` and `EnergyMitt` both become lower snake case. */
internal fun String.toWireName(): String {
    val source = this
    return buildString {
        source.forEachIndexed { index, char ->
            if (char.isUpperCase()) {
                val previous = source.getOrNull(index - 1)
                if (previous != null && previous != '_' && !previous.isUpperCase()) append('_')
                append(char.lowercaseChar())
            } else {
                append(char)
            }
        }
    }
}
