import { normalizeModelCode } from "@universal-android-flasher/loke-protocol";

export type FlashProtocol = "SAMSUNG_ODIN" | "FASTBOOT";
export type SamsungButtonStyle = "BIXBY_VOL_DOWN" | "VOL_UP_VOL_DOWN";
export type UnlockMethodType = "SAMSUNG_ODIN_TOGGLE" | "FASTBOOT_DIRECT" | "OEM_PORTAL_KEY" | "XIAOMI_WAIT_PERIOD" | "CARRIER_OR_VENDOR_LOCKED";

export const NEVER_RELOCK_CUSTOM_ROM_WARNING =
  "NEVER re-lock your bootloader while running LineageOS, /e/OS, Evolution X, crDroid, or PixelOS — re-locking on an unsigned custom OS causes an immediate boot failure. Only Stock firmware (or GrapheneOS on Google Pixel) can safely re-lock.";

export interface DeviceProfileMeta {
  vendor: string; displayName: string; canonicalCodename: string; protocol: FlashProtocol;
  samsungButtonStyle: SamsungButtonStyle | null; requiresExynos9820Android12Baseline: boolean;
  hasKnoxFuse: boolean; minTargetBatteryPercent: number; isLockedCarrierVariant: boolean;
  isChinaHkSnapdragonSamsung: boolean; hardwareVerified: boolean; isGooglePixel: boolean;
  unlockMethod: UnlockMethodType; vendorUnlockNote: string; regionalWarnings: string[];
  neverRelockWarning: string; unlockButtonCombo: string; recoveryHoldOnlyButtons: string; recoveryButtonCombo: string;
}

interface SamsungModelEntry { codename: string; displayName: string; buttonStyle: SamsungButtonStyle; exynos9820Baseline?: boolean; }
type VendorRule = [aliases: string[], method: UnlockMethodType, note: string, warnings: string[]];

const HARDWARE_VERIFIED = new Set(["beyond2lte"]);
const EXYNOS_9820 = new Set(["beyond0lte", "beyond1lte", "beyond2lte", "beyondx", "d1", "d2s", "d2x"]);
const BIXBY_KEYS = new Set(["dreamlte", "dream2lte", "greatlte", "starlte", "star2lte", "crownlte", "beyond0lte", "beyond1lte", "beyond2lte", "beyondx"]);

const SAMSUNG_MODELS: Record<string, SamsungModelEntry> = Object.fromEntries(
  [
    "G950F:dreamlte:Galaxy S8", "G955F:dream2lte:Galaxy S8+", "N950F:greatlte:Galaxy Note 8",
    "G960F:starlte:Galaxy S9", "G965F:star2lte:Galaxy S9+", "N960F:crownlte:Galaxy Note 9",
    "G970F:beyond0lte:Galaxy S10e", "G970N:beyond0lte:Galaxy S10e", "G973F:beyond1lte:Galaxy S10",
    "G973N:beyond1lte:Galaxy S10", "G975F:beyond2lte:Galaxy S10+", "G975N:beyond2lte:Galaxy S10+",
    "G977B:beyondx:Galaxy S10 5G", "N970F:d1:Galaxy Note 10", "N975F:d2s:Galaxy Note 10+",
    "N976B:d2x:Galaxy Note 10+ 5G", "G980F:x1s:Galaxy S20", "G981B:x1s:Galaxy S20 5G",
    "G985F:y2s:Galaxy S20+", "G986B:y2s:Galaxy S20+ 5G", "G988B:z3s:Galaxy S20 Ultra",
    "G780G:r8q:Galaxy S20 FE", "G781B:r8q:Galaxy S20 FE 5G", "N980F:c1s:Galaxy Note 20",
    "N985F:c2s:Galaxy Note 20 Ultra", "G991B:o1s:Galaxy S21", "G996B:t2s:Galaxy S21+",
    "G998B:p3s:Galaxy S21 Ultra", "G990B:r9q:Galaxy S21 FE", "S901B:r0s:Galaxy S22",
    "S906B:g0s:Galaxy S22+", "S908B:b0s:Galaxy S22 Ultra", "S911B:dm1q:Galaxy S23",
    "S916B:dm2q:Galaxy S23+", "S918B:dm3q:Galaxy S23 Ultra", "A346B:a34x:Galaxy A34 5G",
    "A525F:a52q:Galaxy A52", "A528B:a52sxq:Galaxy A52s 5G", "A715F:a71:Galaxy A71",
    "A725F:a72q:Galaxy A72", "A536B:a53x:Galaxy A53 5G", "A546B:a54x:Galaxy A54 5G",
    "T720:gts4lvwifi:Galaxy Tab S5e Wi-Fi", "T725:gts4lv:Galaxy Tab S5e LTE",
    "P610:gta4xlwifi:Galaxy Tab S6 Lite Wi-Fi", "P615:gta4xl:Galaxy Tab S6 Lite LTE",
    "T870:gts7lwifi:Galaxy Tab S7 Wi-Fi", "T970:gts7xlwifi:Galaxy Tab S7+ Wi-Fi",
  ].map((row) => {
    const [m, codename, displayName] = row.split(":") as [string, string, string];
    return [m, { codename, displayName, buttonStyle: BIXBY_KEYS.has(codename) ? "BIXBY_VOL_DOWN" : "VOL_UP_VOL_DOWN", exynos9820Baseline: EXYNOS_9820.has(codename) }];
  }),
);

