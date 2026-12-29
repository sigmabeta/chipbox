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
 * It also pins the carry out of an immediate operand's rotate for logical S instructions (AND,
 * EOR, TST, TEQ, ORR, MOV, BIC, MVN): a non-zero rotate sets C to bit 31 of the rotated constant,
 * a zero rotate leaves C unchanged, and non-S forms leave the CPSR unchanged. Arithmetic
 * instructions with a rotated constant keep using the old C (ADCS, SBCS, RSCS).
 *
 * The test drives real encoded instruction words through the ARM decoder via the test-only
 * `executeArmForTest` seam in the ssf library, checking the destination register and, for the S
 * forms, the N, Z, C and V flags.
 */
class SsfArmShiftTest {
    @Before
    fun setUp() {
        SsfEmulator().loadNativeLib()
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
    fun `logical S instructions with a rotated immediate take carry from bit 31`() {
        for (opcode in LOGICAL_OPCODES) {
            for (constant in ROTATED_CONSTANTS) {
                assertLogicalCases(opcode, S_FORM, constant) { constant.carryOut }
            }
        }
    }

    @Test
    fun `logical S instructions with a zero rotate leave carry unchanged`() {
        for (opcode in LOGICAL_OPCODES) {
            assertLogicalCases(opcode, S_FORM, ZERO_ROTATE) { it }
        }
    }

    @Test
    fun `logical instructions without S leave CPSR unchanged with a rotated immediate`() {
        for (opcode in NON_S_LOGICAL_OPCODES) {
            for (constant in ROTATED_CONSTANTS) {
                assertLogicalCases(opcode, NO_S_FORM, constant) { null }
            }
        }
    }

    @Test
    fun `ADCS SBCS and RSCS with a rotated immediate use the old carry as input`() {
        for (opcode in ARITHMETIC_WITH_CARRY_OPCODES) {
            for (constant in ROTATED_CONSTANTS) {
                for (initialCarry in CARRY_VALUES) {
                    val registers = IntArray(16).also {
                        it[1] = ARITHMETIC_OPERAND
                        it[0] = SENTINEL
                    }
                    val cpsr = CPSR_BASE or (initialCarry shl C_POS)
                    val instruction = encodeDataImmediate(
                        opcode = opcode,
                        sForm = S_FORM,
                        rotate = constant.rotate,
                        immediate = constant.immediate,
                    )
                    val label = "${OPCODE_NAMES.getValue(opcode)}S rotate=${constant.rotate} " +
                        "imm=0x${constant.immediate.toString(16)} carry=$initialCarry"
                    val result = runArm(intArrayOf(instruction), registers, cpsr)
                    val expected = expectedArithmetic(
                        opcode = opcode,
                        operand1 = ARITHMETIC_OPERAND,
                        operand2 = constant.value,
                        carryIn = initialCarry,
                    )
                    assertEquals("$label result", expected.result, result.registers[0])
                    assertEquals("$label CPSR", expected.cpsr, result.cpsr)
                }
            }
        }
    }

    private fun assertLogicalCases(
        opcode: Int,
        sForm: Boolean,
        constant: RotatedImmediate,
        expectedCarry: (Int) -> Int?,
    ) {
        for (operand in LOGICAL_OPERANDS) {
            for (initialCarry in CARRY_VALUES) {
                assertLogicalImmediate(
                    opcode = opcode,
                    sForm = sForm,
                    constant = constant,
                    operand = operand,
                    initialCarry = initialCarry,
                    expectedCarry = expectedCarry(initialCarry),
                )
            }
        }
    }

    private fun assertLogicalImmediate(
        opcode: Int,
        sForm: Boolean,
        constant: RotatedImmediate,
        operand: Int,
        initialCarry: Int,
        expectedCarry: Int?,
    ) {
        val registers = IntArray(16).also {
            it[1] = operand
            it[0] = SENTINEL
        }
        val cpsr = CPSR_BASE or (initialCarry shl C_POS)
        val instruction = encodeDataImmediate(
            opcode = opcode,
            sForm = sForm,
            rotate = constant.rotate,
            immediate = constant.immediate,
        )
        val label = "${OPCODE_NAMES.getValue(opcode)}${if (sForm) "S" else ""} " +
            "rotate=${constant.rotate} imm=0x${constant.immediate.toString(16)} " +
            "operand=0x${operand.toUInt().toString(16)} carry=$initialCarry"
        val result = runArm(intArrayOf(instruction), registers, cpsr)
        val expectedValue = logicalResult(opcode, operand, constant.value)
        val expectedRd = if (opcode == OP_TST || opcode == OP_TEQ) SENTINEL else expectedValue
        assertEquals("$label result", expectedRd, result.registers[0])
        if (!sForm) {
            assertEquals("$label CPSR must be unchanged", cpsr, result.cpsr)
        } else {
            val carry = expectedCarry ?: initialCarry
            val expectedFlags = flagsFor(expectedValue) or (carry shl C_POS)
            val expectedCpsr = CPSR_BASE or expectedFlags
            assertEquals("$label CPSR", expectedCpsr, result.cpsr)
        }
    }

    private fun encodeDataImmediate(
        opcode: Int,
        sForm: Boolean,
        rotate: Int,
        immediate: Int,
    ): Int = DATA_PROCESSING_IMMEDIATE or
        (opcode shl 21) or
        (if (sForm) S_BIT else 0) or
        (1 shl 16) or
        (rotate shl 8) or
        immediate

    private fun logicalResult(opcode: Int, operand1: Int, operand2: Int): Int = when (opcode) {
        OP_AND, OP_TST -> operand1 and operand2
        OP_EOR, OP_TEQ -> operand1 xor operand2
        OP_ORR -> operand1 or operand2
        OP_MOV -> operand2
        OP_BIC -> operand1 and operand2.inv()
        OP_MVN -> operand2.inv()
        else -> error("unexpected logical opcode $opcode")
    }

    /** ARM7 result and CPSR for ADCS, SBCS or RSCS with an immediate operand. */
    private fun expectedArithmetic(
        opcode: Int,
        operand1: Int,
        operand2: Int,
        carryIn: Int,
    ): ArithmeticResult {
        val a = operand1.toLong() and 0xFFFFFFFFL
        val b = operand2.toLong() and 0xFFFFFFFFL
        val carry = carryIn.toLong()
        val full: Long
        val overflow: Boolean
        val result: Int
        val carryOut: Int
        when (opcode) {
            OP_ADC -> {
                full = a + b + carry
                result = (full and 0xFFFFFFFFL).toInt()
                carryOut = if (full > 0xFFFFFFFFL) 1 else 0
                overflow = ((operand1 xor result) and (operand2 xor result) and Int.MIN_VALUE) != 0
            }

            OP_SBC -> {
                full = a - b - (1 - carry)
                result = (full and 0xFFFFFFFFL).toInt()
                carryOut = if (full >= 0) 1 else 0
                overflow = ((operand1 xor operand2) and (operand1 xor result) and Int.MIN_VALUE) != 0
            }

            OP_RSC -> {
                full = b - a - (1 - carry)
                result = (full and 0xFFFFFFFFL).toInt()
                carryOut = if (full >= 0) 1 else 0
                overflow = ((operand2 xor operand1) and (operand2 xor result) and Int.MIN_VALUE) != 0
            }

            else -> error("unexpected arithmetic opcode $opcode")
        }
        val flags = flagsFor(result) or
            (carryOut shl C_POS) or
            (if (overflow) V_FLAG else 0)
        return ArithmeticResult(result, MODE_SYSTEM or flags)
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

    private data class RotatedImmediate(
        val rotate: Int,
        val immediate: Int,
        val value: Int,
        val carryOut: Int,
    )

    private data class ArithmeticResult(val result: Int, val cpsr: Int)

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
        val DATA_PROCESSING_IMMEDIATE = 0xE2000000.toInt()
        val MSR_CPSR_F_IMMEDIATE = 0xE328F000.toInt()
        val LDR_R0_R1_R2_LSR_32 = 0xE7910022.toInt()

        const val OP_AND = 0
        const val OP_EOR = 1
        const val OP_ADC = 5
        const val OP_SBC = 6
        const val OP_RSC = 7
        const val OP_TST = 8
        const val OP_TEQ = 9
        const val OP_ORR = 12
        const val OP_MOV = 13
        const val OP_BIC = 14
        const val OP_MVN = 15
        val LOGICAL_OPCODES = listOf(OP_AND, OP_EOR, OP_TST, OP_TEQ, OP_ORR, OP_MOV, OP_BIC, OP_MVN)
        val NON_S_LOGICAL_OPCODES = listOf(OP_AND, OP_EOR, OP_ORR, OP_MOV, OP_BIC, OP_MVN)
        val ARITHMETIC_WITH_CARRY_OPCODES = listOf(OP_ADC, OP_SBC, OP_RSC)
        val OPCODE_NAMES = mapOf(
            OP_AND to "AND",
            OP_EOR to "EOR",
            OP_ADC to "ADC",
            OP_SBC to "SBC",
            OP_RSC to "RSC",
            OP_TST to "TST",
            OP_TEQ to "TEQ",
            OP_ORR to "ORR",
            OP_MOV to "MOV",
            OP_BIC to "BIC",
            OP_MVN to "MVN",
        )

        val ROTATED_CONSTANTS = listOf(
            RotatedImmediate(rotate = 1, immediate = 0x02, value = 0x80000000.toInt(), carryOut = 1),
            RotatedImmediate(rotate = 1, immediate = 0x01, value = 0x40000000, carryOut = 0),
        )
        val ZERO_ROTATE = RotatedImmediate(rotate = 0, immediate = 0x0F, value = 0x0F, carryOut = 0)
        val LOGICAL_OPERANDS = listOf(0xFFFFFFFF.toInt(), 0x0F0F0F0F)
        const val ARITHMETIC_OPERAND = 0x40000000
        const val SENTINEL = 0xDEADBEEF.toInt()
        val CARRY_VALUES = listOf(0, 1)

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
