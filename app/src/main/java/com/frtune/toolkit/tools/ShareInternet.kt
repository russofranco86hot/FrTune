package com.frtune.toolkit.tools

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.frtune.toolkit.priv.Priv
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

/**
 * Compartir internet SIN root, al estilo NetShare, sin depender de ninguna otra app:
 *  1) Crea una zona Wi‑Fi LOCAL con la API LocalOnlyHotspot (no necesita root ni permiso de tethering).
 *  2) Levanta un PROXY HTTP/HTTPS (CONNECT) en el teléfono que REENVÍA el tráfico de los dispositivos
 *     conectados usando la red de internet del propio teléfono (datos móviles o Wi‑Fi). Como el tráfico
 *     se RE‑ORIGINA en el teléfono, sale con su mismo TTL/IP: es indetectable como tethering, sin root.
 * Los dispositivos se unen a la red local y ponen el proxy (IP:puerto) en su Wi‑Fi. No es transparente
 * (hay que indicar el proxy) pero cubre casi todo el tráfico (HTTPS usa CONNECT).
 */
object ShareInternet {
    val running = MutableStateFlow(false)
    val info = MutableStateFlow("")       // SSID / clave / proxy, multilínea
    val clients = MutableStateFlow(0)
    const val proxyPort = 8282

    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var proxy: ProxyServer? = null

    /** Concede por Shell (Shizuku/ADB/root) los permisos que la zona local necesita, si hay privilegio. */
    fun grantViaShellIfPossible(): String {
        if (!Priv.privileged()) return ""
        val pkg = "com.frtune.toolkit"
        val cmd = buildString {
            append("pm grant $pkg android.permission.ACCESS_FINE_LOCATION 2>&1; ")
            append("pm grant $pkg android.permission.ACCESS_COARSE_LOCATION 2>&1; ")
            if (Build.VERSION.SDK_INT >= 33) append("pm grant $pkg android.permission.NEARBY_WIFI_DEVICES 2>&1; ")
            append("cmd location set-location-enabled true 2>&1; ")
            append("settings put secure location_mode 3 2>&1; ")
            append("echo OK")
        }
        return runCatching { Priv.exec(cmd, 15).out }.getOrDefault("")
    }

    fun start(ctx: Context) {
        if (running.value) return
        val app = ctx.applicationContext
        grantViaShellIfPossible()
        val wm = app.getSystemService(WifiManager::class.java)
        if (wm == null) { info.value = "Este equipo no expone WifiManager."; return }
        if (!wm.isWifiEnabled) { info.value = "Enciende el Wi‑Fi primero (la zona local lo necesita)."; return }
        val handler = Handler(Looper.getMainLooper())
        info.value = "Creando la zona Wi‑Fi local…"
        val cb = object : WifiManager.LocalOnlyHotspotCallback() {
            override fun onStarted(res: WifiManager.LocalOnlyHotspotReservation) {
                reservation = res
                val (ssid, pass) = credentials(res)
                val p = ProxyServer(proxyPort) { internetNetwork(app) }.also { it.onClients = { n -> clients.value = n } }
                val ok = runCatching { p.start() }.isSuccess
                proxy = p
                running.value = true
                info.value = if (ok)
                    "✅ Compartiendo (sin root).\nRed: $ssid\nClave: $pass\nProxy: ${apIpv4()}:$proxyPort\n\nEn cada dispositivo: únete a la red «$ssid», y en los ajustes de ESA Wi‑Fi pon Proxy manual ${apIpv4()} puerto $proxyPort."
                else "La zona local arrancó pero el proxy no pudo abrir el puerto $proxyPort."
            }
            override fun onStopped() { running.value = false; info.value = "Zona local detenida." }
            override fun onFailed(reason: Int) {
                running.value = false
                info.value = "No se pudo crear la zona local (motivo $reason). Revisa: Ubicación ACTIVADA, Wi‑Fi encendido y permiso de ubicación concedido." +
                    if (!Priv.privileged()) " Con Shizuku/ADB activo, FrTune concede el permiso solo." else ""
            }
        }
        try {
            wm.startLocalOnlyHotspot(cb, handler)
        } catch (e: SecurityException) {
            info.value = "Falta el permiso de ubicación para crear la zona local. Concédelo (o activa Shizuku/ADB y FrTune lo concede solo) y reintenta. [${e.message}]"
        } catch (e: Throwable) {
            info.value = "No se pudo iniciar: ${e.message}"
        }
    }

    fun stop() {
        runCatching { proxy?.stop() }; proxy = null
        runCatching { reservation?.close() }; reservation = null
        clients.value = 0
        running.value = false
        info.value = "Compartir detenido."
    }

    /** Credenciales de la zona local (API varía entre versiones de Android). */
    private fun credentials(res: WifiManager.LocalOnlyHotspotReservation): Pair<String, String> = runCatching {
        if (Build.VERSION.SDK_INT >= 30) {
            val c = res.softApConfiguration
            val ssid = if (Build.VERSION.SDK_INT >= 33) c.wifiSsid?.toString()?.trim('"') else @Suppress("DEPRECATION") c.ssid
            (ssid ?: "FrTune") to (c.passphrase ?: "")
        } else {
            @Suppress("DEPRECATION") val c = res.wifiConfiguration
            (@Suppress("DEPRECATION") c?.SSID?.trim('"') ?: "FrTune") to (@Suppress("DEPRECATION") c?.preSharedKey?.trim('"') ?: "")
        }
    }.getOrDefault("FrTune" to "")

