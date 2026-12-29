package net.sigmabeta.chipbox.player.cache.real

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import net.sigmabeta.chipbox.player.cache.PcmCacheFormat
import net.sigmabeta.chipbox.player.cache.PcmCacheKey
import okio.Buffer
import okio.FileHandle
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.use

/**
 * Read/write handle to a single `.pcm` cache file, backed by an injected [FileSystem] so the
 * format logic is platform-neutral.
 *
 * Writers append samples to the body, then call [Writer.complete] to flip the header's
 * completion flag and fsync. Readers verify the header is well-formed and complete before any
 * read; otherwise [openForRead] returns null and the caller should treat the entry as a miss.
 *
 * Writers use a `.pcm.tmp` filename and atomically rename to `.pcm` on completion so that any
 * crash or kill mid-write leaves the cache directory cleanly diagnosable: a stray `.pcm.tmp`
 * means an interrupted write and is sweepable; a `.pcm` is by construction complete. An
 * overlapping writer of the same key gets a numbered `.pcm.tmp` name so the two never share a file.
 */
@OptIn(ExperimentalAtomicApi::class)
internal object PcmCacheFile {
    // Full paths of temp files owned by live writers in this process. The first writer keeps
    // key.tempFilename(); an overlapping one gets `.N.pcm.tmp` (still swept by the janitor).
    private val activeTempPaths = AtomicReference<Set<String>>(emptySet())

    fun openForWrite(
        fileSystem: FileSystem,
        cacheDir: Path,
        key: PcmCacheKey,
        sampleRate: Int,
        trackId: Long,
        trackLengthMs: Long,
    ): Writer {
        fileSystem.createDirectories(cacheDir)
        val tempPath = reserveTempPath(cacheDir, key)
        val finalPath = cacheDir / key.filename()

        // Discard any prior interrupted write — we're starting fresh at a path no live writer owns.
        val handle = try {
            fileSystem.delete(tempPath, mustExist = false)
            fileSystem.openReadWrite(tempPath)
        } catch (t: Throwable) {
            releaseTempPath(tempPath)
            throw t
        }
        try {
            writeHeader(
                handle = handle,
                sampleRate = sampleRate,
                frameCount = 0L,
                completion = PcmCacheFormat.COMPLETION_IN_PROGRESS,
                sourceHash = key.sourceHash,
                trackId = trackId,
                trackNumber = key.trackNumber,
                renderVersion = key.renderVersion,
                trackLengthMs = trackLengthMs,
                integratedLufs = Double.NaN,
                truePeakDbtp = Double.NEGATIVE_INFINITY,
            )
        } catch (t: Throwable) {
            handle.close()
            try {
                fileSystem.delete(tempPath, mustExist = false)
            } finally {
                releaseTempPath(tempPath)
            }
            throw t
        }

        return Writer(fileSystem, handle, tempPath, finalPath, key, sampleRate)
    }

    private fun reserveTempPath(cacheDir: Path, key: PcmCacheKey): Path {
        var index = 0
        while (true) {
            val name = if (index == 0) {
                key.tempFilename()
            } else {
                "${key.filename().removeSuffix(".pcm")}.$index.pcm.tmp"
            }
            val path = cacheDir / name
            if (activeTempPaths.addKey(path.toString())) return path
            index++
        }
    }

    private fun AtomicReference<Set<String>>.addKey(key: String): Boolean {
        while (true) {
            val current = load()
            if (key in current) return false
            if (compareAndSet(current, current + key)) return true
        }
    }

    private fun releaseTempPath(path: Path) {
        val key = path.toString()
        while (true) {
            val current = activeTempPaths.load()
            if (key !in current) return
            if (activeTempPaths.compareAndSet(current, current - key)) return
        }
    }

    /**
     * The complete entry for [key], or null. With [trackLengthMs] the entry must also have been
     * rendered for that length: the key doesn't hold it, and two copies of one song can differ.
     */
    fun openForRead(
        fileSystem: FileSystem,
        cacheDir: Path,
        key: PcmCacheKey,
        trackLengthMs: Long,
    ): Reader? {
        val reader = openForRead(fileSystem, cacheDir, key)
        if (reader?.header?.trackLengthMs == trackLengthMs) return reader
        reader?.close()
        return null
    }

