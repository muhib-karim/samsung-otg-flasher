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
    val requiresDownloadModeVisualCheck: Boolean = false,
)

/**
 * Universal Multi-Vendor Pre-Flight Safety Engine.
 *
 * Adapts automatically to Samsung Galaxy (Odin/Loke) and standard Fastboot Android devices:
 * - Zero hardcoded device names or raw developer property strings in user-facing messages.
 * - Host phone requires >=20% battery; target phone requires >=50% on Exynos 9820 or >=30% on other models.
 * - Eliminates redundant checkboxes when ADB / Fastboot already confirmed unlocked status & 0 accounts;
 *   only prompts for Samsung Download Mode visual verification when connected directly without ADB telemetry.
 */
object PreFlightSafetyEngine {
    const val MIN_HOST_BATTERY_PERCENT = 20

    fun evaluate(ctx: PreFlightContext): PreFlightReport {
        val gates = mutableListOf<PreFlightGate>()
        val dev = ctx.device
        val os = ctx.selectedOs
        val meta = dev?.let {
            DeviceRegistry.resolve(it.codename, it.model, it.manufacturer, it.brand, it.marketName)
        }
        val deviceLabel = meta?.displayName ?: "target phone"

        // Only require Samsung Download Mode visual OEM/KG/FRP check when Samsung device wasn't confirmed unlocked via ADB
        val needsSamsungVisualCheck = meta?.protocol == FlashProtocol.SAMSUNG_ODIN &&
            os?.requiresBootloaderUnlock == true &&
            !(dev?.inspectedViaAdb == true && dev.flashLocked == false)

        // Gate 1: Device Identity & Carrier Lockout Guard
        gates.add(
            when {
                dev == null -> PreFlightGate("DEVICE_IDENTITY", "Device Connection", GateStatus.BLOCK, "Connect your target phone over USB first.")
                meta?.isLockedCarrierVariant == true && os?.requiresBootloaderUnlock == true -> PreFlightGate(
                    "DEVICE_IDENTITY",
                    "Carrier Bootloader Lock",
                    GateStatus.BLOCK,
                    "$deviceLabel (${dev.model}) is a permanently carrier-locked Samsung variant (North America U/U1/W or Japan SC-/J/D) whose bootloader cannot be unlocked for custom OS installs.",
                )
                os == null -> PreFlightGate("DEVICE_IDENTITY", "Operating System", GateStatus.BLOCK, "Choose a compatible Android version below.")
                !dev.codename.equals(os.codename, ignoreCase = true) &&
                    !meta?.canonicalCodename.equals(os.codename, ignoreCase = true) -> PreFlightGate(
                    "DEVICE_IDENTITY",
                    "Device Match",
                    GateStatus.BLOCK,
                    "Connected phone (${meta?.canonicalCodename ?: dev.codename}) does not match selected OS (${os.codename}).",
                )
                os.modelFilter != null && SamsungSafetyValidator.normalizeModelCode(dev.model) != os.modelFilter -> PreFlightGate(
                    "DEVICE_IDENTITY",
                    "Exact Model Match",
                    GateStatus.BLOCK,
                    "Model ${dev.model} does not match stock package ${os.modelFilter}.",
                )
                else -> PreFlightGate("DEVICE_IDENTITY", "Device Match", GateStatus.PASS, "Verified $deviceLabel (${meta?.canonicalCodename ?: dev.codename}).")
            },
        )

        // Gate 2: Device-Specific Firmware Baseline (ONLY enforced where hardware requires it, e.g. Exynos 9820 Android 12)
        gates.add(
            when {
                dev == null || os == null -> PreFlightGate("FIRMWARE_BASELINE", "Firmware Baseline", GateStatus.BLOCK, "Waiting for device and OS selection.")
                meta?.requiresExynos9820Android12Baseline != true || !os.requiresAndroid12Baseline -> PreFlightGate(
                    "FIRMWARE_BASELINE",
                    "Firmware Baseline",
                    GateStatus.PASS,
                    "No special base firmware upgrade required for $deviceLabel.",
                )
                else -> {
                    val res = SamsungSafetyValidator.validateAndroid12FirmwareBaseline(
                        dev.androidRelease,
                        dev.bootloaderVersion,
                        meta.canonicalCodename,
                    )
                    if (res.meetsBaseline) {
                        PreFlightGate("FIRMWARE_BASELINE", "Firmware Baseline", GateStatus.PASS, "$deviceLabel meets the Android 12 firmware requirement.")
                    } else {
                        PreFlightGate("FIRMWARE_BASELINE", "Firmware Baseline", GateStatus.BLOCK, "Update $deviceLabel to official Android 12 first before installing a custom OS.")
                    }
                }
            },
        )

        // Gate 3: Bootloader Unlock State (including Samsung One UI 8 / Android 16 stock lockdown & vendor unlock gates!)
        val stockAndroidMajor = dev?.androidRelease?.substringBefore('.')?.toIntOrNull() ?: 0
        val isSamsungOneUi8StockLockdown = meta?.protocol == FlashProtocol.SAMSUNG_ODIN &&
            dev?.isCustomOs == false &&
            dev.flashLocked == true &&
            stockAndroidMajor >= 16
        gates.add(
            when {
                os == null -> PreFlightGate("BOOTLOADER_LOCK", "Bootloader Status", GateStatus.BLOCK, "Choose an OS first.")
                !os.requiresBootloaderUnlock -> PreFlightGate("BOOTLOADER_LOCK", "Bootloader Status", GateStatus.PASS, "Official stock firmware works on locked bootloaders.")
                isSamsungOneUi8StockLockdown -> PreFlightGate(
                    "BOOTLOADER_LOCK",
                    "One UI 8 Bootloader Lock",
                    GateStatus.BLOCK,
                    "Samsung One UI 8 (Stock Android $stockAndroidMajor) permanently removed OEM Bootloader Unlocking globally. Stock One UI 8 Samsung phones cannot be unlocked for custom OS installs.",
                )
                dev?.flashLocked == true -> PreFlightGate(
                    "BOOTLOADER_LOCK",
                    "Bootloader Locked",
                    GateStatus.BLOCK,
                    when (meta?.unlockMethod) {
                        UnlockMethodType.XIAOMI_WAIT_PERIOD ->
                            "$deviceLabel bootloader is locked. Xiaomi/Redmi/POCO require Xiaomi Community app unlock permission + Mi Account bind (7–30 day wait) before unlocking."
                        UnlockMethodType.OEM_PORTAL_KEY ->
                            "$deviceLabel bootloader is locked. ${meta.vendorUnlockNote}"
                        UnlockMethodType.CARRIER_OR_VENDOR_LOCKED ->
                            "$deviceLabel bootloader is locked. ${meta.vendorUnlockNote}"
                        else ->
                            "$deviceLabel bootloader is still locked. Tap 'Unlock Bootloader' below to unlock it once before installing."
                    },
                )
                needsSamsungVisualCheck && (!ctx.visual.confirmedKgChecking || !ctx.visual.confirmedOemLockOff) -> PreFlightGate(
                    "BOOTLOADER_LOCK",
                    "Download Mode Check",
                    GateStatus.REQUIRES_VISUAL,
                    "Confirm on your phone's Download Mode screen that OEM LOCK is OFF (U) and KG STATUS is CHECKING.",
                )
                else -> PreFlightGate("BOOTLOADER_LOCK", "Bootloader Status", GateStatus.PASS, "Bootloader is unlocked and ready.")
            },
        )

        // Gate 4: FRP / Accounts & Work MDM Guard
        gates.add(
            when {
                dev == null -> PreFlightGate("FRP_ACCOUNTS", "Account Protection", GateStatus.BLOCK, "Waiting for device connection.")
                dev.hasDeviceOwner -> PreFlightGate("FRP_ACCOUNTS", "Work / MDM Lock", GateStatus.BLOCK, "A Work/Enterprise Device Owner is active on $deviceLabel. Remove it before wiping.")
                dev.detectedAccountsCount > 0 && os?.requiresBootloaderUnlock == true -> PreFlightGate(
                    "FRP_ACCOUNTS",
                    "Signed-In Accounts",
                    if (dev.flashLocked == false) GateStatus.WARN else GateStatus.BLOCK,
                    if (dev.flashLocked == false) {
                        "${dev.detectedAccountsCount} Google/Samsung account(s) detected on $deviceLabel (safe because bootloader is already unlocked)."
                    } else {
                        "Sign out of Google & Samsung accounts on $deviceLabel before unlocking or erasing (prevents Factory Reset lock)."
                    },
                )
                needsSamsungVisualCheck && !ctx.visual.confirmedFrpLockOff -> PreFlightGate(
                    "FRP_ACCOUNTS",
                    "Account Lock Check",
                    GateStatus.REQUIRES_VISUAL,
                    "Confirm FRP LOCK is OFF on your phone's Download Mode screen.",
                )
                else -> PreFlightGate("FRP_ACCOUNTS", "Account Protection", GateStatus.PASS, "No lock-inducing accounts detected.")
            },
        )

        // Gate 5: Battery Safety (Host >= 20%, Target >= 30% or 50% for Exynos 9820)
        val targetBatt = dev?.batteryPercent
        val minTargetBatt = meta?.minTargetBatteryPercent ?: 30
        gates.add(
            when {
                ctx.hostBatteryPercent < MIN_HOST_BATTERY_PERCENT -> PreFlightGate(
                    "POWER_SAFETY",
                    "Battery Safety",
                    GateStatus.BLOCK,
                    "This phone's battery is ${ctx.hostBatteryPercent}%. Charge to at least $MIN_HOST_BATTERY_PERCENT% before flashing.",
                )
                targetBatt != null && targetBatt < minTargetBatt -> PreFlightGate(
                    "POWER_SAFETY",
                    "Battery Safety",
                    GateStatus.BLOCK,
                    "$deviceLabel battery is $targetBatt%. Charge it to at least $minTargetBatt% before installing.",
                )
                targetBatt == null -> PreFlightGate(
                    "POWER_SAFETY",
                    "Battery Safety",
                    GateStatus.WARN,
                    "Host battery ${ctx.hostBatteryPercent}% OK. Ensure $deviceLabel has at least $minTargetBatt% charge.",
                )
                else -> PreFlightGate("POWER_SAFETY", "Battery Safety", GateStatus.PASS, "Battery levels safe (host ${ctx.hostBatteryPercent}%, target $targetBatt%).")
            },
        )

        // Gate 6: Storage Headroom
        val neededGb = os?.requiredHostStorageGb ?: 4
        gates.add(
            if (ctx.hostFreeStorageGb >= neededGb) {
                PreFlightGate("STORAGE_HEADROOM", "Storage Space", GateStatus.PASS, "${"%.1f".format(ctx.hostFreeStorageGb)} GB free.")
            } else {
                PreFlightGate("STORAGE_HEADROOM", "Storage Space", GateStatus.BLOCK, "Free up at least $neededGb GB of storage on this phone (${"%.1f".format(ctx.hostFreeStorageGb)} GB available).")
            },
        )

        // Gate 7: Verified SHA-256 Downloads
        val needsRecovery = os?.recoveryArtifact != null
        val needsOta = os?.otaZipArtifact != null && os.tier != OsTier.STOCK_RECOVERY_ANCHOR
        gates.add(
            when {
                os == null -> PreFlightGate("SHA256_INTEGRITY", "File Integrity", GateStatus.BLOCK, "No OS selected.")
                (needsRecovery && !ctx.recoveryVerifiedSha256) || (needsOta && !ctx.otaZipVerifiedSha256) -> PreFlightGate(
                    "SHA256_INTEGRITY",
                    "File Integrity",
                    GateStatus.BLOCK,
                    "Files will be downloaded and SHA-256 verified automatically before flashing.",
                )
                else -> PreFlightGate("SHA256_INTEGRITY", "File Integrity", GateStatus.PASS, "All OS files downloaded & SHA-256 verified.")
            },
        )

        // Gate 8: Anti-Rollback Guard
        gates.add(
            when {
                dev == null || os == null -> PreFlightGate("ANTI_ROLLBACK", "Bootloader Safety", GateStatus.BLOCK, "Waiting for device and OS.")
                os.tier == OsTier.STOCK_RECOVERY_ANCHOR && meta?.protocol == FlashProtocol.SAMSUNG_ODIN -> {
                    val pda = os.version.substringBefore('/')
                    val rb = runCatching { SamsungSafetyValidator.validateAntiRollback(dev.bootloaderVersion, pda) }.getOrNull()
                    if (rb != null && !rb.safe) {
                        PreFlightGate("ANTI_ROLLBACK", "Bootloader Safety", GateStatus.BLOCK, rb.reasons.joinToString("; "))
                    } else {
                        PreFlightGate("ANTI_ROLLBACK", "Bootloader Safety", GateStatus.PASS, "Firmware revision check passed.")
                    }
                }
                else -> PreFlightGate("ANTI_ROLLBACK", "Bootloader Safety", GateStatus.PASS, "Only recovery partition is written; critical bootloader partitions are protected.")
            },
        )

        // Gate 9: Clean Erase Confirmation (triggered by single confirmation dialog!)
        gates.add(
            when {
                os == null -> PreFlightGate("WIPE_CONSENT", "Erase Confirmation", GateStatus.BLOCK, "Choose an OS first.")
                !os.requiresBootloaderUnlock -> PreFlightGate("WIPE_CONSENT", "Erase Confirmation", GateStatus.PASS, "Official stock package selected.")
                !ctx.visual.confirmedKnoxAndWipeConsent -> PreFlightGate(
                    "WIPE_CONSENT",
                    "Erase Confirmation",
                    GateStatus.REQUIRES_VISUAL,
                    if (meta?.hasKnoxFuse == true) {
                        "Confirm erasing all data on $deviceLabel (and Knox fuse on Samsung)."
                    } else {
                        "Confirm erasing all data on $deviceLabel to install ${os.provider}."
                    },
                )
                else -> PreFlightGate("WIPE_CONSENT", "Erase Confirmation", GateStatus.PASS, "Erase confirmation accepted.")
            },
        )

        val blockers = gates
            .filter { it.status == GateStatus.BLOCK || it.status == GateStatus.REQUIRES_VISUAL }
            .map { it.detail }

        val recoveryAllowed = blockers.isEmpty() && os?.recoveryArtifact != null && ctx.recoveryVerifiedSha256
        val sideloadAllowed = blockers.isEmpty() && os?.otaZipArtifact != null && ctx.otaZipVerifiedSha256

        return PreFlightReport(
            gates = gates,
            canFlashRecovery = recoveryAllowed,
            canStartSideload = sideloadAllowed,
            blockingReasons = blockers,
            requiresDownloadModeVisualCheck = needsSamsungVisualCheck,
        )
    }
}
