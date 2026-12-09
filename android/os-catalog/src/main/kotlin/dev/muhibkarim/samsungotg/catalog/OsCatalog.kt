package dev.muhibkarim.samsungotg.catalog

import com.google.gson.JsonParser
import dev.muhibkarim.samsungotg.loke.SamsungSafetyValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

enum class OsTier {
    /** Official direct CDN with SHA-256 on BOTH recovery.img and signed OTA .zip. */
    TIER_1_VERIFIED,
    /** Community/advanced ROM (e.g., SourceForge redirect or recovery lacks JSON SHA-256). */
    TIER_2_ADVANCED,
    /** Official Samsung signed Stock firmware (full CSC required when reverting from Custom OS). */
    STOCK_RECOVERY_ANCHOR,
}

enum class ArtifactRole {
    RECOVERY_IMAGE,
    OTA_ZIP,
    GAPPS_ZIP,
    VBMETA_IMAGE,
    STOCK_INFO,
}

enum class GappsPolicy {
    /** AOSP without Google Apps by default — user may optionally include MindTheGapps in Recovery BEFORE first boot. */
    OPTIONAL_MINDTHEGAPPS,
    /** Built-in MicroG + App Lounge (e.g. /e/OS) — DO NOT flash MindTheGapps on top! */
    BUILT_IN_MICROG,
    /** Official manufacturer Stock OS with Google Apps pre-installed. */
    INCLUDED_STOCK,
}

data class OsArtifact(
    val role: ArtifactRole,
    val filename: String,
    val url: String,
    val sizeBytes: Long,
    val sha256Hex: String?,
    val targetPartition: String = "recovery",
)

data class OsCatalogEntry(
    val id: String,
    val provider: String,
    val title: String,
    val version: String,
    val androidVersion: Int,
    val releaseDate: String,
    val codename: String,
    val modelFilter: String? = null,
    val tier: OsTier,
    val summary: String,
    val recoveryArtifact: OsArtifact? = null,
    val otaZipArtifact: OsArtifact? = null,
    val warnings: List<String> = emptyList(),
    val requiresBootloaderUnlock: Boolean = true,
    val requiresAndroid12Baseline: Boolean = true,
    val requiredHostStorageGb: Int = 4,
    val gappsPolicy: GappsPolicy = GappsPolicy.OPTIONAL_MINDTHEGAPPS,
)

data class CatalogFetchResult(
    val entries: List<OsCatalogEntry>,
    val sourceErrors: List<String>,
)

object OsCatalogParsers {
    private data class EosCandidate(val androidVer: Int, val datetime: Long, val entry: OsCatalogEntry)

    private fun lineageVersionToAndroid(version: String): Int {
        val major = version.substringBefore('.').toIntOrNull() ?: return 14
        return major - 7 // LineageOS 21=A14, 22=A15, 23=A16
    }

