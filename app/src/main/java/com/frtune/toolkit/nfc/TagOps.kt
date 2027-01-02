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
    // Diccionario de claves MIFARE Classic conocidas/por defecto (todas públicas, estilo mfoc/Proxmark/MCT).
    // Sirve para tarjetas que usan claves estándar; una tarjeta bien protegida usa claves aleatorias y
    // NO se abre con diccionario (eso requiere romper Crypto1 con hardware tipo Proxmark/Chameleon).
    private val KEYS: List<ByteArray> = listOf(
        "FFFFFFFFFFFF", "000000000000", "A0A1A2A3A4A5", "A1A2A3A4A5A6", "B0B1B2B3B4B5", "C0C1C2C3C4C5",
        "D0D1D2D3D4D5", "4D3A99C351DD", "1A982C7E459A", "D3F7D3F7D3F7", "AABBCCDDEEFF", "A0B0C0D0E0F0",
        "A1B1C1D1E1F1", "714C5C886E97", "587EE5F9350F", "A0478CC39091", "533CB6C723F6", "8FD0A4F256E9",
        "FC00018778F7", "00000FFE2488", "5C598C9C58B5", "E4D2770A89BE", "A64598A77478", "26940B21FF5D",
        "010203040506", "123456789ABC", "112233445566", "0123456789AB", "B578F38A5C61", "96A301BCE267",
        "2A2C13CC242A", "4B0B20107CCB", "F4A9EF2AFC6D", "FBF225DC5D58", "7413B599C4EA", "0297927C0F77",
    ).map { unhex(it) }

    /** Autentica un sector probando una clave; si falla con excepción, reconecta para re‑sincronizar. */
    private fun tryAuth(m: MifareClassic, sector: Int, key: ByteArray, keyA: Boolean): Boolean =
        try { if (keyA) m.authenticateSectorWithKeyA(sector, key) else m.authenticateSectorWithKeyB(sector, key) }
        catch (_: Throwable) { runCatching { m.close(); m.connect() }; false }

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

    private fun dumpClassic(m: MifareClassic): String {
        val body = StringBuilder()
        var opened = 0
        for (s in 0 until m.sectorCount) {
            // Ataque de diccionario: prueba cada clave conocida como A y como B.
            var foundA: ByteArray? = null; var foundB: ByteArray? = null
            for (k in KEYS) { if (tryAuth(m, s, k, true)) { foundA = k; break } }
            for (k in KEYS) { if (tryAuth(m, s, k, false)) { foundB = k; break } }
            val readKey = foundA ?: foundB
            if (readKey == null) { body.append("Sector $s: clave no encontrada (diccionario)\n"); continue }
            opened++
            val ks = buildString {
                if (foundA != null) append("A=${hex(foundA)}")
                if (foundB != null) { if (isNotEmpty()) append("  "); append("B=${hex(foundB)}") }
            }
            body.append("Sector $s  ✓ $ks\n")
            // Reautentica con la clave hallada antes de leer (por si la última prueba fue la otra variante).
            runCatching { if (foundA != null) m.authenticateSectorWithKeyA(s, foundA) else m.authenticateSectorWithKeyB(s, readKey) }
            for (b in m.sectorToBlock(s) until m.sectorToBlock(s) + m.getBlockCountInSector(s))
                body.append(runCatching { line(b, m.readBlock(b)) }.getOrDefault("[%02X] sin permiso de lectura\n".format(b)))
        }
        val header = "Sectores abiertos con diccionario: $opened/${m.sectorCount}\n" +
            (if (opened < m.sectorCount) "Los sectores sin clave usan claves propias (no estándar): no se abren sin hardware tipo Proxmark.\n" else "") + "\n"
        return header + body
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02X".format(it) }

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
