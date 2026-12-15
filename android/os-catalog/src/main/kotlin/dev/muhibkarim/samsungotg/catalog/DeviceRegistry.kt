package dev.muhibkarim.samsungotg.catalog

import dev.muhibkarim.samsungotg.loke.SamsungSafetyValidator

enum class FlashProtocol { SAMSUNG_ODIN, FASTBOOT }
enum class SamsungButtonStyle { BIXBY_VOL_DOWN, VOL_UP_VOL_DOWN }
enum class UnlockMethodType { SAMSUNG_ODIN_TOGGLE, FASTBOOT_DIRECT, OEM_PORTAL_KEY, XIAOMI_WAIT_PERIOD, CARRIER_OR_VENDOR_LOCKED }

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
    val isGooglePixel: Boolean get() = vendor.equals("Google", ignoreCase = true)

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

object DeviceRegistry {
    private val TOKEN_SPLIT_REGEX = Regex("[^a-z0-9]+")
    private val CARRIER_LOCKED_REGEX = Regex("^[GNSAEFM]\\d{3}(U|U1|W|J|D)$")
    private val CHINA_HK_SNAPDRAGON_REGEX = Regex("^[GNS]\\d{3}0$")
    private data class SamsungModelEntry(val codename: String, val displayName: String, val buttonStyle: SamsungButtonStyle, val exynos9820Baseline: Boolean = false)
    private data class VendorRule(val method: UnlockMethodType, val note: String, val warnings: List<String>)

    private val HARDWARE_VERIFIED_CODENAMES = setOf("beyond2lte")
    private val EXYNOS_9820_CODENAMES = setOf("beyond0lte", "beyond1lte", "beyond2lte", "beyondx", "d1", "d2s", "d2x")
    private val BIXBY_KEY_CODENAMES = setOf("dreamlte", "dream2lte", "greatlte", "starlte", "star2lte", "crownlte", "beyond0lte", "beyond1lte", "beyond2lte", "beyondx")

    // Compact table: "MODEL:codename:Display Name" (buttonStyle & Exynos 9820 baseline derived from canonical sets above)
    private val SAMSUNG_MODELS: Map<String, SamsungModelEntry> = listOf(
        "G950F:dreamlte:Galaxy S8", "G955F:dream2lte:Galaxy S8+", "N950F:greatlte:Galaxy Note 8",
        "G960F:starlte:Galaxy S9", "G965F:star2lte:Galaxy S9+", "N960F:crownlte:Galaxy Note 9",
        "G970F:beyond0lte:Galaxy S10e", "G970N:beyond0lte:Galaxy S10e", "G973F:beyond1lte:Galaxy S10", "G973N:beyond1lte:Galaxy S10",
        "G975F:beyond2lte:Galaxy S10+", "G975N:beyond2lte:Galaxy S10+", "G977B:beyondx:Galaxy S10 5G", "G977N:beyondx:Galaxy S10 5G",
        "N970F:d1:Galaxy Note 10", "N975F:d2s:Galaxy Note 10+", "N976B:d2x:Galaxy Note 10+ 5G",
        "G980F:x1s:Galaxy S20", "G981B:x1s:Galaxy S20 5G", "G985F:y2s:Galaxy S20+", "G986B:y2s:Galaxy S20+ 5G", "G988B:z3s:Galaxy S20 Ultra",
        "G780G:r8q:Galaxy S20 FE", "G781B:r8q:Galaxy S20 FE 5G", "N980F:c1s:Galaxy Note 20", "N985F:c2s:Galaxy Note 20 Ultra",
        "G991B:o1s:Galaxy S21", "G996B:t2s:Galaxy S21+", "G998B:p3s:Galaxy S21 Ultra", "G990B:r9q:Galaxy S21 FE",
        "S901B:r0s:Galaxy S22", "S906B:g0s:Galaxy S22+", "S908B:b0s:Galaxy S22 Ultra",
        "S911B:dm1q:Galaxy S23", "S916B:dm2q:Galaxy S23+", "S918B:dm3q:Galaxy S23 Ultra",
        "A346B:a34x:Galaxy A34 5G", "A525F:a52q:Galaxy A52", "A528B:a52sxq:Galaxy A52s 5G", "A715F:a71:Galaxy A71",
        "A725F:a72q:Galaxy A72", "A536B:a53x:Galaxy A53 5G", "A546B:a54x:Galaxy A54 5G",
        "T720:gts4lvwifi:Galaxy Tab S5e Wi-Fi", "T725:gts4lv:Galaxy Tab S5e LTE",
        "P610:gta4xlwifi:Galaxy Tab S6 Lite Wi-Fi", "P615:gta4xl:Galaxy Tab S6 Lite LTE",
        "T870:gts7lwifi:Galaxy Tab S7 Wi-Fi", "T970:gts7xlwifi:Galaxy Tab S7+ Wi-Fi",
    ).associate { row ->
        val (m, c, name) = row.split(":", limit = 3)
        m to SamsungModelEntry(c, name, if (c in BIXBY_KEY_CODENAMES) SamsungButtonStyle.BIXBY_VOL_DOWN else SamsungButtonStyle.VOL_UP_VOL_DOWN, c in EXYNOS_9820_CODENAMES)
    }

