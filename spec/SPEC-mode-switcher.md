# Spec: mode-switcher — V1

## Objective
Automate rebooting a USB-C OTG-connected Samsung phone into target boot modes (**Download Mode**, **Recovery**, **Bootloader**, or **Normal Reboot**) without manual hardware button combos. Primary path uses USB ADB protocol (`reboot:<target>`); optional secondary path probes Samsung's USB CDC-ACM modem interface (`AT+FUS?` / `AT+SUDDLMOD`) when ADB is unavailable.

## Tech Stack
- **TypeScript module (`packages/mode-switcher-ts`)**: TypeScript 5.x + `@yume-chan/adb` (or lightweight native ADB USB transport for `CNXN`/`AUTH`/`OPEN("reboot:download")`) + Vitest
- **Kotlin module (`android/mode-switcher`)**: Kotlin 2.0 + pure-Kotlin USB ADB protocol client (RSA keypair auth + `CNXN`/`AUTH`/`OPEN("reboot:<mode>")`) + CDC-ACM AT command framer, JUnit 5

## Commands
```bash
npm --workspace=packages/mode-switcher-ts run build
npm --workspace=packages/mode-switcher-ts run test -- --coverage
npm --workspace=packages/mode-switcher-ts run typecheck

./gradlew :mode-switcher:test
```

## Project Structure
```text
packages/mode-switcher-ts/src/        → USB device classifier (ADB vs Download vs CDC-ACM), ADB reboot client, AT fallback probe
packages/mode-switcher-ts/tests/      → Unit tests with mocked USB bulk endpoints
android/mode-switcher/src/main/kotlin/ → Kotlin ADB-over-OTG client + Samsung CDC-ACM AT probe
android/mode-switcher/src/test/kotlin/ → JUnit 5 protocol & state-machine tests
```

## Code Style
Explicit target mode enum and structured USB classification:

```ts
export type RebootTarget = "download" | "recovery" | "bootloader" | "normal";

export type SamsungUsbMode =
  | { kind: "adb"; vid: number; pid: number; interfaceNumber: number }
  | { kind: "download_mode"; vid: number; pid: number; interfaceNumber: number }
  | { kind: "cdc_acm"; vid: number; pid: number; interfaceNumber: number }
  | { kind: "unknown"; vid: number; pid: number };
```
- Clear user-facing status callbacks (`AWAITING_ADB_RSA_CONFIRMATION`, `REBOOT_SENT`, `AT_COMMAND_REJECTED_CME_ERROR`).

## Testing Strategy
- Unit tests verify ADB USB packet checksums, `CNXN`/`AUTH`/`OPEN("reboot:download")` framing, Samsung VID (`0x04E8`) + ADB interface class (`0xFF/0x42/0x01`) vs Download Mode CDC (`0x0A`) classification, and AT command response parsing (`OK`, `+CME ERROR`, timeout).
- Mock USB transport verifies no hangs on missing USB Debugging authorization (clear timeout + prompt to tap "Allow USB debugging" on target phone).

## Boundaries
- **Always**: Require explicit user tap/trigger before sending any reboot command; clearly report when RSA authorization dialog is waiting on the target device; surface `+CME ERROR` transparently if Samsung firmware blocks AT reboot.
- **Ask first**: Adding persistent ADB RSA private key storage policies or Fastboot reboot extensions.
- **Never**: Attempt unauthorized ADB bypasses or exploit vectors; silently trigger factory reset / wipe commands.

## Success Criteria
- Correctly classifies Samsung USB descriptors into `adb`, `download_mode`, `cdc_acm`, or `unknown`.
- Sends valid USB ADB `reboot:download`, `reboot:recovery`, `reboot:bootloader`, and `reboot:` streams over mocked bulk endpoints (both TS and Kotlin) and cleanly detects device disconnect upon reboot.
- Optional CDC-ACM AT probe formats `AT\r\n`, `AT+DEVCONINFO\r\n`, and `AT+FUS?\r\n` / `AT+SUDDLMOD=0,0\r\n`, gracefully handling `+CME ERROR` without crashing.

## Out of Scope (Deferred to V2)
- Automated USB-C Configuration switching (`SET_CONFIGURATION 2`) on locked Android hosts where `UsbManager` restricts config changes.
- ADB shell sideloading / `adb sideload` ROM push (deferred to V2 alongside flashing).

## Open Questions
- None for V1 (ADB RSA keypair will be generated per host app install and cached locally so the target phone only prompts "Allow USB debugging" once).
