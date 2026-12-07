package dev.muhibkarim.samsungotg.app.ui

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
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
import dev.muhibkarim.samsungotg.app.service.OtgSessionService
import dev.muhibkarim.samsungotg.app.usb.AdbRsaSigner
import dev.muhibkarim.samsungotg.app.usb.AndroidUsbHelper
import dev.muhibkarim.samsungotg.loke.*
import dev.muhibkarim.samsungotg.modeswitcher.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class UiState(
    val busy: Boolean = false,
    val demoMode: Boolean = false,
    val demoStage: String = "ADB",
    val deviceSummary: String = "No Samsung USB OTG device attached",
    val modeLabel: String = "DISCONNECTED",
    val lokeVersion: Int? = null,
    val pitEntries: List<PitEntry> = emptyList(),
    val deviceBuild: String = "G975FXXSGHWC1",
    val firmwareBuild: String = "G975FXXSGHWC2",
    val logs: List<String> = listOf("Ready. V1 Read-Only safety mode active (zero partition writes)."),
)

object DemoHardware {
    val s10PlusEntries = listOf(
        PitEntry(0, 8, 1, 5, 1, 0, 2048, partitionName = "BOTA0", flashFilename = "bota0.bin"),
        PitEntry(0, 8, 2, 5, 1, 2048, 16384, partitionName = "EFS", flashFilename = "efs.img"),
        PitEntry(0, 8, 10, 5, 1, 32768, 13824, partitionName = "BOOT", flashFilename = "boot.img"),
        PitEntry(0, 8, 11, 5, 1, 46592, 16384, partitionName = "RECOVERY", flashFilename = "recovery.img"),
        PitEntry(0, 8, 12, 5, 1, 62976, 2048, partitionName = "DTBO", flashFilename = "dtbo.img"),
        PitEntry(0, 8, 13, 5, 1, 65024, 128, partitionName = "VBMETA", flashFilename = "vbmeta.img"),
        PitEntry(1, 8, 14, 5, 1, 65152, 24576, partitionName = "RADIO", flashFilename = "modem.bin"),
        PitEntry(0, 8, 18, 5, 1, 89728, 1310720, partitionName = "SYSTEM", flashFilename = "system.img"),
        PitEntry(0, 8, 19, 5, 1, 1400448, 262144, partitionName = "VENDOR", flashFilename = "vendor.img"),
        PitEntry(0, 8, 25, 5, 0, 1998464, 117440512, partitionName = "USERDATA", flashFilename = "userdata.img"),
    )

