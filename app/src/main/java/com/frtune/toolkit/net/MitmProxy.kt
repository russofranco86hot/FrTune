package com.frtune.toolkit.net

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Proxy de interceptación TLS, dentro de la app. El motor VPN le entrega las conexiones 443 que se
 * quieren descifrar; aquí se termina el TLS del lado de la app con una hoja firmada por la CA de
 * FrTune, se abre el TLS real contra el servidor y se copia el texto en claro a la conexión para
 * verlo en las pestañas HTTP y Datos. El tráfico del servidor se valida con la confianza normal.
 */
class MitmProxy(
    private val protect: (Socket) -> Boolean,
    private val upstreamFactory: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
) {
    class Target(val host: String, val ip: String, val port: Int, val conn: Conn)

    private val pending = ConcurrentHashMap<Int, Target>()
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "frtune-mitm").apply { isDaemon = true } }
    private val serverCtx = MitmCerts.serverContext()
    private var server: ServerSocket? = null
    @Volatile private var running = false

    val port: Int get() = server?.localPort ?: -1

    fun start(): Int {
        val s = ServerSocket(); s.reuseAddress = true; s.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        server = s; running = true
        Thread({ acceptLoop(s) }, "frtune-mitm-accept").apply { isDaemon = true }.start()
        return s.localPort
    }

    fun stop() { running = false; runCatching { server?.close() }; pending.clear(); pool.shutdownNow() }

    /** El motor avisa, al redirigir una conexión, de a qué puerto local llegará y cuál es su destino real. */
    fun register(localPort: Int, host: String, ip: String, dstPort: Int, conn: Conn) { pending[localPort] = Target(host, ip, dstPort, conn) }

    private fun acceptLoop(s: ServerSocket) {
        while (running) {
            val client = try { s.accept() } catch (e: Exception) { if (running) continue else break }
            pool.execute { handle(client) }
        }
    }

    private fun handle(client: Socket) {
        // El motor registra el destino justo tras conectar; puede llegar una fracción después del accept.
        var t = pending.remove(client.port)
        var tries = 0
        while (t == null && tries++ < 40) { Thread.sleep(25); t = pending.remove(client.port) }
        if (t == null) { runCatching { client.close() }; return }
        var appTls: SSLSocket? = null
        var up: SSLSocket? = null
        try {
            // Lado app: presentamos la hoja del dominio (SNI o, si falta, el host de destino).
            MitmCerts.fallbackHost.set(t.host)
            appTls = serverCtx.socketFactory.createSocket(client, t.host, t.port, true) as SSLSocket
            appTls.useClientMode = false
            appTls.startHandshake()

            // Lado servidor: TLS real, validado con la confianza del sistema. El socket va protegido
            // para no volver a entrar por la VPN.
            val raw = Socket()
            if (!protect(raw)) throw java.io.IOException("no se pudo proteger el socket")
            raw.connect(InetSocketAddress(InetAddress.getByName(t.ip), t.port), 15000)
            up = upstreamFactory.createSocket(raw, t.host, t.port, true) as SSLSocket
            up.sslParameters = (up.sslParameters).apply { serverNames = listOf(SNIHostName(t.host)) }
            up.startHandshake()

            t.conn.l7 = "HTTPS"
            relay(appTls, up, t.conn)
        } catch (e: Exception) {
            t.conn.info = t.conn.info ?: "TLS no descifrado: ${e.message?.take(80)}"
            runCatching { appTls?.close() }; runCatching { up?.close() }; runCatching { client.close() }
        } finally { MitmCerts.fallbackHost.remove() }
    }

    private fun relay(app: SSLSocket, server: SSLSocket, conn: Conn) {
        val a = app.inputStream; val b = server.outputStream
        val c = server.inputStream; val d = app.outputStream
        val up = Thread { copy(a, b, true, conn) { runCatching { server.close() }; runCatching { app.close() } } }
        up.isDaemon = true; up.start()
        copy(c, d, false, conn) { runCatching { app.close() }; runCatching { server.close() } }
        runCatching { up.join(500) }
    }

    private inline fun copy(src: java.io.InputStream, dst: java.io.OutputStream, sent: Boolean, conn: Conn, onEnd: () -> Unit) {
        val buf = ByteArray(32 * 1024); var first = sent
        try {
            while (true) {
                val n = src.read(buf); if (n < 0) break
                dst.write(buf, 0, n); dst.flush()
                val now = System.currentTimeMillis()
                if (sent) { conn.sent += n; conn.sentPkts++ } else { conn.received += n; conn.recvPkts++ }
                conn.last = now
                val stored = conn.addPayload(sent, buf, 0, n, now)
                if (stored > 0) CaptureStore.stored(conn, stored)
                if (first) { first = false; runCatching { parseInfo(conn, buf, n, sent) } }
            }
        } catch (e: Exception) { /* cerrada */ } finally { onEnd() }
    }

    private fun parseInfo(conn: Conn, buf: ByteArray, n: Int, sent: Boolean) {
        if (!sent) return
        val m = Http.parse(buf.copyOf(n), true).firstOrNull() ?: return
        val host = m.header("Host") ?: conn.host ?: conn.dst
        if (conn.host == null) conn.host = host.substringBefore(':')
        conn.info = "${m.method} https://$host${m.path}"
        conn.l7 = "HTTPS"
    }
}
