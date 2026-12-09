package dev.muhibkarim.samsungotg.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.muhibkarim.samsungotg.app.BuildConfig
import dev.muhibkarim.samsungotg.app.usb.ShizukuState
import dev.muhibkarim.samsungotg.catalog.*

// Semantic color palette for clear non-technical visual cues:
// RED = irreversible risk / disclaimer / error / blocker / delete
// AMBER = caution / required hardware action / locked bootloader / untested model
// BLUE = active progress / step guidance / reassurance info
// GREEN = verified / completed step / single active primary action / success
private object FlasherPalette {
    val PageBg = Color(0xFFF3F5F8)
    val InkDark = Color(0xFF0F1C2E)
    val InkBody = Color(0xFF334155)
    val InkMuted = Color(0xFF64748B)
    val SlateBg = Color(0xFFF8FAFC)
    val SlateBorder = Color(0xFFE2E8F0)

    val RedBg = Color(0xFFFFF1F2)
    val RedBorder = Color(0xFFDC2626)
    val RedTitle = Color(0xFF991B1B)
    val RedText = Color(0xFF7F1D1D)

    val AmberBg = Color(0xFFFFFBEB)
    val AmberBorder = Color(0xFFD97706)
    val AmberTitle = Color(0xFF92400E)
    val AmberText = Color(0xFF78350F)

    val BlueBg = Color(0xFFEFF6FF)
    val BlueBorder = Color(0xFF0B5FFF)
    val BlueTitle = Color(0xFF1E3A8A)
    val BlueText = Color(0xFF1E40AF)

    val GreenBg = Color(0xFFECFDF5)
    val GreenBorder = Color(0xFF0E7A48)
    val GreenTitle = Color(0xFF065F46)
    val GreenText = Color(0xFF047857)
}

private const val GITHUB_REPO_URL = "https://github.com/muhib-karim/samsung-otg-flasher"
private const val WEB_FLASHER_URL = "https://muhib-karim.github.io/samsung-otg-flasher/"
private const val GITHUB_BUG_URL = "https://github.com/muhib-karim/samsung-otg-flasher/issues/new?template=bug_report.md"
private const val GITHUB_FEEDBACK_URL = "https://github.com/muhib-karim/samsung-otg-flasher/issues/new?template=device_test_report.md"
private const val GITHUB_COMPAT_URL = "https://github.com/muhib-karim/samsung-otg-flasher/blob/main/COMPATIBILITY.md"
private const val GITHUB_SAFETY_GUIDE_URL = "https://github.com/muhib-karim/samsung-otg-flasher/blob/main/SAFETY-AND-REGIONS.md"
private const val GITHUB_LICENSE_URL = "https://github.com/muhib-karim/samsung-otg-flasher/blob/main/LICENSE"

