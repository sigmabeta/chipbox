package net.sigmabeta.chipbox.contentsource.fake

import net.sigmabeta.chipbox.contentsource.LibrarySource
import net.sigmabeta.sage.library.LibraryFolderSource
import net.sigmabeta.sage.library.LibraryLocationInfo
import net.sigmabeta.sage.testing.FakeLibraryFolderSource

/**
 * SAGE's [FakeLibraryFolderSource] as a [LibrarySource]. It has no files: `openBytes` returns null and a walk finds
 * nothing.
 */
class FakeLibrarySource private constructor(
    private val folders: FakeLibraryFolderSource,
) : LibrarySource,
    LibraryFolderSource by folders {

    constructor(initial: List<LibraryLocationInfo> = emptyList()) : this(FakeLibraryFolderSource(initial))

    override val sourceId: String = "fake"

    val addedLocations: List<String> get() = folders.addedLocations
    val removedLocations: List<String> get() = folders.removedLocations

    fun setLocations(locations: List<LibraryLocationInfo>) = folders.setLocations(locations)

    override suspend fun openBytes(identifier: String): ByteArray? = null
}
