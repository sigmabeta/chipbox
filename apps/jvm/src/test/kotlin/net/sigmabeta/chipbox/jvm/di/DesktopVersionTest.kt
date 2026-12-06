package net.sigmabeta.chipbox.jvm.di

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class DesktopVersionTest {
    @Test
    fun `the build puts the version resource on the runtime classpath`() {
        assertNotNull(DesktopVersion::class.java.getResource(DesktopVersion.RESOURCE), DesktopVersion.RESOURCE)
    }

    @Test
    fun `reads the name and code the build wrote`() {
        val version = DesktopVersion.read("versionName=3.0.1-beta02.9\nversionCode=301320927\n".byteInputStream())

        assertEquals(DesktopVersion("3.0.1-beta02.9", 301320927), version)
    }

    @Test
    fun `a missing or unreadable value falls back to the unknown version`() {
        val version = DesktopVersion.read("versionCode=not-a-number\n".byteInputStream())

        assertEquals(DesktopVersion.UNKNOWN, version)
    }
}
