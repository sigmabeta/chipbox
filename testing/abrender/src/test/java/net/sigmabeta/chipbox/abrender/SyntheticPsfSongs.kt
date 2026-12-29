package net.sigmabeta.chipbox.abrender

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

/**
 * Tiny endless songs for the NCSF, SSF, USF and 2SF cores, built in memory, so the tests need no music
 * files. `scripts/abrender/psf-songs.mjs` builds the same kind of songs for the web check.
 */
internal object SyntheticPsfSongs {
    /**
     * An NCSF: a Nitro Composer archive with one sequence, which bends each note by a random amount.
     * It plays a sampled square wave, or the sound chip's own one when [sampled] is false.
     */
    fun ncsf(sampled: Boolean, noteLength: Int): ByteArray {
        val archive = littleEndian(0x400)
        archive.putHeader(0x000, "SDAT", blocks = 3)
        archive.putInts(0x010, 0, 0, NCSF_INFO, 0x60, NCSF_FAT, 0x40)

        // Offsets in the info section are from its start: the records, each a count and an offset.
        archive.putText(NCSF_INFO, "INFO")
        archive.putInts(NCSF_INFO + 0x04, 0x60, 0x28, 0, 0x3C, 0x50)
        archive.putInts(NCSF_INFO + 0x28, 1, 0x30) // sequence 0: file 0, bank 0, volume 127
        archive.put(NCSF_INFO + 0x36, 127)
        archive.putInts(NCSF_INFO + 0x3C, 1, 0x44) // bank 0: file 1, wave archives 0 and none
        archive.putShorts(NCSF_INFO + 0x44, 1, 0, 0, 0xFFFF, 0xFFFF, 0xFFFF)
        archive.putInts(NCSF_INFO + 0x50, 1, 0x58) // wave archive 0: file 2
        archive.putShorts(NCSF_INFO + 0x58, 2)

        archive.putText(NCSF_FAT, "FAT ")
        archive.putInts(NCSF_FAT + 0x04, 0x3C, 3)
        archive.putInts(NCSF_FAT + 0x0C, NCSF_SEQUENCE, 0x100, 0, 0)
        archive.putInts(NCSF_FAT + 0x1C, NCSF_BANK, 0x100, 0, 0)
        archive.putInts(NCSF_FAT + 0x2C, NCSF_WAVES, 0x100, 0, 0)

        val sequence = byteArrayOf(
            0xC7.toByte(), 1, // a note lasts until the next
            0x81.toByte(), 0, // instrument 0
            0xA0.toByte(), 0xC4.toByte(), -100, -1, 100, 0, // pitch bend: random, from -100 to 100
            60, 127, noteLength.toByte(), // note: key, velocity, length
            0x94.toByte(), 4, 0, 0, // go to the random bend
        )
        archive.putHeader(NCSF_SEQUENCE, "SSEQ", blocks = 1)
        archive.putText(NCSF_SEQUENCE + 0x10, "DATA")
        archive.putInts(NCSF_SEQUENCE + 0x14, 12 + sequence.size, 0x1C)
        archive.putBytes(NCSF_SEQUENCE + 0x1C, sequence)

        archive.putHeader(NCSF_BANK, "SBNK", blocks = 1)
        archive.putText(NCSF_BANK + 0x10, "DATA")
        archive.putInts(NCSF_BANK + 0x38, 1, (if (sampled) 1 else 2) or (0x40 shl 8))
        archive.putShorts(NCSF_BANK + 0x40, if (sampled) 0 else 3, 0) // wave 0, or a 50% duty cycle
        archive.putBytes(NCSF_BANK + 0x44, byteArrayOf(60, 127, 127, 127, 127, 64)) // key, envelope, pan

        archive.putHeader(NCSF_WAVES, "SWAR", blocks = 1)
        archive.putText(NCSF_WAVES + 0x10, "DATA")
        archive.putInts(NCSF_WAVES + 0x38, 1, 0x40)
        archive.putShorts(NCSF_WAVES + 0x40, 0x0101, 16_000, 1047, 0) // looping PCM16, its rate and timer
        archive.putInts(NCSF_WAVES + 0x48, 16) // length in words
        archive.putSquare(NCSF_WAVES + 0x4C, samples = 32)

        return psf(0x25, exe = archive.array(), reserved = littleEndian(4).array())
    }

