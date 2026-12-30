/*
 * A second copy of the RSP interpreter, built without the NEON branches of vu/, and a way to run one
 * vector instruction through either copy. The scalar branches are the reference: UsfVectorTest checks
 * that the NEON ones give the same registers, accumulator and flags. Host builds only.
 */
#undef ARCH_MIN_ARM_NEON
#define real_run_rsp real_run_rsp_scalar
#define rsp_lle_run_task rsp_lle_run_task_scalar
#define init_rsp_lle init_rsp_lle_scalar
#define SP_DMA_READ SP_DMA_READ_scalar
#define SP_DMA_WRITE SP_DMA_WRITE_scalar
#include "rsp.c"
#undef rsp_lle_run_task
void rsp_lle_run_task(usf_state_t * state); /* the copy that songs use, in rsp.c */

#include "vector_test.h"

/* The parts of the state that a vector instruction can touch, in the order the caller passes them. */
static void copy_values(usf_state_t * state, int16_t * values, int to_state)
{
    int16_t * const parts[] = {
        state->VR[1], state->VR[2], state->VR[3], VACC_L, VACC_M, VACC_H,
        state->ne, state->co, state->clip, state->comp, state->vce,
    };
    size_t i;

    for (i = 0; i < sizeof(parts) / sizeof(parts[0]); i++, values += N)
        memcpy(to_state ? parts[i] : values, to_state ? values : parts[i], N * sizeof(int16_t));
    if (to_state)
    {
        memcpy(&state->DivIn, values, 4);
        memcpy(&state->DivOut, values + 2, 4);
        memcpy(&state->DPH, values + 4, 4);
        return;
    }
    memcpy(values, &state->DivIn, 4);
    memcpy(values + 2, &state->DivOut, 4);
    memcpy(values + 4, &state->DPH, 4);
}

int usf_vector_test(int scalar, const uint32_t * instructions, int16_t * values, size_t count)
{
    unsigned char * block = calloc(1, sizeof(usf_state_t) + 15);
    usf_state_t * state = (usf_state_t *) (((uintptr_t) block + 15) & ~(uintptr_t) 15);
    size_t i;

    if (block == NULL)
        return -1;
    state->DMEM = (unsigned char *) state->g_sp.mem;
    state->IMEM = state->DMEM + 0x1000;
    for (i = 0; i < count; i++, values += USF_VECTOR_TEST_VALUES)
    {
        const uint32_t program[2] = { instructions[i], 015 /* BREAK, which ends the task */ };

        memcpy(state->IMEM, program, sizeof(program));
        state->g_sp.regs2[SP_PC_REG] = 0;
        state->g_sp.regs[SP_STATUS_REG] = 0;
        copy_values(state, values, 1);
        if (scalar)
            rsp_lle_run_task_scalar(state);
        else
            rsp_lle_run_task(state);
        copy_values(state, values, 0);
    }
    free(block);
    return 0;
}
