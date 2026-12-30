# Vendored vgmstream core: `Core/vgmstream/`

`Core/vgmstream/` is a vendored copy of **vgmstream** (https://github.com/vgmstream/vgmstream,
license in `Core/vgmstream/COPYING`), built with its built-in codecs only.

The chipbox glue around it (`chipbox_vgmstream.cpp`, `chipbox_vgmstream.h`, `kotlin-jni.cpp`,
`Vgmstream_Web.cpp`, `CMakeLists.txt`) is ours and has no upstream counterpart.

### Local changes (do not let an upstream sync clobber these)

- **The exponential ADX scale's shift count is masked** (`src/coding/adx_decoder.c`, `decode_adx`): a
  damaged frame can hold a scale above 12, which makes the count negative. That is undefined, and
  32-bit ARM then gives another answer than x86_64 and arm64. The mask gives theirs.
