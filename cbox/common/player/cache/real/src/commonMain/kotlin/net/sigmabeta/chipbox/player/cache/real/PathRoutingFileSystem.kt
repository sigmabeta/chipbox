package net.sigmabeta.chipbox.player.cache.real

import okio.FileHandle
import okio.FileMetadata
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Sink
import okio.Source

/**
 * A [FileSystem] that serves [root] and everything under it from [inside], and every other path from
 * [outside]. The web app uses it to keep its PCM cache in a [MemoryFileSystem] while staging and
 * everything else stay where they were.
 *
 * [root] is created in both: in [inside] so it can hold files, and in [outside] so listing one of
 * its ancestors still shows it. A move or symlink between the two sides fails with an [IOException].
 */
class PathRoutingFileSystem(
    root: Path,
    private val inside: FileSystem,
    private val outside: FileSystem,
) : FileSystem() {

    private val root: Path = absolute(root)

    init {
        inside.createDirectories(this.root)
        outside.createDirectories(this.root)
    }

    private fun absolute(path: Path): Path = "/".toPath().resolve(path, normalize = true)

    private fun isInside(path: Path): Boolean {
        val mine = absolute(path).segments
        val theirs = root.segments
        return mine.size >= theirs.size && mine.subList(0, theirs.size) == theirs
    }

    private fun route(path: Path): FileSystem = if (isInside(path)) inside else outside

    private fun routeBoth(source: Path, target: Path): FileSystem {
        val fileSystem = route(source)
        if (fileSystem !== route(target)) throw IOException("cannot move $source to $target across file systems")
        return fileSystem
    }

    override fun canonicalize(path: Path): Path = route(path).canonicalize(path)

    override fun metadataOrNull(path: Path): FileMetadata? = route(path).metadataOrNull(path)

    override fun list(dir: Path): List<Path> = route(dir).list(dir)

    override fun listOrNull(dir: Path): List<Path>? = route(dir).listOrNull(dir)

    override fun openReadOnly(file: Path): FileHandle = route(file).openReadOnly(file)

    override fun openReadWrite(file: Path, mustCreate: Boolean, mustExist: Boolean): FileHandle =
        route(file).openReadWrite(file, mustCreate, mustExist)

    override fun source(file: Path): Source = route(file).source(file)

    override fun sink(file: Path, mustCreate: Boolean): Sink = route(file).sink(file, mustCreate)

    override fun appendingSink(file: Path, mustExist: Boolean): Sink = route(file).appendingSink(file, mustExist)

    override fun createDirectory(dir: Path, mustCreate: Boolean) = route(dir).createDirectory(dir, mustCreate)

    override fun atomicMove(source: Path, target: Path) = routeBoth(source, target).atomicMove(source, target)

    override fun delete(path: Path, mustExist: Boolean) = route(path).delete(path, mustExist)

    override fun createSymlink(source: Path, target: Path) = routeBoth(source, target).createSymlink(source, target)

    override fun toString(): String = "PathRoutingFileSystem($root -> $inside, else $outside)"
}
