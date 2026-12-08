package dev.muhibkarim.samsungotg.app.ui

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import dev.muhibkarim.samsungotg.app.download.ArtifactDownloader
import dev.muhibkarim.samsungotg.app.service.OtgSessionService
import dev.muhibkarim.samsungotg.app.usb.AdbRsaSigner
import dev.muhibkarim.samsungotg.app.usb.AndroidUsbHelper
import dev.muhibkarim.samsungotg.catalog.*
import dev.muhibkarim.samsungotg.loke.*
import dev.muhibkarim.samsungotg.modeswitcher.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class AutoPipelineStage {
    IDLE,
    AUTO_CHECK_WAITING_DOWNLOAD_MODE,
    AUTO_FLASH_WAITING_DOWNLOAD_MODE,
    AUTO_FLASH_WAITING_RECOVERY_SIDELOAD,
}

data class ActiveTransferBanner(
    val title: String,
    val percent: Int,
    val speedLabel: String,
    val etaLabel: String,
    val indeterminate: Boolean = false,
)

data class UiState(
    val busy: Boolean = false,
    val demoMode: Boolean = false,
    val deviceSummary: String = "Connect target phone via USB-C OTG...",
    val modeLabel: String = "DISCONNECTED",
    val hostBatteryPercent: Int = 80,
    val hostFreeStorageGb: Double = 32.0,
    val inspectedDevice: InspectedDeviceProfile? = null,
    val catalogLoading: Boolean = false,
    val catalogEntries: List<OsCatalogEntry> = emptyList(),
    val selectedOsId: String? = null,
    val recoveryFilePath: String? = null,
    val recoverySha256: String? = null,
    val otaZipFilePath: String? = null,
    val otaZipSha256: String? = null,
    val visualConfirmations: VisualConfirmations = VisualConfirmations(),
    val showUnlockWizard: Boolean = false,
    val lokeVersion: Int? = null,
    val dvifSummary: String? = null,
    val pitData: PitData? = null,
    val pipelineStage: AutoPipelineStage = AutoPipelineStage.IDLE,
    val pipelineMessage: String? = null,
    val transferBanner: ActiveTransferBanner? = null,
    val sideloadStatusBanner: String? = null,
    val logs: List<String> = listOf("Ready (v0.2.4). Live USB OTG auto-detect active — connect phone to inspect & load OS catalog."),
) {
    val selectedOs: OsCatalogEntry?
        get() = catalogEntries.firstOrNull { it.id == selectedOsId }
}

object DemoHardware {
    val s10PlusEntries = listOf(
        PitEntry(0, 8, 1, 5, 1, 0, 2048, partitionName = "BOTA0", flashFilename = "bota0.bin"),
        PitEntry(0, 8, 2, 5, 1, 2048, 16384, partitionName = "EFS", flashFilename = "efs.img"),
        PitEntry(0, 8, 10, 5, 1, 32768, 13824, partitionName = "BOOT", flashFilename = "boot.img"),
        PitEntry(0, 8, 11, 5, 1, 46592, 16512, partitionName = "RECOVERY", flashFilename = "recovery.img"),
        PitEntry(0, 8, 12, 5, 1, 63104, 2048, partitionName = "DTBO", flashFilename = "dtbo.img"),
        PitEntry(0, 8, 13, 5, 1, 65152, 128, partitionName = "VBMETA", flashFilename = "vbmeta.img"),
        PitEntry(1, 8, 14, 5, 1, 65280, 24576, partitionName = "RADIO", flashFilename = "modem.bin"),
        PitEntry(0, 8, 18, 5, 1, 89856, 1310720, partitionName = "SYSTEM", flashFilename = "system.img"),
        PitEntry(0, 8, 19, 5, 1, 1400576, 262144, partitionName = "VENDOR", flashFilename = "vendor.img"),
        PitEntry(0, 8, 25, 5, 0, 1998464, 117440512, partitionName = "USERDATA", flashFilename = "userdata.img"),
    )

    val demoProfile = InspectedDeviceProfile(
        codename = "beyond2lte",
        model = "SM-G975F",
        bootloaderVersion = "G975FXXSGHWC1",
        androidRelease = "12",
        salesCode = "XSA",
        flashLocked = false,
        knoxWarrantyBit = 0,
        batteryPercent = 82,
        detectedAccountsCount = 0,
        hasDeviceOwner = false,
        isCustomOs = false,
        deviceBanner = "device::ro.product.name=beyond2ltexx",
    )

    val fallbackDemoCatalog = listOf(
        OsCatalogEntry(
            id = "lineage-beyond2lte-23.2-2026-12-05",
            provider = "LineageOS",
            title = "LineageOS 23.2 (Official)",
            version = "23.2",
            androidVersion = 16,
            releaseDate = "2026-12-05",
            codename = "beyond2lte",
            tier = OsTier.TIER_1_VERIFIED,
            summary = "Clean, battery-focused AOSP Android 16. Official SHA-256 verified recovery + signed OTA zip.",
            recoveryArtifact = OsArtifact(
                ArtifactRole.RECOVERY_IMAGE,
                "recovery.img",
                "https://mirrorbits.lineageos.org/full/beyond2lte/20261205/recovery.img",
                67_633_152L,
                "0480749eb9ac24e7000000000000000000000000000000000000000000000000",
            ),
            otaZipArtifact = OsArtifact(
                ArtifactRole.OTA_ZIP,
                "lineage-23.2-20261205-nightly-beyond2lte-signed.zip",
                "https://mirrorbits.lineageos.org/full/beyond2lte/20261205/lineage-23.2-20261205-nightly-beyond2lte-signed.zip",
                1_174_840_699L,
                "1e638946aadfe5e4000000000000000000000000000000000000000000000000",
            ),
            warnings = listOf(
                "Requires Stock Android 12 firmware baseline before install.",
                "Keep S10+ >=50% charged through first reboot (bota0/1/2 firmware apply).",
            ),
        ),
        OsCatalogEntry(
            id = "eos-beyond2lte-4.5.1-a15-2026-11-18",
            provider = "/e/OS",
            title = "/e/OS 4.5.1 (Android 15 · community)",
            version = "4.5.1-a15",
            androidVersion = 15,
            releaseDate = "2026-11-18",
            codename = "beyond2lte",
            tier = OsTier.TIER_1_VERIFIED,
            summary = "Privacy-first de-Googled Android 15 with MicroG built-in.",
            recoveryArtifact = OsArtifact(
                ArtifactRole.RECOVERY_IMAGE,
                "recovery-e-4.5.1-a15-20261118716003-community-beyond2lte.img",
                "https://images.ecloud.global/community/beyond2lte/recovery-e-4.5.1-a15-20261118716003-community-beyond2lte.img",
                67_633_152L,
                "5738ceb760548e7b000000000000000000000000000000000000000000000000",
            ),
            otaZipArtifact = OsArtifact(
                ArtifactRole.OTA_ZIP,
                "e-4.5.1-a15-20261118716003-community-beyond2lte.zip",
                "https://images.ecloud.global/community/beyond2lte/e-4.5.1-a15-20261118716003-community-beyond2lte.zip",
                1_550_000_000L,
                "d4bed38d7253ecdc000000000000000000000000000000000000000000000000",
            ),
        ),
    )

    fun createLokeTransport(): UsbBulkTransport {
        val pit = PitCodec.buildSyntheticPit(s10PlusEntries)
        val q = ArrayDeque<ByteArray>()
        fun resp(t: Int, v: Int) = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(0, t).putInt(4, v).array()
        return object : UsbBulkTransport {
            override val requiresControlZlp: Boolean = true
            override suspend fun bulkOut(data: ByteArray, timeoutMs: Int): Int {
                if (data.contentEquals(LokePackets.DVIF_REQUEST)) {
                    q.add("@#MODEL=SM-G975F;VER=G975FXXSGHWC1;SALES=XSA;CAPA=512;".toByteArray(Charsets.US_ASCII))
                    return data.size
                }
                if (data.contentEquals(LokePackets.HANDSHAKE_REQUEST)) {
                    q.add(LokePackets.HANDSHAKE_EXPECTED)
                    return 4
                }
                val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
                val ctrl = bb.getInt(0)
                val req = bb.getInt(4)
                when (ctrl) {
                    LokePackets.CONTROL_TYPE_SESSION -> q.add(resp(ctrl, 0x00038000))
                    LokePackets.CONTROL_TYPE_PIT_FILE -> when (req) {
                        LokePackets.PIT_REQ_DUMP -> q.add(resp(ctrl, pit.size))
                        LokePackets.PIT_REQ_PART -> {
                            val idx = bb.getInt(8)
                            val start = idx * LokePackets.PIT_CHUNK_SIZE
                            q.add(pit.copyOfRange(start, minOf(start + LokePackets.PIT_CHUNK_SIZE, pit.size)))
                        }
                        LokePackets.PIT_REQ_END_TRANSFER -> q.add(resp(ctrl, 0))
                    }
                    LokePackets.CONTROL_TYPE_END_SESSION -> q.add(resp(ctrl, 0))
                }
                return data.size
            }
            override suspend fun bulkIn(length: Int, timeoutMs: Int): ByteArray = q.removeFirst()
        }
    }
}