    private val FRIENDLY_FASTBOOT_CODENAMES: Map<String, Pair<String, String>> = listOf(
        "tokay:Google:Pixel 9", "caiman:Google:Pixel 9 Pro", "komodo:Google:Pixel 9 Pro XL", "comet:Google:Pixel 9 Pro Fold",
        "shiba:Google:Pixel 8", "husky:Google:Pixel 8 Pro", "akita:Google:Pixel 8a", "felix:Google:Pixel Fold", "tangorpro:Google:Pixel Tablet",
        "panther:Google:Pixel 7", "cheetah:Google:Pixel 7 Pro", "lynx:Google:Pixel 7a",
        "oriole:Google:Pixel 6", "raven:Google:Pixel 6 Pro", "bluejay:Google:Pixel 6a",
        "barbet:Google:Pixel 5a", "redfin:Google:Pixel 5", "bramble:Google:Pixel 4a 5G", "sunfish:Google:Pixel 4a",
        "fp5:Fairphone:Fairphone 5", "fp4:Fairphone:Fairphone 4", "fp3:Fairphone:Fairphone 3",
        "pacman:Nothing:Nothing Phone (2a)", "pong:Nothing:Nothing Phone (2)", "spacewar:Nothing:Nothing Phone (1)",
        "waffle:OnePlus:OnePlus 12", "salami:OnePlus:OnePlus 11", "ne2213:OnePlus:OnePlus 10 Pro",
        "lemonades:OnePlus:OnePlus 9R", "lemonadep:OnePlus:OnePlus 9 Pro", "lemonade:OnePlus:OnePlus 9",
        "kebab:OnePlus:OnePlus 8T", "instantnoodlep:OnePlus:OnePlus 8 Pro", "instantnoodle:OnePlus:OnePlus 8",
        "hotdog:OnePlus:OnePlus 7T Pro", "hotdogb:OnePlus:OnePlus 7T", "guacamole:OnePlus:OnePlus 7 Pro", "guacamoleb:OnePlus:OnePlus 7", "avicii:OnePlus:OnePlus Nord",
        "beryllium:Xiaomi:POCO F1", "alioth:Xiaomi:POCO F3", "munch:Xiaomi:POCO F4", "marble:Xiaomi:POCO F5",
        "surya:Xiaomi:POCO X3 NFC", "vayu:Xiaomi:POCO X3 Pro", "umi:Xiaomi:Mi 10", "renoir:Xiaomi:Mi 11 Lite 5G",
        "sweet:Xiaomi:Redmi Note 10 Pro", "spes:Xiaomi:Redmi Note 11", "tapas:Xiaomi:Redmi Note 12", "garnet:Xiaomi:Redmi Note 13 Pro 5G",
        "berlin:Motorola:Edge 20", "dubai:Motorola:Edge 30", "rtwo:Motorola:Edge 40 Pro",
        "devon:Motorola:Moto G32", "hawao:Motorola:Moto G42", "rhode:Motorola:Moto G52", "rhodep:Motorola:Moto G82 5G", "bangkk:Motorola:Moto G84 5G",
        "pdx215:Sony:Xperia 1 III", "pdx223:Sony:Xperia 1 IV", "pdx234:Sony:Xperia 1 V",
        "pdx214:Sony:Xperia 5 III", "pdx224:Sony:Xperia 5 IV", "pdx237:Sony:Xperia 5 V",
        "sake:ASUS:Zenfone 8", "ai2202:ASUS:Zenfone 9", "ai2302:ASUS:Zenfone 10",
    ).associate { row -> val (c, v, n) = row.split(":", limit = 3); c to (v to n) }

