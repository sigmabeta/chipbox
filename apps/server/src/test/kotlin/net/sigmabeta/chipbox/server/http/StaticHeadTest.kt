package net.sigmabeta.chipbox.server.http

import io.ktor.client.request.head
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.plugins.autohead.AutoHeadResponse
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals

/** HEAD works on the bundle next to the AutoHeadResponse plugin the production stack installs. */
class StaticHeadTest {

    @Test
    fun `HEAD of a bundle file and of an app route answers like GET without a body`() = testApplication {
        application {
            install(AutoHeadResponse)
            routing { staticRoutes() }
        }

        val asset = client.head("/chipbox.js")
        assertEquals(HttpStatusCode.OK, asset.status)
        assertEquals("", asset.bodyAsText())

        assertEquals(HttpStatusCode.OK, client.head("/library/game/42").status)
        assertEquals(HttpStatusCode.NotFound, client.head("/wasm/chipbox_missing.js").status)
    }
}
