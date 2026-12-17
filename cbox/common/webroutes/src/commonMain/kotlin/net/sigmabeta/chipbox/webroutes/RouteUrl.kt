package net.sigmabeta.chipbox.webroutes

import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.chipbox.features.artistdetail.ArtistDetail
import net.sigmabeta.chipbox.features.browsealltracks.BrowseAllTracks
import net.sigmabeta.chipbox.features.browsebyartist.BrowseByArtist
import net.sigmabeta.chipbox.features.browsebygame.BrowseByGame
import net.sigmabeta.chipbox.features.browsebyplatform.BrowseByPlatform
import net.sigmabeta.chipbox.features.errorlog.ErrorLog
import net.sigmabeta.chipbox.features.favorites.Favorites
import net.sigmabeta.chipbox.features.gamedetail.GameDetail
import net.sigmabeta.chipbox.features.gamesforplatform.GamesForPlatform
import net.sigmabeta.chipbox.features.home.Home
import net.sigmabeta.chipbox.features.library.Library
import net.sigmabeta.chipbox.features.nowplaying.NowPlaying
import net.sigmabeta.chipbox.features.playlistdetail.PlaylistDetail
import net.sigmabeta.chipbox.features.playlists.Playlists
import net.sigmabeta.chipbox.features.search.Search
import net.sigmabeta.chipbox.features.settings.Settings
import net.sigmabeta.chipbox.features.tracksforartist.TracksForArtist
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.sage.common.routeurl.AbsoluteUrlPolicy
import net.sigmabeta.sage.common.routeurl.EmptySegmentPolicy
import net.sigmabeta.sage.common.routeurl.FragmentPolicy
import net.sigmabeta.sage.common.routeurl.PercentEncodedStringArg
import net.sigmabeta.sage.common.routeurl.PositiveLongArg
import net.sigmabeta.sage.common.routeurl.QueryPolicy
import net.sigmabeta.sage.common.routeurl.RouteArg
import net.sigmabeta.sage.common.routeurl.RoutePattern
import net.sigmabeta.sage.common.routeurl.RouteRule
import net.sigmabeta.sage.common.routeurl.RouteUrlCodec
import net.sigmabeta.sage.common.routeurl.RouteUrlOptions
import net.sigmabeta.sage.common.routeurl.TrailingSlashPolicy
import net.sigmabeta.sage.common.routeurl.WhitespacePolicy
import net.sigmabeta.sage.common.routeurl.queryArg
import net.sigmabeta.sage.common.routeurl.routePattern

/** The three top-level tabs the shell exposes. */
enum class ChipboxTab { HOME, LIBRARY, SEARCH }

/**
 * A navigable location in the shell.
 *
 * [Tab] is a top-level tab root; [Deep] is a feature route key pushed onto the active tab's stack.
 * The distinction matters: a tab root selects a tab, a deep target is pushed/popped within one.
 */
sealed interface ChipboxTarget {
    data class Tab(val tab: ChipboxTab) : ChipboxTarget
    data class Deep(val destination: Any) : ChipboxTarget
}

/**
 * Path-based URL mirror of the shell's routes. Pure and browser-free: the web host supplies the
 * pathname and applies the returned target, and the Node tests cover the mapping.
 *
 * A thin facade over SAGE's [RouteUrlCodec]: the URL table lives in the rules below, the host's
 * [AppCapabilities] stays a per-call decode filter, and the URL syntax policy is explicit.
 *
 * Rules:
 * - A tab root is a [ChipboxTarget.Tab]; a feature route is a [ChipboxTarget.Deep].
 * - Only routes the web shell exposes are mapped. Admin destinations (Manage Library, Folder
 *   Picker, Rescan Status) and debug destinations (Playback Status, Crash Log, Component Library)
 *   have no rule: decoding them is "unknown", and encoding them is refused.
 * - Picker-mode [Playlists] carries transient bulk-add arguments, so it is never encoded; the
 *   normal (empty) list maps to `/library/playlists`.
 * - Unknown/malformed paths have no target; the host falls back to [ChipboxTab.HOME].
 * - `?api=` (the dev base-URL override) and any other unrecognised query parameter is ignored.
 */
object RouteUrl {

