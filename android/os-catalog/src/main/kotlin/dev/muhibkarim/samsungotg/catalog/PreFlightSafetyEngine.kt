package dev.muhibkarim.samsungotg.catalog

import dev.muhibkarim.samsungotg.loke.SamsungSafetyValidator
import dev.muhibkarim.samsungotg.modeswitcher.InspectedDeviceProfile

enum class GateStatus { PASS, WARN, REQUIRES_VISUAL, BLOCK }
data class PreFlightGate(val id: String, val title: String, val status: GateStatus, val detail: String)
data class VisualConfirmations(
    val confirmedKgChecking: Boolean = false,
    val confirmedOemLockOff: Boolean = false,
    val confirmedFrpLockOff: Boolean = false,
    val confirmedKnoxAndWipeConsent: Boolean = false,
)
data class PreFlightContext(
    val device: InspectedDeviceProfile?, val selectedOs: OsCatalogEntry?, val hostBatteryPercent: Int,
    val hostFreeStorageGb: Double, val recoveryVerifiedSha256: Boolean, val otaZipVerifiedSha256: Boolean,
    val visual: VisualConfirmations = VisualConfirmations(),
)
data class PreFlightReport(
    val gates: List<PreFlightGate>, val canFlashRecovery: Boolean, val canStartSideload: Boolean,
    val blockingReasons: List<String>, val requiresDownloadModeVisualCheck: Boolean = false,
)

object PreFlightSafetyEngine {
    const val MIN_HOST_BATTERY_PERCENT = 20

