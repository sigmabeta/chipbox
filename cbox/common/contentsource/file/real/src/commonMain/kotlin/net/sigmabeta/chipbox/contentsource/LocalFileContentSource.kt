package net.sigmabeta.chipbox.contentsource

import net.sigmabeta.sage.library.LibraryFolderSource
import net.sigmabeta.sage.library.LocalLibraryFolderSource
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath

internal const val SOURCE_ID = "file"

/**
 * The [LibrarySource] over a local [FileSystem], for every target that has one: it opens files by absolute path. SAGE's
 * [LocalLibraryFolderSource] keeps the list of folders and walks them.
 */
class LocalFileContentSource private constructor(
    private val fileSystem: FileSystem,
    private val folders: LocalLibraryFolderSource,
) : LibrarySource,
    LibraryFolderSource by folders {

    /** [locationsFile] is where the user's folders are kept across runs; each app picks it. */
    constructor(fileSystem: FileSystem, locationsFile: Path) :
        this(fileSystem, LocalLibraryFolderSource(fileSystem, locationsFile))

    override val sourceId: String = SOURCE_ID

    fun addLocation(dir: Path) = folders.addLocation(dir)

    override suspend fun openBytes(identifier: String): ByteArray? {
        val path = identifier.toPath()
        return if (fileSystem.metadataOrNull(path)?.isRegularFile == true) {
            fileSystem.read(path) { readByteArray() }
        } else {
            null
        }
    }
}
