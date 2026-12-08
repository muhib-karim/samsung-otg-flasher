// AOSP-compliant RSA-2048 ADB authentication for WebUSB (524-byte RSAPublicKey struct
// + raw PKCS#1 v1.5 SHA-1 DigestInfo signing + localStorage persistence).

const STORAGE_KEY = "samsung_otg_adb_rsa_v2";
const MODULUS_WORDS = 64;
const MODULUS_BYTES = 256;
const STRUCT_BYTES = 524;
const SHA1_DIGEST_INFO_PREFIX = new Uint8Array([
  0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
  0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
]);

interface StoredRsaJwk {
  n: string;
  e: string;
  d: string;
}

let cachedJwk: StoredRsaJwk | null = null;

function base64UrlToBytes(b64url: string): Uint8Array {
  const b64 = b64url.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat((4 - (b64url.length % 4)) % 4);
  const bin = atob(b64);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

function bytesToBigIntBE(bytes: Uint8Array): bigint {
  let v = 0n;
  for (let i = 0; i < bytes.length; i++) v = (v << 8n) | BigInt(bytes[i]!);
  return v;
}

function bigIntToFixedLE(value: bigint, len: number): Uint8Array {
  const out = new Uint8Array(len);
  let cur = value;
  for (let i = 0; i < len; i++) {
    out[i] = Number(cur & 0xffn);
    cur >>= 8n;
  }
  return out;
}

function bigIntToFixedBE(value: bigint, len: number): Uint8Array {
  const out = new Uint8Array(len);
  let cur = value;
  for (let i = len - 1; i >= 0; i--) {
    out[i] = Number(cur & 0xffn);
    cur >>= 8n;
  }
  return out;
}

function modPow(base: bigint, exp: bigint, mod: bigint): bigint {
  let result = 1n;
  let b = ((base % mod) + mod) % mod;
  let e = exp;
  while (e > 0n) {
    if ((e & 1n) === 1n) result = (result * b) % mod;
    b = (b * b) % mod;
    e >>= 1n;
  }
  return result;
}

function modInverse(a: bigint, m: bigint): bigint {
  let t = 0n;
  let newT = 1n;
  let r = m;
  let newR = ((a % m) + m) % m;
  while (newR !== 0n) {
    const q = r / newR;
    [t, newT] = [newT, t - q * newT];
    [r, newR] = [newR, r - q * newR];
  }
  if (r > 1n) throw new Error("RSA modulus not invertible mod 2^32");
  return t < 0n ? t + m : t;
}

async function ensureJwk(): Promise<StoredRsaJwk> {
  if (cachedJwk) return cachedJwk;
  if (typeof localStorage !== "undefined") {
    try {
      const saved = localStorage.getItem(STORAGE_KEY);
      if (saved) {
        const parsed = JSON.parse(saved) as Partial<StoredRsaJwk>;
        if (parsed.n && parsed.e && parsed.d) {
          cachedJwk = { n: parsed.n, e: parsed.e, d: parsed.d };
          return cachedJwk;
        }
      }
    } catch {
      // Ignore storage errors and generate fresh key
    }
  }
  if (typeof crypto === "undefined" || !crypto.subtle) {
    throw new Error("Web Crypto API unavailable (requires HTTPS or localhost)");
  }
  const pair = await crypto.subtle.generateKey(
    {
      name: "RSASSA-PKCS1-v1_5",
      modulusLength: 2048,
      publicExponent: new Uint8Array([1, 0, 1]),
      hash: "SHA-1",
    },
    true,
    ["sign", "verify"],
  );
  const jwk = await crypto.subtle.exportKey("jwk", pair.privateKey);
  if (!jwk.n || !jwk.e || !jwk.d) throw new Error("Failed to export RSA JWK parameters");
  cachedJwk = { n: jwk.n, e: jwk.e, d: jwk.d };
  if (typeof localStorage !== "undefined") {
    try {
      localStorage.setItem(STORAGE_KEY, JSON.stringify(cachedJwk));
    } catch {
      // Non-fatal
    }
  }
  return cachedJwk;
}

export async function signAdbToken(token: Uint8Array): Promise<Uint8Array> {
  const jwk = await ensureJwk();
  const n = bytesToBigIntBE(base64UrlToBytes(jwk.n));
  const d = bytesToBigIntBE(base64UrlToBytes(jwk.d));

  const digestInfoLen = SHA1_DIGEST_INFO_PREFIX.length + token.length;
  const psLen = MODULUS_BYTES - digestInfoLen - 3;
  const em = new Uint8Array(MODULUS_BYTES);
  em[0] = 0x00;
  em[1] = 0x01;
  em.fill(0xff, 2, 2 + psLen);
  em[2 + psLen] = 0x00;
  em.set(SHA1_DIGEST_INFO_PREFIX, 3 + psLen);
  em.set(token, 3 + psLen + SHA1_DIGEST_INFO_PREFIX.length);

  const sig = modPow(bytesToBigIntBE(em), d, n);
  return bigIntToFixedBE(sig, MODULUS_BYTES);
}

export async function getAdbPublicKeyBytes(): Promise<Uint8Array> {
  const jwk = await ensureJwk();
  const n = bytesToBigIntBE(base64UrlToBytes(jwk.n));
  const e = bytesToBigIntBE(base64UrlToBytes(jwk.e));

  const r32 = 1n << 32n;
  const n0inv = (r32 - modInverse(n % r32, r32)) % r32;
  const r = 1n << BigInt(MODULUS_WORDS * 32);
  const rr = (r * r) % n;

  const struct = new Uint8Array(STRUCT_BYTES);
  const view = new DataView(struct.buffer);
  view.setUint32(0, MODULUS_WORDS, true);
  view.setUint32(4, Number(n0inv), true);
  struct.set(bigIntToFixedLE(n, MODULUS_BYTES), 8);
  struct.set(bigIntToFixedLE(rr, MODULUS_BYTES), 8 + MODULUS_BYTES);
  view.setUint32(8 + MODULUS_BYTES * 2, Number(e), true);

  let bin = "";
  for (let i = 0; i < struct.length; i++) bin += String.fromCharCode(struct[i]!);
  return new TextEncoder().encode(`${btoa(bin)} samsung-otg-flasher@web\0`);
}