class MainActivity : ComponentActivity() {
    private lateinit var usbManager: UsbManager
    private val uiState = MutableStateFlow(UiState())
    private val catalogClient = OsCatalogClient()
    private var activeDevice: UsbDevice? = null
    private var autoInspectedDeviceName: String? = null
    private var permissionRequestedFor: String? = null
    private var watchJob: Job? = null
    private var idleScanJob: Job? = null

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    val dev = extractUsbDevice(intent)
                    permissionRequestedFor = null
                    if (granted && dev != null) {
                        activeDevice = dev
                        updateDeviceState(dev)
                        appendLog("USB permission granted: ${dev.productName ?: dev.deviceName} (VID=0x${dev.vendorId.toString(16)} PID=0x${dev.productId.toString(16)})")
                        onUsbAuthorized(dev)
                    } else {
                        appendLog("USB permission denied by user.")
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    permissionRequestedFor = null
                    scanUsbDevices(autoTrigger = true, manual = false)
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    activeDevice = null
                    autoInspectedDeviceName = null
                    permissionRequestedFor = null
                    uiState.update {
                        it.copy(
                            deviceSummary = "USB device detached — live auto-detect waiting for re-attach...",
                            modeLabel = "DISCONNECTED",
                            demoMode = false,
                        )
                    }
                    appendLog("USB device detached.")
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
        refreshHostTelemetry()

        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        // RECEIVER_EXPORTED is required on Android 14-16 (targetSdk 35) so SystemUI's USB permission callback reaches onReceive()
        ContextCompat.registerReceiver(this, usbReceiver, filter, ContextCompat.RECEIVER_EXPORTED)

        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF0B5FFF))) {
                val state by uiState.collectAsState()
                OtgFlasherWorkstation(
                    state = state,
                    onScanUsb = { scanUsbDevices(autoTrigger = true, manual = true) },
                    onStartDemo = { startDemo() },
                    onOneTapAutoCheck = { runOneTapAutoCheck() },
                    onOneTapDownloadAndFlash = { runOneTapDownloadAndFlash() },
                    onInspectAndLoadCatalog = { inspectDeviceAndLoadCatalog() },
                    onSelectOs = { selectOs(it) },
                    onDownloadSelectedOs = { downloadSelectedOsArtifacts() },
                    onUpdateVisual = { updater -> uiState.update { it.copy(visualConfirmations = updater(it.visualConfirmations)) } },
                    onToggleUnlockWizard = { uiState.update { it.copy(showUnlockWizard = !it.showUnlockWizard) } },
                    onRebootTarget = { target -> runModeReboot(target, useAtFallback = false) },
                    onAtRebootDownload = { runModeReboot(RebootTarget.DOWNLOAD, useAtFallback = true) },
                    onReadOnlyPitTest = { rebootAfter -> runLokePitDump(rebootAfter) },
                    onFlashRecovery = { dryRun -> runControlledRecoveryFlash(dryRun) },
                    onRunSideload = { runOtgSideload() },
                    onClearLog = { uiState.update { it.copy(logs = emptyList()) } },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        permissionRequestedFor = null
        appendLog("USB attach intent received -> scanning...")
        scanUsbDevices(autoTrigger = true, manual = false)
    }

    override fun onResume() {
        super.onResume()
        scanUsbDevices(autoTrigger = true, manual = false)
        startIdleUsbPolling()
    }

    override fun onPause() {
        idleScanJob?.cancel()
        super.onPause()
    }

    override fun onDestroy() {
        idleScanJob?.cancel()
        watchJob?.cancel()
        runCatching { unregisterReceiver(usbReceiver) }
        OtgSessionService.stop(this)
        super.onDestroy()
    }

    private fun startIdleUsbPolling() {
        idleScanJob?.cancel()
        idleScanJob = lifecycleScope.launch {
            while (true) {
                delay(1500)
                if (uiState.value.demoMode || uiState.value.busy) continue
                val match = usbManager.deviceList.values.firstOrNull { it.vendorId in AndroidUsbHelper.SUPPORTED_VIDS }
                if (match != null) {
                    val prev = activeDevice
                    val newlyAttached = prev == null || prev.deviceName != match.deviceName || uiState.value.modeLabel == "DISCONNECTED"
                    val permissionJustGranted = usbManager.hasPermission(match) && permissionRequestedFor == match.deviceName
                    if (newlyAttached || permissionJustGranted) {
                        if (permissionJustGranted) {
                            permissionRequestedFor = null
                            appendLog("USB permission verified for ${match.productName ?: match.deviceName}.")
                        }
                        scanUsbDevices(autoTrigger = true, manual = false)
                    }
                } else if (activeDevice != null) {
                    activeDevice = null
                    autoInspectedDeviceName = null
                    permissionRequestedFor = null
                    scanUsbDevices(autoTrigger = false, manual = false)
                }
            }
        }
    }

    private fun refreshHostTelemetry() {
        val bm = getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val batt = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 1..100 } ?: 80
        val freeGb = runCatching { ArtifactDownloader.freeStorageGb(this) }.getOrDefault(16.0)
        uiState.update { it.copy(hostBatteryPercent = batt, hostFreeStorageGb = freeGb) }
    }

    private fun extractUsbDevice(intent: Intent): UsbDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }

    private fun appendLog(msg: String) {
        val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        val line = "[$ts] $msg"
        uiState.update { it.copy(logs = (it.logs + line).takeLast(180)) }
        runCatching {
            val logFile = File(getExternalFilesDir(null) ?: filesDir, "otg_trace.log")
            logFile.appendText("$line\n")
        }
    }

    private fun scanUsbDevices(autoTrigger: Boolean, manual: Boolean = false) {
        refreshHostTelemetry()
        if (manual) {
            permissionRequestedFor = null
            autoInspectedDeviceName = null
        }
        val allDevices = usbManager.deviceList.values.toList()
        val dev = allDevices.firstOrNull { it.vendorId in AndroidUsbHelper.SUPPORTED_VIDS }
        if (dev == null) {
            activeDevice = null
            val summary = if (allDevices.isEmpty()) {
                "0 USB host devices seen by Android. Pull down notifications -> tap USB -> flip 'USB controlled by' to 'Connected device' (Charge connected device ON) or replug cable."
            } else {
                val listed = allDevices.joinToString {
                    "${it.productName ?: "USB"}(0x${it.vendorId.toString(16)}:0x${it.productId.toString(16)})"
                }
                "USB attached, but unsupported VID: $listed"
            }
            val changed = uiState.value.deviceSummary != summary || uiState.value.modeLabel != "DISCONNECTED"
            uiState.update {
                it.copy(
                    demoMode = false,
                    deviceSummary = summary,
                    modeLabel = "DISCONNECTED",
                )
            }
            if (manual || changed) {
                appendLog("USB scan: ${allDevices.size} host device(s) visible — $summary")
            }
            return
        }
        activeDevice = dev
        updateDeviceState(dev)
        if (!usbManager.hasPermission(dev)) {
            if (manual || permissionRequestedFor != dev.deviceName) {
                permissionRequestedFor = dev.deviceName
                val pi = PendingIntent.getBroadcast(
                    this,
                    0,
                    Intent(ACTION_USB_PERMISSION).setPackage(packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                usbManager.requestPermission(dev, pi)
                uiState.update {
                    it.copy(pipelineMessage = "Approve the Android USB permission popup to auto-inspect & load compatible OSes.")
                }
                appendLog("Requested USB permission for VID=0x${dev.vendorId.toString(16)} PID=0x${dev.productId.toString(16)}")
            }
        } else {
            permissionRequestedFor = null
            if (autoTrigger) onUsbAuthorized(dev)
        }
    }

    private fun onUsbAuthorized(dev: UsbDevice) {
        val mode = AndroidUsbHelper.classify(dev)
        val stage = uiState.value.pipelineStage
        when (mode) {
            is SamsungUsbMode.Adb -> {
                val alreadyLoaded = autoInspectedDeviceName == dev.deviceName && uiState.value.inspectedDevice != null
                if (!uiState.value.busy && !alreadyLoaded) {
                    appendLog("Auto-detected ADB device -> inspecting phone & loading online OSes automatically...")
                    inspectDeviceAndLoadCatalog()
                }
            }
            is SamsungUsbMode.DownloadMode -> {
                if (stage == AutoPipelineStage.AUTO_CHECK_WAITING_DOWNLOAD_MODE) {
                    watchJob?.cancel()
                    uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE, pipelineMessage = "Download Mode detected! Running read-only DVIF + LOKE + PIT check...") }
                    runLokePitDump(rebootAfter = false)
                } else if (stage == AutoPipelineStage.AUTO_FLASH_WAITING_DOWNLOAD_MODE) {
                    watchJob?.cancel()
                    uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE, pipelineMessage = "Download Mode detected! Flashing RECOVERY automatically...") }
                    runControlledRecoveryFlash(dryRun = false, chainSideloadWatch = true)
                } else if (!uiState.value.busy && uiState.value.pitData == null && autoInspectedDeviceName != dev.deviceName) {
                    autoInspectedDeviceName = dev.deviceName
                    appendLog("Auto-detected Download Mode -> running read-only DVIF + LOKE + PIT & loading compatible OSes...")
                    runLokePitDump(rebootAfter = false)
                }
            }
            is SamsungUsbMode.RecoveryAdb -> {
                if (stage == AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD) {
                    watchJob?.cancel()
                    uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE, pipelineMessage = "Custom Recovery (0x18D1) detected! Streaming OS .zip via ADB Sideload...") }
                    runOtgSideload()
                }
            }
            is SamsungUsbMode.CdcAcm -> {
                uiState.update {
                    it.copy(pipelineMessage = "Samsung phone detected (CDC-ACM, USB Debugging OFF). Tap '1-Tap Auto Check' to enter Download Mode via zero-popup Stock AT, or enable USB Debugging for full inspect.")
                }
            }
            is SamsungUsbMode.Unknown -> {
                uiState.update {
                    it.copy(pipelineMessage = "USB device connected (VID 0x${dev.vendorId.toString(16)} PID 0x${dev.productId.toString(16)}, ${dev.interfaceCount} ifaces) — enable USB Debugging or boot Download Mode.")
                }
            }
        }
    }

    private fun updateDeviceState(dev: UsbDevice) {
        val mode = AndroidUsbHelper.classify(dev)
        val label = when (mode) {
            is SamsungUsbMode.Adb -> "ADB"
            is SamsungUsbMode.RecoveryAdb -> "RECOVERY_ADB"
            is SamsungUsbMode.DownloadMode -> "DOWNLOAD_MODE"
            is SamsungUsbMode.CdcAcm -> "CDC_ACM"
            is SamsungUsbMode.Unknown -> "UNKNOWN"
        }
        uiState.update {
            it.copy(
                demoMode = false,
                deviceSummary = "${dev.productName ?: "Android USB"} (VID 0x${dev.vendorId.toString(16)} PID 0x${dev.productId.toString(16)})",
                modeLabel = label,
            )
        }
    }

    private fun startDemo() {
        activeDevice = null
        refreshHostTelemetry()
        uiState.update {
            it.copy(
                demoMode = true,
                deviceSummary = "Demo: Galaxy S10+ (SM-G975F / beyond2lte)",
                modeLabel = "DEMO:ADB",
                inspectedDevice = DemoHardware.demoProfile,
                pitData = null,
                lokeVersion = null,
                pipelineMessage = "Demo ready — tap '1-Tap Auto Check (Read-Only)' to preview the full automated pipeline.",
            )
        }
        appendLog("Demo Mode active: simulated Galaxy S10+ (beyond2lte, Android 12, BL G975FXXSGHWC1).")
        fetchLiveCatalog(DemoHardware.demoProfile)
    }

    /**
     * 1-Tap Safe Read-Only End-to-End Check:
     * Inspect -> Load OS Catalog -> Reboot to Download Mode (ADB with automatic AT+SUDDLMOD fallback!)
     * -> Auto-Watch for 0x685D -> Read-Only DVIF + ODIN/LOKE + Live PIT Dump.
     */
    private fun runOneTapAutoCheck() {
        lifecycleScope.launch {
            refreshHostTelemetry()
            uiState.update {
                it.copy(
                    busy = true,
                    pipelineMessage = "1-Tap Auto Check: Step 1/3 Inspecting target phone...",
                    transferBanner = ActiveTransferBanner("1-Tap Auto Check · Inspecting phone", 15, "—", "starting...", indeterminate = true),
                )
            }
            try {
                if (uiState.value.demoMode) {
                    delay(400)
                    fetchLiveCatalog(DemoHardware.demoProfile)
                    uiState.update {
                        it.copy(
                            modeLabel = "DEMO:DOWNLOAD_MODE",
                            pipelineMessage = "1-Tap Auto Check: Step 2/3 Simulated Download Mode -> Running PIT dump...",
                            transferBanner = ActiveTransferBanner("1-Tap Auto Check · Dumping PIT", 70, "Demo", "1s"),
                        )
                    }
                    delay(400)
                    val client = LokeReadOnlyClient(DemoHardware.createLokeTransport(), sessionSetupDelayMs = 0L)
                    val dvif = client.queryDeviceInfoOptional()
                    client.handshake()
                    val sess = client.beginSession()
                    val pit = client.dumpPit()
                    client.endSession(false)
                    uiState.update {
                        it.copy(
                            lokeVersion = sess.protocolVersion,
                            dvifSummary = dvif?.let { d -> "DVIF: ${d.model} | BL=${d.bootloaderVersion} | CSC=${d.salesCode}" },
                            pitData = pit.parsed,
                            pipelineMessage = "1-Tap Auto Check PASSED (Demo): ${pit.parsed.entries.size} PIT partitions verified!",
                        )
                    }
                    appendLog("1-Tap Demo Auto Check complete: Loke v${sess.protocolVersion}, ${pit.parsed.entries.size} PIT entries.")
                    return@launch
                }

                val dev = activeDevice ?: error("No USB device connected. Plug target phone in and approve USB permission.")
                val mode = AndroidUsbHelper.classify(dev)
                if (mode is SamsungUsbMode.DownloadMode) {
                    uiState.update { it.copy(busy = false, transferBanner = null) }
                    runLokePitDump(rebootAfter = false)
                    return@launch
                }

                // Step 1: Try ADB Inspect (if not already inspected for this device) + Reboot Download; auto-fallback to Stock AT+SUDDLMOD=0,0!
                var rebootSent = false
                if (mode is SamsungUsbMode.Adb) {
                    val alreadyInspected = uiState.value.inspectedDevice != null && autoInspectedDeviceName == dev.deviceName
                    if (!alreadyInspected) {
                        val opened = AndroidUsbHelper.open(usbManager, dev)
                        try {
                            val inspector = AdbDeviceInspector(
                                transport = opened.transport,
                                signToken = { AdbRsaSigner.signToken(applicationContext, it) },
                                getPublicKeyBytes = { AdbRsaSigner.publicKeyBytes(applicationContext) },
                                onStatus = { appendLog("AutoCheck ADB: $it") },
                                timeoutMs = 20000,
                            )
                            val profile = inspector.inspect()
                            autoInspectedDeviceName = dev.deviceName
                            uiState.update { it.copy(inspectedDevice = profile) }
                            appendLog("AutoCheck inspected ${profile.model} (${profile.codename}) A${profile.androidRelease} BL=${profile.bootloaderVersion} Batt=${profile.batteryPercent}%")
                            fetchLiveCatalog(profile)
                        } catch (e: Exception) {
                            appendLog("ADB inspect note (${e.message}) — attempting Download Mode reboot directly...")
                        } finally {
                            opened.transport.close()
                        }
                        delay(350)
                    } else if (uiState.value.catalogEntries.isEmpty()) {
                        uiState.value.inspectedDevice?.let { fetchLiveCatalog(it) }
                    }

                    // Try ADB reboot:download first
                    val opened2 = runCatching { AndroidUsbHelper.open(usbManager, dev) }.getOrNull()
                    if (opened2 != null) {
                        try {
                            val adb = AdbRebootClient(
                                transport = opened2.transport,
                                signToken = { AdbRsaSigner.signToken(applicationContext, it) },
                                getPublicKeyBytes = { AdbRsaSigner.publicKeyBytes(applicationContext) },
                                onStatus = { appendLog("AutoCheck Reboot ADB: $it") },
                                timeoutMs = 15000,
                            )
                            adb.reboot(RebootTarget.DOWNLOAD)
                            rebootSent = true
                            appendLog("ADB reboot:download delivered.")
                        } catch (e: Exception) {
                            appendLog("ADB reboot failed (${e.message}) — trying zero-popup Stock AT+SUDDLMOD=0,0 fallback...")
                        } finally {
                            opened2.transport.close()
                        }
                    }
                }

                // Automatic Stock CDC-ACM Class 0x0A AT+SUDDLMOD=0,0 fallback (zero RSA popup!)
                if (!rebootSent) {
                    val cdc = AndroidUsbHelper.openCdcDataInterface(usbManager, dev)
                        ?: error("Both ADB and CDC-ACM AT interface unavailable. Ensure USB debugging is authorized or phone is on Stock One UI.")
                    try {
                        cdc.transport.bulkOut(SamsungAtProbe.buildRebootDownloadCommand(), 2000)
                        rebootSent = true
                        appendLog("Sent Stock AT+SUDDLMOD=0,0\\r over CDC Data interface — target rebooting into Download Mode!")
                    } finally {
                        cdc.transport.close()
                    }
                }

                if (rebootSent) {
                    uiState.update {
                        it.copy(
                            pipelineStage = AutoPipelineStage.AUTO_CHECK_WAITING_DOWNLOAD_MODE,
                            pipelineMessage = "Reboot sent! Watching up to 35s for Download Mode (0x685D) to run PIT check automatically...",
                            transferBanner = ActiveTransferBanner("Waiting for Download Mode (0x685D)...", 50, "USB OTG", "~10–15s", indeterminate = true),
                        )
                    }
                    watchForUsbMode(targetDownloadMode = true)
                }
            } catch (e: Exception) {
                appendLog("1-Tap Auto Check error: ${e.message}")
                uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE, pipelineMessage = "Auto Check error: ${e.message}", transferBanner = null) }
            } finally {
                uiState.update {
                    it.copy(
                        busy = false,
                        transferBanner = if (it.pipelineStage == AutoPipelineStage.IDLE) null else it.transferBanner,
                    )
                }
            }
        }
    }

    /**
     * 1-Tap Download & Flash Selected OS:
     * 1. Downloads & SHA-256 verifies recovery.img + OS .zip with live MB/s + ETA
     * 2. Verifies all 9 Zero-Brick Safety Gates
     * 3. Automatically reboots target to Download Mode, flashes ONLY RECOVERY (--no-reboot) with ETA,
     *    then watches for Recovery (0x18D1) to auto-stream OS .zip via ADB Sideload with ETA!
     */
    private fun runOneTapDownloadAndFlash() {
        val st = uiState.value
        val os = st.selectedOs
        if (os == null) {
            appendLog("Select an OS from the live catalog first.")
            return
        }
        if (os.tier == OsTier.STOCK_RECOVERY_ANCHOR) {
            appendLog("Stock recovery anchor: use full CSC_* (never HOME_CSC) with verified OTG adapter or PC.")
            return
        }
        lifecycleScope.launch {
            refreshHostTelemetry()
            uiState.update { it.copy(busy = true, pipelineMessage = "1-Tap Flash: downloading & verifying ${os.title}...") }
            OtgSessionService.start(this@MainActivity, "1-Tap Flash: ${os.title}")
            try {
                // Stage 1: Download & SHA-256 verify recovery + OS zip with live speed & ETA
                if (st.recoverySha256 == null) {
                    os.recoveryArtifact?.let { rec ->
                        val eta = TransferEtaTracker(rec.sizeBytes)
                        val verified = ArtifactDownloader.downloadAndVerify(applicationContext, rec) { prog ->
                            val stats = eta.update(prog.bytesDownloaded, prog.totalBytes)
                            uiState.update {
                                it.copy(
                                    transferBanner = ActiveTransferBanner(
                                        title = if (prog.verifyingSha256) "Verifying SHA-256 · ${rec.filename}" else "Downloading ${rec.filename}",
                                        percent = stats.percent,
                                        speedLabel = stats.formatSpeed(),
                                        etaLabel = if (prog.verifyingSha256) "checking..." else stats.formatEta(),
                                        indeterminate = prog.verifyingSha256,
                                    ),
                                )
                            }
                        }
                        uiState.update { it.copy(recoveryFilePath = verified.file.absolutePath, recoverySha256 = verified.sha256Hex) }
                        appendLog("Verified ${rec.filename} (SHA-256 ${verified.sha256Hex.take(12)}...)")
                    }
                }
                if (uiState.value.otaZipSha256 == null) {
                    os.otaZipArtifact?.let { ota ->
                        val eta = TransferEtaTracker(ota.sizeBytes)
                        val verified = ArtifactDownloader.downloadAndVerify(applicationContext, ota) { prog ->
                            val stats = eta.update(prog.bytesDownloaded, prog.totalBytes)
                            uiState.update {
                                it.copy(
                                    transferBanner = ActiveTransferBanner(
                                        title = if (prog.verifyingSha256) "Verifying SHA-256 · ${ota.filename}" else "Downloading ${ota.filename}",
                                        percent = stats.percent,
                                        speedLabel = stats.formatSpeed(),
                                        etaLabel = if (prog.verifyingSha256) "checking..." else stats.formatEta(),
                                        indeterminate = prog.verifyingSha256,
                                    ),
                                )
                            }
                        }
                        uiState.update { it.copy(otaZipFilePath = verified.file.absolutePath, otaZipSha256 = verified.sha256Hex) }
                        appendLog("Verified ${ota.filename} (SHA-256 ${verified.sha256Hex.take(12)}...)")
                    }
                }

                // Stage 2: Re-evaluate 9-Gate Zero-Brick Safety Engine
                val latest = uiState.value
                val safety = PreFlightSafetyEngine.evaluate(
                    PreFlightContext(
                        device = latest.inspectedDevice,
                        selectedOs = os,
                        hostBatteryPercent = latest.hostBatteryPercent,
                        hostFreeStorageGb = latest.hostFreeStorageGb,
                        recoveryVerifiedSha256 = latest.recoverySha256 != null,
                        otaZipVerifiedSha256 = latest.otaZipSha256 != null,
                        visual = latest.visualConfirmations,
                    ),
                )
                if (!safety.canFlashRecovery) {
                    val reason = safety.blockingReasons.firstOrNull() ?: "Complete all 9 safety gates first."
                    uiState.update {
                        it.copy(
                            pipelineMessage = "Downloads verified! Complete remaining safety gate(s) below before flashing: $reason",
                            showUnlockWizard = latest.inspectedDevice?.flashLocked == true,
                        )
                    }
                    appendLog("1-Tap Flash paused at 9-Gate Safety Check: $reason")
                    return@launch
                }

                // Stage 3: Enter Download Mode or flash immediately if already in Download Mode
                val dev = activeDevice ?: error("Target phone disconnected.")
                val mode = AndroidUsbHelper.classify(dev)
                if (mode is SamsungUsbMode.DownloadMode) {
                    uiState.update { it.copy(busy = false, transferBanner = null) }
                    runControlledRecoveryFlash(dryRun = false, chainSideloadWatch = true)
                    return@launch
                }

                // Reboot target to Download Mode (ADB primary, AT fallback) & auto-continue on attach!
                var sent = false
                if (mode is SamsungUsbMode.Adb) {
                    val opened = AndroidUsbHelper.open(usbManager, dev)
                    try {
                        val adb = AdbRebootClient(
                            transport = opened.transport,
                            signToken = { AdbRsaSigner.signToken(applicationContext, it) },
                            getPublicKeyBytes = { AdbRsaSigner.publicKeyBytes(applicationContext) },
                            onStatus = { appendLog("1-Tap Reboot: $it") },
                        )
                        adb.reboot(RebootTarget.DOWNLOAD)
                        sent = true
                    } catch (e: Exception) {
                        appendLog("ADB reboot failed (${e.message}), trying AT+SUDDLMOD=0,0...")
                    } finally {
                        opened.transport.close()
                    }
                }
                if (!sent) {
                    val cdc = AndroidUsbHelper.openCdcDataInterface(usbManager, dev)
                        ?: error("Could not trigger Download Mode over ADB or CDC-ACM.")
                    try {
                        cdc.transport.bulkOut(SamsungAtProbe.buildRebootDownloadCommand(), 2000)
                        sent = true
                    } finally {
                        cdc.transport.close()
                    }
                }
                if (sent) {
                    uiState.update {
                        it.copy(
                            pipelineStage = AutoPipelineStage.AUTO_FLASH_WAITING_DOWNLOAD_MODE,
                            pipelineMessage = "Rebooting into Download Mode... Will auto-flash RECOVERY once detected!",
                            transferBanner = ActiveTransferBanner("Waiting for Download Mode (0x685D)...", 50, "USB OTG", "~10–15s", indeterminate = true),
                        )
                    }
                    watchForUsbMode(targetDownloadMode = true)
                }
            } catch (e: Exception) {
                appendLog("1-Tap Flash error: ${e.message}")
                uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE, pipelineMessage = "1-Tap Flash error: ${e.message}", transferBanner = null) }
            } finally {
                val waiting = uiState.value.pipelineStage != AutoPipelineStage.IDLE
                uiState.update {
                    it.copy(
                        busy = false,
                        transferBanner = if (waiting) it.transferBanner else null,
                    )
                }
                if (!waiting) OtgSessionService.stop(this@MainActivity)
            }
        }
    }

    private fun inspectDeviceAndLoadCatalog() {
        lifecycleScope.launch {
            refreshHostTelemetry()
            uiState.update { it.copy(busy = true) }
            try {
                if (uiState.value.demoMode) {
                    val prof = DemoHardware.demoProfile
                    uiState.update { it.copy(inspectedDevice = prof) }
                    fetchLiveCatalog(prof)
                    return@launch
                }
                val dev = activeDevice ?: error("No USB device connected")
                OtgSessionService.start(this@MainActivity, "Inspecting connected phone via ADB")
                val opened = AndroidUsbHelper.open(usbManager, dev)
                try {
                    require(opened.mode is SamsungUsbMode.Adb) { "ADB inspection requires target in Normal Android ADB mode (current: ${opened.mode})" }
                    val inspector = AdbDeviceInspector(
                        transport = opened.transport,
                        signToken = { AdbRsaSigner.signToken(applicationContext, it) },
                        getPublicKeyBytes = { AdbRsaSigner.publicKeyBytes(applicationContext) },
                        onStatus = { appendLog("ADB Inspector: $it") },
                        timeoutMs = 45000,
                    )
                    val profile = inspector.inspect()
                    autoInspectedDeviceName = dev.deviceName
                    uiState.update { it.copy(inspectedDevice = profile, pipelineMessage = "Detected ${profile.model} (${profile.codename}) — live OS catalog ready!") }
                    appendLog("Inspected ${profile.model} (${profile.codename}) | A${profile.androidRelease} | BL ${profile.bootloaderVersion} | Batt ${profile.batteryPercent}% | Locked=${profile.flashLocked} | Accounts=${profile.detectedAccountsCount}")
                    fetchLiveCatalog(profile)
                } finally {
                    opened.transport.close()
                    OtgSessionService.stop(this@MainActivity)
                }
            } catch (e: Exception) {
                autoInspectedDeviceName = null
                appendLog("Inspect error: ${e.message}")
                uiState.update { it.copy(pipelineMessage = "Inspect paused (${e.message}) — unlock target phone & approve USB debugging, or tap '1-Tap Auto Check' to use Stock AT fallback.") }
            } finally {
                uiState.update { it.copy(busy = false) }
            }
        }
    }

    private fun fetchLiveCatalog(profile: InspectedDeviceProfile) {
        lifecycleScope.launch {
            uiState.update { it.copy(catalogLoading = true) }
            appendLog("Querying live OS catalogs for '${profile.codename}' (${profile.model} / ${profile.salesCode.ifBlank { "XSA" }})...")
            try {
                val res = catalogClient.fetchCatalogForDevice(
                    codename = profile.codename,
                    model = profile.model,
                    salesCode = profile.salesCode.ifBlank { "XSA" },
                )
                val entries = res.entries.ifEmpty {
                    if (uiState.value.demoMode) DemoHardware.fallbackDemoCatalog else emptyList()
                }
                uiState.update {
                    it.copy(
                        catalogLoading = false,
                        catalogEntries = entries,
                        selectedOsId = entries.firstOrNull()?.id,
                    )
                }
                appendLog("Catalog loaded: ${entries.size} compatible OS option(s) found.")
                entries.firstOrNull()?.let { checkCachedArtifacts(it) }
                res.sourceErrors.forEach { appendLog("Catalog source note: $it") }
            } catch (e: Exception) {
                uiState.update { it.copy(catalogLoading = false) }
                appendLog("Catalog fetch error: ${e.message}")
            }
        }
    }

    private fun selectOs(entry: OsCatalogEntry) {
        uiState.update {
            it.copy(
                selectedOsId = entry.id,
                recoveryFilePath = null,
                recoverySha256 = null,
                otaZipFilePath = null,
                otaZipSha256 = null,
            )
        }
        appendLog("Selected OS: ${entry.title} (${entry.tier})")
        checkCachedArtifacts(entry)
    }

    private fun checkCachedArtifacts(entry: OsCatalogEntry) {
        lifecycleScope.launch {
            var recPath: String? = null
            var recSha: String? = null
            var otaPath: String? = null
            var otaSha: String? = null

            entry.recoveryArtifact?.let { art ->
                val f = ArtifactDownloader.cachedFileFor(applicationContext, art)
                ArtifactDownloader.verifyFileSha256(f, art.sha256Hex)?.let {
                    recPath = it.file.absolutePath
                    recSha = it.sha256Hex
                }
            }
            entry.otaZipArtifact?.takeIf { entry.tier != OsTier.STOCK_RECOVERY_ANCHOR }?.let { art ->
                val f = ArtifactDownloader.cachedFileFor(applicationContext, art)
                ArtifactDownloader.verifyFileSha256(f, art.sha256Hex)?.let {
                    otaPath = it.file.absolutePath
                    otaSha = it.sha256Hex
                }
            }
            uiState.update {
                if (it.selectedOsId == entry.id) {
                    it.copy(
                        recoveryFilePath = recPath,
                        recoverySha256 = recSha,
                        otaZipFilePath = otaPath,
                        otaZipSha256 = otaSha,
                    )
                } else it
            }
        }
    }

    private fun downloadSelectedOsArtifacts() {
        val os = uiState.value.selectedOs ?: return
        if (os.tier == OsTier.STOCK_RECOVERY_ANCHOR) {
            appendLog("Stock recovery anchor info: use full CSC_* (never HOME_CSC) via samloader-rs / Odin with verified OTG adapter or PC.")
            return
        }
        lifecycleScope.launch {
            refreshHostTelemetry()
            uiState.update { it.copy(busy = true) }
            OtgSessionService.start(this@MainActivity, "Downloading & verifying ${os.title}")
            try {
                os.recoveryArtifact?.let { rec ->
                    val eta = TransferEtaTracker(rec.sizeBytes)
                    val verified = ArtifactDownloader.downloadAndVerify(applicationContext, rec) { prog ->
                        val stats = eta.update(prog.bytesDownloaded, prog.totalBytes)
                        uiState.update {
                            it.copy(
                                transferBanner = ActiveTransferBanner(
                                    title = if (prog.verifyingSha256) "Verifying SHA-256 · ${rec.filename}" else "Downloading ${rec.filename}",
                                    percent = stats.percent,
                                    speedLabel = stats.formatSpeed(),
                                    etaLabel = if (prog.verifyingSha256) "checking..." else stats.formatEta(),
                                    indeterminate = prog.verifyingSha256,
                                ),
                            )
                        }
                    }
                    uiState.update { it.copy(recoveryFilePath = verified.file.absolutePath, recoverySha256 = verified.sha256Hex) }
                    appendLog("Verified SHA-256 for ${rec.filename}: ${verified.sha256Hex.take(16)}...")
                }
                os.otaZipArtifact?.let { ota ->
                    val eta = TransferEtaTracker(ota.sizeBytes)
                    val verified = ArtifactDownloader.downloadAndVerify(applicationContext, ota) { prog ->
                        val stats = eta.update(prog.bytesDownloaded, prog.totalBytes)
                        uiState.update {
                            it.copy(
                                transferBanner = ActiveTransferBanner(
                                    title = if (prog.verifyingSha256) "Verifying SHA-256 · ${ota.filename}" else "Downloading ${ota.filename}",
                                    percent = stats.percent,
                                    speedLabel = stats.formatSpeed(),
                                    etaLabel = if (prog.verifyingSha256) "checking..." else stats.formatEta(),
                                    indeterminate = prog.verifyingSha256,
                                ),
                            )
                        }
                    }
                    uiState.update { it.copy(otaZipFilePath = verified.file.absolutePath, otaZipSha256 = verified.sha256Hex) }
                    appendLog("Verified SHA-256 for ${ota.filename}: ${verified.sha256Hex.take(16)}...")
                }
                refreshHostTelemetry()
            } catch (e: Exception) {
                appendLog("Download/verify error: ${e.message}")
            } finally {
                uiState.update { it.copy(busy = false, transferBanner = null) }
                OtgSessionService.stop(this@MainActivity)
            }
        }
    }

    private fun runModeReboot(target: RebootTarget, useAtFallback: Boolean) {
        lifecycleScope.launch {
            uiState.update { it.copy(busy = true) }
            try {
                if (uiState.value.demoMode) {
                    appendLog("Demo: sending ${target.streamName.trimEnd('\u0000')} -> REBOOT_SENT")
                    if (target == RebootTarget.DOWNLOAD) uiState.update { it.copy(modeLabel = "DEMO:DOWNLOAD_MODE") }
                    return@launch
                }
                val dev = activeDevice ?: error("No USB device connected")
                OtgSessionService.start(this@MainActivity, "Rebooting target: ${target.name}")
                try {
                    if (useAtFallback) {
                        val cdc = AndroidUsbHelper.openCdcDataInterface(usbManager, dev)
                            ?: error("CDC-ACM Data interface (0x0A) not found on this device")
                        try {
                            cdc.transport.bulkOut(SamsungAtProbe.buildRebootDownloadCommand(), 2000)
                            appendLog("Sent Stock AT+SUDDLMOD=0,0\\r over CDC Data interface.")
                            watchForUsbMode(targetDownloadMode = true)
                        } finally {
                            cdc.transport.close()
                        }
                    } else {
                        val opened = AndroidUsbHelper.open(usbManager, dev)
                        try {
                            when (opened.mode) {
                                is SamsungUsbMode.Adb -> {
                                    val adb = AdbRebootClient(
                                        transport = opened.transport,
                                        signToken = { AdbRsaSigner.signToken(applicationContext, it) },
                                        getPublicKeyBytes = { AdbRsaSigner.publicKeyBytes(applicationContext) },
                                        onStatus = { appendLog("ADB status: $it") },
                                        timeoutMs = 45000,
                                    )
                                    val res = adb.reboot(target)
                                    appendLog("ADB banner: ${res.deviceBanner}; reboot '${target.name}' delivered.")
                                    if (target == RebootTarget.DOWNLOAD) watchForUsbMode(targetDownloadMode = true)
                                }
                                is SamsungUsbMode.CdcAcm -> {
                                    opened.transport.bulkOut(SamsungAtProbe.buildRebootDownloadCommand(), 2000)
                                    appendLog("Sent Stock AT+SUDDLMOD=0,0\\r.")
                                    watchForUsbMode(targetDownloadMode = true)
                                }
                                else -> appendLog("Target is already in ${opened.mode}.")
                            }
                        } finally {
                            opened.transport.close()
                        }
                    }
                } finally {
                    OtgSessionService.stop(this@MainActivity)
                }
            } catch (e: Exception) {
                appendLog("Mode reboot error: ${e.message}")
            } finally {
                uiState.update { it.copy(busy = false) }
            }
        }
    }

    private fun watchForUsbMode(targetDownloadMode: Boolean) {
        watchJob?.cancel()
        watchJob = lifecycleScope.launch {
            val label = if (targetDownloadMode) "Download Mode (0x04E8:0x685D)" else "Custom Recovery Sideload (0x18D1:0x4EE7)"
            val maxPolls = if (targetDownloadMode) 24 else 80 // 36s for Download Mode, 120s for guided Recovery handoff
            appendLog("Auto-watching up to ${(maxPolls * 15) / 10}s for $label...")
            repeat(maxPolls) {
                delay(1500)
                val match = usbManager.deviceList.values.firstOrNull { d ->
                    val m = AndroidUsbHelper.classify(d)
                    if (targetDownloadMode) m is SamsungUsbMode.DownloadMode else m is SamsungUsbMode.RecoveryAdb
                }
                if (match != null) {
                    appendLog("Auto-detected $label (VID=0x${match.vendorId.toString(16)} PID=0x${match.productId.toString(16)})!")
                    scanUsbDevices(autoTrigger = true)
                    return@launch
                }
            }
            val stillWaiting = uiState.value.pipelineStage != AutoPipelineStage.IDLE
            if (targetDownloadMode && stillWaiting) {
                uiState.update {
                    it.copy(
                        pipelineStage = AutoPipelineStage.IDLE,
                        transferBanner = null,
                        pipelineMessage = "Download Mode not detected on USB-C after 35s. Confirm S23U 'Charge connected device' is ON — if direct C-to-C still drops in Download Mode, use a USB-C OTG adapter + USB-A-to-C cable.",
                    )
                }
                OtgSessionService.stop(this@MainActivity)
            }
            appendLog("Watch finished without detecting $label.")
        }
    }

    private fun runLokePitDump(rebootAfter: Boolean) {
        lifecycleScope.launch {
            uiState.update {
                it.copy(
                    busy = true,
                    transferBanner = ActiveTransferBanner("Read-Only ODIN/LOKE + PIT Dump", 40, "USB OTG", "~5s", indeterminate = true),
                )
            }
            var openedToClose: dev.muhibkarim.samsungotg.app.usb.AndroidUsbBulkTransport? = null
            try {
                val transport = if (uiState.value.demoMode) {
                    DemoHardware.createLokeTransport()
                } else {
                    val dev = activeDevice ?: error("No Download Mode device connected")
                    OtgSessionService.start(this@MainActivity, "Read-only DVIF + ODIN/LOKE + PIT dump")
                    val opened = AndroidUsbHelper.open(usbManager, dev)
                    openedToClose = opened.transport
                    opened.transport
                }

                val client = LokeReadOnlyClient(transport, sessionSetupDelayMs = if (uiState.value.demoMode) 0L else 3000L)
                val dvif = client.queryDeviceInfoOptional()
                if (dvif != null) {
                    val summary = "DVIF: ${dvif.model ?: "?"} | BL=${dvif.bootloaderVersion ?: "?"} | CSC=${dvif.salesCode ?: "?"} | ${dvif.storageCapacityGb ?: "?"}GB"
                    uiState.update { it.copy(dvifSummary = summary) }
                    appendLog(summary)
                    // Auto-populate live online OS catalog from DVIF if phone connected directly in Download Mode (no ADB)
                    if (uiState.value.catalogEntries.isEmpty() && !dvif.model.isNullOrBlank()) {
                        val inferredCodename = inferCodenameFromModel(dvif.model!!)
                        if (inferredCodename != null) {
                            val partialProfile = InspectedDeviceProfile(
                                codename = inferredCodename,
                                model = dvif.model!!,
                                bootloaderVersion = dvif.bootloaderVersion.orEmpty(),
                                androidRelease = "",
                                salesCode = dvif.salesCode.orEmpty(),
                                flashLocked = null,
                                knoxWarrantyBit = null,
                                batteryPercent = null,
                                detectedAccountsCount = 0,
                                hasDeviceOwner = false,
                                isCustomOs = false,
                                deviceBanner = "dvif::${dvif.model}",
                            )
                            if (uiState.value.inspectedDevice == null) {
                                uiState.update { it.copy(inspectedDevice = partialProfile) }
                            }
                            fetchLiveCatalog(partialProfile)
                        }
                    }
                } else {
                    appendLog("DVIF unsupported on this bootloader — draining FIFO & proceeding to ODIN handshake.")
                }

                appendLog("TX: 'ODIN' -> awaiting 'LOKE'...")
                client.handshake()
                appendLog("RX: 'LOKE' verified.")
                val sess = client.beginSession()
                uiState.update { it.copy(lokeVersion = sess.protocolVersion) }
                appendLog("Session 0x64 opened: Loke v${sess.protocolVersion} (LZ4=${sess.lz4Supported})")

                val dump = client.dumpPit { read, total ->
                    if (read == total) appendLog("PIT download complete: $read/$total bytes")
                }
                val recEntry = dump.parsed.entries.firstOrNull { it.partitionName.equals("RECOVERY", ignoreCase = true) }
                uiState.update {
                    it.copy(
                        pitData = dump.parsed,
                        pipelineMessage = "Download Mode VERIFIED! Loke v${sess.protocolVersion} · ${dump.parsed.entries.size} PIT partitions · RECOVERY=${recEntry?.let { e -> "${e.partitionSizeBytes / (1024 * 1024)} MiB" } ?: "?"}",
                    )
                }
                appendLog("Parsed ${dump.parsed.entries.size} PIT entries. RECOVERY=${recEntry?.let { "${it.partitionSizeBytes / (1024 * 1024)} MiB" } ?: "N/A"}.")

                client.endSession(rebootAfter)
                appendLog("EndSession 0x67 acknowledged (reboot=$rebootAfter).")
            } catch (e: Exception) {
                appendLog("Loke error: ${e.message}")
                uiState.update { it.copy(pipelineMessage = "Loke error: ${e.message}") }
            } finally {
                openedToClose?.close()
                OtgSessionService.stop(this@MainActivity)
                uiState.update { it.copy(busy = false, transferBanner = null) }
            }
        }
    }

    private fun runControlledRecoveryFlash(dryRun: Boolean, chainSideloadWatch: Boolean = false) {
        val st = uiState.value
        val os = st.selectedOs ?: return
        val recPath = st.recoveryFilePath
        val expectedSha = os.recoveryArtifact?.sha256Hex
        if (recPath == null || expectedSha == null) {
            appendLog("Download & SHA-256 verify recovery.img first.")
            return
        }
        val safety = PreFlightSafetyEngine.evaluate(
            PreFlightContext(
                device = st.inspectedDevice,
                selectedOs = os,
                hostBatteryPercent = st.hostBatteryPercent,
                hostFreeStorageGb = st.hostFreeStorageGb,
                recoveryVerifiedSha256 = st.recoverySha256 != null,
                otaZipVerifiedSha256 = st.otaZipSha256 != null,
                visual = st.visualConfirmations,
            ),
        )
        if (!dryRun && !safety.canFlashRecovery) {
            appendLog("BLOCKED by 9-Gate Safety Engine: ${safety.blockingReasons.firstOrNull()}")
            return
        }

        lifecycleScope.launch {
            uiState.update {
                it.copy(
                    busy = true,
                    transferBanner = ActiveTransferBanner(if (dryRun) "Dry-Run RECOVERY Flash" else "Preparing RECOVERY Flash...", 5, "—", "starting...", indeterminate = true),
                )
            }
            var openedToClose: dev.muhibkarim.samsungotg.app.usb.AndroidUsbBulkTransport? = null
            try {
                val imageBytes = withContext(Dispatchers.IO) { File(recPath).readBytes() }
                val transport = if (dryRun || st.demoMode) {
                    DemoHardware.createLokeTransport()
                } else {
                    val dev = activeDevice ?: error("Target phone must be in Download Mode (PID 0x685D)")
                    OtgSessionService.start(this@MainActivity, "Flashing RECOVERY (${imageBytes.size / (1024 * 1024)} MB) --no-reboot")
                    val opened = AndroidUsbHelper.open(usbManager, dev)
                    require(opened.mode is SamsungUsbMode.DownloadMode) { "Device must be in Download Mode" }
                    openedToClose = opened.transport
                    opened.transport
                }

                val writer = LokeControlledWriter(
                    transport = transport,
                    sessionSetupDelayMs = if (dryRun || st.demoMode) 0L else 3000L,
                )
                writer.queryDeviceInfoOptional()
                writer.handshake()
                val sess = writer.beginSession()
                val pit = writer.dumpPit().parsed
                uiState.update { it.copy(lokeVersion = sess.protocolVersion, pitData = pit) }

                val eta = TransferEtaTracker(imageBytes.size.toLong())
                val report = writer.flashAllowedPartition(
                    session = sess,
                    pit = pit,
                    partitionName = "RECOVERY",
                    imageBytes = imageBytes,
                    expectedSha256Hex = expectedSha,
                    allowVbmeta = false,
                    dryRun = dryRun || st.demoMode,
                ) { prog ->
                    val stats = eta.update(prog.bytesSent)
                    uiState.update {
                        it.copy(
                            transferBanner = ActiveTransferBanner(
                                title = "${if (prog.dryRun) "[DRY-RUN] " else ""}Flashing RECOVERY (slice ${prog.sliceIndex}/${prog.totalSlices})",
                                percent = stats.percent,
                                speedLabel = stats.formatSpeed(),
                                etaLabel = stats.formatEta(),
                            ),
                        )
                    }
                }
                writer.endSession(rebootDevice = false)
                appendLog("${if (report.dryRun) "[DRY-RUN] " else ""}RECOVERY flash complete (${report.bytesWritten} B, --no-reboot)!")
                if (!dryRun && chainSideloadWatch) {
                    uiState.update {
                        it.copy(
                            pipelineStage = AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD,
                            pipelineMessage = "RECOVERY flashed! Now hold Vol Down+Power (8–10s) -> Vol Up+Bixby+Power -> Format Data -> Apply from ADB. Streaming will auto-start!",
                            transferBanner = ActiveTransferBanner("Waiting for Custom Recovery (0x18D1)...", 50, "USB OTG", "Follow handoff", indeterminate = true),
                        )
                    }
                    watchForUsbMode(targetDownloadMode = false)
                }
            } catch (e: Exception) {
                appendLog("RECOVERY flash error: ${e.message}")
                uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE, pipelineMessage = "RECOVERY flash error: ${e.message}", transferBanner = null) }
            } finally {
                openedToClose?.close()
                val waiting = uiState.value.pipelineStage != AutoPipelineStage.IDLE
                if (!waiting) OtgSessionService.stop(this@MainActivity)
                uiState.update {
                    it.copy(
                        busy = false,
                        transferBanner = if (waiting) it.transferBanner else null,
                    )
                }
            }
        }
    }

    private fun runOtgSideload() {
        val st = uiState.value
        val zipPath = st.otaZipFilePath
        if (zipPath == null) {
            appendLog("Download & SHA-256 verify the OS .zip first.")
            return
        }
        lifecycleScope.launch {
            uiState.update {
                it.copy(
                    busy = true,
                    sideloadStatusBanner = "Connecting to Custom Recovery (0x18D1)...",
                    transferBanner = ActiveTransferBanner("Connecting ADB Sideload...", 0, "—", "starting...", indeterminate = true),
                )
            }
            var openedToClose: dev.muhibkarim.samsungotg.app.usb.AndroidUsbBulkTransport? = null
            try {
                val dev = activeDevice ?: error("Connect S10+ in Custom Recovery -> 'Apply update -> Apply from ADB' (VID 0x18D1)")
                val opened = AndroidUsbHelper.open(usbManager, dev)
                openedToClose = opened.transport
                require(opened.mode is SamsungUsbMode.RecoveryAdb || opened.mode is SamsungUsbMode.Adb) {
                    "Device must be in Recovery ADB Sideload mode (found ${opened.mode})"
                }
                val file = File(zipPath)
                OtgSessionService.start(this@MainActivity, "ADB Sideload streaming ${file.name}")
                val client = AdbSideloadClient(
                    transport = opened.transport,
                    signToken = { AdbRsaSigner.signToken(applicationContext, it) },
                    getPublicKeyBytes = { AdbRsaSigner.publicKeyBytes(applicationContext) },
                    onStatus = { appendLog("Sideload: $it") },
                )
                val eta = TransferEtaTracker(file.length())
                val raf = withContext(Dispatchers.IO) { RandomAccessFile(file, "r") }
                try {
                    val result = client.sideload(
                        fileSize = file.length(),
                        readSlice = { offset, len ->
                            withContext(Dispatchers.IO) {
                                val buf = ByteArray(len)
                                raf.seek(offset)
                                raf.readFully(buf)
                                buf
                            }
                        },
                        onProgress = { prog ->
                            val stats = eta.update(prog.bytesServed, prog.totalBytes)
                            uiState.update {
                                it.copy(
                                    transferBanner = ActiveTransferBanner(
                                        title = "Sideloading ${file.name}",
                                        percent = stats.percent,
                                        speedLabel = stats.formatSpeed(),
                                        etaLabel = stats.formatEta(),
                                    ),
                                    sideloadStatusBanner = "Streaming ${file.name}: ~${stats.percent}% · ${stats.formatSpeed()} · ETA ${stats.formatEta()}",
                                )
                            }
                        },
                    )
                    uiState.update {
                        it.copy(
                            sideloadStatusBanner = result.message,
                            pipelineMessage = result.message,
                        )
                    }
                    appendLog("Sideload finished (${result.outcome}): ${result.message}")
                } finally {
                    runCatching { raf.close() }
                }
            } catch (e: Exception) {
                appendLog("Sideload error: ${e.message}")
                uiState.update { it.copy(sideloadStatusBanner = "Sideload error: ${e.message}") }
            } finally {
                openedToClose?.close()
                OtgSessionService.stop(this@MainActivity)
                uiState.update { it.copy(busy = false, transferBanner = null) }
            }
        }
    }

    companion object {
        private const val ACTION_USB_PERMISSION = "dev.muhibkarim.samsungotg.app.USB_PERMISSION"

        private fun inferCodenameFromModel(model: String): String? =
            when (SamsungSafetyValidator.normalizeModelCode(model)) {
                "G975F", "G975N" -> "beyond2lte"
                "G973F", "G973N" -> "beyond1lte"
                "G970F", "G970N" -> "beyond0lte"
                "G977B", "G977N" -> "beyondx"
                else -> null
            }
    }
}

