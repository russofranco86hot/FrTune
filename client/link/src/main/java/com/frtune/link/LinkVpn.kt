package com.frtune.link

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import hev.htproxy.TProxyService
import java.io.File

/**
 * Cliente mínimo: captura TODO el tráfico del dispositivo con VpnService y lo reenvía al SOCKS5 del
 * anfitrión FrTune (192.168.49.1:8181) con tun2socks nativo (hev-socks5-tunnel). Así este equipo
 * navega por el teléfono que comparte, sin configurar proxy y sin root. Equivalente a la sección 4 de
 * FrTune, empaquetado como app aparte para no instalar la app completa.
 */
class LinkVpn : VpnService() {
    private var iface: ParcelFileDescriptor? = null
    private var starter: Thread? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { teardown(); stopSelf(); return START_NOT_STICKY }
        runCatching { startForegroundSafe() }
        bringUp()
        return START_STICKY
    }

    private fun bringUp() {
        if (iface != null) return
        val b = Builder()
            .setSession("FrTune Conectar")
            .setMtu(8500)
            .addAddress("10.25.0.2", 32)
            .addAddress("fdfe:dcba:9876::2", 64)
            .addDnsServer("8.8.8.8")
            .addDnsServer("2001:4860:4860::8888")
            .addRoute("0.0.0.0", 0)
            .addRoute("::", 0)
        runCatching { b.addDisallowedApplication(packageName) }
        val pfd = runCatching { b.establish() }.getOrNull()
        if (pfd == null) { running = false; stopSelf(); return }
        iface = pfd

        val cfg = """
            tunnel:
              mtu: 8500
            socks5:
              address: '$proxyHost'
              port: $proxyPort
              udp: 'udp'
            misc:
              task-stack-size: 20480
              log-level: none
        """.trimIndent()
        val cfgFile = File(filesDir, "hev-tunnel.yaml")
        runCatching { cfgFile.writeText(cfg) }

        running = true
        starter = Thread {
            runCatching { TProxyService.TProxyStartService(cfgFile.absolutePath, pfd.fd) }
        }.apply { isDaemon = true; start() }
    }

    private fun teardown() {
        running = false
        runCatching { TProxyService.TProxyStopService() }
        starter?.interrupt(); starter = null
        runCatching { iface?.close() }; iface = null
    }

    override fun onRevoke() { teardown(); stopSelf() }
    override fun onDestroy() { teardown(); super.onDestroy() }

    private fun startForegroundSafe() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "FrTune Conectar", NotificationManager.IMPORTANCE_LOW))
        }
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n: Notification = Notification.Builder(this, CHANNEL)
            .setContentTitle("FrTune Conectar")
            .setContentText("Recibiendo internet de $proxyHost:$proxyPort")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setContentIntent(pi)
            .build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NID, n)
    }

    companion object {
        @Volatile var running = false
        const val ACTION_STOP = "com.frtune.link.VPN_STOP"
        private const val CHANNEL = "frtune_link"
        private const val NID = 61
        @Volatile var proxyHost = "192.168.49.1"
        @Volatile var proxyPort = 8181

        fun stop(ctx: Context) {
            runCatching { ctx.startService(Intent(ctx, LinkVpn::class.java).setAction(ACTION_STOP)) }
        }
    }
}
