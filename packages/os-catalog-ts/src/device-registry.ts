import { normalizeModelCode } from "@samsung-otg-flasher/loke-protocol";

export type FlashProtocol = "SAMSUNG_ODIN" | "FASTBOOT";
export type SamsungButtonStyle = "BIXBY_VOL_DOWN" | "VOL_UP_VOL_DOWN";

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
  hardwareVerified: boolean;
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

  const isSamsung =
    mfg.toLowerCase() === "samsung" ||
    model.trim().toUpperCase().startsWith("SM-") ||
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
    const isLockedCarrier =
      (rawCode.endsWith("q") && (rawCode.startsWith("beyond") || rawCode.startsWith("d1") || rawCode.startsWith("d2"))) ||
      /^[GNS]\d{3}(U|U1|W)$/.test(normModel);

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
      hardwareVerified: HARDWARE_VERIFIED.has(canonical),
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
    hardwareVerified: HARDWARE_VERIFIED.has(rawCode),
    unlockButtonCombo: "Press Volume Up + Power on the phone when prompted",
    recoveryHoldOnlyButtons: "",
    recoveryButtonCombo: "Device reboots into Recovery automatically (or pick Recovery mode using Volume + Power)",
  };
}
