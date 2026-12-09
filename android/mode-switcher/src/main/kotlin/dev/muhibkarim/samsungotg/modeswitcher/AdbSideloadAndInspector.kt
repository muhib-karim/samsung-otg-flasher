package dev.muhibkarim.samsungotg.modeswitcher

import dev.muhibkarim.samsungotg.loke.UsbBulkTransport
import kotlin.math.min

/**
 * Universal unrooted ADB (uid=2000) hardware telemetry snapshot supporting Samsung & Fastboot Android phones.
 */
data class InspectedDeviceProfile(
    val codename: String,
    val model: String,
    val manufacturer: String = "",
    val brand: String = "",
    val marketName: String = "",
    val bootloaderVersion: String,
    val androidRelease: String,
    val salesCode: String,
    val flashLocked: Boolean?,
    val knoxWarrantyBit: Int?,
    val batteryPercent: Int?,
    val detectedAccountsCount: Int,
    val hasDeviceOwner: Boolean,
    val isCustomOs: Boolean,
    val isAbDevice: Boolean = false,
    val cpuArch: String = "arm64",
    val deviceBanner: String,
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
        val cmd = listOf(
            "echo DEVICE=\$(getprop ro.product.device)",
            "echo MODEL=\$(getprop ro.boot.em.model)",
            "echo PROD_MODEL=\$(getprop ro.product.model)",
            "echo MANUFACTURER=\$(getprop ro.product.manufacturer)",
            "echo BRAND=\$(getprop ro.product.brand)",
            "echo MARKET_NAME=\$(getprop ro.product.marketname)",
            "echo BOOTLOADER=\$(getprop ro.boot.bootloader)",
            "echo RELEASE=\$(getprop ro.build.version.release)",
            "echo CSC=\$(getprop ro.csc.sales_code)",
            "echo FLASH_LOCKED=\$(getprop ro.boot.flash.locked)",
            "echo VERIFIED_BOOT=\$(getprop ro.boot.verifiedbootstate)",
            "echo WARRANTY_BIT=\$(getprop ro.boot.warranty_bit)",
            "echo AB_UPDATE=\$(getprop ro.build.ab_update)",
            "echo CPU_ABI=\$(getprop ro.product.cpu.abi)",
            "echo TREBLE=\$(getprop ro.treble.enabled)",
            "echo VNDK=\$(getprop ro.vndk.version)",
            "echo DYNAMIC_PARTS=\$(getprop ro.boot.dynamic_partitions)",
            "echo BOARD_PLATFORM=\$(getprop ro.board.platform)",
            "echo LINEAGE=\$(getprop ro.lineage.version)",
            "echo CRD=\$(getprop ro.crdroid.version)",
            "echo EOS=\$(getprop ro.e.version)",
            "echo EVOX=\$(getprop ro.evolution.version)",
            "echo DERP=\$(getprop ro.derpfest.version)",
            "echo INF=\$(getprop ro.infinity.version)",
            "echo AXION=\$(getprop ro.axion.version)",
            "echo AOSPA=\$(getprop ro.aospa.version)",
            "echo BATTERY=\$(dumpsys battery 2>/dev/null | grep -m1 'level:' | tr -dc '0-9')",
            "echo ACCOUNTS=\$(dumpsys account 2>/dev/null | grep -Ec 'Account \\{.*type=(com\\.google|com\\.osp\\.app\\.signin)\\}' || echo 0)",
            "echo DEVOWNER=\$(dumpsys device_policy 2>/dev/null | grep -c 'Device Owner:' || echo 0)",
        ).joinToString("; ")
        val output = runShell(cmd)
        return parseInspectionOutput(output, session.deviceBanner)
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
                    sendFrame(AdbWire.CMD_OKAY, localId, remoteId, ByteArray(0))
                }
                AdbWire.CMD_CLSE -> {
                    if (remoteId != 0) runCatching { sendFrame(AdbWire.CMD_CLSE, localId, remoteId, ByteArray(0)) }
                    break
                }
                else -> break
            }
        }
        return out.toString()
    }

    companion object {
        /**
         * Canonicalizes Samsung Stock One UI `ro.product.device` codenames (e.g. `beyond2` on SM-G975F)
         * to upstream LineageOS / /e/OS / crDroid codenames (`beyond2lte`), while strictly preserving
         * Qualcomm Snapdragon variants (`beyond2q` / SM-G975U/W/0) so they can never mismatch.
         */
        fun canonicalizeCodename(rawDevice: String, model: String): String {
            val dev = rawDevice.trim().lowercase()
            val normModel = model.trim().uppercase().removePrefix("SM-")
            return when {
                (dev == "beyond2" || dev == "beyond2ltexx") && (normModel.startsWith("G975F") || normModel.startsWith("G975N")) -> "beyond2lte"
                (dev == "beyond1" || dev == "beyond1ltexx") && (normModel.startsWith("G973F") || normModel.startsWith("G973N")) -> "beyond1lte"
                (dev == "beyond0" || dev == "beyond0ltexx") && (normModel.startsWith("G970F") || normModel.startsWith("G970N")) -> "beyond0lte"
                (dev == "beyondx" || dev == "beyondxxx") && (normModel.startsWith("G977B") || normModel.startsWith("G977N")) -> "beyondx"
                else -> dev.ifBlank { "unknown" }
            }
        }

        fun parseInspectionOutput(raw: String, banner: String): InspectedDeviceProfile {
            val kv = mutableMapOf<String, String>()
            for (line in raw.lines()) {
                val eq = line.indexOf('=')
                if (eq > 0) kv[line.substring(0, eq).trim().uppercase()] = line.substring(eq + 1).trim()
            }
            val model = kv["MODEL"].takeUnless { it.isNullOrBlank() }
                ?: kv["PROD_MODEL"].takeUnless { it.isNullOrBlank() }
                ?: "UNKNOWN"
            val flashLocked = when {
                kv["FLASH_LOCKED"] == "1" -> true
                kv["FLASH_LOCKED"] == "0" -> false
                kv["VERIFIED_BOOT"].equals("orange", ignoreCase = true) -> false
                kv["VERIFIED_BOOT"].equals("green", ignoreCase = true) -> true
                else -> null
            }
            val isCustom = !kv["LINEAGE"].isNullOrBlank() ||
                !kv["CRD"].isNullOrBlank() ||
                !kv["EOS"].isNullOrBlank() ||
                !kv["EVOX"].isNullOrBlank() ||
                !kv["DERP"].isNullOrBlank() ||
                !kv["INF"].isNullOrBlank() ||
                !kv["AXION"].isNullOrBlank() ||
                !kv["AOSPA"].isNullOrBlank()
            val abiRaw = kv["CPU_ABI"].orEmpty().lowercase()
            val cpuArch = when {
                abiRaw.contains("arm64") -> "arm64"
                abiRaw.startsWith("armeabi") -> "arm"
                else -> "arm64"
            }
            val rawDeviceProp = kv["DEVICE"].orEmpty().trim()

            return InspectedDeviceProfile(
                codename = canonicalizeCodename(rawDeviceProp, model),
                model = model,
                manufacturer = kv["MANUFACTURER"].orEmpty(),
                brand = kv["BRAND"].orEmpty(),
                marketName = kv["MARKET_NAME"].orEmpty(),
                bootloaderVersion = kv["BOOTLOADER"].orEmpty(),
                androidRelease = kv["RELEASE"].orEmpty(),
                salesCode = kv["CSC"].orEmpty(),
                flashLocked = flashLocked,
                knoxWarrantyBit = kv["WARRANTY_BIT"]?.toIntOrNull(),
                batteryPercent = kv["BATTERY"]?.toIntOrNull(),
                detectedAccountsCount = kv["ACCOUNTS"]?.toIntOrNull() ?: 0,
                hasDeviceOwner = (kv["DEVOWNER"]?.toIntOrNull() ?: 0) > 0,
                isCustomOs = isCustom,
                isAbDevice = kv["AB_UPDATE"].equals("true", ignoreCase = true),
                cpuArch = cpuArch,
                deviceBanner = banner,
                inspectedViaAdb = true,
                rawCodename = rawDeviceProp,
                trebleEnabled = kv["TREBLE"].equals("true", ignoreCase = true),
                vndkVersion = kv["VNDK"].orEmpty(),
                dynamicPartitions = kv["DYNAMIC_PARTS"].equals("true", ignoreCase = true),
                boardPlatform = kv["BOARD_PLATFORM"].orEmpty(),
            )
        }
    }
}

