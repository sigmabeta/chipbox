package net.sigmabeta.chipbox.uitest

import net.sigmabeta.chipbox.features.artistdetail.ArtistDetail
import net.sigmabeta.chipbox.features.gamedetail.GameDetail
import net.sigmabeta.chipbox.features.nowplaying.NowPlaying
import net.sigmabeta.chipbox.models.Artist
import net.sigmabeta.chipbox.models.Game
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.common.playerstatus.api.PLAYER_STATUS_TAG
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.common.RepeatMode
import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.SessionRequest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The Now Playing screen's in-screen "ContextMenu" that replaces the track-info block. Tapping the
 * track info opens LINKS (game + artist jump-offs); the menu button opens CONTROLS (repeat/shuffle
 * rows that toggle on tap); the back row returns to NONE. The desktop harness renders the wide
 * two-panel layout (the setlist is pinned as a panel), so the transport's leftmost slot is the
 * Favorites jump-off rather than the setlist toggle.
 *
 * Every test seeds a live session via [startNowPlaying] first — the screen bounces straight back
 * when the player is idle — then drives the real menu over the [net.sigmabeta.chipbox.player.director.fake.FakeDirector].
 */
class NowPlayingTest {

    @Test
    fun nowPlayingHidesShellChromeUntilTheContentIsTapped() = runChipboxUiTest {
        val track = singleArtistTrack()
        startNowPlaying(track = track, session = allTracksSession())
        waitForContent(track.title)

        assertFalse(hasTag(SHELL_TOP_BAR_TAG), "the top bar starts hidden")
        assertFalse(hasTag(NAV_RAIL_TAG), "the nav rail starts hidden")
        assertFalse(hasTag(NAV_BAR_TAG), "the nav bar starts hidden")
        assertFalse(hasTag(PLAYER_STATUS_TAG), "the mini-player overlay is hidden on Now Playing")

        click(track.title)

        assertTrue(hasTag(SHELL_TOP_BAR_TAG), "tapping the content brings the top bar back")
        assertTitle("Playing all tracks")
        assertTrue(
            hasTag(NAV_RAIL_TAG) || hasTag(NAV_BAR_TAG),
            "tapping the content brings the navigation chrome back",
        )
        assertFalse(hasTag(PLAYER_STATUS_TAG), "the mini-player overlay stays hidden on Now Playing")
    }

    @Test
    fun trackInfoTapOpensLinksGameRowNavigates() = runChipboxUiTest {
        startNowPlaying(track = singleArtistTrack(), session = allTracksSession())

        clickTag(TRACK_INFO_TAG) // open LINKS
        clickTag(CTX_GAME_TAG) // game row

        assertNavigationEvent(GameDetail(gameId(GAME_TITLE)))
    }

    @Test
    fun linksArtistRowOpensArtistDetailForOneArtist() = runChipboxUiTest {
        startNowPlaying(track = singleArtistTrack(), session = allTracksSession())

        clickTag(TRACK_INFO_TAG) // open LINKS
        clickTag(CTX_ARTISTS_TAG) // single artist → navigate straight through

        assertNavigationEvent(ArtistDetail(artistId(ARTIST_JAKE)))
    }

    @Test
    fun linksArtistRowExpandsToArtistsForSeveralArtists() = runChipboxUiTest {
        startNowPlaying(track = twoArtistTrack(), session = allTracksSession())

        clickTag(TRACK_INFO_TAG)
        // A multi-artist track's artist link opens the ARTISTS picker rather than navigating.
        clickTag(CTX_ARTISTS_TAG)
        clickTag(ctxArtistTag(artistId(ARTIST_MICHIKO)))

        assertNavigationEvent(ArtistDetail(artistId(ARTIST_MICHIKO)))
    }

    @Test
    fun menuButtonOpensControls() = runChipboxUiTest {
        startNowPlaying(track = singleArtistTrack(), session = allTracksSession())

        clickTag(MENU_BUTTON_TAG)

        // The CONTROLS rows render the real human-readable repeat/shuffle strings.
        assertTextInRow(REPEAT_OFF_LABEL)
        assertTextInRow(SHUFFLE_OFF_LABEL)
    }

    @Test
    fun controlsRepeatRowAdvancesRepeatMode() = runChipboxUiTest {
        startNowPlaying(
            track = singleArtistTrack(),
            session = allTracksSession(repeatMode = RepeatMode.OFF),
        )

        clickTag(MENU_BUTTON_TAG)
        clickTag(CTX_REPEAT_TAG)

        // OFF cycles to ALL.
        assertDirectorReceived(SessionRequest.SetRepeatMode(RepeatMode.ALL))
    }

