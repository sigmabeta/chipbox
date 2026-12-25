package net.sigmabeta.chipbox.abrender

import net.sigmabeta.chipbox.player.emulators.ssf.SsfEmulator
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * Pins the SSF/DSF ARM7 core's data-processing and addressing shifts at and above 32 bits.
 *
 * The core stores a shift amount above 31 in a `uint8` and used to shift a 32-bit value by it,
 * which is undefined in C. On x86-64 and arm64 the hardware masks the count to five bits, so LSL
 * and LSR by 32 returned the operand unchanged instead of zero, ASR by 32 returned the operand
 * instead of sign extension, and shifts by 33 or 255 wrapped on. Rotates by zero also shifted by
 * 32 in the other direction; those results happened to be right.
 *
 * The test drives real encoded instruction words through the ARM decoder via the test-only
 * `executeArmForTest` seam in the ssf library, checking the destination register and, for the S
 * forms, the N, Z, C and V flags.
 */
class SsfArmShiftTest {
    @Before
    fun setUp() {
        SsfEmulator.loadNativeLib()
    }

    @Test
    fun `register shifts by 31, 32, 33, 255 and 0 follow ARM7 rules`() {
        for (operand in OPERANDS) {
            for (type in listOf(LSL, LSR, ASR)) {
                assertRegisterShiftCases(type, operand)
            }
        }
    }

    private fun assertRegisterShiftCases(type: Int, operand: Int) {
        for ((amount, initialCarry) in REGISTER_CASES) {
            assertRegisterShift(type, operand, amount, S_FORM, initialCarry)
            assertRegisterShift(type, operand, amount, NO_S_FORM, initialCarry)
        }
    }

    @Test
    fun `LSR 32 and ASR 32 immediate follow ARM7 rules`() {
        for (operand in OPERANDS) {
            for (type in listOf(LSR, ASR)) {
                assertImmediateShift(type, operand, S_FORM)
                assertImmediateShift(type, operand, NO_S_FORM)
            }
        }
    }

    @Test
    fun `ROR by 0 and by 32 follow ARM7 rules`() {
        for (operand in OPERANDS) {
            for (initialCarry in listOf(0, 1)) {
                assertRegisterShift(ROR, operand, 0, S_FORM, initialCarry)
                assertRegisterShift(ROR, operand, 0, NO_S_FORM, initialCarry)
            }
            assertRegisterShift(ROR, operand, 32, S_FORM, 0)
            assertRegisterShift(ROR, operand, 32, NO_S_FORM, 0)
        }
    }

    @Test
    fun `immediate operand rotate by 0 returns the operand unchanged`() {
        val result = runArm(intArrayOf(MOV_IMMEDIATE or 0xAB), registers = IntArray(16), cpsr = CPSR_BASE)
        assertEquals(0xAB, result.registers[0])
        assertEquals(CPSR_BASE, result.cpsr)
    }

    @Test
    fun `MSR immediate rotate by 0 clears the flags field`() {
        val result = runArm(
            instructions = intArrayOf(MSR_CPSR_F_IMMEDIATE),
            registers = IntArray(16),
            cpsr = CPSR_BASE or (0xF shl N_POS),
        )
        assertEquals(MODE_SYSTEM, result.cpsr)
    }

    @Test
    fun `LDR with an LSR 32 register offset uses a zero offset`() {
        // LDR r0, [r1, r2, LSR #32] with r1 = 0x40. The word at 0x40 differs from the one at
        // 0x140, where an unmasked LSR by 32 would point for a positive 0x100 offset or a
        // negative 0xFFFFFF00 offset.
        for (offsetValue in listOf(0x100, 0xFFFFFF00.toInt())) {
            val memory = IntArray(MEMORY_WORDS)
            memory[0] = LDR_R0_R1_R2_LSR_32
            memory[BASE_ADDRESS / 4] = 0x11111111
            memory[(BASE_ADDRESS + 0x100) / 4] = 0x22222222
            val registers = IntArray(16).also {
                it[1] = BASE_ADDRESS
                it[2] = offsetValue
            }
            val cpsr = executeArmForTest(memory, registers, CPSR_BASE)
            assertEquals("offset 0x${offsetValue.toUInt().toString(16)}", 0x11111111, registers[0])
            assertEquals(BASE_ADDRESS, registers[1])
            assertEquals(CPSR_BASE, cpsr)
        }
    }

    private fun assertRegisterShift(
        type: Int,
        operand: Int,
        amount: Int,
        sForm: Boolean,
        initialCarry: Int,
    ) {
        val registers = IntArray(16).also {
            it[1] = operand
            it[2] = amount
        }
        val cpsr = CPSR_BASE or (initialCarry shl C_POS)
        val instruction = MOV_REGISTER_BASE or
            (if (sForm) S_BIT else 0) or
            (SHIFT_REGISTER shl 8) or
            (type shl 5) or
            (1 shl 4) or
            OPERAND_REGISTER
        val shiftName = SHIFT_NAMES[type]
        val sSuffix = if (sForm) "S " else ""
        val label = "$shiftName ${sSuffix}operand=0x${operand.toUInt().toString(16)} amount=$amount"
        assertShift(
            label = label,
            instruction = instruction,
            registers = registers,
            cpsr = cpsr,
            sForm = sForm,
            expected = expectedShift(type, operand, amount),
            initialCarry = initialCarry,
        )
    }

