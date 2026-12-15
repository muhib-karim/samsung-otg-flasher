// AOSP RSA-2048 ADB authentication (524-byte RSAPublicKey struct + raw PKCS#1 v1.5 SHA-1 signing)
const STORAGE_KEY = "samsung_otg_adb_rsa_v2";
const MODULUS_WORDS = 64, MODULUS_BYTES = 256, STRUCT_BYTES = 524;
const SHA1_PREFIX = new Uint8Array([0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14]);
type StoredJwk = { n: string; e: string; d: string };
let cachedJwk: StoredJwk | null = null;

const b64UrlToBigInt = (s: string) => {
  const bin = atob(s.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat((4 - (s.length % 4)) % 4));
  let v = 0n;
  for (let i = 0; i < bin.length; i++) v = (v << 8n) | BigInt(bin.charCodeAt(i));
  return v;
};

const bigIntToBytes = (val: bigint, len: number, le: boolean) => {
  const out = new Uint8Array(len);
  let cur = val;
  for (let i = 0; i < len; i++, cur >>= 8n) out[le ? i : len - 1 - i] = Number(cur & 0xffn);
  return out;
};

const modPow = (base: bigint, exp: bigint, mod: bigint) => {
  let r = 1n, b = ((base % mod) + mod) % mod, e = exp;
  for (; e > 0n; e >>= 1n, b = (b * b) % mod) if (e & 1n) r = (r * b) % mod;
  return r;
};

const modInv = (a: bigint, m: bigint) => {
  let [t, nt, r, nr] = [0n, 1n, m, ((a % m) + m) % m];
  while (nr !== 0n) { const q = r / nr; [t, nt, r, nr] = [nt, t - q * nt, nr, r - q * nr]; }
  if (r > 1n) throw new Error("RSA modulus not invertible mod 2^32");
  return t < 0n ? t + m : t;
};

async function ensureJwk(): Promise<StoredJwk> {
  if (cachedJwk) return cachedJwk;
  if (typeof localStorage !== "undefined") {
    try {
      const p = JSON.parse(localStorage.getItem(STORAGE_KEY) ?? "null") as Partial<StoredJwk> | null;
      if (p?.n && p.e && p.d) return (cachedJwk = { n: p.n, e: p.e, d: p.d });
    } catch { /* regenerate */ }
  }
  if (typeof crypto === "undefined" || !crypto.subtle) throw new Error("Web Crypto API unavailable (requires HTTPS or localhost)");
  const pair = await crypto.subtle.generateKey({ name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-1" }, true, ["sign", "verify"]);
  const jwk = await crypto.subtle.exportKey("jwk", pair.privateKey);
  if (!jwk.n || !jwk.e || !jwk.d) throw new Error("Failed to export RSA JWK parameters");
  cachedJwk = { n: jwk.n, e: jwk.e, d: jwk.d };
  try { localStorage.setItem(STORAGE_KEY, JSON.stringify(cachedJwk)); } catch { /* non-fatal */ }
  return cachedJwk;
}

export async function signAdbToken(token: Uint8Array): Promise<Uint8Array> {
  const jwk = await ensureJwk();
  const em = new Uint8Array(MODULUS_BYTES);
  const psLen = MODULUS_BYTES - SHA1_PREFIX.length - token.length - 3;
  em[1] = 0x01; em.fill(0xff, 2, 2 + psLen);
  em.set(SHA1_PREFIX, 3 + psLen); em.set(token, 3 + psLen + SHA1_PREFIX.length);
  let emVal = 0n;
  for (const b of em) emVal = (emVal << 8n) | BigInt(b);
  return bigIntToBytes(modPow(emVal, b64UrlToBigInt(jwk.d), b64UrlToBigInt(jwk.n)), MODULUS_BYTES, false);
}

export async function getAdbPublicKeyBytes(): Promise<Uint8Array> {
  const jwk = await ensureJwk();
  const n = b64UrlToBigInt(jwk.n), e = b64UrlToBigInt(jwk.e), r32 = 1n << 32n;
  const n0inv = (r32 - modInv(n % r32, r32)) % r32;
  const rr = ((1n << BigInt(MODULUS_WORDS * 32)) ** 2n) % n;
  const buf = new Uint8Array(STRUCT_BYTES), v = new DataView(buf.buffer);
  v.setUint32(0, MODULUS_WORDS, true); v.setUint32(4, Number(n0inv), true);
  buf.set(bigIntToBytes(n, MODULUS_BYTES, true), 8);
  buf.set(bigIntToBytes(rr, MODULUS_BYTES, true), 8 + MODULUS_BYTES);
  v.setUint32(8 + MODULUS_BYTES * 2, Number(e), true);
  return new TextEncoder().encode(`${btoa(String.fromCharCode(...buf))} universal-android-flasher@web\0`);
}
