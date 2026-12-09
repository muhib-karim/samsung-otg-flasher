package dev.muhibkarim.samsungotg.modeswitcher

import dev.muhibkarim.samsungotg.loke.UsbBulkTransport
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max
import kotlin.math.min

const val SAMSUNG_VID = 0x04E8
const val GOOGLE_VID = 0x18D1
const val ONEPLUS_VID = 0x2A70
const val MOTOROLA_VID = 0x22B8
const val XIAOMI_VID = 0x2717
const val FAIRPHONE_VID = 0x2E17
const val NOTHING_VID = 0x2B4C
const val SONY_VID = 0x0FCE
const val ASUS_VID = 0x0B05
const val LENOVO_VID = 0x17EF
const val OPPO_VID = 0x22D9
const val VIVO_VID = 0x2D95
const val HUAWEI_VID = 0x12D1
const val LG_VID = 0x1004
const val HTC_VID = 0x0BB4
const val ZTE_VID = 0x19D2
const val FOXCONN_NOKIA_VID = 0x0489
const val HMD_NOKIA_VID = 0x2E04
const val TCL_VID = 0x1BBB
const val SHARP_VID = 0x04DD
const val KYOCERA_VID = 0x0482
const val MEIZU_VID = 0x2A45
const val RAZER_VID = 0x1532
const val NVIDIA_VID = 0x0955
const val AMAZON_VID = 0x1949
const val MEDIATEK_VID = 0x0E8D
const val QUALCOMM_VID = 0x05C6
const val UNISOC_VID = 0x1782
const val INTEL_VID = 0x8087

val SUPPORTED_ANDROID_VIDS = setOf(
    SAMSUNG_VID,
    GOOGLE_VID,
    ONEPLUS_VID,
    MOTOROLA_VID,
    XIAOMI_VID,
    FAIRPHONE_VID,
    NOTHING_VID,
    SONY_VID,
    ASUS_VID,
    LENOVO_VID,
    OPPO_VID,
    VIVO_VID,
    HUAWEI_VID,
    LG_VID,
    HTC_VID,
    ZTE_VID,
    FOXCONN_NOKIA_VID,
    HMD_NOKIA_VID,
    TCL_VID,
    SHARP_VID,
    KYOCERA_VID,
    MEIZU_VID,
    RAZER_VID,
    NVIDIA_VID,
    AMAZON_VID,
    MEDIATEK_VID,
    QUALCOMM_VID,
    UNISOC_VID,
    INTEL_VID,
)

val SAMSUNG_DOWNLOAD_PIDS = setOf(0x685D, 0x68C3, 0x6601)
val GOOGLE_RECOVERY_PIDS = setOf(0x4EE7, 0xD001)

data class UsbInterfaceDesc(
    val interfaceNumber: Int,
    val interfaceClass: Int,
    val interfaceSubclass: Int,
    val interfaceProtocol: Int,
)

data class UsbDeviceDesc(
    val vendorId: Int,
    val productId: Int,
    val interfaces: List<UsbInterfaceDesc>,
    val productName: String? = null,
)

sealed interface SamsungUsbMode {
    val vid: Int
    val pid: Int
    data class Adb(override val vid: Int, override val pid: Int, val interfaceNumber: Int) : SamsungUsbMode
    /** Custom Recovery (LineageOS / /e/OS / crDroid) exposes Google VID 0x18D1, PID 0x4EE7/0xD001 with ADB/Sideload. */
    data class RecoveryAdb(override val vid: Int, override val pid: Int, val interfaceNumber: Int) : SamsungUsbMode
    /** Standard AOSP Fastboot bootloader/fastbootd interface (0xFF / 0x42 / 0x03) across Pixel, OnePlus, Fairphone, Nothing, Motorola, Xiaomi, etc. */
    data class Fastboot(override val vid: Int, override val pid: Int, val interfaceNumber: Int) : SamsungUsbMode
    data class DownloadMode(override val vid: Int, override val pid: Int, val interfaceNumber: Int) : SamsungUsbMode
    data class CdcAcm(override val vid: Int, override val pid: Int, val interfaceNumber: Int) : SamsungUsbMode
    data class Unknown(override val vid: Int, override val pid: Int) : SamsungUsbMode
}

