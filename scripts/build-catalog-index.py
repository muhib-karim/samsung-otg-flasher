#!/usr/bin/env python3
"""
Universal Android Flasher v2.2.2 — Ultra-Fast Sharded Edge Catalog Compiler.

Uses parallel shallow git clones (zero GitHub API rate-limit consumption!) plus
48-worker async HTTP fetching across 15 official Android OS ecosystems, LineageWiki
hardware specs, MindTheGapps (Android 11-17 arm64/arm), and Project Treble AOSP GSI:
  - <out>/index.json           Compact global device index + stats + GApps + GSI (~20 KB gzip)
  - <out>/shards/<0-9|a-z>.json Sharded per-device full OsCatalogEntry + DeviceHardwareSpec payloads

Zero external pip dependencies (Python 3.10+ stdlib + git) — runs on Google Colab and GitHub Actions.
"""
from __future__ import annotations

import concurrent.futures
import datetime as dt
import gzip
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any

UA = "universal-android-flasher-indexer/2.2.2 (+https://github.com/muhib-karim/universal-android-flasher)"
GH_TOKEN = os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN") or ""
MAX_WORKERS = int(os.environ.get("CATALOG_WORKERS", "48"))

SAMSUNG_VENDORS = {"samsung"}
GRAPHE_PIXELS = [
    "mustang", "blazer", "frankel", "tegu", "comet", "komodo", "caiman", "tokay",
    "akita", "husky", "shiba", "felix", "tangorpro", "lynx", "cheetah", "panther",
    "bluejay", "raven", "oriole",
]
EXYNOS_9820 = {"beyond0lte", "beyond1lte", "beyond2lte", "beyondx", "d1", "d2s", "d2x"}


