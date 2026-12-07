package dev.muhibkarim.samsungotg.loke

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.min

interface UsbBulkTransport {
    suspend fun bulkOut(data: ByteArray, timeoutMs: Int = 5000): Int
    suspend fun bulkIn(length: Int, timeoutMs: Int = 5000): ByteArray
}

class LokeProtocolException(val code: String, message: String) : Exception(message)

data class LokeResponse(val responseType: Int, val value: Long)
data class LokeSessionInfo(val protocolVersion: Int, val rawResult: Long)

data class PitEntry(
    val binaryType: Int,
    val deviceType: Int,
    val identifier: Int,
    val attributes: Int,
    val updateAttributes: Int,
    val blockSizeOrOffset: Long,
    val blockCount: Long,
    val fileOffset: Long = 0L,
    val fileSize: Long = 0L,
    val partitionName: String,
    val flashFilename: String,
    val fotaFilename: String = "",
)

data class PitData(
    val magic: Long,
    val entryCount: Int,
    val unknown1: Long,
    val unknown2: Long,
    val entries: List<PitEntry>,
)

data class PitDumpResult(val raw: ByteArray, val parsed: PitData)

data class SamsungBuildInfo(
    val raw: String,
    val modelPrefix: String,
    val binaryRevisionChar: Char,
    val binaryRevision: Int,
)

data class AntiRollbackReport(
    val safe: Boolean,
    val reasons: List<String>,
    val device: SamsungBuildInfo,
    val firmware: SamsungBuildInfo,
)

object LokePackets {
    val HANDSHAKE_REQUEST: ByteArray = byteArrayOf(0x4F, 0x44, 0x49, 0x4E) // "ODIN"
    val HANDSHAKE_EXPECTED: ByteArray = byteArrayOf(0x4C, 0x4F, 0x4B, 0x45) // "LOKE"

    const val CONTROL_PACKET_SIZE = 1024
    const val RESPONSE_SIZE = 8
    const val PIT_CHUNK_SIZE = 500

    const val CONTROL_TYPE_SESSION = 0x64
    const val CONTROL_TYPE_PIT_FILE = 0x65
    // 0x66 (FILE_TRANSFER) intentionally omitted in V1 read-only mode
    const val CONTROL_TYPE_END_SESSION = 0x67

    const val SESSION_REQ_BEGIN = 0x00
    const val PIT_REQ_DUMP = 0x01
    const val PIT_REQ_PART = 0x02
    const val PIT_REQ_END_TRANSFER = 0x03
    const val END_SESSION_NO_REBOOT = 0x00
    const val END_SESSION_REBOOT = 0x01

    private fun makeControlPacket(controlType: Int, arg1: Int, arg2: Int? = null): ByteArray {
        val buf = ByteBuffer.allocate(CONTROL_PACKET_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0, controlType)
        buf.putInt(4, arg1)
        if (arg2 != null) buf.putInt(8, arg2)
        return buf.array()
    }

    fun encodeBeginSession(): ByteArray = makeControlPacket(CONTROL_TYPE_SESSION, SESSION_REQ_BEGIN)
    fun encodePitDumpRequest(): ByteArray = makeControlPacket(CONTROL_TYPE_PIT_FILE, PIT_REQ_DUMP)
    fun encodePitPartRequest(partIndex: Int): ByteArray {
        require(partIndex >= 0) { "Invalid PIT partIndex: $partIndex" }
        return makeControlPacket(CONTROL_TYPE_PIT_FILE, PIT_REQ_PART, partIndex)
    }
    fun encodePitEndTransfer(): ByteArray = makeControlPacket(CONTROL_TYPE_PIT_FILE, PIT_REQ_END_TRANSFER)
    fun encodeEndSession(rebootDevice: Boolean): ByteArray =
        makeControlPacket(CONTROL_TYPE_END_SESSION, if (rebootDevice) END_SESSION_REBOOT else END_SESSION_NO_REBOOT)

    fun decodeResponse(bytes: ByteArray, expectedType: Int): LokeResponse {
        if (bytes.size < RESPONSE_SIZE) {
            throw LokeProtocolException("SHORT_RESPONSE", "Expected 8-byte Loke response, got ${bytes.size}")
        }
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val type = bb.getInt(0)
        val value = bb.getInt(4).toLong() and 0xFFFFFFFFL
        if (type != expectedType) {
            throw LokeProtocolException(
                "UNEXPECTED_RESPONSE_TYPE",
                "Expected 0x${expectedType.toString(16)}, got 0x${type.toString(16)}",
            )
        }
        return LokeResponse(type, value)
    }
}

