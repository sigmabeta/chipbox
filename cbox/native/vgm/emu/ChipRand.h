#ifndef __EMU_CHIPRAND_H__
#define __EMU_CHIPRAND_H__

// Chipbox addition: random numbers that belong to one chip. libc's rand() is a single sequence for
// the whole process, so what a chip got from it depended on every other chip and emulator.
// This is the "minimal standard" generator, with the same range as a 31-bit rand().

#include "../common_def.h"

#define CHIPRAND_SEED	1

INLINE UINT32 ChipRand(UINT32* state)
{
	*state = (UINT32)((UINT64)*state * 16807 % 0x7FFFFFFF);
	return *state;
}

#endif	// __EMU_CHIPRAND_H__
