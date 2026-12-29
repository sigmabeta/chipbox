package net.sigmabeta.chipbox.abrender

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

/**
 * Ten-second VGMs for the libvgm core, built in memory. Each uses a chip whose emulation needs random
 * numbers, scratch space or a shared table while it renders. A song's `step` sets how fast it changes.
 */
internal object SyntheticVgmSongs {
    /** A YM3812 with a vibrato voice, and drums, which use the chip's noise. */
    fun opl2(step: Int): ByteArray = vgm(OPL2_CLOCK_OFFSET, clock = 3_579_545) { frame ->
        fun write(register: Int, value: Int) = command(0x5A, register, value)
        if (frame == 0) {
            // Voice 0 is operators 0 and 3; the drums are operators 0x10 to 0x15.
            for (operator in listOf(0x00, 0x03, 0x10, 0x11, 0x12, 0x13, 0x14, 0x15)) {
                write(0x20 + operator, 0x61) // vibrato, sustained
                write(0x40 + operator, 0x08) // level
                write(0x60 + operator, 0xF4) // attack, decay
                write(0x80 + operator, 0x0F) // sustain, release
            }
            write(0xB0, 0x31) // voice 0 on, octave 4
            for (voice in 6..8) {
                write(0xA0 + voice, 0x40 * voice)
                write(0xB0 + voice, 0x09)
            }
        }
        write(0xA0, frame * step)
        if (frame % DRUM_FRAMES == 0) {
            write(0xBD, 0x60) // deep vibrato, drums off
            write(0xBD, 0x7F) // all five drums
        }
    }

    /** An NES APU's square, triangle and noise. The last two start at random phases. */
    fun nes(step: Int): ByteArray = vgm(NES_CLOCK_OFFSET, clock = 1_789_772) { frame ->
        fun write(register: Int, value: Int) = command(0xB4, register, value)
        if (frame == 0) {
            write(0x15, 0x0F) // enable
            write(0x00, 0xBF) // square: full volume, no sweep
            write(0x01, 0x08)
            write(0x03, 0x01)
            write(0x08, 0xFF) // triangle
            write(0x0B, 0x09)
            write(0x0C, 0x3F) // noise
            write(0x0F, 0x08)
        }
        write(0x02, frame * step)
        write(0x0A, frame * step)
        write(0x0E, frame / DRUM_FRAMES * step and 0x0F)
    }

    /** An SCSP slot playing noise, with noise modulating its volume. */
    fun scsp(step: Int): ByteArray = vgm(SCSP_CLOCK_OFFSET, clock = 22_579_200) { frame ->
        fun write(register: Int, value: Int) {
            command(0xC5, register shr 8, register, value shr 8)
            command(0xC5, register shr 8, register + 1, value)
        }
        if (frame == 0) {
            write(0x400, 0x000F) // main volume
            write(0x06, 0x0FFF) // loop end
            write(0x08, 0x001F) // instant attack
            write(0x0A, 0x3C1F) // no key scaling
            write(0x12, 0x701D) // noise LFO on the volume
            write(0x16, 0xE000) // direct output
        }
        write(0x0C, frame * step and 0x1F) // attenuation
        if (frame == 0) write(0x00, 0x18A0) // key on, looping noise
    }

    /** A YM2610 ADPCM-A channel, restarted at a new place in its sample ROM every few frames. */
    fun ym2610(step: Int): ByteArray = vgm(YM2610_CLOCK_OFFSET, clock = 8_000_000) { frame ->
        fun write(register: Int, value: Int) = command(0x59, register, value)
        if (frame == 0) {
            command(0x67, 0x66, 0x82) // ADPCM-A ROM: block size, ROM size, offset, data
            for (value in listOf(ADPCM_ROM_SIZE + 8, ADPCM_ROM_SIZE, 0)) {
                command(value, value shr 8, value shr 16, value shr 24)
            }
            write(Random(ADPCM_ROM_SEED).nextBytes(ADPCM_ROM_SIZE))
            write(0x01, 0x3F) // main volume
            write(0x08, 0xDF) // channel 0: both sides, full volume
            write(0x20, 0xFF) // end of the sample, in pages
            write(0x28, 0x00)
        }
        if (frame % DRUM_FRAMES == 0) {
            write(0x00, 0x81) // key off
            write(0x10, frame / DRUM_FRAMES * step and 0x7F) // start page
            write(0x18, 0x00)
            write(0x00, 0x01) // key on
        }
    }

    /** A VGM for one chip, whose clock field is at [clockOffset]; [frame] adds a 60th of a second's commands. */
    private fun vgm(clockOffset: Int, clock: Int, frame: ByteArrayOutputStream.(Int) -> Unit): ByteArray {
        val commands = ByteArrayOutputStream()
        repeat(FRAMES) {
            commands.frame(it)
            commands.write(WAIT_FRAME)
        }
        commands.write(END)

        val size = HEADER_SIZE + commands.size()
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
            .put("Vgm ".toByteArray(Charsets.US_ASCII))
            .putInt(0x04, size - 0x04)
            .putInt(0x08, VERSION)
            .putInt(0x18, FRAMES * SAMPLES_PER_FRAME)
            .putInt(0x34, HEADER_SIZE - 0x34)
            .putInt(clockOffset, clock)
            .apply { position(HEADER_SIZE) }
            .put(commands.toByteArray())
            .array()
    }

    private fun ByteArrayOutputStream.command(vararg bytes: Int) = bytes.forEach { write(it) }

    private const val FRAMES = 600
    private const val SAMPLES_PER_FRAME = 735
    private const val DRUM_FRAMES = 8
    private const val HEADER_SIZE = 0x100
    private const val VERSION = 0x171
    private const val ADPCM_ROM_SIZE = 0x10000
    private const val ADPCM_ROM_SEED = 1
    private const val YM2610_CLOCK_OFFSET = 0x4C
    private const val OPL2_CLOCK_OFFSET = 0x50
    private const val NES_CLOCK_OFFSET = 0x84
    private const val SCSP_CLOCK_OFFSET = 0xB8
    private const val WAIT_FRAME = 0x62
    private const val END = 0x66
}
