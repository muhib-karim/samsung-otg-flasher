import { normalizeModelCode } from "@samsung-otg-flasher/loke-protocol";

export type FlashProtocol = "SAMSUNG_ODIN" | "FASTBOOT";
export type SamsungButtonStyle = "BIXBY_VOL_DOWN" | "VOL_UP_VOL_DOWN";
export type UnlockMethodType =
  | "SAMSUNG_ODIN_TOGGLE"
  | "FASTBOOT_DIRECT"
  | "OEM_PORTAL_KEY"
  | "XIAOMI_WAIT_PERIOD"
  | "CARRIER_OR_VENDOR_LOCKED";

export const NEVER_RELOCK_CUSTOM_ROM_WARNING =
  "NEVER re-lock your bootloader while running LineageOS, /e/OS, Evolution X, crDroid, or PixelOS — re-locking on an unsigned custom OS causes an immediate boot failure. Only Stock firmware (or GrapheneOS on Google Pixel) can safely re-lock.";

export interface DeviceProfileMeta {
  vendor: string;
  displayName: string;
  canonicalCodename: string;
  protocol: FlashProtocol;
  samsungButtonStyle: SamsungButtonStyle | null;
  requiresExynos9820Android12Baseline: boolean;
  hasKnoxFuse: boolean;
  minTargetBatteryPercent: number;
  isLockedCarrierVariant: boolean;
  isChinaHkSnapdragonSamsung: boolean;
  hardwareVerified: boolean;
  isGooglePixel: boolean;
  unlockMethod: UnlockMethodType;
  vendorUnlockNote: string;
  regionalWarnings: string[];
  neverRelockWarning: string;
  unlockButtonCombo: string;
  recoveryHoldOnlyButtons: string;
  recoveryButtonCombo: string;
}

interface SamsungModelEntry {
  codename: string;
  displayName: string;
  buttonStyle: SamsungButtonStyle;
  exynos9820Baseline?: boolean;
}

