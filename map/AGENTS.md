# ToggCompanion System Map — Edit Graph Catalog

Walkable edit graph over `:app` (phone) and `:wear` (Galaxy Watch). The Java/XML/Gradle tree remains the sole source of truth; cards cite `path:line` and name first-order edit waterfalls.

## Where to go in `map/`

| Shelf | Entry | Use when |
|---|---|---|
| Walk rules & universes | [CONTEXT.md](CONTEXT.md) | Checking `live` vs. `leftover` vs. `ghost` boundaries before editing |
| Change-impact index | [effects/CONTEXT.md](effects/CONTEXT.md) | Planning an edit: which cards to open first and what external callers hit the tree |
| Nouns (types & modules) | [objects/CONTEXT.md](objects/CONTEXT.md) | Looking up an owning class, storage store, UI surface, or external client |
| Verbs (runtime flows) | [processes/CONTEXT.md](processes/CONTEXT.md) | Tracing multi-class movements (auth/telemetry, BLE session, route share, exports, Wear sync) |
| Schema & templates | [_meta/schema.md](_meta/schema.md) | Adding or re-verifying an object or process card from `_templates/` |

## Name collisions (product language vs. code)

| Product / UI term | Code name (`live`) | Easy-to-confuse non-match |
|---|---|---|
| **Smart Access / Dijital Anahtar (BLE)** | `SmartAccessKeyStore`, `SmartAccessCertificate`, `SmartAccessProtocol`, `SmartAccessSession`, `VehicleBleManager` | `DigitalKey` / `DigitalKeyManager` (`leftover` local preference gate for UI/Wear, **not** the ECDSA BLE session key) |
| **Smart Access Hesabı (Paylaşılan / Guest)** | `SmartAccessAccountStorage`, `SmartAccessInvitationClient` | `ToggAuthManager` + `SecureTokenStorage` (main telemetry/route Togg ID session; guest BLE account is stored separately) |
| **Akıllı Cihazıma Aktar / Yol Tarifi** | `DirectionsPage`, `VehicleRouteDialog`, `GezRouteBridge`, `TvaApiClient` (`Companions` / `PlannedJourneys`) | `TrumoreBridge` (`leftover` superapp `ACTION_VIEW` launcher; direct route transfer uses TVA Cloud HTTP, **never** BLE) |
| **Bulut ABRP & "Sürüş Aktif"** | `backend/src/integrations/abrp-sender.ts`, `DriveWatchSyncJobService` (`8206`), `CarBluetoothConnectionReceiver` (explicit paired MAC) | Retired `AbrpSyncService` / `AbrpSyncEngine` / `AbrpClient` / `AbrpActivity` / `AbrpJobService` (`ghost`) |
| **Kilometre Paylaşımı (Google Drive)** | `OdometerExport`, `OdometerExportStore`, `OdometerExportJobService`, `OdometerExportActivity` | Storage Access Framework single-JSON document write — **not** a Google Drive REST/OAuth client |
| **Uzaktan İklimlendirme (TVA gRPC)** | `TvaClimateGrpcClient`, `ClimateControlStatus`, `ClimateProtoCodec` (live on phone & Wear relay) | **Buğu Çözme / Sürüş Modu / e-Motor Durdur** (`ghost` stubs that reject because no verified wire fields exist) |