    fun inferSamsungCodenameFromModel(model: String): String? = SAMSUNG_MODELS[SamsungSafetyValidator.normalizeModelCode(model)]?.codename

    fun inferSamsungFromFilename(filename: String): Pair<String, String>? {
        val tokens = filename.lowercase().split(TOKEN_SPLIT_REGEX).filter { it.isNotBlank() }.toSet()
        return SAMSUNG_MODELS.entries.firstOrNull { (_, e) -> e.codename in tokens }?.let { (k, e) -> "SM-$k" to e.codename }
    }

    fun resolveSamsungQuery(query: String): Pair<String, String>? {
        val raw = query.trim().takeIf { it.isNotBlank() } ?: return null
        val norm = SamsungSafetyValidator.normalizeModelCode(raw)
        SAMSUNG_MODELS[norm]?.let { return "SM-$norm" to it.codename }
        val lower = raw.lowercase()
        SAMSUNG_MODELS.entries.firstOrNull { (_, e) ->
            e.codename == lower || e.displayName.lowercase() == lower || e.displayName.lowercase().endsWith(" $lower")
        }?.let { (k, e) -> return "SM-$k" to e.codename }
        return raw to lower
    }

    fun isCarrierLockedSamsung(model: String, codename: String): Boolean {
        val upper = model.trim().uppercase()
        val norm = SamsungSafetyValidator.normalizeModelCode(model)
        val c = codename.trim().lowercase()
        return upper.startsWith("SC-") || upper.startsWith("SCG") || upper.startsWith("SCV") ||
            CARRIER_LOCKED_REGEX.matches(norm) ||
            (c.endsWith("q") && (c.startsWith("beyond") || c.startsWith("d1") || c.startsWith("d2")) && !norm.endsWith("0"))
    }

    fun isNorthAmericanLockedSamsung(model: String, codename: String): Boolean = isCarrierLockedSamsung(model, codename)
    fun isChinaHkSnapdragonSamsung(model: String): Boolean = CHINA_HK_SNAPDRAGON_REGEX.matches(SamsungSafetyValidator.normalizeModelCode(model))

