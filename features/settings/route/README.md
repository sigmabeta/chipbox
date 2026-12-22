# `:features:settings:route`

> The `@Serializable` `Settings` route key, and nothing else.

Split out of `:features:settings:api` because that module's State and contribution reach Compose and
Coil. Coil's JS module initialises eagerly and imports Skiko's browser-only runtime, so any Node test
executable with Coil on its graph fails at import (`Cannot find module './js-reexport-symbols.mjs'`).

## Why depend on this module

Only `:cbox:common:webroutes` (and other code that must stay Compose/Coil-free) should depend on it
directly. Everything else depends on `:features:settings:api`, which re-exports it.

## Module facts

- **Plugin:** `chipbox.feature.api`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain`
- **Dependencies:** none beyond the convention plugin's `kotlinx.serialization`. Keep it that way.
