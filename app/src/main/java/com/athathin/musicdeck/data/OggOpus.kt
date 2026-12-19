package com.athathin.musicdeck.data

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/**
 * YouTube's best audio is Opus in a .webm. Downloads repack it, as it is (nothing decoded or encoded again), into a standard
 * .opus file (Ogg), the same as the PC's `OggOpus`: Android's library lists it, and title, artist and cover go into its
 * comment header (Vorbis comments; the cover as METADATA_BLOCK_PICTURE, which Android and TagLib read). [write] changes the
 * comments of an .opus file later (Edit details).
 */
object OggOpus {
    class NotOpus(message: String) : IOException(message)

    /** The file starts with the EBML mark (WebM / Matroska). */
    fun isWebm(start: ByteArray) = start.size >= 4 && start[0] == 0x1A.toByte() && start[1] == 0x45.toByte() &&
        start[2] == 0xDF.toByte() && start[3] == 0xA3.toByte()

    /** The Opus packets of a .webm as an Ogg Opus file, tagged with [tags] (throws [NotOpus] when it isn't Opus in a way this reads). */
    fun fromWebm(webm: ByteArray, tags: TagEdit = TagEdit()): ByteArray {
        val (head, packets) = readWebm(webm)
        val out = ByteArrayOutputStream(webm.size + 4096)
        val ogg = OggWriter(out, (Math.random() * Int.MAX_VALUE).toInt())
        ogg.page(listOf(head), 0, first = true)
        ogg.big(tagsPacket("MusicDeck", apply(emptyList(), tags)))
        var granule = 0L
        val page = ArrayList<ByteArray>()
        var segments = 0
        var bytes = 0
        for (p in packets) {
            val need = p.size / 255 + 1
            if (page.isNotEmpty() && (segments + need > 255 || bytes + p.size > 8000)) {
                ogg.page(page, granule)
                page.clear(); segments = 0; bytes = 0
            }
            page += p
            segments += need
            bytes += p.size
            granule += samples(p)
        }
        ogg.page(page, granule, last = true)
        return out.toByteArray()
    }

    /**
     * Changes an .opus file's comments: the comment header is written anew, the audio pages are copied (renumbered).
     * Returns false when the file isn't one this changes (left as it was).
     */
    fun write(file: File, edit: TagEdit): Boolean {
        val d = file.readBytes()
        val pages = readPages(d) ?: return false
        if (pages.isEmpty() || pages.any { it.serial != pages[0].serial }) return false   // chained or with video: left alone
        // packets 0 (OpusHead) and 1 (OpusTags), and the page the audio starts on
        val packet = ByteArrayOutputStream()
        val found = ArrayList<ByteArray>()
        var audioFrom = -1
        loop@ for ((i, pg) in pages.withIndex()) {
            var at = pg.dataStart
            for (lace in pg.lacing) {
                packet.write(d, at, lace)
                at += lace
                if (lace < 255) {
                    found += packet.toByteArray(); packet.reset()
                    if (found.size == 2) {
                        if (at != pg.dataStart + pg.dataLength) return false   // audio sharing the comments' page: not by the rules
                        audioFrom = i + 1
                        break@loop
                    }
                }
            }
        }
        if (audioFrom < 0 || !String(found[0], 0, minOf(8, found[0].size), Charsets.ISO_8859_1).equals("OpusHead") ||
            !String(found[1], 0, minOf(8, found[1].size), Charsets.ISO_8859_1).equals("OpusTags")) return false
        val (vendor, comments) = readTags(found[1]) ?: return false
        val out = ByteArrayOutputStream(d.size + 65536)
        val ogg = OggWriter(out, pages[0].serial)
        ogg.page(listOf(found[0]), 0, first = true)
        ogg.big(tagsPacket(vendor, apply(comments, edit)))
        for (pg in pages.drop(audioFrom)) ogg.copy(d, pg)
        val temp = File(file.parentFile, ".pending-tags-" + file.name)
        try {
            temp.writeBytes(out.toByteArray())
            if (!file.delete() || !temp.renameTo(file)) { temp.delete(); return false }
        } catch (e: IOException) {
            temp.delete()
            return false
        }
        return true
    }

