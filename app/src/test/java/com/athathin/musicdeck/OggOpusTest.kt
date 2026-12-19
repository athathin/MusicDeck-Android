package com.athathin.musicdeck

import com.athathin.musicdeck.data.OggOpus
import com.athathin.musicdeck.data.TagEdit
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OggOpusTest {
    /** A small .webm: one Opus track, [count] 20 ms packets. */
    private fun webm(count: Int): ByteArray {
        fun el(id: Long, body: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            val idBytes = generateSequence(id) { it shr 8 }.takeWhile { it > 0 }.map { (it and 0xFF).toByte() }.toList().reversed()
            idBytes.forEach { out.write(it.toInt()) }
            out.write(0x01); out.write(ByteBuffer.allocate(8).putLong(body.size.toLong()).array().copyOfRange(1, 8))   // 8-byte size
            out.write(body)
            return out.toByteArray()
        }
        val head = "OpusHead".toByteArray() + byteArrayOf(1, 2, 0x38, 1, 0x80.toByte(), 0xBB.toByte(), 0, 0, 0, 0, 0)
        val track = el(0xAE, el(0xD7, byteArrayOf(1)) + el(0x86, "A_OPUS".toByteArray()) + el(0x63A2, head))
        val blocks = ByteArrayOutputStream()
        for (i in 0 until count) blocks.write(el(0xA3, byteArrayOf(0x81.toByte(), 0, 0, 0x80.toByte(), 0xFC.toByte()) + ByteArray(60) { (i + it).toByte() }))
        val segment = el(0x1654AE6B, track) + el(0x1F43B675, blocks.toByteArray())
        return el(0x1A45DFA3, ByteArray(0)) + el(0x18538067, segment)
    }

    /** Pages: (flags, granule, payload); checks every page's CRC on the way. */
    private fun pages(d: ByteArray): List<Triple<Int, Long, ByteArray>> {
        val list = ArrayList<Triple<Int, Long, ByteArray>>()
        var at = 0
        while (at < d.size) {
            assertEquals("OggS", String(d, at, 4))
            val n = d[at + 26].toInt() and 0xFF
            val length = (0 until n).sumOf { d[at + 27 + it].toInt() and 0xFF }
            val page = d.copyOfRange(at, at + 27 + n + length)
            val crc = ByteBuffer.wrap(page).order(ByteOrder.LITTLE_ENDIAN).getInt(22)
            ByteBuffer.wrap(page).order(ByteOrder.LITTLE_ENDIAN).putInt(22, 0)
            var c = 0
            for (b in page) {
                c = c xor ((b.toInt() and 0xFF) shl 24)
                repeat(8) { c = if (c and 0x80000000.toInt() != 0) (c shl 1) xor 0x04C11DB7 else c shl 1 }
            }
            assertEquals("page CRC", crc, c)
            list += Triple(d[at + 5].toInt(), ByteBuffer.wrap(d, at + 6, 8).order(ByteOrder.LITTLE_ENDIAN).long, d.copyOfRange(at + 27 + n, at + 27 + n + length))
            at += 27 + n + length
        }
        return list
    }

    @Test
    fun webmBecomesTaggedOpus() {
        val ogg = OggOpus.fromWebm(webm(100), TagEdit(title = "Song", artist = "Artist"))
        val p = pages(ogg)
        assertEquals(2, p[0].first)                        // first page
        assertTrue(String(p[0].third).startsWith("OpusHead"))
        assertTrue(String(p[1].third, Charsets.ISO_8859_1).contains("TITLE=Song"))
        assertEquals(4, p.last().first and 4)             // last page
        assertEquals(100L * 960, p.last().second)          // 100 packets of 20 ms
    }

    @Test
    fun retaggingKeepsTheAudioAndSplitsABigCover() {
        val file = File.createTempFile("tag", ".opus")
        try {
            file.writeBytes(OggOpus.fromWebm(webm(500), TagEdit(title = "Old", comment = "https://www.youtube.com/watch?v=x")))
            val audio = pages(file.readBytes()).drop(2).map { it.third }
            val cover = ByteArray(120_000) { (it * 7).toByte() }.also { it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte() }
            assertTrue(OggOpus.write(file, TagEdit(title = "New", artist = "Someone", cover = cover)))
            val p = pages(file.readBytes())
            // the comment header now spans 3 pages (over 64 KB), the later ones marked "continued"
            val tagPages = p.drop(1).takeWhile { it.third.isEmpty() || !it.third.contentEquals(audio[0]) }
            assertEquals(3, tagPages.size)
            assertEquals(1, tagPages[1].first and 1)
            val tags = String(tagPages.map { it.third }.reduce(ByteArray::plus), Charsets.ISO_8859_1)
            assertTrue(tags.contains("TITLE=New") && tags.contains("ARTIST=Someone") && tags.contains("DESCRIPTION=https://"))
            assertTrue(!tags.contains("TITLE=Old"))
            assertTrue(tags.contains("METADATA_BLOCK_PICTURE="))
            val after = p.drop(1 + tagPages.size).map { it.third }
            assertEquals(audio.size, after.size)
            audio.zip(after).forEach { (a, b) -> assertArrayEquals(a, b) }
            // and once more, removing the cover
            assertTrue(OggOpus.write(file, TagEdit(removeCover = true)))
            val again = String(pages(file.readBytes())[1].third, Charsets.ISO_8859_1)
            assertTrue(again.contains("TITLE=New") && !again.contains("METADATA_BLOCK_PICTURE"))
        } finally {
            file.delete()
        }
    }

    /** With OPUS_WEBM=<a YouTube .webm>: writes OPUS_OUT (tagged, with a cover) for checking with other players. */
    @Test
    fun realWebm() {
        val input = System.getenv("OPUS_WEBM") ?: return
        val out = File(System.getenv("OPUS_OUT") ?: return)
        val cover = System.getenv("OPUS_COVER")?.let { File(it).readBytes() }
        out.writeBytes(OggOpus.fromWebm(File(input).readBytes(), TagEdit(title = "Never Gonna Give You Up", artist = "Rick Astley")))
        assertTrue(OggOpus.write(out, TagEdit(album = "Whenever You Need Somebody", cover = cover)))
        pages(out.readBytes())
    }
}
