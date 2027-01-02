package net.sigmabeta.chipbox.jvm

import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import net.sigmabeta.sage.ui.desktopwindow.rememberWindowIcon
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The window icon is a classpath resource at a path no compiler checks: a missing or unreadable
 * file leaves the window with the platform's default icon and no error.
 */
@OptIn(ExperimentalTestApi::class)
class DesktopIconTest {

    @Test
    fun `the window icon is on the classpath and decodes`() = runComposeUiTest {
        var icon: Painter? = null
        setContent { icon = rememberWindowIcon("icons/chipbox.png") }
        waitForIdle()

        val painter = assertNotNull(icon, "icons/chipbox.png must be on the classpath")
        assertTrue(painter.intrinsicSize.width > 0f && painter.intrinsicSize.height > 0f)
    }
}
