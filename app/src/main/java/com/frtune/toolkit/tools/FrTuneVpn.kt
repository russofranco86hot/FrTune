package com.frtune.toolkit.tools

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
import com.frtune.toolkit.MainActivity
import hev.htproxy.TProxyService
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/**
 * Modo CLIENTE transparente (el OTRO dispositivo también tiene FrTune). Captura TODO el tráfico con
 * una VpnService y lo reenvía al SOCKS5 del anfitrión mediante tun2socks NATIVO (hev-socks5-tunnel,
 * licencia MIT, compilado con el NDK; JNI en hev.htproxy.TProxyService). Así funcionan TODAS las apps
 * (WhatsApp incluido), TCP y UDP, sin root y sin configurar proxy en el equipo que recibe. El tráfico
 * se re‑origina en el anfitrión (mismo TTL/IP) → invisible.
 *
 * La conexión al anfitrión (192.168.49.1) la hace esta misma app; como nos excluimos del túnel con
 * addDisallowedApplication, esa conexión sale directa por Wi‑Fi Direct y no entra en bucle.
 */
class FrTuneVpn : VpnService() {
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
            .setSession("FrTune")
            .setMtu(8500)
            .addAddress("10.25.0.2", 32)
            .addAddress("fdfe:dcba:9876::2", 64)
            .addDnsServer("8.8.8.8")
            .addDnsServer("2001:4860:4860::8888")
            .addRoute("0.0.0.0", 0)
            .addRoute("::", 0)
        runCatching { b.addDisallowedApplication(packageName) }   // nuestra conexión al SOCKS no entra al túnel
        val pfd = runCatching { b.establish() }.getOrNull()
        if (pfd == null) { running.value = false; stopSelf(); return }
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

        running.value = true
        starter = Thread {
            runCatching { TProxyService.TProxyStartService(cfgFile.absolutePath, pfd.fd) }
        }.apply { isDaemon = true; start() }
    }

    private fun teardown() {
        running.value = false
        runCatching { TProxyService.TProxyStopService() }
        starter?.interrupt(); starter = null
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
            .setContentText("Túnel tun2socks → $proxyHost:$proxyPort")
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
        @Volatile var proxyPort = 8181   // SOCKS5 del anfitrión

        fun stop(ctx: Context) {
            runCatching { ctx.startService(Intent(ctx, FrTuneVpn::class.java).setAction(ACTION_STOP)) }
        }
    }
}
