package dev.muhibkarim.samsungotg.loke

import kotlinx.coroutines.delay
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.ceil
import kotlin.math.min

interface UsbBulkTransport {
    suspend fun bulkOut(data: ByteArray, timeoutMs: Int = 5000): Int
    suspend fun bulkIn(length: Int, timeoutMs: Int = 5000): ByteArray
    /**
     * Exynos S10 ("Gadget Serial") Download Mode requires a trailing 0-byte ZLP
     * after every 1024-byte control packet, and MUST NOT send a ZLP after data chunks.
     */
    val requiresControlZlp: Boolean get() = false
    suspend fun sendZlp(timeoutMs: Int = 5000) {}
    /** Best-effort drain of stale bytes left in USB IN FIFO from a prior aborted session. */
    suspend fun drainInput(timeoutMs: Int = 80) {}
}

class LokeProtocolException(val code: String, message: String) : Exception(message)

data class LokeResponse(val responseType: Int, val value: Long)
data class LokeSessionInfo(
    val protocolVersion: Int,
    val rawResult: Long,
    val lz4Supported: Boolean = (rawResult and 0x8000L) != 0L,
)

data class DeviceInfo(
    val model: String? = null,
    val serialNumber: String? = null,
    val storageCapacityGb: Int? = null,
    val salesCode: String? = null,
    val bootloaderVersion: String? = null,
    val temperatureC: Int? = null,
    val rawProperties: Map<String, String> = emptyMap(),
)

data class PitEntry(
    val binaryType: Int,
    val deviceType: Int,
    val identifier: Int,
    val attributes: Int,
    val updateAttributes: Int,
    /** On UFS/MMC Samsung PITs, offset +20 is LBA start_block (NOT block size!). */
    val blockSizeOrOffset: Long,
    val blockCount: Long,
    val fileOffset: Long = 0L,
    val fileSize: Long = 0L,
    val partitionName: String,
    val flashFilename: String,
    val fotaFilename: String = "",
) {
    /** True storage sector size in bytes: UFS (8) = 4096 B, MMC (2) = 512 B. */
    val sectorSizeBytes: Long
        get() = when (deviceType) {
            8 -> 4096L // DeviceType::UFS
            2 -> 512L  // DeviceType::MMC
            else -> 0L
        }

    /** True physical partition capacity in bytes (`blockCount * sectorSizeBytes`). */
    val partitionSizeBytes: Long
        get() = blockCount * sectorSizeBytes
}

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

data class FirmwareBaselineReport(
    val meetsBaseline: Boolean,
    val reasons: List<String>,
)

data class StockPackageSafetyReport(
    val safe: Boolean,
    val reasons: List<String>,
)

data class FlashProgress(
    val partitionName: String,
    val bytesSent: Long,
    val totalBytes: Long,
    val sliceIndex: Int,
    val totalSlices: Int,
    val dryRun: Boolean,
)

data class FlashPartitionReport(
    val partitionName: String,
    val partitionId: Int,
    val bytesWritten: Long,
    val slicesCommitted: Int,
    val sha256Hex: String,
    val dryRun: Boolean,
)

object LokePackets {
    val HANDSHAKE_REQUEST: ByteArray = byteArrayOf(0x4F, 0x44, 0x49, 0x4E) // "ODIN"
    val HANDSHAKE_EXPECTED: ByteArray = byteArrayOf(0x4C, 0x4F, 0x4B, 0x45) // "LOKE"
    val DVIF_REQUEST: ByteArray = byteArrayOf(0x44, 0x56, 0x49, 0x46) // "DVIF"

    const val CONTROL_PACKET_SIZE = 1024
    const val RESPONSE_SIZE = 8
    const val PIT_CHUNK_SIZE = 500
    const val SLICE_ALIGNMENT = 0x20000 // 128 KiB
    const val MAX_SLICE_SIZE = 30 * 1024 * 1024 // 30 MiB (0x1E00000, per odin4/samloader-rs)
    const val PACKET_SIZE_V2 = 0x100000 // 1 MiB
    const val PACKET_SIZE_LEGACY = 0x20000 // 128 KiB
    const val DEFAULT_PROTOCOL_VERSION = 0x05

    const val STATUS_FAIL = -1 // 0xFFFFFFFF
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

    /** Partitions explicitly allowed for Controlled Custom-OS flashing (Zero-Bootloader-Touch). */
    val CUSTOM_OS_ALLOWED_PARTITIONS: Set<String> = setOf("RECOVERY", "VBMETA")

