# Walking the System Map

Read `map/AGENTS.md` first for routing and name collisions, then open `effects/CONTEXT.md` (if planning a change) or a single cluster `_index.md` under `objects/`. Never slurp `objects/` in full: keep one turn's loaded context (entry + hub + target cards) well under 8,000 tokens.

## Universes

| Universe | Meaning in `ToggCompanion` | Rule for editors |
|---|---|---|
| **`live`** | Active production path in `:app` (v1.1) and `:wear` (v1.0). | Implement, test, and cite against these. |
| **`leftover`** | Still compiled and wired for backward compatibility or transitional local gating (`AbrpActivity`, `DigitalKey`/`DigitalKeyManager`, `TrumoreBridge`). | Touch only when compatibility or retirement is explicitly in scope. |
| **`ghost`** | Declared in `AndroidManifest.xml`, enums, or historical docs, but intentionally disabled or unverified (`ACTION_CLIMATE_*`, `ACTION_DEFROST`, `ACTION_DRIVE_MODE_*`, `VehicleCommand.EMOTOR_STOP`, retired `AbrpJobService`). | Do **not** implement fake local state transitions or enable against unverified vehicle frames. |

## Verification baseline

- Baseline commit: `8f6ae31f` (`2026-12-09` audit).
- If a comment or historical doc disagrees with Java/XML source, the code wins and the card states the boundary.
- Every `status: verified` card cites concrete `path:line` anchors and links to its owning source file under `## See`.
