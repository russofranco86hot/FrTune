package com.frtune.toolkit.adb

import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * AES-128-GCM del emparejamiento ADB, idéntico a pairing_auth/aes_128_gcm.cpp de AOSP:
 * clave = HKDF-SHA256(key_material, salt vacío, info "adb pairing_auth aes-128-gcm key", 16 B);
 * nonce = número de secuencia (uint64 little-endian) + 4 bytes a cero; etiqueta GCM de 16 B anexada.
 * Secuencias de cifrado y descifrado independientes, empezando en 0.
 */
class Aes128Gcm(keyMaterial: ByteArray) {
    private val key: ByteArray = hkdfSha256(keyMaterial, ByteArray(0), "adb pairing_auth aes-128-gcm key".toByteArray(Charsets.US_ASCII), 16)
    private var encSeq = 0L
    private var decSeq = 0L

    private fun nonce(seq: Long): ByteArray {
        val n = ByteArray(12)
        var s = seq
        for (i in 0 until 8) { n[i] = (s and 0xff).toByte(); s = s ushr 8 }
        return n
    }

    fun encrypt(input: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce(encSeq)))
        val out = c.doFinal(input)   // ciphertext || tag(16)
        encSeq++
        return out
    }

    fun decrypt(input: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce(decSeq)))
        val out = c.doFinal(input)
        decSeq++
        return out
    }

    companion object {
        /** HKDF (RFC 5869) con HMAC-SHA256. salt vacío = HashLen ceros, como BoringSSL con salt null. */
        fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
            val mac = Mac.getInstance("HmacSHA256")
            val realSalt = if (salt.isEmpty()) ByteArray(32) else salt
            mac.init(SecretKeySpec(realSalt, "HmacSHA256"))
            val prk = mac.doFinal(ikm)                       // extract
            val out = ByteArray(length); var pos = 0; var counter = 1
            var t = ByteArray(0)
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            while (pos < length) {
                mac.reset(); mac.update(t); mac.update(info); mac.update(counter.toByte())
                t = mac.doFinal()
                val n = minOf(t.size, length - pos)
                System.arraycopy(t, 0, out, pos, n); pos += n; counter++
            }
            return out
        }
    }
}
