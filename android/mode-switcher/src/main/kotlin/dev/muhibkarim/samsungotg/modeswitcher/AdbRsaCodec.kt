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

object AdbRsaCodec {
    const val MODULUS_WORDS = 64
    const val MODULUS_BYTES = MODULUS_WORDS * 4
    const val STRUCT_BYTES = 4 + 4 + MODULUS_BYTES * 2 + 4
    val SHA1_DIGEST_INFO_PREFIX = byteArrayOf(
        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2B, 0x0E, 0x03, 0x02, 0x1A, 0x05, 0x00, 0x04, 0x14,
    )

    fun generateKeyPair(): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    fun encodeAndroidPubkeyStruct(pub: RSAPublicKey): ByteArray {
        val n = pub.modulus
        require(n.bitLength() in 2041..2048) { "ADB requires 2048-bit RSA modulus, got ${n.bitLength()} bits" }
        val r32 = BigInteger.ONE.shiftLeft(32)
        val n0inv = r32.subtract(n.mod(r32).modInverse(r32)).mod(r32)
        val rr = BigInteger.ONE.shiftLeft(MODULUS_WORDS * 32).let { it.multiply(it).mod(n) }
        return ByteBuffer.allocate(STRUCT_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(MODULUS_WORDS).putInt(n0inv.toInt())
            .put(toFixedLE(n, MODULUS_BYTES)).put(toFixedLE(rr, MODULUS_BYTES))
            .putInt(pub.publicExponent.toInt()).array()
    }

    fun encodeAndroidPubkeyPayload(pub: RSAPublicKey, label: String = "universal-android-flasher@android"): ByteArray =
        "${Base64.getEncoder().encodeToString(encodeAndroidPubkeyStruct(pub))} $label\u0000".toByteArray(Charsets.US_ASCII)

    fun signAdbToken(privateKey: PrivateKey, token: ByteArray): ByteArray =
        Signature.getInstance("NONEwithRSA").apply {
            initSign(privateKey)
            update(SHA1_DIGEST_INFO_PREFIX)
            update(token)
        }.sign()

    private fun toFixedLE(value: BigInteger, size: Int): ByteArray {
        val be = value.toByteArray()
        val out = ByteArray(size)
        var dst = 0
        var src = be.size - 1
        while (src >= 0 && dst < size) out[dst++] = be[src--]
        return out
    }
}
