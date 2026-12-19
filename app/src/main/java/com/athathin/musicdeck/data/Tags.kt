package com.athathin.musicdeck.data

import java.io.File

/** A change to a song's tags: null keeps what the file has, "" (or 0 for the track) removes it. */
data class TagEdit(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val year: String? = null,
    val track: Int? = null,
    val genre: String? = null,
    val comment: String? = null,
    val cover: ByteArray? = null,
    val removeCover: Boolean = false,
) {
    val isEmpty get() = title == null && artist == null && album == null && year == null && track == null && genre == null &&
        comment == null && cover == null && !removeCover
}

/** Writes tags into MP3 (ID3v2), M4A and Opus (.opus, Vorbis comments) files, keeping everything it isn't told to change (lyrics, other tags). */
object Tags {
    fun canEdit(path: String) = File(path).extension.lowercase() in setOf("mp3", "m4a", "mp4", "aac", "opus")

    /** Returns false when the file couldn't be changed (left as it was). */
    fun write(file: File, edit: TagEdit): Boolean {
        if (edit.isEmpty) return true
        return when (file.extension.lowercase()) {
            "mp3" -> Id3Tags.write(file, edit)
            "m4a", "mp4", "aac" -> Mp4Tags.write(file, edit)
            "opus" -> OggOpus.write(file, edit)
            else -> false
        }
    }

    fun isPng(b: ByteArray) = b.size > 4 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte()
}
