package dev.muhibkarim.samsungotg.app.download

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.StatFs
import android.provider.DocumentsContract
import dev.muhibkarim.samsungotg.app.BuildConfig
import dev.muhibkarim.samsungotg.catalog.MirrorFailover
import dev.muhibkarim.samsungotg.catalog.OsArtifact
import dev.muhibkarim.samsungotg.catalog.OsCatalogEntry
import dev.muhibkarim.samsungotg.catalog.OsTier
import dev.muhibkarim.samsungotg.loke.SamsungSafetyValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong

data class DownloadProgress(val filename: String, val bytesDownloaded: Long, val totalBytes: Long, val verifyingSha256: Boolean = false, val activeMirrorHost: String? = null)
data class StoredArtifactRef(val file: File? = null, val contentUri: Uri? = null, val displayName: String, val sizeBytes: Long) {
    val locationId: String get() = contentUri?.toString() ?: file?.absolutePath.orEmpty()
}
data class VerifiedArtifactFile(val file: File?, val contentUri: Uri?, val displayName: String, val sizeBytes: Long, val sha256Hex: String, val verifiedAgainstCatalog: Boolean) {
    val locationId: String get() = contentUri?.toString() ?: file?.absolutePath.orEmpty()
}
interface RandomAccessSliceReader : Closeable {
    val sizeBytes: Long
    fun readSlice(offset: Long, length: Int): ByteArray
}

object ArtifactDownloader {
    private const val PREFS_NAME = "otg_storage_prefs"
    private const val KEY_TREE_URI = "download_tree_uri"
    private val UA = "universal-android-flasher/${BuildConfig.VERSION_NAME}"

    fun cacheDir(context: Context): File = File(context.getExternalFilesDir(null) ?: context.filesDir, "os_cache").apply { mkdirs() }
    private val UNSAFE_FILENAME_REGEX = Regex("[^a-zA-Z0-9._-]")
    fun safeFilename(artifact: OsArtifact): String = artifact.filename.replace(UNSAFE_FILENAME_REGEX, "_")
    fun cachedFileFor(context: Context, artifact: OsArtifact): File = File(cacheDir(context), safeFilename(artifact))
    fun freeStorageGb(context: Context): Double = StatFs(cacheDir(context).absolutePath).availableBytes.toDouble() / 1_073_741_824.0

