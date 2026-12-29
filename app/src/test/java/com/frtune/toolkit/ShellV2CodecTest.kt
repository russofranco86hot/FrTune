package com.frtune.toolkit

import com.frtune.toolkit.adb.ShellV2Codec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class ShellV2CodecTest {
    private fun le32(n: Int) = byteArrayOf((n and 0xff).toByte(), ((n shr 8) and 0xff).toByte(), ((n shr 16) and 0xff).toByte(), ((n shr 24) and 0xff).toByte())

    @Test fun packsHeaderLittleEndian() {
        val p = ShellV2Codec.pack(0, "hi".toByteArray())
        assertEquals(0, p[0].toInt())
        assertArrayEquals(le32(2), p.copyOfRange(1, 5))
        assertArrayEquals("hi".toByteArray(), p.copyOfRange(5, 7))
    }

    @Test fun parsesMultiplePacketsInOneChunk() {
        val chunk = ShellV2Codec.pack(1, "out".toByteArray()) + ShellV2Codec.pack(2, "err".toByteArray())
        val got = mutableListOf<Pair<Int, String>>()
        ShellV2Codec.Parser().feed(chunk) { id, d -> got += id to String(d) }
        assertEquals(listOf(1 to "out", 2 to "err"), got)
    }

    @Test fun reassemblesPacketSplitAcrossFeeds() {
        val full = ShellV2Codec.pack(1, "hello world".toByteArray())
        val got = mutableListOf<Pair<Int, String>>()
        val parser = ShellV2Codec.Parser()
        // trocea en el medio de la cabecera y de los datos
        parser.feed(full.copyOfRange(0, 3)) { id, d -> got += id to String(d) }
        parser.feed(full.copyOfRange(3, 8)) { id, d -> got += id to String(d) }
        parser.feed(full.copyOfRange(8, full.size)) { id, d -> got += id to String(d) }
        assertEquals(listOf(1 to "hello world"), got)
    }

    @Test fun keepsPartialTrailingPacketBuffered() {
        val a = ShellV2Codec.pack(1, "A".toByteArray())
        val partial = ShellV2Codec.pack(1, "BBBB".toByteArray()).copyOfRange(0, 6) // cabecera + 1 de 4 bytes
        val got = mutableListOf<String>()
        val parser = ShellV2Codec.Parser()
        parser.feed(a + partial) { _, d -> got += String(d) }
        assertEquals(listOf("A"), got) // sólo el completo
        parser.feed("BBB".toByteArray()) { _, d -> got += String(d) }
        assertEquals(listOf("A", "BBBB"), got)
    }
}
