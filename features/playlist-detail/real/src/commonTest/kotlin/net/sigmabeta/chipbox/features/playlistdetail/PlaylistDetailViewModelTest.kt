package net.sigmabeta.chipbox.features.playlistdetail

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Playlist
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.director.fake.FakeDirector
import net.sigmabeta.chipbox.playlists.fake.FakePlaylistsRepository
import net.sigmabeta.chipbox.repository.fake.FakeRepository
import net.sigmabeta.chipbox.telemetry.ChipboxAction
import net.sigmabeta.sage.appcomm.LCE
import net.sigmabeta.sage.appcomm.SageAction
import net.sigmabeta.sage.components.EditTextListModel
import net.sigmabeta.sage.logging.BluntHatchet
import net.sigmabeta.sage.testing.FakeStringProvider
import net.sigmabeta.sage.testing.FakeTelemetry
import net.sigmabeta.sage.testing.FakeTelemetry.Call
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistDetailViewModelTest {

    @BeforeTest fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `membership ids hydrate into full tracks, in playlist order`() = runTest {
        val playlists = FakePlaylistsRepository()
        val id = playlists.seed("Mix", listOf(2L, 1L))
        val repository = FakeRepository(
            mapOf(
                1L to trackOf(1L, "First"),
                2L to trackOf(2L, "Second"),
            ),
        )
        val vm = PlaylistDetailViewModel(
            id,
            repository,
            playlists,
            FakeDirector(),
            FakeTelemetry(),
            FakeStringProvider.ids(),
            BluntHatchet(),
        )

        val state = vm.state.first { (it.tracks as? LCE.Content)?.data?.isNotEmpty() == true }
        // Order follows the playlist's positions (2 then 1), not the id order.
        assertEquals(listOf("Second", "First"), (state.tracks as LCE.Content).data.map { it.title })
        assertEquals("Mix", (state.playlist as LCE.Content).data.name)
    }

    @Test
    fun `a length that changes while the track plays reaches its row and stays`() = runTest {
        val (vm, playlists, id, director) = seededVm(listOf(1L, 2L))
        director.emitMetadata(trackOf(1L, "Track 1").copy(trackLengthMs = 46_000L))
        assertEquals(listOf(46_000L, 60_000L), vm.trackLengths(2))

        director.emitMetadata(trackOf(2L, "Track 2").copy(trackLengthMs = 162_000L))
        assertEquals(listOf(46_000L, 162_000L), vm.trackLengths(2))

        playlists.setTrackOrder(id, listOf(2L, 1L))
        vm.state.first { (it.tracks as? LCE.Content)?.data?.first()?.id == 2L }
        assertEquals(listOf(162_000L, 46_000L), vm.trackLengths(2))
    }

    private suspend fun PlaylistDetailViewModel.trackLengths(count: Int): List<Long> {
        val content = state.first { (it.tracks as? LCE.Content)?.data?.size == count }.tracks as LCE.Content
        return content.data.map { it.trackLengthMs }
    }

    @Test
    fun `a missing playlist surfaces the not-found state`() = runTest {
        val vm = PlaylistDetailViewModel(
            playlistId = 99L,
            repository = FakeRepository(emptyMap()),
            playlists = FakePlaylistsRepository(),
            director = FakeDirector(),
            telemetry = FakeTelemetry(),
            stringProvider = FakeStringProvider.ids(),
            hatchet = BluntHatchet(),
        )

        val state = vm.state.first { it.notFound }
        assertTrue(state.notFound)
    }

    @Test
    fun `PlayAllClicked starts a PLAYLIST session from the top`() = runTest {
        val (vm, _, id, director) = seededVm(listOf(1L, 2L, 3L))
        vm.state.first { (it.tracks as? LCE.Content)?.data?.size == 3 }

        vm.sendAction(PlaylistDetailAction.PlayAllClicked)

        val start = director.requests.filterIsInstance<SessionRequest.Start>().single()
        assertEquals(SessionType.PLAYLIST, start.session.type)
        assertEquals(id, start.session.contentId)
        assertEquals(0, start.session.startingPosition)
        assertFalse(start.session.shuffled)
    }

    @Test
    fun `ShuffleClicked starts a shuffled PLAYLIST session`() = runTest {
        val (vm, _, _, director) = seededVm(listOf(1L, 2L))
        vm.state.first { (it.tracks as? LCE.Content)?.data?.size == 2 }

        vm.sendAction(PlaylistDetailAction.ShuffleClicked)

        assertTrue(director.requests.filterIsInstance<SessionRequest.Start>().single().session.shuffled)
    }

    @Test
    fun `TrackClicked starts the playlist from that position`() = runTest {
        val (vm, _, _, director) = seededVm(listOf(1L, 2L, 3L))
        vm.state.first { (it.tracks as? LCE.Content)?.data?.size == 3 }

        vm.sendAction(PlaylistDetailAction.TrackClicked(position = 2))

        assertEquals(2, director.requests.filterIsInstance<SessionRequest.Start>().single().session.startingPosition)
    }

    @Test
    fun `EditClicked and DoneClicked toggle edit mode`() = runTest {
        val vm = vmWithTracks(listOf(1L))
        assertFalse(vm.state.value.isEditing)

        vm.sendAction(PlaylistDetailAction.EditClicked)
        assertTrue(vm.state.value.isEditing)

        vm.sendAction(PlaylistDetailAction.DoneClicked)
        assertFalse(vm.state.value.isEditing)
    }

    @Test
    fun `TrackRemoved persists the playlist without that track`() = runTest {
        val (vm, playlists, id) = seededVm(listOf(1L, 2L, 3L))
        vm.state.first { (it.tracks as? LCE.Content)?.data?.size == 3 }

        vm.sendAction(PlaylistDetailAction.TrackRemoved(2L))

        assertEquals(listOf(1L, 3L), playlists.trackIds(id).first())
    }

    @Test
    fun `TrackRemoved reports the removed track once`() = runTest {
        val telemetry = FakeTelemetry()
        val (vm, playlists, id) = seededVm(listOf(1L, 2L, 3L), telemetry)
        vm.state.first { (it.tracks as? LCE.Content)?.data?.size == 3 }

        vm.sendAction(PlaylistDetailAction.TrackRemoved(2L))

        assertEquals(listOf(1L, 3L), playlists.trackIds(id).first())
        assertEquals(
            listOf<Call>(Call.Action(ChipboxAction.PLAYLIST_TRACK_REMOVED, null)),
            telemetry.calls,
        )
    }

    @Test
    fun `Reorder maps list indices past the edit header and persists the new order`() = runTest {
        val (vm, playlists, id) = seededVm(listOf(1L, 2L, 3L))
        vm.state.first { (it.tracks as? LCE.Content)?.data?.size == 3 }

        // Edit mode renders 3 CTA rows then the tracks, so the first track is list index 3. Move it
        // (list index 3 → 5) to the end.
        vm.sendAction(SageAction.Reorder(fromIndex = 3, toIndex = 5))

        assertEquals(listOf(2L, 3L, 1L), playlists.trackIds(id).first())
    }

    @Test
    fun `DeleteClicked opens the confirmation but does not delete yet`() = runTest {
        val (vm, playlists, id) = seededVm(listOf(1L))
        vm.state.first { (it.tracks as? LCE.Content)?.data?.size == 1 }

        vm.sendAction(PlaylistDetailAction.DeleteClicked)

        assertTrue(vm.state.value.isConfirmingDelete)
        assertTrue(playlists.playlists().first().any { it.id == id }, "playlist should still exist")
    }

    @Test
    fun `confirming the delete removes the playlist`() = runTest {
        val (vm, playlists, id) = seededVm(listOf(1L))
        vm.state.first { (it.tracks as? LCE.Content)?.data?.size == 1 }
        vm.sendAction(PlaylistDetailAction.DeleteClicked)

        vm.sendAction(SageAction.ConfirmationConfirmed(id = 0L))

        assertTrue(playlists.playlists().first().none { it.id == id })
    }

    @Test
    fun `cancelling the delete keeps the playlist and closes the prompt`() = runTest {
        val (vm, playlists, id) = seededVm(listOf(1L))
        vm.state.first { (it.tracks as? LCE.Content)?.data?.size == 1 }
        vm.sendAction(PlaylistDetailAction.DeleteClicked)

        vm.sendAction(SageAction.ConfirmationCancelled(id = 0L))

        assertFalse(vm.state.value.isConfirmingDelete)
        assertTrue(playlists.playlists().first().any { it.id == id })
    }

    @Test
    fun `RenameClicked opens the inline rename field`() = runTest {
        val vm = vmWithTracks(listOf(1L))

        vm.sendAction(PlaylistDetailAction.RenameClicked)

        assertTrue(vm.state.value.isRenaming)
    }

    @Test
    fun `EditTextSubmitted renames the playlist and closes the field`() = runTest {
        val (vm, playlists, id) = seededVm(listOf(1L))
        vm.sendAction(PlaylistDetailAction.RenameClicked)

        vm.sendAction(SageAction.EditTextSubmitted(id = 0L, text = "Renamed"))

        assertFalse(vm.state.value.isRenaming)
        assertEquals("Renamed", playlists.playlist(id).first()?.name)
    }

    @Test
    fun `EditTextCancelled closes the rename field without renaming`() = runTest {
        val (vm, playlists, id) = seededVm(listOf(1L))
        vm.sendAction(PlaylistDetailAction.RenameClicked)

        vm.sendAction(SageAction.EditTextCancelled(id = 0L))

        assertFalse(vm.state.value.isRenaming)
        assertEquals("Mix", playlists.playlist(id).first()?.name)
    }

    @Test
    fun `rename field prefill is blank for a default-named playlist, otherwise the current name`() {
        // The stub StringProvider returns the enum name, so the default base is "PLAYLISTS_DEFAULT_NAME".
        assertEquals("", renameFieldFor("PLAYLISTS_DEFAULT_NAME").initialText)
        assertEquals("", renameFieldFor("PLAYLISTS_DEFAULT_NAME 3").initialText)
        assertEquals("Chill Mix", renameFieldFor("Chill Mix").initialText)
    }

    private fun renameFieldFor(name: String): EditTextListModel {
        val state = PlaylistDetailState(
            playlist = LCE.Content(Playlist(id = 1L, name = name, trackCount = 0, createdAtMs = 0L)),
            isEditing = true,
            isRenaming = true,
        )
        return state.toListItems(FakeStringProvider.ids()).filterIsInstance<EditTextListModel>().single()
    }

    // ---- helpers ----

    private data class Seeded(
        val vm: PlaylistDetailViewModel,
        val playlists: FakePlaylistsRepository,
        val id: Long,
        val director: FakeDirector,
        val telemetry: FakeTelemetry = FakeTelemetry(),
    )

    private fun seededVm(
        trackIds: List<Long>,
        telemetry: FakeTelemetry = FakeTelemetry(),
    ): Seeded {
        val playlists = FakePlaylistsRepository()
        val id = playlists.seed("Mix", trackIds)
        val repository = FakeRepository(trackIds.associateWith { trackOf(it, "Track $it") })
        val director = FakeDirector()
        val vm = PlaylistDetailViewModel(
            id,
            repository,
            playlists,
            director,
            telemetry,
            FakeStringProvider.ids(),
            BluntHatchet(),
        )
        return Seeded(vm, playlists, id, director, telemetry)
    }

    private fun vmWithTracks(trackIds: List<Long>): PlaylistDetailViewModel = seededVm(trackIds).vm

    private fun trackOf(id: Long, title: String): Track = Track(
        id = id,
        path = "/$title",
        source = "",
        title = title,
        trackLengthMs = 60_000L,
        trackNumber = 1,
        fadeLengthMs = 0L,
        game = null,
        artists = null,
        platform = Platform.OTHER,
    )
}
