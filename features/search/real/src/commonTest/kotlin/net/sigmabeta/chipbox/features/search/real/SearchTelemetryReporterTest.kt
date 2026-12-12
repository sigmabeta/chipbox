package net.sigmabeta.chipbox.features.search.real

import net.sigmabeta.chipbox.models.Artist
import net.sigmabeta.chipbox.models.Game
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.sage.appcomm.LCE
import net.sigmabeta.sage.search.SearchSubmission
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The `search_performed` rule on its own: one Event per query whose sections reached their final
 * results, counted against the submission rather than against the pipeline's emission history.
 *
 * A `StateFlow` may conflate the null-results value that starts a submission, so the reporter must
 * not need that value to see a new submission — the cases below hand it settled submissions back
 * to back, exactly as a conflated flow would.
 */
class SearchTelemetryReporterTest {

    @Test
    fun `two queries that both arrive already settled are both counted`() {
        val counts = mutableListOf<Int>()
        val reporter = SearchTelemetryReporter(counts::add)

        reporter.onSubmission(settled("chrono", games = 2, songs = 1))
        reporter.onSubmission(settled("schala", games = 0, songs = 3))

        assertEquals(listOf(3, 3), counts, "no null-results emission between them, still two searches")
    }

    @Test
    fun `a re-emission of the same settled submission is not counted again`() {
        val counts = mutableListOf<Int>()
        val reporter = SearchTelemetryReporter(counts::add)

        reporter.onSubmission(settled("chrono", games = 1))
        reporter.onSubmission(settled("chrono", games = 1))

        assertEquals(listOf(1), counts)
    }

    @Test
    fun `nothing is counted while a section is still loading`() {
        val counts = mutableListOf<Int>()
        val reporter = SearchTelemetryReporter(counts::add)

        reporter.onSubmission(
            SearchSubmission(
                query = "chrono",
                results = SearchResults(
                    games = LCE.Loading("search.games"),
                    songs = LCE.Content(listOf(trackOf(1))),
                    artists = LCE.Content(emptyList()),
                ),
            ),
        )
        assertEquals(emptyList(), counts)

        reporter.onSubmission(settled("chrono", games = 1, songs = 2))
        assertEquals(listOf(3), counts)
    }

    @Test
    fun `a query searched again after the pipeline cleared is counted again`() {
        val counts = mutableListOf<Int>()
        val reporter = SearchTelemetryReporter(counts::add)

        reporter.onSubmission(settled("chrono", games = 1))
        // Nothing on screen any more: the pipeline was cleared, or a new submission is starting.
        reporter.onSubmission(null)
        reporter.onSubmission(settled("chrono", games = 1))

        assertEquals(listOf(1, 1), counts)
    }

    private fun settled(query: String, games: Int = 0, songs: Int = 0, artists: Int = 0) =
        SearchSubmission(query, sections(games, songs, artists))

    private fun sections(games: Int = 0, songs: Int = 0, artists: Int = 0) = SearchResults(
        games = LCE.Content(List(games) { gameOf(it.toLong()) }),
        songs = LCE.Content(List(songs) { trackOf(it.toLong()) }),
        artists = LCE.Content(List(artists) { artistOf(it.toLong()) }),
    )

    private fun gameOf(id: Long): Game =
        Game(id = id, title = "Game $id", photoUrl = null, artists = null, tracks = null)

    private fun trackOf(id: Long): Track = Track(
        id = id,
        path = "/library/$id.psf",
        source = "test",
        title = "Track $id",
        trackLengthMs = 60_000L,
        trackNumber = 0,
        fadeLengthMs = 0L,
        game = null,
        artists = null,
        platform = Platform.OTHER,
    )

    private fun artistOf(id: Long): Artist =
        Artist(id = id, name = "Artist $id", photoUrl = null, tracks = null, games = null)
}
