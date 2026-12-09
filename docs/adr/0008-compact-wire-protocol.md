# 8. Compact Wire Protocol (Protobuf v1, Negotiation, Fragmentation, and JSON Transition)

Date: 2026-12-09

## Status
Accepted (Phase 2 — commits `da3dc04`, `726591d`)

## Context
Legacy `MeshPacketSerializer` serialized every `MeshPacket` as UTF-8 JSON with Base64-encoded ciphertext strings and an inner JSON string (`SosPacketData.toJson()`). For a typical SOS packet with UUID, sender ID, coordinates, timestamp, and short text, JSON plus Base64 wrapper overhead pushed wire sizes over 400 bytes even before link-layer AES-256-GCM encryption, creating avoidable BLE/Nearby airtime pressure and hindering tight MTU budgets (180–244 bytes on BLE / LoRa links).

We need:
1. A compact binary wire encoding that keeps canonical SOS packets (both plaintext and AES-256-GCM encrypted) `<= 180` bytes on the wire.
2. Explicit wire-version negotiation during peer handshake with safe backward read-compatibility for legacy JSON peers across one release cycle.
3. Bounded MTU fragmentation and out-of-order reassembly for payloads exceeding link MTUs.
4. Zero changes to cryptographic envelope semantics (`EncryptionService` `nonce[12] || ciphertext || tag[16]` and `EciesService` `ephemeralPubKey[91] || nonce[12] || ciphertext || tag[16]`).

## Decision

### 1. Binary Protobuf-lite Envelope (`0x4E 0x01`)
We define `nexus_wire.proto` (`package nexus.wire.v1`, `optimize_for = LITE_RUNTIME`) using the module's existing `protobuf-javalite` / `protoc` 4.26.1 toolchain rather than adding a new CBOR dependency:
- **Wire framing header:** `[0x4E ('N'), 0x01 (PROTO_V1)]` followed by serialized `NexusWirePacket` (`bytes`).
- **Fail-closed unknown binary versions:** Any frame beginning with `0x4E` and an unknown version byte other than `0x01` or fragment marker `0xF1` returns `null` cleanly (never misparsed as JSON or silently downgraded).
- **Raw byte fields & elided defaults:** `raw_content` holds binary ciphertext or compact `CompactSosPayload` bytes (`WireContentEncoding`) without Base64 expansion; `CompactSosPayload` stores binary 16-byte UUID (`uuid_bytes`), quantized 1e-7 fixed-point lat/lng (`sint32`), relative delta timestamp vs envelope timestamp, and enum values (`WireSosEmergencyType`, `WireSosStatus`), omitting duplicated `sender_id`/`uuid` when identical to the envelope.
- **Measured SOS budget:** Canonical SOS (`uuid`, `senderId`, `senderName`, `MEDICAL`, `severity=5`, GPS coords, `"Trapped stairwell F2"`) meets `<= 180` bytes both unencrypted (`WIRE_ENCODING_COMPACT_SOS_PROTO`) and AES-256-GCM encrypted (`WIRE_ENCODING_AES_GCM_COMPACT_SOS`), achieving `< 1/3` the size of legacy JSON (`CompactWireProtocolTest`).

### 2. Untouched Cryptographic Envelopes
- **AES-256-GCM (`EncryptionService`):** Still produces/consumes exact `nonce[12] || ciphertext || tag[16]` bytes. For `PROTO_V1` links, `NearbyPacketDispatcher` encrypts `CompactSosPayload` bytes (or raw UTF-8 ACK bytes) directly into `NexusWirePacket.raw_content` with explicit `content_encoding`, removing only Base64 wrapping on binary links while leaving ciphertext verification/AAD untouched.
- **ECIES (`EciesService`):** Continues producing/consuming `ephemeralPubKey[91] || nonce[12] || ciphertext || tag[16]` untouched. Verified by round-trip vector tests in `CompactWireProtocolTest`.

### 3. Explicit Handshake Negotiation & One-Release JSON Read-Compat
- **Handshake capability advertisement:** Local `HANDSHAKE` packets remain legacy JSON (`toJsonBytes(advertisedWireVersions = [1, 2])`, adding `"wireCaps":[1,2]`) so pre-Phase-2 peers can always parse the initial `HANDSHAKE` without pre-negotiated state.
- **Capability selection (`WireVersion`):** `WireVersion.highestSupported(offeredCodes)` selects `PROTO_V1(2)` when both endpoints advertise code `2`, falling back to `JSON_V0(1)` for legacy peers. `NearbyHandshakeCoordinator` clears negotiated peer state on disconnect.
- **Dual-format decoder (`ByteArray.toMeshPacket()` / `decodeWirePacket()`):** Understands both `[0x4E, 0x01]` Protobuf v1 frames and legacy UTF-8 JSON `{...}` envelopes (with existing `MAX_PACKET_BYTES = 65_536` and `MAX_JSON_NESTING_DEPTH = 64` guards).
- **Persistence & LoRa compatibility:** Room `pending_messages` rows continue storing JSON for schema stability while transport framing (`NearbyPacketDispatcher` and `MeshtasticTransport`) encodes/decodes compact wire bytes over the air. Legacy JSON write emission will be retired in a future release after a full transition window.

### 4. Bounded MTU Fragmentation (`0x4E 0xF1`)
For payloads exceeding an arbitrary link MTU (default `180` bytes, max `MAX_PACKET_BYTES = 65_536` / `MAX_FRAGMENT_COUNT = 512`), `WireFragmenter` emits 10-byte framed chunks:
`[magic(1)=0x4E][frameType(1)=0xF1][msgTag(4)][fragIndex(2)][totalFrags(2)] + chunkBytes`
`WireReassembler` in `NearbyRepositoryImpl` validates indices, handles out-of-order and duplicate chunks idempotently, bounds concurrent partial assemblies per peer (`maxPartialMessages = 64`), enforces expiry TTL (`30_000 ms`), rejects oversized/mismatched assemblies, and clears buffers on endpoint disconnect (`WireFragmentationTest`, `FakeNearbyClientProtocolTest`).

## Consequences
**Positive:**
- Canonical encrypted SOS payloads fit `<= 180` bytes (`> 3x` smaller than legacy JSON+Base64).
- Zero new runtime dependencies (`protobuf-javalite` already shipped for `mesh.proto`).
- Zero breaking cutover for field phones running JSON v0 during beta rollout.
- Deterministic byte-for-byte golden vector coverage prevents accidental wire schema drift (`CompactWireProtocolTest`).

**Trade-offs & Constraints:**
- `NearbyHandshakeCoordinator` defaults an endpoint to `JSON_V0` until `wireCaps` including `2` are received; initial `HANDSHAKE` packets stay JSON.
- Binary wire frames remain bounded by Nearby `Payload.Type.BYTES` (`32_768` B) at `NearbyPacketDispatcher` when unfragmented, while `WireFragmenter` handles sub-32 KB BLE/LoRa MTU chunking transparently.
- Removal of JSON read-compat is gated on a future release cycle once beta telemetry confirms `PROTO_V1` adoption across all active devices.
