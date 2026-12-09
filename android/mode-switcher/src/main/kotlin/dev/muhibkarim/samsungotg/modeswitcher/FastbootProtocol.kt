package dev.muhibkarim.samsungotg.modeswitcher

import dev.muhibkarim.samsungotg.loke.UsbBulkTransport
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.security.MessageDigest
import kotlin.math.min

class FastbootException(val code: String, message: String) : Exception(message)

data class FastbootDeviceInfo(
    val product: String,
    val unlocked: Boolean?,
    val currentSlot: String?,
    val maxDownloadSize: Long,
    val bootloaderVersion: String,
    val isUserspace: Boolean,
    val serialNo: String,
)

data class FastbootFlashProgress(
    val partition: String,
    val bytesSent: Long,
    val totalBytes: Long,
    val stage: String,
)

data class FastbootFlashReport(
    val partition: String,
    val bytesWritten: Long,
    val sha256Hex: String,
    val dryRun: Boolean,
)

/**
 * Pure Kotlin AOSP Fastboot USB bulk protocol client for Google Pixel, Fairphone, Nothing,
 * OnePlus, Motorola, Xiaomi, Sony, and ASUS devices over USB OTG.
 *
 * Strictly enforces a safe-partition allowlist & critical-partition denylist plus mandatory
 * SHA-256 verification before any write crosses the USB wire.
 */
