package com.frtune.toolkit.net

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong

enum class ConnState(val label: String) { CONNECTING("Conectando"), OPEN("Activa"), CLOSED("Cerrada"), RESET("Reiniciada"), FAILED("Fallida"), BLOCKED("Bloqueada") }

class Chunk(val sent: Boolean, val time: Long, val data: ByteArray)

/** Registro visible de una conexión. Lo escribe el motor y lo lee la interfaz. */
class Conn(
    val id: Long, val proto: Int, val src: String, val srcPort: Int, val dst: String, val dstPort: Int, val uid: Int, val start: Long,
) {
    @Volatile var host: String? = null
    @Volatile var mitm = false           // redirigida al proxy de descifrado: el payload lo escribe el proxy en claro
    @Volatile var app: String = ""       // clave de aplicación (paquete)
    @Volatile var l7: String = if (proto == PROTO_TCP) "TCP" else "UDP"
    @Volatile var info: String? = null   // URL o consulta DNS
    @Volatile var state = ConnState.CONNECTING
    @Volatile var sent = 0L
    @Volatile var received = 0L
    @Volatile var sentPkts = 0
    @Volatile var recvPkts = 0
    @Volatile var last = start
    private val chunks = ArrayList<Chunk>()
    var stored = 0; private set
    @Volatile var truncated = false; private set

    fun addPayload(sent: Boolean, b: ByteArray, off: Int, len: Int, time: Long): Int = synchronized(chunks) {
        val take = minOf(len, MAX_PAYLOAD - stored)
        if (take < len) truncated = true
        if (take <= 0) return 0
        chunks += Chunk(sent, time, b.copyOfRange(off, off + take))
        stored += take
        take
    }

    fun payload(): List<Chunk> = synchronized(chunks) { chunks.toList() }
    fun dropPayload(): Int = synchronized(chunks) { val s = stored; if (s > 0) truncated = true; chunks.clear(); stored = 0; s }

    fun stream(sent: Boolean): ByteArray {
        val o = ByteArrayOutputStream()
        payload().forEach { if (it.sent == sent) o.write(it.data) }
        return o.toByteArray()
    }

    companion object { const val MAX_PAYLOAD = 512 * 1024 }
}

/** Volcado en formato PCAP con enlace RAW IP (abre directamente en Wireshark). */
class PcapWriter(private val out: OutputStream) {
    val bytes = AtomicLong()

    init {
        val h = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        h.putInt(0xa1b2c3d4.toInt()).putShort(2).putShort(4).putInt(0).putInt(0).putInt(65535).putInt(101)
        out.write(h.array()); bytes.addAndGet(24)
    }

    @Synchronized fun write(b: ByteArray, len: Int, timeMs: Long) {
        val h = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        h.putInt((timeMs / 1000).toInt()).putInt((timeMs % 1000 * 1000).toInt()).putInt(len).putInt(len)
        out.write(h.array()); out.write(b, 0, len)
        bytes.addAndGet(16L + len)
    }

    @Synchronized fun close() = out.close()
}
