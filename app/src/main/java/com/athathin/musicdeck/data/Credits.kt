package com.athathin.musicdeck.data

import java.io.File

/**
 * Who made a song, from its tags: songwriter, lyricist, producer, remixer, conductor, label, copyright (ID3 frames and
 * iTunes items; other formats through Android's reader). The same roles as the PC's `Library.Credits`. Empty for streams.
 */
object Credits {
    fun of(song: Song): List<Pair<String, String>> {
        if (song.isStream) return emptyList()
        val file = File(song.id)
        if (!file.isFile) return emptyList()
        val out = ArrayList<Pair<String, String>>()
        fun add(role: String, names: String?) { names?.trim()?.takeIf { it.isNotEmpty() }?.let { out += role to it } }
        when (file.extension.lowercase()) {
            "mp3" -> {
                val t = Id3Tags.texts(file)
                fun one(vararg ids: String) = ids.firstNotNullOfOrNull { id -> t[id]?.takeIf { it.isNotEmpty() }?.joinToString(", ") }
                // the involved-people list: role, name, role, name…
                fun involved(role: String) = (t["TIPL"] ?: t["IPLS"])?.chunked(2)?.filter { it.size == 2 && it[0].equals(role, true) }
                    ?.map { it[1] }?.takeIf { it.isNotEmpty() }?.joinToString(", ")
                add("Written by", one("TCOM"))
                add("Lyrics by", one("TEXT", "TXXX:LYRICIST"))
                add("Produced by", involved("producer") ?: one("TXXX:PRODUCER"))
                add("Remixed by", one("TPE4", "TXXX:REMIXER"))
                add("Conductor", one("TPE3"))
                add("Label", one("TPUB", "TXXX:LABEL"))
                add("Copyright", one("TCOP"))
            }
            "m4a", "mp4", "aac", "m4b" -> {
                val t = Mp4Tags.texts(file)
                add("Written by", t["©wrt"])
                add("Lyrics by", t["----:LYRICIST"])
                add("Produced by", t["----:PRODUCER"])
                add("Remixed by", t["----:REMIXER"])
                add("Conductor", t["----:CONDUCTOR"] ?: t["©con"])
                add("Label", t["----:LABEL"] ?: t["----:PUBLISHER"])
                add("Copyright", t["cprt"])
            }
            else -> runCatching {
                val r = android.media.MediaMetadataRetriever()
                try {
                    r.setDataSource(file.path)
                    add("Written by", r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_COMPOSER))
                    add("Lyrics by", r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_WRITER))
                } finally { r.release() }
            }
        }
        return out
    }
}