const FRIENDLY_FASTBOOT: Record<string, [string, string]> = Object.fromEntries(
  [
    "tokay:Google:Pixel 9", "caiman:Google:Pixel 9 Pro", "komodo:Google:Pixel 9 Pro XL", "comet:Google:Pixel 9 Pro Fold",
    "shiba:Google:Pixel 8", "husky:Google:Pixel 8 Pro", "akita:Google:Pixel 8a", "felix:Google:Pixel Fold", "tangorpro:Google:Pixel Tablet",
    "panther:Google:Pixel 7", "cheetah:Google:Pixel 7 Pro", "lynx:Google:Pixel 7a", "oriole:Google:Pixel 6", "raven:Google:Pixel 6 Pro",
    "bluejay:Google:Pixel 6a", "barbet:Google:Pixel 5a", "redfin:Google:Pixel 5", "bramble:Google:Pixel 4a 5G", "sunfish:Google:Pixel 4a",
    "fp5:Fairphone:Fairphone 5", "fp4:Fairphone:Fairphone 4", "fp3:Fairphone:Fairphone 3",
    "pacman:Nothing:Nothing Phone (2a)", "pong:Nothing:Nothing Phone (2)", "spacewar:Nothing:Nothing Phone (1)",
    "waffle:OnePlus:OnePlus 12", "salami:OnePlus:OnePlus 11", "ne2213:OnePlus:OnePlus 10 Pro",
    "lemonades:OnePlus:OnePlus 9R", "lemonadep:OnePlus:OnePlus 9 Pro", "lemonade:OnePlus:OnePlus 9",
    "kebab:OnePlus:OnePlus 8T", "instantnoodlep:OnePlus:OnePlus 8 Pro", "instantnoodle:OnePlus:OnePlus 8",
    "hotdog:OnePlus:OnePlus 7T Pro", "hotdogb:OnePlus:OnePlus 7T", "guacamole:OnePlus:OnePlus 7 Pro", "guacamoleb:OnePlus:OnePlus 7", "avicii:OnePlus:OnePlus Nord",
    "beryllium:Xiaomi:POCO F1", "alioth:Xiaomi:POCO F3", "munch:Xiaomi:POCO F4", "marble:Xiaomi:POCO F5",
    "surya:Xiaomi:POCO X3 NFC", "vayu:Xiaomi:POCO X3 Pro", "umi:Xiaomi:Mi 10", "renoir:Xiaomi:Mi 11 Lite 5G",
    "sweet:Xiaomi:Redmi Note 10 Pro", "spes:Xiaomi:Redmi Note 11", "tapas:Xiaomi:Redmi Note 12", "garnet:Xiaomi:Redmi Note 13 Pro 5G",
    "berlin:Motorola:Edge 20", "dubai:Motorola:Edge 30", "rtwo:Motorola:Edge 40 Pro", "devon:Motorola:Moto G32",
    "hawao:Motorola:Moto G42", "rhode:Motorola:Moto G52", "rhodep:Motorola:Moto G82 5G", "bangkk:Motorola:Moto G84 5G",
    "pdx215:Sony:Xperia 1 III", "pdx223:Sony:Xperia 1 IV", "pdx234:Sony:Xperia 1 V",
    "pdx214:Sony:Xperia 5 III", "pdx224:Sony:Xperia 5 IV", "pdx237:Sony:Xperia 5 V",
    "sake:ASUS:Zenfone 8", "ai2202:ASUS:Zenfone 9", "ai2302:ASUS:Zenfone 10",
  ].map((row) => {
    const [code, vendor, name] = row.split(":") as [string, string, string];
    return [code, [vendor, name]];
  }),
);