    /** Hard-blocked critical bootloader/identity partitions that can cause permanent hard-bricks. */
    val CRITICAL_DENYLIST_PARTITIONS: Set<String> = setOf(
        "SBOOT", "BOOTLOADER", "BL", "CM", "PARAM", "UP_PARAM",
        "EFS", "CPEFS", "SEC_EFS", "NVDATA", "NV_DATA", "PIT",
        "BOTA0", "BOTA1", "BOTA2", "KEYSTORAGE", "UH", "STEADY",
    )

    private fun makeControlPacket(controlType: Int, arg1: Int, arg2: Int? = null): ByteArray {
        val buf = ByteBuffer.allocate(CONTROL_PACKET_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0, controlType)
        buf.putInt(4, arg1)
        if (arg2 != null) buf.putInt(8, arg2)
        return buf.array()
    }

    fun encodeBeginSession(protocolVersion: Int = 0): ByteArray =
        makeControlPacket(CONTROL_TYPE_SESSION, SESSION_REQ_BEGIN, if (protocolVersion == 0) null else protocolVersion)

    fun encodeTotalBytes(totalBytes: Long): ByteArray {
        require(totalBytes >= 0L) { "Negative totalBytes: $totalBytes" }
        val buf = ByteBuffer.allocate(CONTROL_PACKET_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0, CONTROL_TYPE_SESSION)
        buf.putInt(4, SESSION_REQ_TOTAL_BYTES)
        buf.putLong(8, totalBytes) // u64 little-endian — supports >4 GiB AP images
        return buf.array()
    }

    fun encodePacketSize(size: Int): ByteArray =
        makeControlPacket(CONTROL_TYPE_SESSION, SESSION_REQ_PACKET_SIZE, size)

    fun encodePitDumpRequest(): ByteArray = makeControlPacket(CONTROL_TYPE_PIT_FILE, PIT_REQ_DUMP)

    fun encodePitPartRequest(partIndex: Int): ByteArray {
        require(partIndex >= 0) { "Invalid PIT partIndex: $partIndex" }
        return makeControlPacket(CONTROL_TYPE_PIT_FILE, PIT_REQ_PART, partIndex)
    }

    fun encodePitEndTransfer(): ByteArray = makeControlPacket(CONTROL_TYPE_PIT_FILE, PIT_REQ_END_TRANSFER)

    fun encodeFileTransferStart(): ByteArray = makeControlPacket(CONTROL_TYPE_FILE_TRANSFER, XFER_REQ_FLASH)

    /** Rounds slice size UP to 128 KiB (0x20000) boundary per odin4 / samloader-rs spec. */
    fun alignSliceSize(unalignedSize: Int): Int {
        require(unalignedSize > 0) { "Slice size must be positive: $unalignedSize" }
        val rem = unalignedSize % SLICE_ALIGNMENT
        return if (rem == 0) unalignedSize else unalignedSize + (SLICE_ALIGNMENT - rem)
    }

    fun encodeFileTransferSlice(unalignedSliceSize: Int): ByteArray =
        makeControlPacket(CONTROL_TYPE_FILE_TRANSFER, XFER_REQ_SLICE, alignSliceSize(unalignedSliceSize))

    /**
     * Encodes 0x66/0x03 SliceCommit (Unified for protocol >= 3 or AP binaries; LegacyModem for CP on protocol < 3).
     * Carries the UNALIGNED slice byte count per samloader-rs / odin4 specification.
     */
    fun encodeFileTransferEnd(
        unalignedSliceSize: Int,
        pitEntry: PitEntry,
        isEndOfFile: Boolean,
        protocolVersion: Int,
    ): ByteArray {
        val buf = ByteBuffer.allocate(CONTROL_PACKET_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0, CONTROL_TYPE_FILE_TRANSFER)
        buf.putInt(4, XFER_REQ_END)
        val eof = if (isEndOfFile) 1 else 0
        if (protocolVersion >= 3 || pitEntry.binaryType == 0) {
            // SliceCommit::Unified (magic = 0)
            buf.putInt(8, 0)
            buf.putInt(12, unalignedSliceSize)
            buf.putInt(16, pitEntry.binaryType)
            buf.putInt(20, pitEntry.deviceType)
            buf.putInt(24, pitEntry.identifier)
            buf.putInt(28, eof)
        } else {
            // SliceCommit::LegacyModem (magic = 1)
            buf.putInt(8, 1)
            buf.putInt(12, unalignedSliceSize)
            buf.putInt(16, pitEntry.binaryType)
            buf.putInt(20, pitEntry.deviceType)
            buf.putInt(24, eof)
            buf.putInt(28, 0) // reserved
            buf.putInt(32, pitEntry.identifier)
        }
        return buf.array()
    }