    fun getCustomDownloadTreeUri(context: Context): Uri? {
        val raw = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_TREE_URI, null)?.takeIf(String::isNotBlank) ?: return null
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        return uri.takeIf { context.contentResolver.persistedUriPermissions.any { p -> p.uri == uri && p.isReadPermission && p.isWritePermission } }
    }

    fun setCustomDownloadTreeUri(context: Context, treeUri: Uri?) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (treeUri == null) { prefs.edit().remove(KEY_TREE_URI).apply(); return }
        runCatching { context.contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        prefs.edit().putString(KEY_TREE_URI, treeUri.toString()).apply()
    }

    fun downloadFolderLabel(context: Context): String {
        val tree = getCustomDownloadTreeUri(context) ?: return "App Storage (default)"
        val docId = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull() ?: return "Custom Folder"
        return when {
            docId.startsWith("primary:") -> "Internal Storage/${docId.removePrefix("primary:")}".trimEnd('/')
            docId.contains(":") -> docId.substringBefore(":").let { v -> docId.substringAfter(":").let { p -> if (p.isBlank()) "External ($v)" else "External ($v)/$p" } }
            else -> docId
        }
    }

    private fun queryTreeChildren(context: Context, treeUri: Uri): List<Triple<Uri, String, Long>> = buildList {
        runCatching {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
            val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_SIZE)
            context.contentResolver.query(childrenUri, cols, null, null, null)?.use { c ->
                val iId = c.getColumnIndex(cols[0]); val iName = c.getColumnIndex(cols[1]); val iSize = c.getColumnIndex(cols[2])
                while (c.moveToNext()) {
                    val docId = if (iId >= 0) c.getString(iId) else null
                    val name = if (iName >= 0) c.getString(iName) else null
                    val size = if (iSize >= 0 && !c.isNull(iSize)) c.getLong(iSize) else 0L
                    if (docId != null && name != null) add(Triple(DocumentsContract.buildDocumentUriUsingTree(treeUri, docId), name, size))
                }
            }
        }
    }

    private fun entryArtifacts(entry: OsCatalogEntry): List<OsArtifact> = buildList {
        entry.recoveryArtifact?.let(::add)
        addAll(entry.additionalFlashArtifacts)
        entry.otaZipArtifact?.takeIf { entry.tier != OsTier.STOCK_RECOVERY_ANCHOR }?.let(::add)
    }

    private fun isArtifactFileName(name: String): Boolean = name.lowercase().let { it.endsWith(".img") || it.endsWith(".zip") || it.endsWith(".part") }

    fun findStoredArtifact(context: Context, artifact: OsArtifact): StoredArtifactRef? {
        val targetName = safeFilename(artifact)
        getCustomDownloadTreeUri(context)?.let { tree ->
            queryTreeChildren(context, tree).firstOrNull { (_, n, sz) -> n == targetName && sz > 0L }
                ?.let { (u, n, sz) -> return StoredArtifactRef(null, u, n, sz) }
        }
        val local = File(cacheDir(context), targetName)
        return if (local.exists() && local.length() > 0L) StoredArtifactRef(local, null, local.name, local.length()) else null
    }

    fun findNewestCachedZip(context: Context): StoredArtifactRef? {
        getCustomDownloadTreeUri(context)?.let { tree ->
            queryTreeChildren(context, tree).filter { (_, n, sz) -> n.endsWith(".zip", true) && sz > 50_000_000L }
                .maxByOrNull { it.third }?.let { (u, n, sz) -> return StoredArtifactRef(null, u, n, sz) }
        }
        return cacheDir(context).listFiles()?.filter { it.isFile && it.name.endsWith(".zip", true) && it.length() > 50_000_000L }
            ?.maxByOrNull { it.lastModified() }?.let { StoredArtifactRef(it, null, it.name, it.length()) }
    }

    fun cachedBytesForEntry(context: Context, entry: OsCatalogEntry): Long =
        entryArtifacts(entry).sumOf { findStoredArtifact(context, it)?.sizeBytes ?: 0L }

    fun totalCachedBytes(context: Context): Long {
        val localBytes = cacheDir(context).listFiles()?.filter(File::isFile)?.sumOf(File::length) ?: 0L
        val safBytes = getCustomDownloadTreeUri(context)?.let { queryTreeChildren(context, it).filter { (_, n, _) -> isArtifactFileName(n) }.sumOf { it.third } } ?: 0L
        return localBytes + safBytes
    }

    fun deleteEntryFiles(context: Context, entry: OsCatalogEntry): Long {
        val names = entryArtifacts(entry).flatMap { safeFilename(it).let { n -> listOf(n, "$n.part") } }.toSet()
        var freed = names.sumOf { n -> File(cacheDir(context), n).let { f -> if (f.exists()) f.length().takeIf { f.delete() } ?: 0L else 0L } }
        getCustomDownloadTreeUri(context)?.let { tree ->
            queryTreeChildren(context, tree).filter { it.second in names }.forEach { (u, _, sz) ->
                if (runCatching { DocumentsContract.deleteDocument(context.contentResolver, u) }.getOrDefault(false)) freed += sz
            }
        }
        return freed
    }

    fun clearAllDownloads(context: Context): Long {
        var freed = cacheDir(context).listFiles()?.filter(File::isFile)?.sumOf { f -> f.length().takeIf { f.delete() } ?: 0L } ?: 0L
        getCustomDownloadTreeUri(context)?.let { tree ->
            queryTreeChildren(context, tree).filter { (_, n, _) -> isArtifactFileName(n) }.forEach { (u, _, sz) ->
                if (runCatching { DocumentsContract.deleteDocument(context.contentResolver, u) }.getOrDefault(false)) freed += sz
            }
        }
        return freed
    }

    suspend fun readAllBytes(context: Context, locationId: String): ByteArray = withContext(Dispatchers.IO) {
        if (locationId.startsWith("content://")) {
            context.contentResolver.openInputStream(Uri.parse(locationId))?.use { it.readBytes() }
                ?: error("Cannot open downloaded file in custom folder ($locationId)")
        } else File(locationId).readBytes()
    }

    fun openRandomAccessReader(context: Context, locationId: String): RandomAccessSliceReader {
        if (locationId.startsWith("content://")) {
            val pfd = context.contentResolver.openFileDescriptor(Uri.parse(locationId), "r") ?: error("Cannot open OS package ($locationId)")
            var fis: FileInputStream? = null
            val ch: java.nio.channels.FileChannel
            val total: Long
            try {
                fis = FileInputStream(pfd.fileDescriptor)
                ch = fis.channel
                total = ch.size()
            } catch (t: Throwable) {
                runCatching { fis?.close() }
                runCatching { pfd.close() }
                throw t
            }
            return object : RandomAccessSliceReader {
                override val sizeBytes = total
                override fun readSlice(offset: Long, length: Int): ByteArray {
                    val buf = ByteArray(length); val bb = ByteBuffer.wrap(buf); var pos = offset
                    while (bb.hasRemaining()) { val n = ch.read(bb, pos); if (n <= 0) break; pos += n }
                    return buf
                }
                override fun close() { runCatching { ch.close() }; runCatching { fis?.close() }; runCatching { pfd.close() } }
            }
        }
        val file = File(locationId); val raf = RandomAccessFile(file, "r"); val ch = raf.channel; val total = file.length()
        return object : RandomAccessSliceReader {
            override val sizeBytes = total
            override fun readSlice(offset: Long, length: Int): ByteArray {
                val buf = ByteArray(length); val bb = ByteBuffer.wrap(buf); var pos = offset
                while (bb.hasRemaining()) { val n = ch.read(bb, pos); if (n <= 0) break; pos += n }
                return buf
            }
            override fun close() { runCatching { ch.close() }; runCatching { raf.close() } }
        }
    }

    private suspend fun hashStream(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256"); val buf = ByteArray(65536)
        input.use { s -> while (true) { currentCoroutineContext().ensureActive(); val n = s.read(buf); if (n <= 0) break; md.update(buf, 0, n) } }
        return SamsungSafetyValidator.toHexLower(md.digest())
    }

    suspend fun verifyStoredSha256(context: Context, ref: StoredArtifactRef, expectedSha256: String?): VerifiedArtifactFile? = withContext(Dispatchers.IO) {
        if (ref.sizeBytes <= 0L) return@withContext null
        val stream = (if (ref.contentUri != null) context.contentResolver.openInputStream(ref.contentUri) else ref.file?.takeIf(File::exists)?.let(::FileInputStream)) ?: return@withContext null
        val actual = hashStream(stream)
        if (expectedSha256 != null && !actual.equals(expectedSha256.trim(), true)) return@withContext null
        VerifiedArtifactFile(ref.file, ref.contentUri, ref.displayName, ref.sizeBytes, actual, expectedSha256 != null)
    }

    suspend fun verifyFileSha256(file: File, expectedSha256: String?): VerifiedArtifactFile? = withContext(Dispatchers.IO) {
        if (!file.exists() || file.length() <= 0L) return@withContext null
        val actual = hashStream(FileInputStream(file))
        if (expectedSha256 != null && !actual.equals(expectedSha256.trim(), true)) return@withContext null
        VerifiedArtifactFile(file, null, file.name, file.length(), actual, expectedSha256 != null)
    }

    private fun fetchMirrorList(url: String, filename: String): List<String> =
        if (!MirrorFailover.isMirrorBitsUrl(url)) emptyList() else runCatching {
            val conn = (URL("$url?mirrorlist").openConnection() as HttpURLConnection).apply {
                connectTimeout = 6_000; readTimeout = 8_000; instanceFollowRedirects = true; setRequestProperty("User-Agent", UA)
            }
            try { if (conn.responseCode in 200..299) MirrorFailover.parseMirrorBitsHtml(conn.inputStream.bufferedReader().use { it.readText() }, filename) else emptyList() }
            finally { conn.disconnect() }
        }.getOrDefault(emptyList())

    private fun openFollowingRedirects(startUrl: String, existingBytes: Long, failedHosts: MutableSet<String>): Pair<HttpURLConnection, String> {
        var cur = startUrl
        repeat(6) {
            val host = MirrorFailover.extractHost(cur)
            if (host != null && host in failedHosts) error("Skipping previously unreachable mirror $host")
            val conn = (URL(cur).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000; readTimeout = 25_000; instanceFollowRedirects = false; setRequestProperty("User-Agent", UA)
                if (existingBytes > 0L) setRequestProperty("Range", "bytes=$existingBytes-")
            }
            val code = try { conn.responseCode } catch (e: Exception) {
                conn.disconnect()
                if (host != null && host != "mirrorbits.lineageos.org") failedHosts.add(host)
                throw e
            }
            if (code in setOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location"); conn.disconnect()
                if (loc.isNullOrBlank()) error("Empty redirect from $cur")
                cur = URL(URL(cur), loc).toString()
                if (!cur.startsWith("https://")) error("Refusing non-HTTPS redirect to $cur")
            } else return conn to cur
        }
        error("Too many redirects for $startUrl")
    }

    private suspend fun tryParallelRangeDownload(
        urlStr: String,
        part: File,
        totalBytes: Long,
        filename: String,
        host: String?,
        onProgress: (DownloadProgress) -> Unit,
    ): Boolean = coroutineScope {
        val streams = 4
        val chunkSpan = (totalBytes + streams - 1L) / streams
        val downloaded = AtomicLong(0L)
        val lastEmit = AtomicLong(0L)
        RandomAccessFile(part, "rw").use { raf ->
            raf.setLength(totalBytes)
            val channel = raf.channel
            try {
                (0 until streams).map { idx ->
                    val rangeStart = idx * chunkSpan
                    val rangeEnd = minOf(totalBytes - 1L, rangeStart + chunkSpan - 1L)
                    async(Dispatchers.IO) {
                        if (rangeStart > rangeEnd) return@async
                        if (!urlStr.startsWith("https://")) error("Refusing non-HTTPS parallel Range URL")
                        val c = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                            connectTimeout = 8_000; readTimeout = 25_000; instanceFollowRedirects = false
                            setRequestProperty("User-Agent", UA)
                            setRequestProperty("Range", "bytes=$rangeStart-$rangeEnd")
                        }
                        try {
                            if (c.responseCode != 206) error("Mirror refused parallel Range HTTP ${c.responseCode}")
                            val buf = ByteArray(131072)
                            var writePos = rangeStart
                            c.inputStream.use { inp ->
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val n = inp.read(buf); if (n <= 0) break
                                    val bb = ByteBuffer.wrap(buf, 0, n)
                                    while (bb.hasRemaining()) writePos += channel.write(bb, writePos)
                                    val cur = downloaded.addAndGet(n.toLong())
                                    val now = System.currentTimeMillis()
                                    val prev = lastEmit.get()
                                    if (now - prev >= 150L && lastEmit.compareAndSet(prev, now)) {
                                        onProgress(DownloadProgress(filename, cur, totalBytes, activeMirrorHost = host))
                                    }
                                }
                            }
                            if (writePos != rangeEnd + 1L) error("Truncated parallel Range segment: expected ${rangeEnd + 1L}, wrote $writePos")
                        } finally { c.disconnect() }
                    }
                }.awaitAll()
                channel.force(false)
                onProgress(DownloadProgress(filename, totalBytes, totalBytes, activeMirrorHost = host))
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }
    }

    private suspend fun copyStream(input: InputStream, output: OutputStream, startBytes: Long, total: Long, filename: String, host: String?, md: MessageDigest?, onProgress: (DownloadProgress) -> Unit): Long {
        val buf = ByteArray(131072); var done = startBytes; var lastEmit = 0L
        onProgress(DownloadProgress(filename, done, total, activeMirrorHost = host))
        while (true) {
            currentCoroutineContext().ensureActive()
            val n = input.read(buf); if (n <= 0) break
            output.write(buf, 0, n); md?.update(buf, 0, n); done += n
            val now = System.currentTimeMillis()
            if (now - lastEmit >= 200L || done == total) { lastEmit = now; onProgress(DownloadProgress(filename, done, total, activeMirrorHost = host)) }
        }
        output.flush()
        return done
    }

    suspend fun downloadAndVerify(context: Context, artifact: OsArtifact, onMirrorLog: (String) -> Unit = {}, onProgress: (DownloadProgress) -> Unit): VerifiedArtifactFile = withContext(Dispatchers.IO) {
        findStoredArtifact(context, artifact)?.let { existing ->
            onProgress(DownloadProgress(artifact.filename, existing.sizeBytes, maxOf(existing.sizeBytes, artifact.sizeBytes), verifyingSha256 = true))
            verifyStoredSha256(context, existing, artifact.sha256Hex)?.let { return@withContext it }
            if (existing.contentUri != null) runCatching { DocumentsContract.deleteDocument(context.contentResolver, existing.contentUri) } else existing.file?.delete()
        }

        val customTree = getCustomDownloadTreeUri(context)
        val targetName = safeFilename(artifact)
        val target = cachedFileFor(context, artifact)
        val part = File(target.parentFile, "$targetName.part")
        val mirrors = fetchMirrorList(artifact.url, artifact.filename)
        val candidates = MirrorFailover.buildCandidateUrls(artifact.url, mirrors).take(10)
        if (mirrors.isNotEmpty()) onMirrorLog("Found ${mirrors.size} HTTPS mirrors for ${artifact.filename} (auto-failover enabled).")

        val failedHosts = mutableSetOf<String>(); var lastErr: Exception? = null
        for ((idx, candUrl) in candidates.withIndex()) {
            currentCoroutineContext().ensureActive()
            val candHost = MirrorFailover.extractHost(candUrl)
            if (candHost != null && candHost in failedHosts) continue
            var resolvedUrl = candUrl; var createdSafUri: Uri? = null
            try {
                val existingBytes = if (customTree == null && part.exists()) part.length() else 0L
                val (conn, finalUrl) = openFollowingRedirects(candUrl, existingBytes, failedHosts)
                resolvedUrl = finalUrl
                val host = MirrorFailover.extractHost(finalUrl) ?: candHost
                try {
                    val code = conn.responseCode
                    val append = customTree == null && code == 206 && existingBytes > 0L
                    if (customTree == null && !append && part.exists()) part.delete()
                    if (code !in if (customTree == null) setOf(200, 206) else (200..299).toSet()) error("HTTP $code from ${host ?: finalUrl}")
                    val startAt = if (append) existingBytes else 0L
                    val cl = conn.contentLengthLong
                    val total = when { append && cl > 0 -> startAt + cl; cl > 0 -> cl; else -> artifact.sizeBytes }
                    if (idx > 0 || host != null) onMirrorLog("Downloading ${artifact.filename} from ${host ?: finalUrl}...")

                    if (customTree != null) {
                        queryTreeChildren(context, customTree).filter { it.second == targetName }.forEach { (u, _, _) -> runCatching { DocumentsContract.deleteDocument(context.contentResolver, u) } }
                        val parentUri = DocumentsContract.buildDocumentUriUsingTree(customTree, DocumentsContract.getTreeDocumentId(customTree))
                        val docUri = DocumentsContract.createDocument(context.contentResolver, parentUri, "application/octet-stream", targetName) ?: error("Could not create $targetName in chosen folder.")
                        createdSafUri = docUri
                        val md = MessageDigest.getInstance("SHA-256")
                        val bytes = conn.inputStream.use { inp ->
                            (context.contentResolver.openOutputStream(docUri, "wt") ?: error("Cannot write to chosen folder.")).use { out ->
                                copyStream(inp, out, 0L, total, artifact.filename, host, md, onProgress)
                            }
                        }
                        val sha = SamsungSafetyValidator.toHexLower(md.digest())
                        val expectedSha = artifact.sha256Hex
                        if (expectedSha != null && !sha.equals(expectedSha.trim(), true)) {
                            runCatching { DocumentsContract.deleteDocument(context.contentResolver, docUri) }
                            error("SHA-256 verification FAILED for ${artifact.filename}! Corrupt file deleted.")
                        }
                        return@withContext VerifiedArtifactFile(null, docUri, targetName, bytes, sha, expectedSha != null)
                    } else {
                        val acceptRanges = conn.getHeaderField("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
                        val canParallel = !append && acceptRanges && total >= 16L * 1024L * 1024L && code == 200
                        var inlineSha: String? = null
                        if (canParallel) {
                            conn.disconnect()
                            onMirrorLog("Turbo 4-stream parallel Range download active for ${artifact.filename} (${host ?: finalUrl})...")
                            if (!tryParallelRangeDownload(finalUrl, part, total, artifact.filename, host, onProgress)) {
                                part.delete()
                                val (retryConn, _) = openFollowingRedirects(finalUrl, 0L, failedHosts)
                                try {
                                    val md = MessageDigest.getInstance("SHA-256")
                                    retryConn.inputStream.use { inp ->
                                        FileOutputStream(part, false).use { out ->
                                            copyStream(inp, out, 0L, total, artifact.filename, host, md, onProgress)
                                            out.fd.sync()
                                        }
                                    }
                                    inlineSha = SamsungSafetyValidator.toHexLower(md.digest())
                                } finally { retryConn.disconnect() }
                            }
                        } else {
                            // Single-pass inline SHA-256 on fresh downloads eliminates a full 1.2 GB post-download re-read!
                            val md = if (!append) MessageDigest.getInstance("SHA-256") else null
                            conn.inputStream.use { inp ->
                                FileOutputStream(part, append).use { out ->
                                    copyStream(inp, out, startAt, total, artifact.filename, host, md, onProgress)
                                    out.fd.sync()
                                }
                            }
                            if (md != null) inlineSha = SamsungSafetyValidator.toHexLower(md.digest())
                        }
                        val expectedSha = artifact.sha256Hex
                        val verified = if (inlineSha != null) {
                            if (expectedSha != null && !inlineSha.equals(expectedSha.trim(), true)) {
                                part.delete(); error("SHA-256 verification FAILED for ${artifact.filename}! Corrupt download deleted.")
                            }
                            VerifiedArtifactFile(part, null, part.name, part.length(), inlineSha, expectedSha != null)
                        } else {
                            onProgress(DownloadProgress(artifact.filename, part.length(), maxOf(part.length(), artifact.sizeBytes), verifyingSha256 = true))
                            verifyFileSha256(part, expectedSha) ?: run { part.delete(); error("SHA-256 verification FAILED for ${artifact.filename}! Corrupt download deleted.") }
                        }
                        if (target.exists()) target.delete()
                        check(part.renameTo(target)) { "Failed to finalize verified artifact ${target.name}" }
                        return@withContext verified.copy(file = target, displayName = target.name, sizeBytes = target.length())
                    }
                } finally { conn.disconnect() }
            } catch (e: CancellationException) {
                createdSafUri?.let { runCatching { DocumentsContract.deleteDocument(context.contentResolver, it) } }
                throw e
            } catch (e: Exception) {
                createdSafUri?.let { runCatching { DocumentsContract.deleteDocument(context.contentResolver, it) } }
                lastErr = e
                val bad = MirrorFailover.extractHost(resolvedUrl) ?: candHost
                if (bad != null && bad != "mirrorbits.lineageos.org") failedHosts.add(bad)
                onMirrorLog("Mirror ${bad ?: candUrl} failed (${e.message}) — trying next mirror...")
            }
        }
        error("All download mirrors failed for ${artifact.filename}: ${lastErr?.message ?: "network error"}")
    }
}