const SAMSUNG_MODELS: Record<string, SamsungModelEntry> = {
  G950F: { codename: "dreamlte", displayName: "Galaxy S8", buttonStyle: "BIXBY_VOL_DOWN" },
  G955F: { codename: "dream2lte", displayName: "Galaxy S8+", buttonStyle: "BIXBY_VOL_DOWN" },
  N950F: { codename: "greatlte", displayName: "Galaxy Note 8", buttonStyle: "BIXBY_VOL_DOWN" },
  G960F: { codename: "starlte", displayName: "Galaxy S9", buttonStyle: "BIXBY_VOL_DOWN" },
  G965F: { codename: "star2lte", displayName: "Galaxy S9+", buttonStyle: "BIXBY_VOL_DOWN" },
  N960F: { codename: "crownlte", displayName: "Galaxy Note 9", buttonStyle: "BIXBY_VOL_DOWN" },
  G970F: { codename: "beyond0lte", displayName: "Galaxy S10e", buttonStyle: "BIXBY_VOL_DOWN", exynos9820Baseline: true },
  G970N: { codename: "beyond0lte", displayName: "Galaxy S10e", buttonStyle: "BIXBY_VOL_DOWN", exynos9820Baseline: true },
  G973F: { codename: "beyond1lte", displayName: "Galaxy S10", buttonStyle: "BIXBY_VOL_DOWN", exynos9820Baseline: true },
  G973N: { codename: "beyond1lte", displayName: "Galaxy S10", buttonStyle: "BIXBY_VOL_DOWN", exynos9820Baseline: true },
  G975F: { codename: "beyond2lte", displayName: "Galaxy S10+", buttonStyle: "BIXBY_VOL_DOWN", exynos9820Baseline: true },
  G975N: { codename: "beyond2lte", displayName: "Galaxy S10+", buttonStyle: "BIXBY_VOL_DOWN", exynos9820Baseline: true },
  G977B: { codename: "beyondx", displayName: "Galaxy S10 5G", buttonStyle: "BIXBY_VOL_DOWN", exynos9820Baseline: true },
  N970F: { codename: "d1", displayName: "Galaxy Note 10", buttonStyle: "VOL_UP_VOL_DOWN", exynos9820Baseline: true },
  N975F: { codename: "d2s", displayName: "Galaxy Note 10+", buttonStyle: "VOL_UP_VOL_DOWN", exynos9820Baseline: true },
  N976B: { codename: "d2x", displayName: "Galaxy Note 10+ 5G", buttonStyle: "VOL_UP_VOL_DOWN", exynos9820Baseline: true },
  G980F: { codename: "x1s", displayName: "Galaxy S20", buttonStyle: "VOL_UP_VOL_DOWN" },
  G981B: { codename: "x1s", displayName: "Galaxy S20 5G", buttonStyle: "VOL_UP_VOL_DOWN" },
  G985F: { codename: "y2s", displayName: "Galaxy S20+", buttonStyle: "VOL_UP_VOL_DOWN" },
  G986B: { codename: "y2s", displayName: "Galaxy S20+ 5G", buttonStyle: "VOL_UP_VOL_DOWN" },
  G988B: { codename: "z3s", displayName: "Galaxy S20 Ultra", buttonStyle: "VOL_UP_VOL_DOWN" },
  G780G: { codename: "r8q", displayName: "Galaxy S20 FE", buttonStyle: "VOL_UP_VOL_DOWN" },
  G781B: { codename: "r8q", displayName: "Galaxy S20 FE 5G", buttonStyle: "VOL_UP_VOL_DOWN" },
  N980F: { codename: "c1s", displayName: "Galaxy Note 20", buttonStyle: "VOL_UP_VOL_DOWN" },
  N985F: { codename: "c2s", displayName: "Galaxy Note 20 Ultra", buttonStyle: "VOL_UP_VOL_DOWN" },
  G991B: { codename: "o1s", displayName: "Galaxy S21", buttonStyle: "VOL_UP_VOL_DOWN" },
  G996B: { codename: "t2s", displayName: "Galaxy S21+", buttonStyle: "VOL_UP_VOL_DOWN" },
  G998B: { codename: "p3s", displayName: "Galaxy S21 Ultra", buttonStyle: "VOL_UP_VOL_DOWN" },
  G990B: { codename: "r9q", displayName: "Galaxy S21 FE", buttonStyle: "VOL_UP_VOL_DOWN" },
  S901B: { codename: "r0s", displayName: "Galaxy S22", buttonStyle: "VOL_UP_VOL_DOWN" },
  S906B: { codename: "g0s", displayName: "Galaxy S22+", buttonStyle: "VOL_UP_VOL_DOWN" },
  S908B: { codename: "b0s", displayName: "Galaxy S22 Ultra", buttonStyle: "VOL_UP_VOL_DOWN" },
  S911B: { codename: "dm1q", displayName: "Galaxy S23", buttonStyle: "VOL_UP_VOL_DOWN" },
  S916B: { codename: "dm2q", displayName: "Galaxy S23+", buttonStyle: "VOL_UP_VOL_DOWN" },
  S918B: { codename: "dm3q", displayName: "Galaxy S23 Ultra", buttonStyle: "VOL_UP_VOL_DOWN" },
  A346B: { codename: "a34x", displayName: "Galaxy A34 5G", buttonStyle: "VOL_UP_VOL_DOWN" },
  A525F: { codename: "a52q", displayName: "Galaxy A52", buttonStyle: "VOL_UP_VOL_DOWN" },
  A528B: { codename: "a52sxq", displayName: "Galaxy A52s 5G", buttonStyle: "VOL_UP_VOL_DOWN" },
  A715F: { codename: "a71", displayName: "Galaxy A71", buttonStyle: "VOL_UP_VOL_DOWN" },
  A725F: { codename: "a72q", displayName: "Galaxy A72", buttonStyle: "VOL_UP_VOL_DOWN" },
  A536B: { codename: "a53x", displayName: "Galaxy A53 5G", buttonStyle: "VOL_UP_VOL_DOWN" },
  A546B: { codename: "a54x", displayName: "Galaxy A54 5G", buttonStyle: "VOL_UP_VOL_DOWN" },
  T720: { codename: "gts4lvwifi", displayName: "Galaxy Tab S5e Wi-Fi", buttonStyle: "VOL_UP_VOL_DOWN" },
  T725: { codename: "gts4lv", displayName: "Galaxy Tab S5e LTE", buttonStyle: "VOL_UP_VOL_DOWN" },
  P610: { codename: "gta4xlwifi", displayName: "Galaxy Tab S6 Lite Wi-Fi", buttonStyle: "VOL_UP_VOL_DOWN" },
  P615: { codename: "gta4xl", displayName: "Galaxy Tab S6 Lite LTE", buttonStyle: "VOL_UP_VOL_DOWN" },
  T870: { codename: "gts7lwifi", displayName: "Galaxy Tab S7 Wi-Fi", buttonStyle: "VOL_UP_VOL_DOWN" },
  T970: { codename: "gts7xlwifi", displayName: "Galaxy Tab S7+ Wi-Fi", buttonStyle: "VOL_UP_VOL_DOWN" },
};

