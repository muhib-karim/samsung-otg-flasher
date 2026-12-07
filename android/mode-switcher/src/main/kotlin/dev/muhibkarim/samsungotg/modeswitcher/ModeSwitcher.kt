package dev.muhibkarim.samsungotg.modeswitcher

import dev.muhibkarim.samsungotg.loke.UsbBulkTransport
import java.nio.ByteBuffer
import java.nio.ByteOrder

const val SAMSUNG_VID = 0x04E8
val SAMSUNG_DOWNLOAD_PIDS = setOf(0x685D, 0x68C3, 0x6601)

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
)

sealed interface SamsungUsbMode {
    val vid: Int
    val pid: Int
    data class Adb(override val vid: Int, override val pid: Int, val interfaceNumber: Int) : SamsungUsbMode
    data class DownloadMode(override val vid: Int, override val pid: Int, val interfaceNumber: Int) : SamsungUsbMode
    data class CdcAcm(override val vid: Int, override val pid: Int, val interfaceNumber: Int) : SamsungUsbMode
    data class Unknown(override val vid: Int, override val pid: Int) : SamsungUsbMode
}

enum class RebootTarget(val streamName: String) {
    DOWNLOAD("reboot:download\u0000"),
    RECOVERY("reboot:recovery\u0000"),
    BOOTLOADER("reboot:bootloader\u0000"),
    NORMAL("reboot:\u0000"),
}

object SamsungUsbClassifier {
    fun classify(desc: UsbDeviceDesc): SamsungUsbMode {
        if (desc.vendorId != SAMSUNG_VID) return SamsungUsbMode.Unknown(desc.vendorId, desc.productId)
        val adb = desc.interfaces.firstOrNull {
            it.interfaceClass == 0xFF && it.interfaceSubclass == 0x42 && it.interfaceProtocol == 0x01
        }
        if (adb != null) return SamsungUsbMode.Adb(desc.vendorId, desc.productId, adb.interfaceNumber)
        if (desc.productId in SAMSUNG_DOWNLOAD_PIDS) {
            val dataIf = desc.interfaces.firstOrNull { it.interfaceClass == 0x0A }
            return SamsungUsbMode.DownloadMode(desc.vendorId, desc.productId, dataIf?.interfaceNumber ?: 1)
        }
        val cdc = desc.interfaces.firstOrNull { it.interfaceClass == 0x02 && it.interfaceSubclass == 0x02 }
        if (cdc != null) return SamsungUsbMode.CdcAcm(desc.vendorId, desc.productId, cdc.interfaceNumber)
        return SamsungUsbMode.Unknown(desc.vendorId, desc.productId)
    }
}

object AdbWire {
    const val CMD_CNXN = 0x4E584E43
    const val CMD_AUTH = 0x48545541
    const val CMD_OPEN = 0x4E45504F
    const val CMD_OKAY = 0x59414B4F
    const val CMD_CLSE = 0x45534C43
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

data class AdbRebootResult(val target: RebootTarget, val deviceBanner: String)

class AdbRebootClient(
    private val transport: UsbBulkTransport,
    private val signToken: suspend (ByteArray) -> ByteArray,
    private val getPublicKeyBytes: suspend () -> ByteArray,
    private val onStatus: (String) -> Unit = {},
    private val timeoutMs: Int = 15000,
) {
    private suspend fun send(cmd: Int, arg0: Int, arg1: Int, payload: ByteArray) {
        transport.bulkOut(AdbWire.encodeHeader(cmd, arg0, arg1, payload), timeoutMs)
        if (payload.isNotEmpty()) transport.bulkOut(payload, timeoutMs)
    }

    private suspend fun recv(): AdbWire.Frame {
        val hdr = transport.bulkIn(AdbWire.HEADER_SIZE, timeoutMs)
        val (cmd, args, len) = AdbWire.decodeHeader(hdr)
        val payload = if (len > 0) transport.bulkIn(len, timeoutMs) else ByteArray(0)
        return AdbWire.Frame(cmd, args.first, args.second, payload)
    }

    suspend fun reboot(target: RebootTarget): AdbRebootResult {
        onStatus("CONNECTING")
        send(AdbWire.CMD_CNXN, AdbWire.VERSION, AdbWire.MAXDATA, "host::features=stat_v2\u0000".toByteArray(Charsets.US_ASCII))
        var signed = false
        var banner = ""
        for (step in 0 until 6) {
            val frame = recv()
            when {
                frame.command == AdbWire.CMD_CNXN -> {
                    banner = String(frame.payload, Charsets.US_ASCII).trimEnd('\u0000')
                    onStatus("CONNECTED")
                    break
                }
                frame.command == AdbWire.CMD_AUTH && frame.arg0 == AdbWire.AUTH_TOKEN -> {
                    onStatus("AWAITING_ADB_RSA_CONFIRMATION")
                    if (!signed) {
                        signed = true
                        send(AdbWire.CMD_AUTH, AdbWire.AUTH_SIGNATURE, 0, signToken(frame.payload))
                    } else {
                        send(AdbWire.CMD_AUTH, AdbWire.AUTH_RSAPUBLICKEY, 0, getPublicKeyBytes())
                    }
                }
                else -> error("Unexpected ADB command 0x${frame.command.toString(16)}")
            }
        }
        require(banner.isNotEmpty()) { "ADB handshake did not return CNXN" }
        send(AdbWire.CMD_OPEN, 1, 0, target.streamName.toByteArray(Charsets.US_ASCII))
        runCatching { recv() } // Device may drop USB immediately while rebooting
        onStatus("REBOOT_SENT")
        return AdbRebootResult(target, banner)
    }
}

object SamsungAtProbe {
    fun buildCommand(cmd: String): ByteArray = "${cmd.trimEnd('\r', '\n')}\r\n".toByteArray(Charsets.US_ASCII)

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
