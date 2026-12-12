package com.athathin.musicdeck.data

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * SoundCloud's AAC pieces, joined, make a fragmented MP4 in which every piece carries its own index (sidx) that knows only
 * its own ten seconds, and whose header says the song lasts 0: players show 10 s and can't seek past the first piece.
 * [whole] puts one index for the whole song after the header in their place and writes the length into the header.
 * Anything it doesn't recognise is left as it is. Same as the PC's `Services/Fmp4.cs`.
 */
object Fmp4 {
    private class Box(val type: String, val start: Int, val size: Int, val header: Int) {
        val body get() = start + header
        val end get() = start + size
    }

    private class Piece(val duration: Long, val sap: Long) {
        val parts = mutableListOf<Box>()
    }

    fun whole(d: ByteArray): ByteArray = try { rebuild(d) ?: d } catch (e: IndexOutOfBoundsException) { d } catch (e: IllegalArgumentException) { d }

    private fun rebuild(d: ByteArray): ByteArray? {
        val top = boxes(d, 0, d.size) ?: return null
        if (top.none { it.type == "moov" }) return null
        val head = mutableListOf<Box>()
        val pieces = mutableListOf<Piece>()
        var timescale = 0L
        var referenceId = 0L
        var earliest = 0L
        for (b in top) when (b.type) {
            "sidx" -> {
                var p = b.body
                val version = d[p].toInt()
                val id = u32(d, p + 4)
                val ts = u32(d, p + 8)
                val first: Long
                if (version == 0) { first = u32(d, p + 12); p += 20 } else { first = u64(d, p + 12); p += 28 }
                if (u16(d, p + 2) != 1) return null   // one reference each
                p += 4
                if (timescale == 0L) { timescale = ts; referenceId = id; earliest = first } else if (ts != timescale) return null
                pieces += Piece(u32(d, p + 4), u32(d, p + 8))
            }
            "styp" -> {}
            else -> if (pieces.isEmpty()) head += b else pieces.last().parts += b
        }
        if (pieces.size < 2 || timescale == 0L) return null
        val total = pieces.sumOf { it.duration }

        val o = ByteArrayOutputStream(d.size)
        for (b in head) if (b.type == "moov") o.write(moov(d, b, total, timescale)) else o.write(d, b.start, b.size)
        // the index: version 1, one reference per piece (its moof and mdat), right before the first piece
        val sidx = ByteBuffer.allocate(40 + 12 * pieces.size)
        sidx.putInt(sidx.capacity()).put("sidx".toByteArray(Charsets.ISO_8859_1)).putInt(1 shl 24)
        sidx.putInt(referenceId.toInt()).putInt(timescale.toInt()).putLong(earliest).putLong(0).putShort(0).putShort(pieces.size.toShort())
        for (p in pieces) {
            val size = p.parts.sumOf { it.size.toLong() }
            if (size > 0x7FFFFFFF) return null
            sidx.putInt(size.toInt()).putInt(p.duration.toInt()).putInt(p.sap.toInt())
        }
        o.write(sidx.array())
        for (p in pieces) for (b in p.parts) o.write(d, b.start, b.size)
        return o.toByteArray()
    }

    /** A copy of the header with the song's length in the movie (mvhd), track (tkhd) and media (mdhd) headers. */
    private fun moov(d: ByteArray, moov: Box, total: Long, timescale: Long): ByteArray {
        val m = d.copyOfRange(moov.start, moov.end)
        val children = boxes(m, moov.header, m.size).orEmpty()
        var movieScale = 0L
        for (b in children.filter { it.type == "mvhd" }) {
            val v0 = m[b.body].toInt() == 0
            movieScale = u32(m, b.body + if (v0) 12 else 20)
            setDuration(m, b.body, if (v0) 16 else 24, total * movieScale / timescale)
        }
        for (trak in children.filter { it.type == "trak" }) for (b in boxes(m, trak.body, trak.end).orEmpty()) {
            if (b.type == "tkhd" && movieScale > 0) setDuration(m, b.body, if (m[b.body].toInt() == 0) 20 else 28, total * movieScale / timescale)
            if (b.type != "mdia") continue
            for (h in boxes(m, b.body, b.end).orEmpty().filter { it.type == "mdhd" }) {
                val v0 = m[h.body].toInt() == 0
                setDuration(m, h.body, if (v0) 16 else 24, total * u32(m, h.body + if (v0) 12 else 20) / timescale)
            }
        }
        return m
    }

    private fun setDuration(m: ByteArray, body: Int, offset: Int, value: Long) {
        val b = ByteBuffer.wrap(m)
        if (m[body].toInt() == 0) { if (value <= 0xFFFFFFFFL) b.putInt(body + offset, value.toInt()) } else b.putLong(body + offset, value)
    }

    private fun boxes(d: ByteArray, from: Int, to: Int): List<Box>? {
        val list = mutableListOf<Box>()
        var at = from
        while (at + 8 <= to) {
            var size = u32(d, at)
            var header = 8
            if (size == 1L) { size = u64(d, at + 8); header = 16 } else if (size == 0L) size = (to - at).toLong()
            if (size < header || at + size > to) return null
            list += Box(String(d, at + 4, 4, Charsets.ISO_8859_1), at, size.toInt(), header)
            at += size.toInt()
        }
        return if (at == to) list else null
    }

    private fun u16(d: ByteArray, at: Int) = ByteBuffer.wrap(d).getShort(at).toInt() and 0xFFFF
    private fun u32(d: ByteArray, at: Int) = ByteBuffer.wrap(d).getInt(at).toLong() and 0xFFFFFFFFL
    private fun u64(d: ByteArray, at: Int) = ByteBuffer.wrap(d).getLong(at)
}
