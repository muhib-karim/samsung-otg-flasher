package dev.muhibkarim.samsungotg.loke

import kotlinx.coroutines.delay
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.ceil
import kotlin.math.min

interface UsbBulkTransport {
    suspend fun bulkOut(data: ByteArray, timeoutMs: Int = 5000): Int
    suspend fun bulkOut(data: ByteArray, offset: Int, length: Int, timeoutMs: Int = 5000): Int =
        bulkOut(if (offset == 0 && length == data.size) data else data.copyOfRange(offset, offset + length), timeoutMs)
    suspend fun bulkIn(length: Int, timeoutMs: Int = 5000): ByteArray
    val requiresControlZlp: Boolean get() = false
    suspend fun sendZlp(timeoutMs: Int = 5000) {}
    suspend fun drainInput(timeoutMs: Int = 80) {}
}

class LokeProtocolException(val code: String, message: String) : Exception(message)

data class LokeResponse(val responseType: Int, val value: Long)
data class LokeSessionInfo(val protocolVersion: Int, val rawResult: Long, val lz4Supported: Boolean = (rawResult and 0x8000L) != 0L)
data class DeviceInfo(
    val model: String? = null, val serialNumber: String? = null, val storageCapacityGb: Int? = null,
    val salesCode: String? = null, val bootloaderVersion: String? = null, val temperatureC: Int? = null,
    val rawProperties: Map<String, String> = emptyMap(),
)
data class PitEntry(
    val binaryType: Int, val deviceType: Int, val identifier: Int, val attributes: Int, val updateAttributes: Int,
    val blockSizeOrOffset: Long, val blockCount: Long, val fileOffset: Long = 0L, val fileSize: Long = 0L,
    val partitionName: String, val flashFilename: String, val fotaFilename: String = "",
) {
    val sectorSizeBytes: Long get() = when (deviceType) { 8 -> 4096L; 2 -> 512L; else -> 0L }
    val partitionSizeBytes: Long get() = blockCount * sectorSizeBytes
}
data class PitData(val magic: Long, val entryCount: Int, val unknown1: Long, val unknown2: Long, val entries: List<PitEntry>)
data class PitDumpResult(val raw: ByteArray, val parsed: PitData)
data class SamsungBuildInfo(val raw: String, val modelPrefix: String, val binaryRevisionChar: Char, val binaryRevision: Int)
data class AntiRollbackReport(val safe: Boolean, val reasons: List<String>, val device: SamsungBuildInfo, val firmware: SamsungBuildInfo)
data class FirmwareBaselineReport(val meetsBaseline: Boolean, val reasons: List<String>)
data class StockPackageSafetyReport(val safe: Boolean, val reasons: List<String>)
data class FlashProgress(val partitionName: String, val bytesSent: Long, val totalBytes: Long, val sliceIndex: Int, val totalSlices: Int, val dryRun: Boolean)
data class FlashPartitionReport(val partitionName: String, val partitionId: Int, val bytesWritten: Long, val slicesCommitted: Int, val sha256Hex: String, val dryRun: Boolean)

object LokePackets {
    val HANDSHAKE_REQUEST = "ODIN".toByteArray(Charsets.US_ASCII)
    val HANDSHAKE_EXPECTED = "LOKE".toByteArray(Charsets.US_ASCII)
    val DVIF_REQUEST = "DVIF".toByteArray(Charsets.US_ASCII)

    const val CONTROL_PACKET_SIZE = 1024
    const val RESPONSE_SIZE = 8
    const val PIT_CHUNK_SIZE = 500
    const val SLICE_ALIGNMENT = 0x20000
    const val MAX_SLICE_SIZE = 30 * 1024 * 1024
    const val PACKET_SIZE_V2 = 0x100000
    const val PACKET_SIZE_LEGACY = 0x20000
    const val DEFAULT_PROTOCOL_VERSION = 0x05
    const val STATUS_FAIL = -1
    const val STREAMING_CHUNK_ACK = 0x00

    const val CONTROL_TYPE_SESSION = 0x64
    const val CONTROL_TYPE_PIT_FILE = 0x65
    const val CONTROL_TYPE_FILE_TRANSFER = 0x66
    const val CONTROL_TYPE_END_SESSION = 0x67

