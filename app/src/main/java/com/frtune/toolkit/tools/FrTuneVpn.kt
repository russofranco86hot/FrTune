package com.frtune.toolkit.tools

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.IpPrefix
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import com.frtune.toolkit.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.FileInputStream
import java.net.InetAddress

/**
 * Modo CLIENTE transparente (para cuando el OTRO dispositivo también tiene FrTune), replicando la vía
 * que usa NetShare en Android 10+: una VpnService que publica el proxy del host como proxy del sistema
 * con setHttpProxy(), enruta todo por el túnel pero EXCLUYE la subred del host (192.168.49.0/24) para
 * que la conexión al proxy salga directa por el enlace Wi‑Fi Direct. Así, navegadores y apps que
 * respetan el proxy del sistema salen de forma transparente a través del teléfono anfitrión (que
 * re‑origina el tráfico: mismo TTL/IP), sin configurar nada a mano y sin root.
 *
 * Límite honesto: no lleva una pila TCP/IP en espacio de usuario (tun2socks), así que cubre el tráfico
 * que respeta el proxy del sistema (navegadores y la mayoría de apps). Para apps que lo ignoran, el
 * modo proxy manual sigue disponible.
 */
class FrTuneVpn : VpnService() {
    private var iface: ParcelFileDescriptor? = null
    private var drainer: Thread? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { teardown(); stopSelf(); return START_NOT_STICKY }
        runCatching { startForegroundSafe() }
        bringUp()
        return START_STICKY
    }

    private fun bringUp() {
        if (iface != null) return
        val b = Builder()
            .setSession("FrTune")
            .setMtu(1500)
            .addAddress("10.25.0.2", 32)
            .addDnsServer("8.8.8.8")
            .addDnsServer("1.1.1.1")
            .addRoute("0.0.0.0", 0)
        runCatching { b.addDisallowedApplication(packageName) }   // FrTune no se enruta a sí misma
        if (Build.VERSION.SDK_INT >= 33) {
            // La conexión al proxy (192.168.49.1) sale directa por Wi‑Fi Direct, no por el túnel.
            runCatching { b.excludeRoute(IpPrefix(InetAddress.getByName("192.168.49.0"), 24)) }
        }
        if (Build.VERSION.SDK_INT >= 29) {
            runCatching { b.setHttpProxy(ProxyInfo.buildDirectProxy(proxyHost, proxyPort)) }
        }
        iface = runCatching { b.establish() }.getOrNull()
        if (iface == null) { running.value = false; stopSelf(); return }
        running.value = true
        // Vaciar el TUN para que su búfer no se atasque (el tráfico útil va por el proxy del sistema).
        val fd = iface!!.fileDescriptor
        drainer = Thread {
            val input = FileInputStream(fd)
            val buf = ByteArray(32767)
            try { while (!Thread.interrupted()) { if (input.read(buf) < 0) break } } catch (_: Throwable) {}
        }.apply { isDaemon = true; start() }
    }

    private fun teardown() {
        running.value = false
        drainer?.interrupt(); drainer = null
        runCatching { iface?.close() }; iface = null
    }

    override fun onRevoke() { teardown(); stopSelf() }
    override fun onDestroy() { teardown(); super.onDestroy() }

    private fun startForegroundSafe() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "FrTune VPN", NotificationManager.IMPORTANCE_LOW))
        }
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n: Notification = Notification.Builder(this, CHANNEL)
            .setContentTitle("FrTune — recibiendo internet")
            .setContentText("Túnel al anfitrión $proxyHost:$proxyPort")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NID, n)
        }
    }

    companion object {
        val running = MutableStateFlow(false)
        const val ACTION_STOP = "com.frtune.toolkit.VPN_STOP"
        private const val CHANNEL = "frtune_vpn"
        private const val NID = 42
        @Volatile var proxyHost = "192.168.49.1"
        @Volatile var proxyPort = 8282

        fun stop(ctx: Context) {
            runCatching { ctx.startService(Intent(ctx, FrTuneVpn::class.java).setAction(ACTION_STOP)) }
        }
    }
}
