package com.frtune.toolkit

import com.frtune.toolkit.gps.Geo
import com.frtune.toolkit.gps.GeoMath
import com.frtune.toolkit.gps.RouteWalker
import com.frtune.toolkit.gps.parseGeo
import com.frtune.toolkit.net.*
import com.frtune.toolkit.nfc.*
import com.frtune.toolkit.qr.*
import com.frtune.toolkit.tools.FileOps
import com.frtune.toolkit.tools.NetTools
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.net.InetAddress
import java.util.Calendar
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun checksumOk(b: ByteArray, v6: Boolean): Boolean {
        val o = if (v6) 40 else 20; val l = b.size - o; var s = 0L
        fun add(x: ByteArray) { for (i in x.indices step 2) s += ((x[i].toInt() and 0xFF) shl 8) or (x.getOrElse(i + 1) { 0 }.toInt() and 0xFF) }
        add(if (v6) b.copyOfRange(8, 40) else b.copyOfRange(12, 20)); s += l + (if (v6) b[6] else b[9]).toInt(); add(b.copyOfRange(o, b.size))
        while (s shr 16 != 0L) s = (s and 0xFFFF) + (s shr 16); return s == 0xFFFFL
    }

    @Test fun packetsRoundTrip() {
        for ((x, y) in listOf("10.0.0.1" to "8.8.8.8", "2001:db8::1" to "2001:db8::2")) {
            val a = InetAddress.getByName(x).address; val b = InetAddress.getByName(y).address; val d = "hola!".toByteArray()
            val t = Packet.tcp(a, b, 1234, 443, 0xFFFFFFF0L, 7, PSH or ACK, 5000, d, 0, 5); val p = Packet.parse(t, t.size)!!
            assertTrue(checksumOk(t, a.size == 16)); assertEquals(0xFFFFFFF0L, p.seq); assertEquals(443, p.dstPort); assertEquals(5, p.payloadLen); assertEquals("hola!", String(t, p.payloadOff, 5))
            val u = Packet.udp(a, b, 53, 9, d, 5); assertTrue(checksumOk(u, a.size == 16)); assertEquals(PROTO_UDP, Packet.parse(u, u.size)!!.proto)
        }
        assertNull(Packet.parse(ByteArray(40), 40)); val r = java.util.Random(3); repeat(20000) { val z = ByteArray(r.nextInt(90)); r.nextBytes(z); if (z.isNotEmpty()) z[0] = if (it % 2 == 0) 0x45 else 0x60; runCatching { Packet.parse(z, z.size) }.onFailure { e -> fail("$e") } }
    }

    @Test fun firewallMatchesSubdomains() { Rules.setHost("ads.example.com", true); assertTrue(Rules.hostBlocked("x.ads.example.com")); assertTrue(Rules.hostBlocked("ADS.example.com")); assertFalse(Rules.hostBlocked("badads.example.com")); assertFalse(Rules.hostBlocked("example.com")); Rules.setHost("ads.example.com", false) }

    @Test fun httpKeepAliveAndHead() {
        val rs = "HTTP/1.1 200 OK\r\nContent-Length: 999\r\n\r\nHTTP/1.1 304 No\r\nContent-Length: 5\r\n\r\nHTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nhi".toByteArray()
        val m = Http.parse(rs, false, listOf("HEAD", "GET", "GET")); assertEquals(3, m.size); assertEquals("hi", String(m[2].body)); assertFalse(m[2].truncated)
        assertTrue(Http.parse("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nab".toByteArray(), false)[0].truncated)
    }

    @Test fun nfcRecords() {
        fun d(k: RecordKind, vararg v: String) = RecordReader.decode(k.build(v.toList()))
        assertEquals("¡Hola ñ!", d(RecordKind.TEXT, "¡Hola ñ!").text); assertEquals("https://frtune.app", d(RecordKind.URL, "frtune.app").uri); assertEquals("https://instagram.com/ana", d(RecordKind.SOCIAL, "Instagram", "@ana").uri)
        assertEquals("SSID: Casa\nContraseña: 12345678", d(RecordKind.WIFI, "Casa", "wpa", "12345678").text); assertEquals("00:11:22:AA:BB:CC", d(RecordKind.BLUETOOTH, "00:11:22:aa:bb:cc").text); assertEquals("geo:40.5,-3.0", d(RecordKind.GEO, "40,5", "-3").uri)
        assertThrows(IllegalArgumentException::class.java) { RecordKind.WIFI.build(listOf("a", "wpa", "123")) }; assertThrows(IllegalArgumentException::class.java) { RecordKind.GEO.build(listOf("99", "0")) }
        RecordKind.entries.forEach { k -> val v = k.fields.map { it.default.ifEmpty { "1" } }.toMutableList(); if (k == RecordKind.BLUETOOTH) v[0] = "00:11:22:33:44:55"; if (k == RecordKind.WIFI) v[2] = "12345678"; android.nfc.NdefMessage(message(listOf(k.build(v))).toByteArray()) }
    }

    @Test fun tasksRoundTripAndTrust() {
        val l = listOf(Task(TaskKind.VOLUME, listOf("3", "40")), Task(TaskKind.IF_TIME, listOf("22:00", "07:00")), Task(TaskKind.TOAST, listOf("Hola \"ñ\""))); val b = Tasks.encode(l); val r = Tasks.decode(b)
        assertEquals(l.map { it.describe() }, r.map { it.describe() }); assertFalse(Tasks.isTrusted(b)); Tasks.trust(b); assertTrue(Tasks.isTrusted(b)); assertFalse(Tasks.isTrusted(b + 32)); assertEquals(TaskKind.entries.size, TaskKind.entries.map { it.id }.toSet().size)
        val c = RuntimeEnvironment.getApplication(); fun at(h: Int) = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, 0) }
        assertTrue(Tasks.check(c, l[1], at(23))); assertTrue(Tasks.check(c, l[1], at(3))); assertFalse(Tasks.check(c, l[1], at(12)))
    }

    @Test fun everyQrStyleIsReadable() {
        val bad = ArrayList<String>(); val txt = QrKind.CONTACT.build(listOf("Ana Núñez", "ACME", "+34600111222", "ana@example.com", "https://example.com", "C/ Mayor, 1"))
        for (t in TEMPLATES) for (s in listOf("https://github.com/x", txt)) if (!QrRenderer.readable(QrRenderer.render(s, t, 900), s)) bad += "plantilla ${t.name} ${s.length}"
        for (d in Dot.entries) for (e in Eye.entries) if (!QrRenderer.readable(QrRenderer.render(txt, QrStyle(d, e), 900), txt)) bad += "$d/$e"
        val photo = android.graphics.Bitmap.createBitmap(600, 400, android.graphics.Bitmap.Config.ARGB_8888).also { b -> for (y in 0 until 400) for (x in 0 until 600) b.setPixel(x, y, android.graphics.Color.rgb(x * 255 / 600, y * 255 / 400, 120)) }
        for (d in Dot.entries) if (!QrRenderer.readable(QrRenderer.render("https://github.com/x", QrStyle(d, image = photo, logo = photo, label = "Escanéame"), 900), "https://github.com/x")) bad += "foto+logo $d"
        assertEquals(emptyList<String>(), bad)
        assertFalse(QrRenderer.readable(QrRenderer.render("hola", QrStyle(fg = 0xFFEEEEEE.toInt()), 900), "hola"))
    }

    @Test fun qrContent() {
        val w = parseWifi(QrKind.WIFI.build(listOf("Mi;Red", "WPA", "a:b\\c,\"d", "false")))!!; assertEquals("Mi;Red", w.ssid); assertEquals("a:b\\c,\"d", w.pass)
        assertTrue("DTSTART:20270131T183000" in QrKind.EVENT.build(listOf("X", "2027-01-31 18:30", "2027-01-31 19:30", ""))); assertEquals("https://wa.me/34600?text=Hola%20t%C3%BA", QrKind.WHATSAPP.build(listOf("+34 600", "Hola tú")))
    }

    @Test fun routeFollowsPointsAndDistance() {
        val a = Geo(40.0, -3.0); val b = GeoMath.move(a, 90.0, 1000.0); val c = GeoMath.move(b, 0.0, 500.0); assertEquals(1000.0, GeoMath.distance(a, b), .5)
        val w = RouteWalker(listOf(a, b, c), false); w.advance(1200.0); assertEquals(200.0, GeoMath.distance(b, w.pos), 1.0); w.advance(9999.0); assertTrue(w.finished); assertEquals(c, w.pos)
        val l = RouteWalker(listOf(a, a), true); l.advance(10.0); assertEquals(a, l.pos); assertEquals(Geo(40.5, -3.25), parseGeo("40.5, -3.25")); assertNull(parseGeo("95, 0")); assertNull(parseGeo("Madrid"))
    }

    @Test fun filesAreSafe() {
        val z = tmp.newFile("e.zip"); ZipOutputStream(z.outputStream()).use { it.putNextEntry(ZipEntry("../fuera.txt")); it.write(1) }; val d = tmp.newFolder("dest"); assertThrows(SecurityException::class.java) { FileOps.unzip(z, d) }; assertFalse(File(tmp.root, "fuera.txt").exists())
        val s = tmp.newFolder("src"); File(s, "a.txt").writeText("x"); val o = File(tmp.root, "o.zip"); FileOps.zip(listOf(s), o); FileOps.unzip(o, d); assertEquals("x", File(d, "src/a.txt").readText())
        assertThrows(IllegalArgumentException::class.java) { FileOps.paste(listOf(s), s, true) }; assertTrue(File(s, "a.txt").exists()); FileOps.paste(listOf(File(s, "a.txt")), d, true); assertEquals("x", File(d, "a.txt").readText()); assertFalse(File(s, "a.txt").exists())
        assertEquals(listOf(80, 81, 443), NetTools.parsePorts("80-81, 443")); assertThrows(IllegalArgumentException::class.java) { NetTools.host("a; rm -rf /") }
    }
}