    const val SESSION_REQ_BEGIN = 0x00
    const val SESSION_REQ_TOTAL_BYTES = 0x02
    const val SESSION_REQ_PACKET_SIZE = 0x05
    const val PIT_REQ_DUMP = 0x01
    const val PIT_REQ_PART = 0x02
    const val PIT_REQ_END_TRANSFER = 0x03
    const val XFER_REQ_FLASH = 0x00
    const val XFER_REQ_SLICE = 0x02
    const val XFER_REQ_END = 0x03
    const val END_SESSION_NO_REBOOT = 0x00
    const val END_SESSION_REBOOT = 0x01
    const val END_SESSION_REBOOT_DOWNLOAD = 0x02

    val CUSTOM_OS_ALLOWED_PARTITIONS = setOf("RECOVERY", "VBMETA")
    val CRITICAL_DENYLIST_PARTITIONS = setOf(
        "SBOOT", "BOOTLOADER", "BL", "CM", "PARAM", "UP_PARAM", "EFS", "CPEFS",
        "SEC_EFS", "NVDATA", "NV_DATA", "PIT", "BOTA0", "BOTA1", "BOTA2", "KEYSTORAGE", "UH", "STEADY",
    )

    private fun pkt(vararg ints: Int): ByteArray = ByteBuffer.allocate(CONTROL_PACKET_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
        ints.forEachIndexed { idx, v -> putInt(idx * 4, v) }
    }.array()

    fun encodeBeginSession(protocolVersion: Int = 0): ByteArray =
        if (protocolVersion == 0) pkt(CONTROL_TYPE_SESSION, SESSION_REQ_BEGIN) else pkt(CONTROL_TYPE_SESSION, SESSION_REQ_BEGIN, protocolVersion)

