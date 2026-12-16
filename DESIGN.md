---
version: alpha
name: Universal Android Flasher — Hardware Flasher Instrument
description: >
  Teenage Engineering x Vercel precision hardware diagnostic instrument on matte
  obsidian (#0B0C0E / #131519) with 1px machined hairlines, tabular monospace
  telemetry, crisp off-white primary triggers, and restrained amber/emerald
  partition verification states.

colors:
  primary: "#F2F4F7"
  on-primary: "#0B0C0E"
  primary-hover: "#E2E6EC"
  canvas: "#0B0C0E"
  surface: "#131519"
  surface-elevated: "#1A1D23"
  surface-console: "#07080A"
  hairline: "#252932"
  hairline-strong: "#363C49"
  ink: "#F2F4F7"
  ink-secondary: "#9DA5B4"
  ink-muted: "#828B9C"
  status-ok: "#10B981"
  status-ok-text: "#34D399"
  status-ok-on-fill: "#061610"
  status-amber: "#F59E0B"
  status-amber-text: "#FBBF24"
  status-danger: "#EF4444"
  status-danger-text: "#FCA5A5"

typography:
  instrument-title:
    fontFamily: "'Inter', -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif"
    fontSize: 16px
    fontWeight: 600
    lineHeight: 1.25
    letterSpacing: -0.015em
  section-heading:
    fontFamily: "'Inter', -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif"
    fontSize: 15px
    fontWeight: 600
    lineHeight: 1.3
    letterSpacing: -0.01em
  body-md:
    fontFamily: "'Inter', -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif"
    fontSize: 14px
    fontWeight: 400
    lineHeight: 1.55
  control-md:
    fontFamily: "'Inter', -apple-system, BlinkMacSystemFont, 'Segoe UI', Roboto, sans-serif"
    fontSize: 13px
    fontWeight: 500
    lineHeight: 1.25
  telemetry-mono:
    fontFamily: "'JetBrains Mono', ui-monospace, SFMono-Regular, Menlo, Consolas, monospace"
    fontSize: 12px
    fontWeight: 400
    lineHeight: 1.5
    fontFeature: "'tnum' on"

rounded:
  xs: 4px
  sm: 6px
  md: 8px
  lg: 10px
  full: 9999px

spacing:
  xxs: 4px
  xs: 8px
  sm: 12px
  md: 16px
  lg: 20px
  xl: 24px

motion:
  state-change:
    duration: 140ms
    delay: 0ms
    timingFunction: cubic-bezier(0.23, 1, 0.32, 1)
  press-feedback:
    duration: 120ms
    delay: 0ms
    timingFunction: cubic-bezier(0.23, 1, 0.32, 1)
  modal-enter:
    duration: 180ms
    delay: 0ms
    timingFunction: cubic-bezier(0.23, 1, 0.32, 1)

components:
  topbar:
    backgroundColor: "{colors.canvas}"
    textColor: "{colors.ink}"
    padding: "12px 20px"
  panel-card:
    backgroundColor: "{colors.surface}"
    textColor: "{colors.ink}"
    rounded: "{rounded.lg}"
    padding: "18px 20px"
  button-primary:
    backgroundColor: "{colors.primary}"
    textColor: "{colors.on-primary}"
    typography: "{typography.control-md}"
    rounded: "{rounded.md}"
    padding: "8px 14px"
  button-install:
    backgroundColor: "{colors.status-ok}"
    textColor: "{colors.status-ok-on-fill}"
    typography: "{typography.control-md}"
    rounded: "{rounded.md}"
    padding: "10px 18px"
  button-secondary:
    backgroundColor: "{colors.surface-elevated}"
    textColor: "{colors.ink}"
    typography: "{typography.control-md}"
    rounded: "{rounded.md}"
    padding: "8px 14px"
  console-trace:
    backgroundColor: "{colors.surface-console}"
    textColor: "{colors.ink-secondary}"
    typography: "{typography.telemetry-mono}"
    rounded: "{rounded.md}"
    padding: "12px"
---

# DESIGN.md — Universal Android Flasher

## Overview

Universal Android Flasher is a browser-based hardware flashing instrument combining **Teenage Engineering** physical panel precision with **Vercel** monochrome restraint. The workspace operates on matte obsidian (`#0B0C0E`) and anodized slate panels (`#131519`) divided by crisp `1px` hairlines (`#252932`). Chromatic color is withheld strictly for live partition and transport states: emerald (`#10B981`) for SHA-256 verification and safe flash triggers, amber (`#F59E0B`) for Samsung Download Mode visual confirmations and bootloader caution, and red (`#EF4444`) for destructive erase warnings and anti-rollback blocks.

## Colors

- **Obsidian Chassis (`#0B0C0E`)**: Sticky header, base viewport ground, and inset buttons.
- **Instrument Panel (`#131519`)**: Hero schematic panel, wizard step cards, explorer device tiles, and modal cards.
- **Control Recessed (`#1A1D23`)**: Secondary buttons, static telemetry chips, OS compatibility badges, table headers, and inactive stepper cells.
- **Protocol Console (`#07080A`)**: Live USB/ADB/Fastboot/Odin trace log and Motorola unlock output.
- **Hairline (`#252932` / `#363C49`)**: `1px` panel edges, partition table rules, and dashed CORS helper dividers.
- **Off-White Trigger (`#F2F4F7`)**: Primary non-destructive USB connect and browse actions.
- **Emerald Partition State (`#10B981` / `#34D399`)**: Reserved strictly for live connected hardware, SHA-256 pass/verified state, Step Done markers, and final install triggers (`#061610` ink on fill for `>= 9:1` contrast).
- **Amber Caution State (`#F59E0B` / `#FBBF24`)**: Reserved strictly for hardware unlock rules, Download Mode visual confirmations, Treble GSI / archived notices, and keyboard focus outlines.
- **Red Block State (`#EF4444` / `#FCA5A5`)**: Reserved strictly for data wipe consent, carrier-locked blocks, and anti-rollback rejections.

## Typography

- **UI Sans (`Inter`, system sans)**: `14px` body (`1.55` line height), `15–16px` section headings (`600` weight max), sentence-case labels.
- **Telemetry Monospace (`JetBrains Mono`, system mono)**: Device codenames, PIT partition IDs and capacities, SHA-256 digests, transfer throughput (`% · MB/s · ETA`), and protocol logs, always rendered with `font-variant-numeric: tabular-nums`.

## Layout

- **Max container**: `960px` centered shell with `20px` desktop gutters (`12px` on mobile `<= 640px`).
- **Two-mode switcher**: Top `USB Flasher Wizard` vs. `Instant Device Explorer` tab bar (`4px` gap, crisp active surface inversion).
- **4-Step Linear Stepper**: `4`-column horizontal progression on desktop (`2x2` grid on mobile `<= 640px`) leading cleanly through Connect, Choose OS, Recovery, and Sideload.
- **Hero Frame**: Clean `1px` hairline-framed matte `#131519` instrument schematic panel (`USB-C` -> `MODE` -> `SHA-256` -> `PARTITION`) paired with crisp HTML typography and a neutral telemetry readout strip (`devices / OEMs / builds / release downloads`) and documentation links. Zero neon raster backdrops.

## Elevation & Depth

Zero colored glows, zero neon borders, zero heavy shadows. Hierarchy comes exclusively from matte surface steps (`#0B0C0E` -> `#131519` -> `#1A1D23`) and `1px` borders. Only the destructive confirmation modal uses a dark scrim (`rgba(5, 6, 8, 0.78)`) and neutral frame shadow.

## Shapes

Consistent machined hardware radii: `4px` inline badges, `6px` small inputs/tags, `8px` buttons and console frames, `10px` step cards and explorer tiles.

## Motion & Micro-interaction

- Instant keyboard focus with `#F59E0B` `2px` outline (`outline-offset: 2px`).
- Buttons transition only `background-color`, `border-color`, and `transform` over `120–140ms` (`cubic-bezier(0.23, 1, 0.32, 1)`), scaling to `0.97` on `:active`.
- Confirmation modal enters from `scale(0.97)` + `opacity: 0` (never `scale(0)`).
- `@media (prefers-reduced-motion: reduce)` collapses transition durations.

## Voice & Content Strategy

Direct, unembellished hardware operator prose: no exclamation-filled marketing hype, no emojis in buttons or badges, explicit hardware warnings (`OEM LOCK`, `KG STATUS`, `FRP LOCK`), and tabular telemetry.

## Components

- **Topbar (`topbar`)**: Sticky obsidian bar with machined `UAF` monogram + amber live indicator dot, live USB mode badge, APK release link, and Disconnect trigger.
- **Device & OS Cards (`device-hero`, `os-card`, `explorer-card`)**: Crisp `1px` bordered panels with tabular build metadata and non-glowing selection outlines.
- **PIT Partition Inspector (`table-wrap`)**: Scrollable monospace partition matrix (`ID`, `Partition`, `File`, `Capacity` in `MiB` right/tabular aligned).
- **Colophon Footer (`site-footer`)**: Clean bottom strip linking to `https://muhibkarim.me/`, `https://buymeacoffee.com/muhib.karim`, GitHub repo, and Safety & Regions Guide without external `img.shields.io` badge banners.

## Do's and Don'ts

- Do keep all existing DOM IDs (`#root`, `#dev-build`, `#fw-build`, `#tar-file`, `#confirm-title`) and WebUSB/WASM/OPFS logic untouched.
- Do use `tabular-nums` for every progress meter, partition size, and latency badge.
- Don't use multi-stop cyan/blue gradients, colored glow box-shadows, emojis in UI chrome, or `shields.io` badge bars.
