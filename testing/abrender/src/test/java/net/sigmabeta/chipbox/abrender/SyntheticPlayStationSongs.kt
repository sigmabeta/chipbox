package net.sigmabeta.chipbox.abrender

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

/**
 * Tiny songs for the PSF core, assembled in memory, so the tests need no music files. Both play one
 * looping square-wave sample, uploaded by DMA, and keep changing its pitch, driven by the emulated
 * kernel: a wrong timer, event, interrupt, thread or random number changes the PCM.
 */
internal object SyntheticPlayStationSongs {
    /** What calls a PSF1 song's pitch routine, as an interrupt event of the emulated BIOS. */
    enum class Tick(val eventClass: Int, val interruptMask: Int, val timerMode: Int, val region: String) {
        /** Root counter 2: system clock / 8, interrupt and restart at the target. */
        TIMER(0xF2000002.toInt(), 0x40, 0x258, "North America"),

        /** The vertical blank, at the European 50 Hz. */
        VBLANK(0xF2000003.toInt(), 0x01, 0, "Europe"),
    }

    /** A PSF1 whose event handler adds [step] and a BIOS random number to the pitch on every [tick]. */
    fun psf1(tick: Tick, step: Int): ByteArray {
        val program = MipsProgram(PSF1_BASE)
        val sample = program.data(SAMPLE)
        val counter = program.data(listOf(0, 0, 0, 0))

        val handler = program.here
        with(program) {
            move(S0, RA)
            biosCall(0xA0, BIOS_RAND)
            nextPitch(counter, step)
            andi(V0, V0, 0xFF)
            addu(T0, T0, V0)
            lui(T1, IO_HIGH)
            sh(T0, 0x1C04, T1) // voice 0 pitch
            jr(S0)
        }

        val entry = program.here
        with(program) {
            lui(S1, IO_HIGH)
            storeHalf(0x1DA6, SPU_SAMPLE_ADDRESS shr 3, S1) // transfer address
            uploadSample(sample, dmaChannel = 0x10C0)
            storeHalf(0x1C00, VOLUME, S1) // voice 0: volume, pitch, sample, envelope
            storeHalf(0x1C02, VOLUME, S1)
            storeHalf(0x1C04, 0x1000, S1)
            storeHalf(0x1C06, SPU_SAMPLE_ADDRESS shr 3, S1)
            storeHalf(0x1C08, FULL_SUSTAIN, S1)
            storeHalf(0x1C0A, 0, S1)
            storeHalf(0x1D80, VOLUME, S1) // main volume
            storeHalf(0x1D82, VOLUME, S1)
            storeHalf(0x1DAA, SPU_ON, S1)
            storeHalf(0x1D88, 1, S1) // key on voice 0

            li(A0, tick.eventClass)
            li(A1, 2)
            li(A2, 0x1000) // call the handler from the interrupt
            li(A3, handler)
            biosCall(0xB0, BIOS_OPEN_EVENT)
            move(A0, V0)
            biosCall(0xB0, BIOS_ENABLE_EVENT)
            li(A0, step)
            biosCall(0xA0, BIOS_SRAND)
            storeWord(0x1128, 0xA000, S1) // counter 2: target, then mode
            storeWord(0x1124, tick.timerMode, S1)
            storeWord(0x1074, tick.interruptMask, S1)
            li(A0, 2)
            syscall() // ExitCriticalSection: interrupts on
            jump(here)
        }
        return psf1File(program, entry, tick.region)
    }