    fun encodeTotalBytes(totalBytes: Long): ByteArray {
        require(totalBytes >= 0L) { "Negative totalBytes: $totalBytes" }
        return ByteBuffer.allocate(CONTROL_PACKET_SIZE).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0, CONTROL_TYPE_SESSION).putInt(4, SESSION_REQ_TOTAL_BYTES).putLong(8, totalBytes).array()
    }

    fun encodePacketSize(size: Int) = pkt(CONTROL_TYPE_SESSION, SESSION_REQ_PACKET_SIZE, size)
    fun encodePitDumpRequest() = pkt(CONTROL_TYPE_PIT_FILE, PIT_REQ_DUMP)
    fun encodePitPartRequest(partIndex: Int): ByteArray {
        require(partIndex >= 0) { "Invalid PIT partIndex: $partIndex" }
        return pkt(CONTROL_TYPE_PIT_FILE, PIT_REQ_PART, partIndex)
    }
    fun encodePitEndTransfer() = pkt(CONTROL_TYPE_PIT_FILE, PIT_REQ_END_TRANSFER)
    fun encodeFileTransferStart() = pkt(CONTROL_TYPE_FILE_TRANSFER, XFER_REQ_FLASH)

    fun alignSliceSize(unalignedSize: Int): Int {
        require(unalignedSize > 0) { "Slice size must be positive: $unalignedSize" }
        val rem = unalignedSize % SLICE_ALIGNMENT
        return if (rem == 0) unalignedSize else unalignedSize + (SLICE_ALIGNMENT - rem)
    }

    fun encodeFileTransferSlice(unalignedSliceSize: Int) = pkt(CONTROL_TYPE_FILE_TRANSFER, XFER_REQ_SLICE, alignSliceSize(unalignedSliceSize))

    fun encodeFileTransferEnd(unalignedSliceSize: Int, pitEntry: PitEntry, isEndOfFile: Boolean, protocolVersion: Int): ByteArray {
        val eof = if (isEndOfFile) 1 else 0
        return if (protocolVersion >= 3 || pitEntry.binaryType == 0) {
            pkt(CONTROL_TYPE_FILE_TRANSFER, XFER_REQ_END, 0, unalignedSliceSize, pitEntry.binaryType, pitEntry.deviceType, pitEntry.identifier, eof)
        } else {
            pkt(CONTROL_TYPE_FILE_TRANSFER, XFER_REQ_END, 1, unalignedSliceSize, pitEntry.binaryType, pitEntry.deviceType, eof, 0, pitEntry.identifier)
        }
    }

    fun encodeEndSession(rebootDevice: Boolean) = pkt(CONTROL_TYPE_END_SESSION, if (rebootDevice) END_SESSION_REBOOT else END_SESSION_NO_REBOOT)
    fun encodeEndSessionRebootDownload() = pkt(CONTROL_TYPE_END_SESSION, END_SESSION_REBOOT_DOWNLOAD)

    fun decodeResponse(bytes: ByteArray, expectedType: Int): LokeResponse {
        if (bytes.size < RESPONSE_SIZE) throw LokeProtocolException("SHORT_RESPONSE", "Expected 8-byte Loke response, got ${bytes.size}")
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val type = bb.getInt(0)
        val rawSigned = bb.getInt(4)
        if (type == STATUS_FAIL) throw LokeProtocolException("DEVICE_FAIL", "Device reported STATUS_FAIL (error code=$rawSigned)")
        if (type != expectedType) throw LokeProtocolException("UNEXPECTED_RESPONSE_TYPE", "Expected 0x${expectedType.toString(16)}, got 0x${type.toString(16)} (val=$rawSigned)")
        return LokeResponse(type, rawSigned.toLong() and 0xFFFFFFFFL)
    }

    fun parseDvifResponse(raw: String): DeviceInfo? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("FAIL", ignoreCase = true)) return null
        val payload = trimmed.substringAfter("@#", trimmed)
        val props = linkedMapOf<String, String>()
        for (part in payload.split(';')) {
            val eq = part.indexOf('=')
            if (eq > 0) {
                val k = part.substring(0, eq).trim().uppercase()
                if (k.isNotEmpty()) props[k] = part.substring(eq + 1).trim()
            }
        }
        if (props.isEmpty()) return null
        return DeviceInfo(
            model = props["MODEL"] ?: props["MN"], serialNumber = props["SN"] ?: props["UN"],
            storageCapacityGb = props["CAPA"]?.toIntOrNull(), salesCode = props["SALES"] ?: props["CSC"],
            bootloaderVersion = props["VER"] ?: props["BL"], temperatureC = props["TEMP"]?.toIntOrNull(),
            rawProperties = props,
        )
    }
}

object PitCodec {
    const val PIT_MAGIC = 0x12349876L
    const val HEADER_SIZE = 28
    const val ENTRY_SIZE = 132
    const val STRING_LEN = 32
    private const val MAX_ENTRIES = 1024

    private fun readCString(b: ByteArray, off: Int, maxLen: Int): String {
        var end = off
        val lim = min(b.size, off + maxLen)
        while (end < lim && b[end].toInt() != 0) end++
        return String(b, off, end - off, Charsets.US_ASCII).trim()
    }

    private fun writeCString(dst: ByteArray, off: Int, maxLen: Int, v: String) {
        val enc = v.toByteArray(Charsets.US_ASCII)
        System.arraycopy(enc, 0, dst, off, min(enc.size, maxLen - 1))
    }

    fun parsePit(bytes: ByteArray): PitData {
        if (bytes.size < HEADER_SIZE) throw LokeProtocolException("TRUNCATED_PIT", "PIT blob too small (${bytes.size} bytes)")
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = bb.getInt(0).toLong() and 0xFFFFFFFFL
        if (magic != PIT_MAGIC) throw LokeProtocolException("INVALID_PIT_MAGIC", "Invalid PIT magic: 0x${magic.toString(16)}")
        val count = bb.getInt(4)
        if (count !in 0..MAX_ENTRIES) throw LokeProtocolException("INVALID_PIT_ENTRY_COUNT", "Invalid PIT entry count: $count")
        val required = HEADER_SIZE + count * ENTRY_SIZE
        if (bytes.size < required) throw LokeProtocolException("TRUNCATED_PIT", "Need $required bytes, got ${bytes.size}")
        val entries = List(count) { i ->
            val p = HEADER_SIZE + i * ENTRY_SIZE
            PitEntry(
                bb.getInt(p), bb.getInt(p + 4), bb.getInt(p + 8), bb.getInt(p + 12), bb.getInt(p + 16),
                bb.getInt(p + 20).toLong() and 0xFFFFFFFFL, bb.getInt(p + 24).toLong() and 0xFFFFFFFFL,
                bb.getInt(p + 28).toLong() and 0xFFFFFFFFL, bb.getInt(p + 32).toLong() and 0xFFFFFFFFL,
                readCString(bytes, p + 36, STRING_LEN), readCString(bytes, p + 68, STRING_LEN), readCString(bytes, p + 100, STRING_LEN),
            )
        }
        return PitData(magic, count, bb.getInt(8).toLong() and 0xFFFFFFFFL, bb.getInt(12).toLong() and 0xFFFFFFFFL, entries)
    }