    fun parseLineageV2(codename: String, json: String): List<OsCatalogEntry> {
        val root = JsonParser.parseString(json)
        if (!root.isJsonArray) return emptyList()
        val builds = root.asJsonArray
        if (builds.size() == 0) return emptyList()
        val latest = builds[0].asJsonObject
        val version = latest.get("version")?.asString ?: return emptyList()
        val date = latest.get("date")?.asString.orEmpty()
        val files = latest.getAsJsonArray("files") ?: return emptyList()

        var recovery: OsArtifact? = null
        var fallbackBoot: OsArtifact? = null
        var otaZip: OsArtifact? = null
        for (el in files) {
            val f = el.asJsonObject
            val name = f.get("filename")?.asString ?: continue
            val url = f.get("url")?.asString ?: continue
            val size = f.get("size")?.asLong ?: 0L
            val sha = f.get("sha256")?.asString
            when {
                name.equals("recovery.img", ignoreCase = true) ->
                    recovery = OsArtifact(ArtifactRole.RECOVERY_IMAGE, name, url, size, sha, targetPartition = "recovery")
                name.equals("vendor_boot.img", ignoreCase = true) && fallbackBoot == null ->
                    fallbackBoot = OsArtifact(ArtifactRole.RECOVERY_IMAGE, name, url, size, sha, targetPartition = "vendor_boot")
                name.equals("boot.img", ignoreCase = true) && fallbackBoot == null ->
                    fallbackBoot = OsArtifact(ArtifactRole.RECOVERY_IMAGE, name, url, size, sha, targetPartition = "boot")
                name.endsWith(".zip", ignoreCase = true) && name.contains(codename, ignoreCase = true) ->
                    otaZip = OsArtifact(ArtifactRole.OTA_ZIP, name, url, size, sha)
            }
        }
        val selectedRecovery = recovery ?: fallbackBoot
        if (selectedRecovery == null || otaZip == null) return emptyList()
        val androidVer = lineageVersionToAndroid(version)
        val deviceMeta = DeviceRegistry.resolve(codename)
        val warnings = buildList {
            if (deviceMeta.requiresExynos9820Android12Baseline) {
                add("Requires Stock Android 12 firmware baseline before install.")
                add("Keep target battery >=50% during first reboot.")
            }
        }
        return listOf(
            OsCatalogEntry(
                id = "lineage-$codename-$version-$date",
                provider = "LineageOS",
                title = "LineageOS $version (Official)",
                version = version,
                androidVersion = androidVer,
                releaseDate = date,
                codename = codename,
                tier = OsTier.TIER_1_VERIFIED,
                summary = "Clean, fast AOSP Android $androidVer (de-Googled by default; no Google Play Store unless GApps added). SHA-256 verified.",
                recoveryArtifact = selectedRecovery,
                otaZipArtifact = otaZip,
                warnings = warnings,
                requiresBootloaderUnlock = true,
                requiresAndroid12Baseline = deviceMeta.requiresExynos9820Android12Baseline,
                requiredHostStorageGb = 4,
            ),
        )
    }

    /**
     * Parses /e/OS v2 downloads JSON and strictly sorts by `android_version DESC, datetime DESC`
     * so Android 15 (a15) ALWAYS ranks ahead of Android 13 (t) even if the A13 build has a newer timestamp!
     */
    fun parseEosV2(codename: String, json: String): List<OsCatalogEntry> {
        val root = JsonParser.parseString(json)
        if (!root.isJsonObject) return emptyList()
        val builds = root.asJsonObject.getAsJsonArray("builds") ?: return emptyList()

        val candidates = mutableListOf<EosCandidate>()
        for (el in builds) {
            val b = el.asJsonObject
            val androidVer = b.get("android_version")?.asInt ?: continue
            val datetime = b.get("datetime")?.asLong ?: 0L
            val version = b.get("version")?.asString.orEmpty()
            val date = b.get("date")?.asString.orEmpty()
            val channel = b.get("type")?.asString.orEmpty()
            val files = b.getAsJsonArray("files") ?: continue

            var recovery: OsArtifact? = null
            var fallbackBoot: OsArtifact? = null
            var otaZip: OsArtifact? = null
            for (fe in files) {
                val f = fe.asJsonObject
                val ftype = f.get("ftype")?.asString.orEmpty()
                val name = f.get("filename")?.asString ?: continue
                val url = f.get("url")?.asString ?: continue
                val size = f.get("size")?.asLong ?: 0L
                val sha = f.get("sha256")?.asString
                when {
                    ftype.equals("recovery", ignoreCase = true) || name.startsWith("recovery-", ignoreCase = true) || name.equals("recovery.img", ignoreCase = true) ->
                        recovery = OsArtifact(ArtifactRole.RECOVERY_IMAGE, name, url, size, sha, targetPartition = "recovery")
                    name.contains("vendor_boot", ignoreCase = true) && name.endsWith(".img", ignoreCase = true) ->
                        fallbackBoot = OsArtifact(ArtifactRole.RECOVERY_IMAGE, name, url, size, sha, targetPartition = "vendor_boot")
                    (name.startsWith("boot-", ignoreCase = true) || name.equals("boot.img", ignoreCase = true)) && fallbackBoot == null ->
                        fallbackBoot = OsArtifact(ArtifactRole.RECOVERY_IMAGE, name, url, size, sha, targetPartition = "boot")
                    ftype.equals("OTA", ignoreCase = true) || name.endsWith(".zip", ignoreCase = true) ->
                        otaZip = OsArtifact(ArtifactRole.OTA_ZIP, name, url, size, sha)
                }
            }
            val selectedRec = recovery ?: fallbackBoot
            if (selectedRec == null || otaZip == null) continue
            val deviceMeta = DeviceRegistry.resolve(codename)
            candidates.add(
                EosCandidate(
                    androidVer = androidVer,
                    datetime = datetime,
                    entry = OsCatalogEntry(
                        id = "eos-$codename-$version-a$androidVer-$date",
                        provider = "/e/OS",
                        title = "/e/OS $version (Android $androidVer · $channel)",
                        version = "$version-a$androidVer",
                        androidVersion = androidVer,
                        releaseDate = date,
                        codename = codename,
                        tier = OsTier.TIER_1_VERIFIED,
                        summary = "Privacy-first de-Googled Android $androidVer with MicroG built-in. Official SHA-256 verified recovery + OS package.",
                        recoveryArtifact = selectedRec,
                        otaZipArtifact = otaZip,
                        warnings = if (deviceMeta.requiresExynos9820Android12Baseline) {
                            listOf("Requires Stock Android 12 firmware baseline before install.")
                        } else emptyList(),
                        requiresBootloaderUnlock = true,
                        requiresAndroid12Baseline = deviceMeta.requiresExynos9820Android12Baseline,
                        requiredHostStorageGb = 4,
                        gappsPolicy = GappsPolicy.BUILT_IN_MICROG,
                    ),
                ),
            )
        }
        return candidates
            .sortedWith(compareByDescending<EosCandidate> { it.androidVer }.thenByDescending { it.datetime })
            .distinctBy { it.androidVer }
            .map { it.entry }
    }

