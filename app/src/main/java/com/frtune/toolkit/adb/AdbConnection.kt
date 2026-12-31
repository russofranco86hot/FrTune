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
    private var active: Socket? = null
    private var inp: DataInputStream? = null
    private var out: OutputStream? = null
    private var negotiated = false
    private var localId = 0
    private var peerMaxData = 0
    private val writeLock = Any()
    var banner: String = ""; private set

    private companion object {
        const val A_CNXN = 0x4e584e43; const val A_OPEN = 0x4e45504f; const val A_OKAY = 0x59414b4f
        const val A_CLSE = 0x45534c43; const val A_WRTE = 0x45545257; const val A_STLS = 0x534C5453
        const val A_AUTH = 0x48545541  // "AUTH" (LE): reto de autenticación por clave RSA
        const val ADB_AUTH_TOKEN = 1; const val ADB_AUTH_SIGNATURE = 2; const val ADB_AUTH_RSAPUBLICKEY = 3
        const val A_VERSION = 0x01000001; const val A_STLS_VERSION = 0x01000000
        const val MAX_PAYLOAD = 1024 * 1024
        // Subprotocolo shell v2 (AOSP shell_protocol.h): id (1 byte) + longitud (uint32 LE) + datos.
        const val ID_STDIN = 0; const val ID_STDOUT = 1; const val ID_STDERR = 2
        const val ID_EXIT = 3; const val ID_CLOSE_STDIN = 4; const val ID_WINDOW = 5
    }

    fun connect() {
        val s = Socket().apply { connect(InetSocketAddress(host, port), 10_000); tcpNoDelay = true; soTimeout = 30_000 }
        sock = s; active = s; inp = DataInputStream(s.getInputStream().buffered()); out = s.getOutputStream()
        write(A_CNXN, A_VERSION, MAX_PAYLOAD, "host::features=shell_v2,cmd".toByteArray() + 0)
        var m = read()
        if (m.cmd == A_STLS) {
            // Camino TLS (depuración inalámbrica de Android 11+).
            write(A_STLS, A_STLS_VERSION, 0, ByteArray(0))
            upgradeTls(s)
            m = read()
        } else if (m.cmd == A_AUTH && m.arg0 == ADB_AUTH_TOKEN) {
            // Camino de autenticación por clave RSA (flujo "depuración USB"), EXACTO como Shizuku:
            // firmamos el token; si adbd no acepta aún, enviamos la clave pública, lo que dispara el
            // diálogo "¿Permitir depuración USB?" en el teléfono. Damos tiempo a que lo autorices.
            write(A_AUTH, ADB_AUTH_SIGNATURE, 0, AdbCrypto.sign(m.payload))
            m = read()
            if (m.cmd != A_CNXN) {
                runCatching { active?.soTimeout = 180_000 }
                write(A_AUTH, ADB_AUTH_RSAPUBLICKEY, 0, AdbCrypto.adbPublicKeyBytes())
                m = read()
                runCatching { active?.soTimeout = 30_000 }
            }
        }
        if (m.cmd != A_CNXN) error("Respuesta inesperada del dispositivo (0x%08x); ¿emparejado?".format(m.cmd))
        negotiated = true
        peerMaxData = m.arg1
        banner = String(m.payload, Charsets.US_ASCII)
    }

    private fun chunkSize(): Int = peerMaxData.takeIf { it in 4096..(1 shl 20) }?.coerceAtMost(256 * 1024) ?: 65536

    /** Recoge toda la salida binaria de un servicio `exec:` sin stdin (p. ej. `screencap -p`). */
    fun execCollect(service: String): ByteArray {
        val lid = ++localId
        write(A_OPEN, lid, 0, service.toByteArray() + 0)
        val buf = java.io.ByteArrayOutputStream()
        val old = runCatching { active?.soTimeout ?: 0 }.getOrDefault(0)
        runCatching { active?.soTimeout = 0 }
        try {
            while (true) {
                val m = read()
                when (m.cmd) {
                    A_WRTE -> { buf.write(m.payload); write(A_OKAY, lid, m.arg0, ByteArray(0)) }
                    A_CLSE -> { write(A_CLSE, lid, m.arg0, ByteArray(0)); break }
                    A_OKAY -> {}
                    else -> break
                }
            }
        } finally { runCatching { active?.soTimeout = old } }
        return buf.toByteArray()
    }

    /** Lee mensajes hasta un OKAY de nuestra stream, acumulando stdout; devuelve el id remoto o -1 si cerró. */
    private fun pumpUntilOkay(lid: Int, sb: StringBuilder): Int {
        while (true) {
            val m = read()
            when (m.cmd) {
                A_OKAY -> return m.arg0
                A_WRTE -> { sb.append(String(m.payload, Charsets.UTF_8)); write(A_OKAY, lid, m.arg0, ByteArray(0)) }
                A_CLSE -> { runCatching { write(A_CLSE, lid, m.arg0, ByteArray(0)) }; return -1 }
                else -> return -1
            }
        }
    }

    /** `exec:` con stdin en streaming y control de flujo (p. ej. `cmd package install -S <size>`). Devuelve stdout. */
    fun execStream(service: String, data: java.io.InputStream, size: Long, onProgress: (Long) -> Unit = {}): String {
        val lid = ++localId
        write(A_OPEN, lid, 0, service.toByteArray() + 0)
        val sb = StringBuilder()
        val old = runCatching { active?.soTimeout ?: 0 }.getOrDefault(0)
        runCatching { active?.soTimeout = 0 }
        try {
            var remote = pumpUntilOkay(lid, sb)            // listo para recibir
            if (remote < 0) return sb.toString()
            val chunk = ByteArray(chunkSize())
            var sent = 0L
            while (sent < size) {
                val n = data.read(chunk)
                if (n <= 0) break
                write(A_WRTE, lid, remote, if (n == chunk.size) chunk else chunk.copyOf(n))
                sent += n; onProgress(sent)
                if (pumpUntilOkay(lid, sb) < 0) return sb.toString()
            }
            while (true) {                                  // resultado + cierre
                val m = read()
                when (m.cmd) {
                    A_WRTE -> { sb.append(String(m.payload, Charsets.UTF_8)); write(A_OKAY, lid, m.arg0, ByteArray(0)) }
                    A_CLSE -> { runCatching { write(A_CLSE, lid, m.arg0, ByteArray(0)) }; break }
                    A_OKAY -> {}
                    else -> break
                }
            }
        } finally { runCatching { active?.soTimeout = old } }
        return sb.toString()
    }

    /** Abre un servicio en streaming crudo (p. ej. `shell:logcat`): entrega bytes por [onData] hasta el cierre. */
    fun openRaw(service: String, onData: (ByteArray) -> Unit, onClose: () -> Unit): RawStream {
        val lid = ++localId
        write(A_OPEN, lid, 0, service.toByteArray() + 0)
        runCatching { active?.soTimeout = 800 }
        val s = RawStream(lid, onData, onClose); s.start(); return s
    }

    inner class RawStream(private val lid: Int, private val onData: (ByteArray) -> Unit, private val onClose: () -> Unit) {
        private var remote = 0
        @Volatile private var done = false
        private var th: Thread? = null
        fun start() {
            th = Thread {
                try {
                    while (!done) {
                        val m = try { read() } catch (_: java.net.SocketTimeoutException) { continue }
                        when (m.cmd) {
                            A_OKAY -> if (remote == 0) remote = m.arg0
                            A_WRTE -> { if (remote == 0) remote = m.arg0; onData(m.payload); write(A_OKAY, lid, m.arg0, ByteArray(0)) }
                            A_CLSE -> { runCatching { write(A_CLSE, lid, m.arg0, ByteArray(0)) }; finish(); break }
                            else -> {}
                        }
                    }
                } catch (_: Throwable) { finish() }
            }.apply { isDaemon = true; start() }
        }
        private fun finish() { if (!done) { done = true; onClose() } }
        fun stdin(bytes: ByteArray) { if (!done) runCatching { write(A_WRTE, lid, remote, bytes) } }
        fun close() { done = true; runCatching { write(A_CLSE, lid, remote, ByteArray(0)) }; runCatching { th?.join(1500) } }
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

    /**
     * Abre una sesión `shell,v2` interactiva (PTY). El hilo lector entrega stdout/stderr por
     * [onData] y el código de salida por [onExit] (ambos en un hilo de fondo).
     */
    fun openShellV2(command: String?, onData: (ByteArray, Boolean) -> Unit, onExit: (Int) -> Unit): ShellV2 {
        val lid = ++localId
        val svc = "shell,v2,pty,TERM=xterm-256color:" + (command ?: "")
        write(A_OPEN, lid, 0, svc.toByteArray() + 0)
        runCatching { active?.soTimeout = 800 }
        val s = ShellV2(lid, onData, onExit)
        s.start()
        return s
    }

    inner class ShellV2(private val lid: Int, private val onData: (ByteArray, Boolean) -> Unit, private val onExit: (Int) -> Unit) {
        private var remoteId = 0
        @Volatile private var done = false
        private var acc = ByteArray(0)
        private var th: Thread? = null

        fun start() {
            th = Thread {
                try {
                    while (!done) {
                        val m = try { read() } catch (_: java.net.SocketTimeoutException) { continue }
                        when (m.cmd) {
                            A_OKAY -> if (remoteId == 0) remoteId = m.arg0
                            A_WRTE -> { if (remoteId == 0) remoteId = m.arg0; write(A_OKAY, lid, m.arg0, ByteArray(0)); feed(m.payload) }
                            A_CLSE -> { runCatching { write(A_CLSE, lid, m.arg0, ByteArray(0)) }; finish(-1); break }
                            else -> {}
                        }
                    }
                } catch (_: Throwable) { finish(-1) }
            }.apply { isDaemon = true; start() }
        }

        private val parser = ShellV2Codec.Parser()
        private fun feed(chunk: ByteArray) = parser.feed(chunk) { id, data ->
            when (id) {
                ID_STDOUT -> onData(data, false)
                ID_STDERR -> onData(data, true)
                ID_EXIT -> finish(if (data.isNotEmpty()) data[0].toInt() and 0xff else 0)
            }
        }

        private fun finish(code: Int) { if (!done) { done = true; onExit(code) } }

        fun stdin(bytes: ByteArray) { if (!done) runCatching { write(A_WRTE, lid, remoteId, ShellV2Codec.pack(ID_STDIN, bytes)) } }
        fun resize(rows: Int, cols: Int) { if (!done) runCatching { write(A_WRTE, lid, remoteId, ShellV2Codec.pack(ID_WINDOW, ("${rows}x$cols,0x0").toByteArray() + 0)) } }
        fun closeStdin() { if (!done) runCatching { write(A_WRTE, lid, remoteId, ShellV2Codec.pack(ID_CLOSE_STDIN, ByteArray(0))) } }
        fun close() { done = true; runCatching { write(A_CLSE, lid, remoteId, ByteArray(0)) }; runCatching { th?.join(1500) } }
    }

    fun close() { runCatching { sock?.close() } }

    // --- protocolo ---

    private class Msg(val cmd: Int, val arg0: Int, val arg1: Int, val payload: ByteArray)

    private fun write(cmd: Int, arg0: Int, arg1: Int, payload: ByteArray) = synchronized(writeLock) {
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
        active = ssl; inp = DataInputStream(ssl.inputStream.buffered()); out = ssl.outputStream
    }
}

/** Subprotocolo shell v2: enmarcado id(1) + longitud(uint32 LE) + datos (AOSP shell_protocol). */
internal object ShellV2Codec {
    fun pack(id: Int, data: ByteArray): ByteArray =
        ByteBuffer.allocate(5 + data.size).order(ByteOrder.LITTLE_ENDIAN)
            .put(id.toByte()).putInt(data.size).put(data).array()

    /** Acumula bytes y emite cada paquete completo; un paquete puede repartirse entre varios feeds. */
    class Parser {
        private var acc = ByteArray(0)
        fun feed(chunk: ByteArray, emit: (id: Int, data: ByteArray) -> Unit) {
            acc += chunk
            var off = 0
            while (acc.size - off >= 5) {
                val id = acc[off].toInt() and 0xff
                val len = ByteBuffer.wrap(acc, off + 1, 4).order(ByteOrder.LITTLE_ENDIAN).int
                if (len < 0 || acc.size - off - 5 < len) break
                emit(id, acc.copyOfRange(off + 5, off + 5 + len)); off += 5 + len
            }
            if (off > 0) acc = acc.copyOfRange(off, acc.size)
        }
    }
}