enum class RebootTarget(val streamName: String) {
    DOWNLOAD("reboot:download\u0000"),
    RECOVERY("reboot:recovery\u0000"),
    BOOTLOADER("reboot:bootloader\u0000"),
    FASTBOOTD("reboot:fastboot\u0000"),
    NORMAL("reboot:\u0000"),
}

object SamsungUsbClassifier {
    fun classify(desc: UsbDeviceDesc): SamsungUsbMode {
        val fastboot = desc.interfaces.firstOrNull {
            it.interfaceClass == 0xFF && it.interfaceSubclass == 0x42 && it.interfaceProtocol == 0x03
        }
        if (fastboot != null) {
            return SamsungUsbMode.Fastboot(desc.vendorId, desc.productId, fastboot.interfaceNumber)
        }

        val adb = desc.interfaces.firstOrNull {
            it.interfaceClass == 0xFF && it.interfaceSubclass == 0x42 && it.interfaceProtocol == 0x01
        }
        if (adb != null) {
            val isRecovery = (desc.vendorId == GOOGLE_VID && desc.productId in GOOGLE_RECOVERY_PIDS) ||
                (desc.productName?.contains("recovery", ignoreCase = true) == true) ||
                (desc.productName?.contains("sideload", ignoreCase = true) == true)
            if (isRecovery) {
                return SamsungUsbMode.RecoveryAdb(desc.vendorId, desc.productId, adb.interfaceNumber)
            }
            return SamsungUsbMode.Adb(desc.vendorId, desc.productId, adb.interfaceNumber)
        }

        if (desc.vendorId != SAMSUNG_VID) return SamsungUsbMode.Unknown(desc.vendorId, desc.productId)

        if (desc.productId in SAMSUNG_DOWNLOAD_PIDS) {
            val dataIf = desc.interfaces.firstOrNull { it.interfaceClass == 0x0A }
            return SamsungUsbMode.DownloadMode(desc.vendorId, desc.productId, dataIf?.interfaceNumber ?: 1)
        }
        // Samsung Stock CDC-ACM AT commands travel over Class 0x0A (CDC Data bulk endpoints), NOT 0x02/0x02 Control!
        val hasCdcControl = desc.interfaces.any { it.interfaceClass == 0x02 && it.interfaceSubclass == 0x02 }
        if (hasCdcControl) {
            val cdcData = desc.interfaces.firstOrNull { it.interfaceClass == 0x0A }
            val fallbackCtrl = desc.interfaces.first { it.interfaceClass == 0x02 && it.interfaceSubclass == 0x02 }
            return SamsungUsbMode.CdcAcm(
                desc.vendorId,
                desc.productId,
                (cdcData ?: fallbackCtrl).interfaceNumber,
            )
        }
        return SamsungUsbMode.Unknown(desc.vendorId, desc.productId)
    }
}

object AdbWire {
    const val CMD_CNXN = 0x4E584E43
    const val CMD_AUTH = 0x48545541
    const val CMD_OPEN = 0x4E45504F
    const val CMD_OKAY = 0x59414B4F
    const val CMD_CLSE = 0x45534C43
    const val CMD_WRTE = 0x45545257
    const val AUTH_TOKEN = 1
    const val AUTH_SIGNATURE = 2
    const val AUTH_RSAPUBLICKEY = 3
    const val VERSION = 0x01000001
    const val MAXDATA = 256 * 1024
    const val HEADER_SIZE = 24

    data class Frame(val command: Int, val arg0: Int, val arg1: Int, val payload: ByteArray)

    fun checksum(payload: ByteArray): Int {
        var sum = 0
        for (b in payload) sum += (b.toInt() and 0xFF)
        return sum
    }