object PitCodec {
    const val PIT_MAGIC: Long = 0x12349876L
    const val HEADER_SIZE = 28
    const val ENTRY_SIZE = 132
    const val STRING_LEN = 32
    private const val MAX_ENTRIES = 1024

    private fun readCString(bytes: ByteArray, offset: Int, maxLen: Int): String {
        var end = offset
        val limit = min(bytes.size, offset + maxLen)
        while (end < limit && bytes[end].toInt() != 0) end++
        return String(bytes, offset, end - offset, Charsets.US_ASCII).trim()
    }

    private fun writeCString(target: ByteArray, offset: Int, maxLen: Int, value: String) {
        val enc = value.toByteArray(Charsets.US_ASCII)
        val len = min(enc.size, maxLen - 1)
        System.arraycopy(enc, 0, target, offset, len)
    }

    fun parsePit(bytes: ByteArray): PitData {
        if (bytes.size < HEADER_SIZE) {
            throw LokeProtocolException("TRUNCATED_PIT", "PIT blob too small (${bytes.size} bytes)")
        }
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = bb.getInt(0).toLong() and 0xFFFFFFFFL
        if (magic != PIT_MAGIC) {
            throw LokeProtocolException("INVALID_PIT_MAGIC", "Invalid PIT magic: 0x${magic.toString(16)}")
        }
        val count = bb.getInt(4)
        if (count < 0 || count > MAX_ENTRIES) {
            throw LokeProtocolException("INVALID_PIT_ENTRY_COUNT", "Invalid PIT entry count: $count")
        }
        val required = HEADER_SIZE + count * ENTRY_SIZE
        if (bytes.size < required) {
            throw LokeProtocolException("TRUNCATED_PIT", "Need $required bytes, got ${bytes.size}")
        }
        val u1 = bb.getInt(8).toLong() and 0xFFFFFFFFL
        val u2 = bb.getInt(12).toLong() and 0xFFFFFFFFL
        val entries = ArrayList<PitEntry>(count)
        for (i in 0 until count) {
            val base = HEADER_SIZE + i * ENTRY_SIZE
            entries.add(
                PitEntry(
                    binaryType = bb.getInt(base + 0),
                    deviceType = bb.getInt(base + 4),
                    identifier = bb.getInt(base + 8),
                    attributes = bb.getInt(base + 12),
                    updateAttributes = bb.getInt(base + 16),
                    blockSizeOrOffset = bb.getInt(base + 20).toLong() and 0xFFFFFFFFL,
                    blockCount = bb.getInt(base + 24).toLong() and 0xFFFFFFFFL,
                    fileOffset = bb.getInt(base + 28).toLong() and 0xFFFFFFFFL,
                    fileSize = bb.getInt(base + 32).toLong() and 0xFFFFFFFFL,
                    partitionName = readCString(bytes, base + 36, STRING_LEN),
                    flashFilename = readCString(bytes, base + 68, STRING_LEN),
                    fotaFilename = readCString(bytes, base + 100, STRING_LEN),
                ),
            )
        }
        return PitData(magic, count, u1, u2, entries)
    }

    fun buildSyntheticPit(entries: List<PitEntry>): ByteArray {
        val buf = ByteArray(HEADER_SIZE + entries.size * ENTRY_SIZE)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(0, PIT_MAGIC.toInt())
        bb.putInt(4, entries.size)
        entries.forEachIndexed { idx, e ->
            val base = HEADER_SIZE + idx * ENTRY_SIZE
            bb.putInt(base + 0, e.binaryType)
            bb.putInt(base + 4, e.deviceType)
            bb.putInt(base + 8, e.identifier)
            bb.putInt(base + 12, e.attributes)
            bb.putInt(base + 16, e.updateAttributes)
            bb.putInt(base + 20, e.blockSizeOrOffset.toInt())
            bb.putInt(base + 24, e.blockCount.toInt())
            bb.putInt(base + 28, e.fileOffset.toInt())
            bb.putInt(base + 32, e.fileSize.toInt())
            writeCString(buf, base + 36, STRING_LEN, e.partitionName)
            writeCString(buf, base + 68, STRING_LEN, e.flashFilename)
            writeCString(buf, base + 100, STRING_LEN, e.fotaFilename)
        }
        return buf
    }
}

object SamsungSafetyValidator {
    private val buildRegex = Regex("^([A-Z0-9]{4,7})(XX|OXM|UE|SQ|ZC|ZH|JP|KD|OV|WV|BR|UB)[A-Z]([0-9A-Z])([A-Z0-9]{4})$")