    fun evaluate(ctx: PreFlightContext): PreFlightReport {
        val dev = ctx.device; val os = ctx.selectedOs
        val meta = dev?.let { DeviceRegistry.resolve(it.codename, it.model, it.manufacturer, it.brand, it.marketName) }
        val label = meta?.displayName ?: "target phone"
        val needsSamsungVisual = meta?.protocol == FlashProtocol.SAMSUNG_ODIN && os?.requiresBootloaderUnlock == true && !(dev?.inspectedViaAdb == true && dev.flashLocked == false)
        val stockMajor = dev?.androidRelease?.substringBefore('.')?.toIntOrNull() ?: 0
        val oneUi8Locked = meta?.protocol == FlashProtocol.SAMSUNG_ODIN && dev?.isCustomOs == false && dev.flashLocked == true && stockMajor >= 16
        val minTargetBatt = meta?.minTargetBatteryPercent ?: 30
        val targetBatt = dev?.batteryPercent
        val neededGb = os?.requiredHostStorageGb ?: 4

        val gates = listOf(
            when {
                dev == null -> PreFlightGate("DEVICE_IDENTITY", "Device Connection", GateStatus.BLOCK, "Connect your target phone over USB first.")
                meta?.isLockedCarrierVariant == true && os?.requiresBootloaderUnlock == true -> PreFlightGate("DEVICE_IDENTITY", "Carrier Bootloader Lock", GateStatus.BLOCK, "$label (${dev.model}) is a permanently carrier-locked Samsung variant (North America U/U1/W or Japan SC-/J/D) whose bootloader cannot be unlocked.")
                os == null -> PreFlightGate("DEVICE_IDENTITY", "Operating System", GateStatus.BLOCK, "Choose a compatible Android version below.")
                !dev.codename.equals(os.codename, true) && !meta?.canonicalCodename.equals(os.codename, true) -> PreFlightGate("DEVICE_IDENTITY", "Device Match", GateStatus.BLOCK, "Connected phone (${meta?.canonicalCodename ?: dev.codename}) does not match selected OS (${os.codename}).")
                os.modelFilter != null && SamsungSafetyValidator.normalizeModelCode(dev.model) != os.modelFilter -> PreFlightGate("DEVICE_IDENTITY", "Exact Model Match", GateStatus.BLOCK, "Model ${dev.model} does not match stock package ${os.modelFilter}.")
                else -> PreFlightGate("DEVICE_IDENTITY", "Device Match", GateStatus.PASS, "Verified $label (${meta?.canonicalCodename ?: dev.codename}).")
            },
            when {
                dev == null || os == null -> PreFlightGate("FIRMWARE_BASELINE", "Firmware Baseline", GateStatus.BLOCK, "Waiting for device and OS selection.")
                meta?.requiresExynos9820Android12Baseline != true || !os.requiresAndroid12Baseline -> PreFlightGate("FIRMWARE_BASELINE", "Firmware Baseline", GateStatus.PASS, "No special base firmware upgrade required for $label.")
                SamsungSafetyValidator.validateAndroid12FirmwareBaseline(dev.androidRelease, dev.bootloaderVersion, meta.canonicalCodename).meetsBaseline ->
                    PreFlightGate("FIRMWARE_BASELINE", "Firmware Baseline", GateStatus.PASS, "$label meets the Android 12 firmware requirement.")
                else -> PreFlightGate("FIRMWARE_BASELINE", "Firmware Baseline", GateStatus.BLOCK, "Update $label to official Android 12 first before installing a custom OS.")
            },
            when {
                os == null -> PreFlightGate("BOOTLOADER_LOCK", "Bootloader Status", GateStatus.BLOCK, "Choose an OS first.")
                !os.requiresBootloaderUnlock -> PreFlightGate("BOOTLOADER_LOCK", "Bootloader Status", GateStatus.PASS, "Official stock firmware works on locked bootloaders.")
                oneUi8Locked -> PreFlightGate("BOOTLOADER_LOCK", "One UI 8 Bootloader Lock", GateStatus.BLOCK, "Samsung One UI 8 (Stock Android $stockMajor) permanently removed OEM Bootloader Unlocking globally.")
                dev?.flashLocked == true -> PreFlightGate("BOOTLOADER_LOCK", "Bootloader Locked", GateStatus.BLOCK, when (meta?.unlockMethod) {
                    UnlockMethodType.XIAOMI_WAIT_PERIOD -> "$label bootloader is locked. Xiaomi/Redmi/POCO require Xiaomi Community app unlock permission + Mi Account bind (7–30 day wait)."
                    UnlockMethodType.OEM_PORTAL_KEY, UnlockMethodType.CARRIER_OR_VENDOR_LOCKED -> "$label bootloader is locked. ${meta.vendorUnlockNote}"
                    else -> "$label bootloader is still locked. Tap 'Unlock Bootloader' below to unlock it once before installing."
                })
                needsSamsungVisual && (!ctx.visual.confirmedKgChecking || !ctx.visual.confirmedOemLockOff) ->
                    PreFlightGate("BOOTLOADER_LOCK", "Download Mode Check", GateStatus.REQUIRES_VISUAL, "Confirm OEM LOCK is OFF (U) and KG STATUS is CHECKING on Download Mode.")
                else -> PreFlightGate("BOOTLOADER_LOCK", "Bootloader Status", GateStatus.PASS, "Bootloader is unlocked and ready.")
            },
            when {
                dev == null -> PreFlightGate("FRP_ACCOUNTS", "Account Protection", GateStatus.BLOCK, "Waiting for device connection.")
                dev.hasDeviceOwner -> PreFlightGate("FRP_ACCOUNTS", "Work / MDM Lock", GateStatus.BLOCK, "A Work/Enterprise Device Owner is active on $label. Remove it before wiping.")
                dev.detectedAccountsCount > 0 && os?.requiresBootloaderUnlock == true -> PreFlightGate(
                    "FRP_ACCOUNTS", "Signed-In Accounts", if (dev.flashLocked == false) GateStatus.WARN else GateStatus.BLOCK,
                    if (dev.flashLocked == false) "${dev.detectedAccountsCount} Google/Samsung account(s) detected on $label (safe because bootloader is already unlocked)."
                    else "Sign out of Google & Samsung accounts on $label before unlocking or erasing (prevents Factory Reset lock).",
                )
                needsSamsungVisual && !ctx.visual.confirmedFrpLockOff -> PreFlightGate("FRP_ACCOUNTS", "Account Lock Check", GateStatus.REQUIRES_VISUAL, "Confirm FRP LOCK is OFF on Download Mode.")
                else -> PreFlightGate("FRP_ACCOUNTS", "Account Protection", GateStatus.PASS, "No lock-inducing accounts detected.")
            },
            when {
                ctx.hostBatteryPercent < MIN_HOST_BATTERY_PERCENT -> PreFlightGate("POWER_SAFETY", "Battery Safety", GateStatus.BLOCK, "This phone's battery is ${ctx.hostBatteryPercent}%. Charge to at least $MIN_HOST_BATTERY_PERCENT%.")
                targetBatt != null && targetBatt < minTargetBatt -> PreFlightGate("POWER_SAFETY", "Battery Safety", GateStatus.BLOCK, "$label battery is $targetBatt%. Charge it to at least $minTargetBatt%.")
                targetBatt == null -> PreFlightGate("POWER_SAFETY", "Battery Safety", GateStatus.WARN, "Host battery ${ctx.hostBatteryPercent}% OK. Ensure $label has at least $minTargetBatt% charge.")
                else -> PreFlightGate("POWER_SAFETY", "Battery Safety", GateStatus.PASS, "Battery levels safe (host ${ctx.hostBatteryPercent}%, target $targetBatt%).")
            },
            if (ctx.hostFreeStorageGb >= neededGb) PreFlightGate("STORAGE_HEADROOM", "Storage Space", GateStatus.PASS, "${"%.1f".format(ctx.hostFreeStorageGb)} GB free.")
            else PreFlightGate("STORAGE_HEADROOM", "Storage Space", GateStatus.BLOCK, "Free up at least $neededGb GB on this phone (${"%.1f".format(ctx.hostFreeStorageGb)} GB available)."),
            when {
                os == null -> PreFlightGate("SHA256_INTEGRITY", "File Integrity", GateStatus.BLOCK, "No OS selected.")
                (os.recoveryArtifact != null && !ctx.recoveryVerifiedSha256) || (os.otaZipArtifact != null && os.tier != OsTier.STOCK_RECOVERY_ANCHOR && !ctx.otaZipVerifiedSha256) ->
                    PreFlightGate("SHA256_INTEGRITY", "File Integrity", GateStatus.BLOCK, "Files will be downloaded and SHA-256 verified automatically before flashing.")
                else -> PreFlightGate("SHA256_INTEGRITY", "File Integrity", GateStatus.PASS, "All OS files downloaded & SHA-256 verified.")
            },
            when {
                dev == null || os == null -> PreFlightGate("ANTI_ROLLBACK", "Bootloader Safety", GateStatus.BLOCK, "Waiting for device and OS.")
                os.tier == OsTier.STOCK_RECOVERY_ANCHOR && meta?.protocol == FlashProtocol.SAMSUNG_ODIN -> {
                    val rb = runCatching { SamsungSafetyValidator.validateAntiRollback(dev.bootloaderVersion, os.version.substringBefore('/')) }.getOrNull()
                    if (rb != null && !rb.safe) PreFlightGate("ANTI_ROLLBACK", "Bootloader Safety", GateStatus.BLOCK, rb.reasons.joinToString("; "))
                    else PreFlightGate("ANTI_ROLLBACK", "Bootloader Safety", GateStatus.PASS, "Firmware revision check passed.")
                }
                else -> PreFlightGate("ANTI_ROLLBACK", "Bootloader Safety", GateStatus.PASS, "Only recovery partition is written; critical bootloader partitions are protected.")
            },
            when {
                os == null -> PreFlightGate("WIPE_CONSENT", "Erase Confirmation", GateStatus.BLOCK, "Choose an OS first.")
                !os.requiresBootloaderUnlock -> PreFlightGate("WIPE_CONSENT", "Erase Confirmation", GateStatus.PASS, "Official stock package selected.")
                !ctx.visual.confirmedKnoxAndWipeConsent -> PreFlightGate(
                    "WIPE_CONSENT", "Erase Confirmation", GateStatus.REQUIRES_VISUAL,
                    if (meta?.hasKnoxFuse == true) "Confirm erasing all data on $label (and Knox fuse on Samsung)." else "Confirm erasing all data on $label to install ${os.provider}.",
                )
                else -> PreFlightGate("WIPE_CONSENT", "Erase Confirmation", GateStatus.PASS, "Erase confirmation accepted.")
            },
        )
        val blockers = gates.filter { it.status == GateStatus.BLOCK || it.status == GateStatus.REQUIRES_VISUAL }.map { it.detail }
        return PreFlightReport(gates, blockers.isEmpty() && os?.recoveryArtifact != null && ctx.recoveryVerifiedSha256, blockers.isEmpty() && os?.otaZipArtifact != null && ctx.otaZipVerifiedSha256, blockers, needsSamsungVisual)
    }
}
