# `:cbox:android:images:api`

> Android placeholder-art plumbing — the `android.graphics` bitmap generator behind the preview art.

Android system glue (`:api`): `BitmapGenerator` paints a seeded gradient `ImageBitmap` with
`android.graphics`, which is what keeps the recorded Paparazzi goldens byte-identical (SAGE's shared
generator draws differently, so chipbox keeps this one). The module is KMP (`sage.kmp`) but
holds only Android code, so it has no common or JS source set.

The Coil logger is not here: use SAGE's `HatchetCoilLogger` (`net.sigmabeta.sage.images.coil`, from
`libs.sage.common.images.coil`).

## Contents

| File | What it is |
| --- | --- |
| `BitmapGenerator.kt` (`androidMain`) | Deterministic placeholder-art generator: seeds a `Random` from a source object's hash and paints a gradient `ImageBitmap`. |

## Using it

```kotlin
// Deterministic placeholder for a model:
val placeholder: ImageBitmap = BitmapGenerator.generateBitmap(game)
```

## Module facts

- **Plugin:** `sage.kmp`
- **Targets:** Android (the plugin also adds a JVM target, which has no sources)
- **Source sets:** `androidMain` (Bitmap)
- **Dependencies:** `androidx.core.ktx`, `jetbrains.compose.ui` (`ImageBitmap`), both `implementation`. Consumers add their own Coil dependencies.
