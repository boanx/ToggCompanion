# System Map Schema

Closed node types and frontmatter rules for `map/`. Do not invent extra node types or unqueried frontmatter keys.

## Node types

1. **`object`** (`map/objects/<cluster>/<slug>.md`, stamped from `../_templates/object.md`)
   - Represents a durable noun: domain model, parser, storage helper, remote client, BLE engine, Android component, or UI surface cluster.
2. **`process`** (`map/processes/<slug>.md`, stamped from `../_templates/process.md`)
   - Represents a real runtime movement across multiple objects.

## Naming & indexing

- File names use `kebab-case.md`.
- Every cluster folder under `objects/` and `processes/` carries a generated `_index.md` built by `python -I _tools/index.py <folder>`. Never hand-edit `_index.md`.

## Frontmatter fields

### Object cards

```yaml
---
type: object
cluster: telemetry-cloud | smart-access-ble | navigation-integrations | surfaces-phone-wear
universe: live | leftover | ghost
status: stub | verified | stale
verified_at: YYYY-MM-DD
verified_commit: <git-short-sha>
entity: <repo-relative path to primary owning file>
description: <one-line summary surfaced in _index.md>
---
```

### Process cards

```yaml
---
type: process
status: stub | verified | stale
verified_at: YYYY-MM-DD
verified_commit: <git-short-sha>
description: <one-line summary surfaced in _index.md>
consumes: [<relative-path-to-object-card.md>, ...]
produces: [<relative-path-to-object-card.md>, ...]
---
```

Keep `consumes:` and `produces:` on single lines with relative `.md` paths so `_tools/links.py` validates every edge.
