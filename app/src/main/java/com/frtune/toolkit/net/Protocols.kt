package com.frtune.toolkit.net

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/** Extrae el nombre de servidor (SNI) de un ClientHello TLS. */
object Tls {
    fun isHandshake(b: ByteArray, len: Int) = len >= 6 && b[0].toInt() == 0x16 && b[1].toInt() == 3 && b[5].toInt() == 1

    fun sni(b: ByteArray, len: Int): String? = runCatching {
        if (!isHandshake(b, len)) return null
        var p = 5 + 4 + 2 + 32
        p += 1 + (b[p].toInt() and 0xFF)
        p += 2 + Packet.u16(b, p)
        p += 1 + (b[p].toInt() and 0xFF)
        val end = minOf(len, p + 2 + Packet.u16(b, p))
        p += 2
        while (p + 4 <= end) {
            val type = Packet.u16(b, p)
            val l = Packet.u16(b, p + 2)
            if (type == 0) {
                val n = Packet.u16(b, p + 7)
                if (p + 9 + n > len) return null
                return String(b, p + 9, n, Charsets.US_ASCII)
            }
            p += 4 + l
        }
        null
    }.getOrNull()
}

class DnsMessage(val response: Boolean, val question: String, val qtype: Int, val rcode: Int, val answers: List<Pair<String, ByteArray>>) {
    val typeName get() = mapOf(1 to "A", 28 to "AAAA", 5 to "CNAME", 15 to "MX", 16 to "TXT", 65 to "HTTPS", 12 to "PTR", 33 to "SRV", 2 to "NS")[qtype] ?: "TYPE$qtype"
}

object Dns {
    fun parse(b: ByteArray, len: Int): DnsMessage? = runCatching {
        if (len < 12 || Packet.u16(b, 4) != 1) return null
        val fl = Packet.u16(b, 2)
        val (name, p0) = name(b, 12, len)
        var p = p0
        val qtype = Packet.u16(b, p); p += 4
        val answers = ArrayList<Pair<String, ByteArray>>()
        repeat(Packet.u16(b, 6)) {
            val (n, q) = name(b, p, len)
            val type = Packet.u16(b, q)
            val rl = Packet.u16(b, q + 8)
            if (q + 10 + rl > len) return@repeat
            if ((type == 1 && rl == 4) || (type == 28 && rl == 16)) answers += n to b.copyOfRange(q + 10, q + 10 + rl)
            p = q + 10 + rl
        }
        DnsMessage(fl and 0x8000 != 0, name, qtype, fl and 0xF, answers)
    }.getOrNull()

    private fun name(b: ByteArray, start: Int, len: Int): Pair<String, Int> {
        val sb = StringBuilder()
        var p = start
        var next = -1
        var jumps = 0
        while (true) {
            require(p < len)
            val l = b[p].toInt() and 0xFF
            if (l == 0) { p++; break }
            if (l and 0xC0 == 0xC0) {
                require(++jumps < 20)
                if (next < 0) next = p + 2
                p = Packet.u16(b, p) and 0x3FFF
                continue
            }
            require(p + 1 + l <= len)
            if (sb.isNotEmpty()) sb.append('.')
            sb.append(String(b, p + 1, l, Charsets.US_ASCII))
            p += 1 + l
        }
        return sb.toString() to (if (next >= 0) next else p)
    }

    /** Respuesta NXDOMAIN para una consulta bloqueada. */
    fun nxdomain(query: ByteArray, len: Int): ByteArray {
        val r = query.copyOf(len)
        r[2] = (r[2].toInt() or 0x80).toByte()
        r[3] = (0x80 or 3).toByte()
        for (i in 6..11) r[i] = 0
        // Sólo se conserva la pregunta (se descarta EDNS)
        val end = runCatching { name(query, 12, len).second + 4 }.getOrDefault(len)
        return r.copyOf(minOf(end, len))
    }
}