    fun parseSamsungBuild(buildString: String): SamsungBuildInfo {
        val cleaned = buildString.trim().uppercase()
        val m = buildRegex.matchEntire(cleaned)
        val modelPrefix: String
        val revChar: Char
        if (m != null) {
            modelPrefix = m.groupValues[1]
            revChar = m.groupValues[3][0]
        } else {
            if (cleaned.length < 10) {
                throw LokeProtocolException("INVALID_BUILD_STRING", "Unrecognized build string: $buildString")
            }
            revChar = cleaned[cleaned.length - 5]
            modelPrefix = cleaned.substring(0, cleaned.length - 8)
        }
        val revVal = revChar.toString().toIntOrNull(36)
            ?: throw LokeProtocolException("INVALID_BUILD_STRING", "Invalid binary revision char: $revChar")
        return SamsungBuildInfo(cleaned, modelPrefix, revChar, revVal)
    }

    fun validateAntiRollback(deviceBuild: String, firmwareBuild: String): AntiRollbackReport {
        val dev = parseSamsungBuild(deviceBuild)
        val fw = parseSamsungBuild(firmwareBuild)
        val reasons = mutableListOf<String>()
        if (dev.modelPrefix != fw.modelPrefix) {
            reasons.add("Model mismatch: device '${dev.modelPrefix}' vs firmware '${fw.modelPrefix}'")
        }
        if (fw.binaryRevision < dev.binaryRevision) {
            reasons.add(
                "Anti-rollback violation: firmware bit '${fw.binaryRevisionChar}' (${fw.binaryRevision}) < device '${dev.binaryRevisionChar}' (${dev.binaryRevision})",
            )
        }
        return AntiRollbackReport(reasons.isEmpty(), reasons, dev, fw)
    }
}

class LokeReadOnlyClient(
    private val transport: UsbBulkTransport,
    private val timeoutMs: Int = 5000,
) {
    suspend fun handshake() {
        transport.bulkOut(LokePackets.HANDSHAKE_REQUEST, timeoutMs)
        val reply = transport.bulkIn(LokePackets.HANDSHAKE_EXPECTED.size, timeoutMs)
        if (reply.size < 4 || !reply.copyOfRange(0, 4).contentEquals(LokePackets.HANDSHAKE_EXPECTED)) {
            throw LokeProtocolException("BAD_HANDSHAKE", "Expected 'LOKE', received '${String(reply, Charsets.US_ASCII)}'")
        }
    }

    suspend fun beginSession(): LokeSessionInfo {
        transport.bulkOut(LokePackets.encodeBeginSession(), timeoutMs)
        val reply = transport.bulkIn(LokePackets.RESPONSE_SIZE, timeoutMs)
        val decoded = LokePackets.decodeResponse(reply, LokePackets.CONTROL_TYPE_SESSION)
        return LokeSessionInfo(protocolVersion = (decoded.value ushr 16).toInt(), rawResult = decoded.value)
    }

    suspend fun dumpPit(onProgress: ((Int, Int) -> Unit)? = null): PitDumpResult {
        transport.bulkOut(LokePackets.encodePitDumpRequest(), timeoutMs)
        val sizeReply = transport.bulkIn(LokePackets.RESPONSE_SIZE, timeoutMs)
        val pitSize = LokePackets.decodeResponse(sizeReply, LokePackets.CONTROL_TYPE_PIT_FILE).value.toInt()
        if (pitSize <= 0 || pitSize > 1024 * 1024) {
            throw LokeProtocolException("TRUNCATED_PIT", "Invalid PIT size: $pitSize")
        }
        val parts = ceil(pitSize.toDouble() / LokePackets.PIT_CHUNK_SIZE).toInt()
        val full = ByteArray(pitSize)
        var offset = 0
        for (part in 0 until parts) {
            transport.bulkOut(LokePackets.encodePitPartRequest(part), timeoutMs)
            val expected = min(LokePackets.PIT_CHUNK_SIZE, pitSize - offset)
            val chunk = transport.bulkIn(expected, timeoutMs)
            val copyLen = min(chunk.size, pitSize - offset)
            System.arraycopy(chunk, 0, full, offset, copyLen)
            offset += copyLen
            onProgress?.invoke(offset, pitSize)
        }
        transport.bulkOut(LokePackets.encodePitEndTransfer(), timeoutMs)
        val endReply = transport.bulkIn(LokePackets.RESPONSE_SIZE, timeoutMs)
        LokePackets.decodeResponse(endReply, LokePackets.CONTROL_TYPE_PIT_FILE)
        return PitDumpResult(full, PitCodec.parsePit(full))
    }

    suspend fun endSession(rebootDevice: Boolean = false) {
        transport.bulkOut(LokePackets.encodeEndSession(rebootDevice), timeoutMs)
        val reply = transport.bulkIn(LokePackets.RESPONSE_SIZE, timeoutMs)
        LokePackets.decodeResponse(reply, LokePackets.CONTROL_TYPE_END_SESSION)
    }
}
