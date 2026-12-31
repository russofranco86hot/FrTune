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

    /** Intenta el handshake ADB SIN tocar el estado compartido (seguro para usar en paralelo). Devuelve la conexión o null. */
    private fun tryAdb(host: String, port: Int): AdbConnection? {
        val conn = AdbConnection(host, port)
        return try { conn.connect(); conn } catch (_: Throwable) { runCatching { conn.close() }; null }
    }

    /** Adopta una conexión ya establecida como la conexión ADB activa de la app. */
    private fun adoptAdb(conn: AdbConnection) {
        adb?.let { runCatching { it.close() } }
        adb = conn; adbConnected.value = true; refresh()
    }

    val adbStatus = MutableStateFlow("")
    /** Log ACUMULADO (no se borra) de la búsqueda/conexión ADB, para copiar y compartir completo. */
    val adbLog = MutableStateFlow("")
    @Volatile private var autoThread: Thread? = null
    @Volatile private var autoRunning = false

    /** Pone la línea en vivo (adbStatus) y la añade al log acumulado con hora. */
    private fun stat(s: String) {
        adbStatus.value = s
        val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        adbLog.value = (adbLog.value + "[$t] " + s + "\n").takeLast(8000)
    }

    fun clearAdbLog() { adbLog.value = "" }

    /** Añade un bloque de texto al registro copiable (para diagnósticos largos). */
    fun pushLog(s: String) { adbLog.value = (adbLog.value + s + "\n").takeLast(12000) }

    /**
     * Prueba concluyente: ¿puede FrTune conectarse por loopback a un socket PROPIO (mismo UID) y a uno
     * de OTRO proceso? En Android 15+ la Protección de Red Local puede rechazar las conexiones a
     * sockets de otro proceso aunque el puerto escuche. Esto lo demuestra sin ambigüedad.
     */
    fun localNetDiag(ctx: Context) {
        Thread {
            try {
                val perm = runCatching {
                    ctx.checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK") ==
                        android.content.pm.PackageManager.PERMISSION_GRANTED
                }.getOrDefault(false)
                stat("— Diagnóstico de red local —")
                stat("Permiso ACCESS_LOCAL_NETWORK: ${if (perm) "concedido" else "NO concedido"}")
                stat("IPs de este equipo: ${com.frtune.toolkit.adb.AdbMdnsRaw.localIPv4().joinToString(", ")}")
                // Propiedades de puerto ADB (lo que lee Shizuku para conectar al puerto real).
                stat("prop service.adb.tcp.port = '${getprop("service.adb.tcp.port")}'")
                stat("prop persist.adb.tcp.port = '${getprop("persist.adb.tcp.port")}'")
                stat("prop persist.adb.tls_server.enable = '${getprop("persist.adb.tls_server.enable")}'")

                stat("IPv6 propias: ${localIPv6().joinToString(", ").ifBlank { "(ninguna)" }}")
                // 1) Socket PROPIO (mismo UID): levantamos un ServerSocket y nos conectamos a él.
                runCatching {
                    java.net.ServerSocket().use { ss ->
                        ss.bind(java.net.InetSocketAddress("127.0.0.1", 0), 1)
                        val p = ss.localPort
                        val accepted = java.util.concurrent.atomic.AtomicBoolean(false)
                        Thread { runCatching { ss.accept(); accepted.set(true) } }.apply { isDaemon = true }.start()
                        val r = runCatching {
                            java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", p), 1500) }
                        }
                        stat("A socket PROPIO (127.0.0.1:$p): ${if (r.isSuccess) "CONECTA ✓" else "falla: ${r.exceptionOrNull()?.message?.take(40)}"}")
                    }
                }.onFailure { stat("No pude crear el socket propio: ${it.message?.take(40)}") }

                // 1b) Socket PROPIO pero en la IP Wi‑Fi (SÍ sujeta a Protección de Red Local). Si esto
                // falla mientras el de loopback conecta, la LNP bloquea la IP Wi‑Fi pese al permiso.
                for (ip in com.frtune.toolkit.adb.AdbMdnsRaw.localIPv4()) {
                    runCatching {
                        java.net.ServerSocket().use { ss ->
                            ss.bind(java.net.InetSocketAddress(ip, 0), 1)
                            val p = ss.localPort
                            Thread { runCatching { ss.accept() } }.apply { isDaemon = true }.start()
                            val r = runCatching {
                                java.net.Socket().use { it.connect(java.net.InetSocketAddress(ip, p), 1500) }
                            }
                            stat("A socket PROPIO en IP Wi‑Fi ($ip:$p): ${if (r.isSuccess) "CONECTA ✓" else "FALLA (${r.exceptionOrNull()?.message?.take(40)})"}")
                        }
                    }.onFailure { stat("No pude probar socket propio en $ip: ${it.message?.take(40)}") }
                }

                // 2) Sockets de OTRO proceso: puertos que escuchan ahora en 127.0.0.1 (no de FrTune).
                stat("Buscando puertos que escuchan (otros procesos)…")
                val open = scanOpenPorts("127.0.0.1").take(8)
                if (open.isEmpty()) stat("No hallé puertos abiertos en 127.0.0.1.")
                for (p in open) {
                    val plano = runCatching {
                        java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", p), 1500) }; true
                    }.getOrDefault(false)
                    stat("127.0.0.1:$p → connect simple: ${if (plano) "OK" else "rechazado"}")
                }
                stat("— Fin del diagnóstico. Copia el log y compártelo. —")
            } catch (t: Throwable) {
                stat("Diagnóstico interrumpido: ${t.javaClass.simpleName}")
            }
        }.apply { isDaemon = true }.start()
    }

    /** Objetivos de escaneo: loopback + IPs de LAN privada (192.168/10/172.16-31). Excluye VPN/CGNAT (100.64/10) y link-local, que ralentizan el barrido. */
    private fun scanTargets(): List<String> {
        val lan = com.frtune.toolkit.adb.AdbMdnsRaw.localIPv4().filter { ip ->
            ip.startsWith("192.168.") || ip.startsWith("10.") ||
                (ip.startsWith("172.") && ip.substringAfter("172.").substringBefore(".").toIntOrNull()?.let { it in 16..31 } == true)
        }
        return (listOf("127.0.0.1") + lan).distinct()
    }

    /** IPv6 propias utilizables (globales/privadas, sin loopback ni link-local que requieren scope). */
    private fun localIPv6(): List<String> = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().asSequence().flatMap { ni ->
            ni.inetAddresses.asSequence()
        }.filter { it is java.net.Inet6Address && !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.isAnyLocalAddress }
            .map { it.hostAddress?.substringBefore('%') ?: "" }.filter { it.isNotBlank() }
            .distinct().toList()
    }.getOrDefault(emptyList())

    @Volatile private var selfMdns: com.frtune.toolkit.adb.AdbMdns? = null
    @Volatile private var attempting = false

    /** Lee una propiedad del sistema con `getprop` (no necesita permisos). "" si no existe o falla. */
    fun getprop(name: String): String = runCatching {
        val p = Runtime.getRuntime().exec(arrayOf("getprop", name))
        val v = p.inputStream.bufferedReader().readText().trim()
        p.waitFor()
        v
    }.getOrDefault("")

    /**
     * Puerto REAL de adbd leído de las propiedades del sistema, igual que el `getAdbTcpPort()` de
     * Shizuku. Es el puerto estable de conexión (no el fantasma que anuncia el mDNS). -1 si no está.
     */
    fun adbTcpPortFromProps(): Int {
        for (k in arrayOf("service.adb.tcp.port", "persist.adb.tcp.port")) {
            val n = getprop(k).toIntOrNull()
            if (n != null && n in 1..65535) return n
        }
        return -1
    }

    /**
     * Conecta ADB a ESTE teléfono replicando EXACTO el flujo de Shizuku (INICIAR):
     *  1. Descubre `_adb-tls-connect._tcp` por NsdManager.
     *  2. AdbMdns solo emite un puerto cuando el host resuelto es una IP de ESTE equipo (descarta los
     *     otros teléfonos de la red) Y algo escucha ya en `127.0.0.1:port` (bind falla) — así elige el
     *     puerto vivo correcto de entre varios.
     *  3. Conecta SOLO a `127.0.0.1:port`, igual que el AdbClient de Shizuku.
     * El descubrimiento sigue vivo: adbd rota el puerto, y en cuanto anuncia uno válido se intenta.
     */
    fun autoConnectAdb(ctx: Context) {
        if (adb != null) { stat("✓ Ya conectado"); return }
        stopAutoAdb()
        // PRE-VUELO: sin ACCESS_LOCAL_NETWORK este equipo RECHAZA toda conexión a adbd (incluso a
        // 127.0.0.1), aunque el puerto esté vivo — lo probó el diagnóstico (shell conecta, la app no).
        // Y el permiso SOLO surte efecto al reiniciar la app. Si falta, no tiene sentido insistir.
        val lanPerm = runCatching {
            ctx.checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK") ==
                PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (!lanPerm) {
            stat("✗ Falta el permiso «Red local» (o se reseteó al borrar datos/forzar cierre). " +
                "Concédelo y luego CIERRA FrTune del todo (deslízala de Recientes) y ábrela de nuevo: " +
                "el permiso solo se aplica al reiniciar. NO borres datos (perderías el emparejamiento).")
            return
        }
        stat("Buscando el puerto de depuración de este equipo…")
        val app = ctx.applicationContext
        autoRunning = true
        val started = System.currentTimeMillis()
        val wifiIps = scanTargets().filter { it != "127.0.0.1" }  // LAN privada, sin VPN/CGNAT
        // El mDNS anuncia el puerto ~1 s ANTES de que adbd empiece a escuchar (carrera announce-before-
        // listen) y adbd rota el puerto. Un connect de prueba previo (escaneo) "quema" el puerto. La vía
        // que funciona (como Shizuku) es INSISTIR con el handshake REAL sobre los puertos anunciados, de
        // forma continua, hasta pillar el instante en que adbd acepta y completa el CNXN/STLS/TLS.
        val candidates = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
        // Fuente PRIMARIA (como Shizuku): el puerto real de adbd en las propiedades del sistema.
        adbTcpPortFromProps().takeIf { it > 0 }?.let { candidates.add(it); stat("Puerto real de propiedad del sistema: $it") }
        val mdns = com.frtune.toolkit.adb.AdbMdns(app, com.frtune.toolkit.adb.AdbMdns.TLS_CONNECT) { port ->
            if (autoRunning && adb == null && port in 1..65535 && candidates.add(port))
                stat("mDNS anunció puerto $port (lo reintentaré sin pausa)…")
        }
        selfMdns = mdns
        runCatching { mdns.start() }
        autoThread = Thread {
            val probe = java.util.concurrent.Executors.newCachedThreadPool()
            try {
                // IPv6 PRIMERO: el `ss` mostró que adbd escucha en `*` (IPv6 ::), por eso el connect
                // IPv4 (127.0.0.1) era rechazado aunque el puerto escuchaba. [::1] es el loopback IPv6.
                val hosts = listOf("::1", "127.0.0.1") + localIPv6() + wifiIps
                val lastErr = java.util.concurrent.ConcurrentHashMap<String, String>()
                var rounds = 0
                var lastLog = 0L
                var deepDone = false
                while (autoRunning && adb == null && System.currentTimeMillis() - started < 140_000) {
                    // Tras ~12 s de fallar el puerto del mDNS, barrido PROFUNDO de la IP Wi-Fi con el
                    // handshake ADB real: adbd escucha de verdad en un puerto alto aleatorio de la IP
                    // Wi-Fi (lo vimos en `ss`), DISTINTO del que anuncia el mDNS. Se hace una sola vez.
                    if (!deepDone && System.currentTimeMillis() - started > 12_000) {
                        deepDone = true
                        stat("Barrido profundo (IPv6 + Wi-Fi) buscando adbd (puede tardar ~1 min)…")
                        if (deepSweepWifiAdb(listOf("::1") + localIPv6() + wifiIps)) {
                            stat("✓ Conectado por barrido profundo. FrTune ya tiene ADB.")
                            autoRunning = false; return@Thread
                        }
                        if (!autoRunning || adb != null) break
                        stat("Barrido profundo sin éxito. Sigo insistiendo en el puerto del mDNS…")
                    }
                    // Candidatos SOLO del mDNS (y de la propiedad del sistema, si existiera). El puerto que
                    // anuncia el mDNS hay que atacarlo AL INSTANTE y sin pausa (como Shizuku): adbd lo abre
                    // en una ventana breve tras anunciarlo. Nada de escaneo previo (solo hallaba sockets
                    // del propio FrTune y retrasaba 11 s el primer intento).
                    adbTcpPortFromProps().takeIf { it > 0 }?.let { candidates.add(it) }
                    val ports = candidates.toList()
                    if (ports.isEmpty()) { runCatching { Thread.sleep(150) }; continue }
                    rounds++
                    for (port in ports) {
                        for (h in hosts) {
                            if (!autoRunning || adb != null) break
                            // Tope 2,5 s por intento: un puerto no-ADB abierto (p. ej. 8000) no debe
                            // bloquear la ronda esperando su soTimeout largo.
                            val fut = probe.submit<Pair<Boolean, String>> {
                                val r = connectAdb(h, port)
                                val m = r.exceptionOrNull()?.message ?: ""
                                val code = when {
                                    r.isSuccess -> "OK"
                                    m.contains("ECONNREFUSED", true) || m.contains("refused", true) -> "rech"
                                    m.contains("ETIMEDOUT", true) || m.contains("timed", true) -> "t.out"
                                    m.contains("handshake", true) || m.contains("SSL", true) || m.contains("TLS", true) || m.contains("trust", true) || m.contains("cert", true) || m.contains("emparejad", true) -> "TLS"
                                    m.contains("inesperada", true) || m.contains("0x") -> "resp≠adb"
                                    m.contains("reset", true) -> "reset"
                                    else -> "err"
                                }
                                r.isSuccess to code
                            }
                            val res = runCatching { fut.get(2500, TimeUnit.MILLISECONDS) }.getOrElse { runCatching { fut.cancel(true) }; false to "mudo" }
                            if (res.first) {
                                stat("✓ Conectado ($h:$port) tras $rounds rondas. FrTune ya tiene ADB.")
                                autoRunning = false; refresh(); return@Thread
                            }
                            lastErr["$h:$port"] = res.second
                        }
                        if (!autoRunning || adb != null) break
                    }
                    val nowMs = System.currentTimeMillis()
                    if (nowMs - lastLog > 3_000) {
                        lastLog = nowMs
                        val resumen = lastErr.entries.sortedBy { it.key }.joinToString(" ") { "${it.key}=${it.value}" }
                        stat("Ronda $rounds · ${(nowMs - started) / 1000}s · $resumen")
                    }
                    runCatching { Thread.sleep(120) }
                }
                if (autoRunning && adb == null) {
                    val resumen = lastErr.entries.sortedBy { it.key }.joinToString(" ") { "${it.key}=${it.value}" }
                    stat("No conecté en 100 s. Último resultado → $resumen · El permiso «Red local» está concedido pero adbd rechaza las conexiones: CIERRA FrTune POR COMPLETO (deslízala de Recientes) y vuelve a abrir — el permiso solo se aplica al reiniciar el proceso. NO borres datos. Verifica también que «Depuración inalámbrica» siga activa.")
                }
            } catch (t: Throwable) {
                stat("Búsqueda interrumpida (${t.javaClass.simpleName}). Reintenta.")
            } finally {
                runCatching { probe.shutdownNow() }
                autoRunning = false
                runCatching { selfMdns?.stop() }; selfMdns = null
            }
        }.apply { isDaemon = true; start() }
    }

    /**
     * Barrido PROFUNDO: prueba el handshake ADB real (tryAdb, sin tocar estado compartido) en cada
     * puerto de la(s) IP(s) Wi‑Fi del equipo, en paralelo (semáforo de 40). El primero que complete el
     * handshake es adbd y lo adoptamos. Cerrado = rechazo instantáneo, así que es viable barrer todo.
     */
    private fun deepSweepWifiAdb(ips: List<String>): Boolean {
        if (adb != null || ips.isEmpty()) return adb != null
        val found = java.util.concurrent.atomic.AtomicReference<AdbConnection?>(null)
        val sem = java.util.concurrent.Semaphore(40)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(40)
        try {
            outer@ for (ip in ips) {
                for (p in 1024..65535) {
                    if (!autoRunning || adb != null || found.get() != null) break@outer
                    if (!sem.tryAcquire(2, TimeUnit.SECONDS)) { if (!autoRunning) break@outer else continue }
                    pool.execute {
                        try {
                            if (!autoRunning || adb != null || found.get() != null) return@execute
                            val c = tryAdb(ip, p)
                            if (c != null && !found.compareAndSet(null, c)) runCatching { c.close() }
                        } catch (_: Throwable) {} finally { sem.release() }
                    }
                }
            }
            pool.shutdown()
            pool.awaitTermination(90, TimeUnit.SECONDS)
        } catch (_: Throwable) {
        } finally { runCatching { pool.shutdownNow() } }
        val c = found.get()
        if (c != null && adb == null) { adoptAdb(c); return true }
        runCatching { c?.close() }
        return adb != null
    }

    @Volatile private var scanning = false

    /**
     * Escanea los puertos abiertos de 127.0.0.1 Y de la(s) IP(s) Wi‑Fi del propio equipo (en este
     * Samsung adbd NO escucha en loopback sino en la IP Wi‑Fi: ::ffff:192.168.1.33) y prueba el
     * handshake ADB en cada uno hasta dar con adbd. Posible porque ya está el permiso de red local.
     * Un puerto cerrado rechaza al instante, así que el escaneo es rápido.
     */
    private fun scanAndConnectLocalAdb(): Boolean {
        if (adb != null) return true
        if (scanning) return false
        scanning = true
        try {
            val hosts = scanTargets()
            val openByHost = LinkedHashMap<String, List<Int>>()
            for (h in hosts) {
                if (!autoRunning || adb != null) break
                stat("Escaneando $h…")
                openByHost[h] = scanOpenPorts(h)
            }
            if (!autoRunning || adb != null) return adb != null
            val resumen = openByHost.entries.joinToString(" ") { "${it.key}=${it.value.size}" }
            // Guarda el detalle (puertos reales por host) para el mensaje final de diagnóstico.
            lastScanInfo = openByHost.entries.joinToString(" | ") { (h, ps) -> "$h: ${ps.take(14).joinToString(",")}" }
            stat("Abiertos: $resumen. Probando ADB (detalle por puerto)…")
            val detalle = StringBuilder()
            val probe = java.util.concurrent.Executors.newCachedThreadPool()
            try {
                for ((h, ports) in openByHost) for (p in ports) {
                    if (!autoRunning || adb != null) break
                    val fut = probe.submit<Pair<Boolean, String>> {
                        val r = connectAdb(h, p)
                        val m = r.exceptionOrNull()?.message ?: ""
                        val code = when {
                            r.isSuccess -> "OK"
                            m.contains("ECONNREFUSED", true) || m.contains("refused", true) -> "rech"
                            m.contains("ETIMEDOUT", true) || m.contains("timed", true) -> "t.out"
                            m.contains("handshake", true) || m.contains("SSL", true) || m.contains("TLS", true) || m.contains("trust", true) || m.contains("cert", true) -> "TLS"
                            m.contains("emparejad", true) -> "TLS"
                            m.contains("inesperada", true) || m.contains("0x") -> "resp≠adb"
                            m.contains("reset", true) -> "reset"
                            else -> m.take(16).ifBlank { "err" }
                        }
                        r.isSuccess to code
                    }
                    // Tope 6,5 s por puerto: suficiente para el TLS de ADB; si se pasa, es un puerto mudo.
                    val res = runCatching { fut.get(6500, TimeUnit.MILLISECONDS) }.getOrElse { runCatching { fut.cancel(true) }; false to "mudo>6s" }
                    detalle.append("$h:$p=${res.second} ")
                    if (res.first) {
                        lastScanInfo += " · $detalle"
                        stat("✓ Conectado ($h:$p) por escaneo. FrTune ya tiene ADB."); refresh(); return true
                    }
                }
            } finally { runCatching { probe.shutdownNow() } }
            lastScanInfo += " · ADB: $detalle"
            if (autoRunning && adb == null) stat("Probado ADB → $detalle")
            return false
        } finally { scanning = false }
    }

    @Volatile private var lastScanInfo = ""

    /**
     * Barrido paralelo de puertos abiertos (TCP connect) de un host. Un semáforo limita los sockets
     * SIMULTÁNEOS a 60 (y frena la cola) para no agotar descriptores ni memoria: antes abría
     * demasiados a la vez y la app se cerraba. Cerrado = rechazo instantáneo, así que es rápido.
     */
    private fun scanOpenPorts(host: String): List<Int> {
        val open = java.util.concurrent.ConcurrentLinkedQueue<Int>()
        val sem = java.util.concurrent.Semaphore(60)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(60)
        try {
            for (p in 1024..65535) {
                if (!autoRunning) break
                if (!sem.tryAcquire(2, TimeUnit.SECONDS)) { if (!autoRunning) break else continue }
                pool.execute {
                    try {
                        if (autoRunning) java.net.Socket().use { it.connect(java.net.InetSocketAddress(host, p), 160); open.add(p) }
                    } catch (_: Throwable) {} finally { sem.release() }
                }
            }
            pool.shutdown()
            pool.awaitTermination(45, TimeUnit.SECONDS)
        } catch (_: Throwable) {
        } finally { runCatching { pool.shutdownNow() } }
        return open.sorted()
    }

    fun stopAutoAdb() {
        autoRunning = false
        runCatching { selfMdns?.stop() }; selfMdns = null
        autoThread?.let { runCatching { it.interrupt() } }; autoThread = null
    }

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
            sb.append("bind 127.0.0.1:$discoveredPort: ").append(if (b.isSuccess) "LIBRE (nada escucha)" else "ocupado/err (${b.exceptionOrNull()?.message?.take(40)})").append('\n')
        }
        // 4) Sockets en LISTEN del sistema (/proc/net/tcp*): ¿en qué dirección escucha adbd de verdad?
        var total = 0; val match = StringBuilder()
        for (f in listOf("/proc/net/tcp", "/proc/net/tcp6")) runCatching {
            java.io.File(f).readLines().drop(1).forEach { ln ->
                val c = ln.trim().split(Regex("\\s+"))
                if (c.size > 3 && c[3] == "0A") { // 0A = LISTEN
                    total++
                    val a = decodeProcAddr(c[1])
                    if (discoveredPort > 0 && a.endsWith(":$discoveredPort")) match.append("$a ")
                }
            }
        }
        sb.append("LISTEN visibles=$total · puerto $discoveredPort en: ").append(if (match.isEmpty()) "(no visible)" else match)
        return sb.toString()
    }

    /**
     * VERDAD EN CRUDO: captura el logcat ~30 s mientras el usuario reinicia la conexión de Shizuku,
     * para ver EXACTO a qué host:puerto conecta Shizuku (una app, igual que FrTune) y si usa A_STLS o
     * A_AUTH. Si Shizuku conecta y FrTune no, aquí se ve la diferencia concreta. Necesita Shizuku.
     */
    fun captureShizukuConnect(ctx: Context): String {
        if (!privileged()) return "Necesita Shizuku activo."
        runCatching { exec("logcat -b all -c", 10) }
        // Captura 35 s de TODOS los búferes (el release de Shizuku no emite sus Log.d, así que miramos
        // adbd y el sistema de depuración inalámbrica, que sí registran el puerto y la autenticación).
        val cmd = "timeout 35 logcat -b all -v time 2>&1 | grep -iE " +
            "'adbd|adbwifi|adbdebugg|AdbDebuggingManager|wireless.?debug|tls.?server|" +
            "authoriz|pairing|mdns|tcp.?port|shizuku|starter|moe\\.shizuku|connect|refused|" +
            "listen|:[0-9]{4,5}' | grep -ivE 'dropbox|statsd|GraphicsStats' | head -200"
        val out = runCatching { exec(cmd, 50) }.getOrNull()?.out ?: ""
        return ("— logcat (sistema+adbd) durante la reconexión de Shizuku —\n" +
            out.ifBlank { "(sin líneas; ¿reiniciaste Shizuku durante la captura?)" }).take(5000).trim()
    }

    /**
     * Diagnóstico avanzado CON privilegio (Shizuku/root/ADB): ejecuta ss/netstat/getprop como shell
     * para ver en qué dirección y puerto escucha adbd de verdad (lo que /proc no deja ver a la app).
     */
    fun adbSocketDiag(ctx: Context): String {
        if (!privileged()) return "Necesita ADB o Shizuku activo. Primero pulsa «Conectar con Shizuku» (Shizuku ya está activo en tu teléfono)."
        val out = StringBuilder()
        // mDNS del puerto de conexión AHORA, para cruzarlo con lo que escucha el sistema.
        val mdns = java.util.concurrent.CopyOnWriteArrayList<String>()
        runCatching {
            val d = com.frtune.toolkit.adb.AdbDiscovery(ctx.applicationContext, com.frtune.toolkit.adb.AdbDiscovery.CONNECT) { list ->
                list.forEach { val s = "${it.host}:${it.port}"; if (s !in mdns) mdns.add(s) }
            }
            d.start(); Thread.sleep(4500); d.stop()
        }
        out.append("— mDNS connect AHORA —\n").append(if (mdns.isEmpty()) "(nada)" else mdns.joinToString(" ")).append("\n\n")
        // Lista de puertos en LISTEN según el sistema (texto, para verlos).
        val ssOut = runCatching { exec("ss -H -ltn 2>&1 | head -40") }.getOrNull()?.out ?: ""
        out.append("— ss (LISTEN) —\n").append(ssOut.ifBlank { "(vacío)" }.take(600)).append("\n\n")
        // Extrae los puertos (número tras el último ':') de cada línea en escucha.
        val listenPorts = Regex(":(\\d{3,5})\\b").findAll(ssOut)
            .map { it.groupValues[1].toInt() }.filter { it in 1024..65535 }.distinct().toList()
        // PRUEBA DECISIVA: intenta el handshake ADB (sin tocar la conexión actual) a cada puerto en
        // 127.0.0.1 y en la IP Wi‑Fi del equipo, para ver CUÁL acepta de verdad.
        val wifiIps = com.frtune.toolkit.adb.AdbMdnsRaw.localIPv4()
        out.append("— prueba de conexión ADB a cada puerto en escucha —\n")
        if (listenPorts.isEmpty()) out.append("(sin puertos legibles)\n")
        for (port in listenPorts.take(12)) {
            val line = StringBuilder("$port: ")
            for (h in linkedSetOf("127.0.0.1").apply { addAll(wifiIps) }) {
                val probe = runCatching {
                    val c = com.frtune.toolkit.adb.AdbConnection(h, port)
                    try { c.connect(); "HANDSHAKE_OK" } finally { runCatching { c.close() } }
                }.getOrElse { e ->
                    val m = e.message ?: ""
                    when {
                        m.contains("ECONNREFUSED", true) || m.contains("refused", true) -> "rechazado"
                        m.contains("ETIMEDOUT", true) || m.contains("timed", true) -> "timeout"
                        m.contains("CNXN", true) || m.contains("inesperada", true) || m.contains("emparejado", true) -> "TCP_OK(sin adb)"
                        m.contains("handshake", true) || m.contains("SSL", true) || m.contains("TLS", true) -> "TCP_OK(TLS)"
                        else -> "TCP_OK?(${m.take(20)})"
                    }
                }
                line.append("$h→$probe  ")
            }
            out.append(line).append('\n')
        }
        // PRUEBA DECISIVA DE UID: el MISMO connect pero DESDE EL SHELL (UID shell, vía Shizuku).
        // Si el shell conecta (OK) y FrTune (UID app, arriba) es rechazado, queda PROBADO que adbd
        // bloquea a las apps por UID y no hay vía desde una app sin privilegios.
        out.append("\n— connect DESDE EL SHELL (UID shell) a cada puerto (OK=acepta, NO=rechaza) —\n")
        val sports = listenPorts.take(12).joinToString(" ")
        val shosts = (listOf("::1", "127.0.0.1") + wifiIps).joinToString(" ")
        if (sports.isBlank()) out.append("(sin puertos)\n")
        else {
            val script = "for P in $sports; do for H in $shosts; do if echo | timeout 2 toybox nc \$H \$P >/dev/null 2>&1; then echo \$H:\$P=OK; else echo \$H:\$P=NO; fi; done; done"
            val shellOut = runCatching { exec(script, 90) }.getOrNull()?.out ?: ""
            out.append(shellOut.ifBlank { "(sin salida / toybox nc no disponible)" }.take(1100)).append('\n')
        }
        // Y el puerto EXACTO que anuncia el mDNS ahora, probado desde el shell (lo más fiel a Shizuku).
        val mport = mdns.firstOrNull()?.substringAfterLast(':')?.toIntOrNull()
        if (mport != null) {
            val sc = "for H in $shosts; do if echo | timeout 2 toybox nc \$H $mport >/dev/null 2>&1; then echo mDNS \$H:$mport=OK; else echo mDNS \$H:$mport=NO; fi; done"
            val o = runCatching { exec(sc, 40) }.getOrNull()?.out ?: ""
            out.append(o.ifBlank { "(sin salida)" }.take(300)).append('\n')
        }
        val props = runCatching { exec("getprop | grep -iE 'adb|tls' | head -15") }.getOrNull()?.out ?: ""
        out.append("\n— props adb —\n").append(props.ifBlank { "(vacío)" }.take(400))
        return out.toString().trim()
    }

    /** Decodifica "ipHex:portHex" de /proc/net/tcp (IPv4 little-endian) o tcp6 a "ip:puerto". */
    private fun decodeProcAddr(hex: String): String = runCatching {
        val p = hex.split(":"); val ipHex = p[0]; val port = p[1].toInt(16)
        val ip = if (ipHex.length == 8)
            (0..3).map { ipHex.substring(it * 2, it * 2 + 2).toInt(16) }.reversed().joinToString(".")
        else if (ipHex == "00000000000000000000000001000000") "::1"
        else if (ipHex.all { it == '0' }) "::"
        else "ipv6"
        "$ip:$port"
    }.getOrDefault(hex)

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

    /**
     * Concede a FrTune el permiso de red local (Android 16/17 Local Network Protection). Sin él, la
     * app NO puede conectar a sockets de otros procesos (ni adbd en 127.0.0.1): todo da «rechazado».
     * Se concede con privilegio (Shizuku/ADB/root) y PERSISTE, así después la auto‑conexión funciona
     * sola. Verifica el estado tras concederlo.
     */
    fun grantLocalNetwork(): String {
        if (!privileged()) return "Necesita Shizuku/ADB/root activo. Conéctalo primero (p. ej. «Conectar con Shizuku»)."
        val perm = "android.permission.ACCESS_LOCAL_NETWORK"
        val r = grantSelf(perm)
        // appops como respaldo por si el equipo lo gestiona por operación.
        val op = runCatching { exec("appops set $PKG ACCESS_LOCAL_NETWORK allow 2>&1; appops get $PKG ACCESS_LOCAL_NETWORK 2>&1", 15) }.getOrNull()
        val check = runCatching {
            exec("dumpsys package $PKG | grep -iE 'ACCESS_LOCAL_NETWORK' | head -4", 15)
        }.getOrNull()?.out?.trim().orEmpty()
        val sb = StringBuilder()
        sb.append(if (r.code == 0) "pm grant OK." else "pm grant rc=${r.code}: ${r.out.take(140)}")
        if (check.isNotBlank()) sb.append("\nEstado: ").append(check.take(200))
        op?.out?.takeIf { it.isNotBlank() }?.let { sb.append("\nappops: ").append(it.take(120)) }
        sb.append("\n\nAhora pulsa «Buscar y conectar automáticamente»: ya debería conectar en 127.0.0.1.")
        return sb.toString()
    }

    val SELF_PERMS = arrayOf(
        "android.permission.READ_LOGS",
        "android.permission.BATTERY_STATS",
        "android.permission.DUMP",
        "android.permission.PACKAGE_USAGE_STATS",
        "android.permission.WRITE_SECURE_SETTINGS",
        "android.permission.ACCESS_LOCAL_NETWORK",
    )
}