    fun encodeEndSession(rebootDevice: Boolean): ByteArray =
        makeControlPacket(CONTROL_TYPE_END_SESSION, if (rebootDevice) END_SESSION_REBOOT else END_SESSION_NO_REBOOT)

    fun encodeEndSessionRebootDownload(): ByteArray =
        makeControlPacket(CONTROL_TYPE_END_SESSION, END_SESSION_REBOOT_DOWNLOAD)

    fun decodeResponse(bytes: ByteArray, expectedType: Int): LokeResponse {
        if (bytes.size < RESPONSE_SIZE) {
            throw LokeProtocolException("SHORT_RESPONSE", "Expected 8-byte Loke response, got ${bytes.size}")
        }
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val type = bb.getInt(0)
        val rawSigned = bb.getInt(4)
        val value = rawSigned.toLong() and 0xFFFFFFFFL
        if (type == STATUS_FAIL) {
            throw LokeProtocolException("DEVICE_FAIL", "Device reported STATUS_FAIL (error code=$rawSigned)")
        }
        if (type != expectedType) {
            throw LokeProtocolException(
                "UNEXPECTED_RESPONSE_TYPE",
                "Expected 0x${expectedType.toString(16)}, got 0x${type.toString(16)} (val=$rawSigned)",
            )
        }
        return LokeResponse(type, value)
    }