    private fun assertImmediateShift(type: Int, operand: Int, sForm: Boolean) {
        val registers = IntArray(16).also { it[1] = operand }
        val cpsr = CPSR_BASE
        // Shift amount 0 with LSR or ASR encodes LSR #32 / ASR #32.
        val instruction = MOV_REGISTER_BASE or
            (if (sForm) S_BIT else 0) or
            (type shl 5) or
            OPERAND_REGISTER
        assertShift(
            label = "${SHIFT_NAMES[type]} #32 ${if (sForm) "S " else ""}operand=0x${operand.toUInt().toString(16)}",
            instruction = instruction,
            registers = registers,
            cpsr = cpsr,
            sForm = sForm,
            expected = expectedShift(type, operand, 32),
            initialCarry = 0,
        )
    }

    private fun assertShift(
        label: String,
        instruction: Int,
        registers: IntArray,
        cpsr: Int,
        sForm: Boolean,
        expected: ShiftResult,
        initialCarry: Int,
    ) {
        val result = runArm(intArrayOf(instruction), registers, cpsr)
        assertEquals("$label result", expected.result, result.registers[0])
        if (!sForm) {
            assertEquals("$label CPSR must be unchanged", cpsr, result.cpsr)
        } else {
            val carry = expected.carry ?: initialCarry
            val expectedFlags = flagsFor(expected.result) or (carry shl C_POS)
            val expectedCpsr = MODE_SYSTEM or V_FLAG or expectedFlags
            assertEquals("$label CPSR", expectedCpsr, result.cpsr)
        }
    }

    private fun runArm(
        instructions: IntArray,
        registers: IntArray,
        cpsr: Int = CPSR_BASE,
    ): ArmResult {
        val memory = IntArray(MEMORY_WORDS)
        instructions.copyInto(memory)
        val finalCpsr = executeArmForTest(memory, registers, cpsr)
        return ArmResult(registers, finalCpsr)
    }

    /** ARM7 result and carry out for a data-processing shift; carry `null` means unchanged. */
    private fun expectedShift(type: Int, value: Int, amount: Int): ShiftResult {
        val operand = value.toUInt()
        if (amount == 0) return ShiftResult(value, carry = null)
        return when (type) {
            LSL -> when {
                amount > 32 -> ShiftResult(0, 0)

                amount == 32 -> ShiftResult(0, (operand and 1u).toInt())

                else -> ShiftResult(
                    (operand shl amount).toInt(),
                    ((operand shr (32 - amount)) and 1u).toInt(),
                )
            }

            LSR -> when {
                amount > 32 -> ShiftResult(0, 0)

                amount == 32 -> ShiftResult(0, (operand shr 31).toInt())

                else -> ShiftResult(
                    (operand shr amount).toInt(),
                    ((operand shr (amount - 1)) and 1u).toInt(),
                )
            }

            ASR -> when {
                amount >= 32 -> ShiftResult(if (value < 0) -1 else 0, (operand shr 31).toInt())

                else -> ShiftResult(
                    value shr amount,
                    ((operand shr (amount - 1)) and 1u).toInt(),
                )
            }

            ROR -> {
                val rotate = amount and 31
                if (rotate == 0) {
                    ShiftResult(value, (operand shr 31).toInt())
                } else {
                    ShiftResult(
                        ((operand shr rotate) or (operand shl (32 - rotate))).toInt(),
                        ((operand shr (rotate - 1)) and 1u).toInt(),
                    )
                }
            }

            else -> error("unexpected shift type $type")
        }
    }

    private fun flagsFor(result: Int): Int {
        val negative = if (result < 0) N_FLAG else 0
        val zero = if (result == 0) Z_FLAG else 0
        return negative or zero
    }

    private data class ShiftResult(val result: Int, val carry: Int?)

    private class ArmResult(val registers: IntArray, val cpsr: Int)

    private external fun executeArmForTest(
        memory: IntArray,
        registers: IntArray,
        cpsr: Int,
    ): Int

    private companion object {
        const val MEMORY_WORDS = 128
        const val BASE_ADDRESS = 0x40

        const val LSL = 0
        const val LSR = 1
        const val ASR = 2
        const val ROR = 3
        val SHIFT_NAMES = listOf("LSL", "LSR", "ASR", "ROR")

        const val OPERAND_REGISTER = 1
        const val SHIFT_REGISTER = 2
        const val S_BIT = 0x00100000
        val MOV_REGISTER_BASE = 0xE1A00000.toInt()
        val MOV_IMMEDIATE = 0xE3A00000.toInt()
        val MSR_CPSR_F_IMMEDIATE = 0xE328F000.toInt()
        val LDR_R0_R1_R2_LSR_32 = 0xE7910022.toInt()

        const val S_FORM = true
        const val NO_S_FORM = false

        const val N_POS = 31
        const val Z_POS = 30
        const val C_POS = 29
        const val V_POS = 28
        const val N_FLAG = 1 shl N_POS
        const val Z_FLAG = 1 shl Z_POS
        const val V_FLAG = 1 shl V_POS
        const val MODE_SYSTEM = 0x1F
        const val CPSR_BASE = MODE_SYSTEM or V_FLAG

        val OPERANDS = listOf(0x2468ACE1, 0xA5A5A5A5.toInt())
        val REGISTER_CASES = listOf(0 to 0, 0 to 1, 31 to 0, 32 to 0, 33 to 0, 255 to 0)
    }
}
