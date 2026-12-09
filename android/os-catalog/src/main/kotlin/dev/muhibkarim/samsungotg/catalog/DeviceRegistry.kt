package dev.muhibkarim.samsungotg.catalog

import dev.muhibkarim.samsungotg.loke.SamsungSafetyValidator

enum class FlashProtocol {
    SAMSUNG_ODIN,
    FASTBOOT,
}

enum class SamsungButtonStyle {
    /** Dedicated Bixby key (Galaxy S8, S9, S10, Note 8, Note 9): Vol Down + Bixby while plugging USB. */
    BIXBY_VOL_DOWN,
    /** No Bixby key (Galaxy S20–S24, Note 10/20, A/M series, Tab S): Vol Up + Vol Down while plugging USB. */
    VOL_UP_VOL_DOWN,
}

enum class UnlockMethodType {
    /** Samsung global/Korea/HK models (pre-One UI 8): OEM unlocking toggle + Download Mode long-press Volume Up. */
    SAMSUNG_ODIN_TOGGLE,
    /** Direct standard Fastboot unlock (`fastboot flashing unlock`): Unlocked Pixel, Nothing, Global OnePlus. */
    FASTBOOT_DIRECT,
    /** Requires official manufacturer unlock code/portal: Motorola, Sony Xperia, Fairphone. */
    OEM_PORTAL_KEY,
    /** Xiaomi / Redmi / POCO: Xiaomi Community app permission + Mi Account bind + 7–30 day wait period. */
    XIAOMI_WAIT_PERIOD,
    /** Official unlock discontinued or permanently locked carrier hardware (US/CA/JP Samsung, ASUS Zenfone). */
    CARRIER_OR_VENDOR_LOCKED,
}

data class DeviceProfileMeta(
    val vendor: String,
    val displayName: String,
    val canonicalCodename: String,
    val protocol: FlashProtocol,
    val samsungButtonStyle: SamsungButtonStyle? = null,
    val requiresExynos9820Android12Baseline: Boolean = false,
    val hasKnoxFuse: Boolean = false,
    val minTargetBatteryPercent: Int = 30,
    val isLockedCarrierVariant: Boolean = false,
    val isChinaHkSnapdragonSamsung: Boolean = false,
    val hardwareVerified: Boolean = false,
    val unlockMethod: UnlockMethodType = UnlockMethodType.FASTBOOT_DIRECT,
    val vendorUnlockNote: String = "",
    val regionalWarnings: List<String> = emptyList(),
    val neverRelockWarning: String = NEVER_RELOCK_CUSTOM_ROM_WARNING,
) {
    val isGooglePixel: Boolean
        get() = vendor.equals("Google", ignoreCase = true)

    fun unlockButtonCombo(): String = when {
        protocol == FlashProtocol.FASTBOOT -> "Press Volume Up + Power on the phone when prompted"
        samsungButtonStyle == SamsungButtonStyle.BIXBY_VOL_DOWN -> "Hold Volume Down + Bixby (bottom 2 buttons on the LEFT edge) right as it restarts (keep USB plugged in), then long-press Volume Up"
        else -> "Hold Volume Up + Volume Down right as it restarts (keep USB plugged in), then long-press Volume Up"
    }

    fun recoveryHoldOnlyButtons(): String = when {
        protocol == FlashProtocol.FASTBOOT -> ""
        samsungButtonStyle == SamsungButtonStyle.BIXBY_VOL_DOWN -> "Volume Up + Bixby + Power (top-left + bottom-left + right)"
        else -> "Volume Up + Power"
    }

    fun recoveryButtonCombo(): String = when {
        protocol == FlashProtocol.FASTBOOT -> "Device reboots into Recovery automatically (or select 'Recovery mode' with Volume + Power)"
        samsungButtonStyle == SamsungButtonStyle.BIXBY_VOL_DOWN -> "Hold Volume Down + Power until screen turns black, then immediately hold Volume Up + Bixby + Power"
        else -> "Hold Volume Down + Power until screen turns black, then immediately hold Volume Up + Power"
    }

    companion object {
        const val NEVER_RELOCK_CUSTOM_ROM_WARNING =
            "NEVER re-lock your bootloader while running LineageOS, /e/OS, Evolution X, crDroid, or PixelOS — re-locking on an unsigned custom OS causes an immediate boot failure. Only Stock firmware (or GrapheneOS on Google Pixel) can safely re-lock."
    }
}

