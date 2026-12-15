package net.sigmabeta.chipbox.uitest

import android.app.Instrumentation
import android.os.Build
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import java.util.regex.Pattern
import kotlin.test.Test
import net.sigmabeta.chipbox.features.folderpicker.FolderPicker
import net.sigmabeta.chipbox.uitest.harness.grantStorageAccessNow
import net.sigmabeta.chipbox.uitest.harness.isStorageAccessGranted
import net.sigmabeta.chipbox.uitest.harness.withUpFrontStorageGrantSuspended
import org.junit.Assume.assumeFalse

/**
 * Device-only coverage for the folder picker's storage-access prompt, which desktop never shows:
 *
 *  - API 30+: the prompt's "Grant access" button opens the system All Files Access settings screen.
 *    Denying is backing out without granting (the prompt stays); granting is allowing the app op
 *    while that screen is open and backing out (the picker replaces the prompt). The app op is set
 *    through the instrumentation, so the spec does not depend on the Settings toggle's layout; the
 *    tap on that toggle is the one step it does not exercise.
 *  - API < 30: the button launches the legacy `READ_EXTERNAL_STORAGE` runtime dialog, answered by
 *    UiAutomator's allow/deny button match (resource id, with a text fallback across API levels).
 *    No phone below API 30 has run it yet, so this path is compiled but not yet run.
 *
 * Each spec needs storage access revoked when it starts and cannot revoke it itself: the test APK is
 * the app under test, and Android kills it (and the instrumentation with it) when that access is
 * taken away. Run the specs through `scripts/dev/uitest-permission-specs.sh`, which revokes it from
 * the host before a fresh instrumentation per spec. Run any other way after storage access was
 * granted (by an earlier spec, or the other spec here), a spec skips rather than fails. Granting does
 * not kill the process, so the granting spec covers the user's return from Settings in-process. It
 * lives in `androidDeviceTest` only, so desktop's `jvmTest` never sees it.
 */
class FolderPickerPermissionTest {
    @Test
    fun denyingStorageAccessKeepsThePermissionPrompt() = runPermissionSpec { instrumentation, device, packageName ->
        runChipboxUiTest {
            startAtScreen(FolderPicker)
            waitForContent(PROMPT_TITLE)
            assertDisplayed(PROMPT_TITLE)
            assertDisplayed(GRANT_CTA)
            assertTextNotInRow(ADD_FOLDER_CTA)

            click(GRANT_CTA)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // The prompt opened the system All Files Access screen; leaving it un-granted denies.
                waitForForeground(device, packageName, present = false)
                device.pressBack()
                waitForForeground(device, packageName, present = true)
            } else {
                clickRuntimePermissionButton(device, instrumentation, allow = false)
            }

            assertDisplayed(PROMPT_TITLE)
            assertDisplayed(GRANT_CTA)
            assertTextNotInRow(ADD_FOLDER_CTA)
        }
    }

    @Test
    fun grantingStorageAccessShowsTheFolderPicker() = runPermissionSpec { instrumentation, device, packageName ->
        runChipboxUiTest {
            startAtScreen(FolderPicker)
            waitForContent(PROMPT_TITLE)
            assertDisplayed(PROMPT_TITLE)
            assertDisplayed(GRANT_CTA)

            click(GRANT_CTA)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                waitForForeground(device, packageName, present = false)
                grantStorageAccessNow(instrumentation)
                device.pressBack()
                waitForForeground(device, packageName, present = true)
            } else {
                clickRuntimePermissionButton(device, instrumentation, allow = true)
            }

            waitForContent(ADD_FOLDER_CTA)
            assertCtaDisplayed(ADD_FOLDER_CTA)
            assertCtaDisplayed(CANCEL_CTA)
            assertTextNotInRow(PROMPT_TITLE)
        }
    }

    /**
     * Runs a spec with the harness's up-front grant suspended, so the picker shows its prompt. Skips
     * unless storage access starts revoked, which only the host can arrange (see the class KDoc). The
     * spec never revokes or restores the grant: either would kill this process.
     */
    private fun runPermissionSpec(
        block: (Instrumentation, UiDevice, String) -> Unit,
    ) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val packageName = instrumentation.targetContext.packageName
        assumeFalse(
            "$packageName already has storage access; run this spec through " +
                "scripts/dev/uitest-permission-specs.sh, which revokes it before the spec starts",
            isStorageAccessGranted(instrumentation.targetContext),
        )
        withUpFrontStorageGrantSuspended {
            block(instrumentation, UiDevice.getInstance(instrumentation), packageName)
        }
    }

    private fun clickRuntimePermissionButton(device: UiDevice, instrumentation: Instrumentation, allow: Boolean) {
        val byId = By.res(if (allow) ALLOW_ID else DENY_ID)
        val byText = By.text(if (allow) ALLOW_TEXT else DENY_TEXT)
        val button = checkNotNull(waitForPermissionButton(device, byId, byText)) {
            "No runtime-permission ${if (allow) "allow" else "deny"} button appeared for " +
                "${instrumentation.targetContext.packageName}"
        }
        button.click()
        waitUntil("the runtime-permission dialog to close") {
            device.findObject(byId) == null && device.findObject(byText) == null
        }
    }

    /** Waits for a permission-dialog button by resource id (robust across API levels), then by text. */
    private fun waitForPermissionButton(device: UiDevice, byId: BySelector, byText: BySelector): UiObject2? {
        val deadline = SystemClock.uptimeMillis() + TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            val button = device.findObject(byId) ?: device.findObject(byText)
            if (button != null) return button
            SystemClock.sleep(POLL_MS)
        }
        return null
    }

    private fun waitForForeground(device: UiDevice, packageName: String, present: Boolean) {
        val state = if (present) "back in the foreground" else "to leave the foreground"
        waitUntil("$packageName $state") {
            (device.currentPackageName == packageName) == present
        }
    }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + TIMEOUT_MS
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_MS)
        }
        error("Timed out after ${TIMEOUT_MS}ms waiting for $what")
    }

    private companion object {
        const val PROMPT_TITLE = "Storage access needed"
        const val GRANT_CTA = "Grant access"
        const val ADD_FOLDER_CTA = "Add this folder"
        const val CANCEL_CTA = "Cancel and exit"
        const val TIMEOUT_MS = 10_000L
        const val POLL_MS = 100L

        // Permission dialog ids on API 26-28 (packageinstaller) and 29+ (permissioncontroller).
        val ALLOW_ID: Pattern = Pattern.compile(".*:id/permission_allow_button")
        val DENY_ID: Pattern = Pattern.compile(".*:id/permission_deny_button")
        val ALLOW_TEXT: Pattern = Pattern.compile("(?i)^(allow|while using the app)$")
        val DENY_TEXT: Pattern = Pattern.compile("(?i)^(deny|don't allow|not now)$")
    }
}
