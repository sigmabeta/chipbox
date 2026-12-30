#ifndef VECTOR_TEST_H
#define VECTOR_TEST_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Per instruction: registers 1, 2 and 3, the accumulator's low, middle and high parts, the flags ne, co,
 * clip, comp and vce (eight numbers each), then DivIn, DivOut and DPH (two each). */
#define USF_VECTOR_TEST_VALUES 94

/*
 * Runs each RSP vector instruction by itself on its own part of `values`, which it reads and writes, with
 * the scalar code or the code this CPU uses. Returns 0, or -1 without memory for the machine.
 */
int usf_vector_test(int scalar, const uint32_t * instructions, int16_t * values, size_t count);

#ifdef __cplusplus
}
#endif
#endif