    fun encodeHeader(command: Int, arg0: Int, arg1: Int, payload: ByteArray): ByteArray {
        val bb = ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(0, command)
        bb.putInt(4, arg0)
        bb.putInt(8, arg1)
        bb.putInt(12, payload.size)
        bb.putInt(16, checksum(payload))
        bb.putInt(20, command xor -1)
        return bb.array()
    }

    fun decodeHeader(header: ByteArray): Triple<Int, Pair<Int, Int>, Int> {
        require(header.size >= HEADER_SIZE) { "Short ADB header: ${header.size}" }
        val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = bb.getInt(0)
        val arg0 = bb.getInt(4)
        val arg1 = bb.getInt(8)
        val len = bb.getInt(12)
        val magic = bb.getInt(20)
        require((cmd xor -1) == magic) { "Invalid ADB magic" }
        return Triple(cmd, arg0 to arg1, len)
    }
}

/**
 * Buffered USB reader that always requests >= 512 bytes from the underlying USB transport
 * to prevent Linux xHCI -EOVERFLOW on High-Speed endpoints while serving exact-length reads.
 */
class BufferedUsbReader(
    private val transport: UsbBulkTransport,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private var buffer = ByteArray(0)
    private var offset = 0

    suspend fun readExact(length: Int, timeoutMs: Int): ByteArray {
        if (length == 0) return ByteArray(0)
        val out = ByteArray(length)
        var filled = 0
        val deadline = nowMs() + max(timeoutMs, 1).toLong()
        while (filled < length) {
            currentCoroutineContext().ensureActive()
            val available = buffer.size - offset
            if (available > 0) {
                val take = min(available, length - filled)
                System.arraycopy(buffer, offset, out, filled, take)
                offset += take
                filled += take
            } else {
                val remaining = (deadline - nowMs()).toInt()
                if (remaining <= 0) {
                    error("USB read timed out after ${timeoutMs}ms (received $filled/$length bytes)")
                }
                val requestLen = max(512, length - filled)
                val chunk = transport.bulkIn(requestLen, remaining)
                if (chunk.isEmpty()) {
                    if (nowMs() >= deadline) {
                        error("USB read timed out after ${timeoutMs}ms (empty packets, $filled/$length bytes)")
                    }
                    continue
                }
                buffer = chunk
                offset = 0
            }
        }
        return out
    }
}

data class AdbSession(
    val deviceBanner: String,
    val peerMaxData: Int,
)

