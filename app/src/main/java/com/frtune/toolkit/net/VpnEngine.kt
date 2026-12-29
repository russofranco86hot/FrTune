package com.frtune.toolkit.net

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.util.ArrayDeque
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** Extremo TUN. [read] devuelve 0 si vence la espera y -1 si se cerró. */
interface Tun {
    fun read(buf: ByteArray): Int
    fun write(buf: ByteArray, len: Int)
}

/** Lo que el motor necesita de la plataforma. */
interface EngineHost {
    fun protect(ch: SocketChannel): Boolean
    fun protect(ch: DatagramChannel): Boolean
    fun uidOf(proto: Int, src: InetSocketAddress, dst: InetSocketAddress): Int
    fun target(addr: InetSocketAddress): InetSocketAddress = addr
    /** Si la conexión debe descifrarse, devuelve la dirección del proxy MITM (y marca c.mitm). */
    fun redirect(c: Conn): InetSocketAddress? = null
    /** Avisa del puerto local con el que la conexión redirigida llegará al proxy. */
    fun onRedirected(c: Conn, localPort: Int) {}
    fun onNew(c: Conn)
    fun isBlocked(c: Conn): Boolean
    val keepPayload: Boolean
    fun onPayloadStored(c: Conn, bytes: Int) {}
    val pcap: PcapWriter?
}

/**
 * Pila TCP/UDP en espacio de usuario: termina las conexiones que llegan por la interfaz TUN y las
 * reabre con sockets normales, observando los datos en ambos sentidos. Un único hilo con selector
 * gestiona todo el estado; otro hilo se limita a leer del TUN.
 */
class VpnEngine(private val tun: Tun, private val host: EngineHost, mtu: Int = 1500) {
    private data class Key(val proto: Int, val src: InetSocketAddress, val dst: InetSocketAddress)
    private class Seg(val seq: Long, val data: ByteArray?, val flags: Int) { val len get() = (data?.size ?: 0) + (if (flags and FIN != 0) 1 else 0) }

