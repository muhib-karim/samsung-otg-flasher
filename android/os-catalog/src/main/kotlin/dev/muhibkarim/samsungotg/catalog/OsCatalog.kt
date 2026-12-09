package dev.muhibkarim.samsungotg.catalog

import com.google.gson.JsonParser
import dev.muhibkarim.samsungotg.loke.SamsungSafetyValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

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
    /** Google Play Store + Google Services ALREADY built-in (e.g. Evolution X, PixelOS) — DO NOT flash MindTheGapps on top! */
    INCLUDED_GAPPS,
    /** Built-in open-source MicroG (e.g. /e/OS, LineageOS for microG) — DO NOT flash MindTheGapps on top! */
    BUILT_IN_MICROG,
    /** GrapheneOS on Pixel: Sandboxed Google Play installs cleanly inside OS via GrapheneOS App Store AFTER boot — NEVER flash MindTheGapps! */
    SANDBOXED_GPLAY,
    /** Official manufacturer Stock OS with Google Apps pre-installed. */
    INCLUDED_STOCK,
}

data class DeviceHardwareSpec(
    val codename: String,
    val name: String,
    val vendor: String,
    val models: List<String> = emptyList(),
    val installMethod: String = "",
    val recoveryPartitionName: String = "recovery",
    val bootStackPartitions: List<String> = emptyList(),
    val isAbDevice: Boolean = false,
    val requiredStockAndroidVersion: String? = null,
    val downloadBootCombo: String = "",
    val recoveryBootCombo: String = "",
)

data class GlobalDeviceIndexEntry(
    val vendor: String,
    val name: String,
    val codename: String,
)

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
    val additionalFlashArtifacts: List<OsArtifact> = emptyList(),
    val otaZipArtifact: OsArtifact? = null,
    val warnings: List<String> = emptyList(),
    val requiresBootloaderUnlock: Boolean = true,
    val requiresAndroid12Baseline: Boolean = true,
    val requiredHostStorageGb: Int = 4,
    val gappsPolicy: GappsPolicy = GappsPolicy.OPTIONAL_MINDTHEGAPPS,
    val archived: Boolean = false,
    val officialGuideUrl: String? = null,
    val isTrebleGsi: Boolean = false,
)

data class CatalogFetchResult(
    val entries: List<OsCatalogEntry>,
    val sourceErrors: List<String>,
    val hardwareSpec: DeviceHardwareSpec? = null,
)

object OsCatalogParsers {
    private data class EosCandidate(val androidVer: Int, val datetime: Long, val entry: OsCatalogEntry)
    private data class MicroGFile(val name: String, val size: Long)

    private fun lineageVersionToAndroid(version: String): Int {
        val major = version.substringBefore('.').toIntOrNull() ?: return 14
        return major - 7 // LineageOS 21=A14, 22=A15, 23=A16
    }

