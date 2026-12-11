package net.sigmabeta.chipbox.server.http

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import net.sigmabeta.sage.server.AssetRule
import net.sigmabeta.sage.server.AssetRules
import net.sigmabeta.sage.server.ClasspathSource
import net.sigmabeta.sage.server.MissingBundleResponse
import net.sigmabeta.sage.server.SpaBundle
import net.sigmabeta.sage.server.spaBundle

/**
 * Serves the apps/js webpack bundle off the runtime classpath with SAGE's single-page serving. The
 * Gradle bundle copy (`sage.server.web`, see apps/server/build.gradle.kts) drops the bundle into
 * `build/generated/static/static/`, a resource root, so it resolves at the classpath prefix
 * `static/` and `static/<name>` is served at `/<name>`.
 *
 * **Fallback policy**: the SPA needs `index.html` for client-side routes, but a *missing asset*
 * must be a real 404. Serving HTML for an absent `/wasm/…js` makes the browser parse markup as
 * JavaScript (console SyntaxError), the Emscripten factory global never appears, and playback
 * stalls without an actionable error. The injected `<script>`'s `error` listener only fires on a
 * non-2xx response, so 404 is what lets the WASM loader report "the bundle may lack WASM". The same
 * rule applies to any asset-shaped path: anything under `/wasm/` or whose last segment has a dot is
 * a file, not an app route. A server run without the bundle (plain `:apps:server:run` with the dev
 * server on :8081) answers app routes with a plain-text 404.
 *
 * `/api/…` is deliberately not handled here — its JSON 404 catch-all is [apiNotFoundRoutes], which
 * MUST be installed in the same routing block so unknown endpoints never reach the shell.
 */
internal fun Route.staticRoutes() {
    spaBundle(
        SpaBundle(
            source = ClasspathSource(application.environment.classLoader, prefix = "static"),
            assets = chipboxAssets,
            missingBundle = MissingBundleResponse(
                status = HttpStatusCode.NotFound,
                contentType = ContentType.Text.Plain,
                body = "Web bundle not installed",
            ),
        ),
    )
}

/** Anything under `wasm/`, or whose file name has a dot: chipbox's app routes have neither. */
private val chipboxAssets = AssetRules.any(
    AssetRules.directories("wasm"),
    AssetRule { path -> '.' in path.substringAfterLast('/') },
)
