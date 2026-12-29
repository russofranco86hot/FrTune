package com.frtune.toolkit

import com.frtune.toolkit.adb.Aes128Gcm
import com.frtune.toolkit.adb.AndroidPubkey
import org.junit.Assert.*
import org.junit.Test
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey

/** Piezas no nativas del emparejamiento ADB: formato androidpubkey, HKDF y AES-128-GCM. */
class AdbPairTest {
    private fun hex(s: String) = BigInteger(s, 16).toByteArray().let { if (it[0].toInt() == 0) it.copyOfRange(1, it.size) else it }

    @Test fun hkdfMatchesRfc5869Case1() {
        val ikm = ByteArray(22) { 0x0b }
        val salt = ByteArray(13) { it.toByte() }           // 00 01 ... 0c
        val info = ByteArray(10) { (0xf0 + it).toByte() }  // f0 f1 ... f9
        val okm = Aes128Gcm.hkdfSha256(ikm, salt, info, 42)
        val expected = "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"
        assertEquals(expected, okm.joinToString("") { "%02x".format(it) })
    }

    @Test fun aesGcmRoundTripAcrossPeers() {
        val km = ByteArray(64) { (it * 7 + 1).toByte() }
        val a = Aes128Gcm(km); val b = Aes128Gcm(km)
        val msg = ByteArray(8192) { (it % 251).toByte() }
        val dec = b.decrypt(a.encrypt(msg))   // ambos en secuencia 0
        assertArrayEquals(msg, dec)
    }

    @Test fun aesGcmSequenceAdvances() {
        val km = ByteArray(64) { 9 }
        val a = Aes128Gcm(km)
        val c0 = a.encrypt(byteArrayOf(1, 2, 3)); val c1 = a.encrypt(byteArrayOf(1, 2, 3))
        assertFalse("mismo nonce reutilizado", c0.contentEquals(c1))  // secuencia avanzó
    }

    @Test fun androidPubkeyFormat() {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val pub = kp.public as RSAPublicKey
        val enc = AndroidPubkey.encode(pub.modulus, pub.publicExponent)
        assertEquals(524, enc.size)
        // modulus_size_words = 64 (little-endian)
        assertEquals(64, enc[0].toInt()); assertEquals(0, enc[1].toInt())
        // exponent 65537 = 0x00010001 little-endian al final
        val e = enc.copyOfRange(520, 524)
        assertArrayEquals(byteArrayOf(1, 0, 1, 0), e)
        // modulus (offset 8..264) es little-endian de n
        val modLe = enc.copyOfRange(8, 8 + 256)
        val be = ByteArray(256) { modLe[255 - it] }
        assertEquals(pub.modulus, BigInteger(1, be))
        // n0inv: -1/N[0] mod 2^32
        val r32 = BigInteger.ONE.shiftLeft(32)
        val n0inv = r32.subtract(pub.modulus.mod(r32).modInverse(r32)).mod(r32).toLong()
        val got = (enc[4].toLong() and 0xff) or ((enc[5].toLong() and 0xff) shl 8) or
                ((enc[6].toLong() and 0xff) shl 16) or ((enc[7].toLong() and 0xff) shl 24)
        assertEquals(n0inv, got)
    }
}
