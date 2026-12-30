#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <zlib.h>

#include "desmume/MMU.h"
#include "desmume/armcpu.h"
#include "desmume/NDSSystem.h"
#include "desmume/SPU.hpp"
#include "desmume/cp15.h"

#include "desmume/state.h"
#include "vio2sf.h"

#include <chipbox_psf_io.h>

/* The largest DS cartridge holds 512 MB. */
#define MAX_IMAGE_SIZE 0x20000000u

struct twosf_loader_state
{
	uint8_t * rom;
	uint8_t * state;
	size_t rom_size;
	size_t state_size;

	int initial_frames;
	int sync_type;
	int clockdown;
	int arm9_clockdown_level;
	int arm7_clockdown_level;
};

struct xsf_state
{
	NDS_state * core;
	struct twosf_loader_state loader;
};

/* A loader failure after ownership moved into the loader state must not leave a
 * dangling pointer/size: the caller's error path frees whatever is still there,
 * so a stale value would be a double free. */
static void twosf_clear_loader_slot(struct twosf_loader_state *loader, int issave)
{
	if (issave)
	{
		loader->state = 0;
		loader->state_size = 0;
	}
	else
	{
		loader->rom = 0;
		loader->rom_size = 0;
	}
}

/* Frees the core exactly once, unmapping the ROM from the MMU (via
 * state_deinit) before the loader state releases the ROM buffer. */
static void twosf_release_core(xsf_state *xsf)
{
	if (xsf->core)
	{
		state_deinit(xsf->core);
		free(xsf->core);
		xsf->core = 0;
	}
}

/* Frees every buffer owned by the loader state. The ROM is mapped into the
 * core for the whole track, so this must only run after the core is gone (or
 * after a failed load that never mapped it). */
static void twosf_release_loader_state(struct twosf_loader_state *state)
{
	if (state->rom)
	{
		free(state->rom);
		state->rom = 0;
	}
	state->rom_size = 0;

	if (state->state)
	{
		free(state->state);
		state->state = 0;
	}
	state->state_size = 0;
}

static int load_twosf_map(struct twosf_loader_state *state, int issave, const unsigned char *udata, unsigned usize)
{
	if (usize < 8) return -1;

	unsigned char *iptr;
	size_t isize;
	unsigned char *xptr;
	unsigned xsize = get_le32(udata + 4);
	unsigned xofs = get_le32(udata + 0);
	/* Bigger than any cartridge; also keeps the sizes below from wrapping, in 32 bits too. */
	if (xsize > MAX_IMAGE_SIZE || xofs > MAX_IMAGE_SIZE - xsize) return -1;
	if (issave)
	{
		iptr = state->state;
		isize = state->state_size;
		state->state = 0;
		state->state_size = 0;
	}
	else
	{
		iptr = state->rom;
		isize = state->rom_size;
		state->rom = 0;
		state->rom_size = 0;
	}
	if (!iptr)
	{
		size_t rsize = xofs + xsize;
		if (!issave)
		{
			rsize -= 1;
			rsize |= rsize >> 1;
			rsize |= rsize >> 2;
			rsize |= rsize >> 4;
			rsize |= rsize >> 8;
			rsize |= rsize >> 16;
			rsize += 1;
		}
		iptr = (unsigned char *) malloc(rsize + 10);
		if (!iptr)
			return -1;
		memset(iptr, 0, rsize + 10);
		isize = rsize;
	}
	else if (isize < xofs + xsize)
	{
		size_t rsize = xofs + xsize;
		if (!issave)
		{
			rsize -= 1;
			rsize |= rsize >> 1;
			rsize |= rsize >> 2;
			rsize |= rsize >> 4;
			rsize |= rsize >> 8;
			rsize |= rsize >> 16;
			rsize += 1;
		}
		xptr = (unsigned char *) realloc(iptr, xofs + rsize + 10);
		if (!xptr)
		{
			/* Ownership had already moved out of the loader state; clear the
			 * slot so the caller's error path cannot free the pointer a second
			 * time, then release the buffer here (exactly once). */
			twosf_clear_loader_slot(state, issave);
			free(iptr);
			return -1;
		}
		iptr = xptr;
		isize = rsize;
	}
	memcpy(iptr + xofs, udata + 8, xsize);
	if (issave)
	{
		state->state = iptr;
		state->state_size = isize;
	}
	else
	{
		state->rom = iptr;
		state->rom_size = isize;
	}
	return 0;
}

static int load_twosf_mapz(struct twosf_loader_state *state, int issave, const unsigned char *zdata, unsigned zsize, unsigned zcrc)
{
	int ret;
	int zerr;
	uLongf usize = 8;
	uLongf rsize = usize;
	unsigned char *udata;
	unsigned char *rdata;

	udata = (unsigned char *) malloc(usize);
	if (!udata)
		return -1;

	while (Z_OK != (zerr = uncompress(udata, &usize, zdata, zsize)))
	{
		if (Z_MEM_ERROR != zerr && Z_BUF_ERROR != zerr)
		{
			free(udata);
			return -1;
		}
		if (usize >= 8)
		{
			usize = get_le32(udata + 4) + 8;
			if (usize < rsize)
			{
				rsize += rsize;
				usize = rsize;
			}
			else
				rsize = usize;
		}
		else
		{
			rsize += rsize;
			usize = rsize;
		}
		rdata = (unsigned char *) realloc(udata, usize);
		if (!rdata)
		{
			free(udata);
			return -1;
		}
		udata = rdata;
	}

	rdata = (unsigned char *) realloc(udata, usize);
	if (!rdata)
	{
		free(udata);
		return -1;
	}

	if (0)
	{
		uLong ccrc = crc32(crc32(0L, Z_NULL, 0), rdata, (uInt) usize);
		if (ccrc != zcrc)
			return -1;
	}

	ret = load_twosf_map(state, issave, rdata, (unsigned) usize);
	free(rdata);
	return ret;
}

