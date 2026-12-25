package net.sigmabeta.chipbox.coverart.real

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.coverart.CoverLookup
import net.sigmabeta.chipbox.coverart.IgdbGameInfo
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.sage.igdb.IgdbClient
import net.sigmabeta.sage.igdb.IgdbCredentials
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoverArtIgdbTest {
    private val queries = mutableListOf<String>()

    private fun igdb(games: (body: String) -> String): CoverArtIgdb {
        val httpClient = HttpClient(
            MockEngine { request ->
                if (request.url.toString() == TOKEN_URL) {
                    respond("""{"access_token":"token","expires_in":3600}""", HttpStatusCode.OK, JSON)
                } else {
                    val body = request.body.toByteArray().decodeToString()
                    queries += body
                    respond(games(body), HttpStatusCode.OK, JSON)
                }
            },
        )
        return CoverArtIgdb(
            IgdbClient(IgdbCredentials("my-id", "my-secret"), httpClient, sleep = {}),
        )
    }

    @Test
    fun `a matching game with cover art maps to Found`() = runTest {
        val igdb = igdb {
            """[{"id":1802,"name":"Chrono Trigger","slug":"chrono-trigger","first_release_date":1,
                "cover":{"image_id":"co3plw"},"platforms":[{"id":19,"abbreviation":"SNES"}]}]"""
        }
        assertEquals(
            CoverLookup.Found("co3plw", "1802", "Chrono Trigger", "chrono-trigger"),
            igdb.lookupCover("Chrono Trigger", setOf(Platform.SNES)),
        )
    }

    @Test
    fun `a matching game without cover art maps to NoCover`() = runTest {
        val igdb = igdb {
            """[{"id":42,"name":"Obscure Game","slug":"obscure-game","first_release_date":1}]"""
        }
        assertEquals(
            CoverLookup.NoCover("42", "Obscure Game", "obscure-game"),
            igdb.lookupCover("Obscure Game", emptySet()),
        )
    }

    @Test
    fun `a loosely matching title is no match`() = runTest {
        // SAGE's ranking drops names that aren't close matches; the old platform-first ranking
        // would have picked the first result regardless of title.
        val igdb = igdb {
            """[
                {"id":1,"name":"PokéPark Wii: Pikachu's Adventure","slug":"pokepark"},
                {"id":2,"name":"10 x 10","slug":"10-x-10"}
            ]"""
        }
        assertEquals(CoverLookup.NoMatch, igdb.lookupCover("Wii", emptySet()))
    }

    @Test
    fun `chipbox platforms map to IGDB platform ids and narrow the match`() = runTest {
        val igdb = igdb { body ->
            if ("platforms = (33)" in body) {
                """[{"id":2,"name":"Tetris","slug":"tetris-gameboy","first_release_date":1,
                    "platforms":[{"id":33,"abbreviation":"GB"}],"cover":{"image_id":"gb"}}]"""
            } else {
                """[{"id":1,"name":"Tetris","slug":"tetris-other","first_release_date":1,
                    "platforms":[{"id":82,"abbreviation":"XB"}],"cover":{"image_id":"xb"}}]"""
            }
        }
        val match = igdb.lookupCover("Tetris", setOf(Platform.GAMEBOY))
        assertEquals(CoverLookup.Found("gb", "2", "Tetris", "tetris-gameboy"), match)
        assertTrue(queries.last().contains("platforms = (33)"))
    }

    @Test
    fun `fetchGame maps by id or slug and keeps a missing cover null`() = runTest {
        val igdb = igdb { body ->
            if ("where id = 1802;" in body) {
                """[{"id":1802,"name":"Chrono Trigger","slug":"chrono-trigger","cover":{"image_id":"co3plw"}}]"""
            } else {
                """[{"id":42,"name":"Obscure Game","slug":"obscure-game"}]"""
            }
        }
        assertEquals(
            IgdbGameInfo("1802", "Chrono Trigger", "chrono-trigger", "co3plw"),
            igdb.fetchGame("1802"),
        )
        assertEquals(
            IgdbGameInfo("42", "Obscure Game", "obscure-game", null),
            igdb.fetchGame("obscure-game"),
        )
        assertTrue(queries.last().contains("where slug = \"obscure-game\";"))
        assertNull(igdb({ "[]" }).fetchGame("missing"))
    }

    @Test
    fun `coverUrl uses the IGDB cover big 2x size`() {
        assertEquals(
            "https://images.igdb.com/igdb/image/upload/t_cover_big_2x/co3plw.jpg",
            igdb({ "[]" }).coverUrl("co3plw"),
        )
    }

    @Test
    fun `every chipbox platform except OTHER has an IGDB id`() {
        val expected = mapOf(
            Platform.ARCADE to 52,
            Platform.DREAMCAST to 23,
            Platform.GAMEBOY to 33,
            Platform.GAMEBOY_ADVANCE to 24,
            Platform.GENESIS to 29,
            Platform.NES to 18,
            Platform.N64 to 4,
            Platform.NDS to 20,
            Platform.PC to 6,
            Platform.PS2 to 8,
            Platform.PSX to 7,
            Platform.SATURN to 32,
            Platform.SNES to 19,
        )
        assertEquals(expected, IGDB_PLATFORM_IDS)
        Platform.entries.filter { it != Platform.OTHER }.forEach {
            assertTrue(IGDB_PLATFORM_IDS.containsKey(it), "missing IGDB id for $it")
        }
    }

    private companion object {
        const val TOKEN_URL = "https://id.twitch.tv/oauth2/token"
        val JSON = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
    }
}