    /** An SSF: a 68000 program that keeps raising the pitch of a looping square wave by [step]. */
    fun ssf(step: Int): ByteArray {
        val memory = ByteBuffer.allocate(0x1100).order(ByteOrder.BIG_ENDIAN)
        memory.putInts(0, 0x7000, 0x100) // stack and start address
        memory.putShorts(
            0x100,
            0x4BF9, 0x0010, 0x0000, // lea $100000,a5: the sound chip
            0x3B7C, 0x000F, 0x400, // move.w #value,register(a5), from here on: master volume
            0x3B7C, SAMPLE, 0x002, // sample address
            0x3B7C, 0x0000, 0x004, // loop start
            0x3B7C, SAMPLE_COUNT, 0x006, // loop end
            0x3B7C, 0x001F, 0x008, // fastest attack
            0x3B7C, 0x001F, 0x00A, // fastest release
            0x3B7C, 0x0000, 0x00C, // no attenuation
            0x3B7C, 0xE000, 0x016, // full direct output
            0x3B7C, 0x1820, 0x000, // key on, looping
            0x323C, 0x0000, // move.w #0,d1
            0x3B41, 0x0010, // loop: move.w d1,$10(a5): pitch
            0x0641, step, // addi.w #step,d1
            0x0241, 0x03FF, // andi.w #$3ff,d1
            0x303C, 0x0400, // move.w #$400,d0
            0x51C8, 0xFFFE, // dbra d0,*
            0x6000, 0xFFEA, // bra.w loop
        )
        memory.putSquare(SAMPLE, SAMPLE_COUNT)
        return psf(0x11, exe = littleEndian(4).array() + memory.array())
    }

    /** A DSF: an ARM7 program that keeps raising the pitch of a looping square wave by [step]. */
    fun dsf(step: Int): ByteArray {
        val memory = littleEndian(0x1100)
        memory.putInts(
            0,
            0xE3A00502, // mov r0,#0x00800000: the sound chip
            0xE2801B0A, // add r1,r0,#0x2800
            0xE3A0200F, // mov r2,#15
            0xE5812000, // str r2,[r1]: master volume
            0xE28F1030, // add r1,pc,#0x30: the table below
            0xE8B1000C, // next: ldmia r1!,{r2,r3}
            0xE7803002, // str r3,[r0,r2]
            0xE3520000, // cmp r2,#0
            0x1AFFFFFB, // bne next
            0xE2844000 or step.toLong(), // loop: add r4,r4,#step
            0xE20440FF, // and r4,r4,#0xff
            0xE5804018, // str r4,[r0,#0x18]: pitch
            0xE3A05B01, // mov r5,#0x400
            0xE2555001, // wait: subs r5,r5,#1
            0x1AFFFFFD, // bne wait
            0xEAFFFFF8, // b loop
        )
        memory.putInts(
            0x48, // register, value
            0x04, SAMPLE, // sample address
            0x08, 0, // loop start
            0x0C, SAMPLE_COUNT, // loop end
            0x10, 0x1F, // fastest attack
            0x14, 0x1F, // fastest release
            0x24, 0xF00, // full direct output
            0x28, 0x20, // no filter, no attenuation
            0x00, 0xC200, // key on, looping
        )
        memory.putSquare(SAMPLE, SAMPLE_COUNT)
        return psf(0x12, exe = littleEndian(4).array() + memory.array())
    }