    fun buildSyntheticPit(entries: List<PitEntry>): ByteArray {
        val buf = ByteArray(HEADER_SIZE + entries.size * ENTRY_SIZE)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN).putInt(0, PIT_MAGIC.toInt()).putInt(4, entries.size)
        entries.forEachIndexed { idx, e ->
            val p = HEADER_SIZE + idx * ENTRY_SIZE
            intArrayOf(
                e.binaryType, e.deviceType, e.identifier, e.attributes, e.updateAttributes,
                e.blockSizeOrOffset.toInt(), e.blockCount.toInt(), e.fileOffset.toInt(), e.fileSize.toInt(),
            ).forEachIndexed { j, v -> bb.putInt(p + j * 4, v) }
            writeCString(buf, p + 36, STRING_LEN, e.partitionName)
            writeCString(buf, p + 68, STRING_LEN, e.flashFilename)
            writeCString(buf, p + 100, STRING_LEN, e.fotaFilename)
        }
        return buf
    }
}

object SamsungSafetyValidator {
    private val buildRegex = Regex("^([A-Z0-9]{4,7})(XX|OXM|UE|SQ|ZC|ZH|JP|KD|OV|WV|BR|UB)[A-Z]([0-9A-Z])([A-Z0-9]{4})$")

    fun normalizeModelCode(model: String): String = model.trim().uppercase().removePrefix("SM-").substringBefore("/")

    fun parseSamsungBuild(buildString: String): SamsungBuildInfo {
        val cleaned = buildString.trim().uppercase().removePrefix("SM-")
        val m = buildRegex.matchEntire(cleaned)
        val (prefix, revChar) = if (m != null) {
            m.groupValues[1] to m.groupValues[3][0]
        } else {
            if (cleaned.length < 10) throw LokeProtocolException("INVALID_BUILD_STRING", "Unrecognized build string: $buildString")
            cleaned.substring(0, cleaned.length - 8) to cleaned[cleaned.length - 5]
        }
        val revVal = revChar.toString().toIntOrNull(36)
            ?: throw LokeProtocolException("INVALID_BUILD_STRING", "Invalid binary revision char: $revChar")
        return SamsungBuildInfo(cleaned, prefix, revChar, revVal)
    }

    fun validateAntiRollback(deviceBuild: String, firmwareBuild: String): AntiRollbackReport {
        val dev = parseSamsungBuild(deviceBuild)
        val fw = parseSamsungBuild(firmwareBuild)
        val reasons = buildList {
            if (dev.modelPrefix != fw.modelPrefix) add("Model mismatch: device '${dev.modelPrefix}' vs firmware '${fw.modelPrefix}'")
            if (fw.binaryRevision < dev.binaryRevision) add("Anti-rollback violation: firmware bit '${fw.binaryRevisionChar}' (${fw.binaryRevision}) < device '${dev.binaryRevisionChar}' (${dev.binaryRevision})")
        }
        return AntiRollbackReport(reasons.isEmpty(), reasons, dev, fw)
    }