    fun openForRead(fileSystem: FileSystem, cacheDir: Path, key: PcmCacheKey): Reader? {
        val finalPath = cacheDir / key.filename()
        if (fileSystem.metadataOrNull(finalPath)?.isRegularFile != true) return null

        return try {
            val handle = fileSystem.openReadOnly(finalPath)
            val header = readHeader(handle)
            if (header == null || header.completion != PcmCacheFormat.COMPLETION_COMPLETE) {
                handle.close()
                null
            } else if (header.sampleRate <= 0 ||
                header.renderVersion != key.renderVersion ||
                header.sourceHash != key.sourceHash ||
                header.trackNumber != key.trackNumber
            ) {
                // Stale file — key collision is theoretically possible if the filename
                // scheme ever changes; refuse rather than serve wrong audio.
                handle.close()
                null
            } else {
                Reader(handle, finalPath, header)
            }
        } catch (e: IOException) {
            null
        }
    }

    fun readHeader(fileSystem: FileSystem, path: Path): Header? = try {
        val handle = fileSystem.openReadOnly(path)
        try {
            readHeader(handle)
        } finally {
            handle.close()
        }
    } catch (e: IOException) {
        null
    }

    private fun readHeader(handle: FileHandle): Header? {
        if (handle.size() < PcmCacheFormat.HEADER_SIZE_BYTES) return null

        val headerBytes = ByteArray(PcmCacheFormat.HEADER_SIZE_BYTES)
        var read = 0
        while (read < headerBytes.size) {
            val n = handle.read(read.toLong(), headerBytes, read, headerBytes.size - read)
            if (n < 0) return null
            read += n
        }
        val buf = Buffer().apply { write(headerBytes) }

        val magic = buf.readIntLe()
        if (magic != PcmCacheFormat.MAGIC) return null
        val version = buf.readIntLe()
        if (version != PcmCacheFormat.VERSION) return null
        val sampleRate = buf.readIntLe()
        val channels = buf.readShortLe()
        val bitsPerSample = buf.readShortLe()
        if (channels != PcmCacheFormat.CHANNELS || bitsPerSample != PcmCacheFormat.BITS_PER_SAMPLE) {
            return null
        }
        val frameCount = buf.readLongLe()
        val completion = buf.readIntLe()
        val sourceHashBytes = buf.readByteArray(PcmCacheFormat.SOURCE_HASH_FIELD_BYTES.toLong())
        val trackId = buf.readLongLe()
        val trackNumber = buf.readIntLe()
        val trackLengthMs = buf.readLongLe()
        // Loudness fields live in the reserved region. A file written before they existed
        // reads back values outside the valid LUFS range (always <= 0), so [normalizationGain]
        // rejects them and leaves audio un-normalized.
        val integratedLufs = Double.fromBits(buf.readLongLe())
        val truePeakDbtp = Double.fromBits(buf.readLongLe())
        val renderVersion = buf.readIntLe()
        // Remaining bytes are reserved; ignore.

        return Header(
            sampleRate = sampleRate,
            frameCount = frameCount,
            completion = completion,
            sourceHash = sourceHashBytes.decodeToString().trimEnd(' '),
            trackId = trackId,
            trackNumber = trackNumber,
            trackLengthMs = trackLengthMs,
            integratedLufs = integratedLufs,
            truePeakDbtp = truePeakDbtp,
            renderVersion = renderVersion,
        )
    }