def http_get(url: str, timeout: int = 12, accept: str = "application/json,*/*") -> str | None:
    headers = {"User-Agent": UA, "Accept": accept}
    if GH_TOKEN and "api.github.com" in url:
        headers["Authorization"] = f"Bearer {GH_TOKEN}"
    req = urllib.request.Request(url, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            if 200 <= r.status < 300:
                return r.read().decode("utf-8", "ignore")
    except Exception:
        return None
    return None


def http_json(url: str, timeout: int = 12) -> Any:
    raw = http_get(url, timeout=timeout)
    if not raw:
        return None
    try:
        return json.loads(raw)
    except Exception:
        return None


def fmt_epoch(sec: Any) -> str:
    try:
        n = int(sec)
        if n > 1_000_000_000:
            return dt.datetime.fromtimestamp(n, tz=dt.timezone.utc).strftime("%Y-%m-%d")
    except Exception:
        pass
    return ""


def date_from_name(s: str) -> str:
    m = re.search(r"(20\d{2})(\d{2})(\d{2})", s or "")
    return f"{m.group(1)}-{m.group(2)}-{m.group(3)}" if m else ""


def strip_q(s: str) -> str:
    return s.strip().strip("'\"")


def sanitize_wiki(raw: str) -> str:
    s = re.sub(r"</?kbd>", "", raw, flags=re.I).replace("*", "")
    s = re.sub(r"\bto (?:a )?PC via USB cable\b", "via USB cable", s, flags=re.I)
    s = re.sub(r"\bto (?:a )?PC\b", "via USB", s, flags=re.I)
    s = re.sub(r"\bPC\b", "USB host", s)
    return re.sub(r"\s+", " ", strip_q(s))


def lineage_android(ver: str) -> int:
    try:
        return int(ver.split(".")[0]) - 7
    except Exception:
        return 14


def word_android(raw: str) -> int:
    m = {"seventeen": 17, "sixteen": 16, "fifteen": 15, "fourteen": 14, "thirteen": 13, "twelve": 12}
    low = (raw or "").strip().lower()
    if low in m:
        return m[low]
    hit = re.match(r"(\d+)", low)
    return int(hit.group(1)) if hit else 14


def parse_wiki_yaml(codename: str, yaml_text: str) -> dict[str, Any] | None:
    if not yaml_text or not yaml_text.strip():
        return None

    def field(k: str) -> str:
        m = re.search(rf"^{k}:\s*(.+)$", yaml_text, flags=re.M)
        return strip_q(m.group(1)) if m else ""

    name, vendor = field("name"), field("vendor")
    if not name and not vendor:
        return None
    models_raw = field("models")
    models = [strip_q(x) for x in models_raw[1:-1].split(",") if strip_q(x)] if models_raw.startswith("[") and models_raw.endswith("]") else []
    bri = field("before_recovery_install")
    sm = re.search(r"partitions:\s*\[([^\]]+)\]", bri)
    stack = [strip_q(x).lower() for x in sm.group(1).split(",") if strip_q(x)] if sm else []
    bi = field("before_install")
    fw = None
    if "needs_specific_android_fw" in bi.lower():
        fm = re.search(r"version:\s*['\"]?([0-9.]+)['\"]?", bi)
        fw = fm.group(1) if fm else None
    return {
        "codename": codename.strip(), "name": name, "vendor": vendor, "models": models,
        "installMethod": field("install_method"),
        "recoveryPartitionName": (field("recovery_partition_name") or "recovery").lower(),
        "bootStackPartitions": stack,
        "isAbDevice": field("is_ab_device").lower() == "true",
        "requiredStockAndroidVersion": fw,
        "downloadBootCombo": sanitize_wiki(field("download_boot")),
        "recoveryBootCombo": sanitize_wiki(field("recovery_boot")),
    }


def parse_calyx_downloads_yml(yml: str) -> list[dict[str, Any]]:
    out: list[dict[str, Any]] = []
    in_stable = False
    cur: dict[str, str] | None = None
    for line in yml.splitlines():
        if re.match(r"^[a-zA-Z0-9_]+:\s*$", line):
            in_stable = line.strip() == "stable:"
            if not in_stable and cur:
                out.append(cur)
                cur = None
            continue
        if not in_stable:
            continue
        if line.startswith("- "):
            if cur:
                out.append(cur)
            cur = {}
            line = "  " + line[2:]
        if cur is not None and ":" in line:
            k, v = line.split(":", 1)
            cur[k.strip()] = strip_q(v)
    if cur:
        out.append(cur)
    return out


def clone_branch(repo: str, branch: str, dest: Path, sparse_paths: list[str] | None = None) -> Path | None:
    try:
        cmd = ["git", "clone", "--depth=1", "--single-branch", "--branch", branch, "--quiet"]
        if sparse_paths:
            cmd += ["--filter=blob:none", "--sparse"]
        cmd += [f"https://github.com/{repo}.git", str(dest)]
        subprocess.run(cmd, check=True, timeout=60, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        if sparse_paths:
            subprocess.run(["git", "-C", str(dest), "sparse-checkout", "set", *sparse_paths], check=True, timeout=60, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        return dest
    except Exception:
        return None


def fetch_all_eos_codenames() -> list[str]:
    out: list[str] = []
    url: str | None = "https://images.ecloud.global/api/v2/devices?limit=100"
    for _ in range(15):
        if not url:
            break
        d = http_json(url, timeout=15)
        if not isinstance(d, dict):
            break
        for row in d.get("results") or []:
            c = (row.get("device") or "").strip()
            if c:
                out.append(c)
        url = d.get("next")
    return list(dict.fromkeys(out))


def fetch_gh_release_assets(repo: str) -> tuple[str, str, list[dict[str, Any]]]:
    """Fetches latest GitHub release tag, date, and assets. Tries API first, then falls back to rate-limit-free GitHub web expanded_assets."""
    api = http_json(f"https://api.github.com/repos/{repo}/releases/latest", timeout=10)
    if isinstance(api, dict) and isinstance(api.get("assets"), list):
        tag = api.get("tag_name") or ""
        pub = (api.get("published_at") or "")[:10]
        assets = []
        for a in api["assets"]:
            nm, url = (a.get("name") or ""), (a.get("browser_download_url") or "")
            if not nm or not url:
                continue
            dig = a.get("digest") or ""
            sha = dig[7:].lower() if dig.lower().startswith("sha256:") else None
            assets.append({"name": nm, "url": url, "size": int(a.get("size") or 0), "sha256": sha})
        return tag, pub, assets
    # Rate-limit-free fallback via github.com redirect + expanded_assets HTML
    try:
        req = urllib.request.Request(f"https://github.com/{repo}/releases/latest", headers={"User-Agent": UA})
        with urllib.request.urlopen(req, timeout=12) as r:
            final_url = r.geturl()
            html_main = r.read().decode("utf-8", "ignore")
        tm = re.search(r"/releases/tag/([^/?#]+)", final_url)
        if not tm:
            return "", "", []
        tag = urllib.parse.unquote(tm.group(1))
        dm = re.search(r'datetime="(20\d{2}-\d{2}-\d{2})', html_main)
        pub = dm.group(1) if dm else ""
        exp = http_get(f"https://github.com/{repo}/releases/expanded_assets/{urllib.parse.quote(tag)}", timeout=12, accept="text/html") or ""
        assets = []
        seen = set()
        for m in re.finditer(rf'href="(/{re.escape(repo)}/releases/download/[^"]+)"', exp):
            rel_path = m.group(1)
            if rel_path in seen:
                continue
            seen.add(rel_path)
            nm = os.path.basename(urllib.parse.unquote(rel_path))
            # Check nearby snippet for sha256 digest shown by GitHub UI
            snip = exp[m.end():m.end() + 1200]
            sm = re.search(r"sha256:([0-9a-fA-F]{64})", snip)
            assets.append({"name": nm, "url": "https://github.com" + rel_path, "size": 0, "sha256": sm.group(1).lower() if sm else None})
        return tag, pub, assets
    except Exception:
        return "", "", []


def build_index(out_dir: Path) -> dict[str, Any]:
    t_start = time.time()
    tmp_root = Path(tempfile.mkdtemp(prefix="uaf-catalog-"))
    print(f"[indexer] Starting turbo crawl across 15 OS ecosystems (workers={MAX_WORKERS}, shallow git clones)...")

    devices: dict[str, dict[str, Any]] = {}
    builds_by_code: dict[str, list[dict[str, Any]]] = {}
    specs_by_code: dict[str, dict[str, Any]] = {}
    provider_counts: dict[str, int] = {}

    def ensure_dev(codename: str, vendor: str = "", name: str = "", models: list[str] | None = None) -> str:
        low = codename.strip().lower()
        if not low or low in ("placeholder", "sample", "template", "example"):
            return ""
        d = devices.get(low)
        if d is None:
            d = {"c": low, "r": codename.strip(), "v": vendor.strip(), "n": name.strip(), "m": []}
            devices[low] = d
        else:
            if not d["v"] and vendor.strip():
                d["v"] = vendor.strip()
            if not d["n"] and name.strip():
                d["n"] = name.strip()
            if codename.strip() != low and d["r"] == low:
                d["r"] = codename.strip()
        if models:
            for m in models:
                if m and m not in d["m"]:
                    d["m"].append(m)
        return low

    def add_build(low: str, entry: dict[str, Any]) -> None:
        if not low:
            return
        lst = builds_by_code.setdefault(low, [])
        key = (entry["provider"], entry["androidVersion"])
        for existing in lst:
            if (existing["provider"], existing["androidVersion"]) == key:
                return
        lst.append(entry)
        provider_counts[entry["provider"]] = provider_counts.get(entry["provider"], 0) + 1

    try:
        # Stage 1: Clone ALL GitHub ROM repos + LineageWiki in parallel (ZERO GitHub API rate limit!)
        # while simultaneously fetching non-GitHub directories + MindTheGapps/Treble GSI releases!
        clone_specs = [
            ("wiki", "LineageOS/lineage_wiki", "main", ["_data/devices"]),
            ("evox_cnb", "Evolution-X/OTA", "cnb", None),
            ("evox_bka", "Evolution-X/OTA", "bka", None),
            ("evox_vic", "Evolution-X/OTA", "vic", None),
            ("derp", "DerpFest-AOSP/Updater-Stuff", "master", None),
            ("inf17", "ProjectInfinity-X/official_devices", "17", None),
            ("inf16", "ProjectInfinity-X/official_devices", "16", None),
            ("axion", "AxionAOSP/official_devices", "main", None),
            ("cr16", "crdroidandroid/android_vendor_crDroidOTA", "16.0", None),
            ("cr15", "crdroidandroid/android_vendor_crDroidOTA", "15.0", None),
            ("pix16", "PixelOS-AOSP/official_devices", "sixteen", None),
            ("pix15", "PixelOS-AOSP/official_devices", "fifteen", None),
            ("rising15", "RisingOS-Revived/official_devices", "fifteen", None),
            ("yaap", "yaap/ota-info", "full-signed", None),
        ]

        with concurrent.futures.ThreadPoolExecutor(max_workers=24) as ex:
            f_clones = {k: ex.submit(clone_branch, repo, br, tmp_root / k, sp) for k, repo, br, sp in clone_specs}
            f_calyx_yml = ex.submit(http_get, "https://raw.githubusercontent.com/CalyxOS/calyxos.org/main/pages/_data/downloads.yml", 15)
            f_los_oems = ex.submit(http_json, "https://download.lineageos.org/api/v2/oems", 15)
            f_eos_devs = ex.submit(fetch_all_eos_codenames)
            f_microg = ex.submit(http_json, "https://download.lineage.microg.org/", 15)
            f_aospa_devs = ex.submit(http_json, "https://api.paranoidandroid.co/devices", 15)
            f_gsi = ex.submit(fetch_gh_release_assets, "ponces/treble_aosp")
            f_mtgs = {
                f"{av}-{arch}": ex.submit(
                    fetch_gh_release_assets,
                    f"MindTheGapps/{'12.1.0' if av == 12 else f'{av}.0.0'}-{arch}",
                )
                for av in (17, 16, 15, 14, 13, 12, 11)
                for arch in ("arm64", "arm")
            }

            cloned = {k: fut.result() for k, fut in f_clones.items()}

        print(f"[indexer] Cloned {sum(1 for v in cloned.values() if v)}/{len(clone_specs)} GitHub metadata repos in {time.time()-t_start:.1f}s!")

        # Parse ALL LineageWiki YAML hardware specs from local clone (~0.3s!)
        if cloned.get("wiki"):
            wiki_dir = cloned["wiki"] / "_data" / "devices"
            if wiki_dir.is_dir():
                for yfile in wiki_dir.glob("*.yml"):
                    spec = parse_wiki_yaml(yfile.stem, yfile.read_text(encoding="utf-8", errors="ignore"))
                    if spec:
                        specs_by_code[yfile.stem.lower()] = spec
        print(f"[indexer] Parsed {len(specs_by_code)} LineageWiki YAML hardware specs locally")

        # Parse CalyxOS (direct raw downloads.yml — zero sparse checkout needed)
        calyx_yml_txt = f_calyx_yml.result() or ""
        if calyx_yml_txt:
            for item in parse_calyx_downloads_yml(calyx_yml_txt):
                c = item.get("codename", "").strip()
                ota_url, fac_url = item.get("ota_link", "").strip(), item.get("factory_link", "").strip()
                if not c or not (ota_url or fac_url):
                    continue
                brand = (item.get("brand") or "").strip()
                vendor = "Google" if brand.lower() == "pixel" else brand.title()
                low = ensure_dev(c, vendor, item.get("name") or "")
                av = word_android(item.get("android") or "16")
                ver = item.get("version") or str(av)
                add_build(low, {
                    "id": f"calyxos-{low}-{ver}-a{av}", "provider": "CalyxOS",
                    "title": f"CalyxOS {ver} (Android {av} · Official)", "version": ver, "androidVersion": av,
                    "releaseDate": "", "codename": low, "tier": "TIER_1_VERIFIED",
                    "summary": f"Security & privacy-focused Android {av} with MicroG support and Verified Boot bootloader re-locking.",
                    "recoveryArtifact": None,
                    "otaZipArtifact": {
                        "role": "OTA_ZIP", "filename": os.path.basename(urllib.parse.urlparse(ota_url or fac_url).path),
                        "url": ota_url or fac_url, "sizeBytes": 0,
                        "sha256Hex": (item.get("ota_sha256") or item.get("factory_sha256") or "").lower() or None,
                    },
                    "warnings": [
                        "CalyxOS ships with optional MicroG built-in — do NOT flash MindTheGapps.",
                        "Supports safe bootloader re-locking after Verified Boot setup via CalyxOS official flasher.",
                    ],
                    "requiresBootloaderUnlock": True, "requiresAndroid12Baseline": False, "requiredHostStorageGb": 6,
                    "gappsPolicy": "BUILT_IN_MICROG", "officialGuideUrl": f"https://calyxos.org/install/devices/{c}/",
                })

        # Parse all local cloned JSON ROM manifests in <0.2s!
        def iter_json(repo_key: str, subdir: str = "", skip: set[str] = set()):
            root = cloned.get(repo_key)
            if not root:
                return
            base = root / subdir if subdir else root
            if not base.is_dir():
                return
            for jf in sorted(base.glob("*.json")):
                c = jf.stem
                if c.lower() in skip:
                    continue
                try:
                    yield c, json.loads(jf.read_text(encoding="utf-8", errors="ignore"))
                except Exception:
                    continue

        # Evolution X (Android 17 cnb -> 16 bka -> 15 vic)
        for key, av_hint in (("evox_cnb", 17), ("evox_bka", 16), ("evox_vic", 15)):
            for c, data in iter_json(key, "builds"):
                resp = data.get("response") if isinstance(data, dict) else None
                item = resp[0] if isinstance(resp, list) and resp else None
                if not isinstance(item, dict):
                    continue
                fn, dl = (item.get("filename") or "").strip(), (item.get("download") or "").strip()
                if not fn or not dl:
                    continue
                low = ensure_dev(c, item.get("oem") or "", item.get("device") or "")
                ver = str(item.get("version") or "")
                maint = item.get("currently_maintained", True)
                imgs = [str(x).strip().lower() for x in (item.get("initial_installation_images") or []) if str(x).strip()]
                chosen = next((p for p in ("recovery", "vendor_boot", "boot") if p in imgs), None)
                mk_img = lambda p: {"role": "RECOVERY_IMAGE", "filename": f"evox-{low}-a{av_hint}-{p}.img", "url": f"https://cdn.evolution-x.org/{c}/{av_hint}/{p}.img", "sizeBytes": 67108864, "sha256Hex": None, "targetPartition": p}
                extras = [mk_img(p) for p in imgs if p != chosen]
                add_build(low, {
                    "id": f"evox-{low}-{ver}-a{av_hint}", "provider": "Evolution X",
                    "title": f"Evolution X {ver} (Android {av_hint}{' · Official' if maint else ' · Archived'})",
                    "version": ver, "androidVersion": av_hint,
                    "releaseDate": fmt_epoch(item.get("timestamp")) or date_from_name(fn),
                    "codename": low, "tier": "TIER_2_ADVANCED",
                    "summary": f"Pixel-like Android {av_hint} with Google Play Store & customization built-in.",
                    "recoveryArtifact": mk_img(chosen) if chosen else None, "additionalFlashArtifacts": extras,
                    "otaZipArtifact": {"role": "OTA_ZIP", "filename": fn, "url": dl, "sizeBytes": int(item.get("size") or 0), "sha256Hex": item.get("sha256") or None},
                    "warnings": ["Google Play Store & Pixel features are BUILT-IN — do NOT flash MindTheGapps."] + ([f"Multi-partition Fastboot device: flashes {' + '.join(x['targetPartition']+'.img' for x in extras)} before {chosen}.img."] if extras else []),
                    "requiresBootloaderUnlock": True, "requiresAndroid12Baseline": low in EXYNOS_9820, "requiredHostStorageGb": 6,
                    "gappsPolicy": "INCLUDED_GAPPS", "archived": not maint,
                    "officialGuideUrl": item.get("forum") if str(item.get("forum") or "").startswith("http") else f"https://evolution-x.org/devices/{c}",
                })

        # DerpFest
        for c, data in iter_json("derp", "", {"changelog", "devices", "readme"}):
            resp = data.get("response") if isinstance(data, dict) else None
            item = resp[0] if isinstance(resp, list) and resp else None
            if not isinstance(item, dict):
                continue
            fn, dl = (item.get("filename") or "").strip(), (item.get("url") or "").strip()
            if not fn or not dl:
                continue
            low = ensure_dev(c)
            ver = str(item.get("version") or "").lstrip("vV")
            av = word_android(ver.split(".")[0]) if ver and ver[0].isdigit() else 16
            sha = item.get("id") if isinstance(item.get("id"), str) and re.fullmatch(r"[0-9a-fA-F]{64}", item["id"]) else None
            add_build(low, {
                "id": f"derpfest-{low}-{ver}-{fmt_epoch(item.get('datetime'))}", "provider": "DerpFest",
                "title": f"DerpFest {ver or av} (Android {av} · Official)", "version": ver or str(av), "androidVersion": av,
                "releaseDate": fmt_epoch(item.get("datetime")) or date_from_name(fn),
                "codename": low, "tier": "TIER_2_ADVANCED",
                "summary": f"Feature-rich Pixel-tuned Android {av} with Google Play Store built-in.",
                "recoveryArtifact": None,
                "otaZipArtifact": {"role": "OTA_ZIP", "filename": fn, "url": dl, "sizeBytes": int(item.get("size") or 0), "sha256Hex": sha.lower() if sha else None},
                "warnings": ["Google Play Store is BUILT-IN — do NOT flash MindTheGapps.", "Requires Custom Recovery already installed before sideloading."],
                "requiresBootloaderUnlock": True, "requiresAndroid12Baseline": low in EXYNOS_9820, "requiredHostStorageGb": 6,
                "gappsPolicy": "INCLUDED_GAPPS", "officialGuideUrl": "https://derpfest.org/",
            })

        # Project Infinity X (A17 & A16)
        for key, av_hint in (("inf17", 17), ("inf16", 16)):
            for c, data in iter_json(key, "gapps"):
                resp = data.get("response") if isinstance(data, dict) else None
                item = resp[0] if isinstance(resp, list) and resp else None
                if not isinstance(item, dict):
                    continue
                fn, dl = (item.get("filename") or "").strip(), (item.get("download") or "").strip()
                if not fn or not dl:
                    continue
                low = ensure_dev(c)
                ver = str(item.get("version") or "")
                add_build(low, {
                    "id": f"infinityx-{low}-{ver}-a{av_hint}-gapps", "provider": "Project Infinity X",
                    "title": f"Project Infinity X {ver} (Android {av_hint} · Official)", "version": ver, "androidVersion": av_hint,
                    "releaseDate": fmt_epoch(item.get("timestamp")) or date_from_name(fn),
                    "codename": low, "tier": "TIER_2_ADVANCED",
                    "summary": f"Smooth, modern Android {av_hint} with Google Play Store built-in.",
                    "recoveryArtifact": None,
                    "otaZipArtifact": {"role": "OTA_ZIP", "filename": fn, "url": dl, "sizeBytes": int(item.get("size") or 0), "sha256Hex": None},
                    "warnings": ["Google Play Store is BUILT-IN — do NOT flash MindTheGapps.", "Requires Custom Recovery already installed before sideloading."],
                    "requiresBootloaderUnlock": True, "requiresAndroid12Baseline": low in EXYNOS_9820, "requiredHostStorageGb": 6,
                    "gappsPolicy": "INCLUDED_GAPPS", "officialGuideUrl": "https://projectinfinity-x.com/",
                })

        # AxionAOSP
        for c, data in iter_json("axion", "OTA/GMS"):
            resp = data.get("response") if isinstance(data, dict) else None
            item = resp[0] if isinstance(resp, list) and resp else None
            if not isinstance(item, dict):
                continue
            fn, dl = (item.get("filename") or "").strip(), (item.get("url") or "").strip()
            if not fn or not dl:
                continue
            low = ensure_dev(c)
            ver = str(item.get("version") or "")
            m_av = re.search(r"axion-.*?(\d{2})", fn, re.I)
            av = int(m_av.group(1)) if m_av and 13 <= int(m_av.group(1)) <= 18 else 16
            add_build(low, {
                "id": f"axion-{low}-{ver}-{fmt_epoch(item.get('datetime'))}", "provider": "AxionAOSP",
                "title": f"AxionAOSP {ver or av} (Android {av} · Official)", "version": ver or str(av), "androidVersion": av,
                "releaseDate": fmt_epoch(item.get("datetime")) or date_from_name(fn),
                "codename": low, "tier": "TIER_2_ADVANCED",
                "summary": f"Performance-focused Android {av} with Google Play Store (GMS) built-in.",
                "recoveryArtifact": None,
                "otaZipArtifact": {"role": "OTA_ZIP", "filename": fn, "url": dl, "sizeBytes": int(item.get("size") or 0), "sha256Hex": None},
                "warnings": ["Google Play Store (GMS) is BUILT-IN — do NOT flash MindTheGapps.", "Requires Custom Recovery already installed before sideloading."],
                "requiresBootloaderUnlock": True, "requiresAndroid12Baseline": low in EXYNOS_9820, "requiredHostStorageGb": 6,
                "gappsPolicy": "INCLUDED_GAPPS", "officialGuideUrl": "https://axionos.org/",
            })

        # crDroid (16 & 15)
        for key, av_hint in (("cr16", 16), ("cr15", 15)):
            for c, data in iter_json(key, "", {"changelog", "devices"}):
                resp = data.get("response") if isinstance(data, dict) else None
                item = resp[0] if isinstance(resp, list) and resp else None
                if not isinstance(item, dict):
                    continue
                fn, dl = (item.get("filename") or "").strip(), (item.get("download") or "").strip()
                if not fn or not dl:
                    continue
                low = ensure_dev(c, item.get("oem") or "", item.get("device") or "")
                ver = str(item.get("version") or "")
                add_build(low, {
                    "id": f"crdroid-{low}-{ver}-a{av_hint}", "provider": "crDroid",
                    "title": f"crDroid {ver} (Android {av_hint} · Official)", "version": ver, "androidVersion": av_hint,
                    "releaseDate": fmt_epoch(item.get("timestamp")) or date_from_name(fn),
                    "codename": low, "tier": "TIER_2_ADVANCED",
                    "summary": f"Fast, customizable Android {av_hint} based on LineageOS (de-Googled by default; optional MindTheGapps).",
                    "recoveryArtifact": None,
                    "otaZipArtifact": {"role": "OTA_ZIP", "filename": fn, "url": dl, "sizeBytes": int(item.get("size") or 0), "sha256Hex": item.get("sha256") or None},
                    "warnings": ["crDroid ships without an inline recovery.img — install Custom Recovery first or reboot directly into your existing Custom Recovery."],
                    "requiresBootloaderUnlock": True, "requiresAndroid12Baseline": low in EXYNOS_9820, "requiredHostStorageGb": 4,
                    "gappsPolicy": "OPTIONAL_MINDTHEGAPPS", "officialGuideUrl": item.get("forum") or f"https://crdroid.net/{c}/{av_hint - 4}",
                })

        # PixelOS (sixteen -> fifteen, handles active + archived)
        for key, av_hint in (("pix16", 16), ("pix15", 15)):
            for c, data in iter_json(key, "API/devices"):
                if not isinstance(data, dict):
                    continue
                dl = (data.get("download_link") or data.get("download_url") or data.get("archive") or "").strip()
                if not dl:
                    continue
                av = word_android(str(data.get("version") or data.get("android_version") or av_hint))
                active = bool(data.get("active", True))
                low = ensure_dev(c, data.get("vendor") or "", data.get("model") or "")
                fn = os.path.basename(urllib.parse.urlparse(dl).path)
                is_zip = fn.lower().endswith(".zip")
                add_build(low, {
                    "id": f"pixelos-{low}-a{av}", "provider": "PixelOS",
                    "title": f"PixelOS (Android {av}{' · Official' if active else ' · Archived'})",
                    "version": str(av), "androidVersion": av,
                    "releaseDate": date_from_name(fn) or str(data.get("last_updated") or ""),
                    "codename": low, "tier": "TIER_2_ADVANCED",
                    "summary": f"Clean Google Pixel-like Android {av} with Google Play Store built-in.",
                    "recoveryArtifact": None,
                    "otaZipArtifact": {"role": "OTA_ZIP", "filename": fn, "url": dl, "sizeBytes": 0, "sha256Hex": None} if is_zip else None,
                    "warnings": ["Google Play Store is BUILT-IN — do NOT flash MindTheGapps."] + (["Archived build (device maintainer stopped updates)."] if not active else []),
                    "requiresBootloaderUnlock": True, "requiresAndroid12Baseline": low in EXYNOS_9820, "requiredHostStorageGb": 6,
                    "gappsPolicy": "INCLUDED_GAPPS", "archived": not active,
                    "officialGuideUrl": f"https://pixelos.net/download/{c}",
                })

        # RisingOS Revived
        for c, data in iter_json("rising15", "OTA/device/GAPPS", {"placeholder"}):
            resp = data.get("response") if isinstance(data, dict) else None
            item = resp[0] if isinstance(resp, list) and resp else None
            if not isinstance(item, dict):
                continue
            fn, dl = (item.get("filename") or "").strip(), (item.get("download") or "").strip()
            if not fn or not dl:
                continue
            low = ensure_dev(c, item.get("oem") or "", item.get("device") or "")
            ver = str(item.get("version") or "")
            add_build(low, {
                "id": f"rising-{low}-{ver}-a15", "provider": "RisingOS Revived",
                "title": f"RisingOS Revived {ver} (Android 15 · Official)", "version": ver, "androidVersion": 15,
                "releaseDate": fmt_epoch(item.get("timestamp")) or date_from_name(fn),
                "codename": low, "tier": "TIER_2_ADVANCED",
                "summary": "Feature-packed Android 15 with Google Play Store built-in & SHA-256 verified OTA.",
                "recoveryArtifact": None,
                "otaZipArtifact": {"role": "OTA_ZIP", "filename": fn, "url": dl, "sizeBytes": int(item.get("size") or 0), "sha256Hex": item.get("sha256") or None},
                "warnings": ["Google Play Store is BUILT-IN — do NOT flash MindTheGapps.", "Requires Custom Recovery already installed before sideloading."],
                "requiresBootloaderUnlock": True, "requiresAndroid12Baseline": low in EXYNOS_9820, "requiredHostStorageGb": 6,
                "gappsPolicy": "INCLUDED_GAPPS", "officialGuideUrl": item.get("forum") or "https://github.com/RisingOS-Revived/official_devices",
            })

        # YAAP
        if cloned.get("yaap"):
            for sub in sorted(cloned["yaap"].iterdir()):
                jf = sub / f"{sub.name}.json"
                if not (sub.is_dir() and jf.is_file()):
                    continue
                try:
                    data = json.loads(jf.read_text(encoding="utf-8", errors="ignore"))
                except Exception:
                    continue
                resp = data.get("response") if isinstance(data, dict) else None
                item = resp[0] if isinstance(resp, list) and resp else None
                if not isinstance(item, dict) or not item.get("filename"):
                    continue
                fn = item["filename"].strip()
                c = sub.name
                low = ensure_dev(c)
                m_av = re.search(r"YAAP-(\d+)", fn, re.I)
                av = int(m_av.group(1)) if m_av else 15
                add_build(low, {
                    "id": f"yaap-{low}-a{av}-{date_from_name(fn)}", "provider": "YAAP",
                    "title": f"YAAP {av} (Android {av} · Official)", "version": str(av), "androidVersion": av,
                    "releaseDate": fmt_epoch(item.get("datetime")) or date_from_name(fn),
                    "codename": low, "tier": "TIER_2_ADVANCED",
                    "summary": f"Minimal, rock-solid AOSP Android {av} with Google Play Store built-in.",
                    "recoveryArtifact": None,
                    "otaZipArtifact": {"role": "OTA_ZIP", "filename": fn, "url": f"https://mirror.codebucket.de/yaap/{c}/{fn}", "sizeBytes": 0, "sha256Hex": None},
                    "warnings": ["Google Play Store is BUILT-IN — do NOT flash MindTheGapps.", "Requires Custom Recovery already installed before sideloading."],
                    "requiresBootloaderUnlock": True, "requiresAndroid12Baseline": low in EXYNOS_9820, "requiredHostStorageGb": 6,
                    "gappsPolicy": "INCLUDED_GAPPS", "officialGuideUrl": "https://github.com/yaap",
                })

        # Process API directories
        los_codenames: list[str] = []
        for oem in f_los_oems.result() or []:
            v = (oem.get("name") or "").strip()
            for dev in oem.get("devices") or []:
                c, n = (dev.get("model") or "").strip(), (dev.get("name") or "").strip()
                if c:
                    ensure_dev(c, v, n)
                    los_codenames.append(c)

        eos_codenames = f_eos_devs.result() or []
        for c in eos_codenames:
            ensure_dev(c)

        microg_codenames: list[str] = []
        for item in f_microg.result() or []:
            nm = (item.get("name") or "").strip()
            if nm.endswith("/") and len(nm) > 1:
                c = nm[:-1]
                ensure_dev(c)
                microg_codenames.append(c)

        aospa_codenames: list[str] = []
        for row in (f_aospa_devs.result() or {}).get("devices") or []:
            c = (row.get("codename") or "").strip()
            if c:
                ensure_dev(c, row.get("manufacturer") or "", row.get("name") or "")
                aospa_codenames.append(c)

        print(f"[indexer] Directories: LineageOS={len(los_codenames)}, /e/OS={len(eos_codenames)}, microG={len(microg_codenames)}, AOSPA={len(aospa_codenames)}")

        # Stage 2: Fetch non-GitHub per-device builds in parallel (48 workers)
        with concurrent.futures.ThreadPoolExecutor(max_workers=MAX_WORKERS) as ex:
            los_res = list(ex.map(lambda c: (c, http_json(f"https://download.lineageos.org/api/v2/devices/{urllib.parse.quote(c)}/builds", 10)), los_codenames))
            eos_res = list(ex.map(lambda c: (c, http_json(f"https://images.ecloud.global/api/v2/devices/{urllib.parse.quote(c)}/downloads", 10)), eos_codenames))
            aospa_res = list(ex.map(lambda c: (c, http_json(f"https://api.paranoidandroid.co/updates/{urllib.parse.quote(c)}", 10)), aospa_codenames))
            graph_res = list(ex.map(lambda c: (c, http_get(f"https://releases.grapheneos.org/{urllib.parse.quote(c)}-stable", 10)), GRAPHE_PIXELS))
            microg_res = list(ex.map(lambda c: (c, http_json(f"https://download.lineage.microg.org/{urllib.parse.quote(c)}/", 10)), microg_codenames))

        # Parse LineageOS v2
        for c, arr in los_res:
            if not isinstance(arr, list) or not arr:
                continue
            latest = arr[0]
            ver, files = (latest.get("version") or "").strip(), latest.get("files") or []
            if not ver or not files:
                continue
            low = c.lower()
            spec = specs_by_code.get(low)
            imgs: dict[str, dict[str, Any]] = {}
            ota = None
            for f in files:
                fn, url = (f.get("filename") or "").strip(), (f.get("url") or "").strip()
                if not fn or not url:
                    continue
                fl = fn.lower()
                if fl.endswith(".img"):
                    imgs[fl[:-4]] = {"role": "RECOVERY_IMAGE", "filename": fn, "url": url, "sizeBytes": int(f.get("size") or 0), "sha256Hex": f.get("sha256") or None, "targetPartition": fl[:-4]}
                elif fl.endswith(".zip") and low in fl:
                    ota = {"role": "OTA_ZIP", "filename": fn, "url": url, "sizeBytes": int(f.get("size") or 0), "sha256Hex": f.get("sha256") or None}
            rec = (imgs.get(spec["recoveryPartitionName"].lower()) if spec else None) or imgs.get("recovery") or imgs.get("vendor_boot") or imgs.get("boot") or imgs.get("init_boot")
            if not rec or not ota:
                continue
            extras = [imgs[p] for p in (spec.get("bootStackPartitions") if spec else []) if p != rec["targetPartition"] and p in imgs]
            av = lineage_android(ver)
            warnings = []
            if spec and spec.get("requiredStockAndroidVersion"):
                warnings.append(f"Requires Stock Android {spec['requiredStockAndroidVersion']} firmware baseline before installing LineageOS {ver}.")
            if extras:
                warnings.append(f"Multi-partition Fastboot device: flashes {' + '.join(x['filename'] for x in extras)} before {rec['filename']}.")
            add_build(low, {
                "id": f"lineage-{low}-{ver}-{latest.get('date') or ''}", "provider": "LineageOS",
                "title": f"LineageOS {ver} (Official)", "version": ver, "androidVersion": av,
                "releaseDate": latest.get("date") or "", "codename": low, "tier": "TIER_1_VERIFIED",
                "summary": f"Clean, fast AOSP Android {av} (de-Googled by default; optional MindTheGapps). SHA-256 verified.",
                "recoveryArtifact": rec, "additionalFlashArtifacts": extras, "otaZipArtifact": ota,
                "warnings": warnings, "requiresBootloaderUnlock": True, "requiresAndroid12Baseline": low in EXYNOS_9820,
                "requiredHostStorageGb": 4, "gappsPolicy": "OPTIONAL_MINDTHEGAPPS",
            })

        # Parse /e/OS v2
        for c, d in eos_res:
            if not isinstance(d, dict):
                continue
            low = c.lower()
            cands = []
            for b in d.get("builds") or []:
                av, files = b.get("android_version"), b.get("files") or []
                if not isinstance(av, int) or not files:
                    continue
                rec = boot = ota = None
                for f in files:
                    fn, url = (f.get("filename") or "").strip(), (f.get("url") or "").strip()
                    if not fn or not url:
                        continue
                    fl, ft = fn.lower(), (f.get("ftype") or "").lower()
                    if ft == "recovery" or fl.startswith("recovery-") or fl == "recovery.img":
                        rec = {"role": "RECOVERY_IMAGE", "filename": fn, "url": url, "sizeBytes": int(f.get("size") or 0), "sha256Hex": f.get("sha256") or None, "targetPartition": "recovery"}
                    elif "vendor_boot" in fl and fl.endswith(".img"):
                        boot = {"role": "RECOVERY_IMAGE", "filename": fn, "url": url, "sizeBytes": int(f.get("size") or 0), "sha256Hex": f.get("sha256") or None, "targetPartition": "vendor_boot"}
                    elif (fl.startswith("boot-") or fl == "boot.img") and not boot:
                        boot = {"role": "RECOVERY_IMAGE", "filename": fn, "url": url, "sizeBytes": int(f.get("size") or 0), "sha256Hex": f.get("sha256") or None, "targetPartition": "boot"}
                    elif ft == "ota" or fl.endswith(".zip"):
                        ota = {"role": "OTA_ZIP", "filename": fn, "url": url, "sizeBytes": int(f.get("size") or 0), "sha256Hex": f.get("sha256") or None}
                chosen = rec or boot
                if chosen and ota:
                    ver = b.get("version") or ""
                    cands.append((av, int(b.get("datetime") or 0), {
                        "id": f"eos-{low}-{ver}-a{av}-{b.get('date') or ''}", "provider": "/e/OS",
                        "title": f"/e/OS {ver} (Android {av} · {b.get('type') or 'community'})", "version": f"{ver}-a{av}",
                        "androidVersion": av, "releaseDate": b.get("date") or "", "codename": low, "tier": "TIER_1_VERIFIED",
                        "summary": f"Privacy-first de-Googled Android {av} with MicroG + App Lounge built-in. SHA-256 verified.",
                        "recoveryArtifact": chosen, "otaZipArtifact": ota, "warnings": [],
                        "requiresBootloaderUnlock": True, "requiresAndroid12Baseline": low in EXYNOS_9820,
                        "requiredHostStorageGb": 4, "gappsPolicy": "BUILT_IN_MICROG",
                    }))
            cands.sort(key=lambda x: (-x[0], -x[1]))
            seen_av = set()
            for av, _, entry in cands:
                if av not in seen_av:
                    seen_av.add(av)
                    add_build(low, entry)

        # Parse AOSPA
        for c, d in aospa_res:
            updates = d.get("updates") if isinstance(d, dict) else None
            if not updates:
                continue
            item = updates[0]
            url = (item.get("url") or "").strip()
            if not url:
                continue
            low = c.lower()
            ver = str(item.get("version") or "")
            av = word_android(str(item.get("android_version") or "15"))
            rec_url = (item.get("recovery_url") or "").strip()
            add_build(low, {
                "id": f"aospa-{low}-{ver}-{fmt_epoch(item.get('datetime'))}", "provider": "Paranoid Android",
                "title": f"Paranoid Android {ver} (Android {av} · Official)", "version": ver, "androidVersion": av,
                "releaseDate": fmt_epoch(item.get("datetime")), "codename": low, "tier": "TIER_2_ADVANCED",
                "summary": f"Polished AOSP Android {av} by AOSPA with Google Play Store built-in.",
                "recoveryArtifact": {"role": "RECOVERY_IMAGE", "filename": f"aospa-{low}-recovery.img", "url": rec_url, "sizeBytes": int(item.get("recovery_size") or 0), "sha256Hex": item.get("recovery_sha256") or None, "targetPartition": "recovery"} if rec_url else None,
                "otaZipArtifact": {"role": "OTA_ZIP", "filename": (item.get("filename") or f"aospa-{low}.zip"), "url": url, "sizeBytes": int(item.get("size") or 0), "sha256Hex": item.get("sha256") or None},
                "warnings": ["Google Play Store is BUILT-IN — do NOT flash MindTheGapps."],
                "requiresBootloaderUnlock": True, "requiresAndroid12Baseline": False, "requiredHostStorageGb": 6,
                "gappsPolicy": "INCLUDED_GAPPS", "officialGuideUrl": "https://paranoidandroid.co/",
            })

        # Parse GrapheneOS
        for c, txt in graph_res:
            if not txt or not txt.strip():
                continue
            bid = txt.strip().split()[0]
            low = ensure_dev(c, "Google", f"Pixel ({c})")
            add_build(low, {
                "id": f"grapheneos-{low}-{bid}", "provider": "GrapheneOS",
                "title": f"GrapheneOS {bid} (Official Stable)", "version": bid, "androidVersion": 16,
                "releaseDate": f"{bid[:4]}-{bid[4:6]}-{bid[6:8]}" if len(bid) >= 8 and bid[:8].isdigit() else "",
                "codename": low, "tier": "TIER_2_ADVANCED",
                "summary": "Hardened security & privacy Android exclusively for Google Pixels with Sandboxed Google Play & verified bootloader re-locking.",
                "recoveryArtifact": None,
                "otaZipArtifact": {"role": "OTA_ZIP", "filename": f"{low}-ota_update-{bid}.zip", "url": f"https://releases.grapheneos.org/{low}-ota_update-{bid}.zip", "sizeBytes": 0, "sha256Hex": None},
                "warnings": ["NEVER flash MindTheGapps on GrapheneOS — install Sandboxed Google Play inside GrapheneOS Apps after booting."],
                "requiresBootloaderUnlock": True, "requiresAndroid12Baseline": False, "requiredHostStorageGb": 6,
                "gappsPolicy": "SANDBOXED_GPLAY", "officialGuideUrl": "https://grapheneos.org/install/web",
            })

        # Parse LineageOS for microG
        for c, files in microg_res:
            if not isinstance(files, list):
                continue
            low = c.lower()
            pat = re.compile(rf"^lineage-([0-9.]+)-(\d{{8}})-microG-{re.escape(c)}\.zip$", re.I)
            best = None
            for f in files:
                nm = f.get("name") or ""
                m = pat.match(nm)
                if m and (best is None or m.group(2) > best[2]):
                    best = (nm, int(f.get("size") or 0), m.group(2), m.group(1))
            if not best:
                continue
            zname, zsize, ymd, ver = best
            pfx = f"lineage-{ver}-{ymd}-microG-{c}-".lower()
            rec = next((f for suf in ("recovery.img", "vendor_boot.img", "boot.img") for f in files if (f.get("name") or "").lower() == pfx + suf), None)
            if not rec:
                continue
            rname = rec["name"]
            part = "recovery" if rname.lower().endswith("-recovery.img") else "vendor_boot" if rname.lower().endswith("-vendor_boot.img") else "boot"
            av = lineage_android(ver)
            base = f"https://download.lineage.microg.org/{c}/"
            add_build(low, {
                "id": f"lineage-microg-{low}-{ver}-{ymd}", "provider": "LineageOS for microG",
                "title": f"LineageOS for microG {ver} (Official)", "version": ver, "androidVersion": av,
                "releaseDate": f"{ymd[:4]}-{ymd[4:6]}-{ymd[6:8]}", "codename": low, "tier": "TIER_1_VERIFIED",
                "summary": f"Official LineageOS Android {av} with open-source microG + F-Droid pre-installed.",
                "recoveryArtifact": {"role": "RECOVERY_IMAGE", "filename": rname, "url": base + rname, "sizeBytes": int(rec.get("size") or 0), "sha256Hex": None, "targetPartition": part},
                "otaZipArtifact": {"role": "OTA_ZIP", "filename": zname, "url": base + zname, "sizeBytes": zsize, "sha256Hex": None},
                "warnings": [], "requiresBootloaderUnlock": True, "requiresAndroid12Baseline": low in EXYNOS_9820,
                "requiredHostStorageGb": 4, "gappsPolicy": "BUILT_IN_MICROG", "officialGuideUrl": "https://lineage.microg.org/",
            })

        # Enrich metadata from LineageWiki specs for every device that has builds
        for low in list(devices.keys()):
            spec = specs_by_code.get(low)
            if spec:
                ensure_dev(spec["codename"], spec["vendor"], spec["name"], spec["models"])

        # Pre-index MindTheGapps & Project Treble GSI (rate-limit-free!)
        gapps_index: dict[str, dict[str, Any]] = {}
        for k, fut in f_mtgs.items():
            _, _, assets = fut.result()
            if not assets:
                continue
            z_art, sha_url = None, None
            for a in assets:
                nm, url = a["name"], a["url"]
                if nm.lower().endswith(".zip") and url:
                    z_art = {"role": "GAPPS_ZIP", "filename": nm, "url": url, "sizeBytes": int(a.get("size") or 0), "sha256Hex": a.get("sha256"), "targetPartition": "gapps"}
                elif nm.lower().endswith((".sha256sum", ".sha256")) and url:
                    sha_url = url
            if z_art:
                if not z_art["sha256Hex"] and sha_url:
                    stxt = http_get(sha_url, timeout=8)
                    m = re.search(r"\b([0-9a-fA-F]{64})\b", stxt or "")
                    if m:
                        z_art["sha256Hex"] = m.group(1).lower()
                gapps_index[k] = z_art

        treble_gsis: list[dict[str, Any]] = []
        gsi_tag, gsi_pub, gsi_assets = f_gsi.result()
        if gsi_assets:
            tag = gsi_tag or "v2026"
            pub = gsi_pub or ""
            for arch, is_gapps, pats in (
                ("arm64", True, ("arm64-ab-gapps", "arm64_bgN")),
                ("arm64", False, ("arm64-ab-vanilla", "arm64_bvN")),
                ("arm", True, ("arm-ab-gapps", "a64_bgN")),
                ("arm", False, ("arm-ab-vanilla", "a64_bvN")),
            ):
                for a in gsi_assets:
                    nm, url = a["name"], a["url"]
                    low_nm = nm.lower()
                    if any(p.lower() in low_nm for p in pats) and low_nm.endswith(".img.xz") and "vndklite" not in low_nm:
                        treble_gsis.append({
                            "arch": arch, "gapps": is_gapps, "tag": tag, "releaseDate": pub,
                            "filename": nm, "url": url, "sizeBytes": int(a.get("size") or 0), "sha256Hex": a.get("sha256"),
                        })
                        break

        rank_tier = lambda e: 5 if e["tier"] == "STOCK_RECOVERY_ANCHOR" else 4 if e.get("isTrebleGsi") else 3 if e.get("archived") else 0 if e["tier"] == "TIER_1_VERIFIED" else 1 if e.get("recoveryArtifact") else 2

        shards: dict[str, dict[str, Any]] = {}
        index_devices: list[dict[str, Any]] = []
        oems_set: set[str] = set()

        for low, dev in sorted(devices.items()):
            blist = builds_by_code.get(low, [])
            if not blist:
                continue
            blist.sort(key=lambda e: (rank_tier(e), -int(e.get("androidVersion") or 0)))
            spec = specs_by_code.get(low)
            vendor = dev["v"] or (spec["vendor"] if spec else "") or "Android"
            name = dev["n"] or (spec["name"] if spec else "") or dev["r"]
            oems_set.add(vendor)
            proto = "S" if vendor.lower() in SAMSUNG_VENDORS else "F"
            providers = list(dict.fromkeys(e["provider"] for e in blist))
            max_av = max(int(e.get("androidVersion") or 0) for e in blist)
            shard_key = low[0] if low[0].isalnum() else "_"
            shards.setdefault(shard_key, {})[low] = {"spec": spec, "builds": blist}
            entry_compact: dict[str, Any] = {
                "c": low, "r": dev["r"], "v": vendor, "n": name, "p": proto,
                "o": providers, "a": max_av, "k": shard_key,
            }
            if dev["m"]:
                entry_compact["m"] = dev["m"][:6]
            index_devices.append(entry_compact)

        out_dir.mkdir(parents=True, exist_ok=True)
        shards_dir = out_dir / "shards"
        shards_dir.mkdir(parents=True, exist_ok=True)
        for old in shards_dir.glob("*.json"):
            old.unlink()

        total_shard_bytes = 0
        for sk, payload in sorted(shards.items()):
            raw = json.dumps({"s": sk, "d": payload}, separators=(",", ":"), ensure_ascii=False)
            (shards_dir / f"{sk}.json").write_text(raw, encoding="utf-8")
            total_shard_bytes += len(raw.encode("utf-8"))

        elapsed = round(time.time() - t_start, 2)
        master = {
            "schema": 2,
            "generatedAt": dt.datetime.now(tz=dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
            "stats": {
                "devices": len(index_devices),
                "oems": len(oems_set),
                "builds": sum(provider_counts.values()),
                "ecosystems": len(provider_counts) + (1 if treble_gsis else 0),
                "hardwareSpecs": sum(1 for low in builds_by_code if low in specs_by_code),
                "shards": len(shards),
                "crawlSeconds": elapsed,
                "byProvider": dict(sorted(provider_counts.items(), key=lambda kv: -kv[1])),
            },
            "gapps": gapps_index,
            "trebleGsi": treble_gsis,
            "devices": index_devices,
        }
        master_raw = json.dumps(master, separators=(",", ":"), ensure_ascii=False)
        (out_dir / "index.json").write_text(master_raw, encoding="utf-8")
        gz_size = len(gzip.compress(master_raw.encode("utf-8"), compresslevel=9))

        print(f"\n=== UNIVERSAL EDGE CATALOG v2 BUILT IN {elapsed}s ===")
        print(f"  Devices indexed:   {master['stats']['devices']} across {master['stats']['oems']} OEMs")
        print(f"  Official builds:   {master['stats']['builds']} across {master['stats']['ecosystems']} ecosystems")
        print(f"  Hardware specs:    {master['stats']['hardwareSpecs']} LineageWiki YAML specs")
        print(f"  MindTheGapps:      {len(gapps_index)} pre-indexed Android 11-17 packages")
        print(f"  Project Treble:    {len(treble_gsis)} pre-indexed AOSP GSI images")
        print(f"  index.json size:   {len(master_raw)/1024:.1f} KB raw ({gz_size/1024:.1f} KB gzip)")
        print(f"  {len(shards)} shards total:  {total_shard_bytes/1024:.1f} KB raw (avg {total_shard_bytes/max(1,len(shards))/1024:.1f} KB/shard)")
        print("  By provider:", master["stats"]["byProvider"])
        return master["stats"]
    finally:
        shutil.rmtree(tmp_root, ignore_errors=True)


if __name__ == "__main__":
    target = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("apps/web-flasher/public/catalog")
    build_index(target)
