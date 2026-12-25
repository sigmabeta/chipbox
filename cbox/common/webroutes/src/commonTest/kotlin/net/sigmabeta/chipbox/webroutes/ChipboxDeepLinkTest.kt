package net.sigmabeta.chipbox.webroutes

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.chipbox.features.artistdetail.ArtistDetail
import net.sigmabeta.chipbox.features.errorlog.ErrorLog
import net.sigmabeta.chipbox.features.favorites.Favorites
import net.sigmabeta.chipbox.features.gamedetail.GameDetail
import net.sigmabeta.chipbox.features.gamesforplatform.GamesForPlatform
import net.sigmabeta.chipbox.features.nowplaying.NowPlaying
import net.sigmabeta.chipbox.features.playlistdetail.PlaylistDetail
import net.sigmabeta.chipbox.features.playlists.Playlists
import net.sigmabeta.chipbox.features.settings.Settings
import net.sigmabeta.chipbox.features.tracksforartist.TracksForArtist
import net.sigmabeta.chipbox.models.Platform

/**
 * The native deep-link contract: one custom scheme whose authority is the route's first segment,
 * decoded by the same route codec the browser uses.
 */
class ChipboxDeepLinkTest {

    @Test
    fun `the scheme decodes tab roots`() {
        assertEquals(ChipboxTarget.Tab(ChipboxTab.HOME), ChipboxDeepLink.targetFor("chipbox://"))
        assertEquals(ChipboxTarget.Tab(ChipboxTab.LIBRARY), ChipboxDeepLink.targetFor("chipbox://library"))
        assertEquals(ChipboxTarget.Tab(ChipboxTab.SEARCH), ChipboxDeepLink.targetFor("chipbox://search"))
    }

    @Test
    fun `pushed screens carry their route`() {
        assertEquals(
            ChipboxTarget.Deep(Settings),
            ChipboxDeepLink.targetFor("chipbox://settings"),
        )
        assertEquals(
            ChipboxTarget.Deep(GameDetail(42)),
            ChipboxDeepLink.targetFor("chipbox://game/42"),
        )
        assertEquals(
            ChipboxTarget.Deep(PlaylistDetail(7)),
            ChipboxDeepLink.targetFor("chipbox://library/playlists/7"),
        )
        assertEquals(
            ChipboxTarget.Deep(GamesForPlatform(Platform.SNES)),
            ChipboxDeepLink.targetFor("chipbox://platform/snes/games"),
        )
    }

    @Test
    fun `the artist name travels in the tracks link`() {
        assertEquals(
            ChipboxTarget.Deep(TracksForArtist(4, "Nobuo Uematsu")),
            ChipboxDeepLink.targetFor("chipbox://artist/4/tracks?name=Nobuo%20Uematsu"),
        )
        assertEquals(
            ChipboxTarget.Deep(TracksForArtist(4, "Nobuo Uematsu")),
            ChipboxDeepLink.targetFor("chipbox://artist/4/tracks?name=Nobuo+Uematsu"),
        )
    }

    @Test
    fun `artist names with UTF-8 characters round trip`() {
        listOf("Nobuo Uematsu", "植松伸夫", "Bach / 100% + \"quoted\"").forEach { name ->
            val path = requireNotNull(RouteUrl.encode(ChipboxTarget.Deep(TracksForArtist(9, name)))) { name }
            assertEquals(
                ChipboxTarget.Deep(TracksForArtist(9, name)),
                ChipboxDeepLink.targetFor("chipbox://" + path.removePrefix("/")),
                "round-trip for '$name' via $path",
            )
        }
    }

    @Test
    fun `a tracks link without a name still decodes`() {
        assertEquals(
            ChipboxTarget.Deep(TracksForArtist(4, "")),
            ChipboxDeepLink.targetFor("chipbox://artist/4/tracks"),
        )
    }

    @Test
    fun `unknown query parameters are ignored`() {
        assertEquals(
            ChipboxTarget.Deep(GameDetail(42)),
            ChipboxDeepLink.targetFor("chipbox://game/42?api=http://dev:8080&campaign=123"),
        )
        assertEquals(
            ChipboxTarget.Deep(TracksForArtist(4, "Nobuo Uematsu")),
            ChipboxDeepLink.targetFor("chipbox://artist/4/tracks?name=Nobuo%20Uematsu&api=http://dev:8080"),
        )
    }

    @Test
    fun `links land on the matching screen`() {
        assertEquals(ChipboxTarget.Deep(Favorites), ChipboxDeepLink.targetFor("chipbox://library/favorites"))
        assertEquals(ChipboxTarget.Deep(NowPlaying), ChipboxDeepLink.targetFor("chipbox://now-playing"))
        assertEquals(ChipboxTarget.Deep(Playlists()), ChipboxDeepLink.targetFor("chipbox://library/playlists"))
        assertEquals(
            ChipboxTarget.Deep(ArtistDetail(3)),
            ChipboxDeepLink.targetFor("chipbox://artist/3"),
        )
    }

