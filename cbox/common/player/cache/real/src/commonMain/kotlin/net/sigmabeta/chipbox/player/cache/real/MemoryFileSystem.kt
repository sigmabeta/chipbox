package net.sigmabeta.chipbox.player.cache.real

import okio.FileHandle
import okio.FileMetadata
import okio.FileNotFoundException
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Sink
import okio.Source
import okio.use

/**
 * An in-memory okio [FileSystem] whose files grow in place, for a PCM cache on a platform with no
 * disk (the web app).
 *
 * okio's `FakeFileSystem` keeps each file as one immutable snapshot and rebuilds it on every write,
 * so an append costs work and garbage in proportion to the file's length; a render-ahead writer
 * appending a long track pays that on every chunk. Here a file is a list of fixed-size blocks: an
 * append writes into the last block and allocates new ones as needed, and nothing already written
 * is copied again.
 *
 * Semantics follow a POSIX disk closely enough for the cache: directories, regular files, reads
 * while a file is being written, moving and deleting open files (an open handle keeps the file's
 * data, as an open descriptor keeps an unlinked inode), [atomicMove] replacing an existing file.
 * Symlinks are not supported. Not thread-safe: meant for a single-threaded runtime (the browser's
 * main thread) or a test that uses it from one thread.
 *
 * @param clock milliseconds since the epoch, for files' modification times (the cache janitor
 *   evicts the least recently modified file first).
 */
class MemoryFileSystem(private val clock: () -> Long) : FileSystem() {

    private sealed interface Node

    private class Directory : Node

    /** A regular file: [size] bytes over [blocks]; every byte at or past [size] reads as zero. */
    private class MemoryFile(val createdAtMillis: Long) : Node {
        val blocks = ArrayList<ByteArray>()
        var size = 0L
        var lastModifiedAtMillis = createdAtMillis

        fun read(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int): Int {
            if (fileOffset >= size) return -1
            val count = minOf(byteCount.toLong(), size - fileOffset).toInt()
            var copied = 0
            while (copied < count) {
                val position = fileOffset + copied
                val block = blocks[(position / BLOCK_BYTES).toInt()]
                val inBlock = (position % BLOCK_BYTES).toInt()
                val n = minOf(count - copied, BLOCK_BYTES - inBlock)
                block.copyInto(array, arrayOffset + copied, inBlock, inBlock + n)
                copied += n
            }
            return count
        }

        fun write(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int) {
            val end = fileOffset + byteCount
            ensureCapacity(end)
            var copied = 0
            while (copied < byteCount) {
                val position = fileOffset + copied
                val block = blocks[(position / BLOCK_BYTES).toInt()]
                val inBlock = (position % BLOCK_BYTES).toInt()
                val n = minOf(byteCount - copied, BLOCK_BYTES - inBlock)
                array.copyInto(block, inBlock, arrayOffset + copied, arrayOffset + copied + n)
                copied += n
            }
            if (end > size) size = end
        }

        fun resize(newSize: Long) {
            if (newSize >= size) {
                ensureCapacity(newSize)
            } else {
                val keptBlocks = ((newSize + BLOCK_BYTES - 1) / BLOCK_BYTES).toInt()
                while (blocks.size > keptBlocks) blocks.removeAt(blocks.lastIndex)
                // Keep the invariant that bytes past the end read as zero if the file grows again.
                val tail = (newSize % BLOCK_BYTES).toInt()
                if (tail != 0) blocks.last().fill(0, tail, BLOCK_BYTES)
            }
            size = newSize
        }

        private fun ensureCapacity(end: Long) {
            while (blocks.size.toLong() * BLOCK_BYTES < end) blocks.add(ByteArray(BLOCK_BYTES))
        }
    }

    private inner class MemoryFileHandle(private val file: MemoryFile, readWrite: Boolean) : FileHandle(readWrite) {
        override fun protectedRead(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int): Int =
            file.read(fileOffset, array, arrayOffset, byteCount)

        override fun protectedWrite(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int) {
            file.write(fileOffset, array, arrayOffset, byteCount)
            file.lastModifiedAtMillis = clock()
        }

        override fun protectedFlush() = Unit

        override fun protectedResize(size: Long) {
            file.resize(size)
            file.lastModifiedAtMillis = clock()
        }

        override fun protectedSize(): Long = file.size

        override fun protectedClose() = Unit
    }

    private val nodes = mutableMapOf<Path, Node>(ROOT to Directory())

    private fun absolute(path: Path): Path = ROOT.resolve(path, normalize = true)

    private fun requireParentDirectory(path: Path) {
        val parent = path.parent ?: return
        when (nodes[parent]) {
            is Directory -> Unit
            is MemoryFile -> throw IOException("$parent is not a directory")
            null -> throw FileNotFoundException("no such directory: $parent")
        }
    }