    @Test
    fun controlsShuffleRowTogglesShuffle() = runChipboxUiTest {
        startNowPlaying(
            track = singleArtistTrack(),
            session = allTracksSession(shuffled = false),
        )

        clickTag(MENU_BUTTON_TAG)
        clickTag(CTX_SHUFFLE_TAG)

        assertDirectorReceived(SessionRequest.SetShuffled(true))
    }

    @Test
    fun contextMenuBackRowReturnsToTrackInfo() = runChipboxUiTest {
        startNowPlaying(track = singleArtistTrack(), session = allTracksSession())

        clickTag(MENU_BUTTON_TAG)
        assertTextInRow(REPEAT_OFF_LABEL)

        clickTag(CTX_BACK_TAG)

        assertTextNotInRow(REPEAT_OFF_LABEL)
    }

    @Test
    fun wideLayoutFavoritesButtonTogglesCurrentTrackFavorite() = runChipboxUiTest {
        assumeWideNowPlayingLayout()
        val track = singleArtistTrack()
        startNowPlaying(track = track, session = allTracksSession())

        // The wide two-panel layout pins the setlist, so the transport's leftmost button is the
        // current track's favorite toggle (a duplicate of the CONTROLS row).
        assertTrue(hasTag(FAVORITES_BUTTON_TAG), "the wide layout's transport has the favorites button")
        clickTag(FAVORITES_BUTTON_TAG)

        assertTrue(isTrackFavorited(track.id))
    }

    @Test
    fun phoneLayoutMenuFavoriteRowTogglesCurrentTrackFavorite() = runChipboxUiTest {
        assumePhoneNowPlayingLayout()
        val track = singleArtistTrack()
        startNowPlaying(track = track, session = allTracksSession())

        // A phone's narrow layout has the setlist toggle in the transport's leftmost slot, so the
        // track is favorited the way a phone user does it: through the CONTROLS favorite row.
        assertTrue(hasTag(SETLIST_BUTTON_TAG), "the phone layout's transport has the setlist toggle")
        assertFalse(hasTag(FAVORITES_BUTTON_TAG), "the phone layout's transport has no favorites button")
        clickTag(MENU_BUTTON_TAG)
        clickTag(CTX_FAVORITES_TAG)

        assertTrue(isTrackFavorited(track.id))
    }

    @Test
    fun linksLongMetadataTagOpensTheTagDetailView() = runChipboxUiTest {
        // A comment too long to read on the single ellipsized LINKS row is tappable; tapping it
        // drills into the TAG view, which shows the full text (and the LINKS rows are gone).
        val longComment = "Arranged by Yuzo Koshiro and reconstructed from the original sound driver."
        startNowPlaying(track = tagTrack(comment = longComment), session = allTracksSession())

        clickTag(TRACK_INFO_TAG) // open LINKS
        assertTextInRow(GAME_TITLE) // the LINKS game row is up
        clickTag(CTX_COMMENT_TAG) // the long comment is expandable

        assertTextInRow(longComment) // TAG view shows the full comment
        assertTextNotInRow(GAME_TITLE) // the LINKS rows are gone — we're in TAG
    }

    @Test
    fun linksShortMetadataTagIsInertAndStaysInLinks() = runChipboxUiTest {
        // A short dumper fits the inline row, so its tap does nothing — the LINKS menu stays put
        // rather than opening an empty TAG view.
        startNowPlaying(track = tagTrack(dumper = "Datschge"), session = allTracksSession())

        clickTag(TRACK_INFO_TAG) // open LINKS
        clickTag(CTX_DUMPER_TAG) // short → inert

        assertTextInRow(GAME_TITLE) // still in LINKS (its game row is present)
    }

    // ---- fixtures ----

    // Seed a live session via the generic harness verb, then open Now Playing on top of it.
    private fun ChipboxUiTest.startNowPlaying(track: Track, session: Session) {
        startFromSession(session = session, track = track)
        startAtScreen(NowPlaying)
    }

    private fun ChipboxUiTest.singleArtistTrack(): Track = ironQuestTrack(listOf(artistOf(ARTIST_JAKE)))