const VENDOR_RULES: VendorRule[] = [
  [["google"], "FASTBOOT_DIRECT", "Google Store / global unlocked Pixels unlock directly via Fastboot ('OEM unlocking' toggle + volume confirmation).", [
    "Carrier Lock Check: Verizon (and locked AT&T) Pixels permanently grey out 'OEM unlocking' — even after SIM unlock.",
    "GrapheneOS is exclusive to Google Pixels and is the ONLY custom OS that supports safely re-locking the bootloader.",
    "Multi-Image & A/B Rule: Tensor Pixels (Pixel 6–9) flash boot + dtbo + vendor_kernel_boot + vendor_boot automatically; always tap Advanced -> Reboot to Recovery before sideloading Google Apps.",
  ]],
  [["xiaomi", "redmi", "poco"], "XIAOMI_WAIT_PERIOD", "Xiaomi / Redmi / POCO (HyperOS) require Mi Account binding + Xiaomi Community app unlock approval (strict 1 device/year quota + wait period) before unlocking.", [
    "China Mainland HyperOS (CNXM) models face near-permanent blocks outside official CN community Level 5 verification (+86 phone).",
    "CRITICAL BRICK WARNING: NEVER re-lock the bootloader on a China-hardware Xiaomi phone running a Global ROM (instant hard-brick!).",
    "Check Xiaomi Anti-Rollback (ARB) before downgrading stock MIUI/HyperOS firmware.",
  ]],
  [["motorola", "motorola mobility"], "OEM_PORTAL_KEY", "Motorola requires extracting your device string ('fastboot oem get_unlock_data' — built into this app!) and entering it on the official Motorola Unlock Portal to get your unlock key.", [
    "Carrier Lock Check: US Verizon, AT&T, and TracFone Motorola models are permanently ineligible for unlock keys.",
    "Never re-lock the bootloader after installing a custom OS — re-locking requires stock signed firmware.",
  ]],
  [["sony"], "OEM_PORTAL_KEY", "Sony Xperia requires an official unlock key from Sony Developer World using your IMEI ('fastboot oem unlock 0x<KEY>' — built into this app!).", [
    "Japan Carrier Lock: DoCoMo (SO-*), au (SOG*), and SoftBank Xperia variants have 'Bootloader unlock allowed: No' and cannot be unlocked.",
    "Unlocking an Xperia erases DRM keys (may affect proprietary camera image tuning) and factory resets the phone.",
  ]],
  [["oneplus"], "FASTBOOT_DIRECT", "Global unlocked OnePlus phones unlock directly via Fastboot ('OEM unlocking' + 'fastboot flashing unlock').", [
    "Regional / Carrier Variants: China ColorOS models require the 'Deep Testing' app; US Verizon models are permanently locked; T-Mobile models require SIM unlock + T-Mobile unlock token.",
    "A/B Slot Rule: Always tap Advanced -> Reboot to Recovery between sideloading OS and Google Apps.",
  ]],
  [["oppo", "realme"], "OEM_PORTAL_KEY", "OPPO & Realme require installing the official brand 'Deep Testing' APK and waiting for server approval before Fastboot unlock is allowed.", [
    "Regional Availability: Deep Testing approval quotas and supported models vary heavily by region (India/Global vs China ColorOS/Realme UI).",
    "Never re-lock the bootloader while running a custom OS or GSI.",
  ]],
  [["vivo", "iqoo"], "CARRIER_OR_VENDOR_LOCKED", "Vivo and iQOO do not provide a public global bootloader unlock method for retail phones. Only pre-unlocked developer units can install custom OSes.", ["Standard 'fastboot flashing unlock' is disabled on retail Vivo/iQOO bootloaders."]],
  [["huawei", "honor"], "CARRIER_OR_VENDOR_LOCKED", "Huawei and Honor permanently shut down their official bootloader unlock code portals. Modern HarmonyOS / MagicOS phones cannot be officially unlocked.", ["Only legacy pre-unlocked Huawei/Honor models can flash custom OSes or Project Treble GSIs."]],
  [["fairphone"], "OEM_PORTAL_KEY", "Fairphone 3/4/5 require entering your IMEI + serial number at fairphone.com/bootloader-unlocking-code to unlock the 'OEM unlocking' toggle first.", ["Never re-lock the bootloader on LineageOS or unsigned builds — only Stock Fairphone OS or verified signed builds support re-locking."]],
  [["nothing", "cmf"], "FASTBOOT_DIRECT", "Nothing & CMF phones unlock directly via Fastboot after enabling 'OEM unlocking' in Developer options — no portals or wait periods.", ["A/B Slot Rule: Tap Advanced -> Reboot to Recovery after OS sideload before flashing Google Apps."]],
  [["asus"], "CARRIER_OR_VENDOR_LOCKED", "ASUS discontinued its official Zenfone / ROG Phone Bootloader Unlock Tool servers in 2023. Only previously unlocked ASUS phones can flash custom OSes.", ["If your ASUS bootloader is still locked, official unlocking is currently unavailable from ASUS."]],
  [["lg", "lge"], "CARRIER_OR_VENDOR_LOCKED", "LG permanently shut down its Developer Bootloader Unlock site on December 31, 2021. Only pre-unlocked LG devices can install custom OSes.", ["If already unlocked, standard Fastboot / Custom Recovery flashing works normally."]],
  [["lenovo", "zuk"], "OEM_PORTAL_KEY", "Lenovo phones & tablets vary by model: some unlock directly via Fastboot while China ZUI models require an official Lenovo sn.img unlock token.", ["Verify exact region (Global vs China ZUI) before flashing stock or custom images."]],
  [["nokia", "hmd", "hmd global"], "CARRIER_OR_VENDOR_LOCKED", "Most modern Nokia / HMD phones ship with locked bootloaders without a public unlock portal (only select models like HMD Skyline allow direct unlock).", ["If 'OEM unlocking' is active and your model supports Fastboot unlock, standard Fastboot + Treble GSI applies."]],
  [["zte", "nubia", "redmagic"], "FASTBOOT_DIRECT", "Select global Nubia / RedMagic models unlock via Fastboot after enabling 'OEM unlocking'; carrier ZTE variants are typically locked.", ["Verify exact Global vs China hardware region before flashing boot-stack partitions."]],
  [["tecno", "infinix", "itel", "transsion"], "FASTBOOT_DIRECT", "Transsion (Tecno / Infinix / Itel) models with 'OEM unlocking' enabled unlock via Fastboot ('fastboot flashing unlock'); some newer HiOS/XOS builds restrict unlocking.", [
    "Many Infinix & Tecno devices run MediaTek chipsets and support Project Infinity X, AxionAOSP, or universal Project Treble GSIs via fastbootd + vbmeta --disable-verity!",
    "NEVER flash critical MediaTek partitions (preloader, lk, nvram, proinfo) — Universal Android Flasher hard-blocks them automatically.",
  ]],
  [["htc"], "OEM_PORTAL_KEY", "HTC devices historically require an Unlock_code.bin token from HTCdev.", ["Ensure bootloader is S-OFF or HTCdev-unlocked before flashing custom recovery."]],
  [["shift", "teracube", "essential", "razer", "nvidia", "fxtec", "f(x)tec", "osom"], "FASTBOOT_DIRECT", "Enthusiast-friendly Fastboot Android device — enable 'OEM unlocking' and unlock directly via Fastboot.", ["Always verify A/B slot reboot between OS and Google Apps."]],
];

