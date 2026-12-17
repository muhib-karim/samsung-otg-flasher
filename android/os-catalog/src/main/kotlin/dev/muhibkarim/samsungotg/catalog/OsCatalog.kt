package dev.muhibkarim.samsungotg.catalog

import com.google.gson.JsonObject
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
import java.util.concurrent.ConcurrentHashMap

enum class OsTier { TIER_1_VERIFIED, TIER_2_ADVANCED, STOCK_RECOVERY_ANCHOR }
enum class ArtifactRole { RECOVERY_IMAGE, OTA_ZIP, GAPPS_ZIP, VBMETA_IMAGE, STOCK_INFO }
enum class GappsPolicy { OPTIONAL_MINDTHEGAPPS, INCLUDED_GAPPS, BUILT_IN_MICROG, SANDBOXED_GPLAY, INCLUDED_STOCK }

data class DeviceHardwareSpec(
    val codename: String, val name: String, val vendor: String, val models: List<String> = emptyList(),
    val installMethod: String = "", val recoveryPartitionName: String = "recovery",
    val bootStackPartitions: List<String> = emptyList(), val isAbDevice: Boolean = false,
    val requiredStockAndroidVersion: String? = null, val downloadBootCombo: String = "", val recoveryBootCombo: String = "",
)
data class GlobalDeviceIndexEntry(
    val vendor: String,
    val name: String,
    val codename: String,
    val protocol: String = "F",
    val ecosystems: List<String> = emptyList(),
    val maxAndroid: Int = 0,
    val models: List<String> = emptyList(),
)
data class EdgeIndexStats(
    val devices: Int,
    val oems: Int,
    val builds: Int,
    val ecosystems: Int,
    val generatedAt: String = "",
    val byProvider: Map<String, Int> = emptyMap(),
)
data class OsArtifact(val role: ArtifactRole, val filename: String, val url: String, val sizeBytes: Long, val sha256Hex: String?, val targetPartition: String = "recovery")
data class OsCatalogEntry(
    val id: String, val provider: String, val title: String, val version: String, val androidVersion: Int,
    val releaseDate: String, val codename: String, val modelFilter: String? = null, val tier: OsTier,
    val summary: String, val recoveryArtifact: OsArtifact? = null, val additionalFlashArtifacts: List<OsArtifact> = emptyList(),
    val otaZipArtifact: OsArtifact? = null, val warnings: List<String> = emptyList(),
    val requiresBootloaderUnlock: Boolean = true, val requiresAndroid12Baseline: Boolean = true,
    val requiredHostStorageGb: Int = 4, val gappsPolicy: GappsPolicy = GappsPolicy.OPTIONAL_MINDTHEGAPPS,
    val archived: Boolean = false, val officialGuideUrl: String? = null, val isTrebleGsi: Boolean = false,
)
data class CatalogFetchResult(val entries: List<OsCatalogEntry>, val sourceErrors: List<String>, val hardwareSpec: DeviceHardwareSpec? = null)

object OsCatalogParsers {
    private val HEX64 = Regex("^[0-9a-fA-F]{64}$")
    private val DATE8 = Regex("20\\d{6}")
    private val WS_REGEX = Regex("\\s+")
    private val KBD_TAG_REGEX = Regex("</?kbd>", RegexOption.IGNORE_CASE)
    private val TO_PC_USB_REGEX = Regex("\\bto(?: a)? PC via USB cable\\b", RegexOption.IGNORE_CASE)
    private val TO_PC_REGEX = Regex("\\bto(?: a)? PC\\b", RegexOption.IGNORE_CASE)
    private val PC_WORD_REGEX = Regex("\\bPC\\b")
    private val BOOT_STACK_REGEX = Regex("partitions:\\s*\\[([^\\]]+)\\]")
    private val REQ_FW_REGEX = Regex("version:\\s*['\"]?([0-9.]+)['\"]?")
    private val VER_V_REGEX = Regex("-v(\\d+)")
    private val VER_DASH_REGEX = Regex("-(\\d{2})\\.\\d+-")
    private val BUILD_ID_REGEX = Regex("^\\d{8,12}$")
    private val FUS_TRIPLET_REGEX = Regex("<latest[^>]*>([^<]+)</latest>", RegexOption.IGNORE_CASE)
    private val FUS_OS_REGEX = Regex("<latest[^>]*o=['\"]([^'\"]+)['\"]", RegexOption.IGNORE_CASE)
    private val YAAP_VER_REGEX = Regex("YAAP-(\\d+)", RegexOption.IGNORE_CASE)
    private val WORD_VERSIONS = mapOf("seventeen" to 17, "sixteen" to 16, "fifteen" to 15, "fourteen" to 14, "thirteen" to 13, "twelve" to 12)

