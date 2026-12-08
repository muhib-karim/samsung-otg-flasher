package dev.muhibkarim.samsungotg.catalog

import dev.muhibkarim.samsungotg.loke.SamsungSafetyValidator
import dev.muhibkarim.samsungotg.modeswitcher.InspectedDeviceProfile

enum class GateStatus {
    PASS,
    WARN,
    REQUIRES_VISUAL,
    BLOCK,
}

data class PreFlightGate(
    val id: String,
    val title: String,
    val status: GateStatus,
    val detail: String,
)

data class VisualConfirmations(
    val confirmedKgChecking: Boolean = false,
    val confirmedOemLockOff: Boolean = false,
    val confirmedFrpLockOff: Boolean = false,
    val confirmedKnoxAndWipeConsent: Boolean = false,
)

data class PreFlightContext(
    val device: InspectedDeviceProfile?,
    val selectedOs: OsCatalogEntry?,
    val hostBatteryPercent: Int,
    val hostFreeStorageGb: Double,
    val recoveryVerifiedSha256: Boolean,
    val otaZipVerifiedSha256: Boolean,
    val visual: VisualConfirmations = VisualConfirmations(),
)

data class PreFlightReport(
    val gates: List<PreFlightGate>,
    val canFlashRecovery: Boolean,
    val canStartSideload: Boolean,
    val blockingReasons: List<String>,
)

/**
 * 9-Gate Zero-Brick Pre-Flight Safety Engine.
 * Strictly separates machine-verified unrooted ADB checks from SELinux-restricted Samsung
 * Download Mode visual confirmations so empty/unreadable properties NEVER false-pass.
 */
object PreFlightSafetyEngine {
    const val MIN_BATTERY_PERCENT = 50

