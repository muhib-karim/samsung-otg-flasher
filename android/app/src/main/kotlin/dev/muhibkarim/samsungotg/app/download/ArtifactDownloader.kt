package dev.muhibkarim.samsungotg.app.download

import android.content.Context
import android.os.StatFs
import dev.muhibkarim.samsungotg.catalog.OsArtifact
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class DownloadProgress(
    val filename: String,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val verifyingSha256: Boolean = false,
)

data class VerifiedArtifactFile(
    val file: File,
    val sha256Hex: String,
    val verifiedAgainstCatalog: Boolean,
)

/**
 * Resumable streaming HTTP artifact downloader with mandatory SHA-256 verification.
 * Deletes any corrupt or mismatched download immediately before returning.
 */
object ArtifactDownloader {
    fun cacheDir(context: Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "os_cache").apply { mkdirs() }

    fun freeStorageGb(context: Context): Double {
        val dir = cacheDir(context)
        val stat = StatFs(dir.absolutePath)
        return stat.availableBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
    }

    fun cachedFileFor(context: Context, artifact: OsArtifact): File =
        File(cacheDir(context), artifact.filename.replace(Regex("[^a-zA-Z0-9._-]"), "_"))

    suspend fun verifyFileSha256(file: File, expectedSha256: String?): VerifiedArtifactFile? =
        withContext(Dispatchers.IO) {
            if (!file.exists() || file.length() <= 0L) return@withContext null
            val md = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { fis ->
                val buf = ByteArray(65536)
                while (true) {
                    val n = fis.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            val actual = md.digest().joinToString("") { "%02x".format(it) }
            if (expectedSha256 != null && !actual.equals(expectedSha256.trim(), ignoreCase = true)) {
                return@withContext null
            }
            VerifiedArtifactFile(file, actual, verifiedAgainstCatalog = expectedSha256 != null)
        }

    suspend fun downloadAndVerify(
        context: Context,
        artifact: OsArtifact,
        onProgress: (DownloadProgress) -> Unit,
    ): VerifiedArtifactFile = withContext(Dispatchers.IO) {
        val target = cachedFileFor(context, artifact)
        if (target.exists()) {
            onProgress(DownloadProgress(artifact.filename, target.length(), artifact.sizeBytes, verifyingSha256 = true))
            verifyFileSha256(target, artifact.sha256Hex)?.let { return@withContext it }
            target.delete()
        }

        val part = File(target.parentFile, "${target.name}.part")
        var existingBytes = if (part.exists()) part.length() else 0L

        val conn = (URL(artifact.url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "samsung-otg-flasher/0.2")
            if (existingBytes > 0L) {
                setRequestProperty("Range", "bytes=$existingBytes-")
            }
        }
        try {
            val code = conn.responseCode
            val append = (code == 206 && existingBytes > 0L)
            if (!append) {
                existingBytes = 0L
                if (part.exists()) part.delete()
            }
            if (code !in listOf(200, 206)) {
                error("Download failed for ${artifact.filename}: HTTP $code")
            }
            val contentLen = conn.contentLengthLong
            val total = when {
                append && contentLen > 0 -> existingBytes + contentLen
                contentLen > 0 -> contentLen
                else -> artifact.sizeBytes
            }

            conn.inputStream.use { input ->
                FileOutputStream(part, append).use { output ->
                    val buf = ByteArray(65536)
                    var downloaded = existingBytes
                    var lastEmit = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        downloaded += n
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 250L || downloaded == total) {
                            lastEmit = now
                            onProgress(DownloadProgress(artifact.filename, downloaded, total))
                        }
                    }
                    output.fd.sync()
                }
            }
        } finally {
            conn.disconnect()
        }

        onProgress(DownloadProgress(artifact.filename, part.length(), maxOf(part.length(), artifact.sizeBytes), verifyingSha256 = true))
        val verified = verifyFileSha256(part, artifact.sha256Hex)
        if (verified == null) {
            part.delete()
            error("SHA-256 verification FAILED for ${artifact.filename}! Corrupt download deleted.")
        }
        if (target.exists()) target.delete()
        check(part.renameTo(target)) { "Failed to finalize verified artifact ${target.name}" }
        verified.copy(file = target)
    }
}
