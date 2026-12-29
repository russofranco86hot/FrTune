package com.frtune.toolkit.net

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import com.frtune.toolkit.App
import com.frtune.toolkit.MainActivity
import com.frtune.toolkit.R
import com.frtune.toolkit.ui.Apps
import com.frtune.toolkit.ui.shareDir
import com.frtune.toolkit.ui.toast
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.channels.DatagramChannel
import java.nio.channels.SocketChannel
import java.util.ArrayDeque

class AppTraffic(val uid: Int) { var sent = 0L; var received = 0L; var conns = 0; var blocked = 0 }

/** Reglas del cortafuegos y opciones de captura, persistentes. */
object Rules {
    private val p get() = App.prefs
    @Volatile var apps: Set<String> = emptySet(); private set
    @Volatile var hosts: Set<String> = emptySet(); private set
    var targets: Set<String>
        get() = p.getStringSet("cap.targets", emptySet())!!.toSet()
        set(v) { p.edit().putStringSet("cap.targets", v).apply() }
    var payload: Boolean get() = p.getBoolean("cap.payload", true); set(v) { p.edit().putBoolean("cap.payload", v).apply() }
    var pcap: Boolean get() = p.getBoolean("cap.pcap", false); set(v) { p.edit().putBoolean("cap.pcap", v).apply() }
    var blockQuic: Boolean get() = p.getBoolean("cap.quic", false); set(v) { p.edit().putBoolean("cap.quic", v).apply() }
    var decrypt: Boolean get() = p.getBoolean("cap.decrypt", false); set(v) { p.edit().putBoolean("cap.decrypt", v).apply() }
    // Apps cuyo HTTPS se descifra; vacío = todas las capturadas. Así se dejan fuera las que usan pinning.
    var decryptApps: Set<String>
        get() = p.getStringSet("cap.decapps", emptySet())!!.toSet()
        set(v) { p.edit().putStringSet("cap.decapps", v).apply() }
    val version = MutableStateFlow(0)

    fun load() { apps = p.getStringSet("fw.apps", emptySet())!!.toSet(); hosts = p.getStringSet("fw.hosts", emptySet())!!.toSet() }
    fun setApp(pkg: String, block: Boolean) { apps = if (block) apps + pkg else apps - pkg; save() }
    fun setHost(h: String, block: Boolean) { val n = h.trim().lowercase().trim('.'); if (n.isEmpty()) return; hosts = if (block) hosts + n else hosts - n; save() }
    private fun save() { p.edit().putStringSet("fw.apps", apps).putStringSet("fw.hosts", hosts).apply(); version.value++ }

    /** Un dominio bloqueado incluye todos sus subdominios. */
    fun hostBlocked(host: String?): Boolean {
        var h = host?.lowercase() ?: return false
        val set = hosts
        if (set.isEmpty()) return false
        while (true) {
            if (h in set) return true
            val i = h.indexOf('.')
            if (i < 0) return false
            h = h.substring(i + 1)
        }
    }
}

/** Conexiones observadas durante la sesión. */
object CaptureStore {
    private const val MAX_CONNS = 4000
    private const val MAX_PAYLOAD = 48 * 1024 * 1024
    private val conns = ArrayDeque<Conn>()
    private val evicted = HashMap<Int, AppTraffic>()
    private val withPayload = LinkedHashSet<Conn>()
    private var payloadBytes = 0L
    val running = MutableStateFlow(false)
    @Volatile var pcapFile: File? = null
    @Volatile var startedAt = 0L

    @Synchronized fun add(c: Conn) {
        conns.addLast(c)
        while (conns.size > MAX_CONNS) { val o = conns.removeFirst(); account(evicted, o); if (withPayload.remove(o)) payloadBytes -= o.dropPayload() }
    }

    @Synchronized fun stored(c: Conn, n: Int) {
        payloadBytes += n
        withPayload.add(c)
        while (payloadBytes > MAX_PAYLOAD && withPayload.size > 1) { val o = withPayload.first(); withPayload.remove(o); payloadBytes -= o.dropPayload() }
    }

    @Synchronized fun list(): List<Conn> = conns.toList()
    @Synchronized fun find(id: Long) = conns.firstOrNull { it.id == id }
    @Synchronized fun clear() { conns.clear(); evicted.clear(); withPayload.forEach { it.dropPayload() }; withPayload.clear(); payloadBytes = 0 }

