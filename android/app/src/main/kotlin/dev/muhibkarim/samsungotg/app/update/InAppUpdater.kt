package dev.muhibkarim.samsungotg.app.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import dev.muhibkarim.samsungotg.app.BuildConfig
import dev.muhibkarim.samsungotg.catalog.AppReleaseInfo
import dev.muhibkarim.samsungotg.catalog.AppUpdateChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class UpdateDownloadProgress(val bytesDownloaded: Long, val totalBytes: Long, val verifying: Boolean = false)

object InAppUpdater {
    suspend fun downloadAndVerifyApk(context: Context, release: AppReleaseInfo, onProgress: (UpdateDownloadProgress) -> Unit): File = withContext(Dispatchers.IO) {
        require(release.apkUrl.startsWith("https://")) { "Update APK URL must use HTTPS" }
        val expectedSha = release.sha256Url?.let { runCatching { AppUpdateChecker.fetchExpectedSha256(it) }.getOrNull() }
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.filter { it.name != release.apkName }?.forEach { runCatching { it.delete() } }
        val target = File(dir, release.apkName); val part = File(dir, "${release.apkName}.part").apply { delete() }

        val conn = (URL(release.apkUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 30_000; instanceFollowRedirects = true
            setRequestProperty("User-Agent", "UniversalAndroidFlasher-Updater/${BuildConfig.VERSION_NAME}")
        }
        try {
            if (conn.responseCode !in 200..299) error("Update download failed (HTTP ${conn.responseCode})")
            val total = conn.contentLengthLong.takeIf { it > 0L } ?: release.apkSizeBytes.coerceAtLeast(1L)
            val md = MessageDigest.getInstance("SHA-256")
            var done = 0L; var lastEmit = 0L
            conn.inputStream.use { inp ->
                FileOutputStream(part).use { out ->
                    val buf = ByteArray(65536)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = inp.read(buf); if (n <= 0) break
                        out.write(buf, 0, n); md.update(buf, 0, n); done += n
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 120L || done >= total) { lastEmit = now; onProgress(UpdateDownloadProgress(done, maxOf(total, done))) }
                    }
                    out.flush()
                }
            }
            onProgress(UpdateDownloadProgress(done, maxOf(total, done), verifying = true))
            val actual = md.digest().joinToString("") { "%02x".format(it) }
            if (expectedSha != null && !actual.equals(expectedSha, true)) { part.delete(); error("Update APK SHA-256 verification failed! Corrupt file deleted.") }
            if (target.exists()) target.delete()
            check(part.renameTo(target)) { "Failed to stage verified update APK" }
            target
        } finally { conn.disconnect() }
    }

    fun canRequestPackageInstalls(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    fun openInstallUnknownAppsSettings(context: Context) {
        context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun launchInstaller(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