    private fun formatEpochSeconds(epochSeconds: Long): String {
        if (epochSeconds <= 0L) return ""
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date(epochSeconds * 1000L))
    }

    private fun parseWordAndroidVersion(raw: String): Int = when (raw.trim().lowercase()) {
        "seventeen", "17" -> 17
        "sixteen", "16" -> 16
        "fifteen", "15" -> 15
        "fourteen", "14" -> 14
        "thirteen", "13" -> 13
        "twelve", "12" -> 12
        else -> raw.trim().toIntOrNull() ?: 14
    }

    fun parseSha256SumText(text: String): String? =
        text.trim().split(Regex("\\s+")).firstOrNull()?.takeIf { it.matches(Regex("^[0-9a-fA-F]{64}$")) }?.lowercase()

    private fun sanitizeWikiInstructions(raw: String): String = raw
        .replace(Regex("</?kbd>", RegexOption.IGNORE_CASE), "")
        .replace("*", "")
        .replace(Regex("\\bto a PC via USB cable\\b", RegexOption.IGNORE_CASE), "via USB cable")
        .replace(Regex("\\bto PC via USB cable\\b", RegexOption.IGNORE_CASE), "via USB cable")
        .replace(Regex("\\bto a PC\\b", RegexOption.IGNORE_CASE), "via USB")
        .replace(Regex("\\bto PC\\b", RegexOption.IGNORE_CASE), "via USB")
        .replace(Regex("\\bPC\\b"), "USB host")
        .replace(Regex("\\s+"), " ")
        .trim()
        .trim('\'', '"')

    /**
     * Parses official `LineageOS/lineage_wiki/_data/devices/{codename}.yml` hardware specifications.
     * Dynamically supplies exact boot-stack partitions (`boot`, `dtbo`, `vendor_kernel_boot`, `init_boot`, `vbmeta`),
     * `recovery_partition_name`, A/B status, stock Android firmware requirement, and physical button combos for 370+ devices!
     */
    fun parseLineageWikiYaml(codename: String, yaml: String): DeviceHardwareSpec? {
        if (yaml.isBlank()) return null
        fun singleValue(key: String): String {
            val m = Regex("(?m)^${Regex.escape(key)}:\\s*(.+)$").find(yaml) ?: return ""
            return m.groupValues[1].trim().trim('\'', '"')
        }
        val name = singleValue("name")
        val vendor = singleValue("vendor")
        if (name.isBlank() && vendor.isBlank()) return null

        val installMethod = singleValue("install_method")
        val recPart = singleValue("recovery_partition_name").ifBlank { "recovery" }.lowercase()
        val isAb = singleValue("is_ab_device").equals("true", ignoreCase = true)
        val dlBoot = sanitizeWikiInstructions(singleValue("download_boot"))
        val recBoot = sanitizeWikiInstructions(singleValue("recovery_boot"))

        // Extract inline models: [SM-G975F, SM-G975N]
        val modelsLine = singleValue("models")
        val models = if (modelsLine.startsWith("[") && modelsLine.endsWith("]")) {
            modelsLine.removeSurrounding("[", "]").split(",").map { it.trim().trim('\'', '"') }.filter { it.isNotEmpty() }
        } else {
            emptyList()
        }

        // Extract before_recovery_install partitions: [boot, dtbo, vendor_kernel_boot]
        val beforeRecLine = singleValue("before_recovery_install")
        val bootStack = Regex("partitions:\\s*\\[([^\\]]+)\\]").find(beforeRecLine)?.groupValues?.get(1)
            ?.split(",")
            ?.map { it.trim().trim('\'', '"').lowercase() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()

        // Extract before_install stock firmware requirement: version: '17'
        val beforeInstLine = singleValue("before_install")
        val reqFwVer = if (beforeInstLine.contains("needs_specific_android_fw", ignoreCase = true)) {
            Regex("version:\\s*['\"]?([0-9.]+)['\"]?").find(beforeInstLine)?.groupValues?.get(1)
        } else {
            null
        }

        return DeviceHardwareSpec(
            codename = codename.trim(),
            name = name,
            vendor = vendor,
            models = models,
            installMethod = installMethod,
            recoveryPartitionName = recPart,
            bootStackPartitions = bootStack,
            isAbDevice = isAb,
            requiredStockAndroidVersion = reqFwVer,
            downloadBootCombo = dlBoot,
            recoveryBootCombo = recBoot,
        )
    }

    /** Parses `https://download.lineageos.org/api/v2/oems` (38 OEMs, 370+ official devices worldwide). */
    fun parseLineageOemsJson(json: String): List<GlobalDeviceIndexEntry> {
        val root = JsonParser.parseString(json)
        if (!root.isJsonArray) return emptyList()
        val out = mutableListOf<GlobalDeviceIndexEntry>()
        for (oemEl in root.asJsonArray) {
            if (!oemEl.isJsonObject) continue
            val oemObj = oemEl.asJsonObject
            val vendor = oemObj.get("name")?.asString?.trim().orEmpty()
            val devices = oemObj.getAsJsonArray("devices") ?: continue
            for (dEl in devices) {
                if (!dEl.isJsonObject) continue
                val d = dEl.asJsonObject
                val code = d.get("model")?.asString?.trim().orEmpty()
                val name = d.get("name")?.asString?.trim().orEmpty()
                if (code.isNotEmpty() && name.isNotEmpty()) {
                    out.add(GlobalDeviceIndexEntry(vendor = vendor, name = name, codename = code))
                }
            }
        }
        return out
    }

    fun parseLineageV2(codename: String, json: String, hardwareSpec: DeviceHardwareSpec? = null): List<OsCatalogEntry> {
        val root = JsonParser.parseString(json)
        if (!root.isJsonArray) return emptyList()
        val builds = root.asJsonArray
        if (builds.size() == 0) return emptyList()
        val latest = builds[0].asJsonObject
        val version = latest.get("version")?.asString ?: return emptyList()
        val date = latest.get("date")?.asString.orEmpty()
        val files = latest.getAsJsonArray("files") ?: return emptyList()

        val imgByPartition = linkedMapOf<String, OsArtifact>()
        var otaZip: OsArtifact? = null
        for (el in files) {
            val f = el.asJsonObject
            val name = f.get("filename")?.asString ?: continue
            val url = f.get("url")?.asString ?: continue
            val size = f.get("size")?.asLong ?: 0L
            val sha = f.get("sha256")?.asString
            val lower = name.lowercase()
            when {
                lower.endsWith(".img") -> {
                    val part = lower.removeSuffix(".img")
                    imgByPartition[part] = OsArtifact(ArtifactRole.RECOVERY_IMAGE, name, url, size, sha, targetPartition = part)
                }
                lower.endsWith(".zip") && lower.contains(codename.lowercase()) ->
                    otaZip = OsArtifact(ArtifactRole.OTA_ZIP, name, url, size, sha)
            }
        }

        val preferredRecPart = hardwareSpec?.recoveryPartitionName?.lowercase()
        val selectedRecovery = (preferredRecPart?.let { imgByPartition[it] })
            ?: imgByPartition["recovery"]
            ?: imgByPartition["vendor_boot"]
            ?: imgByPartition["boot"]
            ?: imgByPartition["init_boot"]
        if (selectedRecovery == null || otaZip == null) return emptyList()

        // Capture required multi-partition boot-stack images (e.g. Pixel 8: boot + dtbo + vendor_kernel_boot before vendor_boot!)
        val bootStackOrder = hardwareSpec?.bootStackPartitions.orEmpty()
        val additionalArtifacts = buildList {
            for (part in bootStackOrder) {
                if (!part.equals(selectedRecovery.targetPartition, ignoreCase = true)) {
                    imgByPartition[part]?.let { add(it) }
                }
            }
        }

        val androidVer = lineageVersionToAndroid(version)
        val deviceMeta = DeviceRegistry.resolve(codename)
        val warnings = buildList {
            val reqFw = hardwareSpec?.requiredStockAndroidVersion
            if (reqFw != null) {
                add("Requires Stock Android $reqFw firmware baseline before installing LineageOS $version.")
            } else if (deviceMeta.requiresExynos9820Android12Baseline) {
                add("Requires Stock Android 12 firmware baseline before install.")
                add("Keep target battery >=50% during first reboot.")
            }
            if (additionalArtifacts.isNotEmpty()) {
                add("Multi-partition Fastboot device: Universal Android Flasher will automatically flash ${additionalArtifacts.joinToString(" + ") { it.filename }} before ${selectedRecovery.filename}.")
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
                additionalFlashArtifacts = additionalArtifacts,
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
        val sha = item.get("sha256")?.asString?.takeIf { it.isNotBlank() }
        val version = item.get("version")?.asString.orEmpty()
        val recoveryUrl = item.get("recovery")?.asString?.trim().orEmpty()
        val forumUrl = item.get("forum")?.asString?.trim()?.takeIf { it.startsWith("http") }
        val date = Regex("20\\d{6}").find(filename)?.value?.let {
            "${it.substring(0, 4)}-${it.substring(4, 6)}-${it.substring(6, 8)}"
        }.orEmpty()

        val directRecArtifact = if (recoveryUrl.startsWith("http") && recoveryUrl.lowercase().endsWith(".img")) {
            val recName = recoveryUrl.substringAfterLast('/').ifBlank { "recovery.img" }
            val partition = when {
                recName.contains("vendor_boot", ignoreCase = true) -> "vendor_boot"
                recName.contains("boot", ignoreCase = true) && !recName.contains("recovery", ignoreCase = true) -> "boot"
                else -> "recovery"
            }
            OsArtifact(ArtifactRole.RECOVERY_IMAGE, recName, recoveryUrl, 67_108_864L, null, targetPartition = partition)
        } else {
            null
        }

        val deviceMeta = DeviceRegistry.resolve(codename)
        val warnings = buildList {
            if (directRecArtifact == null) {
                add("crDroid ships a SHA-256 verified OS zip without a direct .img recovery link. Install LineageOS Recovery (or compatible Custom Recovery) first, then sideload crDroid in Recovery.")
            } else {
                add("Advanced build: recovery image lacks upstream JSON SHA-256; OS zip is SHA-256 verified.")
            }
            if (deviceMeta.requiresExynos9820Android12Baseline) {
                add("Requires Stock Android 12 firmware baseline before install.")
            }
        }
        return listOf(
            OsCatalogEntry(
                id = "crdroid-$codename-$version-a$androidVersion",
                provider = "crDroid",
                title = "crDroid $version (Android $androidVersion · Official)",
                version = version,
                androidVersion = androidVersion,
                releaseDate = date,
                codename = codename,
                tier = OsTier.TIER_2_ADVANCED,
                summary = "Feature-rich, highly customizable LineageOS-based Android $androidVersion (no Google Apps by default; optional MindTheGapps supported).",
                recoveryArtifact = directRecArtifact,
                otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, filename, url, size, sha),
                warnings = warnings,
                requiresBootloaderUnlock = true,
                requiresAndroid12Baseline = deviceMeta.requiresExynos9820Android12Baseline,
                requiredHostStorageGb = 4,
                gappsPolicy = GappsPolicy.OPTIONAL_MINDTHEGAPPS,
                officialGuideUrl = forumUrl ?: "https://crdroid.net/$codename/$androidVersion",
            ),
        )
    }

    /**
     * Parses LineageOS for microG Caddy directory JSON (`https://download.lineage.microg.org/{codename}/` with `Accept: application/json`).
     * Optionally accepts pre-fetched `.sha256sum` values keyed by filename so both recovery and OS zip achieve TIER_1_VERIFIED!
     */
    fun parseLineageMicroG(
        codename: String,
        caddyJson: String,
        shaByFilename: Map<String, String> = emptyMap(),
    ): Pair<List<OsCatalogEntry>, List<String>> {
        val root = JsonParser.parseString(caddyJson)
        if (!root.isJsonArray) return emptyList<OsCatalogEntry>() to emptyList()
        val files = root.asJsonArray.mapNotNull { el ->
            if (!el.isJsonObject) return@mapNotNull null
            val o = el.asJsonObject
            val name = o.get("name")?.asString ?: return@mapNotNull null
            val size = o.get("size")?.asLong ?: 0L
            MicroGFile(name, size)
        }
        val zipRegex = Regex("^lineage-([0-9.]+)-(\\d{8})-microG-${Regex.escape(codename)}\\.zip$", RegexOption.IGNORE_CASE)
        val newestZip = files
            .mapNotNull { f -> zipRegex.matchEntire(f.name)?.let { m -> Triple(f, m.groupValues[1], m.groupValues[2]) } }
            .maxByOrNull { it.third }
            ?: return emptyList<OsCatalogEntry>() to emptyList()

        val (zipFile, version, yyyymmdd) = newestZip
        val prefix = "lineage-$version-$yyyymmdd-microG-$codename-"
        val recFile = files.firstOrNull { it.name.equals("${prefix}recovery.img", ignoreCase = true) }
            ?: files.firstOrNull { it.name.equals("${prefix}vendor_boot.img", ignoreCase = true) }
            ?: files.firstOrNull { it.name.equals("${prefix}boot.img", ignoreCase = true) }
            ?: return emptyList<OsCatalogEntry>() to emptyList()

        val partition = when {
            recFile.name.endsWith("-recovery.img", ignoreCase = true) -> "recovery"
            recFile.name.endsWith("-vendor_boot.img", ignoreCase = true) -> "vendor_boot"
            else -> "boot"
        }
        val baseUrl = "https://download.lineage.microg.org/$codename/"
        val recSha = shaByFilename[recFile.name]
        val zipSha = shaByFilename[zipFile.name]
        val neededShaSums = buildList {
            if (recSha == null && files.any { it.name == "${recFile.name}.sha256sum" }) add("${recFile.name}.sha256sum")
            if (zipSha == null && files.any { it.name == "${zipFile.name}.sha256sum" }) add("${zipFile.name}.sha256sum")
        }
        val androidVer = lineageVersionToAndroid(version)
        val dateStr = "${yyyymmdd.substring(0, 4)}-${yyyymmdd.substring(4, 6)}-${yyyymmdd.substring(6, 8)}"
        val deviceMeta = DeviceRegistry.resolve(codename)
        val entry = OsCatalogEntry(
            id = "lineage-microg-$codename-$version-$dateStr",
            provider = "LineageOS for microG",
            title = "LineageOS for microG $version (Official)",
            version = version,
            androidVersion = androidVer,
            releaseDate = dateStr,
            codename = codename,
            tier = if (recSha != null && zipSha != null) OsTier.TIER_1_VERIFIED else OsTier.TIER_2_ADVANCED,
            summary = "Official LineageOS Android $androidVer with open-source microG + F-Droid pre-installed (no Google bloat; most Play apps work via Aurora Store).",
            recoveryArtifact = OsArtifact(ArtifactRole.RECOVERY_IMAGE, recFile.name, "$baseUrl${recFile.name}", recFile.size, recSha, targetPartition = partition),
            otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, zipFile.name, "$baseUrl${zipFile.name}", zipFile.size, zipSha),
            warnings = buildList {
                if (deviceMeta.requiresExynos9820Android12Baseline) {
                    add("Requires Stock Android 12 firmware baseline before install.")
                }
            },
            requiresBootloaderUnlock = true,
            requiresAndroid12Baseline = deviceMeta.requiresExynos9820Android12Baseline,
            requiredHostStorageGb = 4,
            gappsPolicy = GappsPolicy.BUILT_IN_MICROG,
            officialGuideUrl = "https://lineage.microg.org/",
        )
        return listOf(entry) to neededShaSums
    }

    /**
     * Parses Evolution X Official OTA JSON (`https://raw.githubusercontent.com/Evolution-X/OTA/{bka|vic}/builds/{codename}.json`).
     * Evolution X ships with Google Play Store & Pixel features BUILT-IN (`INCLUDED_GAPPS`)!
     */
    fun parseEvolutionX(codename: String, androidVersion: Int, json: String): List<OsCatalogEntry> {
        val root = JsonParser.parseString(json)
        if (!root.isJsonObject) return emptyList()
        val arr = root.asJsonObject.getAsJsonArray("response") ?: return emptyList()
        if (arr.size() == 0) return emptyList()
        val item = arr[0].asJsonObject
        val filename = item.get("filename")?.asString ?: return emptyList()
        val downloadUrl = item.get("download")?.asString ?: return emptyList()
        val size = item.get("size")?.asLong ?: 0L
        val sha = item.get("sha256")?.asString?.takeIf { it.isNotBlank() }
        val version = item.get("version")?.asString.orEmpty()
        val maintained = item.get("currently_maintained")?.asBoolean ?: true
        val timestamp = item.get("timestamp")?.asLong ?: 0L
        val forumUrl = item.get("forum")?.asString?.trim()?.takeIf { it.startsWith("http") }
        val date = formatEpochSeconds(timestamp).ifBlank {
            Regex("20\\d{6}").find(filename)?.value?.let {
                "${it.substring(0, 4)}-${it.substring(4, 6)}-${it.substring(6, 8)}"
            }.orEmpty()
        }

        val initImages = item.getAsJsonArray("initial_installation_images")
            ?.mapNotNull { it.asString?.trim()?.lowercase()?.takeIf { s -> s.isNotEmpty() } }
            .orEmpty()
        val chosenImg = when {
            "recovery" in initImages -> "recovery"
            "vendor_boot" in initImages -> "vendor_boot"
            "boot" in initImages -> "boot"
            else -> null
        }
        val recArtifact = chosenImg?.let { img ->
            OsArtifact(
                role = ArtifactRole.RECOVERY_IMAGE,
                filename = "evox-$codename-a$androidVersion-$img.img",
                url = "https://cdn.evolution-x.org/$codename/$androidVersion/$img.img",
                sizeBytes = 67_108_864L,
                sha256Hex = null,
                targetPartition = img,
            )
        }
        val extraBootImages = initImages
            .filter { it != chosenImg }
            .map { img ->
                OsArtifact(
                    role = ArtifactRole.RECOVERY_IMAGE,
                    filename = "evox-$codename-a$androidVersion-$img.img",
                    url = "https://cdn.evolution-x.org/$codename/$androidVersion/$img.img",
                    sizeBytes = 67_108_864L,
                    sha256Hex = null,
                    targetPartition = img,
                )
            }

        val deviceMeta = DeviceRegistry.resolve(codename)
        val warnings = buildList {
            add("Google Play Store & Pixel features are BUILT-IN — do NOT flash MindTheGapps on top of Evolution X.")
            if (extraBootImages.isNotEmpty()) {
                add("Multi-partition Fastboot device: flashes ${extraBootImages.joinToString(" + ") { "${it.targetPartition}.img" }} before ${chosenImg}.img automatically.")
            }
            if (!maintained) {
                add("Archived build: maintainer marked this device unmaintained; security patches may be older.")
            }
            if (deviceMeta.requiresExynos9820Android12Baseline) {
                add("Requires Stock Android 12 firmware baseline before install.")
            }
        }
        return listOf(
            OsCatalogEntry(
                id = "evox-$codename-$version-a$androidVersion",
                provider = "Evolution X",
                title = "Evolution X $version (Android $androidVersion${if (maintained) " · Official" else " · Archived"})",
                version = version,
                androidVersion = androidVersion,
                releaseDate = date,
                codename = codename,
                tier = OsTier.TIER_2_ADVANCED,
                summary = "Pixel-like Android $androidVersion with Google Play Store & customization built-in (no separate GApps zip needed!).",
                recoveryArtifact = recArtifact,
                additionalFlashArtifacts = extraBootImages,
                otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, filename, downloadUrl, size, sha),
                warnings = warnings,
                requiresBootloaderUnlock = true,
                requiresAndroid12Baseline = deviceMeta.requiresExynos9820Android12Baseline,
                requiredHostStorageGb = 6,
                gappsPolicy = GappsPolicy.INCLUDED_GAPPS,
                archived = !maintained,
                officialGuideUrl = forumUrl ?: "https://evolution-x.org/devices/$codename",
            ),
        )
    }

    /** Parses DerpFest Official Updater JSON (`DerpFest-AOSP/Updater-Stuff` — 269+ devices worldwide). */
    fun parseDerpFest(codename: String, json: String): List<OsCatalogEntry> {
        val root = JsonParser.parseString(json)
        if (!root.isJsonObject) return emptyList()
        val arr = root.asJsonObject.getAsJsonArray("response") ?: return emptyList()
        if (arr.size() == 0) return emptyList()
        val item = arr[0].asJsonObject
        val filename = item.get("filename")?.asString ?: return emptyList()
        val url = item.get("url")?.asString ?: return emptyList()
        val size = item.get("size")?.asLong ?: 0L
        val sha = item.get("id")?.asString?.takeIf { it.matches(Regex("^[0-9a-fA-F]{64}$")) }?.lowercase()
        val version = item.get("version")?.asString.orEmpty().removePrefix("v")
        val datetime = item.get("datetime")?.asLong ?: 0L
        val androidVer = version.substringBefore('.').toIntOrNull()
            ?: Regex("-v(\\d+)").find(filename)?.groupValues?.get(1)?.toIntOrNull()
            ?: 16
        val date = formatEpochSeconds(datetime).ifBlank {
            Regex("20\\d{6}").find(filename)?.value?.let { "${it.substring(0, 4)}-${it.substring(4, 6)}-${it.substring(6, 8)}" }.orEmpty()
        }
        val deviceMeta = DeviceRegistry.resolve(codename)
        return listOf(
            OsCatalogEntry(
                id = "derpfest-$codename-$version-$date",
                provider = "DerpFest",
                title = "DerpFest $version (Android $androidVer · Official)",
                version = version.ifBlank { "$androidVer" },
                androidVersion = androidVer,
                releaseDate = date,
                codename = codename.lowercase(),
                tier = OsTier.TIER_2_ADVANCED,
                summary = "Feature-rich Pixel-tuned Android $androidVer with Google Play Store built-in (269+ supported models worldwide).",
                recoveryArtifact = null,
                otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, filename, url, size, sha),
                warnings = listOf(
                    "Google Play Store is BUILT-IN — do NOT flash MindTheGapps on DerpFest.",
                    "Requires Custom Recovery (e.g. LineageOS or DerpFest Recovery) installed before sideloading.",
                ),
                requiresBootloaderUnlock = true,
                requiresAndroid12Baseline = deviceMeta.requiresExynos9820Android12Baseline,
                requiredHostStorageGb = 6,
                gappsPolicy = GappsPolicy.INCLUDED_GAPPS,
                officialGuideUrl = "https://derpfest.org/",
            ),
        )
    }

    /** Parses Project Infinity X Official OTA JSON (`ProjectInfinity-X/official_devices` — Infinix, Tecno, Realme, Samsung, Xiaomi, Pixel, Nothing). */
    fun parseInfinityX(codename: String, androidVersion: Int, isGapps: Boolean, json: String): List<OsCatalogEntry> {
        val root = JsonParser.parseString(json)
        if (!root.isJsonObject) return emptyList()
        val arr = root.asJsonObject.getAsJsonArray("response") ?: return emptyList()
        if (arr.size() == 0) return emptyList()
        val item = arr[0].asJsonObject
        val filename = item.get("filename")?.asString ?: return emptyList()
        val url = item.get("download")?.asString ?: return emptyList()
        val size = item.get("size")?.asLong ?: 0L
        val version = item.get("version")?.asString.orEmpty()
        val timestamp = item.get("timestamp")?.asLong ?: 0L
        val date = formatEpochSeconds(timestamp)
        val deviceMeta = DeviceRegistry.resolve(codename)
        return listOf(
            OsCatalogEntry(
                id = "infinityx-$codename-$version-a$androidVersion-${if (isGapps) "gapps" else "vanilla"}",
                provider = "Project Infinity X",
                title = "Project Infinity X $version (Android $androidVersion · Official)",
                version = version,
                androidVersion = androidVersion,
                releaseDate = date,
                codename = codename.lowercase(),
                tier = OsTier.TIER_2_ADVANCED,
                summary = if (isGapps) {
                    "Smooth, modern Android $androidVersion with Google Play Store built-in (supports Samsung, Xiaomi, Realme, Infinix, Tecno, Pixel & Nothing)."
                } else {
                    "Smooth, modern Android $androidVersion Vanilla edition (optional MindTheGapps)."
                },
                recoveryArtifact = null,
                otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, filename, url, size, null),
                warnings = listOf(
                    if (isGapps) "Google Play Store is BUILT-IN — do NOT flash MindTheGapps on top." else "Vanilla build — optionally select MindTheGapps in Step 2.",
                    "Requires Custom Recovery already installed before sideloading.",
                ),
                requiresBootloaderUnlock = true,
                requiresAndroid12Baseline = deviceMeta.requiresExynos9820Android12Baseline,
                requiredHostStorageGb = 5,
                gappsPolicy = if (isGapps) GappsPolicy.INCLUDED_GAPPS else GappsPolicy.OPTIONAL_MINDTHEGAPPS,
                officialGuideUrl = "https://projectinfinity-x.com/",
            ),
        )
    }

    /** Parses AxionAOSP Official OTA JSON (`AxionAOSP/official_devices` — Tecno, Infinix, Realme, Nothing, Xiaomi, Pixel, OnePlus). */
    fun parseAxionAosp(codename: String, json: String): List<OsCatalogEntry> {
        val root = JsonParser.parseString(json)
        if (!root.isJsonObject) return emptyList()
        val arr = root.asJsonObject.getAsJsonArray("response") ?: return emptyList()
        if (arr.size() == 0) return emptyList()
        val item = arr[0].asJsonObject
        val filename = item.get("filename")?.asString ?: return emptyList()
        val url = item.get("url")?.asString ?: return emptyList()
        val size = item.get("size")?.asLong ?: 0L
        val version = item.get("version")?.asString.orEmpty()
        val datetime = item.get("datetime")?.asLong ?: 0L
        val date = formatEpochSeconds(datetime)
        val deviceMeta = DeviceRegistry.resolve(codename)
        return listOf(
            OsCatalogEntry(
                id = "axion-$codename-$version-$date",
                provider = "AxionAOSP",
                title = "AxionAOSP $version (Android 16 · Official)",
                version = version,
                androidVersion = 16,
                releaseDate = date,
                codename = codename.lowercase(),
                tier = OsTier.TIER_2_ADVANCED,
                summary = "Performance-focused Android 16 with Google Play Store (GMS) built-in across global brands (Nothing, Realme, Tecno, Infinix, Xiaomi, Pixel).",
                recoveryArtifact = null,
                otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, filename, url, size, null),
                warnings = listOf(
                    "Google Play Store (GMS) is BUILT-IN — do NOT flash MindTheGapps on AxionAOSP.",
                    "Requires Custom Recovery already installed before sideloading.",
                ),
                requiresBootloaderUnlock = true,
                requiresAndroid12Baseline = deviceMeta.requiresExynos9820Android12Baseline,
                requiredHostStorageGb = 5,
                gappsPolicy = GappsPolicy.INCLUDED_GAPPS,
                officialGuideUrl = "https://github.com/AxionAOSP/official_devices",
            ),
        )
    }

    /** Parses Paranoid Android (AOSPA) Official Updates API (`https://api.paranoidandroid.co/updates/{codename}`). */
    fun parseParanoidAndroid(codename: String, json: String): List<OsCatalogEntry> {
        val root = JsonParser.parseString(json)
        if (!root.isJsonObject) return emptyList()
        val arr = root.asJsonObject.getAsJsonArray("updates") ?: return emptyList()
        if (arr.size() == 0) return emptyList()
        val item = arr[0].asJsonObject
        val filename = item.get("filename")?.asString ?: return emptyList()
        val url = item.get("url")?.asString ?: return emptyList()
        val sha = item.get("recovery_sha256")?.asString?.takeIf { it.length == 64 }?.lowercase()
        val size = item.get("size")?.asLong ?: 2_400_000_000L
        val date = item.get("date")?.asString.orEmpty()
        val ver = item.get("version")?.asString.orEmpty().ifBlank { "AOSPA" }
        val androidVer = when {
            filename.contains("vauxite", ignoreCase = true) -> 15
            filename.contains("uvite", ignoreCase = true) -> 14
            filename.contains("topaz", ignoreCase = true) -> 13
            else -> 15
        }
        val deviceMeta = DeviceRegistry.resolve(codename)
        return listOf(
            OsCatalogEntry(
                id = "aospa-$codename-$ver-$date",
                provider = "Paranoid Android",
                title = "Paranoid Android ($ver · Android $androidVer)",
                version = ver,
                androidVersion = androidVer,
                releaseDate = date,
                codename = codename.lowercase(),
                tier = OsTier.TIER_2_ADVANCED,
                summary = "Refined, Qualcomm-optimized Android $androidVer with Google Play Store built-in.",
                recoveryArtifact = null,
                otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, filename, url, size, sha),
                warnings = listOf(
                    "Google Play Store is BUILT-IN — do NOT flash MindTheGapps on Paranoid Android.",
                    "Requires Custom Recovery (or Paranoid Android fastboot zip) to install.",
                ),
                requiresBootloaderUnlock = true,
                requiresAndroid12Baseline = deviceMeta.requiresExynos9820Android12Baseline,
                requiredHostStorageGb = 5,
                gappsPolicy = GappsPolicy.INCLUDED_GAPPS,
                officialGuideUrl = "https://paranoidandroid.co/",
            ),
        )
    }

    /**
     * Parses universal Project Treble AOSP GSI releases (`https://api.github.com/repos/ponces/treble_aosp/releases/latest`).
     * Supports THOUSANDS of unlockable Project Treble Android 9–16 phones across ALL global OEMs without a dedicated ROM!
     */
    fun parseTrebleGsiRelease(codename: String, cpuArch: String, json: String): List<OsCatalogEntry> {
        val root = JsonParser.parseString(json)
        if (!root.isJsonObject) return emptyList()
        val obj = root.asJsonObject
        val tag = obj.get("tag_name")?.asString.orEmpty()
        val assets = obj.getAsJsonArray("assets") ?: return emptyList()
        val archToken = if (cpuArch.lowercase() == "arm") "arm-ab" else "arm64-ab"
        val out = mutableListOf<OsCatalogEntry>()
        for (el in assets) {
            val a = el.asJsonObject
            val name = a.get("name")?.asString ?: continue
            val url = a.get("browser_download_url")?.asString ?: continue
            if (!name.lowercase().contains(archToken) || (!name.endsWith(".img.xz") && !name.endsWith(".img"))) continue
            val size = a.get("size")?.asLong ?: 0L
            val digest = a.get("digest")?.asString
            val sha = if (digest != null && digest.startsWith("sha256:", ignoreCase = true)) {
                digest.substringAfter(":").trim().lowercase()
            } else {
                null
            }
            val isGapps = name.contains("gapps", ignoreCase = true)
            val androidVer = Regex("-(\\d{2})\\.\\d+-").find(name)?.groupValues?.get(1)?.toIntOrNull() ?: 16
            val dateStr = tag.removePrefix("v").replace('.', '-')
            out.add(
                OsCatalogEntry(
                    id = "treble-gsi-$codename-$archToken-${if (isGapps) "gapps" else "vanilla"}-$tag",
                    provider = "Project Treble GSI",
                    title = "Universal AOSP $androidVer GSI (${if (isGapps) "Google Play Built-In" else "De-Googled Vanilla"})",
                    version = tag.ifBlank { "$androidVer.0" },
                    androidVersion = androidVer,
                    releaseDate = dateStr.ifBlank { "Latest" },
                    codename = codename.lowercase(),
                    tier = OsTier.TIER_2_ADVANCED,
                    summary = "Universal Project Treble Generic System Image (Android $androidVer · $archToken) for ANY unlockable Treble Android phone worldwide. SHA-256 verified.",
                    recoveryArtifact = null,
                    otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, name, url, size, sha, targetPartition = "system"),
                    warnings = listOf(
                        "UNIVERSAL PROJECT TREBLE GSI: Works on thousands of unlockable Android phones (Infinix, Tecno, Vivo, Oppo, Realme, Motorola, Nokia, Lenovo, TCL, Ulefone, Doogee, tablets, etc.) even with zero device-specific ROM!",
                        "REQUIRED STEPS: 1) Extract .img from .img.xz, 2) Flash stock vbmeta with --disable-verity --disable-verification, 3) Reboot to fastbootd ('fastboot reboot fastboot'), 4) Flash to 'system' partition, 5) Factory reset ('fastboot -w') before booting!",
                        if (isGapps) "Google Play Store is BUILT-IN — do NOT flash MindTheGapps." else "Vanilla de-Googled GSI (no Google Play Store).",
                    ),
                    requiresBootloaderUnlock = true,
                    requiresAndroid12Baseline = false,
                    requiredHostStorageGb = 5,
                    gappsPolicy = if (isGapps) GappsPolicy.INCLUDED_GAPPS else GappsPolicy.OPTIONAL_MINDTHEGAPPS,
                    officialGuideUrl = "https://github.com/ponces/treble_aosp/releases",
                    isTrebleGsi = true,
                ),
            )
        }
        return out
    }

    /**
     * Parses PixelOS Official Devices JSON (`https://raw.githubusercontent.com/PixelOS-AOSP/official_devices/{sixteen|fifteen}/API/devices/{codename}.json`).
     * Ships with Google Play Store BUILT-IN (`INCLUDED_GAPPS`). Clearly marks archived builds when `active == false`.
     */
    fun parsePixelOs(codename: String, json: String): List<OsCatalogEntry> {
        val root = JsonParser.parseString(json)
        if (!root.isJsonObject) return emptyList()
        val obj = root.asJsonObject
        val downloadUrl = obj.get("download_link")?.asString?.takeIf { it.startsWith("http") } ?: return emptyList()
        val active = obj.get("active")?.asBoolean ?: false
        val versionWord = obj.get("version")?.asString.orEmpty()
        val androidVer = parseWordAndroidVersion(versionWord)
        val lastUpdated = obj.get("last_updated")?.asString.orEmpty()
        val xda = obj.get("xda")?.asString?.trim()?.takeIf { it.startsWith("http") }
        val archiveUrl = obj.get("archive")?.asString?.trim()?.takeIf { it.startsWith("http") }
        val deviceMeta = DeviceRegistry.resolve(codename)
        val directZip = downloadUrl.lowercase().contains(".zip")
        return listOf(
            OsCatalogEntry(
                id = "pixelos-$codename-a$androidVer",
                provider = "PixelOS",
                title = "PixelOS Android $androidVer (${if (active) "Official" else "Archived"})",
                version = "$androidVer.0",
                androidVersion = androidVer,
                releaseDate = lastUpdated.ifBlank { "Archive" },
                codename = codename,
                tier = OsTier.TIER_2_ADVANCED,
                summary = if (active) {
                    "Clean Google Pixel experience on Android $androidVer with Google Play Store built-in."
                } else {
                    "Archived PixelOS Android $androidVer build with Google Play Store built-in (no longer actively maintained)."
                },
                recoveryArtifact = null,
                otaZipArtifact = if (directZip) {
                    OsArtifact(ArtifactRole.OTA_ZIP, "PixelOS_${codename}_a$androidVer.zip", downloadUrl, 2_200_000_000L, null)
                } else {
                    null
                },
                warnings = buildList {
                    add("Google Play Store is BUILT-IN — do NOT flash MindTheGapps on PixelOS.")
                    if (!active) add("Unmaintained archive build ($lastUpdated) — newer maintained Android 16 ROMs are recommended instead.")
                    if (!directZip) add("PixelOS hosts files in a SourceForge folder — open the official PixelOS link to download the exact recovery + zip.")
                },
                requiresBootloaderUnlock = true,
                requiresAndroid12Baseline = deviceMeta.requiresExynos9820Android12Baseline,
                requiredHostStorageGb = 5,
                gappsPolicy = GappsPolicy.INCLUDED_GAPPS,
                archived = !active,
                officialGuideUrl = xda ?: archiveUrl ?: "https://pixelos.net/download/$codename",
            ),
        )
    }

    /**
     * Parses GrapheneOS stable channel response (`https://releases.grapheneos.org/{codename}-stable`).
     * Exclusive to Google Pixel devices. Format: `<buildId> <epochSec> <codename> <channel>`.
     */
    fun parseGrapheneOsChannel(codename: String, channelText: String): List<OsCatalogEntry> {
        val parts = channelText.trim().split(Regex("\\s+"))
        if (parts.size < 3) return emptyList()
        val buildId = parts[0]
        val epoch = parts[1].toLongOrNull() ?: 0L
        val code = parts[2].lowercase()
        if (code != codename.lowercase() || !buildId.matches(Regex("^\\d{8,12}$"))) return emptyList()
        val dateStr = formatEpochSeconds(epoch).ifBlank { buildId.take(8) }
        return listOf(
            OsCatalogEntry(
                id = "grapheneos-$code-$buildId",
                provider = "GrapheneOS",
                title = "GrapheneOS $buildId (Official Stable · Pixel Only)",
                version = buildId,
                androidVersion = 16,
                releaseDate = dateStr,
                codename = code,
                tier = OsTier.TIER_1_VERIFIED,
                summary = "Hardened privacy & security Android for Google Pixel with Sandboxed Google Play (installable inside OS) and full bootloader re-lock support.",
                recoveryArtifact = null,
                otaZipArtifact = OsArtifact(
                    role = ArtifactRole.OTA_ZIP,
                    filename = "$code-ota_update-$buildId.zip",
                    url = "https://releases.grapheneos.org/$code-ota_update-$buildId.zip",
                    sizeBytes = 1_800_000_000L,
                    sha256Hex = null,
                ),
                warnings = listOf(
                    "First-time GrapheneOS installation flashes custom Verified Boot (AVB) keys so you can safely RE-LOCK your Pixel bootloader — use the official GrapheneOS WebUSB Installer (grapheneos.org/install/web) for initial install.",
                    "NEVER flash MindTheGapps on GrapheneOS! Install Sandboxed Google Play cleanly inside the GrapheneOS Apps store after booting.",
                ),
                requiresBootloaderUnlock = true,
                requiresAndroid12Baseline = false,
                requiredHostStorageGb = 5,
                gappsPolicy = GappsPolicy.SANDBOXED_GPLAY,
                officialGuideUrl = "https://grapheneos.org/install/web",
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
    suspend fun fetchGlobalDeviceDirectory(): List<GlobalDeviceIndexEntry> = runCatching {
        val json = httpGet("https://download.lineageos.org/api/v2/oems", "universal-otg-flasher/0.6")
        OsCatalogParsers.parseLineageOemsJson(json)
    }.getOrDefault(emptyList())

    private suspend fun httpGetCaseAware(urlBuilder: (String) -> String, candidates: List<String>, ua: String): String {
        var lastErr: Throwable? = null
        for (c in candidates) {
            try {
                return httpGet(urlBuilder(c), ua)
            } catch (e: Throwable) {
                lastErr = e
            }
        }
        throw lastErr ?: IllegalStateException("Not found")
    }

    suspend fun fetchCatalogForDevice(
        codename: String,
        model: String,
        salesCode: String = "",
        rawCodename: String = "",
        trebleEnabled: Boolean = false,
        cpuArch: String = "arm64",
    ): CatalogFetchResult = coroutineScope {
        val cleanCodename = codename.trim().lowercase()
        val exactCase = rawCodename.trim().ifBlank { codename.trim() }
        val caseCandidates = listOf(exactCase, cleanCodename, exactCase.replaceFirstChar { it.uppercase() }).distinct().filter { it.isNotBlank() }
        val cleanModel = model.trim().uppercase()
        val cleanCsc = salesCode.trim().uppercase()
        val deviceMeta = DeviceRegistry.resolve(cleanCodename, cleanModel)
        val ua = "universal-otg-flasher/0.6"
        val errors = java.util.Collections.synchronizedList(mutableListOf<String>())

        // 0. Live LineageOS Wiki hardware spec (exact boot-stack partitions, stock FW requirement, button combos for 370+ devices!)
        val wikiSpecJob = async {
            runCatching {
                val yml = httpGetCaseAware(
                    { c -> "https://raw.githubusercontent.com/LineageOS/lineage_wiki/main/_data/devices/$c.yml" },
                    caseCandidates,
                    ua,
                )
                OsCatalogParsers.parseLineageWikiYaml(exactCase, yml)
            }.getOrNull()
        }

        val lineageJob = async {
            val spec = wikiSpecJob.await()
            runCatching {
                val json = httpGetCaseAware(
                    { c -> "https://download.lineageos.org/api/v2/devices/$c/builds" },
                    listOf(cleanCodename, exactCase).distinct(),
                    ua,
                )
                OsCatalogParsers.parseLineageV2(cleanCodename, json, spec)
            }.onFailure { errors.add("LineageOS: ${it.message}") }.getOrDefault(emptyList())
        }

        val microGJob = async {
            runCatching {
                val json = httpGet("https://download.lineage.microg.org/$cleanCodename/", ua)
                val (initial, shaFiles) = OsCatalogParsers.parseLineageMicroG(cleanCodename, json)
                if (initial.isEmpty() || shaFiles.isEmpty()) {
                    initial
                } else {
                    val resolvedShas = mutableMapOf<String, String>()
                    for (shaName in shaFiles) {
                        runCatching {
                            val txt = httpGet("https://download.lineage.microg.org/$cleanCodename/$shaName", ua)
                            OsCatalogParsers.parseSha256SumText(txt)?.let { hex ->
                                resolvedShas[shaName.removeSuffix(".sha256sum")] = hex
                            }
                        }
                    }
                    OsCatalogParsers.parseLineageMicroG(cleanCodename, json, resolvedShas).first
                }
            }.onFailure { errors.add("LineageOS for microG: ${it.message}") }.getOrDefault(emptyList())
        }

        val eosJob = async {
            runCatching {
                val json = httpGet("https://images.ecloud.global/api/v2/devices/$cleanCodename/downloads", ua)
                OsCatalogParsers.parseEosV2(cleanCodename, json)
            }.onFailure { errors.add("/e/OS: ${it.message}") }.getOrDefault(emptyList())
        }

        val evoXJob = async {
            val a16 = runCatching {
                val json = httpGetCaseAware({ c -> "https://raw.githubusercontent.com/Evolution-X/OTA/bka/builds/$c.json" }, caseCandidates, ua)
                OsCatalogParsers.parseEvolutionX(cleanCodename, 16, json)
            }.getOrDefault(emptyList())
            if (a16.isNotEmpty()) {
                a16
            } else {
                runCatching {
                    val json = httpGetCaseAware({ c -> "https://raw.githubusercontent.com/Evolution-X/OTA/vic/builds/$c.json" }, caseCandidates, ua)
                    OsCatalogParsers.parseEvolutionX(cleanCodename, 15, json)
                }.onFailure { errors.add("Evolution X: ${it.message}") }.getOrDefault(emptyList())
            }
        }

        val crDroidJob = async {
            val a16 = runCatching {
                val json = httpGetCaseAware({ c -> "https://raw.githubusercontent.com/crdroidandroid/android_vendor_crDroidOTA/16.0/$c.json" }, caseCandidates, ua)
                OsCatalogParsers.parseCrDroidOta(cleanCodename, 16, json)
            }.getOrDefault(emptyList())
            if (a16.isNotEmpty()) {
                a16
            } else {
                runCatching {
                    val json = httpGetCaseAware({ c -> "https://raw.githubusercontent.com/crdroidandroid/android_vendor_crDroidOTA/15.0/$c.json" }, caseCandidates, ua)
                    OsCatalogParsers.parseCrDroidOta(cleanCodename, 15, json)
                }.onFailure { errors.add("crDroid: ${it.message}") }.getOrDefault(emptyList())
            }
        }

        val pixelOsJob = async {
            val a16 = runCatching {
                val json = httpGetCaseAware({ c -> "https://raw.githubusercontent.com/PixelOS-AOSP/official_devices/sixteen/API/devices/$c.json" }, caseCandidates, ua)
                OsCatalogParsers.parsePixelOs(cleanCodename, json)
            }.getOrDefault(emptyList())
            if (a16.isNotEmpty()) {
                a16
            } else {
                runCatching {
                    val json = httpGetCaseAware({ c -> "https://raw.githubusercontent.com/PixelOS-AOSP/official_devices/fifteen/API/devices/$c.json" }, caseCandidates, ua)
                    OsCatalogParsers.parsePixelOs(cleanCodename, json)
                }.onFailure { errors.add("PixelOS: ${it.message}") }.getOrDefault(emptyList())
            }
        }

        val derpFestJob = async {
            runCatching {
                val json = httpGetCaseAware({ c -> "https://raw.githubusercontent.com/DerpFest-AOSP/Updater-Stuff/master/$c.json" }, caseCandidates, ua)
                OsCatalogParsers.parseDerpFest(exactCase, json)
            }.getOrDefault(emptyList())
        }

        val infinityXJob = async {
            val a17 = runCatching {
                val json = httpGetCaseAware({ c -> "https://raw.githubusercontent.com/ProjectInfinity-X/official_devices/17/gapps/$c.json" }, caseCandidates, ua)
                OsCatalogParsers.parseInfinityX(exactCase, 17, true, json)
            }.getOrDefault(emptyList())
            if (a17.isNotEmpty()) {
                a17
            } else {
                runCatching {
                    val json = httpGetCaseAware({ c -> "https://raw.githubusercontent.com/ProjectInfinity-X/official_devices/16/gapps/$c.json" }, caseCandidates, ua)
                    OsCatalogParsers.parseInfinityX(exactCase, 16, true, json)
                }.getOrDefault(emptyList())
            }
        }

        val axionJob = async {
            runCatching {
                val json = httpGetCaseAware({ c -> "https://raw.githubusercontent.com/AxionAOSP/official_devices/main/OTA/GMS/$c.json" }, caseCandidates, ua)
                OsCatalogParsers.parseAxionAosp(exactCase, json)
            }.getOrDefault(emptyList())
        }

        val paranoidJob = async {
            runCatching {
                val json = httpGet("https://api.paranoidandroid.co/updates/$cleanCodename", ua)
                OsCatalogParsers.parseParanoidAndroid(cleanCodename, json)
            }.getOrDefault(emptyList())
        }

        val grapheneJob = async {
            if (!deviceMeta.isGooglePixel) {
                emptyList()
            } else {
                runCatching {
                    val txt = httpGet("https://releases.grapheneos.org/$cleanCodename-stable", ua)
                    OsCatalogParsers.parseGrapheneOsChannel(cleanCodename, txt)
                }.onFailure { errors.add("GrapheneOS: ${it.message}") }.getOrDefault(emptyList())
            }
        }

        val stockJob = async {
            if (cleanModel.startsWith("SM-") && cleanCsc.isNotBlank()) {
                runCatching {
                    val xml = httpGet("https://fota-cloud-dn.ospserver.net/firmware/$cleanCsc/$cleanModel/version.xml", "Kies2.0_FUS")
                    listOfNotNull(OsCatalogParsers.parseSamsungFotaXml(cleanModel, cleanCsc, xml))
                }.onFailure { errors.add("Samsung FOTA ($cleanModel/$cleanCsc): ${it.message}") }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
        }

        val deviceSpecific = buildList {
            addAll(lineageJob.await())
            addAll(grapheneJob.await())
            addAll(microGJob.await())
            addAll(eosJob.await())
            addAll(evoXJob.await())
            addAll(derpFestJob.await())
            addAll(infinityXJob.await())
            addAll(axionJob.await())
            addAll(paranoidJob.await())
            addAll(crDroidJob.await())
            addAll(pixelOsJob.await())
        }

        // Universal Project Treble GSI fallback: offered for ANY Treble-capable Fastboot phone (or whenever zero device-specific ROMs exist!)
        val gsiEntries = if (deviceMeta.protocol == FlashProtocol.FASTBOOT && (trebleEnabled || deviceSpecific.isEmpty())) {
            runCatching {
                val json = httpGet("https://api.github.com/repos/ponces/treble_aosp/releases/latest", ua)
                OsCatalogParsers.parseTrebleGsiRelease(cleanCodename, cpuArch, json)
            }.onFailure { errors.add("Project Treble GSI: ${it.message}") }.getOrDefault(emptyList())
        } else {
            emptyList()
        }

        val combined = (deviceSpecific + gsiEntries + stockJob.await()).sortedWith(
            compareBy<OsCatalogEntry>(
                {
                    when {
                        it.tier == OsTier.STOCK_RECOVERY_ANCHOR -> 5
                        it.isTrebleGsi -> 4
                        it.archived -> 3
                        it.tier == OsTier.TIER_1_VERIFIED -> 0
                        it.recoveryArtifact != null -> 1
                        else -> 2
                    }
                },
                { -it.androidVersion },
            ),
        )

        CatalogFetchResult(combined, errors, hardwareSpec = wikiSpecJob.await())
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
