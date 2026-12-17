---
type: object
cluster: telemetry-cloud
universe: live
status: verified
verified_at: 2026-12-09
verified_commit: 8f6ae31f
entity: app/src/main/java/com/togg/companion/data/remote/TvaClimateGrpcClient.java
description: HTTP/2 gRPC client and pure-Java Protobuf codec for TVA remote climate status and commands
---

# TvaClimateGrpcClient (`ClimateProtoCodec`, `ClimateControlStatus`)

Authenticated HTTP/2 gRPC client (`TvaClimateGrpcClient`), pure-Java Protobuf + 5-byte gRPC frame codec (`ClimateProtoCodec`), and immutable domain model (`ClimateControlStatus`) for Togg TVA remote climate control (`tva-api.togg.cloud:9443`).

## Why this shape

- Trumore 2.1.25/2.1.26 exposes remote HVAC exclusively over HTTP/2 gRPC (`tr.com.togg.tva.remotecontrol.gRpcRemoteControlService` on `TVA_HOST_URL` port `9443`), not REST JSON or BLE Smart Access.
- `GetClimateControlStatus` is a server-streaming RPC that remains open after pushing the initial `ClimateControlStatusResponse`; reading the first 5-byte length-prefixed frame and cancelling the stream avoids blocking on read timeouts.
- Post-command `GetClimateControlStatus` readback distinguishes immediate vehicle activation (`onSuccess`) from server-queued wakeup (`onAccepted`) without faking physical HVAC execution on gRPC errors.

## Shape

- `TvaClimateGrpcClient` (`app/src/main/java/com/togg/companion/data/remote/TvaClimateGrpcClient.java:35`):
  - Endpoints: `DEFAULT_BASE_URL = "https://tva-api.togg.cloud:9443"` (`:36`), `GET_STATUS_PATH` (`:38`), and `SEND_COMMAND_PATH` (`:39`).
  - Single-flight command lock (`COMMAND_IN_FLIGHT`, `:42`), single-attempt Bearer refresh on HTTP 401 or `grpc-status == 16` (`UNAUTHENTICATED`, `:221, 311`), and explicit Demo Mode simulation (`:192, 267`).
- `ClimateProtoCodec` (`app/src/main/java/com/togg/companion/core/ClimateProtoCodec.java:22`): encodes/decodes 5-byte uncompressed gRPC frames (`frameGrpcMessage`, `readFirstGrpcFrame`), `GetClimateControlRequest`, `ClimateControlCommandRequest` (explicit `HvacInfo.activate` bool + `google.protobuf.FloatValue` `main_temperature` fixed32 `0x0d`), `ClimateControlStatusResponse`, and `CommandResponse`.
- `ClimateControlStatus` (`app/src/main/java/com/togg/companion/core/ClimateControlStatus.java:7`): enforces `16.0°C–30.0°C` bounds in `0.5°C` steps (`RUNTIME_MINUTES = 15`) and `CommandAck.isExplicitFailure()`.

## Connected to

- **owns:** `TvaClimateGrpcClient`, `ClimateProtoCodec`, `ClimateControlStatus`
- **owned-by:** Foreground UI and headless vehicle action entrypoints
- **joins:** [auth-and-local-storage.md](auth-and-local-storage.md) (`SecureTokenStorage` tokens + `climateTargetTemp`, `ToggAuthManager`), [vehicle-telemetry.md](vehicle-telemetry.md) (`withClimate`)
- **looks-like-but-is-not:** [tva-api-client.md](tva-api-client.md) (REST JSON `VehicleInfo` & `Companions` on port 443) and [../smart-access-ble/vehicle-ble-manager.md](../smart-access-ble/vehicle-ble-manager.md) (local BLE GATT does not carry HVAC commands)

## If you change this

- **Hits:** [../surfaces-phone-wear/phone-dashboard.md](../surfaces-phone-wear/phone-dashboard.md) (`TAB_CLIMATE` & quick action `"climate"`), [../surfaces-phone-wear/headless-actions.md](../surfaces-phone-wear/headless-actions.md) (`ACTION_CLIMATE_START` / `ACTION_CLIMATE_STOP`), `ClimateProtoCodecTest`, and `TvaClimateGrpcClientTest`.
- **Does not hit:** [../smart-access-ble/smart-access-protocol-session.md](../smart-access-ble/smart-access-protocol-session.md) BLE packet framing.

## Surfaces

| Surface | Role |
|---|---|
| `MainActivity` (`TAB_CLIMATE` & Quick Actions) | Adjusts `16.0°C–30.0°C` target, polls `fetchStatus`, and sends start/stop/update commands |
| `ToggActionActivity` & `ToggActionReceiver` | Executes `ACTION_CLIMATE_START` and `ACTION_CLIMATE_STOP` shortcuts and automation broadcasts |
| `ClimateProtoCodecTest` & `TvaClimateGrpcClientTest` | Verifies Protobuf wire bytes, multi-frame gRPC stream read, readback confirmation, and error handling |

## See

- Source: [TvaClimateGrpcClient.java](../../../app/src/main/java/com/togg/companion/data/remote/TvaClimateGrpcClient.java)
- Reference: [remote-climate-and-telemetry.md](../../../_shared/features/remote-climate-and-telemetry.md)
