# Vendored psflib

`psflib.c` and `psf2fs.c` are Christopher Snowhill's **psflib**: the PSF container loader and the PSF2
archive reader. `chipbox_psf_io` beside this directory is ours.

## Local changes kept

- **`psf2fs.c`: memory ownership.**
  - `addarchive` frees only what it built when it fails. The archives added before it still belong to
    the `PSF2FS`, which `psf2fs_delete` frees.
  - `dir_cleanup_free` frees each entry's `offset_table`.
  - A new `SOURCE_FILE` is cleared at once, so that every failure path can free it, and an archive too
    short for its entry count is rejected before anything is allocated.
- **`psf2fs.c`: sizes from the file.** The block count is computed without overflowing and must fit the
  archive, and a block of negative size fails its read.