    /**
     * A PSF1 that plays the first [RANDOM_VOICES] numbers of the BIOS generator, a voice each, seeding
     * it with 1 before the fourth. The low 12 bits set a voice's pitch and the top 3 its volume.
     *
     * With [values], it plays those instead, in a program of the same length that calls the generator
     * just as often, so both songs sound the same only if the generator returns [values].
     */
    fun psf1Random(values: List<Int>? = null): ByteArray {
        val program = MipsProgram(PSF1_BASE)
        val sample = program.data(SAMPLE)
        val entry = program.here
        with(program) {
            lui(S1, IO_HIGH)
            storeHalf(0x1DA6, SPU_SAMPLE_ADDRESS shr 3, S1) // transfer address
            uploadSample(sample, dmaChannel = 0x10C0)
            repeat(RANDOM_VOICES) { voice ->
                val registers = 0x1C00 + voice * 0x10
                if (voice == RANDOM_VOICES / 2) {
                    li(A0, 1)
                    biosCall(0xA0, BIOS_SRAND)
                }
                biosCall(0xA0, BIOS_RAND)
                li(if (values == null) T0 else V0, values?.get(voice) ?: 0)
                andi(T0, V0, 0x7000)
                addiu(T0, T0, 0x0800)
                sh(T0, registers, S1) // left and right volume
                sh(T0, registers + 0x2, S1)
                andi(T0, V0, 0x0FFF)
                addiu(T0, T0, 0x400)
                sh(T0, registers + 0x4, S1) // pitch
                storeHalf(registers + 0x6, SPU_SAMPLE_ADDRESS shr 3, S1)
                storeHalf(registers + 0x8, FULL_SUSTAIN, S1)
                storeHalf(registers + 0xA, 0, S1)
            }
            storeHalf(0x1D80, VOLUME, S1) // main volume
            storeHalf(0x1D82, VOLUME, S1)
            storeHalf(0x1DAA, SPU_ON, S1)
            storeHalf(0x1D88, (1 shl RANDOM_VOICES) - 1, S1) // key on
            jump(here)
        }
        return psf1File(program, entry, Tick.TIMER.region)
    }

    /**
     * A PSF2 whose main thread waits for its sample upload, then sleeps [delayMicros] at a time and
     * adds [step] to the pitch whenever it wakes.
     */
    fun psf2(delayMicros: Int, step: Int): ByteArray {
        val program = MipsProgram(PSF2_BASE)
        val sample = program.data(SAMPLE)
        val counter = program.data(listOf(0, 0, 0, 0))
        val delayThread = program.importTable("thbase", 33).single()

        val entry = program.here
        with(program) {
            startPsf2Voice(sample)
            val loop = here
            li(A0, delayMicros)
            call(delayThread)
            nextPitch(counter, step)
            sh(T0, CORE1 + 0x004, S2)
            jump(loop)
        }
        return psf2File("psf2.irx", elf(program, entry))
    }

    /**
     * A PSF2 that adds [step] to the pitch in the interrupt handler of a kernel timer, which fires
     * every [timerCycles] of the 36.864 MHz clock.
     */
    fun psf2Timer(timerCycles: Int, step: Int): ByteArray {
        val program = MipsProgram(PSF2_BASE)
        val sample = program.data(SAMPLE)
        val counter = program.data(listOf(0, 0, 0, 0))
        val (allocate, setHandler, start) = program.importTable("timrman", 4, 20, 23)

        val handler = program.here
        with(program) {
            nextPitch(counter, step)
            lui(T1, SPU2_HIGH)
            sh(T0, CORE1 + 0x004, T1)
            jr(RA)
        }

        val entry = program.here
        with(program) {
            startPsf2Voice(sample)
            li(A0, 1) // the system clock, 32 bits, not divided
            li(A1, 32)
            li(A2, 1)
            call(allocate)
            move(S0, V0)
            move(A0, S0)
            li(A1, timerCycles)
            li(A2, handler)
            li(A3, 0)
            call(setHandler)
            move(A0, S0)
            call(start)
            jump(here)
        }
        return psf2File("psf2.irx", elf(program, entry))
    }

    /** A PSF2 with [archive] as its reserved area, on top of the PSF2 file named [library]. */
    fun miniPsf2(library: String, archive: ByteArray): ByteArray =
        psfFile(version = 2, reserved = archive, program = ByteArray(0)) +
            "[TAG]_lib=$library\n".toByteArray(Charsets.US_ASCII)