const HARDWARE_VERIFIED = new Set(["beyond2lte"]);
const EXYNOS_9820 = new Set(["beyond0lte", "beyond1lte", "beyond2lte", "beyondx", "d1", "d2s", "d2x"]);
const BIXBY_KEYS = new Set(["dreamlte", "dream2lte", "greatlte", "starlte", "star2lte", "crownlte", "beyond0lte", "beyond1lte", "beyond2lte", "beyondx"]);

const FRIENDLY_FASTBOOT: Record<string, [string, string]> = {
  tokay: ["Google", "Pixel 9"],
  caiman: ["Google", "Pixel 9 Pro"],
  komodo: ["Google", "Pixel 9 Pro XL"],
  comet: ["Google", "Pixel 9 Pro Fold"],
  shiba: ["Google", "Pixel 8"],
  husky: ["Google", "Pixel 8 Pro"],
  akita: ["Google", "Pixel 8a"],
  felix: ["Google", "Pixel Fold"],
  tangorpro: ["Google", "Pixel Tablet"],
  panther: ["Google", "Pixel 7"],
  cheetah: ["Google", "Pixel 7 Pro"],
  lynx: ["Google", "Pixel 7a"],
  oriole: ["Google", "Pixel 6"],
  raven: ["Google", "Pixel 6 Pro"],
  bluejay: ["Google", "Pixel 6a"],
  barbet: ["Google", "Pixel 5a"],
  redfin: ["Google", "Pixel 5"],
  bramble: ["Google", "Pixel 4a 5G"],
  sunfish: ["Google", "Pixel 4a"],
  fp5: ["Fairphone", "Fairphone 5"],
  fp4: ["Fairphone", "Fairphone 4"],
  fp3: ["Fairphone", "Fairphone 3"],
  pacman: ["Nothing", "Nothing Phone (2a)"],
  pong: ["Nothing", "Nothing Phone (2)"],
  spacewar: ["Nothing", "Nothing Phone (1)"],
  waffle: ["OnePlus", "OnePlus 12"],
  salami: ["OnePlus", "OnePlus 11"],
  ne2213: ["OnePlus", "OnePlus 10 Pro"],
  lemonades: ["OnePlus", "OnePlus 9R"],
  lemonadep: ["OnePlus", "OnePlus 9 Pro"],
  lemonade: ["OnePlus", "OnePlus 9"],
  kebab: ["OnePlus", "OnePlus 8T"],
  instantnoodlep: ["OnePlus", "OnePlus 8 Pro"],
  instantnoodle: ["OnePlus", "OnePlus 8"],
  hotdog: ["OnePlus", "OnePlus 7T Pro"],
  hotdogb: ["OnePlus", "OnePlus 7T"],
  guacamole: ["OnePlus", "OnePlus 7 Pro"],
  guacamoleb: ["OnePlus", "OnePlus 7"],
  avicii: ["OnePlus", "OnePlus Nord"],
  beryllium: ["Xiaomi", "POCO F1"],
  alioth: ["Xiaomi", "POCO F3"],
  munch: ["Xiaomi", "POCO F4"],
  marble: ["Xiaomi", "POCO F5"],
  surya: ["Xiaomi", "POCO X3 NFC"],
  vayu: ["Xiaomi", "POCO X3 Pro"],
  umi: ["Xiaomi", "Mi 10"],
  renoir: ["Xiaomi", "Mi 11 Lite 5G"],
  sweet: ["Xiaomi", "Redmi Note 10 Pro"],
  spes: ["Xiaomi", "Redmi Note 11"],
  tapas: ["Xiaomi", "Redmi Note 12"],
  garnet: ["Xiaomi", "Redmi Note 13 Pro 5G"],
  berlin: ["Motorola", "Edge 20"],
  dubai: ["Motorola", "Edge 30"],
  rtwo: ["Motorola", "Edge 40 Pro"],
  devon: ["Motorola", "Moto G32"],
  hawao: ["Motorola", "Moto G42"],
  rhode: ["Motorola", "Moto G52"],
  rhodep: ["Motorola", "Moto G82 5G"],
  bangkk: ["Motorola", "Moto G84 5G"],
  pdx215: ["Sony", "Xperia 1 III"],
  pdx223: ["Sony", "Xperia 1 IV"],
  pdx234: ["Sony", "Xperia 1 V"],
  pdx214: ["Sony", "Xperia 5 III"],
  pdx224: ["Sony", "Xperia 5 IV"],
  pdx237: ["Sony", "Xperia 5 V"],
  sake: ["ASUS", "Zenfone 8"],
  ai2202: ["ASUS", "Zenfone 9"],
  ai2302: ["ASUS", "Zenfone 10"],
};

