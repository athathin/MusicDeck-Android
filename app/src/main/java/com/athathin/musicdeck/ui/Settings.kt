package com.athathin.musicdeck.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.athathin.musicdeck.MainActivity
import com.athathin.musicdeck.MainViewModel
import com.athathin.musicdeck.MusicApp
import com.athathin.musicdeck.STREAM_SOURCES
import com.athathin.musicdeck.data.Keeper
import com.athathin.musicdeck.data.Library
import com.athathin.musicdeck.playback.Engine
import com.athathin.musicdeck.playback.StreamCache
import com.athathin.musicdeck.updates.DeckSettings
import com.athathin.musicdeck.updates.Kit
import com.athathin.musicdeck.updates.SettingsPage
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * MusicDeck's settings, laid out like every Deck app's: its own sections, then Appearance, System and Support.
 * A full-screen layer (stays above the gesture bar). The prefs aren't Compose state, so [tick] repaints after a change.
 */
@Composable
fun SettingsScreen(vm: MainViewModel, activity: MainActivity, songCount: Int) {
    var tick by remember { mutableIntStateOf(0) }
    val changed: () -> Unit = { tick++ }
    val own = listOf(
        SettingsPage("Library", Icons.Filled.LibraryMusic, "Music folder, look for new songs") { key(tick) { LibraryPage(vm, activity, songCount) } },
        SettingsPage("Playback", Icons.Filled.PlayCircle, "Fade, levelling, shuffle, radio") { key(tick) { PlaybackPage(changed) } },
        SettingsPage("Equalizer", Icons.Filled.GraphicEq, "Ten bands, presets, bass boost") { key(tick) { EqualizerPage(changed) } },
        SettingsPage("Lyrics", Icons.Filled.Lyrics, "Online lyrics, car, lock screen") { key(tick) { LyricsPage(changed) } },
        SettingsPage("Streaming", Icons.Filled.Cloud, "Search, quality, saved songs, downloads") { key(tick) { StreamingPage(changed) } },
    )
    Surface(color = Pd.Background, modifier = Modifier.fillMaxSize().clickable(enabled = false) {}) {
        DeckSettings(
            pages = own,
            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing),
            system = {
                Kit.Heading("About")
                Kit.Card {
                    Kit.Note("MusicDeck ${activity.packageManager.getPackageInfo(activity.packageName, 0).versionName}. Plays your own songs with lyrics (.lrc files or the song's tags), a sleep timer, gapless playback and smart playlists. Playing continues with the screen off; the notification has the controls.")
                }
            },
            onClose = { vm.settings = false },
        )
    }
}

