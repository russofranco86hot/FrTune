package com.frtune.toolkit.net

import java.net.InetAddress
import java.nio.ByteBuffer

const val PROTO_TCP = 6
const val PROTO_UDP = 17

const val FIN = 0x01
const val SYN = 0x02
const val RST = 0x04
const val PSH = 0x08
const val ACK = 0x10

/** Vista de sólo lectura de un paquete IPv4/IPv6 con TCP o UDP. */
class Packet private constructor(val buf: ByteArray, val len: Int) {
    var version = 0; private set
    var proto = 0; private set
    lateinit var src: ByteArray private set
    lateinit var dst: ByteArray private set
    var srcPort = 0; private set
    var dstPort = 0; private set
    var seq = 0L; private set
    var ack = 0L; private set
    var flags = 0; private set
    var window = 0; private set
    var mss = 536; private set
    var windowScale = -1; private set
    var payloadOff = 0; private set
    var payloadLen = 0; private set

    companion object {
        fun parse(buf: ByteArray, len: Int): Packet? {
            if (len < 20) return null
            val p = Packet(buf, len)
            p.version = (buf[0].toInt() ushr 4) and 0xF
            var off: Int
            val end: Int
            when (p.version) {
                4 -> {
                    off = (buf[0].toInt() and 0xF) * 4
                    end = u16(buf, 2)
                    // Los fragmentos IP no se reensamblan
                    if (u16(buf, 6) and 0x3FFF != 0) return null
                    p.proto = buf[9].toInt() and 0xFF
                    p.src = buf.copyOfRange(12, 16); p.dst = buf.copyOfRange(16, 20)
                }
                6 -> {
                    if (len < 40) return null
                    off = 40
                    end = 40 + u16(buf, 4)
                    p.proto = buf[6].toInt() and 0xFF
                    p.src = buf.copyOfRange(8, 24); p.dst = buf.copyOfRange(24, 40)
                    while (p.proto == 0 || p.proto == 43 || p.proto == 60) {
                        if (off + 8 > len) return null
                        p.proto = buf[off].toInt() and 0xFF
                        off += ((buf[off + 1].toInt() and 0xFF) + 1) * 8
                    }
                }
                else -> return null
            }
            if (end > len) return null
            when (p.proto) {
                PROTO_TCP -> {
                    if (off + 20 > end) return null
                    p.seq = u32(buf, off + 4); p.ack = u32(buf, off + 8)
                    val hl = ((buf[off + 12].toInt() ushr 4) and 0xF) * 4
                    if (hl < 20 || off + hl > end) return null
                    p.flags = buf[off + 13].toInt() and 0x3F
                    p.window = u16(buf, off + 14)
                    if (p.flags and SYN != 0) p.parseOptions(off + 20, off + hl)
                    p.payloadOff = off + hl
                }
                PROTO_UDP -> {
                    if (off + 8 > end) return null
                    p.payloadOff = off + 8
                }
                else -> return null
            }
            p.srcPort = u16(buf, off); p.dstPort = u16(buf, off + 2)
            p.payloadLen = end - p.payloadOff
            return p
        }

        fun u16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
        fun u32(b: ByteArray, o: Int) = (u16(b, o).toLong() shl 16) or u16(b, o + 2).toLong()

        /** Construye un paquete IP+TCP. src/dst son los del paquete resultante. */
        fun tcp(
            src: ByteArray, dst: ByteArray, sport: Int, dport: Int, seq: Long, ack: Long, flags: Int, window: Int,
            data: ByteArray? = null, dOff: Int = 0, dLen: Int = 0, options: ByteArray? = null,
        ): ByteArray {
            val optLen = options?.size ?: 0
            val l4 = 20 + optLen + dLen
            val b = ip(src, dst, PROTO_TCP, l4)
            val o = b.position()
            b.putShort(sport.toShort()).putShort(dport.toShort()).putInt(seq.toInt()).putInt(ack.toInt())
            b.put((((20 + optLen) / 4) shl 4).toByte()).put(flags.toByte()).putShort(window.toShort())
            b.putShort(0).putShort(0)
            if (options != null) b.put(options)
            if (data != null && dLen > 0) b.put(data, dOff, dLen)
            return finish(b, src, dst, PROTO_TCP, o, l4, 16)
        }

        fun udp(src: ByteArray, dst: ByteArray, sport: Int, dport: Int, data: ByteArray, dLen: Int): ByteArray {
            val l4 = 8 + dLen
            val b = ip(src, dst, PROTO_UDP, l4)
            val o = b.position()
            b.putShort(sport.toShort()).putShort(dport.toShort()).putShort(l4.toShort()).putShort(0)
            b.put(data, 0, dLen)
            return finish(b, src, dst, PROTO_UDP, o, l4, 6)
        }

        private fun ip(src: ByteArray, dst: ByteArray, proto: Int, l4: Int): ByteBuffer {
            if (src.size == 4) {
                val b = ByteBuffer.allocate(20 + l4)
                b.put(0x45).put(0).putShort((20 + l4).toShort()).putShort(0).putShort(0x4000)
                b.put(64).put(proto.toByte()).putShort(0).put(src).put(dst)
                b.putShort(10, fold(sum(b.array(), 0, 20, 0)).toShort())
                return b
            }
            val b = ByteBuffer.allocate(40 + l4)
            b.putInt(0x60000000).putShort(l4.toShort()).put(proto.toByte()).put(64).put(src).put(dst)
            return b
        }

        private fun finish(b: ByteBuffer, src: ByteArray, dst: ByteArray, proto: Int, o: Int, l4: Int, ckOff: Int): ByteArray {
            var s = sum(src, 0, src.size, 0)
            s = sum(dst, 0, dst.size, s) + proto + l4
            var ck = fold(sum(b.array(), o, l4, s))
            if (proto == PROTO_UDP && ck == 0) ck = 0xFFFF
            b.putShort(o + ckOff, ck.toShort())
            return b.array()
        }

        private fun sum(b: ByteArray, off: Int, len: Int, init: Long): Long {
            var s = init
            var i = off
            val end = off + len
            while (i + 1 < end) { s += u16(b, i); i += 2 }
            if (i < end) s += (b[i].toInt() and 0xFF) shl 8
            return s
        }

        private fun fold(sum: Long): Int {
            var s = sum
            while (s ushr 16 != 0L) s = (s and 0xFFFF) + (s ushr 16)
            return (s.inv() and 0xFFFF).toInt()
        }

        fun ipText(a: ByteArray): String = InetAddress.getByAddress(a).hostAddress ?: "?"
    }

    private fun parseOptions(from: Int, to: Int) {
        var i = from
        while (i < to) {
            val kind = buf[i].toInt()
            if (kind == 0) return
            if (kind == 1) { i++; continue }
            if (i + 1 >= to) return
            val l = buf[i + 1].toInt() and 0xFF
            if (l < 2 || i + l > to) return
            if (kind == 2 && l == 4) mss = u16(buf, i + 2)
            if (kind == 3 && l == 3) windowScale = minOf(buf[i + 2].toInt() and 0xFF, 14)
            i += l
        }
    }
}