@Composable
private fun OtgFlasherWorkstation(
    state: UiState,
    onScanUsb: () -> Unit,
    onStartDemo: () -> Unit,
    onOneTapAutoCheck: () -> Unit,
    onOneTapDownloadAndFlash: () -> Unit,
    onInspectAndLoadCatalog: () -> Unit,
    onSelectOs: (OsCatalogEntry) -> Unit,
    onDownloadSelectedOs: () -> Unit,
    onUpdateVisual: ((VisualConfirmations) -> VisualConfirmations) -> Unit,
    onToggleUnlockWizard: () -> Unit,
    onRebootTarget: (RebootTarget) -> Unit,
    onAtRebootDownload: () -> Unit,
    onReadOnlyPitTest: (Boolean) -> Unit,
    onFlashRecovery: (Boolean) -> Unit,
    onRunSideload: () -> Unit,
    onClearLog: () -> Unit,
) {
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

    val isConnected = state.modeLabel != "DISCONNECTED"
    val canInspect = !state.busy && (state.modeLabel == "ADB" || state.modeLabel == "DEMO:ADB")
    val canDownloadMode = !state.busy && (state.modeLabel == "DOWNLOAD_MODE" || state.modeLabel == "DEMO:DOWNLOAD_MODE")
    val canSideloadMode = !state.busy && (state.modeLabel == "RECOVERY_ADB" || state.modeLabel == "ADB") && state.otaZipSha256 != null

    Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFFF3F5F8)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(14.dp),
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
                        Text("Samsung OTG Flasher", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color(0xFF0F1C2E))
                        Text(
                            "v0.2.4 · ${state.modeLabel} · Host ${state.hostBatteryPercent}% · ${"%.1f".format(state.hostFreeStorageGb)}GB free",
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = Color(0xFF0B5FFF),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(onClick = onScanUsb, enabled = !state.busy) { Text("Scan", fontSize = 12.sp) }
                        OutlinedButton(onClick = onStartDemo, enabled = !state.busy) { Text("Demo", fontSize = 12.sp) }
                    }
                }
            }

            // Live Speed & ETA Transfer Banner (always visible at top!)
            state.transferBanner?.let { tb ->
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFEFF6FF)), border = BorderStroke(1.dp, Color(0xFF0B5FFF))) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(tb.title, fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color(0xFF0F1C2E))
                            if (tb.indeterminate) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            } else {
                                LinearProgressIndicator(progress = { (tb.percent / 100f).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                            }
                            Text(
                                "${tb.percent}% · Speed: ${tb.speedLabel} · ETA: ${tb.etaLabel}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = FontFamily.Monospace,
                                color = Color(0xFF0B5FFF),
                            )
                        }
                    }
                }
            }

            // Top One-Tap Action Card (Zero Scrolling Needed!)
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("1. Connected Phone & One-Tap Controls", fontWeight = FontWeight.Bold)
                        Text(state.deviceSummary, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                        state.inspectedDevice?.let { d ->
                            Text(
                                "${d.model} (${d.codename}) · A${d.androidRelease} · BL ${d.bootloaderVersion} · CSC ${d.salesCode.ifBlank { "?" }} · Batt ${d.batteryPercent ?: "?"}% · Locked=${d.flashLocked}",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = Color(0xFF0E7A48),
                            )
                        }
                        state.pipelineMessage?.let { msg ->
                            Surface(color = Color(0xFFFEF3C7), shape = RoundedCornerShape(6.dp), modifier = Modifier.fillMaxWidth()) {
                                Text(msg, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF92400E), modifier = Modifier.padding(8.dp))
                            }
                        }
                        Button(
                            onClick = onOneTapAutoCheck,
                            enabled = !state.busy && isConnected,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("1-Tap Auto Check (Read-Only · Inspect + Download + PIT)")
                        }
                        Button(
                            onClick = onOneTapDownloadAndFlash,
                            enabled = !state.busy && state.selectedOs != null && state.selectedOs?.tier != OsTier.STOCK_RECOVERY_ANCHOR,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E7A48)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                state.selectedOs?.let { "1-Tap Download & Flash: ${it.provider} ${it.version}" }
                                    ?: "1-Tap Download & Flash Selected OS",
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = onInspectAndLoadCatalog, enabled = canInspect) {
                                Text("Re-Inspect", fontSize = 12.sp)
                            }
                            OutlinedButton(onClick = onAtRebootDownload, enabled = !state.busy && isConnected) {
                                Text("Stock AT -> Download", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }

            // Step 2: Live Online OS Catalog
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("2. Compatible OSes From Internet (Auto-Loaded)", fontWeight = FontWeight.Bold)
                        if (state.catalogLoading) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text("Fetching live builds from LineageOS, /e/OS, crDroid & Samsung FOTA...", fontSize = 12.sp)
                        } else if (state.catalogEntries.isEmpty()) {
                            Text("Plug in your phone (or tap Demo) to automatically load verified OS options.", fontSize = 12.sp, color = Color(0xFF475569))
                        } else {
                            state.catalogEntries.forEach { entry ->
                                val selected = entry.id == state.selectedOsId
                                Surface(
                                    onClick = { onSelectOs(entry) },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (selected) Color(0xFFEFF6FF) else Color(0xFFF8FAFC),
                                    border = BorderStroke(1.dp, if (selected) Color(0xFF0B5FFF) else Color(0xFFCBD5E1)),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text("${entry.title} · ${entry.releaseDate}", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                        Text(entry.summary, fontSize = 11.sp, color = Color(0xFF334155))
                                        val sizeInfo = buildString {
                                            entry.recoveryArtifact?.let { append("Recovery ${it.sizeBytes / (1024 * 1024)}MB · ") }
                                            entry.otaZipArtifact?.let { append("OS ${it.sizeBytes / (1024 * 1024)}MB · ") }
                                            append(entry.tier.name)
                                        }
                                        Text(sizeInfo, fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = Color(0xFF0B5FFF))
                                    }
                                }
                            }
                            val dlReady = state.selectedOs != null && !state.busy && state.selectedOs?.tier != OsTier.STOCK_RECOVERY_ANCHOR
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton(onClick = onDownloadSelectedOs, enabled = dlReady) {
                                    Text(if (state.recoverySha256 != null && state.otaZipSha256 != null) "Re-Verify Cached Files" else "Pre-Download Only")
                                }
                                if (state.recoverySha256 != null && state.otaZipSha256 != null) {
                                    Text("SHA-256 VERIFIED", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color(0xFF0E7A48))
                                }
                            }
                        }
                    }
                }
            }

            // Step 3: Zero-Brick 9-Gate Safety Checklist
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("3. Zero-Brick 9-Gate Safety Checklist", fontWeight = FontWeight.Bold)
                            TextButton(onClick = onToggleUnlockWizard) {
                                Text(if (state.showUnlockWizard) "Hide Unlock Guide" else "Unlock Guide", fontSize = 12.sp)
                            }
                        }
                        if (state.showUnlockWizard) {
                            Surface(color = Color(0xFFFFFBEB), shape = RoundedCornerShape(6.dp), modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    "Samsung Once-Ever Bootloader Unlock:\n" +
                                        "1. Remove all Google & Samsung accounts + Screen Lock (prevents FRP lock).\n" +
                                        "2. Connect Wi-Fi -> Settings -> Developer Options -> enable OEM Unlocking.\n" +
                                        "3. Power OFF S10+ -> hold Vol Down + Bixby while plugging USB.\n" +
                                        "4. Long-press Vol Up ('Device Unlock Mode') -> wipes 512 GB & fuses Knox 0x1.\n" +
                                        "5. Finish Setup + connect Wi-Fi (clears KG Prenormal) -> re-enable Dev Options & USB Debugging.",
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(10.dp),
                                )
                            }
                        }
                        safety.gates.forEach { g ->
                            val badgeColor = when (g.status) {
                                GateStatus.PASS -> Color(0xFF0E7A48)
                                GateStatus.WARN -> Color(0xFFB45309)
                                GateStatus.REQUIRES_VISUAL -> Color(0xFF7C3AED)
                                GateStatus.BLOCK -> Color(0xFFBE123C)
                            }
                            Text("[${g.status}] ${g.title}", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = badgeColor)
                            Text(g.detail, fontSize = 11.sp, color = Color(0xFF334155))
                        }
                        HorizontalDivider(Modifier.padding(vertical = 4.dp))
                        Text("Mandatory Visual & Consent Confirmations:", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                        CheckRow("Download Mode shows: KG STATUS: CHECKING (not Prenormal)", state.visualConfirmations.confirmedKgChecking) { v ->
                            onUpdateVisual { it.copy(confirmedKgChecking = v) }
                        }
                        CheckRow("Download Mode shows: OEM LOCK: OFF (U)", state.visualConfirmations.confirmedOemLockOff) { v ->
                            onUpdateVisual { it.copy(confirmedOemLockOff = v) }
                        }
                        CheckRow("Download Mode shows: FRP LOCK: OFF", state.visualConfirmations.confirmedFrpLockOff) { v ->
                            onUpdateVisual { it.copy(confirmedFrpLockOff = v) }
                        }
                        CheckRow("I accept full data wipe & irreversible Knox 0x1 fuse", state.visualConfirmations.confirmedKnoxAndWipeConsent) { v ->
                            onUpdateVisual { it.copy(confirmedKnoxAndWipeConsent = v) }
                        }
                    }
                }
            }

            // Step 4: Manual Step Controls & Recovery Sideload
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("4. Manual Stage Controls (Download Mode & Sideload)", fontWeight = FontWeight.Bold)
                        state.dvifSummary?.let { Text(it, fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
                        Text(
                            "Loke: ${state.lokeVersion?.let { "v$it" } ?: "—"} · Live PIT: ${state.pitData?.entries?.size ?: 0} partitions",
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { onRebootTarget(RebootTarget.DOWNLOAD) }, enabled = canInspect) {
                                Text("ADB -> Download", fontSize = 11.sp)
                            }
                            OutlinedButton(onClick = { onReadOnlyPitTest(false) }, enabled = canDownloadMode) {
                                Text("PIT Test", fontSize = 11.sp)
                            }
                            OutlinedButton(onClick = { onFlashRecovery(true) }, enabled = !state.busy && state.recoverySha256 != null) {
                                Text("Dry-Run", fontSize = 11.sp)
                            }
                        }
                        Button(
                            onClick = { onFlashRecovery(false) },
                            enabled = canDownloadMode && safety.canFlashRecovery,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E7A48)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Flash RECOVERY Only (67.6 MB, --no-reboot)")
                        }
                        Surface(color = Color(0xFFF1F5F9), shape = RoundedCornerShape(6.dp), modifier = Modifier.fillMaxWidth()) {
                            Text(
                                "Recovery Handoff (keep active USB connected!):\n" +
                                    "1. Hold Vol Down + Power (8–10s) until black.\n" +
                                    "2. Immediately hold Vol Up + Bixby + Power into Lineage/e Recovery.\n" +
                                    "3. Tap 'Factory Reset -> Format data / factory reset'.\n" +
                                    "4. Tap 'Apply update -> Apply from ADB' (auto-detected as 0x18D1).",
                                fontSize = 11.sp,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                        Button(
                            onClick = onRunSideload,
                            enabled = canSideloadMode && safety.canStartSideload,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Stream OS .zip via USB OTG ADB Sideload")
                        }
                        state.sideloadStatusBanner?.let { banner ->
                            Surface(color = Color(0xFFFEF3C7), shape = RoundedCornerShape(6.dp), modifier = Modifier.fillMaxWidth()) {
                                Text(banner, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF92400E), modifier = Modifier.padding(10.dp))
                            }
                        }
                    }
                }
            }

            // Protocol & Safety Trace
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF0D1520)), shape = RoundedCornerShape(8.dp)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Protocol & Safety Trace (also saved to otg_trace.log)", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            TextButton(onClick = onClearLog) { Text("Clear", color = Color(0xFF93C5FD)) }
                        }
                        state.logs.takeLast(18).forEach { line ->
                            Text(line, color = Color(0xFFD5E2F2), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CheckRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Text(label, fontSize = 11.sp, modifier = Modifier.padding(start = 4.dp))
    }
}
