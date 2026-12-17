package dev.muhibkarim.samsungotg.catalog

import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

data class AppReleaseInfo(
    val tagName: String, val versionName: String, val apkName: String, val apkUrl: String,
    val apkSizeBytes: Long, val sha256Url: String?, val releaseNotes: String, val htmlUrl: String,
)

object AppUpdateChecker {
    const val DEFAULT_OWNER = "muhib-karim"
    const val DEFAULT_REPO = "universal-android-flasher"
    const val CLIENT_VERSION = "2.2.2"

    fun normalizeVersion(raw: String): String = raw.trim().removePrefix("v").removePrefix("V").substringBefore("-").substringBefore("+")
    fun parseVersionParts(raw: String): List<Int> = normalizeVersion(raw).split(".").map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }.ifEmpty { listOf(0) }

    fun isNewerVersion(current: String, latest: String): Boolean {
        val c = parseVersionParts(current); val l = parseVersionParts(latest)
        for (i in 0 until maxOf(c.size, l.size)) {
            val cv = c.getOrElse(i) { 0 }; val lv = l.getOrElse(i) { 0 }
            if (lv != cv) return lv > cv
        }
        return false
    }

    fun parseSha256Text(raw: String): String? = OsCatalogParsers.parseSha256SumText(raw)

    fun parseLatestReleaseJson(json: String): AppReleaseInfo? {
        val root = JsonParser.parseString(json).asJsonObject
        if (root.get("draft")?.asBoolean == true || root.get("prerelease")?.asBoolean == true) return null
        val tag = root.get("tag_name")?.asString?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val assets = root.getAsJsonArray("assets") ?: return null
        var apkName: String? = null; var apkUrl: String? = null; var apkSize = 0L; var shaUrl: String? = null
        for (el in assets) {
            val a = el.asJsonObject
            val name = a.get("name")?.asString.orEmpty()
            val url = a.get("browser_download_url")?.asString.orEmpty()
            if (!url.startsWith("https://")) continue
            when {
                name.endsWith(".apk", true) -> { apkName = name; apkUrl = url; apkSize = a.get("size")?.asLong ?: 0L }
                name.endsWith(".apk.sha256", true) -> shaUrl = url
            }
        }
        return if (apkName != null && apkUrl != null) {
            AppReleaseInfo(tag, normalizeVersion(tag), apkName, apkUrl, apkSize, shaUrl, root.get("body")?.asString.orEmpty(), root.get("html_url")?.asString.orEmpty())
        } else null
    }

    private suspend fun httpsGet(url: String, accept: String? = null): String? = withContext(Dispatchers.IO) {
        require(url.startsWith("https://")) { "URL must use HTTPS" }
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000; readTimeout = 8_000; instanceFollowRedirects = true
            setRequestProperty("User-Agent", "UniversalAndroidFlasher-Updater/$CLIENT_VERSION")
            if (accept != null) setRequestProperty("Accept", accept)
        }
        try {
            if (conn.responseCode !in 200..299) null else conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally { conn.disconnect() }
    }

    suspend fun fetchLatestRelease(owner: String = DEFAULT_OWNER, repo: String = DEFAULT_REPO): AppReleaseInfo? =
        httpsGet("https://api.github.com/repos/$owner/$repo/releases/latest", "application/vnd.github+json")?.let(::parseLatestReleaseJson)

    suspend fun fetchExpectedSha256(sha256Url: String): String? = httpsGet(sha256Url)?.let(::parseSha256Text)
}