    @Test
    fun `a scheme link without a path is home`() {
        assertEquals(ChipboxTarget.Tab(ChipboxTab.HOME), ChipboxDeepLink.targetFor("chipbox://"))
    }

    @Test
    fun `bare paths are desktop launch arguments`() {
        assertEquals(
            ChipboxTarget.Deep(GameDetail(42)),
            ChipboxDeepLink.targetFor("/game/42"),
        )
        assertEquals(
            ChipboxTarget.Deep(Settings),
            ChipboxDeepLink.targetFor("settings"),
        )
        assertEquals(
            ChipboxTarget.Tab(ChipboxTab.LIBRARY),
            ChipboxDeepLink.targetFor("library"),
        )
    }

    @Test
    fun `unknown query parameters and fragments are ignored`() {
        assertEquals(
            ChipboxTarget.Tab(ChipboxTab.SEARCH),
            ChipboxDeepLink.targetFor("chipbox://search?campaign=123"),
        )
        assertEquals(
            ChipboxTarget.Deep(GameDetail(42)),
            ChipboxDeepLink.targetFor("chipbox://game/42#top"),
        )
    }

    @Test
    fun `the scheme is case-insensitive and surrounding whitespace is trimmed`() {
        assertEquals(
            ChipboxTarget.Deep(GameDetail(42)),
            ChipboxDeepLink.targetFor("  Chipbox://game/42  "),
        )
    }

    @Test
    fun `trailing slashes and repeated separators are tolerated`() {
        assertEquals(
            ChipboxTarget.Tab(ChipboxTab.LIBRARY),
            ChipboxDeepLink.targetFor("chipbox://library/"),
        )
        assertEquals(
            ChipboxTarget.Deep(GameDetail(42)),
            ChipboxDeepLink.targetFor("chipbox://game//42/"),
        )
    }

    @Test
    fun `other schemes and unknown destinations are ignored`() {
        assertNull(ChipboxDeepLink.targetFor("https://example.com/game/42"))
        assertNull(ChipboxDeepLink.targetFor("otherapp://game/42"))
        assertNull(ChipboxDeepLink.targetFor("chipbox://nope"))
        assertNull(ChipboxDeepLink.targetFor("chipbox://game/0"))
        assertNull(ChipboxDeepLink.targetFor("chipbox://game/-1"))
        assertNull(ChipboxDeepLink.targetFor("chipbox://game/not-a-number"))
        assertNull(ChipboxDeepLink.targetFor("chipbox://library/playlists/0"))
        assertNull(ChipboxDeepLink.targetFor(""))
        assertNull(ChipboxDeepLink.targetFor("   "))
    }

    @Test
    fun `admin and debug destinations have no link`() {
        listOf(
            "manage-library",
            "folder-picker",
            "rescan-status",
            "playback-status",
            "crash-log",
            "component-library",
            "library/manage",
            "library/rescan",
        ).forEach { path ->
            assertNull(ChipboxDeepLink.targetFor("chipbox://$path"), "$path must not decode")
        }
    }

    @Test
    fun `picker mode playlists have no link`() {
        val picker = ChipboxTarget.Deep(Playlists(pendingTrackIds = listOf(1L), suggestedName = "Bulk"))
        assertNull(RouteUrl.encode(picker))
        assertEquals(
            ChipboxTarget.Deep(Playlists()),
            ChipboxDeepLink.targetFor("chipbox://library/playlists?pendingTrackIds=1&suggestedName=Bulk"),
        )
    }

    @Test
    fun `the Error Log has a web URL but no native link whatever the capabilities`() {
        assertEquals("/settings/errors", RouteUrl.encode(ChipboxTarget.Deep(ErrorLog)))
        assertNull(ChipboxDeepLink.targetFor("chipbox://settings/errors", AppCapabilities(showErrorLog = true)))
        assertNull(ChipboxDeepLink.targetFor("chipbox://settings/errors", AppCapabilities(showErrorLog = false)))
        assertNull(ChipboxDeepLink.targetFor("/settings/errors", AppCapabilities(showErrorLog = true)))
    }

    @Test
    fun `every linkable destination round trips through a scheme link`() {
        listOf(
            "/",
            "/library",
            "/search",
            "/settings",
            "/now-playing",
            "/library/favorites",
            "/library/playlists",
            "/library/playlists/7",
            "/library/games",
            "/library/artists",
            "/library/platforms",
            "/library/tracks",
            "/game/42",
            "/artist/3",
            "/artist/4/tracks",
            "/artist/4/tracks?name=Nobuo%20Uematsu",
            "/platform/SNES/games",
        ).forEach { path ->
            val target = requireNotNull(RouteUrl.decode(path)) { path }
            assertEquals(target, ChipboxDeepLink.targetFor("chipbox://" + path.removePrefix("/")))
        }
    }
}
