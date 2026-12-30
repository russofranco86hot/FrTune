package com.frtune.toolkit.priv

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.frtune.toolkit.App
import com.frtune.toolkit.adb.AdbConnection
import com.frtune.toolkit.tools.Shell
import com.frtune.toolkit.tools.ShellResult
import kotlinx.coroutines.flow.MutableStateFlow
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Nivel de privilegio con el que FrTune puede actuar sobre el sistema.
 * ROOT lo abre todo; ADB (Shizuku o ADB local) permite conceder permisos, capturar el
 * dispositivo entero, gestionar apps y leer el registro, sin PC.
 */
enum class PrivLevel(val label: String) { NONE("Sin privilegios"), ADB("ADB / Shizuku"), ROOT("Root") }

object Priv {
    const val PKG = App.PKG
    private const val SHIZUKU_PERM = 11901

    val level = MutableStateFlow(PrivLevel.NONE)
    val shizukuInstalled = MutableStateFlow(false)
    val adbConnected = MutableStateFlow(false)

    @Volatile private var adb: AdbConnection? = null
    @Volatile private var service: IUserService? = null
    @Volatile private var binding = false
    @Volatile private var rootChecked = false
    @Volatile private var rootOk = false

    private val args by lazy {
        Shizuku.UserServiceArgs(ComponentName(PKG, UserService::class.java.name))
            .daemon(false).processNameSuffix("frtune").version(2)
    }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder?) {
            service = if (binder != null && binder.pingBinder()) IUserService.Stub.asInterface(binder) else null
            binding = false
            refresh()
        }
        override fun onServiceDisconnected(name: ComponentName) { service = null }
    }

    /** Se llama una vez al arrancar la app. */
    fun init() {
        runCatching {
            Shizuku.addBinderReceivedListenerSticky { refresh(); if (hasShizukuPermission()) bind() }
            Shizuku.addBinderDeadListener { service = null; refresh() }
            Shizuku.addRequestPermissionResultListener { code, result ->
                if (code == SHIZUKU_PERM && result == PackageManager.PERMISSION_GRANTED) bind()
            }
        }
        detectShizukuApp()
        refreshRootAsync()
    }

    fun detectShizukuApp() {
        shizukuInstalled.value = runCatching {
            App.ctx.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0); true
        }.getOrElse { runCatching { Shizuku.pingBinder() }.getOrDefault(false) }
    }

    private fun refreshRootAsync() = Thread {
        rootOk = Shell.suPresent() && Shell.root("id", 10).out.contains("uid=0")
        rootChecked = true
        refresh()
    }.start()

    private fun shizukuAlive() = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
    fun hasShizukuPermission() = runCatching {
        shizukuAlive() && !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    private fun refresh() {
        level.value = when {
            rootOk -> PrivLevel.ROOT
            service != null || hasShizukuPermission() || adb != null -> PrivLevel.ADB
            else -> PrivLevel.NONE
        }
    }

    /** ¿Se puede actuar con privilegios ahora mismo? */
    fun privileged() = rootOk || service != null || adb != null

    /**
     * Conecta a la «Depuración inalámbrica» de ESTE teléfono y usa esa sesión ADB como fuente de
     * privilegios para toda la app (sin PC ni Shizuku). Hay que haber emparejado antes.
     */
    fun connectAdb(host: String, port: Int): Result<Unit> = runCatching {
        require(port in 1..65535) { "Puerto inválido ($port). Escribe el puerto de la pantalla principal de Depuración inalámbrica." }
        adb?.let { runCatching { it.close() } }; adb = null; adbConnected.value = false
        // Para conectarse a sí mismo, el loopback suele ir mejor que la IP Wi‑Fi (como hace Shizuku).
        val hosts = linkedSetOf("127.0.0.1", "localhost", host.trim()).filter { it.isNotBlank() }
        var last: Throwable? = null
        for (h in hosts) {
            try {
                val conn = AdbConnection(h, port); conn.connect()
                adb = conn; adbConnected.value = true; refresh(); return@runCatching
            } catch (e: Throwable) { last = e }
        }
        throw IllegalStateException("No conecta a :$port (probé 127.0.0.1 y $host). ${last?.message ?: ""}".trim())
    }.onFailure { adb = null; adbConnected.value = false; refresh() }

    fun disconnectAdb() {
        adb?.let { runCatching { it.close() } }; adb = null; adbConnected.value = false; refresh()
    }

    /** Pide permiso a Shizuku (requiere que la app Shizuku o el ADB inalámbrico estén activos). */
    fun requestShizuku() {
        if (!shizukuAlive()) return
        if (hasShizukuPermission()) bind() else runCatching { Shizuku.requestPermission(SHIZUKU_PERM) }
    }

    private fun bind() {
        if (service != null || binding || !hasShizukuPermission()) return
        binding = true
        runCatching { Shizuku.bindUserService(args, conn) }.onFailure { binding = false }
    }

    /** Espera breve a que el servicio de Shizuku quede listo tras conceder el permiso. */
    private fun awaitService(ms: Long): IUserService? {
        service?.let { return it }
        if (!hasShizukuPermission()) return null
        bind()
        val latch = CountDownLatch(1)
        val end = System.currentTimeMillis() + ms
        while (service == null && System.currentTimeMillis() < end) { latch.await(50, TimeUnit.MILLISECONDS) }
        return service
    }

    /** Ejecuta una orden con el mayor privilegio disponible. */
    fun exec(cmd: String, timeout: Int = 30): ShellResult {
        if (rootOk) return Shell.root(cmd, timeout.toLong())
        val svc = awaitService(1500)
        if (svc != null) return runCatching {
            val r = svc.exec(cmd, timeout)
            val nl = r.indexOf('\n')
            ShellResult(r.substring(0, nl).toIntOrNull() ?: 0, if (nl < 0) "" else r.substring(nl + 1))
        }.getOrElse { ShellResult(127, "Shizuku: ${it.message}") }
        adb?.let { conn ->
            return runCatching {
                val out = conn.shell("($cmd) 2>&1; echo __RC=$?")
                val idx = out.lastIndexOf("__RC=")
                val code = if (idx >= 0) out.substring(idx + 5).trim().toIntOrNull() ?: 0 else 0
                ShellResult(code, if (idx >= 0) out.substring(0, idx).trimEnd('\n') else out)
            }.getOrElse { adb = null; adbConnected.value = false; refresh(); ShellResult(127, "ADB inalámbrico caído: ${it.message}") }
        }
        return Shell.run(cmd, timeout.toLong())
    }

    /** Concede a FrTune un permiso protegido sin PC (lo que antes pedía «adb shell pm grant …»). */
    fun grantSelf(vararg perms: String): ShellResult {
        val cmd = perms.joinToString(" && ") { "pm grant $PKG $it" }
        return exec(cmd, 20)
    }

    val SELF_PERMS = arrayOf(
        "android.permission.READ_LOGS",
        "android.permission.BATTERY_STATS",
        "android.permission.DUMP",
        "android.permission.PACKAGE_USAGE_STATS",
        "android.permission.WRITE_SECURE_SETTINGS",
    )
}
