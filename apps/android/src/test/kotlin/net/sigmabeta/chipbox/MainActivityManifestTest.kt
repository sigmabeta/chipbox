package net.sigmabeta.chipbox

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * Guards the manifest opt-in that lets the single Activity handle configuration changes in place
 * instead of being recreated.
 */
class MainActivityManifestTest {

    private companion object {
        const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }

    @Test
    fun `MainActivity handles configuration changes in place`() {
        val manifest = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").isFile }
            .resolve("apps/android/src/main/AndroidManifest.xml")

        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val document = factory.newDocumentBuilder().parse(manifest)

        val activities = document.getElementsByTagName("activity")
        val activity = (0 until activities.length)
            .map { activities.item(it) as org.w3c.dom.Element }
            .firstOrNull { it.getAttributeNS(ANDROID_NS, "name") == ".MainActivity" }

        assertNotNull(activity, "Manifest should declare .MainActivity")
        assertEquals("allKnown", activity.getAttributeNS(ANDROID_NS, "configChanges"))
    }
}
