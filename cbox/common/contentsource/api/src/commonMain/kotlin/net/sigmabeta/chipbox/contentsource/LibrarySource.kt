package net.sigmabeta.chipbox.contentsource

import net.sigmabeta.sage.library.LibraryFolderSource

/**
 * The library's files: SAGE's list of the folders the user added and the walk over them, plus [openBytes] to read what
 * the walk found. A [net.sigmabeta.sage.library.LibraryFileInfo.identifier] is an absolute path on Android and the JVM
 * alike. The scanner stores it as the track's path, and the player opens the track by it later.
 *
 * It keeps the shared scanner apart from the implementation.
 */
interface LibrarySource :
    ContentSource,
    LibraryFolderSource