@Composable
internal fun UniversalFlasherScreen(
    state: UiState,
    onScanUsb: () -> Unit,
    onCancelActive: () -> Unit,
    onBannerSecondaryAction: () -> Unit,
    onRetryInspect: () -> Unit,
    onDirectDownloadMode: () -> Unit,
    onEnableAutoUsb: () -> Unit,
    onOpenUsbSettings: () -> Unit,
    onInstallAppUpdate: () -> Unit,
    onPrepareUnlock: () -> Unit,
    onGetMotoUnlockData: () -> Unit,
    onUnlockWithKey: (String, Boolean) -> Unit,
    onPreDownloadOs: () -> Unit,
    onTriggerRecoveryReboot: () -> Unit,
    onCloseOdinForManualRecovery: () -> Unit,
    onChooseDownloadFolder: () -> Unit,
    onResetDownloadFolder: () -> Unit,
    onDeleteOsDownloads: (OsCatalogEntry) -> Unit,
    onClearAllDownloads: () -> Unit,
    onDismissInstallComplete: () -> Unit,
    onOneTapAutoCheck: () -> Unit,
    onManualDeviceLookup: (String) -> Unit,
    onConfirmAndInstall: () -> Unit,
    onSelectOs: (OsCatalogEntry) -> Unit,
    onSetIncludeGapps: (Boolean) -> Unit,
    onAddGappsOnly: () -> Unit,
    onUpdateVisual: ((VisualConfirmations) -> VisualConfirmations) -> Unit,
    onToggleUnlockWizard: () -> Unit,
    onToggleAdvanced: () -> Unit,
    onStartDemo: () -> Unit,
    onReadOnlyPitTest: () -> Unit,
    onFlashRecoveryDryRun: () -> Unit,
    onRunSideload: () -> Unit,
    onRunGappsSideload: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onClearLog: () -> Unit,
) {
    val deviceMeta = remember(state.inspectedDevice) {
        state.inspectedDevice?.let { d ->
            DeviceRegistry.resolve(d.codename, d.model, d.manufacturer, d.brand, d.marketName)
        }
    }
    val safety = remember(
        state.inspectedDevice,
        state.selectedOsId,
        state.catalogEntries,
        state.hostBatteryPercent,
        state.hostFreeStorageGb,
        state.recoverySha256,
        state.otaZipSha256,
        state.visualConfirmations,
    ) {
        PreFlightSafetyEngine.evaluate(
            PreFlightContext(
                device = state.inspectedDevice,
                selectedOs = state.selectedOs,
                hostBatteryPercent = state.hostBatteryPercent,
                hostFreeStorageGb = state.hostFreeStorageGb,
                recoveryVerifiedSha256 = state.recoverySha256 != null,
                otaZipVerifiedSha256 = state.otaZipSha256 != null,
                visual = state.visualConfirmations,
            ),
        )
    }

    var showInstallConfirmDialog by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }
    var showAboutExpanded by remember { mutableStateOf(false) }
    var showRegionalAdvisory by remember(state.inspectedDevice?.codename, state.inspectedDevice?.model) {
        val m = state.inspectedDevice?.let { d ->
            DeviceRegistry.resolve(d.codename, d.model, d.manufacturer, d.brand, d.marketName)
        }
        mutableStateOf(
            m != null && (
                m.isChinaHkSnapdragonSamsung ||
                    m.unlockMethod == UnlockMethodType.XIAOMI_WAIT_PERIOD ||
                    m.unlockMethod == UnlockMethodType.OEM_PORTAL_KEY ||
                    m.unlockMethod == UnlockMethodType.CARRIER_OR_VENDOR_LOCKED
                ),
        )
    }
    val listState = rememberLazyListState()

    val isConnected = state.modeLabel != "DISCONNECTED"
    val installableEntries = remember(state.catalogEntries) {
        state.catalogEntries.filter { it.tier != OsTier.STOCK_RECOVERY_ANCHOR }
    }
    val realBlockers = safety.gates.filter { it.status == GateStatus.BLOCK && it.id != "SHA256_INTEGRITY" }
    val missingDownloadModeVisual = safety.requiresDownloadModeVisualCheck && (
        !state.visualConfirmations.confirmedKgChecking ||
            !state.visualConfirmations.confirmedOemLockOff ||
            !state.visualConfirmations.confirmedFrpLockOff
        )

    val step4Active = state.pipelineStage == AutoPipelineStage.WAITING_USER_HOLD_RECOVERY_REBOOT ||
        state.pipelineStage == AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD ||
        state.modeLabel == "RECOVERY_ADB" ||
        state.installCompletedOsTitle != null

    val step1Done = isConnected && state.inspectedDevice != null && state.inspectedDevice.flashLocked != true
    val step2Done = state.selectedOs != null &&
        state.selectedOs?.otaZipArtifact != null &&
        (state.selectedOs?.recoveryArtifact == null || state.recoverySha256 != null) &&
        state.otaZipSha256 != null
    val step3Done = step4Active

    // Smoothly auto-scroll chronologically down whenever Step 4 or Done appears
    LaunchedEffect(state.pipelineStage, state.modeLabel, state.installCompletedOsTitle) {
        if (step4Active) {
            val total = listState.layoutInfo.totalItemsCount
            if (total >= 3) {
                runCatching { listState.animateScrollToItem((total - 3).coerceAtLeast(0)) }
            }
        }
    }

    // Confirm Erase & Flash Recovery Modal (clear red warnings + disclaimer)
    if (showInstallConfirmDialog && state.selectedOs != null) {
        val os = state.selectedOs!!
        val targetName = deviceMeta?.displayName ?: "your connected phone"
        AlertDialog(
            onDismissRequest = { showInstallConfirmDialog = false },
            title = { Text("Erase & Install ${os.provider} ${os.version}?", fontWeight = FontWeight.Bold, color = FlasherPalette.RedTitle) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(color = FlasherPalette.RedBg, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, FlasherPalette.RedBorder)) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("WARNING — READ BEFORE CONTINUING:", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = FlasherPalette.RedTitle)
                            Text("• ALL photos, apps, and data on $targetName will be permanently erased.", fontSize = 12.sp, color = FlasherPalette.RedText)
                            if (deviceMeta?.hasKnoxFuse == true) {
                                Text("• Samsung Knox warranty fuse (0x1) will permanently trip.", fontSize = 12.sp, color = FlasherPalette.RedText)
                            }
                            Text("• Keep the USB-C cable connected until the entire process completes. Use at your own risk.", fontSize = 12.sp, color = FlasherPalette.RedText)
                        }
                    }
                    Text(
                        when {
                            os.gappsPolicy == GappsPolicy.INCLUDED_GAPPS ->
                                "Next: Downloads & verifies ${os.title} (Google Play Store BUILT-IN — no extra GApps needed!), then prepares Custom Recovery on $targetName."
                            os.gappsPolicy == GappsPolicy.BUILT_IN_MICROG ->
                                "Next: Downloads & SHA-256 verifies ${os.title} (MicroG built-in — no MindTheGapps needed!), then flashes Custom Recovery to $targetName."
                            os.gappsPolicy == GappsPolicy.SANDBOXED_GPLAY ->
                                "Next: GrapheneOS uses Sandboxed Google Play (installed inside OS after boot). First-time installs should use the official GrapheneOS Web Installer to preserve bootloader re-locking."
                            state.includeGapps ->
                                "Next: Downloads & SHA-256 verifies ${os.title} + Google Apps (MindTheGapps), flashes Custom Recovery, and installs BOTH in Recovery before first boot."
                            else ->
                                "Next: Installs pure de-Googled ${os.title} WITHOUT Google Play Store. (Want Play Store? Cancel and select 'Include Google Apps' in Step 2 first!)"
                        },
                        fontSize = 12.sp,
                        color = FlasherPalette.InkBody,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showInstallConfirmDialog = false
                        onConfirmAndInstall()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = FlasherPalette.GreenBorder),
                ) {
                    Text("I Understand — Erase & Start", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showInstallConfirmDialog = false }) {
                    Text("Cancel", color = FlasherPalette.InkBody)
                }
            },
        )
    }

    // Top-Bar Quick About, Disclaimer, License & Feedback Modal
    if (showAboutDialog) {
        AlertDialog(
            onDismissRequest = { showAboutDialog = false },
            title = { Text("Universal Android Flasher v${BuildConfig.VERSION_NAME}", fontWeight = FontWeight.Bold, color = FlasherPalette.InkDark) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Universal Phone-to-Phone Android & Samsung OS Installer created by Muhib Karim.",
                        fontSize = 12.sp,
                        color = FlasherPalette.InkBody,
                    )
                    Surface(color = FlasherPalette.GreenBg, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, FlasherPalette.GreenBorder)) {
                        Text(
                            "Verified Live on Hardware: Samsung Galaxy S10+ (SM-G975F / beyond2lte) — Stock Android 12 -> LineageOS 23.2 (Android 16) via Galaxy S23 Ultra OTG. Supports 370+ LineageOS / 38-OEM devices + 298 /e/OS models across 12 live OS ecosystems + Universal Project Treble GSI for thousands of unlockable Android phones worldwide!",
                            fontSize = 11.sp,
                            color = FlasherPalette.GreenTitle,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                    Surface(color = FlasherPalette.RedBg, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, FlasherPalette.RedBorder)) {
                        Text(
                            "DISCLAIMER: Unlocking bootloaders and flashing custom OSes carries risk of data loss, tripped Samsung Knox (0x1), or software/hardware bricking if interrupted or misused. Provided AS-IS with NO warranty. Muhib Karim and contributors accept NO responsibility for damage or data loss.",
                            fontSize = 11.sp,
                            color = FlasherPalette.RedText,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                    Surface(color = FlasherPalette.BlueBg, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, FlasherPalette.BlueBorder)) {
                        Text(
                            "LICENSE (Apache-2.0 · Attribution Required): Free & open-source. Anyone reusing, modifying, or redistributing this app or code MUST credit Muhib Karim and preserve the LICENSE & NOTICE attribution.",
                            fontSize = 11.sp,
                            color = FlasherPalette.BlueTitle,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onOpenUrl(GITHUB_BUG_URL) },
                            colors = ButtonDefaults.buttonColors(containerColor = FlasherPalette.RedBorder),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Report Issue", fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = { onOpenUrl(WEB_FLASHER_URL) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Web Flasher", fontSize = 11.sp, maxLines = 1)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAboutDialog = false }) { Text("Close") }
            },
        )
    }

    Surface(modifier = Modifier.fillMaxSize(), color = FlasherPalette.PageBg) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // HEADER
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Universal Android Flasher",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = FlasherPalette.InkDark,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val badgeColor = if (isConnected) FlasherPalette.GreenBorder else FlasherPalette.InkMuted
                        val badgeText = when {
                            state.demoMode -> "v${BuildConfig.VERSION_NAME} · Demo Mode"
                            isConnected -> "v${BuildConfig.VERSION_NAME} · Connected (${state.modeLabel})"
                            state.shizukuState == ShizukuState.READY -> "v${BuildConfig.VERSION_NAME} · Auto-USB Ready"
                            else -> "v${BuildConfig.VERSION_NAME} · Universal Android & Samsung"
                        }
                        Text(badgeText, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = badgeColor)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { showAboutDialog = true }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Text("About", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = FlasherPalette.InkBody)
                        }
                        OutlinedButton(onClick = onScanUsb, enabled = !state.busy, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                            Text("Scan", maxLines = 1)
                        }
                    }
                }
            }

            // AUTOMATIC 1-TAP IN-APP UPDATE BANNER (with inline TOP_UPDATE progress)
            state.availableUpdate?.let { upd ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = FlasherPalette.GreenBg),
                        border = BorderStroke(1.5.dp, FlasherPalette.GreenBorder),
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text("Update Ready: ${upd.tagName}", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = FlasherPalette.GreenTitle)
                                    val mb = if (upd.apkSizeBytes > 0) "${"%.1f".format(upd.apkSizeBytes / (1024.0 * 1024.0))} MB · " else ""
                                    Text("${mb}Installs in-place (SHA-256 verified)", fontSize = 11.sp, color = FlasherPalette.GreenText)
                                }
                                Button(
                                    onClick = onInstallAppUpdate,
                                    enabled = !state.busy,
                                    colors = ButtonDefaults.buttonColors(containerColor = FlasherPalette.GreenBorder),
                                ) {
                                    Text("Update", maxLines = 1, fontWeight = FontWeight.Bold)
                                }
                            }
                            state.transferBanner?.takeIf { it.placement == BannerPlacement.TOP_UPDATE }?.let { tb ->
                                InlineProgressCard(tb, onCancelActive, onBannerSecondaryAction)
                            }
                        }
                    }
                }
            }

            // =========================================================================
            // STEP 1: CONNECT TARGET PHONE
            // =========================================================================
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color.White),
                    border = if (step1Done) BorderStroke(1.dp, FlasherPalette.GreenBorder) else null,
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        StepHeaderRow(
                            stepLabel = if (step1Done) "✓ Step 1" else "Step 1",
                            title = "Connect Target Phone",
                            completed = step1Done,
                        )
                        Text(state.deviceSummary, fontSize = 13.sp, color = FlasherPalette.InkBody)

                        state.inspectedDevice?.let { d ->
                            val meta = deviceMeta ?: DeviceRegistry.resolve(d.codename, d.model, d.manufacturer, d.brand, d.marketName)
                            val lockLabel = when (d.flashLocked) {
                                false -> "Unlocked"
                                true -> "Locked"
                                null -> if (meta.protocol == FlashProtocol.SAMSUNG_ODIN) "Confirm in Step 3" else "Unknown"
                            }
                            val cardBg = when {
                                meta.isLockedCarrierVariant -> FlasherPalette.RedBg
                                d.flashLocked == true -> FlasherPalette.AmberBg
                                else -> FlasherPalette.GreenBg
                            }
                            val cardBorder = when {
                                meta.isLockedCarrierVariant -> FlasherPalette.RedBorder
                                d.flashLocked == true -> FlasherPalette.AmberBorder
                                else -> FlasherPalette.GreenBorder
                            }
                            val titleFg = when {
                                meta.isLockedCarrierVariant -> FlasherPalette.RedTitle
                                d.flashLocked == true -> FlasherPalette.AmberTitle
                                else -> FlasherPalette.GreenTitle
                            }
                            val subFg = when {
                                meta.isLockedCarrierVariant -> FlasherPalette.RedText
                                d.flashLocked == true -> FlasherPalette.AmberText
                                else -> FlasherPalette.GreenText
                            }
                            val protoTag = if (meta.protocol == FlashProtocol.FASTBOOT) "Android Fastboot" else "Samsung Odin"

                            Surface(
                                color = cardBg,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, cardBorder),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Text(meta.displayName, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = titleFg, modifier = Modifier.weight(1f))
                                        Surface(
                                            color = if (meta.hardwareVerified) FlasherPalette.GreenBorder else FlasherPalette.AmberBorder,
                                            shape = RoundedCornerShape(999.dp),
                                        ) {
                                            Text(
                                                if (meta.hardwareVerified) "✓ Tested on Hardware" else "Community / Untested",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                    Text("${d.model} (${meta.canonicalCodename}) · $protoTag", fontSize = 12.sp, color = subFg)
                                    Text(
                                        "Android ${d.androidRelease.ifBlank { "?" }} · Battery ${d.batteryPercent?.let { "$it%" } ?: "?"} · Bootloader: $lockLabel" +
                                            (if (d.trebleEnabled) " · Treble OK" else ""),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = subFg,
                                    )
                                }
                            }

                            state.hardwareSpec?.let { spec ->
                                Surface(
                                    color = FlasherPalette.BlueBg,
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, FlasherPalette.BlueBorder),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(Modifier.padding(9.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(
                                            "✓ Live Official Hardware Spec (${spec.vendor} ${spec.name})",
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 11.sp,
                                            color = FlasherPalette.BlueTitle,
                                        )
                                        val stackDesc = if (spec.bootStackPartitions.isNotEmpty()) {
                                            "Auto boot-stack: ${spec.bootStackPartitions.joinToString(" + ")} -> ${spec.recoveryPartitionName}"
                                        } else {
                                            "Recovery partition: ${spec.recoveryPartitionName}"
                                        }
                                        Text(
                                            "$stackDesc · ${if (spec.isAbDevice) "A/B Seamless Slots" else "Single-Slot"}" +
                                                (spec.requiredStockAndroidVersion?.let { " · Stock Android $it Baseline" } ?: ""),
                                            fontSize = 11.sp,
                                            color = FlasherPalette.BlueText,
                                        )
                                        if (spec.recoveryBootCombo.isNotBlank()) {
                                            Text("Recovery combo: ${spec.recoveryBootCombo}", fontSize = 10.sp, color = FlasherPalette.BlueText)
                                        }
                                    }
                                }
                            }

                            if (meta.isLockedCarrierVariant) {
                                Surface(
                                    color = FlasherPalette.RedBg,
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.5.dp, FlasherPalette.RedBorder),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        "BLOCKED — CARRIER-LOCKED MODEL: ${meta.displayName} (${d.model}) is a permanently carrier-locked Samsung variant (North America U/U1/W or Japan SC-/J/D) whose bootloader cannot be unlocked. Flashing custom OSes is permanently blocked by hardware.",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = FlasherPalette.RedTitle,
                                        modifier = Modifier.padding(10.dp),
                                    )
                                }
                            } else if (meta.isChinaHkSnapdragonSamsung) {
                                Surface(
                                    color = FlasherPalette.AmberBg,
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.5.dp, FlasherPalette.AmberBorder),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        "REGIONAL CHIPSET NOTE (${d.model}): Hong Kong / Taiwan / China Open Snapdragon Samsung models are unlockable, but use a DIFFERENT chipset & codename than Global Exynos ('F'/'B'/'N'). NEVER cross-flash Exynos images onto a '0' Snapdragon device!",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = FlasherPalette.AmberTitle,
                                        modifier = Modifier.padding(10.dp),
                                    )
                                }
                            }

                            if (meta.regionalWarnings.isNotEmpty()) {
                                Surface(
                                    color = FlasherPalette.AmberBg,
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, FlasherPalette.AmberBorder),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                "${meta.vendor} Regional & Safety Rules",
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 12.sp,
                                                color = FlasherPalette.AmberTitle,
                                                modifier = Modifier.weight(1f),
                                            )
                                            TextButton(
                                                onClick = { showRegionalAdvisory = !showRegionalAdvisory },
                                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                            ) {
                                                Text(
                                                    if (showRegionalAdvisory) "Hide ▲" else "Read ▼",
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = FlasherPalette.AmberTitle,
                                                )
                                            }
                                        }
                                        if (showRegionalAdvisory) {
                                            if (meta.vendorUnlockNote.isNotBlank()) {
                                                Text(meta.vendorUnlockNote, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = FlasherPalette.AmberText)
                                            }
                                            meta.regionalWarnings.forEach { warn ->
                                                Text("• $warn", fontSize = 11.sp, color = FlasherPalette.AmberText)
                                            }
                                            Surface(
                                                color = FlasherPalette.RedBg,
                                                shape = RoundedCornerShape(6.dp),
                                                border = BorderStroke(1.dp, FlasherPalette.RedBorder),
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Text(
                                                    meta.neverRelockWarning,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = FlasherPalette.RedTitle,
                                                    modifier = Modifier.padding(8.dp),
                                                )
                                            }
                                            TextButton(
                                                onClick = { onOpenUrl(GITHUB_SAFETY_GUIDE_URL) },
                                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                            ) {
                                                Text("Open Full Safety & Regions Guide ->", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = FlasherPalette.BlueBorder)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Step 1 Status / Warning Banner (Red for errors/warnings, Blue for info)
                        state.pipelineMessage?.let { msg ->
                            val bg = if (state.isWarningMessage) FlasherPalette.RedBg else FlasherPalette.BlueBg
                            val border = if (state.isWarningMessage) FlasherPalette.RedBorder else FlasherPalette.BlueBorder
                            val fg = if (state.isWarningMessage) FlasherPalette.RedTitle else FlasherPalette.BlueTitle
                            Surface(color = bg, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, border), modifier = Modifier.fillMaxWidth()) {
                                Text(msg, fontSize = 12.sp, fontWeight = if (state.isWarningMessage) FontWeight.SemiBold else FontWeight.Normal, color = fg, modifier = Modifier.padding(10.dp))
                            }
                        }

                        // Step 1 Inline Progress (only when active in Step 1!)
                        state.transferBanner?.takeIf { it.placement == BannerPlacement.STEP_1_PHONE }?.let { tb ->
                            InlineProgressCard(tb, onCancelActive, onBannerSecondaryAction)
                        }

                        if (isConnected) {
                            if (state.inspectedDevice == null && (state.modeLabel == "ADB" || state.modeLabel == "CDC_ACM")) {
                                if (state.isSamsungConnected) {
                                    Button(onClick = onDirectDownloadMode, modifier = Modifier.fillMaxWidth()) {
                                        Text("Continue in Download Mode (No USB Debugging Needed)", maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                                if (state.modeLabel == "ADB") {
                                    OutlinedButton(onClick = onRetryInspect, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                                        Text("Retry Connecting to Phone", maxLines = 1)
                                    }
                                }
                            }
                        } else {
                            // First-Time Non-Technical Quick Start + Risk Disclaimer
                            Surface(color = FlasherPalette.SlateBg, shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, FlasherPalette.SlateBorder), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text("First-Time Quick Start (1 min)", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = FlasherPalette.InkDark)
                                    Text("1. Back up important photos/files from the phone you want to flash.", fontSize = 12.sp, color = FlasherPalette.InkBody)
                                    Text("2. On that target phone: Settings -> About phone -> tap Build number 7x -> Developer options -> turn ON 'OEM unlocking' & 'USB debugging'.", fontSize = 12.sp, color = FlasherPalette.InkBody)
                                    Text("3. Plug both phones together with a USB-C cable — this phone downloads the OS and flashes it across the cable.", fontSize = 12.sp, color = FlasherPalette.InkBody)
                                }
                            }
                            Surface(color = FlasherPalette.RedBg, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, FlasherPalette.RedBorder), modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    "Use carefully at your own risk: unlocking & flashing erases all data on the target phone. Always back up first. Provided AS-IS with no warranty.",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = FlasherPalette.RedTitle,
                                    modifier = Modifier.padding(9.dp),
                                )
                            }
                            when (state.shizukuState) {
                                ShizukuState.NEEDS_PERMISSION -> {
                                    Button(onClick = onEnableAutoUsb, modifier = Modifier.fillMaxWidth()) {
                                        Text("Enable Auto USB Host Mode (Shizuku)", maxLines = 1, fontWeight = FontWeight.SemiBold)
                                    }
                                    OutlinedButton(onClick = onOpenUsbSettings, modifier = Modifier.fillMaxWidth()) {
                                        Text("Open Android USB Settings", maxLines = 1)
                                    }
                                }
                                ShizukuState.READY -> {
                                    Button(onClick = onEnableAutoUsb, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                                        Text("Auto-Switch USB to Host + Charging", maxLines = 1, fontWeight = FontWeight.SemiBold)
                                    }
                                    OutlinedButton(onClick = onOpenUsbSettings, modifier = Modifier.fillMaxWidth()) {
                                        Text("Open Android USB Settings", maxLines = 1)
                                    }
                                }
                                ShizukuState.NOT_RUNNING -> {
                                    OutlinedButton(onClick = onOpenUsbSettings, modifier = Modifier.fillMaxWidth()) {
                                        Text("Open Android USB Settings", maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // CONTEXTUAL STEP 1B: ONE-TIME BOOTLOADER UNLOCK (ONLY when locked!)
            if (state.inspectedDevice?.flashLocked == true && deviceMeta?.isLockedCarrierVariant != true) {
                item {
                    val meta = deviceMeta!!
                    val dev = state.inspectedDevice
                    val isFastboot = meta.protocol == FlashProtocol.FASTBOOT
                    val stockMajor = dev.androidRelease.substringBefore('.').toIntOrNull() ?: 0
                    val isOneUi8Locked = !isFastboot && !dev.isCustomOs && stockMajor >= 16
                    val isVendorBlocked = meta.unlockMethod == UnlockMethodType.CARRIER_OR_VENDOR_LOCKED || isOneUi8Locked
                    Card(
                        colors = CardDefaults.cardColors(containerColor = if (isVendorBlocked) FlasherPalette.RedBg else FlasherPalette.AmberBg),
                        border = BorderStroke(2.dp, if (isVendorBlocked) FlasherPalette.RedBorder else FlasherPalette.AmberBorder),
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                if (isVendorBlocked) "Bootloader Unlock Unavailable on This Firmware" else "Action Needed: One-Time Bootloader Unlock",
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                color = if (isVendorBlocked) FlasherPalette.RedTitle else FlasherPalette.AmberTitle,
                            )
                            if (isOneUi8Locked) {
                                Text(
                                    "Samsung One UI 8 (Stock Android $stockMajor) permanently removed OEM Bootloader Unlocking globally. Stock One UI 8 Samsung phones cannot unlock their bootloader for custom OS installation.",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = FlasherPalette.RedText,
                                )
                            } else if (meta.unlockMethod == UnlockMethodType.CARRIER_OR_VENDOR_LOCKED) {
                                Text(meta.vendorUnlockNote, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = FlasherPalette.RedText)
                            } else {
                                Surface(color = FlasherPalette.RedBg, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.5.dp, FlasherPalette.RedBorder), modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        "WARNING: Unlocking the bootloader permanently erases ALL photos, apps, and data on ${meta.displayName}. Back up anything important first!",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = FlasherPalette.RedTitle,
                                        modifier = Modifier.padding(10.dp),
                                    )
                                }
                                if (meta.unlockMethod == UnlockMethodType.XIAOMI_WAIT_PERIOD || meta.unlockMethod == UnlockMethodType.OEM_PORTAL_KEY) {
                                    Surface(color = Color.White, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, FlasherPalette.AmberBorder), modifier = Modifier.fillMaxWidth()) {
                                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(
                                                "Manufacturer Prerequisite (${meta.vendor}): ${meta.vendorUnlockNote}",
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = FlasherPalette.AmberTitle,
                                            )
                                            val isMoto = meta.vendor.equals("Motorola", ignoreCase = true)
                                            val isSony = meta.vendor.equals("Sony", ignoreCase = true)
                                            if ((isMoto || isSony) && state.modeLabel == "FASTBOOT") {
                                                var oemKeyText by remember { mutableStateOf("") }
                                                if (isMoto) {
                                                    OutlinedButton(
                                                        onClick = onGetMotoUnlockData,
                                                        enabled = !state.busy,
                                                        modifier = Modifier.fillMaxWidth(),
                                                    ) {
                                                        Text("1. Read Motorola Unlock Data (fastboot oem get_unlock_data)", fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    }
                                                    state.oemUnlockDataOutput?.let { out ->
                                                        Surface(color = Color(0xFF0D1520), shape = RoundedCornerShape(6.dp), modifier = Modifier.fillMaxWidth()) {
                                                            Text(out, color = Color(0xFF93C5FD), fontFamily = FontFamily.Monospace, fontSize = 10.sp, modifier = Modifier.padding(8.dp))
                                                        }
                                                    }
                                                }
                                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                                    OutlinedTextField(
                                                        value = oemKeyText,
                                                        onValueChange = { oemKeyText = it },
                                                        placeholder = { Text(if (isSony) "Sony IMEI unlock key" else "Motorola 20-char unlock key", fontSize = 12.sp) },
                                                        singleLine = true,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                    Button(
                                                        onClick = { onUnlockWithKey(oemKeyText, isSony) },
                                                        enabled = !state.busy && oemKeyText.isNotBlank(),
                                                        colors = ButtonDefaults.buttonColors(containerColor = FlasherPalette.AmberBorder),
                                                    ) {
                                                        Text("Unlock", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                Text(
                                    "Turning on 'OEM unlocking' in Settings only gives permission — ${meta.displayName} stays locked until you confirm once on the hardware screen.",
                                    fontSize = 12.sp,
                                    color = FlasherPalette.AmberText,
                                )
                                Button(
                                    onClick = onPrepareUnlock,
                                    enabled = !state.busy && isConnected,
                                    colors = ButtonDefaults.buttonColors(containerColor = FlasherPalette.AmberBorder),
                                    modifier = Modifier.fillMaxWidth().height(48.dp),
                                ) {
                                    Text(
                                        if (isFastboot) "Reboot & Unlock Bootloader (1-Tap)"
                                        else "Reboot ${meta.displayName} into Unlock Screen",
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    if (isFastboot) {
                                        "Next: ${meta.unlockButtonCombo()}. The phone will erase everything and reboot unlocked."
                                    } else {
                                        "1. Keep USB plugged in and tap the amber button above.\n" +
                                            "2. The instant it restarts, ${meta.unlockButtonCombo()} -> tap Volume Up to confirm (erases all data).\n" +
                                            "3. After it boots to Welcome: connect Wi-Fi briefly (clears Samsung KG Prenormal lock), skip accounts, and plug back in.\n" +
                                            "4. Re-enable Developer options (Settings -> About phone -> tap Build number 7x -> USB debugging ON) or tap 'Continue in Download Mode'."
                                    },
                                    fontSize = 12.sp,
                                    color = FlasherPalette.AmberText,
                                )
                            }
                        }
                    }
                }
            }

            // =========================================================================
            // STEP 2: CHOOSE OPERATING SYSTEM & DOWNLOAD STORAGE
            // =========================================================================
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color.White),
                    border = if (step2Done) BorderStroke(1.dp, FlasherPalette.GreenBorder) else null,
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        StepHeaderRow(
                            stepLabel = if (step2Done) "✓ Step 2" else "Step 2",
                            title = "Choose Operating System",
                            completed = step2Done,
                        )
                        if (state.catalogLoading) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text("Searching 12 global OS catalogs (LineageOS, microG, /e/OS, Evolution X, DerpFest, Infinity X, AxionAOSP, Paranoid Android, crDroid, PixelOS, GrapheneOS & Project Treble GSI)...", fontSize = 13.sp, color = FlasherPalette.InkBody)
                        } else if (installableEntries.isEmpty()) {
                            Text(
                                if (state.inspectedDevice != null) {
                                    "No device-specific builds found online for '${deviceMeta?.canonicalCodename ?: state.inspectedDevice.codename}'. Search another model below or check Project Treble GSI eligibility."
                                } else {
                                    "Connect ANY Android or Samsung phone in Step 1 — or search any of ${if (state.globalDeviceIndex.isNotEmpty()) "${state.globalDeviceIndex.size}+" else "370+"} global models (Pixel, Samsung, Xiaomi, Nothing, OnePlus, Realme, Motorola, Sony, Infinix, Tecno, Fairphone) to preview all compatible OSes:"
                                },
                                fontSize = 13.sp,
                                color = FlasherPalette.InkMuted,
                            )
                            var manualModelText by remember { mutableStateOf("") }
                            val suggestions = remember(manualModelText, state.globalDeviceIndex) {
                                val q = manualModelText.trim().lowercase()
                                if (q.length < 2) emptyList()
                                else state.globalDeviceIndex
                                    .filter { "${it.vendor} ${it.name} ${it.codename}".lowercase().contains(q) }
                                    .take(6)
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    value = manualModelText,
                                    onValueChange = { manualModelText = it },
                                    placeholder = { Text("Pixel 8, Nothing, S10+, Redmi, Realme...", fontSize = 12.sp) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                Button(
                                    onClick = { onManualDeviceLookup(manualModelText) },
                                    enabled = !state.busy && manualModelText.isNotBlank(),
                                ) {
                                    Text("Browse", fontWeight = FontWeight.Bold)
                                }
                            }
                            if (suggestions.isNotEmpty()) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    suggestions.forEach { s ->
                                        Surface(
                                            onClick = {
                                                manualModelText = "${s.vendor} ${s.name}"
                                                onManualDeviceLookup(s.codename)
                                            },
                                            color = FlasherPalette.SlateBg,
                                            shape = RoundedCornerShape(8.dp),
                                            border = BorderStroke(1.dp, FlasherPalette.SlateBorder),
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Row(Modifier.padding(horizontal = 10.dp, vertical = 7.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Text("${s.vendor} ${s.name}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = FlasherPalette.InkDark)
                                                Text(s.codename, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = FlasherPalette.BlueBorder)
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            Text(
                                "Found ${installableEntries.size} compatible OS option(s) for ${deviceMeta?.displayName ?: "this phone"}:",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = FlasherPalette.InkMuted,
                            )
                            installableEntries.forEach { entry ->
                                val selected = entry.id == state.selectedOsId
                                val cachedBytes = state.cachedBytesByOsId[entry.id] ?: 0L
                                val gappsPill = when (entry.gappsPolicy) {
                                    GappsPolicy.INCLUDED_GAPPS -> "Google Play Built-In" to (FlasherPalette.GreenBg to FlasherPalette.GreenTitle)
                                    GappsPolicy.BUILT_IN_MICROG -> "MicroG Built-In" to (FlasherPalette.BlueBg to FlasherPalette.BlueTitle)
                                    GappsPolicy.SANDBOXED_GPLAY -> "Sandboxed GPlay" to (FlasherPalette.BlueBg to FlasherPalette.BlueTitle)
                                    GappsPolicy.OPTIONAL_MINDTHEGAPPS -> "Optional Google Apps" to (FlasherPalette.AmberBg to FlasherPalette.AmberTitle)
                                    GappsPolicy.INCLUDED_STOCK -> "Stock Google Apps" to (FlasherPalette.SlateBg to FlasherPalette.InkBody)
                                }
                                Surface(
                                    onClick = { if (!state.busy && !step4Active) onSelectOs(entry) },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) FlasherPalette.BlueBg else FlasherPalette.SlateBg,
                                    border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) FlasherPalette.BlueBorder else FlasherPalette.SlateBorder),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                            Text(entry.title, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = FlasherPalette.InkDark, modifier = Modifier.weight(1f))
                                            val badgeLabel = when {
                                                entry.archived -> "Archived"
                                                entry.tier == OsTier.TIER_1_VERIFIED -> "✓ Verified"
                                                else -> "Official"
                                            }
                                            val badgeColor = when {
                                                entry.archived -> FlasherPalette.InkMuted
                                                entry.tier == OsTier.TIER_1_VERIFIED -> FlasherPalette.GreenBorder
                                                else -> FlasherPalette.AmberBorder
                                            }
                                            Text(badgeLabel, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = badgeColor)
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Surface(color = gappsPill.second.first, shape = RoundedCornerShape(999.dp)) {
                                                Text(
                                                    gappsPill.first,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = gappsPill.second.second,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                                )
                                            }
                                            if (entry.isTrebleGsi) {
                                                Surface(color = FlasherPalette.AmberBg, shape = RoundedCornerShape(999.dp)) {
                                                    Text("Universal Treble GSI", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = FlasherPalette.AmberTitle, modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp))
                                                }
                                            } else if (entry.additionalFlashArtifacts.isNotEmpty()) {
                                                Text("Auto ${entry.additionalFlashArtifacts.size + 1}-Part Boot Stack", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = FlasherPalette.BlueBorder)
                                            } else if (entry.recoveryArtifact == null && entry.provider != "GrapheneOS") {
                                                Text("Needs Custom Recovery", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = FlasherPalette.AmberTitle)
                                            }
                                        }
                                        Text(entry.summary, fontSize = 12.sp, color = FlasherPalette.InkBody)
                                        val gb = entry.otaZipArtifact?.sizeBytes?.takeIf { it > 0 }?.let { "${"%.2f".format(it / (1024.0 * 1024.0 * 1024.0))} GB" } ?: ""
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                "Android ${entry.androidVersion} · ${entry.releaseDate}${if (gb.isNotEmpty()) " · $gb" else ""}",
                                                fontSize = 11.sp,
                                                color = FlasherPalette.BlueBorder,
                                                modifier = Modifier.weight(1f),
                                            )
                                            if (cachedBytes > 0L) {
                                                val savedLabel = if (cachedBytes >= 1024L * 1024L * 1024L) {
                                                    "${"%.2f".format(cachedBytes / (1024.0 * 1024.0 * 1024.0))} GB"
                                                } else {
                                                    "${cachedBytes / (1024L * 1024L)} MB"
                                                }
                                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                    Text("Saved $savedLabel", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = FlasherPalette.GreenTitle)
                                                    TextButton(
                                                        onClick = { onDeleteOsDownloads(entry) },
                                                        enabled = !state.busy,
                                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                                    ) {
                                                        Text("Delete", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = FlasherPalette.RedBorder)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Google Apps (Play Store / MicroG / Sandboxed) Clear Per-OS Selection inside Step 2!
                        state.selectedOs?.takeIf { it.tier != OsTier.STOCK_RECOVERY_ANCHOR }?.let { selOs ->
                            HorizontalDivider()
                            when (selOs.gappsPolicy) {
                                GappsPolicy.INCLUDED_GAPPS -> {
                                    Surface(
                                        color = FlasherPalette.GreenBg,
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(1.dp, FlasherPalette.GreenBorder),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(Modifier.padding(11.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text("✓ Google Play Store Built-In (${selOs.provider})", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = FlasherPalette.GreenTitle)
                                            Text(
                                                "${selOs.provider} already includes Google Play Store & Google Services out of the box. Do NOT flash MindTheGapps on top!",
                                                fontSize = 11.sp,
                                                color = FlasherPalette.GreenText,
                                            )
                                        }
                                    }
                                }
                                GappsPolicy.BUILT_IN_MICROG -> {
                                    Surface(
                                        color = FlasherPalette.BlueBg,
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(1.dp, FlasherPalette.BlueBorder),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(Modifier.padding(11.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text("Google Apps Compatibility: Built-In MicroG", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = FlasherPalette.BlueTitle)
                                            Text(
                                                "${selOs.provider} includes open-source MicroG to run most Play Store apps without Google tracking. Do NOT flash MindTheGapps on ${selOs.provider}.",
                                                fontSize = 11.sp,
                                                color = FlasherPalette.BlueText,
                                            )
                                        }
                                    }
                                }
                                GappsPolicy.SANDBOXED_GPLAY -> {
                                    Surface(
                                        color = FlasherPalette.BlueBg,
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(1.dp, FlasherPalette.BlueBorder),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(Modifier.padding(11.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text("Sandboxed Google Play (Pixel Exclusive · Bootloader Re-Lockable)", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = FlasherPalette.BlueTitle)
                                            Text(
                                                "NEVER flash MindTheGapps on GrapheneOS! Install official Sandboxed Google Play cleanly from GrapheneOS Apps AFTER booting. First-time installs should use the official GrapheneOS Web Installer so custom Verified Boot keys let you safely re-lock your Pixel bootloader.",
                                                fontSize = 11.sp,
                                                color = FlasherPalette.BlueText,
                                            )
                                            selOs.officialGuideUrl?.let { url ->
                                                OutlinedButton(onClick = { onOpenUrl(url) }, modifier = Modifier.fillMaxWidth()) {
                                                    Text("Open Official GrapheneOS Web Installer", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                                }
                                            }
                                        }
                                    }
                                }
                                GappsPolicy.OPTIONAL_MINDTHEGAPPS -> {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("Google Apps (Play Store, Gmail, Maps)", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = FlasherPalette.InkDark)
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Surface(
                                                onClick = { if (!state.busy && !step4Active) onSetIncludeGapps(true) },
                                                shape = RoundedCornerShape(10.dp),
                                                color = if (state.includeGapps) FlasherPalette.GreenBg else FlasherPalette.SlateBg,
                                                border = BorderStroke(if (state.includeGapps) 2.dp else 1.dp, if (state.includeGapps) FlasherPalette.GreenBorder else FlasherPalette.SlateBorder),
                                                modifier = Modifier.weight(1f),
                                            ) {
                                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                    Text(
                                                        if (state.includeGapps) "✓ Include Google Apps" else "Include Google Apps",
                                                        fontWeight = FontWeight.Bold,
                                                        fontSize = 12.sp,
                                                        color = if (state.includeGapps) FlasherPalette.GreenTitle else FlasherPalette.InkDark,
                                                    )
                                                    val gSize = state.gappsArtifact?.let { "MindTheGapps · ${it.sizeBytes / (1024 * 1024)} MB" }
                                                        ?: if (state.gappsLoading) "Checking MindTheGapps..." else "Play Store + Services"
                                                    Text(gSize, fontSize = 11.sp, color = if (state.includeGapps) FlasherPalette.GreenText else FlasherPalette.InkMuted)
                                                }
                                            }
                                            Surface(
                                                onClick = { if (!state.busy && !step4Active) onSetIncludeGapps(false) },
                                                shape = RoundedCornerShape(10.dp),
                                                color = if (!state.includeGapps) FlasherPalette.BlueBg else FlasherPalette.SlateBg,
                                                border = BorderStroke(if (!state.includeGapps) 2.dp else 1.dp, if (!state.includeGapps) FlasherPalette.BlueBorder else FlasherPalette.SlateBorder),
                                                modifier = Modifier.weight(1f),
                                            ) {
                                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                    Text(
                                                        if (!state.includeGapps) "✓ No Google Apps" else "No Google Apps",
                                                        fontWeight = FontWeight.Bold,
                                                        fontSize = 12.sp,
                                                        color = if (!state.includeGapps) FlasherPalette.BlueTitle else FlasherPalette.InkDark,
                                                    )
                                                    Text("Pure de-Googled AOSP", fontSize = 11.sp, color = if (!state.includeGapps) FlasherPalette.BlueText else FlasherPalette.InkMuted)
                                                }
                                            }
                                        }
                                        Surface(
                                            color = FlasherPalette.AmberBg,
                                            shape = RoundedCornerShape(8.dp),
                                            border = BorderStroke(1.dp, FlasherPalette.AmberBorder),
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Text(
                                                "IMPORTANT: Google Apps MUST be installed in Recovery BEFORE booting your new OS for the first time. If you boot first without Google Apps, you must factory reset to add them later.",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = FlasherPalette.AmberTitle,
                                                modifier = Modifier.padding(9.dp),
                                            )
                                        }
                                        if (state.includeGapps && (state.inspectedDevice?.isCustomOs == true || state.modeLabel == "RECOVERY_ADB")) {
                                            OutlinedButton(
                                                onClick = onAddGappsOnly,
                                                enabled = !state.busy,
                                                border = BorderStroke(1.5.dp, FlasherPalette.GreenBorder),
                                                modifier = Modifier.fillMaxWidth(),
                                            ) {
                                                Text(
                                                    "Already on ${selOs.provider}? Add Google Apps Only (~2 min)",
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = FlasherPalette.GreenTitle,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                    }
                                }
                                GappsPolicy.INCLUDED_STOCK -> Unit
                            }

                            if (selOs.warnings.isNotEmpty() && (selOs.tier == OsTier.TIER_2_ADVANCED || selOs.archived)) {
                                Surface(
                                    color = FlasherPalette.AmberBg,
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, FlasherPalette.AmberBorder),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(Modifier.padding(9.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text("${selOs.provider} Notes:", fontWeight = FontWeight.Bold, fontSize = 11.sp, color = FlasherPalette.AmberTitle)
                                        selOs.warnings.forEach { w ->
                                            Text("• $w", fontSize = 11.sp, color = FlasherPalette.AmberText)
                                        }
                                        if (selOs.otaZipArtifact == null && selOs.officialGuideUrl != null) {
                                            TextButton(
                                                onClick = { onOpenUrl(selOs.officialGuideUrl!!) },
                                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                            ) {
                                                Text("Open Official ${selOs.provider} Download Page ->", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = FlasherPalette.BlueBorder)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Step 2 Inline Progress (strictly underneath the OS list!)
                        state.transferBanner?.takeIf { it.placement == BannerPlacement.STEP_2_DOWNLOAD }?.let { tb ->
                            InlineProgressCard(tb, onCancelActive, onBannerSecondaryAction)
                        }

                        // Download Folder & Storage Control Bar
                        HorizontalDivider()
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            val usedStr = if (state.totalCachedBytes >= 1024L * 1024L * 1024L) {
                                "${"%.2f".format(state.totalCachedBytes / (1024.0 * 1024.0 * 1024.0))} GB"
                            } else {
                                "${state.totalCachedBytes / (1024L * 1024L)} MB"
                            }
                            Text(
                                "Download Folder: ${state.downloadFolderLabel}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = FlasherPalette.InkBody,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "Saved OS files: $usedStr · ${"%.1f".format(state.hostFreeStorageGb)} GB free on this phone",
                                fontSize = 11.sp,
                                color = FlasherPalette.InkMuted,
                            )
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = onChooseDownloadFolder,
                                    enabled = !state.busy,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Choose Folder", fontSize = 12.sp, maxLines = 1)
                                }
                                if (state.hasCustomDownloadFolder) {
                                    OutlinedButton(onClick = onResetDownloadFolder, enabled = !state.busy) {
                                        Text("Default", fontSize = 12.sp, maxLines = 1)
                                    }
                                }
                                if (state.totalCachedBytes > 0L) {
                                    OutlinedButton(
                                        onClick = onClearAllDownloads,
                                        enabled = !state.busy,
                                        border = BorderStroke(1.dp, FlasherPalette.RedBorder),
                                    ) {
                                        Text("Clear All", fontSize = 12.sp, color = FlasherPalette.RedBorder, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // =========================================================================
            // STEP 3: FLASH CUSTOM RECOVERY (Collapses cleanly when Step 4 is active!)
            // =========================================================================
            item {
                if (step3Done) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = FlasherPalette.GreenBg),
                        border = BorderStroke(1.dp, FlasherPalette.GreenBorder),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("✓ Step 3 Complete — Custom Recovery Installed", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = FlasherPalette.GreenTitle)
                                Text("Continue in Step 4 below.", fontSize = 12.sp, color = FlasherPalette.GreenText)
                            }
                        }
                    }
                } else {
                    Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            StepHeaderRow(stepLabel = "Step 3", title = "Install Custom Recovery", completed = false)

                            if (realBlockers.isNotEmpty() && state.selectedOs != null) {
                                Surface(color = FlasherPalette.RedBg, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.5.dp, FlasherPalette.RedBorder), modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text("Required before installing:", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = FlasherPalette.RedTitle)
                                        realBlockers.forEach { g ->
                                            Text("• ${g.detail}", fontSize = 12.sp, color = FlasherPalette.RedText)
                                        }
                                    }
                                }
                            }

                            // Download Mode visual checkboxes (Amber caution box — ONLY shown if connected directly in Download Mode without prior ADB verify)
                            if (state.selectedOs != null && safety.requiresDownloadModeVisualCheck) {
                                Surface(color = FlasherPalette.AmberBg, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, FlasherPalette.AmberBorder), modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text("Confirm on your Samsung Download Mode screen:", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = FlasherPalette.AmberTitle)
                                        SimpleCheckRow("KG STATUS shows CHECKING", state.visualConfirmations.confirmedKgChecking) { v ->
                                            onUpdateVisual { it.copy(confirmedKgChecking = v) }
                                        }
                                        SimpleCheckRow("OEM LOCK shows OFF (U)", state.visualConfirmations.confirmedOemLockOff) { v ->
                                            onUpdateVisual { it.copy(confirmedOemLockOff = v) }
                                        }
                                        SimpleCheckRow("FRP LOCK shows OFF", state.visualConfirmations.confirmedFrpLockOff) { v ->
                                            onUpdateVisual { it.copy(confirmedFrpLockOff = v) }
                                        }
                                    }
                                }
                            }

                            val canTapInstall = !state.busy &&
                                state.selectedOs != null &&
                                state.selectedOs?.tier != OsTier.STOCK_RECOVERY_ANCHOR &&
                                state.selectedOs?.otaZipArtifact != null &&
                                realBlockers.isEmpty() &&
                                !missingDownloadModeVisual
                            val filesAlreadyCached = state.selectedOs != null &&
                                (state.selectedOs?.recoveryArtifact == null || state.recoverySha256 != null) &&
                                state.otaZipSha256 != null

                            if (filesAlreadyCached && state.selectedOs != null) {
                                Surface(color = FlasherPalette.GreenBg, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, FlasherPalette.GreenBorder), modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        "✓ ${state.selectedOs!!.provider} ${state.selectedOs!!.version} is downloaded & SHA-256 verified on this phone — ready to flash over USB!",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = FlasherPalette.GreenTitle,
                                        modifier = Modifier.padding(10.dp),
                                    )
                                }
                            } else if (!canTapInstall && state.selectedOs != null && state.selectedOs?.tier != OsTier.STOCK_RECOVERY_ANCHOR) {
                                OutlinedButton(
                                    onClick = onPreDownloadOs,
                                    enabled = !state.busy,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        "Pre-Download ${state.selectedOs!!.provider} on This Phone Now",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }

                            // Step 3 Inline Progress (strictly inside Step 3!)
                            state.transferBanner?.takeIf { it.placement == BannerPlacement.STEP_3_FLASH_RECOVERY }?.let { tb ->
                                InlineProgressCard(tb, onCancelActive, onBannerSecondaryAction)
                            }

                            Button(
                                onClick = { showInstallConfirmDialog = true },
                                enabled = canTapInstall,
                                colors = ButtonDefaults.buttonColors(containerColor = FlasherPalette.GreenBorder),
                                modifier = Modifier.fillMaxWidth().height(54.dp),
                            ) {
                                Text(
                                    state.selectedOs?.let {
                                        when {
                                            it.otaZipArtifact == null -> "Open Official ${it.provider} Page in Step 2"
                                            it.recoveryArtifact == null && filesAlreadyCached -> "Open Recovery & Install ${it.provider} ${it.version}"
                                            it.recoveryArtifact == null -> "Download ${it.provider} ${it.version} Zip"
                                            filesAlreadyCached -> "Flash Recovery for ${it.provider} ${it.version}"
                                            else -> "Download & Start ${it.provider} ${it.version} Install"
                                        }
                                    } ?: "Select an OS in Step 2",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            // =========================================================================
            // STEP 4A (CHRONOLOGICAL): SAMSUNG BUTTON-HOLD RECOVERY REBOOT
            // =========================================================================
            if (state.pipelineStage == AutoPipelineStage.WAITING_USER_HOLD_RECOVERY_REBOOT) {
                item {
                    val targetName = deviceMeta?.displayName ?: "your target phone"
                    val holdBtns = deviceMeta?.recoveryHoldOnlyButtons()?.takeIf { it.isNotBlank() } ?: "Volume Up + Power"
                    Card(
                        colors = CardDefaults.cardColors(containerColor = FlasherPalette.AmberBg),
                        border = BorderStroke(2.dp, FlasherPalette.AmberBorder),
                    ) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            StepHeaderRow(stepLabel = "Step 4", title = "Boot Into Custom Recovery", completed = false)
                            Surface(color = FlasherPalette.RedBg, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.5.dp, FlasherPalette.RedBorder), modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    "HOLD BUTTONS BEFORE TAPPING REBOOT: Samsung blocks apps from booting Recovery by software alone. If you don't hold these buttons first — or let go early — normal Android will boot and erase Recovery.",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = FlasherPalette.RedTitle,
                                    modifier = Modifier.padding(10.dp),
                                )
                            }
                            Surface(color = Color.White, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        "1. Keep USB plugged in. Press & HOLD:\n    $holdBtns\n    on $targetName RIGHT NOW.",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = FlasherPalette.InkDark,
                                    )
                                    Text(
                                        "2. WHILE STILL HOLDING those buttons, tap the green button below with your other hand.",
                                        fontSize = 13.sp,
                                        color = FlasherPalette.InkBody,
                                    )
                                    Text(
                                        "3. DO NOT LET GO when the screen goes black OR when the 'bootloader is unlocked' warning appears — keep holding ~12 seconds until Custom Recovery opens!",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = FlasherPalette.GreenTitle,
                                    )
                                }
                            }
                            Button(
                                onClick = onTriggerRecoveryReboot,
                                colors = ButtonDefaults.buttonColors(containerColor = FlasherPalette.GreenBorder),
                                modifier = Modifier.fillMaxWidth().height(56.dp),
                            ) {
                                Text("I'm Holding the Buttons — Reboot Now", fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            OutlinedButton(
                                onClick = onCloseOdinForManualRecovery,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Alternative: Close Odin & Restart Manually (Vol Down + Power)", fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            TextButton(onClick = onCancelActive, modifier = Modifier.align(Alignment.End)) {
                                Text("Cancel", color = FlasherPalette.RedBorder, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            // =========================================================================
            // STEP 4B (CHRONOLOGICAL): INSTALL OS -> OPTIONAL GOOGLE APPS IN RECOVERY
            // =========================================================================
            if ((state.pipelineStage == AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD || state.modeLabel == "RECOVERY_ADB") && state.installCompletedOsTitle == null) {
                item {
                    val osLabel = state.selectedOs?.let { "${it.provider} ${it.version}" } ?: "your OS"
                    val readyZip = state.otaZipFilePath
                    val readyGapps = state.gappsFilePath
                    val targetName = deviceMeta?.displayName ?: "your target phone"
                    val isRecoveryUsbConnected = state.modeLabel == "RECOVERY_ADB"
                    val isGappsStage = state.osSideloadCompletedForGapps
                    val isAb = state.inspectedDevice?.isAbDevice == true

                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color.White),
                        border = BorderStroke(2.dp, if (isRecoveryUsbConnected) FlasherPalette.GreenBorder else FlasherPalette.BlueBorder),
                    ) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            StepHeaderRow(
                                stepLabel = if (isGappsStage) "Step 4B" else "Step 4",
                                title = when {
                                    isGappsStage -> "Install Google Apps (MindTheGapps)"
                                    isRecoveryUsbConnected -> "Custom Recovery Connected!"
                                    else -> "Install OS on $targetName"
                                },
                                completed = false,
                            )

                            if (isGappsStage) {
                                Surface(color = FlasherPalette.RedBg, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.5.dp, FlasherPalette.RedBorder), modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        "DO NOT REBOOT TO SYSTEM YET! Google Apps must be flashed in Recovery BEFORE your first boot.",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = FlasherPalette.RedTitle,
                                        modifier = Modifier.padding(10.dp),
                                    )
                                }
                                Surface(color = FlasherPalette.SlateBg, shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, FlasherPalette.SlateBorder), modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        if (isAb) {
                                            Text("1. Required on A/B phones ($targetName): tap Advanced -> Reboot to Recovery so Google Apps installs to the new OS slot.", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = FlasherPalette.InkDark)
                                            Text("2. Once Recovery reloads, tap Apply update -> Apply from ADB.", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = FlasherPalette.InkDark)
                                        } else {
                                            Text("1. If you already booted into Android once before adding Google Apps, tap Factory reset -> Format data / factory reset -> Format data first!", fontSize = 13.sp, color = FlasherPalette.InkDark)
                                            Text("2. Tap Apply update -> Apply from ADB (wait for 'Now send the package...').", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = FlasherPalette.InkDark)
                                        }
                                        Text("3. Tap the green button below to stream MindTheGapps (~1–2 min).", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = FlasherPalette.GreenTitle)
                                    }
                                }
                                Surface(color = FlasherPalette.AmberBg, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.5.dp, FlasherPalette.AmberBorder), modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        "EXPECTED PROMPT ON TARGET PHONE: Recovery will ask 'Signature verification failed — Install anyway?'. Tap YES! This is 100% normal because Google Apps aren't signed with LineageOS's key.",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = FlasherPalette.AmberTitle,
                                        modifier = Modifier.padding(10.dp),
                                    )
                                }
                            } else {
                                Surface(color = FlasherPalette.SlateBg, shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, FlasherPalette.SlateBorder), modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text("1. On $targetName Recovery screen: tap Factory reset -> Format data / factory reset -> Format data.", fontSize = 13.sp, color = FlasherPalette.InkDark)
                                        Text("2. Tap Back arrow -> Apply update -> Apply from ADB.", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = FlasherPalette.InkDark)
                                        Text(
                                            if (state.includeGapps) "3. Tap the green button below to install $osLabel first — DO NOT reboot when done (Step 4B will immediately install Google Apps next!)."
                                            else "3. Wait until the bottom of $targetName says 'Now send the package...', then tap the green button below!",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = FlasherPalette.GreenTitle,
                                        )
                                    }
                                }
                            }

                            // Red error box right inside Step 4 if user tapped before Apply from ADB or stream failed
                            state.sideloadErrorBanner?.let { err ->
                                Surface(color = FlasherPalette.RedBg, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.5.dp, FlasherPalette.RedBorder), modifier = Modifier.fillMaxWidth()) {
                                    Text(err, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = FlasherPalette.RedTitle, modifier = Modifier.padding(10.dp))
                                }
                            }

                            // Step 4 Inline Progress (shows RIGHT HERE where the user tapped Install!)
                            state.transferBanner?.takeIf { it.placement == BannerPlacement.STEP_4_SIDELOAD }?.let { tb ->
                                InlineProgressCard(tb, onCancelActive, onBannerSecondaryAction)
                            }

                            // Plain-English Reassurance for Normal First-Time Recovery Messages
                            if (!isGappsStage) {
                                Surface(color = FlasherPalette.BlueBg, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, FlasherPalette.BlueBorder), modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text("What's normal while installing (do NOT unplug):", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = FlasherPalette.BlueTitle)
                                        Text("• Pausing 2–4 minutes at ~47% ('Verifying update package...') is completely normal.", fontSize = 11.sp, color = FlasherPalette.BlueText)
                                        Text("• Seeing 'ERROR: recovery: [liblp] Logical partition metadata has invalid geometry magic signature' right before 'Flashing initial dynamic partitions...' is 100% normal when upgrading from Stock Samsung.", fontSize = 11.sp, color = FlasherPalette.BlueText)
                                    }
                                }
                            }

                            if (isRecoveryUsbConnected && isGappsStage && readyGapps != null) {
                                Button(
                                    onClick = onRunGappsSideload,
                                    enabled = !state.busy,
                                    colors = ButtonDefaults.buttonColors(containerColor = FlasherPalette.GreenBorder),
                                    modifier = Modifier.fillMaxWidth().height(56.dp),
                                ) {
                                    Text(
                                        if (state.busy) "Installing Google Apps..." else "I'm in 'Apply from ADB' — Install Google Apps",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            } else if (isRecoveryUsbConnected && !isGappsStage && readyZip != null) {
                                Button(
                                    onClick = onRunSideload,
                                    enabled = !state.busy,
                                    colors = ButtonDefaults.buttonColors(containerColor = FlasherPalette.GreenBorder),
                                    modifier = Modifier.fillMaxWidth().height(56.dp),
                                ) {
                                    Text(
                                        if (state.busy) "Installing $osLabel..." else "I'm in 'Apply from ADB' — Install $osLabel",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // =========================================================================
            // STEP 5 (CHRONOLOGICAL): INSTALLATION COMPLETE + 1-TAP CACHE CLEANUP
            // =========================================================================
            state.installCompletedOsTitle?.let { finishedTitle ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = FlasherPalette.GreenBg),
                        border = BorderStroke(2.dp, FlasherPalette.GreenBorder),
                    ) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                "✓ Installation Complete!",
                                fontWeight = FontWeight.Bold,
                                fontSize = 19.sp,
                                color = FlasherPalette.GreenTitle,
                            )
                            Text(
                                "$finishedTitle finished installing to your target phone.",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = FlasherPalette.GreenText,
                            )
                            Surface(color = Color.White, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("1. Confirm the bottom of your target phone says 'Install completed with status 0'.", fontSize = 13.sp, color = FlasherPalette.InkDark)
                                    Text("2. Tap 'Reboot system now' on your target phone (or Back arrow first if you're still in Apply update).", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = FlasherPalette.InkDark)
                                    Text("3. You can unplug the USB-C cable now — first boot takes 2–4 minutes!", fontSize = 13.sp, color = FlasherPalette.InkBody)
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (state.totalCachedBytes > 0L) {
                                    val savedGb = state.totalCachedBytes / (1024.0 * 1024.0 * 1024.0)
                                    Button(
                                        onClick = onClearAllDownloads,
                                        enabled = !state.busy,
                                        colors = ButtonDefaults.buttonColors(containerColor = FlasherPalette.GreenBorder),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text("Free ${"%.2f".format(savedGb)} GB Cache", fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                    }
                                }
                                OutlinedButton(onClick = { onOpenUrl(GITHUB_FEEDBACK_URL) }) {
                                    Text("Report Success", fontSize = 12.sp, maxLines = 1)
                                }
                                OutlinedButton(onClick = onDismissInstallComplete) {
                                    Text("Done", fontSize = 12.sp, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }

            // =========================================================================
            // ABOUT, DISCLAIMER, LICENSE (ATTRIBUTION REQUIRED) & FEEDBACK
            // =========================================================================
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        TextButton(onClick = { showAboutExpanded = !showAboutExpanded }, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                if (showAboutExpanded) "Hide About, License & Feedback ▲" else "About, Disclaimer, License & Feedback ▼",
                                color = FlasherPalette.InkDark,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        if (showAboutExpanded) {
                            Text(
                                "Universal Android Flasher v${BuildConfig.VERSION_NAME} — Phone-to-Phone USB OTG & WebUSB Android OS Installer by Muhib Karim.",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = FlasherPalette.InkDark,
                            )
                            Surface(color = FlasherPalette.GreenBg, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, FlasherPalette.GreenBorder), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text("Hardware Verification Status", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = FlasherPalette.GreenTitle)
                                    Text(
                                        "• Verified end-to-end on real hardware: Samsung Galaxy S10+ (SM-G975F / beyond2lte) — Stock Android 12 -> LineageOS 23.2 (Android 16) via Galaxy S23 Ultra OTG.\n" +
                                            "• Built for all Samsung Galaxy (Odin/Loke) & standard Fastboot Android brands (Pixel, Fairphone, Nothing, OnePlus, Xiaomi, Motorola, Sony, ASUS + 200+ LineageOS & /e/OS models).",
                                        fontSize = 11.sp,
                                        color = FlasherPalette.GreenText,
                                    )
                                }
                            }
                            Surface(color = FlasherPalette.RedBg, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.5.dp, FlasherPalette.RedBorder), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text("Disclaimer & Limitation of Liability", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = FlasherPalette.RedTitle)
                                    Text(
                                        "Unlocking bootloaders and flashing custom firmware carries inherent risk (data loss, permanent Samsung Knox 0x1 trip, or bricked devices if interrupted or used on unsupported variants). Always back up first and follow every warning carefully. This software is provided AS-IS without warranty; Muhib Karim and contributors are not responsible for any device damage or data loss.",
                                        fontSize = 11.sp,
                                        color = FlasherPalette.RedText,
                                    )
                                }
                            }
                            Surface(color = FlasherPalette.BlueBg, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, FlasherPalette.BlueBorder), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text("Open-Source License (Apache-2.0 · Credit Required)", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = FlasherPalette.BlueTitle)
                                    Text(
                                        "Copyright © 2026 Muhib Karim. Licensed under the Apache License 2.0 with mandatory NOTICE attribution. If you use, modify, fork, or redistribute this project, you MUST give credit to Muhib Karim and keep the LICENSE & NOTICE files intact.",
                                        fontSize = 11.sp,
                                        color = FlasherPalette.BlueText,
                                    )
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { onOpenUrl(GITHUB_BUG_URL) },
                                    colors = ButtonDefaults.buttonColors(containerColor = FlasherPalette.RedBorder),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Report Bug / Issue", fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                }
                                OutlinedButton(
                                    onClick = { onOpenUrl(GITHUB_FEEDBACK_URL) },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Feedback / Device Test", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { onOpenUrl(WEB_FLASHER_URL) }, modifier = Modifier.weight(1f)) {
                                    Text("Web Flasher", fontSize = 11.sp, maxLines = 1)
                                }
                                OutlinedButton(onClick = { onOpenUrl(GITHUB_SAFETY_GUIDE_URL) }, modifier = Modifier.weight(1f)) {
                                    Text("Safety Guide", fontSize = 11.sp, maxLines = 1)
                                }
                                OutlinedButton(onClick = { onOpenUrl(GITHUB_COMPAT_URL) }, modifier = Modifier.weight(1f)) {
                                    Text("Devices", fontSize = 11.sp, maxLines = 1)
                                }
                                OutlinedButton(onClick = { onOpenUrl(GITHUB_LICENSE_URL) }, modifier = Modifier.weight(1f)) {
                                    Text("License", fontSize = 11.sp, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }

            // =========================================================================
            // COLLAPSIBLE ADVANCED TOOLS & PROTOCOL LOGS
            // =========================================================================
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = onToggleAdvanced, modifier = Modifier.fillMaxWidth()) {
                            Text(if (state.showAdvanced) "Hide Advanced Tools & Logs ▲" else "Advanced Tools & Logs ▼", color = FlasherPalette.InkMuted)
                        }
                        if (state.showAdvanced) {
                            Text(
                                "v${BuildConfig.VERSION_NAME} · Shizuku ${state.shizukuState.name} · Host ${state.hostBatteryPercent}% · ${"%.1f".format(state.hostFreeStorageGb)} GB free · Loke ${state.lokeVersion?.let { "v$it" } ?: "—"} · PIT ${state.pitData?.entries?.size ?: 0}",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = FlasherPalette.InkBody,
                            )
                            state.updateStatusMessage?.let { updMsg ->
                                Text(updMsg, fontSize = 11.sp, color = FlasherPalette.BlueBorder, fontWeight = FontWeight.Medium)
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = onStartDemo, enabled = !state.busy, modifier = Modifier.weight(1f)) {
                                    Text("Demo", fontSize = 12.sp, maxLines = 1)
                                }
                                OutlinedButton(onClick = onReadOnlyPitTest, enabled = !state.busy && (state.modeLabel == "DOWNLOAD_MODE" || state.modeLabel == "DEMO:DOWNLOAD_MODE"), modifier = Modifier.weight(1f)) {
                                    Text("PIT Dump", fontSize = 12.sp, maxLines = 1)
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = onFlashRecoveryDryRun, enabled = !state.busy && state.recoverySha256 != null, modifier = Modifier.weight(1f)) {
                                    Text("Dry-Run", fontSize = 12.sp, maxLines = 1)
                                }
                                OutlinedButton(onClick = onRunSideload, enabled = !state.busy && state.otaZipSha256 != null, modifier = Modifier.weight(1f)) {
                                    Text("Sideload", fontSize = 12.sp, maxLines = 1)
                                }
                            }
                            Surface(color = Color(0xFF0D1520), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("Trace Log (otg_trace.log)", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        TextButton(onClick = onClearLog) { Text("Clear", color = Color(0xFF93C5FD), fontSize = 11.sp) }
                                    }
                                    state.logs.takeLast(16).forEach { line ->
                                        Text(line, color = Color(0xFFD5E2F2), fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StepHeaderRow(stepLabel: String, title: String, completed: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(
            color = if (completed) FlasherPalette.GreenBg else FlasherPalette.BlueBg,
            shape = RoundedCornerShape(999.dp),
            border = BorderStroke(1.dp, if (completed) FlasherPalette.GreenBorder else FlasherPalette.BlueBorder),
        ) {
            Text(
                stepLabel,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = if (completed) FlasherPalette.GreenTitle else FlasherPalette.BlueTitle,
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
            )
        }
        Text(
            title,
            fontWeight = FontWeight.Bold,
            fontSize = 16.sp,
            color = FlasherPalette.InkDark,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun InlineProgressCard(
    tb: ActiveTransferBanner,
    onCancelActive: () -> Unit,
    onBannerSecondaryAction: () -> Unit,
) {
    Surface(
        color = FlasherPalette.BlueBg,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.5.dp, FlasherPalette.BlueBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(tb.title, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = FlasherPalette.BlueTitle, modifier = Modifier.weight(1f))
                if (tb.cancellable) {
                    TextButton(onClick = onCancelActive, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                        Text("Cancel", color = FlasherPalette.RedBorder, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
            }
            tb.subtitle?.let { Text(it, fontSize = 12.sp, color = FlasherPalette.BlueText) }
            if (tb.indeterminate) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(progress = { (tb.percent / 100f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                Text(
                    "${tb.percent}%  ·  ${tb.speedLabel}  ·  ETA ${tb.etaLabel}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                    color = FlasherPalette.BlueBorder,
                )
            }
            tb.secondaryActionLabel?.let { actionLabel ->
                Button(onClick = onBannerSecondaryAction, modifier = Modifier.fillMaxWidth()) {
                    Text(actionLabel, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun SimpleCheckRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Text(label, fontSize = 12.sp, color = FlasherPalette.InkDark, modifier = Modifier.padding(start = 4.dp))
    }
}
