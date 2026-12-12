package com.athathin.musicdeck.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.athathin.musicdeck.data.CoverCandidate
import com.athathin.musicdeck.data.CoverFinder
import com.athathin.musicdeck.data.Library
import com.athathin.musicdeck.data.Song
import com.athathin.musicdeck.data.TagEdit
import com.athathin.musicdeck.data.Tags
import com.athathin.musicdeck.playback.CoverProvider
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a song file says now (the editor's starting point). */
private data class FileTags(val title: String, val artist: String, val album: String, val year: String, val track: String, val genre: String)

private fun readTags(path: String, song: Song): FileTags {
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(path)
        fun k(key: Int) = r.extractMetadata(key)?.trim().orEmpty()
        FileTags(
            k(MediaMetadataRetriever.METADATA_KEY_TITLE).ifEmpty { song.title },
            k(MediaMetadataRetriever.METADATA_KEY_ARTIST),
            k(MediaMetadataRetriever.METADATA_KEY_ALBUM),
            k(MediaMetadataRetriever.METADATA_KEY_YEAR).takeIf { it != "0" }.orEmpty(),
            k(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER).substringBefore('/').trim().takeIf { it != "0" }.orEmpty(),
            k(MediaMetadataRetriever.METADATA_KEY_GENRE),
        )
    } catch (e: Exception) {
        FileTags(song.title, song.artist, song.album, "", "", "")
    } finally {
        runCatching { r.release() }
    }
}

/** A picture made ready for a tag: at most 1000 px, JPEG. */
private fun prepare(bytes: ByteArray): ByteArray? {
    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
    val scale = minOf(1f, 1000f / maxOf(bmp.width, bmp.height))
    val small = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
    return ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
}

/**
 * Edit a song's details: title, artist, album, genre, track and year, and its cover (found online in iTunes and Deezer,
 * a picture of yours, or none). Written into the file itself (MP3 and M4A), so the PC sees it after SyncDeck syncs.
 */
