package net.sigmabeta.chipbox.coverart.real

import io.ktor.client.HttpClient
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.isSuccess
import okio.IOException

/**
 * Ktor-backed [CoverArtHttp] over the app's [HttpClient] (the same client and engine the shared
 * IGDB client uses). Construct it with a shared client; the caller owns and closes that client.
 */
class KtorCoverArtHttp(private val client: HttpClient) : CoverArtHttp {
    override suspend fun getBytes(url: String): ByteArray {
        val response: HttpResponse = client.get(url) { expectSuccess = false }
        if (!response.status.isSuccess()) {
            throw IOException("Image download failed: ${response.status.value}")
        }
        return response.bodyAsBytes()
    }
}
