package net.sigmabeta.chipbox.js.di

import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import io.ktor.client.HttpClient
import io.ktor.client.engine.js.Js
import net.sigmabeta.chipbox.telemetry.ChipboxTelemetryPlatform
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.telemetry.browserTelemetryDevice
import net.sigmabeta.sage.telemetry.browserTelemetryEndpoint
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem

/**
 * The browser's own parts of Telemetry; `:cbox:common:telemetry` has the rest. Its queue is in memory, so Events not sent
 * when the tab closes are lost.
 */
@BindingContainer
@ContributesTo(AppScope::class)
object WebTelemetryBindings {
    @Provides
    @SingleIn(AppScope::class)
    fun provideTelemetryPlatform(): ChipboxTelemetryPlatform = ChipboxTelemetryPlatform(
        endpoint = browserTelemetryEndpoint(),
        device = browserTelemetryDevice(),
        // Its own client, not the API's: nothing about the Session goes to the collector.
        httpClient = { HttpClient(Js) },
        fileSystem = FakeFileSystem(),
        queuePath = "/telemetry/queue.jsonl".toPath(),
    )
}
