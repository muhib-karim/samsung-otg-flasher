package dev.muhibkarim.samsungotg.app.ui

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import rikka.shizuku.Shizuku
import kotlinx.coroutines.CancellationException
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
    val subtitle: String? = null,
    val percent: Int = 0,
    val speedLabel: String = "—",
    val etaLabel: String = "",
    val indeterminate: Boolean = false,
    val cancellable: Boolean = false,
    val secondaryActionLabel: String? = null,
)

data class UiState(
    val busy: Boolean = false,
    val demoMode: Boolean = false,
    val deviceSummary: String = "Plug your target Samsung phone in with a USB-C cable.",
    val modeLabel: String = "DISCONNECTED",
    val hostBatteryPercent: Int = 80,
    val hostFreeStorageGb: Double = 32.0,
    val shizukuState: ShizukuState = ShizukuState.NOT_RUNNING,
    val availableUpdate: AppReleaseInfo? = null,
    val checkingUpdate: Boolean = false,
    val updateStatusMessage: String? = null,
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
    val showAdvanced: Boolean = false,
    val lokeVersion: Int? = null,
    val dvifSummary: String? = null,
    val pitData: PitData? = null,
    val pipelineStage: AutoPipelineStage = AutoPipelineStage.IDLE,
    val pipelineMessage: String? = null,
    val isWarningMessage: Boolean = false,
    val transferBanner: ActiveTransferBanner? = null,
    val sideloadStatusBanner: String? = null,
    val logs: List<String> = listOf("Ready (v${BuildConfig.VERSION_NAME}). Connect your target phone via USB-C."),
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
            warnings = listOf(
                "Requires Stock Android 12 firmware baseline before install.",
                "Keep target phone >=50% charged through first reboot.",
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
    // Set BEFORE auto-inspect and NEVER cleared on error — prevents infinite button-locking retry loops!
    private var attemptedAutoInspectDeviceName: String? = null
    private var permissionRequestedFor: String? = null
    @Volatile
    private var activeTransport: AndroidUsbBulkTransport? = null
    private var activeRunSeq: Long = 0L
    private var activeJob: Job? = null
    private var watchJob: Job? = null
    private var idleScanJob: Job? = null
    private var lastAutoRoleSwitchMs: Long = 0L
    private var pendingUpdateApkPath: String? = null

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
            if (granted) {
                tryAutoSwitchUsbHost(manual = true)
            }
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
        // Ensure dark clock/battery status-bar icons on light background
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }
        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
        refreshHostTelemetry()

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
                SimpleFlasherScreen(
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
                    onCheckAppUpdate = { checkForAppUpdate(manual = true) },
                    onOneTapAutoCheck = { runOneTapAutoCheck(skipAdbInspect = false) },
                    onOneTapDownloadAndFlash = { runOneTapDownloadAndFlash() },
                    onSelectOs = { selectOs(it) },
                    onUpdateVisual = { updater -> uiState.update { it.copy(visualConfirmations = updater(it.visualConfirmations)) } },
                    onToggleUnlockWizard = { uiState.update { it.copy(showUnlockWizard = !it.showUnlockWizard) } },
                    onToggleAdvanced = { uiState.update { it.copy(showAdvanced = !it.showAdvanced) } },
                    onStartDemo = { startDemo() },
                    onReadOnlyPitTest = { runLokePitDump(rebootAfter = false) },
                    onFlashRecoveryDryRun = { runControlledRecoveryFlash(dryRun = true) },
                    onRunSideload = { runOtgSideload() },
                    onClearLog = { uiState.update { it.copy(logs = emptyList()) } },
                )
            }
        }
        checkForAppUpdate(manual = false)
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
                    it.copy(
                        pipelineMessage = "Switching USB-C port to Host + Charge Connected Device via Shizuku...",
                        isWarningMessage = false,
                    )
                }
            }
            when (val res = ShizukuUsbController.ensureHostAndSourceRole(usbManager)) {
                is UsbRoleSwitchResult.Switched -> {
                    appendLog("Shizuku switched USB port '${res.portId}' to Host + Power Source!")
                    uiState.update {
                        it.copy(
                            pipelineMessage = "Auto-switched USB to Host + Charging! Detecting phone...",
                            isWarningMessage = false,
                        )
                    }
                    delay(1200)
                    scanUsbDevices(autoTrigger = true, manual = manual)
                }
                is UsbRoleSwitchResult.AlreadyHostSource -> {
                    appendLog("USB port '${res.portId}' is already Host + Power Source.")
                    if (manual) scanUsbDevices(autoTrigger = true, manual = true)
                }
                is UsbRoleSwitchResult.NoCableConnected -> {
                    if (manual) {
                        appendLog("Shizuku USB check: no USB-C cable reported connected.")
                        uiState.update {
                            it.copy(
                                pipelineMessage = "No USB-C cable detected in port yet. Plug your target phone in and it will switch automatically.",
                                isWarningMessage = false,
                            )
                        }
                    }
                }
                is UsbRoleSwitchResult.Unavailable -> {
                    appendLog("Auto USB switch note: ${res.reason}")
                    if (manual) {
                        uiState.update {
                            it.copy(
                                pipelineMessage = "Couldn't switch USB role automatically (${res.reason}). Tap 'Open Android USB Settings' and turn ON 'Charge connected device' + switch 'USB controlled by'.",
                                isWarningMessage = true,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun checkForAppUpdate(manual: Boolean) {
        lifecycleScope.launch {
            uiState.update {
                it.copy(
                    checkingUpdate = true,
                    updateStatusMessage = if (manual) "Checking GitHub Releases..." else it.updateStatusMessage,
                )
            }
            val latest = runCatching { AppUpdateChecker.fetchLatestRelease() }.getOrNull()
            if (latest != null && AppUpdateChecker.isNewerVersion(BuildConfig.VERSION_NAME, latest.versionName)) {
                appendLog("App update available: ${latest.tagName} (${latest.apkSizeBytes / (1024 * 1024)} MB)")
                uiState.update {
                    it.copy(
                        checkingUpdate = false,
                        availableUpdate = latest,
                        updateStatusMessage = "Update ${latest.tagName} is ready!",
                    )
                }
            } else {
                uiState.update {
                    it.copy(
                        checkingUpdate = false,
                        availableUpdate = null,
                        updateStatusMessage = if (manual) {
                            if (latest == null) "Could not reach GitHub Releases." else "You're on the latest version (v${BuildConfig.VERSION_NAME})."
                        } else null,
                    )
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
                            ),
                        )
                    }
                }
                appendLog("Verified update APK: ${apkFile.name} (${apkFile.length()} B)")
                if (!InAppUpdater.canRequestPackageInstalls(this@MainActivity)) {
                    pendingUpdateApkPath = apkFile.absolutePath
                    uiState.update {
                        it.copy(
                            updateStatusMessage = "Turn ON 'Allow from this source' once, then tap Back — update installs automatically!",
                        )
                    }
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
                if (activeRunSeq == runId) {
                    uiState.update { it.copy(busy = false, transferBanner = null) }
                }
            }
        }
    }

    private fun cancelActiveOperation() {
        activeRunSeq++
        closeActiveTransport()
        activeJob?.cancel()
        watchJob?.cancel()
        OtgSessionService.stop(this)
        uiState.update {
            it.copy(
                busy = false,
                pipelineStage = AutoPipelineStage.IDLE,
                transferBanner = null,
                pipelineMessage = "Cancelled. Tap 'Boot Download Mode' or 'Retry' whenever ready.",
                isWarningMessage = false,
            )
        }
        appendLog("User cancelled active operation (USB transport closed immediately).")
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
                    // When Shizuku is ready and a USB-C cable defaults to device/sink, auto-switch to Host+Source!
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
        val dev = allDevices.firstOrNull { it.vendorId in AndroidUsbHelper.SUPPORTED_VIDS }
        if (dev == null) {
            activeDevice = null
            val summary = if (allDevices.isEmpty()) {
                when (uiState.value.shizukuState) {
                    ShizukuState.READY ->
                        "Plug your target phone in via USB-C — Auto USB Host mode is active."
                    ShizukuState.NEEDS_PERMISSION ->
                        "Tap 'Enable Auto USB Host Mode (Shizuku)' below once so this app switches USB mode automatically."
                    ShizukuState.NOT_RUNNING ->
                        "Plug your target phone in via USB-C. If not detected, tap 'Open Android USB Settings' below and turn ON 'Charge connected device'."
                }
            } else {
                val listed = allDevices.joinToString { "${it.productName ?: "USB"}(0x${it.vendorId.toString(16)}:0x${it.productId.toString(16)})" }
                "USB device seen, not Samsung/Recovery: $listed"
            }
            val changed = uiState.value.deviceSummary != summary || uiState.value.modeLabel != "DISCONNECTED"
            uiState.update {
                it.copy(
                    demoMode = false,
                    deviceSummary = summary,
                    modeLabel = "DISCONNECTED",
                )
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
        uiState.update {
            it.copy(
                pipelineMessage = "Tap 'OK' on the Android USB permission popup to continue.",
                isWarningMessage = false,
            )
        }
        appendLog("Requested USB permission for 0x${dev.vendorId.toString(16)}:0x${dev.productId.toString(16)}")
    }

    private fun onUsbAuthorized(dev: UsbDevice) {
        // Clear any stale "Tap OK on USB permission popup" notice immediately
        if (uiState.value.pipelineMessage?.contains("USB permission popup", ignoreCase = true) == true) {
            uiState.update { it.copy(pipelineMessage = null, isWarningMessage = false) }
        }
        val mode = AndroidUsbHelper.classify(dev)
        val stage = uiState.value.pipelineStage
        when (mode) {
            is SamsungUsbMode.Adb -> {
                if (!uiState.value.busy && attemptedAutoInspectDeviceName != dev.deviceName) {
                    attemptedAutoInspectDeviceName = dev.deviceName
                    inspectDeviceAndLoadCatalog(manual = false)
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
                } else if (!uiState.value.busy && uiState.value.pitData == null && attemptedAutoInspectDeviceName != dev.deviceName) {
                    attemptedAutoInspectDeviceName = dev.deviceName
                    runLokePitDump(rebootAfter = false)
                }
            }
            is SamsungUsbMode.RecoveryAdb -> {
                if (stage == AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD) {
                    watchJob?.cancel()
                    uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE, pipelineMessage = "Recovery connected! Installing OS now...", isWarningMessage = false) }
                    runOtgSideload()
                }
            }
            is SamsungUsbMode.CdcAcm -> {
                uiState.update {
                    it.copy(
                        pipelineMessage = "Samsung phone connected (USB Debugging OFF). Tap 'Boot Download Mode Directly' below — no debugging popup needed!",
                        isWarningMessage = false,
                    )
                }
            }
            is SamsungUsbMode.Unknown -> {
                uiState.update {
                    it.copy(
                        pipelineMessage = "USB connected (0x${dev.vendorId.toString(16)}:0x${dev.productId.toString(16)}). Turn on USB Debugging on the target phone or boot Download Mode.",
                        isWarningMessage = true,
                    )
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
        val friendly = when (mode) {
            is SamsungUsbMode.Adb -> "Samsung Phone Connected (Normal Mode)"
            is SamsungUsbMode.DownloadMode -> "Samsung Phone Connected (Download Mode)"
            is SamsungUsbMode.RecoveryAdb -> "Custom Recovery Connected (Ready to Install OS)"
            is SamsungUsbMode.CdcAcm -> "Samsung Phone Connected (USB Debugging Off)"
            is SamsungUsbMode.Unknown -> "USB Device Connected"
        }
        uiState.update {
            it.copy(
                demoMode = false,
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
                deviceSummary = "Demo Phone · Galaxy S10+ (SM-G975F)",
                modeLabel = "DEMO:ADB",
                inspectedDevice = DemoHardware.demoProfile,
                pitData = null,
                lokeVersion = null,
                pipelineMessage = "Demo Mode active — preview the workflow below.",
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
                        secondaryActionLabel = "Skip Popup -> Boot Download Mode",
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
                                                    title = "Tap 'Allow' on your S10+ (${sec}s)",
                                                    subtitle = "Unlock S10+ -> tick 'Always allow' -> tap 'Allow'. No popup? Tap below to skip straight to Download Mode!",
                                                    indeterminate = true,
                                                    cancellable = true,
                                                    secondaryActionLabel = "Skip Popup -> Boot Download Mode",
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
                val profile = inspector.inspect()
                countdownJob?.cancel()
                attemptedAutoInspectDeviceName = dev.deviceName
                uiState.update {
                    it.copy(
                        inspectedDevice = profile,
                        pipelineMessage = "Connected to ${profile.model} (${profile.codename}) — choose an OS below!",
                        isWarningMessage = false,
                    )
                }
                appendLog("Inspected ${profile.model} (${profile.codename}) A${profile.androidRelease} BL=${profile.bootloaderVersion} Batt=${profile.batteryPercent}% Locked=${profile.flashLocked} Accounts=${profile.detectedAccountsCount}")
                fetchLiveCatalog(profile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                appendLog("Inspect failed: ${e.message}")
                val friendlyErr = when {
                    sawUserPrompt ->
                        "No USB debugging approval received from S10+. Tap 'Boot Download Mode' below (works with ZERO popup!) — or on S10+ go to Developer Options -> 'Revoke USB debugging authorizations' and tap Retry."
                    e.message?.contains("bulkIn", ignoreCase = true) == true || e.message?.contains("timed out", ignoreCase = true) == true ->
                        "S10+ didn't answer USB debugging. Tap 'Boot Download Mode' below (works without any popup!), or unlock S10+ & tap Retry."
                    else ->
                        "Couldn't read phone over ADB (${e.message}). Tap 'Boot Download Mode' or 'Retry'."
                }
                uiState.update {
                    it.copy(
                        pipelineMessage = friendlyErr,
                        isWarningMessage = true,
                    )
                }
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
                    transferBanner = ActiveTransferBanner(
                        title = "Entering Download Mode...",
                        subtitle = "Switching target phone automatically",
                        indeterminate = true,
                        cancellable = true,
                    ),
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
                            pipelineMessage = "Download Mode verified (Demo): ${pit.parsed.entries.size} partitions OK!",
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
                            appendLog("ADB reboot skipped (${e.message}) — switching to zero-popup Samsung AT command...")
                        } finally {
                            opened.transport.close()
                        }
                    }
                }

                if (!rebootSent) {
                    val cdc = AndroidUsbHelper.openCdcDataInterface(usbManager, dev)
                        ?: error("Couldn't reboot phone over USB. Unlock the S10+ and approve USB debugging, or plug in with Stock One UI.")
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
                            transferBanner = ActiveTransferBanner(
                                title = "Waiting for Download Mode...",
                                subtitle = "Phone will connect & load compatible OSes automatically",
                                indeterminate = true,
                                cancellable = true,
                            ),
                        )
                    }
                    watchForUsbMode(targetDownloadMode = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                appendLog("Download Mode check error: ${e.message}")
                uiState.update { it.copy(pipelineStage = AutoPipelineStage.IDLE, pipelineMessage = e.message, isWarningMessage = true, transferBanner = null) }
            } finally {
                if (activeRunSeq == runId) {
                    uiState.update {
                        it.copy(
                            busy = false,
                            transferBanner = if (it.pipelineStage == AutoPipelineStage.IDLE) null else it.transferBanner,
                        )
                    }
                }
            }
        }
    }

    private fun runOneTapDownloadAndFlash() {
        val st = uiState.value
        val os = st.selectedOs ?: return
        if (os.tier == OsTier.STOCK_RECOVERY_ANCHOR) {
            uiState.update { it.copy(pipelineMessage = "Pick LineageOS or /e/OS above for 1-tap phone-to-phone install.", isWarningMessage = true) }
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
                        val verified = ArtifactDownloader.downloadAndVerify(
                            context = applicationContext,
                            artifact = rec,
                            onMirrorLog = { appendLog(it) },
                        ) { prog ->
                            val stats = eta.update(prog.bytesDownloaded, prog.totalBytes)
                            uiState.update {
                                it.copy(
                                    transferBanner = ActiveTransferBanner(
                                        title = if (prog.verifyingSha256) "Verifying Recovery file..." else "Downloading Recovery (${rec.sizeBytes / (1024 * 1024)} MB)",
                                        subtitle = prog.activeMirrorHost?.let { h -> "Mirror: $h" },
                                        percent = stats.percent,
                                        speedLabel = stats.formatSpeed(),
                                        etaLabel = if (prog.verifyingSha256) "checking..." else stats.formatEta(),
                                        indeterminate = prog.verifyingSha256,
                                        cancellable = true,
                                    ),
                                )
                            }
                        }
                        uiState.update { it.copy(recoveryFilePath = verified.file.absolutePath, recoverySha256 = verified.sha256Hex) }
                        appendLog("Verified ${rec.filename} (${verified.sha256Hex.take(12)}...)")
                    }
                }
                if (uiState.value.otaZipSha256 == null) {
                    os.otaZipArtifact?.let { ota ->
                        val eta = TransferEtaTracker(ota.sizeBytes)
                        val verified = ArtifactDownloader.downloadAndVerify(
                            context = applicationContext,
                            artifact = ota,
                            onMirrorLog = { appendLog(it) },
                        ) { prog ->
                            val stats = eta.update(prog.bytesDownloaded, prog.totalBytes)
                            uiState.update {
                                it.copy(
                                    transferBanner = ActiveTransferBanner(
                                        title = if (prog.verifyingSha256) "Verifying OS file..." else "Downloading ${os.provider} ${os.version}",
                                        subtitle = prog.activeMirrorHost?.let { h -> "Mirror: $h" },
                                        percent = stats.percent,
                                        speedLabel = stats.formatSpeed(),
                                        etaLabel = if (prog.verifyingSha256) "checking..." else stats.formatEta(),
                                        indeterminate = prog.verifyingSha256,
                                        cancellable = true,
                                    ),
                                )
                            }
                        }
                        uiState.update { it.copy(otaZipFilePath = verified.file.absolutePath, otaZipSha256 = verified.sha256Hex) }
                        appendLog("Verified ${ota.filename} (${verified.sha256Hex.take(12)}...)")
                    }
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
                if (!safety.canFlashRecovery) {
                    val reason = safety.blockingReasons.firstOrNull() ?: "Complete the checklist below first."
                    uiState.update {
                        it.copy(
                            pipelineMessage = "Files downloaded & verified! Before flashing: $reason",
                            isWarningMessage = true,
                            showUnlockWizard = latest.inspectedDevice?.flashLocked == true,
                        )
                    }
                    return@launch
                }

                val dev = activeDevice ?: error("Target phone disconnected.")
                val mode = AndroidUsbHelper.classify(dev)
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
                            opened.transport.close()
                        }
                    }
                }
                if (!sent) {
                    val cdc = AndroidUsbHelper.openCdcDataInterface(usbManager, dev)
                        ?: error("Could not reboot target phone into Download Mode.")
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
                            pipelineMessage = "Rebooting into Download Mode — Recovery will flash automatically!",
                            isWarningMessage = false,
                            transferBanner = ActiveTransferBanner(
                                title = "Waiting for Download Mode...",
                                subtitle = "Will install Recovery automatically (~10s)",
                                indeterminate = true,
                                cancellable = true,
                            ),
                        )
                    }
                    watchForUsbMode(targetDownloadMode = true)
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
            appendLog("Loading online OS builds for ${profile.codename} (${profile.model})...")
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
                        selectedOsId = entries.firstOrNull { e -> e.tier != OsTier.STOCK_RECOVERY_ANCHOR }?.id ?: entries.firstOrNull()?.id,
                    )
                }
                appendLog("Loaded ${entries.size} compatible OS option(s).")
                uiState.value.selectedOs?.let { checkCachedArtifacts(it) }
                res.sourceErrors.forEach { appendLog("Catalog note: $it") }
            } catch (e: Exception) {
                uiState.update { it.copy(catalogLoading = false) }
                appendLog("Catalog error: ${e.message}")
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
        checkCachedArtifacts(entry)
    }

    private fun checkCachedArtifacts(entry: OsCatalogEntry) {
        lifecycleScope.launch {
            var recPath: String? = null
            var recSha: String? = null
            var otaPath: String? = null
            var otaSha: String? = null
            entry.recoveryArtifact?.let { art ->
                ArtifactDownloader.verifyFileSha256(ArtifactDownloader.cachedFileFor(applicationContext, art), art.sha256Hex)?.let {
                    recPath = it.file.absolutePath
                    recSha = it.sha256Hex
                }
            }
            entry.otaZipArtifact?.takeIf { entry.tier != OsTier.STOCK_RECOVERY_ANCHOR }?.let { art ->
                ArtifactDownloader.verifyFileSha256(ArtifactDownloader.cachedFileFor(applicationContext, art), art.sha256Hex)?.let {
                    otaPath = it.file.absolutePath
                    otaSha = it.sha256Hex
                }
            }
            uiState.update {
                if (it.selectedOsId == entry.id) {
                    it.copy(recoveryFilePath = recPath, recoverySha256 = recSha, otaZipFilePath = otaPath, otaZipSha256 = otaSha)
                } else it
            }
        }
    }

    private fun watchForUsbMode(targetDownloadMode: Boolean) {
        watchJob?.cancel()
        watchJob = lifecycleScope.launch {
            val label = if (targetDownloadMode) "Download Mode" else "Custom Recovery"
            val maxPolls = if (targetDownloadMode) 24 else 80
            appendLog("Watching for $label...")
            repeat(maxPolls) { tick ->
                delay(1500)
                val match = usbManager.deviceList.values.firstOrNull { d ->
                    val m = AndroidUsbHelper.classify(d)
                    if (targetDownloadMode) m is SamsungUsbMode.DownloadMode else m is SamsungUsbMode.RecoveryAdb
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
            if (targetDownloadMode && uiState.value.pipelineStage != AutoPipelineStage.IDLE) {
                uiState.update {
                    it.copy(
                        pipelineStage = AutoPipelineStage.IDLE,
                        transferBanner = null,
                        pipelineMessage = "Download Mode didn't connect over USB-C after 35s. Make sure 'Charge connected device' is ON in your S23 Ultra USB settings (some direct C-to-C cables need a USB-C OTG adapter).",
                        isWarningMessage = true,
                    )
                }
                OtgSessionService.stop(this@MainActivity)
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
                        inferCodenameFromModel(dvif.model!!)?.let { codename ->
                            val partial = InspectedDeviceProfile(
                                codename = codename,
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

    private fun runControlledRecoveryFlash(dryRun: Boolean, chainSideloadWatch: Boolean = false) {
        val st = uiState.value
        val os = st.selectedOs ?: return
        val recPath = st.recoveryFilePath
        val expectedSha = os.recoveryArtifact?.sha256Hex
        if (recPath == null || expectedSha == null) {
            uiState.update { it.copy(pipelineMessage = "Tap 'Download & Install' to download verified Recovery first.", isWarningMessage = true) }
            return
        }
        closeActiveTransport()
        activeJob?.cancel()
        val runId = ++activeRunSeq
        activeJob = lifecycleScope.launch {
            uiState.update {
                it.copy(
                    busy = true,
                    transferBanner = ActiveTransferBanner(if (dryRun) "Dry-Run Recovery Flash" else "Installing Recovery...", "Do not unplug USB cable", indeterminate = true),
                )
            }
            var openedToClose: AndroidUsbBulkTransport? = null
            try {
                val imageBytes = withContext(Dispatchers.IO) { File(recPath).readBytes() }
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
                                title = if (prog.dryRun) "[Dry-Run] Flashing Recovery" else "Flashing Recovery (${prog.sliceIndex}/${prog.totalSlices})",
                                subtitle = "Do not unplug USB cable",
                                percent = stats.percent,
                                speedLabel = stats.formatSpeed(),
                                etaLabel = stats.formatEta(),
                            ),
                        )
                    }
                }
                writer.endSession(rebootDevice = false)
                appendLog("RECOVERY flash complete (${report.bytesWritten} B, dryRun=${report.dryRun}).")
                if (!dryRun && chainSideloadWatch) {
                    uiState.update {
                        it.copy(
                            pipelineStage = AutoPipelineStage.AUTO_FLASH_WAITING_RECOVERY_SIDELOAD,
                            pipelineMessage = "Recovery installed! Now on your S10+ (keep USB plugged in):\n1. Hold Vol Down + Power (8–10s) until screen goes black\n2. Immediately hold Vol Up + Bixby + Power into Recovery\n3. Tap Factory Reset -> Format data\n4. Tap Apply update -> Apply from ADB (OS installs automatically!)",
                            isWarningMessage = false,
                            transferBanner = ActiveTransferBanner(
                                title = "Waiting for Custom Recovery...",
                                subtitle = "Follow the 4 button steps below — OS will stream automatically",
                                indeterminate = true,
                                cancellable = true,
                            ),
                        )
                    }
                    watchForUsbMode(targetDownloadMode = false)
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

    private fun runOtgSideload() {
        val zipPath = uiState.value.otaZipFilePath
        if (zipPath == null) {
            uiState.update { it.copy(pipelineMessage = "Download the OS file first.", isWarningMessage = true) }
            return
        }
        closeActiveTransport()
        activeJob?.cancel()
        val runId = ++activeRunSeq
        activeJob = lifecycleScope.launch {
            uiState.update {
                it.copy(
                    busy = true,
                    transferBanner = ActiveTransferBanner("Connecting to Custom Recovery...", "Starting OS install stream", indeterminate = true, cancellable = true),
                )
            }
            var openedToClose: AndroidUsbBulkTransport? = null
            try {
                val dev = activeDevice ?: error("Connect S10+ in Recovery -> Apply update -> Apply from ADB.")
                val opened = AndroidUsbHelper.open(usbManager, dev)
                openedToClose = opened.transport
                activeTransport = opened.transport
                require(opened.mode is SamsungUsbMode.RecoveryAdb || opened.mode is SamsungUsbMode.Adb) {
                    "Phone must be in Custom Recovery (Apply from ADB)."
                }
                val file = File(zipPath)
                OtgSessionService.start(this@MainActivity, "Installing ${file.name}")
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
                                        title = "Installing OS (${stats.percent}%)",
                                        subtitle = "Do not unplug USB cable",
                                        percent = stats.percent,
                                        speedLabel = stats.formatSpeed(),
                                        etaLabel = stats.formatEta(),
                                    ),
                                    sideloadStatusBanner = "${stats.percent}% · ${stats.formatSpeed()} · ETA ${stats.formatEta()}",
                                )
                            }
                        },
                    )
                    uiState.update {
                        it.copy(
                            sideloadStatusBanner = result.message,
                            pipelineMessage = result.message,
                            isWarningMessage = result.outcome != SideloadOutcome.AWAITING_VISUAL_STATUS_0,
                        )
                    }
                    appendLog("Sideload done (${result.outcome}): ${result.message}")
                } finally {
                    runCatching { raf.close() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                appendLog("Sideload error: ${e.message}")
                uiState.update { it.copy(pipelineMessage = "Install stream error: ${e.message}", isWarningMessage = true) }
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
private fun SimpleFlasherScreen(
    state: UiState,
    onScanUsb: () -> Unit,
    onCancelActive: () -> Unit,
    onBannerSecondaryAction: () -> Unit,
    onRetryInspect: () -> Unit,
    onDirectDownloadMode: () -> Unit,
    onEnableAutoUsb: () -> Unit,
    onOpenUsbSettings: () -> Unit,
    onInstallAppUpdate: () -> Unit,
    onCheckAppUpdate: () -> Unit,
    onOneTapAutoCheck: () -> Unit,
    onOneTapDownloadAndFlash: () -> Unit,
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
    // SHA256_INTEGRITY is auto-satisfied when tapping Download & Install, so don't warn about it prematurely
    val nonVisualBlockers = safety.gates.filter { it.status == GateStatus.BLOCK && it.id != "SHA256_INTEGRITY" }

    Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFFF3F5F8)) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Clean Header
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Samsung OTG Flasher",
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
                            else -> "v${BuildConfig.VERSION_NAME} · Waiting for USB phone"
                        }
                        Text(badgeText, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = badgeColor)
                    }
                    OutlinedButton(onClick = onScanUsb, enabled = !state.busy) {
                        Text("Scan", maxLines = 1)
                    }
                }
            }

            // Built-in 1-Tap In-App Update Banner (auto-checked against GitHub Releases)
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
                                Text(
                                    "Update Ready: ${upd.tagName}",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp,
                                    color = Color(0xFF065F46),
                                )
                                val mb = if (upd.apkSizeBytes > 0) "${"%.1f".format(upd.apkSizeBytes / (1024.0 * 1024.0))} MB · " else ""
                                Text(
                                    "${mb}Installs in-place inside app (SHA-256 verified)",
                                    fontSize = 11.sp,
                                    color = Color(0xFF047857),
                                )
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

            // Live Activity / Speed & ETA Banner (with instant Cancel + optional Skip-to-Download-Mode button!)
            state.transferBanner?.let { tb ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFEFF6FF)),
                        border = BorderStroke(1.dp, Color(0xFF0B5FFF)),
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
                            tb.subtitle?.let {
                                Text(it, fontSize = 12.sp, color = Color(0xFF1E3A8A))
                            }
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
                                Button(
                                    onClick = onBannerSecondaryAction,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(actionLabel, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }

            // Step 1: Connect Phone
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Step 1 · Your Target Phone", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Color(0xFF0F1C2E))
                        Text(state.deviceSummary, fontSize = 13.sp, color = Color(0xFF334155))

                        state.inspectedDevice?.let { d ->
                            Surface(color = Color(0xFFECFDF5), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text("${d.model} (${d.codename})", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color(0xFF065F46))
                                    Text(
                                        "Android ${d.androidRelease.ifBlank { "?" }} · Battery ${d.batteryPercent?.let { "$it%" } ?: "?"} · Bootloader ${if (d.flashLocked == false) "Unlocked" else if (d.flashLocked == true) "Locked" else "Check on Download screen"}",
                                        fontSize = 12.sp,
                                        color = Color(0xFF047857),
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
                            if (state.inspectedDevice == null && state.modeLabel == "ADB") {
                                Button(
                                    onClick = onDirectDownloadMode,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Boot Download Mode (No Popup Needed)", maxLines = 1, fontWeight = FontWeight.SemiBold)
                                }
                                OutlinedButton(
                                    onClick = onRetryInspect,
                                    enabled = !state.busy,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Retry Reading Phone via USB Debugging", maxLines = 1)
                                }
                            } else {
                                OutlinedButton(
                                    onClick = onOneTapAutoCheck,
                                    enabled = !state.busy,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(if (state.modeLabel == "DOWNLOAD_MODE") "Verify Download Mode Link (Safe)" else "Test Download Mode Link (Safe · Read-Only)")
                                }
                            }
                        } else {
                            when (state.shizukuState) {
                                ShizukuState.NEEDS_PERMISSION -> {
                                    Button(
                                        onClick = onEnableAutoUsb,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text("Enable Auto USB Host Mode (Shizuku)", maxLines = 1, fontWeight = FontWeight.SemiBold)
                                    }
                                    OutlinedButton(
                                        onClick = onOpenUsbSettings,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text("Open Android USB Settings", maxLines = 1)
                                    }
                                }
                                ShizukuState.READY -> {
                                    Button(
                                        onClick = onEnableAutoUsb,
                                        enabled = !state.busy,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text("Auto-Switch USB to Host + Charging", maxLines = 1, fontWeight = FontWeight.SemiBold)
                                    }
                                    OutlinedButton(
                                        onClick = onOpenUsbSettings,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text("Open Android USB Settings", maxLines = 1)
                                    }
                                }
                                ShizukuState.NOT_RUNNING -> {
                                    OutlinedButton(
                                        onClick = onOpenUsbSettings,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Text("Open Android USB Settings", maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Step 2: Choose OS
            item {
                val installableEntries = state.catalogEntries.filter { it.tier != OsTier.STOCK_RECOVERY_ANCHOR }
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Step 2 · Choose Android Version", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Color(0xFF0F1C2E))
                        if (state.catalogLoading) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text("Finding compatible Android builds online...", fontSize = 13.sp, color = Color(0xFF475569))
                        } else if (installableEntries.isEmpty()) {
                            Text("Connect your phone above to automatically load compatible Android versions.", fontSize = 13.sp, color = Color(0xFF64748B))
                        } else {
                            installableEntries.forEach { entry ->
                                val selected = entry.id == state.selectedOsId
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
                                        Text("Android ${entry.androidVersion} · ${entry.releaseDate}${if (gb.isNotEmpty()) " · $gb" else ""}", fontSize = 11.sp, color = Color(0xFF0B5FFF))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Step 3: Install (clean, only shows real blockers + 1 big Install button)
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Step 3 · Install", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = Color(0xFF0F1C2E))

                        if (nonVisualBlockers.isNotEmpty() && state.selectedOs != null) {
                            Surface(color = Color(0xFFFFF1F2), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("Before installing:", fontWeight = FontWeight.Bold, fontSize = 12.sp, color = Color(0xFF9F1239))
                                    nonVisualBlockers.forEach { g ->
                                        Text("• ${g.detail}", fontSize = 12.sp, color = Color(0xFF881337))
                                    }
                                }
                            }
                        }

                        if (state.inspectedDevice?.flashLocked == true || state.showUnlockWizard) {
                            OutlinedButton(onClick = onToggleUnlockWizard, modifier = Modifier.fillMaxWidth()) {
                                Text(if (state.showUnlockWizard) "Hide Bootloader Unlock Steps" else "How to Unlock Bootloader (One-Time)")
                            }
                            if (state.showUnlockWizard) {
                                Surface(color = Color(0xFFFFFBEB), shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        "One-time Samsung Bootloader Unlock:\n" +
                                            "1. Sign out of Google & Samsung accounts on the S10+.\n" +
                                            "2. Connect Wi-Fi -> Developer Options -> turn ON OEM Unlocking.\n" +
                                            "3. Turn S10+ OFF -> hold Vol Down + Bixby while plugging USB.\n" +
                                            "4. Long-press Vol Up to unlock (wipes data & trips Knox 0x1).\n" +
                                            "5. Finish setup on Wi-Fi & re-enable USB Debugging.",
                                        fontSize = 12.sp,
                                        color = Color(0xFF78350F),
                                        modifier = Modifier.padding(10.dp),
                                    )
                                }
                            }
                        }

                        if (state.selectedOs != null) {
                            HorizontalDivider()
                            Text("Quick safety check (confirm once):", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF334155))
                            SimpleCheckRow("Download Mode shows KG STATUS: CHECKING", state.visualConfirmations.confirmedKgChecking) { v ->
                                onUpdateVisual { it.copy(confirmedKgChecking = v) }
                            }
                            SimpleCheckRow("Download Mode shows OEM LOCK: OFF (U)", state.visualConfirmations.confirmedOemLockOff) { v ->
                                onUpdateVisual { it.copy(confirmedOemLockOff = v) }
                            }
                            SimpleCheckRow("Download Mode shows FRP LOCK: OFF", state.visualConfirmations.confirmedFrpLockOff) { v ->
                                onUpdateVisual { it.copy(confirmedFrpLockOff = v) }
                            }
                            SimpleCheckRow("I accept wiping the S10+ & Knox 0x1 fuse", state.visualConfirmations.confirmedKnoxAndWipeConsent) { v ->
                                onUpdateVisual { it.copy(confirmedKnoxAndWipeConsent = v) }
                            }
                        }

                        Button(
                            onClick = onOneTapDownloadAndFlash,
                            enabled = !state.busy && state.selectedOs != null && state.selectedOs?.tier != OsTier.STOCK_RECOVERY_ANCHOR,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E7A48)),
                            modifier = Modifier.fillMaxWidth().height(50.dp),
                        ) {
                            Text(
                                state.selectedOs?.let { "Download & Install ${it.provider} ${it.version}" } ?: "Select an OS in Step 2",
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

            // Collapsible Advanced & Logs (keeps main screen super clean!)
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = onToggleAdvanced, modifier = Modifier.fillMaxWidth()) {
                            Text(if (state.showAdvanced) "Hide Advanced & Logs ▲" else "Advanced Tools & Logs ▼", color = Color(0xFF475569))
                        }
                        if (state.showAdvanced) {
                            Text(
                                "App v${BuildConfig.VERSION_NAME} · Shizuku ${state.shizukuState.name} · Host ${state.hostBatteryPercent}% · ${"%.1f".format(state.hostFreeStorageGb)} GB free · Loke ${state.lokeVersion?.let { "v$it" } ?: "—"} · PIT ${state.pitData?.entries?.size ?: 0}",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = Color(0xFF475569),
                            )
                            state.updateStatusMessage?.let { updMsg ->
                                Text(updMsg, fontSize = 11.sp, color = Color(0xFF0B5FFF), fontWeight = FontWeight.Medium)
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = onCheckAppUpdate, enabled = !state.checkingUpdate && !state.busy, modifier = Modifier.weight(1f)) {
                                    Text(if (state.checkingUpdate) "Checking..." else "Check Update", fontSize = 12.sp, maxLines = 1)
                                }
                                state.availableUpdate?.let { upd ->
                                    Button(
                                        onClick = onInstallAppUpdate,
                                        enabled = !state.busy,
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E7A48)),
                                        modifier = Modifier.weight(1.2f),
                                    ) {
                                        Text("Update ${upd.tagName}", fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                } ?: OutlinedButton(onClick = onStartDemo, enabled = !state.busy, modifier = Modifier.weight(1f)) {
                                    Text("Demo", fontSize = 12.sp, maxLines = 1)
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = onReadOnlyPitTest, enabled = !state.busy && (state.modeLabel == "DOWNLOAD_MODE" || state.modeLabel == "DEMO:DOWNLOAD_MODE"), modifier = Modifier.weight(1f)) {
                                    Text("PIT Dump", fontSize = 12.sp, maxLines = 1)
                                }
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
