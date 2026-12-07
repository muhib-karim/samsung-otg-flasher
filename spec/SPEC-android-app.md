# Spec: android-app — V1

## Objective
Deliver a native **Kotlin + Jetpack Compose Android USB OTG app** (`android/app`) running on a non-root host Android phone (tested on Galaxy S23 Ultra) to control a USB-C OTG-connected Samsung target phone (Galaxy S10+ `SM-G975F`). Solves WebUSB's Android limitations via native `UsbManager.claimInterface(iface, force=true)` (detaching kernel drivers from Samsung Download Mode) and a **Foreground Service + WakeLock**, with accessible UI controls & optional Intent triggers so both a human and an on-device assistant can drive the workflow reliably.

## Tech Stack
- Kotlin 2.0, Android Gradle Plugin 8.7+, `compileSdk 35`, `minSdk 26`, `targetSdk 35`
- Jetpack Compose (Material 3), Kotlin Coroutines + StateFlow
- Android APIs: `android.hardware.usb.UsbManager`, `ForegroundService` (`connectedDevice`), `PowerManager.WakeLock`
- Internal Gradle modules: `:loke-protocol`, `:mode-switcher`

## Commands
```bash
# Run all unit tests (pure JVM + Robolectric/JUnit)
./gradlew testDebugUnitTest

# Assemble installable debug APK (built automatically in GitHub Actions)
./gradlew :app:assembleDebug

# Static checks
./gradlew :app:lintDebug
```

## Project Structure
```text
android/settings.gradle.kts        → Multi-module Gradle setup (:loke-protocol, :mode-switcher, :app)
android/app/src/main/AndroidManifest.xml → USB host feature, device_filter.xml (VID 0x04E8), ForegroundService
android/app/src/main/res/xml/device_filter.xml → Samsung VID 0x04E8 filter
android/app/src/main/kotlin/.../usb/ → AndroidUsbTransport (claimInterface(force=true), bulkTransfer)
android/app/src/main/kotlin/.../service/ → OtgSessionService (Foreground Service + WakeLock)
android/app/src/main/kotlin/.../ui/ → Accessible Compose screens (Device, ModeSwitch, PitViewer, SafetyCheck, Log)
```

## Code Style
Immutable UI state via `StateFlow`, explicit `contentDescription` / test tags on every interactive control for accessibility & reliable automation:

```kotlin
class AndroidUsbBulkTransport(
    private val connection: UsbDeviceConnection,
    private val inEp: UsbEndpoint,
    private val outEp: UsbEndpoint,
) : UsbBulkTransport {
    override suspend fun bulkOut(data: ByteArray, timeoutMs: Int): Int {
        val written = connection.bulkTransfer(outEp, data, data.size, timeoutMs)
        require(written >= 0) { "USB bulkOut failed ($written)" }
        return written
    }
    override suspend fun bulkIn(length: Int, timeoutMs: Int): ByteArray {
        val buf = ByteArray(length)
        val read = connection.bulkTransfer(inEp, buf, length, timeoutMs)
        require(read >= 0) { "USB bulkIn failed ($read)" }
        return buf.copyOf(read)
    }
}
```

## Testing Strategy
- Protocol and mode-switcher logic tested via pure JVM JUnit 5 suites (`:loke-protocol:test`, `:mode-switcher:test`).
- `:app:testDebugUnitTest` verifies ViewModel state machine transitions, USB permission lifecycle, Demo Mode, and PIT JSON export formatting.
- `:app:assembleDebug` + `:app:lintDebug` verified in GitHub Actions on every push.
- Manual / Assisted Hardware-in-the-Loop (HIL) smoke test on S23 Ultra -> USB-C OTG -> S10+ (`SM-G975F`): `ADB reboot download` -> `ODIN/LOKE` handshake -> read-only PIT dump.

## Boundaries
- **Always**: Request USB permission cleanly via `UsbManager.requestPermission` (PendingIntent); use `claimInterface(iface, true)` to detach kernel CDC drivers cleanly; acquire `PARTIAL_WAKE_LOCK` inside `OtgSessionService` during active sessions; release interface & lock in `finally`; display clear **V1 Read-Only** indicator.
- **Ask first**: Enabling V2 write/flash permissions or adding release-signing keystore secrets.
- **Never**: Request root (`su`) on the host phone; write to target device partitions in V1; store sensitive host data or transmit telemetry off-device.

## Success Criteria
- `:app:assembleDebug` builds a valid, installable APK on GitHub Actions `ubuntu-latest` with zero errors.
- On S23 Ultra (Android 17), app installs cleanly, detects USB-C OTG Samsung target (`0x04E8`), shows clear status + accessible buttons ("Reboot to Download", "Reboot to Recovery", "Connect Download Mode & Read PIT", "Inspect Firmware Safety", "Export PIT").
- Successfully completes read-only `ODIN/LOKE` handshake + PIT table display on a real Galaxy S10+ with zero writes.

## Out of Scope (Deferred to V2)
- Partition write/flash execution (`recovery.img`, `.tar.md5` AP/BL/CP/CSC flashing) and `adb sideload` (deferred to V2 after V1 HIL verification).
- Play Store distribution (GitHub Releases APK distribution only in V1).

## Open Questions
- None for V1 (unsigned/debug-signed APK installs cleanly on S23 Ultra for HIL testing; optional GitHub Actions release keystore can be added in V2).
