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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.muhibkarim.samsungotg.app.BuildConfig
import dev.muhibkarim.samsungotg.app.usb.ShizukuState
import dev.muhibkarim.samsungotg.catalog.*

private enum class Tone(val bg: Color, val border: Color, val title: Color, val text: Color) {
    RED(Color(0xFFFFF1F2), Color(0xFFDC2626), Color(0xFF991B1B), Color(0xFF7F1D1D)),
    AMBER(Color(0xFFFFFBEB), Color(0xFFD97706), Color(0xFF92400E), Color(0xFF78350F)),
    BLUE(Color(0xFFEFF6FF), Color(0xFF0B5FFF), Color(0xFF1E3A8A), Color(0xFF1E40AF)),
    GREEN(Color(0xFFECFDF5), Color(0xFF0E7A48), Color(0xFF065F46), Color(0xFF047857)),
    SLATE(Color(0xFFF8FAFC), Color(0xFFE2E8F0), Color(0xFF0F1C2E), Color(0xFF334155)),
}

private val PageBg = Color(0xFFF3F5F8)
private val InkDark = Color(0xFF0F1C2E)
private val InkBody = Color(0xFF334155)
private val InkMuted = Color(0xFF64748B)

private const val REPO = "https://github.com/muhib-karim/universal-android-flasher"
private const val WEB_URL = "https://muhib-karim.github.io/universal-android-flasher/"
private const val BUG_URL = "$REPO/issues/new?template=bug_report.md"
private const val FEEDBACK_URL = "$REPO/issues/new?template=device_test_report.md"
private const val COMPAT_URL = "$REPO/blob/main/COMPATIBILITY.md"
private const val SAFETY_URL = "$REPO/blob/main/SAFETY-AND-REGIONS.md"
private const val LICENSE_URL = "$REPO/blob/main/LICENSE"

private fun fmtBytes(bytes: Long): String =
    if (bytes >= 1_073_741_824L) "${"%.2f".format(bytes / 1_073_741_824.0)} GB" else "${bytes / 1_048_576L} MB"

