package net.sigmabeta.chipbox.coverart.real

/**
 * The cover-art subsystem's image-download boundary: a single GET of a cover image URL. Kept as an
 * interface so the fetch loop stays in commonMain; the Ktor-backed implementation is supplied with
 * the app's own `HttpClient` (so the app picks the engine), and the IGDB search itself runs through
 * SAGE's shared client.
 *
 * [getBytes] throws [okio.IOException] on a non-success response or transport failure.
 */
interface CoverArtHttp {
    /** GET [url]; returns the raw response bytes (used to download a cover image). */
    suspend fun getBytes(url: String): ByteArray
}
