/**
 * Zero-dependency pure Node.js PNG luminance & visual health sampler.
 * Used in CI to objectively inspect Web and Android Emulator screenshots for:
 *  - Dark mode compliance (is a "dark mode" screen still blinding white > 0.72 avg luminance?)
 *  - Blank / frozen white-or-black screen crashes
 * Handles standard 8-bit RGB (colorType 2) and RGBA (colorType 6) non-interlaced PNGs.
 */

import fs from "node:fs";
import zlib from "node:zlib";

function paethPredictor(a, b, c) {
  const p = a + b - c;
  const pa = Math.abs(p - a);
  const pb = Math.abs(p - b);
  const pc = Math.abs(p - c);
  if (pa <= pb && pa <= pc) return a;
  if (pb <= pc) return b;
  return c;
}

export function analyzePngLuminance(filePath) {
  if (!filePath || !fs.existsSync(filePath)) {
    return { ok: false, reason: "missing_file" };
  }
  const buf = fs.readFileSync(filePath);
  if (buf.length < 33 || buf.readUInt32BE(0) !== 0x89504e47) {
    return { ok: false, reason: "not_png" };
  }

  let width = 0;
  let height = 0;
  let bitDepth = 0;
  let colorType = 0;
  let interlace = 0;
  const idatChunks = [];

  let offset = 8;
  while (offset + 8 <= buf.length) {
    const length = buf.readUInt32BE(offset);
    const type = buf.toString("ascii", offset + 4, offset + 8);
    const dataStart = offset + 8;
    const dataEnd = dataStart + length;
    if (dataEnd > buf.length) break;

    if (type === "IHDR" && length >= 13) {
      width = buf.readUInt32BE(dataStart);
      height = buf.readUInt32BE(dataStart + 4);
      bitDepth = buf[dataStart + 8];
      colorType = buf[dataStart + 9];
      interlace = buf[dataStart + 12];
    } else if (type === "IDAT") {
      idatChunks.push(buf.subarray(dataStart, dataEnd));
    } else if (type === "IEND") {
      break;
    }
    offset = dataEnd + 4; // skip CRC
  }

  if (!width || !height || bitDepth !== 8 || interlace !== 0 || (colorType !== 2 && colorType !== 6)) {
    return { ok: false, reason: `unsupported_png_format(depth=${bitDepth},type=${colorType},interlace=${interlace})`, width, height };
  }

  const bpp = colorType === 6 ? 4 : 3;
  const stride = width * bpp;
  let raw;
  try {
    raw = zlib.inflateSync(Buffer.concat(idatChunks));
  } catch (err) {
    return { ok: false, reason: `inflate_error:${err.message}` };
  }

  const prevRow = new Uint8Array(stride);
  const currRow = new Uint8Array(stride);

  // Skip status bar top 6% and nav bar bottom 6% when sampling content area
  const yStart = Math.floor(height * 0.06);
  const yEnd = Math.max(yStart + 1, Math.floor(height * 0.94));
  const stepX = Math.max(1, Math.floor(width / 120));
  const stepY = Math.max(1, Math.floor((yEnd - yStart) / 120));

  let sumLum = 0;
  let brightPixels = 0;
  let darkPixels = 0;
  let sampled = 0;

  let pos = 0;
  for (let y = 0; y < height; y++) {
    if (pos >= raw.length) break;
    const filter = raw[pos++];
    for (let x = 0; x < stride; x++) {
      const f = raw[pos++] ?? 0;
      const a = x >= bpp ? currRow[x - bpp] : 0;
      const b = prevRow[x];
      const c = x >= bpp ? prevRow[x - bpp] : 0;
      let val = f;
      if (filter === 1) val = (f + a) & 0xff;
      else if (filter === 2) val = (f + b) & 0xff;
      else if (filter === 3) val = (f + ((a + b) >> 1)) & 0xff;
      else if (filter === 4) val = (f + paethPredictor(a, b, c)) & 0xff;
      currRow[x] = val;
    }

    if (y >= yStart && y < yEnd && (y - yStart) % stepY === 0) {
      for (let px = 0; px < width; px += stepX) {
        const i = px * bpp;
        const r = currRow[i];
        const g = currRow[i + 1];
        const b = currRow[i + 2];
        const lum = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255;
        sumLum += lum;
        if (lum >= 0.82) brightPixels++;
        if (lum <= 0.25) darkPixels++;
        sampled++;
      }
    }
    prevRow.set(currRow);
  }

  const avgLuminance = sampled > 0 ? +(sumLum / sampled).toFixed(3) : 0;
  const brightRatio = sampled > 0 ? +(brightPixels / sampled).toFixed(3) : 0;
  const darkRatio = sampled > 0 ? +(darkPixels / sampled).toFixed(3) : 0;

  return {
    ok: true,
    width,
    height,
    sampled,
    avgLuminance,
    brightRatio,
    darkRatio,
    looksLightTheme: avgLuminance > 0.65 && brightRatio > 0.45,
    looksBlankWhite: avgLuminance > 0.985 && brightRatio > 0.99,
    looksBlankBlack: avgLuminance < 0.015 && darkRatio > 0.99,
  };
}