const DEFAULT_FASTBOOT_RULE: [UnlockMethodType, string, string[]] = [
  "FASTBOOT_DIRECT",
  "Universal Android Fastboot device — enable 'OEM unlocking' in Developer options before unlocking. If no device-specific ROM exists, Project Treble GSI supports most unlockable Android 9–16 phones!",
  [
    "Check your manufacturer's regional unlock rules (some carrier models permanently lock the bootloader).",
    "For MediaTek/Unisoc/Qualcomm Treble devices without a dedicated ROM, use Project Treble GSI via fastbootd + vbmeta verification disabled.",
    "Never re-lock the bootloader while running an unsigned custom OS or GSI.",
  ],
];

export const inferSamsungCodenameFromModel = (model: string): string | null => SAMSUNG_MODELS[normalizeModelCode(model)]?.codename ?? null;

export function resolveDeviceQuery(query: string): { model: string; codename: string; vendor: string } | null {
  const raw = query.trim();
  if (!raw) return null;
  const norm = normalizeModelCode(raw);
  if (SAMSUNG_MODELS[norm]) return { model: `SM-${norm}`, codename: SAMSUNG_MODELS[norm]!.codename, vendor: "samsung" };
  const lower = raw.toLowerCase();
  for (const [k, e] of Object.entries(SAMSUNG_MODELS)) {
    const d = e.displayName.toLowerCase();
    if (e.codename === lower || d === lower || d.endsWith(` ${lower}`)) return { model: `SM-${k}`, codename: e.codename, vendor: "samsung" };
  }
  for (const [code, [vendor, disp]] of Object.entries(FRIENDLY_FASTBOOT)) {
    const d = disp.toLowerCase();
    if (code === lower || d === lower || `${vendor.toLowerCase()} ${d}` === lower) return { model: disp, codename: code, vendor };
  }
  return { model: raw, codename: lower, vendor: "" };
}

