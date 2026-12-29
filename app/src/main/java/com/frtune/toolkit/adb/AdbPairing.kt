package com.frtune.toolkit.adb

import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import org.conscrypt.Conscrypt

/**
 * Cliente del emparejamiento ADB inalámbrico (Android 11+), sin Shizuku ni root, replicando el
 * protocolo de AOSP (pairing_connection / pairing_auth):
 *  1. TLS 1.3 con certificado propio; la verificación del par se omite (se autentica por SPAKE2).
 *  2. Se exporta material de clave del TLS y se añade al código de 6 dígitos como contraseña SPAKE2.
 *  3. SPAKE2 (BoringSSL nativo) deriva una clave; con ella se cifra/descifra en AES-128-GCM.
 *  4. Se intercambia PeerInfo: FrTune envía su clave pública adb; el dispositivo la guarda.
 * Tras emparejar, el dispositivo confía en la clave de FrTune para conexiones TLS posteriores.
 */
object AdbPairing {
    private const val TYPE_SPAKE2_MSG = 0
    private const val TYPE_PEER_INFO = 1
    private const val MAX_PEER_INFO = 8192
    private val CLIENT_NAME = "adb pair client".toByteArray(Charsets.US_ASCII) + 0  // con NUL (sizeof)
    private val SERVER_NAME = "adb pair server".toByteArray(Charsets.US_ASCII) + 0

    data class Result(val ok: Boolean, val deviceGuid: String?, val error: String?)

    fun pair(host: String, port: Int, code: String): Result {
        var socket: Socket? = null
        try {
            socket = Socket().apply { connect(InetSocketAddress(host, port), 10_000); tcpNoDelay = true }
            val ssl = tls13(socket, host, port)
            ssl.startHandshake()

            val exported = exportKeyingMaterial(ssl, "adb-label\u0000", 64)
            val password = code.toByteArray(Charsets.US_ASCII) + exported

            val spake = Spake2.start(Spake2.ROLE_ALICE, CLIENT_NAME, SERVER_NAME, password)
            val out = ssl.outputStream; val inp = DataInputStream(ssl.inputStream)

            // Intercambio SPAKE2
            val myMsg = spake.message
            writeHeader(out, TYPE_SPAKE2_MSG, myMsg.size); out.write(myMsg); out.flush()
            val h1 = readHeader(inp) ?: return Result(false, null, "Cabecera SPAKE2 inválida")
            if (h1.first != TYPE_SPAKE2_MSG) return Result(false, null, "Tipo inesperado (SPAKE2)")
            val theirMsg = readFully(inp, h1.second)
            val key = spake.process(theirMsg)
                ?: return Result(false, null, "SPAKE2 falló (¿código incorrecto?)")

            val cipher = Aes128Gcm(key)
            // Intercambio de PeerInfo (nuestra clave pública adb)
            val peer = ByteArray(MAX_PEER_INFO)
            peer[0] = 0  // ADB_RSA_PUB_KEY
            val pk = AdbCrypto.publicKeyString().toByteArray(Charsets.US_ASCII)
            System.arraycopy(pk, 0, peer, 1, minOf(pk.size, MAX_PEER_INFO - 1))
            val enc = cipher.encrypt(peer)
            writeHeader(out, TYPE_PEER_INFO, enc.size); out.write(enc); out.flush()

            val h2 = readHeader(inp) ?: return Result(false, null, "Cabecera PeerInfo inválida")
            if (h2.first != TYPE_PEER_INFO) return Result(false, null, "Tipo inesperado (PeerInfo)")
            val theirEnc = readFully(inp, h2.second)
            val dec = runCatching { cipher.decrypt(theirEnc) }.getOrNull()
                ?: return Result(false, null, "No se pudo descifrar la respuesta (código incorrecto)")
            val guid = String(dec, 1, (dec.indexOf(0.toByte(), 1).let { if (it < 0) dec.size else it }) - 1, Charsets.US_ASCII)
            return Result(true, guid, null)
        } catch (e: Exception) {
            return Result(false, null, e.message ?: e.javaClass.simpleName)
        } finally {
            runCatching { socket?.close() }
        }
    }

    private fun ByteArray.indexOf(b: Byte, from: Int): Int {
        for (i in from until size) if (this[i] == b) return i; return -1
    }

    private fun tls13(socket: Socket, host: String, port: Int): SSLSocket {
        val ks = KeyStore.getInstance("PKCS12").apply { load(null, null) }
        ks.setKeyEntry("adb", AdbCrypto.keyPair().private, "frtune".toCharArray(), arrayOf<java.security.cert.Certificate>(AdbCrypto.certificate()))
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, "frtune".toCharArray()) }
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) {}
            override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) {}
            override fun getAcceptedIssuers() = arrayOf<X509Certificate>()
        }
        // Conscrypt empaquetado: garantiza TLS 1.3 y el exporter RFC 5705 en cualquier dispositivo.
        val ctx = SSLContext.getInstance("TLSv1.3", Conscrypt.newProvider())
        ctx.init(kmf.keyManagers, arrayOf(trustAll), SecureRandom())
        val ssl = ctx.socketFactory.createSocket(socket, host, port, true) as SSLSocket
        ssl.useClientMode = true
        ssl.enabledProtocols = arrayOf("TLSv1.3")
        return ssl
    }

    /** RFC 5705 exporter; la etiqueta incluye el NUL final. Usa Conscrypt empaquetado y, si no, reflexión. */
    private fun exportKeyingMaterial(ssl: SSLSocket, label: String, length: Int): ByteArray {
        val errs = StringBuilder()
        runCatching { return Conscrypt.exportKeyingMaterial(ssl, label, null, length) }
            .onFailure { errs.append("conscrypt: ").append(it.cause?.message ?: it.message).append("; ") }
        var cls: Class<*>? = ssl.javaClass
        while (cls != null) {
            try {
                val m = cls.getDeclaredMethod("exportKeyingMaterial", String::class.java, ByteArray::class.java, Int::class.javaPrimitiveType)
                m.isAccessible = true
                (m.invoke(ssl, label, null, length) as? ByteArray)?.let { return it }
            } catch (_: NoSuchMethodException) {
            } catch (t: Throwable) { errs.append(cls.simpleName).append(": ").append(t.cause?.message ?: t.message).append("; ") }
            cls = cls.superclass
        }
        error("No se pudo exportar material de clave TLS [${errs.ifEmpty { StringBuilder("método no encontrado") }}]")
    }

    private fun writeHeader(out: java.io.OutputStream, type: Int, payload: Int) {
        out.write(byteArrayOf(1, type.toByte(),
            (payload ushr 24).toByte(), (payload ushr 16).toByte(), (payload ushr 8).toByte(), payload.toByte()))
    }

    private fun readHeader(inp: DataInputStream): Pair<Int, Int>? {
        val h = ByteArray(6); inp.readFully(h)
        if (h[0].toInt() != 1) return null
        val type = h[1].toInt() and 0xff
        val payload = ((h[2].toInt() and 0xff) shl 24) or ((h[3].toInt() and 0xff) shl 16) or
                ((h[4].toInt() and 0xff) shl 8) or (h[5].toInt() and 0xff)
        if (payload <= 0 || payload > MAX_PEER_INFO * 2) return null
        return type to payload
    }

    private fun readFully(inp: DataInputStream, n: Int): ByteArray { val b = ByteArray(n); inp.readFully(b); return b }
}