    /** An archive whose first file is sound, but whose second lies about where its data is. */
    fun corruptArchive(): ByteArray {
        val archive = ByteBuffer.allocate(CORRUPT_ARCHIVE_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        archive.putInt(0, 2)
        archive.put(4, 'a'.code.toByte())
        archive.putInt(40, 100).putInt(44, 8).putInt(48, 8) // block table, size, block size
        archive.put(52, 'b'.code.toByte())
        archive.putInt(88, 1).putInt(92, 8).putInt(96, 8) // a block table inside the directory
        return archive.array()
    }

    /**
     * Places an import table for the kernel library [name]: signature, link, version, name, then a
     * stub for each of [functions], whose delay slot holds its number. Returns the stubs' addresses.
     */
    private fun MipsProgram.importTable(name: String, vararg functions: Int): List<Int> {
        val nameWords = ByteBuffer.wrap(name.toByteArray(Charsets.US_ASCII).copyOf(8)).order(ByteOrder.LITTLE_ENDIAN)
        data(listOf(0x41E00000, 0, 0x101, nameWords.getInt(), nameWords.getInt()))
        return functions.map { function -> here.also { jr(RA, delaySlot = MipsProgram.addiuWord(0, 0, function)) } }
    }

    /** Uploads [sample], waits for it and plays it on voice 0 of SPU2 core 1, whose base goes in S2. */
    private fun MipsProgram.startPsf2Voice(sample: Int) {
        lui(S1, IO_HIGH)
        lui(S2, SPU2_HIGH)
        storeHalf(CORE1 + 0x1A8, 0, S2) // transfer address
        storeHalf(CORE1 + 0x1AA, SPU_SAMPLE_ADDRESS shr 1, S2)
        uploadSample(sample, dmaChannel = 0x1500)
        val wait = here
        lw(T0, 0x1508, S1)
        lui(T1, 0x0100) // the channel's busy bit
        and(T0, T0, T1)
        bne(T0, 0, wait)

        storeHalf(CORE1 + 0x000, VOLUME, S2) // voice 0: volume, pitch, envelope, sample
        storeHalf(CORE1 + 0x002, VOLUME, S2)
        storeHalf(CORE1 + 0x004, 0x1000, S2)
        storeHalf(CORE1 + 0x006, FULL_SUSTAIN, S2)
        storeHalf(CORE1 + 0x008, 0, S2)
        storeHalf(CORE1 + 0x1C0, 0, S2)
        storeHalf(CORE1 + 0x1C2, SPU_SAMPLE_ADDRESS shr 1, S2)
        storeHalf(CORE1 + 0x188, 1, S2) // voice 0 to both sides
        storeHalf(CORE1 + 0x190, 1, S2)
        storeHalf(CORE1 + 0x198, 0x0FFF, S2)
        storeHalf(0x788, VOLUME, S2) // core 1's main volume
        storeHalf(0x78A, VOLUME, S2)
        storeHalf(CORE1 + 0x19A, SPU_ON, S2)
        storeHalf(CORE1 + 0x1A0, 1, S2) // key on voice 0
    }

    /** Leaves a pitch between 0x400 and 0x13FF in T0, [step] further on than the last. */
    private fun MipsProgram.nextPitch(counter: Int, step: Int) {
        li(T1, counter)
        lw(T0, 0, T1)
        addiu(T0, T0, step)
        sw(T0, 0, T1)
        andi(T0, T0, 0x0FFF)
        addiu(T0, T0, 0x400)
    }

    /** One block of four words, from RAM to the SPU's transfer address. */
    private fun MipsProgram.uploadSample(sample: Int, dmaChannel: Int) {
        storeWord(dmaChannel, sample, S1)
        storeWord(dmaChannel + 4, 0x00010004, S1)
        storeWord(dmaChannel + 8, 0x01000201, S1)
    }

    /** A version-1 PSF: a PS-X EXE as its compressed program. */
    private fun psf1File(program: MipsProgram, entry: Int, region: String): ByteArray {
        val code = program.bytes()
        val exe = ByteBuffer.allocate(EXE_HEADER_SIZE + code.size).order(ByteOrder.LITTLE_ENDIAN)
        exe.put("PS-X EXE".toByteArray(Charsets.US_ASCII))
        exe.putInt(0x10, entry)
        exe.putInt(0x18, PSF1_BASE)
        exe.putInt(0x1C, code.size)
        exe.putInt(0x30, 0x1F0000) // stack
        region.toByteArray(Charsets.US_ASCII).copyInto(exe.array(), 0x71)
        code.copyInto(exe.array(), EXE_HEADER_SIZE)
        return psfFile(version = 1, reserved = ByteArray(0), program = deflate(exe.array()))
    }

    /** A version-2 PSF: a directory of one file, in one compressed block, as its reserved area. */
    private fun psf2File(name: String, contents: ByteArray): ByteArray {
        val block = deflate(contents)
        val reserved = ByteBuffer.allocate(56 + block.size).order(ByteOrder.LITTLE_ENDIAN)
        reserved.putInt(1)
        reserved.put(name.toByteArray(Charsets.US_ASCII).copyOf(36))
        reserved.putInt(52).putInt(contents.size).putInt(contents.size) // block table, size, block size
        reserved.putInt(block.size).put(block)
        return psfFile(version = 2, reserved = reserved.array(), program = ByteArray(0))
    }

    private fun psfFile(version: Int, reserved: ByteArray, program: ByteArray): ByteArray =
        ByteBuffer.allocate(16 + reserved.size + program.size).order(ByteOrder.LITTLE_ENDIAN)
            .put("PSF".toByteArray(Charsets.US_ASCII)).put(version.toByte())
            .putInt(reserved.size)
            .putInt(program.size)
            .putInt(CRC32().apply { update(program) }.value.toInt())
            .put(reserved)
            .put(program)
            .array()

    /** An IOP module of one section, linked for the address the emulated kernel loads it at. */
    private fun elf(program: MipsProgram, entry: Int): ByteArray {
        val code = program.bytes()
        val file = ByteBuffer.allocate(ELF_CODE + code.size).order(ByteOrder.LITTLE_ENDIAN)
        file.putInt(0x464C457F) // "\u007FELF"
        file.putInt(24, entry - PSF2_BASE)
        file.putInt(32, ELF_HEADER_SIZE) // the section table's offset
        file.putShort(46, 40) // its entry size and count
        file.putShort(48, 1)
        file.putInt(ELF_HEADER_SIZE + 4, 1) // PROGBITS
        file.putInt(ELF_HEADER_SIZE + 16, ELF_CODE)
        file.putInt(ELF_HEADER_SIZE + 20, code.size)
        code.copyInto(file.array(), ELF_CODE)
        return file.array()
    }

    private fun deflate(bytes: ByteArray): ByteArray = ByteArrayOutputStream().also { out ->
        DeflaterOutputStream(out).use { it.write(bytes) }
    }.toByteArray()

    /** One ADPCM block, half high and half low, that loops to itself. */
    private val SAMPLE = listOf(0x77770700, 0x77777777, 0x99997777.toInt(), 0x99999999.toInt())

    /** Voices of [psf1Random]. */
    private const val RANDOM_VOICES = 6

    private const val CORRUPT_ARCHIVE_SIZE = 128
    private const val PSF1_BASE = 0x10000
    private const val PSF2_BASE = 0x23F00
    private const val EXE_HEADER_SIZE = 0x800
    private const val ELF_HEADER_SIZE = 52
    private const val ELF_CODE = ELF_HEADER_SIZE + 40

    private const val IO_HIGH = 0x1F80
    private const val SPU2_HIGH = 0x1F90
    private const val CORE1 = 0x400
    private const val SPU_SAMPLE_ADDRESS = 0x5000
    private const val SPU_ON = 0xC000
    private const val VOLUME = 0x3FFF
    private const val FULL_SUSTAIN = 0x000F

    private const val BIOS_RAND = 0x2F
    private const val BIOS_SRAND = 0x30
    private const val BIOS_OPEN_EVENT = 0x08
    private const val BIOS_ENABLE_EVENT = 0x0C
}

/** A minimal MIPS assembler for code loaded at [base]. Every jump gets a delay slot. */
private class MipsProgram(private val base: Int) {
    private val words = mutableListOf<Int>()