    private fun vendorRule(vendor: String): VendorRule = when (vendor.lowercase()) {
        "google" -> VendorRule(UnlockMethodType.FASTBOOT_DIRECT, "Google Store / global unlocked Pixels unlock directly via Fastboot ('OEM unlocking' toggle + volume confirmation).", listOf(
            "Carrier Lock Check: Verizon (and locked AT&T) Pixels permanently grey out 'OEM unlocking' — even after SIM unlock.",
            "GrapheneOS is exclusive to Google Pixels and is the ONLY custom OS that supports safely re-locking the bootloader.",
            "Multi-Image & A/B Rule: Tensor Pixels (Pixel 6–9) flash boot + dtbo + vendor_kernel_boot + vendor_boot automatically; tap Advanced -> Reboot to Recovery before sideloading Google Apps.",
        ))
        "xiaomi", "redmi", "poco" -> VendorRule(UnlockMethodType.XIAOMI_WAIT_PERIOD, "Xiaomi / Redmi / POCO (HyperOS) require Mi Account binding + Xiaomi Community app unlock approval (1 device/year quota + wait period).", listOf(
            "China Mainland HyperOS (CNXM) models face near-permanent blocks outside official CN community Level 5 verification (+86 phone).",
            "CRITICAL BRICK WARNING: NEVER re-lock the bootloader on a China-hardware Xiaomi phone running a Global ROM (instant hard-brick!).",
            "Check Xiaomi Anti-Rollback (ARB) before downgrading stock MIUI/HyperOS firmware.",
        ))
        "motorola", "motorola mobility" -> VendorRule(UnlockMethodType.OEM_PORTAL_KEY, "Motorola requires 'fastboot oem get_unlock_data' (built into this app) on the official Motorola Unlock Portal to obtain an unlock key.", listOf(
            "Carrier Lock Check: US Verizon, AT&T, and TracFone Motorola models are permanently ineligible for unlock keys.",
            "Never re-lock the bootloader after installing a custom OS — re-locking requires stock signed firmware.",
        ))
        "sony" -> VendorRule(UnlockMethodType.OEM_PORTAL_KEY, "Sony Xperia requires an official IMEI unlock key from Sony Developer World ('fastboot oem unlock 0x<KEY>' — built into this app).", listOf(
            "Japan Carrier Lock: DoCoMo (SO-*), au (SOG*), and SoftBank Xperia variants have 'Bootloader unlock allowed: No' and cannot be unlocked.",
            "Unlocking an Xperia erases DRM keys and factory resets the phone.",
        ))
        "oneplus" -> VendorRule(UnlockMethodType.FASTBOOT_DIRECT, "Global unlocked OnePlus phones unlock directly via Fastboot ('OEM unlocking' + 'fastboot flashing unlock').", listOf(
            "Regional / Carrier Variants: China ColorOS requires 'Deep Testing'; US Verizon is locked; T-Mobile requires SIM unlock + unlock token.",
            "A/B Slot Rule: Always tap Advanced -> Reboot to Recovery between sideloading OS and Google Apps.",
        ))
        "oppo", "realme" -> VendorRule(UnlockMethodType.OEM_PORTAL_KEY, "OPPO & Realme require the official 'Deep Testing' APK and server approval before Fastboot unlock is allowed.", listOf(
            "Regional Availability: Deep Testing approval quotas and supported models vary heavily by region (India/Global vs China).",
            "Never re-lock the bootloader while running a custom OS or GSI.",
        ))
        "vivo", "iqoo" -> VendorRule(UnlockMethodType.CARRIER_OR_VENDOR_LOCKED, "Vivo and iQOO do not provide a public bootloader unlock method for retail phones.", listOf("Standard 'fastboot flashing unlock' is disabled on retail Vivo/iQOO bootloaders."))
        "huawei", "honor" -> VendorRule(UnlockMethodType.CARRIER_OR_VENDOR_LOCKED, "Huawei and Honor permanently shut down their official bootloader unlock portals.", listOf("Only legacy pre-unlocked Huawei/Honor models can flash custom OSes or Project Treble GSIs."))
        "fairphone" -> VendorRule(UnlockMethodType.OEM_PORTAL_KEY, "Fairphone 3/4/5 require entering IMEI + serial at fairphone.com/bootloader-unlocking-code before Fastboot unlock.", listOf("Never re-lock the bootloader on LineageOS or unsigned builds."))
        "nothing", "cmf" -> VendorRule(UnlockMethodType.FASTBOOT_DIRECT, "Nothing & CMF unlock directly via Fastboot after enabling 'OEM unlocking' — no portals or wait periods.", listOf("A/B Slot Rule: Tap Advanced -> Reboot to Recovery after OS sideload before flashing Google Apps."))
        "asus" -> VendorRule(UnlockMethodType.CARRIER_OR_VENDOR_LOCKED, "ASUS discontinued its official Zenfone / ROG Phone Bootloader Unlock servers in 2023.", listOf("Only previously unlocked ASUS phones can flash custom OSes."))
        "lg", "lge" -> VendorRule(UnlockMethodType.CARRIER_OR_VENDOR_LOCKED, "LG permanently shut down its Developer Bootloader Unlock site in December 2021.", listOf("Only pre-unlocked LG devices can install custom OSes."))
        "lenovo", "zuk" -> VendorRule(UnlockMethodType.OEM_PORTAL_KEY, "Lenovo phones & tablets vary: some unlock via Fastboot while China ZUI models require a Lenovo sn.img unlock token.", listOf("Verify exact region (Global vs China ZUI) before flashing."))
        "nokia", "hmd", "hmd global" -> VendorRule(UnlockMethodType.CARRIER_OR_VENDOR_LOCKED, "Most Nokia / HMD phones ship without a public unlock portal (only select models like HMD Skyline allow direct unlock).", listOf("If 'OEM unlocking' is active and Fastboot unlock succeeds, standard Fastboot + Treble GSI applies."))
        "zte", "nubia", "redmagic" -> VendorRule(UnlockMethodType.FASTBOOT_DIRECT, "Select global Nubia / RedMagic models unlock via Fastboot; carrier ZTE variants are typically locked.", listOf("Verify exact Global vs China hardware region before flashing boot-stack partitions."))
        "tecno", "infinix", "itel", "transsion" -> VendorRule(UnlockMethodType.FASTBOOT_DIRECT, "Transsion (Tecno / Infinix / Itel) models with 'OEM unlocking' unlock via Fastboot; some newer HiOS/XOS builds restrict unlocking.", listOf(
            "Many Infinix & Tecno MediaTek devices support Project Infinity X, AxionAOSP, or Project Treble GSIs via fastbootd + vbmeta --disable-verity.",
            "NEVER flash critical MediaTek partitions (preloader, lk, nvram, proinfo) — Universal Android Flasher hard-blocks them automatically.",
        ))
        "htc" -> VendorRule(UnlockMethodType.OEM_PORTAL_KEY, "HTC devices require an Unlock_code.bin token from HTCdev.", listOf("Ensure bootloader is S-OFF or HTCdev-unlocked before flashing custom recovery."))
        "shift", "teracube", "essential", "razer", "nvidia", "fxtec", "f(x)tec", "osom" -> VendorRule(UnlockMethodType.FASTBOOT_DIRECT, "Enthusiast-friendly Fastboot Android device — enable 'OEM unlocking' and unlock directly via Fastboot.", listOf("Always verify A/B slot reboot between OS and Google Apps."))
        else -> VendorRule(UnlockMethodType.FASTBOOT_DIRECT, "Universal Android Fastboot device — enable 'OEM unlocking' in Developer options. If no dedicated ROM exists, Project Treble GSI supports most unlockable Android 9–16 phones.", listOf(
            "Check your manufacturer's regional unlock rules (some carrier models permanently lock the bootloader).",
            "For MediaTek/Unisoc/Qualcomm Treble devices without a dedicated ROM, use Project Treble GSI via fastbootd + vbmeta verification disabled.",
            "Never re-lock the bootloader while running an unsigned custom OS or GSI.",
        ))
    }

