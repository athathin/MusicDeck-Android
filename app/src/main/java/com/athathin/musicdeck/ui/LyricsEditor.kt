package com.athathin.musicdeck.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.athathin.musicdeck.data.Lyrics
import com.athathin.musicdeck.data.LyricsText
import com.athathin.musicdeck.data.Song
import com.athathin.musicdeck.playback.Engine
import kotlinx.coroutines.delay

/**
 * Write a song's lyrics, then optionally time them: the song plays and you tap Stamp as each line starts. Saved as an .lrc
 * next to your own song, or in <music>/.musicdeck/lyrics for a streamed one (the PC reads the same files).
 */
@Composable
fun LyricsEditor(song: Song, existing: LyricsText?, close: (saved: Boolean) -> Unit) {
    BackHandler { close(false) }
    var text by remember { mutableStateOf(existing?.lines?.joinToString("\n") { it.second } ?: "") }
    var timing by remember { mutableStateOf(false) }
    var texts by remember { mutableStateOf(listOf<String>()) }
    val times = remember { mutableStateListOf<Long?>() }
    var at by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var pos by remember { mutableLongStateOf(0L) }
    val isThis = Engine.now.collectAsState().value.song?.id == song.id
    LaunchedEffect(timing) { while (timing) { pos = Engine.player.currentPosition; delay(100) } }

    fun playIfNeeded() { if (Engine.now.value.song?.id != song.id) Engine.playList(listOf(song), 0) }

    fun startTiming() {
        val t = text.replace("\r", "").split('\n').map { it.trim() }.dropLastWhile { it.isEmpty() }
        if (t.isEmpty()) return
        val keep = existing?.timed == true && existing.lines.map { it.second.trim() } == t
        texts = t
        times.clear(); times.addAll(t.indices.map { if (keep) existing!!.lines[it].first else null })
        at = 0
        playIfNeeded()
        timing = true
    }

    fun save() {
        val lines: List<Pair<Long?, String>> = if (timing) {
            var last = -1L
            val any = times.any { it != null }
            texts.indices.map { i ->
                val t = times[i]?.takeIf { it >= last }
                if (t != null) last = t
                (t ?: if (any) maxOf(0L, last) else null) to texts[i]
            }
        } else text.replace("\r", "").split('\n').map { it.trimEnd() }.dropLastWhile { it.isEmpty() }.map { null to it }
        if (lines.isEmpty()) return
        if (Lyrics.save(song, Lyrics.toLrc(song, lines))) close(true) else failed = true
    }

    Surface(color = Pd.Background, modifier = Modifier.fillMaxSize().clickable(enabled = false) {}) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(4.dp)) {
                IconButton(onClick = { close(false) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Column(Modifier.weight(1f)) {
                    Text("Lyrics", fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                    Muted(song.title + " · " + song.artistOrUnknown, 12.5)
                }
                TextButton(onClick = { save() }) { Text("Save") }
            }
            if (failed) Muted("Couldn't save them (is the music folder writable?).", 13, Modifier.padding(horizontal = 16.dp))
            if (!timing) {
                OutlinedTextField(
                    value = text, onValueChange = { text = it },
                    placeholder = { Text("Type or paste the lyrics, one line each") },
                    modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = 16.dp),
                )
                Muted("Saved " + (if (song.isStream) "in your music folder (.musicdeck/lyrics), so the PC gets them too." else "as an .lrc file next to the song."), 12, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                Button(onClick = { startTiming() }, enabled = text.isNotBlank(), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                    Text(if (existing?.timed == true) "Re-time them to the song" else "Time them to the song")
                }
            } else {
                Muted("Tap Stamp as each line starts. Tap a line to go back to it.", 13, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                val list = rememberLazyListState()
                LaunchedEffect(at) { if (at < texts.size) list.animateScrollToItem(maxOf(0, at - 3)) }
                LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp)) {
                    itemsIndexed(texts) { i, line ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (i == at) Pd.Key else androidx.compose.ui.graphics.Color.Transparent)
                                .clickable {
                                    at = i
                                    times[i]?.let { if (isThis) Engine.player.seekTo(maxOf(0L, it - 2000)) }
                                }.padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(times[i]?.let { "%d:%02d.%d".format(it / 60000, (it / 1000) % 60, (it % 1000) / 100) } ?: "", fontSize = 12.sp, color = Pd.Muted, modifier = Modifier.width(56.dp))
                            Text(line.ifEmpty { "♪" }, fontSize = 16.sp, color = if (i == at) Pd.Text else if (times[i] == null) Pd.Muted else Pd.Faint)
                        }
                    }
                }
                Muted("${time(pos / 1000.0)}  ·  ${times.count { it != null }}/${texts.size} timed", 12.5, Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = {
                        if (at > 0) {
                            at--
                            times[at] = null
                            val before = if (at > 0) times[at - 1] ?: 0L else 0L
                            if (isThis) Engine.player.seekTo(maxOf(0L, before - 1000))
                        }
                    }) { Text("Back") }
                    Button(
                        onClick = {
                            if (at < texts.size && isThis) {
                                times[at] = maxOf(0L, Engine.player.currentPosition - 150)   // a tap is a little late
                                at++
                            }
                        },
                        enabled = at < texts.size,
                        modifier = Modifier.weight(1f).height(56.dp),
                    ) { Text("Stamp", fontSize = 18.sp) }
                    OutlinedButton(onClick = { playIfNeeded(); Engine.toggle() }) { Text("Play/pause") }
                }
                TextButton(onClick = { timing = false }, modifier = Modifier.padding(start = 8.dp, bottom = 8.dp)) { Text("Back to the text") }
            }
        }
    }
}
