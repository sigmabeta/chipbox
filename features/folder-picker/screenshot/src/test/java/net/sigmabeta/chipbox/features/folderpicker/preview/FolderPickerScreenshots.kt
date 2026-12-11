package net.sigmabeta.chipbox.features.folderpicker.preview

import net.sigmabeta.sage.testing.screenshot.ScreenshotTest
import org.junit.Test

class FolderPickerScreenshots : ScreenshotTest() {
    @Test
    fun folderPickerScreen() = snapshot {
        FolderPicker(syntheticWidthClass = widthClass)
    }

    @Test
    fun folderPickerScreenEmpty() = snapshot {
        FolderPickerEmpty(syntheticWidthClass = widthClass)
    }

    @Test
    fun folderPickerScreenUnreadable() = snapshot {
        FolderPickerUnreadable(syntheticWidthClass = widthClass)
    }

    @Test
    fun folderPickerScreenVolumes() = snapshot {
        FolderPickerVolumes(syntheticWidthClass = widthClass)
    }
}
