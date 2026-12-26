package net.sigmabeta.chipbox.utils

import com.github.junrar.Archive
import com.github.junrar.ArchiveOptions
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * JVM/Android: junrar decodes RAR 4.x and RAR 5.x, including the solid, best-compressed archives
 * RSN sets ship as. Entries are extracted in iteration order, which solid archives require (each
 * member's decode depends on the running unpack state of the ones before it). Any failure — not a
 * RAR, a skipped header, a dictionary over the cap, a truncated stream — returns null; the decode
 * miss is the error signal the caller logs.
 */
@Suppress("SwallowedException", "TooGenericExceptionCaught")
actual fun unrar(bytes: ByteArray): List<RarEntry>? = try {
    val options = ArchiveOptions.builder().maxDictionarySize(MAX_DICTIONARY_BYTES).build()
    Archive(ByteArrayInputStream(bytes), options).use { archive ->
        if (archive.headerFailures.isNotEmpty()) {
            null
        } else {
            buildList {
                var header = archive.nextFileHeader()
                while (header != null) {
                    if (!header.isDirectory) {
                        val out = ByteArrayOutputStream(initialBufferSize(header.fullUnpackSize))
                        archive.extractFile(header, out)
                        add(RarEntry(header.fileName.trim(), out.toByteArray()))
                    }
                    header = archive.nextFileHeader()
                }
            }
        }
    }
} catch (e: Exception) {
    null
}

// RAR5's own default dictionary cap, far above what RAR4 needs (4 MiB).
private const val MAX_DICTIONARY_BYTES = 32L * 1024 * 1024
private const val MAX_INITIAL_BUFFER_BYTES = 1L * 1024 * 1024

private fun initialBufferSize(unpackedSize: Long): Int =
    minOf(unpackedSize, MAX_INITIAL_BUFFER_BYTES).coerceAtLeast(0L).toInt()