    /** IPv4 del teléfono en la interfaz de la zona local (por donde llegan los clientes). */
    private fun apIpv4(): String {
        runCatching {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                val n = nif.name.lowercase()
                if (nif.isLoopback || !nif.isUp) continue
                val apish = n.contains("ap") || n.startsWith("wlan1") || n.contains("softap") || n.contains("swlan") || n.contains("tether")
                if (!apish) continue
                for (a in nif.inetAddresses) if (a is Inet4Address && !a.isLoopbackAddress) return a.hostAddress ?: continue
            }
        }
        return "192.168.49.1"  // predeterminado de LocalOnlyHotspot en Android
    }

    /** Red con acceso a internet (datos móviles o Wi‑Fi), distinta de la zona local, para re‑originar. */
    private fun internetNetwork(ctx: Context): Network? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        cm.activeNetwork?.let { a ->
            val c = cm.getNetworkCapabilities(a)
            if (c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return a
        }
        return cm.allNetworks.firstOrNull { nw ->
            val c = cm.getNetworkCapabilities(nw)
            c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                (c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) || c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
        }
    }
}

/** Proxy HTTP/HTTPS mínimo: CONNECT (túnel TLS) y HTTP absoluto; re‑origina por la red indicada. */
class ProxyServer(private val port: Int, private val upstream: () -> Network?) {
    @Volatile private var alive = false
    private var server: ServerSocket? = null
    private val count = AtomicInteger(0)
    var onClients: (Int) -> Unit = {}

    fun start() {
        val ss = ServerSocket(); ss.reuseAddress = true
        ss.bind(InetSocketAddress("0.0.0.0", port))
        server = ss; alive = true
        Thread {
            while (alive) {
                val c = try { ss.accept() } catch (e: Exception) { break }
                Thread { handle(c) }.apply { isDaemon = true }.start()
            }
        }.apply { isDaemon = true }.start()
    }

    fun stop() { alive = false; runCatching { server?.close() } }

    private fun handle(client: Socket) {
        onClients(count.incrementAndGet())
        try {
            client.soTimeout = 30000
            val cin = client.getInputStream()
            val first = readLine(cin) ?: return
            val parts = first.split(" ")
            if (parts.size < 3) return
            val method = parts[0]; val target = parts[1]; val ver = parts[2]
            val headers = ArrayList<String>()
            while (true) { val h = readLine(cin) ?: break; if (h.isEmpty()) break; headers.add(h) }
            val net = upstream()
            if (method.equals("CONNECT", true)) {
                val idx = target.lastIndexOf(':')
                val host = if (idx > 0) target.substring(0, idx) else target
                val p = if (idx > 0) target.substring(idx + 1).toIntOrNull() ?: 443 else 443
                val up = connect(net, host, p)
                if (up == null) { reply(client, "502 Bad Gateway"); return }
                client.getOutputStream().apply { write("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray()); flush() }
                pipe(client, up)
            } else {
                val uri = runCatching { java.net.URI(target) }.getOrNull()
                val host = uri?.host ?: run { reply(client, "400 Bad Request"); return }
                val p = if (uri.port > 0) uri.port else 80
                val path = (uri.rawPath?.ifEmpty { "/" } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
                val up = connect(net, host, p)
                if (up == null) { reply(client, "502 Bad Gateway"); return }
                val req = StringBuilder("$method $path $ver\r\n")
                var hasHost = false
                for (h in headers) {
                    val low = h.lowercase()
                    if (low.startsWith("proxy-connection")) continue
                    if (low.startsWith("host:")) hasHost = true
                    req.append(h).append("\r\n")
                }
                if (!hasHost) req.append("Host: $host\r\n")
                req.append("\r\n")
                up.getOutputStream().apply { write(req.toString().toByteArray()); flush() }
                pipe(client, up)
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { client.close() }
            onClients(count.decrementAndGet())
        }
    }

    private fun reply(s: Socket, status: String) = runCatching {
        s.getOutputStream().apply { write("HTTP/1.1 $status\r\nConnection: close\r\n\r\n".toByteArray()); flush() }
    }

    private fun connect(net: Network?, host: String, port: Int): Socket? = runCatching {
        val s = if (net != null) net.socketFactory.createSocket() else Socket()
        s.connect(InetSocketAddress(host, port), 12000)
        s.soTimeout = 30000
        s
    }.getOrNull()

    private fun readLine(ins: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = ins.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
            if (sb.length > 16384) return sb.toString()
        }
    }

    private fun pipe(a: Socket, b: Socket) {
        val t = Thread { copy(a.getInputStream(), b.getOutputStream()) }.apply { isDaemon = true }
        t.start()
        copy(b.getInputStream(), a.getOutputStream())
        runCatching { t.join(800) }
        runCatching { a.close() }; runCatching { b.close() }
    }

    private fun copy(i: InputStream, o: OutputStream) {
        val buf = ByteArray(16384)
        try { while (true) { val n = i.read(buf); if (n < 0) break; o.write(buf, 0, n); o.flush() } } catch (_: Throwable) {}
    }
}