    @Synchronized fun byApp(): List<AppTraffic> {
        val m = HashMap<Int, AppTraffic>()
        evicted.values.forEach { e -> m[e.uid] = AppTraffic(e.uid).also { it.sent = e.sent; it.received = e.received; it.conns = e.conns; it.blocked = e.blocked } }
        conns.forEach { account(m, it) }
        return m.values.sortedByDescending { it.sent + it.received }
    }

    private fun account(m: HashMap<Int, AppTraffic>, c: Conn) = m.getOrPut(c.uid) { AppTraffic(c.uid) }.let {
        it.sent += c.sent; it.received += c.received; it.conns++; if (c.state == ConnState.BLOCKED) it.blocked++
    }

    fun csv(): String = buildString {
        append("id,inicio,app,paquete,protocolo,origen,destino,host,info,estado,enviados,recibidos\n")
        list().forEach { c ->
            val a = Apps.uid(c.uid)
            append(listOf(c.id, c.start, a.label, a.pkg, c.l7, "${c.src}:${c.srcPort}", "${c.dst}:${c.dstPort}", c.host ?: "", c.info ?: "", c.state.label, c.sent, c.received)
                .joinToString(",") { v ->
                    // Evita que una hoja de cálculo interprete como fórmula un dato llegado de la red
                    val s = v.toString().let { if (it.isNotEmpty() && it[0] in "=+-@") "'$it" else it }
                    "\"" + s.replace("\"", "\"\"") + "\""
                }).append('\n')
        }
    }
}

