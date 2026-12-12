package com.athathin.musicdeck.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.athathin.musicdeck.MainActivity
import com.athathin.musicdeck.MainViewModel
import com.athathin.musicdeck.MusicApp
import com.athathin.musicdeck.data.Library
import com.athathin.musicdeck.playback.Engine
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** Settings: the music folder, the equalizer and the app's notes. A full-screen layer (stays above the gesture bar). */
@Composable
fun SettingsScreen(vm: MainViewModel, activity: MainActivity, songCount: Int) {
    BackHandler { vm.settings = false }
    val prefs = MusicApp.prefs
    var tick by remember { mutableIntStateOf(0) }
    Surface(color = Pd.Background, modifier = Modifier.fillMaxSize().clickable(enabled = false) {}) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(4.dp)) {
                IconButton(onClick = { vm.settings = false }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Text("Settings", fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
            }
            key(tick) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Card {
                        Text("Music folder", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        Spacer(Modifier.height(4.dp))
                        Text(prefs.musicFolder.path.removePrefix("/storage/emulated/0/").ifEmpty { "Phone storage" }, fontSize = 15.sp)
                        Muted("$songCount songs. Playlists are in its Playlists folder. To share them with the PC, sync this folder with the PC's Music folder in SyncDeck.", 13)
                        Spacer(Modifier.height(10.dp))
                        Row {
                            OutlinedButton(onClick = { vm.pickingFolder = true }) { Text("Change") }
                            Spacer(Modifier.width(8.dp))
                            OutlinedButton(onClick = {
                                Library.rescan(activity, prefs.musicFolder)
                                MusicApp.scope.launch { MusicApp.reload(activity) }
                                vm.say("Looking for new songs…")
                            }) { Text("Look again") }
                        }
                    }

                    Card {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Equalizer", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                                Muted("The same presets and ten bands as the PC. The phone's own equalizer has fewer bands, so it follows the curve.", 13)
                            }
                            Switch(prefs.eqOn, { prefs.eqOn = it; Engine.applyEqualizer(); tick++ })
                        }
                        if (prefs.eqOn) {
                            Spacer(Modifier.height(8.dp))
                            var open by remember { mutableStateOf(false) }
                            Box {
                                OutlinedButton(onClick = { open = true }) { Text(prefs.eqPreset) }
                                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                                    for ((name, gains) in Engine.PRESETS) DropdownMenuItem(text = { Text(name) }, onClick = {
                                        prefs.eqPreset = name; prefs.eq = gains; Engine.applyEqualizer(); open = false; tick++
                                    })
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            val labels = listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")
                            var gains by remember { mutableStateOf(prefs.eq) }
                            for (i in 0 until 10) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Muted(labels[i], 12, Modifier.width(34.dp))
                                    Slider(
                                        value = gains[i].toFloat(), valueRange = -Engine.EQ_MAX_DB.toFloat()..Engine.EQ_MAX_DB.toFloat(),
                                        onValueChange = { v -> gains = gains.toMutableList().also { it[i] = (v * 2).roundToInt() / 2.0 } },
                                        onValueChangeFinished = { prefs.eq = gains; prefs.eqPreset = "Custom"; Engine.applyEqualizer() },
                                        modifier = Modifier.weight(1f).height(32.dp),
                                    )
                                    Muted((if (gains[i] > 0) "+" else "") + "%.1f".format(gains[i]).removeSuffix(".0"), 12, Modifier.width(38.dp))
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Text("Bass boost", fontSize = 14.sp)
                            var bass by remember { mutableFloatStateOf(prefs.bassBoost.toFloat()) }
                            Slider(bass, { bass = it }, valueRange = 0f..1000f, onValueChangeFinished = { prefs.bassBoost = bass.roundToInt(); Engine.applyEqualizer() })
                        }
                    }

                    Card {
                        Text("Playback", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        Choice("Fade between songs", listOf("0" to "Off", "2" to "2 seconds", "4" to "4 seconds", "6" to "6 seconds", "8" to "8 seconds", "12" to "12 seconds"), prefs.crossfade.toString()) { prefs.crossfade = it.toInt(); tick++ }
                        Muted("The end of a song fades out and the next fades in. Not between an album's tracks in order. (On the PC they overlap; the phone's player plays one song at a time.)", 12.5, Modifier.padding(top = 4.dp))
                        SwitchRow("Volume levelling", "Every song about as loud as the others. Songs the PC app has measured (it does so by itself; SyncDeck brings the measurements) start at the right volume straight away; others are levelled as they play.", prefs.level) { prefs.level = it; tick++ }
                        SwitchRow("Smarter shuffle", "Shuffle plays your favourites a bit more often, holds back songs you've heard in the last few days, and doesn't play the same artist twice in a row. Off: plain random.", prefs.smartShuffle) { prefs.smartShuffle = it; tick++ }
                        SwitchRow("Radio when the queue runs out", "Keeps playing songs like the last one: YouTube's mix for it (your own copies play when you have them), or your songs by the same artist offline. ⋮ on any song › Start radio.", prefs.radio) { prefs.radio = it; tick++ }
                    }

                    Card {
                        SwitchRow("Look up lyrics online", "For songs without lyrics in their tags or a .lrc file: from LRCLIB (lrclib.net), a free lyrics site. Only the artist, title and length are sent; what it finds is kept on the phone.", prefs.lyricsOnline) { prefs.lyricsOnline = it; tick++ }
                        SwitchRow("Lyrics in the car", "Android Auto shows the line being sung under the song's title, for songs with timed lyrics.", prefs.carLyrics) { prefs.carLyrics = it; tick++ }
                        SwitchRow("Lyrics on the lock screen", "While the phone is locked, the line being sung shows in the artist's place, for songs with timed lyrics.", prefs.lockLyrics) { prefs.lockLyrics = it; tick++ }
                    }

                    Card {
                        Text("Streaming", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        Muted("The Stream page plays songs from YouTube, SoundCloud and Bandcamp without saving them, and Spotify playlists from your own songs or YouTube. It uses NewPipe's open-source extractor, built into the app: nothing to install, no account. Streams use mobile data when you're not on Wi-Fi.", 13)
                        Choice("Search on", com.athathin.musicdeck.STREAM_SOURCES, prefs.searchSource) { prefs.searchSource = it; tick++ }
                        val qualities = listOf("saver" to "Data saver (about 60 kbps)", "normal" to "Normal (AAC, 128 kbps)", "best" to "Best (Opus, about 130 kbps)")
                        Choice("On Wi-Fi", qualities, prefs.streamWifi) { prefs.streamWifi = it; tick++ }
                        Choice("On mobile data", qualities, prefs.streamMobile) { prefs.streamMobile = it; tick++ }
                        val usedMb = remember(tick) { com.athathin.musicdeck.playback.StreamCache.usedBytes() / (1024 * 1024) }
                        Choice("Keep played songs", listOf("0" to "Off", "512" to "Up to 500 MB", "1024" to "Up to 1 GB", "2048" to "Up to 2 GB", "4096" to "Up to 4 GB"), prefs.streamCacheMb) { prefs.streamCacheMb = it; tick++ }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Muted("A streamed song you've played starts at once next time; one you played to the end also plays with no internet (YouTube and Bandcamp). ${if (com.athathin.musicdeck.playback.StreamCache.on) "Using $usedMb MB now." else ""} A new size counts from the next start.", 12.5, Modifier.weight(1f))
                            if (usedMb > 0) TextButton(onClick = { com.athathin.musicdeck.playback.StreamCache.clear(); tick++ }) { Text("Clear") }
                        }
                        Choice("Downloads", listOf("normal" to "Normal (AAC, 128 kbps, about 1 MB a minute)", "small" to "Smaller files (AAC, about 50 kbps)"), prefs.downloadQuality) { prefs.downloadQuality = it; tick++ }
                        Muted("⋮ on a streamed song › Download saves it to Music/Downloads (.m4a with title, artist and cover). Playlists with it then play the file, also offline, and SyncDeck brings it to the PC.", 12.5, Modifier.padding(top = 8.dp))
                        SwitchRow("Kept playlists save on mobile data too", "A playlist's ⋮ › Keep on this phone saves its streamed songs by itself, also new ones a followed playlist gets, so it plays with no internet. Off: only on Wi-Fi.", prefs.keepOnMobile) { prefs.keepOnMobile = it; tick++; if (it) com.athathin.musicdeck.data.Keeper.sync() }
                    }

                    com.athathin.musicdeck.updates.UpdatesSection()

                    Card {
                        Text("About", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        Muted("MusicDeck ${activity.packageManager.getPackageInfo(activity.packageName, 0).versionName}. Plays your own songs with lyrics (.lrc files or the song's tags), a sleep timer, gapless playback and smart playlists. Playing continues with the screen off; the notification has the controls.", 13)
                    }
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, note: String, on: Boolean, set: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Muted(note, 12.5)
        }
        Spacer(Modifier.width(8.dp))
        Switch(on, set)
    }
}

@Composable
private fun Choice(label: String, options: List<Pair<String, String>>, current: String, set: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
        Text(label, fontSize = 14.sp, modifier = Modifier.width(132.dp))
        Box {
            OutlinedButton(onClick = { open = true }) { Text(options.firstOrNull { it.first == current }?.second ?: options[0].second, fontSize = 13.sp) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                for ((value, text) in options) DropdownMenuItem(text = { Text(text) }, onClick = { open = false; set(value) })
            }
        }
    }
}