@Composable
internal fun UniversalFlasherScreen(state: UiState, actions: FlasherActions) {
    val deviceMeta = remember(state.inspectedDevice) {
        state.inspectedDevice?.let { DeviceRegistry.resolve(it.codename, it.model, it.manufacturer, it.brand, it.marketName) }
    }
    val safety = remember(state.inspectedDevice, state.selectedOsId, state.catalogEntries, state.hostBatteryPercent, state.hostFreeStorageGb, state.recoverySha256, state.otaZipSha256, state.visualConfirmations) {
        PreFlightSafetyEngine.evaluate(PreFlightContext(state.inspectedDevice, state.selectedOs, state.hostBatteryPercent, state.hostFreeStorageGb, state.recoverySha256 != null, state.otaZipSha256 != null, state.visualConfirmations))
    }
    var showConfirm by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }
    var showAboutExpanded by remember { mutableStateOf(false) }
    var showRegional by remember(state.inspectedDevice?.codename, state.inspectedDevice?.model) {
        mutableStateOf(deviceMeta != null && (deviceMeta.isChinaHkSnapdragonSamsung || deviceMeta.unlockMethod in setOf(UnlockMethodType.XIAOMI_WAIT_PERIOD, UnlockMethodType.OEM_PORTAL_KEY, UnlockMethodType.CARRIER_OR_VENDOR_LOCKED)))
    }
    val listState = rememberLazyListState()
    val isConnected = state.modeLabel != "DISCONNECTED"
    val installable = remember(state.catalogEntries) { state.catalogEntries.filter { it.tier != OsTier.STOCK_RECOVERY_ANCHOR } }
    val realBlockers = safety.gates.filter { it.status == GateStatus.BLOCK && it.id != "SHA256_INTEGRITY" }
    val missingVisual = safety.requiresDownloadModeVisualCheck && !(state.visualConfirmations.confirmedKgChecking && state.visualConfirmations.confirmedOemLockOff && state.visualConfirmations.confirmedFrpLockOff)
    val step4Active = state.pipelineStage in setOf(AutoPipelineStage.WAITING_USER_HOLD_RECOVERY_REBOOT, AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD) || state.modeLabel == "RECOVERY_ADB" || state.installCompletedOsTitle != null
    val step1Done = isConnected && state.inspectedDevice != null && state.inspectedDevice.flashLocked != true
    val step2Done = state.selectedOs?.let { it.otaZipArtifact != null && (it.recoveryArtifact == null || state.recoverySha256 != null) && state.otaZipSha256 != null } == true

    LaunchedEffect(state.pipelineStage, state.modeLabel, state.installCompletedOsTitle) {
        if (step4Active && listState.layoutInfo.totalItemsCount >= 3) runCatching { listState.animateScrollToItem((listState.layoutInfo.totalItemsCount - 3).coerceAtLeast(0)) }
    }

    if (showConfirm && state.selectedOs != null) {
        val os = state.selectedOs!!; val target = deviceMeta?.displayName ?: "your connected phone"
        AlertDialog(
            onDismissRequest = { showConfirm = false },
            title = { Text("Erase & Install ${os.provider} ${os.version}?", fontWeight = FontWeight.Bold, color = Tone.RED.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusBox(Tone.RED) {
                        Text("WARNING — READ BEFORE CONTINUING:", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Tone.RED.title)
                        Text("• ALL photos, apps, and data on $target will be permanently erased.", fontSize = 12.sp, color = Tone.RED.text)
                        if (deviceMeta?.hasKnoxFuse == true) Text("• Samsung Knox warranty fuse (0x1) will permanently trip.", fontSize = 12.sp, color = Tone.RED.text)
                        Text("• Keep the USB-C cable connected until the entire process completes. Use at your own risk.", fontSize = 12.sp, color = Tone.RED.text)
                    }
                    Text(
                        when {
                            os.gappsPolicy == GappsPolicy.INCLUDED_GAPPS -> "Next: Downloads & verifies ${os.title} (Google Play Store BUILT-IN — no extra GApps needed!), then prepares Custom Recovery on $target."
                            os.gappsPolicy == GappsPolicy.BUILT_IN_MICROG -> "Next: Downloads & SHA-256 verifies ${os.title} (MicroG built-in — no MindTheGapps needed!), then flashes Custom Recovery to $target."
                            os.gappsPolicy == GappsPolicy.SANDBOXED_GPLAY -> "Next: GrapheneOS uses Sandboxed Google Play (installed inside OS after boot). First-time installs should use the official GrapheneOS Web Installer to preserve bootloader re-locking."
                            state.includeGapps -> "Next: Downloads & SHA-256 verifies ${os.title} + Google Apps (MindTheGapps), flashes Custom Recovery, and installs BOTH in Recovery before first boot."
                            else -> "Next: Installs pure de-Googled ${os.title} WITHOUT Google Play Store. (Want Play Store? Cancel and select 'Include Google Apps' in Step 2 first!)"
                        },
                        fontSize = 12.sp, color = InkBody,
                    )
                }
            },
            confirmButton = { Button(onClick = { showConfirm = false; actions.onConfirmAndInstall() }, colors = ButtonDefaults.buttonColors(containerColor = Tone.GREEN.border)) { Text("I Understand — Erase & Start", fontWeight = FontWeight.Bold) } },
            dismissButton = { TextButton(onClick = { showConfirm = false }) { Text("Cancel", color = InkBody) } },
        )
    }

    if (showAboutDialog) {
        AlertDialog(
            onDismissRequest = { showAboutDialog = false },
            title = { Text("Universal Android Flasher v${BuildConfig.VERSION_NAME}", fontWeight = FontWeight.Bold, color = InkDark) },
            text = { AboutInfoBody(compact = true, onOpenUrl = actions.onOpenUrl) },
            confirmButton = { TextButton(onClick = { showAboutDialog = false }) { Text("Close") } },
        )
    }

    Surface(Modifier.fillMaxSize(), color = PageBg) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // HEADER
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Universal Android Flasher", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = InkDark, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val badge = when {
                            state.demoMode -> "v${BuildConfig.VERSION_NAME} · Demo Mode"
                            isConnected -> "v${BuildConfig.VERSION_NAME} · Connected (${state.modeLabel})"
                            state.shizukuState == ShizukuState.READY -> "v${BuildConfig.VERSION_NAME} · Auto-USB Ready"
                            else -> "v${BuildConfig.VERSION_NAME} · Universal Android & Samsung"
                        }
                        Text(badge, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = if (isConnected) Tone.GREEN.border else InkMuted)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { showAboutDialog = true }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("About", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = InkBody) }
                        OutlinedButton(onClick = actions.onScanUsb, enabled = !state.busy, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) { Text("Scan", maxLines = 1) }
                    }
                }
            }

            // IN-APP UPDATE BANNER
            state.availableUpdate?.let { upd ->
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = Tone.GREEN.bg), border = BorderStroke(1.5.dp, Tone.GREEN.border)) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text("Update Ready: ${upd.tagName}", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Tone.GREEN.title)
                                    val mb = if (upd.apkSizeBytes > 0) "${"%.1f".format(upd.apkSizeBytes / 1_048_576.0)} MB · " else ""
                                    Text("${mb}Installs in-place (SHA-256 verified)", fontSize = 11.sp, color = Tone.GREEN.text)
                                }
                                Button(onClick = actions.onInstallAppUpdate, enabled = !state.busy, colors = ButtonDefaults.buttonColors(containerColor = Tone.GREEN.border)) { Text("Update", maxLines = 1, fontWeight = FontWeight.Bold) }
                            }
                            state.transferBanner?.takeIf { it.placement == BannerPlacement.TOP_UPDATE }?.let { InlineProgressCard(it, actions.onCancelActive, actions.onBannerSecondaryAction) }
                        }
                    }
                }
            }

            // STEP 1: CONNECT TARGET PHONE
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White), border = if (step1Done) BorderStroke(1.dp, Tone.GREEN.border) else null) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        StepHeaderRow(if (step1Done) "✓ Step 1" else "Step 1", "Connect Target Phone", step1Done)
                        Text(state.deviceSummary, fontSize = 13.sp, color = InkBody)

                        state.inspectedDevice?.let { d ->
                            val meta = deviceMeta ?: DeviceRegistry.resolve(d.codename, d.model, d.manufacturer, d.brand, d.marketName)
                            val tone = when { meta.isLockedCarrierVariant -> Tone.RED; d.flashLocked == true -> Tone.AMBER; else -> Tone.GREEN }
                            val lockLabel = when (d.flashLocked) { false -> "Unlocked"; true -> "Locked"; null -> if (meta.protocol == FlashProtocol.SAMSUNG_ODIN) "Confirm in Step 3" else "Unknown" }
                            StatusBox(tone, radius = 10.dp, pad = 12.dp) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Text(meta.displayName, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = tone.title, modifier = Modifier.weight(1f))
                                    Pill(if (meta.hardwareVerified) "✓ Tested on Hardware" else "Community / Untested", if (meta.hardwareVerified) Tone.GREEN.border else Tone.AMBER.border, Color.White)
                                }
                                Text("${d.model} (${meta.canonicalCodename}) · ${if (meta.protocol == FlashProtocol.FASTBOOT) "Android Fastboot" else "Samsung Odin"}", fontSize = 12.sp, color = tone.text)
                                Text("Android ${d.androidRelease.ifBlank { "?" }} · Battery ${d.batteryPercent?.let { "$it%" } ?: "?"} · Bootloader: $lockLabel${if (d.trebleEnabled) " · Treble OK" else ""}", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = tone.text)
                            }
                            state.hardwareSpec?.let { spec ->
                                StatusBox(Tone.BLUE, pad = 9.dp) {
                                    Text("✓ Live Official Hardware Spec (${spec.vendor} ${spec.name})", fontWeight = FontWeight.Bold, fontSize = 11.sp, color = Tone.BLUE.title)
                                    val stack = if (spec.bootStackPartitions.isNotEmpty()) "Auto boot-stack: ${spec.bootStackPartitions.joinToString(" + ")} -> ${spec.recoveryPartitionName}" else "Recovery partition: ${spec.recoveryPartitionName}"
                                    Text("$stack · ${if (spec.isAbDevice) "A/B Seamless Slots" else "Single-Slot"}${spec.requiredStockAndroidVersion?.let { " · Stock Android $it Baseline" } ?: ""}", fontSize = 11.sp, color = Tone.BLUE.text)
                                    if (spec.recoveryBootCombo.isNotBlank()) Text("Recovery combo: ${spec.recoveryBootCombo}", fontSize = 10.sp, color = Tone.BLUE.text)
                                }
                            }
                            if (meta.isLockedCarrierVariant) NoticeText("BLOCKED — CARRIER-LOCKED MODEL: ${meta.displayName} (${d.model}) is a permanently carrier-locked Samsung variant (North America U/U1/W or Japan SC-/J/D) whose bootloader cannot be unlocked. Flashing custom OSes is permanently blocked by hardware.", Tone.RED, bold = true, borderDp = 1.5.dp)
                            else if (meta.isChinaHkSnapdragonSamsung) NoticeText("REGIONAL CHIPSET NOTE (${d.model}): Hong Kong / Taiwan / China Open Snapdragon Samsung models are unlockable, but use a DIFFERENT chipset & codename than Global Exynos ('F'/'B'/'N'). NEVER cross-flash Exynos images onto a '0' Snapdragon device!", Tone.AMBER, bold = true, borderDp = 1.5.dp)

                            if (meta.regionalWarnings.isNotEmpty()) {
                                StatusBox(Tone.AMBER) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Text("${meta.vendor} Regional & Safety Rules", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Tone.AMBER.title, modifier = Modifier.weight(1f))
                                        TextButton(onClick = { showRegional = !showRegional }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                                            Text(if (showRegional) "Hide ▲" else "Read ▼", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Tone.AMBER.title)
                                        }
                                    }
                                    if (showRegional) {
                                        if (meta.vendorUnlockNote.isNotBlank()) Text(meta.vendorUnlockNote, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Tone.AMBER.text)
                                        meta.regionalWarnings.forEach { Text("• $it", fontSize = 11.sp, color = Tone.AMBER.text) }
                                        NoticeText(meta.neverRelockWarning, Tone.RED, bold = true, pad = 8.dp)
                                        TextButton(onClick = { actions.onOpenUrl(SAFETY_URL) }, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                                            Text("Open Full Safety & Regions Guide ->", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Tone.BLUE.border)
                                        }
                                    }
                                }
                            }
                        }

                        state.pipelineMessage?.let { NoticeText(it, if (state.isWarningMessage) Tone.RED else Tone.BLUE, bold = state.isWarningMessage) }
                        state.transferBanner?.takeIf { it.placement == BannerPlacement.STEP_1_PHONE }?.let { InlineProgressCard(it, actions.onCancelActive, actions.onBannerSecondaryAction) }

                        if (isConnected) {
                            if (state.inspectedDevice == null && state.modeLabel in setOf("ADB", "CDC_ACM")) {
                                if (state.isSamsungConnected) Button(onClick = actions.onDirectDownloadMode, modifier = Modifier.fillMaxWidth()) { Text("Continue in Download Mode (No USB Debugging Needed)", maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold) }
                                if (state.modeLabel == "ADB") OutlinedButton(onClick = actions.onRetryInspect, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text("Retry Connecting to Phone", maxLines = 1) }
                            }
                        } else {
                            StatusBox(Tone.SLATE, radius = 10.dp, pad = 12.dp) {
                                Text("First-Time Quick Start (1 min)", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = InkDark)
                                Text("1. Back up important photos/files from the phone you want to flash.", fontSize = 12.sp, color = InkBody)
                                Text("2. On that target phone: Settings -> About phone -> tap Build number 7x -> Developer options -> turn ON 'OEM unlocking' & 'USB debugging'.", fontSize = 12.sp, color = InkBody)
                                Text("3. Plug both phones together with a USB-C cable — this phone downloads the OS and flashes it across the cable.", fontSize = 12.sp, color = InkBody)
                            }
                            NoticeText("Use carefully at your own risk: unlocking & flashing erases all data on the target phone. Always back up first. Provided AS-IS with no warranty.", Tone.RED, pad = 9.dp)
                            if (state.shizukuState != ShizukuState.NOT_RUNNING) {
                                Button(onClick = actions.onEnableAutoUsb, enabled = state.shizukuState == ShizukuState.NEEDS_PERMISSION || !state.busy, modifier = Modifier.fillMaxWidth()) {
                                    Text(if (state.shizukuState == ShizukuState.NEEDS_PERMISSION) "Enable Auto USB Host Mode (Shizuku)" else "Auto-Switch USB to Host + Charging", maxLines = 1, fontWeight = FontWeight.SemiBold)
                                }
                            }
                            OutlinedButton(onClick = actions.onOpenUsbSettings, modifier = Modifier.fillMaxWidth()) { Text("Open Android USB Settings", maxLines = 1) }
                        }
                    }
                }
            }

            // STEP 1B: ONE-TIME BOOTLOADER UNLOCK (only when locked)
            if (state.inspectedDevice?.flashLocked == true && deviceMeta?.isLockedCarrierVariant != true) {
                item {
                    val meta = deviceMeta!!; val dev = state.inspectedDevice
                    val isFb = meta.protocol == FlashProtocol.FASTBOOT
                    val stockMajor = dev.androidRelease.substringBefore('.').toIntOrNull() ?: 0
                    val oneUi8 = !isFb && !dev.isCustomOs && stockMajor >= 16
                    val blocked = meta.unlockMethod == UnlockMethodType.CARRIER_OR_VENDOR_LOCKED || oneUi8
                    val tone = if (blocked) Tone.RED else Tone.AMBER
                    Card(colors = CardDefaults.cardColors(containerColor = tone.bg), border = BorderStroke(2.dp, tone.border)) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(if (blocked) "Bootloader Unlock Unavailable on This Firmware" else "Action Needed: One-Time Bootloader Unlock", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = tone.title)
                            when {
                                oneUi8 -> Text("Samsung One UI 8 (Stock Android $stockMajor) permanently removed OEM Bootloader Unlocking globally. Stock One UI 8 Samsung phones cannot unlock their bootloader for custom OS installation.", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Tone.RED.text)
                                meta.unlockMethod == UnlockMethodType.CARRIER_OR_VENDOR_LOCKED -> Text(meta.vendorUnlockNote, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Tone.RED.text)
                                else -> {
                                    NoticeText("WARNING: Unlocking the bootloader permanently erases ALL photos, apps, and data on ${meta.displayName}. Back up anything important first!", Tone.RED, bold = true, borderDp = 1.5.dp)
                                    if (meta.unlockMethod in setOf(UnlockMethodType.XIAOMI_WAIT_PERIOD, UnlockMethodType.OEM_PORTAL_KEY)) {
                                        Surface(color = Color.White, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, Tone.AMBER.border), modifier = Modifier.fillMaxWidth()) {
                                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text("Manufacturer Prerequisite (${meta.vendor}): ${meta.vendorUnlockNote}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Tone.AMBER.title)
                                                val isMoto = meta.vendor.equals("Motorola", true); val isSony = meta.vendor.equals("Sony", true)
                                                if ((isMoto || isSony) && state.modeLabel == "FASTBOOT") {
                                                    var oemKey by remember { mutableStateOf("") }
                                                    if (isMoto) {
                                                        OutlinedButton(onClick = actions.onGetMotoUnlockData, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                                                            Text("1. Read Motorola Unlock Data (fastboot oem get_unlock_data)", fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                        }
                                                        state.oemUnlockDataOutput?.let { out ->
                                                            Surface(color = Color(0xFF0D1520), shape = RoundedCornerShape(6.dp), modifier = Modifier.fillMaxWidth()) {
                                                                Text(out, color = Color(0xFF93C5FD), fontFamily = FontFamily.Monospace, fontSize = 10.sp, modifier = Modifier.padding(8.dp))
                                                            }
                                                        }
                                                    }
                                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                                        OutlinedTextField(oemKey, { oemKey = it }, placeholder = { Text(if (isSony) "Sony IMEI unlock key" else "Motorola 20-char unlock key", fontSize = 12.sp) }, singleLine = true, modifier = Modifier.weight(1f))
                                                        Button(onClick = { actions.onUnlockWithKey(oemKey, isSony) }, enabled = !state.busy && oemKey.isNotBlank(), colors = ButtonDefaults.buttonColors(containerColor = Tone.AMBER.border)) { Text("Unlock", fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    Text("Turning on 'OEM unlocking' in Settings only gives permission — ${meta.displayName} stays locked until you confirm once on the hardware screen.", fontSize = 12.sp, color = Tone.AMBER.text)
                                    Button(onClick = actions.onPrepareUnlock, enabled = !state.busy && isConnected, colors = ButtonDefaults.buttonColors(containerColor = Tone.AMBER.border), modifier = Modifier.fillMaxWidth().height(48.dp)) {
                                        Text(if (isFb) "Reboot & Unlock Bootloader (1-Tap)" else "Reboot ${meta.displayName} into Unlock Screen", fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    Text(
                                        if (isFb) "Next: ${meta.unlockButtonCombo()}. The phone will erase everything and reboot unlocked."
                                        else "1. Keep USB plugged in and tap the amber button above.\n2. The instant it restarts, ${meta.unlockButtonCombo()} -> tap Volume Up to confirm (erases all data).\n3. After it boots to Welcome: connect Wi-Fi briefly (clears Samsung KG Prenormal lock), skip accounts, and plug back in.\n4. Re-enable Developer options (Settings -> About phone -> tap Build number 7x -> USB debugging ON) or tap 'Continue in Download Mode'.",
                                        fontSize = 12.sp, color = Tone.AMBER.text,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // STEP 2: CHOOSE OPERATING SYSTEM & DOWNLOAD STORAGE
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White), border = if (step2Done) BorderStroke(1.dp, Tone.GREEN.border) else null) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        StepHeaderRow(if (step2Done) "✓ Step 2" else "Step 2", "Choose Operating System", step2Done)
                        if (state.catalogLoading) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Text("Searching 12 global OS catalogs (LineageOS, microG, /e/OS, Evolution X, DerpFest, Infinity X, AxionAOSP, Paranoid Android, crDroid, PixelOS, GrapheneOS & Project Treble GSI)...", fontSize = 13.sp, color = InkBody)
                        } else if (installable.isEmpty()) {
                            Text(
                                if (state.inspectedDevice != null) "No device-specific builds found online for '${deviceMeta?.canonicalCodename ?: state.inspectedDevice.codename}'. Search another model below or check Project Treble GSI eligibility."
                                else "Connect ANY Android or Samsung phone in Step 1 — or search any of ${if (state.globalDeviceIndex.isNotEmpty()) "${state.globalDeviceIndex.size}+" else "370+"} global models (Pixel, Samsung, Xiaomi, Nothing, OnePlus, Realme, Motorola, Sony, Infinix, Tecno, Fairphone) to preview all compatible OSes:",
                                fontSize = 13.sp, color = InkMuted,
                            )
                            var query by remember { mutableStateOf("") }
                            val matches = remember(query, state.globalDeviceIndex) {
                                val q = query.trim().lowercase()
                                if (q.length < 2) emptyList() else state.globalDeviceIndex.filter { "${it.vendor} ${it.name} ${it.codename}".lowercase().contains(q) }.take(6)
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(query, { query = it }, placeholder = { Text("Pixel 8, Nothing, S10+, Redmi, Realme...", fontSize = 12.sp) }, singleLine = true, modifier = Modifier.weight(1f))
                                Button(onClick = { actions.onManualDeviceLookup(query) }, enabled = !state.busy && query.isNotBlank()) { Text("Browse", fontWeight = FontWeight.Bold) }
                            }
                            if (matches.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                matches.forEach { s ->
                                    Surface(onClick = { query = "${s.vendor} ${s.name}"; actions.onManualDeviceLookup(s.codename) }, color = Tone.SLATE.bg, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, Tone.SLATE.border), modifier = Modifier.fillMaxWidth()) {
                                        Row(Modifier.padding(horizontal = 10.dp, vertical = 7.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("${s.vendor} ${s.name}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = InkDark)
                                            Text(s.codename, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = Tone.BLUE.border)
                                        }
                                    }
                                }
                            }
                        } else {
                            Text("Found ${installable.size} compatible OS option(s) for ${deviceMeta?.displayName ?: "this phone"}:", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = InkMuted)
                            installable.forEach { entry ->
                                val selected = entry.id == state.selectedOsId
                                val cached = state.cachedBytesByOsId[entry.id] ?: 0L
                                val (gLabel, gTone) = when (entry.gappsPolicy) {
                                    GappsPolicy.INCLUDED_GAPPS -> "Google Play Built-In" to Tone.GREEN
                                    GappsPolicy.BUILT_IN_MICROG -> "MicroG Built-In" to Tone.BLUE
                                    GappsPolicy.SANDBOXED_GPLAY -> "Sandboxed GPlay" to Tone.BLUE
                                    GappsPolicy.OPTIONAL_MINDTHEGAPPS -> "Optional Google Apps" to Tone.AMBER
                                    GappsPolicy.INCLUDED_STOCK -> "Stock Google Apps" to Tone.SLATE
                                }
                                Surface(
                                    onClick = { if (!state.busy && !step4Active) actions.onSelectOs(entry) },
                                    shape = RoundedCornerShape(10.dp), color = if (selected) Tone.BLUE.bg else Tone.SLATE.bg,
                                    border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) Tone.BLUE.border else Tone.SLATE.border), modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                            Text(entry.title, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = InkDark, modifier = Modifier.weight(1f))
                                            val (bLbl, bCol) = when { entry.archived -> "Archived" to InkMuted; entry.tier == OsTier.TIER_1_VERIFIED -> "✓ Verified" to Tone.GREEN.border; else -> "Official" to Tone.AMBER.border }
                                            Text(bLbl, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = bCol)
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Pill(gLabel, gTone.bg, gTone.title)
                                            when {
                                                entry.isTrebleGsi -> Pill("Universal Treble GSI", Tone.AMBER.bg, Tone.AMBER.title)
                                                entry.additionalFlashArtifacts.isNotEmpty() -> Text("Auto ${entry.additionalFlashArtifacts.size + 1}-Part Boot Stack", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = Tone.BLUE.border)
                                                entry.recoveryArtifact == null && entry.provider != "GrapheneOS" -> Text("Needs Custom Recovery", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = Tone.AMBER.title)
                                            }
                                        }
                                        Text(entry.summary, fontSize = 12.sp, color = InkBody)
                                        val gb = entry.otaZipArtifact?.sizeBytes?.takeIf { it > 0 }?.let { " · ${fmtBytes(it)}" }.orEmpty()
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                            Text("Android ${entry.androidVersion} · ${entry.releaseDate}$gb", fontSize = 11.sp, color = Tone.BLUE.border, modifier = Modifier.weight(1f))
                                            if (cached > 0L) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Text("Saved ${fmtBytes(cached)}", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Tone.GREEN.title)
                                                TextButton(onClick = { actions.onDeleteOsDownloads(entry) }, enabled = !state.busy, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                                                    Text("Delete", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Tone.RED.border)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Per-OS Google Apps selection
                        state.selectedOs?.takeIf { it.tier != OsTier.STOCK_RECOVERY_ANCHOR }?.let { selOs ->
                            HorizontalDivider()
                            when (selOs.gappsPolicy) {
                                GappsPolicy.INCLUDED_GAPPS -> StatusBox(Tone.GREEN, radius = 10.dp, pad = 11.dp) {
                                    Text("✓ Google Play Store Built-In (${selOs.provider})", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Tone.GREEN.title)
                                    Text("${selOs.provider} already includes Google Play Store & Google Services out of the box. Do NOT flash MindTheGapps on top!", fontSize = 11.sp, color = Tone.GREEN.text)
                                }
                                GappsPolicy.BUILT_IN_MICROG -> StatusBox(Tone.BLUE, radius = 10.dp, pad = 11.dp) {
                                    Text("Google Apps Compatibility: Built-In MicroG", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Tone.BLUE.title)
                                    Text("${selOs.provider} includes open-source MicroG to run most Play Store apps without Google tracking. Do NOT flash MindTheGapps on ${selOs.provider}.", fontSize = 11.sp, color = Tone.BLUE.text)
                                }
                                GappsPolicy.SANDBOXED_GPLAY -> StatusBox(Tone.BLUE, radius = 10.dp, pad = 11.dp) {
                                    Text("Sandboxed Google Play (Pixel Exclusive · Bootloader Re-Lockable)", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Tone.BLUE.title)
                                    Text("NEVER flash MindTheGapps on GrapheneOS! Install official Sandboxed Google Play cleanly from GrapheneOS Apps AFTER booting. First-time installs should use the official GrapheneOS Web Installer so custom Verified Boot keys let you safely re-lock your Pixel bootloader.", fontSize = 11.sp, color = Tone.BLUE.text)
                                    selOs.officialGuideUrl?.let { url -> OutlinedButton(onClick = { actions.onOpenUrl(url) }, modifier = Modifier.fillMaxWidth()) { Text("Open Official GrapheneOS Web Installer", fontSize = 12.sp, fontWeight = FontWeight.Bold) } }
                                }
                                GappsPolicy.OPTIONAL_MINDTHEGAPPS -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Google Apps (Play Store, Gmail, Maps)", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = InkDark)
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        val gSize = state.gappsArtifact?.let { "MindTheGapps · ${it.sizeBytes / 1_048_576} MB" } ?: if (state.gappsLoading) "Checking MindTheGapps..." else "Play Store + Services"
                                        ChoiceChipCard(state.includeGapps, "Include Google Apps", gSize, Tone.GREEN, !state.busy && !step4Active, { actions.onSetIncludeGapps(true) }, Modifier.weight(1f))
                                        ChoiceChipCard(!state.includeGapps, "No Google Apps", "Pure de-Googled AOSP", Tone.BLUE, !state.busy && !step4Active, { actions.onSetIncludeGapps(false) }, Modifier.weight(1f))
                                    }
                                    NoticeText("IMPORTANT: Google Apps MUST be installed in Recovery BEFORE booting your new OS for the first time. If you boot first without Google Apps, you must factory reset to add them later.", Tone.AMBER, pad = 9.dp)
                                    if (state.includeGapps && (state.inspectedDevice?.isCustomOs == true || state.modeLabel == "RECOVERY_ADB")) {
                                        OutlinedButton(onClick = actions.onAddGappsOnly, enabled = !state.busy, border = BorderStroke(1.5.dp, Tone.GREEN.border), modifier = Modifier.fillMaxWidth()) {
                                            Text("Already on ${selOs.provider}? Add Google Apps Only (~2 min)", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Tone.GREEN.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                                GappsPolicy.INCLUDED_STOCK -> Unit
                            }
                            if (selOs.warnings.isNotEmpty() && (selOs.tier == OsTier.TIER_2_ADVANCED || selOs.archived)) {
                                StatusBox(Tone.AMBER, pad = 9.dp) {
                                    Text("${selOs.provider} Notes:", fontWeight = FontWeight.Bold, fontSize = 11.sp, color = Tone.AMBER.title)
                                    selOs.warnings.forEach { Text("• $it", fontSize = 11.sp, color = Tone.AMBER.text) }
                                    if (selOs.otaZipArtifact == null && selOs.officialGuideUrl != null) {
                                        TextButton(onClick = { actions.onOpenUrl(selOs.officialGuideUrl!!) }, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
                                            Text("Open Official ${selOs.provider} Download Page ->", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Tone.BLUE.border)
                                        }
                                    }
                                }
                            }
                        }

                        state.transferBanner?.takeIf { it.placement == BannerPlacement.STEP_2_DOWNLOAD }?.let { InlineProgressCard(it, actions.onCancelActive, actions.onBannerSecondaryAction) }

                        HorizontalDivider()
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Download Folder: ${state.downloadFolderLabel}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = InkBody, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("Saved OS files: ${fmtBytes(state.totalCachedBytes)} · ${"%.1f".format(state.hostFreeStorageGb)} GB free on this phone", fontSize = 11.sp, color = InkMuted)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = actions.onChooseDownloadFolder, enabled = !state.busy, modifier = Modifier.weight(1f)) { Text("Choose Folder", fontSize = 12.sp, maxLines = 1) }
                                if (state.hasCustomDownloadFolder) OutlinedButton(onClick = actions.onResetDownloadFolder, enabled = !state.busy) { Text("Default", fontSize = 12.sp, maxLines = 1) }
                                if (state.totalCachedBytes > 0L) OutlinedButton(onClick = actions.onClearAllDownloads, enabled = !state.busy, border = BorderStroke(1.dp, Tone.RED.border)) {
                                    Text("Clear All", fontSize = 12.sp, color = Tone.RED.border, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }

            // STEP 3: FLASH CUSTOM RECOVERY
            item {
                if (step4Active) {
                    Card(colors = CardDefaults.cardColors(containerColor = Tone.GREEN.bg), border = BorderStroke(1.dp, Tone.GREEN.border)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp)) {
                            Text("✓ Step 3 Complete — Custom Recovery Installed", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Tone.GREEN.title)
                            Text("Continue in Step 4 below.", fontSize = 12.sp, color = Tone.GREEN.text)
                        }
                    }
                } else {
                    Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            StepHeaderRow("Step 3", "Install Custom Recovery", false)
                            if (realBlockers.isNotEmpty() && state.selectedOs != null) {
                                StatusBox(Tone.RED, borderDp = 1.5.dp) {
                                    Text("Required before installing:", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Tone.RED.title)
                                    realBlockers.forEach { Text("• ${it.detail}", fontSize = 12.sp, color = Tone.RED.text) }
                                }
                            }
                            if (state.selectedOs != null && safety.requiresDownloadModeVisualCheck) {
                                StatusBox(Tone.AMBER) {
                                    Text("Confirm on your Samsung Download Mode screen:", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Tone.AMBER.title)
                                    SimpleCheckRow("KG STATUS shows CHECKING", state.visualConfirmations.confirmedKgChecking) { v -> actions.onUpdateVisual { it.copy(confirmedKgChecking = v) } }
                                    SimpleCheckRow("OEM LOCK shows OFF (U)", state.visualConfirmations.confirmedOemLockOff) { v -> actions.onUpdateVisual { it.copy(confirmedOemLockOff = v) } }
                                    SimpleCheckRow("FRP LOCK shows OFF", state.visualConfirmations.confirmedFrpLockOff) { v -> actions.onUpdateVisual { it.copy(confirmedFrpLockOff = v) } }
                                }
                            }
                            val sel = state.selectedOs
                            val canInstall = !state.busy && sel != null && sel.tier != OsTier.STOCK_RECOVERY_ANCHOR && sel.otaZipArtifact != null && realBlockers.isEmpty() && !missingVisual
                            val cachedReady = sel != null && (sel.recoveryArtifact == null || state.recoverySha256 != null) && state.otaZipSha256 != null
                            if (cachedReady && sel != null) NoticeText("✓ ${sel.provider} ${sel.version} is downloaded & SHA-256 verified on this phone — ready to flash over USB!", Tone.GREEN, bold = true)
                            else if (!canInstall && sel != null && sel.tier != OsTier.STOCK_RECOVERY_ANCHOR) {
                                OutlinedButton(onClick = actions.onPreDownloadOs, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                                    Text("Pre-Download ${sel.provider} on This Phone Now", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            state.transferBanner?.takeIf { it.placement == BannerPlacement.STEP_3_FLASH_RECOVERY }?.let { InlineProgressCard(it, actions.onCancelActive, actions.onBannerSecondaryAction) }
                            Button(onClick = { showConfirm = true }, enabled = canInstall, colors = ButtonDefaults.buttonColors(containerColor = Tone.GREEN.border), modifier = Modifier.fillMaxWidth().height(54.dp)) {
                                Text(
                                    sel?.let {
                                        when {
                                            it.otaZipArtifact == null -> "Open Official ${it.provider} Page in Step 2"
                                            it.recoveryArtifact == null && cachedReady -> "Open Recovery & Install ${it.provider} ${it.version}"
                                            it.recoveryArtifact == null -> "Download ${it.provider} ${it.version} Zip"
                                            cachedReady -> "Flash Recovery for ${it.provider} ${it.version}"
                                            else -> "Download & Start ${it.provider} ${it.version} Install"
                                        }
                                    } ?: "Select an OS in Step 2",
                                    fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            // STEP 4A: SAMSUNG BUTTON-HOLD RECOVERY REBOOT
            if (state.pipelineStage == AutoPipelineStage.WAITING_USER_HOLD_RECOVERY_REBOOT) {
                item {
                    val target = deviceMeta?.displayName ?: "your target phone"
                    val hold = deviceMeta?.recoveryHoldOnlyButtons()?.takeIf(String::isNotBlank) ?: "Volume Up + Power"
                    Card(colors = CardDefaults.cardColors(containerColor = Tone.AMBER.bg), border = BorderStroke(2.dp, Tone.AMBER.border)) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            StepHeaderRow("Step 4", "Boot Into Custom Recovery", false)
                            NoticeText("HOLD BUTTONS BEFORE TAPPING REBOOT: Samsung blocks apps from booting Recovery by software alone. If you don't hold these buttons first — or let go early — normal Android will boot and erase Recovery.", Tone.RED, bold = true, borderDp = 1.5.dp)
                            Surface(color = Color.White, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("1. Keep USB plugged in. Press & HOLD:\n    $hold\n    on $target RIGHT NOW.", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = InkDark)
                                    Text("2. WHILE STILL HOLDING those buttons, tap the green button below with your other hand.", fontSize = 13.sp, color = InkBody)
                                    Text("3. DO NOT LET GO when the screen goes black OR when the 'bootloader is unlocked' warning appears — keep holding ~12 seconds until Custom Recovery opens!", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Tone.GREEN.title)
                                }
                            }
                            Button(onClick = actions.onTriggerRecoveryReboot, colors = ButtonDefaults.buttonColors(containerColor = Tone.GREEN.border), modifier = Modifier.fillMaxWidth().height(56.dp)) {
                                Text("I'm Holding the Buttons — Reboot Now", fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            OutlinedButton(onClick = actions.onCloseOdinForManualRecovery, modifier = Modifier.fillMaxWidth()) {
                                Text("Alternative: Close Odin & Restart Manually (Vol Down + Power)", fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            TextButton(onClick = actions.onCancelActive, modifier = Modifier.align(Alignment.End)) { Text("Cancel", color = Tone.RED.border, fontWeight = FontWeight.Bold) }
                        }
                    }
                }
            }

            // STEP 4B: INSTALL OS -> OPTIONAL GOOGLE APPS IN RECOVERY
            if ((state.pipelineStage == AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD || state.modeLabel == "RECOVERY_ADB") && state.installCompletedOsTitle == null) {
                item {
                    val osLabel = state.selectedOs?.let { "${it.provider} ${it.version}" } ?: "your OS"
                    val target = deviceMeta?.displayName ?: "your target phone"
                    val recConn = state.modeLabel == "RECOVERY_ADB"; val gappsStage = state.osSideloadCompletedForGapps
                    Card(colors = CardDefaults.cardColors(containerColor = Color.White), border = BorderStroke(2.dp, if (recConn) Tone.GREEN.border else Tone.BLUE.border)) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            StepHeaderRow(if (gappsStage) "Step 4B" else "Step 4", when { gappsStage -> "Install Google Apps (MindTheGapps)"; recConn -> "Custom Recovery Connected!"; else -> "Install OS on $target" }, false)
                            if (gappsStage) {
                                NoticeText("DO NOT REBOOT TO SYSTEM YET! Google Apps must be flashed in Recovery BEFORE your first boot.", Tone.RED, bold = true, borderDp = 1.5.dp)
                                StatusBox(Tone.SLATE, radius = 10.dp, pad = 12.dp) {
                                    if (state.inspectedDevice?.isAbDevice == true) {
                                        Text("1. Required on A/B phones ($target): tap Advanced -> Reboot to Recovery so Google Apps installs to the new OS slot.", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = InkDark)
                                        Text("2. Once Recovery reloads, tap Apply update -> Apply from ADB.", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = InkDark)
                                    } else {
                                        Text("1. If you already booted into Android once before adding Google Apps, tap Factory reset -> Format data / factory reset -> Format data first!", fontSize = 13.sp, color = InkDark)
                                        Text("2. Tap Apply update -> Apply from ADB (wait for 'Now send the package...').", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = InkDark)
                                    }
                                    Text("3. Tap the green button below to stream MindTheGapps (~1–2 min).", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Tone.GREEN.title)
                                }
                                NoticeText("EXPECTED PROMPT ON TARGET PHONE: Recovery will ask 'Signature verification failed — Install anyway?'. Tap YES! This is 100% normal because Google Apps aren't signed with LineageOS's key.", Tone.AMBER, bold = true, borderDp = 1.5.dp)
                            } else {
                                StatusBox(Tone.SLATE, radius = 10.dp, pad = 12.dp) {
                                    Text("1. On $target Recovery screen: tap Factory reset -> Format data / factory reset -> Format data.", fontSize = 13.sp, color = InkDark)
                                    Text("2. Tap Back arrow -> Apply update -> Apply from ADB.", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = InkDark)
                                    Text(if (state.includeGapps) "3. Tap the green button below to install $osLabel first — DO NOT reboot when done (Step 4B will immediately install Google Apps next!)." else "3. Wait until the bottom of $target says 'Now send the package...', then tap the green button below!", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Tone.GREEN.title)
                                }
                            }
                            state.sideloadErrorBanner?.let { NoticeText(it, Tone.RED, bold = true, borderDp = 1.5.dp) }
                            state.transferBanner?.takeIf { it.placement == BannerPlacement.STEP_4_SIDELOAD }?.let { InlineProgressCard(it, actions.onCancelActive, actions.onBannerSecondaryAction) }
                            if (!gappsStage) StatusBox(Tone.BLUE) {
                                Text("What's normal while installing (do NOT unplug):", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Tone.BLUE.title)
                                Text("• Pausing 2–4 minutes at ~47% ('Verifying update package...') is completely normal.", fontSize = 11.sp, color = Tone.BLUE.text)
                                Text("• Seeing 'ERROR: recovery: [liblp] Logical partition metadata has invalid geometry magic signature' right before 'Flashing initial dynamic partitions...' is 100% normal when upgrading from Stock Samsung.", fontSize = 11.sp, color = Tone.BLUE.text)
                            }
                            val ready = if (gappsStage) state.gappsFilePath != null else state.otaZipFilePath != null
                            if (recConn && ready) {
                                Button(onClick = if (gappsStage) actions.onRunGappsSideload else actions.onRunSideload, enabled = !state.busy, colors = ButtonDefaults.buttonColors(containerColor = Tone.GREEN.border), modifier = Modifier.fillMaxWidth().height(56.dp)) {
                                    val lbl = if (gappsStage) (if (state.busy) "Installing Google Apps..." else "I'm in 'Apply from ADB' — Install Google Apps") else (if (state.busy) "Installing $osLabel..." else "I'm in 'Apply from ADB' — Install $osLabel")
                                    Text(lbl, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }

            // STEP 5: INSTALLATION COMPLETE
            state.installCompletedOsTitle?.let { finished ->
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = Tone.GREEN.bg), border = BorderStroke(2.dp, Tone.GREEN.border)) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("✓ Installation Complete!", fontWeight = FontWeight.Bold, fontSize = 19.sp, color = Tone.GREEN.title)
                            Text("$finished finished installing to your target phone.", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Tone.GREEN.text)
                            Surface(color = Color.White, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("1. Confirm the bottom of your target phone says 'Install completed with status 0'.", fontSize = 13.sp, color = InkDark)
                                    Text("2. Tap 'Reboot system now' on your target phone (or Back arrow first if you're still in Apply update).", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = InkDark)
                                    Text("3. You can unplug the USB-C cable now — first boot takes 2–4 minutes!", fontSize = 13.sp, color = InkBody)
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (state.totalCachedBytes > 0L) Button(onClick = actions.onClearAllDownloads, enabled = !state.busy, colors = ButtonDefaults.buttonColors(containerColor = Tone.GREEN.border), modifier = Modifier.weight(1f)) {
                                    Text("Free ${fmtBytes(state.totalCachedBytes)} Cache", fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                }
                                OutlinedButton(onClick = { actions.onOpenUrl(FEEDBACK_URL) }) { Text("Report Success", fontSize = 12.sp, maxLines = 1) }
                                OutlinedButton(onClick = actions.onDismissInstallComplete) { Text("Done", fontSize = 12.sp, maxLines = 1) }
                            }
                        }
                    }
                }
            }

            // ABOUT, DISCLAIMER, LICENSE & FEEDBACK
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        TextButton(onClick = { showAboutExpanded = !showAboutExpanded }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (showAboutExpanded) "Hide About, License & Feedback ▲" else "About, Disclaimer, License & Feedback ▼", color = InkDark, fontWeight = FontWeight.SemiBold)
                        }
                        if (showAboutExpanded) AboutInfoBody(compact = false, onOpenUrl = actions.onOpenUrl)
                    }
                }
            }

            // ADVANCED TOOLS & PROTOCOL LOGS
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = actions.onToggleAdvanced, modifier = Modifier.fillMaxWidth()) {
                            Text(if (state.showAdvanced) "Hide Advanced Tools & Logs ▲" else "Advanced Tools & Logs ▼", color = InkMuted)
                        }
                        if (state.showAdvanced) {
                            Text("v${BuildConfig.VERSION_NAME} · Shizuku ${state.shizukuState.name} · Host ${state.hostBatteryPercent}% · ${"%.1f".format(state.hostFreeStorageGb)} GB free · Loke ${state.lokeVersion?.let { "v$it" } ?: "—"} · PIT ${state.pitData?.entries?.size ?: 0}", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = InkBody)
                            state.updateStatusMessage?.let { Text(it, fontSize = 11.sp, color = Tone.BLUE.border, fontWeight = FontWeight.Medium) }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = actions.onStartDemo, enabled = !state.busy, modifier = Modifier.weight(1f)) { Text("Demo", fontSize = 12.sp, maxLines = 1) }
                                OutlinedButton(onClick = actions.onReadOnlyPitTest, enabled = !state.busy && state.modeLabel in setOf("DOWNLOAD_MODE", "DEMO:DOWNLOAD_MODE"), modifier = Modifier.weight(1f)) { Text("PIT Dump", fontSize = 12.sp, maxLines = 1) }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = actions.onFlashRecoveryDryRun, enabled = !state.busy && state.recoverySha256 != null, modifier = Modifier.weight(1f)) { Text("Dry-Run", fontSize = 12.sp, maxLines = 1) }
                                OutlinedButton(onClick = actions.onRunSideload, enabled = !state.busy && state.otaZipSha256 != null, modifier = Modifier.weight(1f)) { Text("Sideload", fontSize = 12.sp, maxLines = 1) }
                            }
                            Surface(color = Color(0xFF0D1520), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("Trace Log (otg_trace.log)", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        TextButton(onClick = actions.onClearLog) { Text("Clear", color = Color(0xFF93C5FD), fontSize = 11.sp) }
                                    }
                                    state.logs.takeLast(16).forEach { Text(it, color = Color(0xFFD5E2F2), fontFamily = FontFamily.Monospace, fontSize = 10.sp) }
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
private fun StatusBox(tone: Tone, borderDp: Dp = 1.dp, radius: Dp = 8.dp, pad: Dp = 10.dp, content: @Composable ColumnScope.() -> Unit) {
    Surface(color = tone.bg, shape = RoundedCornerShape(radius), border = BorderStroke(borderDp, tone.border), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(pad), verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
    }
}

@Composable
private fun NoticeText(text: String, tone: Tone, bold: Boolean = false, borderDp: Dp = 1.dp, pad: Dp = 10.dp) {
    Surface(color = tone.bg, shape = RoundedCornerShape(8.dp), border = BorderStroke(borderDp, tone.border), modifier = Modifier.fillMaxWidth()) {
        Text(text, fontSize = 12.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium, color = tone.title, modifier = Modifier.padding(pad))
    }
}

@Composable
private fun Pill(text: String, bg: Color, fg: Color) {
    Surface(color = bg, shape = RoundedCornerShape(999.dp)) {
        Text(text, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = fg, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
    }
}

@Composable
private fun ChoiceChipCard(selected: Boolean, title: String, subtitle: String, tone: Tone, enabled: Boolean, onClick: () -> Unit, modifier: Modifier) {
    Surface(
        onClick = { if (enabled) onClick() }, shape = RoundedCornerShape(10.dp),
        color = if (selected) tone.bg else Tone.SLATE.bg, border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) tone.border else Tone.SLATE.border), modifier = modifier,
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(if (selected) "✓ $title" else title, fontWeight = FontWeight.Bold, fontSize = 12.sp, color = if (selected) tone.title else InkDark)
            Text(subtitle, fontSize = 11.sp, color = if (selected) tone.text else InkMuted)
        }
    }
}

@Composable
private fun AboutInfoBody(compact: Boolean, onOpenUrl: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text("Universal Android Flasher v${BuildConfig.VERSION_NAME} — Phone-to-Phone USB OTG & WebUSB Android OS Installer by Muhib Karim.", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = InkDark)
        StatusBox(Tone.GREEN, pad = 9.dp) {
            if (!compact) Text("Hardware Verification Status", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Tone.GREEN.title)
            Text("Verified live on hardware: Samsung Galaxy S10+ (SM-G975F / beyond2lte) — Stock Android 12 -> LineageOS 23.2 (Android 16) via Galaxy S23 Ultra OTG. Supports 370+ LineageOS / 38-OEM devices + 298 /e/OS models across 12 live OS ecosystems + Universal Project Treble GSI for unlockable Android phones worldwide.", fontSize = 11.sp, color = Tone.GREEN.text)
        }
        StatusBox(Tone.RED, borderDp = if (compact) 1.dp else 1.5.dp, pad = 9.dp) {
            if (!compact) Text("Disclaimer & Limitation of Liability", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Tone.RED.title)
            Text("DISCLAIMER: Unlocking bootloaders and flashing custom firmware carries inherent risk (data loss, permanent Samsung Knox 0x1 trip, or bricked devices if interrupted or used on unsupported variants). Always back up first. Provided AS-IS without warranty; Muhib Karim and contributors accept NO responsibility for damage or data loss.", fontSize = 11.sp, color = Tone.RED.text)
        }
        StatusBox(Tone.BLUE, pad = 9.dp) {
            if (!compact) Text("Open-Source License (Apache-2.0 · Credit Required)", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Tone.BLUE.title)
            Text("Copyright © 2026 Muhib Karim. Licensed under Apache-2.0 with mandatory NOTICE attribution. Anyone using, modifying, forking, or redistributing this project MUST credit Muhib Karim and preserve LICENSE & NOTICE.", fontSize = 11.sp, color = Tone.BLUE.text)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onOpenUrl(BUG_URL) }, colors = ButtonDefaults.buttonColors(containerColor = Tone.RED.border), modifier = Modifier.weight(1f)) { Text(if (compact) "Report Issue" else "Report Bug / Issue", fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
            OutlinedButton(onClick = { onOpenUrl(if (compact) WEB_URL else FEEDBACK_URL) }, modifier = Modifier.weight(1f)) { Text(if (compact) "Web Flasher" else "Feedback / Device Test", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        if (!compact) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Web Flasher" to WEB_URL, "Safety" to SAFETY_URL, "Devices" to COMPAT_URL, "License" to LICENSE_URL).forEach { (lbl, url) ->
                OutlinedButton(onClick = { onOpenUrl(url) }, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)) { Text(lbl, fontSize = 11.sp, maxLines = 1) }
            }
        }
    }
}

@Composable
private fun StepHeaderRow(stepLabel: String, title: String, completed: Boolean) {
    val t = if (completed) Tone.GREEN else Tone.BLUE
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(color = t.bg, shape = RoundedCornerShape(999.dp), border = BorderStroke(1.dp, t.border)) {
            Text(stepLabel, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = t.title, modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp))
        }
        Text(title, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = InkDark, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun InlineProgressCard(tb: ActiveTransferBanner, onCancel: () -> Unit, onSecondary: () -> Unit) {
    StatusBox(Tone.BLUE, borderDp = 1.5.dp, radius = 10.dp, pad = 12.dp) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(tb.title, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Tone.BLUE.title, modifier = Modifier.weight(1f))
            if (tb.cancellable) TextButton(onClick = onCancel, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) { Text("Cancel", color = Tone.RED.border, fontWeight = FontWeight.Bold, maxLines = 1) }
        }
        tb.subtitle?.let { Text(it, fontSize = 12.sp, color = Tone.BLUE.text) }
        if (tb.indeterminate) LinearProgressIndicator(Modifier.fillMaxWidth())
        else {
            LinearProgressIndicator(progress = { (tb.percent / 100f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            Text("${tb.percent}%  ·  ${tb.speedLabel}  ·  ETA ${tb.etaLabel}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace, color = Tone.BLUE.border)
        }
        tb.secondaryActionLabel?.let { Button(onClick = onSecondary, modifier = Modifier.fillMaxWidth()) { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold) } }
    }
}

@Composable
private fun SimpleCheckRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Text(label, fontSize = 12.sp, color = InkDark, modifier = Modifier.padding(start = 4.dp))
    }
}