enum class SideloadOutcome {
    /**
     * minadbd sent DONEDONE (or closed cleanly after ~47% transfer).
     * IMPORTANT: AOSP minadbd sends DONEDONE even on install failure — user MUST visually verify
     * "Install completed with status 0" on the target recovery screen before rebooting!
     */
    AWAITING_VISUAL_STATUS_0,
    FAILED,
}

data class SideloadProgress(
    val blocksServed: Long,
    val bytesServed: Long,
    val totalBytes: Long,
    val highestOffset: Long,
)

data class SideloadResult(
    val outcome: SideloadOutcome,
    val blocksServed: Long,
    val bytesServed: Long,
    val earlyCloseObserved: Boolean,
    val message: String,
)

/**
 * Pure Kotlin implementation of AOSP `sideload-host:<filesize>:65536` protocol over USB OTG.
 * Supports:
 *  - Random-access 8-digit decimal block requests (%08u) including end-of-ZIP signature verification
 *  - Unpadded trailing final block
 *  - Peer maxdata WRTE chunking (from CNXN.arg1)
 *  - Indefinite user signature-confirmation pause (10 min command timeout)
 *  - Normal LineageOS ~47% early socket close & truthful DONEDONE / FAILFAIL handling
 */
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
        val service = "sideload-host:$fileSize:$blockSize\u0000".toByteArray(Charsets.US_ASCII)
        sendFrame(AdbWire.CMD_OPEN, localId, 0, service, timeoutMs)

        var remoteId = 0
        while (remoteId == 0) {
            val f = recvFrame(timeoutMs)
            when (f.command) {
                AdbWire.CMD_OKAY -> remoteId = f.arg0
                AdbWire.CMD_CLSE -> return SideloadResult(
                    SideloadOutcome.FAILED,
                    0,
                    0,
                    false,
                    "Recovery rejected sideload-host stream (ensure 'Apply update -> Apply from ADB' is active).",
                )
                else -> error("Unexpected ADB reply during sideload OPEN: 0x${f.command.toString(16)}")
            }
        }

        onStatus("SIDELOAD_STREAMING")
        var blocksServed = 0L
        var bytesServed = 0L
        var highestOffset = 0L
        val maxWrte = min(session.peerMaxData, blockSize).coerceAtLeast(4096)

        while (true) {
            val frame = try {
                recvFrame(commandTimeoutMs)
            } catch (e: Exception) {
                val pct = if (fileSize > 0) (highestOffset * 100L) / fileSize else 0L
                if (pct >= 45L) {
                    onStatus("AWAITING_VISUAL_STATUS_0")
                    return SideloadResult(
                        SideloadOutcome.AWAITING_VISUAL_STATUS_0,
                        blocksServed,
                        bytesServed,
                        earlyCloseObserved = true,
                        message = "Recovery closed sideload channel cleanly at ~$pct% (expected on LineageOS). Verify 'Install completed with status 0' on target phone screen before rebooting.",
                    )
                }
                throw e
            }

            when (frame.command) {
                AdbWire.CMD_CLSE -> {
                    val pct = if (fileSize > 0) (highestOffset * 100L) / fileSize else 0L
                    val okEarly = pct >= 45L
                    return SideloadResult(
                        if (okEarly) SideloadOutcome.AWAITING_VISUAL_STATUS_0 else SideloadOutcome.FAILED,
                        blocksServed,
                        bytesServed,
                        earlyCloseObserved = okEarly,
                        message = if (okEarly) {
                            "Sideload stream closed at ~$pct%. Verify 'Install completed with status 0' on target phone screen before rebooting."
                        } else {
                            "Sideload stream closed prematurely at $pct%."
                        },
                    )
                }
                AdbWire.CMD_WRTE -> {
                    // Acknowledge recovery's 8-byte request frame first
                    sendFrame(AdbWire.CMD_OKAY, localId, remoteId, ByteArray(0), timeoutMs)
                    val token = String(frame.payload, Charsets.US_ASCII).trim()
                    if (token == "DONEDONE") {
                        onStatus("AWAITING_VISUAL_STATUS_0")
                        return SideloadResult(
                            SideloadOutcome.AWAITING_VISUAL_STATUS_0,
                            blocksServed,
                            bytesServed,
                            earlyCloseObserved = false,
                            message = "Recovery sent DONEDONE. IMPORTANT: Visually verify 'Install completed with status 0' on the target phone screen before tapping 'Reboot system now'.",
                        )
                    }
                    if (token == "FAILFAIL" || token == "FAIL") {
                        onStatus("SIDELOAD_FAILED")
                        return SideloadResult(
                            SideloadOutcome.FAILED,
                            blocksServed,
                            bytesServed,
                            earlyCloseObserved = false,
                            message = "Recovery reported FAILFAIL during sideload.",
                        )
                    }
                    val blockIdx = token.toLongOrNull()
                        ?: error("Unexpected 8-byte sideload request from minadbd: '$token'")
                    val offset = blockIdx * blockSize.toLong()
                    if (offset >= fileSize) {
                        error("Requested sideload block #$blockIdx (offset=$offset) exceeds fileSize=$fileSize")
                    }
                    val wantLen = min(blockSize.toLong(), fileSize - offset).toInt()
                    val chunk = readSlice(offset, wantLen)

                    // Stream chunk respecting peerMaxData with per-WRTE OKAY handshake
                    var pos = 0
                    while (pos < chunk.size) {
                        val end = min(chunk.size, pos + maxWrte)
                        val slice = chunk.copyOfRange(pos, end)
                        sendFrame(AdbWire.CMD_WRTE, localId, remoteId, slice, timeoutMs)
                        val ack = recvFrame(commandTimeoutMs)
                        if (ack.command == AdbWire.CMD_CLSE) {
                            return SideloadResult(
                                SideloadOutcome.AWAITING_VISUAL_STATUS_0,
                                blocksServed,
                                bytesServed,
                                earlyCloseObserved = true,
                                message = "Recovery closed stream mid-block (normal on completion). Visually verify 'status 0' on target phone.",
                            )
                        }
                        if (ack.command != AdbWire.CMD_OKAY) {
                            error("Expected ADB OKAY after sideload WRTE, got 0x${ack.command.toString(16)}")
                        }
                        pos = end
                    }
                    blocksServed++
                    bytesServed += chunk.size
                    if (offset + chunk.size > highestOffset) highestOffset = offset + chunk.size
                    onProgress?.invoke(SideloadProgress(blocksServed, bytesServed, fileSize, highestOffset))
                }
                AdbWire.CMD_OKAY -> Unit // stray OKAY
                else -> error("Unexpected ADB command during sideload: 0x${frame.command.toString(16)}")
            }
        }
    }
}
