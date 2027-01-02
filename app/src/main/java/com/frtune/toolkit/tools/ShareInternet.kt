package com.frtune.toolkit.tools

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.frtune.toolkit.priv.Priv
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

/**
 * Compartir internet SIN root, replicando cómo lo hace NetShare (kha.prog.mikrotik), sin depender de
 * ninguna otra app:
 *  1) Crea un grupo Wi‑Fi DIRECT (WifiP2pManager.createGroup) con SSID "DIRECT-GO-FrTune". El dueño
 *     del grupo (este teléfono) queda SIEMPRE en 192.168.49.1. Wi‑Fi Direct CONVIVE con la Wi‑Fi a la
 *     que estás conectado (datos o Wi‑Fi de hotel/crucero) → puedes compartir esa misma conexión.
 *     Si Wi‑Fi Direct falla, cae a LocalOnlyHotspot.
 *  2) Levanta un proxy HTTP (8282) y un proxy SOCKS5 (8181) que RE‑ORIGINAN el tráfico de los
 *     dispositivos conectados por la red con internet del propio teléfono (ConnectivityManager +
 *     Network.socketFactory). Como el tráfico se re‑origina aquí, sale con el MISMO TTL/IP del
 *     teléfono: indetectable como tethering, sin root.
 * Los dispositivos se unen a la red y ponen el proxy (192.168.49.1 : 8282 HTTP, u 8181 SOCKS5) en los
 * ajustes de esa Wi‑Fi. (NetShare, además, trae un VpnService que hace esto transparente cuando la app
 * también está en el cliente; eso es un añadido futuro.)
 */
object ShareInternet {
    val running = MutableStateFlow(false)
    val info = MutableStateFlow("")       // SSID / clave / proxy, multilínea
    val clients = MutableStateFlow(0)
    const val httpPort = 8282
    const val socksPort = 8181
    const val goAddress = "192.168.49.1"  // IP fija del dueño de grupo Wi‑Fi Direct en Android

    private var p2p: WifiP2pManager? = null
    private var channel: WifiP2pManager.Channel? = null
    private var groupCreated = false
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var http: ProxyServer? = null
    private var socks: Socks5Server? = null
    private var desiredName = "FrTune"
    private var desiredPass = "frtune12345"

    /** Concede por Shell (Shizuku/ADB/root) los permisos que Wi‑Fi Direct necesita, si hay privilegio. */
    fun grantViaShellIfPossible(): String {
        if (!Priv.privileged()) return ""
        val pkg = "com.frtune.toolkit"
        val cmd = buildString {
            append("pm grant $pkg android.permission.ACCESS_FINE_LOCATION 2>&1; ")
            append("pm grant $pkg android.permission.ACCESS_COARSE_LOCATION 2>&1; ")
            if (Build.VERSION.SDK_INT >= 33) append("pm grant $pkg android.permission.NEARBY_WIFI_DEVICES 2>&1; ")
            append("cmd location set-location-enabled true 2>&1; ")
            append("settings put secure location_mode 3 2>&1; echo OK")
        }
        return runCatching { Priv.exec(cmd, 15).out }.getOrDefault("")
    }

    /**
     * @param name  nombre de red elegido (se le antepone "DIRECT-GO-", requisito de Wi‑Fi Direct).
     * @param pass  clave elegida (8..63 caracteres); si no cumple, se usa una por defecto.
     */
    fun start(ctx: Context, name: String = "FrTune", pass: String = "frtune12345") {
        if (running.value) return
        val app = ctx.applicationContext
        desiredName = name.trim().ifBlank { "FrTune" }
        desiredPass = if (pass.length in 8..63) pass else "frtune12345"
        grantViaShellIfPossible()
        val wm = app.getSystemService(WifiManager::class.java)
        if (wm != null && !wm.isWifiEnabled) { info.value = "Enciende el Wi‑Fi primero."; return }
        info.value = "Creando red Wi‑Fi Direct…"
        if (Build.VERSION.SDK_INT >= 29) startWifiDirect(app) else startLocalOnly(app)
    }

    private fun fullSsid(): String {
        val clean = desiredName.replace(Regex("[^A-Za-z0-9_-]"), "")
        return "DIRECT-GO-" + clean.ifBlank { "FrTune" }
    }

