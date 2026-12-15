package dev.muhibkarim.samsungotg.modeswitcher

import dev.muhibkarim.samsungotg.loke.UsbBulkTransport
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.min

private val EMPTY_BYTES = ByteArray(0)

data class InspectedDeviceProfile(
    val codename: String,
    val model: String,
    val manufacturer: String = "",
    val brand: String = "",
    val marketName: String = "",
    val bootloaderVersion: String = "",
    val androidRelease: String = "",
    val salesCode: String = "",
    val flashLocked: Boolean? = null,
    val knoxWarrantyBit: Int? = null,
    val batteryPercent: Int? = null,
    val detectedAccountsCount: Int = 0,
    val hasDeviceOwner: Boolean = false,
    val isCustomOs: Boolean = false,
    val isAbDevice: Boolean = false,
    val cpuArch: String = "arm64",
    val deviceBanner: String = "",
    val inspectedViaAdb: Boolean = true,
    val visualChecksRequired: List<String> = emptyList(),
    val rawCodename: String = "",
    val trebleEnabled: Boolean = false,
    val vndkVersion: String = "",
    val dynamicPartitions: Boolean = false,
    val boardPlatform: String = "",
)

class AdbDeviceInspector(
    transport: UsbBulkTransport,
    signToken: suspend (ByteArray) -> ByteArray,
    getPublicKeyBytes: suspend () -> ByteArray,
    onStatus: (String) -> Unit = {},
    timeoutMs: Int = 45000,
) : AdbTransportSession(transport, signToken, getPublicKeyBytes, onStatus, timeoutMs) {

    suspend fun inspect(): InspectedDeviceProfile {
        val session = connect()
        onStatus("READING_DEVICE_INFO")
        val propCmds = GETPROP_KEYS.map { (k, p) -> "echo $k=\$(getprop $p)" } + listOf(
            "echo BATTERY=\$(dumpsys battery 2>/dev/null | grep -m1 'level:' | tr -dc '0-9')",
            "echo ACCOUNTS=\$(dumpsys account 2>/dev/null | grep -Ec 'Account \\{.*type=(com\\.google|com\\.osp\\.app\\.signin)\\}' || echo 0)",
            "echo DEVOWNER=\$(dumpsys device_policy 2>/dev/null | grep -c 'Device Owner:' || echo 0)",
        )
        return parseInspectionOutput(runShell(propCmds.joinToString("; ")), session.deviceBanner)
    }

    suspend fun powerOff() {
        connect()
        onStatus("POWERING_OFF")
        runCatching { runShell("reboot -p || svc power shutdown") }
    }

    suspend fun runShell(command: String): String {
        val localId = 7
        sendFrame(AdbWire.CMD_OPEN, localId, 0, "shell:$command\u0000".toByteArray(Charsets.US_ASCII))
        val out = StringBuilder()
        var remoteId = 0
        while (true) {
            val frame = recvFrame(timeoutMs)
            when (frame.command) {
                AdbWire.CMD_OKAY -> remoteId = frame.arg0
                AdbWire.CMD_WRTE -> {
                    remoteId = frame.arg0
                    out.append(String(frame.payload, Charsets.UTF_8))
                    sendFrame(AdbWire.CMD_OKAY, localId, remoteId, EMPTY_BYTES)
                }
                AdbWire.CMD_CLSE -> {
                    if (remoteId != 0) runCatching { sendFrame(AdbWire.CMD_CLSE, localId, remoteId, EMPTY_BYTES) }
                    break
                }
                else -> break
            }
        }
        return out.toString()
    }

    companion object {
        private val GETPROP_KEYS = listOf(
            "DEVICE" to "ro.product.device", "MODEL" to "ro.boot.em.model", "PROD_MODEL" to "ro.product.model",
            "MANUFACTURER" to "ro.product.manufacturer", "BRAND" to "ro.product.brand", "MARKET_NAME" to "ro.product.marketname",
            "BOOTLOADER" to "ro.boot.bootloader", "RELEASE" to "ro.build.version.release", "CSC" to "ro.csc.sales_code",
            "FLASH_LOCKED" to "ro.boot.flash.locked", "VERIFIED_BOOT" to "ro.boot.verifiedbootstate", "WARRANTY_BIT" to "ro.boot.warranty_bit",
            "AB_UPDATE" to "ro.build.ab_update", "CPU_ABI" to "ro.product.cpu.abi", "TREBLE" to "ro.treble.enabled",
            "VNDK" to "ro.vndk.version", "DYNAMIC_PARTS" to "ro.boot.dynamic_partitions", "BOARD_PLATFORM" to "ro.board.platform",
            "LINEAGE" to "ro.lineage.version", "CRD" to "ro.crdroid.version", "EOS" to "ro.e.version", "EVOX" to "ro.evolution.version",
            "DERP" to "ro.derpfest.version", "INF" to "ro.infinity.version", "AXION" to "ro.axion.version", "AOSPA" to "ro.aospa.version",
        )
        private val CUSTOM_ROM_KEYS = listOf("LINEAGE", "CRD", "EOS", "EVOX", "DERP", "INF", "AXION", "AOSPA")

        fun canonicalizeCodename(rawDevice: String, model: String): String {
            val dev = rawDevice.trim().lowercase()
            val norm = model.trim().uppercase().removePrefix("SM-")
            return when {
                (dev == "beyond2" || dev == "beyond2ltexx") && (norm.startsWith("G975F") || norm.startsWith("G975N")) -> "beyond2lte"
                (dev == "beyond1" || dev == "beyond1ltexx") && (norm.startsWith("G973F") || norm.startsWith("G973N")) -> "beyond1lte"
                (dev == "beyond0" || dev == "beyond0ltexx") && (norm.startsWith("G970F") || norm.startsWith("G970N")) -> "beyond0lte"
                (dev == "beyondx" || dev == "beyondxxx") && (norm.startsWith("G977B") || norm.startsWith("G977N")) -> "beyondx"
                else -> dev.ifBlank { "unknown" }
            }
        }

        fun parseInspectionOutput(raw: String, banner: String): InspectedDeviceProfile {
            val kv = buildMap {
                for (line in raw.lines()) {
                    val eq = line.indexOf('=')
                    if (eq > 0) put(line.substring(0, eq).trim().uppercase(), line.substring(eq + 1).trim())
                }
            }
            val model = kv["MODEL"].takeUnless { it.isNullOrBlank() } ?: kv["PROD_MODEL"].takeUnless { it.isNullOrBlank() } ?: "UNKNOWN"
            val flashLocked = when {
                kv["FLASH_LOCKED"] == "1" -> true
                kv["FLASH_LOCKED"] == "0" -> false
                kv["VERIFIED_BOOT"].equals("orange", ignoreCase = true) -> false
                kv["VERIFIED_BOOT"].equals("green", ignoreCase = true) -> true
                else -> null
            }
            val abi = kv["CPU_ABI"].orEmpty().lowercase()
            val rawDev = kv["DEVICE"].orEmpty().trim()
            return InspectedDeviceProfile(
                codename = canonicalizeCodename(rawDev, model), model = model,
                manufacturer = kv["MANUFACTURER"].orEmpty(), brand = kv["BRAND"].orEmpty(), marketName = kv["MARKET_NAME"].orEmpty(),
                bootloaderVersion = kv["BOOTLOADER"].orEmpty(), androidRelease = kv["RELEASE"].orEmpty(), salesCode = kv["CSC"].orEmpty(),
                flashLocked = flashLocked, knoxWarrantyBit = kv["WARRANTY_BIT"]?.toIntOrNull(), batteryPercent = kv["BATTERY"]?.toIntOrNull(),
                detectedAccountsCount = kv["ACCOUNTS"]?.toIntOrNull() ?: 0, hasDeviceOwner = (kv["DEVOWNER"]?.toIntOrNull() ?: 0) > 0,
                isCustomOs = CUSTOM_ROM_KEYS.any { !kv[it].isNullOrBlank() }, isAbDevice = kv["AB_UPDATE"].equals("true", ignoreCase = true),
                cpuArch = if (abi.startsWith("armeabi")) "arm" else "arm64", deviceBanner = banner, inspectedViaAdb = true,
                rawCodename = rawDev, trebleEnabled = kv["TREBLE"].equals("true", ignoreCase = true),
                vndkVersion = kv["VNDK"].orEmpty(), dynamicPartitions = kv["DYNAMIC_PARTS"].equals("true", ignoreCase = true),
                boardPlatform = kv["BOARD_PLATFORM"].orEmpty(),
            )
        }
    }
}

