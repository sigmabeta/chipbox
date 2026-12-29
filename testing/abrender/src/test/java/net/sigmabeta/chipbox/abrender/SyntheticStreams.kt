package net.sigmabeta.chipbox.abrender

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

/** Ten-second streams for the vgmstream core, built in memory. A stream's `seed` picks its noise. */
internal object SyntheticStreams {
    const val ADX_RATE = 32_000
    const val IMA_RATE = 22_050

    /** Stereo CRI ADX, whose decoder predicts each sample from the two before it. */
    fun adx(seed: Int): ByteArray {
        val frames = SECONDS * ADX_RATE / ADX_FRAME_SAMPLES * 2
        val file = ByteBuffer.allocate(ADX_DATA + frames * ADX_FRAME)
            .putShort(0x8000.toShort())
            .putShort((ADX_DATA - 4).toShort())
            .put(byteArrayOf(3, ADX_FRAME.toByte(), 4, 2)) // encoding, frame size, bits, channels
            .putInt(ADX_RATE)
            .putInt(SECONDS * ADX_RATE)
            .putShort(500) // high-pass cutoff
            .putShort(0x0300) // version
            .apply { position(ADX_DATA - 6) }
            .put("(c)CRI".toByteArray(Charsets.US_ASCII))
        val noise = Random(seed)
        repeat(frames) {
            file.putShort((0x40 + noise.nextInt(0x80)).toShort()) // scale
            file.put(noise.nextBytes(ADX_FRAME - 2))
        }
        return file.array()
    }

    /** Mono Microsoft IMA ADPCM, whose decoder adapts its step size to the signal. */
    fun ima(seed: Int): ByteArray {
        val blocks = SECONDS * IMA_RATE / IMA_BLOCK_SAMPLES
        val dataSize = blocks * IMA_BLOCK
        val file = ByteBuffer.allocate(RIFF_DATA + dataSize).order(ByteOrder.LITTLE_ENDIAN)
            .putTag("RIFF").putInt(RIFF_DATA + dataSize - 8).putTag("WAVE")
            .putTag("fmt ").putInt(0x14)
            .putShort(0x11) // codec
            .putShort(1) // channels
            .putInt(IMA_RATE)
            .putInt(IMA_RATE * IMA_BLOCK / IMA_BLOCK_SAMPLES)
            .putShort(IMA_BLOCK.toShort())
            .putShort(4) // bits per sample
            .putShort(2) // extra bytes
            .putShort(IMA_BLOCK_SAMPLES.toShort())
            .putTag("data").putInt(dataSize)
        val noise = Random(seed)
        repeat(blocks) {
            file.putShort(0).put(noise.nextInt(40).toByte()).put(0) // first sample, step index
            file.put(noise.nextBytes(IMA_BLOCK - 4))
        }
        return file.array()
    }

    private fun ByteBuffer.putTag(tag: String) = put(tag.toByteArray(Charsets.US_ASCII))

    private const val SECONDS = 10
    private const val ADX_DATA = 0x24
    private const val ADX_FRAME = 0x12
    private const val ADX_FRAME_SAMPLES = 32
    private const val RIFF_DATA = 0x30
    private const val IMA_BLOCK = 0x100
    private const val IMA_BLOCK_SAMPLES = (IMA_BLOCK - 4) * 2 + 1
}