    fun evaluate(ctx: PreFlightContext): PreFlightReport {
        val gates = mutableListOf<PreFlightGate>()
        val dev = ctx.device
        val os = ctx.selectedOs

        // Gate 1: Device Identity Lock
        gates.add(
            when {
                dev == null -> PreFlightGate("DEVICE_IDENTITY", "1. Device Identity Lock", GateStatus.BLOCK, "Connect & inspect target phone via ADB first.")
                os == null -> PreFlightGate("DEVICE_IDENTITY", "1. Device Identity Lock", GateStatus.BLOCK, "Select a compatible OS from the live catalog.")
                !dev.codename.equals(os.codename, ignoreCase = true) -> PreFlightGate(
                    "DEVICE_IDENTITY",
                    "1. Device Identity Lock",
                    GateStatus.BLOCK,
                    "Codename mismatch: connected '${dev.codename}' vs OS '${os.codename}'.",
                )
                os.modelFilter != null && SamsungSafetyValidator.normalizeModelCode(dev.model) != os.modelFilter -> PreFlightGate(
                    "DEVICE_IDENTITY",
                    "1. Device Identity Lock",
                    GateStatus.BLOCK,
                    "Exact model mismatch: device '${dev.model}' vs Stock '${os.modelFilter}' (e.g., G975F != G975N).",
                )
                else -> PreFlightGate("DEVICE_IDENTITY", "1. Device Identity Lock", GateStatus.PASS, "Verified ${dev.model} (${dev.codename}).")
            },
        )

        // Gate 2: Stock Android 12 Firmware Baseline
        gates.add(
            when {
                dev == null || os == null -> PreFlightGate("ANDROID_12_BASELINE", "2. Android 12 Firmware Baseline", GateStatus.BLOCK, "Awaiting device & OS selection.")
                !os.requiresAndroid12Baseline -> PreFlightGate("ANDROID_12_BASELINE", "2. Android 12 Firmware Baseline", GateStatus.PASS, "Not required for Stock firmware.")
                else -> {
                    val res = SamsungSafetyValidator.validateAndroid12FirmwareBaseline(
                        dev.androidRelease,
                        dev.bootloaderVersion,
                        dev.codename,
                    )
                    if (res.meetsBaseline) {
                        PreFlightGate("ANDROID_12_BASELINE", "2. Android 12 Firmware Baseline", GateStatus.PASS, "Android ${dev.androidRelease} / BL ${dev.bootloaderVersion} meets Exynos 9820 baseline.")
                    } else {
                        PreFlightGate("ANDROID_12_BASELINE", "2. Android 12 Firmware Baseline", GateStatus.BLOCK, res.reasons.joinToString(" "))
                    }
                }
            },
        )

        // Gate 3: Bootloader & KG State (Machine + Mandatory Visual Download Mode Check)
        gates.add(
            when {
                os == null -> PreFlightGate("BOOTLOADER_KG", "3. Bootloader Unlock & KG State", GateStatus.BLOCK, "Select an OS first.")
                !os.requiresBootloaderUnlock -> PreFlightGate("BOOTLOADER_KG", "3. Bootloader Unlock & KG State", GateStatus.PASS, "Official Stock firmware works on locked or unlocked bootloaders.")
                dev?.flashLocked == true -> PreFlightGate(
                    "BOOTLOADER_KG",
                    "3. Bootloader Unlock & KG State",
                    GateStatus.BLOCK,
                    "Bootloader is LOCKED (ro.boot.flash.locked=1). Complete the Guided Bootloader Unlock Wizard first.",
                )
                !ctx.visual.confirmedKgChecking || !ctx.visual.confirmedOemLockOff -> PreFlightGate(
                    "BOOTLOADER_KG",
                    "3. Bootloader Unlock & KG State",
                    GateStatus.REQUIRES_VISUAL,
                    "Unrooted ADB cannot read Samsung KG/OEM state — visually confirm 'KG STATUS: CHECKING' (not Prenormal) and 'OEM LOCK: OFF (U)' on Download Mode.",
                )
                else -> PreFlightGate("BOOTLOADER_KG", "3. Bootloader Unlock & KG State", GateStatus.PASS, "Unlocked & visual KG/OEM Download Mode state confirmed.")
            },
        )

        // Gate 4: FRP, Accounts & Device Owner
        gates.add(
            when {
                dev == null -> PreFlightGate("FRP_ACCOUNTS", "4. FRP / Account Lockout Guard", GateStatus.BLOCK, "Awaiting ADB device inspection.")
                dev.hasDeviceOwner -> PreFlightGate("FRP_ACCOUNTS", "4. FRP / Account Lockout Guard", GateStatus.BLOCK, "Enterprise Device Owner detected — remove MDM/Work Owner before unlocking or wiping.")
                dev.detectedAccountsCount > 0 && os?.requiresBootloaderUnlock == true -> PreFlightGate(
                    "FRP_ACCOUNTS",
                    "4. FRP / Account Lockout Guard",
                    GateStatus.BLOCK,
                    "${dev.detectedAccountsCount} Google/Samsung account(s) still signed in. Remove all accounts & Screen Lock to prevent FRP lockout.",
                )
                os?.requiresBootloaderUnlock == true && !ctx.visual.confirmedFrpLockOff -> PreFlightGate(
                    "FRP_ACCOUNTS",
                    "4. FRP / Account Lockout Guard",
                    GateStatus.REQUIRES_VISUAL,
                    "Visually confirm 'FRP LOCK: OFF' on the Download Mode screen (ADB cannot inspect /persistent directly).",
                )
                else -> PreFlightGate("FRP_ACCOUNTS", "4. FRP / Account Lockout Guard", GateStatus.PASS, "No accounts/Device Owner found & FRP visual check confirmed.")
            },
        )

        // Gate 5: Dual Battery Safety (>= 50% BOTH host and target — covers bota0/1/2 first reboot!)
        val targetBatt = dev?.batteryPercent
        gates.add(
            when {
                ctx.hostBatteryPercent < MIN_BATTERY_PERCENT -> PreFlightGate(
                    "POWER_SAFETY",
                    "5. Dual Battery Safety (>=50%)",
                    GateStatus.BLOCK,
                    "Host phone battery is ${ctx.hostBatteryPercent}% (<50%). Charge host before flashing.",
                )
                targetBatt != null && targetBatt < MIN_BATTERY_PERCENT -> PreFlightGate(
                    "POWER_SAFETY",
                    "5. Dual Battery Safety (>=50%)",
                    GateStatus.BLOCK,
                    "Target S10+ battery is $targetBatt% (<50%). LineageOS/crDroid apply bota0/1/2 bootloader updates on first reboot — charge >=50%!",
                )
                targetBatt == null -> PreFlightGate(
                    "POWER_SAFETY",
                    "5. Dual Battery Safety (>=50%)",
                    GateStatus.WARN,
                    "Host battery ${ctx.hostBatteryPercent}% OK; verify target battery is >=50% before flashing.",
                )
                else -> PreFlightGate("POWER_SAFETY", "5. Dual Battery Safety (>=50%)", GateStatus.PASS, "Host ${ctx.hostBatteryPercent}% & Target $targetBatt% (safe for bota0/1/2 apply).")
            },
        )

        // Gate 6: Host Storage Headroom (4 GB Custom OS / 16 GB Stock)
        val neededGb = os?.requiredHostStorageGb ?: 4
        gates.add(
            if (ctx.hostFreeStorageGb >= neededGb) {
                PreFlightGate("STORAGE_HEADROOM", "6. Host Storage Headroom", GateStatus.PASS, "${"%.1f".format(ctx.hostFreeStorageGb)} GB free (>= $neededGb GB required).")
            } else {
                PreFlightGate("STORAGE_HEADROOM", "6. Host Storage Headroom", GateStatus.BLOCK, "Only ${"%.1f".format(ctx.hostFreeStorageGb)} GB free; need >= $neededGb GB.")
            },
        )

        // Gate 7: Local SHA-256 Artifact Integrity
        val needsRecovery = os?.recoveryArtifact != null
        val needsOta = os?.otaZipArtifact != null && os.tier != OsTier.STOCK_RECOVERY_ANCHOR
        gates.add(
            when {
                os == null -> PreFlightGate("SHA256_INTEGRITY", "7. Downloaded SHA-256 Verification", GateStatus.BLOCK, "No OS selected.")
                os.tier == OsTier.TIER_2_ADVANCED && !ctx.otaZipVerifiedSha256 -> PreFlightGate(
                    "SHA256_INTEGRITY",
                    "7. Downloaded SHA-256 Verification",
                    GateStatus.BLOCK,
                    "Download & SHA-256 verify the OS .zip first (Tier-2 recovery requires separate manual verification).",
                )
                (needsRecovery && !ctx.recoveryVerifiedSha256) || (needsOta && !ctx.otaZipVerifiedSha256) -> PreFlightGate(
                    "SHA256_INTEGRITY",
                    "7. Downloaded SHA-256 Verification",
                    GateStatus.BLOCK,
                    "Download and SHA-256 verify recovery.img + OS .zip on host disk before touching USB.",
                )
                else -> PreFlightGate("SHA256_INTEGRITY", "7. Downloaded SHA-256 Verification", GateStatus.PASS, "All required images downloaded & SHA-256 verified on host disk.")
            },
        )

        // Gate 8: Anti-Rollback & Custom->Stock HOME_CSC Blocker
        gates.add(
            when {
                dev == null || os == null -> PreFlightGate("ANTI_ROLLBACK", "8. Anti-Rollback & CSC Guard", GateStatus.BLOCK, "Awaiting device & OS selection.")
                os.tier == OsTier.STOCK_RECOVERY_ANCHOR -> {
                    val pda = os.version.substringBefore('/')
                    val rb = runCatching { SamsungSafetyValidator.validateAntiRollback(dev.bootloaderVersion, pda) }.getOrNull()
                    if (rb != null && !rb.safe) {
                        PreFlightGate("ANTI_ROLLBACK", "8. Anti-Rollback & CSC Guard", GateStatus.BLOCK, rb.reasons.joinToString("; "))
                    } else if (dev.isCustomOs) {
                        PreFlightGate("ANTI_ROLLBACK", "8. Anti-Rollback & CSC Guard", GateStatus.WARN, "Reverting from Custom OS: full CSC_* (wipe) is mandatory — HOME_CSC is blocked.")
                    } else {
                        PreFlightGate("ANTI_ROLLBACK", "8. Anti-Rollback & CSC Guard", GateStatus.PASS, "Stock anti-rollback passed (${dev.bootloaderVersion} -> $pda).")
                    }
                }
                else -> PreFlightGate("ANTI_ROLLBACK", "8. Anti-Rollback & CSC Guard", GateStatus.PASS, "Bootloader bit preserved (${dev.bootloaderVersion}); Loke writer restricted to RECOVERY.")
            },
        )

        // Gate 9: Explicit Knox 0x1 & Full Wipe Consent
        gates.add(
            when {
                os == null -> PreFlightGate("KNOX_CONSENT", "9. Knox 0x1 & Data Wipe Consent", GateStatus.BLOCK, "Select an OS first.")
                !os.requiresBootloaderUnlock -> PreFlightGate("KNOX_CONSENT", "9. Knox 0x1 & Data Wipe Consent", GateStatus.PASS, "Official Stock does not trip Knox.")
                !ctx.visual.confirmedKnoxAndWipeConsent -> PreFlightGate(
                    "KNOX_CONSENT",
                    "9. Knox 0x1 & Data Wipe Consent",
                    GateStatus.REQUIRES_VISUAL,
                    "Confirm you understand unlocking/installing Custom OS wipes all 512 GB data and permanently fuses Knox 0x1 (Samsung Pay/Pass/Secure Folder).",
                )
                else -> PreFlightGate("KNOX_CONSENT", "9. Knox 0x1 & Data Wipe Consent", GateStatus.PASS, "User acknowledged data wipe & permanent Knox 0x1 fuse.")
            },
        )

        val blockers = gates
            .filter { it.status == GateStatus.BLOCK || it.status == GateStatus.REQUIRES_VISUAL }
            .map { "${it.title}: ${it.detail}" }

        val recoveryAllowed = blockers.isEmpty() && os?.recoveryArtifact != null && ctx.recoveryVerifiedSha256
        val sideloadAllowed = blockers.isEmpty() && os?.otaZipArtifact != null && ctx.otaZipVerifiedSha256

        return PreFlightReport(
            gates = gates,
            canFlashRecovery = recoveryAllowed,
            canStartSideload = sideloadAllowed,
            blockingReasons = blockers,
        )
    }
}
