package dev.muhibkarim.samsungotg.app.ui

import android.app.PendingIntent
import android.content.*
import android.content.pm.PackageManager
import android.hardware.usb.*
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.*
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import dev.muhibkarim.samsungotg.app.BuildConfig
import dev.muhibkarim.samsungotg.app.download.*
import dev.muhibkarim.samsungotg.app.service.OtgSessionService
import dev.muhibkarim.samsungotg.app.update.InAppUpdater
import dev.muhibkarim.samsungotg.app.usb.*
import dev.muhibkarim.samsungotg.catalog.*
import dev.muhibkarim.samsungotg.loke.*
import dev.muhibkarim.samsungotg.modeswitcher.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import rikka.shizuku.Shizuku
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.*

enum class AutoPipelineStage {
    IDLE, AUTO_CHECK_WAITING_DOWNLOAD_MODE, AUTO_FLASH_WAITING_DOWNLOAD_MODE,
    WAITING_USER_HOLD_RECOVERY_REBOOT, AUTO_FLASH_WAITING_FASTBOOT,
    AUTO_UNLOCK_WAITING_FASTBOOT, AUTO_FLASH_WAITING_RECOVERY_SIDELOAD,
}

enum class BannerPlacement { TOP_UPDATE, STEP_1_PHONE, STEP_2_DOWNLOAD, STEP_3_FLASH_RECOVERY, STEP_4_SIDELOAD }
enum class ActiveTab { FLASHER, EXPLORER }
enum class DemoPreset { PIXEL_8, SAMSUNG_S10_PLUS }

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
    val activeTab: ActiveTab = ActiveTab.FLASHER,
    val demoMode: Boolean = false,
    val demoPreset: DemoPreset? = null,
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
    val edgeStats: EdgeIndexStats? = null,
    val globalIndexLoading: Boolean = true,
    val globalIndexError: String? = null,
    val oemUnlockDataOutput: String? = null,
    val catalogLoading: Boolean = false,
    val catalogError: String? = null,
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
    val selectedOs: OsCatalogEntry? get() = catalogEntries.firstOrNull { it.id == selectedOsId }
}

