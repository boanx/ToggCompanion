---
type: object
cluster: smart-access-ble
universe: live
status: verified
verified_at: 2026-12-09
verified_commit: 8f6ae31f
entity: app/src/main/java/com/togg/companion/core/SmartAccessKeyStore.java
description: AndroidKeyStore EC P-256 keys, 247-byte certificates, owner/guest TVA clients, and separate guest OAuth store
---

# Smart Access Credentials (`SmartAccessKeyStore`, `SmartAccessCertificate`, Clients & Guest Store)

Cryptographic key store, binary 247-byte Smart Access certificate parser, owner certificate client, shared-key invitation client, and isolated guest account storage.

## Why this shape

- Claiming an **owner** certificate on a second app/device triggers server `OverwriteDetection` (`OWNER_PHONE_CONFLICT`) against the user's primary Trumore digital key. Supporting an **isolated guest Togg ID account** (`SmartAccessAccountStorage` + `SmartAccessInvitationClient` with `PhoneKey` and `isOwnerCertificate=false`) preserves the owner's primary Trumore key while provisioning a real signed certificate for Companion.

## Shape

- `SmartAccessKeyStore` (`app/src/main/java/com/togg/companion/core/SmartAccessKeyStore.java:27`): generates/signs with AndroidKeyStore EC P-256 keys per `(truId, vin)` (`ensureKey`, `:33`; `sign`, `:77`) or guest `PhoneKey` per `truId` (`ensurePhoneKey`, `:37`; `signPhoneKey`, `:81`), converting DER↔raw 64-byte ECDSA signatures (`:132-147`).
- `SmartAccessCertificate` (`app/src/main/java/com/togg/companion/core/SmartAccessCertificate.java:16`): parses 247-byte binary certificates (owner signature `119..183`, issuer signature `183..247`, `:123-124`) and validates `truId`, `vin`, local public key, and validity window (`:106-110`).
- `SmartAccessCertificateClient` (`app/src/main/java/com/togg/companion/data/remote/SmartAccessCertificateClient.java:23`): owner/shared `fetch` (`:77`) and `ClaimCarToUser` + `createOwner` (`:91`) against `https://tva-api.togg.cloud/smart-access/api/v1` (`:24`) with safe `resultEnum`/schema diagnostics.
- `SmartAccessInvitationClient` (`app/src/main/java/com/togg/companion/data/remote/SmartAccessInvitationClient.java:25`) & `SmartAccessAccountStorage` (`app/src/main/java/com/togg/companion/data/SmartAccessAccountStorage.java:16`): separate guest OAuth tokens (`:35`), `getStoredSubject()` (`:65`, allowing offline BLE lookup of valid cached guest certificates even after the short-lived OAuth JWT expires), `preview` (`sessionDetail`), signed `ReplyToSession` (`accept`), and `isOwner=false` `fetchCertificate`.

## Connected to

- **owns:** `SmartAccessKeyStore`, `SmartAccessCertificate`, `SmartAccessCertificateClient`, `SmartAccessInvitationClient`, `SmartAccessAccountStorage`
- **owned-by:** [vehicle-ble-manager.md](vehicle-ble-manager.md) and `SmartAccessSetupDialog`
- **joins:** [smart-access-protocol-session.md](smart-access-protocol-session.md), [../telemetry-cloud/auth-and-local-storage.md](../telemetry-cloud/auth-and-local-storage.md) (`ToggAuthManager` OIDC token exchange/refresh)
- **looks-like-but-is-not:** [digital-key-gate.md](digital-key-gate.md) (`DigitalKey` / `DigitalKeyManager` holds local invitation metadata/UI flags, **not** EC P-256 keys or 247-byte SAM certificates)

## If you change this

- **Hits:** [vehicle-ble-manager.md](vehicle-ble-manager.md), [smart-access-protocol-session.md](smart-access-protocol-session.md), `SmartAccessKeyStoreTest`, `SmartAccessCertificateTest`, and `SmartAccessCertificateClientTest`.
- **Does not hit:** [../telemetry-cloud/auth-and-local-storage.md](../telemetry-cloud/auth-and-local-storage.md) primary telemetry login (`SmartAccessAccountStorage` intentionally never overwrites `SecureTokenStorage` tokens).

## Surfaces

| Surface | Role |
|---|---|
| `SmartAccessSetupDialog` | Runs guest OAuth login, invitation preview/accept, and certificate fetch |
| `VehicleBleManager` | Loads cached owner or guest `SmartAccessCertificate` and signs BLE session challenges |
| JVM tests (`SmartAccess*Test`) | Verifies EC key encoding, DER↔raw signatures, certificate byte layout, and HTTP parsing |

## See

- Source: [SmartAccessKeyStore.java](../../../app/src/main/java/com/togg/companion/core/SmartAccessKeyStore.java)
- Reference: [smart-access-shared-account.md](../../../_shared/protocols/smart-access-shared-account.md)