    // ---- Wi‑Fi Direct (como NetShare): convive con la Wi‑Fi STA ----
    private fun startWifiDirect(app: Context) {
        val mgr = app.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
        if (mgr == null) { startLocalOnly(app); return }
        p2p = mgr
        val ch = runCatching { mgr.initialize(app, Looper.getMainLooper(), null) }.getOrNull()
        if (ch == null) { startLocalOnly(app); return }
        channel = ch
        val cfg = runCatching {
            WifiP2pConfig.Builder()
                .setNetworkName(fullSsid())                          // Wi‑Fi Direct exige prefijo "DIRECT-"
                .setPassphrase(desiredPass)                          // 8..63 caracteres
                .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_AUTO)
                .build()
        }.getOrNull()
        tryCreateGroup(app, mgr, ch, cfg, 0)
    }

    /**
     * Estilo NetShare: crea el grupo y SONDEA la info del grupo; reintenta varias veces (createGroup
     * puede dar BUSY si ya se está formando, se ignora). Si tras los intentos no hay grupo como dueño
     * con SSID+clave, recién ahí cae a la zona local.
     */
    private fun tryCreateGroup(app: Context, mgr: WifiP2pManager, ch: WifiP2pManager.Channel, cfg: WifiP2pConfig?, attempt: Int) {
        if (attempt >= 8) {
            info.value = "Wi‑Fi Direct no formó el grupo en este equipo. Uso zona local: en ese modo Android NO permite elegir nombre ni clave y la IP puede variar."
            startLocalOnly(app); return
        }
        // Intentos 0‑1: con tu nombre/clave. Si no forma (Samsung suele rechazar config propia),
        // intentos 2+: SIN config (Wi‑Fi Direct igual, nombre DIRECT‑… del sistema).
        val useCfg = attempt < 2 && cfg != null
        try {
            val l = object : WifiP2pManager.ActionListener {
                override fun onSuccess() {}
                override fun onFailure(reason: Int) {}
            }
            if (useCfg) mgr.createGroup(ch, cfg!!, l) else mgr.createGroup(ch, l)
        } catch (e: SecurityException) {
            info.value = "Falta el permiso «dispositivos Wi‑Fi cercanos» (o ubicación) para Wi‑Fi Direct. Concédelo (o activa Shizuku/ADB) y reintenta. [${e.message}]"
            return
        } catch (_: Throwable) {}
        Handler(Looper.getMainLooper()).postDelayed({
            val ok = runCatching {
                mgr.requestGroupInfo(ch) { g ->
                    if (g != null && g.isGroupOwner) {
                        // Grupo formado: aceptar aunque el sistema oculte la clave.
                        groupCreated = true
                        val ssid = g.networkName?.takeIf { it.isNotBlank() } ?: fullSsid()
                        val pass = g.passphrase?.takeIf { it.isNotBlank() }
                            ?: if (useCfg) desiredPass else "(mira la clave en Ajustes → Wi‑Fi Direct)"
                        startProxies(app, ssid, pass, "Wi‑Fi Direct")
                    } else {
                        tryCreateGroup(app, mgr, ch, cfg, attempt + 1)
                    }
                }
            }.isSuccess
            if (!ok) tryCreateGroup(app, mgr, ch, cfg, attempt + 1)
        }, 1500)
    }

    // ---- Respaldo: LocalOnlyHotspot (puede cortar la Wi‑Fi STA en algunos equipos) ----
    private fun startLocalOnly(app: Context) {
        val wm = app.getSystemService(WifiManager::class.java) ?: run { info.value = "Sin WifiManager."; return }
        val cb = object : WifiManager.LocalOnlyHotspotCallback() {
            override fun onStarted(res: WifiManager.LocalOnlyHotspotReservation) {
                reservation = res
                val (ssid, pass) = localCredentials(res)
                startProxies(app, ssid, pass, "zona local (LocalOnlyHotspot)")
            }
            override fun onStopped() { stop(app) }
            override fun onFailed(reason: Int) {
                info.value = "No se pudo crear la red (motivo $reason). Revisa: Ubicación ACTIVADA, Wi‑Fi encendido y permiso de ubicación." +
                    if (!Priv.privileged()) " Con Shizuku/ADB, FrTune concede el permiso solo." else ""
            }
        }
        try { wm.startLocalOnlyHotspot(cb, Handler(Looper.getMainLooper())) }
        catch (e: SecurityException) { info.value = "Falta permiso de ubicación para la zona local. [${e.message}]" }
        catch (e: Throwable) { info.value = "No se pudo iniciar: ${e.message}" }
    }

    private fun startProxies(app: Context, ssid: String, pass: String, via: String) {
        val net = { internetNetwork(app) }
        val h = ProxyServer(httpPort, net).also { it.onClients = { updateClients() } }
        val s = Socks5Server(socksPort, net).also { it.onClients = { updateClients() } }
        val okH = runCatching { h.start() }.isSuccess
        val okS = runCatching { s.start() }.isSuccess
        http = h; socks = s
        ShareStats.reset(); ShareStats.startTicker()
        running.value = true
        ShareHostService.start(app)   // notificación persistente + mantener vivo
        val host = hostAddress(via)
        info.value = buildString {
            append("✅ Compartiendo por $via (sin root).\n")
            append("Red: $ssid\nClave: $pass\n")
            if (okH) append("Proxy HTTP: $host:$httpPort\n")
            if (okS) append("Proxy SOCKS5: $host:$socksPort\n")
            append("\nEn cada dispositivo: únete a «$ssid» y en los ajustes de ESA Wi‑Fi pon Proxy manual ")
            append("$host puerto $httpPort (o SOCKS5 $host:$socksPort).")
        }
    }

    fun stop(ctx: Context) {
        ShareStats.stopTicker()
        ShareHostService.stopService(ctx)   // quita la notificación/servicio (sin recursión)
        runCatching { http?.stop() }; http = null
        runCatching { socks?.stop() }; socks = null
        if (groupCreated) runCatching { channel?.let { p2p?.removeGroup(it, null) } }
        groupCreated = false
        runCatching { reservation?.close() }; reservation = null
        clients.value = 0
        running.value = false
        info.value = "Compartir detenido."
    }

    private fun updateClients() {
        clients.value = (http?.clientCount() ?: 0) + (socks?.clientCount() ?: 0)
    }

    private fun hostAddress(via: String): String =
        if (via.startsWith("Wi")) goAddress else apIpv4()

    private fun localCredentials(res: WifiManager.LocalOnlyHotspotReservation): Pair<String, String> = runCatching {
        if (Build.VERSION.SDK_INT >= 30) {
            val c = res.softApConfiguration
            val ssid = if (Build.VERSION.SDK_INT >= 33) c.wifiSsid?.toString()?.trim('"') else @Suppress("DEPRECATION") c.ssid
            (ssid ?: "FrTune") to (c.passphrase ?: "")
        } else {
            @Suppress("DEPRECATION") val c = res.wifiConfiguration
            (@Suppress("DEPRECATION") c?.SSID?.trim('"') ?: "FrTune") to (@Suppress("DEPRECATION") c?.preSharedKey?.trim('"') ?: "")
        }
    }.getOrDefault("FrTune" to "")

    /** IPv4 del teléfono en la interfaz de la zona local (respaldo). */
    private fun apIpv4(): String {
        runCatching {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                val n = nif.name.lowercase()
                if (nif.isLoopback || !nif.isUp) continue
                if (!(n.contains("ap") || n.startsWith("wlan1") || n.contains("softap") || n.contains("swlan") || n.contains("p2p"))) continue
                for (a in nif.inetAddresses) if (a is Inet4Address && !a.isLoopbackAddress) return a.hostAddress ?: continue
            }
        }
        return goAddress
    }

    /** Red con internet (datos móviles o Wi‑Fi STA), distinta del grupo local, para re‑originar. */
    private fun internetNetwork(ctx: Context): Network? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        cm.activeNetwork?.let { a ->
            val c = cm.getNetworkCapabilities(a)
            if (c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                !c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI_AWARE)) return a
        }
        return cm.allNetworks.firstOrNull { nw ->
            val c = cm.getNetworkCapabilities(nw)
            c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                (c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) || c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
        }
    }
}

