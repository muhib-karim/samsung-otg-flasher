package dev.muhibkarim.samsungotg.modeswitcher

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64

/**
 * Pure JVM/Android implementation of AOSP libcrypto_utils android_pubkey_encode
 * (524-byte little-endian RSAPublicKey struct) and ADB AUTH_SIGNATURE (PKCS#1 v1.5
 * SHA-1 DigestInfo over the raw 20-byte AUTH_TOKEN).
 */
object AdbRsaCodec {
    const val MODULUS_WORDS = 64 // 2048 bits / 32 bits
    const val MODULUS_BYTES = MODULUS_WORDS * 4 // 256 bytes
    const val STRUCT_BYTES = 4 + 4 + MODULUS_BYTES + MODULUS_BYTES + 4 // 524 bytes

    // ASN.1 DER prefix for SHA-1 DigestInfo (15 bytes) expected by AOSP adbd
    val SHA1_DIGEST_INFO_PREFIX: ByteArray = byteArrayOf(
        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
        0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
    )

    fun generateKeyPair(): KeyPair {
        val gen = KeyPairGenerator.getInstance("RSA")
        gen.initialize(2048)
        return gen.generateKeyPair()
    }

    /**
     * Encodes an RSA-2048 public key into AOSP's 524-byte RSAPublicKey binary layout:
     *   uint32 len = 64
     *   uint32 n0inv = (-n^-1) mod 2^32
     *   uint32 n[64]  (256-byte little-endian modulus)
     *   uint32 rr[64] (256-byte little-endian R^2 mod n, R = 2^2048)
     *   uint32 exponent (65537)
     */
    fun encodeAndroidPubkeyStruct(pub: RSAPublicKey): ByteArray {
        val n = pub.modulus
        val e = pub.publicExponent
        require(n.bitLength() in 2041..2048) { "ADB requires 2048-bit RSA modulus, got ${n.bitLength()} bits" }

        val r32 = BigInteger.ONE.shiftLeft(32)
        val n0inv = r32.subtract(n.mod(r32).modInverse(r32)).mod(r32)

        val r = BigInteger.ONE.shiftLeft(MODULUS_WORDS * 32)
        val rr = r.multiply(r).mod(n)

        val bb = ByteBuffer.allocate(STRUCT_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(MODULUS_WORDS)
        bb.putInt(n0inv.toInt())
        bb.put(bigIntToFixedLittleEndian(n, MODULUS_BYTES))
        bb.put(bigIntToFixedLittleEndian(rr, MODULUS_BYTES))
        bb.putInt(e.toInt())
        return bb.array()
    }

    fun encodeAndroidPubkeyPayload(pub: RSAPublicKey, label: String = "samsung-otg-flasher@android"): ByteArray {
        val struct = encodeAndroidPubkeyStruct(pub)
        val b64 = Base64.getEncoder().encodeToString(struct)
        return "$b64 $label\u0000".toByteArray(Charsets.US_ASCII)
    }

    fun signAdbToken(privateKey: PrivateKey, token: ByteArray): ByteArray {
        val digestInfo = ByteArray(SHA1_DIGEST_INFO_PREFIX.size + token.size)
        System.arraycopy(SHA1_DIGEST_INFO_PREFIX, 0, digestInfo, 0, SHA1_DIGEST_INFO_PREFIX.size)
        System.arraycopy(token, 0, digestInfo, SHA1_DIGEST_INFO_PREFIX.size, token.size)

        val sig = Signature.getInstance("NONEwithRSA")
        sig.initSign(privateKey)
        sig.update(digestInfo)
        return sig.sign()
    }

    private fun bigIntToFixedLittleEndian(value: BigInteger, size: Int): ByteArray {
        val be = value.toByteArray()
        val out = ByteArray(size)
        // Copy from least-significant byte of big-endian representation into out[0..size-1]
        var dst = 0
        var src = be.size - 1
        while (src >= 0 && dst < size) {
            out[dst] = be[src]
            dst++
            src--
        }
        return out
    }
}