    @Suppress("LongParameterList")
    private fun writeHeader(
        handle: FileHandle,
        sampleRate: Int,
        frameCount: Long,
        completion: Int,
        sourceHash: String,
        trackId: Long,
        trackNumber: Int,
        trackLengthMs: Long,
        integratedLufs: Double,
        truePeakDbtp: Double,
        renderVersion: Int,
    ) {
        val buf = Buffer()
        buf.writeIntLe(PcmCacheFormat.MAGIC)
        buf.writeIntLe(PcmCacheFormat.VERSION)
        buf.writeIntLe(sampleRate)
        buf.writeShortLe(PcmCacheFormat.CHANNELS.toInt())
        buf.writeShortLe(PcmCacheFormat.BITS_PER_SAMPLE.toInt())
        buf.writeLongLe(frameCount)
        buf.writeIntLe(completion)
        val hashBytes = sourceHash.encodeToByteArray()
        val padded = ByteArray(PcmCacheFormat.SOURCE_HASH_FIELD_BYTES)
        hashBytes.copyInto(padded, 0, 0, minOf(hashBytes.size, padded.size))
        buf.write(padded)
        buf.writeLongLe(trackId)
        buf.writeIntLe(trackNumber)
        buf.writeLongLe(trackLengthMs)
        buf.writeLongLe(integratedLufs.toRawBits())
        buf.writeLongLe(truePeakDbtp.toRawBits())
        buf.writeIntLe(renderVersion)
        // Pad reserved bytes to fill the fixed header.
        repeat((PcmCacheFormat.HEADER_SIZE_BYTES - buf.size).toInt()) { buf.writeByte(0) }

        val headerBytes = buf.readByteArray()
        handle.write(0L, headerBytes, 0, headerBytes.size)
    }

    data class Header(
        val sampleRate: Int,
        val frameCount: Long,
        val completion: Int,
        val sourceHash: String,
        val trackId: Long,
        val trackNumber: Int,
        val trackLengthMs: Long,
        val integratedLufs: Double,
        val truePeakDbtp: Double,
        val renderVersion: Int,
    )

    /**
     * Append-only writer for a `.pcm.tmp` file. Tracks frames written. [complete] rewrites the
     * header with the final frame count and the complete flag and closes the write handle, but does
     * NOT rename — the rename is deferred to [promote] because a render-ahead reader keeps a handle
     * open on the temp file until playback ends, and Windows refuses to rename a file with any open
     * handle (POSIX tolerates it).
     */
    internal class Writer(
        private val fileSystem: FileSystem,
        private val handle: FileHandle,
        val tempPath: Path,
        val finalPath: Path,
        private val key: PcmCacheKey,
        private val sampleRate: Int,
    ) {
        @Volatile
        private var framesWrittenInternal: Long = 0L

        @Volatile
        private var closed = false

        @Volatile
        private var completed = false

        @Volatile
        private var promoted = false

        @Volatile
        private var tempDeleted = false

        /** What [complete] put in the header. */
        private var sealedFrames = 0L
        private var sealedLengthMs = 0L

        val framesWritten: Long get() = framesWrittenInternal

        fun appendFrames(buffer: ShortArray, framesToWrite: Int) {
            if (closed || framesToWrite <= 0) return
            val byteCount = framesToWrite * PcmCacheFormat.BYTES_PER_FRAME
            // On JS a view of [buffer]: written below, before the caller reuses it.
            val bytes = littleEndianBytesOf(buffer, framesToWrite * 2)
            val offset = PcmCacheFormat.HEADER_SIZE_BYTES.toLong() +
                framesWrittenInternal * PcmCacheFormat.BYTES_PER_FRAME
            handle.write(offset, bytes, 0, byteCount)
            framesWrittenInternal += framesToWrite.toLong()
        }

        /**
         * Seals the header. [frameCount] is the track's end when more was written than belongs to it;
         * the frames past it stay readable through an open handle until [promote] cuts them off.
         */
        fun complete(
            trackId: Long,
            trackLengthMs: Long,
            integratedLufs: Double,
            truePeakDbtp: Double,
            frameCount: Long = framesWritten,
        ) {
            if (closed) return
            try {
                writeHeader(
                    handle = handle,
                    sampleRate = sampleRate,
                    frameCount = frameCount,
                    completion = PcmCacheFormat.COMPLETION_COMPLETE,
                    sourceHash = key.sourceHash,
                    trackId = trackId,
                    trackNumber = key.trackNumber,
                    renderVersion = key.renderVersion,
                    trackLengthMs = trackLengthMs,
                    integratedLufs = integratedLufs,
                    truePeakDbtp = truePeakDbtp,
                )
                handle.flush()
            } finally {
                closed = true
                handle.close()
            }
            sealedFrames = frameCount
            sealedLengthMs = trackLengthMs
            completed = true
        }

        /**
         * Rename the sealed temp file to its final `.pcm` name. The rename is split out of [complete]
         * and deferred to here because the render-ahead reader ([CachingPcmSource]) keeps a handle
         * open on the temp file until playback of this track ends, and Windows fails a rename while
         * any handle is open. Call only once every other handle on the temp file is closed (POSIX
         * would tolerate an earlier rename; doing it in one place keeps both platforms identical).
         * No-op unless [complete] succeeded; idempotent.
         *
         * An existing final file of the same track length is kept. One of another length is replaced:
         * a loop search changed the length, or it was rendered for another copy of the song.
         *
         * Throws when the file can't be renamed (Windows, while another reader has the final file open);
         * the temp file is deleted then, since nothing would ever promote it again.
         */
        fun promote() {
            if (!completed || promoted) return
            promoted = true
            try {
                moveToFinal()
            } catch (@Suppress("TooGenericExceptionCaught") t: Throwable) {
                deleteTemp()
                throw t
            }
        }

        private fun moveToFinal() {
            if (fileSystem.exists(finalPath) && readHeader(fileSystem, finalPath)?.trackLengthMs == sealedLengthMs) {
                fileSystem.delete(tempPath, mustExist = false)
                releaseTempPath(tempPath)
                return
            }
            if (sealedFrames < framesWrittenInternal) truncateToSealed()
            fileSystem.atomicMove(tempPath, finalPath)
            releaseTempPath(tempPath)
        }

        private fun truncateToSealed() = fileSystem.openReadWrite(tempPath, mustExist = true).use {
            it.resize(PcmCacheFormat.HEADER_SIZE_BYTES + sealedFrames * PcmCacheFormat.BYTES_PER_FRAME)
            it.flush()
        }

        /**
         * Drops an unsealed file. Windows can't delete it while a reader has it open, so call this again
         * once the reader is closed. After a delete that worked it does nothing: the path may belong to
         * the next writer by then.
         */
        fun abort() {
            if (completed || tempDeleted) return
            if (!closed) {
                closed = true
                try {
                    handle.close()
                } catch (_: IOException) {
                }
            }
            deleteTemp()
        }

        private fun deleteTemp() {
            try {
                fileSystem.delete(tempPath, mustExist = false)
                tempDeleted = true
                releaseTempPath(tempPath)
            } catch (_: IOException) {
            }
        }
    }

