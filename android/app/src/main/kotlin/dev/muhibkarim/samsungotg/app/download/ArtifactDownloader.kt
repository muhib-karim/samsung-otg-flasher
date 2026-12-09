package dev.muhibkarim.samsungotg.app.download

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.provider.DocumentsContract
import dev.muhibkarim.samsungotg.catalog.MirrorFailover
import dev.muhibkarim.samsungotg.catalog.OsArtifact
import dev.muhibkarim.samsungotg.catalog.OsCatalogEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest

data class DownloadProgress(
    val filename: String,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val verifyingSha256: Boolean = false,
    val activeMirrorHost: String? = null,
)

data class StoredArtifactRef(
    val file: File? = null,
    val contentUri: Uri? = null,
    val displayName: String,
    val sizeBytes: Long,
) {
    /** Stable path/URI string for UI state persistence. */
    val locationId: String
        get() = contentUri?.toString() ?: file?.absolutePath.orEmpty()
}

data class VerifiedArtifactFile(
    val file: File?,
    val contentUri: Uri?,
    val displayName: String,
    val sizeBytes: Long,
    val sha256Hex: String,
    val verifiedAgainstCatalog: Boolean,
) {
    val locationId: String
        get() = contentUri?.toString() ?: file?.absolutePath.orEmpty()
}

interface RandomAccessSliceReader : Closeable {
    val sizeBytes: Long
    fun readSlice(offset: Long, length: Int): ByteArray
}

/**
 * Resumable streaming HTTP artifact downloader with:
 * - Automatic MirrorBits multi-mirror HTTPS failover
 * - User-selectable download folder (Android SAF OpenDocumentTree) OR default App Storage (os_cache)
 * - Mandatory SHA-256 verification (auto-deletes corrupt downloads)
 * - Per-OS & Clear-All cache management so previous downloads never bloat device storage
 */
object ArtifactDownloader {
    private const val PREFS_NAME = "otg_storage_prefs"
    private const val KEY_TREE_URI = "download_tree_uri"

    fun cacheDir(context: Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "os_cache").apply { mkdirs() }