// ================= Ayudas de red compartidas =================

internal fun originSocket(net: Network?, host: String, port: Int): Socket? = runCatching {
    val s = if (net != null) net.socketFactory.createSocket() else Socket()
    s.connect(InetSocketAddress(host, port), 12000)
    s.soTimeout = 30000
    s
}.getOrNull()

internal fun pipeSockets(a: Socket, b: Socket) {
    val t = Thread { copyStream(a.getInputStream(), b.getOutputStream()) }.apply { isDaemon = true }
    t.start()
    copyStream(b.getInputStream(), a.getOutputStream())
    runCatching { t.join(800) }
    runCatching { a.close() }; runCatching { b.close() }
}

internal fun copyStream(i: InputStream, o: OutputStream) {
    val buf = ByteArray(16384)
    try { while (true) { val n = i.read(buf); if (n < 0) break; o.write(buf, 0, n); o.flush() } } catch (_: Throwable) {}
}

internal fun readFully(ins: InputStream, buf: ByteArray) {
    var off = 0
    while (off < buf.size) { val n = ins.read(buf, off, buf.size - off); if (n < 0) throw java.io.EOFException(); off += n }
}

internal fun copyCounted(i: InputStream, o: OutputStream, onN: (Int) -> Unit) {
    val buf = ByteArray(16384)
    try { while (true) { val n = i.read(buf); if (n < 0) break; o.write(buf, 0, n); o.flush(); onN(n) } } catch (_: Throwable) {}
}

