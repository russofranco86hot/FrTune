package com.frtune.toolkit.nfc

import android.nfc.FormatException
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.Tag
import android.nfc.tech.*
import java.io.IOException

class TagReport(
    val uid: String, val type: String, val techs: List<String>, val details: List<Pair<String, String>>, val message: NdefMessage?, val memory: String?,
)

/** Operaciones sobre la etiqueta presente. Se invocan desde el hilo del lector NFC. */
object TagOps {
    private val KEYS = listOf(
        MifareClassic.KEY_DEFAULT, MifareClassic.KEY_MIFARE_APPLICATION_DIRECTORY, MifareClassic.KEY_NFC_FORUM, ByteArray(6), unhex("B0B1B2B3B4B5"), unhex("4D3A99C351DD"), unhex("1A982C7E459A"), unhex("AABBCCDDEEFF"),
    )

    private inline fun <T : TagTechnology, R> T.on(block: (T) -> R): R { connect(); return try { block(this) } finally { runCatching { close() } } }

    /** NTAG21x según GET_VERSION: nombre, última página de usuario y primera de configuración. */
    private class Ntag(val name: String, val pages: Int, val cfg: Int)
    private fun ntag(a: NfcA): Ntag? {
        val v = runCatching { a.transceive(byteArrayOf(0x60)) }.getOrNull() ?: return null
        if (v.size < 8) return null
        return when (v[2].toInt() to v[6].toInt()) {
            4 to 0x0B -> Ntag("NTAG210", 20, 0x10); 4 to 0x0E -> Ntag("NTAG212", 41, 0x25)
            4 to 0x0F -> Ntag("NTAG213", 45, 0x29); 4 to 0x11 -> Ntag("NTAG215", 135, 0x83); 4 to 0x13 -> Ntag("NTAG216", 231, 0xE3)
            3 to 0x0B -> Ntag("MIFARE Ultralight EV1 (48 B)", 20, 0x10); 3 to 0x0E -> Ntag("MIFARE Ultralight EV1 (128 B)", 41, 0x25)
            else -> null
        }
    }

    fun read(tag: Tag, memory: Boolean): TagReport {
        val techs = tag.techList.map { it.substringAfterLast('.') }
        val d = ArrayList<Pair<String, String>>()
        var type = techs.firstOrNull { it != "Ndef" && it != "NdefFormatable" } ?: "Desconocida"
        var mem: String? = null
        var msg: NdefMessage? = null

        Ndef.get(tag)?.let { n ->
            runCatching {
                n.on {
                    msg = runCatching { it.ndefMessage }.getOrNull() ?: it.cachedNdefMessage
                    d += "Formato NDEF" to it.type.substringAfterLast('.').let { t -> mapOf("type1" to "NFC Forum tipo 1", "type2" to "NFC Forum tipo 2", "type3" to "NFC Forum tipo 3", "type4" to "NFC Forum tipo 4")[t] ?: t }
                    d += "Ocupado" to "${msg?.byteArrayLength ?: 0} de ${it.maxSize} bytes"
                    d += "Escritura" to if (it.isWritable) "Permitida" else "Bloqueada"
                    d += "Se puede bloquear" to if (it.canMakeReadOnly()) "Sí" else "No"
                }
            }
        }
        NfcA.get(tag)?.let { a ->
            d += "ATQA" to "0x" + a.atqa.reversedArray().joinToString("") { "%02X".format(it) }; d += "SAK" to "0x%02X".format(a.sak)
            runCatching { a.on { ntag(it)?.let { n -> type = n.name; d += "Páginas" to "${n.pages}" } } }
        }
        NfcB.get(tag)?.let { type = "ISO 14443‑B"; d += "Datos de aplicación" to hexLine(it.applicationData); d += "Protocolo" to hexLine(it.protocolInfo) }
        IsoDep.get(tag)?.let { i ->
            type = "ISO 14443‑4 (tarjeta inteligente)"
            i.historicalBytes?.takeIf { it.isNotEmpty() }?.let { d += "Bytes históricos" to hexLine(it) }
            i.hiLayerResponse?.let { d += "Respuesta de capa alta" to hexLine(it) }; d += "APDU máx." to "${i.maxTransceiveLength} bytes"
            // DESFire responde a GetVersion envuelto en ISO 7816
            runCatching { i.on { val r = it.transceive(unhex("9060000000")); if (r.size >= 9 && r[r.size - 2] == 0x91.toByte()) { type = "MIFARE DESFire" + (mapOf(1 to " EV1", 0x12 to " EV2", 0x33 to " EV3")[r[3].toInt()] ?: ""); d += "Versión HW" to hexLine(r.copyOf(r.size - 2)) } } }
        }
        NfcF.get(tag)?.let { type = "FeliCa"; d += "Código de sistema" to hexLine(it.systemCode); d += "PMm" to hexLine(it.manufacturer) }
        NfcV.get(tag)?.let { v ->
            type = "ISO 15693 (NFC‑V)"; d += "DSFID" to "0x%02X".format(v.dsfId)
            if (memory) mem = runCatching { v.on { dumpV(it, tag.id) } }.getOrNull()
        }
        NfcBarcode.get(tag)?.let { type = "Kovio / Thinfilm"; d += "Código" to hexLine(it.barcode) }
        MifareUltralight.get(tag)?.let { u ->
            if (type == "NfcA") type = if (u.type == MifareUltralight.TYPE_ULTRALIGHT_C) "MIFARE Ultralight C" else "MIFARE Ultralight"
            if (memory) mem = runCatching { NfcA.get(tag)!!.on { dumpA(it, ntag(it)?.pages ?: if (u.type == MifareUltralight.TYPE_ULTRALIGHT_C) 48 else 16) } }.getOrNull()
        }
        MifareClassic.get(tag)?.let { m ->
            type = "MIFARE Classic ${m.size / 1024}K"; d += "Sectores" to "${m.sectorCount}"; d += "Bloques" to "${m.blockCount}"
            if (memory) mem = runCatching { m.on { dumpClassic(it) } }.getOrNull()
        }
        maker(tag)?.let { d.add(0, "Fabricante" to it) }
        return TagReport(hexLine(tag.id, ":"), type, techs, d, msg, mem)
    }

