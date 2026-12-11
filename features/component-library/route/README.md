# `:features:component-libraryoute`

> The `@Serializable` `ComponentLibrary` route key, and nothing else.

Split out of `:features:/Users/sigma/projects/sage-apps/chipbox/component-librarypi` because that module's State type reaches Compose and
Coil. Coil's JS module initialises eagerly and imports Skiko's browser-only runtime, so any Node test
executable with Coil on its graph fails at import (`Cannot find module './js-reexport-symbols.mjs'`).

## Why depend on this module

Only `:cbox:common:webroutes` (and other code that must stay Compose/Coil-free) should depend on it
directly. Everything else depends on `:features:/Users/sigma/projects/sage-apps/chipbox/component-librarypi`, which re-exports it.

## Module facts

- **Plugin:** `chipbox.feature.api`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain`
- **Dependencies:** none beyond the convention plugin's `kotlinx.serialization`. Keep it that way.