internal fun pipeCounted(client: Socket, up: Socket, ip: String) {
    val t = Thread { copyCounted(client.getInputStream(), up.getOutputStream()) { ShareStats.addUp(ip, it) } }.apply { isDaemon = true }
    t.start()
    copyCounted(up.getInputStream(), client.getOutputStream()) { ShareStats.addDown(ip, it) }
    runCatching { t.join(800) }
    runCatching { client.close() }; runCatching { up.close() }
}

/** Contabilidad por dispositivo (IP en la subred del grupo): consumo, conexiones, servicios y límite. */
object ShareStats {
    class Dev(val ip: String) {
        @Volatile var up = 0L
        @Volatile var down = 0L
        val conns = java.util.concurrent.atomic.AtomicInteger(0)
        val services = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
        @Volatile var overLimit = false
        val total get() = up + down
    }

    private val map = java.util.concurrent.ConcurrentHashMap<String, Dev>()
    val devices = MutableStateFlow<List<Snapshot>>(emptyList())
    @Volatile var limitBytes = 0L   // 0 = sin límite (por dispositivo, subida+bajada)
    private var ticker: Thread? = null

    class Snapshot(val ip: String, val up: Long, val down: Long, val conns: Int, val services: List<String>, val overLimit: Boolean)

    /** Registra una conexión nueva. Devuelve false si el dispositivo superó su límite (hay que rechazarla). */
    fun onOpen(ip: String, host: String): Boolean {
        val d = map.getOrPut(ip) { Dev(ip) }
        serviceOf(host)?.let { if (d.services.size < 12) d.services.add(it) }
        if (limitBytes > 0 && d.total >= limitBytes) { d.overLimit = true; return false }
        d.conns.incrementAndGet()
        return true
    }

    fun onClose(ip: String) { map[ip]?.conns?.decrementAndGet() }
    fun addUp(ip: String, n: Int) { map[ip]?.let { it.up += n; markLimit(it) } }
    fun addDown(ip: String, n: Int) { map[ip]?.let { it.down += n; markLimit(it) } }
    private fun markLimit(d: Dev) { if (limitBytes > 0 && d.total >= limitBytes) d.overLimit = true }

    fun reset() { map.clear(); publish() }

    fun startTicker() {
        if (ticker != null) return
        ticker = Thread {
            try { while (!Thread.interrupted()) { publish(); Thread.sleep(1000) } } catch (_: Throwable) {}
        }.apply { isDaemon = true; start() }
    }
    fun stopTicker() { ticker?.interrupt(); ticker = null }

    private fun publish() {
        devices.value = map.values
            .map { Snapshot(it.ip, it.up, it.down, it.conns.get(), it.services.toList(), it.overLimit) }
            .sortedByDescending { it.up + it.down }
    }

    /** Adivina el servicio/app por el dominio de destino (lo único que el anfitrión puede saber). */
    private fun serviceOf(host: String): String? {
        val h = host.lowercase()
        val hit = listOf(
            "whatsapp" to "WhatsApp", "wa.me" to "WhatsApp",
            "google" to "Google", "gmail" to "Gmail", "gstatic" to "Google", "ggpht" to "Google",
            "youtube" to "YouTube", "ytimg" to "YouTube", "googlevideo" to "YouTube",
            "instagram" to "Instagram", "cdninstagram" to "Instagram",
            "facebook" to "Facebook", "fbcdn" to "Facebook", "fbsbx" to "Facebook",
            "tiktok" to "TikTok", "tiktokcdn" to "TikTok", "musical" to "TikTok",
            "telegram" to "Telegram", "t.me" to "Telegram",
            "spotify" to "Spotify", "netflix" to "Netflix", "nflx" to "Netflix",
            "apple" to "Apple", "icloud" to "Apple", "microsoft" to "Microsoft",
            "twitter" to "X/Twitter", "twimg" to "X/Twitter", "x.com" to "X/Twitter",
            "whatsapp.net" to "WhatsApp", "snapchat" to "Snapchat",
        ).firstOrNull { h.contains(it.first) }
        return hit?.second ?: host.substringBefore(':').takeIf { it.isNotBlank() && it.any { c -> c.isLetter() } }
    }
}

