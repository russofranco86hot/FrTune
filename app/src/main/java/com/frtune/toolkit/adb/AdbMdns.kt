package com.frtune.toolkit.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import java.io.IOException
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket

/**
 * Réplica EXACTA del `AdbMdns` de Shizuku (que funciona en este equipo). La clave está en
 * `onServiceResolved`: solo emite un puerto cuando (1) el host resuelto es una IP de ESTE teléfono
 * —descartando los otros equipos de la red que anuncian el mismo servicio— y (2) `isPortAvailable`
 * confirma que algo escucha en `127.0.0.1:port` (el bind FALLA). Así se elige el puerto vivo correcto
 * de entre varios, y luego se conecta SOLO a `127.0.0.1`.
 */
class AdbMdns(
    context: Context,
    private val serviceType: String,
    private val onPort: (Int) -> Unit,
) {
    private var registered = false
    private var running = false
    private var serviceName: String? = null
    private val nsdManager: NsdManager = context.applicationContext.getSystemService(NsdManager::class.java)
    private val lock = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
        .createMulticastLock("frtune-adbmdns").apply { setReferenceCounted(false) }
    private val listener = DiscoveryListener(this)

    fun start() {
        if (running) return
        running = true
        runCatching { lock.acquire() }
        if (!registered) {
            runCatching { nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener) }
        }
    }

    fun stop() {
        if (!running) return
        running = false
        if (registered) runCatching { nsdManager.stopServiceDiscovery(listener) }
        runCatching { if (lock.isHeld) lock.release() }
    }

    private fun onDiscoveryStart() { registered = true }
    private fun onDiscoveryStop() { registered = false }

    private fun onServiceFound(info: NsdServiceInfo) {
        runCatching { nsdManager.resolveService(info, ResolveListener(this)) }
    }

    private fun onServiceLost(info: NsdServiceInfo) {
        if (info.serviceName == serviceName) onPort(-1)
    }

    @Suppress("DEPRECATION")
    private fun onServiceResolved(resolvedService: NsdServiceInfo) {
        val host = resolvedService.host?.hostAddress ?: return
        if (running &&
            NetworkInterface.getNetworkInterfaces().asSequence().any { ni ->
                ni.inetAddresses.asSequence().any { host == it.hostAddress }
            } &&
            isPortAvailable(resolvedService.port)
        ) {
            serviceName = resolvedService.serviceName
            onPort(resolvedService.port)
        }
    }

    /** Devuelve true si algo escucha en 127.0.0.1:port (el bind FALLA). Igual que Shizuku. */
    private fun isPortAvailable(port: Int) = try {
        ServerSocket().use {
            it.bind(InetSocketAddress("127.0.0.1", port), 1)
            false
        }
    } catch (e: IOException) {
        true
    }

    internal class DiscoveryListener(private val m: AdbMdns) : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String) { m.onDiscoveryStart() }
        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
        override fun onDiscoveryStopped(serviceType: String) { m.onDiscoveryStop() }
        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        override fun onServiceFound(serviceInfo: NsdServiceInfo) { m.onServiceFound(serviceInfo) }
        override fun onServiceLost(serviceInfo: NsdServiceInfo) { m.onServiceLost(serviceInfo) }
    }

    internal class ResolveListener(private val m: AdbMdns) : NsdManager.ResolveListener {
        override fun onResolveFailed(nsdServiceInfo: NsdServiceInfo, i: Int) {}
        override fun onServiceResolved(nsdServiceInfo: NsdServiceInfo) { m.onServiceResolved(nsdServiceInfo) }
    }

    companion object {
        const val TLS_CONNECT = "_adb-tls-connect._tcp"
        const val TLS_PAIRING = "_adb-tls-pairing._tcp"
    }
}
