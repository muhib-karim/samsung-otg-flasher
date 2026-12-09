package dev.muhibkarim.samsungotg.app.ui

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import dev.muhibkarim.samsungotg.app.BuildConfig
import dev.muhibkarim.samsungotg.app.download.ArtifactDownloader
import dev.muhibkarim.samsungotg.app.service.OtgSessionService
import dev.muhibkarim.samsungotg.app.update.InAppUpdater
import dev.muhibkarim.samsungotg.app.usb.AdbRsaSigner
import dev.muhibkarim.samsungotg.app.usb.AndroidUsbBulkTransport
import dev.muhibkarim.samsungotg.app.usb.AndroidUsbHelper
import dev.muhibkarim.samsungotg.app.usb.ShizukuState
import dev.muhibkarim.samsungotg.app.usb.ShizukuUsbController
import dev.muhibkarim.samsungotg.app.usb.UsbRoleSwitchResult
import dev.muhibkarim.samsungotg.catalog.*
import dev.muhibkarim.samsungotg.loke.*
import dev.muhibkarim.samsungotg.modeswitcher.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class AutoPipelineStage {
    IDLE,
    AUTO_CHECK_WAITING_DOWNLOAD_MODE,
    AUTO_FLASH_WAITING_DOWNLOAD_MODE,
    WAITING_USER_HOLD_RECOVERY_REBOOT,
    AUTO_FLASH_WAITING_FASTBOOT,
    AUTO_UNLOCK_WAITING_FASTBOOT,
    AUTO_FLASH_WAITING_RECOVERY_SIDELOAD,
}

enum class BannerPlacement {
    TOP_UPDATE,
    STEP_1_PHONE,
    STEP_2_DOWNLOAD,
    STEP_3_FLASH_RECOVERY,
    STEP_4_SIDELOAD,
}

data class ActiveTransferBanner(
    val title: String,
    val subtitle: String? = null,
    val percent: Int = 0,
    val speedLabel: String = "—",
    val etaLabel: String = "",
    val indeterminate: Boolean = false,
    val cancellable: Boolean = false,
    val secondaryActionLabel: String? = null,
    val placement: BannerPlacement = BannerPlacement.STEP_1_PHONE,
)