class CaptureService : VpnService(), EngineHost {
    private var engine: VpnEngine? = null
    private var fd: ParcelFileDescriptor? = null
    private val cm by lazy { getSystemService(ConnectivityManager::class.java) }
    @Volatile override var pcap: PcapWriter? = null
    @Volatile override var keepPayload = true
    @Volatile private var blockQuic = false
    @Volatile private var mitm: MitmProxy? = null
    @Volatile private var decryptApps: Set<String> = emptySet()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { shutdown(); return START_NOT_STICKY }
        val n = notification()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(1, n)
        if (engine == null) try { begin() } catch (e: Exception) { toast("No se pudo iniciar la captura: ${e.message}"); shutdown() }
        return START_NOT_STICKY
    }

    private fun begin() {
        Rules.load()
        keepPayload = Rules.payload; blockQuic = Rules.blockQuic
        decryptApps = Rules.decryptApps
        mitm = if (Rules.decrypt) runCatching { MitmProxy(protect = { protect(it) }).also { it.start() } }.getOrNull() else null
        val lp = cm.activeNetwork?.let { cm.getLinkProperties(it) }
        val b = Builder().setSession("FrTune").setMtu(MTU).addAddress("10.215.173.1", 30).addRoute("0.0.0.0", 0)
        val v6 = lp?.linkAddresses?.any { a -> (a.address as? Inet6Address)?.let { !it.isLinkLocalAddress && !it.isLoopbackAddress && it.address[0].toInt() and 0xFE != 0xFC } == true } == true
        if (v6) b.addAddress("fd00:2:fd00:1:fd00:1:fd00:1", 128).addRoute("2000::", 3)
        val dns = lp?.dnsServers.orEmpty().filter { !it.isLinkLocalAddress && !it.isLoopbackAddress && (it !is Inet6Address || v6) }
        (dns.ifEmpty { listOf(InetAddress.getByName("1.1.1.1"), InetAddress.getByName("8.8.8.8")) }).forEach { b.addDnsServer(it) }
        if (v6 && dns.any { it is Inet6Address }) b.addRoute("fc00::", 7)
        val targets = Rules.targets.filter { it != packageName }
        var added = 0
        targets.forEach { t -> runCatching { b.addAllowedApplication(t); added++ } }
        if (added == 0) b.addDisallowedApplication(packageName)
        if (Build.VERSION.SDK_INT >= 29) b.setMetered(false)
        b.setConfigureIntent(openIntent())
        val pfd = b.establish() ?: throw IOException("falta el permiso de VPN")
        fd = pfd
        CaptureStore.clear()
        CaptureStore.pcapFile = null
        if (Rules.pcap) File(shareDir(), "frtune_${System.currentTimeMillis()}.pcap").let { f -> pcap = PcapWriter(f.outputStream().buffered(1 shl 16)); CaptureStore.pcapFile = f }
        CaptureStore.startedAt = System.currentTimeMillis()
        engine = VpnEngine(FdTun(pfd), this, MTU).also { it.start() }
        CaptureStore.running.value = true
    }

    private fun shutdown() {
        CaptureStore.running.value = false
        runCatching { mitm?.stop() }; mitm = null
        engine?.stop(); engine = null
        runCatching { fd?.close() }; fd = null
        runCatching { pcap?.close() }; pcap = null
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    override fun onRevoke() = shutdown()
    override fun onDestroy() { if (engine != null) shutdown(); super.onDestroy() }

    override fun protect(ch: SocketChannel) = protect(ch.socket())
    override fun protect(ch: DatagramChannel) = protect(ch.socket())

    override fun uidOf(proto: Int, src: InetSocketAddress, dst: InetSocketAddress): Int =
        if (Build.VERSION.SDK_INT >= 29) runCatching { cm.getConnectionOwnerUid(proto, src, dst) }.getOrDefault(Process.INVALID_UID)
        else ProcNet.uid(proto, src)

    override fun onNew(c: Conn) { c.app = Apps.uid(c.uid).pkg; CaptureStore.add(c) }

    override fun redirect(c: Conn): InetSocketAddress? {
        val m = mitm ?: return null
        if (c.proto != PROTO_TCP || c.dstPort != 443) return null
        if (decryptApps.isNotEmpty() && c.app !in decryptApps) return null
        c.mitm = true
        return InetSocketAddress("127.0.0.1", m.port)
    }
    override fun onRedirected(c: Conn, localPort: Int) { mitm?.register(localPort, c.host ?: c.dst, c.dst, c.dstPort, c) }

    override fun onPayloadStored(c: Conn, bytes: Int) = CaptureStore.stored(c, bytes)
    override fun isBlocked(c: Conn) = c.app in Rules.apps || Rules.hostBlocked(c.host) || (blockQuic && c.proto == PROTO_UDP && c.dstPort == 443)

    private fun openIntent() = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).putExtra("route", "capture"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    private fun notification() = Notification.Builder(this, App.CHANNEL).setSmallIcon(R.drawable.ic_flame).setContentTitle("Captura de red activa")
        .setContentText("El tráfico se analiza dentro del dispositivo").setContentIntent(openIntent()).setOngoing(true)
        .addAction(Notification.Action.Builder(null, "Detener", PendingIntent.getService(this, 1, Intent(this, CaptureService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)).build()).build()

    /** Lectura con poll: al cerrar un descriptor bloqueado en read() el hilo no despertaría. */
    private class FdTun(pfd: ParcelFileDescriptor) : Tun {
        private val fd = pfd.fileDescriptor
        private val poll = arrayOf(StructPollfd().also { it.fd = fd; it.events = OsConstants.POLLIN.toShort() })
        override fun read(buf: ByteArray): Int = try {
            if (Os.poll(poll, 300) == 0) 0
            else if (poll[0].revents.toInt() and OsConstants.POLLIN == 0) -1
            else Os.read(fd, buf, 0, buf.size).let { if (it == 0) -1 else it }
        } catch (e: ErrnoException) { if (e.errno == OsConstants.EAGAIN || e.errno == OsConstants.EINTR) 0 else throw IOException(e) }

        override fun write(buf: ByteArray, len: Int) { try { Os.write(fd, buf, 0, len) } catch (e: ErrnoException) { throw IOException(e) } }
    }

    companion object {
        const val STOP = "stop"
        /** Mayor que el de la red: menos paquetes por megabyte. Los sockets reales segmentan a su tamaño. */
        const val MTU = 8192
        fun start(c: Context) = c.startForegroundService(Intent(c, CaptureService::class.java))
        fun stop(c: Context) { c.startService(Intent(c, CaptureService::class.java).setAction(STOP)) }
    }
}

/** Android 8 y 9: el propietario del socket se busca en /proc/net. */
private object ProcNet {
    fun uid(proto: Int, src: InetSocketAddress): Int {
        val n = if (proto == PROTO_TCP) "tcp" else "udp"
        val port = "%04X".format(src.port)
        for (f in listOf("/proc/net/${n}6", "/proc/net/$n")) runCatching {
            File(f).useLines { lines ->
                lines.drop(1).forEach { l ->
                    val p = l.trim().split(Regex("\\s+"))
                    if (p.size > 7 && p[1].endsWith(":$port")) return p[7].toInt()
                }
            }
        }
        return -1
    }
}
