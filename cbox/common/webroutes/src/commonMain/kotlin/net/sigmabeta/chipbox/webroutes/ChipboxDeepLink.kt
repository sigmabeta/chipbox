package net.sigmabeta.chipbox.webroutes

import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.chipbox.features.errorlog.ErrorLog
import net.sigmabeta.sage.common.routeurl.DeepLinkParser
import net.sigmabeta.sage.common.routeurl.DeepLinkPolicy
import net.sigmabeta.sage.common.routeurl.EmptySegmentPolicy
import net.sigmabeta.sage.common.routeurl.FragmentPolicy
import net.sigmabeta.sage.common.routeurl.QueryPolicy
import net.sigmabeta.sage.common.routeurl.TrailingSlashPolicy
import net.sigmabeta.sage.common.routeurl.WhitespacePolicy

/**
 * Parses a native deep link into the same [ChipboxTarget] the browser uses.
 *
 * The app owns one custom scheme, [SCHEME], and the URI's authority is its first route segment, so
 * a link mirrors the web path:
 *
 * - `chipbox://library/artists` → `/library/artists`
 * - `chipbox://game/42` → `/game/42`
 * - `chipbox://` → Home
 *
 * A bare path (`/game/42` or `game/42`) is accepted too, because that is what a desktop launch
 * argument carries. Query parameters the route declares are decoded as in the web URL (for example
 * an artist's `?name=`), while unknown parameters such as `?api=` are ignored. The route tables are
 * [RouteUrl]'s: admin and debug-only destinations and picker-mode [ChipboxTarget.Deep] `Playlists`
 * have no URL, and the Error Log — reachable by its web URL — is a developer screen on the native
 * apps, so it has no native link whatever the host's [AppCapabilities]. The host's capabilities
 * otherwise filter what its shell may open. Any other scheme, and any value that does not name an
 * allowed destination, decodes to `null`; the host ignores it rather than showing an error.
 *
 * The Android intent filter matches the scheme alone, so the parser is what decides whether a URI
 * is an app link. Keeping that decision here — next to [RouteUrl] — is what stops the Android and
 * desktop hosts from growing two slightly different link formats.
 */
object ChipboxDeepLink {
    /** The custom scheme the Android manifest claims and desktop launch arguments may carry. */
    const val SCHEME = "chipbox"

    private val parser = DeepLinkParser(
        codec = RouteUrl.codec,
        policy = DeepLinkPolicy(
            scheme = SCHEME,
            allowBarePath = true,
            query = QueryPolicy.Parse,
            fragment = FragmentPolicy.Ignore,
            trailingSlash = TrailingSlashPolicy.Accept,
            emptySegments = EmptySegmentPolicy.Ignore,
            whitespace = WhitespacePolicy.Trim,
        ),
    )

    /**
     * Decodes [value] to a target the host exposing [capabilities] may navigate to, or null when
     * it is not an app deep link.
     */
    fun targetFor(value: String, capabilities: AppCapabilities = AppCapabilities.Default): ChipboxTarget? =
        parser.parse(value)
            ?.takeUnless { target ->
                target is ChipboxTarget.Deep && target.destination is ErrorLog
            }
            ?.takeIf { capabilities.allowsTarget(it) }
}