export function inferSamsungCodenameFromModel(model: string): string | null {
  return SAMSUNG_MODELS[normalizeModelCode(model)]?.codename ?? null;
}

/** Resolves a user-entered model (`SM-G975F`), friendly name (`S10+`, `Pixel 8`), or codename (`beyond2lte`, `shiba`). */
export function resolveDeviceQuery(query: string): { model: string; codename: string; vendor: string } | null {
  const raw = query.trim();
  if (!raw) return null;
  const norm = normalizeModelCode(raw);
  const samsung = SAMSUNG_MODELS[norm];
  if (samsung) {
    return { model: `SM-${norm}`, codename: samsung.codename, vendor: "samsung" };
  }
  const lower = raw.toLowerCase();
  for (const [modelKey, entry] of Object.entries(SAMSUNG_MODELS)) {
    const disp = entry.displayName.toLowerCase();
    if (entry.codename === lower || disp === lower || disp.endsWith(` ${lower}`)) {
      return { model: `SM-${modelKey}`, codename: entry.codename, vendor: "samsung" };
    }
  }
  for (const [code, [vendor, displayName]] of Object.entries(FRIENDLY_FASTBOOT)) {
    const disp = displayName.toLowerCase();
    if (code === lower || disp === lower || `${vendor.toLowerCase()} ${disp}` === lower) {
      return { model: displayName, codename: code, vendor };
    }
  }
  return { model: raw, codename: lower, vendor: "" };
}

export function isCarrierLockedSamsung(model: string, codename: string): boolean {
  const rawUpper = model.trim().toUpperCase();
  const norm = normalizeModelCode(model);
  const c = codename.trim().toLowerCase();
  if (rawUpper.startsWith("SC-") || rawUpper.startsWith("SCG") || rawUpper.startsWith("SCV")) {
    return true;
  }
  if (/^[GNSAEFM]\d{3}(U|U1|W|J|D)$/.test(norm)) {
    return true;
  }
  if (c.endsWith("q") && (c.startsWith("beyond") || c.startsWith("d1") || c.startsWith("d2")) && !norm.endsWith("0")) {
    return true;
  }
  return false;
}

export function isChinaHkSnapdragonSamsung(model: string): boolean {
  return /^[GNS]\d{3}0$/.test(normalizeModelCode(model));
}

