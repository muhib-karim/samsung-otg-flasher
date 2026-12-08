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
import androidx.compose.foundation.lazy.items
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
import dev.muhibkarim.samsungotg.app.download.DownloadProgress
import dev.muhibkarim.samsungotg.app.service.OtgSessionService
import dev.muhibkarim.samsungotg.app.usb.AdbRsaSigner
import dev.muhibkarim.samsungotg.app.usb.AndroidUsbHelper
import dev.muhibkarim.samsungotg.catalog.*
import dev.muhibkarim.samsungotg.loke.*
import dev.muhibkarim.samsungotg.modeswitcher.*
import kotlinx.coroutines.Dispatchers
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

data class UiState(
    val busy: Boolean = false,
    val demoMode: Boolean = false,
    val deviceSummary: String = "No Samsung / Recovery USB OTG device attached",
    val modeLabel: String = "DISCONNECTED",
    val hostBatteryPercent: Int = 80,
    val hostFreeStorageGb: Double = 32.0,
    val inspectedDevice: InspectedDeviceProfile? = null,
    val catalogLoading: Boolean = false,
    val catalogEntries: List<OsCatalogEntry> = emptyList(),
    val catalogWarnings: List<String> = emptyList(),
    val selectedOsId: String? = null,
    val downloadProgress: DownloadProgress? = null,
    val recoveryFilePath: String? = null,
    val recoverySha256: String? = null,
    val otaZipFilePath: String? = null,
    val otaZipSha256: String? = null,
    val visualConfirmations: VisualConfirmations = VisualConfirmations(),
    val showUnlockWizard: Boolean = false,
    val lokeVersion: Int? = null,
    val dvifSummary: String? = null,
    val pitData: PitData? = null,
    val flashProgressText: String? = null,
    val sideloadStatusBanner: String? = null,
    val logs: List<String> = listOf("Ready. Zero-brick 9-gate safety engine active. Connect target phone via USB-C OTG."),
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

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    val dev = extractUsbDevice(intent)
                    if (granted && dev != null) {
                        activeDevice = dev
                        updateDeviceState(dev)
                        appendLog("USB permission granted for ${dev.productName ?: dev.deviceName} (VID=0x${dev.vendorId.toString(16)} PID=0x${dev.productId.toString(16)})")
                    } else {
                        appendLog("USB permission denied by user.")
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> scanUsbDevices()
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    activeDevice = null
                    uiState.update {
                        it.copy(
                            deviceSummary = "USB device detached",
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
        ContextCompat.registerReceiver(this, usbReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF0B5FFF))) {
                val state by uiState.collectAsState()
                OtgFlasherWorkstation(
                    state = state,
                    onScanUsb = { scanUsbDevices() },
                    onStartDemo = { startDemo() },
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
        scanUsbDevices()
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(usbReceiver) }
        OtgSessionService.stop(this)
        super.onDestroy()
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
        uiState.update { it.copy(logs = (it.logs + "[$ts] $msg").takeLast(160)) }
    }

    private fun scanUsbDevices() {
        refreshHostTelemetry()
        val dev = usbManager.deviceList.values.firstOrNull { it.vendorId in AndroidUsbHelper.SUPPORTED_VIDS }
        if (dev == null) {
            activeDevice = null
            uiState.update {
                it.copy(
                    demoMode = false,
                    deviceSummary = "No Samsung (0x04E8) or Recovery (0x18D1) USB OTG device attached",
                    modeLabel = "DISCONNECTED",
                )
            }
            appendLog("USB scan: no supported OTG device attached.")
            return
        }
        activeDevice = dev
        updateDeviceState(dev)
        if (!usbManager.hasPermission(dev)) {
            val pi = PendingIntent.getBroadcast(
                this,
                0,
                Intent(ACTION_USB_PERMISSION).setPackage(packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            usbManager.requestPermission(dev, pi)
            appendLog("Requested USB permission for VID=0x${dev.vendorId.toString(16)} PID=0x${dev.productId.toString(16)}")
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
            )
        }
        appendLog("Demo Mode active: simulated Galaxy S10+ (beyond2lte, Android 12, BL G975FXXSGHWC1).")
        fetchLiveCatalog(DemoHardware.demoProfile)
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
                    uiState.update { it.copy(inspectedDevice = profile) }
                    appendLog("Inspected ${profile.model} (${profile.codename}) | A${profile.androidRelease} | BL ${profile.bootloaderVersion} | Batt ${profile.batteryPercent}% | Locked=${profile.flashLocked} | Accounts=${profile.detectedAccountsCount}")
                    fetchLiveCatalog(profile)
                } finally {
                    opened.transport.close()
                    OtgSessionService.stop(this@MainActivity)
                }
            } catch (e: Exception) {
                appendLog("Inspect error: ${e.message}")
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
                        catalogWarnings = res.sourceErrors,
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
                    appendLog("Downloading ${rec.filename} (${rec.sizeBytes / (1024 * 1024)} MB)...")
                    val verified = ArtifactDownloader.downloadAndVerify(applicationContext, rec) { prog ->
                        uiState.update { it.copy(downloadProgress = prog) }
                    }
                    uiState.update { it.copy(recoveryFilePath = verified.file.absolutePath, recoverySha256 = verified.sha256Hex) }
                    appendLog("Verified SHA-256 for ${rec.filename}: ${verified.sha256Hex.take(16)}...")
                }
                os.otaZipArtifact?.let { ota ->
                    appendLog("Downloading ${ota.filename} (${ota.sizeBytes / (1024 * 1024)} MB)...")
                    val verified = ArtifactDownloader.downloadAndVerify(applicationContext, ota) { prog ->
                        uiState.update { it.copy(downloadProgress = prog) }
                    }
                    uiState.update { it.copy(otaZipFilePath = verified.file.absolutePath, otaZipSha256 = verified.sha256Hex) }
                    appendLog("Verified SHA-256 for ${ota.filename}: ${verified.sha256Hex.take(16)}...")
                }
                refreshHostTelemetry()
            } catch (e: Exception) {
                appendLog("Download/verify error: ${e.message}")
            } finally {
                uiState.update { it.copy(busy = false, downloadProgress = null) }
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
                    if (target == RebootTarget.DOWNLOAD) {
                        uiState.update { it.copy(modeLabel = "DEMO:DOWNLOAD_MODE") }
                    }
                    return@launch
                }
                val dev = activeDevice ?: error("No USB device connected")
                OtgSessionService.start(this@MainActivity, "Rebooting target: ${target.name}")
                val opened = AndroidUsbHelper.open(usbManager, dev)
                try {
                    if (useAtFallback || opened.mode is SamsungUsbMode.CdcAcm) {
                        // Official Stock One UI AT+SUDDLMOD=0,0 over Class 0x0A CDC Data (verified in samloader-rs)
                        opened.transport.bulkOut(SamsungAtProbe.buildRebootDownloadCommand(), 2000)
                        appendLog("Sent Stock CDC-ACM command AT+SUDDLMOD=0,0\\r.")
                        watchForDownloadMode()
                    } else if (opened.mode is SamsungUsbMode.Adb) {
                        val adb = AdbRebootClient(
                            transport = opened.transport,
                            signToken = { AdbRsaSigner.signToken(applicationContext, it) },
                            getPublicKeyBytes = { AdbRsaSigner.publicKeyBytes(applicationContext) },
                            onStatus = { appendLog("ADB status: $it") },
                            timeoutMs = 45000,
                        )
                        val res = adb.reboot(target)
                        appendLog("ADB banner: ${res.deviceBanner}; reboot '${target.name}' delivered.")
                        if (target == RebootTarget.DOWNLOAD) watchForDownloadMode()
                    } else {
                        appendLog("Target is already in ${opened.mode}.")
                    }
                } finally {
                    opened.transport.close()
                    OtgSessionService.stop(this@MainActivity)
                }
            } catch (e: Exception) {
                appendLog("Mode reboot error: ${e.message}")
            } finally {
                uiState.update { it.copy(busy = false) }
            }
        }
    }

    private fun watchForDownloadMode() {
        lifecycleScope.launch {
            appendLog("Watching up to 25s for Download Mode (VID 0x04E8, PID 0x685D/0x68C3)...")
            repeat(17) {
                delay(1500)
                val dl = usbManager.deviceList.values.firstOrNull {
                    it.vendorId == SAMSUNG_VID && AndroidUsbHelper.classify(it) is SamsungUsbMode.DownloadMode
                }
                if (dl != null) {
                    appendLog("Auto-detected Download Mode PID=0x${dl.productId.toString(16)}!")
                    scanUsbDevices()
                    return@launch
                }
            }
            appendLog("Download Mode watch ended. If S10+ is in Download Mode and not listed, confirm Host 'Charge connected device' is ON or use a USB-C OTG adapter + USB-A-to-C cable.")
        }
    }

    private fun runLokePitDump(rebootAfter: Boolean) {
        lifecycleScope.launch {
            uiState.update { it.copy(busy = true) }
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
                } else {
                    appendLog("DVIF unsupported on this bootloader (normal on 2019 Exynos S10+) — draining FIFO & proceeding to ODIN handshake.")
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
                uiState.update { it.copy(pitData = dump.parsed) }
                appendLog("Parsed ${dump.parsed.entries.size} PIT entries. RECOVERY capacity=${recEntry?.let { "${it.partitionSizeBytes / (1024 * 1024)} MiB (UFS=${it.deviceType == 8})" } ?: "N/A"}.")

                client.endSession(rebootAfter)
                appendLog("EndSession 0x67 acknowledged (reboot=$rebootAfter).")
            } catch (e: Exception) {
                appendLog("Loke error: ${e.message}")
            } finally {
                openedToClose?.close()
                OtgSessionService.stop(this@MainActivity)
                uiState.update { it.copy(busy = false) }
            }
        }
    }

    private fun runControlledRecoveryFlash(dryRun: Boolean) {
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
            uiState.update { it.copy(busy = true, flashProgressText = if (dryRun) "Running Dry-Run..." else "Preparing RECOVERY flash...") }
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

                val report = writer.flashAllowedPartition(
                    session = sess,
                    pit = pit,
                    partitionName = "RECOVERY",
                    imageBytes = imageBytes,
                    expectedSha256Hex = expectedSha,
                    allowVbmeta = false,
                    dryRun = dryRun || st.demoMode,
                ) { prog ->
                    val pct = if (prog.totalBytes > 0) (prog.bytesSent * 100 / prog.totalBytes) else 0
                    uiState.update {
                        it.copy(flashProgressText = "${if (prog.dryRun) "[DRY-RUN] " else ""}Flashing RECOVERY: $pct% (slice ${prog.sliceIndex}/${prog.totalSlices})")
                    }
                }
                // Always end session with --no-reboot so stock OS cannot overwrite custom recovery!
                writer.endSession(rebootDevice = false)
                appendLog("${if (report.dryRun) "[DRY-RUN] " else ""}RECOVERY flash complete (${report.bytesWritten} B, id=${report.partitionId}, --no-reboot). Follow Guided Recovery Handoff now!")
            } catch (e: Exception) {
                appendLog("RECOVERY flash error: ${e.message}")
            } finally {
                openedToClose?.close()
                OtgSessionService.stop(this@MainActivity)
                uiState.update { it.copy(busy = false, flashProgressText = null) }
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
            uiState.update { it.copy(busy = true, sideloadStatusBanner = "Connecting to Custom Recovery (0x18D1)...") }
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
                            val pct = if (prog.totalBytes > 0) (prog.highestOffset * 100 / prog.totalBytes) else 0
                            uiState.update {
                                it.copy(sideloadStatusBanner = "Streaming ${file.name}: ~$pct% (${prog.blocksServed} blocks served)")
                            }
                        },
                    )
                    uiState.update { it.copy(sideloadStatusBanner = result.message) }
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
                uiState.update { it.copy(busy = false) }
            }
        }
    }

    companion object {
        private const val ACTION_USB_PERMISSION = "dev.muhibkarim.samsungotg.app.USB_PERMISSION"
    }
}

