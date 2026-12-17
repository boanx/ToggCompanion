# ToggCompanion — ICM Workspace Catalog

Native Android phone (`:app`) and Samsung Galaxy Watch Wear OS (`:wear`) companion ecosystem for Togg T10X/T10F vehicles, mapped as an ICM **System Map** over a standard multi-module Gradle codebase.

## Where things live

| Path | Role | What it holds |
|---|---|---|
| [map/AGENTS.md](map/AGENTS.md) | System map (L0) | Edit graph: code nouns (`objects/`), runtime flows (`processes/`), and change waterfalls (`effects/`) |
| [_shared/CONTEXT.md](_shared/CONTEXT.md) | Factory reference | Transport invariants, OLED design, Trumore APK protocol evidence, feature specs, and release records |
| `app/` | Source of truth | Phone Android app (`com.togg.companion`, Java 17, `minSdk 26` / `compileSdk 36`) |
| `wear/` | Source of truth | Wear OS watch app & Tile (`com.togg.companion`, namespace `com.togg.companion.wear`, `minSdk 30`) |
| `_tools/` | ICM scripts | `links.py` (link/input audit), `index.py` (`_index.md` generator), `viz.py` (interactive graph) |
| `_archive/` | Archive | Superseded historical documents kept out of active context |

> **Why `:app` and `:wear` are unnumbered:** Android Gradle requires standard module roots (`settings.gradle.kts` includes `:app` and `:wear`); `map/` indexes them without moving source files.

## Route by task

| If you need to... | Open first | Then |
|---|---|---|
| Understand a class, feature, or what a code change hits | [map/AGENTS.md](map/AGENTS.md) | [map/effects/CONTEXT.md](map/effects/CONTEXT.md) or the target cluster `_index.md` |
| Check transport boundaries (BLE vs. TVA Cloud vs. Trumore Bridge) | [_shared/architecture/channels-and-invariants.md](_shared/architecture/channels-and-invariants.md) | Relevant protocol doc in [_shared/protocols/_index.md](_shared/protocols/_index.md) |
| Run unit tests, lint, or verify Wear OS pairing boundaries | [_shared/setup-and-verification.md](_shared/setup-and-verification.md) | Run `./gradlew testDebugUnitTest` |
| Check current release deliverables and known hardware limits | [_shared/releases/release-1.1-2026-11-18.md](_shared/releases/release-1.1-2026-11-18.md) | [README.md](README.md) |
| Validate markdown links and regenerate shelf indexes | `_tools/links.py` and `_tools/index.py` | Fix any broken relative link before finishing |