    fun resolve(codename: String, model: String = "", manufacturer: String = "", brand: String = "", marketName: String = ""): DeviceProfileMeta {
        val rawCode = codename.trim().lowercase()
        val normModel = SamsungSafetyValidator.normalizeModelCode(model)
        val mfg = manufacturer.trim().ifBlank { brand.trim() }
        val upperModel = model.trim().uppercase()
        val isSamsung = mfg.equals("samsung", ignoreCase = true) || upperModel.startsWith("SM-") || upperModel.startsWith("SC-") ||
            upperModel.startsWith("SCG") || upperModel.startsWith("SCV") || SAMSUNG_MODELS.containsKey(normModel) ||
            rawCode in EXYNOS_9820_CODENAMES || rawCode in BIXBY_KEY_CODENAMES

        if (isSamsung) {
            val e = SAMSUNG_MODELS[normModel]
            val canonical = e?.codename ?: when (rawCode) {
                "beyond2" -> "beyond2lte"; "beyond1" -> "beyond1lte"; "beyond0" -> "beyond0lte"
                else -> rawCode.ifBlank { normModel.lowercase().ifBlank { "unknown" } }
            }
            val exynos = e?.exynos9820Baseline == true || canonical in EXYNOS_9820_CODENAMES
            val btn = e?.buttonStyle ?: if (canonical in BIXBY_KEY_CODENAMES) SamsungButtonStyle.BIXBY_VOL_DOWN else SamsungButtonStyle.VOL_UP_VOL_DOWN
            val friendly = e?.displayName ?: marketName.ifBlank { model.takeIf { it.isNotBlank() && it != "UNKNOWN" } ?: "Samsung Device" }
            val locked = isCarrierLockedSamsung(model, rawCode)
            val cnHk = isChinaHkSnapdragonSamsung(model)
            val warnings = buildList {
                if (locked) add("PERMANENTLY LOCKED VARIANT: North American (U/U1/W) and Japanese carrier (SC-/SCG/SCV/J/D) Samsung models cannot unlock their bootloader.")
                if (cnHk) add("Hong Kong / Taiwan / China Snapdragon variant (suffix '0'): Unlockable, but uses a DIFFERENT Snapdragon chipset & codename than Global Exynos ('F'/'B'/'N'). NEVER flash Exynos builds on it!")
                add("Samsung One UI 8 (Stock Android 16) permanently removed OEM Bootloader Unlocking on newer/updated stock Samsung phones. Pre-One UI 8 stock phones remain unlockable.")
                add("Samsung Knox Guard (KG): After unlocking, connect Wi-Fi briefly on the welcome screen so KG STATUS changes from Prenormal -> Checking.")
                add("One UI 3+ Hardware Rule: Keep the USB cable plugged in while holding Recovery buttons — Samsung ignores Recovery combos without USB connected.")
                add("Returning to Stock: Always flash full CSC_* (NEVER HOME_CSC) when reverting from a Custom OS to avoid /omr bootloop, and never downgrade below your current Bootloader revision (SW REV).")
            }
            return DeviceProfileMeta(
                vendor = "Samsung", displayName = if (friendly.startsWith("Samsung", ignoreCase = true)) friendly else "Samsung $friendly",
                canonicalCodename = canonical, protocol = FlashProtocol.SAMSUNG_ODIN, samsungButtonStyle = btn,
                requiresExynos9820Android12Baseline = exynos, hasKnoxFuse = true, minTargetBatteryPercent = if (exynos) 50 else 30,
                isLockedCarrierVariant = locked, isChinaHkSnapdragonSamsung = cnHk, hardwareVerified = canonical in HARDWARE_VERIFIED_CODENAMES,
                unlockMethod = if (locked) UnlockMethodType.CARRIER_OR_VENDOR_LOCKED else UnlockMethodType.SAMSUNG_ODIN_TOGGLE,
                vendorUnlockNote = if (locked) "Permanently locked carrier Samsung hardware (North America U/U1/W or Japan SC-/J/D). Custom OS installs are blocked."
                else "Samsung Global / Korea / HK (pre-One UI 8): Turn ON 'OEM unlocking' in Developer options, then long-press Volume Up on the blue Download Mode screen.",
                regionalWarnings = warnings,
            )
        }

        val knownFb = FRIENDLY_FASTBOOT_CODENAMES[rawCode]
        val vendor = knownFb?.first ?: mfg.replaceFirstChar { it.uppercase() }.ifBlank { "Android" }
        val devName = knownFb?.second ?: marketName.ifBlank { model.takeIf { it.isNotBlank() && it != "UNKNOWN" } ?: rawCode.ifBlank { "Android Device" } }
        val rule = vendorRule(vendor)
        return DeviceProfileMeta(
            vendor = vendor, displayName = if (devName.startsWith(vendor, ignoreCase = true)) devName else "$vendor $devName",
            canonicalCodename = rawCode.ifBlank { "unknown" }, protocol = FlashProtocol.FASTBOOT,
            hardwareVerified = rawCode in HARDWARE_VERIFIED_CODENAMES,
            unlockMethod = rule.method, vendorUnlockNote = rule.note, regionalWarnings = rule.warnings,
        )
    }
}