static int twosf_loader(void * context, const uint8_t * exe, size_t exe_size,
						const uint8_t * reserved, size_t reserved_size)
{
	struct twosf_loader_state * state = ( struct twosf_loader_state * ) context;

	if ( exe_size >= 8 )
	{
		if ( load_twosf_map(state, 0, exe, (unsigned) exe_size) )
			return -1;
	}

	if ( reserved_size )
	{
		size_t resv_pos = 0;
		if ( reserved_size < 16 )
			return -1;
		while ( resv_pos + 12 < reserved_size )
		{
			unsigned save_size = get_le32(reserved + resv_pos + 4);
			unsigned save_crc = get_le32(reserved + resv_pos + 8);
			size_t remaining = reserved_size - resv_pos - 12;
			if (get_le32(reserved + resv_pos + 0) == 0x45564153)
			{
				if (save_size > remaining)
					return -1;
				if (load_twosf_mapz(state, 1, reserved + resv_pos + 12, save_size, save_crc))
					return -1;
			}
			if (save_size > remaining)
				break;
			resv_pos += 12 + (size_t) save_size;
		}
	}

	return 0;
}

static int twosf_info(void * context, const char * name, const char * value)
{
	struct twosf_loader_state * state = ( struct twosf_loader_state * ) context;
	char * end;

	if ( !strcasecmp(name, "_frames") )
	{
		state->initial_frames = strtoul(value, &end, 10);
	}
	else if ( !strcasecmp(name, "_clockdown") )
	{
		state->clockdown = strtoul(value, &end, 10);
	}
	else if ( !strcasecmp(name, "_vio2sf_sync_type") )
	{
		state->sync_type = strtoul(value, &end, 10);
	}
	else if ( !strcasecmp(name, "_vio2sf_arm9_clockdown_level") )
	{
		state->arm9_clockdown_level = strtoul(value, &end, 10);
	}
	else if ( !strcasecmp(name, "_vio2sf_arm7_clockdown_level") )
	{
		state->arm7_clockdown_level = strtoul(value, &end, 10);
	}

	return 0;
}

xsf_state *xsf_create(void)
{
	return (xsf_state *) calloc(1, sizeof(xsf_state));
}

int xsf_start(xsf_state *xsf, const char *filename)
{
	/* A second start must not overwrite the previous core/buffers. */
	twosf_release_core(xsf);
	twosf_release_loader_state(&xsf->loader);

	xsf->core = ( NDS_state * ) calloc(1, sizeof(NDS_state));
	if (!xsf->core)
		return -2;

	memset( &xsf->loader, 0, sizeof(xsf->loader) );
	xsf->loader.initial_frames = -1;

	int result = psf_load(
			filename,
			&psf_file_system,
			0x24,
			twosf_loader,
			&xsf->loader,
			twosf_info,
			&xsf->loader,
			1,
			0,
			0
	);

	if (result <= 0) {
		twosf_release_loader_state(&xsf->loader);
		twosf_release_core(xsf);

		return -1;
	}

	if (state_init(xsf->core)) {
		state_deinit(xsf->core);
		free(xsf->core);
		xsf->core = 0;
		twosf_release_loader_state(&xsf->loader);

		return -2;
	}

	xsf->core->dwInterpolation = 0;
	xsf->core->dwChannelMute = 0;

	if (!xsf->loader.arm7_clockdown_level) {
		xsf->loader.arm7_clockdown_level = xsf->loader.clockdown;
	}

	if (!xsf->loader.arm9_clockdown_level) {
		xsf->loader.arm9_clockdown_level = xsf->loader.clockdown;
	}

	xsf->core->initial_frames = xsf->loader.initial_frames;
	xsf->core->sync_type = xsf->loader.sync_type;
	xsf->core->arm7_clockdown_level = xsf->loader.arm7_clockdown_level;
	xsf->core->arm9_clockdown_level = xsf->loader.arm9_clockdown_level;

	if (xsf->loader.rom) {
		state_setrom(xsf->core, xsf->loader.rom, (u32) xsf->loader.rom_size);
	}

	state_loadstate(xsf->core, xsf->loader.state, (u32) xsf->loader.state_size );

	/* The core copies what it needs out of the SAVE image during the restore,
	 * so the buffer is not needed for the life of the track. */
	if (xsf->loader.state) {
		free(xsf->loader.state);
		xsf->loader.state = NULL;
		xsf->loader.state_size = 0;
	}

	return 0;
}

int xsf_gen(xsf_state *xsf, void *pbuffer, unsigned samples)
{
	if (!xsf->core)
		return 0;

	state_render(xsf->core, (s16*)pbuffer, samples);

	return samples;
}

void xsf_destroy(xsf_state *xsf)
{
	if (!xsf)
		return;

	twosf_release_core(xsf);
	twosf_release_loader_state(&xsf->loader);
	free(xsf);
}
