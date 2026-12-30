package com.frtune.toolkit.priv

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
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
        // Un SOLO intento: cada conexión fallida hace que adbd rote de puerto. El loopback es la vía
        // para conectarse a sí mismo (como Shizuku); la detección mDNS ya entrega 127.0.0.1.
        val h = host.trim().ifBlank { "127.0.0.1" }
        val conn = AdbConnection(h, port)
        try { conn.connect() } catch (e: Throwable) {
            throw IllegalStateException("No conecta a $h:$port. El puerto de depuración cambia tras cada intento: pulsa Buscar otra vez y reconecta. (${e.message})".trim())
        }
        adb = conn; adbConnected.value = true; refresh()
    }.onFailure { adb = null; adbConnected.value = false; refresh() }

    fun disconnectAdb() {
        stopAutoAdb(); adb?.let { runCatching { it.close() } }; adb = null; adbConnected.value = false; refresh()
    }

    val adbStatus = MutableStateFlow("")
    @Volatile private var autoDisc: AdbConnectionDiscoveryHandle? = null
    @Volatile private var attempting = false

    /**
     * Busca por mDNS el puerto de depuración de ESTE teléfono y conecta en el acto, en cuanto
     * aparece uno vivo. En algunos equipos (Samsung reciente) adbd rota el puerto de conexión muy
     * rápido, así que el retardo de tocar a mano lo deja obsoleto: hay que conectar al instante.
     */
    fun autoConnectAdb(ctx: Context) {
        if (adb != null) { adbStatus.value = "✓ Ya conectado"; return }
        stopAutoAdb()
        adbStatus.value = "Buscando y conectando…"
        val started = System.currentTimeMillis()
        val disc = com.frtune.toolkit.adb.AdbDiscovery(ctx.applicationContext, com.frtune.toolkit.adb.AdbDiscovery.CONNECT) { list ->
            if (adb == null && !attempting) {
                // El puerto que adbd acaba de anunciar es el único vivo; conéctate YA, antes de que rote.
                val ep = list.lastOrNull()
                if (ep != null) {
                    attempting = true
                    Thread {
                        // DIAGNÓSTICO: probamos cada loopback y mostramos el error EXACTO de cada uno,
                        // para saber si es ECONNREFUSED (nada escucha) o falla el TLS/protocolo (sí entra).
                        var ok = false
                        val diag = StringBuilder()
                        for (h in linkedSetOf("127.0.0.1", "::1", ep.host)) {
                            val r = connectAdb(h, ep.port)
                            if (r.isSuccess) { ok = true; break }
                            val msg = (r.exceptionOrNull()?.message ?: "?").let {
                                when {
                                    it.contains("ECONNREFUSED", true) || it.contains("refused", true) -> "RECHAZADO"
                                    it.contains("ETIMEDOUT", true) || it.contains("timed", true) -> "TIMEOUT"
                                    else -> it.take(60)
                                }
                            }
                            diag.append("$h→$msg  ")
                        }
                        attempting = false
                        when {
                            ok -> { adbStatus.value = "✓ Conectado. FrTune ya tiene ADB."; stopAutoAdb() }
                            System.currentTimeMillis() - started > 30_000 -> {
                                adbStatus.value = "No conectó. Puerto ${ep.port}: $diag"
                                stopAutoAdb()
                            }
                            else -> adbStatus.value = "Puerto ${ep.port}: $diag"
                        }
                    }.apply { isDaemon = true }.start()
                }
            }
        }
        autoDisc = AdbConnectionDiscoveryHandle(disc, started).also { it.start() }
    }

    fun stopAutoAdb() { autoDisc?.let { runCatching { it.stop() } }; autoDisc = null }

    /**
     * Diagnóstico de conexión ADB local: responde si la app puede hacer loopback, qué puertos adb
     * expone el sistema (como lee Shizuku con service.adb.tcp.port) y cómo se comporta el bind.
     */
    fun adbDiag(ctx: Context, discoveredPort: Int): String {
        val sb = StringBuilder()
        // 1) ¿Puede la app abrir y conectar un loopback propio? (si NO, la app no puede loopback aquí)
        for (lo in listOf("127.0.0.1", "::1")) {
            val r = runCatching {
                val srv = java.net.ServerSocket()
                srv.bind(java.net.InetSocketAddress(lo, 0), 1)
                val p = srv.localPort
                Thread { runCatching { srv.accept().close() } }.apply { isDaemon = true }.start()
                val ok = runCatching { java.net.Socket().use { it.connect(java.net.InetSocketAddress(lo, p), 1500) }; true }.getOrDefault(false)
                runCatching { srv.close() }
                ok
            }
            sb.append("loopback propio $lo: ").append(r.getOrNull()?.let { if (it) "OK" else "no conecta" } ?: "bind FALLA (${r.exceptionOrNull()?.message?.take(40)})").append('\n')
        }
        // 2) Propiedades adb del sistema (getprop no necesita root). Busca el puerto real.
        val props = runCatching {
            val pr = ProcessBuilder("getprop").redirectErrorStream(true).start()
            pr.inputStream.bufferedReader().readText().also { runCatching { pr.waitFor() } }
        }.getOrDefault("")
        val adbLines = props.lineSequence().filter { it.contains("adb", true) && it.contains("port", true) || it.contains("adb.tcp", true) || it.contains("adb_wifi", true) || it.contains("adb.tls", true) }.take(10).toList()
        sb.append("props adb*port: ").append(if (adbLines.isEmpty()) "(ninguna)" else adbLines.joinToString(" ")).append('\n')
        // 3) Bind de prueba al puerto descubierto (entender el bind-check de Shizuku en este equipo)
        if (discoveredPort in 1..65535) {
            val b = runCatching { java.net.ServerSocket().use { it.bind(java.net.InetSocketAddress("127.0.0.1", discoveredPort), 1) } }
            sb.append("bind 127.0.0.1:$discoveredPort: ").append(if (b.isSuccess) "LIBRE (nada escucha)" else "ocupado/err (${b.exceptionOrNull()?.message?.take(40)})")
        }
        return sb.toString()
    }

    /**
     * Mantiene el descubrimiento mDNS y lo reinicia cada 3 s: NsdManager resuelve una sola vez, así
     * que sin reiniciar nunca veríamos el nuevo puerto cuando adbd rota. Se detiene solo a los 25 s.
     */
    private class AdbConnectionDiscoveryHandle(private val d: com.frtune.toolkit.adb.AdbDiscovery, private val started: Long) {
        private val h = Handler(Looper.getMainLooper())
        private val rekick = object : Runnable {
            override fun run() {
                if (System.currentTimeMillis() - started > 25_000) return
                runCatching { d.stop() }; runCatching { d.start() }
                h.postDelayed(this, 3_000)
            }
        }
        fun start() { d.start(); h.postDelayed(rekick, 3_000) }
        fun stop() { h.removeCallbacks(rekick); d.stop() }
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