export function isCarrierLockedSamsung(model: string, codename: string): boolean {
  const up = model.trim().toUpperCase(), norm = normalizeModelCode(model), c = codename.trim().toLowerCase();
  return /^(SC-|SCG|SCV)/.test(up) || /^[GNSAEFM]\d{3}(U|U1|W|J|D)$/.test(norm) ||
    (c.endsWith("q") && /^(beyond|d1|d2)/.test(c) && !norm.endsWith("0"));
}

export const isChinaHkSnapdragonSamsung = (model: string): boolean => /^[GNS]\d{3}0$/.test(normalizeModelCode(model));

export function resolveDeviceMeta(codename: string, model = "", manufacturer = "", brand = "", marketName = ""): DeviceProfileMeta {
  const rawCode = codename.trim().toLowerCase(), normModel = normalizeModelCode(model);
  const mfg = manufacturer.trim() || brand.trim(), up = model.trim().toUpperCase();
  const isSamsung = mfg.toLowerCase() === "samsung" || /^(SM-|SC-|SCG|SCV)/.test(up) || normModel in SAMSUNG_MODELS || EXYNOS_9820.has(rawCode) || BIXBY_KEYS.has(rawCode);

  if (isSamsung) {
    const entry = SAMSUNG_MODELS[normModel];
    const canonical = entry?.codename ?? ({ beyond2: "beyond2lte", beyond1: "beyond1lte", beyond0: "beyond0lte" }[rawCode] ?? (rawCode || "unknown"));
    const exynos = entry?.exynos9820Baseline === true || EXYNOS_9820.has(canonical);
    const btn: SamsungButtonStyle = entry?.buttonStyle ?? (BIXBY_KEYS.has(canonical) ? "BIXBY_VOL_DOWN" : "VOL_UP_VOL_DOWN");
    const friendly = entry?.displayName ?? (marketName || (model && model !== "UNKNOWN" ? model : "Samsung Device"));
    const locked = isCarrierLockedSamsung(model, rawCode), cnHk = isChinaHkSnapdragonSamsung(model);
    const warnings = [
      ...(locked ? ["PERMANENTLY LOCKED VARIANT: North American (U/U1/W) and Japanese carrier (SC-/SCG/SCV/J/D) Samsung models cannot unlock their bootloader."] : []),
      ...(cnHk ? ["Hong Kong / Taiwan / China Snapdragon variant (suffix '0'): Unlockable, but uses a DIFFERENT Snapdragon chipset & codename than Global Exynos ('F'/'B'/'N'). NEVER flash Exynos builds on it!"] : []),
      "Samsung One UI 8 (Stock Android 16) permanently removed OEM Bootloader Unlocking on newer/updated stock Samsung phones. Pre-One UI 8 stock phones remain unlockable.",
      "Samsung Knox Guard (KG): After unlocking, connect Wi-Fi briefly on the welcome screen so KG STATUS changes from Prenormal -> Checking.",
      "One UI 3+ Hardware Rule: Keep the USB cable plugged in while holding Recovery buttons — Samsung ignores Recovery combos without USB connected.",
      "Returning to Stock: Always flash full CSC_* (NEVER HOME_CSC) when reverting from a Custom OS to avoid /omr bootloop, and never downgrade below your current Bootloader revision (SW REV).",
    ];
    const bix = btn === "BIXBY_VOL_DOWN";
    return {
      vendor: "Samsung", displayName: friendly.toLowerCase().startsWith("samsung") ? friendly : `Samsung ${friendly}`,
      canonicalCodename: canonical, protocol: "SAMSUNG_ODIN", samsungButtonStyle: btn,
      requiresExynos9820Android12Baseline: exynos, hasKnoxFuse: true, minTargetBatteryPercent: exynos ? 50 : 30,
      isLockedCarrierVariant: locked, isChinaHkSnapdragonSamsung: cnHk, hardwareVerified: HARDWARE_VERIFIED.has(canonical), isGooglePixel: false,
      unlockMethod: locked ? "CARRIER_OR_VENDOR_LOCKED" : "SAMSUNG_ODIN_TOGGLE",
      vendorUnlockNote: locked
        ? "Permanently locked carrier Samsung hardware (North America U/U1/W or Japan SC-/J/D). Custom OS installs are blocked."
        : "Samsung Global / Korea / HK (pre-One UI 8): Turn ON 'OEM unlocking' in Developer options, then long-press Volume Up on the blue Download Mode screen.",
      regionalWarnings: warnings, neverRelockWarning: NEVER_RELOCK_CUSTOM_ROM_WARNING,
      unlockButtonCombo: bix ? "Hold Volume Down + Bixby (bottom 2 buttons on the LEFT edge) right as it restarts (keep USB plugged in), then long-press Volume Up" : "Hold Volume Up + Volume Down right as it restarts (keep USB plugged in), then long-press Volume Up",
      recoveryHoldOnlyButtons: bix ? "Volume Up + Bixby + Power (top-left + bottom-left + right)" : "Volume Up + Power",
      recoveryButtonCombo: bix ? "Hold Volume Down + Power until black, then immediately hold Volume Up + Bixby + Power" : "Hold Volume Down + Power until black, then immediately hold Volume Up + Power",
    };
  }

  const known = FRIENDLY_FASTBOOT[rawCode];
  const vendor = known?.[0] ?? (mfg ? mfg[0]!.toUpperCase() + mfg.slice(1) : "Android");
  const name = known?.[1] ?? (marketName || (model && model !== "UNKNOWN" ? model : rawCode || "Android Device"));
  const matched = VENDOR_RULES.find(([aliases]) => aliases.includes(vendor.toLowerCase()));
  const [unlockMethod, vendorUnlockNote, regionalWarnings] = matched ? [matched[1], matched[2], matched[3]] : DEFAULT_FASTBOOT_RULE;
  return {
    vendor, displayName: name.toLowerCase().startsWith(vendor.toLowerCase()) ? name : `${vendor} ${name}`,
    canonicalCodename: rawCode || "unknown", protocol: "FASTBOOT", samsungButtonStyle: null,
    requiresExynos9820Android12Baseline: false, hasKnoxFuse: false, minTargetBatteryPercent: 30,
    isLockedCarrierVariant: false, isChinaHkSnapdragonSamsung: false, hardwareVerified: HARDWARE_VERIFIED.has(rawCode),
    isGooglePixel: vendor.toLowerCase() === "google", unlockMethod, vendorUnlockNote, regionalWarnings,
    neverRelockWarning: NEVER_RELOCK_CUSTOM_ROM_WARNING,
    unlockButtonCombo: "Press Volume Up + Power on the phone when prompted", recoveryHoldOnlyButtons: "",
    recoveryButtonCombo: "Device reboots into Recovery automatically (or pick Recovery mode using Volume + Power)",
  };
}
