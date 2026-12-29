package com.frtune.toolkit.tools

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.frtune.toolkit.ui.io
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

object NetTools {
    val COMMON = listOf(21, 22, 23, 25, 53, 80, 81, 110, 111, 135, 139, 143, 443, 445, 465, 554, 587, 631, 993, 995, 1080, 1433, 1521, 1883, 1900, 2049, 2375, 3000, 3306, 3389, 5000, 5060, 5432, 5555, 5672, 5900, 6379, 8000, 8008, 8009, 8080, 8081, 8443, 8883, 8888, 9000, 9090, 9100, 9200, 27017, 32400)
    private val NAMES = mapOf(21 to "FTP", 22 to "SSH", 23 to "Telnet", 25 to "SMTP", 53 to "DNS", 80 to "HTTP", 110 to "POP3", 139 to "NetBIOS", 143 to "IMAP", 443 to "HTTPS", 445 to "SMB", 554 to "RTSP", 631 to "Impresora", 1883 to "MQTT", 3306 to "MySQL", 3389 to "Escritorio remoto", 5432 to "PostgreSQL", 5555 to "ADB", 5900 to "VNC", 6379 to "Redis", 8009 to "Chromecast", 8080 to "HTTP", 9100 to "Impresora", 27017 to "MongoDB", 32400 to "Plex")
    fun name(p: Int) = NAMES[p] ?: ""

    fun parsePorts(s: String): List<Int> = if (s.isBlank()) COMMON else s.split(',').flatMap { x -> val r = x.trim().split('-').map { it.trim().toIntOrNull() ?: throw IllegalArgumentException("Puerto no válido: $x") }; if (r.size == 2) (r[0]..r[1]).toList() else listOf(r[0]) }
        .also { require(it.isNotEmpty() && it.all { p -> p in 1..65535 }) { "Los puertos van de 1 a 65535" } }.distinct()

    fun host(h: String): String { val x = h.trim(); require(Regex("[A-Za-z0-9._:-]+").matches(x) && !x.startsWith("-")) { "Host no válido" }; return x }

    suspend fun ports(h: String, ports: List<Int>, onFound: (Int) -> Unit) = coroutineScope {
        val a = io { InetAddress.getByName(host(h)) }; val gate = Semaphore(64)
        ports.map { p -> async { gate.withPermit { if (io { open(a, p, 900) }) onFound(p) } } }.awaitAll(); Unit
    }

    private fun open(a: InetAddress, p: Int, t: Int) = runCatching { Socket().use { it.connect(InetSocketAddress(a, p), t) }; true }.getOrDefault(false)

    class Device(val ip: String, val name: String?)
    suspend fun lan(c: Context, onFound: (Device) -> Unit) = coroutineScope {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        val la = cm.getLinkProperties(cm.activeNetwork)?.linkAddresses?.firstOrNull { it.address is Inet4Address && it.address.isSiteLocalAddress } ?: throw IllegalStateException("Conéctate a una red Wi‑Fi o Ethernet")
        // Como máximo un /24 alrededor de la dirección propia
        val len = la.prefixLength.coerceAtLeast(24); val b = la.address.address
        val ip = b.fold(0) { acc, x -> (acc shl 8) or (x.toInt() and 0xFF) }; val net = ip and (-1 shl (32 - len)); val gate = Semaphore(48)
        (1 until (1 shl (32 - len)) - 1).map { i ->
            async { gate.withPermit {
                val v = net + i; val a = InetAddress.getByAddress(byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte()))
                val d = io { if (a.isReachable(700) || refused(a, 80) || refused(a, 445)) Device(a.hostAddress!!, a.canonicalHostName.takeIf { it != a.hostAddress }) else null }
                if (d != null) onFound(d)
            } }
        }.awaitAll(); Unit
    }

    /** Un rechazo inmediato también demuestra que el equipo existe. */
    private fun refused(a: InetAddress, p: Int) = try { Socket().use { it.connect(InetSocketAddress(a, p), 500) }; true } catch (e: java.net.ConnectException) { e.message?.contains("ECONNREFUSED") == true } catch (e: Exception) { false }

    fun whois(h: String): String {
        fun q(s: String, x: String) = Socket().use { k -> k.connect(InetSocketAddress(s, 43), 8000); k.soTimeout = 10_000; k.getOutputStream().write("$x\r\n".toByteArray()); k.getInputStream().bufferedReader().readText() }
        val d = host(h); val r = q("whois.iana.org", d)
        val ref = Regex("""(?im)^refer:\s*(\S+)""").find(r)?.groupValues?.get(1) ?: return r
        return q(ref, d)
    }

    fun info(c: Context): List<Pair<String, String>> {
        val cm = c.getSystemService(ConnectivityManager::class.java); val n = cm.activeNetwork ?: return listOf("Estado" to "Sin conexión")
        val lp = cm.getLinkProperties(n); val nc = cm.getNetworkCapabilities(n); val out = ArrayList<Pair<String, String>>()
        out += "Tipo" to listOfNotNull("VPN".takeIf { nc?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }, "Wi‑Fi".takeIf { nc?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }, "Móvil".takeIf { nc?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true }, "Ethernet".takeIf { nc?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true }).joinToString(" + ")
        out += "Interfaz" to (lp?.interfaceName ?: "–"); out += "Direcciones" to lp?.linkAddresses.orEmpty().joinToString("\n"); out += "DNS" to lp?.dnsServers.orEmpty().joinToString("\n") { it.hostAddress ?: "" }
        lp?.routes?.firstOrNull { it.isDefaultRoute && it.gateway != null }?.let { out += "Puerta de enlace" to it.gateway!!.hostAddress!! }
        if (android.os.Build.VERSION.SDK_INT >= 28) out += "DNS privado" to (if (lp?.isPrivateDnsActive == true) lp.privateDnsServerName ?: "Automático" else "No")
        nc?.let { out += "Velocidad estimada" to "↓ ${it.linkDownstreamBandwidthKbps / 1000} Mbps · ↑ ${it.linkUpstreamBandwidthKbps / 1000} Mbps"; out += "Medida" to if (it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) "No" else "Sí" }
        @Suppress("DEPRECATION") runCatching { c.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java).connectionInfo }.getOrNull()?.takeIf { it.networkId != -1 || it.rssi > -127 }?.let { out += "Señal Wi‑Fi" to "${it.rssi} dBm · ${it.linkSpeed} Mbps · ${it.frequency} MHz" }
        return out
    }
}
