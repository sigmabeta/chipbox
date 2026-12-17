package net.sigmabeta.chipbox.coverart.real

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import okio.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class KtorCoverArtHttpTest {
    @Test
    fun `downloads the cover bytes`() = runTest {
        val httpClient = HttpClient(
            MockEngine { request ->
                assertEquals(COVER_URL, request.url.toString())
                respond(BYTES, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg"))
            },
        )
        assertContentEquals(BYTES, KtorCoverArtHttp(httpClient).getBytes(COVER_URL))
    }

    @Test
    fun `a failed download throws an IOException naming the status`() = runTest {
        val http = KtorCoverArtHttp(
            HttpClient(
                MockEngine { respond("", HttpStatusCode.NotFound, headersOf(HttpHeaders.ContentType, "image/jpeg")) },
            ),
        )
        val error = assertFailsWith<IOException> { http.getBytes("https://example.test/cover.jpg") }
        assertEquals("Image download failed: 404", error.message)
    }

    private companion object {
        const val COVER_URL = "https://images.igdb.com/igdb/image/upload/t_cover_big_2x/abc.jpg"
        val BYTES = byteArrayOf(1, 2, 3)
    }
}