    /** The address of the next word. */
    val here: Int get() = base + words.size * 4

    fun bytes(): ByteArray = ByteBuffer.allocate(words.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        .also { buffer -> words.forEach(buffer::putInt) }
        .array()

    /** Places [values] here and returns their address. */
    fun data(values: List<Int>): Int = here.also { words += values }

    fun lui(rt: Int, value: Int) = immediate(0x0F, 0, rt, value)
    fun addiu(rt: Int, rs: Int, value: Int) = immediate(0x09, rs, rt, value)
    fun andi(rt: Int, rs: Int, value: Int) = immediate(0x0C, rs, rt, value)
    fun lw(rt: Int, offset: Int, rs: Int) = immediate(0x23, rs, rt, offset)
    fun sh(rt: Int, offset: Int, rs: Int) = immediate(0x29, rs, rt, offset)
    fun sw(rt: Int, offset: Int, rs: Int) = immediate(0x2B, rs, rt, offset)
    fun addu(rd: Int, rs: Int, rt: Int) = register(rd, rs, rt, 0x21)
    fun and(rd: Int, rs: Int, rt: Int) = register(rd, rs, rt, 0x24)
    fun move(rd: Int, rs: Int) = addu(rd, rs, 0)

    fun syscall() {
        words += 0x0C
    }

    fun li(rt: Int, value: Int) {
        lui(rt, value ushr 16)
        immediate(0x0D, rt, rt, value) // ori
    }

    fun storeHalf(offset: Int, value: Int, rs: Int) {
        li(T0, value)
        sh(T0, offset, rs)
    }

    fun storeWord(offset: Int, value: Int, rs: Int) {
        li(T0, value)
        sw(T0, offset, rs)
    }

    fun jr(rs: Int, delaySlot: Int = 0) {
        words += (rs shl 21) or 0x08
        words += delaySlot
    }

    fun jump(target: Int) = jumpTo(0x02, target)

    fun call(target: Int) = jumpTo(0x03, target)

    fun bne(rs: Int, rt: Int, target: Int) {
        immediate(0x05, rs, rt, (target - here - 4) / 4)
        words += 0
    }

    /** Calls [function] of the BIOS table at [vector]. */
    fun biosCall(vector: Int, function: Int) {
        li(T1, function)
        call(vector)
    }

    private fun jumpTo(opcode: Int, target: Int) {
        words += (opcode shl 26) or ((target and 0x0FFFFFFF) ushr 2)
        words += 0
    }

    private fun immediate(opcode: Int, rs: Int, rt: Int, value: Int) {
        words += (opcode shl 26) or (rs shl 21) or (rt shl 16) or (value and 0xFFFF)
    }

    private fun register(rd: Int, rs: Int, rt: Int, function: Int) {
        words += (rs shl 21) or (rt shl 16) or (rd shl 11) or function
    }

    companion object {
        fun addiuWord(rt: Int, rs: Int, value: Int): Int = (0x09 shl 26) or (rs shl 21) or (rt shl 16) or value
    }
}

private const val V0 = 2
private const val A0 = 4
private const val A1 = 5
private const val A2 = 6
private const val A3 = 7
private const val T0 = 8
private const val T1 = 9
private const val S0 = 16
private const val S1 = 17
private const val S2 = 18
private const val RA = 31