@Composable
private fun OtgFlasherWorkstation(
    state: UiState,
    onScanUsb: () -> Unit,
    onStartDemo: () -> Unit,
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
                            "v0.2 · ${state.modeLabel} · Host ${state.hostBatteryPercent}% · ${"%.1f".format(state.hostFreeStorageGb)}GB free",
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

            // Step 1: Connect & Inspect
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("1. Connect & Inspect Target Phone", fontWeight = FontWeight.Bold)
                        Text(state.deviceSummary, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                        state.inspectedDevice?.let { d ->
                            Text(
                                "${d.model} (${d.codename}) · Android ${d.androidRelease} · BL ${d.bootloaderVersion} · CSC ${d.salesCode.ifBlank { "?" }} · Batt ${d.batteryPercent ?: "?"}% · Locked=${d.flashLocked} · Accounts=${d.detectedAccountsCount}",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = Color(0xFF0E7A48),
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onInspectAndLoadCatalog, enabled = canInspect) {
                                Text("Inspect & Load Online OSes")
                            }
                        }
                    }
                }
            }

            // Step 2: Live Online OS Catalog
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("2. Select OS From Live Internet Catalog", fontWeight = FontWeight.Bold)
                        if (state.catalogLoading) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text("Querying LineageOS v2, /e/OS v2, crDroid, and Samsung FOTA...", fontSize = 12.sp)
                        } else if (state.catalogEntries.isEmpty()) {
                            Text("Connect phone & tap 'Inspect & Load Online OSes' (or try Demo) to fetch verified builds.", fontSize = 12.sp, color = Color(0xFF475569))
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
                                            entry.otaZipArtifact?.let { append("OS ${(it.sizeBytes / (1024 * 1024))}MB · ") }
                                            append(entry.tier.name)
                                        }
                                        Text(sizeInfo, fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = Color(0xFF0B5FFF))
                                    }
                                }
                            }
                            state.downloadProgress?.let { prog ->
                                val frac = if (prog.totalBytes > 0) (prog.bytesDownloaded.toFloat() / prog.totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
                                LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                                Text(
                                    if (prog.verifyingSha256) "Verifying SHA-256 for ${prog.filename}..."
                                    else "${prog.filename}: ${prog.bytesDownloaded / (1024 * 1024)} / ${prog.totalBytes / (1024 * 1024)} MB",
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                            val dlReady = state.selectedOs != null && !state.busy && state.selectedOs?.tier != OsTier.STOCK_RECOVERY_ANCHOR
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Button(onClick = onDownloadSelectedOs, enabled = dlReady) {
                                    Text(if (state.recoverySha256 != null && state.otaZipSha256 != null) "Re-Verify Cached Files" else "Download & Verify SHA-256")
                                }
                                if (state.recoverySha256 != null) {
                                    Text("SHA-256 OK", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color(0xFF0E7A48))
                                }
                            }
                        }
                    }
                }
            }

            // Step 3: 9-Gate Zero-Brick Safety Checklist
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

            // Step 4: Guided Flash & Recovery Sideload
            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("4. Guided Flash Execution (RECOVERY -> Sideload)", fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { onRebootTarget(RebootTarget.DOWNLOAD) }, enabled = canInspect) {
                                Text("ADB -> Download", fontSize = 12.sp)
                            }
                            OutlinedButton(onClick = onAtRebootDownload, enabled = !state.busy && state.modeLabel == "CDC_ACM") {
                                Text("AT+SUDDLMOD", fontSize = 12.sp)
                            }
                        }
                        state.dvifSummary?.let { Text(it, fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
                        Text(
                            "Loke: ${state.lokeVersion?.let { "v$it" } ?: "—"} · Live PIT: ${state.pitData?.entries?.size ?: 0} partitions",
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { onReadOnlyPitTest(false) }, enabled = canDownloadMode) {
                                Text("Read-Only PIT Test", fontSize = 12.sp)
                            }
                            OutlinedButton(onClick = { onFlashRecovery(true) }, enabled = !state.busy && state.recoverySha256 != null) {
                                Text("Dry-Run Flash", fontSize = 12.sp)
                            }
                        }
                        state.flashProgressText?.let {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text(it, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFF0B5FFF))
                        }
                        Button(
                            onClick = { onFlashRecovery(false) },
                            enabled = canDownloadMode && safety.canFlashRecovery,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0E7A48)),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Step 4A: Flash RECOVERY Only (67.6 MB, --no-reboot)")
                        }
                        Surface(color = Color(0xFFF1F5F9), shape = RoundedCornerShape(6.dp), modifier = Modifier.fillMaxWidth()) {
                            Text(
                                "Step 4B (Guided Recovery Handoff — keep active USB connected!):\n" +
                                    "1. Hold Vol Down + Power for 8–10s until black.\n" +
                                    "2. Immediately hold Vol Up + Bixby + Power into Lineage/e Recovery.\n" +
                                    "3. Tap 'Factory Reset -> Format data / factory reset'.\n" +
                                    "4. Tap 'Apply update -> Apply from ADB' (enumerates as Google VID 0x18D1).",
                                fontSize = 11.sp,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                        Button(
                            onClick = onRunSideload,
                            enabled = canSideloadMode && safety.canStartSideload,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Step 4C: Stream OS .zip via USB OTG ADB Sideload")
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
                            Text("Protocol & Safety Trace", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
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
