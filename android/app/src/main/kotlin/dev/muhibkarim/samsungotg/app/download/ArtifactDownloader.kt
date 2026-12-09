package dev.muhibkarim.samsungotg.app.download

import android.content.Context
import android.os.StatFs
import dev.muhibkarim.samsungotg.catalog.MirrorFailover
import dev.muhibkarim.samsungotg.catalog.OsArtifact
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
    val activeMirrorHost: String? = null,
)

data class VerifiedArtifactFile(
    val file: File,
    val sha256Hex: String,
    val verifiedAgainstCatalog: Boolean,
)

/**
 * Resumable streaming HTTP artifact downloader with automatic MirrorBits multi-mirror failover
 * and mandatory on-disk SHA-256 verification.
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
                    currentCoroutineContext().ensureActive()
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

    private fun fetchMirrorList(url: String, filename: String): List<String> {
        if (!MirrorFailover.isMirrorBitsUrl(url)) return emptyList()
        return runCatching {
            val conn = (URL("$url?mirrorlist").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6_000
                readTimeout = 8_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "samsung-otg-flasher/0.2")
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching emptyList()
                val html = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                MirrorFailover.parseMirrorBitsHtml(html, filename)
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(emptyList())
    }

    private fun openFollowingRedirects(
        startUrl: String,
        existingBytes: Long,
        failedHosts: MutableSet<String>,
    ): Pair<HttpURLConnection, String> {
        var currentUrl = startUrl
        repeat(6) {
            val host = MirrorFailover.extractHost(currentUrl)
            if (host != null && host in failedHosts) {
                error("Skipping previously unreachable mirror $host")
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 25_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "samsung-otg-flasher/0.2")
                if (existingBytes > 0L) {
                    setRequestProperty("Range", "bytes=$existingBytes-")
                }
            }
            val code = try {
                conn.responseCode
            } catch (e: Exception) {
                conn.disconnect()
                if (host != null && host != "mirrorbits.lineageos.org") {
                    failedHosts.add(host)
                }
                throw e
            }
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) error("Empty redirect from $currentUrl")
                currentUrl = URL(URL(currentUrl), loc).toString()
                if (!currentUrl.startsWith("https://")) {
                    error("Refusing non-HTTPS redirect to $currentUrl")
                }
            } else {
                return conn to currentUrl
            }
        }
        error("Too many redirects for $startUrl")
    }

    suspend fun downloadAndVerify(
        context: Context,
        artifact: OsArtifact,
        onMirrorLog: (String) -> Unit = {},
        onProgress: (DownloadProgress) -> Unit,
    ): VerifiedArtifactFile = withContext(Dispatchers.IO) {
        val target = cachedFileFor(context, artifact)
        if (target.exists()) {
            onProgress(DownloadProgress(artifact.filename, target.length(), artifact.sizeBytes, verifyingSha256 = true))
            verifyFileSha256(target, artifact.sha256Hex)?.let { return@withContext it }
            target.delete()
        }

        val part = File(target.parentFile, "${target.name}.part")
        val mirrorUrls = fetchMirrorList(artifact.url, artifact.filename)
        val candidates = MirrorFailover.buildCandidateUrls(artifact.url, mirrorUrls).take(10)
        if (mirrorUrls.isNotEmpty()) {
            onMirrorLog("Found ${mirrorUrls.size} HTTPS mirrors for ${artifact.filename} (auto-failover enabled).")
        }

        val failedHosts = mutableSetOf<String>()
        var lastError: Exception? = null
        var succeeded = false

        for ((idx, candidateUrl) in candidates.withIndex()) {
            currentCoroutineContext().ensureActive()
            val candidateHost = MirrorFailover.extractHost(candidateUrl)
            if (candidateHost != null && candidateHost in failedHosts) continue

            var existingBytes = if (part.exists()) part.length() else 0L
            var resolvedUrl = candidateUrl
            try {
                val (conn, finalUrl) = openFollowingRedirects(candidateUrl, existingBytes, failedHosts)
                resolvedUrl = finalUrl
                val activeHost = MirrorFailover.extractHost(finalUrl) ?: candidateHost
                try {
                    val code = conn.responseCode
                    val append = (code == 206 && existingBytes > 0L)
                    if (!append) {
                        existingBytes = 0L
                        if (part.exists()) part.delete()
                    }
                    if (code !in listOf(200, 206)) {
                        error("HTTP $code from ${activeHost ?: finalUrl}")
                    }
                    val contentLen = conn.contentLengthLong
                    val total = when {
                        append && contentLen > 0 -> existingBytes + contentLen
                        contentLen > 0 -> contentLen
                        else -> artifact.sizeBytes
                    }
                    if (idx > 0 || activeHost != null) {
                        onMirrorLog("Downloading ${artifact.filename} from ${activeHost ?: finalUrl}...")
                    }
                    onProgress(DownloadProgress(artifact.filename, existingBytes, total, activeMirrorHost = activeHost))

                    conn.inputStream.use { input ->
                        FileOutputStream(part, append).use { output ->
                            val buf = ByteArray(65536)
                            var downloaded = existingBytes
                            var lastEmit = 0L
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = input.read(buf)
                                if (n <= 0) break
                                output.write(buf, 0, n)
                                downloaded += n
                                val now = System.currentTimeMillis()
                                if (now - lastEmit >= 200L || downloaded == total) {
                                    lastEmit = now
                                    onProgress(DownloadProgress(artifact.filename, downloaded, total, activeMirrorHost = activeHost))
                                }
                            }
                            output.fd.sync()
                        }
                    }
                    succeeded = true
                    break
                } finally {
                    conn.disconnect()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                val badHost = MirrorFailover.extractHost(resolvedUrl) ?: candidateHost
                if (badHost != null && badHost != "mirrorbits.lineageos.org") {
                    failedHosts.add(badHost)
                }
                onMirrorLog("Mirror ${badHost ?: candidateUrl} failed (${e.message}) — trying next mirror...")
            }
        }

        if (!succeeded) {
            error("All download mirrors failed for ${artifact.filename}: ${lastError?.message ?: "network error"}")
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