/**
 * Universal multi-vendor device registry covering Samsung Galaxy families (S8–S24, Note, A, Tab)
 * and standard Fastboot Android brands (Google Pixel, Fairphone, Nothing, OnePlus, Motorola, Xiaomi, Sony, ASUS).
 * Unknown devices pass through dynamically using their live `ro.product.device` / `getvar product` codename.
 */
object DeviceRegistry {
    private data class SamsungModelEntry(
        val codename: String,
        val displayName: String,
        val buttonStyle: SamsungButtonStyle,
        val exynos9820Baseline: Boolean = false,
    )

    private val SAMSUNG_MODELS: Map<String, SamsungModelEntry> = mapOf(
        // Galaxy S8 / Note 8
        "G950F" to SamsungModelEntry("dreamlte", "Galaxy S8", SamsungButtonStyle.BIXBY_VOL_DOWN),
        "G955F" to SamsungModelEntry("dream2lte", "Galaxy S8+", SamsungButtonStyle.BIXBY_VOL_DOWN),
        "N950F" to SamsungModelEntry("greatlte", "Galaxy Note 8", SamsungButtonStyle.BIXBY_VOL_DOWN),
        // Galaxy S9 / Note 9
        "G960F" to SamsungModelEntry("starlte", "Galaxy S9", SamsungButtonStyle.BIXBY_VOL_DOWN),
        "G965F" to SamsungModelEntry("star2lte", "Galaxy S9+", SamsungButtonStyle.BIXBY_VOL_DOWN),
        "N960F" to SamsungModelEntry("crownlte", "Galaxy Note 9", SamsungButtonStyle.BIXBY_VOL_DOWN),
        // Galaxy S10 family (Exynos 9820)
        "G970F" to SamsungModelEntry("beyond0lte", "Galaxy S10e", SamsungButtonStyle.BIXBY_VOL_DOWN, exynos9820Baseline = true),
        "G970N" to SamsungModelEntry("beyond0lte", "Galaxy S10e", SamsungButtonStyle.BIXBY_VOL_DOWN, exynos9820Baseline = true),
        "G973F" to SamsungModelEntry("beyond1lte", "Galaxy S10", SamsungButtonStyle.BIXBY_VOL_DOWN, exynos9820Baseline = true),
        "G973N" to SamsungModelEntry("beyond1lte", "Galaxy S10", SamsungButtonStyle.BIXBY_VOL_DOWN, exynos9820Baseline = true),
        "G975F" to SamsungModelEntry("beyond2lte", "Galaxy S10+", SamsungButtonStyle.BIXBY_VOL_DOWN, exynos9820Baseline = true),
        "G975N" to SamsungModelEntry("beyond2lte", "Galaxy S10+", SamsungButtonStyle.BIXBY_VOL_DOWN, exynos9820Baseline = true),
        "G977B" to SamsungModelEntry("beyondx", "Galaxy S10 5G", SamsungButtonStyle.BIXBY_VOL_DOWN, exynos9820Baseline = true),
        "G977N" to SamsungModelEntry("beyondx", "Galaxy S10 5G", SamsungButtonStyle.BIXBY_VOL_DOWN, exynos9820Baseline = true),
        // Galaxy Note 10 family (Exynos 9820/9825, no Bixby key)
        "N970F" to SamsungModelEntry("d1", "Galaxy Note 10", SamsungButtonStyle.VOL_UP_VOL_DOWN, exynos9820Baseline = true),
        "N975F" to SamsungModelEntry("d2s", "Galaxy Note 10+", SamsungButtonStyle.VOL_UP_VOL_DOWN, exynos9820Baseline = true),
        "N976B" to SamsungModelEntry("d2x", "Galaxy Note 10+ 5G", SamsungButtonStyle.VOL_UP_VOL_DOWN, exynos9820Baseline = true),
        // Galaxy S20 / S20 FE / Note 20
        "G980F" to SamsungModelEntry("x1s", "Galaxy S20", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "G981B" to SamsungModelEntry("x1s", "Galaxy S20 5G", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "G985F" to SamsungModelEntry("y2s", "Galaxy S20+", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "G986B" to SamsungModelEntry("y2s", "Galaxy S20+ 5G", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "G988B" to SamsungModelEntry("z3s", "Galaxy S20 Ultra", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "G780G" to SamsungModelEntry("r8q", "Galaxy S20 FE", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "G781B" to SamsungModelEntry("r8q", "Galaxy S20 FE 5G", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "N980F" to SamsungModelEntry("c1s", "Galaxy Note 20", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "N985F" to SamsungModelEntry("c2s", "Galaxy Note 20 Ultra", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        // Galaxy S21 / S22 / S23
        "G991B" to SamsungModelEntry("o1s", "Galaxy S21", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "G996B" to SamsungModelEntry("t2s", "Galaxy S21+", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "G998B" to SamsungModelEntry("p3s", "Galaxy S21 Ultra", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "G990B" to SamsungModelEntry("r9q", "Galaxy S21 FE", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "S901B" to SamsungModelEntry("r0s", "Galaxy S22", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "S906B" to SamsungModelEntry("g0s", "Galaxy S22+", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "S908B" to SamsungModelEntry("b0s", "Galaxy S22 Ultra", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "S911B" to SamsungModelEntry("dm1q", "Galaxy S23", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "S916B" to SamsungModelEntry("dm2q", "Galaxy S23+", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "S918B" to SamsungModelEntry("dm3q", "Galaxy S23 Ultra", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        // Popular Galaxy A / Tab series with official LineageOS / /e/OS
        "A346B" to SamsungModelEntry("a34x", "Galaxy A34 5G", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "A525F" to SamsungModelEntry("a52q", "Galaxy A52", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "A528B" to SamsungModelEntry("a52sxq", "Galaxy A52s 5G", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "A725F" to SamsungModelEntry("a72q", "Galaxy A72", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "A715F" to SamsungModelEntry("a71", "Galaxy A71", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "A536B" to SamsungModelEntry("a53x", "Galaxy A53 5G", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "A546B" to SamsungModelEntry("a54x", "Galaxy A54 5G", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "T720" to SamsungModelEntry("gts4lvwifi", "Galaxy Tab S5e Wi-Fi", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "T725" to SamsungModelEntry("gts4lv", "Galaxy Tab S5e LTE", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "P610" to SamsungModelEntry("gta4xlwifi", "Galaxy Tab S6 Lite Wi-Fi", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "P615" to SamsungModelEntry("gta4xl", "Galaxy Tab S6 Lite LTE", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "T870" to SamsungModelEntry("gts7lwifi", "Galaxy Tab S7 Wi-Fi", SamsungButtonStyle.VOL_UP_VOL_DOWN),
        "T970" to SamsungModelEntry("gts7xlwifi", "Galaxy Tab S7+ Wi-Fi", SamsungButtonStyle.VOL_UP_VOL_DOWN),
    )

    /** Devices physically end-to-end flash-tested on real hardware by the maintainer. */
    private val HARDWARE_VERIFIED_CODENAMES = setOf("beyond2lte")

    private val EXYNOS_9820_CODENAMES = setOf(
        "beyond0lte", "beyond1lte", "beyond2lte", "beyondx", "d1", "d2s", "d2x",
    )

    private val BIXBY_KEY_CODENAMES = setOf(
        "dreamlte", "dream2lte", "greatlte", "starlte", "star2lte", "crownlte",
        "beyond0lte", "beyond1lte", "beyond2lte", "beyondx",
    )

    private val FRIENDLY_FASTBOOT_CODENAMES: Map<String, Pair<String, String>> = mapOf(
        // Google Pixel (Fastboot)
        "tokay" to ("Google" to "Pixel 9"),
        "caiman" to ("Google" to "Pixel 9 Pro"),
        "komodo" to ("Google" to "Pixel 9 Pro XL"),
        "comet" to ("Google" to "Pixel 9 Pro Fold"),
        "shiba" to ("Google" to "Pixel 8"),
        "husky" to ("Google" to "Pixel 8 Pro"),
        "akita" to ("Google" to "Pixel 8a"),
        "felix" to ("Google" to "Pixel Fold"),
        "tangorpro" to ("Google" to "Pixel Tablet"),
        "panther" to ("Google" to "Pixel 7"),
        "cheetah" to ("Google" to "Pixel 7 Pro"),
        "lynx" to ("Google" to "Pixel 7a"),
        "oriole" to ("Google" to "Pixel 6"),
        "raven" to ("Google" to "Pixel 6 Pro"),
        "bluejay" to ("Google" to "Pixel 6a"),
        "barbet" to ("Google" to "Pixel 5a"),
        "redfin" to ("Google" to "Pixel 5"),
        "bramble" to ("Google" to "Pixel 4a 5G"),
        "sunfish" to ("Google" to "Pixel 4a"),
        // Fairphone
        "fp5" to ("Fairphone" to "Fairphone 5"),
        "fp4" to ("Fairphone" to "Fairphone 4"),
        "fp3" to ("Fairphone" to "Fairphone 3"),
        // Nothing
        "pacman" to ("Nothing" to "Nothing Phone (2a)"),
        "pong" to ("Nothing" to "Nothing Phone (2)"),
        "spacewar" to ("Nothing" to "Nothing Phone (1)"),
        // OnePlus
        "waffle" to ("OnePlus" to "OnePlus 12"),
        "salami" to ("OnePlus" to "OnePlus 11"),
        "ne2213" to ("OnePlus" to "OnePlus 10 Pro"),
        "lemonades" to ("OnePlus" to "OnePlus 9R"),
        "lemonadep" to ("OnePlus" to "OnePlus 9 Pro"),
        "lemonade" to ("OnePlus" to "OnePlus 9"),
        "kebab" to ("OnePlus" to "OnePlus 8T"),
        "instantnoodlep" to ("OnePlus" to "OnePlus 8 Pro"),
        "instantnoodle" to ("OnePlus" to "OnePlus 8"),
        "hotdog" to ("OnePlus" to "OnePlus 7T Pro"),
        "hotdogb" to ("OnePlus" to "OnePlus 7T"),
        "guacamole" to ("OnePlus" to "OnePlus 7 Pro"),
        "guacamoleb" to ("OnePlus" to "OnePlus 7"),
        "avicii" to ("OnePlus" to "OnePlus Nord"),
        // Xiaomi / POCO / Redmi
        "beryllium" to ("Xiaomi" to "POCO F1"),
        "alioth" to ("Xiaomi" to "POCO F3"),
        "munch" to ("Xiaomi" to "POCO F4"),
        "marble" to ("Xiaomi" to "POCO F5"),
        "surya" to ("Xiaomi" to "POCO X3 NFC"),
        "vayu" to ("Xiaomi" to "POCO X3 Pro"),
        "umi" to ("Xiaomi" to "Mi 10"),
        "renoir" to ("Xiaomi" to "Mi 11 Lite 5G"),
        "sweet" to ("Xiaomi" to "Redmi Note 10 Pro"),
        "spes" to ("Xiaomi" to "Redmi Note 11"),
        "tapas" to ("Xiaomi" to "Redmi Note 12"),
        "garnet" to ("Xiaomi" to "Redmi Note 13 Pro 5G"),
        // Motorola
        "berlin" to ("Motorola" to "Edge 20"),
        "dubai" to ("Motorola" to "Edge 30"),
        "rtwo" to ("Motorola" to "Edge 40 Pro"),
        "devon" to ("Motorola" to "Moto G32"),
        "hawao" to ("Motorola" to "Moto G42"),
        "rhode" to ("Motorola" to "Moto G52"),
        "rhodep" to ("Motorola" to "Moto G82 5G"),
        "bangkk" to ("Motorola" to "Moto G84 5G"),
        // Sony Xperia
        "pdx215" to ("Sony" to "Xperia 1 III"),
        "pdx223" to ("Sony" to "Xperia 1 IV"),
        "pdx234" to ("Sony" to "Xperia 1 V"),
        "pdx214" to ("Sony" to "Xperia 5 III"),
        "pdx224" to ("Sony" to "Xperia 5 IV"),
        "pdx237" to ("Sony" to "Xperia 5 V"),
        // ASUS
        "sake" to ("ASUS" to "Zenfone 8"),
        "ai2202" to ("ASUS" to "Zenfone 9"),
        "ai2302" to ("ASUS" to "Zenfone 10"),
    )

    fun inferSamsungCodenameFromModel(model: String): String? {
        val norm = SamsungSafetyValidator.normalizeModelCode(model)
        return SAMSUNG_MODELS[norm]?.codename
    }

    /** Matches a cached OS .zip filename (e.g. `lineage-23.2-...-beyond2lte-signed.zip`) back to `(SM-model, codename)`. */
    fun inferSamsungFromFilename(filename: String): Pair<String, String>? {
        val tokens = filename.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }.toSet()
        for ((modelKey, entry) in SAMSUNG_MODELS) {
            if (entry.codename in tokens) {
                return "SM-$modelKey" to entry.codename
            }
        }
        return null
    }

    /** Resolves a user-entered Samsung model (`SM-G975F`), codename (`beyond2lte`), or name (`S10+`) to `(model, codename)`. */
    fun resolveSamsungQuery(query: String): Pair<String, String>? {
        val raw = query.trim()
        if (raw.isBlank()) return null
        val norm = SamsungSafetyValidator.normalizeModelCode(raw)
        SAMSUNG_MODELS[norm]?.let { return "SM-$norm" to it.codename }
        val lower = raw.lowercase()
        for ((modelKey, entry) in SAMSUNG_MODELS) {
            if (entry.codename == lower || entry.displayName.lowercase() == lower || entry.displayName.lowercase().endsWith(" $lower")) {
                return "SM-$modelKey" to entry.codename
            }
        }
        return raw to lower
    }

    /**
     * Detects Samsung variants with permanently hardware/carrier-locked bootloaders:
     * - North America (USA / Canada): model suffix U, U1, W (and Snapdragon beyond*q / d1q / d2q)
     * - Japan carriers (DoCoMo / au / SoftBank): SC-*, SCG*, SCV*, or suffix J / D
     */
    fun isCarrierLockedSamsung(model: String, codename: String): Boolean {
        val rawUpper = model.trim().uppercase()
        val norm = SamsungSafetyValidator.normalizeModelCode(model)
        val c = codename.trim().lowercase()
        if (rawUpper.startsWith("SC-") || rawUpper.startsWith("SCG") || rawUpper.startsWith("SCV")) {
            return true
        }
        if (Regex("^[GNSAEFM]\\d{3}(U|U1|W|J|D)$").matches(norm)) {
            return true
        }
        if (c.endsWith("q") && (c.startsWith("beyond") || c.startsWith("d1") || c.startsWith("d2")) && !norm.endsWith("0")) {
            return true
        }
        return false
    }

    /** Backwards-compatible alias for [isCarrierLockedSamsung]. */
    fun isNorthAmericanLockedSamsung(model: String, codename: String): Boolean =
        isCarrierLockedSamsung(model, codename)

    /** Detects Hong Kong / Taiwan / China Open Snapdragon Samsung variants (suffix `0`, e.g. SM-G9750, SM-S9180). */
    fun isChinaHkSnapdragonSamsung(model: String): Boolean {
        val norm = SamsungSafetyValidator.normalizeModelCode(model)
        return Regex("^[GNS]\\d{3}0$").matches(norm)
    }

    private fun vendorRulesForFastboot(vendor: String): Triple<UnlockMethodType, String, List<String>> = when (vendor.lowercase()) {
        "google" -> Triple(
            UnlockMethodType.FASTBOOT_DIRECT,
            "Google Store / global unlocked Pixels unlock directly via Fastboot ('OEM unlocking' toggle + volume confirmation).",
            listOf(
                "Carrier Lock Check: Verizon (and locked AT&T) Pixels permanently grey out 'OEM unlocking' — even after SIM unlock.",
                "GrapheneOS is exclusive to Google Pixels and is the ONLY custom OS that supports safely re-locking the bootloader.",
                "Multi-Image & A/B Rule: Tensor Pixels (Pixel 6–9) flash boot + dtbo + vendor_kernel_boot + vendor_boot automatically; always tap Advanced -> Reboot to Recovery before sideloading Google Apps.",
            ),
        )
        "xiaomi", "redmi", "poco" -> Triple(
            UnlockMethodType.XIAOMI_WAIT_PERIOD,
            "Xiaomi / Redmi / POCO (HyperOS) require Mi Account binding + Xiaomi Community app unlock approval (strict 1 device/year quota + wait period) before unlocking.",
            listOf(
                "China Mainland HyperOS (CNXM) models face near-permanent blocks outside official CN community Level 5 verification (+86 phone).",
                "CRITICAL BRICK WARNING: NEVER re-lock the bootloader on a China-hardware Xiaomi phone running a Global ROM (instant hard-brick!).",
                "Check Xiaomi Anti-Rollback (ARB) before downgrading stock MIUI/HyperOS firmware.",
            ),
        )
        "motorola", "motorola mobility" -> Triple(
            UnlockMethodType.OEM_PORTAL_KEY,
            "Motorola requires extracting your device string ('fastboot oem get_unlock_data' — built into this app!) and entering it on the official Motorola Unlock Portal to get your unlock key.",
            listOf(
                "Carrier Lock Check: US Verizon, AT&T, and TracFone Motorola models are permanently ineligible for unlock keys.",
                "Never re-lock the bootloader after installing a custom OS — re-locking requires stock signed firmware.",
            ),
        )
        "sony" -> Triple(
            UnlockMethodType.OEM_PORTAL_KEY,
            "Sony Xperia requires an official unlock key from Sony Developer World using your phone's IMEI ('fastboot oem unlock 0x<KEY>' — built into this app!).",
            listOf(
                "Japan Carrier Lock: DoCoMo (SO-*), au (SOG*), and SoftBank Xperia variants have 'Bootloader unlock allowed: No' and cannot be unlocked.",
                "Unlocking an Xperia erases DRM keys (may affect proprietary camera image tuning) and factory resets the phone.",
            ),
        )
        "oneplus" -> Triple(
            UnlockMethodType.FASTBOOT_DIRECT,
            "Global unlocked OnePlus phones unlock directly via Fastboot ('OEM unlocking' + 'fastboot flashing unlock').",
            listOf(
                "Regional / Carrier Variants: China ColorOS models require the 'Deep Testing' app; US Verizon models are permanently locked; T-Mobile models require SIM unlock + T-Mobile unlock token.",
                "A/B Slot Rule: Always tap Advanced -> Reboot to Recovery between sideloading OS and Google Apps.",
            ),
        )
        "oppo", "realme" -> Triple(
            UnlockMethodType.OEM_PORTAL_KEY,
            "OPPO & Realme require installing the official brand 'Deep Testing' APK and waiting for server approval before Fastboot unlock is allowed.",
            listOf(
                "Regional Availability: Deep Testing approval quotas and supported models vary heavily by region (India/Global vs China ColorOS/Realme UI).",
                "Never re-lock the bootloader while running a custom OS or GSI.",
            ),
        )
        "vivo", "iqoo" -> Triple(
            UnlockMethodType.CARRIER_OR_VENDOR_LOCKED,
            "Vivo and iQOO do not provide a public global bootloader unlock method for retail phones. Only pre-unlocked developer units can install custom OSes.",
            listOf(
                "Standard 'fastboot flashing unlock' is disabled on retail Vivo/iQOO bootloaders.",
            ),
        )
        "huawei", "honor" -> Triple(
            UnlockMethodType.CARRIER_OR_VENDOR_LOCKED,
            "Huawei and Honor permanently shut down their official bootloader unlock code portals. Modern HarmonyOS / MagicOS phones cannot be officially unlocked.",
            listOf(
                "Only legacy pre-unlocked Huawei/Honor models can flash custom OSes or Project Treble GSIs.",
            ),
        )
        "fairphone" -> Triple(
            UnlockMethodType.OEM_PORTAL_KEY,
            "Fairphone 3/4/5 require entering your IMEI + serial number at fairphone.com/bootloader-unlocking-code to unlock the 'OEM unlocking' toggle first, then direct Fastboot unlock.",
            listOf(
                "Never re-lock the bootloader on LineageOS or unsigned builds — only Stock Fairphone OS or verified signed builds support re-locking.",
            ),
        )
        "nothing", "cmf" -> Triple(
            UnlockMethodType.FASTBOOT_DIRECT,
            "Nothing & CMF phones unlock directly via Fastboot after enabling 'OEM unlocking' in Developer options — no portals or wait periods.",
            listOf(
                "A/B Slot Rule: Tap Advanced -> Reboot to Recovery after OS sideload before flashing Google Apps.",
            ),
        )
        "asus" -> Triple(
            UnlockMethodType.CARRIER_OR_VENDOR_LOCKED,
            "ASUS discontinued its official Zenfone / ROG Phone Bootloader Unlock Tool servers in 2023. Only previously unlocked ASUS phones can flash custom OSes.",
            listOf(
                "If your ASUS bootloader is still locked, official unlocking is currently unavailable from ASUS.",
            ),
        )
        "lg", "lge" -> Triple(
            UnlockMethodType.CARRIER_OR_VENDOR_LOCKED,
            "LG permanently shut down its Developer Bootloader Unlock site on December 31, 2021. Only pre-unlocked LG devices can install custom OSes.",
            listOf(
                "If already unlocked, standard Fastboot / Custom Recovery flashing works normally.",
            ),
        )
        "lenovo", "zuk" -> Triple(
            UnlockMethodType.OEM_PORTAL_KEY,
            "Lenovo phones & tablets vary by model: some unlock directly via Fastboot while China ZUI models require an official Lenovo sn.img unlock token.",
            listOf(
                "Verify exact region (Global vs China ZUI) before flashing stock or custom images.",
            ),
        )
        "nokia", "hmd", "hmd global" -> Triple(
            UnlockMethodType.CARRIER_OR_VENDOR_LOCKED,
            "Most modern Nokia / HMD phones ship with locked bootloaders without an official public unlock portal (only select models like HMD Skyline / legacy Nokia 8 allow direct unlock).",
            listOf(
                "If 'OEM unlocking' is active and your model supports Fastboot unlock, standard Fastboot + Treble GSI applies.",
            ),
        )
        "zte", "nubia", "redmagic" -> Triple(
            UnlockMethodType.FASTBOOT_DIRECT,
            "Select global Nubia / RedMagic models unlock via Fastboot after enabling 'OEM unlocking'; carrier ZTE variants are typically locked.",
            listOf(
                "Verify exact Global vs China hardware region before flashing boot-stack partitions.",
            ),
        )
        "tecno", "infinix", "itel", "transsion" -> Triple(
            UnlockMethodType.FASTBOOT_DIRECT,
            "Transsion (Tecno / Infinix / Itel) models with 'OEM unlocking' enabled unlock via Fastboot ('fastboot flashing unlock'); some newer HiOS/XOS builds restrict unlocking.",
            listOf(
                "Many Infinix & Tecno devices run MediaTek chipsets and support Project Infinity X, AxionAOSP, or universal Project Treble GSIs via fastbootd + vbmeta --disable-verity!",
                "NEVER flash critical MediaTek partitions (preloader, lk, nvram, proinfo) — Universal Android Flasher hard-blocks them automatically.",
            ),
        )
        "htc" -> Triple(
            UnlockMethodType.OEM_PORTAL_KEY,
            "HTC devices historically require an Unlock_code.bin token from HTCdev.",
            listOf("Ensure bootloader is S-OFF or HTCdev-unlocked before flashing custom recovery."),
        )
        "shift", "teracube", "essential", "razer", "nvidia", "fxtec", "f(x)tec", "osom" -> Triple(
            UnlockMethodType.FASTBOOT_DIRECT,
            "Enthusiast-friendly Fastboot Android device — enable 'OEM unlocking' and unlock directly via Fastboot.",
            listOf("Always verify A/B slot reboot between OS and Google Apps."),
        )
        else -> Triple(
            UnlockMethodType.FASTBOOT_DIRECT,
            "Universal Android Fastboot device — enable 'OEM unlocking' in Developer options before unlocking. If no device-specific ROM exists, Project Treble GSI supports most unlockable Android 9–16 phones!",
            listOf(
                "Check your manufacturer's regional unlock rules (some carrier models permanently lock the bootloader).",
                "For MediaTek/Unisoc/Qualcomm Treble devices without a dedicated ROM, use Project Treble GSI via fastbootd + vbmeta verification disabled.",
                "Never re-lock the bootloader while running an unsigned custom OS or GSI.",
            ),
        )
    }

    fun resolve(
        codename: String,
        model: String = "",
        manufacturer: String = "",
        brand: String = "",
        marketName: String = "",
    ): DeviceProfileMeta {
        val rawCode = codename.trim().lowercase()
        val normModel = SamsungSafetyValidator.normalizeModelCode(model)
        val mfg = manufacturer.trim().ifBlank { brand.trim() }

        val isSamsung = mfg.equals("samsung", ignoreCase = true) ||
            model.trim().uppercase().startsWith("SM-") ||
            model.trim().uppercase().startsWith("SC-") ||
            model.trim().uppercase().startsWith("SCG") ||
            model.trim().uppercase().startsWith("SCV") ||
            SAMSUNG_MODELS.containsKey(normModel) ||
            rawCode in EXYNOS_9820_CODENAMES ||
            rawCode in BIXBY_KEY_CODENAMES

        if (isSamsung) {
            val tableEntry = SAMSUNG_MODELS[normModel]
            val canonical = when {
                tableEntry != null -> tableEntry.codename
                rawCode == "beyond2" -> "beyond2lte"
                rawCode == "beyond1" -> "beyond1lte"
                rawCode == "beyond0" -> "beyond0lte"
                else -> rawCode.ifBlank { normModel.lowercase().ifBlank { "unknown" } }
            }
            val exynosBaseline = tableEntry?.exynos9820Baseline == true || canonical in EXYNOS_9820_CODENAMES
            val btnStyle = tableEntry?.buttonStyle
                ?: if (canonical in BIXBY_KEY_CODENAMES) SamsungButtonStyle.BIXBY_VOL_DOWN else SamsungButtonStyle.VOL_UP_VOL_DOWN
            val friendly = tableEntry?.displayName
                ?: marketName.takeIf { it.isNotBlank() }
                ?: model.takeIf { it.isNotBlank() && it != "UNKNOWN" }
                ?: "Samsung Device"
            val display = if (friendly.startsWith("Samsung", ignoreCase = true)) friendly else "Samsung $friendly"
            val lockedCarrier = isCarrierLockedSamsung(model, rawCode)
            val cnHkSnapdragon = isChinaHkSnapdragonSamsung(model)

            val samsungWarnings = buildList {
                if (lockedCarrier) {
                    add("PERMANENTLY LOCKED VARIANT: North American (U/U1/W) and Japanese carrier (SC-/SCG/SCV/J/D) Samsung models cannot unlock their bootloader.")
                }
                if (cnHkSnapdragon) {
                    add("Hong Kong / Taiwan / China Snapdragon variant (suffix '0'): Unlockable, but uses a DIFFERENT Snapdragon chipset & codename than Global Exynos ('F'/'B'/'N'). NEVER flash Exynos builds on it!")
                }
                add("Samsung One UI 8 (Stock Android 16) permanently removed OEM Bootloader Unlocking on newer/updated stock Samsung phones. Pre-One UI 8 stock phones remain unlockable.")
                add("Samsung Knox Guard (KG): After unlocking, connect Wi-Fi briefly on the welcome screen so KG STATUS changes from Prenormal -> Checking.")
                add("One UI 3+ Hardware Rule: Keep the USB cable plugged in while holding Recovery buttons — Samsung ignores Recovery combos without USB connected.")
                add("Returning to Stock: Always flash full CSC_* (NEVER HOME_CSC) when reverting from a Custom OS to avoid /omr bootloop, and never downgrade below your current Bootloader revision (SW REV).")
            }

            return DeviceProfileMeta(
                vendor = "Samsung",
                displayName = display,
                canonicalCodename = canonical,
                protocol = FlashProtocol.SAMSUNG_ODIN,
                samsungButtonStyle = btnStyle,
                requiresExynos9820Android12Baseline = exynosBaseline,
                hasKnoxFuse = true,
                minTargetBatteryPercent = if (exynosBaseline) 50 else 30,
                isLockedCarrierVariant = lockedCarrier,
                isChinaHkSnapdragonSamsung = cnHkSnapdragon,
                hardwareVerified = canonical in HARDWARE_VERIFIED_CODENAMES,
                unlockMethod = if (lockedCarrier) UnlockMethodType.CARRIER_OR_VENDOR_LOCKED else UnlockMethodType.SAMSUNG_ODIN_TOGGLE,
                vendorUnlockNote = if (lockedCarrier) {
                    "Permanently locked carrier Samsung hardware (North America U/U1/W or Japan SC-/J/D). Custom OS installs are blocked."
                } else {
                    "Samsung Global / Korea / HK (pre-One UI 8): Turn ON 'OEM unlocking' in Developer options, then long-press Volume Up on the blue Download Mode screen."
                },
                regionalWarnings = samsungWarnings,
            )
        }

        // Standard Fastboot Android device (Google Pixel, Fairphone, Nothing, OnePlus, Motorola, Xiaomi, Sony, ASUS, etc.)
        val knownFb = FRIENDLY_FASTBOOT_CODENAMES[rawCode]
        val vendor = knownFb?.first
            ?: mfg.replaceFirstChar { it.uppercase() }.ifBlank { "Android" }
        val deviceName = knownFb?.second
            ?: marketName.takeIf { it.isNotBlank() }
            ?: model.takeIf { it.isNotBlank() && it != "UNKNOWN" }
            ?: rawCode.ifBlank { "Android Device" }
        val display = if (deviceName.startsWith(vendor, ignoreCase = true)) deviceName else "$vendor $deviceName"
        val (unlockMethod, vendorNote, warnings) = vendorRulesForFastboot(vendor)

        return DeviceProfileMeta(
            vendor = vendor,
            displayName = display,
            canonicalCodename = rawCode.ifBlank { "unknown" },
            protocol = FlashProtocol.FASTBOOT,
            samsungButtonStyle = null,
            requiresExynos9820Android12Baseline = false,
            hasKnoxFuse = false,
            minTargetBatteryPercent = 30,
            isLockedCarrierVariant = false,
            isChinaHkSnapdragonSamsung = false,
            hardwareVerified = rawCode in HARDWARE_VERIFIED_CODENAMES,
            unlockMethod = unlockMethod,
            vendorUnlockNote = vendorNote,
            regionalWarnings = warnings,
        )
    }
}