    /** The comments with an edit applied (names as TagLib and Android read them). */
    internal fun apply(comments: List<String>, e: TagEdit): List<String> {
        val list = comments.toMutableList()
        fun set(name: String, value: String?, vararg also: String) {
            if (value == null) return
            val names = listOf(name) + also
            list.removeAll { c -> names.any { c.startsWith("$it=", ignoreCase = true) } }
            if (value.isNotEmpty()) list += "$name=$value"
        }
        set("TITLE", e.title)
        set("ARTIST", e.artist)
        set("ALBUM", e.album)
        set("DATE", e.year)
        set("TRACKNUMBER", e.track?.let { if (it > 0) it.toString() else "" })
        set("GENRE", e.genre)
        set("DESCRIPTION", e.comment, "COMMENT")
        if (e.removeCover || e.cover != null) list.removeAll { it.startsWith("METADATA_BLOCK_PICTURE=", ignoreCase = true) }
        e.cover?.let { list += "METADATA_BLOCK_PICTURE=" + Base64.getEncoder().encodeToString(picture(it)) }
        return list
    }

    /** A FLAC picture block: front cover. */
    private fun picture(image: ByteArray): ByteArray {
        val mime = (if (Tags.isPng(image)) "image/png" else "image/jpeg").toByteArray(Charsets.US_ASCII)
        val b = ByteBuffer.allocate(32 + mime.size + image.size).order(ByteOrder.BIG_ENDIAN)
        b.putInt(3).putInt(mime.size).put(mime).putInt(0)   // type, mime, no description
        b.putInt(0).putInt(0).putInt(0).putInt(0)           // width, height, depth, colours: unknown
        b.putInt(image.size).put(image)
        return b.array()
    }

    internal fun tagsPacket(vendor: String, comments: List<String>): ByteArray {
        val out = ByteArrayOutputStream()
        fun int(v: Int) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        out.write("OpusTags".toByteArray(Charsets.US_ASCII))
        val v = vendor.toByteArray(Charsets.UTF_8)
        int(v.size); out.write(v)
        int(comments.size)
        for (c in comments) { val b = c.toByteArray(Charsets.UTF_8); int(b.size); out.write(b) }
        return out.toByteArray()
    }

