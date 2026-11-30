package net.sigmabeta.chipbox.settings

/**
 * User-selectable app theme. [SYSTEM] follows the OS light/dark setting and is the default;
 * [LIGHT] / [DARK] pin the respective Chipbox color scheme regardless of the system setting.
 */
enum class ThemeMode {
    LIGHT,
    DARK,
    SYSTEM,
    ;

    /** The `darkTheme` override this choice maps to: true dark, false light, null follows the system. */
    fun toDarkTheme(): Boolean? = when (this) {
        LIGHT -> false
        DARK -> true
        SYSTEM -> null
    }

    companion object {
        val DEFAULT: ThemeMode = SYSTEM

        /** Parses a persisted [name] back into a [ThemeMode], falling back to [DEFAULT]. */
        fun fromStorageValue(value: String?): ThemeMode = entries.firstOrNull { it.name == value } ?: DEFAULT
    }
}
