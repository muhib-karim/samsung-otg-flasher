package dev.muhibkarim.samsungotg.catalog

import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

data class AppReleaseInfo(
    val tagName: String,
    val versionName: String,
    val apkName: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
    val sha256Url: String?,
    val releaseNotes: String,
    val htmlUrl: String,
)

object AppUpdateChecker {
    const val DEFAULT_OWNER = "muhib-karim"
    const val DEFAULT_REPO = "samsung-otg-flasher"

    fun normalizeVersion(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V").substringBefore("-").substringBefore("+")

    fun parseVersionParts(raw: String): List<Int> =
        normalizeVersion(raw)
            .split(".")
            .map { part -> part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
            .ifEmpty { listOf(0) }

    fun isNewerVersion(current: String, latest: String): Boolean {
        val cur = parseVersionParts(current)
        val lat = parseVersionParts(latest)
        val maxLen = maxOf(cur.size, lat.size)
        for (i in 0 until maxLen) {
            val c = cur.getOrElse(i) { 0 }
            val l = lat.getOrElse(i) { 0 }
            if (l != c) return l > c
        }
        return false
    }

    fun parseSha256Text(raw: String): String? {
        val token = raw.trim().split(Regex("\\s+")).firstOrNull()?.lowercase() ?: return null
        return if (token.length == 64 && token.all { it in '0'..'9' || it in 'a'..'f' }) token else null
    }

    fun parseLatestReleaseJson(json: String): AppReleaseInfo? {
        val root = JsonParser.parseString(json).asJsonObject
        if (root.get("draft")?.asBoolean == true || root.get("prerelease")?.asBoolean == true) {
            return null
        }
        val tag = root.get("tag_name")?.asString?.trim().orEmpty()
        if (tag.isEmpty()) return null
        val htmlUrl = root.get("html_url")?.asString.orEmpty()
        val notes = root.get("body")?.asString.orEmpty()
        val assets = root.getAsJsonArray("assets") ?: return null

        var apkName: String? = null
        var apkUrl: String? = null
        var apkSize = 0L
        var shaUrl: String? = null

        for (el in assets) {
            val a = el.asJsonObject
            val name = a.get("name")?.asString.orEmpty()
            val url = a.get("browser_download_url")?.asString.orEmpty()
            if (url.isBlank() || !url.startsWith("https://")) continue
            when {
                name.endsWith(".apk", ignoreCase = true) -> {
                    apkName = name
                    apkUrl = url
                    apkSize = a.get("size")?.asLong ?: 0L
                }
                name.endsWith(".apk.sha256", ignoreCase = true) -> {
                    shaUrl = url
                }
            }
        }

        val finalName = apkName ?: return null
        val finalUrl = apkUrl ?: return null
        return AppReleaseInfo(
            tagName = tag,
            versionName = normalizeVersion(tag),
            apkName = finalName,
            apkUrl = finalUrl,
            apkSizeBytes = apkSize,
            sha256Url = shaUrl,
            releaseNotes = notes,
            htmlUrl = htmlUrl,
        )
    }

    suspend fun fetchLatestRelease(
        owner: String = DEFAULT_OWNER,
        repo: String = DEFAULT_REPO,
    ): AppReleaseInfo? = withContext(Dispatchers.IO) {
        val url = "https://api.github.com/repos/$owner/$repo/releases/latest"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 8_000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "SamsungOtgFlasher-Updater/1.0")
        }
        try {
            if (conn.responseCode !in 200..299) return@withContext null
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            parseLatestReleaseJson(body)
        } finally {
            conn.disconnect()
        }
    }

    suspend fun fetchExpectedSha256(sha256Url: String): String? = withContext(Dispatchers.IO) {
        require(sha256Url.startsWith("https://")) { "Checksum URL must use HTTPS" }
        val conn = (URL(sha256Url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 8_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "SamsungOtgFlasher-Updater/1.0")
        }
        try {
            if (conn.responseCode !in 200..299) return@withContext null
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            parseSha256Text(text)
        } finally {
            conn.disconnect()
        }
    }
}