enum class SideloadOutcome { AWAITING_VISUAL_STATUS_0, FAILED }
data class SideloadProgress(val blocksServed: Long, val bytesServed: Long, val totalBytes: Long, val highestOffset: Long)
data class SideloadResult(val outcome: SideloadOutcome, val blocksServed: Long, val bytesServed: Long, val earlyCloseObserved: Boolean, val message: String)

class AdbSideloadClient(
    transport: UsbBulkTransport,
    signToken: suspend (ByteArray) -> ByteArray,
    getPublicKeyBytes: suspend () -> ByteArray,
    onStatus: (String) -> Unit = {},
    private val blockSize: Int = 65536,
    private val commandTimeoutMs: Int = 600_000,
) : AdbTransportSession(transport, signToken, getPublicKeyBytes, onStatus, 45000) {

    suspend fun sideload(
        fileSize: Long,
        readSlice: suspend (offset: Long, length: Int) -> ByteArray,
        onProgress: ((SideloadProgress) -> Unit)? = null,
    ): SideloadResult {
        require(fileSize > 0L) { "Sideload package must be non-empty" }
        val session = connect()
        val localId = 11
        sendFrame(AdbWire.CMD_OPEN, localId, 0, "sideload-host:$fileSize:$blockSize\u0000".toByteArray(Charsets.US_ASCII), timeoutMs)
        var remoteId = 0
        while (remoteId == 0) {
            val f = recvFrame(timeoutMs)
            when (f.command) {
                AdbWire.CMD_OKAY -> remoteId = f.arg0
                AdbWire.CMD_CLSE -> return SideloadResult(SideloadOutcome.FAILED, 0, 0, false, "Recovery rejected sideload-host stream (ensure 'Apply update -> Apply from ADB' is active).")
                else -> error("Unexpected ADB reply during sideload OPEN: 0x${f.command.toString(16)}")
            }
        }
        onStatus("SIDELOAD_STREAMING")
        var blocks = 0L; var bytes = 0L; var highest = 0L
        val maxWrte = min(session.peerMaxData, blockSize).coerceAtLeast(4096)
        val totalBlocks = (fileSize + blockSize - 1L) / blockSize
        val prefetchDepth = 16

        fun closeResult(pct: Long): SideloadResult {
            val ok = pct >= 45L
            if (ok) onStatus("AWAITING_VISUAL_STATUS_0")
            val msg = if (ok) "Sideload stream closed at ~$pct%. Verify 'Install completed with status 0' on target phone screen before rebooting."
            else "Sideload stream closed prematurely at $pct%."
            return SideloadResult(if (ok) SideloadOutcome.AWAITING_VISUAL_STATUS_0 else SideloadOutcome.FAILED, blocks, bytes, ok, msg)
        }

        return coroutineScope {
            val prefetch = LinkedHashMap<Long, Deferred<ByteArray>>()
            val readLock = Mutex()
            fun queueAhead(bIdx: Long) {
                if (bIdx < 0L || bIdx >= totalBlocks || prefetch.containsKey(bIdx)) return
                val off = bIdx * blockSize.toLong()
                prefetch[bIdx] = async { readLock.withLock { readSlice(off, min(blockSize.toLong(), fileSize - off).toInt()) } }
            }
            fun cancelAll() { prefetch.values.forEach { it.cancel() }; prefetch.clear() }
            try {
                while (true) {
                    val frame = try { recvFrame(commandTimeoutMs) } catch (e: Exception) {
                        val pct = (highest * 100L) / fileSize
                        if (pct >= 45L) return@coroutineScope closeResult(pct) else throw e
                    }
                    when (frame.command) {
                        AdbWire.CMD_CLSE -> return@coroutineScope closeResult((highest * 100L) / fileSize)
                        AdbWire.CMD_WRTE -> {
                            sendFrame(AdbWire.CMD_OKAY, localId, remoteId, EMPTY_BYTES, timeoutMs)
                            val token = String(frame.payload, Charsets.US_ASCII).trim()
                            if (token == "DONEDONE") {
                                onStatus("AWAITING_VISUAL_STATUS_0")
                                return@coroutineScope SideloadResult(SideloadOutcome.AWAITING_VISUAL_STATUS_0, blocks, bytes, false, "Recovery sent DONEDONE. Visually verify 'Install completed with status 0' on the target screen before rebooting.")
                            }
                            if (token == "FAILFAIL" || token == "FAIL") {
                                onStatus("SIDELOAD_FAILED")
                                return@coroutineScope SideloadResult(SideloadOutcome.FAILED, blocks, bytes, false, "Recovery reported FAILFAIL during sideload.")
                            }
                            val blockIdx = token.toLongOrNull() ?: error("Unexpected 8-byte sideload request from minadbd: '$token'")
                            val offset = blockIdx * blockSize.toLong()
                            if (offset >= fileSize) error("Requested sideload block #$blockIdx (offset=$offset) exceeds fileSize=$fileSize")
                            val deferred = prefetch.remove(blockIdx)
                            if (prefetch.size > prefetchDepth * 2) {
                                val stale = prefetch.keys.filter { it < blockIdx || it > blockIdx + prefetchDepth }
                                stale.forEach { prefetch.remove(it)?.cancel() }
                            }
                            for (i in 1L..prefetchDepth.toLong()) queueAhead(blockIdx + i)
                            val chunk = deferred?.await() ?: readLock.withLock { readSlice(offset, min(blockSize.toLong(), fileSize - offset).toInt()) }
                            if (chunk.size <= maxWrte) {
                                sendFrame(AdbWire.CMD_WRTE, localId, remoteId, chunk, timeoutMs)
                                val ack = recvFrame(commandTimeoutMs)
                                if (ack.command == AdbWire.CMD_CLSE) return@coroutineScope SideloadResult(SideloadOutcome.AWAITING_VISUAL_STATUS_0, blocks, bytes, true, "Recovery closed stream mid-block (normal on completion). Visually verify 'status 0'.")
                                if (ack.command != AdbWire.CMD_OKAY) error("Expected ADB OKAY after sideload WRTE, got 0x${ack.command.toString(16)}")
                            } else {
                                var pos = 0
                                while (pos < chunk.size) {
                                    val end = min(chunk.size, pos + maxWrte)
                                    sendFrame(AdbWire.CMD_WRTE, localId, remoteId, chunk.copyOfRange(pos, end), timeoutMs)
                                    val ack = recvFrame(commandTimeoutMs)
                                    if (ack.command == AdbWire.CMD_CLSE) return@coroutineScope SideloadResult(SideloadOutcome.AWAITING_VISUAL_STATUS_0, blocks, bytes, true, "Recovery closed stream mid-block (normal on completion). Visually verify 'status 0'.")
                                    if (ack.command != AdbWire.CMD_OKAY) error("Expected ADB OKAY after sideload WRTE, got 0x${ack.command.toString(16)}")
                                    pos = end
                                }
                            }
                            blocks++; bytes += chunk.size; highest = maxOf(highest, offset + chunk.size)
                            onProgress?.invoke(SideloadProgress(blocks, bytes, fileSize, highest))
                        }
                        AdbWire.CMD_OKAY -> Unit
                        else -> error("Unexpected ADB command during sideload: 0x${frame.command.toString(16)}")
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                error("Unreachable")
            } finally { cancelAll() }
        }
    }
}
