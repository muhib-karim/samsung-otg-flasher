package dev.muhibkarim.samsungotg.modeswitcher

import dev.muhibkarim.samsungotg.loke.UsbBulkTransport
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.security.MessageDigest
import kotlin.math.min

class FastbootException(val code: String, message: String) : Exception(message)

data class FastbootDeviceInfo(
    val product: String, val unlocked: Boolean?, val currentSlot: String?,
    val maxDownloadSize: Long, val bootloaderVersion: String, val isUserspace: Boolean, val serialNo: String,
)
data class FastbootFlashProgress(val partition: String, val bytesSent: Long, val totalBytes: Long, val stage: String)
data class FastbootFlashReport(val partition: String, val bytesWritten: Long, val sha256Hex: String, val dryRun: Boolean)

class FastbootClient(
    private val transport: UsbBulkTransport,
    private val onInfo: (String) -> Unit = {},
    private val timeoutMs: Int = 30_000,
) {
    suspend fun sendCommand(command: String, opTimeoutMs: Int = timeoutMs, infoSink: MutableList<String>? = null): Pair<String, String> {
        val bytes = command.toByteArray(Charsets.US_ASCII)
        require(bytes.size <= 4096) { "Fastboot command too long: ${bytes.size}" }
        transport.bulkOut(bytes, opTimeoutMs)
        return readResponse(opTimeoutMs, infoSink)
    }

    private suspend fun readResponse(opTimeoutMs: Int, infoSink: MutableList<String>? = null): Pair<String, String> {
        repeat(256) {
            currentCoroutineContext().ensureActive()
            val raw = transport.bulkIn(512, opTimeoutMs)
            if (raw.size < 4) throw FastbootException("SHORT_RESPONSE", "Short Fastboot response (${raw.size} B)")
            val prefix = String(raw, 0, 4, Charsets.US_ASCII)
            val payload = if (raw.size > 4) String(raw, 4, raw.size - 4, Charsets.US_ASCII).trimEnd('\u0000') else ""
            when (prefix) {
                "INFO", "TEXT" -> { onInfo(payload); infoSink?.add(payload.trim()) }
                "OKAY" -> return "OKAY" to payload
                "DATA" -> return "DATA" to payload
                "FAIL" -> throw FastbootException("FASTBOOT_FAIL", payload.ifBlank { "Command rejected by bootloader" })
                else -> throw FastbootException("UNKNOWN_PREFIX", "Unexpected Fastboot response '$prefix$payload'")
            }
        }
        throw FastbootException("TOO_MANY_INFO", "Exceeded INFO frames without terminal OKAY/FAIL")
    }

    suspend fun getVar(name: String): String? = try {
        sendCommand("getvar:$name", 8_000).second.trim().takeIf { it.isNotEmpty() }
    } catch (_: FastbootException) { null }

    suspend fun inspectDevice(): FastbootDeviceInfo {
        val product = getVar("product").orEmpty().ifBlank { "unknown" }
        val unlocked = when (getVar("unlocked")?.lowercase()) { "yes", "true", "1" -> true; "no", "false", "0" -> false; else -> null }
        return FastbootDeviceInfo(
            product = product,
            unlocked = unlocked,
            currentSlot = getVar("current-slot")?.takeIf { it == "a" || it == "b" },
            maxDownloadSize = parseFastbootSize(getVar("max-download-size")) ?: (256L * 1024L * 1024L),
            bootloaderVersion = getVar("version-bootloader").orEmpty(),
            isUserspace = getVar("is-userspace")?.equals("yes", ignoreCase = true) == true,
            serialNo = getVar("serialno").orEmpty(),
        )
    }

    suspend fun flashingUnlock(): String = try {
        sendCommand("flashing unlock", 60_000).second
    } catch (e: FastbootException) {
        val m = e.message.orEmpty()
        if (m.contains("unknown", ignoreCase = true) || m.contains("unrecognized", ignoreCase = true)) sendCommand("oem unlock", 60_000).second else throw e
    }

    suspend fun oemGetUnlockData(): String {
        val lines = mutableListOf<String>()
        val (_, tail) = sendCommand("oem get_unlock_data", 15_000, lines)
        if (tail.isNotBlank()) lines.add(tail.trim())
        return lines.joinToString("\n")
    }

    suspend fun oemUnlockWithKey(unlockKey: String, isSonyHexKey: Boolean = false): String {
        val clean = unlockKey.trim()
        require(clean.isNotBlank()) { "Unlock key must not be blank" }
        val arg = if (isSonyHexKey && !clean.startsWith("0x", ignoreCase = true)) "0x$clean" else clean
        return sendCommand("oem unlock $arg", 60_000).second
    }

    suspend fun flashSafePartition(
        partition: String, imageBytes: ByteArray, expectedSha256Hex: String? = null,
        dryRun: Boolean = false, allowUserspaceSystemGsi: Boolean = false,
        maxDownloadSizeBytes: Long? = null,
        onProgress: ((FastbootFlashProgress) -> Unit)? = null,
    ): FastbootFlashReport {
        val norm = partition.trim().lowercase()
        if (norm in FORBIDDEN_PARTITIONS) throw FastbootException("FORBIDDEN_PARTITION", "Refusing to flash critical partition '$norm'.")
        val isGsi = allowUserspaceSystemGsi && norm in USERSPACE_GSI_PARTITIONS
        if (norm !in ALLOWED_RECOVERY_PARTITIONS && !isGsi) throw FastbootException("PARTITION_NOT_ALLOWED", "Partition '$norm' is outside the safe recovery/boot-stack allowlist.")
        if (isGsi && !dryRun && getVar("is-userspace")?.equals("yes", ignoreCase = true) != true) {
            throw FastbootException("REQUIRES_FASTBOOTD", "Flashing '$norm' (Project Treble GSI) requires userspace fastbootd ('fastboot reboot fastboot') first.")
        }
        require(imageBytes.isNotEmpty()) { "Refusing to flash empty image to '$norm'" }
        val actualSha = MessageDigest.getInstance("SHA-256").digest(imageBytes).joinToString("") { "%02x".format(it) }
        if (expectedSha256Hex != null && !actualSha.equals(expectedSha256Hex.trim(), ignoreCase = true)) {
            throw FastbootException("SHA256_MISMATCH", "Image SHA-256 mismatch before Fastboot write (aborted safely).")
        }
        val total = imageBytes.size.toLong()
        if (dryRun) {
            onProgress?.invoke(FastbootFlashProgress(norm, total, total, "DRY_RUN_OK"))
            return FastbootFlashReport(norm, total, actualSha, true)
        }
        val effectiveMaxDl = maxDownloadSizeBytes ?: if (total > 64L * 1024L * 1024L) parseFastbootSize(getVar("max-download-size")) else null
        val payloads = if (effectiveMaxDl != null && total > effectiveMaxDl && !SparseImageCodec.isSparseImage(imageBytes)) {
            SparseImageCodec.splitToSparseChunks(imageBytes, effectiveMaxDl)
        } else listOf(imageBytes)
        val totalWire = payloads.sumOf { it.size.toLong() }.coerceAtLeast(1L)
        var wireSent = 0L
        val bulkChunk = 512 * 1024

        for (payload in payloads) {
            val sizeHex = "%08x".format(payload.size)
            val (tag, dataLenHex) = sendCommand("download:$sizeHex", 15_000)
            if (tag != "DATA") throw FastbootException("EXPECTED_DATA", "Expected DATA reply for download:$sizeHex, got $tag$dataLenHex")
            if ((dataLenHex.trim().toLongOrNull(16) ?: -1L) != payload.size.toLong()) throw FastbootException("DATA_LEN_MISMATCH", "Bootloader size mismatch for ${payload.size} B image")

            var offset = 0
            while (offset < payload.size) {
                currentCoroutineContext().ensureActive()
                val len = min(bulkChunk, payload.size - offset)
                val slice = if (offset == 0 && len == payload.size) payload else payload.copyOfRange(offset, offset + len)
                transport.bulkOut(slice, 15_000)
                offset += len
                wireSent += len
                onProgress?.invoke(FastbootFlashProgress(norm, min(total, (wireSent * total) / totalWire), total, "SENDING"))
            }
            val (dlTag, dlMsg) = readResponse(30_000)
            if (dlTag != "OKAY") throw FastbootException("DOWNLOAD_FAILED", "Expected OKAY after upload, got $dlTag$dlMsg")
            onProgress?.invoke(FastbootFlashProgress(norm, total, total, "FLASHING"))
            sendCommand("flash:$norm", 120_000)
        }
        onProgress?.invoke(FastbootFlashProgress(norm, total, total, "DONE"))
        return FastbootFlashReport(norm, total, actualSha, false)
    }

    suspend fun flashVbmetaDisabled(partition: String = "vbmeta", vbmetaBytes: ByteArray, dryRun: Boolean = false, onProgress: ((FastbootFlashProgress) -> Unit)? = null) =
        flashSafePartition(partition, patchVbmetaDisableVerity(vbmetaBytes), null, dryRun, false, onProgress = onProgress)

    suspend fun eraseUserdata(): String = sendCommand("erase:userdata", 60_000).second
    private suspend fun rebootCmd(cmd: String) { runCatching { sendCommand(cmd, 10_000) } }
    suspend fun reboot() = rebootCmd("reboot")
    suspend fun rebootRecovery() = rebootCmd("reboot-recovery")
    suspend fun rebootBootloader() = rebootCmd("reboot-bootloader")
    suspend fun rebootFastbootd() = rebootCmd("reboot-fastboot")

    companion object {
        private fun slotted(vararg bases: String): Set<String> = bases.flatMap { listOf(it, "${it}_a", "${it}_b") }.toSet()

        val ALLOWED_RECOVERY_PARTITIONS = slotted("recovery", "boot", "vendor_boot", "vendor_kernel_boot", "init_boot", "dtbo", "vbmeta", "vbmeta_system", "vbmeta_vendor") + "super_empty"
        val USERSPACE_GSI_PARTITIONS = slotted("system")
        val FORBIDDEN_PARTITIONS = slotted("xbl", "abl", "lk") + setOf(
            "bootloader", "sbl1", "tz", "rpm", "modem", "radio", "efs", "persist",
            "modemst1", "modemst2", "fsc", "fsg", "gpt", "partition", "preloader", "nvram", "nvdata", "proinfo",
        )

        fun patchVbmetaDisableVerity(vbmetaBytes: ByteArray): ByteArray {
            require(vbmetaBytes.size >= 256) { "vbmeta image too small (${vbmetaBytes.size} B)" }
            require(String(vbmetaBytes, 0, 4, Charsets.US_ASCII) == "AVB0") { "Not a valid AVB0 vbmeta image" }
            return vbmetaBytes.copyOf().also { it[123] = (it[123].toInt() or 0x03).toByte() }
        }

        fun parseFastbootSize(raw: String?): Long? {
            val t = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            return if (t.startsWith("0x")) t.removePrefix("0x").toLongOrNull(16) else t.toLongOrNull()
        }
    }
}
