package net.sigmabeta.chipbox

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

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

    @Test
    fun `MainActivity is singleTop`() {
        assertEquals("singleTop", mainActivity().getAttributeNS(ANDROID_NS, "launchMode"))
    }

    @Test
    fun `the app launches in SAGE's shared launch theme`() {
        val document = manifest()
        val application = document.getElementsByTagName("application").item(0) as org.w3c.dom.Element
        assertEquals(
            "@style/Theme.Sage.Starting",
            application.getAttributeNS(ANDROID_NS, "theme"),
        )
    }

    @Test
    fun `MainActivity declares a BROWSABLE chipbox VIEW filter`() {
        val filters = mainActivity().childElements("intent-filter")
        val viewFilter = filters.single { filter ->
            filter.childElements("action")
                .any { it.getAttributeNS(ANDROID_NS, "name") == "android.intent.action.VIEW" }
        }
        val categories = viewFilter.childElements("category")
            .map { it.getAttributeNS(ANDROID_NS, "name") }
            .toSet()
        assertTrue("android.intent.category.DEFAULT" in categories)
        assertTrue("android.intent.category.BROWSABLE" in categories)
        assertEquals(
            listOf("chipbox"),
            viewFilter.childElements("data").map { it.getAttributeNS(ANDROID_NS, "scheme") },
        )
    }

    private fun mainActivity(): org.w3c.dom.Element {
        val activities = manifest().getElementsByTagName("activity")
        return (0 until activities.length)
            .map { activities.item(it) as org.w3c.dom.Element }
            .firstOrNull { it.getAttributeNS(ANDROID_NS, "name") == ".MainActivity" }
            ?: error("Manifest should declare .MainActivity")
    }

    private fun manifest(): org.w3c.dom.Document {
        val manifest = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").isFile }
            .resolve("apps/android/src/main/AndroidManifest.xml")

        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        return factory.newDocumentBuilder().parse(manifest)
    }

    private fun org.w3c.dom.Element.childElements(tag: String): List<org.w3c.dom.Element> {
        val nodes = getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as org.w3c.dom.Element }
    }
}
