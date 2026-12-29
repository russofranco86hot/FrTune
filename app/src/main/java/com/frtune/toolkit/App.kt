package com.frtune.toolkit

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import org.osmdroid.config.Configuration
import java.io.File

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        ctx = this
        PDFBoxResourceLoader.init(this)
        Configuration.getInstance().apply {
            userAgentValue = packageName
            osmdroidBasePath = File(cacheDir, "osm")
            osmdroidTileCache = File(cacheDir, "osm/tiles")
        }
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Servicios activos", NotificationManager.IMPORTANCE_LOW))
        com.frtune.toolkit.priv.Priv.init()
        com.frtune.toolkit.apk.ApkPatch.homeDir = filesDir
        // Restos de sesiones anteriores
        Thread { File(cacheDir, "share").deleteRecursively() }.start()
    }

    companion object {
        const val CHANNEL = "services"
        const val PKG = "com.frtune.toolkit"
        lateinit var ctx: Context private set
        val prefs: SharedPreferences get() = ctx.getSharedPreferences("frtune", Context.MODE_PRIVATE)
    }
}