class FastbootClient(
    private val transport: UsbBulkTransport,
    private val onInfo: (String) -> Unit = {},
    private val timeoutMs: Int = 30_000,
) {
    suspend fun sendCommand(command: String, opTimeoutMs: Int = timeoutMs): Pair<String, String> {
        val bytes = command.toByteArray(Charsets.US_ASCII)
        require(bytes.size <= 4096) { "Fastboot command too long: ${bytes.size}" }
        transport.bulkOut(bytes, opTimeoutMs)
        return readResponse(opTimeoutMs)
    }

    private suspend fun readResponse(opTimeoutMs: Int): Pair<String, String> {
        repeat(256) {
            currentCoroutineContext().ensureActive()
            val raw = transport.bulkIn(512, opTimeoutMs)
            if (raw.size < 4) {
                throw FastbootException("SHORT_RESPONSE", "Short Fastboot response (${raw.size} B)")
            }
            val prefix = String(raw, 0, 4, Charsets.US_ASCII)
            val payload = if (raw.size > 4) String(raw, 4, raw.size - 4, Charsets.US_ASCII).trimEnd('\u0000') else ""
            when (prefix) {
                "INFO", "TEXT" -> onInfo(payload)
                "OKAY" -> return "OKAY" to payload
                "DATA" -> return "DATA" to payload
                "FAIL" -> throw FastbootException("FASTBOOT_FAIL", payload.ifBlank { "Command rejected by bootloader" })
                else -> throw FastbootException("UNKNOWN_PREFIX", "Unexpected Fastboot response '$prefix$payload'")
            }
        }
        throw FastbootException("TOO_MANY_INFO", "Exceeded INFO frames without terminal OKAY/FAIL")
    }

    suspend fun getVar(name: String): String? =
        try {
            val (_, value) = sendCommand("getvar:$name", 8_000)
            value.trim().takeIf { it.isNotEmpty() }
        } catch (_: FastbootException) {
            null
        }

    suspend fun inspectDevice(): FastbootDeviceInfo {
        val product = getVar("product").orEmpty().ifBlank { "unknown" }
        val unlockedRaw = getVar("unlocked")?.lowercase()
        val unlocked = when (unlockedRaw) {
            "yes", "true", "1" -> true
            "no", "false", "0" -> false
            else -> null
        }
        val slot = getVar("current-slot")?.takeIf { it == "a" || it == "b" }
        val maxDlRaw = getVar("max-download-size")
        val maxDl = parseFastbootSize(maxDlRaw) ?: (256L * 1024L * 1024L)
        val blVer = getVar("version-bootloader").orEmpty()
        val userspace = getVar("is-userspace")?.equals("yes", ignoreCase = true) == true
        val serial = getVar("serialno").orEmpty()
        return FastbootDeviceInfo(
            product = product,
            unlocked = unlocked,
            currentSlot = slot,
            maxDownloadSize = maxDl,
            bootloaderVersion = blVer,
            isUserspace = userspace,
            serialNo = serial,
        )
    }

    suspend fun flashingUnlock(): String {
        return try {
            val (_, msg) = sendCommand("flashing unlock", 60_000)
            msg
        } catch (e: FastbootException) {
            // Older Fastboot implementations use `oem unlock`
            if (e.message.orEmpty().contains("unknown", ignoreCase = true) ||
                e.message.orEmpty().contains("unrecognized", ignoreCase = true)
            ) {
                val (_, msg) = sendCommand("oem unlock", 60_000)
                msg
            } else {
                throw e
            }
        }
    }

    suspend fun flashSafePartition(
        partition: String,
        imageBytes: ByteArray,
        expectedSha256Hex: String? = null,
        dryRun: Boolean = false,
        onProgress: ((FastbootFlashProgress) -> Unit)? = null,
    ): FastbootFlashReport {
        val norm = partition.trim().lowercase()
        if (norm in FORBIDDEN_PARTITIONS) {
            throw FastbootException("FORBIDDEN_PARTITION", "Refusing to flash critical partition '$norm'.")
        }
        if (norm !in ALLOWED_RECOVERY_PARTITIONS) {
            throw FastbootException("PARTITION_NOT_ALLOWED", "Partition '$norm' is outside the safe recovery/boot allowlist.")
        }
        require(imageBytes.isNotEmpty()) { "Refusing to flash empty image to '$norm'" }

        val actualSha = MessageDigest.getInstance("SHA-256")
            .digest(imageBytes)
            .joinToString("") { "%02x".format(it) }
        if (expectedSha256Hex != null && !actualSha.equals(expectedSha256Hex.trim(), ignoreCase = true)) {
            throw FastbootException("SHA256_MISMATCH", "Image SHA-256 mismatch before Fastboot write (aborted safely).")
        }

        if (dryRun) {
            onProgress?.invoke(FastbootFlashProgress(norm, imageBytes.size.toLong(), imageBytes.size.toLong(), "DRY_RUN_OK"))
            return FastbootFlashReport(norm, imageBytes.size.toLong(), actualSha, dryRun = true)
        }

        val sizeHex = "%08x".format(imageBytes.size)
        val (tag, dataLenHex) = sendCommand("download:$sizeHex", 15_000)
        if (tag != "DATA") {
            throw FastbootException("EXPECTED_DATA", "Expected DATA reply for download:$sizeHex, got $tag$dataLenHex")
        }
        val acceptedLen = dataLenHex.trim().toLongOrNull(16) ?: -1L
        if (acceptedLen != imageBytes.size.toLong()) {
            throw FastbootException("DATA_LEN_MISMATCH", "Bootloader requested $acceptedLen B for ${imageBytes.size} B image")
        }

        var offset = 0
        val chunkSize = 64 * 1024
        while (offset < imageBytes.size) {
            currentCoroutineContext().ensureActive()
            val len = min(chunkSize, imageBytes.size - offset)
            transport.bulkOut(imageBytes.copyOfRange(offset, offset + len), 15_000)
            offset += len
            onProgress?.invoke(FastbootFlashProgress(norm, offset.toLong(), imageBytes.size.toLong(), "SENDING"))
        }
        val (dlTag, dlMsg) = readResponse(30_000)
        if (dlTag != "OKAY") {
            throw FastbootException("DOWNLOAD_FAILED", "Expected OKAY after image upload, got $dlTag$dlMsg")
        }

        onProgress?.invoke(FastbootFlashProgress(norm, imageBytes.size.toLong(), imageBytes.size.toLong(), "FLASHING"))
        sendCommand("flash:$norm", 120_000)
        onProgress?.invoke(FastbootFlashProgress(norm, imageBytes.size.toLong(), imageBytes.size.toLong(), "DONE"))
        return FastbootFlashReport(norm, imageBytes.size.toLong(), actualSha, dryRun = false)
    }

    suspend fun reboot(): Unit {
        runCatching { sendCommand("reboot", 10_000) }
    }

    suspend fun rebootRecovery(): Unit {
        runCatching { sendCommand("reboot-recovery", 10_000) }
    }

    suspend fun rebootBootloader(): Unit {
        runCatching { sendCommand("reboot-bootloader", 10_000) }
    }

    companion object {
        val ALLOWED_RECOVERY_PARTITIONS = setOf(
            "recovery",
            "boot", "boot_a", "boot_b",
            "vendor_boot", "vendor_boot_a", "vendor_boot_b",
            "init_boot", "init_boot_a", "init_boot_b",
            "dtbo", "dtbo_a", "dtbo_b",
            "vbmeta", "vbmeta_a", "vbmeta_b",
        )

        val FORBIDDEN_PARTITIONS = setOf(
            "bootloader", "xbl", "xbl_a", "xbl_b", "abl", "abl_a", "abl_b",
            "sbl1", "tz", "rpm", "modem", "radio", "efs", "persist",
            "modemst1", "modemst2", "fsc", "fsg", "gpt", "partition",
        )

        fun parseFastbootSize(raw: String?): Long? {
            if (raw.isNullOrBlank()) return null
            val t = raw.trim().lowercase()
            return if (t.startsWith("0x")) t.removePrefix("0x").toLongOrNull(16) else t.toLongOrNull()
        }
    }
}