    fun parseDvifResponse(raw: String): DeviceInfo? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("FAIL", ignoreCase = true)) return null
        val idx = trimmed.indexOf("@#")
        val payload = if (idx >= 0) trimmed.substring(idx + 2) else trimmed
        val props = linkedMapOf<String, String>()
        for (part in payload.split(';')) {
            val eq = part.indexOf('=')
            if (eq > 0) {
                val k = part.substring(0, eq).trim().uppercase()
                val v = part.substring(eq + 1).trim()
                if (k.isNotEmpty()) props[k] = v
            }
        }
        if (props.isEmpty()) return null
        return DeviceInfo(
            model = props["MODEL"] ?: props["MN"],
            serialNumber = props["SN"] ?: props["UN"],
            storageCapacityGb = props["CAPA"]?.toIntOrNull(),
            salesCode = props["SALES"] ?: props["CSC"],
            bootloaderVersion = props["VER"] ?: props["BL"],
            temperatureC = props["TEMP"]?.toIntOrNull(),
            rawProperties = props,
        )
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

    fun normalizeModelCode(model: String): String =
        model.trim().uppercase().removePrefix("SM-").substringBefore("/")

    fun parseSamsungBuild(buildString: String): SamsungBuildInfo {
        val cleaned = buildString.trim().uppercase().removePrefix("SM-")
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

    /**
     * Enforces official LineageOS / /e/OS / crDroid Exynos 9820 prerequisite:
     * Device must be on Stock Android 12 firmware (or Android 12 bootloader bit >= G on SM-G975F)
     * before installing A14–A16 custom ROMs.
     */
    fun validateAndroid12FirmwareBaseline(
        androidRelease: String,
        bootloaderVersion: String,
        deviceCodename: String,
    ): FirmwareBaselineReport {
        val reasons = mutableListOf<String>()
        val major = androidRelease.trim().substringBefore('.').toIntOrNull()
        val blParsed = runCatching { parseSamsungBuild(bootloaderVersion) }.getOrNull()

        if (major != null && major < 12) {
            reasons.add("Device is on Android $major — Exynos 9820 custom ROMs strictly require Stock Android 12 firmware first.")
        }
        if (deviceCodename.equals("beyond2lte", ignoreCase = true) && blParsed != null) {
            // SM-G975F Android 12 stock firmwares start at binary revision E/F/G (Hxx / Gxx); bit < 14 ('E') is Android 9/10/11
            if (blParsed.binaryRevision < 14) {
                reasons.add("Bootloader '$bootloaderVersion' (bit ${blParsed.binaryRevisionChar}) appears older than Stock Android 12 baseline.")
            }
        }
        if (major == null && blParsed == null) {
            reasons.add("Unable to verify Android 12 firmware baseline (release='$androidRelease', bl='$bootloaderVersion').")
        }
        return FirmwareBaselineReport(reasons.isEmpty(), reasons)
    }

    /**
     * Prevents HOME_CSC bootloops when reverting from a Custom OS (which uses retrofit dynamic
     * partitions + hijacks omr for /metadata + AOSP F2FS inlinecrypt) back to Samsung Stock.
     */
    fun validateStockRestorePackage(
        filenames: List<String>,
        revertingFromCustomOs: Boolean,
    ): StockPackageSafetyReport {
        val reasons = mutableListOf<String>()
        val upper = filenames.map { it.uppercase() }
        val hasHomeCsc = upper.any { it.contains("HOME_CSC") }
        val hasFullCsc = upper.any { it.startsWith("CSC_") || (it.contains("CSC_") && !it.contains("HOME_CSC")) }
        if (revertingFromCustomOs && hasHomeCsc && !hasFullCsc) {
            reasons.add("HOME_CSC is blocked when reverting from Custom OS (causes omr/metadata bootloop). Select full CSC_* instead.")
        }
        return StockPackageSafetyReport(reasons.isEmpty(), reasons)
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

open class LokeReadOnlyClient(
    protected val transport: UsbBulkTransport,
    protected val timeoutMs: Int = 5000,
    protected val sessionSetupDelayMs: Long = 0L,
) {
    protected suspend fun sendControl(packet: ByteArray, opTimeoutMs: Int = timeoutMs) {
        transport.bulkOut(packet, opTimeoutMs)
        if (transport.requiresControlZlp) {
            transport.sendZlp(opTimeoutMs)
        }
    }

    protected suspend fun readNonEmpty(length: Int = 1024, opTimeoutMs: Int = timeoutMs): ByteArray {
        repeat(3) {
            val reply = transport.bulkIn(length, opTimeoutMs)
            if (reply.isNotEmpty()) return reply
        }
        throw LokeProtocolException("SHORT_RESPONSE", "Received only 0-byte ZLP packets from Download Mode")
    }

    /**
     * Best-effort pre-handshake DVIF query. Many 2019 Exynos S10 builds reply
     * 'FAILunknown command' or ignore DVIF; failures never abort the session.
     */
    suspend fun queryDeviceInfoOptional(): DeviceInfo? = runCatching {
        transport.bulkOut(LokePackets.DVIF_REQUEST, 1500)
        val reply = transport.bulkIn(1024, 1500)
        if (reply.isEmpty()) null else LokePackets.parseDvifResponse(String(reply, Charsets.US_ASCII))
    }.getOrNull()

    /**
     * Sends "ODIN" and drains any stale pre-handshake bytes (e.g., 'FAILunknown command'
     * left in the USB IN FIFO after an unsupported DVIF probe) until "LOKE" arrives.
     */
    suspend fun handshake() {
        transport.bulkOut(LokePackets.HANDSHAKE_REQUEST, timeoutMs)
        var lastAscii = ""
        repeat(4) {
            val reply = readNonEmpty(1024, timeoutMs)
            lastAscii = String(reply, Charsets.US_ASCII)
            if (
                (reply.size >= 4 && reply.copyOfRange(0, 4).contentEquals(LokePackets.HANDSHAKE_EXPECTED)) ||
                (lastAscii.startsWith("FAIL", ignoreCase = true) && lastAscii.endsWith("LOKE"))
            ) {
                return
            }
            if (!lastAscii.startsWith("FAIL", ignoreCase = true)) {
                throw LokeProtocolException("BAD_HANDSHAKE", "Expected 'LOKE', received '$lastAscii'")
            }
        }
        throw LokeProtocolException("BAD_HANDSHAKE", "Expected 'LOKE' after draining stale FIFO, got '$lastAscii'")
    }

    suspend fun beginSession(requestedProtocolVersion: Int = LokePackets.DEFAULT_PROTOCOL_VERSION): LokeSessionInfo {
        sendControl(LokePackets.encodeBeginSession(requestedProtocolVersion))
        val reply = readNonEmpty(512, timeoutMs)
        val decoded = LokePackets.decodeResponse(reply, LokePackets.CONTROL_TYPE_SESSION)
        if (sessionSetupDelayMs > 0L) delay(sessionSetupDelayMs)
        return LokeSessionInfo(
            protocolVersion = (decoded.value ushr 16).toInt(),
            rawResult = decoded.value,
        )
    }

    suspend fun dumpPit(onProgress: ((Int, Int) -> Unit)? = null): PitDumpResult {
        sendControl(LokePackets.encodePitDumpRequest())
        val sizeReply = readNonEmpty(512, timeoutMs)
        val pitSize = LokePackets.decodeResponse(sizeReply, LokePackets.CONTROL_TYPE_PIT_FILE).value.toInt()
        if (pitSize <= 0 || pitSize > 1024 * 1024) {
            throw LokeProtocolException("TRUNCATED_PIT", "Invalid PIT size: $pitSize")
        }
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
        sendControl(LokePackets.encodePitEndTransfer())
        val endReply = readNonEmpty(512, timeoutMs)
        LokePackets.decodeResponse(endReply, LokePackets.CONTROL_TYPE_PIT_FILE)
        return PitDumpResult(full, PitCodec.parsePit(full))
    }

    suspend fun endSession(rebootDevice: Boolean = false) {
        // Per Samsung LOKE / odin4 / Heimdall / samloader-rs:
        // ALWAYS send (0x67, 0x00) CloseConnection FIRST to clear the bootloader's dirty-flash flag,
        // then send (0x67, 0x01) RebootDevice. Skipping (0x67, 0x00) boots into Emergency Download Mode!
        sendControl(LokePackets.encodeEndSession(false))
        val reply = readNonEmpty(512, timeoutMs)
        LokePackets.decodeResponse(reply, LokePackets.CONTROL_TYPE_END_SESSION)
        if (rebootDevice) {
            runCatching { sendControl(LokePackets.encodeEndSession(true), opTimeoutMs = 1000) }
            runCatching { transport.bulkIn(512, 200) }
        }
    }
}

/**
 * Controlled Loke v3/v4 partition writer strictly allowlisted to RECOVERY (and VBMETA when opted in).
 * Enforces:
 *  - Hard denylist rejecting SBOOT/CM/PARAM/EFS/PIT
 *  - Live PIT lookup & true UFS (4096B) / MMC (512B) capacity overflow guard
 *  - Mandatory SHA-256 verification before a single 0x66 byte is transmitted
 *  - 30 MiB slice staging, 128 KiB aligned 0x66/0x02 headers, unaligned 0x66/0x03 commit,
 *    zero-padded data chunks with NO trailing ZLP, and 120s slice commit timeout
 *  - Dry-run simulation support
 */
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
        val targetUpper = partitionName.trim().uppercase()
        if (targetUpper in LokePackets.CRITICAL_DENYLIST_PARTITIONS) {
            throw LokeProtocolException(
                "PARTITION_DENYLISTED",
                "Refusing to write critical partition '$targetUpper' (hard-brick protection).",
            )
        }
        val allowed = if (allowVbmeta) LokePackets.CUSTOM_OS_ALLOWED_PARTITIONS else setOf("RECOVERY")
        if (targetUpper !in allowed) {
            throw LokeProtocolException(
                "PARTITION_NOT_ALLOWLISTED",
                "Controlled writer only permits $allowed; requested '$targetUpper'.",
            )
        }
        if (imageBytes.isEmpty()) {
            throw LokeProtocolException("EMPTY_IMAGE", "Refusing to flash empty image to '$targetUpper'.")
        }

        val actualSha = SamsungSafetyValidator.sha256Hex(imageBytes)
        if (!actualSha.equals(expectedSha256Hex.trim(), ignoreCase = true)) {
            throw LokeProtocolException(
                "SHA256_MISMATCH",
                "Image SHA-256 mismatch for '$targetUpper': expected $expectedSha256Hex, got $actualSha",
            )
        }

        val entry = pit.entries.firstOrNull { it.partitionName.equals(targetUpper, ignoreCase = true) }
            ?: throw LokeProtocolException("PARTITION_NOT_IN_PIT", "Partition '$targetUpper' not found in live device PIT.")

        val capacity = entry.partitionSizeBytes
        if (capacity <= 0L) {
            throw LokeProtocolException(
                "UNKNOWN_STORAGE_GEOMETRY",
                "Cannot compute capacity for '$targetUpper' (deviceType=${entry.deviceType}, blockCount=${entry.blockCount}).",
            )
        }
        if (imageBytes.size.toLong() > capacity) {
            throw LokeProtocolException(
                "PARTITION_OVERFLOW",
                "Image (${imageBytes.size} B) exceeds PIT capacity for '$targetUpper' ($capacity B = ${entry.blockCount} * ${entry.sectorSizeBytes} B).",
            )
        }

        val packetSize = if (session.protocolVersion >= 2) LokePackets.PACKET_SIZE_V2 else LokePackets.PACKET_SIZE_LEGACY
        val totalSlices = ceil(imageBytes.size.toDouble() / LokePackets.MAX_SLICE_SIZE).toInt()

        if (!dryRun) {
            if (session.protocolVersion >= 2) {
                sendControl(LokePackets.encodePacketSize(packetSize))
                LokePackets.decodeResponse(readNonEmpty(512, timeoutMs), LokePackets.CONTROL_TYPE_SESSION)
            }
            sendControl(LokePackets.encodeTotalBytes(imageBytes.size.toLong()))
            LokePackets.decodeResponse(readNonEmpty(512, timeoutMs), LokePackets.CONTROL_TYPE_SESSION)
        }

        var offset = 0
        for (sliceIdx in 0 until totalSlices) {
            val unalignedLen = min(LokePackets.MAX_SLICE_SIZE, imageBytes.size - offset)
            val alignedLen = LokePackets.alignSliceSize(unalignedLen)
            val isLastSlice = (offset + unalignedLen) >= imageBytes.size

            if (!dryRun) {
                // Per odin4 / samloader-rs: (0x66, 0x00) TransmitCommand::Flash MUST precede EVERY slice!
                sendControl(LokePackets.encodeFileTransferStart())
                LokePackets.decodeResponse(readNonEmpty(512, timeoutMs), LokePackets.CONTROL_TYPE_FILE_TRANSFER)

                sendControl(LokePackets.encodeFileTransferSlice(unalignedLen))
                LokePackets.decodeResponse(readNonEmpty(512, timeoutMs), LokePackets.CONTROL_TYPE_FILE_TRANSFER)

                var sliceSent = 0
                var chunkIdx = 0
                while (sliceSent < alignedLen) {
                    val chunkBuf = ByteArray(packetSize)
                    val remainingReal = (unalignedLen - sliceSent).coerceAtLeast(0)
                    val toCopy = min(packetSize, remainingReal)
                    if (toCopy > 0) {
                        System.arraycopy(imageBytes, offset + sliceSent, chunkBuf, 0, toCopy)
                    }
                    // Data chunks are sent RAW without control ZLP!
                    transport.bulkOut(chunkBuf, sliceCommitTimeoutMs)
                    val ack = LokePackets.decodeResponse(
                        readNonEmpty(512, sliceCommitTimeoutMs),
                        LokePackets.STREAMING_CHUNK_ACK,
                    )
                    if (ack.value.toInt() != chunkIdx) {
                        throw LokeProtocolException(
                            "CHUNK_ACK_MISMATCH",
                            "Expected chunk ACK #$chunkIdx, device acknowledged #${ack.value}",
                        )
                    }
                    sliceSent += packetSize
                    chunkIdx++
                    onProgress?.invoke(
                        FlashProgress(
                            partitionName = entry.partitionName,
                            bytesSent = min(imageBytes.size.toLong(), (offset + sliceSent).toLong()),
                            totalBytes = imageBytes.size.toLong(),
                            sliceIndex = sliceIdx + 1,
                            totalSlices = totalSlices,
                            dryRun = false,
                        ),
                    )
                }

                sendControl(
                    LokePackets.encodeFileTransferEnd(
                        unalignedSliceSize = unalignedLen,
                        pitEntry = entry,
                        isEndOfFile = isLastSlice,
                        protocolVersion = session.protocolVersion,
                    ),
                    opTimeoutMs = sliceCommitTimeoutMs,
                )
                LokePackets.decodeResponse(readNonEmpty(512, sliceCommitTimeoutMs), LokePackets.CONTROL_TYPE_FILE_TRANSFER)
            } else {
                onProgress?.invoke(
                    FlashProgress(
                        partitionName = entry.partitionName,
                        bytesSent = (offset + unalignedLen).toLong(),
                        totalBytes = imageBytes.size.toLong(),
                        sliceIndex = sliceIdx + 1,
                        totalSlices = totalSlices,
                        dryRun = true,
                    ),
                )
            }
            offset += unalignedLen
        }

        return FlashPartitionReport(
            partitionName = entry.partitionName,
            partitionId = entry.identifier,
            bytesWritten = imageBytes.size.toLong(),
            slicesCommitted = totalSlices,
            sha256Hex = actualSha,
            dryRun = dryRun,
        )
    }
}