internal data class FlasherActions(
    val onScanUsb: () -> Unit,
    val onCancelActive: () -> Unit,
    val onBannerSecondaryAction: () -> Unit,
    val onRetryInspect: () -> Unit,
    val onDirectDownloadMode: () -> Unit,
    val onEnableAutoUsb: () -> Unit,
    val onOpenUsbSettings: () -> Unit,
    val onInstallAppUpdate: () -> Unit,
    val onPrepareUnlock: () -> Unit,
    val onGetMotoUnlockData: () -> Unit,
    val onUnlockWithKey: (String, Boolean) -> Unit,
    val onPreDownloadOs: () -> Unit,
    val onTriggerRecoveryReboot: () -> Unit,
    val onCloseOdinForManualRecovery: () -> Unit,
    val onChooseDownloadFolder: () -> Unit,
    val onResetDownloadFolder: () -> Unit,
    val onDeleteOsDownloads: (OsCatalogEntry) -> Unit,
    val onClearAllDownloads: () -> Unit,
    val onDismissInstallComplete: () -> Unit,
    val onSelectTab: (ActiveTab) -> Unit,
    val onRetryGlobalIndex: () -> Unit,
    val onSelectExplorerDevice: (GlobalDeviceIndexEntry) -> Unit,
    val onClearManualDevice: () -> Unit,
    val onRetryCatalog: () -> Unit,
    val onManualDeviceLookup: (String) -> Unit,
    val onConfirmAndInstall: () -> Unit,
    val onSelectOs: (OsCatalogEntry) -> Unit,
    val onSetIncludeGapps: (Boolean) -> Unit,
    val onAddGappsOnly: () -> Unit,
    val onUpdateVisual: ((VisualConfirmations) -> VisualConfirmations) -> Unit,
    val onToggleAdvanced: () -> Unit,
    val onStartDemo: () -> Unit,
    val onStartDemoPreset: (DemoPreset) -> Unit,
    val onExitDemo: () -> Unit,
    val onReadOnlyPitTest: () -> Unit,
    val onFlashRecoveryDryRun: () -> Unit,
    val onRunSideload: () -> Unit,
    val onRunGappsSideload: () -> Unit,
    val onOpenUrl: (String) -> Unit,
    val onClearLog: () -> Unit,
)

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
        codename = "beyond2lte", model = "SM-G975F", manufacturer = "samsung", brand = "samsung",
        bootloaderVersion = "G975FXXSGHWC1", androidRelease = "12", salesCode = "XSA",
        flashLocked = false, knoxWarrantyBit = 0, batteryPercent = 82,
        deviceBanner = "device::ro.product.name=beyond2ltexx",
    )

    val demoPixel8Profile = InspectedDeviceProfile(
        codename = "shiba", rawCodename = "shiba", model = "Pixel 8", manufacturer = "Google", brand = "google",
        marketName = "Pixel 8", bootloaderVersion = "ripcurrent-15.0", androidRelease = "15", salesCode = "",
        flashLocked = false, knoxWarrantyBit = null, batteryPercent = 84, isAbDevice = true, trebleEnabled = true,
        deviceBanner = "fastboot::shiba", inspectedViaAdb = true,
    )

    val fallbackPixel8Catalog = listOf(
        OsCatalogEntry(
            id = "lineage-shiba-23.2-2026-12-05", provider = "LineageOS", title = "LineageOS 23.2 (Official)",
            version = "23.2", androidVersion = 16, releaseDate = "2026-12-05", codename = "shiba", tier = OsTier.TIER_1_VERIFIED,
            summary = "Clean, fast AOSP Android 16 for Google Pixel 8 with SHA-256 verified vendor_boot & OS zip.",
            recoveryArtifact = OsArtifact(ArtifactRole.RECOVERY_IMAGE, "vendor_boot.img", "https://mirrorbits.lineageos.org/full/shiba/20261205/vendor_boot.img", 67_108_864L, null, "vendor_boot"),
            otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, "lineage-23.2-20261205-nightly-shiba-signed.zip", "https://mirrorbits.lineageos.org/full/shiba/20261205/lineage-23.2-20261205-nightly-shiba-signed.zip", 1_350_000_000L, null),
            requiresAndroid12Baseline = false,
        ),
        OsCatalogEntry(
            id = "grapheneos-shiba-2026120100", provider = "GrapheneOS", title = "GrapheneOS 2026120100 (Official Stable · Pixel Only)",
            version = "2026120100", androidVersion = 16, releaseDate = "2026-12-01", codename = "shiba", tier = OsTier.TIER_1_VERIFIED,
            summary = "Hardened privacy & security Android for Google Pixel with Sandboxed Google Play and full bootloader re-lock support.",
            otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, "shiba-ota_update-2026120100.zip", "https://releases.grapheneos.org/shiba-ota_update-2026120100.zip", 1_800_000_000L, null),
            requiresAndroid12Baseline = false, gappsPolicy = GappsPolicy.SANDBOXED_GPLAY,
            officialGuideUrl = "https://grapheneos.org/install/web",
        ),
    )

    val fallbackDemoCatalog = listOf(
        OsCatalogEntry(
            id = "lineage-beyond2lte-23.2-2026-12-05", provider = "LineageOS", title = "LineageOS 23.2 (Official)",
            version = "23.2", androidVersion = 16, releaseDate = "2026-12-05", codename = "beyond2lte", tier = OsTier.TIER_1_VERIFIED,
            summary = "Clean, fast Android 16 with official SHA-256 verified recovery & OS zip.",
            recoveryArtifact = OsArtifact(ArtifactRole.RECOVERY_IMAGE, "recovery.img", "https://mirrorbits.lineageos.org/full/beyond2lte/20261205/recovery.img", 67_633_152L, "0480749eb9ac24e7000000000000000000000000000000000000000000000000"),
            otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, "lineage-23.2-20261205-nightly-beyond2lte-signed.zip", "https://mirrorbits.lineageos.org/full/beyond2lte/20261205/lineage-23.2-20261205-nightly-beyond2lte-signed.zip", 1_174_840_699L, "1e638946aadfe5e4000000000000000000000000000000000000000000000000"),
        ),
        OsCatalogEntry(
            id = "eos-beyond2lte-4.5.1-a15-2026-11-18", provider = "/e/OS", title = "/e/OS 4.5.1 (Android 15 · community)",
            version = "4.5.1-a15", androidVersion = 15, releaseDate = "2026-11-18", codename = "beyond2lte", tier = OsTier.TIER_1_VERIFIED,
            summary = "Privacy-first de-Googled Android 15 with MicroG built-in.", gappsPolicy = GappsPolicy.BUILT_IN_MICROG,
            recoveryArtifact = OsArtifact(ArtifactRole.RECOVERY_IMAGE, "recovery-e-4.5.1-a15-20261118716003-community-beyond2lte.img", "https://images.ecloud.global/community/beyond2lte/recovery-e-4.5.1-a15-20261118716003-community-beyond2lte.img", 67_633_152L, "5738ceb760548e7b000000000000000000000000000000000000000000000000"),
            otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, "e-4.5.1-a15-20261118716003-community-beyond2lte.zip", "https://images.ecloud.global/community/beyond2lte/e-4.5.1-a15-20261118716003-community-beyond2lte.zip", 1_550_000_000L, "d4bed38d7253ecdc000000000000000000000000000000000000000000000000"),
        ),
    )

    fun createLokeTransport(): UsbBulkTransport {
        val pit = PitCodec.buildSyntheticPit(s10PlusEntries)
        val q = ArrayDeque<ByteArray>()
        fun resp(t: Int, v: Int) = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(0, t).putInt(4, v).array()
        return object : UsbBulkTransport {
            override val requiresControlZlp = true
            override suspend fun bulkOut(data: ByteArray, timeoutMs: Int): Int {
                if (data.contentEquals(LokePackets.DVIF_REQUEST)) { q.add("@#MODEL=SM-G975F;VER=G975FXXSGHWC1;SALES=XSA;CAPA=512;".toByteArray(Charsets.US_ASCII)); return data.size }
                if (data.contentEquals(LokePackets.HANDSHAKE_REQUEST)) { q.add(LokePackets.HANDSHAKE_EXPECTED); return 4 }
                val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
                when (val ctrl = bb.getInt(0)) {
                    LokePackets.CONTROL_TYPE_SESSION -> q.add(resp(ctrl, 0x00038000))
                    LokePackets.CONTROL_TYPE_PIT_FILE -> when (bb.getInt(4)) {
                        LokePackets.PIT_REQ_DUMP -> q.add(resp(ctrl, pit.size))
                        LokePackets.PIT_REQ_PART -> {
                            val s = bb.getInt(8) * LokePackets.PIT_CHUNK_SIZE
                            q.add(pit.copyOfRange(s, minOf(s + LokePackets.PIT_CHUNK_SIZE, pit.size)))
                        }
                        LokePackets.PIT_REQ_END_TRANSFER -> q.add(resp(ctrl, 0))
                    }
                    LokePackets.CONTROL_TYPE_END_SESSION -> q.add(resp(ctrl, 0))
                }
                return data.size
            }
            override suspend fun bulkIn(length: Int, timeoutMs: Int) = q.removeFirst()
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
    @Volatile private var activeTransport: AndroidUsbBulkTransport? = null
    private var activeRunSeq = 0L
    private var activeJob: Job? = null
    private var watchJob: Job? = null
    private var idleScanJob: Job? = null
    private enum class RecoveryRebootAction { REBOOT_WHILE_HOLDING, CLOSE_FOR_MANUAL_RESET, CANCEL }
    private enum class WatchTarget { DOWNLOAD_MODE, FASTBOOT, RECOVERY_ADB }
    @Volatile private var pendingRecoveryRebootGate: CompletableDeferred<RecoveryRebootAction>? = null
    private var lastAutoRoleSwitchMs = 0L
    private var lastAutoUpdateCheckMs = 0L
    private var pendingUpdateApkPath: String? = null
    private var lastCatalogProfile: InspectedDeviceProfile? = null

    private val pickDownloadFolderLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            ArtifactDownloader.setCustomDownloadTreeUri(applicationContext, uri)
            val label = ArtifactDownloader.downloadFolderLabel(applicationContext)
            appendLog("Download folder set to: $label")
            setMsg("Downloads will now be saved to: $label")
            refreshStorageOverview()
            uiState.value.selectedOs?.let { checkCachedArtifacts(it) }
        }
    }

    private val shizukuBinderReceived = Shizuku.OnBinderReceivedListener { refreshShizukuState(true) }
    private val shizukuBinderDead = Shizuku.OnBinderDeadListener { refreshShizukuState(false) }
    private val shizukuPermResult = Shizuku.OnRequestPermissionResultListener { code, res ->
        if (code == ShizukuUsbController.REQUEST_CODE) {
            val ok = res == PackageManager.PERMISSION_GRANTED
            refreshShizukuState(false)
            appendLog(if (ok) "Shizuku granted — Auto USB Host mode enabled!" else "Shizuku permission denied.")
            if (ok) tryAutoSwitchUsbHost(manual = true)
        }
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    val dev: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                    else @Suppress("DEPRECATION") intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    permissionRequestedFor = null
                    if (granted && dev != null) {
                        activeDevice = dev; updateDeviceState(dev)
                        appendLog("USB permission granted: ${dev.productName ?: dev.deviceName} (${dev.vidPid()})")
                        onUsbAuthorized(dev)
                    } else {
                        appendLog("USB permission denied.")
                        setMsg("USB permission was denied. Tap Scan and approve the USB popup.", warn = true)
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    permissionRequestedFor = null; attemptedAutoInspectDeviceName = null
                    scanUsbDevices(autoTrigger = true)
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    activeDevice = null; attemptedAutoInspectDeviceName = null; permissionRequestedFor = null
                    if (uiState.value.pipelineStage == AutoPipelineStage.IDLE) { activeRunSeq++; closeActiveTransport(); activeJob?.cancel() }
                    uiState.update {
                        val idle = it.pipelineStage == AutoPipelineStage.IDLE
                        it.copy(
                            busy = if (idle) false else it.busy,
                            transferBanner = if (idle) null else it.transferBanner,
                            isSamsungConnected = false, demoMode = false, modeLabel = "DISCONNECTED",
                            deviceSummary = "Phone unplugged — plug it back in whenever ready.",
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
            isAppearanceLightStatusBars = true; isAppearanceLightNavigationBars = true
        }
        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
        refreshHostTelemetry(); refreshStorageOverview()
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(shizukuBinderReceived)
            Shizuku.addBinderDeadListener(shizukuBinderDead)
            Shizuku.addRequestPermissionResultListener(shizukuPermResult)
        }
        refreshShizukuState(false)
        ContextCompat.registerReceiver(this, usbReceiver, IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION); addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }, ContextCompat.RECEIVER_EXPORTED)

        val actions = FlasherActions(
            onScanUsb = { if (uiState.value.shizukuState == ShizukuState.READY && usbManager.deviceList.isEmpty()) tryAutoSwitchUsbHost(true) else scanUsbDevices(true, true) },
            onCancelActive = ::cancelActiveOperation,
            onBannerSecondaryAction = { runOneTapAutoCheck(skipAdbInspect = true) },
            onRetryInspect = { inspectDeviceAndLoadCatalog() },
            onDirectDownloadMode = { runOneTapAutoCheck(skipAdbInspect = true) },
            onEnableAutoUsb = { if (uiState.value.shizukuState == ShizukuState.NEEDS_PERMISSION) ShizukuUsbController.requestPermission() else tryAutoSwitchUsbHost(true) },
            onOpenUsbSettings = { ShizukuUsbController.openUsbSettings(this) },
            onInstallAppUpdate = { uiState.value.availableUpdate?.let(::downloadAndInstallAppUpdate) },
            onPrepareUnlock = ::prepareBootloaderUnlock,
            onGetMotoUnlockData = ::runFastbootGetUnlockData,
            onUnlockWithKey = ::runFastbootUnlockWithKey,
            onPreDownloadOs = { runOneTapDownloadAndFlash(downloadOnly = true) },
            onTriggerRecoveryReboot = { triggerPendingRecoveryReboot(false) },
            onCloseOdinForManualRecovery = { triggerPendingRecoveryReboot(true) },
            onChooseDownloadFolder = { pickDownloadFolderLauncher.launch(null) },
            onResetDownloadFolder = ::resetDownloadFolder,
            onDeleteOsDownloads = ::deleteOsDownloads,
            onClearAllDownloads = ::clearAllDownloads,
            onDismissInstallComplete = { uiState.update { it.copy(installCompletedOsTitle = null) } },
            onSelectTab = { tab -> uiState.update { it.copy(activeTab = tab) } },
            onRetryGlobalIndex = ::loadGlobalDeviceDirectory,
            onSelectExplorerDevice = ::selectExplorerDevice,
            onClearManualDevice = ::clearManualDevice,
            onRetryCatalog = ::retryCatalogLookup,
            onManualDeviceLookup = ::lookupManualDownloadModeDevice,
            onConfirmAndInstall = {
                uiState.update { it.copy(visualConfirmations = it.visualConfirmations.copy(confirmedKnoxAndWipeConsent = true)) }
                runOneTapDownloadAndFlash(downloadOnly = false)
            },
            onSelectOs = ::selectOs,
            onSetIncludeGapps = ::setIncludeGapps,
            onAddGappsOnly = ::runAddGappsOnly,
            onUpdateVisual = { fn -> uiState.update { it.copy(visualConfirmations = fn(it.visualConfirmations)) } },
            onToggleAdvanced = { uiState.update { it.copy(showAdvanced = !it.showAdvanced) } },
            onStartDemo = { startDemo(DemoPreset.SAMSUNG_S10_PLUS) },
            onStartDemoPreset = ::startDemo,
            onExitDemo = ::exitDemo,
            onReadOnlyPitTest = { runLokePitDump(rebootAfter = false) },
            onFlashRecoveryDryRun = { runControlledRecoveryFlash(dryRun = true) },
            onRunSideload = { runOtgSideload(forGapps = false) },
            onRunGappsSideload = { runOtgSideload(forGapps = true) },
            onOpenUrl = ::openExternalUrl,
            onClearLog = { uiState.update { it.copy(logs = emptyList()) } },
        )
        setContent {
            val darkTheme = isSystemInDarkTheme()
            SideEffect {
                val barColor = if (darkTheme) Color(0xFF0B0C0E) else Color(0xFFF3F5F8)
                @Suppress("DEPRECATION")
                window.statusBarColor = barColor.toArgb()
                @Suppress("DEPRECATION")
                window.navigationBarColor = barColor.toArgb()
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !darkTheme
                    isAppearanceLightNavigationBars = !darkTheme
                }
            }
            val colorScheme = if (darkTheme) {
                darkColorScheme(
                    primary = Color(0xFF3B82F6),
                    onPrimary = Color.White,
                    background = Color(0xFF0B0C0E),
                    onBackground = Color(0xFFF2F4F7),
                    surface = Color(0xFF131519),
                    onSurface = Color(0xFFF2F4F7),
                    surfaceVariant = Color(0xFF1A1D23),
                    onSurfaceVariant = Color(0xFF9DA5B4),
                    outline = Color(0xFF363C49),
                )
            } else {
                lightColorScheme(primary = Color(0xFF0B5FFF))
            }
            MaterialTheme(colorScheme = colorScheme) {
                val state by uiState.collectAsState()
                UniversalFlasherScreen(state, actions, darkTheme = darkTheme)
            }
        }
        checkForAppUpdateSilently(force = true)
        loadGlobalDeviceDirectory()
    }

    private fun isNetworkAvailable(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun loadGlobalDeviceDirectory() {
        lifecycleScope.launch {
            uiState.update { it.copy(globalIndexLoading = true, globalIndexError = null) }
            if (!isNetworkAvailable()) {
                uiState.update {
                    it.copy(
                        globalIndexLoading = false,
                        globalIndexError = "No internet connection (Offline). Check Wi-Fi or mobile data and tap Retry to load the Device Explorer catalog.",
                    )
                }
                return@launch
            }
            runCatching { catalogClient.fetchGlobalDeviceDirectoryWithStats() }
                .onSuccess { (idx, stats) ->
                    if (idx.isNotEmpty()) {
                        uiState.update { it.copy(globalDeviceIndex = idx, edgeStats = stats, globalIndexLoading = false, globalIndexError = null) }
                        appendLog("Loaded Sharded Edge Catalog: ${idx.size} devices across ${stats?.oems ?: idx.map { it.vendor }.distinct().size} OEMs (${stats?.ecosystems ?: 15} OS ecosystems).")
                    } else {
                        uiState.update {
                            it.copy(
                                globalIndexLoading = false,
                                globalIndexError = "Network error while loading the Device Explorer catalog. Check your internet connection and tap Retry.",
                            )
                        }
                    }
                }
                .onFailure { e ->
                    uiState.update {
                        it.copy(
                            globalIndexLoading = false,
                            globalIndexError = "Network error while loading catalog (${e.message ?: "offline"}). Check your connection and tap Retry.",
                        )
                    }
                }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); setIntent(intent); permissionRequestedFor = null; scanUsbDevices(true)
    }

    override fun onResume() {
        super.onResume(); refreshShizukuState(true); checkForAppUpdateSilently(false)
        pendingUpdateApkPath?.let { path ->
            val f = File(path)
            if (f.exists() && InAppUpdater.canRequestPackageInstalls(this)) { pendingUpdateApkPath = null; runCatching { InAppUpdater.launchInstaller(this, f) } }
        }
        scanUsbDevices(true); startIdleUsbPolling()
    }

    override fun onPause() { idleScanJob?.cancel(); super.onPause() }

    override fun onDestroy() {
        idleScanJob?.cancel(); watchJob?.cancel(); closeActiveTransport(); activeJob?.cancel()
        runCatching {
            Shizuku.removeBinderReceivedListener(shizukuBinderReceived)
            Shizuku.removeBinderDeadListener(shizukuBinderDead)
            Shizuku.removeRequestPermissionResultListener(shizukuPermResult)
        }
        runCatching { unregisterReceiver(usbReceiver) }
        OtgSessionService.stop(this); super.onDestroy()
    }

    // ---- Shared orchestration & USB helpers ----
    private fun UsbDevice.vidPid() = "0x${vendorId.toString(16)}:0x${productId.toString(16)}"
    private fun setMsg(msg: String?, warn: Boolean = false) = uiState.update { it.copy(pipelineMessage = msg, isWarningMessage = warn) }
    private fun closeActiveTransport() { val t = activeTransport; activeTransport = null; runCatching { t?.close() } }
    private fun resolveMeta(d: InspectedDeviceProfile) = DeviceRegistry.resolve(d.codename, d.model, d.manufacturer, d.brand, d.marketName)

    private fun launchOp(
        stopServiceOnDone: Boolean = false,
        keepWaitingBanner: Boolean = false,
        onError: (Exception) -> Unit = { e -> appendLog("Error: ${e.message}"); setMsg(e.message, warn = true) },
        block: suspend CoroutineScope.() -> Unit,
    ) {
        closeActiveTransport(); activeJob?.cancel()
        val runId = ++activeRunSeq
        activeJob = lifecycleScope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { onError(e) }
            finally {
                if (activeRunSeq == runId) {
                    val waiting = keepWaitingBanner && uiState.value.pipelineStage != AutoPipelineStage.IDLE
                    if (stopServiceOnDone && !waiting) OtgSessionService.stop(this@MainActivity)
                    uiState.update { it.copy(busy = false, transferBanner = if (waiting) it.transferBanner else null) }
                }
            }
        }
    }

    private suspend inline fun <T> withUsb(dev: UsbDevice, crossinline block: suspend (OpenedAndroidUsb) -> T): T {
        val opened = AndroidUsbHelper.open(usbManager, dev)
        activeTransport = opened.transport
        return try { block(opened) } finally { if (activeTransport === opened.transport) activeTransport = null; opened.transport.close() }
    }

    private suspend fun adbReboot(dev: UsbDevice, target: RebootTarget, tag: String, timeoutMs: Int = 10_000) = withUsb(dev) { opened ->
        AdbRebootClient(opened.transport, { AdbRsaSigner.signToken(applicationContext, it) }, { AdbRsaSigner.publicKeyBytes(applicationContext) }, { appendLog("$tag: $it") }, timeoutMs).reboot(target)
    }

    private suspend fun rebootSamsungToDownload(dev: UsbDevice, skipAdb: Boolean) {
        val mode = AndroidUsbHelper.classify(dev)
        if (!skipAdb && mode is SamsungUsbMode.Adb) {
            val ok = runCatching { adbReboot(dev, RebootTarget.DOWNLOAD, "Reboot ADB"); appendLog("ADB reboot:download sent."); true }
                .onFailure { appendLog("ADB reboot skipped (${it.message}) — trying zero-popup Samsung AT command...") }.getOrDefault(false)
            if (ok) return
        }
        val cdc = AndroidUsbHelper.openCdcDataInterface(usbManager, dev) ?: error("Could not reboot target phone into Download Mode over USB.")
        activeTransport = cdc.transport
        try {
            runCatching { cdc.transport.bulkOut(SamsungAtProbe.buildCommand("AT"), 1000) }
            delay(120)
            cdc.transport.bulkOut(SamsungAtProbe.buildRebootDownloadCommand(), 2000)
            appendLog("Sent zero-popup Samsung AT+SUDDLMOD=0,0 command.")
        } finally { if (activeTransport === cdc.transport) activeTransport = null; cdc.transport.close() }
    }

    private suspend fun downloadVerified(art: OsArtifact, label: String, verifyLabel: String): VerifiedArtifactFile {
        val eta = TransferEtaTracker(art.sizeBytes.coerceAtLeast(1L))
        val verified = ArtifactDownloader.downloadAndVerify(applicationContext, art, onMirrorLog = ::appendLog) { p ->
            val st = eta.update(p.bytesDownloaded, p.totalBytes)
            uiState.update {
                it.copy(transferBanner = ActiveTransferBanner(
                    title = if (p.verifyingSha256) verifyLabel else label,
                    subtitle = p.activeMirrorHost?.let { h -> "Mirror: $h" },
                    percent = st.percent, speedLabel = st.formatSpeed(),
                    etaLabel = if (p.verifyingSha256) "checking..." else st.formatEta(),
                    indeterminate = p.verifyingSha256, cancellable = true, placement = BannerPlacement.STEP_2_DOWNLOAD,
                ))
            }
        }
        appendLog("Verified ${art.filename} (${verified.sha256Hex.take(12)}...)")
        refreshStorageOverview()
        return verified
    }

    private suspend fun flashFastbootPart(fb: FastbootClient, partition: String, bytes: ByteArray, sha: String?, prefix: String) {
        val eta = TransferEtaTracker(bytes.size.toLong())
        val r = fb.flashSafePartition(partition, bytes, sha) { p ->
            val st = eta.update(p.bytesSent, p.totalBytes)
            uiState.update {
                it.copy(transferBanner = ActiveTransferBanner(
                    title = "$prefix ${p.partition} (${p.stage})", subtitle = "Do not unplug USB cable",
                    percent = st.percent, speedLabel = st.formatSpeed(), etaLabel = st.formatEta(),
                    placement = BannerPlacement.STEP_3_FLASH_RECOVERY,
                ))
            }
        }
        appendLog("Fastboot flashed '${r.partition}' (${r.bytesWritten} B).")
    }

    // ---- Shizuku, updates, storage, telemetry & logs ----
    private fun refreshShizukuState(autoSwitchIfDisconnected: Boolean) {
        val st = ShizukuUsbController.getState()
        uiState.update { it.copy(shizukuState = st) }
        if (autoSwitchIfDisconnected && st == ShizukuState.READY && usbManager.deviceList.isEmpty() && !uiState.value.busy) tryAutoSwitchUsbHost(false)
    }

    private fun tryAutoSwitchUsbHost(manual: Boolean) {
        val now = System.currentTimeMillis()
        if (!manual && now - lastAutoRoleSwitchMs < 8_000L) return
        lastAutoRoleSwitchMs = now
        lifecycleScope.launch {
            if (manual) setMsg("Switching USB-C port to Host + Charging via Shizuku...")
            when (val res = ShizukuUsbController.ensureHostAndSourceRole(usbManager)) {
                is UsbRoleSwitchResult.Switched -> {
                    appendLog("Shizuku switched USB port '${res.portId}' to Host + Power Source!")
                    setMsg("Auto-switched USB to Host + Charging! Detecting phone...")
                    delay(1200); scanUsbDevices(true, manual)
                }
                is UsbRoleSwitchResult.AlreadyHostSource -> if (manual) { appendLog("USB port '${res.portId}' is already Host + Power Source."); scanUsbDevices(true, true) }
                is UsbRoleSwitchResult.NoCableConnected -> if (manual) { appendLog("Shizuku USB check: no USB-C cable connected."); setMsg("Plug your target phone in via USB-C and it will switch automatically.") }
                is UsbRoleSwitchResult.Unavailable -> {
                    appendLog("Auto USB switch note: ${res.reason}")
                    if (manual) setMsg("Couldn't switch USB role automatically (${res.reason}). Tap 'Open Android USB Settings' and turn ON 'Charge connected device'.", warn = true)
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
                uiState.update { it.copy(checkingUpdate = false, availableUpdate = latest, updateStatusMessage = "Update ${latest.tagName} is ready!") }
            } else uiState.update { it.copy(checkingUpdate = false, availableUpdate = null, updateStatusMessage = null) }
        }
    }

    private fun downloadAndInstallAppUpdate(release: AppReleaseInfo) = launchOp(
        onError = { e -> appendLog("App update error: ${e.message}"); uiState.update { it.copy(updateStatusMessage = "Update failed: ${e.message}") } },
    ) {
        uiState.update { it.copy(busy = true, transferBanner = ActiveTransferBanner("Downloading update ${release.tagName}...", "Verified HTTPS download from GitHub Releases", indeterminate = true, cancellable = true, placement = BannerPlacement.TOP_UPDATE)) }
        val eta = TransferEtaTracker(release.apkSizeBytes.coerceAtLeast(1L))
        val apk = InAppUpdater.downloadAndVerifyApk(applicationContext, release) { p ->
            val st = eta.update(p.bytesDownloaded, p.totalBytes)
            uiState.update { it.copy(transferBanner = ActiveTransferBanner(if (p.verifying) "Verifying ${release.tagName} SHA-256..." else "Downloading update ${release.tagName}", percent = st.percent, speedLabel = st.formatSpeed(), etaLabel = if (p.verifying) "checking..." else st.formatEta(), indeterminate = p.verifying, cancellable = true, placement = BannerPlacement.TOP_UPDATE)) }
        }
        appendLog("Verified update APK: ${apk.name} (${apk.length()} B)")
        if (!InAppUpdater.canRequestPackageInstalls(this@MainActivity)) {
            pendingUpdateApkPath = apk.absolutePath
            uiState.update { it.copy(updateStatusMessage = "Turn ON 'Allow from this source' once, then tap Back — update installs automatically!") }
            InAppUpdater.openInstallUnknownAppsSettings(this@MainActivity)
        } else {
            uiState.update { it.copy(updateStatusMessage = "Tap 'Update' in the Android prompt to finish!") }
            InAppUpdater.launchInstaller(this@MainActivity, apk)
        }
    }

    private fun triggerPendingRecoveryReboot(manualReset: Boolean) {
        val gate = pendingRecoveryRebootGate
        if (gate != null && !gate.isCompleted) {
            appendLog(if (manualReset) "User chose Close Odin (no-reboot) for manual Vol Down + Power -> Recovery." else "User tapped Reboot Into Recovery while holding buttons.")
            gate.complete(if (manualReset) RecoveryRebootAction.CLOSE_FOR_MANUAL_RESET else RecoveryRebootAction.REBOOT_WHILE_HOLDING)
        }
    }

    private fun cancelActiveOperation() {
        activeRunSeq++; pendingRecoveryRebootGate?.complete(RecoveryRebootAction.CANCEL); pendingRecoveryRebootGate = null
        closeActiveTransport(); activeJob?.cancel(); watchJob?.cancel(); OtgSessionService.stop(this)
        uiState.update { it.copy(busy = false, pipelineStage = AutoPipelineStage.IDLE, transferBanner = null, pipelineMessage = "Cancelled. All buttons are ready.", isWarningMessage = false) }
        appendLog("User cancelled active operation.")
    }

    private fun startIdleUsbPolling() {
        idleScanJob?.cancel()
        idleScanJob = lifecycleScope.launch {
            while (true) {
                delay(1500)
                if (uiState.value.demoMode || uiState.value.busy) continue
                val match = usbManager.deviceList.values.firstOrNull(AndroidUsbHelper::isSupportedDevice)
                if (match != null) {
                    val prev = activeDevice
                    val newlyAttached = prev == null || prev.deviceName != match.deviceName || uiState.value.modeLabel == "DISCONNECTED"
                    val permGranted = usbManager.hasPermission(match) && permissionRequestedFor == match.deviceName
                    if (newlyAttached || permGranted) { if (permGranted) permissionRequestedFor = null; scanUsbDevices(true) }
                } else {
                    if (activeDevice != null) { activeDevice = null; attemptedAutoInspectDeviceName = null; permissionRequestedFor = null; scanUsbDevices(false) }
                    if (uiState.value.shizukuState == ShizukuState.READY) tryAutoSwitchUsbHost(false)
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
            val (label, custom, total, freeGb, byId) = withContext(Dispatchers.IO) {
                StorageSnap(
                    ArtifactDownloader.downloadFolderLabel(applicationContext),
                    ArtifactDownloader.getCustomDownloadTreeUri(applicationContext) != null,
                    ArtifactDownloader.totalCachedBytes(applicationContext),
                    runCatching { ArtifactDownloader.freeStorageGb(applicationContext) }.getOrDefault(16.0),
                    entries.associate { it.id to ArtifactDownloader.cachedBytesForEntry(applicationContext, it) }.filterValues { it > 0L },
                )
            }
            uiState.update { it.copy(downloadFolderLabel = label, hasCustomDownloadFolder = custom, totalCachedBytes = total, hostFreeStorageGb = freeGb, cachedBytesByOsId = byId) }
        }
    }
    private data class StorageSnap(val label: String, val custom: Boolean, val total: Long, val freeGb: Double, val byId: Map<String, Long>)

    private fun resetDownloadFolder() {
        ArtifactDownloader.setCustomDownloadTreeUri(applicationContext, null)
        appendLog("Reset download folder to App Storage (default).")
        setMsg("Download folder reset to App Storage (default).")
        refreshStorageOverview(); uiState.value.selectedOs?.let(::checkCachedArtifacts)
    }

    private fun deleteOsDownloads(entry: OsCatalogEntry) {
        lifecycleScope.launch {
            val mb = withContext(Dispatchers.IO) { ArtifactDownloader.deleteEntryFiles(applicationContext, entry) } / 1_048_576.0
            appendLog("Deleted cached files for ${entry.title} (${"%.1f".format(mb)} MB freed).")
            uiState.update {
                val sel = it.selectedOsId == entry.id
                it.copy(
                    recoveryFilePath = if (sel) null else it.recoveryFilePath, recoverySha256 = if (sel) null else it.recoverySha256,
                    extraFlashPaths = if (sel) emptyMap() else it.extraFlashPaths,
                    otaZipFilePath = if (sel) null else it.otaZipFilePath, otaZipSha256 = if (sel) null else it.otaZipSha256,
                    pipelineMessage = "Deleted ${entry.provider} ${entry.version} downloads (freed ${"%.1f".format(mb)} MB).", isWarningMessage = false,
                )
            }
            refreshStorageOverview()
        }
    }

    private fun clearAllDownloads() {
        lifecycleScope.launch {
            val mb = withContext(Dispatchers.IO) { ArtifactDownloader.clearAllDownloads(applicationContext) } / 1_048_576.0
            appendLog("Cleared all cached OS downloads (${"%.1f".format(mb)} MB freed).")
            uiState.update {
                it.copy(
                    recoveryFilePath = null, recoverySha256 = null, extraFlashPaths = emptyMap(),
                    otaZipFilePath = null, otaZipSha256 = null, gappsFilePath = null, gappsSha256 = null,
                    pipelineMessage = "Cleared all OS downloads (freed ${"%.1f".format(mb)} MB).", isWarningMessage = false,
                )
            }
            refreshStorageOverview()
        }
    }

    private fun appendLog(msg: String) {
        val line = "[${SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())}] $msg"
        uiState.update { it.copy(logs = (it.logs + line).takeLast(180)) }
        runCatching { File(getExternalFilesDir(null) ?: filesDir, "otg_trace.log").appendText("$line\n") }
    }

    // ---- USB detection & routing ----
    private fun scanUsbDevices(autoTrigger: Boolean, manual: Boolean = false) {
        refreshHostTelemetry()
        if (manual) { permissionRequestedFor = null; attemptedAutoInspectDeviceName = null }
        val all = usbManager.deviceList.values.toList()
        val dev = all.firstOrNull(AndroidUsbHelper::isSupportedDevice)
        if (dev == null) {
            activeDevice = null
            val summary = if (all.isEmpty()) when (uiState.value.shizukuState) {
                ShizukuState.READY -> "Plug any supported Samsung or Android phone in via USB-C — Auto USB Host mode is active."
                ShizukuState.NEEDS_PERMISSION -> "Tap 'Enable Auto USB Host Mode (Shizuku)' once so this app switches USB mode automatically."
                ShizukuState.NOT_RUNNING -> "Plug your target phone in via USB-C. If not detected, tap 'Open Android USB Settings' below and turn ON 'Charge connected device'."
            } else "USB device seen, no Android ADB/Fastboot/Odin interface: ${all.joinToString { "${it.productName ?: "USB"}(${it.vidPid()})" }}"
            val changed = uiState.value.deviceSummary != summary || uiState.value.modeLabel != "DISCONNECTED"
            uiState.update { it.copy(demoMode = false, isSamsungConnected = false, deviceSummary = summary, modeLabel = "DISCONNECTED") }
            if (manual || changed) appendLog("USB scan: ${all.size} device(s) — $summary")
            return
        }
        activeDevice = dev; updateDeviceState(dev)
        if (!usbManager.hasPermission(dev)) {
            if (manual || permissionRequestedFor != dev.deviceName) {
                permissionRequestedFor = dev.deviceName
                if (uiState.value.shizukuState == ShizukuState.READY) {
                    lifecycleScope.launch {
                        if (ShizukuUsbController.tryGrantDevicePermission(dev) && usbManager.hasPermission(dev)) {
                            permissionRequestedFor = null; appendLog("Shizuku auto-granted USB permission for ${dev.vidPid()}")
                            if (autoTrigger) onUsbAuthorized(dev)
                        } else requestStandardUsbPermission(dev)
                    }
                } else requestStandardUsbPermission(dev)
            }
        } else { permissionRequestedFor = null; if (autoTrigger) onUsbAuthorized(dev) }
    }

    private fun requestStandardUsbPermission(dev: UsbDevice) {
        val pi = PendingIntent.getBroadcast(this, 0, Intent(ACTION_USB_PERMISSION).setPackage(packageName), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
        usbManager.requestPermission(dev, pi)
        setMsg("Tap 'OK' on the Android USB permission popup to continue.")
        appendLog("Requested USB permission for ${dev.vidPid()}")
    }

    private fun onUsbAuthorized(dev: UsbDevice) {
        if (uiState.value.pipelineMessage?.contains("USB permission popup", true) == true) setMsg(null)
        val stage = uiState.value.pipelineStage
        when (AndroidUsbHelper.classify(dev)) {
            is SamsungUsbMode.Adb -> {
                if (stage == AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD) {
                    watchJob?.cancel(); OtgSessionService.stop(this)
                    val hold = uiState.value.inspectedDevice?.let(::resolveMeta)?.recoveryHoldOnlyButtons()?.takeIf(String::isNotBlank) ?: "Volume Up + Bixby + Power"
                    appendLog("Target phone booted back into normal Android instead of Custom Recovery — alerting user.")
                    uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE, transferBanner = null, isWarningMessage = true, pipelineMessage = "Your phone booted back into normal Android instead of Custom Recovery, so Stock Android reset Recovery. No harm done — tap Flash again, and hold $hold BEFORE tapping Reboot (keep holding ~12s past the bootloader warning screen, or use the manual Vol Down + Power button).") }
                } else if (!uiState.value.busy && attemptedAutoInspectDeviceName != dev.deviceName) {
                    attemptedAutoInspectDeviceName = dev.deviceName; inspectDeviceAndLoadCatalog()
                }
            }
            is SamsungUsbMode.Fastboot -> when (stage) {
                AutoPipelineStage.AUTO_UNLOCK_WAITING_FASTBOOT -> { watchJob?.cancel(); uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE) }; runFastbootUnlock() }
                AutoPipelineStage.AUTO_FLASH_WAITING_FASTBOOT -> { watchJob?.cancel(); uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE) }; runFastbootRecoveryFlash(true) }
                else -> if (!uiState.value.busy && attemptedAutoInspectDeviceName != dev.deviceName) { attemptedAutoInspectDeviceName = dev.deviceName; inspectFastbootDeviceAndLoadCatalog() }
            }
            is SamsungUsbMode.DownloadMode -> when {
                stage == AutoPipelineStage.AUTO_CHECK_WAITING_DOWNLOAD_MODE -> { watchJob?.cancel(); uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE) }; setMsg("Download Mode connected! Verifying phone & partitions..."); runLokePitDump(false) }
                stage == AutoPipelineStage.AUTO_FLASH_WAITING_DOWNLOAD_MODE -> { watchJob?.cancel(); uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE) }; setMsg("Download Mode connected! Installing Recovery..."); runControlledRecoveryFlash(false, true) }
                !uiState.value.busy && uiState.value.inspectedDevice == null && attemptedAutoInspectDeviceName != dev.deviceName -> { attemptedAutoInspectDeviceName = dev.deviceName; probeDownloadModeDvifOnly() }
            }
            is SamsungUsbMode.RecoveryAdb -> {
                if (uiState.value.otaZipFilePath == null) ArtifactDownloader.findNewestCachedZip(applicationContext)?.let { z ->
                    uiState.update { it.copy(otaZipFilePath = z.locationId, otaZipSha256 = "cached") }
                    appendLog("Found cached OS package ready to install: ${z.displayName}")
                }
                // Never auto-start sideload on Recovery's main menu before the user taps Format data -> Apply from ADB.
                if (stage == AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD) {
                    watchJob?.cancel(); OtgSessionService.stop(this)
                    uiState.update { it.copy(transferBanner = null, sideloadErrorBanner = null, pipelineMessage = null, isWarningMessage = false) }
                    appendLog("Custom Recovery connected! Waiting for user to tap Format data -> Apply from ADB in Step 4.")
                } else uiState.update { it.copy(sideloadErrorBanner = null) }
            }
            is SamsungUsbMode.CdcAcm -> setMsg("Samsung phone connected (USB Debugging OFF). Tap 'Boot Download Mode' below — no debugging popup needed!")
            is SamsungUsbMode.Unknown -> setMsg("USB device connected (${dev.vidPid()}). Turn on USB Debugging or boot into Download/Fastboot Mode.", warn = true)
        }
    }

    private fun updateDeviceState(dev: UsbDevice) {
        val isSamsung = dev.vendorId == SAMSUNG_VID
        val (label, friendly) = when (AndroidUsbHelper.classify(dev)) {
            is SamsungUsbMode.Adb -> "ADB" to if (isSamsung) "Samsung Phone Connected (Normal Mode)" else "Android Phone Connected (Normal Mode)"
            is SamsungUsbMode.Fastboot -> "FASTBOOT" to "Android Phone Connected (Fastboot Mode)"
            is SamsungUsbMode.DownloadMode -> "DOWNLOAD_MODE" to "Samsung Phone Connected (Download Mode)"
            is SamsungUsbMode.RecoveryAdb -> "RECOVERY_ADB" to "Custom Recovery Connected (Ready to Install OS)"
            is SamsungUsbMode.CdcAcm -> "CDC_ACM" to "Samsung Phone Connected (USB Debugging Off)"
            is SamsungUsbMode.Unknown -> "UNKNOWN" to "USB Device Connected"
        }
        uiState.update { it.copy(demoMode = false, isSamsungConnected = isSamsung, deviceSummary = "$friendly · ${dev.vidPid()}", modeLabel = label) }
    }

    private fun startDemo(preset: DemoPreset = DemoPreset.SAMSUNG_S10_PLUS) {
        activeDevice = null; refreshHostTelemetry()
        val isPixel = preset == DemoPreset.PIXEL_8
        val demoProfile = if (isPixel) DemoHardware.demoPixel8Profile else DemoHardware.demoProfile
        uiState.update {
            it.copy(
                activeTab = ActiveTab.FLASHER,
                demoMode = true,
                demoPreset = preset,
                isSamsungConnected = !isPixel,
                modeLabel = if (isPixel) "DEMO:FASTBOOT" else "DEMO:ADB",
                deviceSummary = if (isPixel) "Demo Phone · Google Pixel 8 (shiba · Fastboot)" else "Demo Phone · Samsung Galaxy S10+ (SM-G975F)",
                inspectedDevice = demoProfile,
                pitData = null,
                lokeVersion = null,
                catalogError = null,
                isWarningMessage = false,
                pipelineMessage = if (isPixel) "Demo Mode active (Google Pixel 8 Fastboot) — preview the full universal installer below." else "Demo Mode active (Samsung Galaxy S10+ Odin) — preview the full universal installer below.",
            )
        }
        fetchLiveCatalog(demoProfile)
    }

    private fun exitDemo() {
        uiState.update {
            it.copy(
                demoMode = false,
                demoPreset = null,
                isSamsungConnected = false,
                modeLabel = "DISCONNECTED",
                deviceSummary = "Plug any supported Samsung or Android phone in via USB-C.",
                inspectedDevice = null,
                hardwareSpec = null,
                catalogEntries = emptyList(),
                selectedOsId = null,
                catalogError = null,
                pitData = null,
                lokeVersion = null,
                pipelineMessage = null,
                isWarningMessage = false,
            )
        }
        appendLog("Exited Demo Mode.")
    }

    private fun clearManualDevice() {
        val st = uiState.value
        val disconnectedOrDemo = st.modeLabel == "DISCONNECTED" || st.demoMode
        uiState.update {
            it.copy(
                demoMode = if (it.demoMode) false else it.demoMode,
                demoPreset = if (it.demoMode) null else it.demoPreset,
                modeLabel = if (it.demoMode) "DISCONNECTED" else it.modeLabel,
                deviceSummary = if (it.demoMode) "Plug any supported Samsung or Android phone in via USB-C." else it.deviceSummary,
                inspectedDevice = if (disconnectedOrDemo) null else it.inspectedDevice,
                hardwareSpec = null,
                catalogEntries = emptyList(),
                selectedOsId = null,
                catalogError = null,
                recoveryFilePath = null,
                recoverySha256 = null,
                extraFlashPaths = emptyMap(),
                otaZipFilePath = null,
                otaZipSha256 = null,
                gappsArtifact = null,
                pipelineMessage = null,
                isWarningMessage = false,
            )
        }
        appendLog("Cleared selected device in Step 2.")
    }

    private fun selectExplorerDevice(entry: GlobalDeviceIndexEntry) {
        val dm = DeviceRegistry.resolve(entry.codename, entry.name, entry.vendor)
        val unlocked = isPreviouslyVerifiedUnlocked(entry.name, "")
        val profile = InspectedDeviceProfile(
            codename = dm.canonicalCodename,
            rawCodename = entry.codename,
            model = entry.name,
            manufacturer = entry.vendor,
            brand = entry.vendor,
            marketName = entry.name,
            flashLocked = if (unlocked) false else null,
            trebleEnabled = entry.protocol != "S" && !entry.vendor.equals("samsung", true),
            deviceBanner = "explorer::${entry.codename}",
            inspectedViaAdb = unlocked,
        )
        uiState.update { it.copy(activeTab = ActiveTab.FLASHER, inspectedDevice = profile, catalogError = null) }
        setMsg("Loading compatible OS builds for ${entry.vendor} ${entry.name} (${entry.codename})...")
        appendLog("Selected from Device Explorer: ${entry.vendor} ${entry.name} (${entry.codename})")
        fetchLiveCatalog(profile)
    }

    private fun retryCatalogLookup() {
        val target = lastCatalogProfile ?: uiState.value.inspectedDevice ?: return
        fetchLiveCatalog(target)
    }

    // ---- Device inspection ----
    private fun inspectDeviceAndLoadCatalog() {
        var sawPrompt = false; var countdown: Job? = null
        val samsungHint = uiState.value.isSamsungConnected
        launchOp(stopServiceOnDone = true, onError = { e ->
            countdown?.cancel(); appendLog("Inspect failed: ${e.message}")
            setMsg(when {
                sawPrompt && samsungHint -> "No USB debugging approval received. Tap 'Boot Download Mode' below (works with ZERO popup!) — or unlock the target phone, tap 'Revoke USB debugging authorizations', and tap Retry."
                sawPrompt -> "No USB debugging approval received. Unlock the target phone, tap 'Always allow' -> 'Allow', and tap Retry."
                else -> "Couldn't read phone over ADB (${e.message}). Unlock the target phone and tap Retry."
            }, warn = true)
        }) {
            refreshHostTelemetry()
            val secBtn = if (samsungHint) "Skip Popup -> Boot Download Mode" else null
            uiState.update { it.copy(busy = true, pipelineMessage = null, isWarningMessage = false, transferBanner = ActiveTransferBanner("Checking connected phone...", "Connecting over USB (~2s once approved)", indeterminate = true, cancellable = true, secondaryActionLabel = secBtn)) }
            if (uiState.value.demoMode) { uiState.update { it.copy(inspectedDevice = DemoHardware.demoProfile) }; fetchLiveCatalog(DemoHardware.demoProfile); return@launchOp }
            val dev = activeDevice ?: error("No phone connected on USB.")
            OtgSessionService.start(this@MainActivity, "Checking connected phone")
            try {
                val raw = withUsb(dev) { opened ->
                    require(opened.mode is SamsungUsbMode.Adb) { "Phone is in ${opened.mode} mode." }
                    AdbDeviceInspector(
                        opened.transport,
                        { AdbRsaSigner.signToken(applicationContext, it) },
                        { AdbRsaSigner.publicKeyBytes(applicationContext) },
                        onStatus = { status ->
                            appendLog("ADB: $status")
                            if (status == "AWAITING_USER_ALLOW_ON_TARGET") {
                                sawPrompt = true; countdown?.cancel()
                                countdown = launch {
                                    for (s in 20 downTo 1) {
                                        uiState.update { it.copy(transferBanner = ActiveTransferBanner("Tap 'Allow' on your target phone (${s}s)", "Unlock the target phone -> tick 'Always allow' -> tap 'Allow'.", indeterminate = true, cancellable = true, secondaryActionLabel = secBtn)) }
                                        delay(1000)
                                    }
                                }
                            } else if (status == "READING_DEVICE_INFO") {
                                countdown?.cancel()
                                uiState.update { it.copy(transferBanner = ActiveTransferBanner("Reading phone info...", "Loading compatible Android versions from internet", indeterminate = true, cancellable = true)) }
                            }
                        },
                        timeoutMs = 20_000,
                    ).inspect()
                }
                val meta = resolveMeta(raw)
                val profile = raw.copy(codename = meta.canonicalCodename)
                if (profile.model.isNotBlank()) saveLastInspectedDevice(profile.model, profile.codename, profile.bootloaderVersion, profile.flashLocked == false && profile.detectedAccountsCount == 0)
                attemptedAutoInspectDeviceName = dev.deviceName
                uiState.update { it.copy(inspectedDevice = profile) }
                setMsg("Connected to ${meta.displayName} (${meta.canonicalCodename}) — choose an OS below!")
                appendLog("Inspected ${meta.displayName} (${profile.model}/${profile.codename}) A${profile.androidRelease} Batt=${profile.batteryPercent}% Locked=${profile.flashLocked} Accounts=${profile.detectedAccountsCount} Proto=${meta.protocol}")
                fetchLiveCatalog(profile)
            } finally { countdown?.cancel() }
        }
    }

    private fun inspectFastbootDeviceAndLoadCatalog() = launchOp(
        onError = { e -> appendLog("Fastboot inspect error: ${e.message}"); setMsg("Fastboot error: ${e.message}", warn = true) },
    ) {
        refreshHostTelemetry()
        uiState.update { it.copy(busy = true, transferBanner = ActiveTransferBanner("Reading Fastboot device...", "Querying model & unlock status", indeterminate = true, cancellable = true)) }
        val dev = activeDevice ?: error("No Fastboot device connected.")
        val info = withUsb(dev) { FastbootClient(it.transport, onInfo = { m -> appendLog("Fastboot: $m") }).inspectDevice() }
        val meta = DeviceRegistry.resolve(info.product, info.product)
        val profile = InspectedDeviceProfile(
            codename = meta.canonicalCodename, model = info.product, manufacturer = meta.vendor,
            bootloaderVersion = info.bootloaderVersion, flashLocked = info.unlocked?.let { !it },
            isAbDevice = info.currentSlot != null, deviceBanner = "fastboot::${info.product}", inspectedViaAdb = false,
        )
        attemptedAutoInspectDeviceName = dev.deviceName
        uiState.update { it.copy(inspectedDevice = profile) }
        setMsg("Connected to ${meta.displayName} in Fastboot (unlocked=${info.unlocked ?: "?"})!")
        appendLog("Fastboot inspected: ${meta.displayName} (${info.product}) unlocked=${info.unlocked} slot=${info.currentSlot}")
        fetchLiveCatalog(profile)
    }

    // ---- Bootloader unlock & Download Mode check ----
    private fun prepareBootloaderUnlock() {
        val devProfile = uiState.value.inspectedDevice ?: return
        val meta = resolveMeta(devProfile)
        launchOp(keepWaitingBanner = true, onError = { e ->
            appendLog("Unlock prep error: ${e.message}")
            setMsg("Unlock helper note: ${e.message}. Power off your phone manually and follow the steps below.", warn = true)
        }) {
            val isFb = meta.protocol == FlashProtocol.FASTBOOT
            uiState.update { it.copy(busy = true, transferBanner = ActiveTransferBanner(if (isFb) "Entering Fastboot to unlock..." else "Rebooting ${meta.displayName} into Unlock Screen...", if (isFb) "Preparing one-time bootloader unlock" else meta.unlockButtonCombo(), indeterminate = true, cancellable = true)) }
            val dev = activeDevice ?: error("No phone connected on USB.")
            val mode = AndroidUsbHelper.classify(dev)
            if (isFb) {
                if (mode is SamsungUsbMode.Fastboot) { uiState.update { it.copy(busy = false, transferBanner = null) }; runFastbootUnlock(); return@launchOp }
                adbReboot(dev, RebootTarget.BOOTLOADER, "Unlock Reboot", 15_000)
                uiState.update { it.copy(pipelineStage = AutoPipelineStage.AUTO_UNLOCK_WAITING_FASTBOOT, transferBanner = ActiveTransferBanner("Waiting for Fastboot...", "Unlock will start automatically (~10s)", indeterminate = true, cancellable = true)) }
                setMsg("Rebooting ${meta.displayName} into Fastboot — unlock prompt will trigger automatically!")
                watchForUsbMode(WatchTarget.FASTBOOT)
            } else {
                if (mode is SamsungUsbMode.Adb) adbReboot(dev, RebootTarget.NORMAL, "Unlock Reboot", 15_000)
                setMsg("Restarting ${meta.displayName} now! ${meta.unlockButtonCombo()} -> tap Volume Up to unlock & wipe.")
                appendLog("Sent clean normal reboot for Samsung bootloader unlock screen.")
            }
        }
    }

    private fun runFastbootUnlock() = launchOp(
        onError = { e -> appendLog("Fastboot unlock error: ${e.message}"); setMsg("Fastboot unlock error: ${e.message}", warn = true) },
    ) {
        uiState.update { it.copy(busy = true, transferBanner = ActiveTransferBanner("Confirm Unlock on Target Phone!", "Press Volume Up + Power on the phone screen to unlock the bootloader.", indeterminate = true, cancellable = true)) }
        val dev = activeDevice ?: error("Fastboot device disconnected.")
        withUsb(dev) { FastbootClient(it.transport, onInfo = { m -> appendLog("Fastboot unlock: $m") }).flashingUnlock() }
        setMsg("Bootloader unlocked! Once the phone finishes rebooting, re-enable USB Debugging (or boot Fastboot) to install your OS.")
        appendLog("Fastboot unlock completed!")
    }

    private fun runFastbootGetUnlockData() {
        val dev = activeDevice ?: return setMsg("Connect phone in Fastboot mode first.", warn = true)
        launchOp(onError = { e -> setMsg("Unlock data error: ${e.message}", warn = true) }) {
            uiState.update { it.copy(busy = true) }; setMsg("Reading Motorola unlock data over Fastboot...")
            val data = withUsb(dev) { require(it.mode is SamsungUsbMode.Fastboot) { "Phone must be in Fastboot mode." }; FastbootClient(it.transport, onInfo = { m -> appendLog("Fastboot: $m") }).oemGetUnlockData() }
            uiState.update { it.copy(oemUnlockDataOutput = data) }
            setMsg("Motorola unlock data read! Paste it on Motorola's official Unlock Portal, then enter your unlock key below.")
            appendLog("oem get_unlock_data:\n$data")
        }
    }

    private fun runFastbootUnlockWithKey(key: String, isSonyHexKey: Boolean) {
        val dev = activeDevice ?: return setMsg("Connect phone in Fastboot mode first.", warn = true)
        launchOp(onError = { e -> setMsg("Unlock key error: ${e.message}", warn = true) }) {
            uiState.update { it.copy(busy = true) }; setMsg("Sending official OEM unlock key over Fastboot...")
            withUsb(dev) { require(it.mode is SamsungUsbMode.Fastboot) { "Phone must be in Fastboot mode." }; FastbootClient(it.transport, onInfo = { m -> appendLog("Fastboot: $m") }).oemUnlockWithKey(key, isSonyHexKey) }
            uiState.update { it.copy(inspectedDevice = it.inspectedDevice?.copy(flashLocked = false)) }
            setMsg("✓ Unlock key accepted! Confirm on your phone screen if prompted — phone will factory reset unlocked.")
            appendLog("OEM unlock key accepted by bootloader.")
        }
    }

    private fun runOneTapAutoCheck(skipAdbInspect: Boolean) = launchOp(
        keepWaitingBanner = true,
        onError = { e -> appendLog("Download Mode check error: ${e.message}"); uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE, transferBanner = null) }; setMsg(e.message, warn = true) },
    ) {
        refreshHostTelemetry()
        uiState.update { it.copy(busy = true, transferBanner = ActiveTransferBanner("Entering Download Mode...", "Switching target phone automatically", indeterminate = true, cancellable = true)) }
        setMsg("Putting phone into Download Mode...")
        if (uiState.value.demoMode) {
            delay(350); fetchLiveCatalog(DemoHardware.demoProfile)
            val c = LokeReadOnlyClient(DemoHardware.createLokeTransport(), sessionSetupDelayMs = 0L)
            val dvif = c.queryDeviceInfoOptional(); c.handshake(); val sess = c.beginSession(); val pit = c.dumpPit(); c.endSession(false)
            uiState.update { it.copy(modeLabel = "DEMO:DOWNLOAD_MODE", lokeVersion = sess.protocolVersion, dvifSummary = dvif?.let { d -> "${d.model} · BL ${d.bootloaderVersion}" }, pitData = pit.parsed) }
            setMsg("Download Mode verified (Demo): ${pit.parsed.entries.size} partitions ready!"); return@launchOp
        }
        val dev = activeDevice ?: error("No phone connected on USB.")
        if (AndroidUsbHelper.classify(dev) is SamsungUsbMode.DownloadMode) { uiState.update { it.copy(busy = false, transferBanner = null) }; runLokePitDump(false); return@launchOp }
        rebootSamsungToDownload(dev, skipAdbInspect)
        uiState.update { it.copy(pipelineStage = AutoPipelineStage.AUTO_CHECK_WAITING_DOWNLOAD_MODE, transferBanner = ActiveTransferBanner("Waiting for Download Mode...", "Phone will connect & load compatible OSes automatically", indeterminate = true, cancellable = true)) }
        setMsg("Phone is rebooting into Download Mode... Detecting automatically (~10s).")
        watchForUsbMode(WatchTarget.DOWNLOAD_MODE)
    }

    // ---- Main download + flash pipeline ----
    private fun runOneTapDownloadAndFlash(downloadOnly: Boolean = false) {
        val os = uiState.value.selectedOs ?: return
        if (os.tier == OsTier.STOCK_RECOVERY_ANCHOR) return setMsg("Pick an installable custom OS above for 1-tap phone-to-phone install.", warn = true)
        if (os.otaZipArtifact == null) return setMsg("${os.title} hosts its files on an external archive folder. Open the official ${os.provider} link in Step 2 or pick a directly downloadable OS above.", warn = true)
        launchOp(stopServiceOnDone = true, keepWaitingBanner = true, onError = { e ->
            appendLog("Install error: ${e.message}")
            uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE, transferBanner = null) }
            setMsg("Install error: ${e.message}", warn = true)
        }) {
            refreshHostTelemetry()
            uiState.update { it.copy(busy = true) }; setMsg("Downloading & verifying ${os.title}...")
            OtgSessionService.start(this@MainActivity, "Installing ${os.title}")

            if (uiState.value.recoverySha256 == null) os.recoveryArtifact?.let { rec ->
                val v = downloadVerified(rec, "Downloading Recovery (${rec.sizeBytes / 1_048_576} MB)", "Verifying Recovery SHA-256...")
                uiState.update { it.copy(recoveryFilePath = v.locationId, recoverySha256 = v.sha256Hex) }
            }
            if (os.additionalFlashArtifacts.isNotEmpty()) {
                val paths = uiState.value.extraFlashPaths.toMutableMap()
                for (extra in os.additionalFlashArtifacts) if (!paths.containsKey(extra.targetPartition)) {
                    val v = downloadVerified(extra, "Downloading ${extra.filename} (${extra.targetPartition})", "Verifying ${extra.filename} SHA-256...")
                    paths[extra.targetPartition] = v.locationId
                    uiState.update { it.copy(extraFlashPaths = paths.toMap()) }
                }
            }
            if (uiState.value.otaZipSha256 == null) os.otaZipArtifact?.let { ota ->
                val v = downloadVerified(ota, "Downloading ${os.provider} ${os.version}", "Verifying ${os.provider} SHA-256...")
                uiState.update { it.copy(otaZipFilePath = v.locationId, otaZipSha256 = v.sha256Hex) }
            }
            if (uiState.value.includeGapps && os.gappsPolicy == GappsPolicy.OPTIONAL_MINDTHEGAPPS && uiState.value.gappsSha256 == null) {
                val gapps = uiState.value.gappsArtifact ?: catalogClient.fetchMindTheGapps(os.androidVersion, uiState.value.inspectedDevice?.cpuArch ?: "arm64")?.also { g -> uiState.update { it.copy(gappsArtifact = g) } }
                    ?: error("Could not locate official MindTheGapps for Android ${os.androidVersion}. Check internet connection or disable Google Apps.")
                val v = downloadVerified(gapps, "Downloading Google Apps (MindTheGapps)", "Verifying Google Apps SHA-256...")
                uiState.update { it.copy(gappsFilePath = v.locationId, gappsSha256 = v.sha256Hex) }
            }
            if (downloadOnly) { setMsg("✓ ${os.title} downloaded & SHA-256 verified on this phone! Ready to flash over USB as soon as your target phone is unlocked."); return@launchOp }

            val st = uiState.value
            val safety = PreFlightSafetyEngine.evaluate(PreFlightContext(st.inspectedDevice, os, st.hostBatteryPercent, st.hostFreeStorageGb, st.recoverySha256 != null, st.otaZipSha256 != null, st.visualConfirmations))
            if (os.recoveryArtifact == null) {
                if (!safety.canStartSideload) return@launchOp setMsg("Files downloaded & verified! Before installing: ${safety.blockingReasons.firstOrNull() ?: "Complete the required checks first."}", warn = true)
                val dev = activeDevice; val mode = dev?.let(AndroidUsbHelper::classify)
                if (mode is SamsungUsbMode.RecoveryAdb) {
                    uiState.update { it.copy(pipelineStage = AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD) }
                    return@launchOp setMsg("✓ ${os.title} is ready! On your phone tap Factory reset -> Format data -> Apply update -> Apply from ADB, then tap Install in Step 4.")
                }
                if (dev != null && mode is SamsungUsbMode.Adb && st.inspectedDevice?.isCustomOs == true) {
                    runCatching { adbReboot(dev, RebootTarget.RECOVERY, "Recovery Reboot") }.onSuccess {
                        uiState.update { it.copy(pipelineStage = AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD, transferBanner = ActiveTransferBanner("Waiting for Custom Recovery...", "Keep USB plugged in (~10s)", indeterminate = true, cancellable = true, placement = BannerPlacement.STEP_4_SIDELOAD)) }
                        setMsg("Rebooting into your Custom Recovery for ${os.title}! Once Recovery opens, tap Format data -> Apply from ADB -> Install in Step 4.")
                        watchForUsbMode(WatchTarget.RECOVERY_ADB); return@launchOp
                    }
                }
                return@launchOp setMsg("✓ ${os.title} downloaded & verified! ${os.provider} does not bundle a direct recovery .img — install LineageOS Recovery first (or boot into your existing Custom Recovery) to sideload it in Step 4.", warn = true)
            }
            if (!safety.canFlashRecovery) return@launchOp setMsg("Files downloaded & verified! Before flashing: ${safety.blockingReasons.firstOrNull() ?: "Complete the required checks first."}", warn = true)

            val meta = st.inspectedDevice?.let(::resolveMeta)
            val dev = activeDevice ?: error("Target phone disconnected.")
            val mode = AndroidUsbHelper.classify(dev)
            if (meta?.protocol == FlashProtocol.FASTBOOT || mode is SamsungUsbMode.Fastboot) {
                if (mode is SamsungUsbMode.Fastboot) { uiState.update { it.copy(busy = false, transferBanner = null) }; runFastbootRecoveryFlash(true); return@launchOp }
                adbReboot(dev, RebootTarget.BOOTLOADER, "Fastboot Reboot")
                uiState.update { it.copy(pipelineStage = AutoPipelineStage.AUTO_FLASH_WAITING_FASTBOOT, transferBanner = ActiveTransferBanner("Waiting for Fastboot...", "Will flash Recovery automatically (~10s)", indeterminate = true, cancellable = true, placement = BannerPlacement.STEP_3_FLASH_RECOVERY)) }
                setMsg("Rebooting into Fastboot — Recovery will flash automatically!")
                watchForUsbMode(WatchTarget.FASTBOOT)
            } else {
                if (mode is SamsungUsbMode.DownloadMode) { uiState.update { it.copy(busy = false, transferBanner = null) }; runControlledRecoveryFlash(false, true); return@launchOp }
                rebootSamsungToDownload(dev, skipAdb = false)
                uiState.update { it.copy(pipelineStage = AutoPipelineStage.AUTO_FLASH_WAITING_DOWNLOAD_MODE, transferBanner = ActiveTransferBanner("Waiting for Download Mode...", "Will install Recovery automatically (~10s)", indeterminate = true, cancellable = true, placement = BannerPlacement.STEP_3_FLASH_RECOVERY)) }
                setMsg("Rebooting into Download Mode — Recovery will flash automatically!")
                watchForUsbMode(WatchTarget.DOWNLOAD_MODE)
            }
        }
    }

    // ---- Catalog, GApps & cache ----
    private fun fetchLiveCatalog(profile: InspectedDeviceProfile) {
        lastCatalogProfile = profile
        lifecycleScope.launch {
            val isDemo = uiState.value.demoMode
            val fallbackDemo = if (uiState.value.demoPreset == DemoPreset.PIXEL_8) DemoHardware.fallbackPixel8Catalog else DemoHardware.fallbackDemoCatalog
            if (!isNetworkAvailable()) {
                if (isDemo) {
                    val pick = fallbackDemo.firstOrNull()
                    uiState.update { it.copy(catalogLoading = false, catalogError = null, catalogEntries = fallbackDemo, selectedOsId = pick?.id) }
                    return@launch
                }
                val offlineMsg = "No internet connection (Offline). Check Wi-Fi or mobile data and tap Retry to load OS builds for ${profile.model}."
                uiState.update { it.copy(catalogLoading = false, catalogEntries = emptyList(), selectedOsId = null, catalogError = offlineMsg) }
                setMsg(offlineMsg, warn = true)
                appendLog("Offline: skipped catalog fetch for ${profile.codename}.")
                return@launch
            }
            uiState.update { it.copy(catalogLoading = true, catalogError = null) }
            val ecoCount = uiState.value.edgeStats?.ecosystems ?: 15
            appendLog("Searching $ecoCount global OS catalogs + LineageWiki specs for ${profile.rawCodename.ifBlank { profile.codename }} (${profile.model})...")
            runCatching {
                catalogClient.fetchCatalogForDevice(profile.codename, profile.model, profile.salesCode, profile.rawCodename, profile.trebleEnabled, profile.cpuArch)
            }.onSuccess { res ->
                val entries = res.entries.ifEmpty { if (uiState.value.demoMode) fallbackDemo else emptyList() }
                val pick = entries.firstOrNull { it.tier != OsTier.STOCK_RECOVERY_ANCHOR && !it.archived } ?: entries.firstOrNull { it.tier != OsTier.STOCK_RECOVERY_ANCHOR } ?: entries.firstOrNull()
                val looksOffline = entries.isEmpty() && (!isNetworkAvailable() || res.sourceErrors.any {
                    it.contains("Unable to resolve host", true) ||
                        it.contains("Network", true) ||
                        it.contains("No address", true) ||
                        it.contains("Connect", true) ||
                        it.contains("timeout", true)
                })
                val errMsg = if (looksOffline) "No internet connection or network error while loading OS builds for ${profile.model}. Check your connection and tap Retry." else null
                uiState.update { it.copy(catalogLoading = false, catalogError = errMsg, hardwareSpec = res.hardwareSpec, catalogEntries = entries, selectedOsId = pick?.id) }
                if (errMsg != null) setMsg(errMsg, warn = true)
                else if (entries.isNotEmpty() && uiState.value.modeLabel == "DISCONNECTED") {
                    setMsg("Loaded ${entries.size} compatible OS build(s) for ${profile.model} (${profile.rawCodename.ifBlank { profile.codename }})!")
                }
                res.hardwareSpec?.let { s -> appendLog("Live Wiki spec loaded: ${s.vendor} ${s.name} (recovery=${s.recoveryPartitionName}, bootStack=${s.bootStackPartitions}, A/B=${s.isAbDevice})") }
                appendLog("Loaded ${entries.size} compatible OS option(s).")
                refreshStorageOverview()
                uiState.value.selectedOs?.let { checkCachedArtifacts(it); resolveGappsForEntry(it) }
                res.sourceErrors.forEach { appendLog("Catalog note: $it") }
            }.onFailure { e ->
                val errMsg = "Network error while loading OS builds (${e.message ?: "offline"}). Check your internet connection and tap Retry."
                uiState.update { it.copy(catalogLoading = false, catalogError = errMsg) }
                setMsg(errMsg, warn = true)
                appendLog("Catalog error: ${e.message}")
            }
        }
    }

    private fun selectOs(entry: OsCatalogEntry) {
        val supportsGapps = entry.gappsPolicy == GappsPolicy.OPTIONAL_MINDTHEGAPPS
        uiState.update {
            it.copy(
                selectedOsId = entry.id, recoveryFilePath = null, recoverySha256 = null, extraFlashPaths = emptyMap(),
                otaZipFilePath = null, otaZipSha256 = null, includeGapps = if (supportsGapps) it.includeGapps else false,
                gappsArtifact = null, gappsFilePath = null, gappsSha256 = null, osSideloadCompletedForGapps = false,
            )
        }
        checkCachedArtifacts(entry)
        if (supportsGapps) resolveGappsForEntry(entry)
    }

    private fun setIncludeGapps(enabled: Boolean) {
        val os = uiState.value.selectedOs
        if (enabled && os?.gappsPolicy != GappsPolicy.OPTIONAL_MINDTHEGAPPS) return
        uiState.update { it.copy(includeGapps = enabled) }
        if (enabled && os != null && uiState.value.gappsArtifact == null) resolveGappsForEntry(os)
    }

    private fun resolveGappsForEntry(entry: OsCatalogEntry) {
        if (entry.gappsPolicy != GappsPolicy.OPTIONAL_MINDTHEGAPPS) return
        lifecycleScope.launch {
            uiState.update { it.copy(gappsLoading = true) }
            val resolved = runCatching { catalogClient.fetchMindTheGapps(entry.androidVersion, uiState.value.inspectedDevice?.cpuArch ?: "arm64") }.getOrNull()
            val cached = resolved?.let { r -> ArtifactDownloader.findStoredArtifact(applicationContext, r)?.let { ArtifactDownloader.verifyStoredSha256(applicationContext, it, r.sha256Hex) } }
            if (resolved != null) appendLog("Resolved official MindTheGapps: ${resolved.filename} (${resolved.sizeBytes / 1_048_576} MB)")
            uiState.update {
                if (it.selectedOsId == entry.id) it.copy(gappsLoading = false, gappsArtifact = resolved, gappsFilePath = cached?.locationId, gappsSha256 = cached?.sha256Hex)
                else it.copy(gappsLoading = false)
            }
        }
    }

    private fun runAddGappsOnly() {
        val ver = uiState.value.selectedOs?.androidVersion ?: uiState.value.inspectedDevice?.androidRelease?.substringBefore('.')?.toIntOrNull() ?: 16
        val arch = uiState.value.inspectedDevice?.cpuArch ?: "arm64"
        launchOp(keepWaitingBanner = true, onError = { e -> appendLog("Add Google Apps error: ${e.message}"); uiState.update { it.copy(transferBanner = null) }; setMsg("Google Apps prep error: ${e.message}", warn = true) }) {
            uiState.update { it.copy(busy = true, includeGapps = true, sideloadErrorBanner = null, installCompletedOsTitle = null, transferBanner = ActiveTransferBanner("Finding official MindTheGapps for Android $ver ($arch)...", indeterminate = true, cancellable = true, placement = BannerPlacement.STEP_2_DOWNLOAD)) }
            val gapps = uiState.value.gappsArtifact ?: catalogClient.fetchMindTheGapps(ver, arch)?.also { r -> uiState.update { it.copy(gappsArtifact = r) } }
                ?: error("Could not fetch MindTheGapps for Android $ver ($arch). Check internet connection.")
            if (uiState.value.gappsSha256 == null) {
                val v = downloadVerified(gapps, "Downloading Google Apps (${gapps.sizeBytes / 1_048_576} MB)", "Verifying Google Apps SHA-256...")
                uiState.update { it.copy(gappsFilePath = v.locationId, gappsSha256 = v.sha256Hex) }
            }
            val dev = activeDevice; val mode = dev?.let(AndroidUsbHelper::classify)
            when {
                mode is SamsungUsbMode.RecoveryAdb -> uiState.update { it.copy(osSideloadCompletedForGapps = true, pipelineStage = AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD, transferBanner = null, pipelineMessage = null) }
                dev != null && mode is SamsungUsbMode.Adb -> {
                    adbReboot(dev, RebootTarget.RECOVERY, "GApps Recovery Reboot", 12_000)
                    uiState.update { it.copy(osSideloadCompletedForGapps = true, pipelineStage = AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD, pipelineMessage = null, transferBanner = ActiveTransferBanner("Rebooting target phone into Custom Recovery...", "Wait ~10s, then follow Step 4B below to install Google Apps!", indeterminate = true, cancellable = true, placement = BannerPlacement.STEP_4_SIDELOAD)) }
                    watchForUsbMode(WatchTarget.RECOVERY_ADB)
                }
                else -> {
                    uiState.update { it.copy(osSideloadCompletedForGapps = true, pipelineStage = AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD) }
                    setMsg("Google Apps verified! Boot your target phone into Custom Recovery and plug in USB.")
                }
            }
        }
    }

    private fun checkCachedArtifacts(entry: OsCatalogEntry) {
        lifecycleScope.launch {
            suspend fun verifyCached(art: OsArtifact?) = art?.let { a ->
                ArtifactDownloader.findStoredArtifact(applicationContext, a)?.let { ArtifactDownloader.verifyStoredSha256(applicationContext, it, a.sha256Hex) }
            }
            val rec = verifyCached(entry.recoveryArtifact)
            val ota = verifyCached(entry.otaZipArtifact.takeIf { entry.tier != OsTier.STOCK_RECOVERY_ANCHOR })
            val extras = buildMap { entry.additionalFlashArtifacts.forEach { a -> verifyCached(a)?.let { put(a.targetPartition, it.locationId) } } }
            uiState.update { if (it.selectedOsId == entry.id) it.copy(recoveryFilePath = rec?.locationId, recoverySha256 = rec?.sha256Hex, extraFlashPaths = extras, otaZipFilePath = ota?.locationId, otaZipSha256 = ota?.sha256Hex) else it }
        }
    }

    // ---- Mode watcher, persistence & manual lookup ----
    private fun watchForUsbMode(target: WatchTarget) {
        watchJob?.cancel()
        watchJob = lifecycleScope.launch {
            val label = when (target) { WatchTarget.DOWNLOAD_MODE -> "Download Mode"; WatchTarget.FASTBOOT -> "Fastboot"; WatchTarget.RECOVERY_ADB -> "Custom Recovery" }
            appendLog("Watching for $label...")
            repeat(if (target == WatchTarget.RECOVERY_ADB) 80 else 28) { tick ->
                delay(1500)
                val match = usbManager.deviceList.values.firstOrNull { d ->
                    when (val m = AndroidUsbHelper.classify(d)) {
                        is SamsungUsbMode.DownloadMode -> target == WatchTarget.DOWNLOAD_MODE
                        is SamsungUsbMode.Fastboot -> target == WatchTarget.FASTBOOT
                        is SamsungUsbMode.RecoveryAdb -> target == WatchTarget.RECOVERY_ADB
                        else -> false
                    }
                }
                if (match != null) { appendLog("Detected $label (${match.vidPid()})"); scanUsbDevices(true); return@launch }
                if (tick % 3 == 2 && usbManager.deviceList.isEmpty() && uiState.value.shizukuState == ShizukuState.READY) runCatching { ShizukuUsbController.ensureHostAndSourceRole(usbManager) }
            }
            if (target != WatchTarget.RECOVERY_ADB && uiState.value.pipelineStage != AutoPipelineStage.IDLE) {
                uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE, transferBanner = null) }
                setMsg("$label didn't reconnect over USB after 40s. Make sure your USB cable is seated firmly and Host + Charging is enabled.", warn = true)
                OtgSessionService.stop(this@MainActivity)
            }
        }
    }

    private fun verifiedPrefs() = applicationContext.getSharedPreferences("otg_verified_devices", Context.MODE_PRIVATE)
    private fun saveLastInspectedDevice(model: String, codename: String, bl: String, unlocked: Boolean) {
        verifiedPrefs().edit().putString("last_model", model.trim()).putString("last_codename", codename.trim().lowercase()).putString("last_bl", bl.trim()).apply {
            if (unlocked) putString("last_unlocked_sig", "${model.trim().uppercase()}|${bl.trim().uppercase()}")
        }.apply()
    }
    private fun isPreviouslyVerifiedUnlocked(model: String, bl: String): Boolean {
        val saved = verifiedPrefs().getString("last_unlocked_sig", null) ?: return false
        val m = model.trim().uppercase()
        return saved == "$m|${bl.trim().uppercase()}" || saved.startsWith("$m|")
    }

    private fun lookupManualDownloadModeDevice(query: String) {
        val raw = query.trim(); if (raw.isBlank()) return
        val lower = raw.lowercase()
        val idx = uiState.value.globalDeviceIndex
        val hit = idx.firstOrNull { it.codename.equals(raw, true) || it.name.equals(raw, true) || "${it.vendor} ${it.name}".equals(raw, true) }
            ?: idx.firstOrNull { "${it.vendor} ${it.name} ${it.codename}".lowercase().contains(lower) }
        val profile = if (hit != null) {
            val unlocked = isPreviouslyVerifiedUnlocked(hit.name, "")
            InspectedDeviceProfile(
                codename = hit.codename.lowercase(), rawCodename = hit.codename, model = hit.name, manufacturer = hit.vendor,
                brand = hit.vendor, marketName = hit.name, flashLocked = if (unlocked) false else null,
                trebleEnabled = !hit.vendor.equals("samsung", true), deviceBanner = "manual::${hit.codename}", inspectedViaAdb = unlocked,
            )
        } else {
            val sam = DeviceRegistry.resolveSamsungQuery(raw)
            val isSam = raw.uppercase().startsWith("SM-") || uiState.value.modeLabel == "DOWNLOAD_MODE" || sam?.first?.startsWith("SM-") == true
            val (model, code, vendor) = if (isSam && sam != null) Triple(sam.first, sam.second, "samsung") else DeviceRegistry.resolve(lower, raw).let { Triple(raw, it.canonicalCodename, it.vendor) }
            val unlocked = isPreviouslyVerifiedUnlocked(model, "")
            InspectedDeviceProfile(
                codename = code.lowercase(), rawCodename = if (!isSam) raw else code, model = model, manufacturer = vendor, brand = vendor,
                flashLocked = if (unlocked) false else null, trebleEnabled = !isSam, deviceBanner = "manual::$model", inspectedViaAdb = unlocked,
            )
        }
        uiState.update { it.copy(inspectedDevice = profile, catalogError = null) }
        setMsg("Searching compatible OS builds for ${profile.model} (${profile.rawCodename.ifBlank { profile.codename }})...")
        appendLog("Selected target manually: ${profile.manufacturer} ${profile.model} (${profile.rawCodename.ifBlank { profile.codename }})")
        fetchLiveCatalog(profile)
    }

    // ---- Odin/LOKE, Fastboot & Sideload execution ----
    private fun probeDownloadModeDvifOnly() = launchOp(onError = { e -> appendLog("DVIF probe note: ${e.message}") }) {
        uiState.update { it.copy(busy = true) }; setMsg("Identifying Samsung phone in Download Mode...")
        val dev = activeDevice ?: return@launchOp
        val dvif = withUsb(dev) { LokeReadOnlyClient(it.transport, sessionSetupDelayMs = 0L).queryDeviceInfoOptional() }
        if (dvif != null && !dvif.model.isNullOrBlank()) {
            val model = dvif.model!!; val bl = dvif.bootloaderVersion.orEmpty()
            val code = DeviceRegistry.inferSamsungCodenameFromModel(model) ?: "unknown"
            val unlocked = isPreviouslyVerifiedUnlocked(model, bl)
            val p = InspectedDeviceProfile(codename = code, model = model, manufacturer = "samsung", brand = "samsung", bootloaderVersion = bl, androidRelease = if (bl.isNotBlank()) "12" else "", salesCode = dvif.salesCode.orEmpty(), flashLocked = if (unlocked) false else null, deviceBanner = "dvif::$model", inspectedViaAdb = unlocked)
            uiState.update { it.copy(dvifSummary = "$model · BL ${bl.ifBlank { "?" }}", inspectedDevice = p) }
            setMsg("Download Mode ready ($model)! Choose your OS below and tap Flash.")
            appendLog("DVIF pre-handshake identified $model ($code) BL=$bl CSC=${dvif.salesCode} previouslyUnlocked=$unlocked")
            if (code != "unknown") fetchLiveCatalog(p)
        } else {
            val prefs = verifiedPrefs()
            val lastCode = prefs.getString("last_codename", null); val lastBl = prefs.getString("last_bl", "").orEmpty()
            val fromCache = if (lastCode.isNullOrBlank()) ArtifactDownloader.findNewestCachedZip(applicationContext)?.let { DeviceRegistry.inferSamsungFromFilename(it.displayName) } else null
            val model = prefs.getString("last_model", null) ?: fromCache?.first
            val code = lastCode ?: fromCache?.second
            if (!model.isNullOrBlank() && !code.isNullOrBlank()) {
                val unlocked = isPreviouslyVerifiedUnlocked(model, lastBl)
                val p = InspectedDeviceProfile(codename = code, model = model, manufacturer = "samsung", brand = "samsung", bootloaderVersion = lastBl, androidRelease = if (lastBl.isNotBlank()) "12" else "", flashLocked = if (unlocked) false else null, deviceBanner = "download::$model", inspectedViaAdb = unlocked)
                uiState.update { it.copy(inspectedDevice = p) }
                setMsg("Download Mode ready ($model)! Choose your OS below and tap Flash.")
                appendLog("Download Mode matched $model ($code) without burning Odin session (previouslyUnlocked=$unlocked)")
                fetchLiveCatalog(p)
            } else setMsg("Download Mode connected! Enter your Samsung model (e.g. SM-G975F or S10+) in Step 2 below to load compatible OS builds.")
        }
    }

    private fun runLokePitDump(rebootAfter: Boolean) = launchOp(
        stopServiceOnDone = true,
        onError = { e -> appendLog("Download Mode error: ${e.message}"); setMsg("Download Mode check error: ${e.message}", warn = true) },
    ) {
        uiState.update { it.copy(busy = true, transferBanner = ActiveTransferBanner("Checking Download Mode...", "Reading phone model & partition table", indeterminate = true, cancellable = true)) }
        suspend fun runWith(transport: UsbBulkTransport) {
            val client = LokeReadOnlyClient(transport, sessionSetupDelayMs = if (uiState.value.demoMode) 0L else 3000L)
            client.queryDeviceInfoOptional()?.let { dvif ->
                uiState.update { it.copy(dvifSummary = "${dvif.model ?: "?"} · BL ${dvif.bootloaderVersion ?: "?"}") }
                appendLog("DVIF: ${dvif.model} BL=${dvif.bootloaderVersion} CSC=${dvif.salesCode}")
                if (uiState.value.catalogEntries.isEmpty() && !dvif.model.isNullOrBlank()) {
                    DeviceRegistry.inferSamsungCodenameFromModel(dvif.model!!)?.let { code ->
                        val p = InspectedDeviceProfile(codename = code, model = dvif.model!!, manufacturer = "samsung", brand = "samsung", bootloaderVersion = dvif.bootloaderVersion.orEmpty(), salesCode = dvif.salesCode.orEmpty(), deviceBanner = "dvif::${dvif.model}", inspectedViaAdb = false)
                        if (uiState.value.inspectedDevice == null) uiState.update { it.copy(inspectedDevice = p) }
                        fetchLiveCatalog(p)
                    }
                }
            }
            client.handshake(); val sess = client.beginSession(); val dump = client.dumpPit(); client.endSession(rebootAfter)
            uiState.update { it.copy(lokeVersion = sess.protocolVersion, pitData = dump.parsed) }
            setMsg("Download Mode link VERIFIED (${dump.parsed.entries.size} partitions ready)! Pick an OS below to install.")
            appendLog("Verified Download Mode: Loke v${sess.protocolVersion}, ${dump.parsed.entries.size} PIT entries.")
        }
        if (uiState.value.demoMode) runWith(DemoHardware.createLokeTransport())
        else {
            val dev = activeDevice ?: error("No Download Mode phone connected.")
            OtgSessionService.start(this@MainActivity, "Checking Download Mode")
            withUsb(dev) { runWith(it.transport) }
        }
    }

    private fun runFastbootRecoveryFlash(chainSideloadWatch: Boolean) {
        val st = uiState.value; val os = st.selectedOs ?: return
        val recPath = st.recoveryFilePath; val recArt = os.recoveryArtifact
        if (recPath == null || recArt == null) return setMsg("Download verified Recovery image first.", warn = true)
        launchOp(stopServiceOnDone = true, keepWaitingBanner = true, onError = { e ->
            appendLog("Fastboot flash error: ${e.message}"); uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE, transferBanner = null) }; setMsg("Fastboot flash error: ${e.message}", warn = true)
        }) {
            uiState.update { it.copy(busy = true, transferBanner = ActiveTransferBanner("Flashing ${recArt.targetPartition} via Fastboot...", "Do not unplug USB cable", indeterminate = true, placement = BannerPlacement.STEP_3_FLASH_RECOVERY)) }
            val recBytes = ArtifactDownloader.readAllBytes(applicationContext, recPath)
            val dev = activeDevice ?: error("Phone must be in Fastboot mode.")
            OtgSessionService.start(this@MainActivity, "Flashing Recovery via Fastboot")
            withUsb(dev) { opened ->
                require(opened.mode is SamsungUsbMode.Fastboot) { "Phone must be in Fastboot mode." }
                val fb = FastbootClient(opened.transport, onInfo = { appendLog("Fastboot: $it") })
                for (extra in os.additionalFlashArtifacts) {
                    val p = st.extraFlashPaths[extra.targetPartition] ?: ArtifactDownloader.findStoredArtifact(applicationContext, extra)?.locationId
                        ?: error("Missing required boot-stack image '${extra.filename}'. Tap Download & Install again.")
                    flashFastbootPart(fb, extra.targetPartition, ArtifactDownloader.readAllBytes(applicationContext, p), extra.sha256Hex, "Flashing boot-stack")
                }
                flashFastbootPart(fb, recArt.targetPartition, recBytes, recArt.sha256Hex, "Flashing")
                fb.rebootRecovery()
            }
            if (chainSideloadWatch) {
                uiState.update { it.copy(pipelineStage = AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD, transferBanner = ActiveTransferBanner("Waiting for Custom Recovery...", "Keep USB plugged in while Recovery loads (~10s)", indeterminate = true, cancellable = true, placement = BannerPlacement.STEP_4_SIDELOAD)) }
                setMsg("Recovery installed! On your target phone:\n1. Wait for Custom Recovery to load\n2. Tap Factory Reset -> Format data\n3. Tap Apply update -> Apply from ADB (OS installs automatically!)")
                watchForUsbMode(WatchTarget.RECOVERY_ADB)
            }
        }
    }

    private fun runControlledRecoveryFlash(dryRun: Boolean, chainSideloadWatch: Boolean = false) {
        val st = uiState.value; val os = st.selectedOs ?: return
        val recPath = st.recoveryFilePath; val expectedSha = os.recoveryArtifact?.sha256Hex ?: st.recoverySha256
        if (recPath == null || expectedSha == null) return setMsg("Tap 'Install' to download verified Recovery first.", warn = true)
        val meta = st.inspectedDevice?.let(::resolveMeta)
        launchOp(stopServiceOnDone = true, keepWaitingBanner = true, onError = { e ->
            appendLog("Recovery flash error: ${e.message}"); uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE, transferBanner = null) }; setMsg("Recovery flash error: ${e.message}", warn = true)
        }) {
            uiState.update { it.copy(busy = true, transferBanner = ActiveTransferBanner(if (dryRun) "Dry-Run Recovery Flash" else "Installing Recovery...", "Do not unplug USB cable", indeterminate = true, placement = BannerPlacement.STEP_3_FLASH_RECOVERY)) }
            val imageBytes = ArtifactDownloader.readAllBytes(applicationContext, recPath)
            suspend fun runWith(transport: UsbBulkTransport) {
                val writer = LokeControlledWriter(transport, sessionSetupDelayMs = if (dryRun || st.demoMode) 0L else 3000L)
                writer.handshake(); val sess = writer.beginSession(); val pit = writer.dumpPit().parsed
                uiState.update { it.copy(lokeVersion = sess.protocolVersion, pitData = pit) }
                val eta = TransferEtaTracker(imageBytes.size.toLong())
                val report = writer.flashAllowedPartition(sess, pit, "RECOVERY", imageBytes, expectedSha, allowVbmeta = false, dryRun = dryRun || st.demoMode) { p ->
                    val s = eta.update(p.bytesSent)
                    uiState.update { it.copy(transferBanner = ActiveTransferBanner(if (p.dryRun) "[Dry-Run] Flashing Recovery" else "Flashing Recovery (${p.sliceIndex}/${p.totalSlices})", "Do not unplug USB cable", s.percent, s.formatSpeed(), s.formatEta(), placement = BannerPlacement.STEP_3_FLASH_RECOVERY)) }
                }
                if (!dryRun && chainSideloadWatch) {
                    val gate = CompletableDeferred<RecoveryRebootAction>(); pendingRecoveryRebootGate = gate
                    appendLog("RECOVERY flash complete (${report.bytesWritten} B). Waiting for user to hold Recovery buttons in Step 4...")
                    uiState.update { it.copy(pipelineStage = AutoPipelineStage.WAITING_USER_HOLD_RECOVERY_REBOOT, pipelineMessage = null, isWarningMessage = false, transferBanner = null) }
                    val action = try { gate.await() } finally { if (pendingRecoveryRebootGate === gate) pendingRecoveryRebootGate = null }
                    when (action) {
                        RecoveryRebootAction.REBOOT_WHILE_HOLDING -> {
                            runCatching { writer.endSession(rebootDevice = true) }.onFailure { appendLog("Odin reboot note: ${it.message}") }
                            uiState.update { it.copy(pipelineStage = AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD, pipelineMessage = null, isWarningMessage = false, transferBanner = ActiveTransferBanner("Waiting for Custom Recovery...", "Keep holding buttons ~12s past the warning screen until Custom Recovery opens!", indeterminate = true, cancellable = true, placement = BannerPlacement.STEP_4_SIDELOAD)) }
                            watchForUsbMode(WatchTarget.RECOVERY_ADB)
                        }
                        RecoveryRebootAction.CLOSE_FOR_MANUAL_RESET -> {
                            runCatching { writer.endSession(rebootDevice = false) }.onFailure { appendLog("Odin close note: ${it.message}") }
                            val combo = meta?.recoveryButtonCombo() ?: "Hold Volume Down + Power until screen turns black, then immediately hold Volume Up + Bixby + Power"
                            uiState.update { it.copy(pipelineStage = AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD, transferBanner = ActiveTransferBanner("Waiting for Custom Recovery...", combo, indeterminate = true, cancellable = true, placement = BannerPlacement.STEP_4_SIDELOAD)) }
                            setMsg("Odin closed safely! Now on your target phone (keep USB plugged in): $combo until Custom Recovery opens!")
                            watchForUsbMode(WatchTarget.RECOVERY_ADB)
                        }
                        RecoveryRebootAction.CANCEL -> { runCatching { writer.endSession(false) }; uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE) } }
                    }
                } else {
                    writer.endSession(false); appendLog("RECOVERY flash complete (${report.bytesWritten} B, dryRun=${report.dryRun}).")
                }
            }
            if (dryRun || st.demoMode) runWith(DemoHardware.createLokeTransport())
            else {
                val dev = activeDevice ?: error("Phone must be in Download Mode.")
                OtgSessionService.start(this@MainActivity, "Installing Recovery")
                withUsb(dev) { require(it.mode is SamsungUsbMode.DownloadMode) { "Phone must be in Download Mode." }; runWith(it.transport) }
            }
        }
    }

    private fun runOtgSideload(forGapps: Boolean = false) {
        val zipPath = if (forGapps) uiState.value.gappsFilePath else uiState.value.otaZipFilePath
        if (zipPath == null) {
            uiState.update { it.copy(sideloadErrorBanner = if (forGapps) "Download Google Apps (MindTheGapps) first in Step 2." else "Download the OS file first.") }
            return
        }
        val label = if (forGapps) "Google Apps (MindTheGapps)" else (uiState.value.selectedOs?.provider ?: "OS")
        launchOp(stopServiceOnDone = true, onError = { e ->
            appendLog("Sideload ($label) error: ${e.message}")
            val raw = e.message.orEmpty()
            val msg = if (raw.contains("timed out", true) || raw.contains("AUTH", true)) "Target phone is not in 'Apply from ADB' mode yet. On your target phone tap: Apply update -> Apply from ADB (wait until the bottom says 'Now send the package...'), then tap Install again!" else "Install stream error: $raw"
            uiState.update { it.copy(sideloadErrorBanner = msg) }
        }) {
            uiState.update { it.copy(busy = true, sideloadErrorBanner = null, transferBanner = ActiveTransferBanner("Connecting to Custom Recovery ($label)...", "Make sure target phone is in Apply update -> Apply from ADB", indeterminate = true, cancellable = true, placement = BannerPlacement.STEP_4_SIDELOAD)) }
            val dev = activeDevice ?: error("Connect target phone in Recovery -> Apply update -> Apply from ADB.")
            withUsb(dev) { opened ->
                require(opened.mode is SamsungUsbMode.RecoveryAdb || opened.mode is SamsungUsbMode.Adb) { "Phone must be in Custom Recovery (Apply from ADB)." }
                val reader = withContext(Dispatchers.IO) { ArtifactDownloader.openRandomAccessReader(applicationContext, zipPath) }
                OtgSessionService.start(this@MainActivity, "Installing $label")
                try {
                    val client = AdbSideloadClient(opened.transport, { AdbRsaSigner.signToken(applicationContext, it) }, { AdbRsaSigner.publicKeyBytes(applicationContext) }, { appendLog("Sideload ($label): $it") })
                    val eta = TransferEtaTracker(reader.sizeBytes)
                    val res = client.sideload(reader.sizeBytes, { off, len -> withContext(Dispatchers.IO) { reader.readSlice(off, len) } }) { p ->
                        val s = eta.update(p.bytesServed, p.totalBytes)
                        uiState.update {
                            it.copy(transferBanner = ActiveTransferBanner(
                                title = "Installing $label (${s.percent}%)",
                                subtitle = if (forGapps) "If target asks 'Signature verification failed — Install anyway?', tap YES!" else "Do NOT unplug USB cable — target may pause 2–4 min at 47% verifying",
                                percent = s.percent, speedLabel = s.formatSpeed(), etaLabel = s.formatEta(), placement = BannerPlacement.STEP_4_SIDELOAD,
                            ))
                        }
                    }
                    val ok = res.outcome == SideloadOutcome.AWAITING_VISUAL_STATUS_0
                    val nextGapps = !forGapps && ok && uiState.value.includeGapps && uiState.value.gappsFilePath != null
                    uiState.update {
                        it.copy(
                            pipelineStage = if (ok && !nextGapps) AutoPipelineStage.IDLE else AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD,
                            osSideloadCompletedForGapps = nextGapps, sideloadErrorBanner = if (ok) null else res.message,
                            pipelineMessage = null, isWarningMessage = false,
                            installCompletedOsTitle = when {
                                !ok || nextGapps -> it.installCompletedOsTitle
                                forGapps -> "${it.selectedOs?.title ?: "Custom OS"} + Google Apps (MindTheGapps)"
                                else -> it.selectedOs?.title ?: "your new OS"
                            },
                        )
                    }
                    appendLog("Sideload ($label) done (${res.outcome}): ${res.message}")
                } finally { runCatching { reader.close() } }
            }
        }
    }

    private fun openExternalUrl(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.onFailure { appendLog("Could not open link $url: ${it.message}") }
    }

    companion object { private const val ACTION_USB_PERMISSION = "dev.muhibkarim.samsungotg.app.USB_PERMISSION" }
}