    fun validateAndroid12FirmwareBaseline(androidRelease: String, bootloaderVersion: String, deviceCodename: String): FirmwareBaselineReport {
        val major = androidRelease.trim().substringBefore('.').toIntOrNull()
        val bl = runCatching { parseSamsungBuild(bootloaderVersion) }.getOrNull()
        val reasons = buildList {
            if (major != null && major < 12) add("Device is on Android $major — Exynos 9820 custom ROMs strictly require Stock Android 12 firmware first.")
            if (deviceCodename.equals("beyond2lte", ignoreCase = true) && bl != null && bl.binaryRevision < 14) {
                add("Bootloader '$bootloaderVersion' (bit ${bl.binaryRevisionChar}) appears older than Stock Android 12 baseline.")
            }
            if (major == null && bl == null) add("Unable to verify Android 12 firmware baseline (release='$androidRelease', bl='$bootloaderVersion').")
        }
        return FirmwareBaselineReport(reasons.isEmpty(), reasons)
    }

    fun validateStockRestorePackage(filenames: List<String>, revertingFromCustomOs: Boolean): StockPackageSafetyReport {
        val upper = filenames.map { it.uppercase() }
        val blocked = revertingFromCustomOs && upper.any { it.contains("HOME_CSC") } && upper.none { it.startsWith("CSC_") || (it.contains("CSC_") && !it.contains("HOME_CSC")) }
        val reasons = if (blocked) listOf("HOME_CSC is blocked when reverting from Custom OS (causes omr/metadata bootloop). Select full CSC_* instead.") else emptyList()
        return StockPackageSafetyReport(reasons.isEmpty(), reasons)
    }

    private val HEX_CHARS = "0123456789abcdef".toCharArray()

    fun toHexLower(digest: ByteArray): String {
        val out = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            out[i * 2] = HEX_CHARS[v ushr 4]
            out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(out)
    }

    fun sha256Hex(bytes: ByteArray): String = toHexLower(MessageDigest.getInstance("SHA-256").digest(bytes))
}