    private fun maker(t: Tag): String? {
        val b = if ("android.nfc.tech.NfcV" in t.techList) t.id.getOrNull(6) else if ("android.nfc.tech.NfcA" in t.techList && t.id.size == 7) t.id[0] else null
        return mapOf(0x02 to "STMicroelectronics", 0x04 to "NXP", 0x05 to "Infineon", 0x07 to "Texas Instruments", 0x16 to "EM Microelectronic", 0x1D to "Shanghai Fudan", 0x39 to "Silicon Craft")[b?.toInt() ?: return null]
    }

    private fun dumpA(a: NfcA, pages: Int) = buildString {
        var p = 0
        while (p < pages) {
            val r = runCatching { a.transceive(byteArrayOf(0x30, p.toByte())) }.getOrNull()
            if (r == null || r.size < 16) { append("[%02X] protegida o ilegible\n".format(p)); break }
            for (i in 0 until minOf(4, pages - p)) append(line(p + i, r.copyOfRange(i * 4, i * 4 + 4)))
            p += 4
        }
    }

    private fun dumpV(v: NfcV, id: ByteArray) = buildString {
        for (b in 0..255) {
            val r = runCatching { v.transceive(byteArrayOf(0x22, 0x20) + id + byteArrayOf(b.toByte())) }.getOrNull() ?: break
            if (r.isEmpty() || r[0].toInt() != 0) break
            append(line(b, r.copyOfRange(1, r.size)))
        }
    }

    private fun dumpClassic(m: MifareClassic) = buildString {
        for (s in 0 until m.sectorCount) {
            val ok = KEYS.firstOrNull { runCatching { m.authenticateSectorWithKeyA(s, it) }.getOrDefault(false) }?.let { "A" }
                ?: KEYS.firstOrNull { runCatching { m.authenticateSectorWithKeyB(s, it) }.getOrDefault(false) }?.let { "B" }
            append("Sector $s" + (if (ok == null) ": clave privada\n" else " (clave $ok estándar)\n"))
            if (ok != null) for (b in m.sectorToBlock(s) until m.sectorToBlock(s) + m.getBlockCountInSector(s))
                append(runCatching { line(b, m.readBlock(b)) }.getOrDefault("[%02X] sin permiso de lectura\n".format(b)))
        }
    }

    private fun line(n: Int, b: ByteArray) = "[%02X] %s  %s\n".format(n, hexLine(b), b.joinToString("") { val c = it.toInt() and 0xFF; if (c in 32..126) c.toChar().toString() else "." })

    fun readNdef(tag: Tag): NdefMessage = (Ndef.get(tag) ?: throw IOException("La etiqueta no contiene datos NDEF")).on { it.ndefMessage } ?: throw IOException("La etiqueta está vacía")

    fun write(tag: Tag, msg: NdefMessage, lock: Boolean = false): String {
        val n = Ndef.get(tag)
        if (n != null) return n.on {
            if (!it.isWritable) throw IOException("La etiqueta está protegida contra escritura")
            if (msg.byteArrayLength > it.maxSize) throw IOException("No cabe: ocupa ${msg.byteArrayLength} bytes y la etiqueta admite ${it.maxSize}")
            it.writeNdefMessage(msg)
            if (it.ndefMessage?.toByteArray()?.contentEquals(msg.toByteArray()) != true) throw IOException("La verificación falló: vuelve a acercar la etiqueta")
            if (lock && !(it.canMakeReadOnly() && it.makeReadOnly())) "Escrita y verificada, pero no admite bloqueo" else "Escrita y verificada (${msg.byteArrayLength} bytes)" + if (lock) " y bloqueada" else ""
        }
        val nf = NdefFormatable.get(tag) ?: throw IOException("Esta etiqueta no admite NDEF")
        return try { nf.on { if (lock) it.formatReadOnly(msg) else it.format(msg) }; "Formateada y escrita (${msg.byteArrayLength} bytes)" } catch (e: FormatException) { throw IOException("No se pudo formatear la etiqueta") }
    }

