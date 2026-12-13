package net.sigmabeta.chipbox.telemetry.real

import net.sigmabeta.sage.analytics.http.TelemetryValue
import kotlin.test.Test
import kotlin.test.assertEquals

class TelemetryResourceAttributesTest {
    @Test
    fun `the resource carries exactly the session, platform, OS, model, ABI and schema version`() {
        val attributes = telemetryResourceAttributes(
            session = TelemetrySession(id = "5f0c9b1e-2d7a-4c3b-9e8f-1a2b3c4d5e6f"),
            device = TelemetryDevice(
                platform = TelemetryPlatform.ANDROID,
                osVersion = "15",
                modelIdentifier = "Pixel 7",
                abi = "arm64-v8a",
            ),
        )

        assertEquals(
            mapOf(
                "session.id" to TelemetryValue.Text("5f0c9b1e-2d7a-4c3b-9e8f-1a2b3c4d5e6f"),
                "app.platform" to TelemetryValue.Text("android"),
                "os.version" to TelemetryValue.Text("15"),
                "device.model.identifier" to TelemetryValue.Text("Pixel 7"),
                "device.abi" to TelemetryValue.Text("arm64-v8a"),
                "telemetry.schema_version" to TelemetryValue.Integer(1),
            ),
            attributes,
        )
    }

    @Test
    fun `each platform has its wire name`() {
        assertEquals(
            listOf("android", "desktop", "web"),
            listOf(TelemetryPlatform.ANDROID, TelemetryPlatform.DESKTOP, TelemetryPlatform.WEB).map {
                val device = TelemetryDevice(it, osVersion = "x", modelIdentifier = "x", abi = "x")
                val attributes = telemetryResourceAttributes(TelemetrySession(), device)
                (attributes.getValue("app.platform") as TelemetryValue.Text).value
            },
        )
    }

    @Test
    fun `a device fact the platform cannot tell is sent as unknown`() {
        val attributes = telemetryResourceAttributes(
            TelemetrySession(),
            TelemetryDevice(TelemetryPlatform.WEB, osVersion = "", modelIdentifier = " ", abi = ""),
        )

        assertEquals(TelemetryValue.Text("unknown"), attributes["os.version"])
        assertEquals(TelemetryValue.Text("unknown"), attributes["device.model.identifier"])
        assertEquals(TelemetryValue.Text("unknown"), attributes["device.abi"])
    }
}