/** Proxy HTTP/HTTPS mínimo: CONNECT (túnel TLS) y HTTP absoluto; re‑origina por la red indicada. */
class ProxyServer(private val port: Int, private val upstream: () -> Network?) {
    @Volatile private var alive = false
    private var server: ServerSocket? = null
    private val count = AtomicInteger(0)
    var onClients: () -> Unit = {}
    fun clientCount() = count.get()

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
        count.incrementAndGet(); onClients()
        val ip = client.inetAddress?.hostAddress ?: "?"
        var opened = false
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
                if (!ShareStats.onOpen(ip, host)) { reply(client, "503 Limite de datos alcanzado"); return }
                opened = true
                val up = originSocket(net, host, p) ?: run { reply(client, "502 Bad Gateway"); return }
                client.getOutputStream().apply { write("HTTP/1.1 200 Connection established\r\n\r\n".toByteArray()); flush() }
                pipeCounted(client, up, ip)
            } else {
                val uri = runCatching { java.net.URI(target) }.getOrNull()
                val host = uri?.host ?: run { reply(client, "400 Bad Request"); return }
                val p = if (uri.port > 0) uri.port else 80
                if (!ShareStats.onOpen(ip, host)) { reply(client, "503 Limite de datos alcanzado"); return }
                opened = true
                val path = (uri.rawPath?.ifEmpty { "/" } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
                val up = originSocket(net, host, p) ?: run { reply(client, "502 Bad Gateway"); return }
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
                pipeCounted(client, up, ip)
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { client.close() }
            if (opened) ShareStats.onClose(ip)
            count.decrementAndGet(); onClients()
        }
    }

    private fun reply(s: Socket, status: String) = runCatching {
        s.getOutputStream().apply { write("HTTP/1.1 $status\r\nConnection: close\r\n\r\n".toByteArray()); flush() }
    }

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
}

