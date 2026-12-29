package net.sigmabeta.chipbox.abrender

/** Tiny songs for the GME core, built in memory, so the tests need no music files. */
internal object SyntheticGmeSongs {
    /** An NSF whose play routine adds [step] to a square wave's period every frame. */
    fun nsf(step: Int): ByteArray {
        val init = bytes(
            0xA9, 0x01, 0x8D, 0x15, 0x40, // lda #$01, sta $4015: enable square 1
            0xA9, 0xBF, 0x8D, 0x00, 0x40, // lda #$BF, sta $4000: 50% duty, full volume
            0xA9, 0x08, 0x8D, 0x01, 0x40, // lda #$08, sta $4001: no sweep
            0xA9, 0x01, 0x8D, 0x03, 0x40, // lda #$01, sta $4003: period high bits
            0xA9, 0x00, 0x85, 0x10, 0x60, // lda #$00, sta $10, rts
        )
        val play = bytes(
            0x18, 0xA5, 0x10, 0x69, step, // clc, lda $10, adc #step
            0x85, 0x10, 0x8D, 0x02, 0x40, 0x60, // sta $10, sta $4002, rts
        )
        val header = ByteArray(NSF_HEADER_SIZE)
        bytes('N'.code, 'E'.code, 'S'.code, 'M'.code, 0x1A, 1, 1, 1).copyInto(header)
        header.putShort(0x08, NSF_ADDRESS) // load
        header.putShort(0x0A, NSF_ADDRESS) // init
        header.putShort(0x0C, NSF_ADDRESS + init.size) // play
        header.putShort(0x6E, NTSC_FRAME_MICROS)
        header.putShort(0x78, PAL_FRAME_MICROS)
        return header + init + play
    }

    /** An SPC that loops a square-wave sample and keeps rewriting the low byte of its pitch. */
    fun spc(): ByteArray {
        val file = ByteArray(SPC_SIZE)
        "SNES-SPC700 Sound File Data v0.30".toByteArray(Charsets.US_ASCII).copyInto(file)
        bytes(0x1A, 0x1A, 0x1B, 30).copyInto(file, 0x21)
        file.putShort(0x25, PROGRAM_ADDRESS) // pc
        file[0x2B] = 0xEF.toByte() // sp

        fun ram(address: Int, vararg values: Int) = bytes(*values).copyInto(file, SPC_RAM + address)
        ram(DIRECTORY_ADDRESS, 0x00, 0x03, 0x00, 0x03) // sample 0 starts and loops at SAMPLE_ADDRESS
        ram(SAMPLE_ADDRESS, 0xB3, 0x77, 0x77, 0x77, 0x77, 0x88, 0x88, 0x88, 0x88) // one looping BRR block
        ram(
            PROGRAM_ADDRESS,
            0x8F, 0x4C, 0xF2, 0x8F, 0x01, 0xF3, // key on voice 0
            0x8F, 0x02, 0xF2, // select voice 0's low pitch byte
            0x3D, 0xD8, 0xF3, // loop: inc x, mov $F3, x
            0x8D, 0x00, 0xFE, 0xFE, // mov y, #0, dbnz y, -2
            0x2F, 0xF7, // bra loop
        )

        fun dsp(register: Int, value: Int) = file.set(SPC_DSP + register, value.toByte())
        dsp(0x00, 0x60) // voice 0 volume, left and right
        dsp(0x01, 0x60)
        dsp(0x03, 0x08) // pitch high byte
        dsp(0x05, 0x8F) // ADSR: instant attack, full sustain
        dsp(0x06, 0xE0)
        dsp(0x0C, 0x7F) // main volume, left and right
        dsp(0x1C, 0x7F)
        dsp(0x5D, DIRECTORY_ADDRESS shr 8)
        dsp(0x6C, 0x20) // no reset, no mute, no echo writes
        return file
    }

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun ByteArray.putShort(offset: Int, value: Int) {
        this[offset] = value.toByte()
        this[offset + 1] = (value shr 8).toByte()
    }

    private const val NSF_HEADER_SIZE = 0x80
    private const val NSF_ADDRESS = 0x8000
    private const val NTSC_FRAME_MICROS = 16639
    private const val PAL_FRAME_MICROS = 19997

    private const val SPC_SIZE = 0x10200
    private const val SPC_RAM = 0x100
    private const val SPC_DSP = 0x10100
    private const val DIRECTORY_ADDRESS = 0x200
    private const val SAMPLE_ADDRESS = 0x300
    private const val PROGRAM_ADDRESS = 0x400
}
