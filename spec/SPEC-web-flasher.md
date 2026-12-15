# Spec: web-flasher — V1

## Objective
Deliver a zero-install, cross-platform **WebUSB Progressive Web App** (`apps/web-flasher`) runnable in Chromium browsers (Chrome on Android S23 Ultra & desktop) and hosted free on GitHub Pages. Lets users connect a Samsung phone over USB-C OTG, trigger automated mode reboots, execute a **read-only `ODIN`/`LOKE` handshake**, inspect/export the device's **PIT partition table**, and run **pre-flash firmware safety & anti-rollback checks** (with a built-in Demo/Mock Device mode for recruiters and QA reviewers without hardware!).

## Tech Stack
- TypeScript 5.x, Vite 6.x, React 19 (or lightweight Preact/React + Tailwind CSS v4), Vitest + Testing Library
- Browser APIs: WebUSB (`navigator.usb`), Screen Wake Lock (`navigator.wakeLock`), Web Crypto (RSA-2048 for ADB auth + SHA-256 firmware verification)
- Workspace deps: `packages/loke-protocol-ts`, `packages/mode-switcher-ts`

## Commands
```bash
npm --workspace=apps/web-flasher run dev
npm --workspace=apps/web-flasher run build
npm --workspace=apps/web-flasher run test
npm --workspace=apps/web-flasher run typecheck
```

## Project Structure
```text
apps/web-flasher/src/usb/        → WebUSB adapter implementing UsbBulkTransport + Demo/Mock transport
apps/web-flasher/src/components/ → DeviceBanner, ModeControls, PitTableViewer, FirmwareSafetyPanel, ProtocolLog
apps/web-flasher/src/App.tsx     → Main industrial-diagnostic workstation UI
apps/web-flasher/tests/          → UI + WebUSB adapter unit tests
```

## Code Style
Clean separation between WebUSB hardware adapter and stateless React views:

```ts
export class WebUsbBulkTransport implements UsbBulkTransport {
  constructor(
    private readonly device: USBDevice,
    private readonly inEndpoint: number,
    private readonly outEndpoint: number,
  ) {}
  async bulkOut(data: Uint8Array): Promise<number> {
    const res = await this.device.transferOut(this.outEndpoint, data);
    if (res.status !== "ok") throw new Error(`USB OUT failed: ${res.status}`);
    return res.bytesWritten;
  }
  async bulkIn(length: number): Promise<Uint8Array> {
    const res = await this.device.transferIn(this.inEndpoint, length);
    if (res.status !== "ok" || !res.data) throw new Error(`USB IN failed: ${res.status}`);
    return new Uint8Array(res.data.buffer, res.data.byteOffset, res.data.byteLength);
  }
}
```

## Testing Strategy
- Unit test `WebUsbBulkTransport` against a mocked `USBDevice` (open, selectConfiguration, claimInterface, transferIn/Out, release, error states).
- Component tests verify Demo Mode runs the full `ADB -> Download Mode -> ODIN/LOKE -> PIT Parse -> Anti-Rollback Check` flow end-to-end with zero hardware attached.
- Build check (`vite build`) verifies zero TypeScript/bundle errors and clean relative asset paths for GitHub Pages (`/universal-android-flasher/`).

## Boundaries
- **Always**: Show clear browser compatibility notice if `navigator.usb` is missing (e.g. Firefox/Safari); display an unmistakable **V1 Read-Only Mode** badge; keep Demo Mode available so anyone visiting the live GitHub Pages URL can test the protocol UI immediately.
- **Ask first**: Adding V2 write/flash UI controls or backend API calls (V1 is 100% client-side static).
- **Never**: Upload user firmware files or device serials to any external server; enable write actions in V1.

## Success Criteria
- `npm --workspace=apps/web-flasher run build` produces a static `dist/` bundle deployable to GitHub Pages.
- Connects to a real Samsung USB device (`0x04E8`) via `navigator.usb.requestDevice`, classifies mode, triggers ADB reboot to Download Mode, runs `ODIN`/`LOKE` handshake, dumps & renders the PIT table (exportable as JSON/raw `.pit`), and runs local `.tar`/`.tar.md5` header + anti-rollback checks.
- Built-in Demo Mode exercises the complete diagnostic flow cleanly for portfolio reviewers.

## Out of Scope (Deferred to V2)
- Actual partition flashing UI & streaming `.lz4` writes (deferred to V2 after V1 hardware validation).
- Firmware downloader integrations (users supply their own official/custom files).

## Open Questions
- None for V1.