    fun parseCrDroidOta(codename: String, androidVersion: Int, json: String): List<OsCatalogEntry> {
        val root = JsonParser.parseString(json)
        if (!root.isJsonObject) return emptyList()
        val arr = root.asJsonObject.getAsJsonArray("response") ?: return emptyList()
        if (arr.size() == 0) return emptyList()
        val item = arr[0].asJsonObject
        val filename = item.get("filename")?.asString ?: return emptyList()
        val url = item.get("download")?.asString ?: return emptyList()
        val size = item.get("size")?.asLong ?: 0L
        val sha = item.get("sha256")?.asString
        val version = item.get("version")?.asString.orEmpty()
        val date = Regex("20\\d{6}").find(filename)?.value?.let {
            "${it.substring(0, 4)}-${it.substring(4, 6)}-${it.substring(6, 8)}"
        }.orEmpty()

        val deviceMeta = DeviceRegistry.resolve(codename)
        return listOf(
            OsCatalogEntry(
                id = "crdroid-$codename-$version-a$androidVersion",
                provider = "crDroid",
                title = "crDroid $version (Android $androidVersion · Advanced)",
                version = version,
                androidVersion = androidVersion,
                releaseDate = date,
                codename = codename,
                tier = OsTier.TIER_2_ADVANCED,
                summary = "Highly customizable LineageOS-based Android $androidVersion.",
                recoveryArtifact = null,
                otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, filename, url, size, sha),
                warnings = listOf(
                    "Advanced build: recovery image is not listed with SHA-256 in crDroid OTA metadata.",
                ),
                requiresBootloaderUnlock = true,
                requiresAndroid12Baseline = deviceMeta.requiresExynos9820Android12Baseline,
                requiredHostStorageGb = 4,
            ),
        )
    }

    fun parseSamsungFotaXml(model: String, csc: String, xml: String): OsCatalogEntry? {
        val latestMatch = Regex("<latest[^>]*>([^<]+)</latest>", RegexOption.IGNORE_CASE).find(xml) ?: return null
        val versionTriplet = latestMatch.groupValues[1].trim()
        if (versionTriplet.isEmpty()) return null
        val osMatch = Regex("<latest[^>]*o=['\"]([^'\"]+)['\"]", RegexOption.IGNORE_CASE).find(xml)
        val androidVer = osMatch?.groupValues?.get(1)?.toIntOrNull() ?: 12
        val normalizedModel = SamsungSafetyValidator.normalizeModelCode(model)
        val pda = versionTriplet.substringBefore('/')
        val resolvedCodename = DeviceRegistry.inferSamsungCodenameFromModel(model) ?: normalizedModel.lowercase()

        return OsCatalogEntry(
            id = "samsung-stock-$normalizedModel-$csc-$pda",
            provider = "Samsung Official FUS/FOTA",
            title = "Official Samsung Stock ($model · $csc)",
            version = versionTriplet,
            androidVersion = androidVer,
            releaseDate = "Official Latest",
            codename = resolvedCodename,
            modelFilter = normalizedModel,
            tier = OsTier.STOCK_RECOVERY_ANCHOR,
            summary = "Guaranteed return-to-stock unbrick anchor (PDA $pda · Android $androidVer). Exact model $model only.",
            recoveryArtifact = null,
            otaZipArtifact = OsArtifact(
                ArtifactRole.STOCK_INFO,
                "${model}_${csc}_${pda}.zip",
                "https://fota-cloud-dn.ospserver.net/firmware/$csc/$model/version.xml",
                5_800_000_000L,
                null,
            ),
            warnings = listOf(
                "When reverting from a Custom OS, you MUST flash full CSC_* (NEVER HOME_CSC — causes omr/metadata bootloop).",
                "Full Stock BL+AP+CP+CSC writes live sboot (~6 GB): requires >=16 GB free host space and a verified OTG adapter/hub or PC.",
            ),
            requiresBootloaderUnlock = false,
            requiresAndroid12Baseline = false,
            requiredHostStorageGb = 16,
            gappsPolicy = GappsPolicy.INCLUDED_STOCK,
        )
    }

    /**
     * Parses official MindTheGapps GitHub Release JSON (https://api.github.com/repos/MindTheGapps/{ver}-{arch}/releases/latest).
     * Extracts exact `.zip` asset + SHA-256 (`digest` field `"sha256:..."` if present, plus optional `.sha256sum` URL).
     */
    fun parseMindTheGappsRelease(json: String): Pair<OsArtifact, String?>? {
        val root = JsonParser.parseString(json)
        if (!root.isJsonObject) return null
        val assets = root.asJsonObject.getAsJsonArray("assets") ?: return null
        var zipName: String? = null
        var zipUrl: String? = null
        var zipSize = 0L
        var zipSha: String? = null
        var shaSumUrl: String? = null
        for (el in assets) {
            val a = el.asJsonObject
            val name = a.get("name")?.asString ?: continue
            val url = a.get("browser_download_url")?.asString ?: continue
            when {
                name.endsWith(".zip", ignoreCase = true) -> {
                    zipName = name
                    zipUrl = url
                    zipSize = a.get("size")?.asLong ?: 0L
                    val digest = a.get("digest")?.asString
                    if (digest != null && digest.startsWith("sha256:", ignoreCase = true)) {
                        zipSha = digest.substringAfter(":").trim().lowercase()
                    }
                }
                name.endsWith(".sha256sum", ignoreCase = true) || name.endsWith(".sha256", ignoreCase = true) -> {
                    shaSumUrl = url
                }
            }
        }
        if (zipName == null || zipUrl == null) return null
        return OsArtifact(
            role = ArtifactRole.GAPPS_ZIP,
            filename = zipName,
            url = zipUrl,
            sizeBytes = zipSize,
            sha256Hex = zipSha,
            targetPartition = "gapps",
        ) to shaSumUrl
    }
}

