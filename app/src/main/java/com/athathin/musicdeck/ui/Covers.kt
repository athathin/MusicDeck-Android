package com.athathin.musicdeck.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import com.athathin.musicdeck.data.Library
import com.athathin.musicdeck.data.Song
import com.athathin.musicdeck.data.Streaming
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Album covers: read from the song (or YouTube's thumbnail for streams) once, kept in memory. */
object Covers {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val none = HashSet<String>()

    fun key(s: Song, px: Int) = (if (s.isStream) s.id else if (s.album.isNotEmpty()) s.artistOrUnknown + "|" + s.album else s.id) + "@" + px

    fun cached(s: Song, px: Int): Bitmap? = cache.get(key(s, px))

    /** Forgets every cover read (after tags changed). */
    fun forget() { cache.evictAll(); synchronized(none) { none.clear() } }
    fun known(s: Song, px: Int) = cache.get(key(s, px)) != null || synchronized(none) { key(s, px) in none }

    /** Reads a cover (blocks). */
    fun load(s: Song, px: Int): Bitmap? {
        val k = key(s, px)
        cache.get(k)?.let { return it }
        if (synchronized(none) { k in none }) return null
        val bytes = runCatching {
            if (s.isStream) Streaming.coverUrl(s)?.let { url -> Streaming.http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { it.body?.bytes() } }
            else Library.cover(s)
        }.getOrNull()
        val bmp = bytes?.let { decode(it, px, square = s.isYouTube) }
        if (bmp != null) cache.put(k, bmp) else synchronized(none) { none += k }
        return bmp
    }

    private fun decode(bytes: ByteArray, px: Int, square: Boolean): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= px && bounds.outHeight / (sample * 2) >= px) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        if (!square) return bmp
        // YouTube's hqdefault is 4:3 with black bars around a 16:9 picture: the middle square is the picture
        val side = minOf(bmp.width, (bmp.height * 0.75).toInt())
        return Bitmap.createBitmap(bmp, (bmp.width - side) / 2, (bmp.height - side) / 2, side, side)
    }
}

/** A song's cover in a rounded square (a note while there's none). */
@Composable
fun Cover(song: Song?, size: Dp, corner: Dp = size / 8, modifier: Modifier = Modifier) {
    val px = (size.value * 2.5f).toInt().coerceAtMost(900)
    var bmp by remember(song?.id, px) { mutableStateOf(song?.let { Covers.cached(it, px) }) }
    if (song != null && bmp == null && !Covers.known(song, px)) {
        LaunchedEffect(song.id, px) { bmp = withContext(Dispatchers.IO) { Covers.load(song, px) } }
    }
    Box(modifier.size(size).clip(RoundedCornerShape(corner)).background(Pd.Key), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.Filled.MusicNote, null, tint = Pd.Muted, modifier = Modifier.size(size * 0.42f))
    }
}
