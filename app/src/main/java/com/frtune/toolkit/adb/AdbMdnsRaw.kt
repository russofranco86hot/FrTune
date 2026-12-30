package com.frtune.toolkit.adb

import android.content.Context
import android.net.wifi.WifiManager
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface

/**
 * Cliente mDNS/DNS-SD propio (sin NsdManager). En Android 16/Samsung, NsdManager devuelve un
 * puerto OBSOLETO para `_adb-tls-connect._tcp` (confirmado: el puerto que reporta NO está en la
 * tabla de sockets en escucha del kernel). Aquí consultamos por multicast (224.0.0.251:5353) y
 * leemos el registro SRV directamente del cable, que trae el puerto vivo real.
 */
object AdbMdnsRaw {
    data class Endpoint(val host: String, val port: Int)

    private const val MDNS_ADDR = "224.0.0.251"
    private const val MDNS_PORT = 5353
    const val CONNECT = "_adb-tls-connect._tcp.local"
    const val PAIRING = "_adb-tls-pairing._tcp.local"

    /** Direcciones IPv4 propias del teléfono (p. ej. la de Wi‑Fi), para conectar donde liga adbd. */
    fun localIPv4(): List<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .mapNotNull { it.hostAddress }
            .distinct()
    }.getOrDefault(emptyList())

    /**
     * Consulta el servicio [service] por multicast durante [timeoutMs] y devuelve los extremos
     * (IP:puerto) hallados en los SRV/A de las respuestas. Best-effort.
     */
    fun resolve(ctx: Context, service: String, timeoutMs: Long): List<Endpoint> {
        val lock = runCatching {
            (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createMulticastLock("frtune-mdns-raw").apply { setReferenceCounted(false); acquire() }
        }.getOrNull()
        val srv = linkedMapOf<String, Pair<Int, String>>() // instancia -> (puerto, target host)
        val a = linkedMapOf<String, String>()               // host -> IPv4
        var sock: MulticastSocket? = null
        try {
            val group = InetAddress.getByName(MDNS_ADDR)
            sock = MulticastSocket(null).apply {
                reuseAddress = true
                soTimeout = 400
                runCatching { bind(InetSocketAddress(MDNS_PORT)) }.onFailure { bind(InetSocketAddress(0)) }
                runCatching { joinGroup(group) }
            }
            val query = buildQuery(service)
            val deadline = System.currentTimeMillis() + timeoutMs
            // Reenvía la consulta varias veces (los paquetes mDNS se pierden fácil).
            var lastSend = 0L
            val buf = ByteArray(9000)
            while (System.currentTimeMillis() < deadline) {
                if (System.currentTimeMillis() - lastSend > 600) {
                    runCatching { sock.send(DatagramPacket(query, query.size, group, MDNS_PORT)) }
                    lastSend = System.currentTimeMillis()
                }
                val pkt = DatagramPacket(buf, buf.size)
                val got = runCatching { sock.receive(pkt); true }.getOrDefault(false)
                if (got) runCatching { parse(buf, pkt.length, srv, a) }
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { sock?.close() }
            runCatching { lock?.release() }
        }
        // Construye extremos: por cada SRV, usa la IP de su target si la tenemos; si no, el nombre.
        val eps = linkedSetOf<Endpoint>()
        for ((_, pv) in srv) {
            val (port, target) = pv
            val ip = a[target]
            if (ip != null) eps.add(Endpoint(ip, port)) else eps.add(Endpoint(target, port))
        }
        // Si hubo SRV sin A, añade también las IPs sueltas vistas con cada puerto.
        if (eps.isEmpty() && srv.isNotEmpty() && a.isNotEmpty()) {
            for ((_, pv) in srv) for (ip in a.values) eps.add(Endpoint(ip, pv.first))
        }
        return eps.toList()
    }

    fun resolveConnect(ctx: Context, timeoutMs: Long) = resolve(ctx, CONNECT, timeoutMs)

    private fun buildQuery(name: String): ByteArray {
        val out = ByteArrayOutputStream()
        val d = DataOutputStream(out)
        d.writeShort(0)            // id
        d.writeShort(0)            // flags: consulta estándar
        d.writeShort(1)            // qdcount
        d.writeShort(0); d.writeShort(0); d.writeShort(0) // an/ns/ar
        for (label in name.split('.')) {
            val b = label.toByteArray(Charsets.US_ASCII)
            d.writeByte(b.size); d.write(b)
        }
        d.writeByte(0)             // fin del nombre
        d.writeShort(12)           // QTYPE = PTR
        d.writeShort(0x8001)       // QCLASS = IN + bit QU (respuesta unicast preferida)
        return out.toByteArray()
    }

    private fun u16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

    private fun parse(
        data: ByteArray, len: Int,
        srv: MutableMap<String, Pair<Int, String>>, a: MutableMap<String, String>,
    ) {
        if (len < 12) return
        val qd = u16(data, 4); val an = u16(data, 6); val ns = u16(data, 8); val ar = u16(data, 10)
        var off = 12
        repeat(qd) { val (_, no) = readName(data, off, len); off = no + 4 } // salta pregunta (qtype+qclass)
        val rr = an + ns + ar
        repeat(rr) {
            if (off >= len) return
            val (_, afterName) = readName(data, off, len)
            var p = afterName
            if (p + 10 > len) return
            val type = u16(data, p); /*cls*/ u16(data, p + 2); val rdlen = u16(data, p + 8)
            val rdata = p + 10
            if (rdata + rdlen > len) return
            when (type) {
                33 -> { // SRV: prio(2) weight(2) port(2) target(name)
                    val port = u16(data, rdata + 4)
                    val (target, _) = readName(data, rdata + 6, len)
                    val (inst, _) = readName(data, off, len)
                    if (port in 1..65535) srv[inst] = port to target
                }
                1 -> { // A: IPv4
                    if (rdlen >= 4) {
                        val ip = "${data[rdata].toInt() and 0xFF}.${data[rdata + 1].toInt() and 0xFF}." +
                            "${data[rdata + 2].toInt() and 0xFF}.${data[rdata + 3].toInt() and 0xFF}"
                        val (host, _) = readName(data, off, len)
                        a[host] = ip
                    }
                }
            }
            off = rdata + rdlen
        }
    }

    /** Lee un nombre DNS con compresión (punteros 0xC0). Devuelve (nombre, offset tras el nombre). */
    private fun readName(data: ByteArray, start: Int, len: Int): Pair<String, Int> {
        val sb = StringBuilder()
        var pos = start
        var jumped = false
        var after = -1
        var guard = 0
        while (pos < len && guard++ < 128) {
            val b = data[pos].toInt() and 0xFF
            if (b == 0) { pos++; if (!jumped) after = pos; break }
            if (b and 0xC0 == 0xC0) {
                if (pos + 1 >= len) break
                val ptr = ((b and 0x3F) shl 8) or (data[pos + 1].toInt() and 0xFF)
                if (!jumped) after = pos + 2
                pos = ptr; jumped = true
                continue
            }
            pos++
            if (pos + b > len) break
            if (sb.isNotEmpty()) sb.append('.')
            sb.append(String(data, pos, b, Charsets.US_ASCII))
            pos += b
        }
        return sb.toString() to (if (after >= 0) after else pos)
    }
}