    /**
     * Random-access reader over a complete `.pcm` file. Holds a single [FileHandle]; safe for
     * sequential or random reads from a single coroutine.
     */
    internal class Reader(
        private val handle: FileHandle,
        val path: Path,
        val header: Header,
    ) {
        @Volatile
        private var closed = false

        val sampleRate: Int get() = header.sampleRate
        val totalFrames: Long get() = header.frameCount

        fun readFrames(buffer: ShortArray, atFramePosition: Long): Int {
            if (closed) return 0
            if (atFramePosition >= header.frameCount) return 0
            val maxFrames = (header.frameCount - atFramePosition).coerceAtMost(
                (buffer.size / 2).toLong()
            ).toInt()
            if (maxFrames <= 0) return 0

            val byteCount = maxFrames * PcmCacheFormat.BYTES_PER_FRAME
            val bytes = ByteArray(byteCount)
            val byteOffset = PcmCacheFormat.HEADER_SIZE_BYTES.toLong() +
                atFramePosition * PcmCacheFormat.BYTES_PER_FRAME
            var totalRead = 0
            while (totalRead < byteCount) {
                val n = handle.read(byteOffset + totalRead, bytes, totalRead, byteCount - totalRead)
                if (n < 0) break
                totalRead += n
            }
            val shortsRead = totalRead / 2
            decodeLittleEndianShorts(bytes, shortsRead, buffer)
            return shortsRead / 2
        }

        fun touch() = touchLastModified(path)

        fun close() {
            if (closed) return
            closed = true
            try {
                handle.close()
            } catch (_: IOException) {
            }
        }
    }
}