open class LokeReadOnlyClient(
    protected val transport: UsbBulkTransport,
    protected val timeoutMs: Int = 5000,
    protected val sessionSetupDelayMs: Long = 0L,
) {
    protected suspend fun sendControl(packet: ByteArray, opTimeoutMs: Int = timeoutMs) {
        transport.bulkOut(packet, opTimeoutMs)
        if (transport.requiresControlZlp) transport.sendZlp(opTimeoutMs)
    }

    protected suspend fun readNonEmpty(length: Int = 1024, opTimeoutMs: Int = timeoutMs): ByteArray {
        repeat(3) {
            val reply = transport.bulkIn(length, opTimeoutMs)
            if (reply.isNotEmpty()) return reply
        }
        throw LokeProtocolException("SHORT_RESPONSE", "Received only 0-byte ZLP packets from Download Mode")
    }

    protected suspend fun exchangeControl(packet: ByteArray, expectedType: Int, opTimeoutMs: Int = timeoutMs): LokeResponse {
        sendControl(packet, opTimeoutMs)
        return LokePackets.decodeResponse(readNonEmpty(512, opTimeoutMs), expectedType)
    }

    suspend fun queryDeviceInfoOptional(): DeviceInfo? = runCatching {
        transport.bulkOut(LokePackets.DVIF_REQUEST, 1500)
        val reply = transport.bulkIn(1024, 1500)
        if (reply.isEmpty()) null else LokePackets.parseDvifResponse(String(reply, Charsets.US_ASCII))
    }.getOrNull()

    suspend fun handshake() {
        transport.bulkOut(LokePackets.HANDSHAKE_REQUEST, timeoutMs)
        var lastAscii = ""
        repeat(4) {
            val reply = readNonEmpty(1024, timeoutMs)
            lastAscii = String(reply, Charsets.US_ASCII)
            val matchesLoke = reply.size >= 4 &&
                reply[0] == LokePackets.HANDSHAKE_EXPECTED[0] &&
                reply[1] == LokePackets.HANDSHAKE_EXPECTED[1] &&
                reply[2] == LokePackets.HANDSHAKE_EXPECTED[2] &&
                reply[3] == LokePackets.HANDSHAKE_EXPECTED[3]
            if (matchesLoke ||
                (lastAscii.startsWith("FAIL", ignoreCase = true) && lastAscii.endsWith("LOKE"))
            ) return
            if (!lastAscii.startsWith("FAIL", ignoreCase = true)) {
                throw LokeProtocolException("BAD_HANDSHAKE", "Expected 'LOKE', received '$lastAscii'")
            }
        }
        throw LokeProtocolException("BAD_HANDSHAKE", "Expected 'LOKE' after draining stale FIFO, got '$lastAscii'")
    }

    suspend fun beginSession(requestedProtocolVersion: Int = LokePackets.DEFAULT_PROTOCOL_VERSION): LokeSessionInfo {
        val decoded = exchangeControl(LokePackets.encodeBeginSession(requestedProtocolVersion), LokePackets.CONTROL_TYPE_SESSION)
        if (sessionSetupDelayMs > 0L) delay(sessionSetupDelayMs)
        return LokeSessionInfo((decoded.value ushr 16).toInt(), decoded.value)
    }

    suspend fun dumpPit(onProgress: ((Int, Int) -> Unit)? = null): PitDumpResult {
        val pitSize = exchangeControl(LokePackets.encodePitDumpRequest(), LokePackets.CONTROL_TYPE_PIT_FILE).value.toInt()
        if (pitSize !in 1..(1024 * 1024)) throw LokeProtocolException("TRUNCATED_PIT", "Invalid PIT size: $pitSize")
        val parts = ceil(pitSize.toDouble() / LokePackets.PIT_CHUNK_SIZE).toInt()
        val full = ByteArray(pitSize)
        var offset = 0
        for (part in 0 until parts) {
            sendControl(LokePackets.encodePitPartRequest(part))
            val chunk = readNonEmpty(512, timeoutMs)
            val copyLen = min(chunk.size, pitSize - offset)
            System.arraycopy(chunk, 0, full, offset, copyLen)
            offset += copyLen
            onProgress?.invoke(offset, pitSize)
        }
        exchangeControl(LokePackets.encodePitEndTransfer(), LokePackets.CONTROL_TYPE_PIT_FILE)
        return PitDumpResult(full, PitCodec.parsePit(full))
    }

    suspend fun endSession(rebootDevice: Boolean = false) {
        // Always send (0x67, 0x00) CloseConnection first to clear dirty-flash state before optional (0x67, 0x01) reboot.
        exchangeControl(LokePackets.encodeEndSession(false), LokePackets.CONTROL_TYPE_END_SESSION)
        if (rebootDevice) {
            runCatching { sendControl(LokePackets.encodeEndSession(true), opTimeoutMs = 1000) }
            runCatching { transport.bulkIn(512, 200) }
        }
    }
}