function vendorRulesForFastboot(vendor: string): {
  unlockMethod: UnlockMethodType;
  vendorUnlockNote: string;
  regionalWarnings: string[];
} {
  switch (vendor.toLowerCase()) {
    case "google":
      return {
        unlockMethod: "FASTBOOT_DIRECT",
        vendorUnlockNote: "Google Store / global unlocked Pixels unlock directly via Fastboot ('OEM unlocking' toggle + volume confirmation).",
        regionalWarnings: [
          "Carrier Lock Check: Verizon (and locked AT&T) Pixels permanently grey out 'OEM unlocking' — even after SIM unlock.",
          "GrapheneOS is exclusive to Google Pixels and is the ONLY custom OS that supports safely re-locking the bootloader.",
          "Multi-Image & A/B Rule: Tensor Pixels (Pixel 6–9) flash boot + dtbo + vendor_kernel_boot + vendor_boot automatically; always tap Advanced -> Reboot to Recovery before sideloading Google Apps.",
        ],
      };
    case "xiaomi":
    case "redmi":
    case "poco":
      return {
        unlockMethod: "XIAOMI_WAIT_PERIOD",
        vendorUnlockNote: "Xiaomi / Redmi / POCO (HyperOS) require Mi Account binding + Xiaomi Community app unlock approval (strict 1 device/year quota + wait period) before unlocking.",
        regionalWarnings: [
          "China Mainland HyperOS (CNXM) models face near-permanent blocks outside official CN community Level 5 verification (+86 phone).",
          "CRITICAL BRICK WARNING: NEVER re-lock the bootloader on a China-hardware Xiaomi phone running a Global ROM (instant hard-brick!).",
          "Check Xiaomi Anti-Rollback (ARB) before downgrading stock MIUI/HyperOS firmware.",
        ],
      };
    case "motorola":
    case "motorola mobility":
      return {
        unlockMethod: "OEM_PORTAL_KEY",
        vendorUnlockNote: "Motorola requires extracting your device string ('fastboot oem get_unlock_data' — built into this app!) and entering it on the official Motorola Unlock Portal to get your unlock key.",
        regionalWarnings: [
          "Carrier Lock Check: US Verizon, AT&T, and TracFone Motorola models are permanently ineligible for unlock keys.",
          "Never re-lock the bootloader after installing a custom OS — re-locking requires stock signed firmware.",
        ],
      };
    case "sony":
      return {
        unlockMethod: "OEM_PORTAL_KEY",
        vendorUnlockNote: "Sony Xperia requires an official unlock key from Sony Developer World using your IMEI ('fastboot oem unlock 0x<KEY>' — built into this app!).",
        regionalWarnings: [
          "Japan Carrier Lock: DoCoMo (SO-*), au (SOG*), and SoftBank Xperia variants have 'Bootloader unlock allowed: No' and cannot be unlocked.",
          "Unlocking an Xperia erases DRM keys (may affect proprietary camera image tuning) and factory resets the phone.",
        ],
      };
    case "oneplus":
      return {
        unlockMethod: "FASTBOOT_DIRECT",
        vendorUnlockNote: "Global unlocked OnePlus phones unlock directly via Fastboot ('OEM unlocking' + 'fastboot flashing unlock').",
        regionalWarnings: [
          "Regional / Carrier Variants: China ColorOS models require the 'Deep Testing' app; US Verizon models are permanently locked; T-Mobile models require SIM unlock + T-Mobile unlock token.",
          "A/B Slot Rule: Always tap Advanced -> Reboot to Recovery between sideloading OS and Google Apps.",
        ],
      };
    case "oppo":
    case "realme":
      return {
        unlockMethod: "OEM_PORTAL_KEY",
        vendorUnlockNote: "OPPO & Realme require installing the official brand 'Deep Testing' APK and waiting for server approval before Fastboot unlock is allowed.",
        regionalWarnings: [
          "Regional Availability: Deep Testing approval quotas and supported models vary heavily by region (India/Global vs China ColorOS/Realme UI).",
          "Never re-lock the bootloader while running a custom OS or GSI.",
        ],
      };
    case "vivo":
    case "iqoo":
      return {
        unlockMethod: "CARRIER_OR_VENDOR_LOCKED",
        vendorUnlockNote: "Vivo and iQOO do not provide a public global bootloader unlock method for retail phones. Only pre-unlocked developer units can install custom OSes.",
        regionalWarnings: ["Standard 'fastboot flashing unlock' is disabled on retail Vivo/iQOO bootloaders."],
      };
    case "huawei":
    case "honor":
      return {
        unlockMethod: "CARRIER_OR_VENDOR_LOCKED",
        vendorUnlockNote: "Huawei and Honor permanently shut down their official bootloader unlock code portals. Modern HarmonyOS / MagicOS phones cannot be officially unlocked.",
        regionalWarnings: ["Only legacy pre-unlocked Huawei/Honor models can flash custom OSes or Project Treble GSIs."],
      };
    case "fairphone":
      return {
        unlockMethod: "OEM_PORTAL_KEY",
        vendorUnlockNote: "Fairphone 3/4/5 require entering your IMEI + serial number at fairphone.com/bootloader-unlocking-code to unlock the 'OEM unlocking' toggle first.",
        regionalWarnings: [
          "Never re-lock the bootloader on LineageOS or unsigned builds — only Stock Fairphone OS or verified signed builds support re-locking.",
        ],
      };
    case "nothing":
    case "cmf":
      return {
        unlockMethod: "FASTBOOT_DIRECT",
        vendorUnlockNote: "Nothing & CMF phones unlock directly via Fastboot after enabling 'OEM unlocking' in Developer options — no portals or wait periods.",
        regionalWarnings: ["A/B Slot Rule: Tap Advanced -> Reboot to Recovery after OS sideload before flashing Google Apps."],
      };
    case "asus":
      return {
        unlockMethod: "CARRIER_OR_VENDOR_LOCKED",
        vendorUnlockNote: "ASUS discontinued its official Zenfone / ROG Phone Bootloader Unlock Tool servers in 2023. Only previously unlocked ASUS phones can flash custom OSes.",
        regionalWarnings: ["If your ASUS bootloader is still locked, official unlocking is currently unavailable from ASUS."],
      };
    case "lg":
    case "lge":
      return {
        unlockMethod: "CARRIER_OR_VENDOR_LOCKED",
        vendorUnlockNote: "LG permanently shut down its Developer Bootloader Unlock site on December 31, 2021. Only pre-unlocked LG devices can install custom OSes.",
        regionalWarnings: ["If already unlocked, standard Fastboot / Custom Recovery flashing works normally."],
      };
    case "lenovo":
    case "zuk":
      return {
        unlockMethod: "OEM_PORTAL_KEY",
        vendorUnlockNote: "Lenovo phones & tablets vary by model: some unlock directly via Fastboot while China ZUI models require an official Lenovo sn.img unlock token.",
        regionalWarnings: ["Verify exact region (Global vs China ZUI) before flashing stock or custom images."],
      };
    case "nokia":
    case "hmd":
    case "hmd global":
      return {
        unlockMethod: "CARRIER_OR_VENDOR_LOCKED",
        vendorUnlockNote: "Most modern Nokia / HMD phones ship with locked bootloaders without a public unlock portal (only select models like HMD Skyline allow direct unlock).",
        regionalWarnings: ["If 'OEM unlocking' is active and your model supports Fastboot unlock, standard Fastboot + Treble GSI applies."],
      };
    case "zte":
    case "nubia":
    case "redmagic":
      return {
        unlockMethod: "FASTBOOT_DIRECT",
        vendorUnlockNote: "Select global Nubia / RedMagic models unlock via Fastboot after enabling 'OEM unlocking'; carrier ZTE variants are typically locked.",
        regionalWarnings: ["Verify exact Global vs China hardware region before flashing boot-stack partitions."],
      };
    case "tecno":
    case "infinix":
    case "itel":
    case "transsion":
      return {
        unlockMethod: "FASTBOOT_DIRECT",
        vendorUnlockNote: "Transsion (Tecno / Infinix / Itel) models with 'OEM unlocking' enabled unlock via Fastboot ('fastboot flashing unlock'); some newer HiOS/XOS builds restrict unlocking.",
        regionalWarnings: [
          "Many Infinix & Tecno devices run MediaTek chipsets and support Project Infinity X, AxionAOSP, or universal Project Treble GSIs via fastbootd + vbmeta --disable-verity!",
          "NEVER flash critical MediaTek partitions (preloader, lk, nvram, proinfo) — Universal Android Flasher hard-blocks them automatically.",
        ],
      };
    case "htc":
      return {
        unlockMethod: "OEM_PORTAL_KEY",
        vendorUnlockNote: "HTC devices historically require an Unlock_code.bin token from HTCdev.",
        regionalWarnings: ["Ensure bootloader is S-OFF or HTCdev-unlocked before flashing custom recovery."],
      };
    case "shift":
    case "teracube":
    case "essential":
    case "razer":
    case "nvidia":
    case "fxtec":
    case "f(x)tec":
    case "osom":
      return {
        unlockMethod: "FASTBOOT_DIRECT",
        vendorUnlockNote: "Enthusiast-friendly Fastboot Android device — enable 'OEM unlocking' and unlock directly via Fastboot.",
        regionalWarnings: ["Always verify A/B slot reboot between OS and Google Apps."],
      };
    default:
      return {
        unlockMethod: "FASTBOOT_DIRECT",
        vendorUnlockNote: "Universal Android Fastboot device — enable 'OEM unlocking' in Developer options before unlocking. If no device-specific ROM exists, Project Treble GSI supports most unlockable Android 9–16 phones!",
        regionalWarnings: [
          "Check your manufacturer's regional unlock rules (some carrier models permanently lock the bootloader).",
          "For MediaTek/Unisoc/Qualcomm Treble devices without a dedicated ROM, use Project Treble GSI via fastbootd + vbmeta verification disabled.",
          "Never re-lock the bootloader while running an unsigned custom OS or GSI.",
        ],
      };
  }
}