    private fun regularFile(path: Path): MemoryFile = when (val node = nodes[absolute(path)]) {
        is MemoryFile -> node
        is Directory -> throw IOException("$path is a directory")
        null -> throw FileNotFoundException("no such file: $path")
    }

    override fun canonicalize(path: Path): Path {
        val canonical = absolute(path)
        if (canonical !in nodes) throw FileNotFoundException("no such file: $path")
        return canonical
    }

    override fun metadataOrNull(path: Path): FileMetadata? = when (val node = nodes[absolute(path)]) {
        is Directory -> FileMetadata(isRegularFile = false, isDirectory = true)

        is MemoryFile -> FileMetadata(
            isRegularFile = true,
            isDirectory = false,
            size = node.size,
            createdAtMillis = node.createdAtMillis,
            lastModifiedAtMillis = node.lastModifiedAtMillis,
        )

        null -> null
    }

    override fun list(dir: Path): List<Path> =
        listOrNull(dir) ?: throw FileNotFoundException("no such directory: $dir")

    override fun listOrNull(dir: Path): List<Path>? {
        val directory = absolute(dir)
        if (nodes[directory] !is Directory) return null
        return nodes.keys.filter { it.parent == directory && it != directory }.sorted()
    }

    override fun openReadOnly(file: Path): FileHandle = MemoryFileHandle(regularFile(file), readWrite = false)

    override fun openReadWrite(file: Path, mustCreate: Boolean, mustExist: Boolean): FileHandle {
        require(!(mustCreate && mustExist)) { "Cannot require mustCreate and mustExist at the same time." }
        val path = absolute(file)
        val existing = nodes[path]
        val problem = when {
            existing is Directory -> IOException("$file is a directory")
            existing != null && mustCreate -> IOException("$file already exists")
            existing == null && mustExist -> FileNotFoundException("no such file: $file")
            else -> null
        }
        if (problem != null) throw problem
        val memoryFile = existing as? MemoryFile ?: run {
            requireParentDirectory(path)
            MemoryFile(clock()).also { nodes[path] = it }
        }
        return MemoryFileHandle(memoryFile, readWrite = true)
    }

    override fun source(file: Path): Source = openReadOnly(file).use { it.source() }

    override fun sink(file: Path, mustCreate: Boolean): Sink = openReadWrite(file, mustCreate = mustCreate).use {
        it.resize(0L)
        it.sink()
    }

    override fun appendingSink(file: Path, mustExist: Boolean): Sink =
        openReadWrite(file, mustExist = mustExist).use { it.appendingSink() }

    override fun createDirectory(dir: Path, mustCreate: Boolean) {
        val path = absolute(dir)
        when (nodes[path]) {
            is Directory -> if (mustCreate) throw IOException("$dir already exists") else return
            is MemoryFile -> throw IOException("$dir is a file")
            null -> Unit
        }
        requireParentDirectory(path)
        nodes[path] = Directory()
    }

    override fun atomicMove(source: Path, target: Path) {
        val from = absolute(source)
        val to = absolute(target)
        val moving = nodes[from] ?: throw FileNotFoundException("no such file: $source")
        if (from == to) return
        requireParentDirectory(to)
        val replaced = nodes[to]
        val problem = when {
            replaced is Directory && listOrNull(to)?.isNotEmpty() == true -> "target directory is not empty: $target"
            moving is Directory && replaced is MemoryFile -> "$target is a file"
            moving is MemoryFile && replaced is Directory -> "$target is a directory"
            else -> null
        }
        if (problem != null) throw IOException(problem)
        val moved = nodes.keys.filter { it == from || it.isUnder(from) }
        val entries = moved.associateWith { nodes.getValue(it) }
        moved.forEach { nodes.remove(it) }
        for ((path, node) in entries) {
            val relative = path.relativeTo(from)
            nodes[if (relative.toString() == ".") to else to.resolve(relative, normalize = true)] = node
        }
    }

    override fun delete(path: Path, mustExist: Boolean) {
        val target = absolute(path)
        val node = nodes[target]
        val problem = when {
            target == ROOT -> IOException("cannot delete the root")
            node == null && mustExist -> FileNotFoundException("no such file: $path")
            node is Directory && listOrNull(target)?.isNotEmpty() == true -> IOException("directory not empty: $path")
            else -> null
        }
        if (problem != null) throw problem
        nodes.remove(target)
    }

    override fun createSymlink(source: Path, target: Path): Unit =
        throw IOException("MemoryFileSystem does not support symlinks")

    override fun toString(): String = "MemoryFileSystem"

    private fun Path.isUnder(ancestor: Path): Boolean {
        val mine = segments
        val theirs = ancestor.segments
        return mine.size > theirs.size && mine.subList(0, theirs.size) == theirs
    }

    companion object {
        /** Block size: an append allocates at most one new block per 64 KiB written. */
        const val BLOCK_BYTES = 64 * 1024

        private val ROOT = "/".toPath()
    }
}
