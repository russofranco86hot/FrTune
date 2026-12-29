package com.frtune.toolkit.nfc

import android.net.Uri
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import java.nio.ByteBuffer
import java.nio.charset.Charset

enum class FieldKind { TEXT, MULTILINE, NUMBER, PHONE, EMAIL, URL, APP, CHOICE }
class FieldSpec(val label: String, val kind: FieldKind = FieldKind.TEXT, val required: Boolean = true, val choices: List<Pair<String, String>> = emptyList(), val default: String = "")

private fun f(l: String, k: FieldKind = FieldKind.TEXT, req: Boolean = true, def: String = "") = FieldSpec(l, k, req, default = def)
private fun choice(l: String, vararg c: Pair<String, String>) = FieldSpec(l, FieldKind.CHOICE, choices = c.toList(), default = c[0].first)

enum class RecordKind(val label: String, val fields: List<FieldSpec>, val build: (List<String>) -> NdefRecord) {
    TEXT("Texto", listOf(f("Texto", FieldKind.MULTILINE)), { NdefRecord.createTextRecord("es", it[0]) }),
    URL("Página web / URI", listOf(f("Dirección", FieldKind.URL, def = "https://")), { NdefRecord.createUri(it[0].let { u -> if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(u)) u else "https://$u" }) }),
    SOCIAL("Red social", listOf(choice("Red", *SOCIALS.map { it.first to it.first }.toTypedArray()), f("Usuario")), { NdefRecord.createUri(socialUrl(it[0], it[1])) }),
    PHONE("Teléfono", listOf(f("Número", FieldKind.PHONE)), { NdefRecord.createUri(Uri.fromParts("tel", it[0], null)) }),
    SMS("SMS", listOf(f("Número", FieldKind.PHONE), f("Mensaje", FieldKind.MULTILINE, false)), { NdefRecord.createUri("sms:${it[0]}?body=${Uri.encode(it[1])}") }),
    MAIL("Correo", listOf(f("Para", FieldKind.EMAIL), f("Asunto", req = false), f("Mensaje", FieldKind.MULTILINE, false)), { NdefRecord.createUri("mailto:${it[0]}?subject=${Uri.encode(it[1])}&body=${Uri.encode(it[2])}") }),
    CONTACT("Contacto", listOf(f("Nombre"), f("Empresa", req = false), f("Teléfono", FieldKind.PHONE, false), f("Correo", FieldKind.EMAIL, false), f("Web", FieldKind.URL, false), f("Dirección", req = false)),
        { NdefRecord.createMime("text/vcard", vcard(it[0], it[1], it[2], it[3], it[4], it[5]).toByteArray()) }),
    GEO("Ubicación", listOf(f("Latitud", FieldKind.TEXT), f("Longitud", FieldKind.TEXT)), { NdefRecord.createUri("geo:${coord(it[0], 90.0)},${coord(it[1], 180.0)}") }),
    ADDRESS("Dirección postal", listOf(f("Dirección", FieldKind.MULTILINE)), { NdefRecord.createUri("geo:0,0?q=${Uri.encode(it[0])}") }),
    WIFI("Red Wi‑Fi", listOf(f("Nombre (SSID)"), choice("Seguridad", "wpa" to "WPA/WPA2", "wpa3" to "WPA2/WPA3", "open" to "Abierta"), f("Contraseña", req = false)), { wifi(it[0], it[1], it[2]) }),
    BLUETOOTH("Vincular Bluetooth", listOf(f("Dirección MAC")), { bluetooth(it[0]) }),
    APP("Abrir aplicación", listOf(f("Aplicación", FieldKind.APP)), { NdefRecord.createApplicationRecord(it[0]) }),
    MIME("Datos personalizados", listOf(f("Tipo MIME", def = "text/plain"), f("Contenido", FieldKind.MULTILINE)), { NdefRecord.createMime(it[0], it[1].toByteArray()) }),
}

val SOCIALS = listOf(
    "Instagram" to "https://instagram.com/%s", "Facebook" to "https://facebook.com/%s", "X" to "https://x.com/%s", "TikTok" to "https://www.tiktok.com/@%s",
    "WhatsApp" to "https://wa.me/%s", "Telegram" to "https://t.me/%s", "YouTube" to "https://www.youtube.com/@%s", "LinkedIn" to "https://www.linkedin.com/in/%s",
    "GitHub" to "https://github.com/%s", "Threads" to "https://www.threads.net/@%s", "Snapchat" to "https://www.snapchat.com/add/%s", "Twitch" to "https://www.twitch.tv/%s",
    "Pinterest" to "https://www.pinterest.com/%s", "Reddit" to "https://www.reddit.com/user/%s", "Discord" to "https://discord.gg/%s", "Spotify" to "https://open.spotify.com/user/%s",
)

fun socialUrl(net: String, user: String): String {
    val u = user.trim()
    if (u.startsWith("http")) return u
    val id = if (net == "WhatsApp") u.filter { it.isDigit() } else u.trimStart('@')
    return SOCIALS.first { it.first == net }.second.replace("%s", Uri.encode(id))
}

private fun coord(s: String, max: Double): String {
    val v = s.trim().replace(',', '.').toDoubleOrNull()
    require(v != null && v in -max..max) { "Coordenada no válida: $s" }
    return v.toString()
}

