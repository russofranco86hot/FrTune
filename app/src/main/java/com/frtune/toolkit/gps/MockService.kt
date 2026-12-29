package com.frtune.toolkit.gps

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Criteria
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import com.frtune.toolkit.App
import com.frtune.toolkit.MainActivity
import com.frtune.toolkit.R
import com.frtune.toolkit.ui.toast
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.*
import kotlin.random.Random

data class Geo(val lat: Double, val lon: Double)

object GeoMath {
    private const val R = 6_371_000.0
    fun distance(a: Geo, b: Geo): Double {
        val dLat = Math.toRadians(b.lat - a.lat); val dLon = Math.toRadians(b.lon - a.lon)
        val h = sin(dLat / 2).pow(2) + cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLon / 2).pow(2)
        return 2 * R * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }
    fun bearing(a: Geo, b: Geo): Double {
        val p1 = Math.toRadians(a.lat); val p2 = Math.toRadians(b.lat); val d = Math.toRadians(b.lon - a.lon)
        return (Math.toDegrees(atan2(sin(d) * cos(p2), cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(d))) + 360) % 360
    }
    fun move(a: Geo, bearing: Double, meters: Double): Geo {
        val d = meters / R; val t = Math.toRadians(bearing); val p = Math.toRadians(a.lat); val l = Math.toRadians(a.lon)
        val p2 = asin(sin(p) * cos(d) + cos(p) * sin(d) * cos(t))
        val l2 = l + atan2(sin(t) * sin(d) * cos(p), cos(d) - sin(p) * sin(p2))
        return Geo(Math.toDegrees(p2), (Math.toDegrees(l2) + 540) % 360 - 180)
    }
}

/** Avance por una lista de puntos. */
class RouteWalker(private val pts: List<Geo>, private val loop: Boolean) {
    var pos = pts.first(); private set
    var bearing = 0.0; private set
    var finished = pts.size < 2; private set
    private var next = 1

    fun advance(meters: Double) {
        var left = meters
        var guard = 0
        while (left > 0 && !finished && guard++ < 10_000) {
            val d = GeoMath.distance(pos, pts[next])
            if (d > 0) bearing = GeoMath.bearing(pos, pts[next])
            if (left < d) { pos = GeoMath.move(pos, bearing, left); return }
            left -= d; pos = pts[next]
            if (++next >= pts.size) { if (loop) next = 0 else finished = true }
        }
    }
}

object Mock {
    class Params(val altitude: Double, val accuracy: Float, val speedKmh: Float, val jitter: Float, val loop: Boolean, val joystick: Boolean)
    private val p get() = App.prefs
    var altitude: Float get() = p.getFloat("gps.alt", 30f); set(v) = p.edit().putFloat("gps.alt", v).apply()
    var accuracy: Float get() = p.getFloat("gps.acc", 5f); set(v) = p.edit().putFloat("gps.acc", v).apply()
    var speed: Float get() = p.getFloat("gps.speed", 5f); set(v) = p.edit().putFloat("gps.speed", v).apply()
    var jitter: Float get() = p.getFloat("gps.jit", 1f); set(v) = p.edit().putFloat("gps.jit", v).apply()
    var loop: Boolean get() = p.getBoolean("gps.loop", false); set(v) = p.edit().putBoolean("gps.loop", v).apply()
    var joystick: Boolean get() = p.getBoolean("gps.joy", false); set(v) = p.edit().putBoolean("gps.joy", v).apply()
    val current = MutableStateFlow<Geo?>(null)
    @Volatile var route: List<Geo> = emptyList()
    fun params() = Params(altitude.toDouble(), accuracy, speed, jitter, loop, joystick)

    /** ¿Está FrTune elegida como «aplicación de ubicación de prueba»? Se comprueba intentando
     * registrar un proveedor: si el sistema lo permite, está autorizada. */
    fun authorized(c: Context): Boolean {
        val lm = c.getSystemService(LocationManager::class.java) ?: return false
        val p = LocationManager.GPS_PROVIDER
        return try {
            lm.addTestProvider(p, false, false, false, false, true, true, true, Criteria.POWER_LOW, Criteria.ACCURACY_FINE)
            runCatching { lm.removeTestProvider(p) }
            true
        } catch (e: SecurityException) { false }     // no está seleccionada
        catch (e: IllegalArgumentException) { true } // ya añadido (el servicio está activo): autorizada
        catch (e: Exception) { false }
    }
}

