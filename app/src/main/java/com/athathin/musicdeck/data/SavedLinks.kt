package com.athathin.musicdeck.data

import java.io.File

/**
 * Which saved file came from which stream, so a playlist doesn't lose a song when its saved copy is deleted: the entry
 * plays the stream again, and "Keep on this phone" saves it again. Tab-separated lines (path relative to the music
 * folder with forward slashes, song id, Unix ms) in <music>/.musicdeck/saved/<device>.tsv; each device writes only its
 * own file (no sync conflicts) and reads all of them. Same files as the PC's `Services/SavedLinks.cs`.
 */
object SavedLinks {
    private class Entry(val id: String, val at: Long, val device: String)

    /** The music folder (the playlists' root unless set). */
    var root: () -> File = { Playlists.root() }
    private var readFrom: String? = null
    private var readStamp: Any? = null
    private var map: Map<String, Entry> = emptyMap()

    fun folder(music: File = root()) = File(music, ".musicdeck/saved")

    /** Remembers that [path] (a file in the music folder) is the saved copy of [songId]. */
    @Synchronized
    fun add(path: String, songId: String, music: File = root()) {
        val rel = relative(music, path) ?: return
        runCatching {
            val dir = folder(music).apply { mkdirs() }
            File(dir, "${History.device}.tsv").appendText("$rel\t$songId\t${System.currentTimeMillis()}\n")
            readFrom = null
        }
    }

    /** The stream a missing saved file came from, or null. */
    @Synchronized
    fun streamFor(path: String, music: File = root()): String? {
        val rel = relative(music, path) ?: return null
        return load(music)[rel]?.id?.takeIf { Streaming.isStreamId(it) }
    }

    /** Another device saved [songId] in the last ten minutes: its file is probably still on its way (SyncDeck). */
    @Synchronized
    fun savedElsewhereJustNow(songId: String, music: File = root()): Boolean {
        val since = System.currentTimeMillis() - 10 * 60_000
        return load(music).values.any { it.id == songId && it.device != History.device && it.at > since }
    }

    private fun load(music: File): Map<String, Entry> {
        val files = folder(music).listFiles { f -> f.isFile && f.name.endsWith(".tsv") }.orEmpty()
        // (not only the newest time: SyncDeck brings another device's file with the time it was written there)
        val stamp = folderStamp(folder(music), ".tsv")
        if (readFrom == music.path && stamp == readStamp) return map
        val m = HashMap<String, Entry>()
        for (f in files) runCatching {
            val device = f.name.removeSuffix(".tsv")
            for (line in f.readLines()) {
                val p = line.split('\t')
                val at = p.getOrNull(2)?.toLongOrNull() ?: continue
                // the newest saving of a path wins, whichever device made it
                if ((m[p[0]]?.at ?: -1) < at) m[p[0]] = Entry(p[1], at, device)
            }
        }
        readFrom = music.path; readStamp = stamp; map = m
        return m
    }

    internal fun relative(music: File, path: String): String? = runCatching {
        val base = music.canonicalPath.trimEnd(File.separatorChar) + File.separatorChar
        File(path).canonicalPath.takeIf { it.startsWith(base) }?.removePrefix(base)?.replace(File.separatorChar, '/')
    }.getOrNull()
}
