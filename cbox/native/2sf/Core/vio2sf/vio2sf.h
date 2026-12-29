#ifndef VIO2SF_H
#define VIO2SF_H

#ifdef __cplusplus
extern "C" {
#endif

/* One emulated NDS and the song it plays. */
typedef struct xsf_state xsf_state;

/* A state with nothing loaded, or null when out of memory. */
xsf_state *xsf_create(void);

/* Loads a file and its _lib chain in place of whatever was loaded. Returns 0, -1 when the file isn't a
 * valid 2SF, or -2 when out of memory. Calls must not overlap, not even for different states. */
int xsf_start(xsf_state *xsf, const char *filename);

/* Renders stereo frames and returns how many: 0 when nothing is loaded. */
int xsf_gen(xsf_state *xsf, void *pbuffer, unsigned samples);

/* Frees the state and everything it loaded. Null is ignored. */
void xsf_destroy(xsf_state *xsf);

#ifdef __cplusplus
}
#endif

#endif
