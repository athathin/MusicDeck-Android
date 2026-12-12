package com.athathin.musicdeck.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.athathin.musicdeck.data.Library
import com.athathin.musicdeck.data.Song
import com.athathin.musicdeck.ui.Covers
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest

/**
 * Song covers as content:// addresses, for screens outside the app: Android Auto only shows artwork it can open this
 * way (not web addresses). Serves any song's cover: the picture in your own file, or the YouTube, SoundCloud, Bandcamp
 * or Spotify cover of a stream. Read-only; covers are kept as small JPEGs in the cache folder.
 */
class CoverProvider : ContentProvider() {
    companion object {
        const val AUTHORITY = "com.athathin.musicdeck.covers"
        private const val PX = 512

        /** Forgets the covers made for the car (after tags changed). */
        fun forget(context: android.content.Context) { File(context.cacheDir, "covers").deleteRecursively() }

        fun uri(songId: String): Uri = Uri.Builder().scheme("content").authority(AUTHORITY).path("song").appendQueryParameter("id", songId).build()

        private fun name(id: String) = MessageDigest.getInstance("SHA-1").digest(id.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Covers are read-only")
        val id = uri.getQueryParameter("id") ?: throw FileNotFoundException()
        val dir = File(context!!.cacheDir, "covers").apply { mkdirs() }
        val file = File(dir, name(id) + ".jpg")
        if (!file.exists() || file.length() == 0L) {
            val song = Library.songs.value.firstOrNull { it.id == id } ?: Song(id, "")
            val bmp = Covers.load(song, PX) ?: throw FileNotFoundException("No cover")
            val tmp = File(dir, file.name + ".tmp")
            tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            tmp.renameTo(file)
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri) = "image/jpeg"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
