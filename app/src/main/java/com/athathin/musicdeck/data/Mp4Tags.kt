package com.athathin.musicdeck.data

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile

/**
 * Writes title, artist, a comment and a cover into an .m4a (iTunes-style "ilst" tags under moov/udta/meta): what Android's
 * library, Windows and the PC app read. Made for YouTube's audio files (ftyp, moov, then fragments), but also moves the chunk
 * offsets of ordinary files when moov sits before the audio. Leaves the file alone when it can't do it safely.
 */
object Mp4Tags {
    private class Box(val type: String, val start: Long, val size: Long, val header: Int)

    /** Changes the tags [edit] names and keeps the file's others (lyrics, album artist, …). Returns false when the file was left as it was. */
    fun write(file: File, edit: TagEdit): Boolean {
        val top = RandomAccessFile(file, "r").use { boxes(it, 0, it.length()) } ?: return false
        val moov = top.firstOrNull { it.type == "moov" } ?: return false
        if (moov.size > 64L * 1024 * 1024) return false
        // absolute offsets this doesn't fix: a movie fragment index, or fragments that give their own base offset
        if (top.any { it.type == "mfra" }) return false
        val moovBytes = ByteArray(moov.size.toInt())
        RandomAccessFile(file, "r").use { it.seek(moov.start); it.readFully(moovBytes) }
        if (top.any { it.type == "moof" } && RandomAccessFile(file, "r").use { raf -> top.filter { it.type == "moof" }.any { hasBaseOffset(raf, it) } }) return false

        // moov again, its udta merged with the change
        val children = boxes(moovBytes, moov.header, moovBytes.size) ?: return false
        val body = ByteArrayOutputStream()
        for (c in children) if (c.type != "udta") body.write(moovBytes, c.start.toInt(), c.size.toInt())
        body.write(udta(moovBytes, children.firstOrNull { it.type == "udta" }, edit) ?: return false)
        val newMoov = box("moov", body.toByteArray())
        val delta = newMoov.size - moovBytes.size.toLong()

        // chunk offsets pointing past moov move with it
        val audioAfter = top.any { (it.type == "mdat" || it.type == "moof") && it.start > moov.start }
        if (audioAfter && delta != 0L) shiftChunkOffsets(newMoov, 8, newMoov.size, moov.start + moov.size, delta)

        val tmp = File(file.parentFile, file.name + ".tagging")
        RandomAccessFile(file, "r").use { src ->
            tmp.outputStream().buffered(1 shl 16).use { out ->
                copy(src, 0, moov.start, out)
                out.write(newMoov)
                copy(src, moov.start + moov.size, src.length() - (moov.start + moov.size), out)
            }
        }
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) { tmp.delete(); return false }
        }
        return true
    }

    private fun copy(src: RandomAccessFile, from: Long, count: Long, out: java.io.OutputStream) {
        src.seek(from)
        val buf = ByteArray(1 shl 16)
        var left = count
        while (left > 0) {
            val n = src.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) break
            out.write(buf, 0, n)
            left -= n
        }
    }

    private fun boxes(raf: RandomAccessFile, from: Long, to: Long): List<Box>? {
        val list = ArrayList<Box>()
        var at = from
        val head = ByteArray(16)
        while (at + 8 <= to) {
            raf.seek(at)
            raf.readFully(head, 0, 8)
            var size = u32(head, 0)
            val type = String(head, 4, 4, Charsets.ISO_8859_1)
            var header = 8
            if (size == 1L) { raf.readFully(head, 8, 8); size = u64(head, 8); header = 16 }
            else if (size == 0L) size = to - at
            if (size < header || at + size > to) return null
            list += Box(type, at, size, header)
            at += size
        }
        return list
    }

    private fun boxes(b: ByteArray, from: Int, to: Int): List<Box>? {
        val list = ArrayList<Box>()
        var at = from
        while (at + 8 <= to) {
            var size = u32(b, at)
            val type = String(b, at + 4, 4, Charsets.ISO_8859_1)
            var header = 8
            if (size == 1L) { size = u64(b, at + 8); header = 16 } else if (size == 0L) size = (to - at).toLong()
            if (size < header || at + size > to) return null
            list += Box(type, at.toLong(), size, header)
            at += size.toInt()
        }
        return list
    }

    /** Does a moof's tfhd give an absolute base offset (flag 0x1)? */
    private fun hasBaseOffset(raf: RandomAccessFile, moof: Box): Boolean {
        if (moof.size > 4 * 1024 * 1024) return true
        val b = ByteArray(moof.size.toInt())
        raf.seek(moof.start); raf.readFully(b)
        val trafs = boxes(b, moof.header, b.size)?.filter { it.type == "traf" } ?: return true
        for (t in trafs) {
            val tfhd = boxes(b, t.start.toInt() + t.header, (t.start + t.size).toInt())?.firstOrNull { it.type == "tfhd" } ?: continue
            val flags = u32(b, tfhd.start.toInt() + tfhd.header) and 0xFFFFFF
            if (flags and 0x1L != 0L) return true
        }
        return false
    }

    /** Adds [delta] to stco/co64 entries at or past [threshold] under the box tree in [b] between [from] and [to]. */
    private fun shiftChunkOffsets(b: ByteArray, from: Int, to: Int, threshold: Long, delta: Long) {
        val kids = boxes(b, from, to) ?: return
        for (k in kids) {
            val s = k.start.toInt()
            val inner = s + k.header
            when (k.type) {
                "trak", "mdia", "minf", "stbl" -> shiftChunkOffsets(b, inner, (k.start + k.size).toInt(), threshold, delta)
                "stco" -> {
                    val n = u32(b, inner + 4).toInt()
                    for (i in 0 until n) {
                        val at = inner + 8 + i * 4
                        val v = u32(b, at)
                        if (v >= threshold) put32(b, at, v + delta)
                    }
                }
                "co64" -> {
                    val n = u32(b, inner + 4).toInt()
                    for (i in 0 until n) {
                        val at = inner + 8 + i * 8
                        val v = u64(b, at)
                        if (v >= threshold) put64(b, at, v + delta)
                    }
                }
            }
        }
    }

    /** The old udta (if any) with [e] applied: its other boxes and its other ilst items kept as they are. */
    private fun udta(m: ByteArray, old: Box?, e: TagEdit): ByteArray? {
        val keep = ByteArrayOutputStream()
        val items = ArrayList<Pair<String, ByteArray>>()
        if (old != null) {
            val kids = boxes(m, old.start.toInt() + old.header, (old.start + old.size).toInt()) ?: return null
            for (c in kids) {
                if (c.type != "meta") { keep.write(m, c.start.toInt(), c.size.toInt()); continue }
                // iTunes' meta is a full box (4 bytes of version and flags first); QuickTime's isn't
                var at = c.start.toInt() + c.header
                if (String(m, at + 4, 4, Charsets.ISO_8859_1) != "hdlr") at += 4
                for (k in boxes(m, at, (c.start + c.size).toInt()) ?: return null) {
                    if (k.type != "ilst") continue
                    for (i in boxes(m, k.start.toInt() + k.header, (k.start + k.size).toInt()) ?: return null)
                        items += i.type to m.copyOfRange(i.start.toInt(), (i.start + i.size).toInt())
                }
            }
        }
        fun set(type: String, item: ByteArray?, also: Set<String> = emptySet()) {
            items.removeAll { it.first == type || it.first in also }
            if (item != null) items += type to item
        }
        fun text(type: String, value: String?, also: Set<String> = emptySet()) {
            if (value != null) set(type, if (value.isEmpty()) null else item(type, 1, value.toByteArray(Charsets.UTF_8)), also)
        }
        text("©nam", e.title)
        text("©ART", e.artist)
        text("©alb", e.album)
        text("©day", e.year)
        text("©gen", e.genre, setOf("gnre"))
        text("©cmt", e.comment)
        e.track?.let { t -> set("trkn", if (t <= 0) null else item("trkn", 0, byteArrayOf(0, 0, (t shr 8).toByte(), t.toByte(), 0, 0, 0, 0))) }
        if (e.removeCover) set("covr", null)
        e.cover?.let { set("covr", item("covr", if (Tags.isPng(it)) 14 else 13, it)) }
        val ilst = ByteArrayOutputStream()
        for ((_, bytes) in items) ilst.write(bytes)
        val hdlr = ByteArrayOutputStream().apply {
            write(ByteArray(8))                                   // version/flags, pre_defined
            write("mdir".toByteArray(Charsets.ISO_8859_1))
            write("appl".toByteArray(Charsets.ISO_8859_1)); write(ByteArray(8))
            write(0)                                              // empty name
        }.toByteArray()
        val meta = ByteArrayOutputStream().apply {
            write(ByteArray(4))                                   // version/flags
            write(box("hdlr", hdlr))
            write(box("ilst", ilst.toByteArray()))
        }.toByteArray()
        keep.write(box("meta", meta))
        return box("udta", keep.toByteArray())
    }

    /**
     * The file's text items (©wrt, cprt…; freeform "----" ones as "----:<NAME>"), for [Credits]. Empty when there are none.
     */
    fun texts(file: File): Map<String, String> = runCatching {
        val top = RandomAccessFile(file, "r").use { boxes(it, 0, it.length()) } ?: return emptyMap()
        val moov = top.firstOrNull { it.type == "moov" }?.takeIf { it.size < 64L * 1024 * 1024 } ?: return emptyMap()
        val m = ByteArray(moov.size.toInt())
        RandomAccessFile(file, "r").use { it.seek(moov.start); it.readFully(m) }
        val udta = boxes(m, moov.header, m.size)?.firstOrNull { it.type == "udta" } ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (c in boxes(m, udta.start.toInt() + udta.header, (udta.start + udta.size).toInt()) ?: return emptyMap()) {
            if (c.type != "meta") continue
            var at = c.start.toInt() + c.header
            if (String(m, at + 4, 4, Charsets.ISO_8859_1) != "hdlr") at += 4
            val ilst = boxes(m, at, (c.start + c.size).toInt())?.firstOrNull { it.type == "ilst" } ?: continue
            for (i in boxes(m, ilst.start.toInt() + ilst.header, (ilst.start + ilst.size).toInt()) ?: continue) {
                var name = i.type
                var text: String? = null
                for (k in boxes(m, i.start.toInt() + i.header, (i.start + i.size).toInt()) ?: continue) {
                    val from = k.start.toInt() + k.header
                    val to = (k.start + k.size).toInt()
                    when (k.type) {
                        "name" -> if (to - from > 4) name = "----:" + String(m, from + 4, to - from - 4, Charsets.UTF_8).uppercase()
                        // data: type (1 = text), locale, the text
                        "data" -> if (to - from > 8 && u32(m, from) == 1L) text = String(m, from + 8, to - from - 8, Charsets.UTF_8)
                    }
                }
                if (!text.isNullOrBlank()) out[name] = text.trim()
            }
        }
        out
    }.getOrDefault(emptyMap())

    private fun item(type: String, kind: Int, payload: ByteArray): ByteArray {
        val data = ByteArrayOutputStream()
        DataOutputStream(data).apply { writeInt(kind); writeInt(0); write(payload) }
        return box(type, box("data", data.toByteArray()))
    }

    private fun box(type: String, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(body.size + 8)
        DataOutputStream(out).apply {
            writeInt(body.size + 8)
            write(type.toByteArray(Charsets.ISO_8859_1))
            write(body)
        }
        return out.toByteArray()
    }

    private fun u32(b: ByteArray, o: Int): Long =
        ((b[o].toLong() and 0xff) shl 24) or ((b[o + 1].toLong() and 0xff) shl 16) or ((b[o + 2].toLong() and 0xff) shl 8) or (b[o + 3].toLong() and 0xff)

    private fun u64(b: ByteArray, o: Int): Long = (u32(b, o) shl 32) or u32(b, o + 4)

    private fun put32(b: ByteArray, o: Int, v: Long) {
        b[o] = (v ushr 24).toByte(); b[o + 1] = (v ushr 16).toByte(); b[o + 2] = (v ushr 8).toByte(); b[o + 3] = v.toByte()
    }

    private fun put64(b: ByteArray, o: Int, v: Long) { put32(b, o, v ushr 32); put32(b, o + 4, v) }

    /** Reads back the title (for tests and checks). */
    fun readTitle(file: File): String? {
        val bytes = file.readBytes()
        val i = indexOf(bytes, "©nam".toByteArray(Charsets.ISO_8859_1))
        if (i < 4) return null
        val itemSize = u32(bytes, i - 4).toInt()
        return String(bytes, i + 4 + 16, itemSize - 8 - 16, Charsets.UTF_8)
    }

    private fun indexOf(h: ByteArray, n: ByteArray): Int {
        outer@ for (i in 0..h.size - n.size) {
            for (j in n.indices) if (h[i + j] != n[j]) continue@outer
            return i
        }
        return -1
    }
}
