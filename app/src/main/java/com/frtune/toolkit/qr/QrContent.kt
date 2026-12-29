package com.frtune.toolkit.qr

import android.net.Uri
import com.frtune.toolkit.nfc.FieldKind
import com.frtune.toolkit.nfc.FieldSpec
import com.frtune.toolkit.nfc.SOCIALS
import com.frtune.toolkit.nfc.socialUrl
import com.frtune.toolkit.nfc.vcard

private fun f(l: String, k: FieldKind = FieldKind.TEXT, req: Boolean = true, def: String = "") = FieldSpec(l, k, req, default = def)
private fun ch(l: String, vararg c: Pair<String, String>) = FieldSpec(l, FieldKind.CHOICE, choices = c.toList(), default = c[0].first)

enum class QrKind(val label: String, val fields: List<FieldSpec>, val build: (List<String>) -> String) {
    URL("Sitio web", listOf(f("Dirección", FieldKind.URL)), { it[0].trim().let { u -> if ("://" in u) u else "https://$u" } }),
    TEXT("Texto", listOf(f("Texto", FieldKind.MULTILINE)), { it[0] }),
    WIFI("Wi‑Fi", listOf(f("Nombre de la red"), ch("Seguridad", "WPA" to "WPA/WPA2/WPA3", "WEP" to "WEP", "nopass" to "Abierta"), f("Contraseña", req = false), ch("Red oculta", "false" to "No", "true" to "Sí")),
        { "WIFI:T:${it[1]};S:${wesc(it[0])};" + (if (it[1] != "nopass") "P:${wesc(it[2])};" else "") + (if (it[3] == "true") "H:true;" else "") + ";" }),
    CONTACT("Contacto", listOf(f("Nombre"), f("Empresa", req = false), f("Teléfono", FieldKind.PHONE, false), f("Correo", FieldKind.EMAIL, false), f("Web", FieldKind.URL, false), f("Dirección", req = false)), { vcard(it[0], it[1], it[2], it[3], it[4], it[5]) }),
    PHONE("Teléfono", listOf(f("Número", FieldKind.PHONE)), { "tel:${it[0].filter { c -> !c.isWhitespace() }}" }),
    SOCIAL("Red social", listOf(ch("Red", *SOCIALS.map { it.first to it.first }.toTypedArray()), f("Usuario o enlace")), { socialUrl(it[0], it[1]) }),
    WHATSAPP("WhatsApp", listOf(f("Número con prefijo", FieldKind.PHONE), f("Mensaje", FieldKind.MULTILINE, false)), { "https://wa.me/${it[0].filter { c -> c.isDigit() }}" + if (it[1].isBlank()) "" else "?text=${Uri.encode(it[1])}" }),
    SMS("SMS", listOf(f("Número", FieldKind.PHONE), f("Mensaje", FieldKind.MULTILINE, false)), { "SMSTO:${it[0]}:${it[1]}" }),
    MAIL("Correo", listOf(f("Para", FieldKind.EMAIL), f("Asunto", req = false), f("Mensaje", FieldKind.MULTILINE, false)), { "mailto:${it[0]}?subject=${Uri.encode(it[1])}&body=${Uri.encode(it[2])}" }),
    GEO("Ubicación", listOf(f("Latitud"), f("Longitud")), { "geo:${it[0].replace(',', '.')},${it[1].replace(',', '.')}" }),
    EVENT("Evento", listOf(f("Título"), f("Inicio (AAAA-MM-DD HH:MM)"), f("Fin (AAAA-MM-DD HH:MM)"), f("Lugar", req = false)),
        { "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nBEGIN:VEVENT\r\nSUMMARY:${it[0]}\r\nDTSTART:${stamp(it[1])}\r\nDTEND:${stamp(it[2])}\r\n" + (if (it[3].isBlank()) "" else "LOCATION:${it[3]}\r\n") + "END:VEVENT\r\nEND:VCALENDAR" }),
}

private fun wesc(s: String) = s.replace(Regex("""([\\;,:"])"""), """\\$1""")
private fun stamp(s: String): String {
    val m = Regex("""(\d{4})-(\d{2})-(\d{2})[ T](\d{2}):(\d{2})""").matchEntire(s.trim()) ?: throw IllegalArgumentException("Fecha no válida. Ejemplo: 2027-01-31 18:30")
    val (y, mo, d, h, mi) = m.destructured
    return "$y$mo${d}T$h${mi}00"
}

class WifiQr(val ssid: String, val type: String, val pass: String)
/** Interpreta WIFI:T:…;S:…;P:…;; respetando los caracteres escapados. */
fun parseWifi(s: String): WifiQr? {
    if (!s.startsWith("WIFI:", true)) return null
    val out = HashMap<String, String>(); val cur = StringBuilder(); var i = 5; var key = ""
    while (i < s.length) {
        val c = s[i]
        when {
            c == '\\' && i + 1 < s.length -> { cur.append(s[++i]) }
            c == ':' && key.isEmpty() -> { key = cur.toString().uppercase(); cur.clear() }
            c == ';' -> { if (key.isNotEmpty()) out[key] = cur.toString(); key = ""; cur.clear() }
            else -> cur.append(c)
        }
        i++
    }
    return WifiQr(out["S"] ?: return null, out["T"] ?: "nopass", out["P"] ?: "")
}
