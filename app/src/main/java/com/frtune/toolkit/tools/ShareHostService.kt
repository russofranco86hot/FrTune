package com.frtune.toolkit.tools

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.frtune.toolkit.MainActivity

/**
 * Servicio en primer plano que mantiene VIVO el compartir de internet (ShareInternet) y muestra una
 * notificación PERSISTENTE mientras dure, con el nº de dispositivos y el consumo total, y un botón
 * «Detener». Sin esto, el compartir solo existiría mientras la app está abierta y el sistema podría
 * matar el proceso sin avisar.
 */
class ShareHostService : Service() {
    private var updater: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            ShareInternet.stop(this)   // teardown real (también detiene este servicio)
            return START_NOT_STICKY
        }
        startForegroundSafe(build("FrTune está compartiendo internet", "Preparando…"))
        startUpdater()
        return START_STICKY
    }

    private fun startUpdater() {
        if (updater != null) return
        updater = Thread {
            try {
                while (!Thread.interrupted()) {
                    val devs = ShareStats.devices.value
                    val totMb = devs.sumOf { it.up + it.down } / 1_048_576.0
                    val txt = "Dispositivos: ${devs.size} · Total: %.1f MB · toca para gestionar".format(totMb)
                    nm()?.notify(NID, build("FrTune está compartiendo internet", txt))
                    Thread.sleep(3000)
                    if (!ShareInternet.running.value) { stopSelfClean(); break }
                }
            } catch (_: Throwable) {}
        }.apply { isDaemon = true; start() }
    }

    private fun stopSelfClean() {
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        updater?.interrupt(); updater = null
        super.onDestroy()
    }

    private fun nm() = getSystemService(NotificationManager::class.java)

    private fun build(title: String, text: String): Notification {
        nm()?.let { if (Build.VERSION.SDK_INT >= 26) it.createNotificationChannel(NotificationChannel(CHANNEL, "FrTune compartir", NotificationManager.IMPORTANCE_LOW)) }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).putExtra("route", "hotspot"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ShareHostService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Detener", stop).build())
            .build()
    }

    private fun startForegroundSafe(n: Notification) {
        if (Build.VERSION.SDK_INT >= 34) startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NID, n)
    }

    companion object {
        const val ACTION_STOP = "com.frtune.toolkit.SHARE_STOP"
        private const val CHANNEL = "frtune_share"
        private const val NID = 43

        fun start(ctx: Context) {
            runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, ShareHostService::class.java)) }
        }

        /** Detiene el servicio/notificación sin volver a llamar al teardown (evita recursión). */
        fun stopService(ctx: Context) {
            runCatching { ctx.stopService(Intent(ctx, ShareHostService::class.java)) }
        }
    }
}