    private val selector = Selector.open()
    private val inbox = ArrayBlockingQueue<Packet>(1024)
    private val flows = HashMap<Key, Flow>()
    private val dnsNames = object : LinkedHashMap<String, String>(256, .75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, String>) = size > 4000
    }
    private val io = ByteBuffer.allocate(64 * 1024)
    private val maxSeg = mtu - 60
    private var nextId = 1L
    @Volatile private var running = false
    private val threads = ArrayList<Thread>()

    fun start() {
        running = true
        threads += Thread({ readLoop() }, "frtune-tun").apply { start() }
        threads += Thread({ mainLoop() }, "frtune-net").apply { start() }
    }

    fun stop() {
        running = false
        selector.wakeup()
        threads.forEach { if (it !== Thread.currentThread()) it.join(3000) }
    }

    private fun readLoop() {
        val buf = ByteArray(65535)
        while (running) {
            val n = try { tun.read(buf) } catch (e: IOException) { -1 }
            if (n < 0) { running = false; selector.wakeup(); break }
            if (n == 0) continue
            val p = Packet.parse(buf.copyOf(n), n) ?: continue
            while (running && !inbox.offer(p, 200, TimeUnit.MILLISECONDS)) selector.wakeup()
            selector.wakeup()
        }
    }

    private fun mainLoop() {
        var lastTick = 0L
        try {
            while (running) {
                selector.select(250)
                var budget = 512
                while (budget-- > 0) {
                    val p = inbox.poll() ?: break
                    host.pcap?.let { w -> runCatching { w.write(p.buf, p.len, System.currentTimeMillis()) } }
                    onPacket(p)
                }
                if (inbox.isNotEmpty()) selector.wakeup()
                val it = selector.selectedKeys().iterator()
                while (it.hasNext()) {
                    val k = it.next(); it.remove()
                    val f = k.attachment() as Flow
                    try { if (k.isValid) f.onReady(k) } catch (e: Exception) { f.fail() }
                }
                val now = System.currentTimeMillis()
                if (now - lastTick >= 250) {
                    lastTick = now
                    flows.values.toList().forEach { f -> try { f.tick(now) } catch (e: Exception) { f.fail() } }
                }
            }
        } finally {
            flows.values.toList().forEach { it.close(ConnState.CLOSED) }
            runCatching { selector.close() }
        }
    }

    private fun onPacket(p: Packet) {
        val src = InetSocketAddress(InetAddress.getByAddress(p.src), p.srcPort)
        val dst = InetSocketAddress(InetAddress.getByAddress(p.dst), p.dstPort)
        val key = Key(p.proto, src, dst)
        var f = flows[key]
        try {
            if (p.proto == PROTO_TCP) {
                val syn = p.flags and SYN != 0 && p.flags and ACK == 0
                if (f != null && syn && (f as TcpFlow).irs != p.seq) { f.close(ConnState.CLOSED); f = null }
                if (f == null) {
                    if (!syn) {
                        if (p.flags and RST == 0) emit(Packet.tcp(p.dst, p.src, p.dstPort, p.srcPort, p.ack, seqAdd(p.seq, p.payloadLen), RST or ACK, 0))
                        return
                    }
                    f = TcpFlow(key, p)
                    flows[key] = f
                    f.open()
                } else (f as TcpFlow).onPacket(p)
            } else {
                if (f == null) { f = UdpFlow(key, p); flows[key] = f; f.open() }
                (f as UdpFlow).onPacket(p)
            }
        } catch (e: Exception) { f?.fail() }
    }

    private fun emit(b: ByteArray) {
        host.pcap?.let { w -> runCatching { w.write(b, b.size, System.currentTimeMillis()) } }
        try { tun.write(b, b.size) } catch (_: IOException) { /* TUN saturado o cerrado: TCP retransmite */ }
    }

    private fun seqAdd(a: Long, n: Int) = (a + n) and 0xFFFFFFFFL
    private fun seqDiff(a: Long, b: Long) = (a - b).toInt()

    private abstract inner class Flow(val key: Key, p: Packet) {
        val local: ByteArray = p.src
        val remote: ByteArray = p.dst
        val conn = Conn(
            nextId++, p.proto, Packet.ipText(p.src), p.srcPort, Packet.ipText(p.dst), p.dstPort,
            host.uidOf(p.proto, key.src, key.dst), System.currentTimeMillis(),
        ).also { c -> c.host = dnsNames[Packet.ipText(p.dst)] }

        abstract fun open()
        abstract fun onReady(k: SelectionKey)
        abstract fun tick(now: Long)
        abstract fun fail()
        abstract fun close(state: ConnState)

        fun record(sent: Boolean, b: ByteArray, off: Int, len: Int) {
            val now = System.currentTimeMillis()
            conn.last = now
            if (sent) { conn.sent += len; conn.sentPkts++ } else { conn.received += len; conn.recvPkts++ }
            // En conexiones redirigidas al proxy MITM el payload es cifrado: lo escribe el proxy en claro.
            if (host.keepPayload && !conn.mitm) { val n = conn.addPayload(sent, b, off, len, now); if (n > 0) host.onPayloadStored(conn, n) }
        }
    }

    private inner class TcpFlow(key: Key, syn: Packet) : Flow(key, syn) {
        val irs = syn.seq
        private var rcvNxt = seqAdd(syn.seq, 1)
        private var sndNxt = Random.nextLong(0, 0xFFFFFFFFL)
        private var sndUna = sndNxt
        private val mss = minOf(syn.mss, maxSeg).coerceAtLeast(200)
        private val peerScale = syn.windowScale
        private var peerWnd = syn.window.toLong()
        private val ch: SocketChannel = SocketChannel.open()
        private var sk: SelectionKey? = null
        private val toServer = ArrayDeque<ByteBuffer>()
        private var queued = 0
        private val unacked = ArrayDeque<Seg>()
        private var lastProgress = 0L
        private var rto = 1000L
        private var dupAcks = 0
        private var clientFin = false
        private var shutdownDone = false
        private var serverFin = false
        private var established = false
        private var inspected = false
        private var helloBuf = ByteArray(0)

        override fun open() {
            host.onNew(conn)
            ch.configureBlocking(false)
            if (host.isBlocked(conn)) { reset(); close(ConnState.BLOCKED); return }
            ch.socket().tcpNoDelay = true
            if (!host.protect(ch)) { reset(); close(ConnState.FAILED); return }
            val redirected = host.redirect(conn)
            val done = ch.connect(redirected ?: host.target(key.dst))
            if (redirected != null) runCatching { host.onRedirected(conn, ch.socket().localPort) }
            sk = ch.register(selector, if (done) SelectionKey.OP_READ else SelectionKey.OP_CONNECT, this)
            if (done) connected()
        }

        private fun rcvWindow() = (RCV_BUF - queued).coerceAtLeast(0)
        private fun wndField() = if (peerScale >= 0) rcvWindow() shr MY_SCALE else minOf(rcvWindow(), 65535)

        private fun connected() {
            established = true
            conn.state = ConnState.OPEN
            val m = maxSeg
            val opts = if (peerScale >= 0) byteArrayOf(2, 4, (m shr 8).toByte(), m.toByte(), 1, 3, 3, MY_SCALE.toByte())
            else byteArrayOf(2, 4, (m shr 8).toByte(), m.toByte())
            synOpts = opts
            sendSynAck()
            sndNxt = seqAdd(sndNxt, 1)
            lastProgress = System.currentTimeMillis()
            updateInterest()
        }

        private var synOpts: ByteArray? = null
        private var synAcked = false
        private fun sendSynAck() = emit(Packet.tcp(remote, local, conn.dstPort, conn.srcPort, sndUna, rcvNxt, SYN or ACK, minOf(rcvWindow(), 65535), options = synOpts))

        fun onPacket(p: Packet) {
            conn.last = System.currentTimeMillis()
            if (p.flags and RST != 0) { close(if (clientFin || serverFin) ConnState.CLOSED else ConnState.RESET); return }
            if (p.flags and SYN != 0) { if (established && !synAcked) sendSynAck(); return }
            if (!established) return
            if (p.flags and ACK != 0) onAck(p)
            if (p.payloadLen > 0 || p.flags and FIN != 0) onData(p)
            pump()
        }

        private fun onAck(p: Packet) {
            val newWnd = p.window.toLong() shl peerScale.coerceAtLeast(0)
            val adv = seqDiff(p.ack, sndUna)
            if (adv > 0 && seqDiff(p.ack, sndNxt) <= 0) {
                sndUna = p.ack
                synAcked = true
                lastProgress = System.currentTimeMillis(); rto = 1000; dupAcks = 0
                while (unacked.isNotEmpty() && seqDiff(seqAdd(unacked.first().seq, unacked.first().len), sndUna) <= 0) unacked.removeFirst()
            } else if (adv == 0 && unacked.isNotEmpty() && p.payloadLen == 0 && newWnd == peerWnd) {
                if (++dupAcks == 3) retransmit()
            }
            peerWnd = newWnd
        }

        private fun onData(p: Packet) {
            val skip = seqDiff(rcvNxt, p.seq)
            // Hueco o segmento ya recibido: se repite el ACK
            if (skip < 0 || (skip > 0 && skip >= p.payloadLen + (if (p.flags and FIN != 0) 1 else 0))) { ack(); return }
            val len = p.payloadLen - skip
            if (len > 0) {
                if (clientFin) { ack(); return }
                if (len > rcvWindow()) { ack(); return }
                rcvNxt = seqAdd(rcvNxt, len)
                record(true, p.buf, p.payloadOff + skip, len)
                if (!inspect(p.buf, p.payloadOff + skip, len)) { reset(); close(ConnState.BLOCKED); return }
                toServer.add(ByteBuffer.wrap(p.buf, p.payloadOff + skip, len)); queued += len
            }
            if (p.flags and FIN != 0 && !clientFin) { rcvNxt = seqAdd(rcvNxt, 1); clientFin = true }
            flush()
            ack()
        }

        /** Identifica el protocolo con los primeros datos. Devuelve false si el destino está bloqueado. */
        private fun inspect(b: ByteArray, off: Int, len: Int): Boolean {
            if (inspected) return true
            helloBuf += b.copyOfRange(off, off + len)
            val h = helloBuf
            if (Tls.isHandshake(h, h.size)) {
                conn.l7 = if (conn.dstPort == 853) "DoT" else if (conn.dstPort == 443) "HTTPS" else "TLS"
                val sni = Tls.sni(h, h.size)
                // El ClientHello puede ocupar varios segmentos
                if (sni == null && h.size < minOf(16384, 5 + Packet.u16(h, 3))) return true
                if (sni != null) conn.host = sni
            } else if (Http.looksLikeRequest(h, h.size)) {
                conn.l7 = "HTTP"
                val m = Http.parse(h, true).firstOrNull()
                if (m != null && m.header("Host") == null && h.size < 8192 && m.truncated) return true
                m?.header("Host")?.let { conn.host = it.substringBefore(':') }
                conn.info = m?.let { "${it.method} http://${it.header("Host") ?: conn.dst}${it.path}" }
            }
            inspected = true; helloBuf = ByteArray(0)
            return !host.isBlocked(conn)
        }

        private fun flush() {
            while (toServer.isNotEmpty()) {
                val b = toServer.first()
                val n = ch.write(b); queued -= n
                if (b.hasRemaining()) break
                toServer.removeFirst()
            }
            if (clientFin && toServer.isEmpty() && !shutdownDone) { shutdownDone = true; runCatching { ch.shutdownOutput() } }
            updateInterest()
        }

        private fun inflight() = seqDiff(sndNxt, sndUna)
        private fun canSend() = minOf(peerWnd, SND_MAX.toLong()) - inflight()

        private fun pump() {
            if (!conn.state.let { it == ConnState.OPEN }) return
            if (serverFin && clientFin && inflight() == 0) { close(ConnState.CLOSED); return }
            updateInterest()
        }

        private fun updateInterest() {
            val k = sk ?: return
            if (!k.isValid) return
            var ops = 0
            if (!established) ops = SelectionKey.OP_CONNECT
            else {
                if (!serverFin && canSend() >= mss.toLong().coerceAtMost(maxOf(1, peerWnd / 2))) ops = ops or SelectionKey.OP_READ
                if (toServer.isNotEmpty()) ops = ops or SelectionKey.OP_WRITE
            }
            if (k.interestOps() != ops) k.interestOps(ops)
        }

        override fun onReady(k: SelectionKey) {
            if (k.isConnectable) { if (ch.finishConnect()) connected(); return }
            if (k.isWritable) { val full = rcvWindow() < mss; flush(); if (full && rcvWindow() >= mss) ack() }
            if (k.isValid && k.isReadable) readServer()
        }

        private fun readServer() {
            val room = canSend().coerceIn(0, io.capacity().toLong()).toInt()
            if (room <= 0) { updateInterest(); return }
            io.clear(); io.limit(room)
            val n = ch.read(io)
            if (n < 0) {
                serverFin = true
                val s = Seg(sndNxt, null, FIN or ACK)
                if (unacked.isEmpty()) lastProgress = System.currentTimeMillis()
                sndNxt = seqAdd(sndNxt, 1); unacked.add(s); send(s)
            } else if (n > 0) {
                record(false, io.array(), 0, n)
                if (unacked.isEmpty()) lastProgress = System.currentTimeMillis()
                var o = 0
                while (o < n) {
                    val l = minOf(mss, n - o)
                    val s = Seg(sndNxt, io.array().copyOfRange(o, o + l), if (o + l == n) PSH or ACK else ACK)
                    sndNxt = seqAdd(sndNxt, l); unacked.add(s); send(s)
                    o += l
                }
            }
            updateInterest()
        }

        private fun send(s: Seg) = emit(Packet.tcp(remote, local, conn.dstPort, conn.srcPort, s.seq, rcvNxt, s.flags, wndField(), s.data, 0, s.data?.size ?: 0))
        private fun ack() { if (conn.state == ConnState.OPEN) emit(Packet.tcp(remote, local, conn.dstPort, conn.srcPort, sndNxt, rcvNxt, ACK, wndField())) }
        private fun reset() = emit(Packet.tcp(remote, local, conn.dstPort, conn.srcPort, sndNxt, rcvNxt, RST or ACK, 0))

        private fun retransmit() { var bytes = 0; for (s in unacked) { send(s); bytes += s.len; if (bytes > 16 * 1024) break } }

        override fun tick(now: Long) {
            if (!established) { if (now - conn.start > 30_000) { reset(); close(ConnState.FAILED) }; return }
            if (inflight() > 0 && now - lastProgress > rto) {
                if (rto > 60_000) { reset(); close(ConnState.RESET); return }
                if (synAcked) retransmit() else sendSynAck()
                lastProgress = now; rto *= 2
            }
            val idle = now - conn.last
            if ((clientFin || serverFin) && idle > 120_000 || idle > 7_200_000) { reset(); close(ConnState.CLOSED) }
        }

        override fun fail() {
            if (conn.state == ConnState.OPEN || conn.state == ConnState.CONNECTING) reset()
            close(if (established) ConnState.RESET else ConnState.FAILED)
        }

        override fun close(state: ConnState) {
            if (flows[key] === this) flows.remove(key)
            if (conn.state == ConnState.OPEN || conn.state == ConnState.CONNECTING) conn.state = state
            sk?.cancel(); runCatching { ch.close() }
            toServer.clear(); unacked.clear(); queued = 0
        }
    }

    private inner class UdpFlow(key: Key, p: Packet) : Flow(key, p) {
        private val ch: DatagramChannel = DatagramChannel.open()
        private var blocked = false
        private val dns = conn.dstPort == 53

        override fun open() {
            conn.state = ConnState.OPEN
            when (conn.dstPort) { 53 -> conn.l7 = "DNS"; 443 -> conn.l7 = "QUIC"; 123 -> conn.l7 = "NTP"; 5353 -> conn.l7 = "mDNS"; 1900 -> conn.l7 = "SSDP" }
            host.onNew(conn)
            // Las consultas DNS suelen llegar en nombre del sistema: se filtran por dominio, no aquí
            blocked = !dns && host.isBlocked(conn)
            if (blocked) { conn.state = ConnState.BLOCKED; return }
            ch.configureBlocking(false)
            if (!host.protect(ch)) throw IOException("protect")
            ch.connect(host.target(key.dst))
            ch.register(selector, SelectionKey.OP_READ, this)
        }

        fun onPacket(p: Packet) {
            record(true, p.buf, p.payloadOff, p.payloadLen)
            if (dns) {
                val data = p.buf.copyOfRange(p.payloadOff, p.payloadOff + p.payloadLen)
                Dns.parse(data, data.size)?.let { q ->
                    conn.host = q.question; conn.info = "${q.typeName} ${q.question}"
                    if (host.isBlocked(conn)) {
                        val r = Dns.nxdomain(data, data.size)
                        emit(Packet.udp(remote, local, conn.dstPort, conn.srcPort, r, r.size))
                        conn.state = ConnState.BLOCKED; return
                    }
                }
            }
            if (blocked) return
            try { ch.write(ByteBuffer.wrap(p.buf, p.payloadOff, p.payloadLen)) } catch (_: IOException) { /* UDP admite pérdidas */ }
        }

        override fun onReady(k: SelectionKey) {
            repeat(32) {
                io.clear()
                val n = try { ch.read(io) } catch (e: IOException) { fail(); return }
                if (n <= 0) return
                record(false, io.array(), 0, n)
                if (dns) Dns.parse(io.array(), n)?.let { m ->
                    if (m.response) m.answers.forEach { (_, a) -> dnsNames[Packet.ipText(a)] = m.question }
                }
                emit(Packet.udp(remote, local, conn.dstPort, conn.srcPort, io.array(), n))
            }
        }

        override fun tick(now: Long) { if (now - conn.last > (if (dns) 10_000 else 90_000)) close(ConnState.CLOSED) }
        override fun fail() = close(ConnState.FAILED)
        override fun close(state: ConnState) {
            if (flows[key] === this) flows.remove(key)
            if (conn.state == ConnState.OPEN) conn.state = state
            runCatching { ch.close() }
        }
    }

    private companion object {
        const val RCV_BUF = 256 * 1024
        const val SND_MAX = 256 * 1024
        const val MY_SCALE = 4
    }
}
