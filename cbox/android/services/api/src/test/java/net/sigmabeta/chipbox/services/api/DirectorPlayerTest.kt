package net.sigmabeta.chipbox.services.api

import androidx.media3.common.Player
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.fake.FakeDirector
import net.sigmabeta.sage.logging.BluntHatchet
import net.sigmabeta.sage.testing.FakeStringProvider
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/**
 * A playback state is reported before the track metadata arrives on "Play All". Media3 rejects a
 * non-idle state with an empty playlist, so the player must stay idle until a track exists.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class DirectorPlayerTest {

    private val mainDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `non-idle playback before a track reports idle`() = runTest(mainDispatcher) {
        val director = FakeDirector()
        val player = DirectorPlayer(
            director = director,
            context = RuntimeEnvironment.getApplication(),
            hatchet = BluntHatchet(),
            stringProvider = FakeStringProvider.ids(),
        )

        try {
            director.emitPlayback(PlayerState.BUFFERING)

            assertEquals(Player.STATE_IDLE, player.playbackState)
            assertEquals(0, player.mediaItemCount)
        } finally {
            player.release()
        }
    }

    @Test
    fun `non-idle playback after a track is reported`() = runTest(mainDispatcher) {
        val director = FakeDirector()
        val player = DirectorPlayer(
            director = director,
            context = RuntimeEnvironment.getApplication(),
            hatchet = BluntHatchet(),
            stringProvider = FakeStringProvider.ids(),
        )

        try {
            director.emitMetadata(track())
            director.emitPlayback(PlayerState.BUFFERING)

            assertEquals(Player.STATE_BUFFERING, player.playbackState)
            assertEquals(2, player.mediaItemCount)
        } finally {
            player.release()
        }
    }

    @Test
    fun `a seek the director answers with the same position as before is taken back`() = runTest(mainDispatcher) {
        val director = FakeDirector()
        val player = DirectorPlayer(
            director = director,
            context = RuntimeEnvironment.getApplication(),
            hatchet = BluntHatchet(),
            stringProvider = FakeStringProvider.ids(),
        )

        try {
            director.emitMetadata(track())
            director.emitPlayback(PlayerState.STOPPED)
            player.seekTo(30_000L)
            assertEquals(30_000L, player.currentPosition)

            // As the real one does: nothing is open to seek in, and play starts at the beginning.
            director.emitPlayback(PlayerState.STOPPED)

            assertEquals(0L, player.currentPosition)
        } finally {
            player.release()
        }
    }

    private fun track() = Track(
        id = 1L,
        path = "/library/track.psf",
        source = "test",
        title = "Track",
        trackLengthMs = 60_000L,
        trackNumber = 1,
        fadeLengthMs = 0L,
        game = null,
        artists = null,
        platform = Platform.OTHER,
    )
}