    private fun JsonObject.str(k: String): String = get(k)?.takeIf { !it.isJsonNull }?.asString.orEmpty()
    private fun JsonObject.lng(k: String, def: Long = 0L): Long = runCatching { get(k)?.asLong }.getOrNull() ?: def
    private fun firstArrayObj(json: String, key: String): JsonObject? {
        val root = JsonParser.parseString(json)
        val arr = if (root.isJsonObject) root.asJsonObject.getAsJsonArray(key) else return null
        return if (arr != null && arr.size() > 0 && arr[0].isJsonObject) arr[0].asJsonObject else null
    }
    private fun lineageToAndroid(ver: String): Int = (ver.substringBefore('.').toIntOrNull() ?: 21) - 7
    private fun fmtEpoch(sec: Long): String = if (sec <= 0L) "" else SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(sec * 1000L))
    private fun dateFromName(name: String): String = DATE8.find(name)?.value?.let { "${it.substring(0, 4)}-${it.substring(4, 6)}-${it.substring(6, 8)}" }.orEmpty()
    private fun parseWordAndroid(raw: String): Int = raw.trim().lowercase().let { WORD_VERSIONS[it] ?: it.toIntOrNull() ?: 14 }
    private fun extractGhSha256(a: JsonObject): String? = a.str("digest").takeIf { it.startsWith("sha256:", ignoreCase = true) }?.substringAfter(":")?.trim()?.lowercase()

    fun parseSha256SumText(text: String): String? = text.trim().split(WS_REGEX).firstOrNull()?.takeIf { HEX64.matches(it) }?.lowercase()

    private fun sanitizeWikiInstructions(raw: String): String = raw
        .replace(KBD_TAG_REGEX, "").replace("*", "")
        .replace(TO_PC_USB_REGEX, "via USB cable")
        .replace(TO_PC_REGEX, "via USB")
        .replace(PC_WORD_REGEX, "USB host").replace(WS_REGEX, " ").trim().trim('\'', '"')

    fun parseLineageWikiYaml(codename: String, yaml: String): DeviceHardwareSpec? {
        if (yaml.isBlank()) return null
        fun field(key: String) = Regex("(?m)^${Regex.escape(key)}:\\s*(.+)$").find(yaml)?.groupValues?.get(1)?.trim()?.trim('\'', '"').orEmpty()
        val name = field("name"); val vendor = field("vendor")
        if (name.isBlank() && vendor.isBlank()) return null
        val models = field("models").takeIf { it.startsWith("[") && it.endsWith("]") }
            ?.removeSurrounding("[", "]")?.split(",")?.map { it.trim().trim('\'', '"') }?.filter { it.isNotEmpty() }.orEmpty()
        val bootStack = BOOT_STACK_REGEX.find(field("before_recovery_install"))?.groupValues?.get(1)
            ?.split(",")?.map { it.trim().trim('\'', '"').lowercase() }?.filter { it.isNotEmpty() }.orEmpty()
        val beforeInst = field("before_install")
        val reqFw = if (beforeInst.contains("needs_specific_android_fw", ignoreCase = true)) REQ_FW_REGEX.find(beforeInst)?.groupValues?.get(1) else null
        return DeviceHardwareSpec(
            codename.trim(), name, vendor, models, field("install_method"),
            field("recovery_partition_name").ifBlank { "recovery" }.lowercase(), bootStack,
            field("is_ab_device").equals("true", ignoreCase = true), reqFw,
            sanitizeWikiInstructions(field("download_boot")), sanitizeWikiInstructions(field("recovery_boot")),
        )
    }

    fun parseLineageOemsJson(json: String): List<GlobalDeviceIndexEntry> {
        val root = JsonParser.parseString(json)
        if (!root.isJsonArray) return emptyList()
        return buildList {
            for (oemEl in root.asJsonArray) {
                if (!oemEl.isJsonObject) continue
                val oem = oemEl.asJsonObject
                val vendor = oem.str("name").trim()
                for (dEl in oem.getAsJsonArray("devices") ?: continue) {
                    if (!dEl.isJsonObject) continue
                    val d = dEl.asJsonObject
                    val code = d.str("model").trim(); val name = d.str("name").trim()
                    if (code.isNotEmpty() && name.isNotEmpty()) add(GlobalDeviceIndexEntry(vendor, name, code))
                }
            }
        }
    }

    fun parseLineageV2(codename: String, json: String, hardwareSpec: DeviceHardwareSpec? = null): List<OsCatalogEntry> {
        val root = JsonParser.parseString(json)
        if (!root.isJsonArray || root.asJsonArray.size() == 0) return emptyList()
        val latest = root.asJsonArray[0].asJsonObject
        val version = latest.str("version").ifBlank { return emptyList() }
        val date = latest.str("date")
        val files = latest.getAsJsonArray("files") ?: return emptyList()

        val imgs = linkedMapOf<String, OsArtifact>()
        var otaZip: OsArtifact? = null
        for (el in files) {
            val f = el.asJsonObject
            val name = f.str("filename").takeIf(String::isNotBlank) ?: continue
            val url = f.str("url").takeIf(String::isNotBlank) ?: continue
            val size = f.lng("size"); val sha = f.str("sha256").ifBlank { null }
            val lower = name.lowercase()
            when {
                lower.endsWith(".img") -> lower.removeSuffix(".img").let { p -> imgs[p] = OsArtifact(ArtifactRole.RECOVERY_IMAGE, name, url, size, sha, p) }
                lower.endsWith(".zip") && lower.contains(codename.lowercase()) -> otaZip = OsArtifact(ArtifactRole.OTA_ZIP, name, url, size, sha)
            }
        }
        val rec = listOfNotNull(hardwareSpec?.recoveryPartitionName?.lowercase(), "recovery", "vendor_boot", "boot", "init_boot").firstNotNullOfOrNull { imgs[it] }
        if (rec == null || otaZip == null) return emptyList()
        val extras = hardwareSpec?.bootStackPartitions.orEmpty().filterNot { it.equals(rec.targetPartition, ignoreCase = true) }.mapNotNull { imgs[it] }
        val androidVer = lineageToAndroid(version)
        val meta = DeviceRegistry.resolve(codename)
        val warnings = buildList {
            val reqFw = hardwareSpec?.requiredStockAndroidVersion
            if (reqFw != null) add("Requires Stock Android $reqFw firmware baseline before installing LineageOS $version.")
            else if (meta.requiresExynos9820Android12Baseline) { add("Requires Stock Android 12 firmware baseline before install."); add("Keep target battery >=50% during first reboot.") }
            if (extras.isNotEmpty()) add("Multi-partition Fastboot device: Universal Android Flasher will automatically flash ${extras.joinToString(" + ") { it.filename }} before ${rec.filename}.")
        }
        return listOf(OsCatalogEntry(
            "lineage-$codename-$version-$date", "LineageOS", "LineageOS $version (Official)", version, androidVer, date, codename,
            tier = OsTier.TIER_1_VERIFIED, summary = "Clean, fast AOSP Android $androidVer (de-Googled by default; no Google Play Store unless GApps added). SHA-256 verified.",
            recoveryArtifact = rec, additionalFlashArtifacts = extras, otaZipArtifact = otaZip, warnings = warnings,
            requiresAndroid12Baseline = meta.requiresExynos9820Android12Baseline,
        ))
    }

    fun parseEosV2(codename: String, json: String): List<OsCatalogEntry> {
        val root = JsonParser.parseString(json)
        val builds = if (root.isJsonObject) root.asJsonObject.getAsJsonArray("builds") else null
        if (builds == null) return emptyList()
        val meta = DeviceRegistry.resolve(codename)
        val candidates = builds.mapNotNull { el ->
            val b = el.asJsonObject
            val androidVer = runCatching { b.get("android_version")?.asInt }.getOrNull() ?: return@mapNotNull null
            val files = b.getAsJsonArray("files") ?: return@mapNotNull null
            var rec: OsArtifact? = null; var fallback: OsArtifact? = null; var ota: OsArtifact? = null
            for (fe in files) {
                val f = fe.asJsonObject
                val name = f.str("filename").takeIf(String::isNotBlank) ?: continue
                val url = f.str("url").takeIf(String::isNotBlank) ?: continue
                val ftype = f.str("ftype"); val size = f.lng("size"); val sha = f.str("sha256").ifBlank { null }
                when {
                    ftype.equals("recovery", true) || name.startsWith("recovery-", true) || name.equals("recovery.img", true) -> rec = OsArtifact(ArtifactRole.RECOVERY_IMAGE, name, url, size, sha, "recovery")
                    name.contains("vendor_boot", true) && name.endsWith(".img", true) -> fallback = OsArtifact(ArtifactRole.RECOVERY_IMAGE, name, url, size, sha, "vendor_boot")
                    (name.startsWith("boot-", true) || name.equals("boot.img", true)) && fallback == null -> fallback = OsArtifact(ArtifactRole.RECOVERY_IMAGE, name, url, size, sha, "boot")
                    ftype.equals("OTA", true) || name.endsWith(".zip", true) -> ota = OsArtifact(ArtifactRole.OTA_ZIP, name, url, size, sha)
                }
            }
            val chosen = rec ?: fallback ?: return@mapNotNull null
            val zip = ota ?: return@mapNotNull null
            val ver = b.str("version"); val date = b.str("date"); val ch = b.str("type")
            Triple(androidVer, b.lng("datetime"), OsCatalogEntry(
                "eos-$codename-$ver-a$androidVer-$date", "/e/OS", "/e/OS $ver (Android $androidVer · $ch)", "$ver-a$androidVer", androidVer, date, codename,
                tier = OsTier.TIER_1_VERIFIED, summary = "Privacy-first de-Googled Android $androidVer with MicroG built-in. Official SHA-256 verified recovery + OS package.",
                recoveryArtifact = chosen, otaZipArtifact = zip,
                warnings = if (meta.requiresExynos9820Android12Baseline) listOf("Requires Stock Android 12 firmware baseline before install.") else emptyList(),
                requiresAndroid12Baseline = meta.requiresExynos9820Android12Baseline, gappsPolicy = GappsPolicy.BUILT_IN_MICROG,
            ))
        }
        return candidates.sortedWith(compareByDescending<Triple<Int, Long, OsCatalogEntry>> { it.first }.thenByDescending { it.second })
            .distinctBy { it.first }.map { it.third }
    }

    fun parseCrDroidOta(codename: String, androidVersion: Int, json: String): List<OsCatalogEntry> {
        val item = firstArrayObj(json, "response") ?: return emptyList()
        val filename = item.str("filename").ifBlank { return emptyList() }
        val url = item.str("download").ifBlank { return emptyList() }
        val ver = item.str("version")
        val recUrl = item.str("recovery").trim()
        val rec = if (recUrl.startsWith("http") && recUrl.endsWith(".img", true)) {
            val rn = recUrl.substringAfterLast('/').ifBlank { "recovery.img" }
            val p = when { rn.contains("vendor_boot", true) -> "vendor_boot"; rn.contains("boot", true) && !rn.contains("recovery", true) -> "boot"; else -> "recovery" }
            OsArtifact(ArtifactRole.RECOVERY_IMAGE, rn, recUrl, 67_108_864L, null, p)
        } else null
        val meta = DeviceRegistry.resolve(codename)
        val warnings = buildList {
            add(if (rec == null) "crDroid ships a SHA-256 verified OS zip without a direct .img recovery link. Install LineageOS Recovery (or compatible Custom Recovery) first, then sideload crDroid in Recovery."
            else "Advanced build: recovery image lacks upstream JSON SHA-256; OS zip is SHA-256 verified.")
            if (meta.requiresExynos9820Android12Baseline) add("Requires Stock Android 12 firmware baseline before install.")
        }
        return listOf(OsCatalogEntry(
            "crdroid-$codename-$ver-a$androidVersion", "crDroid", "crDroid $ver (Android $androidVersion · Official)", ver, androidVersion, dateFromName(filename), codename,
            tier = OsTier.TIER_2_ADVANCED, summary = "Feature-rich, highly customizable LineageOS-based Android $androidVersion (no Google Apps by default; optional MindTheGapps supported).",
            recoveryArtifact = rec, otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, filename, url, item.lng("size"), item.str("sha256").ifBlank { null }),
            warnings = warnings, requiresAndroid12Baseline = meta.requiresExynos9820Android12Baseline,
            officialGuideUrl = item.str("forum").trim().takeIf { it.startsWith("http") } ?: "https://crdroid.net/$codename/$androidVersion",
        ))
    }

    fun parseLineageMicroG(codename: String, caddyJson: String, shaByFilename: Map<String, String> = emptyMap()): Pair<List<OsCatalogEntry>, List<String>> {
        val root = JsonParser.parseString(caddyJson)
        if (!root.isJsonArray) return emptyList<OsCatalogEntry>() to emptyList()
        val files = root.asJsonArray.mapNotNull { el ->
            if (!el.isJsonObject) null else el.asJsonObject.let { o -> o.str("name").takeIf { it.isNotBlank() }?.let { it to o.lng("size") } }
        }
        val zipRe = Regex("^lineage-([0-9.]+)-(\\d{8})-microG-${Regex.escape(codename)}\\.zip$", RegexOption.IGNORE_CASE)
        val newest = files.mapNotNull { f -> zipRe.matchEntire(f.first)?.let { Triple(f, it.groupValues[1], it.groupValues[2]) } }.maxByOrNull { it.third }
            ?: return emptyList<OsCatalogEntry>() to emptyList()
        val (zipFile, ver, ymd) = newest
        val prefix = "lineage-$ver-$ymd-microG-$codename-"
        val recFile = listOf("recovery.img", "vendor_boot.img", "boot.img").firstNotNullOfOrNull { s -> files.firstOrNull { it.first.equals("$prefix$s", true) } }
            ?: return emptyList<OsCatalogEntry>() to emptyList()
        val part = when { recFile.first.endsWith("-recovery.img", true) -> "recovery"; recFile.first.endsWith("-vendor_boot.img", true) -> "vendor_boot"; else -> "boot" }
        val baseUrl = "https://download.lineage.microg.org/$codename/"
        val recSha = shaByFilename[recFile.first]; val zipSha = shaByFilename[zipFile.first]
        val neededShas = listOf(recFile.first to recSha, zipFile.first to zipSha).mapNotNull { (n, s) ->
            "$n.sha256sum".takeIf { s == null && files.any { it.first == "$n.sha256sum" } }
        }
        val androidVer = lineageToAndroid(ver)
        val date = "${ymd.substring(0, 4)}-${ymd.substring(4, 6)}-${ymd.substring(6, 8)}"
        val meta = DeviceRegistry.resolve(codename)
        return listOf(OsCatalogEntry(
            "lineage-microg-$codename-$ver-$date", "LineageOS for microG", "LineageOS for microG $ver (Official)", ver, androidVer, date, codename,
            tier = if (recSha != null && zipSha != null) OsTier.TIER_1_VERIFIED else OsTier.TIER_2_ADVANCED,
            summary = "Official LineageOS Android $androidVer with open-source microG + F-Droid pre-installed (no Google bloat; most Play apps work via Aurora Store).",
            recoveryArtifact = OsArtifact(ArtifactRole.RECOVERY_IMAGE, recFile.first, "$baseUrl${recFile.first}", recFile.second, recSha, part),
            otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, zipFile.first, "$baseUrl${zipFile.first}", zipFile.second, zipSha),
            warnings = if (meta.requiresExynos9820Android12Baseline) listOf("Requires Stock Android 12 firmware baseline before install.") else emptyList(),
            requiresAndroid12Baseline = meta.requiresExynos9820Android12Baseline, gappsPolicy = GappsPolicy.BUILT_IN_MICROG,
            officialGuideUrl = "https://lineage.microg.org/",
        )) to neededShas
    }

    fun parseEvolutionX(codename: String, androidVersion: Int, json: String): List<OsCatalogEntry> {
        val item = firstArrayObj(json, "response") ?: return emptyList()
        val filename = item.str("filename").ifBlank { return emptyList() }
        val url = item.str("download").ifBlank { return emptyList() }
        val ver = item.str("version")
        val maintained = item.get("currently_maintained")?.takeIf { !it.isJsonNull }?.asBoolean ?: true
        val date = fmtEpoch(item.lng("timestamp")).ifBlank { dateFromName(filename) }
        val initImgs = item.getAsJsonArray("initial_installation_images")?.mapNotNull { it.asString?.trim()?.lowercase()?.takeIf(String::isNotEmpty) }.orEmpty()
        val chosen = listOf("recovery", "vendor_boot", "boot").firstOrNull { it in initImgs }
        fun evoImg(img: String) = OsArtifact(ArtifactRole.RECOVERY_IMAGE, "evox-$codename-a$androidVersion-$img.img", "https://cdn.evolution-x.org/$codename/$androidVersion/$img.img", 67_108_864L, null, img)
        val extras = initImgs.filter { it != chosen }.map(::evoImg)
        val meta = DeviceRegistry.resolve(codename)
        val warnings = buildList {
            add("Google Play Store & Pixel features are BUILT-IN — do NOT flash MindTheGapps on top of Evolution X.")
            if (extras.isNotEmpty()) add("Multi-partition Fastboot device: flashes ${extras.joinToString(" + ") { "${it.targetPartition}.img" }} before $chosen.img automatically.")
            if (!maintained) add("Archived build: maintainer marked this device unmaintained; security patches may be older.")
            if (meta.requiresExynos9820Android12Baseline) add("Requires Stock Android 12 firmware baseline before install.")
        }
        return listOf(OsCatalogEntry(
            "evox-$codename-$ver-a$androidVersion", "Evolution X", "Evolution X $ver (Android $androidVersion${if (maintained) " · Official" else " · Archived"})",
            ver, androidVersion, date, codename, tier = OsTier.TIER_2_ADVANCED,
            summary = "Pixel-like Android $androidVersion with Google Play Store & customization built-in (no separate GApps zip needed!).",
            recoveryArtifact = chosen?.let(::evoImg), additionalFlashArtifacts = extras,
            otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, filename, url, item.lng("size"), item.str("sha256").ifBlank { null }),
            warnings = warnings, requiresAndroid12Baseline = meta.requiresExynos9820Android12Baseline, requiredHostStorageGb = 6,
            gappsPolicy = GappsPolicy.INCLUDED_GAPPS, archived = !maintained,
            officialGuideUrl = item.str("forum").trim().takeIf { it.startsWith("http") } ?: "https://evolution-x.org/devices/$codename",
        ))
    }

    fun parseDerpFest(codename: String, json: String): List<OsCatalogEntry> {
        val item = firstArrayObj(json, "response") ?: return emptyList()
        val filename = item.str("filename").ifBlank { return emptyList() }
        val url = item.str("url").ifBlank { return emptyList() }
        val ver = item.str("version").removePrefix("v")
        val androidVer = ver.substringBefore('.').toIntOrNull() ?: VER_V_REGEX.find(filename)?.groupValues?.get(1)?.toIntOrNull() ?: 16
        val date = fmtEpoch(item.lng("datetime")).ifBlank { dateFromName(filename) }
        val sha = item.str("id").takeIf { HEX64.matches(it) }?.lowercase()
        val meta = DeviceRegistry.resolve(codename)
        return listOf(OsCatalogEntry(
            "derpfest-$codename-$ver-$date", "DerpFest", "DerpFest $ver (Android $androidVer · Official)", ver.ifBlank { "$androidVer" },
            androidVer, date, codename.lowercase(), tier = OsTier.TIER_2_ADVANCED,
            summary = "Feature-rich Pixel-tuned Android $androidVer with Google Play Store built-in (269+ supported models worldwide).",
            otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, filename, url, item.lng("size"), sha),
            warnings = listOf("Google Play Store is BUILT-IN — do NOT flash MindTheGapps on DerpFest.", "Requires Custom Recovery installed before sideloading."),
            requiresAndroid12Baseline = meta.requiresExynos9820Android12Baseline, requiredHostStorageGb = 6,
            gappsPolicy = GappsPolicy.INCLUDED_GAPPS, officialGuideUrl = "https://derpfest.org/",
        ))
    }

    fun parseInfinityX(codename: String, androidVersion: Int, isGapps: Boolean, json: String): List<OsCatalogEntry> {
        val item = firstArrayObj(json, "response") ?: return emptyList()
        val filename = item.str("filename").ifBlank { return emptyList() }
        val url = item.str("download").ifBlank { return emptyList() }
        val ver = item.str("version")
        val meta = DeviceRegistry.resolve(codename)
        return listOf(OsCatalogEntry(
            "infinityx-$codename-$ver-a$androidVersion-${if (isGapps) "gapps" else "vanilla"}", "Project Infinity X",
            "Project Infinity X $ver (Android $androidVersion · Official)", ver, androidVersion, fmtEpoch(item.lng("timestamp")), codename.lowercase(),
            tier = OsTier.TIER_2_ADVANCED,
            summary = if (isGapps) "Smooth, modern Android $androidVersion with Google Play Store built-in (Samsung, Xiaomi, Realme, Infinix, Tecno, Pixel & Nothing)." else "Smooth, modern Android $androidVersion Vanilla edition (optional MindTheGapps).",
            otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, filename, url, item.lng("size"), null),
            warnings = listOf(if (isGapps) "Google Play Store is BUILT-IN — do NOT flash MindTheGapps on top." else "Vanilla build — optionally select MindTheGapps in Step 2.", "Requires Custom Recovery already installed before sideloading."),
            requiresAndroid12Baseline = meta.requiresExynos9820Android12Baseline, requiredHostStorageGb = 5,
            gappsPolicy = if (isGapps) GappsPolicy.INCLUDED_GAPPS else GappsPolicy.OPTIONAL_MINDTHEGAPPS, officialGuideUrl = "https://projectinfinity-x.com/",
        ))
    }

    fun parseAxionAosp(codename: String, json: String): List<OsCatalogEntry> {
        val item = firstArrayObj(json, "response") ?: return emptyList()
        val filename = item.str("filename").ifBlank { return emptyList() }
        val url = item.str("url").ifBlank { return emptyList() }
        val ver = item.str("version"); val date = fmtEpoch(item.lng("datetime"))
        val meta = DeviceRegistry.resolve(codename)
        return listOf(OsCatalogEntry(
            "axion-$codename-$ver-$date", "AxionAOSP", "AxionAOSP $ver (Android 16 · Official)", ver, 16, date, codename.lowercase(),
            tier = OsTier.TIER_2_ADVANCED, summary = "Performance-focused Android 16 with Google Play Store (GMS) built-in across global brands.",
            otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, filename, url, item.lng("size"), null),
            warnings = listOf("Google Play Store (GMS) is BUILT-IN — do NOT flash MindTheGapps on AxionAOSP.", "Requires Custom Recovery already installed before sideloading."),
            requiresAndroid12Baseline = meta.requiresExynos9820Android12Baseline, requiredHostStorageGb = 5,
            gappsPolicy = GappsPolicy.INCLUDED_GAPPS, officialGuideUrl = "https://github.com/AxionAOSP/official_devices",
        ))
    }

    fun parseParanoidAndroid(codename: String, json: String): List<OsCatalogEntry> {
        val item = firstArrayObj(json, "updates") ?: return emptyList()
        val filename = item.str("filename").ifBlank { return emptyList() }
        val url = item.str("url").ifBlank { return emptyList() }
        val ver = item.str("version").ifBlank { "AOSPA" }; val date = item.str("date")
        val androidVer = when { filename.contains("vauxite", true) -> 15; filename.contains("uvite", true) -> 14; filename.contains("topaz", true) -> 13; else -> 15 }
        val sha = item.str("recovery_sha256").takeIf { it.length == 64 }?.lowercase()
        val meta = DeviceRegistry.resolve(codename)
        return listOf(OsCatalogEntry(
            "aospa-$codename-$ver-$date", "Paranoid Android", "Paranoid Android ($ver · Android $androidVer)", ver, androidVer, date, codename.lowercase(),
            tier = OsTier.TIER_2_ADVANCED, summary = "Refined, Qualcomm-optimized Android $androidVer with Google Play Store built-in.",
            otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, filename, url, item.lng("size", 2_400_000_000L), sha),
            warnings = listOf("Google Play Store is BUILT-IN — do NOT flash MindTheGapps on Paranoid Android.", "Requires Custom Recovery (or Paranoid Android fastboot zip) to install."),
            requiresAndroid12Baseline = meta.requiresExynos9820Android12Baseline, requiredHostStorageGb = 5,
            gappsPolicy = GappsPolicy.INCLUDED_GAPPS, officialGuideUrl = "https://paranoidandroid.co/",
        ))
    }

    fun parseTrebleGsiRelease(codename: String, cpuArch: String, json: String): List<OsCatalogEntry> {
        val root = JsonParser.parseString(json)
        if (!root.isJsonObject) return emptyList()
        val obj = root.asJsonObject
        val tag = obj.str("tag_name")
        val archToken = if (cpuArch.equals("arm", true)) "arm-ab" else "arm64-ab"
        return (obj.getAsJsonArray("assets") ?: return emptyList()).mapNotNull { el ->
            val a = el.asJsonObject
            val name = a.str("name").ifBlank { return@mapNotNull null }
            val url = a.str("browser_download_url").ifBlank { return@mapNotNull null }
            if (!name.lowercase().contains(archToken) || (!name.endsWith(".img.xz") && !name.endsWith(".img"))) return@mapNotNull null
            val isGapps = name.contains("gapps", true)
            val androidVer = VER_DASH_REGEX.find(name)?.groupValues?.get(1)?.toIntOrNull() ?: 16
            OsCatalogEntry(
                "treble-gsi-$codename-$archToken-${if (isGapps) "gapps" else "vanilla"}-$tag", "Project Treble GSI",
                "Universal AOSP $androidVer GSI (${if (isGapps) "Google Play Built-In" else "De-Googled Vanilla"})",
                tag.ifBlank { "$androidVer.0" }, androidVer, tag.removePrefix("v").replace('.', '-').ifBlank { "Latest" }, codename.lowercase(),
                tier = OsTier.TIER_2_ADVANCED, summary = "Universal Project Treble Generic System Image (Android $androidVer · $archToken) for ANY unlockable Treble Android phone. SHA-256 verified.",
                otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, name, url, a.lng("size"), extractGhSha256(a), "system"),
                warnings = listOf(
                    "UNIVERSAL PROJECT TREBLE GSI: Works on thousands of unlockable Android phones even without a device-specific ROM.",
                    "REQUIRED STEPS: 1) Extract .img from .img.xz, 2) Flash stock vbmeta with --disable-verity --disable-verification, 3) Reboot to fastbootd ('fastboot reboot fastboot'), 4) Flash to 'system', 5) Factory reset ('fastboot -w').",
                    if (isGapps) "Google Play Store is BUILT-IN — do NOT flash MindTheGapps." else "Vanilla de-Googled GSI (no Google Play Store).",
                ),
                requiresAndroid12Baseline = false, requiredHostStorageGb = 5,
                gappsPolicy = if (isGapps) GappsPolicy.INCLUDED_GAPPS else GappsPolicy.OPTIONAL_MINDTHEGAPPS,
                officialGuideUrl = "https://github.com/ponces/treble_aosp/releases", isTrebleGsi = true,
            )
        }
    }

    fun parsePixelOs(codename: String, json: String): List<OsCatalogEntry> {
        val root = JsonParser.parseString(json)
        if (!root.isJsonObject) return emptyList()
        val obj = root.asJsonObject
        val url = obj.str("download_link").takeIf { it.startsWith("http") } ?: return emptyList()
        val active = obj.get("active")?.takeIf { !it.isJsonNull }?.asBoolean ?: false
        val androidVer = parseWordAndroid(obj.str("version"))
        val updated = obj.str("last_updated")
        val directZip = url.lowercase().contains(".zip")
        val meta = DeviceRegistry.resolve(codename)
        val warnings = buildList {
            add("Google Play Store is BUILT-IN — do NOT flash MindTheGapps on PixelOS.")
            if (!active) add("Unmaintained archive build ($updated) — newer maintained Android 16 ROMs are recommended instead.")
            if (!directZip) add("PixelOS hosts files in a SourceForge folder — open the official PixelOS link to download.")
        }
        return listOf(OsCatalogEntry(
            "pixelos-$codename-a$androidVer", "PixelOS", "PixelOS Android $androidVer (${if (active) "Official" else "Archived"})",
            "$androidVer.0", androidVer, updated.ifBlank { "Archive" }, codename, tier = OsTier.TIER_2_ADVANCED,
            summary = if (active) "Clean Google Pixel experience on Android $androidVer with Google Play Store built-in." else "Archived PixelOS Android $androidVer build with Google Play Store built-in.",
            otaZipArtifact = if (directZip) OsArtifact(ArtifactRole.OTA_ZIP, "PixelOS_${codename}_a$androidVer.zip", url, 2_200_000_000L, null) else null,
            warnings = warnings, requiresAndroid12Baseline = meta.requiresExynos9820Android12Baseline, requiredHostStorageGb = 5,
            gappsPolicy = GappsPolicy.INCLUDED_GAPPS, archived = !active,
            officialGuideUrl = obj.str("xda").trim().takeIf { it.startsWith("http") } ?: obj.str("archive").trim().takeIf { it.startsWith("http") } ?: "https://pixelos.net/download/$codename",
        ))
    }

    fun parseGrapheneOsChannel(codename: String, channelText: String): List<OsCatalogEntry> {
        val parts = channelText.trim().split(WS_REGEX)
        if (parts.size < 3) return emptyList()
        val buildId = parts[0]; val code = parts[2].lowercase()
        if (code != codename.lowercase() || !BUILD_ID_REGEX.matches(buildId)) return emptyList()
        return listOf(OsCatalogEntry(
            "grapheneos-$code-$buildId", "GrapheneOS", "GrapheneOS $buildId (Official Stable · Pixel Only)", buildId, 16,
            fmtEpoch(parts[1].toLongOrNull() ?: 0L).ifBlank { buildId.take(8) }, code, tier = OsTier.TIER_1_VERIFIED,
            summary = "Hardened privacy & security Android for Google Pixel with Sandboxed Google Play and full bootloader re-lock support.",
            otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, "$code-ota_update-$buildId.zip", "https://releases.grapheneos.org/$code-ota_update-$buildId.zip", 1_800_000_000L, null),
            warnings = listOf(
                "First-time GrapheneOS installation flashes custom Verified Boot (AVB) keys so you can safely RE-LOCK your Pixel bootloader — use grapheneos.org/install/web for initial install.",
                "NEVER flash MindTheGapps on GrapheneOS! Install Sandboxed Google Play cleanly inside the GrapheneOS Apps store after booting.",
            ),
            requiresAndroid12Baseline = false, requiredHostStorageGb = 5, gappsPolicy = GappsPolicy.SANDBOXED_GPLAY,
            officialGuideUrl = "https://grapheneos.org/install/web",
        ))
    }

    fun parseSamsungFotaXml(model: String, csc: String, xml: String): OsCatalogEntry? {
        val versionTriplet = FUS_TRIPLET_REGEX.find(xml)?.groupValues?.get(1)?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val androidVer = FUS_OS_REGEX.find(xml)?.groupValues?.get(1)?.toIntOrNull() ?: 12
        val norm = SamsungSafetyValidator.normalizeModelCode(model)
        val pda = versionTriplet.substringBefore('/')
        return OsCatalogEntry(
            "samsung-stock-$norm-$csc-$pda", "Samsung Official FUS/FOTA", "Official Samsung Stock ($model · $csc)", versionTriplet,
            androidVer, "Official Latest", DeviceRegistry.inferSamsungCodenameFromModel(model) ?: norm.lowercase(), norm,
            OsTier.STOCK_RECOVERY_ANCHOR, "Guaranteed return-to-stock unbrick anchor (PDA $pda · Android $androidVer). Exact model $model only.",
            otaZipArtifact = OsArtifact(ArtifactRole.STOCK_INFO, "${model}_${csc}_${pda}.zip", "https://fota-cloud-dn.ospserver.net/firmware/$csc/$model/version.xml", 5_800_000_000L, null),
            warnings = listOf("When reverting from a Custom OS, flash full CSC_* (NEVER HOME_CSC — causes omr/metadata bootloop).", "Full Stock BL+AP+CP+CSC writes live sboot (~6 GB): requires >=16 GB free host space and a verified USB-C OTG cable or WebUSB browser."),
            requiresBootloaderUnlock = false, requiresAndroid12Baseline = false, requiredHostStorageGb = 16, gappsPolicy = GappsPolicy.INCLUDED_STOCK,
        )
    }

    fun parseMindTheGappsRelease(json: String): Pair<OsArtifact, String?>? {
        val root = JsonParser.parseString(json)
        if (!root.isJsonObject) return null
        val assets = root.asJsonObject.getAsJsonArray("assets") ?: return null
        var zip: OsArtifact? = null; var shaUrl: String? = null
        for (el in assets) {
            val a = el.asJsonObject
            val name = a.str("name").takeIf(String::isNotBlank) ?: continue
            val url = a.str("browser_download_url").takeIf(String::isNotBlank) ?: continue
            when {
                name.endsWith(".zip", true) -> zip = OsArtifact(ArtifactRole.GAPPS_ZIP, name, url, a.lng("size"), extractGhSha256(a), "gapps")
                name.endsWith(".sha256sum", true) || name.endsWith(".sha256", true) -> shaUrl = url
            }
        }
        return zip?.let { it to shaUrl }
    }

    fun parseEdgeDeviceDirectory(json: String): List<GlobalDeviceIndexEntry> {
        val root = JsonParser.parseString(json)
        if (!root.isJsonObject) return emptyList()
        val arr = root.asJsonObject.getAsJsonArray("devices") ?: return emptyList()
        return arr.mapNotNull { el ->
            val o = el.asJsonObject
            val c = o.str("r").ifBlank { o.str("c") }; val n = o.str("n"); val v = o.str("v")
            if (c.isBlank() || n.isBlank()) null
            else GlobalDeviceIndexEntry(
                vendor = v.ifBlank { "Android" },
                name = n,
                codename = c,
                protocol = o.str("p").ifBlank { "F" },
                ecosystems = o.getAsJsonArray("o")?.mapNotNull { e -> e.takeIf { !it.isJsonNull }?.asString } ?: emptyList(),
                maxAndroid = runCatching { o.get("a")?.takeIf { !it.isJsonNull }?.asInt }.getOrNull() ?: 0,
                models = o.getAsJsonArray("m")?.mapNotNull { e -> e.takeIf { !it.isJsonNull }?.asString } ?: emptyList(),
            )
        }
    }

    fun parseEdgeIndexStats(json: String): EdgeIndexStats? {
        val root = JsonParser.parseString(json)
        if (!root.isJsonObject) return null
        val obj = root.asJsonObject
        val stats = obj.getAsJsonObject("stats") ?: return null
        val byProv = linkedMapOf<String, Int>()
        stats.getAsJsonObject("byProvider")?.entrySet()?.forEach { (k, v) ->
            runCatching { v.asInt }.getOrNull()?.let { byProv[k] = it }
        }
        return EdgeIndexStats(
            devices = runCatching { stats.get("devices")?.asInt }.getOrNull() ?: 0,
            oems = runCatching { stats.get("oems")?.asInt }.getOrNull() ?: 0,
            builds = runCatching { stats.get("builds")?.asInt }.getOrNull() ?: 0,
            ecosystems = runCatching { stats.get("ecosystems")?.asInt }.getOrNull() ?: 0,
            generatedAt = obj.str("generatedAt"),
            byProvider = byProv,
        )
    }

    fun parseEdgeMindTheGapps(indexJson: String, androidVersion: Int, cpuArch: String): OsArtifact? {
        val root = JsonParser.parseString(indexJson)
        if (!root.isJsonObject) return null
        val gapps = root.asJsonObject.getAsJsonObject("gapps") ?: return null
        val arch = if (cpuArch.trim().equals("arm", true)) "arm" else "arm64"
        val item = gapps.getAsJsonObject("$androidVersion-$arch") ?: return null
        val fn = item.str("filename"); val url = item.str("url")
        if (fn.isBlank() || url.isBlank()) return null
        return OsArtifact(ArtifactRole.GAPPS_ZIP, fn, url, item.lng("sizeBytes"), item.str("sha256Hex").ifBlank { null }, "gapps")
    }

    private fun parseEdgeArtifact(obj: JsonObject?): OsArtifact? {
        if (obj == null) return null
        val fn = obj.str("filename"); val url = obj.str("url")
        if (fn.isBlank() || url.isBlank()) return null
        val role = runCatching { ArtifactRole.valueOf(obj.str("role")) }.getOrDefault(ArtifactRole.OTA_ZIP)
        return OsArtifact(role, fn, url, obj.lng("sizeBytes"), obj.str("sha256Hex").ifBlank { null }, obj.str("targetPartition").ifBlank { "recovery" })
    }

    fun parseEdgeShardDevice(shardJson: String, codename: String): Pair<List<OsCatalogEntry>, DeviceHardwareSpec?>? {
        val root = JsonParser.parseString(shardJson)
        if (!root.isJsonObject) return null
        val devObj = root.asJsonObject.getAsJsonObject("d")?.getAsJsonObject(codename.trim().lowercase()) ?: return null
        val spec = devObj.get("spec")?.takeIf { it.isJsonObject }?.asJsonObject?.let { s ->
            DeviceHardwareSpec(
                codename = s.str("codename").ifBlank { codename }, name = s.str("name"), vendor = s.str("vendor"),
                models = s.getAsJsonArray("models")?.mapNotNull { it.takeIf { e -> !e.isJsonNull }?.asString } ?: emptyList(),
                installMethod = s.str("installMethod"), recoveryPartitionName = s.str("recoveryPartitionName").ifBlank { "recovery" },
                bootStackPartitions = s.getAsJsonArray("bootStackPartitions")?.mapNotNull { it.takeIf { e -> !e.isJsonNull }?.asString } ?: emptyList(),
                isAbDevice = s.get("isAbDevice")?.takeIf { !it.isJsonNull }?.asBoolean == true,
                requiredStockAndroidVersion = s.str("requiredStockAndroidVersion").ifBlank { null },
                downloadBootCombo = s.str("downloadBootCombo"), recoveryBootCombo = s.str("recoveryBootCombo"),
            )
        }
        val buildsArr = devObj.getAsJsonArray("builds") ?: return null
        val entries = buildsArr.mapNotNull { el ->
            if (!el.isJsonObject) return@mapNotNull null
            val b = el.asJsonObject
            val id = b.str("id"); val prov = b.str("provider"); val title = b.str("title")
            if (id.isBlank() || prov.isBlank()) return@mapNotNull null
            val tier = runCatching { OsTier.valueOf(b.str("tier")) }.getOrDefault(OsTier.TIER_2_ADVANCED)
            val gapps = runCatching { GappsPolicy.valueOf(b.str("gappsPolicy")) }.getOrDefault(GappsPolicy.OPTIONAL_MINDTHEGAPPS)
            val extras = b.getAsJsonArray("additionalFlashArtifacts")?.mapNotNull { ae -> if (ae.isJsonObject) parseEdgeArtifact(ae.asJsonObject) else null } ?: emptyList()
            val warns = b.getAsJsonArray("warnings")?.mapNotNull { w -> w.takeIf { !it.isJsonNull }?.asString } ?: emptyList()
            OsCatalogEntry(
                id = id, provider = prov, title = title, version = b.str("version"),
                androidVersion = b.get("androidVersion")?.takeIf { !it.isJsonNull }?.asInt ?: 15,
                releaseDate = b.str("releaseDate"), codename = b.str("codename").ifBlank { codename },
                tier = tier, summary = b.str("summary"),
                recoveryArtifact = b.get("recoveryArtifact")?.takeIf { it.isJsonObject }?.asJsonObject?.let(::parseEdgeArtifact),
                additionalFlashArtifacts = extras,
                otaZipArtifact = b.get("otaZipArtifact")?.takeIf { it.isJsonObject }?.asJsonObject?.let(::parseEdgeArtifact),
                warnings = warns,
                requiresBootloaderUnlock = b.get("requiresBootloaderUnlock")?.takeIf { !it.isJsonNull }?.asBoolean != false,
                requiresAndroid12Baseline = b.get("requiresAndroid12Baseline")?.takeIf { !it.isJsonNull }?.asBoolean == true,
                requiredHostStorageGb = b.get("requiredHostStorageGb")?.takeIf { !it.isJsonNull }?.asInt ?: 4,
                gappsPolicy = gapps,
                archived = b.get("archived")?.takeIf { !it.isJsonNull }?.asBoolean == true,
                officialGuideUrl = b.str("officialGuideUrl").ifBlank { null },
                isTrebleGsi = b.get("isTrebleGsi")?.takeIf { !it.isJsonNull }?.asBoolean == true,
            )
        }
        return if (entries.isEmpty()) null else entries to spec
    }

    fun parseRisingOs(codename: String, androidVersion: Int, json: String): List<OsCatalogEntry> {
        val item = firstArrayObj(json, "response") ?: return emptyList()
        val fn = item.str("filename"); val dl = item.str("download")
        if (fn.isBlank() || dl.isBlank()) return emptyList()
        val ver = item.str("version"); val low = codename.trim().lowercase()
        return listOf(OsCatalogEntry(
            "rising-$low-$ver-a$androidVersion", "RisingOS Revived", "RisingOS Revived $ver (Android $androidVersion · Official)",
            ver, androidVersion, fmtEpoch(item.lng("timestamp")).ifBlank { dateFromName(fn) }, low, tier = OsTier.TIER_2_ADVANCED,
            summary = "Feature-packed Android $androidVersion with Google Play Store built-in & SHA-256 verified OTA.",
            otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, fn, dl, item.lng("size"), item.str("sha256").ifBlank { null }),
            warnings = listOf("Google Play Store is BUILT-IN — do NOT flash MindTheGapps.", "Requires Custom Recovery already installed before sideloading."),
            requiresAndroid12Baseline = DeviceRegistry.resolve(low).requiresExynos9820Android12Baseline, requiredHostStorageGb = 6,
            gappsPolicy = GappsPolicy.INCLUDED_GAPPS, officialGuideUrl = item.str("forum").ifBlank { "https://github.com/RisingOS-Revived/official_devices" },
        ))
    }

    fun parseYaap(codename: String, json: String): List<OsCatalogEntry> {
        val item = firstArrayObj(json, "response") ?: return emptyList()
        val fn = item.str("filename"); if (fn.isBlank()) return emptyList()
        val av = YAAP_VER_REGEX.find(fn)?.groupValues?.get(1)?.toIntOrNull() ?: 15
        val low = codename.trim().lowercase()
        return listOf(OsCatalogEntry(
            "yaap-$low-a$av-${dateFromName(fn)}", "YAAP", "YAAP $av (Android $av · Official)",
            "$av", av, fmtEpoch(item.lng("datetime")).ifBlank { dateFromName(fn) }, low, tier = OsTier.TIER_2_ADVANCED,
            summary = "Minimal, rock-solid AOSP Android $av with Google Play Store built-in.",
            otaZipArtifact = OsArtifact(ArtifactRole.OTA_ZIP, fn, "https://mirror.codebucket.de/yaap/$codename/$fn", 0L, null),
            warnings = listOf("Google Play Store is BUILT-IN — do NOT flash MindTheGapps.", "Requires Custom Recovery already installed before sideloading."),
            requiresAndroid12Baseline = DeviceRegistry.resolve(low).requiresExynos9820Android12Baseline, requiredHostStorageGb = 6,
            gappsPolicy = GappsPolicy.INCLUDED_GAPPS, officialGuideUrl = "https://github.com/yaap",
        ))
    }
}