    private fun ChipboxUiTest.twoArtistTrack(): Track =
        ironQuestTrack(listOf(artistOf(ARTIST_JAKE), artistOf(ARTIST_MICHIKO)))

    // A synthetic now-playing track that points at real library ids, so the game/artist links
    // navigate to detail screens the harness can render.
    private fun ChipboxUiTest.ironQuestTrack(artists: List<Artist>): Track {
        val ironQuestId = gameId(GAME_TITLE)
        return Track(
            id = 1L,
            path = "/iron-quest/$TRACK_TITLE",
            source = "test",
            title = TRACK_TITLE,
            trackLengthMs = 154_000L,
            trackNumber = 1,
            fadeLengthMs = 0L,
            game = Game(id = ironQuestId, title = GAME_TITLE, photoUrl = null, artists = null, tracks = null),
            artists = artists,
            platform = Platform.OTHER,
            gameId = ironQuestId,
        )
    }

    // A now-playing track carrying extended file-tag metadata, for the TAG-view tests. Points at the
    // same real library ids as [ironQuestTrack] so the LINKS rows render.
    private fun ChipboxUiTest.tagTrack(comment: String = "", dumper: String = ""): Track {
        val ironQuestId = gameId(GAME_TITLE)
        return Track(
            id = 1L,
            path = "/iron-quest/$TRACK_TITLE",
            source = "test",
            title = TRACK_TITLE,
            trackLengthMs = 154_000L,
            trackNumber = 1,
            fadeLengthMs = 0L,
            game = Game(id = ironQuestId, title = GAME_TITLE, photoUrl = null, artists = null, tracks = null),
            artists = listOf(artistOf(ARTIST_JAKE)),
            platform = Platform.OTHER,
            gameId = ironQuestId,
            comment = comment.ifEmpty { null },
            dumper = dumper.ifEmpty { null },
        )
    }

    private fun ChipboxUiTest.artistOf(name: String): Artist =
        Artist(id = artistId(name), name = name, photoUrl = null, tracks = null, games = null)

    private fun allTracksSession(
        repeatMode: RepeatMode = RepeatMode.OFF,
        shuffled: Boolean = false,
    ): Session = Session(
        type = SessionType.ALL_TRACKS,
        contentId = 0L,
        repeatMode = repeatMode,
        shuffled = shuffled,
    )

    // Per-artist ARTISTS-row tag, keyed by artist id. Mirrors nowPlayingCtxArtistTag in
    // NowPlayingContent.kt.
    private fun ctxArtistTag(artistId: Long) = "NowPlayingCtxArtist:$artistId"

    private companion object {
        const val GAME_TITLE = "Iron Quest"
        const val TRACK_TITLE = "Castle 36"
        const val ARTIST_JAKE = "Jake Shimomura"
        const val ARTIST_MICHIKO = "Michiko Tanaka"

        // The real CONTROLS-row strings for an off/sequential session (strings-now-playing.xml).
        const val REPEAT_OFF_LABEL = "Playing sequentially"
        const val SHUFFLE_OFF_LABEL = "Playing in order"

        // SAGE's shell chrome tags (kept in sync with SAGE's nav-scaffold and tab-shell).
        const val SHELL_TOP_BAR_TAG = "sage-tab-shell-top-bar"
        const val NAV_RAIL_TAG = "sage-nav-rail"
        const val NAV_BAR_TAG = "sage-nav-bar"

        // Kept in sync with the NOW_PLAYING_*_TAG constants in NowPlayingContent.kt.
        const val TRACK_INFO_TAG = "NowPlayingTrackInfo"
        const val MENU_BUTTON_TAG = "NowPlayingMenuButton"
        const val FAVORITES_BUTTON_TAG = "NowPlayingFavoritesButton"
        const val SETLIST_BUTTON_TAG = "NowPlayingSetlistButton"
        const val CTX_BACK_TAG = "NowPlayingCtxBack"
        const val CTX_GAME_TAG = "NowPlayingCtxGame"
        const val CTX_ARTISTS_TAG = "NowPlayingCtxArtists"
        const val CTX_REPEAT_TAG = "NowPlayingCtxRepeat"
        const val CTX_SHUFFLE_TAG = "NowPlayingCtxShuffle"
        const val CTX_FAVORITES_TAG = "NowPlayingCtxFavorites"
        const val CTX_COMMENT_TAG = "NowPlayingCtxComment"
        const val CTX_DUMPER_TAG = "NowPlayingCtxDumper"
    }
}