@Composable
private fun LibraryPage(vm: MainViewModel, activity: MainActivity, songCount: Int) {
    val prefs = MusicApp.prefs
    var looking by remember { mutableStateOf(false) }
    Kit.Card {
        Kit.Title("Music folder")
        Text(prefs.musicFolder.path.removePrefix("/storage/emulated/0/").ifEmpty { "Phone storage" }, color = Pd.Text, fontSize = 15.sp, modifier = Modifier.padding(top = 4.dp))
        Kit.Note("$songCount songs. Playlists are in its Playlists folder. To share them with the PC, sync this folder with the PC's Music folder in SyncDeck.")
        Kit.Buttons {
            Kit.SmallButton("Change") { vm.pickingFolder = true }
            Kit.SmallButton("Look again") {
                Library.rescan(activity, prefs.musicFolder)
                MusicApp.scope.launch { MusicApp.reload(activity) }
                looking = true
            }
        }
        if (looking) Kit.Note("Looking for new songs…", Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun PlaybackPage(changed: () -> Unit) {
    val prefs = MusicApp.prefs
    Kit.Card {
        Pick("Fade between songs", listOf("0" to "Off", "2" to "2 seconds", "4" to "4 seconds", "6" to "6 seconds", "8" to "8 seconds", "12" to "12 seconds"), prefs.crossfade.toString()) { prefs.crossfade = it.toInt(); changed() }
        Kit.Note("The end of a song fades out and the next fades in. Not between an album's tracks in order. (On the PC they overlap; the phone's player plays one song at a time.)")
    }
    Kit.SwitchCard("Volume levelling", "Every song about as loud as the others. Songs the PC app has measured (it does so by itself; SyncDeck brings the measurements) start at the right volume straight away; others are levelled as they play.", prefs.level) { prefs.level = it; changed() }
    Kit.SwitchCard("Smarter shuffle", "Shuffle plays your favourites a bit more often, holds back songs you've heard in the last few days, and doesn't play the same artist twice in a row. Off: plain random.", prefs.smartShuffle) { prefs.smartShuffle = it; changed() }
    Kit.SwitchCard("Radio when the queue runs out", "Keeps playing songs like the last one: YouTube's mix for it (your own copies play when you have them), or your songs by the same artist offline. ⋮ on any song › Start radio.", prefs.radio) { prefs.radio = it; changed() }
}

@Composable
private fun EqualizerPage(changed: () -> Unit) {
    val prefs = MusicApp.prefs
    Kit.SwitchCard("Equalizer", "The same presets and ten bands as the PC. The phone's own equalizer has fewer bands, so it follows the curve.", prefs.eqOn) { prefs.eqOn = it; Engine.applyEqualizer(); changed() }
    if (!prefs.eqOn) return
    Kit.Card {
        val presets = Engine.PRESETS.keys.map { it to it } + if (prefs.eqPreset in Engine.PRESETS) emptyList() else listOf(prefs.eqPreset to prefs.eqPreset)
        Pick("Preset", presets, prefs.eqPreset) { name ->
            Engine.PRESETS[name]?.let { gains -> prefs.eqPreset = name; prefs.eq = gains; Engine.applyEqualizer(); changed() }
        }
        Spacer(Modifier.height(6.dp))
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
    }
    Kit.Card {
        Kit.Title("Bass boost")
        var bass by remember { mutableFloatStateOf(prefs.bassBoost.toFloat()) }
        Slider(bass, { bass = it }, valueRange = 0f..1000f, onValueChangeFinished = { prefs.bassBoost = bass.roundToInt(); Engine.applyEqualizer() })
    }
}

@Composable
private fun LyricsPage(changed: () -> Unit) {
    val prefs = MusicApp.prefs
    Kit.SwitchCard("Look up lyrics online", "For songs without lyrics in their tags or a .lrc file: from LRCLIB (lrclib.net), a free lyrics site. Only the artist, title and length are sent; what it finds is kept on the phone.", prefs.lyricsOnline) { prefs.lyricsOnline = it; changed() }
    Kit.SwitchCard("Lyrics in the car", "Android Auto shows the line being sung under the song's title, for songs with timed lyrics.", prefs.carLyrics) { prefs.carLyrics = it; changed() }
    Kit.SwitchCard("Lyrics on the lock screen", "While the phone is locked, the line being sung shows in the artist's place, for songs with timed lyrics.", prefs.lockLyrics) { prefs.lockLyrics = it; changed() }
}

@Composable
private fun StreamingPage(changed: () -> Unit) {
    val prefs = MusicApp.prefs
    Kit.Card {
        Kit.Note("The Stream page plays songs from YouTube, SoundCloud and Bandcamp without saving them, and Spotify playlists from your own songs or YouTube. It uses NewPipe's open-source extractor, built into the app: nothing to install, no account. Streams use mobile data when you're not on Wi-Fi.")
        Pick("Search on", STREAM_SOURCES, prefs.searchSource) { prefs.searchSource = it; changed() }
    }
    Kit.Heading("Quality")
    Kit.Card {
        val qualities = listOf("saver" to "Data saver (about 60 kbps)", "normal" to "Normal (AAC, 128 kbps)", "best" to "Best (Opus, about 130 kbps)")
        Pick("On Wi-Fi", qualities, prefs.streamWifi) { prefs.streamWifi = it; changed() }
        Pick("On mobile data", qualities, prefs.streamMobile) { prefs.streamMobile = it; changed() }
    }
    Kit.Heading("Played songs")
    Kit.Card {
        val usedMb = remember { StreamCache.usedBytes() / (1024 * 1024) }
        Pick("Keep played songs", listOf("0" to "Off", "512" to "Up to 500 MB", "1024" to "Up to 1 GB", "2048" to "Up to 2 GB", "4096" to "Up to 4 GB"), prefs.streamCacheMb) { prefs.streamCacheMb = it; changed() }
        Kit.Note("A streamed song you've played starts at once next time; one you played to the end also plays with no internet (YouTube and Bandcamp). ${if (StreamCache.on) "Using $usedMb MB now. " else ""}A new size counts from the next start.")
        if (usedMb > 0) Kit.SmallButton("Clear", Modifier.padding(top = 10.dp)) { StreamCache.clear(); changed() }
    }
    Kit.Heading("Downloads")
    Kit.Card {
        Pick("Downloads", listOf("best" to "Best (Opus, about 130 kbps, saved as .opus)", "normal" to "Normal (AAC, 128 kbps, about 1 MB a minute)", "small" to "Smaller files (AAC, about 50 kbps)"), prefs.downloadQuality) { prefs.downloadQuality = it; changed() }
        Kit.Note("⋮ on a streamed song › Download saves it to Music/Downloads (.m4a with title, artist and cover). Playlists with it then play the file, also offline, and SyncDeck brings it to the PC.")
    }
    Kit.SwitchCard("Kept playlists save on mobile data too", "A playlist's ⋮ › Keep on this phone saves its streamed songs by itself, also new ones a followed playlist gets, so it plays with no internet. Off: only on Wi-Fi.", prefs.keepOnMobile) { prefs.keepOnMobile = it; changed(); if (it) Keeper.sync() }
}

/** A title with the chosen option on a button that opens the list. */
@Composable
private fun Pick(label: String, options: List<Pair<String, String>>, current: String, set: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.padding(top = 6.dp)) {
        Kit.Title(label)
        Box(Modifier.padding(top = 6.dp)) {
            Kit.SmallButton(options.firstOrNull { it.first == current }?.second ?: options[0].second) { open = true }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                for ((value, text) in options) DropdownMenuItem(text = { Text(text) }, onClick = { open = false; set(value) })
            }
        }
    }
}