class OsCatalogClient(
    private val httpGet: suspend (url: String, userAgent: String) -> String = ::defaultHttpGet,
    private val edgeBaseUrl: String = EDGE_CATALOG_BASE_URL,
) {
    private val ua = "universal-android-flasher/${AppUpdateChecker.CLIENT_VERSION}"
    @Volatile private var edgeIndexCache: Pair<Long, String>? = null
    private val edgeShardCache = ConcurrentHashMap<String, Pair<Long, String>>()
    private val edgeTtlMs = 60L * 60L * 1000L

    private suspend fun getEdgeIndexJson(): String? {
        val now = System.currentTimeMillis()
        edgeIndexCache?.let { (ts, body) -> if (now - ts < edgeTtlMs) return body }
        val fresh = runCatching { httpGet("$edgeBaseUrl/index.json", ua) }.getOrNull() ?: return null
        edgeIndexCache = now to fresh
        return fresh
    }

    private suspend fun getEdgeShardJson(shardKey: String): String? {
        val now = System.currentTimeMillis()
        edgeShardCache[shardKey]?.let { (ts, body) -> if (now - ts < edgeTtlMs) return body }
        val fresh = runCatching { httpGet("$edgeBaseUrl/shards/$shardKey.json", ua) }.getOrNull() ?: return null
        edgeShardCache[shardKey] = now to fresh
        return fresh
    }

    suspend fun fetchGlobalDeviceDirectory(): List<GlobalDeviceIndexEntry> = fetchGlobalDeviceDirectoryWithStats().first

    suspend fun fetchGlobalDeviceDirectoryWithStats(): Pair<List<GlobalDeviceIndexEntry>, EdgeIndexStats?> {
        val edgeJson = getEdgeIndexJson()
        if (!edgeJson.isNullOrBlank()) {
            val edgeList = runCatching { OsCatalogParsers.parseEdgeDeviceDirectory(edgeJson) }.getOrNull()
            val stats = runCatching { OsCatalogParsers.parseEdgeIndexStats(edgeJson) }.getOrNull()
            if (!edgeList.isNullOrEmpty()) return edgeList to stats
        }
        val fallback = runCatching { OsCatalogParsers.parseLineageOemsJson(httpGet("https://download.lineageos.org/api/v2/oems", ua)) }.getOrDefault(emptyList())
        return fallback to null
    }

    private suspend fun getCaseAware(urlFor: (String) -> String, candidates: List<String>): String {
        var last: Throwable? = null
        for (c in candidates) try { return httpGet(urlFor(c), ua) } catch (t: Throwable) { last = t }
        throw last ?: IllegalStateException("Not found")
    }

    private suspend fun fetchFirst(
        candidates: List<String>,
        branches: List<Pair<(String) -> String, (String) -> List<OsCatalogEntry>>>,
        errTag: String? = null,
        errors: MutableList<String>? = null,
    ): List<OsCatalogEntry> {
        var lastErr: Throwable? = null
        for ((urlFor, parse) in branches) {
            val res = runCatching { parse(getCaseAware(urlFor, candidates)) }.onFailure { lastErr = it }.getOrDefault(emptyList())
            if (res.isNotEmpty()) return res
        }
        if (errTag != null && lastErr != null) errors?.add("$errTag: ${lastErr?.message}")
        return emptyList()
    }

    suspend fun fetchCatalogForDevice(
        codename: String, model: String, salesCode: String = "", rawCodename: String = "", trebleEnabled: Boolean = false, cpuArch: String = "arm64", forceLive: Boolean = false,
    ): CatalogFetchResult = coroutineScope {
        val clean = codename.trim().lowercase()
        val exact = rawCodename.trim().ifBlank { codename.trim() }
        val cases = listOf(exact, clean, exact.replaceFirstChar { it.uppercase() }).distinct().filter(String::isNotBlank)
        val cleanModel = model.trim().uppercase()
        val cleanCsc = salesCode.trim().uppercase()
        val meta = DeviceRegistry.resolve(clean, cleanModel)
        val errors = java.util.Collections.synchronizedList(mutableListOf<String>())

        val stockJob = async {
            if (cleanModel.startsWith("SM-") && cleanCsc.isNotBlank()) {
                runCatching { listOfNotNull(OsCatalogParsers.parseSamsungFotaXml(cleanModel, cleanCsc, httpGet("https://fota-cloud-dn.ospserver.net/firmware/$cleanCsc/$cleanModel/version.xml", "Kies2.0_FUS"))) }
                    .onFailure { errors.add("Samsung FOTA ($cleanModel/$cleanCsc): ${it.message}") }.getOrDefault(emptyList())
            } else emptyList()
        }

        // Fast Path (<15ms): Sharded Universal Edge Catalog (zero rate-limits, 15+ ecosystems pre-indexed!)
        if (!forceLive && clean.isNotBlank() && clean != "unknown") {
            val shardKey = clean.first().takeIf { it.isLetterOrDigit() }?.toString() ?: "_"
            val edgePair = getEdgeShardJson(shardKey)?.let { runCatching { OsCatalogParsers.parseEdgeShardDevice(it, clean) }.getOrNull() }
            if (edgePair != null && edgePair.first.isNotEmpty()) {
                val combined = (edgePair.first + stockJob.await()).sortedWith(compareBy({
                    when {
                        it.tier == OsTier.STOCK_RECOVERY_ANCHOR -> 5
                        it.isTrebleGsi -> 4
                        it.archived -> 3
                        it.tier == OsTier.TIER_1_VERIFIED -> 0
                        it.recoveryArtifact != null -> 1
                        else -> 2
                    }
                }, { -it.androidVersion }))
                return@coroutineScope CatalogFetchResult(combined, errors, edgePair.second)
            }
        }

        val wikiJob = async { runCatching { OsCatalogParsers.parseLineageWikiYaml(exact, getCaseAware({ "https://raw.githubusercontent.com/LineageOS/lineage_wiki/main/_data/devices/$it.yml" }, cases)) }.getOrNull() }
        val jobs = listOf(
            async {
                val spec = wikiJob.await()
                fetchFirst(listOf(clean, exact).distinct(), listOf({ c: String -> "https://download.lineageos.org/api/v2/devices/$c/builds" } to { j: String -> OsCatalogParsers.parseLineageV2(clean, j, spec) }), "LineageOS", errors)
            },
            async {
                if (!meta.isGooglePixel) emptyList() else runCatching { OsCatalogParsers.parseGrapheneOsChannel(clean, httpGet("https://releases.grapheneos.org/$clean-stable", ua)) }
                    .onFailure { errors.add("GrapheneOS: ${it.message}") }.getOrDefault(emptyList())
            },
            async {
                runCatching {
                    val json = httpGet("https://download.lineage.microg.org/$clean/", ua)
                    val (init, shas) = OsCatalogParsers.parseLineageMicroG(clean, json)
                    if (init.isEmpty() || shas.isEmpty()) init else {
                        val resolved = shas.mapNotNull { s ->
                            runCatching { OsCatalogParsers.parseSha256SumText(httpGet("https://download.lineage.microg.org/$clean/$s", ua))?.let { s.removeSuffix(".sha256sum") to it } }.getOrNull()
                        }.toMap()
                        OsCatalogParsers.parseLineageMicroG(clean, json, resolved).first
                    }
                }.onFailure { errors.add("LineageOS for microG: ${it.message}") }.getOrDefault(emptyList())
            },
            async { runCatching { OsCatalogParsers.parseEosV2(clean, httpGet("https://images.ecloud.global/api/v2/devices/$clean/downloads", ua)) }.onFailure { errors.add("/e/OS: ${it.message}") }.getOrDefault(emptyList()) },
            async { fetchFirst(cases, listOf({ c: String -> "https://raw.githubusercontent.com/Evolution-X/OTA/cnb/builds/$c.json" } to { j: String -> OsCatalogParsers.parseEvolutionX(clean, 17, j) }, { c: String -> "https://raw.githubusercontent.com/Evolution-X/OTA/bka/builds/$c.json" } to { j: String -> OsCatalogParsers.parseEvolutionX(clean, 16, j) }, { c: String -> "https://raw.githubusercontent.com/Evolution-X/OTA/vic/builds/$c.json" } to { j: String -> OsCatalogParsers.parseEvolutionX(clean, 15, j) }), "Evolution X", errors) },
            async { fetchFirst(cases, listOf({ c: String -> "https://raw.githubusercontent.com/DerpFest-AOSP/Updater-Stuff/master/$c.json" } to { j: String -> OsCatalogParsers.parseDerpFest(exact, j) })) },
            async { fetchFirst(cases, listOf({ c: String -> "https://raw.githubusercontent.com/ProjectInfinity-X/official_devices/17/gapps/$c.json" } to { j: String -> OsCatalogParsers.parseInfinityX(exact, 17, true, j) }, { c: String -> "https://raw.githubusercontent.com/ProjectInfinity-X/official_devices/16/gapps/$c.json" } to { j: String -> OsCatalogParsers.parseInfinityX(exact, 16, true, j) })) },
            async { fetchFirst(cases, listOf({ c: String -> "https://raw.githubusercontent.com/AxionAOSP/official_devices/main/OTA/GMS/$c.json" } to { j: String -> OsCatalogParsers.parseAxionAosp(exact, j) })) },
            async { runCatching { OsCatalogParsers.parseParanoidAndroid(clean, httpGet("https://api.paranoidandroid.co/updates/$clean", ua)) }.getOrDefault(emptyList()) },
            async { fetchFirst(cases, listOf({ c: String -> "https://raw.githubusercontent.com/crdroidandroid/android_vendor_crDroidOTA/16.0/$c.json" } to { j: String -> OsCatalogParsers.parseCrDroidOta(clean, 16, j) }, { c: String -> "https://raw.githubusercontent.com/crdroidandroid/android_vendor_crDroidOTA/15.0/$c.json" } to { j: String -> OsCatalogParsers.parseCrDroidOta(clean, 15, j) }), "crDroid", errors) },
            async { fetchFirst(cases, listOf({ c: String -> "https://raw.githubusercontent.com/PixelOS-AOSP/official_devices/sixteen/API/devices/$c.json" } to { j: String -> OsCatalogParsers.parsePixelOs(clean, j) }, { c: String -> "https://raw.githubusercontent.com/PixelOS-AOSP/official_devices/fifteen/API/devices/$c.json" } to { j: String -> OsCatalogParsers.parsePixelOs(clean, j) }), "PixelOS", errors) },
            async { fetchFirst(cases, listOf({ c: String -> "https://raw.githubusercontent.com/RisingOS-Revived/official_devices/fifteen/OTA/device/GAPPS/$c.json" } to { j: String -> OsCatalogParsers.parseRisingOs(exact, 15, j) })) },
            async { fetchFirst(cases, listOf({ c: String -> "https://raw.githubusercontent.com/yaap/ota-info/full-signed/$c/$c.json" } to { j: String -> OsCatalogParsers.parseYaap(exact, j) })) },
        )

        val specific = jobs.flatMap { it.await() }
        val gsis = if (meta.protocol == FlashProtocol.FASTBOOT && (trebleEnabled || specific.isEmpty())) {
            runCatching { OsCatalogParsers.parseTrebleGsiRelease(clean, cpuArch, httpGet("https://api.github.com/repos/ponces/treble_aosp/releases/latest", ua)) }
                .onFailure { errors.add("Project Treble GSI: ${it.message}") }.getOrDefault(emptyList())
        } else emptyList()

        val combined = (specific + gsis + stockJob.await()).sortedWith(compareBy({
            when {
                it.tier == OsTier.STOCK_RECOVERY_ANCHOR -> 5
                it.isTrebleGsi -> 4
                it.archived -> 3
                it.tier == OsTier.TIER_1_VERIFIED -> 0
                it.recoveryArtifact != null -> 1
                else -> 2
            }
        }, { -it.androidVersion }))
        CatalogFetchResult(combined, errors, wikiJob.await())
    }

    suspend fun fetchMindTheGapps(androidVersion: Int, cpuArch: String = "arm64"): OsArtifact? {
        getEdgeIndexJson()?.let { idx ->
            runCatching { OsCatalogParsers.parseEdgeMindTheGapps(idx, androidVersion, cpuArch) }.getOrNull()?.let { return it }
        }
        val arch = if (cpuArch.trim().equals("arm", true)) "arm" else "arm64"
        val verTag = if (androidVersion == 12) "12.1.0" else "$androidVersion.0.0"
        val (art, shaUrl) = OsCatalogParsers.parseMindTheGappsRelease(httpGet("https://api.github.com/repos/MindTheGapps/$verTag-$arch/releases/latest", ua)) ?: return null
        if (!art.sha256Hex.isNullOrBlank() || shaUrl.isNullOrBlank()) return art
        val sha = runCatching { OsCatalogParsers.parseSha256SumText(httpGet(shaUrl, ua)) }.getOrNull()
        return art.copy(sha256Hex = sha)
    }

    companion object {
        const val EDGE_CATALOG_BASE_URL = "https://muhib-karim.github.io/universal-android-flasher/catalog"
        suspend fun defaultHttpGet(urlStr: String, userAgent: String): String = withContext(Dispatchers.IO) {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"; connectTimeout = 12_000; readTimeout = 15_000; instanceFollowRedirects = true
                setRequestProperty("User-Agent", userAgent); setRequestProperty("Accept", "application/json, application/xml, */*")
            }
            try {
                if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } finally { conn.disconnect() }
        }
    }
}