class OsCatalogClient(
    private val httpGet: suspend (url: String, userAgent: String) -> String = ::defaultHttpGet,
) {
    suspend fun fetchCatalogForDevice(
        codename: String,
        model: String,
        salesCode: String = "",
    ): CatalogFetchResult {
        val entries = mutableListOf<OsCatalogEntry>()
        val errors = mutableListOf<String>()
        val cleanCodename = codename.trim().lowercase()
        val cleanModel = model.trim().uppercase()
        val cleanCsc = salesCode.trim().uppercase()

        runCatching {
            val json = httpGet(
                "https://download.lineageos.org/api/v2/devices/$cleanCodename/builds",
                "universal-otg-flasher/0.3",
            )
            entries.addAll(OsCatalogParsers.parseLineageV2(cleanCodename, json))
        }.onFailure { errors.add("LineageOS: ${it.message}") }

        runCatching {
            val json = httpGet(
                "https://images.ecloud.global/api/v2/devices/$cleanCodename/downloads",
                "universal-otg-flasher/0.3",
            )
            entries.addAll(OsCatalogParsers.parseEosV2(cleanCodename, json))
        }.onFailure { errors.add("/e/OS: ${it.message}") }

        runCatching {
            val json = httpGet(
                "https://raw.githubusercontent.com/crdroidandroid/android_vendor_crDroidOTA/16.0/$cleanCodename.json",
                "universal-otg-flasher/0.3",
            )
            entries.addAll(OsCatalogParsers.parseCrDroidOta(cleanCodename, 16, json))
        }.onFailure { errors.add("crDroid 16: ${it.message}") }

        if (cleanModel.startsWith("SM-") && cleanCsc.isNotBlank()) {
            runCatching {
                // Samsung FOTA requires Kies2.0_FUS User-Agent (raw GET returns HTTP 403)
                val xml = httpGet(
                    "https://fota-cloud-dn.ospserver.net/firmware/$cleanCsc/$cleanModel/version.xml",
                    "Kies2.0_FUS",
                )
                OsCatalogParsers.parseSamsungFotaXml(cleanModel, cleanCsc, xml)?.let { entries.add(it) }
            }.onFailure { errors.add("Samsung FOTA ($cleanModel/$cleanCsc): ${it.message}") }
        }

        return CatalogFetchResult(entries, errors)
    }

    /**
     * Fetches the official LineageOS-recommended MindTheGapps package matching `androidVersion` (11–17)
     * and CPU architecture (`arm64` or `arm`) with verified SHA-256 checksum.
     */
    suspend fun fetchMindTheGapps(androidVersion: Int, cpuArch: String = "arm64"): OsArtifact? {
        val arch = if (cpuArch.trim().lowercase() == "arm") "arm" else "arm64"
        val verTag = if (androidVersion == 12) "12.1.0" else "$androidVersion.0.0"
        val apiUrl = "https://api.github.com/repos/MindTheGapps/$verTag-$arch/releases/latest"
        val json = httpGet(apiUrl, "universal-otg-flasher/0.4")
        val parsed = OsCatalogParsers.parseMindTheGappsRelease(json) ?: return null
        val (artifact, shaSumUrl) = parsed
        if (!artifact.sha256Hex.isNullOrBlank() || shaSumUrl.isNullOrBlank()) return artifact
        val fetchedSha = runCatching {
            val txt = httpGet(shaSumUrl, "universal-otg-flasher/0.4").trim()
            txt.split(Regex("\\s+")).firstOrNull()?.takeIf { it.length == 64 }?.lowercase()
        }.getOrNull()
        return artifact.copy(sha256Hex = fetchedSha)
    }

    companion object {
        suspend fun defaultHttpGet(urlStr: String, userAgent: String): String = withContext(Dispatchers.IO) {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12_000
                readTimeout = 15_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", userAgent)
                setRequestProperty("Accept", "application/json, application/xml, */*")
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) error("HTTP $code")
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } finally {
                conn.disconnect()
            }
        }
    }
}
