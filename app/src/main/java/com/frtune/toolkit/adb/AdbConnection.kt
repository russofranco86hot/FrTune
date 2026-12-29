package com.frtune.toolkit.adb

import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509KeyManager
import javax.net.ssl.X509TrustManager

/**
 * Transporte ADB inalámbrico (tras emparejar): conecta al puerto de depuración, negocia CNXN,
 * sube a TLS 1.3 (STLS) presentando la clave ya autorizada de FrTune y ejecuta servicios `shell:`.
 * Replica el protocolo de AOSP (adb.cpp / transport.cpp). Sin Shizuku ni root.
 */
class AdbConnection(private val host: String, private val port: Int) {
    private var sock: Socket? = null
    private var inp: DataInputStream? = null
    private var out: OutputStream? = null
    private var negotiated = false
    private var localId = 0
    var banner: String = ""; private set

    private companion object {
        const val A_CNXN = 0x4e584e43; const val A_OPEN = 0x4e45504f; const val A_OKAY = 0x59414b4f
        const val A_CLSE = 0x45534c43; const val A_WRTE = 0x45545257; const val A_STLS = 0x534C5453
        const val A_VERSION = 0x01000001; const val A_STLS_VERSION = 0x01000000
        const val MAX_PAYLOAD = 1024 * 1024
    }

    fun connect() {
        val s = Socket().apply { connect(InetSocketAddress(host, port), 10_000); tcpNoDelay = true; soTimeout = 30_000 }
        sock = s; inp = DataInputStream(s.getInputStream().buffered()); out = s.getOutputStream()
        write(A_CNXN, A_VERSION, MAX_PAYLOAD, "host::features=shell_v2,cmd".toByteArray() + 0)
        var m = read()
        if (m.cmd == A_STLS) {
            write(A_STLS, A_STLS_VERSION, 0, ByteArray(0))
            upgradeTls(s)
            m = read()
        }
        if (m.cmd != A_CNXN) error("Respuesta inesperada del dispositivo (0x%08x); ¿emparejado?".format(m.cmd))
        negotiated = true
        banner = String(m.payload, Charsets.US_ASCII)
    }

    /** Ejecuta un comando por el servicio `shell:` (legado) y devuelve su salida combinada. */
    fun shell(command: String): String {
        val lid = ++localId
        write(A_OPEN, lid, 0, ("shell:$command").toByteArray() + 0)
        val sb = StringBuilder()
        while (true) {
            val m = read()
            when (m.cmd) {
                A_OKAY -> {}
                A_WRTE -> { sb.append(String(m.payload, Charsets.UTF_8)); write(A_OKAY, lid, m.arg0, ByteArray(0)) }
                A_CLSE -> { write(A_CLSE, lid, m.arg0, ByteArray(0)); break }
                else -> break
            }
        }
        return sb.toString()
    }

    fun close() { runCatching { sock?.close() } }

    // --- protocolo ---

    private class Msg(val cmd: Int, val arg0: Int, val arg1: Int, val payload: ByteArray)

    private fun write(cmd: Int, arg0: Int, arg1: Int, payload: ByteArray) {
        val check = if (negotiated) 0 else payload.fold(0) { a, b -> a + (b.toInt() and 0xff) }
        val h = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        h.putInt(cmd); h.putInt(arg0); h.putInt(arg1); h.putInt(payload.size); h.putInt(check); h.putInt(cmd.inv())
        val o = out!!; o.write(h.array()); if (payload.isNotEmpty()) o.write(payload); o.flush()
    }

    private fun read(): Msg {
        val hb = ByteArray(24); inp!!.readFully(hb)
        val b = ByteBuffer.wrap(hb).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = b.int; val a0 = b.int; val a1 = b.int; val len = b.int; b.int /* check */; val magic = b.int
        require(magic == cmd.inv()) { "magic inválido" }
        val p = ByteArray(len); if (len > 0) inp!!.readFully(p)
        return Msg(cmd, a0, a1, p)
    }

    private fun upgradeTls(raw: Socket) {
        val kp = AdbCrypto.keyPair()
        val ks = KeyStore.getInstance("PKCS12").apply { load(null, null) }
        ks.setKeyEntry("adb", kp.private, "frtune".toCharArray(), arrayOf<java.security.cert.Certificate>(AdbCrypto.certificate()))
        val base = (KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            .apply { init(ks, "frtune".toCharArray()) }.keyManagers[0] as X509KeyManager)
        // Presenta siempre nuestra clave, ignorando la lista de emisores (como hace adb).
        val forced = object : X509ExtendedKeyManager() {
            override fun chooseClientAlias(kt: Array<out String>?, i: Array<out Principal>?, s: Socket?) = "adb"
            override fun getCertificateChain(a: String?) = arrayOf(AdbCrypto.certificate())
            override fun getPrivateKey(a: String?): PrivateKey = kp.private
            override fun getClientAliases(k: String?, i: Array<out Principal>?) = arrayOf("adb")
            override fun getServerAliases(k: String?, i: Array<out Principal>?) = arrayOf("adb")
            override fun chooseServerAlias(k: String?, i: Array<out Principal>?, s: Socket?) = "adb"
        }
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) {}
            override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) {}
            override fun getAcceptedIssuers() = arrayOf<X509Certificate>()
        }
        val ctx = SSLContext.getInstance("TLSv1.3")
        ctx.init(arrayOf(forced), arrayOf(trustAll), SecureRandom())
        val ssl = ctx.socketFactory.createSocket(raw, host, port, true) as SSLSocket
        ssl.useClientMode = true; ssl.enabledProtocols = arrayOf("TLSv1.3"); ssl.soTimeout = 30_000
        ssl.startHandshake()
        inp = DataInputStream(ssl.inputStream.buffered()); out = ssl.outputStream
    }
}