    /**
     * A 2SF: a cartridge whose ARM7 loops an ADPCM sample, unless [sampled] is false, and the sound chip's
     * own square wave, and keeps raising their pitch by [step]. Only the square wave uses the resampler's
     * tables.
     */
    fun twosf(step: Int, sampled: Boolean = true): ByteArray {
        val rom = littleEndian(TWOSF_ROM_SIZE)
        // Where each CPU's program is in the cartridge, its start address, its load address and size.
        rom.putInts(0x20, 0x200, 0x02000000, 0x02000000, 0x10)
        rom.putInts(0x30, 0x240, TWOSF_ARM7, TWOSF_ARM7, 0x100)
        rom.putInts(0x200, 0xEAFFFFFE) // the ARM9 does nothing: b *
        rom.putInts(
            0x240,
            0xE3A00301, // mov r0,#0x04000000
            0xE2800B01, // add r0,r0,#0x400: sound channel 0
            0xE28F1040, // add r1,pc,#0x40: the table below
            0xE891017C, // ldmia r1,{r2-r6,r8}
            0xE5802100, // str r2,[r0,#0x100]: sound on, full volume
            0xE5803004, // str r3,[r0,#4]: sample address
            0xE580500C, // str r5,[r0,#0xc]: length
            0xE5804008, // str r4,[r0,#8]: timer and loop start
            0xE5806000, // str r6,[r0]: key on
            0xE5804088, // str r4,[r0,#0x88]: channel 8, timer
            0xE5808080, // str r8,[r0,#0x80]: channel 8, key on
            0xE2844000 or step.toLong(), // loop: add r4,r4,#step
            0xE3844A0F, // orr r4,r4,#0xf000
            0xE3C44B02, // bic r4,r4,#0x800
            0xE1C040B8, // strh r4,[r0,#8]: timer
            0xE1C048B8, // strh r4,[r0,#0x88]: channel 8, timer
            0xE3A07A01, // mov r7,#0x1000
            0xE2577001, // wait: subs r7,r7,#1
            0x1AFFFFFD, // bne wait
            0xEAFFFFF6, // b loop
        )
        val adpcm = if (sampled) 0xC840007F else 0
        rom.putInts(0x240 + 0x50, 0x807F, TWOSF_ARM7 + 0x80, 0x0001F000, 15, adpcm, 0xE3400040)
        rom.putInts(0x240 + 0x80, 40 shl 16) // ADPCM: start at 0 with step index 40
        repeat(60) { i -> rom.put(0x240 + 0x84 + i, (if (i % 8 < 4) 0x35 else 0xBD).toByte()) }
        return psf(0x24, exe = littleEndian(8).putInt(0).putInt(TWOSF_ROM_SIZE).array() + rom.array())
    }

    /**
     * A USF whose sound is a video frame. The CPU has the RSP decode an HVQM2 frame, plays the 16 KB of
     * pixels as samples, and starts again. HVQM2 is the only decoder in the core that had shared state,
     * and nearly all of this song's time goes to it. [step] sets how brightness runs over the frame. The
     * CPU also converts a number with its FPU rounding up, which sets the thread's rounding mode.
     */
    fun usf(step: Int): ByteArray {
        val registers = littleEndian(USF_MEMORY)
        registers.putInts(0, 0x23D8A6C8, USF_MEMORY_SIZE) // Project64's magic number, then the RAM size
        registers.putInts(0x48, 500_000, 0x80001000) // time to the next frame, program counter
        registers.putInts(0x250 + 11 * 4, 0x70000000) // Compare: no timer interrupt
        registers.putInts(0x250 + 12 * 4, 0x34000000) // Status: interrupts off
        registers.putInts(0x3E8 + 6 * 4, 525) // V_SYNC

        val program = littleEndian(0x100).putInts(
            0,
            0x3C08A404, // lui t0,0xa404: the RSP's registers
            0x3C09A450, // lui t1,0xa450: the audio registers
            0x240B05F1, // addiu t3,zero,1521
            0xAD2B0010, // sw t3,0x10(t1): sample rate divider
            0x240B0001, // addiu t3,zero,1
            0xAD2B0008, // sw t3,8(t1): audio on
            0x240B0005, // addiu t3,zero,5
            0x3C0C0000 or (USF_FRAME shr 16), // lui t4,frame
            0x340D4000, // ori t5,zero,0x4000
            0x240F0002, // addiu t7,zero,2
            0x44CFF800, // ctc1 t7,$31: round up
            0xAD0B0010, // loop: sw t3,0x10(t0): run the task
            0x46800020, // cvt.s.w $f0,$f0
            0xAD2C0000, // sw t4,0(t1): sample address
            0xAD2D0004, // sw t5,4(t1): length, which starts playing them
            0x1000FFFB, // b loop
            0x00000000, // nop
        )
        // The core knows a decoder by the sum of its first 1488 bytes, so these stand in for it.
        val decoder = ByteArray(1488) { i -> if (i < 901) 70 else 69 }
        val arguments = ByteBuffer.allocate(20).order(ByteOrder.BIG_ENDIAN)
            .putInt(USF_BLOCKS).putInt(USF_FRAME)
            .putShort(256).put(2).put(1) // width, two chroma steps across and one down
            .putShort(32).putShort(8).put(1) // blocks across and down, alpha
        // Per 8x4 pixels: two brightness blocks and two colour blocks, each flat.
        val blocks = ByteArray(32 * 8 * 4 * 8)
        for (block in 0 until 32 * 8 * 4) {
            val level = if (block % 4 < 2) 16 + block * step % 224 else 128
            for (i in 1..5) blocks[block * 8 + i] = level.toByte()
        }
        // The task header at the end of the RSP's memory: type, flags, boot code, decoder, its data, ...
        val task = littleEndian(0x40)
        task.putInts(0, 1, 0, 0, 0x100, USF_DECODER, 0)
        task.putInts(0x30, USF_ARGUMENTS, 0x20)

        val state = ByteArrayOutputStream()
        state.write(littleEndian(8).putInt(0).putInt(0x34365253).array()) // no ROM, then a save state
        fun section(address: Int, bytes: ByteArray) {
            state.write(littleEndian(8).putInt(bytes.size).putInt(address).array())
            state.write(bytes)
        }
        section(0, registers.array())
        section(USF_MEMORY + 0x1000, program.array())
        section(USF_MEMORY + USF_DECODER, decoder.swapWords())
        section(USF_MEMORY + USF_ARGUMENTS, arguments.array().swapWords())
        section(USF_MEMORY + USF_BLOCKS, blocks.swapWords())
        section(USF_MEMORY + USF_MEMORY_SIZE + 0xFC0, task.array())
        state.write(ByteArray(4))
        return psf(0x21, reserved = state.toByteArray())
    }