    private val codec: RouteUrlCodec<ChipboxTarget> = RouteUrlCodec(
        rules = listOf(
            tabRoot(ChipboxTab.HOME, Home),
            tabRoot(ChipboxTab.LIBRARY, Library),
            tabRoot(ChipboxTab.SEARCH, Search),

            staticRule("settings", destination = Settings),
            staticRule("settings", "errors", destination = ErrorLog),
            staticRule("now-playing", destination = NowPlaying),
            staticRule("library", "favorites", destination = Favorites),
            staticRule("library", "games", destination = BrowseByGame),
            staticRule("library", "artists", destination = BrowseByArtist),
            staticRule("library", "platforms", destination = BrowseByPlatform),
            staticRule("library", "tracks", destination = BrowseAllTracks),

            // Only the normal browse list is linkable. A picker invocation carries transient
            // pendingTrackIds/suggestedName (and its Screen key is hashed on them), so it must not
            // become a URL that a reload silently reopens in picker mode.
            RouteRule(
                pattern = routePattern {
                    literal("library")
                    literal("playlists")
                },
                encode = { target ->
                    val playlists = (target as? ChipboxTarget.Deep)?.destination as? Playlists
                    val normal = playlists != null &&
                        playlists.pendingTrackIds.isEmpty() &&
                        playlists.suggestedName == null
                    if (normal) emptyMap() else null
                },
                decode = { ChipboxTarget.Deep(Playlists()) },
            ),

            RouteRule(
                pattern = routePattern {
                    literal("library")
                    literal("playlists")
                    arg("id", PositiveLongArg)
                },
                encode = { target ->
                    ((target as? ChipboxTarget.Deep)?.destination as? PlaylistDetail)?.id
                        ?.let { mapOf("id" to it) }
                },
                decode = { values -> values.long("id")?.let { ChipboxTarget.Deep(PlaylistDetail(it)) } },
            ),

            RouteRule(
                pattern = routePattern {
                    literal("game")
                    arg("id", PositiveLongArg)
                },
                encode = { target ->
                    ((target as? ChipboxTarget.Deep)?.destination as? GameDetail)?.id
                        ?.let { mapOf("id" to it) }
                },
                decode = { values -> values.long("id")?.let { ChipboxTarget.Deep(GameDetail(it)) } },
            ),

            RouteRule(
                pattern = routePattern {
                    literal("artist")
                    arg("id", PositiveLongArg)
                },
                encode = { target ->
                    ((target as? ChipboxTarget.Deep)?.destination as? ArtistDetail)?.id
                        ?.let { mapOf("id" to it) }
                },
                decode = { values -> values.long("id")?.let { ChipboxTarget.Deep(ArtistDetail(it)) } },
            ),

            RouteRule(
                pattern = routePattern {
                    literal("artist")
                    arg("id", PositiveLongArg)
                    literal("tracks")
                },
                query = listOf(
                    queryArg("name", PercentEncodedStringArg(plusAsSpace = true), required = false),
                ),
                encode = { target ->
                    val artist = (target as? ChipboxTarget.Deep)?.destination as? TracksForArtist
                    artist?.let { mapOf("id" to it.artistId, "name" to it.artistName) }
                },
                decode = { values ->
                    values.long("id")?.let { id ->
                        ChipboxTarget.Deep(TracksForArtist(id, values.string("name").orEmpty()))
                    }
                },
            ),

            RouteRule(
                pattern = routePattern {
                    literal("platform")
                    arg("platform", PlatformArg)
                    literal("games")
                },
                encode = { target ->
                    val games = (target as? ChipboxTarget.Deep)?.destination as? GamesForPlatform
                    games?.let { mapOf("platform" to it.platform) }
                },
                decode = { values ->
                    values.value<Platform>("platform")?.let { ChipboxTarget.Deep(GamesForPlatform(it)) }
                },
            ),
        ),
        options = RouteUrlOptions(
            absoluteUrls = AbsoluteUrlPolicy.AcceptHttp,
            query = QueryPolicy.Parse,
            fragment = FragmentPolicy.Ignore,
            trailingSlash = TrailingSlashPolicy.Accept,
            emptySegments = EmptySegmentPolicy.Reject,
            whitespace = WhitespacePolicy.Trim,
        ),
    )

    /**
     * The canonical URL for [target], or null when the target has no web URL (admin/debug-only
     * screens, picker-mode Playlists, unknown destinations). Callers should skip the history entry
     * rather than inventing one.
     */
    fun encode(target: ChipboxTarget): String? = codec.encode(target)

    /**
     * The target for [path] (a pathname, optionally with a query string; absolute URLs are also
     * accepted), or null when the path is unknown or the host's [capabilities] hide it. Callers
     * treat null as "go to the root".
     */
    fun decode(path: String, capabilities: AppCapabilities = AppCapabilities.Default): ChipboxTarget? =
        codec.decodeRoute(path) { target -> capabilities.allowsTarget(target) }

    /**
     * True when [path] has no route (or the host withholds it), so a host that fell back to the
     * root must canonicalise the current history entry rather than leave the dead path in the URL
     * bar. A well-formed path decodes to a target and needs no rewrite.
     */
    fun needsCanonicalization(path: String, capabilities: AppCapabilities = AppCapabilities.Default): Boolean =
        codec.needsCanonicalization(path) { target -> capabilities.allowsTarget(target) }

    private fun AppCapabilities.allowsTarget(target: ChipboxTarget): Boolean = when (target) {
        is ChipboxTarget.Tab -> true
        is ChipboxTarget.Deep -> allowsNavigation(target.destination)
    }
}

private fun tabRoot(tab: ChipboxTab, destination: Any): RouteRule<ChipboxTarget> = RouteRule(
    pattern = when (tab) {
        ChipboxTab.HOME -> RoutePattern.ROOT
        ChipboxTab.LIBRARY -> routePattern { literal("library") }
        ChipboxTab.SEARCH -> routePattern { literal("search") }
    },
    encode = { target ->
        val isTabRoot = target == ChipboxTarget.Tab(tab) || target == ChipboxTarget.Deep(destination)
        if (isTabRoot) emptyMap() else null
    },
    decode = { ChipboxTarget.Tab(tab) },
)

private fun staticRule(vararg path: String, destination: Any): RouteRule<ChipboxTarget> = RouteRule(
    pattern = routePattern { path.forEach { literal(it) } },
    encode = { target ->
        if ((target as? ChipboxTarget.Deep)?.destination == destination) emptyMap() else null
    },
    decode = { ChipboxTarget.Deep(destination) },
)

private object PlatformArg : RouteArg<Platform> {
    override fun encode(value: Platform): String = value.name

    override fun decode(raw: String): Platform? =
        Platform.entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
}
