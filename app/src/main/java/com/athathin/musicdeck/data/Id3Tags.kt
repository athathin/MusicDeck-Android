package com.athathin.musicdeck.data

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile

/**
 * ID3v2 tags in MP3 files. Keeps the file's tag version (2.3 or 2.4; a new tag is 2.3, what Windows and most players read
 * best) and every frame it isn't told to change (lyrics, album artist, …). The tag is rewritten in place when it fits in
 * the old one's room, else the file is rewritten with some room to spare. Leaves the file alone when it can't do it safely
 * (an unsynchronised tag).
 */
object Id3Tags {
    private class Frame(val id: String, val flags: Int, val body: ByteArray)

    /** Returns false when the file was left as it was. */
    fun write(file: File, edit: TagEdit): Boolean {
        val (version, oldSize, frames) = read(file) ?: return false
        val v4 = version == 4
        val list = frames.toMutableList()
        fun set(ids: Set<String>, frame: Frame?) {
            list.removeAll { it.id in ids }
            if (frame != null) list += frame
        }
        fun text(id: String, value: String?, also: Set<String> = emptySet()) {
            if (value == null) return
            set(also + id, if (value.isEmpty()) null else Frame(id, 0, textBody(value, v4)))
        }
        text("TIT2", edit.title)
        text("TPE1", edit.artist)
        text("TALB", edit.album)
        text(if (v4) "TDRC" else "TYER", edit.year, setOf("TYER", "TDRC", "TDAT"))
        text("TRCK", edit.track?.let { if (it > 0) it.toString() else "" })
        text("TCON", edit.genre)
        edit.comment?.let { c -> set(setOf("COMM"), if (c.isEmpty()) null else Frame("COMM", 0, commentBody(c, v4))) }
        if (edit.removeCover) set(setOf("APIC"), null)
        edit.cover?.let { set(setOf("APIC"), Frame("APIC", 0, pictureBody(it))) }

        val body = ByteArrayOutputStream()
        for (f in list) {
            body.write(f.id.toByteArray(Charsets.ISO_8859_1))
            body.write(if (v4) syncsafe(f.body.size) else int32(f.body.size))
            body.write(f.flags shr 8); body.write(f.flags and 0xFF)
            body.write(f.body)
        }
        val frameBytes = body.toByteArray()
        RandomAccessFile(file, "rw").use { raf ->
            // fits in the old tag's room: only the tag is written
            if (oldSize > 0 && frameBytes.size <= oldSize) {
                raf.seek(0)
                raf.write(header(version, oldSize))
                raf.write(frameBytes)
                raf.write(ByteArray(oldSize - frameBytes.size))
                return true
            }
        }
        val room = frameBytes.size + 2048
        val audioStart = if (oldSize > 0) 10L + oldSize else 0L
        val tmp = File(file.parentFile, file.name + ".tagging")
        RandomAccessFile(file, "r").use { src ->
            tmp.outputStream().buffered(1 shl 16).use { out ->
                out.write(header(version, room))
                out.write(frameBytes)
                out.write(ByteArray(room - frameBytes.size))
                src.seek(audioStart)
                val buf = ByteArray(1 shl 16)
                while (true) { val n = src.read(buf); if (n < 0) break; out.write(buf, 0, n) }
            }
        }
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) { tmp.delete(); return false }
        }
        return true
    }

    /**
     * The tag's text frames (TCOM, TPUB, TIPL…: each value; TXXX as "TXXX:<description>"), for [Credits]. Empty when there
     * is no tag or it can't be read.
     */
    fun texts(file: File): Map<String, List<String>> {
        val frames = runCatching { read(file) }.getOrNull()?.third ?: return emptyMap()
        val out = LinkedHashMap<String, List<String>>()
        for (f in frames) {
            if (!f.id.startsWith("T") || f.body.isEmpty()) continue
            val values = decode(f.body)
            if (f.id == "TXXX") { if (values.size >= 2) out["TXXX:" + values[0].uppercase()] = values.drop(1) }
            else out[f.id] = values
        }
        return out
    }

    /** A text frame's body (encoding byte, then strings ended by nulls) → its strings. */
    private fun decode(body: ByteArray): List<String> {
        val enc = body[0].toInt()
        val wide = enc == 1 || enc == 2
        val charset = when (enc) { 1 -> Charsets.UTF_16; 2 -> Charsets.UTF_16BE; 3 -> Charsets.UTF_8; else -> Charsets.ISO_8859_1 }
        val parts = ArrayList<String>()
        var start = 1
        var i = 1
        while (i < body.size) {
            val isEnd = if (wide) i + 1 < body.size && body[i].toInt() == 0 && body[i + 1].toInt() == 0 && (i - start) % 2 == 0 else body[i].toInt() == 0
            if (isEnd) {
                parts += String(body, start, i - start, charset)
                i += if (wide) 2 else 1
                start = i
            } else i++
        }
        if (start < body.size) parts += String(body, start, body.size - start, charset)
        return parts.map { it.trim('\uFEFF', ' ') }.filter { it.isNotEmpty() }
    }

    /** The tag's version (3 or 4; 3 when there is none), its size (0 when none) and frames; null when it can't be kept. */
    private fun read(file: File): Triple<Int, Int, List<Frame>>? {
        RandomAccessFile(file, "r").use { raf ->
            if (raf.length() < 10) return Triple(3, 0, emptyList())
            val h = ByteArray(10)
            raf.readFully(h)
            if (String(h, 0, 3, Charsets.ISO_8859_1) != "ID3") return Triple(3, 0, emptyList())
            val major = h[3].toInt()
            val flags = h[5].toInt() and 0xFF
            val size = unsyncsafe(h, 6)
            if (flags and 0x80 != 0) return null                    // unsynchronised: not rewritten
            if (major == 2) return Triple(3, size, emptyList())      // 2.2 (rare): replaced by a new 2.3 tag
            if (major != 3 && major != 4) return null
            if (flags and 0x10 != 0) return null                    // a 2.4 footer: not handled
            if (10L + size > raf.length()) return null
            val tag = ByteArray(size)
            raf.readFully(tag)
            var at = 0
            if (flags and 0x40 != 0) at += if (major == 4) unsyncsafe(tag, 0) else 4 + int32(tag, 0)   // extended header
            val frames = ArrayList<Frame>()
            while (at + 10 <= size) {
                if (tag[at].toInt() == 0) break                       // padding
                val id = String(tag, at, 4, Charsets.ISO_8859_1)
                if (!id.all { it in 'A'..'Z' || it in '0'..'9' }) break
                val len = if (major == 4) unsyncsafe(tag, at + 4) else int32(tag, at + 4)
                val fflags = ((tag[at + 8].toInt() and 0xFF) shl 8) or (tag[at + 9].toInt() and 0xFF)
                if (len < 0 || at + 10 + len > size) return null
                // compressed, encrypted or unsynchronised frames can't be copied as they are: dropped
                val odd = if (major == 4) fflags and 0x000F != 0 else fflags and 0x00E0 != 0
                if (!odd) frames += Frame(id, fflags, tag.copyOfRange(at + 10, at + 10 + len))
                at += 10 + len
            }
            return Triple(major, size, frames)
        }
    }

    private fun textBody(value: String, v4: Boolean): ByteArray =
        if (v4) byteArrayOf(3) + value.toByteArray(Charsets.UTF_8)
        else byteArrayOf(1) + byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + value.toByteArray(Charsets.UTF_16LE)

    private fun commentBody(value: String, v4: Boolean): ByteArray =
        if (v4) byteArrayOf(3) + "eng".toByteArray() + byteArrayOf(0) + value.toByteArray(Charsets.UTF_8)
        else byteArrayOf(1) + "eng".toByteArray() + byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0, 0) +
            byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + value.toByteArray(Charsets.UTF_16LE)

    private fun pictureBody(image: ByteArray): ByteArray =
        byteArrayOf(0) + (if (Tags.isPng(image)) "image/png" else "image/jpeg").toByteArray() + byteArrayOf(0, 3, 0) + image

    private fun header(version: Int, size: Int) =
        byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), version.toByte(), 0, 0) + syncsafe(size)

    private fun syncsafe(n: Int) = byteArrayOf((n shr 21 and 0x7F).toByte(), (n shr 14 and 0x7F).toByte(), (n shr 7 and 0x7F).toByte(), (n and 0x7F).toByte())
    private fun int32(n: Int) = byteArrayOf((n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
    private fun unsyncsafe(b: ByteArray, o: Int) =
        ((b[o].toInt() and 0x7F) shl 21) or ((b[o + 1].toInt() and 0x7F) shl 14) or ((b[o + 2].toInt() and 0x7F) shl 7) or (b[o + 3].toInt() and 0x7F)
    private fun int32(b: ByteArray, o: Int) =
        ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)
}