fun vcard(name: String, org: String, tel: String, mail: String, web: String, adr: String): String {
    fun e(s: String) = s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\n", "\\n")
    val parts = name.trim().split(' ', limit = 2)
    return buildString {
        append("BEGIN:VCARD\r\nVERSION:3.0\r\nN:${e(parts.getOrElse(1) { "" })};${e(parts[0])};;;\r\nFN:${e(name.trim())}\r\n")
        if (org.isNotBlank()) append("ORG:${e(org)}\r\n")
        if (tel.isNotBlank()) append("TEL;TYPE=CELL:$tel\r\n")
        if (mail.isNotBlank()) append("EMAIL:$mail\r\n")
        if (web.isNotBlank()) append("URL:$web\r\n")
        if (adr.isNotBlank()) append("ADR:;;${e(adr)};;;;\r\n")
        append("END:VCARD\r\n")
    }
}

private fun tlv(type: Int, v: ByteArray): ByteArray = ByteBuffer.allocate(4 + v.size).putShort(type.toShort()).putShort(v.size.toShort()).put(v).array()
private fun s(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())

private fun wifi(ssid: String, sec: String, pass: String): NdefRecord {
    require(sec == "open" || pass.length in 8..64) { "La contraseña debe tener entre 8 y 64 caracteres" }
    val open = sec == "open"
    val cred = tlv(0x1026, byteArrayOf(1)) + tlv(0x1045, ssid.toByteArray()) + tlv(0x1003, s(if (open) 0x0001 else if (sec == "wpa3") 0x0020 else 0x0022)) +
        tlv(0x100F, s(if (open) 0x0001 else 0x000C)) + tlv(0x1027, (if (open) "" else pass).toByteArray()) + tlv(0x1020, ByteArray(6) { -1 })
    return NdefRecord.createMime("application/vnd.wfa.wsc", tlv(0x100E, cred))
}

private fun bluetooth(mac: String): NdefRecord {
    val b = mac.trim().split(':', '-').mapNotNull { it.toIntOrNull(16)?.toByte() }
    require(b.size == 6) { "MAC no válida. Ejemplo: 00:11:22:AA:BB:CC" }
    return NdefRecord.createMime("application/vnd.bluetooth.ep.oob", byteArrayOf(8, 0) + b.reversed().toByteArray())
}

class Decoded(val title: String, val text: String, val uri: String? = null)

object RecordReader {
    fun decode(r: NdefRecord): Decoded = runCatching {
        r.toUri()?.takeIf { r.tnf != NdefRecord.TNF_MIME_MEDIA }?.let { u ->
            val s = u.toString()
            if (s.startsWith("vnd.android.nfc")) return@let null
            return Decoded(when (u.scheme) { "tel" -> "Teléfono"; "sms", "smsto" -> "SMS"; "mailto" -> "Correo"; "geo" -> "Ubicación"; else -> "Enlace" }, s, s)
        }
        if (r.tnf == NdefRecord.TNF_WELL_KNOWN && r.type.contentEquals(NdefRecord.RTD_TEXT)) {
            val st = r.payload[0].toInt()
            val ll = st and 0x3F
            val cs: Charset = if (st and 0x80 == 0) Charsets.UTF_8 else Charsets.UTF_16
            return Decoded("Texto (${String(r.payload, 1, ll, Charsets.US_ASCII)})", String(r.payload, 1 + ll, r.payload.size - 1 - ll, cs))
        }
        if (r.tnf == NdefRecord.TNF_EMPTY) return Decoded("Registro vacío", "")
        val mime = r.toMimeType()
        when {
            mime == "application/vnd.wfa.wsc" -> Decoded("Red Wi‑Fi", wsc(r.payload))
            mime == Tasks.MIME -> Decoded("Tareas de FrTune", Tasks.decode(r.payload).joinToString("\n") { it.describe() })
            mime == "application/vnd.bluetooth.ep.oob" && r.payload.size >= 8 -> Decoded("Bluetooth", r.payload.copyOfRange(2, 8).reversed().joinToString(":") { "%02X".format(it) })
            mime != null -> Decoded(mime, if (mime.startsWith("text/") || mime.endsWith("json")) String(r.payload) else hexLine(r.payload))
            r.tnf == NdefRecord.TNF_EXTERNAL_TYPE && String(r.type) == "android.com:pkg" -> Decoded("Aplicación Android", String(r.payload))
            r.tnf == NdefRecord.TNF_EXTERNAL_TYPE -> Decoded(String(r.type), hexLine(r.payload))
            else -> Decoded("Tipo ${r.tnf} ${String(r.type)}", hexLine(r.payload))
        }
    }.getOrElse { Decoded("Registro no reconocido", hexLine(r.payload)) }

    private fun wsc(b: ByteArray): String {
        val out = ArrayList<String>()
        fun walk(d: ByteArray) {
            val bb = ByteBuffer.wrap(d)
            while (bb.remaining() >= 4) {
                val t = bb.short.toInt() and 0xFFFF; val l = bb.short.toInt() and 0xFFFF
                if (l > bb.remaining()) return
                val v = ByteArray(l).also { bb.get(it) }
                when (t) { 0x100E -> walk(v); 0x1045 -> out += "SSID: ${String(v)}"; 0x1027 -> out += "Contraseña: ${String(v)}" }
            }
        }
        walk(b)
        return out.joinToString("\n")
    }
}

fun hexLine(b: ByteArray, sep: String = " ") = b.joinToString(sep) { "%02X".format(it) }
fun unhex(s: String): ByteArray {
    val h = s.filter { !it.isWhitespace() && it != ':' }
    require(h.length % 2 == 0 && h.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) { "Hexadecimal no válido" }
    return ByteArray(h.length / 2) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

fun message(records: List<NdefRecord>) = NdefMessage(records.toTypedArray())