    fun getCustomDownloadTreeUri(context: Context): Uri? {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_TREE_URI, null)
            ?.takeIf { it.isNotBlank() }
            ?: return null
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        val hasPerm = context.contentResolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission && it.isWritePermission
        }
        return if (hasPerm) uri else null
    }

    fun setCustomDownloadTreeUri(context: Context, treeUri: Uri?) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (treeUri == null) {
            prefs.edit().remove(KEY_TREE_URI).apply()
            return
        }
        runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(treeUri, flags)
        }
        prefs.edit().putString(KEY_TREE_URI, treeUri.toString()).apply()
    }

    fun downloadFolderLabel(context: Context): String {
        val tree = getCustomDownloadTreeUri(context) ?: return "App Storage (default)"
        val docId = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return "Custom Folder"
        return when {
            docId.startsWith("primary:") -> "Internal Storage/${docId.removePrefix("primary:").ifBlank { "" }}".trimEnd('/')
            docId.contains(":") -> {
                val vol = docId.substringBefore(":")
                val path = docId.substringAfter(":")
                if (path.isBlank()) "External ($vol)" else "External ($vol)/$path"
            }
            else -> docId
        }
    }

    fun freeStorageGb(context: Context): Double {
        val dir = cacheDir(context)
        val stat = StatFs(dir.absolutePath)
        return stat.availableBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
    }

    fun safeFilename(artifact: OsArtifact): String =
        artifact.filename.replace(Regex("[^a-zA-Z0-9._-]"), "_")

    fun cachedFileFor(context: Context, artifact: OsArtifact): File =
        File(cacheDir(context), safeFilename(artifact))

    private fun queryTreeChildren(context: Context, treeUri: Uri): List<Triple<Uri, String, Long>> {
        val out = mutableListOf<Triple<Uri, String, Long>>()
        runCatching {
            val parentDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
            val cols = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_SIZE,
            )
            context.contentResolver.query(childrenUri, cols, null, null, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                while (cursor.moveToNext()) {
                    val docId = if (idIdx >= 0) cursor.getString(idIdx) else null
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                    val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                    if (docId != null && name != null) {
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        out.add(Triple(docUri, name, size))
                    }
                }
            }
        }
        return out
    }

    fun findStoredArtifact(context: Context, artifact: OsArtifact): StoredArtifactRef? {
        val targetName = safeFilename(artifact)
        // Check user-selected SAF folder first
        getCustomDownloadTreeUri(context)?.let { tree ->
            queryTreeChildren(context, tree).firstOrNull { (_, name, size) ->
                name == targetName && size > 0L
            }?.let { (uri, name, size) ->
                return StoredArtifactRef(file = null, contentUri = uri, displayName = name, sizeBytes = size)
            }
        }
        // Fallback to default app cache folder
        val local = File(cacheDir(context), targetName)
        if (local.exists() && local.length() > 0L) {
            return StoredArtifactRef(file = local, contentUri = null, displayName = local.name, sizeBytes = local.length())
        }
        return null
    }

    fun findNewestCachedZip(context: Context): StoredArtifactRef? {
        getCustomDownloadTreeUri(context)?.let { tree ->
            queryTreeChildren(context, tree)
                .filter { (_, name, size) -> name.endsWith(".zip", ignoreCase = true) && size > 50_000_000L }
                .maxByOrNull { it.third }
                ?.let { (uri, name, size) ->
                    return StoredArtifactRef(file = null, contentUri = uri, displayName = name, sizeBytes = size)
                }
        }
        val local = cacheDir(context)
            .listFiles()
            ?.filter { it.isFile && it.name.endsWith(".zip", ignoreCase = true) && it.length() > 50_000_000L }
            ?.maxByOrNull { it.lastModified() }
            ?: return null
        return StoredArtifactRef(file = local, contentUri = null, displayName = local.name, sizeBytes = local.length())
    }

    fun cachedBytesForEntry(context: Context, entry: OsCatalogEntry): Long {
        var total = 0L
        entry.recoveryArtifact?.let { findStoredArtifact(context, it)?.let { ref -> total += ref.sizeBytes } }
        entry.additionalFlashArtifacts.forEach { art ->
            findStoredArtifact(context, art)?.let { ref -> total += ref.sizeBytes }
        }
        entry.otaZipArtifact?.takeIf { entry.tier != dev.muhibkarim.samsungotg.catalog.OsTier.STOCK_RECOVERY_ANCHOR }
            ?.let { findStoredArtifact(context, it)?.let { ref -> total += ref.sizeBytes } }
        return total
    }

    fun totalCachedBytes(context: Context): Long {
        var total = 0L
        cacheDir(context).listFiles()?.forEach { f ->
            if (f.isFile) total += f.length()
        }
        getCustomDownloadTreeUri(context)?.let { tree ->
            queryTreeChildren(context, tree).forEach { (_, name, size) ->
                val lower = name.lowercase()
                if (lower.endsWith(".img") || lower.endsWith(".zip") || lower.endsWith(".part")) {
                    total += size
                }
            }
        }
        return total
    }

    fun deleteEntryFiles(context: Context, entry: OsCatalogEntry): Long {
        val names = buildSet {
            entry.recoveryArtifact?.let {
                val n = safeFilename(it)
                add(n)
                add("$n.part")
            }
            entry.additionalFlashArtifacts.forEach { art ->
                val n = safeFilename(art)
                add(n)
                add("$n.part")
            }
            entry.otaZipArtifact?.takeIf { entry.tier != dev.muhibkarim.samsungotg.catalog.OsTier.STOCK_RECOVERY_ANCHOR }?.let {
                val n = safeFilename(it)
                add(n)
                add("$n.part")
            }
        }
        var freed = 0L
        names.forEach { n ->
            val f = File(cacheDir(context), n)
            if (f.exists()) {
                val len = f.length()
                if (f.delete()) freed += len
            }
        }
        getCustomDownloadTreeUri(context)?.let { tree ->
            queryTreeChildren(context, tree).forEach { (uri, name, size) ->
                if (name in names) {
                    if (runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }.getOrDefault(false)) {
                        freed += size
                    }
                }
            }
        }
        return freed
    }

    fun clearAllDownloads(context: Context): Long {
        var freed = 0L
        cacheDir(context).listFiles()?.forEach { f ->
            if (f.isFile) {
                val len = f.length()
                if (f.delete()) freed += len
            }
        }
        getCustomDownloadTreeUri(context)?.let { tree ->
            queryTreeChildren(context, tree).forEach { (uri, name, size) ->
                val lower = name.lowercase()
                if (lower.endsWith(".img") || lower.endsWith(".zip") || lower.endsWith(".part")) {
                    if (runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }.getOrDefault(false)) {
                        freed += size
                    }
                }
            }
        }
        return freed
    }

    suspend fun readAllBytes(context: Context, locationId: String): ByteArray = withContext(Dispatchers.IO) {
        if (locationId.startsWith("content://")) {
            val uri = Uri.parse(locationId)
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: error("Cannot open downloaded file in custom folder ($locationId)")
        } else {
            File(locationId).readBytes()
        }
    }

    fun openRandomAccessReader(context: Context, locationId: String): RandomAccessSliceReader {
        if (locationId.startsWith("content://")) {
            val uri = Uri.parse(locationId)
            val pfd: ParcelFileDescriptor = context.contentResolver.openFileDescriptor(uri, "r")
                ?: error("Cannot open OS package in custom folder ($locationId)")
            val fis = FileInputStream(pfd.fileDescriptor)
            val channel: FileChannel = fis.channel
            val totalSize = channel.size()
            return object : RandomAccessSliceReader {
                override val sizeBytes: Long = totalSize
                override fun readSlice(offset: Long, length: Int): ByteArray {
                    val buf = ByteArray(length)
                    val bb = ByteBuffer.wrap(buf)
                    var pos = offset
                    while (bb.hasRemaining()) {
                        val n = channel.read(bb, pos)
                        if (n <= 0) break
                        pos += n
                    }
                    return buf
                }
                override fun close() {
                    runCatching { channel.close() }
                    runCatching { fis.close() }
                    runCatching { pfd.close() }
                }
            }
        }
        val file = File(locationId)
        val raf = RandomAccessFile(file, "r")
        val totalSize = file.length()
        return object : RandomAccessSliceReader {
            override val sizeBytes: Long = totalSize
            override fun readSlice(offset: Long, length: Int): ByteArray {
                val buf = ByteArray(length)
                raf.seek(offset)
                raf.readFully(buf)
                return buf
            }
            override fun close() {
                runCatching { raf.close() }
            }
        }
    }

    suspend fun verifyStoredSha256(context: Context, ref: StoredArtifactRef, expectedSha256: String?): VerifiedArtifactFile? =
        withContext(Dispatchers.IO) {
            if (ref.sizeBytes <= 0L) return@withContext null
            val md = MessageDigest.getInstance("SHA-256")
            val stream = (
                if (ref.contentUri != null) {
                    context.contentResolver.openInputStream(ref.contentUri)
                } else if (ref.file != null && ref.file.exists()) {
                    FileInputStream(ref.file)
                } else {
                    null
                }
            ) ?: return@withContext null

            stream.use { fis ->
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
            VerifiedArtifactFile(
                file = ref.file,
                contentUri = ref.contentUri,
                displayName = ref.displayName,
                sizeBytes = ref.sizeBytes,
                sha256Hex = actual,
                verifiedAgainstCatalog = expectedSha256 != null,
            )
        }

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
            VerifiedArtifactFile(file, null, file.name, file.length(), actual, expectedSha256 != null)
        }

    private fun fetchMirrorList(url: String, filename: String): List<String> {
        if (!MirrorFailover.isMirrorBitsUrl(url)) return emptyList()
        return runCatching {
            val conn = (URL("$url?mirrorlist").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6_000
                readTimeout = 8_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "samsung-otg-flasher/0.3")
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
                setRequestProperty("User-Agent", "samsung-otg-flasher/0.3")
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
        // Check if already downloaded & SHA-256 verified in active/default folder
        findStoredArtifact(context, artifact)?.let { existing ->
            onProgress(DownloadProgress(artifact.filename, existing.sizeBytes, maxOf(existing.sizeBytes, artifact.sizeBytes), verifyingSha256 = true))
            verifyStoredSha256(context, existing, artifact.sha256Hex)?.let { return@withContext it }
            if (existing.contentUri != null) {
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, existing.contentUri) }
            } else {
                existing.file?.delete()
            }
        }

        val customTree = getCustomDownloadTreeUri(context)
        if (customTree != null) {
            return@withContext downloadIntoCustomTree(context, customTree, artifact, onMirrorLog, onProgress)
        }

        val target = cachedFileFor(context, artifact)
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
        verified.copy(file = target, displayName = target.name, sizeBytes = target.length())
    }

    private suspend fun downloadIntoCustomTree(
        context: Context,
        treeUri: Uri,
        artifact: OsArtifact,
        onMirrorLog: (String) -> Unit,
        onProgress: (DownloadProgress) -> Unit,
    ): VerifiedArtifactFile {
        val targetName = safeFilename(artifact)
        val parentDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)

        val mirrorUrls = fetchMirrorList(artifact.url, artifact.filename)
        val candidates = MirrorFailover.buildCandidateUrls(artifact.url, mirrorUrls).take(10)
        if (mirrorUrls.isNotEmpty()) {
            onMirrorLog("Found ${mirrorUrls.size} HTTPS mirrors for ${artifact.filename} (saving to custom folder).")
        }

        val failedHosts = mutableSetOf<String>()
        var lastError: Exception? = null

        for ((idx, candidateUrl) in candidates.withIndex()) {
            currentCoroutineContext().ensureActive()
            val candidateHost = MirrorFailover.extractHost(candidateUrl)
            if (candidateHost != null && candidateHost in failedHosts) continue

            // Clean any previous incomplete copy in custom folder before streaming
            queryTreeChildren(context, treeUri).filter { it.second == targetName }.forEach { (u, _, _) ->
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, u) }
            }
            var createdUri: Uri? = null
            var resolvedUrl = candidateUrl
            try {
                val (conn, finalUrl) = openFollowingRedirects(candidateUrl, 0L, failedHosts)
                resolvedUrl = finalUrl
                val activeHost = MirrorFailover.extractHost(finalUrl) ?: candidateHost
                try {
                    val code = conn.responseCode
                    if (code !in 200..299) error("HTTP $code from ${activeHost ?: finalUrl}")
                    val total = conn.contentLengthLong.takeIf { it > 0L } ?: artifact.sizeBytes
                    if (idx > 0 || activeHost != null) {
                        onMirrorLog("Downloading ${artifact.filename} -> custom folder from ${activeHost ?: finalUrl}...")
                    }
                    val docUri = DocumentsContract.createDocument(
                        context.contentResolver,
                        parentDocUri,
                        "application/octet-stream",
                        targetName,
                    ) ?: error("Could not create $targetName in chosen download folder.")
                    createdUri = docUri

                    val md = MessageDigest.getInstance("SHA-256")
                    var downloaded = 0L
                    var lastEmit = 0L
                    onProgress(DownloadProgress(artifact.filename, 0L, total, activeMirrorHost = activeHost))
                    conn.inputStream.use { input ->
                        (context.contentResolver.openOutputStream(docUri, "wt")
                            ?: error("Could not open output stream in chosen download folder.")).use { output ->
                            val buf = ByteArray(65536)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val n = input.read(buf)
                                if (n <= 0) break
                                output.write(buf, 0, n)
                                md.update(buf, 0, n)
                                downloaded += n
                                val now = System.currentTimeMillis()
                                if (now - lastEmit >= 200L || downloaded == total) {
                                    lastEmit = now
                                    onProgress(DownloadProgress(artifact.filename, downloaded, total, activeMirrorHost = activeHost))
                                }
                            }
                            output.flush()
                        }
                    }
                    val actualSha = md.digest().joinToString("") { "%02x".format(it) }
                    val expectedSha = artifact.sha256Hex
                    if (expectedSha != null && !actualSha.equals(expectedSha.trim(), ignoreCase = true)) {
                        runCatching { DocumentsContract.deleteDocument(context.contentResolver, docUri) }
                        error("SHA-256 verification FAILED for ${artifact.filename}! Corrupt file deleted.")
                    }
                    return VerifiedArtifactFile(
                        file = null,
                        contentUri = docUri,
                        displayName = targetName,
                        sizeBytes = downloaded,
                        sha256Hex = actualSha,
                        verifiedAgainstCatalog = artifact.sha256Hex != null,
                    )
                } finally {
                    conn.disconnect()
                }
            } catch (e: CancellationException) {
                createdUri?.let { runCatching { DocumentsContract.deleteDocument(context.contentResolver, it) } }
                throw e
            } catch (e: Exception) {
                createdUri?.let { runCatching { DocumentsContract.deleteDocument(context.contentResolver, it) } }
                lastError = e
                val badHost = MirrorFailover.extractHost(resolvedUrl) ?: candidateHost
                if (badHost != null && badHost != "mirrorbits.lineageos.org") {
                    failedHosts.add(badHost)
                }
                onMirrorLog("Mirror ${badHost ?: candidateUrl} failed (${e.message}) — trying next mirror...")
            }
        }
        error("All download mirrors failed for ${artifact.filename}: ${lastError?.message ?: "network error"}")
    }
}