open class AdbTransportSession(
    protected val transport: UsbBulkTransport,
    private val signToken: suspend (ByteArray) -> ByteArray,
    private val getPublicKeyBytes: suspend () -> ByteArray,
    protected val onStatus: (String) -> Unit = {},
    protected val timeoutMs: Int = 45000,
) {
    private val reader = BufferedUsbReader(transport)

    suspend fun sendFrame(cmd: Int, arg0: Int, arg1: Int, payload: ByteArray, opTimeoutMs: Int = timeoutMs) {
        transport.bulkOut(AdbWire.encodeHeader(cmd, arg0, arg1, payload), opTimeoutMs)
        if (payload.isNotEmpty()) {
            transport.bulkOut(payload, opTimeoutMs)
            // USB 2.0 High-Speed ADB requires a ZLP when payload is an exact multiple of 512 bytes
            if (payload.size % 512 == 0) {
                transport.sendZlp(opTimeoutMs)
            }
        }
    }

    suspend fun recvFrame(opTimeoutMs: Int = timeoutMs): AdbWire.Frame {
        val hdr = reader.readExact(AdbWire.HEADER_SIZE, opTimeoutMs)
        val (cmd, args, len) = AdbWire.decodeHeader(hdr)
        val payload = if (len > 0) reader.readExact(len, opTimeoutMs) else ByteArray(0)
        return AdbWire.Frame(cmd, args.first, args.second, payload)
    }

    suspend fun connect(initialTimeoutMs: Int = 8000): AdbSession {
        onStatus("CONNECTING")
        // Best-effort quick drain of any stale packet left in USB IN FIFO from a prior session
        runCatching { transport.drainInput(80) }
        sendFrame(
            AdbWire.CMD_CNXN,
            AdbWire.VERSION,
            AdbWire.MAXDATA,
            "host::features=stat_v2\u0000".toByteArray(Charsets.US_ASCII),
            opTimeoutMs = initialTimeoutMs,
        )
        var signed = false
        var waitingForUserAllow = false
        for (step in 0 until 16) {
            val frame = recvFrame(if (waitingForUserAllow) timeoutMs else initialTimeoutMs)
            when {
                frame.command == AdbWire.CMD_CNXN -> {
                    val banner = String(frame.payload, Charsets.US_ASCII).trimEnd('\u0000')
                    val peerMax = if (frame.arg1 in 4096..AdbWire.MAXDATA) frame.arg1 else 4096
                    onStatus("CONNECTED")
                    return AdbSession(banner, peerMax)
                }
                frame.command == AdbWire.CMD_AUTH && frame.arg0 == AdbWire.AUTH_TOKEN -> {
                    onStatus("AWAITING_ADB_RSA_CONFIRMATION")
                    if (!signed) {
                        signed = true
                        sendFrame(AdbWire.CMD_AUTH, AdbWire.AUTH_SIGNATURE, 0, signToken(frame.payload), opTimeoutMs = initialTimeoutMs)
                    } else {
                        waitingForUserAllow = true
                        onStatus("AWAITING_USER_ALLOW_ON_TARGET")
                        sendFrame(AdbWire.CMD_AUTH, AdbWire.AUTH_RSAPUBLICKEY, 0, getPublicKeyBytes(), opTimeoutMs = initialTimeoutMs)
                    }
                }
                // Ignore stale frames left in USB IN FIFO from a previous aborted ADB session
                frame.command == AdbWire.CMD_CLSE || frame.command == AdbWire.CMD_OKAY || frame.command == AdbWire.CMD_WRTE -> continue
                else -> error("Unexpected ADB command 0x${frame.command.toString(16)}")
            }
        }
        error("ADB handshake did not return CNXN")
    }
}

data class AdbRebootResult(val target: RebootTarget, val deviceBanner: String)

class AdbRebootClient(
    transport: UsbBulkTransport,
    signToken: suspend (ByteArray) -> ByteArray,
    getPublicKeyBytes: suspend () -> ByteArray,
    onStatus: (String) -> Unit = {},
    timeoutMs: Int = 45000,
) : AdbTransportSession(transport, signToken, getPublicKeyBytes, onStatus, timeoutMs) {

    suspend fun reboot(target: RebootTarget): AdbRebootResult {
        val session = connect()
        sendFrame(AdbWire.CMD_OPEN, 1, 0, target.streamName.toByteArray(Charsets.US_ASCII))
        runCatching { recvFrame(3000) } // Device may drop USB immediately while rebooting
        onStatus("REBOOT_SENT")
        return AdbRebootResult(target, session.deviceBanner)
    }
}

object SamsungAtProbe {
    /** Official Samsung Stock One UI CDC-ACM AT command to enter Download Mode (verified in samloader-rs). */
    const val REBOOT_DOWNLOAD_CMD = "AT+SUDDLMOD=0,0\r"

    fun buildCommand(cmd: String): ByteArray = "${cmd.trimEnd('\r', '\n')}\r\n".toByteArray(Charsets.US_ASCII)

    fun buildRebootDownloadCommand(): ByteArray = REBOOT_DOWNLOAD_CMD.toByteArray(Charsets.US_ASCII)

    fun parseResponse(raw: String): Pair<String, Map<String, String>> {
        if (raw.contains("+CME ERROR", ignoreCase = true)) return "AT_COMMAND_REJECTED_CME_ERROR" to emptyMap()
        val fields = Regex("([A-Z0-9_]+)\\(([^)]*)\\)").findAll(raw).associate { it.groupValues[1] to it.groupValues[2] }
        val status = when {
            Regex("\\bOK\\b").containsMatchIn(raw) -> "OK"
            Regex("\\bERROR\\b").containsMatchIn(raw) -> "ERROR"
            else -> "UNKNOWN"
        }
        return status to fields
    }
}