    /** A PSF container of the given [version]. */
    private fun psf(version: Int, exe: ByteArray = ByteArray(0), reserved: ByteArray = ByteArray(0)): ByteArray {
        val compressed = if (exe.isEmpty()) {
            exe
        } else {
            ByteArrayOutputStream().also { out -> DeflaterOutputStream(out).use { it.write(exe) } }.toByteArray()
        }
        val crc = CRC32().apply { update(compressed) }.value.toInt()
        val header = littleEndian(16)
            .put('P'.code.toByte()).put('S'.code.toByte()).put('F'.code.toByte()).put(version.toByte())
            .putInt(reserved.size).putInt(compressed.size).putInt(crc)
        return header.array() + reserved + compressed
    }

    private fun littleEndian(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    private fun ByteBuffer.putInts(address: Int, vararg values: Number) = apply {
        values.forEachIndexed { i, value -> putInt(address + i * 4, value.toInt()) }
    }

    private fun ByteBuffer.putShorts(address: Int, vararg values: Int) {
        values.forEachIndexed { i, value -> putShort(address + i * 2, value.toShort()) }
    }

    private fun ByteBuffer.putBytes(address: Int, bytes: ByteArray) = bytes.copyInto(array(), address)

    private fun ByteBuffer.putText(address: Int, text: String) = putBytes(address, text.toByteArray())

    private fun ByteBuffer.putHeader(address: Int, type: String, blocks: Int) {
        putText(address, type)
        putInts(address + 4, 0x0100FEFF, 0x100)
        putShorts(address + 12, 0x10, blocks)
    }

    /** One period of a square wave, 16 bits a sample. */
    private fun ByteBuffer.putSquare(address: Int, samples: Int) {
        for (i in 0 until samples) putShort(address + i * 2, if (i < samples / 2) 0x4000 else -0x4000)
    }

    /** The core keeps N64 memory as native words, so big-endian bytes go in reversed within each word. */
    private fun ByteArray.swapWords() = ByteArray(size) { this[it xor 3] }

    private const val SAMPLE = 0x1000
    private const val SAMPLE_COUNT = 64

    private const val NCSF_INFO = 0x40
    private const val NCSF_FAT = 0xA0
    private const val NCSF_SEQUENCE = 0x100
    private const val NCSF_BANK = 0x200
    private const val NCSF_WAVES = 0x300

    private const val TWOSF_ROM_SIZE = 0x400
    private const val TWOSF_ARM7 = 0x02380000

    /** Where the N64's memory starts in the save state. */
    private const val USF_MEMORY = 0x75C
    private const val USF_MEMORY_SIZE = 0x400000
    private const val USF_DECODER = 0x2000
    private const val USF_ARGUMENTS = 0x3000
    private const val USF_BLOCKS = 0x10000
    private const val USF_FRAME = 0x200000
}
