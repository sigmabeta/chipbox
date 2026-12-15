package net.sigmabeta.chipbox.hostbench

import java.io.File
import java.nio.file.Files
import net.sigmabeta.chipbox.abrender.SelectedTrack
import net.sigmabeta.chipbox.abrender.productionTrack
import net.sigmabeta.sage.logging.BluntHatchet
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Pins [productionTrack]'s PSF `_lib` chain resolution to the scanner's: a library may reference
 * another library, and the native loader opens every level relative to the staged directory, so
 * the whole transitive chain has to be staged or the track fails to load.
 */
class ProductionTrackChainTest {
    @Test
    fun `stages libraries referenced by a library, not just direct _lib siblings`() {
        val dir = Files.createTempDirectory("production-track-chain").toFile()
        val trackFile = File(dir, "061 track.miniusf").apply {
            writeBytes(psfFile("_lib=DEFAULT.usflib\ntitle=Track\n"))
        }
        File(dir, "DEFAULT.usflib").apply {
            writeBytes(psfFile("_lib=BASE.usflib\n"))
        }
        File(dir, "BASE.usflib").apply {
            writeBytes(psfFile(""))
        }
        val selected = SelectedTrack(
            trackKey = "Animal Forest/061 track.miniusf",
            path = trackFile.absolutePath,
            trackNumber = 0,
            extension = "miniusf",
            game = "Animal Forest",
            title = "Track",
        )

        val (track, _) = productionTrack(1, selected, 30, BluntHatchet())

        assertEquals(
            listOf("DEFAULT.usflib", "BASE.usflib"),
            track.chainFiles.map { it.filename },
        )
        assertEquals(
            listOf(
                File(dir, "DEFAULT.usflib").absolutePath,
                File(dir, "BASE.usflib").absolutePath,
            ),
            track.chainFiles.map { it.uri },
        )
    }

    @Test
    fun `stops on a cyclic _lib chain instead of recursing forever`() {
        val dir = Files.createTempDirectory("production-track-cycle").toFile()
        val trackFile = File(dir, "track.miniusf").apply {
            writeBytes(psfFile("_lib=A.usflib\n"))
        }
        File(dir, "A.usflib").apply {
            writeBytes(psfFile("_lib=B.usflib\n"))
        }
        File(dir, "B.usflib").apply {
            writeBytes(psfFile("_lib=A.usflib\n"))
        }
        val selected = SelectedTrack(
            trackKey = "Game/track.miniusf",
            path = trackFile.absolutePath,
            trackNumber = 0,
            extension = "miniusf",
            game = "Game",
            title = "Track",
        )

        val (track, _) = productionTrack(1, selected, 30, BluntHatchet())

        assertEquals(listOf("A.usflib", "B.usflib"), track.chainFiles.map { it.filename })
    }

    private fun psfFile(tagText: String): ByteArray {
        val tagBytes = "[TAG]".encodeToByteArray() + tagText.encodeToByteArray()
        val out = ByteArray(16 + tagBytes.size)
        "PSF".encodeToByteArray().copyInto(out, 0)
        out[3] = 0x21 // USF
        tagBytes.copyInto(out, 16)
        return out
    }
}
