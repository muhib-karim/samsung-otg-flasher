# Spec: loke-protocol — V1

## Objective
Provide a 100% pure, transport-agnostic, read-only implementation of the Samsung Download Mode (Odin/Loke v3) wire protocol, PIT (`0x12349876`) binary partition table parser, and pre-flash firmware safety / anti-rollback validator, with identical golden byte fixtures tested across both TypeScript (`packages/loke-protocol-ts`) and Kotlin (`android/loke-protocol`).

**Primary Users**: `web-flasher` (TypeScript) and `android-app` (Kotlin), plus QA/V&V verification pipelines.

## Tech Stack
- **TypeScript library**: TypeScript 5.x (ESM, strict mode, zero runtime dependencies), Vitest 2.x
- **Kotlin library**: Kotlin 2.0 / JVM 17 (pure Kotlin Android/JVM library module, zero Android framework dependencies), JUnit 5 + Kotlin Test
- **Shared Fixtures**: JSON + hex-encoded binary test vectors under `spec/fixtures/` (handshake frames, PIT v1/v2 blobs, Samsung build string anti-rollback vectors)

## Commands
```bash
# TypeScript build & unit tests
npm --workspace=packages/loke-protocol-ts run build
npm --workspace=packages/loke-protocol-ts run test -- --coverage
npm --workspace=packages/loke-protocol-ts run typecheck

# Kotlin unit tests (runs in GitHub Actions or any JDK 17 host)
./gradlew :loke-protocol:test
```

## Project Structure
```text
spec/fixtures/                         → Shared golden hex/JSON protocol & PIT test vectors
packages/loke-protocol-ts/src/         → TS codec (packets, handshake, pit, safety, transport interface)
packages/loke-protocol-ts/tests/       → Vitest unit + fixture conformance tests
android/loke-protocol/src/main/kotlin/ → Kotlin codec mirroring TS contract 1:1
android/loke-protocol/src/test/kotlin/ → JUnit 5 fixture conformance tests
```

## Code Style
Pure functions over `Uint8Array` / `ByteArray` with explicit little-endian encoding and discriminated result types (no hidden I/O):

```ts
export interface UsbBulkTransport {
  bulkOut(data: Uint8Array, timeoutMs: number): Promise<number>;
  bulkIn(length: number, timeoutMs: number): Promise<Uint8Array>;
}

export function isValidPitMagic(bytes: Uint8Array): boolean {
  if (bytes.byteLength < 28) return false;
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  return view.getUint32(0, true) === 0x12349876;
}
```
- Little-endian integer reads/writes always explicit (`true` in `DataView`, `ByteOrder.LITTLE_ENDIAN` in Kotlin).
- Every protocol command ID (`0x64` Session, `0x65` PIT, `0x67` EndSession) defined as named constants verified against open-source Heimdall/Thor specs.

## Testing Strategy
- **Unit & Golden Fixture Tests (TDD)**: Every encoder/decoder, state machine transition (`IDLE -> HANDSHAKEN -> SESSION_OPEN -> PIT_READ -> CLOSED`), PIT entry parser (28-byte header + 132-byte entries), and Samsung anti-rollback parser (extracting the 5th-from-right binary revision char, e.g. `G975FXXSGHWC1` -> `G` / `16`) tested identically in both TS and Kotlin against `spec/fixtures/`.
- **Mock USB Transport Tests**: Simulate normal responses, truncated frames, bad magic bytes, unexpected NAK/error IDs, and timeouts.
- **Coverage target**: >=90% branch coverage on codec, PIT parser, and safety validator.

## Boundaries
- **Always**: Keep `loke-protocol` strictly pure (no DOM, WebUSB, or `android.hardware.usb` imports); enforce V1 read-only mode so no write/flash packet (`0x66` FileTransfer / PIT upload) can be emitted in V1.
- **Ask first**: Adding any V2 partition-write packet builders (`0x66`) or external compression libraries.
- **Never**: Hardcode device-specific private keys/firmware blobs; emit any write/erase command in V1; swallow checksum or protocol framing errors.

## Success Criteria
- Both TS (`vitest`) and Kotlin (`gradle :loke-protocol:test`) pass 100% of shared golden fixtures.
- `ODIN` -> `LOKE` handshake, `BeginSession (0x64)`, `RequestPit (0x65)` chunked download, and `EndSession (0x67)` (reboot=false and reboot=true) match Heimdall/Thor wire framing byte-for-byte.
- PIT parser extracts all entries (partition ID, name, flash filename, block size/count, device type) from a real/synthetic Samsung PIT blob and rejects corrupt magic/truncated blobs cleanly.
- Anti-rollback validator accurately blocks downgrade firmware (e.g., binary bit `F` < device bit `G`) and flags model mismatches (`beyond2qlte` vs `beyond2lte`).

## Out of Scope (Deferred to V2)
- `0x66` FileTransfer partition write packets & PIT re-partitioning (deferred until V1 passes hardware verification on S10+).
- Full streaming `.lz4` decompression of 4+ GB `AP` archives (V1 only inspects `.tar`/`.tar.md5` headers and MD5 trailer metadata).

## Open Questions
- None for V1 (exact Loke v3 command sub-IDs will be verified directly against open-source `Heimdall` / `Thor` headers during implementation).
