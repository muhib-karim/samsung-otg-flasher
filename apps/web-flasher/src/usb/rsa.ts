// Lightweight RSA key helper for WebUSB ADB authentication via Web Crypto API.
// Stores a non-extractable RSA-2048 key in memory for the current session.

let cachedPair: CryptoKeyPair | null = null;

async function ensureKeyPair(): Promise<CryptoKeyPair> {
  if (cachedPair) return cachedPair;
  if (typeof crypto === "undefined" || !crypto.subtle) {
    throw new Error("Web Crypto API unavailable (requires HTTPS or localhost)");
  }
  cachedPair = await crypto.subtle.generateKey(
    {
      name: "RSASSA-PKCS1-v1_5",
      modulusLength: 2048,
      publicExponent: new Uint8Array([1, 0, 1]),
      hash: "SHA-1",
    },
    true,
    ["sign", "verify"],
  );
  return cachedPair;
}

export async function signAdbToken(token: Uint8Array): Promise<Uint8Array> {
  const pair = await ensureKeyPair();
  const copy = new Uint8Array(token.byteLength);
  copy.set(token);
  const sig = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", pair.privateKey, copy);
  return new Uint8Array(sig);
}

export async function getAdbPublicKeyBytes(): Promise<Uint8Array> {
  const pair = await ensureKeyPair();
  const spki = new Uint8Array(await crypto.subtle.exportKey("spki", pair.publicKey));
  let b64 = "";
  for (let i = 0; i < spki.length; i++) b64 += String.fromCharCode(spki[i]!);
  return new TextEncoder().encode(`${btoa(b64)} samsung-otg-flasher@web\0`);
}