class MockService : Service() {
    private val lm by lazy { getSystemService(LocationManager::class.java) }
    private val h = Handler(Looper.getMainLooper())
    private val providers = listOfNotNull(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, if (Build.VERSION.SDK_INT >= 31) LocationManager.FUSED_PROVIDER else null)
    private var active = emptyList<String>()
    private var pos = Geo(0.0, 0.0)
    private var walker: RouteWalker? = null
    private var params = Mock.params()
    private var joy: Joystick? = null
    private var last = 0L

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (i == null || i.action == STOP) { stopSelf(); return START_NOT_STICKY }
        val n = notification()
        if (Build.VERSION.SDK_INT >= 34) startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(2, n)
        params = Mock.params()
        pos = Geo(i.getDoubleExtra("lat", 0.0), i.getDoubleExtra("lon", 0.0))
        walker = if (i.getBooleanExtra("route", false) && Mock.route.size > 1) RouteWalker(Mock.route, params.loop) else null
        if (active.isEmpty()) {
            active = providers.filter { p -> try { add(p); true } catch (e: SecurityException) { false } catch (e: IllegalArgumentException) { false } }
            if (active.isEmpty()) { toast("Elige FrTune como «app de ubicación de prueba» en las opciones de desarrollador"); stopSelf(); return START_NOT_STICKY }
        }
        joy?.remove(); joy = null
        if (params.joystick && walker == null && Settings.canDrawOverlays(this)) joy = Joystick(this).also { it.show() }
        last = SystemClock.elapsedRealtime()
        h.removeCallbacksAndMessages(null); h.post(tick)
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun add(p: String) {
        runCatching { lm.removeTestProvider(p) }
        lm.addTestProvider(p, false, false, false, false, true, true, true, Criteria.POWER_LOW, Criteria.ACCURACY_FINE)
        lm.setTestProviderEnabled(p, true)
    }

    private val tick = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            val dt = (now - last) / 1000.0; last = now
            var speed = 0.0; var bearing = 0.0
            val w = walker; val j = joy
            if (w != null && !w.finished) { speed = params.speedKmh / 3.6; w.advance(speed * dt); pos = w.pos; bearing = w.bearing }
            else if (j != null && j.power > 0.05) { speed = params.speedKmh / 3.6 * j.power; bearing = j.bearing; pos = GeoMath.move(pos, bearing, speed * dt) }
            Mock.current.value = pos
            val out = if (params.jitter > 0) GeoMath.move(pos, Random.nextDouble(360.0), Random.nextDouble() * params.jitter) else pos
            for (p in active) try {
                lm.setTestProviderLocation(p, Location(p).apply {
                    latitude = out.lat; longitude = out.lon; altitude = params.altitude; accuracy = params.accuracy
                    this.speed = speed.toFloat(); this.bearing = bearing.toFloat(); time = System.currentTimeMillis(); elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                    verticalAccuracyMeters = 3f; speedAccuracyMetersPerSecond = .5f; bearingAccuracyDegrees = 5f
                })
            } catch (e: Exception) { toast("Se perdió el permiso de ubicación de prueba"); stopSelf(); return }
            h.postDelayed(this, 500)
        }
    }

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null); joy?.remove()
        active.forEach { runCatching { lm.removeTestProvider(it) } }
        Mock.current.value = null
        super.onDestroy()
    }

    private fun notification() = Notification.Builder(this, App.CHANNEL).setSmallIcon(R.drawable.ic_flame).setContentTitle("Ubicación simulada activa")
        .setContentText("Las apps reciben la posición elegida en FrTune").setOngoing(true)
        .setContentIntent(PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java).putExtra("route", "gps"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        .addAction(Notification.Action.Builder(null, "Detener", PendingIntent.getService(this, 3, Intent(this, MockService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)).build()).build()

    companion object {
        private const val STOP = "stop"
        fun start(c: Context, lat: Double, lon: Double, route: Boolean = false) {
            require(lat in -90.0..90.0 && lon in -180.0..180.0) { "Coordenadas fuera de rango" }
            c.startForegroundService(Intent(c, MockService::class.java).putExtra("lat", lat).putExtra("lon", lon).putExtra("route", route))
        }
        fun stop(c: Context) { c.stopService(Intent(c, MockService::class.java)) }
    }
}