class HttpMessage(
    val request: Boolean, val startLine: String, val headers: List<Pair<String, String>>, val body: ByteArray, val truncated: Boolean,
) {
    fun header(n: String) = headers.firstOrNull { it.first.equals(n, true) }?.second
    val method get() = startLine.substringBefore(' ')
    val path get() = startLine.split(' ').getOrElse(1) { "" }
    val status get() = startLine.split(' ').getOrNull(1)?.toIntOrNull() ?: 0

    /** Cuerpo ya descomprimido (gzip/deflate); se detiene con lo que haya si está truncado. */
    val decodedBody: ByteArray by lazy {
        when (header("Content-Encoding")?.trim()?.lowercase()) {
            "gzip", "x-gzip" -> drain { GZIPInputStream(ByteArrayInputStream(body)) }
            "deflate" -> drain { InflaterInputStream(ByteArrayInputStream(body)) }
                .takeIf { it.isNotEmpty() } ?: drain { InflaterInputStream(ByteArrayInputStream(body), Inflater(true)) }
            else -> body
        }
    }

    private fun drain(open: () -> java.io.InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        runCatching {
            open().use { s ->
                val t = ByteArray(8192)
                while (out.size() < MAX_BODY) { val n = s.read(t); if (n < 0) break; out.write(t, 0, n) }
            }
        }
        return out.toByteArray()
    }

    private companion object { const val MAX_BODY = 8 * 1024 * 1024 }
}

object Http {
    private val METHODS = listOf("GET ", "POST ", "PUT ", "HEAD ", "DELETE ", "OPTIONS ", "PATCH ", "CONNECT ", "TRACE ")

    fun looksLikeRequest(b: ByteArray, len: Int): Boolean {
        val s = String(b, 0, minOf(len, 8), Charsets.ISO_8859_1)
        return METHODS.any { s.startsWith(it) }
    }

    /** Divide un flujo de una dirección en mensajes HTTP/1.x (soporta keep-alive y chunked). */
    fun parse(stream: ByteArray, request: Boolean, methods: List<String> = emptyList()): List<HttpMessage> {
        val out = ArrayList<HttpMessage>()
        var p = 0
        while (p < stream.size) {
            val he = indexOf(stream, "\r\n\r\n".toByteArray(), p)
            val headEnd = if (he < 0) stream.size else he
            val lines = String(stream, p, headEnd - p, Charsets.ISO_8859_1).split("\r\n")
            val start = lines[0]
            if (!(if (request) start.contains(" HTTP/1") || METHODS.any { start.startsWith(it) } else start.startsWith("HTTP/1"))) break
            val headers = lines.drop(1).filter { ':' in it }.map { it.substringBefore(':').trim() to it.substringAfter(':').trim() }
            if (he < 0) { out += HttpMessage(request, start, headers, ByteArray(0), true); break }
            fun h(n: String) = headers.firstOrNull { it.first.equals(n, true) }?.second
            p = he + 4
            val status = if (request) 0 else start.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
            // Las respuestas 1xx no consumen una petición
            val answered = out.count { it.status >= 200 }
            val noBody = !request && (status in 100..199 || status == 204 || status == 304 || methods.getOrNull(answered) == "HEAD")
            val cl = h("Content-Length")?.toLongOrNull()
            when {
                noBody -> out += HttpMessage(request, start, headers, ByteArray(0), false)
                h("Transfer-Encoding")?.contains("chunked", true) == true -> {
                    val body = ByteArrayOutputStream()
                    var complete = false
                    while (p < stream.size) {
                        val le = indexOf(stream, "\r\n".toByteArray(), p)
                        if (le < 0) { p = stream.size; break }
                        val n = String(stream, p, le - p, Charsets.US_ASCII).substringBefore(';').trim().toIntOrNull(16)
                        if (n == null || n < 0) { p = stream.size; break }
                        p = le + 2
                        if (n == 0) {
                            // Salta trailers opcionales hasta la línea vacía
                            while (true) {
                                val e = indexOf(stream, "\r\n".toByteArray(), p)
                                if (e < 0) { p = stream.size; break }
                                val empty = e == p
                                p = e + 2
                                if (empty) break
                            }
                            complete = true; break
                        }
                        val take = minOf(n, stream.size - p)
                        body.write(stream, p, take)
                        p += take
                        if (take < n) break
                        p = minOf(p + 2, stream.size)
                    }
                    out += HttpMessage(request, start, headers, body.toByteArray(), !complete)
                }
                cl != null -> {
                    val take = minOf(cl.coerceAtLeast(0), (stream.size - p).toLong()).toInt()
                    out += HttpMessage(request, start, headers, stream.copyOfRange(p, p + take), take < cl)
                    p += take
                }
                request -> out += HttpMessage(request, start, headers, ByteArray(0), false)
                else -> { out += HttpMessage(request, start, headers, stream.copyOfRange(p, stream.size), false); p = stream.size }
            }
        }
        return out
    }

    private fun indexOf(b: ByteArray, pat: ByteArray, from: Int): Int {
        var i = from
        outer@ while (i <= b.size - pat.size) {
            for (j in pat.indices) if (b[i + j] != pat[j]) { i++; continue@outer }
            return i
        }
        return -1
    }
}