@Composable
fun TagEditor(song: Song, close: (message: String?) -> Unit) {
    BackHandler { close(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var original by remember { mutableStateOf<FileTags?>(null) }
    var title by remember { mutableStateOf("") }
    var artist by remember { mutableStateOf("") }
    var album by remember { mutableStateOf("") }
    var year by remember { mutableStateOf("") }
    var track by remember { mutableStateOf("") }
    var genre by remember { mutableStateOf("") }
    var cover by remember { mutableStateOf<Bitmap?>(null) }
    var newCover by remember { mutableStateOf<ByteArray?>(null) }
    var removeCover by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<CoverCandidate>?>(null) }
    var looking by remember { mutableStateOf(false) }
    var wholeAlbum by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(song.id) {
        val t = withContext(Dispatchers.IO) { readTags(song.id, song) }
        original = t
        title = t.title; artist = t.artist; album = t.album; year = t.year; track = t.track; genre = t.genre
        cover = withContext(Dispatchers.IO) { Library.cover(song)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } }
    }
    val albumMates = remember(album, artist) {
        if (album.isBlank()) emptyList()
        else Library.songs.value.filter { !it.isStream && it.id != song.id && it.album.equals(album.trim(), true) && it.artist.equals(artist.trim(), true) && Tags.canEdit(it.id) }
    }

    fun setCover(bytes: ByteArray?) {
        newCover = bytes
        removeCover = bytes == null
        cover = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            val bytes = withContext(Dispatchers.IO) { runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() }?.let(::prepare) }.getOrNull() }
            if (bytes != null) setCover(bytes) else problem = "That picture couldn't be read."
        }
    }

    fun save() {
        val o = original ?: return
        fun changed(now: String, was: String) = now.trim().takeIf { it != was }
        val edit = TagEdit(
            title = changed(title, o.title), artist = changed(artist, o.artist), album = changed(album, o.album),
            year = changed(year, o.year), genre = changed(genre, o.genre),
            track = changed(track, o.track)?.let { it.toIntOrNull() ?: 0 },
            cover = newCover, removeCover = removeCover && newCover == null,
        )
        busy = true
        scope.launch {
            val failed = withContext(Dispatchers.IO) {
                val paths = mutableListOf<String>()
                val bad = mutableListOf<String>()
                if (runCatching { Tags.write(File(song.id), edit) }.getOrDefault(false)) paths += song.id else bad += song.title
                if (wholeAlbum && (newCover != null || edit.removeCover)) for (m in albumMates) {
                    val e = TagEdit(cover = newCover, removeCover = edit.removeCover)
                    if (runCatching { Tags.write(File(m.id), e) }.getOrDefault(false)) paths += m.id else bad += m.title
                }
                Covers.forget()
                CoverProvider.forget(context)
                if (paths.isNotEmpty()) MediaScannerConnection.scanFile(context, paths.toTypedArray(), null, null)
                bad
            }
            busy = false
            if (failed.isEmpty()) close("Saved the details") else problem = "Couldn't write into: " + failed.joinToString(", ")
        }
    }

    Surface(color = Pd.Background, modifier = Modifier.fillMaxSize().clickable(enabled = false) {}) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(4.dp)) {
                IconButton(onClick = { close(null) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Column(Modifier.weight(1f)) {
                    Text("Edit details", fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                    Muted(File(song.id).name, 12.5)
                }
                TextButton(onClick = { save() }, enabled = !busy && original != null) { Text("Save") }
            }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
                problem?.let { Text(it, color = Pd.Bad, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp)) }
                Row(verticalAlignment = Alignment.Top) {
                    Box(Modifier.size(132.dp).clip(RoundedCornerShape(12.dp)).background(Pd.Panel), contentAlignment = Alignment.Center) {
                        cover?.let { Image(it.asImageBitmap(), "Cover", Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                            ?: Icon(Icons.Filled.MusicNote, null, tint = Pd.Muted, modifier = Modifier.size(40.dp))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(onClick = {
                            looking = true; problem = null
                            scope.launch {
                                results = withContext(Dispatchers.IO) { CoverFinder.find(artist, album, title) }
                                looking = false
                                if (results.isNullOrEmpty()) problem = "No covers found: check the artist and album, then try again."
                            }
                        }, enabled = !looking) { Text(if (looking) "Looking…" else "Find cover online") }
                        OutlinedButton(onClick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text("Choose a picture…") }
                        if (cover != null) TextButton(onClick = { setCover(null) }) { Text("Remove the cover", color = Pd.Muted) }
                    }
                }
                results?.takeIf { it.isNotEmpty() }?.let { found ->
                    Muted("Pick one (it also fills in an empty album and year):", 13, Modifier.padding(top = 14.dp, bottom = 6.dp))
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        for (c in found) CoverChoice(c) {
                            scope.launch {
                                val bytes = withContext(Dispatchers.IO) { CoverFinder.download(c)?.let(::prepare) }
                                if (bytes == null) { problem = "That cover couldn't be downloaded."; return@launch }
                                setCover(bytes)
                                if (album.isBlank()) album = c.album
                                if (year.isBlank() && c.year > 0) year = c.year.toString()
                                results = null
                            }
                        }
                    }
                }
                if ((newCover != null || removeCover) && albumMates.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    Checkbox(wholeAlbum, { wholeAlbum = it })
                    Text("Use it for the whole album (${albumMates.size + 1} songs)", fontSize = 14.sp)
                }
                Spacer(Modifier.height(12.dp))
                @Composable fun field(label: String, value: String, set: (String) -> Unit, modifier: Modifier = Modifier.fillMaxWidth(), number: Boolean = false) =
                    OutlinedTextField(value, set, label = { Text(label) }, singleLine = true, modifier = modifier.padding(bottom = 8.dp),
                        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default)
                field("Title", title, { title = it })
                field("Artist", artist, { artist = it })
                field("Album", album, { album = it })
                field("Genre", genre, { genre = it })
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    field("Track", track, { v -> track = v.filter { it.isDigit() }.take(3) }, Modifier.weight(1f), number = true)
                    field("Year", year, { v -> year = v.filter { it.isDigit() }.take(4) }, Modifier.weight(1f), number = true)
                }
                Muted("Written into the file, so the PC shows the same once SyncDeck syncs it.", 12.5, Modifier.padding(top = 4.dp, bottom = 24.dp))
            }
        }
    }
}

@Composable
private fun CoverChoice(c: CoverCandidate, onPick: () -> Unit) {
    var bmp by remember(c.thumb) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(c.thumb) {
        bmp = withContext(Dispatchers.IO) {
            runCatching {
                com.athathin.musicdeck.data.Streaming.http.newCall(okhttp3.Request.Builder().url(c.thumb).build()).execute()
                    .use { it.body?.bytes() }?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            }.getOrNull()
        }
    }
    Column(Modifier.width(96.dp).clickable(onClick = onPick)) {
        Box(Modifier.size(96.dp).clip(RoundedCornerShape(8.dp)).background(Pd.Panel).border(1.dp, Pd.Panel, RoundedCornerShape(8.dp))) {
            bmp?.let { Image(it.asImageBitmap(), c.album, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        }
        Text(c.album, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(listOf(c.artist, if (c.year > 0) c.year.toString() else "", c.source).filter { it.isNotEmpty() }.joinToString(" · "),
            fontSize = 10.5.sp, color = Pd.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