    internal fun readTags(p: ByteArray): Pair<String, List<String>>? = runCatching {
        val b = ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN)
        b.position(8)
        val vendor = ByteArray(b.int).also { b.get(it) }
        val n = b.int
        val list = (0 until n).map { String(ByteArray(b.int).also { a -> b.get(a) }, Charsets.UTF_8) }
        String(vendor, Charsets.UTF_8) to list
    }.getOrNull()

    /** Samples (at 48 kHz) an Opus packet holds, from its first byte (RFC 6716 §3.1). */
    fun samples(p: ByteArray): Int {
        if (p.isEmpty()) return 0
        val toc = p[0].toInt() and 0xFF
        val config = toc shr 3
        val frame = when {
            config < 12 -> intArrayOf(480, 960, 1920, 2880)[config and 3]
            config < 16 -> intArrayOf(480, 960)[config and 1]
            else -> intArrayOf(120, 240, 480, 960)[config and 3]
        }
        val frames = when (toc and 3) { 0 -> 1; 1, 2 -> 2; else -> if (p.size > 1) p[1].toInt() and 0x3F else 0 }
        return frame * frames
    }

    // ---------- reading the .webm (Matroska walked flat: the containers that matter are entered, the rest skipped) ----------

    private const val SEGMENT = 0x18538067L
    private const val CLUSTER = 0x1F43B675L
    private const val TRACKS = 0x1654AE6BL
    private const val TRACK_ENTRY = 0xAEL
    private const val BLOCK_GROUP = 0xA0L
    private const val CODEC_ID = 0x86L
    private const val CODEC_PRIVATE = 0x63A2L
    private const val TRACK_NUMBER = 0xD7L
    private const val SIMPLE_BLOCK = 0xA3L
    private const val BLOCK = 0xA1L

    private fun readWebm(d: ByteArray): Pair<ByteArray, List<ByteArray>> {
        var head: ByteArray? = null
        var codec: String? = null
        var track = -1L
        var current = -1L
        val packets = ArrayList<ByteArray>()
        val pos = intArrayOf(0)
        while (pos[0] < d.size) {
            val id = readId(d, pos)
            val size = readSize(d, pos)
            if (id == SEGMENT || id == CLUSTER || id == TRACKS || id == TRACK_ENTRY || id == BLOCK_GROUP) {
                if (id == TRACK_ENTRY) current = -1
                continue   // go inside
            }
            if (size < 0 || pos[0] + size > d.size) throw NotOpus("A part of the .webm is cut off.")
            val start = pos[0]
            pos[0] += size.toInt()
            when (id) {
                TRACK_NUMBER -> current = (0 until size.toInt()).fold(0L) { v, i -> (v shl 8) or (d[start + i].toLong() and 0xFF) }
                CODEC_ID -> {
                    codec = String(d, start, size.toInt(), Charsets.US_ASCII).trimEnd('\u0000')
                    if (codec == "A_OPUS") track = current
                }
                CODEC_PRIVATE -> if (codec == "A_OPUS" || head == null) head = d.copyOfRange(start, pos[0])
                SIMPLE_BLOCK, BLOCK -> {
                    val p = intArrayOf(start)
                    val number = readSize(d, p)
                    if (track >= 0 && number != track) continue
                    val flags = d[p[0] + 2].toInt()
                    if (flags and 0x06 != 0) throw NotOpus("Laced blocks aren't read.")
                    packets += d.copyOfRange(p[0] + 3, pos[0])
                }
            }
        }
        val h = head
        if (codec != "A_OPUS" || h == null || h.size < 19 || String(h, 0, 8, Charsets.US_ASCII) != "OpusHead") throw NotOpus("The .webm isn't Opus audio.")
        if (packets.isEmpty()) throw NotOpus("The .webm has no audio.")
        return h to packets
    }

    private fun readId(d: ByteArray, pos: IntArray): Long {
        val first = d[pos[0]].toInt() and 0xFF
        val length = when { first >= 0x80 -> 1; first >= 0x40 -> 2; first >= 0x20 -> 3; first >= 0x10 -> 4; else -> throw NotOpus("Not a .webm element.") }
        if (pos[0] + length > d.size) throw NotOpus("A part of the .webm is cut off.")
        var id = 0L
        for (i in 0 until length) id = (id shl 8) or (d[pos[0] + i].toLong() and 0xFF)
        pos[0] += length
        return id
    }

    /** An element's size (-1 = unknown, for containers written as they stream). */
    private fun readSize(d: ByteArray, pos: IntArray): Long {
        val first = d[pos[0]].toInt() and 0xFF
        var length = 1
        while (length <= 8 && first and (0x80 shr (length - 1)) == 0) length++
        if (length > 8 || pos[0] + length > d.size) throw NotOpus("Not a .webm size.")
        var value = (first and (0xFF shr length)).toLong()
        var allOnes = value == (0xFF shr length).toLong()
        for (i in 1 until length) {
            val b = d[pos[0] + i].toInt() and 0xFF
            value = (value shl 8) or b.toLong()
            allOnes = allOnes && b == 0xFF
        }
        pos[0] += length
        return if (allOnes) -1 else value
    }

    // ---------- Ogg pages ----------

    private class Page(val start: Int, val flags: Int, val granule: Long, val serial: Int, val lacing: IntArray, val dataStart: Int, val dataLength: Int)

    private fun readPages(d: ByteArray): List<Page>? {
        val pages = ArrayList<Page>()
        var at = 0
        while (at < d.size) {
            if (at + 27 > d.size || d[at] != 'O'.code.toByte() || d[at + 1] != 'g'.code.toByte() || d[at + 2] != 'g'.code.toByte() || d[at + 3] != 'S'.code.toByte()) return null
            val b = ByteBuffer.wrap(d, at, 27).order(ByteOrder.LITTLE_ENDIAN)
            val flags = d[at + 5].toInt()
            val granule = b.getLong(at + 6)
            val serial = b.getInt(at + 14)
            val n = d[at + 26].toInt() and 0xFF
            if (at + 27 + n > d.size) return null
            val lacing = IntArray(n) { d[at + 27 + it].toInt() and 0xFF }
            val length = lacing.sum()
            val dataStart = at + 27 + n
            if (dataStart + length > d.size) return null
            pages += Page(at, flags, granule, serial, lacing, dataStart, length)
            at = dataStart + length
        }
        return pages
    }

    private class OggWriter(val out: ByteArrayOutputStream, val serial: Int) {
        private var sequence = 0

        /** One page of whole packets (Opus audio packets are small: each fits). */
        fun page(packets: List<ByteArray>, granule: Long, first: Boolean = false, last: Boolean = false) {
            val lacing = ArrayList<Int>()
            for (p in packets) {
                var left = p.size
                while (left >= 255) { lacing += 255; left -= 255 }
                lacing += left
            }
            val data = ByteArrayOutputStream().apply { packets.forEach { write(it) } }.toByteArray()
            raw((if (first) 2 else 0) or (if (last) 4 else 0), granule, lacing.toIntArray(), data)
        }

        /** One packet over as many pages as it needs (the comment header with a cover is often over 64 KB). */
        fun big(packet: ByteArray) {
            val lacing = ArrayList<Int>()
            var left = packet.size
            while (left >= 255) { lacing += 255; left -= 255 }
            lacing += left
            var segment = 0
            var offset = 0
            var continued = false
            while (segment < lacing.size) {
                val part = lacing.subList(segment, minOf(segment + 255, lacing.size)).toIntArray()
                val length = part.sum()
                raw(if (continued) 1 else 0, 0, part, packet.copyOfRange(offset, offset + length))
                segment += part.size
                offset += length
                continued = true
            }
        }

        /** A page of the old file, renumbered. */
        fun copy(d: ByteArray, p: Page) =
            raw(p.flags and 0x07, p.granule, p.lacing, d.copyOfRange(p.dataStart, p.dataStart + p.dataLength))

        private fun raw(flags: Int, granule: Long, lacing: IntArray, data: ByteArray) {
            val h = ByteBuffer.allocate(27 + lacing.size).order(ByteOrder.LITTLE_ENDIAN)
            h.put("OggS".toByteArray(Charsets.US_ASCII)).put(0).put(flags.toByte()).putLong(granule).putInt(serial).putInt(sequence++).putInt(0)
            h.put(lacing.size.toByte())
            lacing.forEach { h.put(it.toByte()) }
            val header = h.array()
            var crc = crc(0, header)
            crc = crc(crc, data)
            ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).putInt(22, crc)
            out.write(header)
            out.write(data)
        }

        companion object {
            private val TABLE = IntArray(256) { i ->
                var r = i shl 24
                repeat(8) { r = if (r and 0x80000000.toInt() != 0) (r shl 1) xor 0x04C11DB7 else r shl 1 }
                r
            }

            fun crc(start: Int, data: ByteArray): Int {
                var c = start
                for (b in data) c = (c shl 8) xor TABLE[((c ushr 24) xor (b.toInt() and 0xFF)) and 0xFF]
                return c
            }
        }
    }
}
