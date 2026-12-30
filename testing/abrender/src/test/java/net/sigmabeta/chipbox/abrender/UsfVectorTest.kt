package net.sigmabeta.chipbox.abrender

import kotlin.random.Random
import net.sigmabeta.chipbox.player.emulators.usf.UsfEmulator
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * Compares the USF core's NEON code for each RSP vector instruction with the scalar code, which every
 * other CPU runs. The registers, the accumulator and all the flags must come out the same, or a song
 * could sound different on ARM.
 *
 * On a host that isn't ARM both sides are the scalar code, so this can only fail on an arm64 host.
 *
 * The destination is never a source as well: the scalar VMULF and VSUBC loops read their first source
 * again after writing the destination, so with the same register for both they give another result than
 * the instruction should. The NEON code doesn't.
 */
class UsfVectorTest {
    @Before
    fun setUp() {
        UsfEmulator().loadNativeLib()
    }

    @Test
    fun `every vector instruction matches the scalar code`() {
        val random = Random(SEED)
        val different = (0 until OPCODES).mapNotNull { opcode -> firstDifference(opcode, random) }
        assertEquals(emptyList<String>(), different)
    }

    /** Runs [opcode] on many operands with each element selector. Null if every result matches. */
    private fun firstDifference(opcode: Int, random: Random): String? {
        val instructions = IntArray(CASES) { VECTOR_INSTRUCTION or (it % SELECTORS shl SELECTOR_POS) or opcode }
        val input = ShortArray(CASES * VALUES)
        repeat(CASES) { case -> fillCase(input, case * VALUES, random) }

        val scalar = input.copyOf()
        val native = input.copyOf()
        assertEquals(0, runVectorForTest(true, instructions, scalar))
        assertEquals(0, runVectorForTest(false, instructions, native))

        val index = scalar.indices.firstOrNull { scalar[it] != native[it] } ?: return null
        val start = index - index % VALUES
        val name = PARTS.getOrElse(index % VALUES / LANES) { "divider" }
        return "opcode $opcode, instruction 0x${instructions[index / VALUES].toString(16)}: " +
            "$name[${index % LANES}] is ${native[index]}, not ${scalar[index]}, " +
            "from ${input.slice(start until start + VALUES)}"
    }

    private fun fillCase(values: ShortArray, start: Int, random: Random) {
        for (i in 0 until FLAGS_START) values[start + i] = random.nextOperand()
        for (i in FLAGS_START until DIVIDER_START) values[start + i] = random.nextInt(2).toShort()
        // The divider's input and output are any numbers; whether it holds half of a 32-bit one is 0 or 1.
        for (i in DIVIDER_START until DIVIDER_START + 4) values[start + i] = random.nextInt().toShort()
        values[start + DIVIDER_START + 4] = random.nextInt(2).toShort()

        // Equal, opposite and complementary operands take their own paths in the compare instructions.
        val relation = random.nextInt(8)
        for (i in 0 until LANES) {
            val source = values[start + LANES + i].toInt()
            when (relation) {
                0 -> values[start + 2 * LANES + i] = source.toShort()
                1 -> values[start + 2 * LANES + i] = (-source).toShort()
                2 -> values[start + 2 * LANES + i] = source.inv().toShort()
            }
        }
    }

    private fun Random.nextOperand(): Short = if (nextInt(3) == 0) nextInt().toShort() else EDGES.random(this).toShort()

    private external fun runVectorForTest(scalar: Boolean, instructions: IntArray, values: ShortArray): Int

    private companion object {
        const val SEED = 1
        const val OPCODES = 64
        const val SELECTORS = 16
        const val SELECTOR_POS = 21
        const val CASES = 4000

        /** Register 1 = register 2 op register 3. */
        const val VECTOR_INSTRUCTION = 0x4A000000 or (3 shl 16) or (2 shl 11) or (1 shl 6)

        const val LANES = 8
        val PARTS = listOf("destination", "vs", "vt", "ACC low", "ACC mid", "ACC high") +
            listOf("ne", "co", "clip", "comp", "vce")
        const val FLAGS_START = 6 * LANES
        const val DIVIDER_START = 11 * LANES

        /** All the numbers in one case. Keep in step with `USF_VECTOR_TEST_VALUES`. */
        const val VALUES = DIVIDER_START + 6

        val EDGES = listOf(0, 1, -1, 0x7FFF, -0x8000, 0x4000, -0x4000, 2, -2, 0x7FFE, -0x7FFF, 0x3FFF, 0x4001)
    }
}
