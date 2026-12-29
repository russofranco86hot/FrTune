package com.frtune.toolkit.adb

import java.math.BigInteger

/**
 * Codificación de clave pública RSA en el formato `androidpubkey` (el de `adbkey.pub`), tal como
 * lo hace libcrypto_utils/android_pubkey.cpp de AOSP. Es lo que va en PeerInfo durante el
 * emparejamiento: el dispositivo lo guarda como clave autorizada.
 */
object AndroidPubkey {
    private const val MODULUS_SIZE = 256               // 2048 bits
    private const val MODULUS_WORDS = MODULUS_SIZE / 4  // 64
    const val ENCODED_SIZE = 3 * 4 + 2 * MODULUS_SIZE   // 524

    private fun le(value: BigInteger, len: Int): ByteArray {
        // big-endian sin signo -> little-endian de longitud fija
        var be = value.toByteArray()
        if (be.size > 1 && be[0].toInt() == 0) be = be.copyOfRange(1, be.size) // quita byte de signo
        val out = ByteArray(len)
        for (i in be.indices) { if (i >= len) break; out[i] = be[be.size - 1 - i] }
        return out
    }

    private fun u32le(v: Long): ByteArray =
        byteArrayOf((v and 0xff).toByte(), ((v ushr 8) and 0xff).toByte(), ((v ushr 16) and 0xff).toByte(), ((v ushr 24) and 0xff).toByte())

    /** Devuelve los 524 bytes de la estructura RSAPublicKey de Android. */
    fun encode(modulus: BigInteger, exponent: BigInteger): ByteArray {
        val r32 = BigInteger.ONE.shiftLeft(32)
        val n0 = modulus.mod(r32)
        val n0inv = r32.subtract(n0.modInverse(r32)).mod(r32)          // -1/N[0] mod 2^32
        val rr = BigInteger.ONE.shiftLeft(MODULUS_SIZE * 8).modPow(BigInteger.TWO, modulus) // (2^2048)^2 mod N

        val out = ByteArray(ENCODED_SIZE)
        var o = 0
        fun put(b: ByteArray) { System.arraycopy(b, 0, out, o, b.size); o += b.size }
        put(u32le(MODULUS_WORDS.toLong()))
        put(u32le(n0inv.toLong()))
        put(le(modulus, MODULUS_SIZE))
        put(le(rr, MODULUS_SIZE))
        put(u32le(exponent.toLong()))
        return out
    }
}
