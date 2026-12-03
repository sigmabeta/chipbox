package net.sigmabeta.chipbox.server.http

import io.ktor.server.routing.Route
import kotlinx.serialization.json.Json
import net.sigmabeta.chipbox.models.ErrorResponse
import net.sigmabeta.sage.server.apiNotFound

/**
 * Catch-all for unmatched `/api` paths, on SAGE's [apiNotFound]: every method, bare `/api`
 * included, gets a 404 with chipbox's standard [ErrorResponse] JSON body.
 *
 * Without it the SPA tailcard of [staticRoutes] answers an unknown API path with `index.html` (HTTP
 * 200, `text/html`), and the browser reports a JSON decode failure instead of "Not found". Real
 * routes (`/api/games`, `/api/files/{id}`, …) still win by route quality; only requests that match
 * nothing reach this handler. The boundary is the `/api` path segment: `/apiary` is an app route.
 */
internal fun Route.apiNotFoundRoutes() {
    apiNotFound(notFoundBody = Json.encodeToString(ErrorResponse.serializer(), ErrorResponse("Not found")))
}