class LokeControlledWriter(
    transport: UsbBulkTransport,
    timeoutMs: Int = 5000,
    private val sliceCommitTimeoutMs: Int = 120_000,
    sessionSetupDelayMs: Long = 3000L,
) : LokeReadOnlyClient(transport, timeoutMs, sessionSetupDelayMs) {

    suspend fun flashAllowedPartition(
        session: LokeSessionInfo,
        pit: PitData,
        partitionName: String,
        imageBytes: ByteArray,
        expectedSha256Hex: String,
        allowVbmeta: Boolean = false,
        dryRun: Boolean = false,
        onProgress: ((FlashProgress) -> Unit)? = null,
    ): FlashPartitionReport {
        val target = partitionName.trim().uppercase()
        if (target in LokePackets.CRITICAL_DENYLIST_PARTITIONS) throw LokeProtocolException("PARTITION_DENYLISTED", "Refusing to write critical partition '$target' (hard-brick protection).")
        val allowed = if (allowVbmeta) LokePackets.CUSTOM_OS_ALLOWED_PARTITIONS else setOf("RECOVERY")
        if (target !in allowed) throw LokeProtocolException("PARTITION_NOT_ALLOWLISTED", "Controlled writer only permits $allowed; requested '$target'.")
        if (imageBytes.isEmpty()) throw LokeProtocolException("EMPTY_IMAGE", "Refusing to flash empty image to '$target'.")

        val actualSha = SamsungSafetyValidator.sha256Hex(imageBytes)
        if (!actualSha.equals(expectedSha256Hex.trim(), ignoreCase = true)) {
            throw LokeProtocolException("SHA256_MISMATCH", "Image SHA-256 mismatch for '$target': expected $expectedSha256Hex, got $actualSha")
        }
        val entry = pit.entries.firstOrNull { it.partitionName.equals(target, ignoreCase = true) }
            ?: throw LokeProtocolException("PARTITION_NOT_IN_PIT", "Partition '$target' not found in live device PIT.")
        val capacity = entry.partitionSizeBytes
        if (capacity <= 0L) throw LokeProtocolException("UNKNOWN_STORAGE_GEOMETRY", "Cannot compute capacity for '$target' (deviceType=${entry.deviceType}, blockCount=${entry.blockCount}).")
        if (imageBytes.size.toLong() > capacity) throw LokeProtocolException("PARTITION_OVERFLOW", "Image (${imageBytes.size} B) exceeds PIT capacity for '$target' ($capacity B).")

        val packetSize = if (session.protocolVersion >= 2) LokePackets.PACKET_SIZE_V2 else LokePackets.PACKET_SIZE_LEGACY
        val totalSlices = ceil(imageBytes.size.toDouble() / LokePackets.MAX_SLICE_SIZE).toInt()
        if (!dryRun) {
            if (session.protocolVersion >= 2) exchangeControl(LokePackets.encodePacketSize(packetSize), LokePackets.CONTROL_TYPE_SESSION)
            exchangeControl(LokePackets.encodeTotalBytes(imageBytes.size.toLong()), LokePackets.CONTROL_TYPE_SESSION)
        }

        var offset = 0
        val chunkBuf = ByteArray(packetSize)
        for (sliceIdx in 0 until totalSlices) {
            val unalignedLen = min(LokePackets.MAX_SLICE_SIZE, imageBytes.size - offset)
            val alignedLen = LokePackets.alignSliceSize(unalignedLen)
            val isLastSlice = (offset + unalignedLen) >= imageBytes.size
            if (!dryRun) {
                exchangeControl(LokePackets.encodeFileTransferStart(), LokePackets.CONTROL_TYPE_FILE_TRANSFER)
                exchangeControl(LokePackets.encodeFileTransferSlice(unalignedLen), LokePackets.CONTROL_TYPE_FILE_TRANSFER)
                var sliceSent = 0
                var chunkIdx = 0
                while (sliceSent < alignedLen) {
                    val toCopy = min(packetSize, (unalignedLen - sliceSent).coerceAtLeast(0))
                    if (toCopy > 0) System.arraycopy(imageBytes, offset + sliceSent, chunkBuf, 0, toCopy)
                    if (toCopy < packetSize) chunkBuf.fill(0, toCopy, packetSize)
                    transport.bulkOut(chunkBuf, sliceCommitTimeoutMs)
                    val ack = LokePackets.decodeResponse(readNonEmpty(512, sliceCommitTimeoutMs), LokePackets.STREAMING_CHUNK_ACK)
                    if (ack.value.toInt() != chunkIdx) throw LokeProtocolException("CHUNK_ACK_MISMATCH", "Expected chunk ACK #$chunkIdx, device acknowledged #${ack.value}")
                    sliceSent += packetSize
                    chunkIdx++
                    onProgress?.invoke(FlashProgress(entry.partitionName, min(imageBytes.size.toLong(), (offset + sliceSent).toLong()), imageBytes.size.toLong(), sliceIdx + 1, totalSlices, false))
                }
                exchangeControl(LokePackets.encodeFileTransferEnd(unalignedLen, entry, isLastSlice, session.protocolVersion), LokePackets.CONTROL_TYPE_FILE_TRANSFER, sliceCommitTimeoutMs)
            } else {
                onProgress?.invoke(FlashProgress(entry.partitionName, (offset + unalignedLen).toLong(), imageBytes.size.toLong(), sliceIdx + 1, totalSlices, true))
            }
            offset += unalignedLen
        }
        return FlashPartitionReport(entry.partitionName, entry.identifier, imageBytes.size.toLong(), totalSlices, actualSha, dryRun)
    }
}