    fun erase(tag: Tag): String { write(tag, NdefMessage(NdefRecord(NdefRecord.TNF_EMPTY, null, null, null))); return "Etiqueta borrada" }

    fun lock(tag: Tag): String = (Ndef.get(tag) ?: throw IOException("La etiqueta no tiene formato NDEF")).on {
        if (!it.isWritable) "Ya estaba bloqueada" else if (it.canMakeReadOnly() && it.makeReadOnly()) "Etiqueta bloqueada de forma permanente" else throw IOException("Esta etiqueta no admite el bloqueo")
    }

    /** Pone a cero la memoria de usuario de NTAG/Ultralight y restaura un NDEF vacío. */
    fun wipe(tag: Tag): String {
        val a = NfcA.get(tag) ?: throw IOException("Sólo disponible para NTAG y Ultralight")
        return a.on {
            val n = ntag(it) ?: throw IOException("Sólo disponible para NTAG21x y Ultralight EV1")
            val last = n.cfg - if (n.pages > 40) 2 else 1
            w(it, 4, byteArrayOf(3, 0, 0xFE.toByte(), 0))
            for (p in 5..last) w(it, p, ByteArray(4))
            "Memoria de ${n.name} puesta a cero"
        }
    }

    private fun w(a: NfcA, page: Int, d: ByteArray) {
        val r = a.transceive(byteArrayOf(0xA2.toByte(), page.toByte()) + d)
        if (r.isNotEmpty() && r[0].toInt() and 0x0F != 0x0A) throw IOException("Página $page protegida")
    }

    /** Contraseña de 4 bytes derivada del texto: los chips NTAG no admiten claves más largas. */
    private fun pwd(s: String): ByteArray { require(s.isNotEmpty()) { "Escribe una contraseña" }; return java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).copyOf(4) }

    fun setPassword(tag: Tag, pass: String): String = (NfcA.get(tag) ?: throw IOException("Sólo disponible para NTAG21x")).on {
        val n = ntag(it) ?: throw IOException("Sólo disponible para NTAG21x y Ultralight EV1")
        val cfg = it.transceive(byteArrayOf(0x30, n.cfg.toByte()))
        if (cfg.size < 16) throw IOException("La etiqueta ya está protegida")
        w(it, n.cfg + 2, pwd(pass)); w(it, n.cfg + 3, byteArrayOf(0x46, 0x52, 0, 0))
        // Sólo se protege la escritura (PROT=0) y sin límite de intentos (AUTHLIM=0), para no inutilizar el chip
        w(it, n.cfg + 1, byteArrayOf((cfg[4].toInt() and 0x78).toByte(), cfg[5], cfg[6], cfg[7]))
        w(it, n.cfg, byteArrayOf(cfg[0], cfg[1], cfg[2], 4))
        "Protegida: se puede leer, pero para escribir hace falta la contraseña"
    }

    fun removePassword(tag: Tag, pass: String): String = (NfcA.get(tag) ?: throw IOException("Sólo disponible para NTAG21x")).on {
        val n = ntag(it) ?: throw IOException("Sólo disponible para NTAG21x y Ultralight EV1")
        val r = runCatching { it.transceive(byteArrayOf(0x1B) + pwd(pass)) }.getOrNull()
        if (r == null || r.size != 2) throw IOException("Contraseña incorrecta")
        val cfg = it.transceive(byteArrayOf(0x30, n.cfg.toByte()))
        w(it, n.cfg, byteArrayOf(cfg[0], cfg[1], cfg[2], 0xFF.toByte())); w(it, n.cfg + 2, ByteArray(4) { -1 }); w(it, n.cfg + 3, ByteArray(4))
        "Contraseña eliminada"
    }

    fun raw(tag: Tag, tech: String, cmds: List<ByteArray>): String {
        val t: TagTechnology = when (tech) { "NfcA" -> NfcA.get(tag); "NfcB" -> NfcB.get(tag); "NfcF" -> NfcF.get(tag); "NfcV" -> NfcV.get(tag); else -> IsoDep.get(tag) } ?: throw IOException("La etiqueta no admite $tech")
        return t.on {
            cmds.joinToString("\n") { c ->
                val r = runCatching { when (it) { is NfcA -> it.transceive(c); is NfcB -> it.transceive(c); is NfcF -> it.transceive(c); is NfcV -> it.transceive(c); is IsoDep -> it.transceive(c); else -> ByteArray(0) } }
                "→ ${hexLine(c)}\n← ${r.fold({ x -> hexLine(x).ifEmpty { "(vacío)" } }, { e -> "error: ${e.message ?: "sin respuesta"}" })}"
            }
        }
    }
}
