package net.sigmabeta.chipbox.uitest.harness

/**
 * Work a platform's test tree needs done before the shell is hosted, such as granting the device
 * test APK a permission a screen checks. Contributed into a set on [TestAppGraph]; the desktop
 * contributes none.
 */
fun interface UiTestSetUp {
    fun run()
}