/** Proxy SOCKS5 mínimo (sin auth), comando CONNECT; re‑origina por la red indicada. */
class Socks5Server(private val port: Int, private val upstream: () -> Network?) {
    @Volatile private var alive = false
    private var server: ServerSocket? = null
    private val count = AtomicInteger(0)
    var onClients: () -> Unit = {}
    fun clientCount() = count.get()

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
        count.incrementAndGet(); onClients()
        val ip = client.inetAddress?.hostAddress ?: "?"
        var opened = false
        try {
            client.soTimeout = 30000
            val ins = client.getInputStream()
            val out = client.getOutputStream()
            if (ins.read() != 0x05) return                 // VER
            val nm = ins.read(); if (nm <= 0) return
            readFully(ins, ByteArray(nm))                  // métodos ofrecidos (ignorados)
            out.write(byteArrayOf(0x05, 0x00)); out.flush() // sin autenticación
            if (ins.read() != 0x05) return                 // VER
            val cmd = ins.read(); ins.read()               // CMD, RSV
            val atyp = ins.read()
            val host = when (atyp) {
                0x01 -> { val a = ByteArray(4); readFully(ins, a); InetAddress.getByAddress(a).hostAddress }
                0x03 -> { val l = ins.read(); val a = ByteArray(l); readFully(ins, a); String(a) }
                0x04 -> { val a = ByteArray(16); readFully(ins, a); InetAddress.getByAddress(a).hostAddress }
                else -> { fail(out, 0x08); return }
            } ?: run { fail(out, 0x08); return }
            val hi = ins.read(); val lo = ins.read(); val p = (hi shl 8) or lo
            if (!ShareStats.onOpen(ip, host)) { fail(out, 0x02); return }  // límite: no permitido
            opened = true
            when (cmd) {
                0x01 -> {   // CONNECT (TCP)
                    val up = originSocket(upstream(), host, p) ?: run { fail(out, 0x05); return }
                    out.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0)); out.flush() // OK, BND 0.0.0.0:0
                    pipeCounted(client, up, ip)
                }
                0x03 -> udpAssociate(out, ins, ip)   // UDP ASSOCIATE (DNS, QUIC, llamadas…)
                else -> { fail(out, 0x07); return }
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { client.close() }
            if (opened) ShareStats.onClose(ip)
            count.decrementAndGet(); onClients()
        }
    }

    private fun fail(out: OutputStream, code: Int) = runCatching {
        out.write(byteArrayOf(0x05, code.toByte(), 0x00, 0x01, 0, 0, 0, 0, 0, 0)); out.flush()
    }

    /**
     * SOCKS5 UDP ASSOCIATE: abre un relay UDP en la interfaz del grupo, reenvía los datagramas del
     * cliente (con cabecera SOCKS5) al destino por la red con internet (re‑origen) y devuelve las
     * respuestas. Necesario para DNS/QUIC/llamadas con tun2socks (udp: 'udp'). Vive mientras el
     * control TCP siga abierto.
     */
    private fun udpAssociate(out: OutputStream, ins: InputStream, ip: String) {
        val net = upstream()
        val relay = java.net.DatagramSocket(0)        // recibe datagramas del cliente (tun2socks)
        val upSock = java.net.DatagramSocket()        // envía al destino, re‑originado por la red
        runCatching { net?.bindSocket(upSock) }
        val clientAddr = java.util.concurrent.atomic.AtomicReference<InetSocketAddress?>(null)
        // Respuesta: BND = IP del anfitrión en el grupo + puerto del relay
        val bnd = runCatching { InetAddress.getByName(ShareInternet.goAddress).address }.getOrDefault(byteArrayOf(0, 0, 0, 0))
        val rp = relay.localPort
        out.write(byteArrayOf(0x05, 0x00, 0x00, 0x01) + bnd + byteArrayOf((rp ushr 8).toByte(), rp.toByte())); out.flush()

        val tUp = Thread {
            val buf = ByteArray(65535)
            while (!Thread.interrupted()) {
                val pkt = java.net.DatagramPacket(buf, buf.size)
                try { relay.receive(pkt) } catch (_: Throwable) { break }
                clientAddr.set(InetSocketAddress(pkt.address, pkt.port))
                val d = pkt.data; val len = pkt.length
                if (len < 10 || d[2].toInt() != 0) continue      // sin fragmentación
                var i = 3; val atyp = d[i++].toInt() and 0xff
                val dhost = try {
                    when (atyp) {
                        1 -> InetAddress.getByAddress(d.copyOfRange(i, i + 4)).also { i += 4 }
                        3 -> { val l = d[i++].toInt() and 0xff; InetAddress.getByName(String(d, i, l)).also { i += l } }
                        4 -> InetAddress.getByAddress(d.copyOfRange(i, i + 16)).also { i += 16 }
                        else -> continue
                    }
                } catch (_: Throwable) { continue }
                val dport = ((d[i].toInt() and 0xff) shl 8) or (d[i + 1].toInt() and 0xff); i += 2
                val payLen = len - i
                if (payLen <= 0) continue
                ShareStats.addUp(ip, payLen)
                runCatching { upSock.send(java.net.DatagramPacket(d, i, payLen, dhost, dport)) }
            }
        }.apply { isDaemon = true }
        val tDown = Thread {
            val buf = ByteArray(65535)
            while (!Thread.interrupted()) {
                val pkt = java.net.DatagramPacket(buf, buf.size)
                try { upSock.receive(pkt) } catch (_: Throwable) { break }
                val ca = clientAddr.get() ?: continue
                val addr = pkt.address.address
                val atyp = if (addr.size == 4) 0x01 else 0x04
                val header = byteArrayOf(0, 0, 0, atyp.toByte()) + addr +
                    byteArrayOf((pkt.port ushr 8).toByte(), pkt.port.toByte())
                val body = header + pkt.data.copyOfRange(0, pkt.length)
                ShareStats.addDown(ip, pkt.length)
                runCatching { relay.send(java.net.DatagramPacket(body, body.size, ca.address, ca.port)) }
            }
        }.apply { isDaemon = true }
        tUp.start(); tDown.start()
        try { val b = ByteArray(256); while (ins.read(b) >= 0) {} } catch (_: Throwable) {}  // espera cierre del control
        tUp.interrupt(); tDown.interrupt()
        runCatching { relay.close() }; runCatching { upSock.close() }
    }
}