    fun createLokeTransport(): UsbBulkTransport {
        val pit = PitCodec.buildSyntheticPit(s10PlusEntries)
        val q = ArrayDeque<ByteArray>()
        fun resp(t: Int, v: Int) = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(0, t).putInt(4, v).array()
        return object : UsbBulkTransport {
            override suspend fun bulkOut(data: ByteArray, timeoutMs: Int): Int {
                if (data.contentEquals(LokePackets.HANDSHAKE_REQUEST)) {
                    q.add(LokePackets.HANDSHAKE_EXPECTED)
                    return 4
                }
                val bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
                val ctrl = bb.getInt(0)
                val req = bb.getInt(4)
                when (ctrl) {
                    LokePackets.CONTROL_TYPE_SESSION -> q.add(resp(ctrl, 0x00030000))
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
                        appendLog("USB permission granted for ${dev.productName ?: dev.deviceName}")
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
        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager

        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(this, usbReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)

        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF0B5FFF))) {
                val state by uiState.collectAsState()
                OtgWorkstationScreen(
                    state = state,
                    onScanUsb = { scanUsbDevices() },
                    onStartDemo = { startDemo() },
                    onRebootTarget = { target -> runModeReboot(target) },
                    onDumpPit = { rebootAfter -> runLokePitDump(rebootAfter) },
                    onDeviceBuildChange = { v -> uiState.update { it.copy(deviceBuild = v) } },
                    onFirmwareBuildChange = { v -> uiState.update { it.copy(firmwareBuild = v) } },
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

    private fun extractUsbDevice(intent: Intent): UsbDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }

    private fun appendLog(msg: String) {
        val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        uiState.update { it.copy(logs = (it.logs + "[$ts] $msg").takeLast(120)) }
    }

    private fun scanUsbDevices() {
        val samsung = usbManager.deviceList.values.firstOrNull { it.vendorId == SAMSUNG_VID }
        if (samsung == null) {
            activeDevice = null
            uiState.update {
                it.copy(
                    demoMode = false,
                    deviceSummary = "No Samsung USB OTG device attached",
                    modeLabel = "DISCONNECTED",
                )
            }
            appendLog("USB scan: no Samsung device (VID 0x04e8) attached.")
            return
        }
        activeDevice = samsung
        updateDeviceState(samsung)
        if (!usbManager.hasPermission(samsung)) {
            val pi = PendingIntent.getBroadcast(
                this,
                0,
                Intent(ACTION_USB_PERMISSION).setPackage(packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            usbManager.requestPermission(samsung, pi)
            appendLog("Requested Android USB permission for VID=0x04e8 PID=0x${samsung.productId.toString(16)}")
        }
    }

    private fun updateDeviceState(dev: UsbDevice) {
        val mode = AndroidUsbHelper.classify(dev)
        val label = when (mode) {
            is SamsungUsbMode.Adb -> "ADB"
            is SamsungUsbMode.DownloadMode -> "DOWNLOAD_MODE"
            is SamsungUsbMode.CdcAcm -> "CDC_ACM"
            is SamsungUsbMode.Unknown -> "UNKNOWN"
        }
        uiState.update {
            it.copy(
                demoMode = false,
                deviceSummary = "${dev.productName ?: "Samsung Galaxy"} (PID 0x${dev.productId.toString(16)})",
                modeLabel = label,
            )
        }
    }

    private fun startDemo() {
        activeDevice = null
        uiState.update {
            it.copy(
                demoMode = true,
                demoStage = "ADB",
                deviceSummary = "Demo: Galaxy S10+ (SM-G975F / beyond2lte)",
                modeLabel = "DEMO:ADB",
                pitEntries = emptyList(),
                lokeVersion = null,
            )
        }
        appendLog("Demo Mode active: simulated Galaxy S10+ attached in ADB mode.")
    }

    private fun runModeReboot(target: RebootTarget) {
        lifecycleScope.launch {
            uiState.update { it.copy(busy = true) }
            try {
                if (uiState.value.demoMode) {
                    appendLog("Demo ADB: sending ${target.streamName.trimEnd('\u0000')} -> REBOOT_SENT")
                    if (target == RebootTarget.DOWNLOAD) {
                        uiState.update { it.copy(demoStage = "DOWNLOAD_MODE", modeLabel = "DEMO:DOWNLOAD_MODE") }
                        appendLog("Demo S10+ re-enumerated in Download Mode (VID=0x04e8, PID=0x685d).")
                    }
                    return@launch
                }
                val dev = activeDevice ?: error("No Samsung USB device connected")
                OtgSessionService.start(this@MainActivity, "Sending ADB reboot: ${target.name}")
                val opened = AndroidUsbHelper.open(usbManager, dev)
                try {
                    when (opened.mode) {
                        is SamsungUsbMode.Adb -> {
                            val adb = AdbRebootClient(
                                transport = opened.transport,
                                signToken = { AdbRsaSigner.signToken(it) },
                                getPublicKeyBytes = { AdbRsaSigner.publicKeyBytes() },
                                onStatus = { appendLog("ADB status: $it") },
                            )
                            val res = adb.reboot(target)
                            appendLog("ADB banner: ${res.deviceBanner}; reboot '${target.name}' delivered.")
                        }
                        is SamsungUsbMode.CdcAcm -> {
                            opened.transport.bulkOut(SamsungAtProbe.buildCommand("AT+FUS?"), 3000)
                            val reply = String(opened.transport.bulkIn(512, 3000), Charsets.US_ASCII)
                            val (status, _) = SamsungAtProbe.parseResponse(reply)
                            appendLog("CDC-ACM AT+FUS? reply: $status")
                        }
                        else -> appendLog("Device is already in Download Mode.")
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

    private fun runLokePitDump(rebootAfter: Boolean) {
        lifecycleScope.launch {
            uiState.update { it.copy(busy = true) }
            var openedToClose: dev.muhibkarim.samsungotg.app.usb.AndroidUsbBulkTransport? = null
            try {
                val transport = if (uiState.value.demoMode) {
                    DemoHardware.createLokeTransport()
                } else {
                    val dev = activeDevice ?: error("No Samsung Download Mode device connected")
                    OtgSessionService.start(this@MainActivity, "Reading PIT over ODIN/LOKE v3")
                    val opened = AndroidUsbHelper.open(usbManager, dev)
                    openedToClose = opened.transport
                    opened.transport
                }

                val client = LokeReadOnlyClient(transport)
                appendLog("TX: 'ODIN' -> awaiting 'LOKE'...")
                client.handshake()
                appendLog("RX: 'LOKE' verified.")
                val sess = client.beginSession()
                uiState.update { it.copy(lokeVersion = sess.protocolVersion) }
                appendLog("Session 0x64 opened: Loke v${sess.protocolVersion}")

                val dump = client.dumpPit { read, total ->
                    if (read == total) appendLog("PIT download complete: $read/$total bytes")
                }
                uiState.update { it.copy(pitEntries = dump.parsed.entries) }
                appendLog("Parsed ${dump.parsed.entries.size} PIT partitions (magic=0x${dump.parsed.magic.toString(16)}).")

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

    companion object {
        private const val ACTION_USB_PERMISSION = "dev.muhibkarim.samsungotg.app.USB_PERMISSION"
    }
}

@Composable
private fun OtgWorkstationScreen(
    state: UiState,
    onScanUsb: () -> Unit,
    onStartDemo: () -> Unit,
    onRebootTarget: (RebootTarget) -> Unit,
    onDumpPit: (Boolean) -> Unit,
    onDeviceBuildChange: (String) -> Unit,
    onFirmwareBuildChange: (String) -> Unit,
    onClearLog: () -> Unit,
) {
    val rollbackResult = remember(state.deviceBuild, state.firmwareBuild) {
        runCatching { SamsungSafetyValidator.validateAntiRollback(state.deviceBuild, state.firmwareBuild) }
    }
    val canReboot = !state.busy && (state.modeLabel == "ADB" || state.modeLabel == "CDC_ACM" || state.modeLabel == "DEMO:ADB")
    val canLoke = !state.busy && (state.modeLabel == "DOWNLOAD_MODE" || state.modeLabel == "DEMO:DOWNLOAD_MODE")

    Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFFF3F5F8)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text("Samsung OTG Flasher", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color(0xFF0F1C2E))
                        Text("V1 Read-Only · ${state.modeLabel}", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = Color(0xFF0B5FFF))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onScanUsb, enabled = !state.busy) { Text("Scan USB") }
                        OutlinedButton(onClick = onStartDemo, enabled = !state.busy) { Text("S10+ Demo") }
                    }
                }
            }

            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("1. USB Device & Mode Switcher", fontWeight = FontWeight.Bold)
                        Text(state.deviceSummary, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { onRebootTarget(RebootTarget.DOWNLOAD) }, enabled = canReboot) {
                                Text("Reboot Download")
                            }
                            OutlinedButton(onClick = { onRebootTarget(RebootTarget.RECOVERY) }, enabled = canReboot) {
                                Text("Reboot Recovery")
                            }
                        }
                    }
                }
            }

            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("2. Download Mode (ODIN/LOKE v3) Read-Only", fontWeight = FontWeight.Bold)
                        Text(
                            "Loke: ${state.lokeVersion?.let { "v$it" } ?: "—"} · Partitions: ${state.pitEntries.size}",
                            fontSize = 13.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { onDumpPit(false) }, enabled = canLoke) { Text("Handshake & Dump PIT") }
                            OutlinedButton(onClick = { onDumpPit(true) }, enabled = canLoke) { Text("Dump & Reboot") }
                        }
                    }
                }
            }

            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("3. Anti-Rollback Safety Check", fontWeight = FontWeight.Bold)
                        OutlinedTextField(
                            value = state.deviceBuild,
                            onValueChange = onDeviceBuildChange,
                            label = { Text("Device Build") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = state.firmwareBuild,
                            onValueChange = onFirmwareBuildChange,
                            label = { Text("Candidate Firmware Build") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        val verdict = rollbackResult.fold(
                            onSuccess = { r ->
                                if (r.safe) "SAFE: ${r.firmware.modelPrefix} bit ${r.firmware.binaryRevisionChar} (${r.firmware.binaryRevision}) >= ${r.device.binaryRevisionChar} (${r.device.binaryRevision})"
                                else "BLOCKED: ${r.reasons.joinToString("; ")}"
                            },
                            onFailure = { "INVALID: ${it.message}" },
                        )
                        val isSafe = rollbackResult.getOrNull()?.safe == true
                        Text(
                            verdict,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isSafe) Color(0xFF0E7A48) else Color(0xFFBE123C),
                        )
                    }
                }
            }

            if (state.pitEntries.isNotEmpty()) {
                item { Text("4. PIT Partitions (${state.pitEntries.size})", fontWeight = FontWeight.Bold) }
                items(state.pitEntries) { entry ->
                    Card(colors = CardDefaults.cardColors(containerColor = Color.White)) {
                        Row(
                            Modifier.fillMaxWidth().padding(10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("#${entry.identifier} ${entry.partitionName}", fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                            Text("${entry.flashFilename} (${entry.blockCount} blks)", fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }

            item {
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF0D1520)), shape = RoundedCornerShape(8.dp)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Protocol Trace", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            TextButton(onClick = onClearLog) { Text("Clear", color = Color(0xFF93C5FD)) }
                        }
                        state.logs.takeLast(16).forEach { line ->
                            Text(line, color = Color(0xFFD5E2F2), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}
