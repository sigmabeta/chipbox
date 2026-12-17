package net.sigmabeta.chipbox.cli

import net.sigmabeta.sage.ui.StringProvider

/**
 * The CLI's [StringProvider], backed by the single multiplatform string source
 * (cbox/common/strings/real's composeResources) — the same values the Android/desktop apps resolve,
 * instead of the old hand-maintained PLATFORM_* subset — plus SAGE's shared terminal vocabulary
 * (`TuiStrings.english`). Loaded once, lazily, since menus and flows resolve text through it.
 *
 * Unlike the apps, the CLI reads the packaged `.cvr` files itself (see [cliClasspathStringProvider])
 * rather than calling SAGE's Compose-resources string loader, which would route through Compose
 * Resources and pull skiko into a headless process just to probe the system theme.
 */
val cliStringProvider: StringProvider by lazy { cliClasspathStringProvider() }
