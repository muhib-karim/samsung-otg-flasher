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
    onUpdateVisual: ((VisualConfirmations) -> VisualConfirmations) -> Unit,
    onToggleUnlockWizard: () -> Unit,
    onToggleAdvanced: () -> Unit,
    onStartDemo: () -> Unit,
    onReadOnlyPitTest: () -> Unit,
    onFlashRecoveryDryRun: () -> Unit,
    onRunSideload: () -> Unit,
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
    val listState = rememberLazyListState()

    val hasStep4Card = state.pipelineStage == AutoPipelineStage.WAITING_USER_HOLD_RECOVERY_REBOOT ||
        state.pipelineStage == AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD ||
        state.modeLabel == "RECOVERY_ADB" ||
        state.installCompletedOsTitle != null

    LaunchedEffect(state.pipelineStage, state.modeLabel, state.installCompletedOsTitle) {
        if (hasStep4Card) {
            val total = listState.layoutInfo.totalItemsCount
            if (total >= 2) {
                runCatching { listState.animateScrollToItem((total - 2).coerceAtLeast(0)) }
            }
        }
    }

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

    if (showInstallConfirmDialog && state.selectedOs != null) {
        val os = state.selectedOs!!
        val targetName = deviceMeta?.displayName ?: "your connected phone"
        val knoxNote = if (deviceMeta?.hasKnoxFuse == true) {
            "\n\nNote: Installing a custom OS on Samsung permanently sets the Knox warranty bit (0x1)."
        } else {
            ""
        }
        AlertDialog(
            onDismissRequest = { showInstallConfirmDialog = false },
            title = { Text("Install ${os.provider} ${os.version}?", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "All data on $targetName will be erased to cleanly install ${os.title}. Keep the USB cable connected during download and flashing.$knoxNote",
                    fontSize = 13.sp,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showInstallConfirmDialog = false
                        onConfirmAndInstall()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E7A48)),
                ) {
                    Text("Erase & Install", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showInstallConfirmDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFFF3F5F8)) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Header
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "OTG OS Flasher",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF0F1C2E),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val badgeColor = if (isConnected) Color(0xFF0E7A48) else Color(0xFF64748B)
                        val badgeText = when {
                            state.demoMode -> "v${BuildConfig.VERSION_NAME} · Demo Mode"
                            isConnected -> "v${BuildConfig.VERSION_NAME} · Connected (${state.modeLabel})"
                            state.shizukuState == ShizukuState.READY -> "v${BuildConfig.VERSION_NAME} · Auto-USB Ready"
                            else -> "v${BuildConfig.VERSION_NAME} · Samsung & Android Fastboot"
                        }
                        Text(badgeText, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = badgeColor)
                    }
                    OutlinedButton(onClick = onScanUsb, enabled = !state.busy) {
                        Text("Scan", maxLines = 1)
                    }
                }
            }

            // Built-in 1-Tap In-App Update Banner
            state.availableUpdate?.let { upd ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFECFDF5)),
                        border = BorderStroke(1.dp, Color(0xFF0E7A48)),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                Text("Update Ready: ${upd.tagName}", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color(0xFF065F46))
                                val mb = if (upd.apkSizeBytes > 0) "${"%.1f".format(upd.apkSizeBytes / (1024.0 * 1024.0))} MB · " else ""
                                Text("${mb}Installs in-place (SHA-256 verified)", fontSize = 11.sp, color = Color(0xFF047857))
                            }
                            Button(
                                onClick = onInstallAppUpdate,
                                enabled = !state.busy,
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E7A48)),
                            ) {
                                Text("Update", maxLines = 1, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            // Step 1: Connected Device
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("1. Target Phone", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Color(0xFF0F1C2E))
                        Text(state.deviceSummary, fontSize = 13.sp, color = Color(0xFF334155))

                        state.inspectedDevice?.let { d ->
                            val meta = deviceMeta ?: DeviceRegistry.resolve(d.codename, d.model, d.manufacturer, d.brand, d.marketName)
                            val lockLabel = when (d.flashLocked) {
                                false -> "Unlocked"
                                true -> "Locked"
                                null -> if (meta.protocol == FlashProtocol.SAMSUNG_ODIN) "Verify on Download screen" else "Unknown"
                            }
                            val cardBg = if (d.flashLocked == true) Color(0xFFFFFBEB) else Color(0xFFECFDF5)
                            val titleFg = if (d.flashLocked == true) Color(0xFF92400E) else Color(0xFF065F46)
                            val subFg = if (d.flashLocked == true) Color(0xFFB45309) else Color(0xFF047857)
                            val protoTag = if (meta.protocol == FlashProtocol.FASTBOOT) "Fastboot" else "Samsung Odin"

                            Surface(color = cardBg, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(meta.displayName, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = titleFg)
                                    Text(
                                        "${d.model} (${meta.canonicalCodename}) · $protoTag",
                                        fontSize = 12.sp,
                                        color = subFg,
                                    )
                                    Text(
                                        "Android ${d.androidRelease.ifBlank { "?" }} · Battery ${d.batteryPercent?.let { "$it%" } ?: "?"} · Bootloader: $lockLabel",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = subFg,
                                    )
                                }
                            }
                        }

                        state.pipelineMessage?.let { msg ->
                            val bg = if (state.isWarningMessage) Color(0xFFFEF3C7) else Color(0xFFF0F9FF)
                            val fg = if (state.isWarningMessage) Color(0xFF92400E) else Color(0xFF0C4A6E)
                            Surface(color = bg, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                                Text(msg, fontSize = 12.sp, color = fg, modifier = Modifier.padding(10.dp))
                            }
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
                            // First-Time Non-Technical Quick Start Checklist (shown only when no phone is connected)
                            Surface(color = Color(0xFFF8FAFC), shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, Color(0xFFE2E8F0)), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Text("First-Time Quick Start (1 min)", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color(0xFF0F1C2E))
                                    Text("1. Back up important photos/files from the phone you want to flash.", fontSize = 12.sp, color = Color(0xFF334155))
                                    Text("2. On that target phone: Settings -> About phone -> Software info -> tap Build number 7x -> Developer options -> turn ON 'OEM unlocking' & 'USB debugging'.", fontSize = 12.sp, color = Color(0xFF334155))
                                    Text("3. Plug both phones together with a USB-C cable — this phone downloads the OS and installs it across the cable.", fontSize = 12.sp, color = Color(0xFF334155))
                                }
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

            // Contextual Guided Bootloader Unlock Card (ONLY shown if connected phone is locked!)
            if (state.inspectedDevice?.flashLocked == true && deviceMeta?.isLockedCarrierVariant != true) {
                item {
                    val meta = deviceMeta!!
                    val isFastboot = meta.protocol == FlashProtocol.FASTBOOT
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFBEB)),
                        border = BorderStroke(1.dp, Color(0xFFD97706)),
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                "One-Time Bootloader Unlock Required",
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                color = Color(0xFF92400E),
                            )
                            Surface(color = Color(0xFFFFF1F2), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    "WARNING: Unlocking the bootloader permanently erases ALL photos, apps, and data on ${meta.displayName}. Back up anything important first!",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF9F1239),
                                    modifier = Modifier.padding(10.dp),
                                )
                            }
                            Text(
                                "Toggling 'OEM unlocking' only grants permission — ${meta.displayName} stays locked until you confirm once on the hardware screen.",
                                fontSize = 12.sp,
                                color = Color(0xFF78350F),
                            )
                            Button(
                                onClick = onPrepareUnlock,
                                enabled = !state.busy && isConnected,
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD97706)),
                                modifier = Modifier.fillMaxWidth(),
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
                                    "1. Keep USB plugged in and tap the button above.\n" +
                                        "2. The instant it restarts, ${meta.unlockButtonCombo()} -> tap Volume Up to confirm (erases all data).\n" +
                                        "3. After it boots to the Welcome screen: connect Wi-Fi briefly (clears Samsung lock), skip accounts, and plug back in.\n" +
                                        "4. Fastest: tap 'Continue in Download Mode' (no Developer options needed!) — or re-enable Developer options (Settings -> About phone -> Software info -> tap Build number 7x -> Developer options -> USB debugging ON)."
                                },
                                fontSize = 12.sp,
                                color = Color(0xFF78350F),
                            )
                        }
                    }
                }
            }

            // Step 2: Choose Operating System
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("2. Choose Operating System", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Color(0xFF0F1C2E))
                        if (state.catalogLoading) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text("Finding compatible Android builds online...", fontSize = 13.sp, color = Color(0xFF475569))
                        } else if (installableEntries.isEmpty()) {
                            Text(
                                if (state.inspectedDevice != null) {
                                    "No official LineageOS / /e/OS / crDroid builds found online for '${deviceMeta?.canonicalCodename ?: state.inspectedDevice.codename}'."
                                } else if (state.modeLabel == "DOWNLOAD_MODE") {
                                    "Enter your Samsung model (e.g. SM-G975F, S10+, beyond2lte, or a52sxq) to load verified OS builds:"
                                } else {
                                    "Connect any supported Samsung or Android phone above to automatically load compatible OS versions."
                                },
                                fontSize = 13.sp,
                                color = Color(0xFF64748B),
                            )
                            if (state.modeLabel == "DOWNLOAD_MODE" && state.inspectedDevice == null) {
                                var manualModelText by remember { mutableStateOf("") }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedTextField(
                                        value = manualModelText,
                                        onValueChange = { manualModelText = it },
                                        placeholder = { Text("SM-G975F or S10+", fontSize = 13.sp) },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Button(
                                        onClick = { onManualDeviceLookup(manualModelText) },
                                        enabled = !state.busy && manualModelText.isNotBlank(),
                                    ) {
                                        Text("Load", fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        } else {
                            installableEntries.forEach { entry ->
                                val selected = entry.id == state.selectedOsId
                                val cachedBytes = state.cachedBytesByOsId[entry.id] ?: 0L
                                Surface(
                                    onClick = { onSelectOs(entry) },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) Color(0xFFEFF6FF) else Color(0xFFF8FAFC),
                                    border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) Color(0xFF0B5FFF) else Color(0xFFCBD5E1)),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                            Text(entry.title, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color(0xFF0F1C2E), modifier = Modifier.weight(1f))
                                            val tag = if (entry.tier == OsTier.TIER_1_VERIFIED) "Verified" else "Advanced"
                                            Text(tag, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color(0xFF0E7A48))
                                        }
                                        Text(entry.summary, fontSize = 12.sp, color = Color(0xFF475569))
                                        val gb = entry.otaZipArtifact?.sizeBytes?.let { "${"%.2f".format(it / (1024.0 * 1024.0 * 1024.0))} GB" } ?: ""
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(
                                                "Android ${entry.androidVersion} · ${entry.releaseDate}${if (gb.isNotEmpty()) " · $gb" else ""}",
                                                fontSize = 11.sp,
                                                color = Color(0xFF0B5FFF),
                                                modifier = Modifier.weight(1f),
                                            )
                                            if (cachedBytes > 0L) {
                                                val savedLabel = if (cachedBytes >= 1024L * 1024L * 1024L) {
                                                    "${"%.2f".format(cachedBytes / (1024.0 * 1024.0 * 1024.0))} GB"
                                                } else {
                                                    "${cachedBytes / (1024L * 1024L)} MB"
                                                }
                                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    Text("Saved $savedLabel", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF065F46))
                                                    TextButton(
                                                        onClick = { onDeleteOsDownloads(entry) },
                                                        enabled = !state.busy,
                                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                                    ) {
                                                        Text("Delete", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color(0xFFBE123C))
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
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
                                color = Color(0xFF334155),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "Downloaded OS files: $usedStr · ${"%.1f".format(state.hostFreeStorageGb)} GB free on this phone",
                                fontSize = 11.sp,
                                color = Color(0xFF64748B),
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
                                        border = BorderStroke(1.dp, Color(0xFFBE123C)),
                                    ) {
                                        Text("Clear All", fontSize = 12.sp, color = Color(0xFFBE123C), fontWeight = FontWeight.SemiBold, maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Live Download / Flash Progress Banner (placed directly underneath the OS list!)
            state.transferBanner?.let { tb ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFEFF6FF)),
                        border = BorderStroke(1.5.dp, Color(0xFF0B5FFF)),
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(tb.title, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color(0xFF0F1C2E), modifier = Modifier.weight(1f))
                                if (tb.cancellable) {
                                    TextButton(onClick = onCancelActive) {
                                        Text("Cancel", color = Color(0xFFBE123C), fontWeight = FontWeight.Bold, maxLines = 1)
                                    }
                                }
                            }
                            tb.subtitle?.let { Text(it, fontSize = 12.sp, color = Color(0xFF1E3A8A)) }
                            if (tb.indeterminate) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            } else {
                                LinearProgressIndicator(progress = { (tb.percent / 100f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                                Text(
                                    "${tb.percent}%  ·  ${tb.speedLabel}  ·  ETA ${tb.etaLabel}",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = FontFamily.Monospace,
                                    color = Color(0xFF0B5FFF),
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
            }

            // Step 3: 1-Tap Install
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("3. Install", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Color(0xFF0F1C2E))

                        if (realBlockers.isNotEmpty() && state.selectedOs != null) {
                            Surface(color = Color(0xFFFFF1F2), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("Action needed first:", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color(0xFF9F1239))
                                    realBlockers.forEach { g ->
                                        Text("• ${g.detail}", fontSize = 12.sp, color = Color(0xFF881337))
                                    }
                                }
                            }
                        }

                        // Only show Download Mode visual checkboxes if Samsung device was connected directly in Download Mode without ADB!
                        if (state.selectedOs != null && safety.requiresDownloadModeVisualCheck) {
                            HorizontalDivider()
                            Text("Confirm on your phone's Download Mode screen:", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF334155))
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

                        val canTapInstall = !state.busy &&
                            state.selectedOs != null &&
                            state.selectedOs?.tier != OsTier.STOCK_RECOVERY_ANCHOR &&
                            realBlockers.isEmpty() &&
                            !missingDownloadModeVisual
                        val filesAlreadyCached = state.recoverySha256 != null && state.otaZipSha256 != null

                        if (filesAlreadyCached && state.selectedOs != null) {
                            Surface(color = Color(0xFFECFDF5), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    "✓ ${state.selectedOs!!.provider} ${state.selectedOs!!.version} is downloaded & SHA-256 verified on this phone — ready to flash over USB!",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFF065F46),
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

                        Button(
                            onClick = { showInstallConfirmDialog = true },
                            enabled = canTapInstall,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E7A48)),
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                        ) {
                            Text(
                                state.selectedOs?.let {
                                    if (filesAlreadyCached) "Flash ${it.provider} ${it.version} Now" else "Download & Install ${it.provider} ${it.version}"
                                } ?: "Select an OS in Step 2",
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        state.sideloadStatusBanner?.let { banner ->
                            Surface(color = Color(0xFFECFDF5), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                                Text(banner, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF065F46), modifier = Modifier.padding(10.dp))
                            }
                        }
                    }
                }
            }

            // Step 4 (Chronological!): Boot Into Custom Recovery right after Step 3 flashes Recovery
            if (state.pipelineStage == AutoPipelineStage.WAITING_USER_HOLD_RECOVERY_REBOOT) {
                item {
                    val targetName = deviceMeta?.displayName ?: "your target phone"
                    val holdBtns = deviceMeta?.recoveryHoldOnlyButtons()?.takeIf { it.isNotBlank() } ?: "Volume Up + Power"
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFECFDF5)),
                        border = BorderStroke(2.dp, Color(0xFF0E7A48)),
                    ) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                "4. Boot Into Custom Recovery (Hold Buttons First!)",
                                fontWeight = FontWeight.Bold,
                                fontSize = 17.sp,
                                color = Color(0xFF065F46),
                            )
                            Surface(color = Color(0xFFFFFBEB), shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, Color(0xFFD97706)), modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    "IMPORTANT: Samsung does not allow apps to boot Recovery without holding buttons. If you tap Reboot without holding them first — or let go early — normal Android will boot and erase Recovery.",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFF92400E),
                                    modifier = Modifier.padding(10.dp),
                                )
                            }
                            Surface(color = Color.White, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        "1. Keep USB plugged in. Press & HOLD:\n    $holdBtns\n    on $targetName RIGHT NOW.",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF0F1C2E),
                                    )
                                    Text(
                                        "2. WHILE STILL HOLDING those buttons, tap the green button below with your other hand.",
                                        fontSize = 13.sp,
                                        color = Color(0xFF334155),
                                    )
                                    Text(
                                        "3. DO NOT LET GO when the screen turns black OR when the 'bootloader is unlocked' warning appears — keep holding ~12 seconds until LineageOS / Custom Recovery opens!",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color(0xFF065F46),
                                    )
                                }
                            }
                            Button(
                                onClick = onTriggerRecoveryReboot,
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E7A48)),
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
                                Text("Cancel", color = Color(0xFFBE123C), fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }

            // Step 4/5 (Chronological!): Finish Installing OS Inside Custom Recovery
            if (state.pipelineStage == AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD || state.modeLabel == "RECOVERY_ADB") {
                item {
                    val osLabel = state.selectedOs?.let { "${it.provider} ${it.version}" } ?: "your OS"
                    val readyZip = state.otaZipFilePath
                    val targetName = deviceMeta?.displayName ?: "your target phone"
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFEFF6FF)),
                        border = BorderStroke(2.dp, Color(0xFF0B5FFF)),
                    ) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                if (state.modeLabel == "RECOVERY_ADB") "4. Custom Recovery Connected!" else "4. Finish on $targetName",
                                fontWeight = FontWeight.Bold,
                                fontSize = 17.sp,
                                color = Color(0xFF0F1C2E),
                            )
                            Surface(color = Color.White, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("1. Once Custom Recovery opens on $targetName: tap Factory reset -> Format data / factory reset -> Format data.", fontSize = 13.sp, color = Color(0xFF0F1C2E))
                                    Text("2. Tap Back arrow -> Apply update -> Apply from ADB.", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF0F1C2E))
                                    Text("3. Keep USB plugged in — this app streams $osLabel automatically!", fontSize = 13.sp, color = Color(0xFF047857))
                                }
                            }
                            if (state.modeLabel == "RECOVERY_ADB" && readyZip != null) {
                                Button(
                                    onClick = onRunSideload,
                                    enabled = !state.busy,
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E7A48)),
                                    modifier = Modifier.fillMaxWidth().height(54.dp),
                                ) {
                                    Text("Install $osLabel Now", fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }

            // Final Step (Chronological!): Celebration Completion Card + 1-Tap Cleanup
            state.installCompletedOsTitle?.let { finishedTitle ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFECFDF5)),
                        border = BorderStroke(2.dp, Color(0xFF0E7A48)),
                    ) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                "✓ Installation Complete!",
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp,
                                color = Color(0xFF065F46),
                            )
                            Text(
                                "$finishedTitle has been installed on your target phone.",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF047857),
                            )
                            Surface(color = Color.White, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("1. Verify the bottom of the target phone says 'Install completed with status 0'.", fontSize = 13.sp, color = Color(0xFF0F1C2E))
                                    Text("2. Tap Back arrow -> 'Reboot system now' on the target phone.", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF0F1C2E))
                                    Text("3. First boot takes 2–4 minutes — you can safely unplug the USB cable now!", fontSize = 13.sp, color = Color(0xFF334155))
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (state.totalCachedBytes > 0L) {
                                    val savedGb = state.totalCachedBytes / (1024.0 * 1024.0 * 1024.0)
                                    Button(
                                        onClick = onClearAllDownloads,
                                        enabled = !state.busy,
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E7A48)),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text("Free ${"%.2f".format(savedGb)} GB Cache", fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                    }
                                }
                                OutlinedButton(onClick = onDismissInstallComplete) {
                                    Text("Done", fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }

            // Collapsible Advanced Tools & Logs
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = onToggleAdvanced, modifier = Modifier.fillMaxWidth()) {
                            Text(if (state.showAdvanced) "Hide Advanced & Logs ▲" else "Advanced Tools & Logs ▼", color = Color(0xFF475569))
                        }
                        if (state.showAdvanced) {
                            Text(
                                "v${BuildConfig.VERSION_NAME} · Shizuku ${state.shizukuState.name} · Host ${state.hostBatteryPercent}% · ${"%.1f".format(state.hostFreeStorageGb)} GB free · Loke ${state.lokeVersion?.let { "v$it" } ?: "—"} · PIT ${state.pitData?.entries?.size ?: 0}",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = Color(0xFF475569),
                            )
                            state.updateStatusMessage?.let { updMsg ->
                                Text(updMsg, fontSize = 11.sp, color = Color(0xFF0B5FFF), fontWeight = FontWeight.Medium)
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
private fun SimpleCheckRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Text(label, fontSize = 12.sp, color = Color(0xFF1E293B), modifier = Modifier.padding(start = 4.dp))
    }
}
