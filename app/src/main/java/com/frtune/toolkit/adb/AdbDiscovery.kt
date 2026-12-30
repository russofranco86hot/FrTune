package com.frtune.toolkit.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket

/**
 * Descubre por mDNS los extremos ADB en la red local, para no teclear IP/puerto:
 *  - `_adb-tls-pairing._tcp`  → extremo de vinculación (Android 11+).
 *  - `_adb-tls-connect._tcp`  → extremo de depuración (conexión tras emparejar).
 * Best-effort: si el router/red no propaga mDNS, siempre queda la entrada manual.
 */
class AdbDiscovery(
    ctx: Context,
    private val serviceType: String,
    private val onChange: (List<Found>) -> Unit,
) {
    data class Found(val name: String, val host: String, val port: Int)

    private val app = ctx.applicationContext
    private val nsd = app.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val lock = (app.getSystemService(Context.WIFI_SERVICE) as WifiManager)
        .createMulticastLock("frtune-adb").apply { setReferenceCounted(false) }
    private val main = Handler(Looper.getMainLooper())
    private val found = linkedMapOf<String, Found>()
    private var listener: NsdManager.DiscoveryListener? = null

    fun start() {
        if (listener != null) return
        runCatching { lock.acquire() }
        found.clear(); emit()
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) {}
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onServiceLost(s: NsdServiceInfo) { main.post { found.remove(s.serviceName); emit() } }
            override fun onServiceFound(s: NsdServiceInfo) { resolve(s) }
        }
        listener = l
        runCatching { nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, l) }
    }

    fun stop() {
        listener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        listener = null
        runCatching { if (lock.isHeld) lock.release() }
    }

    @Suppress("DEPRECATION")
    private fun resolve(s: NsdServiceInfo) {
        runCatching {
            nsd.resolveService(s, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, e: Int) {}
                override fun onServiceResolved(info: NsdServiceInfo) {
                    val h = info.host?.hostAddress ?: return
                    val port = info.port
                    if (serviceType != CONNECT) { main.post { found[info.serviceName] = Found(info.serviceName, h, port); emit() }; return }
                    // Réplica exacta de Shizuku (AdbMdns.onServiceResolved): el extremo debe ser de ESTE
                    // dispositivo y algo debe escuchar ya en 127.0.0.1:puerto. El puerto que muestra la
                    // pantalla (cara Wi‑Fi) no acepta conexiones locales; este filtro halla el de loopback.
                    Thread {
                        if (isLocalAddress(h) && isListening(port))
                            main.post { found[info.serviceName] = Found(info.serviceName, "127.0.0.1", port); emit() }
                        else main.post { found.remove(info.serviceName); emit() }
                    }.apply { isDaemon = true }.start()
                }
            })
        }
    }

    private fun emit() = onChange(found.values.toList())

    /** ¿Algo escucha en 127.0.0.1:[port]? Sin conectar: si el bind de prueba falla, está ocupado. */
    private fun isListening(port: Int): Boolean =
        runCatching { ServerSocket().use { it.bind(InetSocketAddress("127.0.0.1", port), 1); false } }.getOrDefault(true)

    /** ¿La dirección resuelta pertenece a una interfaz de ESTE teléfono? (descarta otros dispositivos). */
    private fun isLocalAddress(addr: String): Boolean = runCatching {
        NetworkInterface.getNetworkInterfaces().asSequence().any { ni ->
            ni.inetAddresses.asSequence().any { it.hostAddress == addr }
        }
    }.getOrDefault(true)

    companion object {
        const val PAIRING = "_adb-tls-pairing._tcp"
        const val CONNECT = "_adb-tls-connect._tcp"
    }
}