export function resolveDeviceMeta(
  codename: string,
  model = "",
  manufacturer = "",
  brand = "",
  marketName = "",
): DeviceProfileMeta {
  const rawCode = codename.trim().toLowerCase();
  const normModel = normalizeModelCode(model);
  const mfg = manufacturer.trim() || brand.trim();
  const modelUpper = model.trim().toUpperCase();

  const isSamsung =
    mfg.toLowerCase() === "samsung" ||
    modelUpper.startsWith("SM-") ||
    modelUpper.startsWith("SC-") ||
    modelUpper.startsWith("SCG") ||
    modelUpper.startsWith("SCV") ||
    normModel in SAMSUNG_MODELS ||
    EXYNOS_9820.has(rawCode) ||
    BIXBY_KEYS.has(rawCode);

  if (isSamsung) {
    const entry = SAMSUNG_MODELS[normModel];
    const canonical =
      entry?.codename ??
      (rawCode === "beyond2" ? "beyond2lte" : rawCode === "beyond1" ? "beyond1lte" : rawCode === "beyond0" ? "beyond0lte" : rawCode || "unknown");
    const exynos = entry?.exynos9820Baseline === true || EXYNOS_9820.has(canonical);
    const btnStyle: SamsungButtonStyle = entry?.buttonStyle ?? (BIXBY_KEYS.has(canonical) ? "BIXBY_VOL_DOWN" : "VOL_UP_VOL_DOWN");
    const friendly = entry?.displayName ?? (marketName || (model && model !== "UNKNOWN" ? model : "Samsung Device"));
    const displayName = friendly.toLowerCase().startsWith("samsung") ? friendly : `Samsung ${friendly}`;
    const isLockedCarrier = isCarrierLockedSamsung(model, rawCode);
    const cnHkSnap = isChinaHkSnapdragonSamsung(model);

    const samsungWarnings: string[] = [];
    if (isLockedCarrier) {
      samsungWarnings.push("PERMANENTLY LOCKED VARIANT: North American (U/U1/W) and Japanese carrier (SC-/SCG/SCV/J/D) Samsung models cannot unlock their bootloader.");
    }
    if (cnHkSnap) {
      samsungWarnings.push("Hong Kong / Taiwan / China Snapdragon variant (suffix '0'): Unlockable, but uses a DIFFERENT Snapdragon chipset & codename than Global Exynos ('F'/'B'/'N'). NEVER flash Exynos builds on it!");
    }
    samsungWarnings.push(
      "Samsung One UI 8 (Stock Android 16) permanently removed OEM Bootloader Unlocking on newer/updated stock Samsung phones. Pre-One UI 8 stock phones remain unlockable.",
      "Samsung Knox Guard (KG): After unlocking, connect Wi-Fi briefly on the welcome screen so KG STATUS changes from Prenormal -> Checking.",
      "One UI 3+ Hardware Rule: Keep the USB cable plugged in while holding Recovery buttons — Samsung ignores Recovery combos without USB connected.",
      "Returning to Stock: Always flash full CSC_* (NEVER HOME_CSC) when reverting from a Custom OS to avoid /omr bootloop, and never downgrade below your current Bootloader revision (SW REV).",
    );

    return {
      vendor: "Samsung",
      displayName,
      canonicalCodename: canonical,
      protocol: "SAMSUNG_ODIN",
      samsungButtonStyle: btnStyle,
      requiresExynos9820Android12Baseline: exynos,
      hasKnoxFuse: true,
      minTargetBatteryPercent: exynos ? 50 : 30,
      isLockedCarrierVariant: isLockedCarrier,
      isChinaHkSnapdragonSamsung: cnHkSnap,
      hardwareVerified: HARDWARE_VERIFIED.has(canonical),
      isGooglePixel: false,
      unlockMethod: isLockedCarrier ? "CARRIER_OR_VENDOR_LOCKED" : "SAMSUNG_ODIN_TOGGLE",
      vendorUnlockNote: isLockedCarrier
        ? "Permanently locked carrier Samsung hardware (North America U/U1/W or Japan SC-/J/D). Custom OS installs are blocked."
        : "Samsung Global / Korea / HK (pre-One UI 8): Turn ON 'OEM unlocking' in Developer options, then long-press Volume Up on the blue Download Mode screen.",
      regionalWarnings: samsungWarnings,
      neverRelockWarning: NEVER_RELOCK_CUSTOM_ROM_WARNING,
      unlockButtonCombo:
        btnStyle === "BIXBY_VOL_DOWN"
          ? "Hold Volume Down + Bixby (bottom 2 buttons on the LEFT edge) right as it restarts (keep USB plugged in), then long-press Volume Up"
          : "Hold Volume Up + Volume Down right as it restarts (keep USB plugged in), then long-press Volume Up",
      recoveryHoldOnlyButtons:
        btnStyle === "BIXBY_VOL_DOWN"
          ? "Volume Up + Bixby + Power (top-left + bottom-left + right)"
          : "Volume Up + Power",
      recoveryButtonCombo:
        btnStyle === "BIXBY_VOL_DOWN"
          ? "Hold Volume Down + Power until black, then immediately hold Volume Up + Bixby + Power"
          : "Hold Volume Down + Power until black, then immediately hold Volume Up + Power",
    };
  }

  const known = FRIENDLY_FASTBOOT[rawCode];
  const vendor = known?.[0] ?? (mfg ? mfg[0]!.toUpperCase() + mfg.slice(1) : "Android");
  const name = known?.[1] ?? (marketName || (model && model !== "UNKNOWN" ? model : rawCode || "Android Device"));
  const displayName = name.toLowerCase().startsWith(vendor.toLowerCase()) ? name : `${vendor} ${name}`;
  const rules = vendorRulesForFastboot(vendor);

  return {
    vendor,
    displayName,
    canonicalCodename: rawCode || "unknown",
    protocol: "FASTBOOT",
    samsungButtonStyle: null,
    requiresExynos9820Android12Baseline: false,
    hasKnoxFuse: false,
    minTargetBatteryPercent: 30,
    isLockedCarrierVariant: false,
    isChinaHkSnapdragonSamsung: false,
    hardwareVerified: HARDWARE_VERIFIED.has(rawCode),
    isGooglePixel: vendor.toLowerCase() === "google",
    unlockMethod: rules.unlockMethod,
    vendorUnlockNote: rules.vendorUnlockNote,
    regionalWarnings: rules.regionalWarnings,
    neverRelockWarning: NEVER_RELOCK_CUSTOM_ROM_WARNING,
    unlockButtonCombo: "Press Volume Up + Power on the phone when prompted",
    recoveryHoldOnlyButtons: "",
    recoveryButtonCombo: "Device reboots into Recovery automatically (or pick Recovery mode using Volume + Power)",
  };
}