data class UiState(
    val busy: Boolean = false,
    val demoMode: Boolean = false,
    val isSamsungConnected: Boolean = false,
    val deviceSummary: String = "Plug any supported Samsung or Android phone in via USB-C.",
    val modeLabel: String = "DISCONNECTED",
    val hostBatteryPercent: Int = 80,
    val hostFreeStorageGb: Double = 32.0,
    val shizukuState: ShizukuState = ShizukuState.NOT_RUNNING,
    val availableUpdate: AppReleaseInfo? = null,
    val checkingUpdate: Boolean = false,
    val updateStatusMessage: String? = null,
    val inspectedDevice: InspectedDeviceProfile? = null,
    val hardwareSpec: DeviceHardwareSpec? = null,
    val globalDeviceIndex: List<GlobalDeviceIndexEntry> = emptyList(),
    val oemUnlockDataOutput: String? = null,
    val catalogLoading: Boolean = false,
    val catalogEntries: List<OsCatalogEntry> = emptyList(),
    val selectedOsId: String? = null,
    val recoveryFilePath: String? = null,
    val recoverySha256: String? = null,
    val extraFlashPaths: Map<String, String> = emptyMap(),
    val otaZipFilePath: String? = null,
    val otaZipSha256: String? = null,
    val includeGapps: Boolean = false,
    val gappsArtifact: OsArtifact? = null,
    val gappsLoading: Boolean = false,
    val gappsFilePath: String? = null,
    val gappsSha256: String? = null,
    val osSideloadCompletedForGapps: Boolean = false,
    val visualConfirmations: VisualConfirmations = VisualConfirmations(),
    val showUnlockWizard: Boolean = false,
    val showAdvanced: Boolean = false,
    val lokeVersion: Int? = null,
    val dvifSummary: String? = null,
    val pitData: PitData? = null,
    val pipelineStage: AutoPipelineStage = AutoPipelineStage.IDLE,
    val pipelineMessage: String? = null,
    val isWarningMessage: Boolean = false,
    val transferBanner: ActiveTransferBanner? = null,
    val sideloadErrorBanner: String? = null,
    val installCompletedOsTitle: String? = null,
    val downloadFolderLabel: String = "App Storage (default)",
    val hasCustomDownloadFolder: Boolean = false,
    val totalCachedBytes: Long = 0L,
    val cachedBytesByOsId: Map<String, Long> = emptyMap(),
    val logs: List<String> = listOf("Ready (v${BuildConfig.VERSION_NAME}). Connect any supported Samsung or Fastboot Android phone via USB-C."),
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
        manufacturer = "samsung",
        brand = "samsung",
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
            summary = "Clean, fast Android 16 with official SHA-256 verified recovery & OS zip.",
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
    private var attemptedAutoInspectDeviceName: String? = null
    private var permissionRequestedFor: String? = null
    @Volatile
    private var activeTransport: AndroidUsbBulkTransport? = null
    private var activeRunSeq: Long = 0L
    private var activeJob: Job? = null
    private var watchJob: Job? = null
    private var idleScanJob: Job? = null
    private enum class RecoveryRebootAction { REBOOT_WHILE_HOLDING, CLOSE_FOR_MANUAL_RESET, CANCEL }
    @Volatile
    private var pendingRecoveryRebootGate: CompletableDeferred<RecoveryRebootAction>? = null
    private var lastAutoRoleSwitchMs: Long = 0L
    private var lastAutoUpdateCheckMs: Long = 0L
    private var pendingUpdateApkPath: String? = null

    private val pickDownloadFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        if (treeUri != null) {
            ArtifactDownloader.setCustomDownloadTreeUri(applicationContext, treeUri)
            val label = ArtifactDownloader.downloadFolderLabel(applicationContext)
            appendLog("Download folder set to: $label")
            uiState.update { it.copy(pipelineMessage = "Downloads will now be saved to: $label", isWarningMessage = false) }
            refreshStorageOverview()
            uiState.value.selectedOs?.let { checkCachedArtifacts(it) }
        }
    }

    private val shizukuBinderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshShizukuState(autoSwitchIfDisconnected = true)
    }
    private val shizukuBinderDeadListener = Shizuku.OnBinderDeadListener {
        refreshShizukuState(autoSwitchIfDisconnected = false)
    }
    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == ShizukuUsbController.REQUEST_CODE) {
            val granted = grantResult == PackageManager.PERMISSION_GRANTED
            refreshShizukuState(autoSwitchIfDisconnected = false)
            appendLog(if (granted) "Shizuku granted — Auto USB Host mode enabled!" else "Shizuku permission denied.")
            if (granted) tryAutoSwitchUsbHost(manual = true)
        }
    }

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
                        appendLog("USB permission granted: ${dev.productName ?: dev.deviceName} (0x${dev.vendorId.toString(16)}:0x${dev.productId.toString(16)})")
                        onUsbAuthorized(dev)
                    } else {
                        appendLog("USB permission denied.")
                        uiState.update { it.copy(pipelineMessage = "USB permission was denied. Tap Scan and approve the USB popup.", isWarningMessage = true) }
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    permissionRequestedFor = null
                    attemptedAutoInspectDeviceName = null
                    scanUsbDevices(autoTrigger = true, manual = false)
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    activeDevice = null
                    attemptedAutoInspectDeviceName = null
                    permissionRequestedFor = null
                    if (uiState.value.pipelineStage == AutoPipelineStage.IDLE) {
                        activeRunSeq++
                        closeActiveTransport()
                        activeJob?.cancel()
                    }
                    uiState.update {
                        it.copy(
                            busy = if (it.pipelineStage == AutoPipelineStage.IDLE) false else it.busy,
                            transferBanner = if (it.pipelineStage == AutoPipelineStage.IDLE) null else it.transferBanner,
                            isSamsungConnected = false,
                            deviceSummary = "Phone unplugged — plug it back in whenever ready.",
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
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }
        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
        refreshHostTelemetry()
        refreshStorageOverview()

        runCatching {
            Shizuku.addBinderReceivedListenerSticky(shizukuBinderReceivedListener)
            Shizuku.addBinderDeadListener(shizukuBinderDeadListener)
            Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        }
        refreshShizukuState(autoSwitchIfDisconnected = false)

        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(this, usbReceiver, filter, ContextCompat.RECEIVER_EXPORTED)

        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF0B5FFF))) {
                val state by uiState.collectAsState()
                UniversalFlasherScreen(
                    state = state,
                    onScanUsb = {
                        if (uiState.value.shizukuState == ShizukuState.READY && usbManager.deviceList.isEmpty()) {
                            tryAutoSwitchUsbHost(manual = true)
                        } else {
                            scanUsbDevices(autoTrigger = true, manual = true)
                        }
                    },
                    onCancelActive = { cancelActiveOperation() },
                    onBannerSecondaryAction = { runOneTapAutoCheck(skipAdbInspect = true) },
                    onRetryInspect = { inspectDeviceAndLoadCatalog(manual = true) },
                    onDirectDownloadMode = { runOneTapAutoCheck(skipAdbInspect = true) },
                    onEnableAutoUsb = {
                        if (uiState.value.shizukuState == ShizukuState.NEEDS_PERMISSION) {
                            ShizukuUsbController.requestPermission()
                        } else {
                            tryAutoSwitchUsbHost(manual = true)
                        }
                    },
                    onOpenUsbSettings = { ShizukuUsbController.openUsbSettings(this) },
                    onInstallAppUpdate = { uiState.value.availableUpdate?.let { downloadAndInstallAppUpdate(it) } },
                    onPrepareUnlock = { prepareBootloaderUnlock() },
                    onGetMotoUnlockData = { runFastbootGetUnlockData() },
                    onUnlockWithKey = { key, isSony -> runFastbootUnlockWithKey(key, isSony) },
                    onPreDownloadOs = { preDownloadSelectedOsOnHost() },
                    onTriggerRecoveryReboot = { triggerPendingRecoveryReboot(manualReset = false) },
                    onCloseOdinForManualRecovery = { triggerPendingRecoveryReboot(manualReset = true) },
                    onChooseDownloadFolder = { pickDownloadFolderLauncher.launch(null) },
                    onResetDownloadFolder = { resetDownloadFolder() },
                    onDeleteOsDownloads = { deleteOsDownloads(it) },
                    onClearAllDownloads = { clearAllDownloads() },
                    onDismissInstallComplete = { uiState.update { it.copy(installCompletedOsTitle = null) } },
                    onOneTapAutoCheck = { runOneTapAutoCheck(skipAdbInspect = false) },
                    onManualDeviceLookup = { lookupManualDownloadModeDevice(it) },
                    onConfirmAndInstall = { confirmAndInstallSelectedOs() },
                    onSelectOs = { selectOs(it) },
                    onSetIncludeGapps = { setIncludeGapps(it) },
                    onAddGappsOnly = { runAddGappsOnly() },
                    onUpdateVisual = { updater -> uiState.update { it.copy(visualConfirmations = updater(it.visualConfirmations)) } },
                    onToggleUnlockWizard = { uiState.update { it.copy(showUnlockWizard = !it.showUnlockWizard) } },
                    onToggleAdvanced = { uiState.update { it.copy(showAdvanced = !it.showAdvanced) } },
                    onStartDemo = { startDemo() },
                    onReadOnlyPitTest = { runLokePitDump(rebootAfter = false) },
                    onFlashRecoveryDryRun = { runControlledRecoveryFlash(dryRun = true) },
                    onRunSideload = { runOtgSideload(forGapps = false) },
                    onRunGappsSideload = { runOtgSideload(forGapps = true) },
                    onOpenUrl = { openExternalUrl(it) },
                    onClearLog = { uiState.update { it.copy(logs = emptyList()) } },
                )
            }
        }
        checkForAppUpdateSilently(force = true)
        lifecycleScope.launch {
            val idx = catalogClient.fetchGlobalDeviceDirectory()
            if (idx.isNotEmpty()) {
                uiState.update { it.copy(globalDeviceIndex = idx) }
                appendLog("Loaded global device directory: ${idx.size} devices across ${idx.map { it.vendor }.distinct().size} OEMs.")
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        permissionRequestedFor = null
        scanUsbDevices(autoTrigger = true, manual = false)
    }

    override fun onResume() {
        super.onResume()
        refreshShizukuState(autoSwitchIfDisconnected = true)
        checkForAppUpdateSilently(force = false)
        pendingUpdateApkPath?.let { path ->
            val file = File(path)
            if (file.exists() && InAppUpdater.canRequestPackageInstalls(this)) {
                pendingUpdateApkPath = null
                runCatching { InAppUpdater.launchInstaller(this, file) }
            }
        }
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
        closeActiveTransport()
        activeJob?.cancel()
        runCatching {
            Shizuku.removeBinderReceivedListener(shizukuBinderReceivedListener)
            Shizuku.removeBinderDeadListener(shizukuBinderDeadListener)
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        }
        runCatching { unregisterReceiver(usbReceiver) }
        OtgSessionService.stop(this)
        super.onDestroy()
    }

    private fun closeActiveTransport() {
        val t = activeTransport
        activeTransport = null
        runCatching { t?.close() }
    }

    private fun refreshShizukuState(autoSwitchIfDisconnected: Boolean) {
        val state = ShizukuUsbController.getState()
        uiState.update { it.copy(shizukuState = state) }
        if (autoSwitchIfDisconnected && state == ShizukuState.READY && usbManager.deviceList.isEmpty() && !uiState.value.busy) {
            tryAutoSwitchUsbHost(manual = false)
        }
    }

    private fun tryAutoSwitchUsbHost(manual: Boolean) {
        val now = System.currentTimeMillis()
        if (!manual && now - lastAutoRoleSwitchMs < 8_000L) return
        lastAutoRoleSwitchMs = now
        lifecycleScope.launch {
            if (manual) {
                uiState.update {
                    it.copy(pipelineMessage = "Switching USB-C port to Host + Charging via Shizuku...", isWarningMessage = false)
                }
            }
            when (val res = ShizukuUsbController.ensureHostAndSourceRole(usbManager)) {
                is UsbRoleSwitchResult.Switched -> {
                    appendLog("Shizuku switched USB port '${res.portId}' to Host + Power Source!")
                    uiState.update { it.copy(pipelineMessage = "Auto-switched USB to Host + Charging! Detecting phone...", isWarningMessage = false) }
                    delay(1200)
                    scanUsbDevices(autoTrigger = true, manual = manual)
                }
                is UsbRoleSwitchResult.AlreadyHostSource -> {
                    if (manual) {
                        appendLog("USB port '${res.portId}' is already Host + Power Source.")
                        scanUsbDevices(autoTrigger = true, manual = true)
                    }
                }
                is UsbRoleSwitchResult.NoCableConnected -> {
                    if (manual) {
                        appendLog("Shizuku USB check: no USB-C cable connected.")
                        uiState.update { it.copy(pipelineMessage = "Plug your target phone in via USB-C and it will switch automatically.", isWarningMessage = false) }
                    }
                }
                is UsbRoleSwitchResult.Unavailable -> {
                    appendLog("Auto USB switch note: ${res.reason}")
                    if (manual) {
                        uiState.update {
                            it.copy(
                                pipelineMessage = "Couldn't switch USB role automatically (${res.reason}). Tap 'Open Android USB Settings' and turn ON 'Charge connected device'.",
                                isWarningMessage = true,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun checkForAppUpdateSilently(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastAutoUpdateCheckMs < 60_000L) return
        lastAutoUpdateCheckMs = now
        lifecycleScope.launch {
            uiState.update { it.copy(checkingUpdate = true) }
            val latest = runCatching { AppUpdateChecker.fetchLatestRelease() }.getOrNull()
            if (latest != null && AppUpdateChecker.isNewerVersion(BuildConfig.VERSION_NAME, latest.versionName)) {
                appendLog("App update available: ${latest.tagName} (${latest.apkSizeBytes / (1024 * 1024)} MB)")
                uiState.update {
                    it.copy(checkingUpdate = false, availableUpdate = latest, updateStatusMessage = "Update ${latest.tagName} is ready!")
                }
            } else {
                uiState.update {
                    it.copy(checkingUpdate = false, availableUpdate = null, updateStatusMessage = null)
                }
            }
        }
    }

    private fun downloadAndInstallAppUpdate(release: AppReleaseInfo) {
        closeActiveTransport()
        activeJob?.cancel()
        val runId = ++activeRunSeq
        activeJob = lifecycleScope.launch {
            uiState.update {
                it.copy(
                    busy = true,
                    transferBanner = ActiveTransferBanner(
                        title = "Downloading update ${release.tagName}...",
                        subtitle = "Verified HTTPS download from GitHub Releases",
                        indeterminate = true,
                        cancellable = true,
                        placement = BannerPlacement.TOP_UPDATE,
                    ),
                )
            }
            try {
                val eta = TransferEtaTracker(release.apkSizeBytes.coerceAtLeast(1L))
                val apkFile = InAppUpdater.downloadAndVerifyApk(applicationContext, release) { prog ->
                    val stats = eta.update(prog.bytesDownloaded, prog.totalBytes)
                    uiState.update {
                        it.copy(
                            transferBanner = ActiveTransferBanner(
                                title = if (prog.verifying) "Verifying ${release.tagName} SHA-256..." else "Downloading update ${release.tagName}",
                                percent = stats.percent,
                                speedLabel = stats.formatSpeed(),
                                etaLabel = if (prog.verifying) "checking..." else stats.formatEta(),
                                indeterminate = prog.verifying,
                                cancellable = true,
                                placement = BannerPlacement.TOP_UPDATE,
                            ),
                        )
                    }
                }
                appendLog("Verified update APK: ${apkFile.name} (${apkFile.length()} B)")
                if (!InAppUpdater.canRequestPackageInstalls(this@MainActivity)) {
                    pendingUpdateApkPath = apkFile.absolutePath
                    uiState.update { it.copy(updateStatusMessage = "Turn ON 'Allow from this source' once, then tap Back — update installs automatically!") }
                    InAppUpdater.openInstallUnknownAppsSettings(this@MainActivity)
                } else {
                    uiState.update { it.copy(updateStatusMessage = "Tap 'Update' in the Android prompt to finish!") }
                    InAppUpdater.launchInstaller(this@MainActivity, apkFile)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                appendLog("App update error: ${e.message}")
                uiState.update { it.copy(updateStatusMessage = "Update failed: ${e.message}") }
            } finally {
                if (activeRunSeq == runId) uiState.update { it.copy(busy = false, transferBanner = null) }
            }
        }
    }

    private fun triggerPendingRecoveryReboot(manualReset: Boolean) {
        val gate = pendingRecoveryRebootGate
        if (gate != null && !gate.isCompleted) {
            if (manualReset) {
                appendLog("User chose Close Odin (no-reboot) for manual Vol Down + Power -> Recovery.")
                gate.complete(RecoveryRebootAction.CLOSE_FOR_MANUAL_RESET)
            } else {
                appendLog("User tapped Reboot Into Recovery while holding buttons.")
                gate.complete(RecoveryRebootAction.REBOOT_WHILE_HOLDING)
            }
        } else {
            appendLog("No pending Odin recovery reboot gate active.")
        }
    }

    private fun cancelActiveOperation() {
        activeRunSeq++
        pendingRecoveryRebootGate?.complete(RecoveryRebootAction.CANCEL)
        pendingRecoveryRebootGate = null
        closeActiveTransport()
        activeJob?.cancel()
        watchJob?.cancel()
        OtgSessionService.stop(this)
        uiState.update {
            it.copy(
                busy = false,
                pipelineStage = AutoPipelineStage.IDLE,
                transferBanner = null,
                pipelineMessage = "Cancelled. All buttons are ready.",
                isWarningMessage = false,
            )
        }
        appendLog("User cancelled active operation.")
    }

    private fun startIdleUsbPolling() {
        idleScanJob?.cancel()
        idleScanJob = lifecycleScope.launch {
            while (true) {
                delay(1500)
                if (uiState.value.demoMode || uiState.value.busy) continue
                val match = usbManager.deviceList.values.firstOrNull { AndroidUsbHelper.isSupportedDevice(it) }
                if (match != null) {
                    val prev = activeDevice
                    val newlyAttached = prev == null || prev.deviceName != match.deviceName || uiState.value.modeLabel == "DISCONNECTED"
                    val permissionJustGranted = usbManager.hasPermission(match) && permissionRequestedFor == match.deviceName
                    if (newlyAttached || permissionJustGranted) {
                        if (permissionJustGranted) permissionRequestedFor = null
                        scanUsbDevices(autoTrigger = true, manual = false)
                    }
                } else {
                    if (activeDevice != null) {
                        activeDevice = null
                        attemptedAutoInspectDeviceName = null
                        permissionRequestedFor = null
                        scanUsbDevices(autoTrigger = false, manual = false)
                    }
                    if (uiState.value.shizukuState == ShizukuState.READY) {
                        tryAutoSwitchUsbHost(manual = false)
                    }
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

    private fun refreshStorageOverview() {
        lifecycleScope.launch {
            val entries = uiState.value.catalogEntries
            val snapshot = withContext(Dispatchers.IO) {
                val label = ArtifactDownloader.downloadFolderLabel(applicationContext)
                val custom = ArtifactDownloader.getCustomDownloadTreeUri(applicationContext) != null
                val total = ArtifactDownloader.totalCachedBytes(applicationContext)
                val freeGb = runCatching { ArtifactDownloader.freeStorageGb(applicationContext) }.getOrDefault(16.0)
                val byId = entries.associate { e -> e.id to ArtifactDownloader.cachedBytesForEntry(applicationContext, e) }
                    .filterValues { it > 0L }
                Triple(Triple(label, custom, total), freeGb, byId)
            }
            uiState.update {
                it.copy(
                    downloadFolderLabel = snapshot.first.first,
                    hasCustomDownloadFolder = snapshot.first.second,
                    totalCachedBytes = snapshot.first.third,
                    hostFreeStorageGb = snapshot.second,
                    cachedBytesByOsId = snapshot.third,
                )
            }
        }
    }

    private fun resetDownloadFolder() {
        ArtifactDownloader.setCustomDownloadTreeUri(applicationContext, null)
        appendLog("Reset download folder to App Storage (default).")
        uiState.update { it.copy(pipelineMessage = "Download folder reset to App Storage (default).", isWarningMessage = false) }
        refreshStorageOverview()
        uiState.value.selectedOs?.let { checkCachedArtifacts(it) }
    }

    private fun deleteOsDownloads(entry: OsCatalogEntry) {
        lifecycleScope.launch {
            val freed = withContext(Dispatchers.IO) { ArtifactDownloader.deleteEntryFiles(applicationContext, entry) }
            val mb = freed / (1024.0 * 1024.0)
            appendLog("Deleted cached files for ${entry.title} (${"%.1f".format(mb)} MB freed).")
            uiState.update {
                val clearedSelected = it.selectedOsId == entry.id
                it.copy(
                    recoveryFilePath = if (clearedSelected) null else it.recoveryFilePath,
                    recoverySha256 = if (clearedSelected) null else it.recoverySha256,
                    otaZipFilePath = if (clearedSelected) null else it.otaZipFilePath,
                    otaZipSha256 = if (clearedSelected) null else it.otaZipSha256,
                    pipelineMessage = "Deleted ${entry.provider} ${entry.version} downloads (freed ${"%.1f".format(mb)} MB).",
                    isWarningMessage = false,
                )
            }
            refreshStorageOverview()
        }
    }

    private fun clearAllDownloads() {
        lifecycleScope.launch {
            val freed = withContext(Dispatchers.IO) { ArtifactDownloader.clearAllDownloads(applicationContext) }
            val mb = freed / (1024.0 * 1024.0)
            appendLog("Cleared all cached OS downloads (${"%.1f".format(mb)} MB freed).")
            uiState.update {
                it.copy(
                    recoveryFilePath = null,
                    recoverySha256 = null,
                    otaZipFilePath = null,
                    otaZipSha256 = null,
                    gappsFilePath = null,
                    gappsSha256 = null,
                    pipelineMessage = "Cleared all OS downloads (freed ${"%.1f".format(mb)} MB).",
                    isWarningMessage = false,
                )
            }
            refreshStorageOverview()
        }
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
            attemptedAutoInspectDeviceName = null
        }
        val allDevices = usbManager.deviceList.values.toList()
        val dev = allDevices.firstOrNull { AndroidUsbHelper.isSupportedDevice(it) }
        if (dev == null) {
            activeDevice = null
            val summary = if (allDevices.isEmpty()) {
                when (uiState.value.shizukuState) {
                    ShizukuState.READY ->
                        "Plug any supported Samsung or Android phone in via USB-C — Auto USB Host mode is active."
                    ShizukuState.NEEDS_PERMISSION ->
                        "Tap 'Enable Auto USB Host Mode (Shizuku)' once so this app switches USB mode automatically."
                    ShizukuState.NOT_RUNNING ->
                        "Plug your target phone in via USB-C. If not detected, tap 'Open Android USB Settings' below and turn ON 'Charge connected device'."
                }
            } else {
                val listed = allDevices.joinToString { "${it.productName ?: "USB"}(0x${it.vendorId.toString(16)}:0x${it.productId.toString(16)})" }
                "USB device seen, no Android ADB/Fastboot/Odin interface: $listed"
            }
            val changed = uiState.value.deviceSummary != summary || uiState.value.modeLabel != "DISCONNECTED"
            uiState.update {
                it.copy(demoMode = false, isSamsungConnected = false, deviceSummary = summary, modeLabel = "DISCONNECTED")
            }
            if (manual || changed) appendLog("USB scan: ${allDevices.size} device(s) — $summary")
            return
        }
        activeDevice = dev
        updateDeviceState(dev)
        if (!usbManager.hasPermission(dev)) {
            if (manual || permissionRequestedFor != dev.deviceName) {
                permissionRequestedFor = dev.deviceName
                if (uiState.value.shizukuState == ShizukuState.READY) {
                    lifecycleScope.launch {
                        val granted = ShizukuUsbController.tryGrantDevicePermission(dev)
                        if (granted && usbManager.hasPermission(dev)) {
                            permissionRequestedFor = null
                            appendLog("Shizuku auto-granted USB permission for 0x${dev.vendorId.toString(16)}:0x${dev.productId.toString(16)}")
                            if (autoTrigger) onUsbAuthorized(dev)
                            return@launch
                        }
                        requestStandardUsbPermission(dev)
                    }
                } else {
                    requestStandardUsbPermission(dev)
                }
            }
        } else {
            permissionRequestedFor = null
            if (autoTrigger) onUsbAuthorized(dev)
        }
    }

    private fun requestStandardUsbPermission(dev: UsbDevice) {
        val pi = PendingIntent.getBroadcast(
            this,
            0,
            Intent(ACTION_USB_PERMISSION).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        usbManager.requestPermission(dev, pi)
        uiState.update { it.copy(pipelineMessage = "Tap 'OK' on the Android USB permission popup to continue.", isWarningMessage = false) }
        appendLog("Requested USB permission for 0x${dev.vendorId.toString(16)}:0x${dev.productId.toString(16)}")
    }

    private fun onUsbAuthorized(dev: UsbDevice) {
        if (uiState.value.pipelineMessage?.contains("USB permission popup", ignoreCase = true) == true) {
            uiState.update { it.copy(pipelineMessage = null, isWarningMessage = false) }
        }
        val mode = AndroidUsbHelper.classify(dev)
        val stage = uiState.value.pipelineStage
        when (mode) {
            is SamsungUsbMode.Adb -> {
                if (stage == AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD) {
                    watchJob?.cancel()
                    val holdBtns = uiState.value.inspectedDevice?.let { d ->
                        DeviceRegistry.resolve(d.codename, d.model, d.manufacturer, d.brand, d.marketName).recoveryHoldOnlyButtons()
                    }?.takeIf { it.isNotBlank() } ?: "Volume Up + Bixby + Power"
                    appendLog("Target phone booted back into normal Android instead of Custom Recovery — alerting user.")
                    uiState.update {
                        it.copy(
                            pipelineStage = AutoPipelineStage.IDLE,
                            transferBanner = null,
                            pipelineMessage = "Your phone booted back into normal Android instead of Custom Recovery, so Stock Android reset Recovery. No harm done — tap Flash again, and hold $holdBtns BEFORE tapping Reboot (keep holding ~12s past the bootloader warning screen, or use the manual Vol Down + Power button).",
                            isWarningMessage = true,
                        )
                    }
                    OtgSessionService.stop(this@MainActivity)
                } else if (!uiState.value.busy && attemptedAutoInspectDeviceName != dev.deviceName) {
                    attemptedAutoInspectDeviceName = dev.deviceName
                    inspectDeviceAndLoadCatalog(manual = false)
                }
            }
            is SamsungUsbMode.Fastboot -> {
                when (stage) {
                    AutoPipelineStage.AUTO_UNLOCK_WAITING_FASTBOOT -> {
                        watchJob?.cancel()
                        uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE) }
                        runFastbootUnlock()
                    }
                    AutoPipelineStage.AUTO_FLASH_WAITING_FASTBOOT -> {
                        watchJob?.cancel()
                        uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE) }
                        runFastbootRecoveryFlash(chainSideloadWatch = true)
                    }
                    else -> {
                        if (!uiState.value.busy && attemptedAutoInspectDeviceName != dev.deviceName) {
                            attemptedAutoInspectDeviceName = dev.deviceName
                            inspectFastbootDeviceAndLoadCatalog()
                        }
                    }
                }
            }
            is SamsungUsbMode.DownloadMode -> {
                if (stage == AutoPipelineStage.AUTO_CHECK_WAITING_DOWNLOAD_MODE) {
                    watchJob?.cancel()
                    uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE, pipelineMessage = "Download Mode connected! Verifying phone & partitions...", isWarningMessage = false) }
                    runLokePitDump(rebootAfter = false)
                } else if (stage == AutoPipelineStage.AUTO_FLASH_WAITING_DOWNLOAD_MODE) {
                    watchJob?.cancel()
                    uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE, pipelineMessage = "Download Mode connected! Installing Recovery...", isWarningMessage = false) }
                    runControlledRecoveryFlash(dryRun = false, chainSideloadWatch = true)
                } else if (!uiState.value.busy && uiState.value.inspectedDevice == null && attemptedAutoInspectDeviceName != dev.deviceName) {
                    attemptedAutoInspectDeviceName = dev.deviceName
                    probeDownloadModeDvifOnly()
                }
            }
            is SamsungUsbMode.RecoveryAdb -> {
                if (uiState.value.otaZipFilePath == null) {
                    ArtifactDownloader.findNewestCachedZip(applicationContext)?.let { cachedZip ->
                        uiState.update { it.copy(otaZipFilePath = cachedZip.locationId, otaZipSha256 = "cached") }
                        appendLog("Found cached OS package ready to install: ${cachedZip.displayName}")
                    }
                }
                // Never auto-start sideload on Recovery's main menu before the user taps Format data -> Apply from ADB!
                // Doing so triggers a premature 45s auth timeout while the user is still navigating menus on the target phone.
                if (stage == AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD) {
                    watchJob?.cancel()
                    OtgSessionService.stop(this@MainActivity)
                    uiState.update {
                        it.copy(
                            pipelineStage = AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD,
                            transferBanner = null,
                            sideloadErrorBanner = null,
                            pipelineMessage = null,
                            isWarningMessage = false,
                        )
                    }
                    appendLog("Custom Recovery connected! Waiting for user to tap Format data -> Apply from ADB in Step 4.")
                } else {
                    uiState.update { it.copy(sideloadErrorBanner = null) }
                }
            }
            is SamsungUsbMode.CdcAcm -> {
                uiState.update {
                    it.copy(
                        pipelineMessage = "Samsung phone connected (USB Debugging OFF). Tap 'Boot Download Mode' below — no debugging popup needed!",
                        isWarningMessage = false,
                    )
                }
            }
            is SamsungUsbMode.Unknown -> {
                uiState.update {
                    it.copy(
                        pipelineMessage = "USB device connected (0x${dev.vendorId.toString(16)}:0x${dev.productId.toString(16)}). Turn on USB Debugging or boot into Download/Fastboot Mode.",
                        isWarningMessage = true,
                    )
                }
            }
        }
    }

    private fun updateDeviceState(dev: UsbDevice) {
        val mode = AndroidUsbHelper.classify(dev)
        val isSamsung = dev.vendorId == SAMSUNG_VID
        val label = when (mode) {
            is SamsungUsbMode.Adb -> "ADB"
            is SamsungUsbMode.RecoveryAdb -> "RECOVERY_ADB"
            is SamsungUsbMode.Fastboot -> "FASTBOOT"
            is SamsungUsbMode.DownloadMode -> "DOWNLOAD_MODE"
            is SamsungUsbMode.CdcAcm -> "CDC_ACM"
            is SamsungUsbMode.Unknown -> "UNKNOWN"
        }
        val friendly = when (mode) {
            is SamsungUsbMode.Adb -> if (isSamsung) "Samsung Phone Connected (Normal Mode)" else "Android Phone Connected (Normal Mode)"
            is SamsungUsbMode.Fastboot -> "Android Phone Connected (Fastboot Mode)"
            is SamsungUsbMode.DownloadMode -> "Samsung Phone Connected (Download Mode)"
            is SamsungUsbMode.RecoveryAdb -> "Custom Recovery Connected (Ready to Install OS)"
            is SamsungUsbMode.CdcAcm -> "Samsung Phone Connected (USB Debugging Off)"
            is SamsungUsbMode.Unknown -> "USB Device Connected"
        }
        uiState.update {
            it.copy(
                demoMode = false,
                isSamsungConnected = isSamsung,
                deviceSummary = "$friendly · 0x${dev.vendorId.toString(16)}:0x${dev.productId.toString(16)}",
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
                isSamsungConnected = true,
                deviceSummary = "Demo Phone · Samsung Galaxy S10+ (SM-G975F)",
                modeLabel = "DEMO:ADB",
                inspectedDevice = DemoHardware.demoProfile,
                pitData = null,
                lokeVersion = null,
                pipelineMessage = "Demo Mode active — preview the full 3-step universal installer below.",
                isWarningMessage = false,
            )
        }
        fetchLiveCatalog(DemoHardware.demoProfile)
    }

    private fun inspectDeviceAndLoadCatalog(manual: Boolean) {
        closeActiveTransport()
        activeJob?.cancel()
        val runId = ++activeRunSeq
        activeJob = lifecycleScope.launch {
            refreshHostTelemetry()
            val samsungDirectHint = uiState.value.isSamsungConnected
            uiState.update {
                it.copy(
                    busy = true,
                    pipelineMessage = null,
                    isWarningMessage = false,
                    transferBanner = ActiveTransferBanner(
                        title = "Checking connected phone...",
                        subtitle = "Connecting over USB (~2s once approved)",
                        indeterminate = true,
                        cancellable = true,
                        secondaryActionLabel = if (samsungDirectHint) "Skip Popup -> Boot Download Mode" else null,
                    ),
                )
            }
            var openedToClose: AndroidUsbBulkTransport? = null
            var countdownJob: Job? = null
            var sawUserPrompt = false
            try {
                if (uiState.value.demoMode) {
                    val prof = DemoHardware.demoProfile
                    uiState.update { it.copy(inspectedDevice = prof) }
                    fetchLiveCatalog(prof)
                    return@launch
                }
                val dev = activeDevice ?: error("No phone connected on USB.")
                OtgSessionService.start(this@MainActivity, "Checking connected phone")
                val opened = AndroidUsbHelper.open(usbManager, dev)
                openedToClose = opened.transport
                activeTransport = opened.transport
                require(opened.mode is SamsungUsbMode.Adb) { "Phone is in ${opened.mode} mode." }

                val userWaitMs = 20_000
                val inspector = AdbDeviceInspector(
                    transport = opened.transport,
                    signToken = { AdbRsaSigner.signToken(applicationContext, it) },
                    getPublicKeyBytes = { AdbRsaSigner.publicKeyBytes(applicationContext) },
                    onStatus = { status ->
                        appendLog("ADB: $status")
                        when (status) {
                            "AWAITING_USER_ALLOW_ON_TARGET" -> {
                                sawUserPrompt = true
                                countdownJob?.cancel()
                                countdownJob = launch {
                                    for (sec in (userWaitMs / 1000) downTo 1) {
                                        uiState.update {
                                            it.copy(
                                                transferBanner = ActiveTransferBanner(
                                                    title = "Tap 'Allow' on your target phone (${sec}s)",
                                                    subtitle = "Unlock the target phone -> tick 'Always allow' -> tap 'Allow'.",
                                                    indeterminate = true,
                                                    cancellable = true,
                                                    secondaryActionLabel = if (samsungDirectHint) "Skip Popup -> Boot Download Mode" else null,
                                                ),
                                            )
                                        }
                                        delay(1000)
                                    }
                                }
                            }
                            "READING_DEVICE_INFO" -> {
                                countdownJob?.cancel()
                                uiState.update {
                                    it.copy(
                                        transferBanner = ActiveTransferBanner(
                                            title = "Reading phone info...",
                                            subtitle = "Loading compatible Android versions from internet",
                                            indeterminate = true,
                                            cancellable = true,
                                        ),
                                    )
                                }
                            }
                        }
                    },
                    timeoutMs = userWaitMs,
                )
                val rawProfile = inspector.inspect()
                val meta = DeviceRegistry.resolve(
                    rawProfile.codename,
                    rawProfile.model,
                    rawProfile.manufacturer,
                    rawProfile.brand,
                    rawProfile.marketName,
                )
                val profile = rawProfile.copy(codename = meta.canonicalCodename)
                if (profile.model.isNotBlank()) {
                    saveLastInspectedDevice(
                        model = profile.model,
                        codename = profile.codename,
                        bootloaderVersion = profile.bootloaderVersion,
                        verifiedUnlocked = (profile.flashLocked == false && profile.detectedAccountsCount == 0),
                    )
                }
                countdownJob?.cancel()
                attemptedAutoInspectDeviceName = dev.deviceName
                uiState.update {
                    it.copy(
                        inspectedDevice = profile,
                        pipelineMessage = "Connected to ${meta.displayName} (${meta.canonicalCodename}) — choose an OS below!",
                        isWarningMessage = false,
                    )
                }
                appendLog("Inspected ${meta.displayName} (${profile.model}/${profile.codename}) A${profile.androidRelease} Batt=${profile.batteryPercent}% Locked=${profile.flashLocked} Accounts=${profile.detectedAccountsCount} Proto=${meta.protocol}")
                fetchLiveCatalog(profile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                appendLog("Inspect failed: ${e.message}")
                val friendlyErr = when {
                    sawUserPrompt && samsungDirectHint ->
                        "No USB debugging approval received. Tap 'Boot Download Mode' below (works with ZERO popup!) — or unlock the target phone, tap 'Revoke USB debugging authorizations', and tap Retry."
                    sawUserPrompt ->
                        "No USB debugging approval received. Unlock the target phone, tap 'Always allow' -> 'Allow', and tap Retry."
                    else ->
                        "Couldn't read phone over ADB (${e.message}). Unlock the target phone and tap Retry."
                }
                uiState.update { it.copy(pipelineMessage = friendlyErr, isWarningMessage = true) }
            } finally {
                countdownJob?.cancel()
                if (activeTransport === openedToClose) activeTransport = null
                openedToClose?.close()
                if (activeRunSeq == runId) {
                    OtgSessionService.stop(this@MainActivity)
                    uiState.update { it.copy(busy = false, transferBanner = null) }
                }
            }
        }
    }

    private fun inspectFastbootDeviceAndLoadCatalog() {
        closeActiveTransport()
        activeJob?.cancel()
        val runId = ++activeRunSeq
        activeJob = lifecycleScope.launch {
            refreshHostTelemetry()
            uiState.update {
                it.copy(
                    busy = true,
                    transferBanner = ActiveTransferBanner("Reading Fastboot device...", "Querying model & unlock status", indeterminate = true, cancellable = true),
                )
            }
            var openedToClose: AndroidUsbBulkTransport? = null
            try {
                val dev = activeDevice ?: error("No Fastboot device connected.")
                val opened = AndroidUsbHelper.open(usbManager, dev)
                openedToClose = opened.transport
                activeTransport = opened.transport
                val fb = FastbootClient(opened.transport, onInfo = { appendLog("Fastboot: $it") })
                val info = fb.inspectDevice()
                val meta = DeviceRegistry.resolve(info.product, info.product)
                val profile = InspectedDeviceProfile(
                    codename = meta.canonicalCodename,
                    model = info.product,
                    manufacturer = meta.vendor,
                    bootloaderVersion = info.bootloaderVersion,
                    androidRelease = "",
                    salesCode = "",
                    flashLocked = info.unlocked?.let { !it },
                    knoxWarrantyBit = null,
                    batteryPercent = null,
                    detectedAccountsCount = 0,
                    hasDeviceOwner = false,
                    isCustomOs = false,
                    isAbDevice = info.currentSlot != null,
                    deviceBanner = "fastboot::${info.product}",
                    inspectedViaAdb = false,
                )
                attemptedAutoInspectDeviceName = dev.deviceName
                uiState.update {
                    it.copy(
                        inspectedDevice = profile,
                        pipelineMessage = "Connected to ${meta.displayName} in Fastboot (unlocked=${info.unlocked ?: "?"})!",
                        isWarningMessage = false,
                    )
                }
                appendLog("Fastboot inspected: ${meta.displayName} (${info.product}) unlocked=${info.unlocked} slot=${info.currentSlot}")
                fetchLiveCatalog(profile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                appendLog("Fastboot inspect error: ${e.message}")
                uiState.update { it.copy(pipelineMessage = "Fastboot error: ${e.message}", isWarningMessage = true) }
            } finally {
                if (activeTransport === openedToClose) activeTransport = null
                openedToClose?.close()
                if (activeRunSeq == runId) uiState.update { it.copy(busy = false, transferBanner = null) }
            }
        }
    }

    private fun prepareBootloaderUnlock() {
        val devProfile = uiState.value.inspectedDevice ?: return
        val meta = DeviceRegistry.resolve(devProfile.codename, devProfile.model, devProfile.manufacturer, devProfile.brand, devProfile.marketName)
        closeActiveTransport()
        activeJob?.cancel()
        val runId = ++activeRunSeq
        activeJob = lifecycleScope.launch {
            uiState.update {
                it.copy(
                    busy = true,
                    transferBanner = ActiveTransferBanner(
                        title = if (meta.protocol == FlashProtocol.FASTBOOT) "Entering Fastboot to unlock..." else "Rebooting ${meta.displayName} into Unlock Screen...",
                        subtitle = if (meta.protocol == FlashProtocol.FASTBOOT) "Preparing one-time bootloader unlock" else meta.unlockButtonCombo(),
                        indeterminate = true,
                        cancellable = true,
                    ),
                )
            }
            var openedToClose: AndroidUsbBulkTransport? = null
            try {
                val dev = activeDevice ?: error("No phone connected on USB.")
                val mode = AndroidUsbHelper.classify(dev)
                if (meta.protocol == FlashProtocol.FASTBOOT) {
                    if (mode is SamsungUsbMode.Fastboot) {
                        uiState.update { it.copy(busy = false, transferBanner = null) }
                        runFastbootUnlock()
                        return@launch
                    }
                    val opened = AndroidUsbHelper.open(usbManager, dev)
                    openedToClose = opened.transport
                    activeTransport = opened.transport
                    val adb = AdbRebootClient(
                        transport = opened.transport,
                        signToken = { AdbRsaSigner.signToken(applicationContext, it) },
                        getPublicKeyBytes = { AdbRsaSigner.publicKeyBytes(applicationContext) },
                        onStatus = { appendLog("Unlock Reboot: $it") },
                        timeoutMs = 15_000,
                    )
                    adb.reboot(RebootTarget.BOOTLOADER)
                    uiState.update {
                        it.copy(
                            pipelineStage = AutoPipelineStage.AUTO_UNLOCK_WAITING_FASTBOOT,
                            pipelineMessage = "Rebooting ${meta.displayName} into Fastboot — unlock prompt will trigger automatically!",
                            isWarningMessage = false,
                            transferBanner = ActiveTransferBanner("Waiting for Fastboot...", "Unlock will start automatically (~10s)", indeterminate = true, cancellable = true),
                        )
                    }
                    watchForUsbMode(WatchTarget.FASTBOOT)
                } else {
                    // Samsung: send normal ADB reboot (NOT power-off, which drops plugged-in phones into Charging screen!)
                    if (mode is SamsungUsbMode.Adb) {
                        val opened = AndroidUsbHelper.open(usbManager, dev)
                        openedToClose = opened.transport
                        activeTransport = opened.transport
                        val adb = AdbRebootClient(
                            transport = opened.transport,
                            signToken = { AdbRsaSigner.signToken(applicationContext, it) },
                            getPublicKeyBytes = { AdbRsaSigner.publicKeyBytes(applicationContext) },
                            onStatus = { appendLog("Unlock Reboot: $it") },
                            timeoutMs = 15_000,
                        )
                        adb.reboot(RebootTarget.NORMAL)
                    }
                    uiState.update {
                        it.copy(
                            pipelineMessage = "Restarting ${meta.displayName} now! ${meta.unlockButtonCombo()} -> tap Volume Up to unlock & wipe.",
                            isWarningMessage = false,
                        )
                    }
                    appendLog("Sent clean normal reboot for Samsung bootloader unlock screen.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                appendLog("Unlock prep error: ${e.message}")
                uiState.update { it.copy(pipelineMessage = "Unlock helper note: ${e.message}. Power off your phone manually and follow the steps below.", isWarningMessage = true) }
            } finally {
                if (activeTransport === openedToClose) activeTransport = null
                openedToClose?.close()
                if (activeRunSeq == runId) {
                    val waiting = uiState.value.pipelineStage != AutoPipelineStage.IDLE
                    uiState.update { it.copy(busy = false, transferBanner = if (waiting) it.transferBanner else null) }
                }
            }
        }
    }

    private fun runFastbootUnlock() {
        closeActiveTransport()
        activeJob?.cancel()
        val runId = ++activeRunSeq
        activeJob = lifecycleScope.launch {
            uiState.update {
                it.copy(
                    busy = true,
                    transferBanner = ActiveTransferBanner(
                        title = "Confirm Unlock on Target Phone!",
                        subtitle = "Press Volume Up + Power on the phone screen to unlock the bootloader.",
                        indeterminate = true,
                        cancellable = true,
                    ),
                )
            }
            var openedToClose: AndroidUsbBulkTransport? = null
            try {
                val dev = activeDevice ?: error("Fastboot device disconnected.")
                val opened = AndroidUsbHelper.open(usbManager, dev)
                openedToClose = opened.transport
                activeTransport = opened.transport
                val fb = FastbootClient(opened.transport, onInfo = { appendLog("Fastboot unlock: $it") })
                fb.flashingUnlock()
                uiState.update {
                    it.copy(
                        pipelineMessage = "Bootloader unlocked! Once the phone finishes rebooting, re-enable USB Debugging (or boot Fastboot) to install your OS.",
                        isWarningMessage = false,
                    )
                }
                appendLog("Fastboot unlock completed!")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                appendLog("Fastboot unlock error: ${e.message}")
                uiState.update { it.copy(pipelineMessage = "Fastboot unlock error: ${e.message}", isWarningMessage = true) }
            } finally {
                if (activeTransport === openedToClose) activeTransport = null
                openedToClose?.close()
                if (activeRunSeq == runId) uiState.update { it.copy(busy = false, transferBanner = null) }
            }
        }
    }

    private fun runOneTapAutoCheck(skipAdbInspect: Boolean) {
        closeActiveTransport()
        activeJob?.cancel()
        val runId = ++activeRunSeq
        activeJob = lifecycleScope.launch {
            refreshHostTelemetry()
            uiState.update {
                it.copy(
                    busy = true,
                    pipelineMessage = "Putting phone into Download Mode...",
                    isWarningMessage = false,
                    transferBanner = ActiveTransferBanner("Entering Download Mode...", "Switching target phone automatically", indeterminate = true, cancellable = true),
                )
            }
            try {
                if (uiState.value.demoMode) {
                    delay(350)
                    fetchLiveCatalog(DemoHardware.demoProfile)
                    val client = LokeReadOnlyClient(DemoHardware.createLokeTransport(), sessionSetupDelayMs = 0L)
                    val dvif = client.queryDeviceInfoOptional()
                    client.handshake()
                    val sess = client.beginSession()
                    val pit = client.dumpPit()
                    client.endSession(false)
                    uiState.update {
                        it.copy(
                            modeLabel = "DEMO:DOWNLOAD_MODE",
                            lokeVersion = sess.protocolVersion,
                            dvifSummary = dvif?.let { d -> "${d.model} · BL ${d.bootloaderVersion}" },
                            pitData = pit.parsed,
                            pipelineMessage = "Download Mode verified (Demo): ${pit.parsed.entries.size} partitions ready!",
                            isWarningMessage = false,
                        )
                    }
                    return@launch
                }

                val dev = activeDevice ?: error("No phone connected on USB.")
                val mode = AndroidUsbHelper.classify(dev)
                if (mode is SamsungUsbMode.DownloadMode) {
                    uiState.update { it.copy(busy = false, transferBanner = null) }
                    runLokePitDump(rebootAfter = false)
                    return@launch
                }

                var rebootSent = false
                if (!skipAdbInspect && mode is SamsungUsbMode.Adb) {
                    val opened = runCatching { AndroidUsbHelper.open(usbManager, dev) }.getOrNull()
                    if (opened != null) {
                        try {
                            activeTransport = opened.transport
                            val adb = AdbRebootClient(
                                transport = opened.transport,
                                signToken = { AdbRsaSigner.signToken(applicationContext, it) },
                                getPublicKeyBytes = { AdbRsaSigner.publicKeyBytes(applicationContext) },
                                onStatus = { appendLog("Reboot ADB: $it") },
                                timeoutMs = 10_000,
                            )
                            adb.reboot(RebootTarget.DOWNLOAD)
                            rebootSent = true
                            appendLog("ADB reboot:download sent.")
                        } catch (e: Exception) {
                            appendLog("ADB reboot skipped (${e.message}) — trying zero-popup Samsung AT command...")
                        } finally {
                            if (activeTransport === opened.transport) activeTransport = null
                            opened.transport.close()
                        }
                    }
                }

                if (!rebootSent) {
                    val cdc = AndroidUsbHelper.openCdcDataInterface(usbManager, dev)
                        ?: error("Couldn't reboot phone into Download Mode over USB.")
                    try {
                        activeTransport = cdc.transport
                        runCatching { cdc.transport.bulkOut(SamsungAtProbe.buildCommand("AT"), 1000) }
                        delay(120)
                        cdc.transport.bulkOut(SamsungAtProbe.buildRebootDownloadCommand(), 2000)
                        rebootSent = true
                        appendLog("Sent zero-popup Samsung AT+SUDDLMOD=0,0 command.")
                    } finally {
                        if (activeTransport === cdc.transport) activeTransport = null
                        cdc.transport.close()
                    }
                }

                if (rebootSent) {
                    uiState.update {
                        it.copy(
                            pipelineStage = AutoPipelineStage.AUTO_CHECK_WAITING_DOWNLOAD_MODE,
                            pipelineMessage = "Phone is rebooting into Download Mode... Detecting automatically (~10s).",
                            isWarningMessage = false,
                            transferBanner = ActiveTransferBanner("Waiting for Download Mode...", "Phone will connect & load compatible OSes automatically", indeterminate = true, cancellable = true),
                        )
                    }
                    watchForUsbMode(WatchTarget.DOWNLOAD_MODE)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                appendLog("Download Mode check error: ${e.message}")
                uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE, pipelineMessage = e.message, isWarningMessage = true, transferBanner = null) }
            } finally {
                if (activeRunSeq == runId) {
                    uiState.update {
                        it.copy(busy = false, transferBanner = if (it.pipelineStage == AutoPipelineStage.IDLE) null else it.transferBanner)
                    }
                }
            }
        }
    }

    private fun confirmAndInstallSelectedOs() {
        uiState.update {
            it.copy(visualConfirmations = it.visualConfirmations.copy(confirmedKnoxAndWipeConsent = true))
        }
        runOneTapDownloadAndFlash(downloadOnly = false)
    }

    private fun preDownloadSelectedOsOnHost() {
        runOneTapDownloadAndFlash(downloadOnly = true)
    }

    private fun runOneTapDownloadAndFlash(downloadOnly: Boolean = false) {
        val st = uiState.value
        val os = st.selectedOs ?: return
        if (os.tier == OsTier.STOCK_RECOVERY_ANCHOR) {
            uiState.update { it.copy(pipelineMessage = "Pick an installable custom OS above for 1-tap phone-to-phone install.", isWarningMessage = true) }
            return
        }
        if (os.otaZipArtifact == null) {
            uiState.update { it.copy(pipelineMessage = "${os.title} hosts its files on an external archive folder. Open the official ${os.provider} link in Step 2 or pick a directly downloadable OS above.", isWarningMessage = true) }
            return
        }
        closeActiveTransport()
        activeJob?.cancel()
        val runId = ++activeRunSeq
        activeJob = lifecycleScope.launch {
            refreshHostTelemetry()
            uiState.update { it.copy(busy = true, pipelineMessage = "Downloading & verifying ${os.title}...", isWarningMessage = false) }
            OtgSessionService.start(this@MainActivity, "Installing ${os.title}")
            try {
                if (uiState.value.recoverySha256 == null) {
                    os.recoveryArtifact?.let { rec ->
                        val eta = TransferEtaTracker(rec.sizeBytes)
                        val verified = ArtifactDownloader.downloadAndVerify(applicationContext, rec, onMirrorLog = { appendLog(it) }) { prog ->
                            val stats = eta.update(prog.bytesDownloaded, prog.totalBytes)
                            uiState.update {
                                it.copy(
                                    transferBanner = ActiveTransferBanner(
                                        title = if (prog.verifyingSha256) "Verifying Recovery SHA-256..." else "Downloading Recovery (${rec.sizeBytes / (1024 * 1024)} MB)",
                                        subtitle = prog.activeMirrorHost?.let { h -> "Mirror: $h" },
                                        percent = stats.percent,
                                        speedLabel = stats.formatSpeed(),
                                        etaLabel = if (prog.verifyingSha256) "checking..." else stats.formatEta(),
                                        indeterminate = prog.verifyingSha256,
                                        cancellable = true,
                                        placement = BannerPlacement.STEP_2_DOWNLOAD,
                                    ),
                                )
                            }
                        }
                        uiState.update { it.copy(recoveryFilePath = verified.locationId, recoverySha256 = verified.sha256Hex) }
                        appendLog("Verified ${rec.filename} (${verified.sha256Hex.take(12)}...)")
                        refreshStorageOverview()
                    }
                }
                if (os.additionalFlashArtifacts.isNotEmpty()) {
                    val paths = uiState.value.extraFlashPaths.toMutableMap()
                    for (extra in os.additionalFlashArtifacts) {
                        if (paths.containsKey(extra.targetPartition)) continue
                        val eta = TransferEtaTracker(extra.sizeBytes.coerceAtLeast(1L))
                        val verified = ArtifactDownloader.downloadAndVerify(applicationContext, extra, onMirrorLog = { appendLog(it) }) { prog ->
                            val stats = eta.update(prog.bytesDownloaded, prog.totalBytes)
                            uiState.update {
                                it.copy(
                                    transferBanner = ActiveTransferBanner(
                                        title = if (prog.verifyingSha256) "Verifying ${extra.filename} SHA-256..." else "Downloading ${extra.filename} (${extra.targetPartition})",
                                        subtitle = prog.activeMirrorHost?.let { h -> "Mirror: $h" },
                                        percent = stats.percent,
                                        speedLabel = stats.formatSpeed(),
                                        etaLabel = if (prog.verifyingSha256) "checking..." else stats.formatEta(),
                                        indeterminate = prog.verifyingSha256,
                                        cancellable = true,
                                        placement = BannerPlacement.STEP_2_DOWNLOAD,
                                    ),
                                )
                            }
                        }
                        paths[extra.targetPartition] = verified.locationId
                        uiState.update { it.copy(extraFlashPaths = paths.toMap()) }
                        appendLog("Verified boot-stack ${extra.filename} (${verified.sha256Hex.take(12)}...)")
                        refreshStorageOverview()
                    }
                }
                if (uiState.value.otaZipSha256 == null) {
                    os.otaZipArtifact?.let { ota ->
                        val eta = TransferEtaTracker(ota.sizeBytes)
                        val verified = ArtifactDownloader.downloadAndVerify(applicationContext, ota, onMirrorLog = { appendLog(it) }) { prog ->
                            val stats = eta.update(prog.bytesDownloaded, prog.totalBytes)
                            uiState.update {
                                it.copy(
                                    transferBanner = ActiveTransferBanner(
                                        title = if (prog.verifyingSha256) "Verifying ${os.provider} SHA-256..." else "Downloading ${os.provider} ${os.version}",
                                        subtitle = prog.activeMirrorHost?.let { h -> "Mirror: $h" },
                                        percent = stats.percent,
                                        speedLabel = stats.formatSpeed(),
                                        etaLabel = if (prog.verifyingSha256) "checking..." else stats.formatEta(),
                                        indeterminate = prog.verifyingSha256,
                                        cancellable = true,
                                        placement = BannerPlacement.STEP_2_DOWNLOAD,
                                    ),
                                )
                            }
                        }
                        uiState.update { it.copy(otaZipFilePath = verified.locationId, otaZipSha256 = verified.sha256Hex) }
                        appendLog("Verified ${ota.filename} (${verified.sha256Hex.take(12)}...)")
                        refreshStorageOverview()
                    }
                }

                if (uiState.value.includeGapps && os.gappsPolicy == GappsPolicy.OPTIONAL_MINDTHEGAPPS && uiState.value.gappsSha256 == null) {
                    val gapps = uiState.value.gappsArtifact ?: run {
                        val arch = uiState.value.inspectedDevice?.cpuArch ?: "arm64"
                        catalogClient.fetchMindTheGapps(os.androidVersion, arch)?.also { resolved ->
                            uiState.update { it.copy(gappsArtifact = resolved) }
                        }
                    } ?: error("Could not locate official MindTheGapps for Android ${os.androidVersion}. Check internet connection or disable Google Apps.")
                    val eta = TransferEtaTracker(gapps.sizeBytes.coerceAtLeast(1L))
                    val verified = ArtifactDownloader.downloadAndVerify(applicationContext, gapps, onMirrorLog = { appendLog(it) }) { prog ->
                        val stats = eta.update(prog.bytesDownloaded, prog.totalBytes)
                        uiState.update {
                            it.copy(
                                transferBanner = ActiveTransferBanner(
                                    title = if (prog.verifyingSha256) "Verifying Google Apps SHA-256..." else "Downloading Google Apps (MindTheGapps)",
                                    subtitle = prog.activeMirrorHost?.let { h -> "Mirror: $h" },
                                    percent = stats.percent,
                                    speedLabel = stats.formatSpeed(),
                                    etaLabel = if (prog.verifyingSha256) "checking..." else stats.formatEta(),
                                    indeterminate = prog.verifyingSha256,
                                    cancellable = true,
                                    placement = BannerPlacement.STEP_2_DOWNLOAD,
                                ),
                            )
                        }
                    }
                    uiState.update { it.copy(gappsFilePath = verified.locationId, gappsSha256 = verified.sha256Hex) }
                    appendLog("Verified Google Apps ${gapps.filename} (${verified.sha256Hex.take(12)}...)")
                    refreshStorageOverview()
                }

                if (downloadOnly) {
                    uiState.update {
                        it.copy(
                            pipelineMessage = "✓ ${os.title} downloaded & SHA-256 verified on this phone! Ready to flash over USB as soon as your target phone is unlocked.",
                            isWarningMessage = false,
                        )
                    }
                    return@launch
                }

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
                if (os.recoveryArtifact == null) {
                    if (!safety.canStartSideload) {
                        val reason = safety.blockingReasons.firstOrNull() ?: "Complete the required checks first."
                        uiState.update { it.copy(pipelineMessage = "Files downloaded & verified! Before installing: $reason", isWarningMessage = true) }
                        return@launch
                    }
                    val dev = activeDevice
                    val mode = dev?.let { AndroidUsbHelper.classify(it) }
                    if (mode is SamsungUsbMode.RecoveryAdb) {
                        uiState.update {
                            it.copy(
                                pipelineStage = AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD,
                                pipelineMessage = "✓ ${os.title} is ready! On your phone tap Factory reset -> Format data -> Apply update -> Apply from ADB, then tap Install in Step 4.",
                                isWarningMessage = false,
                            )
                        }
                        return@launch
                    }
                    if (dev != null && mode is SamsungUsbMode.Adb && latest.inspectedDevice?.isCustomOs == true) {
                        val opened = runCatching { AndroidUsbHelper.open(usbManager, dev) }.getOrNull()
                        if (opened != null) {
                            try {
                                activeTransport = opened.transport
                                val adb = AdbRebootClient(
                                    transport = opened.transport,
                                    signToken = { AdbRsaSigner.signToken(applicationContext, it) },
                                    getPublicKeyBytes = { AdbRsaSigner.publicKeyBytes(applicationContext) },
                                    onStatus = { appendLog("Recovery Reboot: $it") },
                                    timeoutMs = 10_000,
                                )
                                adb.reboot(RebootTarget.RECOVERY)
                                uiState.update {
                                    it.copy(
                                        pipelineStage = AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD,
                                        pipelineMessage = "Rebooting into your Custom Recovery for ${os.title}! Once Recovery opens, tap Format data -> Apply from ADB -> Install in Step 4.",
                                        isWarningMessage = false,
                                        transferBanner = ActiveTransferBanner("Waiting for Custom Recovery...", "Keep USB plugged in (~10s)", indeterminate = true, cancellable = true, placement = BannerPlacement.STEP_4_SIDELOAD),
                                    )
                                }
                                watchForUsbMode(WatchTarget.RECOVERY_ADB)
                                return@launch
                            } finally {
                                if (activeTransport === opened.transport) activeTransport = null
                                opened.transport.close()
                            }
                        }
                    }
                    uiState.update {
                        it.copy(
                            pipelineMessage = "✓ ${os.title} downloaded & verified! ${os.provider} does not bundle a direct recovery .img — install LineageOS Recovery first (or boot into your existing Custom Recovery) to sideload it in Step 4.",
                            isWarningMessage = true,
                        )
                    }
                    return@launch
                }

                if (!safety.canFlashRecovery) {
                    val reason = safety.blockingReasons.firstOrNull() ?: "Complete the required checks first."
                    uiState.update { it.copy(pipelineMessage = "Files downloaded & verified! Before flashing: $reason", isWarningMessage = true) }
                    return@launch
                }

                val meta = latest.inspectedDevice?.let { d ->
                    DeviceRegistry.resolve(d.codename, d.model, d.manufacturer, d.brand, d.marketName)
                }
                val dev = activeDevice ?: error("Target phone disconnected.")
                val mode = AndroidUsbHelper.classify(dev)

                if (meta?.protocol == FlashProtocol.FASTBOOT || mode is SamsungUsbMode.Fastboot) {
                    if (mode is SamsungUsbMode.Fastboot) {
                        uiState.update { it.copy(busy = false, transferBanner = null) }
                        runFastbootRecoveryFlash(chainSideloadWatch = true)
                        return@launch
                    }
                    val opened = AndroidUsbHelper.open(usbManager, dev)
                    try {
                        activeTransport = opened.transport
                        val adb = AdbRebootClient(
                            transport = opened.transport,
                            signToken = { AdbRsaSigner.signToken(applicationContext, it) },
                            getPublicKeyBytes = { AdbRsaSigner.publicKeyBytes(applicationContext) },
                            onStatus = { appendLog("Fastboot Reboot: $it") },
                            timeoutMs = 10_000,
                        )
                        adb.reboot(RebootTarget.BOOTLOADER)
                    } finally {
                        if (activeTransport === opened.transport) activeTransport = null
                        opened.transport.close()
                    }
                    uiState.update {
                        it.copy(
                            pipelineStage = AutoPipelineStage.AUTO_FLASH_WAITING_FASTBOOT,
                            pipelineMessage = "Rebooting into Fastboot — Recovery will flash automatically!",
                            isWarningMessage = false,
                            transferBanner = ActiveTransferBanner("Waiting for Fastboot...", "Will flash Recovery automatically (~10s)", indeterminate = true, cancellable = true, placement = BannerPlacement.STEP_3_FLASH_RECOVERY),
                        )
                    }
                    watchForUsbMode(WatchTarget.FASTBOOT)
                    return@launch
                }

                // Samsung Odin/Loke path
                if (mode is SamsungUsbMode.DownloadMode) {
                    uiState.update { it.copy(busy = false, transferBanner = null) }
                    runControlledRecoveryFlash(dryRun = false, chainSideloadWatch = true)
                    return@launch
                }

                var sent = false
                if (mode is SamsungUsbMode.Adb) {
                    val opened = runCatching { AndroidUsbHelper.open(usbManager, dev) }.getOrNull()
                    if (opened != null) {
                        try {
                            activeTransport = opened.transport
                            val adb = AdbRebootClient(
                                transport = opened.transport,
                                signToken = { AdbRsaSigner.signToken(applicationContext, it) },
                                getPublicKeyBytes = { AdbRsaSigner.publicKeyBytes(applicationContext) },
                                onStatus = { appendLog("Install Reboot: $it") },
                                timeoutMs = 10_000,
                            )
                            adb.reboot(RebootTarget.DOWNLOAD)
                            sent = true
                        } catch (e: Exception) {
                            appendLog("ADB reboot failed (${e.message}), using Stock AT...")
                        } finally {
                            if (activeTransport === opened.transport) activeTransport = null
                            opened.transport.close()
                        }
                    }
                }
                if (!sent) {
                    val cdc = AndroidUsbHelper.openCdcDataInterface(usbManager, dev)
                        ?: error("Could not reboot target phone into Download Mode.")
                    try {
                        activeTransport = cdc.transport
                        runCatching { cdc.transport.bulkOut(SamsungAtProbe.buildCommand("AT"), 1000) }
                        delay(120)
                        cdc.transport.bulkOut(SamsungAtProbe.buildRebootDownloadCommand(), 2000)
                        sent = true
                    } finally {
                        if (activeTransport === cdc.transport) activeTransport = null
                        cdc.transport.close()
                    }
                }
                if (sent) {
                    uiState.update {
                        it.copy(
                            pipelineStage = AutoPipelineStage.AUTO_FLASH_WAITING_DOWNLOAD_MODE,
                            pipelineMessage = "Rebooting into Download Mode — Recovery will flash automatically!",
                            isWarningMessage = false,
                            transferBanner = ActiveTransferBanner("Waiting for Download Mode...", "Will install Recovery automatically (~10s)", indeterminate = true, cancellable = true, placement = BannerPlacement.STEP_3_FLASH_RECOVERY),
                        )
                    }
                    watchForUsbMode(WatchTarget.DOWNLOAD_MODE)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                appendLog("Install error: ${e.message}")
                uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE, pipelineMessage = "Install error: ${e.message}", isWarningMessage = true, transferBanner = null) }
            } finally {
                if (activeRunSeq == runId) {
                    val waiting = uiState.value.pipelineStage != AutoPipelineStage.IDLE
                    uiState.update { it.copy(busy = false, transferBanner = if (waiting) it.transferBanner else null) }
                    if (!waiting) OtgSessionService.stop(this@MainActivity)
                }
            }
        }
    }

    private fun fetchLiveCatalog(profile: InspectedDeviceProfile) {
        lifecycleScope.launch {
            uiState.update { it.copy(catalogLoading = true) }
            appendLog("Searching 12 global OS catalogs + LineageWiki specs for ${profile.rawCodename.ifBlank { profile.codename }} (${profile.model})...")
            try {
                val res = catalogClient.fetchCatalogForDevice(
                    codename = profile.codename,
                    model = profile.model,
                    salesCode = profile.salesCode,
                    rawCodename = profile.rawCodename,
                    trebleEnabled = profile.trebleEnabled,
                    cpuArch = profile.cpuArch,
                )
                val entries = res.entries.ifEmpty {
                    if (uiState.value.demoMode) DemoHardware.fallbackDemoCatalog else emptyList()
                }
                uiState.update {
                    it.copy(
                        catalogLoading = false,
                        hardwareSpec = res.hardwareSpec,
                        catalogEntries = entries,
                        selectedOsId = entries.firstOrNull { e -> e.tier != OsTier.STOCK_RECOVERY_ANCHOR && !e.archived }?.id
                            ?: entries.firstOrNull { e -> e.tier != OsTier.STOCK_RECOVERY_ANCHOR }?.id
                            ?: entries.firstOrNull()?.id,
                    )
                }
                res.hardwareSpec?.let { spec ->
                    appendLog("Live Wiki spec loaded: ${spec.vendor} ${spec.name} (recovery=${spec.recoveryPartitionName}, bootStack=${spec.bootStackPartitions}, A/B=${spec.isAbDevice})")
                }
                appendLog("Loaded ${entries.size} compatible OS option(s).")
                refreshStorageOverview()
                uiState.value.selectedOs?.let {
                    checkCachedArtifacts(it)
                    resolveGappsForEntry(it)
                }
                res.sourceErrors.forEach { appendLog("Catalog note: $it") }
            } catch (e: Exception) {
                uiState.update { it.copy(catalogLoading = false) }
                appendLog("Catalog error: ${e.message}")
            }
        }
    }

    private fun selectOs(entry: OsCatalogEntry) {
        val supportsGapps = entry.gappsPolicy == GappsPolicy.OPTIONAL_MINDTHEGAPPS
        uiState.update {
            it.copy(
                selectedOsId = entry.id,
                recoveryFilePath = null,
                recoverySha256 = null,
                extraFlashPaths = emptyMap(),
                otaZipFilePath = null,
                otaZipSha256 = null,
                includeGapps = if (supportsGapps) it.includeGapps else false,
                gappsArtifact = null,
                gappsFilePath = null,
                gappsSha256 = null,
                osSideloadCompletedForGapps = false,
            )
        }
        checkCachedArtifacts(entry)
        if (supportsGapps) resolveGappsForEntry(entry)
    }

    private fun setIncludeGapps(enabled: Boolean) {
        val os = uiState.value.selectedOs
        if (enabled && os?.gappsPolicy != GappsPolicy.OPTIONAL_MINDTHEGAPPS) return
        uiState.update { it.copy(includeGapps = enabled) }
        if (enabled && os != null && uiState.value.gappsArtifact == null) {
            resolveGappsForEntry(os)
        }
    }

    private fun resolveGappsForEntry(entry: OsCatalogEntry) {
        if (entry.gappsPolicy != GappsPolicy.OPTIONAL_MINDTHEGAPPS) return
        lifecycleScope.launch {
            uiState.update { it.copy(gappsLoading = true) }
            val arch = uiState.value.inspectedDevice?.cpuArch ?: "arm64"
            val resolved = runCatching { catalogClient.fetchMindTheGapps(entry.androidVersion, arch) }.getOrNull()
            var cachedPath: String? = null
            var cachedSha: String? = null
            if (resolved != null) {
                ArtifactDownloader.findStoredArtifact(applicationContext, resolved)?.let { ref ->
                    ArtifactDownloader.verifyStoredSha256(applicationContext, ref, resolved.sha256Hex)?.let {
                        cachedPath = it.locationId
                        cachedSha = it.sha256Hex
                    }
                }
                appendLog("Resolved official MindTheGapps: ${resolved.filename} (${resolved.sizeBytes / (1024 * 1024)} MB)")
            }
            uiState.update {
                if (it.selectedOsId == entry.id) {
                    it.copy(
                        gappsLoading = false,
                        gappsArtifact = resolved,
                        gappsFilePath = cachedPath,
                        gappsSha256 = cachedSha,
                    )
                } else {
                    it.copy(gappsLoading = false)
                }
            }
        }
    }

    /**
     * 1-tap shortcut for users ALREADY running LineageOS/custom OS (or already in Custom Recovery)
     * who want to add Google Apps (MindTheGapps) without re-flashing Recovery or the full OS zip!
     */
    private fun runAddGappsOnly() {
        val os = uiState.value.selectedOs
        val androidVer = os?.androidVersion
            ?: uiState.value.inspectedDevice?.androidRelease?.substringBefore('.')?.toIntOrNull()
            ?: 16
        val arch = uiState.value.inspectedDevice?.cpuArch ?: "arm64"
        closeActiveTransport()
        activeJob?.cancel()
        val runId = ++activeRunSeq
        activeJob = lifecycleScope.launch {
            uiState.update {
                it.copy(
                    busy = true,
                    includeGapps = true,
                    sideloadErrorBanner = null,
                    installCompletedOsTitle = null,
                    transferBanner = ActiveTransferBanner(
                        title = "Finding official MindTheGapps for Android $androidVer ($arch)...",
                        indeterminate = true,
                        cancellable = true,
                        placement = BannerPlacement.STEP_2_DOWNLOAD,
                    ),
                )
            }
            try {
                val gapps = uiState.value.gappsArtifact
                    ?: catalogClient.fetchMindTheGapps(androidVer, arch)?.also { r -> uiState.update { it.copy(gappsArtifact = r) } }
                    ?: error("Could not fetch MindTheGapps for Android $androidVer ($arch). Check internet connection.")
                if (uiState.value.gappsSha256 == null) {
                    val eta = TransferEtaTracker(gapps.sizeBytes.coerceAtLeast(1L))
                    val verified = ArtifactDownloader.downloadAndVerify(applicationContext, gapps, onMirrorLog = { appendLog(it) }) { prog ->
                        val stats = eta.update(prog.bytesDownloaded, prog.totalBytes)
                        uiState.update {
                            it.copy(
                                transferBanner = ActiveTransferBanner(
                                    title = if (prog.verifyingSha256) "Verifying Google Apps SHA-256..." else "Downloading Google Apps (${gapps.sizeBytes / (1024 * 1024)} MB)",
                                    subtitle = prog.activeMirrorHost?.let { h -> "Mirror: $h" },
                                    percent = stats.percent,
                                    speedLabel = stats.formatSpeed(),
                                    etaLabel = if (prog.verifyingSha256) "checking..." else stats.formatEta(),
                                    indeterminate = prog.verifyingSha256,
                                    cancellable = true,
                                    placement = BannerPlacement.STEP_2_DOWNLOAD,
                                ),
                            )
                        }
                    }
                    uiState.update { it.copy(gappsFilePath = verified.locationId, gappsSha256 = verified.sha256Hex) }
                    appendLog("Verified Google Apps ${gapps.filename} (${verified.sha256Hex.take(12)}...)")
                    refreshStorageOverview()
                }
                val dev = activeDevice
                val mode = dev?.let { AndroidUsbHelper.classify(it) }
                if (mode is SamsungUsbMode.RecoveryAdb) {
                    uiState.update {
                        it.copy(
                            osSideloadCompletedForGapps = true,
                            pipelineStage = AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD,
                            transferBanner = null,
                            pipelineMessage = null,
                        )
                    }
                    return@launch
                }
                if (dev != null && mode is SamsungUsbMode.Adb) {
                    val opened = AndroidUsbHelper.open(usbManager, dev)
                    try {
                        activeTransport = opened.transport
                        val adb = AdbRebootClient(
                            transport = opened.transport,
                            signToken = { AdbRsaSigner.signToken(applicationContext, it) },
                            getPublicKeyBytes = { AdbRsaSigner.publicKeyBytes(applicationContext) },
                            onStatus = { appendLog("GApps Recovery Reboot: $it") },
                            timeoutMs = 12_000,
                        )
                        adb.reboot(RebootTarget.RECOVERY)
                    } finally {
                        if (activeTransport === opened.transport) activeTransport = null
                        opened.transport.close()
                    }
                    uiState.update {
                        it.copy(
                            osSideloadCompletedForGapps = true,
                            pipelineStage = AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD,
                            pipelineMessage = null,
                            transferBanner = ActiveTransferBanner(
                                title = "Rebooting target phone into Custom Recovery...",
                                subtitle = "Wait ~10s, then follow Step 4B below to install Google Apps!",
                                indeterminate = true,
                                cancellable = true,
                                placement = BannerPlacement.STEP_4_SIDELOAD,
                            ),
                        )
                    }
                    watchForUsbMode(WatchTarget.RECOVERY_ADB)
                } else {
                    uiState.update {
                        it.copy(
                            osSideloadCompletedForGapps = true,
                            pipelineStage = AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD,
                            pipelineMessage = "Google Apps verified! Boot your target phone into Custom Recovery and plug in USB.",
                            isWarningMessage = false,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                appendLog("Add Google Apps error: ${e.message}")
                uiState.update { it.copy(pipelineMessage = "Google Apps prep error: ${e.message}", isWarningMessage = true, transferBanner = null) }
            } finally {
                if (activeRunSeq == runId) {
                    val waiting = uiState.value.pipelineStage != AutoPipelineStage.IDLE
                    uiState.update { it.copy(busy = false, transferBanner = if (waiting) it.transferBanner else null) }
                }
            }
        }
    }

    private fun checkCachedArtifacts(entry: OsCatalogEntry) {
        lifecycleScope.launch {
            var recPath: String? = null
            var recSha: String? = null
            var otaPath: String? = null
            var otaSha: String? = null
            entry.recoveryArtifact?.let { art ->
                ArtifactDownloader.findStoredArtifact(applicationContext, art)?.let { ref ->
                    ArtifactDownloader.verifyStoredSha256(applicationContext, ref, art.sha256Hex)?.let {
                        recPath = it.locationId
                        recSha = it.sha256Hex
                    }
                }
            }
            entry.otaZipArtifact?.takeIf { entry.tier != OsTier.STOCK_RECOVERY_ANCHOR }?.let { art ->
                ArtifactDownloader.findStoredArtifact(applicationContext, art)?.let { ref ->
                    ArtifactDownloader.verifyStoredSha256(applicationContext, ref, art.sha256Hex)?.let {
                        otaPath = it.locationId
                        otaSha = it.sha256Hex
                    }
                }
            }
            uiState.update {
                if (it.selectedOsId == entry.id) {
                    it.copy(recoveryFilePath = recPath, recoverySha256 = recSha, otaZipFilePath = otaPath, otaZipSha256 = otaSha)
                } else it
            }
        }
    }

    private enum class WatchTarget { DOWNLOAD_MODE, FASTBOOT, RECOVERY_ADB }

    private fun watchForUsbMode(target: WatchTarget) {
        watchJob?.cancel()
        watchJob = lifecycleScope.launch {
            val label = when (target) {
                WatchTarget.DOWNLOAD_MODE -> "Download Mode"
                WatchTarget.FASTBOOT -> "Fastboot"
                WatchTarget.RECOVERY_ADB -> "Custom Recovery"
            }
            val maxPolls = if (target == WatchTarget.RECOVERY_ADB) 80 else 28
            appendLog("Watching for $label...")
            repeat(maxPolls) { tick ->
                delay(1500)
                val match = usbManager.deviceList.values.firstOrNull { d ->
                    val m = AndroidUsbHelper.classify(d)
                    when (target) {
                        WatchTarget.DOWNLOAD_MODE -> m is SamsungUsbMode.DownloadMode
                        WatchTarget.FASTBOOT -> m is SamsungUsbMode.Fastboot
                        WatchTarget.RECOVERY_ADB -> m is SamsungUsbMode.RecoveryAdb
                    }
                }
                if (match != null) {
                    appendLog("Detected $label (0x${match.vendorId.toString(16)}:0x${match.productId.toString(16)})")
                    scanUsbDevices(autoTrigger = true, manual = false)
                    return@launch
                }
                if (tick % 3 == 2 && usbManager.deviceList.isEmpty() && uiState.value.shizukuState == ShizukuState.READY) {
                    runCatching { ShizukuUsbController.ensureHostAndSourceRole(usbManager) }
                }
            }
            if (target != WatchTarget.RECOVERY_ADB && uiState.value.pipelineStage != AutoPipelineStage.IDLE) {
                uiState.update {
                    it.copy(
                        pipelineStage = AutoPipelineStage.IDLE,
                        transferBanner = null,
                        pipelineMessage = "$label didn't reconnect over USB after 40s. Make sure your USB cable is seated firmly and Host + Charging is enabled.",
                        isWarningMessage = true,
                    )
                }
                OtgSessionService.stop(this@MainActivity)
            }
        }
    }

    private fun saveLastInspectedDevice(
        model: String,
        codename: String,
        bootloaderVersion: String,
        verifiedUnlocked: Boolean,
    ) {
        val prefs = applicationContext.getSharedPreferences("otg_verified_devices", Context.MODE_PRIVATE)
        val edit = prefs.edit()
            .putString("last_model", model.trim())
            .putString("last_codename", codename.trim().lowercase())
            .putString("last_bl", bootloaderVersion.trim())
        if (verifiedUnlocked) {
            val sig = "${model.trim().uppercase()}|${bootloaderVersion.trim().uppercase()}"
            edit.putString("last_unlocked_sig", sig)
        }
        edit.apply()
    }

    private fun isPreviouslyVerifiedUnlocked(model: String, bootloaderVersion: String): Boolean {
        val sig = "${model.trim().uppercase()}|${bootloaderVersion.trim().uppercase()}"
        val saved = applicationContext.getSharedPreferences("otg_verified_devices", Context.MODE_PRIVATE)
            .getString("last_unlocked_sig", null)
        return saved != null && (saved == sig || saved.startsWith("${model.trim().uppercase()}|"))
    }

    private fun lookupManualDownloadModeDevice(query: String) {
        val raw = query.trim()
        if (raw.isBlank()) return
        val lower = raw.lowercase()

        // 1. Check live 38-OEM / 370+ device global directory first (covers EVERY Android OEM worldwide!)
        val indexMatch = uiState.value.globalDeviceIndex.firstOrNull {
            it.codename.equals(raw, ignoreCase = true) ||
                it.name.equals(raw, ignoreCase = true) ||
                "${it.vendor} ${it.name}".equals(raw, ignoreCase = true)
        } ?: uiState.value.globalDeviceIndex.firstOrNull {
            "${it.vendor} ${it.name} ${it.codename}".lowercase().contains(lower)
        }

        val profile = if (indexMatch != null) {
            val isSamsung = indexMatch.vendor.equals("samsung", ignoreCase = true)
            val previouslyUnlocked = isPreviouslyVerifiedUnlocked(indexMatch.name, "")
            InspectedDeviceProfile(
                codename = indexMatch.codename.lowercase(),
                rawCodename = indexMatch.codename,
                model = indexMatch.name,
                manufacturer = indexMatch.vendor,
                brand = indexMatch.vendor,
                marketName = indexMatch.name,
                bootloaderVersion = "",
                androidRelease = "",
                salesCode = "",
                flashLocked = if (previouslyUnlocked) false else null,
                knoxWarrantyBit = null,
                batteryPercent = null,
                detectedAccountsCount = 0,
                hasDeviceOwner = false,
                isCustomOs = false,
                trebleEnabled = !isSamsung,
                deviceBanner = "manual::${indexMatch.codename}",
                inspectedViaAdb = previouslyUnlocked,
            )
        } else {
            val samsungResolved = DeviceRegistry.resolveSamsungQuery(raw)
            val isLikelySamsung = raw.uppercase().startsWith("SM-") ||
                uiState.value.modeLabel == "DOWNLOAD_MODE" ||
                (samsungResolved != null && samsungResolved.first.startsWith("SM-"))
            val (model, codename, vendor) = if (isLikelySamsung && samsungResolved != null) {
                Triple(samsungResolved.first, samsungResolved.second, "samsung")
            } else {
                val meta = DeviceRegistry.resolve(lower, raw)
                Triple(raw, meta.canonicalCodename, meta.vendor)
            }
            val previouslyUnlocked = isPreviouslyVerifiedUnlocked(model, "")
            InspectedDeviceProfile(
                codename = codename.lowercase(),
                rawCodename = raw.takeIf { !isLikelySamsung } ?: codename,
                model = model,
                manufacturer = vendor,
                brand = vendor,
                bootloaderVersion = "",
                androidRelease = "",
                salesCode = "",
                flashLocked = if (previouslyUnlocked) false else null,
                knoxWarrantyBit = null,
                batteryPercent = null,
                detectedAccountsCount = 0,
                hasDeviceOwner = false,
                isCustomOs = false,
                trebleEnabled = !isLikelySamsung,
                deviceBanner = "manual::$model",
                inspectedViaAdb = previouslyUnlocked,
            )
        }
        uiState.update {
            it.copy(
                inspectedDevice = profile,
                pipelineMessage = "Loaded compatible OS builds for ${profile.model} (${profile.rawCodename.ifBlank { profile.codename }})!",
                isWarningMessage = false,
            )
        }
        appendLog("Selected target manually: ${profile.manufacturer} ${profile.model} (${profile.rawCodename.ifBlank { profile.codename }})")
        fetchLiveCatalog(profile)
    }

    private fun runFastbootGetUnlockData() {
        val dev = activeDevice ?: run {
            uiState.update { it.copy(pipelineMessage = "Connect phone in Fastboot mode first.", isWarningMessage = true) }
            return
        }
        closeActiveTransport()
        activeJob?.cancel()
        activeJob = lifecycleScope.launch {
            uiState.update { it.copy(busy = true, pipelineMessage = "Reading Motorola unlock data over Fastboot...", isWarningMessage = false) }
            var openedToClose: AndroidUsbBulkTransport? = null
            try {
                val opened = AndroidUsbHelper.open(usbManager, dev)
                openedToClose = opened.transport
                activeTransport = opened.transport
                require(opened.mode is SamsungUsbMode.Fastboot) { "Phone must be in Fastboot mode." }
                val fb = FastbootClient(opened.transport, onInfo = { appendLog("Fastboot: $it") })
                val data = fb.oemGetUnlockData()
                uiState.update {
                    it.copy(
                        oemUnlockDataOutput = data,
                        pipelineMessage = "Motorola unlock data read! Paste it on Motorola's official Unlock Portal, then enter your unlock key below.",
                        isWarningMessage = false,
                    )
                }
                appendLog("oem get_unlock_data:\n$data")
            } catch (e: Exception) {
                uiState.update { it.copy(pipelineMessage = "Unlock data error: ${e.message}", isWarningMessage = true) }
            } finally {
                if (activeTransport === openedToClose) activeTransport = null
                openedToClose?.close()
                uiState.update { it.copy(busy = false) }
            }
        }
    }

    private fun runFastbootUnlockWithKey(key: String, isSonyHexKey: Boolean) {
        val dev = activeDevice ?: run {
            uiState.update { it.copy(pipelineMessage = "Connect phone in Fastboot mode first.", isWarningMessage = true) }
            return
        }
        closeActiveTransport()
        activeJob?.cancel()
        activeJob = lifecycleScope.launch {
            uiState.update { it.copy(busy = true, pipelineMessage = "Sending official OEM unlock key over Fastboot...", isWarningMessage = false) }
            var openedToClose: AndroidUsbBulkTransport? = null
            try {
                val opened = AndroidUsbHelper.open(usbManager, dev)
                openedToClose = opened.transport
                activeTransport = opened.transport
                require(opened.mode is SamsungUsbMode.Fastboot) { "Phone must be in Fastboot mode." }
                val fb = FastbootClient(opened.transport, onInfo = { appendLog("Fastboot: $it") })
                fb.oemUnlockWithKey(key, isSonyHexKey = isSonyHexKey)
                uiState.update {
                    it.copy(
                        inspectedDevice = it.inspectedDevice?.copy(flashLocked = false),
                        pipelineMessage = "✓ Unlock key accepted! Confirm on your phone screen if prompted — phone will factory reset unlocked.",
                        isWarningMessage = false,
                    )
                }
                appendLog("OEM unlock key accepted by bootloader.")
            } catch (e: Exception) {
                uiState.update { it.copy(pipelineMessage = "Unlock key error: ${e.message}", isWarningMessage = true) }
            } finally {
                if (activeTransport === openedToClose) activeTransport = null
                openedToClose?.close()
                uiState.update { it.copy(busy = false) }
            }
        }
    }

    /**
     * Queries Samsung Download Mode identity via pre-handshake DVIF ONLY — does NOT open or close
     * an Odin/LOKE session, leaving the bootloader session 100% virgin for flashing immediately!
     * Falls back cleanly to last verified device or cached OS filename on 2019 Exynos phones where DVIF is unsupported.
     */
    private fun probeDownloadModeDvifOnly() {
        closeActiveTransport()
        activeJob?.cancel()
        val runId = ++activeRunSeq
        activeJob = lifecycleScope.launch {
            uiState.update { it.copy(busy = true, pipelineMessage = "Identifying Samsung phone in Download Mode...", isWarningMessage = false) }
            var openedToClose: AndroidUsbBulkTransport? = null
            try {
                val dev = activeDevice ?: return@launch
                val opened = AndroidUsbHelper.open(usbManager, dev)
                openedToClose = opened.transport
                activeTransport = opened.transport
                val client = LokeReadOnlyClient(opened.transport, sessionSetupDelayMs = 0L)
                val dvif = client.queryDeviceInfoOptional()
                if (dvif != null && !dvif.model.isNullOrBlank()) {
                    val model = dvif.model!!
                    val bl = dvif.bootloaderVersion.orEmpty()
                    val inferredCode = DeviceRegistry.inferSamsungCodenameFromModel(model) ?: "unknown"
                    val previouslyUnlocked = isPreviouslyVerifiedUnlocked(model, bl)
                    val profile = InspectedDeviceProfile(
                        codename = inferredCode,
                        model = model,
                        manufacturer = "samsung",
                        brand = "samsung",
                        bootloaderVersion = bl,
                        androidRelease = if (bl.isNotBlank()) "12" else "",
                        salesCode = dvif.salesCode.orEmpty(),
                        flashLocked = if (previouslyUnlocked) false else null,
                        knoxWarrantyBit = null,
                        batteryPercent = null,
                        detectedAccountsCount = 0,
                        hasDeviceOwner = false,
                        isCustomOs = false,
                        deviceBanner = "dvif::$model",
                        inspectedViaAdb = previouslyUnlocked,
                    )
                    uiState.update {
                        it.copy(
                            dvifSummary = "$model · BL ${bl.ifBlank { "?" }}",
                            inspectedDevice = profile,
                            pipelineMessage = "Download Mode ready ($model)! Choose your OS below and tap Flash.",
                            isWarningMessage = false,
                        )
                    }
                    appendLog("DVIF pre-handshake identified $model ($inferredCode) BL=$bl CSC=${dvif.salesCode} previouslyUnlocked=$previouslyUnlocked")
                    if (inferredCode != "unknown") fetchLiveCatalog(profile)
                } else {
                    // Fallback 1: Last inspected Samsung phone remembered on this host
                    val prefs = applicationContext.getSharedPreferences("otg_verified_devices", Context.MODE_PRIVATE)
                    val lastModel = prefs.getString("last_model", null)
                    val lastCode = prefs.getString("last_codename", null)
                    val lastBl = prefs.getString("last_bl", "").orEmpty()
                    // Fallback 2: Infer Samsung codename from already-downloaded OS zip in user's Download Folder
                    val inferredFromCache = if (lastCode.isNullOrBlank()) {
                        ArtifactDownloader.findNewestCachedZip(applicationContext)?.let { zip ->
                            DeviceRegistry.inferSamsungFromFilename(zip.displayName)
                        }
                    } else null

                    val model = lastModel ?: inferredFromCache?.first
                    val codename = lastCode ?: inferredFromCache?.second
                    if (!model.isNullOrBlank() && !codename.isNullOrBlank()) {
                        val previouslyUnlocked = isPreviouslyVerifiedUnlocked(model, lastBl)
                        val profile = InspectedDeviceProfile(
                            codename = codename,
                            model = model,
                            manufacturer = "samsung",
                            brand = "samsung",
                            bootloaderVersion = lastBl,
                            androidRelease = if (lastBl.isNotBlank()) "12" else "",
                            salesCode = "",
                            flashLocked = if (previouslyUnlocked) false else null,
                            knoxWarrantyBit = null,
                            batteryPercent = null,
                            detectedAccountsCount = 0,
                            hasDeviceOwner = false,
                            isCustomOs = false,
                            deviceBanner = "download::$model",
                            inspectedViaAdb = previouslyUnlocked,
                        )
                        uiState.update {
                            it.copy(
                                inspectedDevice = profile,
                                pipelineMessage = "Download Mode ready ($model)! Choose your OS below and tap Flash.",
                                isWarningMessage = false,
                            )
                        }
                        appendLog("Download Mode matched $model ($codename) without burning Odin session (previouslyUnlocked=$previouslyUnlocked)")
                        fetchLiveCatalog(profile)
                    } else {
                        uiState.update {
                            it.copy(
                                pipelineMessage = "Download Mode connected! Enter your Samsung model (e.g. SM-G975F or S10+) in Step 2 below to load compatible OS builds.",
                                isWarningMessage = false,
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                appendLog("DVIF probe note: ${e.message}")
            } finally {
                if (activeTransport === openedToClose) activeTransport = null
                openedToClose?.close()
                if (activeRunSeq == runId) uiState.update { it.copy(busy = false) }
            }
        }
    }

    private fun runLokePitDump(rebootAfter: Boolean) {
        closeActiveTransport()
        activeJob?.cancel()
        val runId = ++activeRunSeq
        activeJob = lifecycleScope.launch {
            uiState.update {
                it.copy(
                    busy = true,
                    transferBanner = ActiveTransferBanner("Checking Download Mode...", "Reading phone model & partition table", indeterminate = true, cancellable = true),
                )
            }
            var openedToClose: AndroidUsbBulkTransport? = null
            try {
                val transport = if (uiState.value.demoMode) {
                    DemoHardware.createLokeTransport()
                } else {
                    val dev = activeDevice ?: error("No Download Mode phone connected.")
                    OtgSessionService.start(this@MainActivity, "Checking Download Mode")
                    val opened = AndroidUsbHelper.open(usbManager, dev)
                    openedToClose = opened.transport
                    activeTransport = opened.transport
                    opened.transport
                }

                val client = LokeReadOnlyClient(transport, sessionSetupDelayMs = if (uiState.value.demoMode) 0L else 3000L)
                val dvif = client.queryDeviceInfoOptional()
                if (dvif != null) {
                    uiState.update { it.copy(dvifSummary = "${dvif.model ?: "?"} · BL ${dvif.bootloaderVersion ?: "?"}") }
                    appendLog("DVIF: ${dvif.model} BL=${dvif.bootloaderVersion} CSC=${dvif.salesCode}")
                    if (uiState.value.catalogEntries.isEmpty() && !dvif.model.isNullOrBlank()) {
                        val inferredCode = DeviceRegistry.inferSamsungCodenameFromModel(dvif.model!!)
                        if (inferredCode != null) {
                            val partial = InspectedDeviceProfile(
                                codename = inferredCode,
                                model = dvif.model!!,
                                manufacturer = "samsung",
                                brand = "samsung",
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
                                inspectedViaAdb = false,
                            )
                            if (uiState.value.inspectedDevice == null) uiState.update { it.copy(inspectedDevice = partial) }
                            fetchLiveCatalog(partial)
                        }
                    }
                }
                client.handshake()
                val sess = client.beginSession()
                val dump = client.dumpPit()
                client.endSession(rebootAfter)
                uiState.update {
                    it.copy(
                        lokeVersion = sess.protocolVersion,
                        pitData = dump.parsed,
                        pipelineMessage = "Download Mode link VERIFIED (${dump.parsed.entries.size} partitions ready)! Pick an OS below to install.",
                        isWarningMessage = false,
                    )
                }
                appendLog("Verified Download Mode: Loke v${sess.protocolVersion}, ${dump.parsed.entries.size} PIT entries.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                appendLog("Download Mode error: ${e.message}")
                uiState.update { it.copy(pipelineMessage = "Download Mode check error: ${e.message}", isWarningMessage = true) }
            } finally {
                if (activeTransport === openedToClose) activeTransport = null
                openedToClose?.close()
                if (activeRunSeq == runId) {
                    OtgSessionService.stop(this@MainActivity)
                    uiState.update { it.copy(busy = false, transferBanner = null) }
                }
            }
        }
    }

    private fun runFastbootRecoveryFlash(chainSideloadWatch: Boolean) {
        val st = uiState.value
        val os = st.selectedOs ?: return
        val recPath = st.recoveryFilePath
        val recArt = os.recoveryArtifact
        if (recPath == null || recArt == null) {
            uiState.update { it.copy(pipelineMessage = "Download verified Recovery image first.", isWarningMessage = true) }
            return
        }
        closeActiveTransport()
        activeJob?.cancel()
        val runId = ++activeRunSeq
        activeJob = lifecycleScope.launch {
            uiState.update {
                it.copy(
                    busy = true,
                    transferBanner = ActiveTransferBanner("Flashing ${recArt.targetPartition} via Fastboot...", "Do not unplug USB cable", indeterminate = true, placement = BannerPlacement.STEP_3_FLASH_RECOVERY),
                )
            }
            var openedToClose: AndroidUsbBulkTransport? = null
            try {
                val imageBytes = ArtifactDownloader.readAllBytes(applicationContext, recPath)
                val dev = activeDevice ?: error("Phone must be in Fastboot mode.")
                OtgSessionService.start(this@MainActivity, "Flashing Recovery via Fastboot")
                val opened = AndroidUsbHelper.open(usbManager, dev)
                openedToClose = opened.transport
                activeTransport = opened.transport
                require(opened.mode is SamsungUsbMode.Fastboot) { "Phone must be in Fastboot mode." }

                val fb = FastbootClient(opened.transport, onInfo = { appendLog("Fastboot: $it") })
                // Flash required multi-partition boot-stack images FIRST (e.g. Pixel 6-9: boot + dtbo + vendor_kernel_boot before vendor_boot!)
                for (extra in os.additionalFlashArtifacts) {
                    val extraPath = st.extraFlashPaths[extra.targetPartition]
                        ?: ArtifactDownloader.findStoredArtifact(applicationContext, extra)?.locationId
                        ?: error("Missing required boot-stack image '${extra.filename}'. Tap Download & Install again.")
                    val extraBytes = ArtifactDownloader.readAllBytes(applicationContext, extraPath)
                    val extraEta = TransferEtaTracker(extraBytes.size.toLong())
                    val extraReport = fb.flashSafePartition(
                        partition = extra.targetPartition,
                        imageBytes = extraBytes,
                        expectedSha256Hex = extra.sha256Hex,
                    ) { prog ->
                        val stats = extraEta.update(prog.bytesSent, prog.totalBytes)
                        uiState.update {
                            it.copy(
                                transferBanner = ActiveTransferBanner(
                                    title = "Flashing boot-stack ${prog.partition} (${prog.stage})",
                                    subtitle = "Do not unplug USB cable",
                                    percent = stats.percent,
                                    speedLabel = stats.formatSpeed(),
                                    etaLabel = stats.formatEta(),
                                    placement = BannerPlacement.STEP_3_FLASH_RECOVERY,
                                ),
                            )
                        }
                    }
                    appendLog("Fastboot flashed boot-stack '${extraReport.partition}' (${extraReport.bytesWritten} B).")
                }
                val eta = TransferEtaTracker(imageBytes.size.toLong())
                val report = fb.flashSafePartition(
                    partition = recArt.targetPartition,
                    imageBytes = imageBytes,
                    expectedSha256Hex = recArt.sha256Hex,
                ) { prog ->
                    val stats = eta.update(prog.bytesSent, prog.totalBytes)
                    uiState.update {
                        it.copy(
                            transferBanner = ActiveTransferBanner(
                                title = "Flashing ${prog.partition} (${prog.stage})",
                                subtitle = "Do not unplug USB cable",
                                percent = stats.percent,
                                speedLabel = stats.formatSpeed(),
                                etaLabel = stats.formatEta(),
                                placement = BannerPlacement.STEP_3_FLASH_RECOVERY,
                            ),
                        )
                    }
                }
                appendLog("Fastboot flashed '${report.partition}' (${report.bytesWritten} B). Rebooting into Recovery...")
                fb.rebootRecovery()
                if (chainSideloadWatch) {
                    uiState.update {
                        it.copy(
                            pipelineStage = AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD,
                            pipelineMessage = "Recovery installed! On your target phone:\n1. Wait for Custom Recovery to load\n2. Tap Factory Reset -> Format data\n3. Tap Apply update -> Apply from ADB (OS installs automatically!)",
                            isWarningMessage = false,
                            transferBanner = ActiveTransferBanner("Waiting for Custom Recovery...", "Keep USB plugged in while Recovery loads (~10s)", indeterminate = true, cancellable = true, placement = BannerPlacement.STEP_4_SIDELOAD),
                        )
                    }
                    watchForUsbMode(WatchTarget.RECOVERY_ADB)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                appendLog("Fastboot flash error: ${e.message}")
                uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE, pipelineMessage = "Fastboot flash error: ${e.message}", isWarningMessage = true, transferBanner = null) }
            } finally {
                if (activeTransport === openedToClose) activeTransport = null
                openedToClose?.close()
                if (activeRunSeq == runId) {
                    val waiting = uiState.value.pipelineStage != AutoPipelineStage.IDLE
                    if (!waiting) OtgSessionService.stop(this@MainActivity)
                    uiState.update { it.copy(busy = false, transferBanner = if (waiting) it.transferBanner else null) }
                }
            }
        }
    }

    private fun runControlledRecoveryFlash(dryRun: Boolean, chainSideloadWatch: Boolean = false) {
        val st = uiState.value
        val os = st.selectedOs ?: return
        val recPath = st.recoveryFilePath
        val expectedSha = os.recoveryArtifact?.sha256Hex ?: st.recoverySha256
        if (recPath == null || expectedSha == null) {
            uiState.update { it.copy(pipelineMessage = "Tap 'Install' to download verified Recovery first.", isWarningMessage = true) }
            return
        }
        val meta = st.inspectedDevice?.let { d ->
            DeviceRegistry.resolve(d.codename, d.model, d.manufacturer, d.brand, d.marketName)
        }
        closeActiveTransport()
        activeJob?.cancel()
        val runId = ++activeRunSeq
        activeJob = lifecycleScope.launch {
            uiState.update {
                it.copy(
                    busy = true,
                    transferBanner = ActiveTransferBanner(if (dryRun) "Dry-Run Recovery Flash" else "Installing Recovery...", "Do not unplug USB cable", indeterminate = true, placement = BannerPlacement.STEP_3_FLASH_RECOVERY),
                )
            }
            var openedToClose: AndroidUsbBulkTransport? = null
            try {
                val imageBytes = ArtifactDownloader.readAllBytes(applicationContext, recPath)
                val transport = if (dryRun || st.demoMode) {
                    DemoHardware.createLokeTransport()
                } else {
                    val dev = activeDevice ?: error("Phone must be in Download Mode.")
                    OtgSessionService.start(this@MainActivity, "Installing Recovery")
                    val opened = AndroidUsbHelper.open(usbManager, dev)
                    require(opened.mode is SamsungUsbMode.DownloadMode) { "Phone must be in Download Mode." }
                    openedToClose = opened.transport
                    activeTransport = opened.transport
                    opened.transport
                }

                val writer = LokeControlledWriter(transport = transport, sessionSetupDelayMs = if (dryRun || st.demoMode) 0L else 3000L)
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
                                title = if (prog.dryRun) "[Dry-Run] Flashing Recovery" else "Flashing Recovery (${prog.sliceIndex}/${prog.totalSlices})",
                                subtitle = "Do not unplug USB cable",
                                percent = stats.percent,
                                speedLabel = stats.formatSpeed(),
                                etaLabel = stats.formatEta(),
                                placement = BannerPlacement.STEP_3_FLASH_RECOVERY,
                            ),
                        )
                    }
                }
                if (!dryRun && chainSideloadWatch) {
                    val gate = CompletableDeferred<RecoveryRebootAction>()
                    pendingRecoveryRebootGate = gate
                    appendLog("RECOVERY flash complete (${report.bytesWritten} B). Waiting for user to hold Recovery buttons in Step 4...")
                    uiState.update {
                        it.copy(
                            pipelineStage = AutoPipelineStage.WAITING_USER_HOLD_RECOVERY_REBOOT,
                            pipelineMessage = null,
                            isWarningMessage = false,
                            transferBanner = null,
                        )
                    }
                    val action = try {
                        gate.await()
                    } finally {
                        if (pendingRecoveryRebootGate === gate) pendingRecoveryRebootGate = null
                    }
                    when (action) {
                        RecoveryRebootAction.REBOOT_WHILE_HOLDING -> {
                            appendLog("Sending Odin endSession(reboot=true) while user holds Recovery buttons...")
                            runCatching { writer.endSession(rebootDevice = true) }
                                .onFailure { appendLog("Odin reboot note (device rebooting): ${it.message}") }
                            uiState.update {
                                it.copy(
                                    pipelineStage = AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD,
                                    pipelineMessage = null,
                                    isWarningMessage = false,
                                    transferBanner = ActiveTransferBanner(
                                        title = "Waiting for Custom Recovery...",
                                        subtitle = "Keep holding buttons ~12s past the warning screen until Custom Recovery opens!",
                                        indeterminate = true,
                                        cancellable = true,
                                        placement = BannerPlacement.STEP_4_SIDELOAD,
                                    ),
                                )
                            }
                            watchForUsbMode(WatchTarget.RECOVERY_ADB)
                        }
                        RecoveryRebootAction.CLOSE_FOR_MANUAL_RESET -> {
                            appendLog("Closing Odin cleanly with --no-reboot (0x67/0x00 only) for manual Vol Down + Power -> Recovery...")
                            runCatching { writer.endSession(rebootDevice = false) }
                                .onFailure { appendLog("Odin close note: ${it.message}") }
                            val combo = meta?.recoveryButtonCombo()
                                ?: "Hold Volume Down + Power until screen turns black, then immediately hold Volume Up + Bixby + Power"
                            uiState.update {
                                it.copy(
                                    pipelineStage = AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD,
                                    pipelineMessage = "Odin closed safely! Now on your target phone (keep USB plugged in): $combo until Custom Recovery opens!",
                                    isWarningMessage = false,
                                    transferBanner = ActiveTransferBanner(
                                        title = "Waiting for Custom Recovery...",
                                        subtitle = combo,
                                        indeterminate = true,
                                        cancellable = true,
                                        placement = BannerPlacement.STEP_4_SIDELOAD,
                                    ),
                                )
                            }
                            watchForUsbMode(WatchTarget.RECOVERY_ADB)
                        }
                        RecoveryRebootAction.CANCEL -> {
                            runCatching { writer.endSession(rebootDevice = false) }
                            uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE) }
                        }
                    }
                } else {
                    writer.endSession(rebootDevice = false)
                    appendLog("RECOVERY flash complete (${report.bytesWritten} B, dryRun=${report.dryRun}).")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                appendLog("Recovery flash error: ${e.message}")
                uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE, pipelineMessage = "Recovery flash error: ${e.message}", isWarningMessage = true, transferBanner = null) }
            } finally {
                if (activeTransport === openedToClose) activeTransport = null
                openedToClose?.close()
                if (activeRunSeq == runId) {
                    val waiting = uiState.value.pipelineStage != AutoPipelineStage.IDLE
                    if (!waiting) OtgSessionService.stop(this@MainActivity)
                    uiState.update { it.copy(busy = false, transferBanner = if (waiting) it.transferBanner else null) }
                }
            }
        }
    }

    private fun runOtgSideload(forGapps: Boolean = false) {
        val zipPath = if (forGapps) uiState.value.gappsFilePath else uiState.value.otaZipFilePath
        if (zipPath == null) {
            uiState.update {
                it.copy(
                    sideloadErrorBanner = if (forGapps) "Download Google Apps (MindTheGapps) first in Step 2." else "Download the OS file first.",
                )
            }
            return
        }
        val streamLabel = if (forGapps) "Google Apps (MindTheGapps)" else (uiState.value.selectedOs?.provider ?: "OS")
        closeActiveTransport()
        activeJob?.cancel()
        val runId = ++activeRunSeq
        activeJob = lifecycleScope.launch {
            uiState.update {
                it.copy(
                    busy = true,
                    sideloadErrorBanner = null,
                    transferBanner = ActiveTransferBanner(
                        title = "Connecting to Custom Recovery ($streamLabel)...",
                        subtitle = "Make sure target phone is in Apply update -> Apply from ADB",
                        indeterminate = true,
                        cancellable = true,
                        placement = BannerPlacement.STEP_4_SIDELOAD,
                    ),
                )
            }
            var openedToClose: AndroidUsbBulkTransport? = null
            try {
                val dev = activeDevice ?: error("Connect target phone in Recovery -> Apply update -> Apply from ADB.")
                val opened = AndroidUsbHelper.open(usbManager, dev)
                openedToClose = opened.transport
                activeTransport = opened.transport
                require(opened.mode is SamsungUsbMode.RecoveryAdb || opened.mode is SamsungUsbMode.Adb) {
                    "Phone must be in Custom Recovery (Apply from ADB)."
                }
                val reader = withContext(Dispatchers.IO) { ArtifactDownloader.openRandomAccessReader(applicationContext, zipPath) }
                OtgSessionService.start(this@MainActivity, "Installing $streamLabel")
                val client = AdbSideloadClient(
                    transport = opened.transport,
                    signToken = { AdbRsaSigner.signToken(applicationContext, it) },
                    getPublicKeyBytes = { AdbRsaSigner.publicKeyBytes(applicationContext) },
                    onStatus = { appendLog("Sideload ($streamLabel): $it") },
                )
                val eta = TransferEtaTracker(reader.sizeBytes)
                try {
                    val result = client.sideload(
                        fileSize = reader.sizeBytes,
                        readSlice = { offset, len ->
                            withContext(Dispatchers.IO) { reader.readSlice(offset, len) }
                        },
                        onProgress = { prog ->
                            val stats = eta.update(prog.bytesServed, prog.totalBytes)
                            uiState.update {
                                it.copy(
                                    transferBanner = ActiveTransferBanner(
                                        title = "Installing $streamLabel (${stats.percent}%)",
                                        subtitle = if (forGapps) {
                                            "If target asks 'Signature verification failed — Install anyway?', tap YES!"
                                        } else {
                                            "Do NOT unplug USB cable — target may pause 2–4 min at 47% verifying"
                                        },
                                        percent = stats.percent,
                                        speedLabel = stats.formatSpeed(),
                                        etaLabel = stats.formatEta(),
                                        placement = BannerPlacement.STEP_4_SIDELOAD,
                                    ),
                                )
                            }
                        },
                    )
                    val succeeded = result.outcome == SideloadOutcome.AWAITING_VISUAL_STATUS_0
                    val nextNeedsGapps = !forGapps && succeeded && uiState.value.includeGapps && uiState.value.gappsFilePath != null
                    uiState.update {
                        it.copy(
                            pipelineStage = if (succeeded && !nextNeedsGapps) AutoPipelineStage.IDLE else AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD,
                            osSideloadCompletedForGapps = nextNeedsGapps,
                            sideloadErrorBanner = if (succeeded) null else result.message,
                            pipelineMessage = null,
                            installCompletedOsTitle = when {
                                !succeeded || nextNeedsGapps -> it.installCompletedOsTitle
                                forGapps -> "${it.selectedOs?.title ?: "Custom OS"} + Google Apps (MindTheGapps)"
                                else -> it.selectedOs?.title ?: "your new OS"
                            },
                            isWarningMessage = false,
                        )
                    }
                    appendLog("Sideload ($streamLabel) done (${result.outcome}): ${result.message}")
                } finally {
                    runCatching { reader.close() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                appendLog("Sideload ($streamLabel) error: ${e.message}")
                val raw = e.message.orEmpty()
                val friendly = if (raw.contains("timed out", ignoreCase = true) || raw.contains("AUTH", ignoreCase = true)) {
                    "Target phone is not in 'Apply from ADB' mode yet. On your target phone tap: Apply update -> Apply from ADB (wait until the bottom says 'Now send the package...'), then tap Install again!"
                } else {
                    "Install stream error: $raw"
                }
                uiState.update { it.copy(sideloadErrorBanner = friendly) }
            } finally {
                if (activeTransport === openedToClose) activeTransport = null
                openedToClose?.close()
                if (activeRunSeq == runId) {
                    OtgSessionService.stop(this@MainActivity)
                    uiState.update { it.copy(busy = false, transferBanner = null) }
                }
            }
        }
    }

    private fun openExternalUrl(url: String) {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            appendLog("Could not open link $url: ${it.message}")
        }
    }

    companion object {
        private const val ACTION_USB_PERMISSION = "dev.muhibkarim.samsungotg.app.USB_PERMISSION"
    }
}
