package com.athathin.musicdeck.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.athathin.musicdeck.MainActivity
import com.athathin.musicdeck.MainViewModel
import com.athathin.musicdeck.MusicApp
import com.athathin.musicdeck.Page
import com.athathin.musicdeck.data.Library
import com.athathin.musicdeck.data.Playlist
import com.athathin.musicdeck.data.Playlists
import com.athathin.musicdeck.data.Song
import com.athathin.musicdeck.data.Stats
import com.athathin.musicdeck.data.Streaming
import com.athathin.musicdeck.playback.Engine
import com.athathin.musicdeck.playback.Controls
import com.athathin.musicdeck.playback.Devices
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The app: the pages along the bottom (Songs, Albums, Playlists, Stream), the player above them, and full-screen layers. */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun Screen(vm: MainViewModel, activity: MainActivity) {
    val songs by Library.songs.collectAsState()
    val now by Controls.now.collectAsState()
    val listsTick by Playlists.changed.collectAsState()
    val statsTick by Stats.changed.collectAsState()

    Scaffold(
        containerColor = Pd.Background,
        topBar = {
            TopAppBar(
                title = { Text(when (vm.page) { Page.Songs -> "MusicDeck"; Page.Albums -> "Albums"; Page.Playlists -> "Playlists"; Page.Stream -> "Stream" }, fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    val back = (vm.page == Page.Albums && vm.album != null) || (vm.page == Page.Playlists && vm.playlist != null)
                    if (back) IconButton(onClick = { vm.album = null; vm.playlist = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                actions = {
                    var more by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { more = true }) { Icon(Icons.Filled.MoreVert, "More") }
                        DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                            DropdownMenuItem(text = { Text("Devices") }, leadingIcon = { Icon(Icons.Filled.Devices, null) }, onClick = { more = false; vm.devices = true })
                            DropdownMenuItem(text = { Text("Your year") }, leadingIcon = { Icon(Icons.Filled.BarChart, null) }, onClick = { more = false; vm.year = true })
                            DropdownMenuItem(text = { Text("Statistics") }, leadingIcon = { Icon(Icons.Filled.Insights, null) }, onClick = { more = false; vm.stats = true })
                            DropdownMenuItem(text = { Text("Find duplicates") }, leadingIcon = { Icon(Icons.Filled.ContentCopy, null) }, onClick = { more = false; vm.duplicates = true })
                            DropdownMenuItem(text = { Text("Check tags") }, leadingIcon = { Icon(Icons.Filled.Sell, null) }, onClick = { more = false; vm.tagCheck = true })
                            DropdownMenuItem(text = { Text("Wake up to music") }, leadingIcon = { Icon(Icons.Filled.Alarm, null) }, onClick = { more = false; vm.alarm = true })
                            DropdownMenuItem(text = { Text("Settings") }, leadingIcon = { Icon(Icons.Filled.Settings, null) }, onClick = { more = false; vm.settings = true })
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Pd.Background),
            )
        },
        bottomBar = {
            Column(Modifier.background(Pd.Panel)) {
                if (now.song != null) MiniPlayer(vm, now) { vm.nowPlaying = true; vm.nowTab = 0 }
                NavigationBar(containerColor = Pd.Panel) {
                    for ((p, icon) in listOf(Page.Songs to Icons.Filled.MusicNote, Page.Albums to Icons.Filled.Album, Page.Playlists to Icons.AutoMirrored.Filled.QueueMusic, Page.Stream to Icons.Filled.Public)) {
                        NavigationBarItem(selected = vm.page == p, onClick = { if (vm.page == p) { vm.album = null; vm.playlist = null }; vm.page = p }, icon = { Icon(icon, null) }, label = { Text(p.name) })
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (vm.page) {
                Page.Songs -> SongsPage(vm, activity, songs, now, listsTick, statsTick)
                Page.Albums -> AlbumsPage(vm, songs, now, listsTick)
                Page.Playlists -> PlaylistsPage(vm, songs, now, listsTick, statsTick)
                Page.Stream -> StreamPage(vm, now, listsTick)
            }
            val text = vm.message ?: now.problem
            if (text != null) {
                LaunchedEffect(text) {
                    delay(4500)
                    if (vm.message == text) vm.message = null
                    if (Controls.now.value.problem == text) Controls.clearProblem()
                }
                Snackbar(Modifier.align(Alignment.BottomCenter).padding(12.dp), containerColor = Pd.Key, contentColor = Pd.Text,
                    action = { TextButton(onClick = { vm.message = null; Controls.clearProblem() }) { Text("OK") } }) { Text(text) }
            }
        }
    }

    LaunchedEffect(Unit) { com.athathin.musicdeck.data.Downloads.news.collect { vm.say(it) } }
    if (vm.nowPlaying) NowPlaying(vm, now, listsTick)
    if (vm.settings) SettingsScreen(vm, activity, songs.size)
    if (vm.devices) DevicesSheet(vm)
    if (vm.year) YearScreen(vm)
    if (vm.stats) StatsScreen(vm)
    if (vm.duplicates) DuplicatesScreen(vm, songs)
    if (vm.tagCheck) TagCheckScreen(vm, songs)
    if (vm.alarm) AlarmScreen(vm)
    vm.smartEdit?.let { edit -> SmartListScreen(vm, songs, edit) }
    vm.speedSong?.let { song -> SpeedDialog(song) { message -> vm.speedSong = null; message?.let(vm::say) } }
    vm.trimSong?.let { song -> TrimDialog(song) { message -> vm.trimSong = null; message?.let(vm::say) } }
    vm.editTags?.let { song -> TagEditor(song) { message -> vm.editTags = null; message?.let(vm::say) } }
    vm.editLyrics?.let { song ->
        LyricsEditor(song, remember(song.id) { com.athathin.musicdeck.data.Lyrics.forSong(song) }) { saved -> vm.editLyrics = null; if (saved) vm.lyricsSaves++ }
    }
    if (vm.pickingFolder) FolderPicker("Where your songs are", MusicApp.prefs.musicFolder, null,
        onPick = { dir ->
            vm.pickingFolder = false
            MusicApp.prefs.musicFolder = dir
            MusicApp.scope.launch { MusicApp.reload(activity) }
        }, onCancel = { vm.pickingFolder = false })
    vm.addingToPlaylist?.let { picked -> AddToPlaylistDialog(vm, picked) }
    vm.naming?.let { then -> NameDialog(vm, then) }
}

// ---------- songs ----------

private val SORTS = listOf("artist" to "Artist", "title" to "Title", "album" to "Album", "added" to "Recently added", "plays" to "Most played")

private fun sorted(songs: List<Song>, sort: String): List<Song> = when (sort) {
    "title" -> songs.sortedBy { it.title.lowercase() }
    "album" -> songs.sortedWith(compareBy({ it.albumOrUnknown.lowercase() }, { it.track }, { it.title }))
    "added" -> songs.sortedByDescending { it.added }
    "plays" -> songs.sortedWith(compareByDescending<Song> { Stats.of(it).plays }.thenBy { it.artist })
    else -> songs.sortedWith(compareBy({ it.artistOrUnknown.lowercase() }, { it.album.lowercase() }, { it.track }, { it.title.lowercase() }))
}

private fun matches(s: Song, search: String) = search.isBlank() || search.split(' ').filter { it.isNotBlank() }.all { w ->
    s.title.contains(w, true) || s.artist.contains(w, true) || s.album.contains(w, true)
}

@Composable
private fun SongsPage(vm: MainViewModel, activity: MainActivity, songs: List<Song>, now: com.athathin.musicdeck.playback.Now, listsTick: Long, statsTick: Long) {
    if (!activity.hasFiles()) {
        Column(Modifier.padding(16.dp)) {
            Card {
                Text("Allow access to your music", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                Spacer(Modifier.height(6.dp))
                Muted("MusicDeck plays the songs in ${MusicApp.prefs.musicFolder.path.removePrefix("/storage/emulated/0/")} and keeps playlists and lyrics next to them, the same files the PC app uses. Android calls this \"All files access\".")
                Spacer(Modifier.height(12.dp))
                Button(onClick = { activity.askForFiles() }) { Text("Allow") }
            }
            Spacer(Modifier.height(12.dp))
            Muted("Streaming works without it: Stream page.")
        }
        return
    }
    if (songs.isEmpty()) {
        Column(Modifier.padding(16.dp)) {
            Card {
                Text("No songs yet", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                Spacer(Modifier.height(6.dp))
                Muted("MusicDeck plays the songs in ${MusicApp.prefs.musicFolder.path.removePrefix("/storage/emulated/0/")}. Put music there, or sync it with the PC's Music folder in SyncDeck. You can also stream songs: Stream page.")
                Spacer(Modifier.height(12.dp))
                Row {
                    OutlinedButton(onClick = { vm.pickingFolder = true }) { Text("Use another folder") }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = { Library.rescan(activity, MusicApp.prefs.musicFolder) }) { Text("Look again") }
                }
            }
        }
        return
    }
    var sort by remember { mutableStateOf(MusicApp.prefs.sort) }
    val named = remember(songs, vm.search, sort, statsTick) { sorted(songs.filter { matches(it, vm.search) }, sort) }
    // songs with the words in their lyrics come after the ones matched by name
    val inLyrics by produceState(emptyList<Pair<Song, String>>(), songs, vm.search, vm.lyricsSaves) {
        value = emptyList()
        if (vm.search.trim().length < 4) return@produceState
        delay(250)
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.athathin.musicdeck.data.LyricsIndex.search(vm.search, songs) }
    }
    val shown = remember(named, inLyrics) {
        val ids = named.mapTo(HashSet()) { it.id }
        named + inLyrics.map { it.first }.filter { it.id !in ids }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = vm.search, onValueChange = { vm.search = it }, modifier = Modifier.weight(1f), singleLine = true,
                placeholder = { Text("Search songs, artists, lyrics") },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                trailingIcon = { if (vm.search.isNotEmpty()) IconButton(onClick = { vm.search = "" }) { Icon(Icons.Filled.Close, "Clear") } },
                shape = RoundedCornerShape(14.dp),
            )
            var open by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { open = true }) { Icon(Icons.AutoMirrored.Filled.Sort, "Sort") }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    for ((key, label) in SORTS) DropdownMenuItem(
                        text = { Text(label) }, onClick = { sort = key; MusicApp.prefs.sort = key; open = false },
                        trailingIcon = { if (key == sort) Icon(Icons.Filled.Check, null, tint = Pd.AccentSoft) })
                }
            }
        }
        Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Muted(if (vm.search.isNotBlank()) "${shown.size} found" + (if (inLyrics.isNotEmpty()) " · ${inLyrics.size} by lyrics" else "") else songCount(songs.size), 13, Modifier.weight(1f))
            TextButton(onClick = { Controls.playList(shown, (shown.indices).random(), shuffle = true) }) {
                Icon(Icons.Filled.Shuffle, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Shuffle")
            }
            Button(onClick = { Controls.playList(shown, 0, shuffle = false) }, contentPadding = PaddingValues(horizontal = 14.dp)) {
                Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Play all")
            }
        }
        if (inLyrics.isNotEmpty()) Muted(inLyrics.take(2).joinToString("   ") { (s, line) -> "${s.title}: “${line.trim()}”" }, 12.5,
            Modifier.padding(horizontal = 16.dp).padding(bottom = 4.dp))
        SongList(vm, shown, now, listsTick, onPlay = { Controls.playList(shown, it) })
    }
}

/** A list of songs: tap plays, the heart marks a favorite, ⋮ has play next, add to queue and to a playlist (and [extra]). */
@Composable
fun SongList(
    vm: MainViewModel, songs: List<Song>, now: com.athathin.musicdeck.playback.Now, listsTick: Long,
    onPlay: (Int) -> Unit, modifier: Modifier = Modifier, header: (@Composable () -> Unit)? = null,
    extra: (@Composable ColumnScope.(Int, () -> Unit) -> Unit)? = null,
) {
    val favorites = remember(listsTick) { Playlists.favoriteKeys() }
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 12.dp)) {
        if (header != null) item { header() }
        itemsIndexed(songs, key = { i, s -> "$i|${s.id}" }) { i, s ->
            SongRow(vm, s, now.song?.id == s.id, s.key in favorites, onClick = { onPlay(i) }, extra = extra?.let { e -> { close: () -> Unit -> e(i, close) } })
        }
    }
}

@Composable
fun SongRow(vm: MainViewModel, s: Song, playing: Boolean, favorite: Boolean, onClick: () -> Unit, extra: (@Composable ColumnScope.(() -> Unit) -> Unit)? = null) {
    val missing = remember(s.id) { s.missing }
    val downloads by com.athathin.musicdeck.data.Downloads.states.collectAsState()
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(s, 46.dp, 8.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(s.title, color = if (playing) Pd.AccentSoft else if (missing) Pd.Faint else Pd.Text, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val dl = if (s.isStream) downloads[s.streamId] else null
            Text(s.artistOrUnknown + (if (s.isStream) " · " + s.sourceName else "") + (if (s.seconds > 0) " · " + time(s.seconds) else "") + (if (missing) " · not on this phone" else "") +
                (when (dl) { null -> ""; "queued" -> " · waiting to download"; else -> " · downloading $dl" }),
                color = Pd.Muted, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = { Playlists.setFavorite(s, !favorite) }) {
            Icon(if (favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, if (favorite) "Favorite" else "Not a favorite", tint = if (favorite) Pd.Accent else Pd.Muted)
        }
        SongMenu(vm, listOf(s), extra = extra)
    }
}

@Composable
fun SongMenu(vm: MainViewModel, songs: List<Song>, playing: Boolean = false, extra: (@Composable ColumnScope.(() -> Unit) -> Unit)? = null) {
    var open by remember { mutableStateOf(false) }
    val activity = androidx.compose.ui.platform.LocalContext.current as? MainActivity
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, "More", tint = if (playing) Pd.Text else Pd.Muted) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            // the song playing (Now playing): it's already in the queue, and Add to playlist and Download are buttons there
            if (!playing) {
                DropdownMenuItem(text = { Text("Play next") }, leadingIcon = { Icon(Icons.Filled.SkipNext, null) }, onClick = { Controls.playNext(songs); vm.say("Plays next"); open = false })
                DropdownMenuItem(text = { Text("Add to queue") }, leadingIcon = { Icon(Icons.Filled.AddToQueue, null) }, onClick = { Controls.addToQueue(songs); vm.say("Added to the queue"); open = false })
                DropdownMenuItem(text = { Text("Add to playlist…") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null) }, onClick = { vm.addingToPlaylist = songs; open = false })
            }
            val streams = songs.filter { it.isStream }
            if (streams.isNotEmpty() && !playing)
                DropdownMenuItem(text = { Text(if (streams.size == 1) "Download" else "Download ${streams.size} songs") }, leadingIcon = { Icon(Icons.Filled.Download, null) },
                    onClick = { vm.download(streams); open = false })
            if (songs.size == 1)
                DropdownMenuItem(text = { Text("Start radio") }, leadingIcon = { Icon(Icons.Filled.Radio, null) }, onClick = { Controls.startRadio(songs[0]); vm.say("Radio: songs like ${songs[0].title}"); open = false })
            if (songs.size == 1 && !songs[0].isStream && com.athathin.musicdeck.data.Tags.canEdit(songs[0].id) && java.io.File(songs[0].id).exists())
                DropdownMenuItem(text = { Text("Edit details…") }, leadingIcon = { Icon(Icons.Filled.Edit, null) }, onClick = { vm.editTags = songs[0]; open = false })
            if (songs.size == 1)
                DropdownMenuItem(text = { Text(if (com.athathin.musicdeck.data.Trims.forSong(songs[0])?.trimmed == true) "Change the trim…" else "Trim start and end…") },
                    leadingIcon = { Icon(Icons.Filled.ContentCut, null) }, onClick = { vm.trimSong = songs[0]; open = false })
            if (songs.size == 1)
                DropdownMenuItem(text = { Text(com.athathin.musicdeck.data.Trims.forSong(songs[0])?.takeIf { it.sped }?.let { "Speed (${speedText(it.speed)})…" } ?: "Speed and pitch…") },
                    leadingIcon = { Icon(Icons.Filled.Speed, null) }, onClick = { vm.speedSong = songs[0]; open = false })
            if (songs.size == 1 && songs[0].isStream)
                DropdownMenuItem(text = { Text("Open on " + songs[0].sourceName) }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.OpenInNew, null) }, onClick = { activity?.openLink(Streaming.link(songs[0].streamId)); open = false })
            extra?.invoke(this) { open = false }
        }
    }
}

/** Under the cover: the song's trim and who made it (its tags' credits). */
@Composable
private fun SongNotes(vm: MainViewModel, s: Song, listsTick: Long) {
    val trim = remember(s.id, vm.trimSong, vm.speedSong, listsTick) { com.athathin.musicdeck.data.Trims.forSong(s) }
    val credits by produceState(emptyList<Pair<String, String>>(), s.id) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.athathin.musicdeck.data.Credits.of(s) }
    }
    if (trim == null && credits.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
        if (trim != null && trim.trimmed) Muted("Plays " + (if (trim.startMs > 0) "from " + com.athathin.musicdeck.data.Trims.show(trim.startMs) else "from the start") +
            (trim.endMs?.let { " to " + com.athathin.musicdeck.data.Trims.show(it) } ?: " to the end"), 13)
        if (trim != null && trim.sped) Muted(speedNote(trim), 13)
        for ((role, names) in credits.take(5)) Row(Modifier.padding(top = 4.dp)) {
            Muted("$role  ", 13)
            Text(names, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ---------- albums ----------

@Composable
private fun AlbumsPage(vm: MainViewModel, songs: List<Song>, now: com.athathin.musicdeck.playback.Now, listsTick: Long) {
    val albums = remember(songs) {
        songs.groupBy { (it.artistOrUnknown + "|" + it.albumOrUnknown).lowercase() }
            .map { (k, v) -> k to v.sortedWith(compareBy({ it.track }, { it.title })) }
            .sortedWith(compareBy({ it.second[0].artistOrUnknown.lowercase() }, { it.second[0].album.lowercase() }))
    }
    val open = albums.firstOrNull { it.first == vm.album }?.second
    if (open != null) {
        BackHandler { vm.album = null }
        val first = open[0]
        SongList(vm, open, now, listsTick, onPlay = { Controls.playList(open, it) }, header = {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Cover(first, 120.dp, 12.dp)
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(first.albumOrUnknown, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Muted(first.artistOrUnknown + (if (first.year > 0) " · ${first.year}" else "") + " · " + songCount(open.size), 13)
                    }
                }
                Spacer(Modifier.height(12.dp))
                PlayButtons(open)
            }
        })
        return
    }
    if (songs.isEmpty()) { Box(Modifier.padding(16.dp)) { Muted("No songs yet (Songs page).") }; return }
    LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp)) {
        items(albums, key = { it.first }) { (key, list) ->
            val s = list[0]
            Column(Modifier.fillMaxWidth().padding(6.dp).clip(RoundedCornerShape(12.dp)).clickable { vm.album = key }.padding(4.dp)) {
                // the cover fills its column, so the grid lines up on both sides
                BoxWithConstraints(Modifier.fillMaxWidth()) { Cover(s, maxWidth, 12.dp) }
                Spacer(Modifier.height(6.dp))
                Text(s.albumOrUnknown, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Muted("${s.artistOrUnknown} · ${list.size}", 12)
            }
        }
    }
}

@Composable
private fun PlayButtons(songs: List<Song>) {
    Row {
        Button(onClick = { Controls.playList(songs, 0, shuffle = false) }, enabled = songs.isNotEmpty()) {
            Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Play")
        }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(onClick = { Controls.playList(songs, songs.indices.random(), shuffle = true) }, enabled = songs.isNotEmpty()) {
            Icon(Icons.Filled.Shuffle, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Shuffle")
        }
        var sleepy by remember { mutableStateOf(false) }
        IconButton(onClick = { sleepy = true }, enabled = songs.isNotEmpty()) { Icon(Icons.Filled.Bedtime, "Play with a sleep timer", tint = Pd.Muted) }
        if (sleepy) PlaySleepDialog(songs) { sleepy = false }
    }
}

/** Plays the songs and stops after a while, the last two minutes fading out. */
@Composable
private fun PlaySleepDialog(songs: List<Song>, close: () -> Unit) {
    var shuffle by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Play with a sleep timer") },
        text = {
            Column {
                Muted("Plays, then stops; the last two minutes fade out.", 13, Modifier.padding(bottom = 4.dp))
                for (m in listOf(15, 30, 45, 60, 90)) {
                    Text(if (m < 60) "For $m minutes" else if (m == 60) "For 1 hour" else "For 1.5 hours",
                        Modifier.fillMaxWidth().clickable {
                            Controls.playList(songs, if (shuffle) songs.indices.random() else 0, shuffle = shuffle)
                            Controls.sleepIn(m, 120)
                            close()
                        }.padding(vertical = 12.dp), fontSize = 16.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(shuffle, { shuffle = it })
                    Text("Shuffle", fontSize = 15.sp)
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Close") } },
    )
}

// ---------- playlists ----------

@Composable
private fun PlaylistsPage(vm: MainViewModel, songs: List<Song>, now: com.athathin.musicdeck.playback.Now, listsTick: Long, statsTick: Long) {
    val mine = remember(listsTick, songs) { runCatching { Playlists.all() }.getOrDefault(emptyList()) }
    val smart = remember(songs, statsTick, vm.smartTick, listsTick) { Playlists.smart(songs) }
    val open = (mine + smart).firstOrNull { it.name == vm.playlist }
    if (open != null) {
        BackHandler { vm.playlist = null }
        PlaylistDetail(vm, open, now, listsTick)
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 12.dp)) {
        item { SectionTitle("Your playlists") }
        if (mine.isEmpty()) item { Muted("None yet. Make one here, or tap ⋮ on a song › Add to playlist.", 13, Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
        val loose = mine.filter { it.folder.isEmpty() }
        items(loose.size) { i -> PlaylistRow(loose[i]) { vm.playlist = loose[i].name } }
        for (folder in Playlists.folders(mine)) {
            val inside = mine.filter { it.folder.equals(folder, true) }
            val closed = vm.closedFolders.any { it.equals(folder, true) }
            item(key = "folder:$folder") { FolderRow(vm, folder, inside.size, closed) }
            if (!closed) items(inside.size) { i -> PlaylistRow(inside[i], indent = true) { vm.playlist = inside[i].name } }
        }
        item {
            TextButton(onClick = { vm.newPlaylistWith(emptyList()) }, modifier = Modifier.padding(horizontal = 8.dp)) {
                Icon(Icons.Filled.Add, null); Spacer(Modifier.width(6.dp)); Text("New playlist")
            }
        }
        item { SectionTitle("Made for you") }
        items(smart.size) { i -> PlaylistRow(smart[i]) { vm.playlist = smart[i].name } }
        item {
            TextButton(onClick = { vm.smartEdit = com.athathin.musicdeck.SmartEdit(null, com.athathin.musicdeck.data.SmartRules()) }, modifier = Modifier.padding(horizontal = 8.dp)) {
                Icon(Icons.Filled.AutoAwesome, null); Spacer(Modifier.width(6.dp)); Text("New smart playlist")
            }
        }
        item {
            Muted("Playlists are .m3u8 files in ${Playlists.folder().path.removePrefix("/storage/emulated/0/")}: the PC app shares them when SyncDeck syncs the music folder.",
                12, Modifier.padding(16.dp))
        }
    }
}

/** A playlist folder: tap to fold or open it; ⋮ renames or ungroups it. */
@Composable
private fun FolderRow(vm: MainViewModel, folder: String, count: Int, closed: Boolean) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { if (closed) vm.closedFolders.removeAll { it.equals(folder, true) } else vm.closedFolders.add(folder) }
        .padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(46.dp).clip(RoundedCornerShape(8.dp)).background(Pd.Key), contentAlignment = Alignment.Center) {
            Icon(if (closed) Icons.Filled.Folder else Icons.Filled.FolderOpen, null, tint = Pd.Muted)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(folder, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Muted(if (count == 1) "1 playlist" else "$count playlists", 12.5)
        }
        Icon(if (closed) Icons.Filled.ExpandMore else Icons.Filled.ExpandLess, if (closed) "Open" else "Fold", tint = Pd.Muted)
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Folder options") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Rename folder") }, leadingIcon = { Icon(Icons.Filled.Edit, null) }, onClick = {
                    menu = false
                    vm.askName("Rename folder", folder) { n -> if (n != folder) Playlists.renameFolder(folder, n) }
                })
                DropdownMenuItem(text = { Text("Ungroup (the playlists stay)") }, leadingIcon = { Icon(Icons.Filled.FolderOff, null) }, onClick = {
                    menu = false
                    Playlists.renameFolder(folder, "")
                })
            }
        }
    }
}

@Composable
private fun PlaylistRow(p: Playlist, indent: Boolean = false, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = if (indent) 34.dp else 16.dp, end = 16.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(46.dp).clip(RoundedCornerShape(8.dp)).background(if (p.name == Playlists.FAVORITES) Pd.Accent.copy(alpha = 0.25f) else Pd.Key), contentAlignment = Alignment.Center) {
            Icon(when {
                p.name == Playlists.FAVORITES -> Icons.Filled.Favorite
                p.smart -> Icons.Filled.AutoAwesome
                else -> Icons.AutoMirrored.Filled.QueueMusic
            }, null, tint = if (p.name == Playlists.FAVORITES) Pd.Accent else Pd.Muted)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(p.name, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Muted(if (p.smart) "${p.note} · ${p.songs.size}" else songCount(p.songs.size), 12.5)
        }
        if (!p.smart && com.athathin.musicdeck.data.Keeper.isKept(p.name)) Icon(Icons.Filled.OfflinePin, "Kept on this phone", tint = Pd.Accent, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun PlaylistDetail(vm: MainViewModel, p: Playlist, now: com.athathin.musicdeck.playback.Now, listsTick: Long) {
    var confirmDelete by remember { mutableStateOf(false) }
    var pickFolder by remember { mutableStateOf(false) }
    if (pickFolder) {
        val folders = remember { Playlists.folders().filter { !it.equals(p.folder, true) } }
        AlertDialog(
            onDismissRequest = { pickFolder = false },
            title = { Text("Put ${p.name} in") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    for (f in folders) Row(Modifier.fillMaxWidth().clickable { pickFolder = false; Playlists.setFolder(p.name, f) }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Folder, null, tint = Pd.Muted); Spacer(Modifier.width(12.dp)); Text(f, fontSize = 16.sp)
                    }
                    Row(Modifier.fillMaxWidth().clickable { pickFolder = false; vm.askName("New folder") { f -> Playlists.setFolder(p.name, f) } }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.CreateNewFolder, null, tint = Pd.Accent); Spacer(Modifier.width(12.dp)); Text("New folder…", fontSize = 16.sp, color = Pd.Accent)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickFolder = false }) { Text("Cancel") } },
        )
    }
    SongList(vm, p.songs, now, listsTick, onPlay = { Controls.playList(p.songs, it) }, header = {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(p.name, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val missing = p.songs.count { it.missing }
                    val kept = !p.smart && com.athathin.musicdeck.data.Keeper.isKept(p.name)
                    Muted((if (p.note.isNotEmpty()) p.note + " · " else "") + (if (p.source != null) "Follows a playlist online · " else "") + songCount(p.songs.size) + (if (missing > 0) " · $missing not on this phone" else ""), 13)
                    if (kept) {
                        val (saved, total) = com.athathin.musicdeck.data.Keeper.status(p)
                        val waiting = saved < total && !com.athathin.musicdeck.data.Keeper.canSaveNow()
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                            Icon(Icons.Filled.OfflinePin, null, tint = Pd.Accent, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Muted(if (saved >= total) "Kept on this phone: plays with no internet" else "Kept on this phone: $saved of $total saved" + if (waiting) " (the rest on Wi-Fi)" else "", 13)
                        }
                    }
                }
                if (p.rules != null) {
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Change the rules") }, leadingIcon = { Icon(Icons.Filled.Tune, null) },
                                onClick = { menu = false; vm.smartEdit = com.athathin.musicdeck.SmartEdit(p.name, p.rules) })
                            DropdownMenuItem(text = { Text("Save as a playlist (stops changing)") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null) }, onClick = {
                                menu = false
                                vm.askName("Save as a playlist", p.name + " (saved)") { n -> Playlists.write(n, p.songs); vm.playlist = n }
                            })
                            DropdownMenuItem(text = { Text("Delete") }, leadingIcon = { Icon(Icons.Filled.Delete, null) }, onClick = { menu = false; confirmDelete = true })
                        }
                    }
                }
                if (!p.smart) {
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(Icons.Filled.Edit, null) }, onClick = {
                                menu = false
                                vm.askName("Rename playlist", p.name) { n -> if (n != p.name) { Playlists.rename(p.name, n); com.athathin.musicdeck.data.Keeper.renamed(p.name, n); vm.playlist = n } }
                            })
                            val keptNow = com.athathin.musicdeck.data.Keeper.isKept(p.name)
                            DropdownMenuItem(text = { Text(if (keptNow) "Stop keeping on this phone" else "Keep on this phone") },
                                leadingIcon = { Icon(if (keptNow) Icons.Filled.CloudOff else Icons.Filled.OfflinePin, null) },
                                onClick = {
                                    menu = false
                                    com.athathin.musicdeck.data.Keeper.setKept(p.name, !keptNow)
                                    vm.say(if (keptNow) "Not kept any more (saved songs stay saved)" else if (com.athathin.musicdeck.data.Keeper.canSaveNow()) "Saving its streamed songs…" else "Its streamed songs save on Wi-Fi")
                                })
                            if (p.source != null) {
                                DropdownMenuItem(text = { Text("Update from YouTube now") }, leadingIcon = { Icon(Icons.Filled.Refresh, null) }, onClick = { menu = false; vm.updatePlaylist(p.name) })
                                DropdownMenuItem(text = { Text("Stop following YouTube") }, leadingIcon = { Icon(Icons.Filled.LinkOff, null) }, onClick = { menu = false; Playlists.write(p.name, p.songs, "" to emptyList()) })
                            }
                            DropdownMenuItem(text = { Text(if (p.folder.isEmpty()) "Put in a folder" else "Move to another folder") }, leadingIcon = { Icon(Icons.Filled.Folder, null) },
                                onClick = { menu = false; pickFolder = true })
                            if (p.folder.isNotEmpty())
                                DropdownMenuItem(text = { Text("Take out of ${p.folder}") }, leadingIcon = { Icon(Icons.Filled.FolderOff, null) },
                                    onClick = { menu = false; Playlists.setFolder(p.name, "") })
                            val streamed = p.songs.filter { it.isStream }
                            if (streamed.isNotEmpty())
                                DropdownMenuItem(text = { Text("Download the streamed songs (${streamed.size})") }, leadingIcon = { Icon(Icons.Filled.Download, null) },
                                    onClick = { menu = false; vm.download(streamed) })
                            DropdownMenuItem(text = { Text("Delete") }, leadingIcon = { Icon(Icons.Filled.Delete, null) }, onClick = { menu = false; confirmDelete = true })
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            PlayButtons(p.songs)
            if (p.songs.isEmpty()) Muted(if (p.smart) "Nothing here yet: it fills up as you play and add music." else "Empty. Tap ⋮ on any song › Add to playlist › ${p.name}.", 13.5, Modifier.padding(top = 16.dp))
        }
    }, extra = if (p.smart) null else { i, close ->
        DropdownMenuItem(text = { Text("Remove from this playlist") }, leadingIcon = { Icon(Icons.Filled.RemoveCircleOutline, null) }, onClick = { Playlists.removeAt(p.name, listOf(i)); close() })
        if (i > 0) DropdownMenuItem(text = { Text("Move up") }, leadingIcon = { Icon(Icons.Filled.ArrowUpward, null) }, onClick = { Playlists.move(p.name, i, i - 1); close() })
        if (i < p.songs.size - 1) DropdownMenuItem(text = { Text("Move down") }, leadingIcon = { Icon(Icons.Filled.ArrowDownward, null) }, onClick = { Playlists.move(p.name, i, i + 1); close() })
    })
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Delete ${p.name}?") },
        text = { Text(if (p.rules != null) "Its rules are removed (on the PC too, once SyncDeck syncs). Your songs stay." else "The playlist is removed (on the PC too, once SyncDeck syncs). Its songs stay.") },
        confirmButton = { TextButton(onClick = {
            confirmDelete = false
            if (p.rules != null) { com.athathin.musicdeck.data.SmartLists.delete(p.name); vm.smartTick++ }
            else { Playlists.delete(p.name); com.athathin.musicdeck.data.Keeper.deleted(p.name) }
            vm.playlist = null
        }) { Text("Delete", color = Pd.Bad) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
}

// ---------- streaming ----------

@Composable
private fun StreamPage(vm: MainViewModel, now: com.athathin.musicdeck.playback.Now, listsTick: Long) {
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = vm.streamQuery, onValueChange = { vm.streamQuery = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp), singleLine = true,
            placeholder = { Text("Search, or paste a link") },
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            trailingIcon = {
                if (vm.streamBusy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else if (vm.streamQuery.isNotEmpty()) IconButton(onClick = { vm.streamQuery = "" }) { Icon(Icons.Filled.Close, "Clear") }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { vm.streamSearch() }),
            shape = RoundedCornerShape(14.dp),
        )
        SourceChips(vm)
        if (vm.streamStatus.isNotEmpty()) Muted(vm.streamStatus, 13, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        val results = vm.streamResults
        if (results.isNotEmpty() && Streaming.canFollow(vm.streamQuery))
            OutlinedButton(onClick = { vm.importPlaylist(vm.streamQuery) }, enabled = !vm.streamBusy, modifier = Modifier.padding(horizontal = 12.dp)) {
                Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null)
                Spacer(Modifier.width(8.dp))
                Text("Save as a playlist that stays up to date")
            }
        if (results.isEmpty()) {
            Muted("Plays songs from YouTube, SoundCloud and Bandcamp without saving them, the way Discord music bots do. Search for a song, an artist or an album, then tap a result " +
                "(the ones after it play next, like a list). ⋮ adds to the queue or a playlist; a playlist keeps the link, and the PC app plays it too.\n\n" +
                "SoundCloud has remixes, DJ sets and new artists (songs it only lets play as 30-second previews are left out); Bandcamp has independent music, mostly whole albums. " +
                "A Spotify playlist or album link (up to 100 songs) plays each song from your own copy, or else from YouTube. " +
                "You can also share a link to MusicDeck from the YouTube, SoundCloud or Spotify app.", 13.5, Modifier.padding(16.dp))
        } else SongList(vm, results, now, listsTick, onPlay = { Controls.playList(results, it) })
    }
}

// ---------- the player ----------

@Composable
private fun rememberPosition(): Pair<Long, Long> {
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            pos = Controls.position()
            dur = Controls.duration()
            delay(250)
        }
    }
    return pos to dur
}

@Composable
private fun MiniPlayer(vm: MainViewModel, now: com.athathin.musicdeck.playback.Now, open: () -> Unit) {
    val s = now.song ?: return
    val (pos, dur) = rememberPosition()
    val onPc by Devices.onPc.collectAsState()
    Column(Modifier.clickable(onClick = open)) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(s, 44.dp, 8.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(s.title, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.basicMarquee(initialDelayMillis = 2500, repeatDelayMillis = 2500))
                if (onPc) PlayingOn(12.5, Modifier.clickable { vm.devices = true }) else Muted(s.artistOrUnknown, 12.5)
            }
            DeviceButton(vm, onPc)
            if (now.loading) CircularProgressIndicator(Modifier.size(22.dp).padding(2.dp), strokeWidth = 2.dp)
            IconButton(onClick = { Controls.toggle() }) { Icon(if (now.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (now.playing) "Pause" else "Play", Modifier.size(30.dp)) }
            IconButton(onClick = { Controls.next() }) { Icon(Icons.Filled.SkipNext, "Next") }
        }
        LinearProgressIndicator(progress = { if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f }, modifier = Modifier.fillMaxWidth().height(2.dp), color = Pd.Accent, trackColor = Pd.Line)
    }
}

@Composable
private fun NowPlaying(vm: MainViewModel, now: com.athathin.musicdeck.playback.Now, listsTick: Long) {
    BackHandler { vm.nowPlaying = false }
    val s = now.song
    if (s == null) { vm.nowPlaying = false; return }
    var sleepDialog by remember { mutableStateOf(false) }
    val (pos, dur) = rememberPosition()
    Surface(color = Pd.Background, modifier = Modifier.fillMaxSize().clickable(enabled = false) {}) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { vm.nowPlaying = false }) { Icon(Icons.Filled.KeyboardArrowDown, "Close", Modifier.size(30.dp)) }
                Spacer(Modifier.weight(1f))
                for ((i, label) in listOf("Song", "Lyrics", "Queue").withIndex()) {
                    TextButton(onClick = { vm.nowTab = i }) { Text(label, color = if (vm.nowTab == i) Pd.Text else Pd.Muted, fontWeight = if (vm.nowTab == i) FontWeight.SemiBold else FontWeight.Normal) }
                }
                Spacer(Modifier.weight(1f))
                SongMenu(vm, listOf(s), playing = true) { close ->
                    DropdownMenuItem(text = { Text("Sleep timer…") }, leadingIcon = { Icon(Icons.Filled.Bedtime, null, tint = if (now.sleepAt != null || now.sleepAfterSong) Pd.AccentSoft else Pd.Text) },
                        onClick = { sleepDialog = true; close() })
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (vm.nowTab) {
                    1 -> LyricsView(vm, s, pos)
                    2 -> QueueView(vm, now, listsTick)
                    else -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f, fill = false), contentAlignment = Alignment.Center) {
                            Cover(s, minOf(maxWidth, maxHeight, 420.dp), 16.dp)
                        }
                        SongNotes(vm, s, listsTick)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(s.title, fontSize = 21.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.basicMarquee(initialDelayMillis = 2500, repeatDelayMillis = 2500))
                    Muted(s.artistOrUnknown + (if (s.isStream) " · " + s.sourceName else if (s.album.isNotEmpty()) " · ${s.album}" else ""), 14)
                }
                val fav = remember(listsTick, s.id) { Playlists.isFavorite(s) }
                IconButton(onClick = { Playlists.setFavorite(s, !fav) }) {
                    Icon(if (fav) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, "Favorite", tint = if (fav) Pd.Accent else Pd.Text)
                }
            }
            var dragging by remember { mutableStateOf<Float?>(null) }
            Slider(
                value = dragging ?: (if (dur > 0) pos.toFloat() / dur else 0f).coerceIn(0f, 1f),
                onValueChange = { dragging = it },
                onValueChangeFinished = { dragging?.let { Controls.seekTo((it * dur).toLong()) }; dragging = null },
            )
            Row {
                Muted(time(((dragging?.let { it * dur } ?: pos.toFloat()) / 1000.0)), 12)
                Spacer(Modifier.weight(1f))
                Muted(if (now.sleepAt != null) "sleep in " + time((now.sleepAt - System.currentTimeMillis()) / 1000.0) else if (now.sleepAfterSong) "sleep after this song" else "", 12)
                Spacer(Modifier.weight(1f))
                Muted(if (dur > 0) time(dur / 1000.0) else "", 12)
            }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { Controls.toggleShuffle() }) { Icon(Icons.Filled.Shuffle, "Shuffle", tint = if (now.shuffle) Pd.AccentSoft else Pd.Text) }
                IconButton(onClick = { Controls.previous() }) { Icon(Icons.Filled.SkipPrevious, "Previous", Modifier.size(34.dp)) }
                FilledIconButton(onClick = { Controls.toggle() }, modifier = Modifier.size(68.dp)) {
                    if (now.loading) CircularProgressIndicator(Modifier.size(28.dp), color = Color.White, strokeWidth = 3.dp)
                    else Icon(if (now.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (now.playing) "Pause" else "Play", Modifier.size(38.dp))
                }
                IconButton(onClick = { Controls.next() }) { Icon(Icons.Filled.SkipNext, "Next", Modifier.size(34.dp)) }
                IconButton(onClick = { Controls.cycleRepeat() }) {
                    Icon(if (now.repeat == androidx.media3.common.Player.REPEAT_MODE_ONE) Icons.Filled.RepeatOne else Icons.Filled.Repeat,
                        when (now.repeat) { androidx.media3.common.Player.REPEAT_MODE_ALL -> "Repeat all"; androidx.media3.common.Player.REPEAT_MODE_ONE -> "Repeat this song"; else -> "Repeat off" },
                        tint = if (now.repeat != androidx.media3.common.Player.REPEAT_MODE_OFF) Pd.AccentSoft else Pd.Text)
                }
            }
            // under the controls: where it plays (left), add to a playlist and download (right)
            val onPc by Devices.onPc.collectAsState()
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                DeviceChip(vm, onPc, Modifier.weight(1f))
                IconButton(onClick = { vm.addingToPlaylist = listOf(s) }) { Icon(Icons.AutoMirrored.Filled.PlaylistAdd, "Add to playlist") }
                if (s.isStream) IconButton(onClick = { vm.download(listOf(s)) }) { Icon(Icons.Filled.Download, "Download") }
            }
        }
    }
    if (sleepDialog) SleepDialog(now) { sleepDialog = false }
}

@Composable
private fun LyricsView(vm: MainViewModel, s: Song, pos: Long) {
    val prefsTick by MusicApp.prefs.changed.collectAsState()
    val local = remember(s.id, vm.lyricsSaves) { com.athathin.musicdeck.data.Lyrics.forSong(s) }
    var online by remember(s.id) { mutableStateOf<com.athathin.musicdeck.data.LyricsText?>(null) }
    var looking by remember(s.id) { mutableStateOf(false) }
    LaunchedEffect(s.id, prefsTick) {
        if (local == null && online == null && MusicApp.prefs.lyricsOnline) {
            looking = true
            online = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.athathin.musicdeck.data.Lyrics.online(s) }
            looking = false
        }
    }
    val lyrics = local ?: online
    if (lyrics == null) {
        val where = if (s.isStream) "" else " MusicDeck shows lyrics saved in the song's tags, or in a .lrc file next to it with the same name."
        Column(Modifier.padding(top = 24.dp)) {
            when {
                looking -> Muted("Looking for lyrics on LRCLIB…", 14)
                MusicApp.prefs.lyricsOnline -> Muted("No lyrics for this song, here or on LRCLIB.$where", 14)
                else -> {
                    Muted("No lyrics for this song.$where", 14)
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(onClick = { MusicApp.prefs.lyricsOnline = true }) { Text("Look up lyrics online") }
                    Muted("From LRCLIB, a free lyrics site: only the song's artist, title and length are sent. Turn it off in Settings.", 12, Modifier.padding(top = 6.dp))
                }
            }
            if (!looking) OutlinedButton(onClick = { vm.editLyrics = s }, modifier = Modifier.padding(top = 12.dp)) { Text("Write them yourself…") }
        }
        return
    }
    val state = rememberLazyListState()
    val key = remember(s.id) { com.athathin.musicdeck.data.Lyrics.nameHash(s) }
    var delay by remember(s.id) { mutableIntStateOf(MusicApp.prefs.lyricsDelay(key)) }
    val line = lyrics.lineAt(pos + 150 - delay)
    LaunchedEffect(line) { if (line >= 0) state.animateScrollToItem(maxOf(0, line - 2)) }
    LazyColumn(state = state, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 24.dp)) {
        itemsIndexed(lyrics.lines) { i, (at, text) ->
            Text(
                text.ifEmpty { " " },
                fontSize = if (lyrics.timed) 22.sp else 17.sp,
                fontWeight = if (lyrics.timed) FontWeight.SemiBold else FontWeight.Normal,
                color = if (!lyrics.timed) Pd.Text else if (i == line) Pd.Text else if (i < line) Pd.Faint else Pd.Muted,
                modifier = Modifier.fillMaxWidth().clickable(enabled = lyrics.timed) { Controls.seekTo(maxOf(0L, at + delay)) }.padding(vertical = if (lyrics.timed) 8.dp else 3.dp),
            )
        }
        item {
            Row(Modifier.padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Muted(if (lyrics.source == "your own lyrics") "Written in MusicDeck" else "Lyrics from ${lyrics.source}", 11.5, Modifier.weight(1f))
                TextButton(onClick = { vm.editLyrics = s }) { Text(if (lyrics.timed) "Edit" else "Edit or time them", fontSize = 12.sp) }
            }
            // timed lyrics a bit off for this version of the song: move them, half a second a tap (kept for the song)
            if (lyrics.timed) Row(verticalAlignment = Alignment.CenterVertically) {
                Muted(when {
                    delay == 0 -> "Lyrics early or late?"
                    delay > 0 -> "Lyrics %.1f s later".format(delay / 1000.0)
                    else -> "Lyrics %.1f s sooner".format(-delay / 1000.0)
                }, 12, Modifier.weight(1f))
                fun move(by: Int) { delay = (delay + by).coerceIn(-30_000, 30_000); MusicApp.prefs.setLyricsDelay(key, delay) }
                TextButton(onClick = { move(-500) }) { Text("Sooner", fontSize = 12.sp) }
                TextButton(onClick = { move(500) }) { Text("Later", fontSize = 12.sp) }
                if (delay != 0) TextButton(onClick = { move(-delay) }) { Text("Reset", fontSize = 12.sp) }
            }
        }
    }
}

@Composable
private fun QueueView(vm: MainViewModel, now: com.athathin.musicdeck.playback.Now, listsTick: Long) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Muted("${now.queue.size} songs · ${maxOf(0, now.queue.size - now.index - 1)} to come", 13, Modifier.weight(1f))
            TextButton(onClick = { Controls.clearQueue() }) { Text("Clear") }
            TextButton(onClick = { vm.newPlaylistWith(now.queue) }) { Text("Save as playlist") }
        }
        val state = rememberLazyListState(initialFirstVisibleItemIndex = maxOf(0, now.index - 1))
        val favorites = remember(listsTick) { Playlists.favoriteKeys() }
        LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
            itemsIndexed(now.queue, key = { i, s -> "$i|${s.id}" }) { i, s ->
                SongRow(vm, s, i == now.index, s.key in favorites, onClick = { Controls.playAt(i) }) { close ->
                    DropdownMenuItem(text = { Text("Remove from the queue") }, leadingIcon = { Icon(Icons.Filled.RemoveCircleOutline, null) }, onClick = { Controls.removeFromQueue(i); close() })
                    if (i > 0) DropdownMenuItem(text = { Text("Move up") }, leadingIcon = { Icon(Icons.Filled.ArrowUpward, null) }, onClick = { Controls.moveInQueue(i, i - 1); close() })
                    if (i < now.queue.size - 1) DropdownMenuItem(text = { Text("Move down") }, leadingIcon = { Icon(Icons.Filled.ArrowDownward, null) }, onClick = { Controls.moveInQueue(i, i + 1); close() })
                }
            }
        }
    }
}

@Composable
private fun SleepDialog(now: com.athathin.musicdeck.playback.Now, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Sleep timer") },
        text = {
            Column {
                for (m in listOf(15, 30, 45, 60, 90, 120)) {
                    Text(if (m < 60) "In $m minutes" else if (m == 60) "In 1 hour" else "In ${m / 60.0} hours".replace(".0 ", " "),
                        Modifier.fillMaxWidth().clickable { Controls.sleepIn(m); close() }.padding(vertical = 12.dp), fontSize = 16.sp)
                }
                Text("At the end of this song", Modifier.fillMaxWidth().clickable { Controls.sleepAtEndOfSong(); close() }.padding(vertical = 12.dp), fontSize = 16.sp,
                    color = if (now.sleepAfterSong) Pd.AccentSoft else Pd.Text)
            }
        },
        confirmButton = { if (now.sleepAt != null || now.sleepAfterSong) TextButton(onClick = { Controls.cancelSleep(); close() }) { Text("Turn off") } },
        dismissButton = { TextButton(onClick = close) { Text("Close") } },
    )
}

// ---------- dialogs ----------

@Composable
private fun AddToPlaylistDialog(vm: MainViewModel, songs: List<Song>) {
    val lists = remember { Playlists.all() }
    AlertDialog(
        onDismissRequest = { vm.addingToPlaylist = null },
        title = { Text(if (songs.size == 1) "Add \"${songs[0].title}\" to" else "Add ${songs.size} songs to") },
        text = {
            LazyColumn {
                item {
                    Row(Modifier.fillMaxWidth().clickable { vm.addingToPlaylist = null; vm.newPlaylistWith(songs) }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Add, null, tint = Pd.AccentSoft); Spacer(Modifier.width(12.dp)); Text("New playlist…", fontSize = 16.sp)
                    }
                }
                items(lists.size) { i ->
                    val p = lists[i]
                    Row(Modifier.fillMaxWidth().clickable { Playlists.add(p.name, songs); vm.addingToPlaylist = null; vm.say("Added to ${p.name}") }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (p.name == Playlists.FAVORITES) Icons.Filled.Favorite else Icons.AutoMirrored.Filled.QueueMusic, null, tint = Pd.Muted)
                        Spacer(Modifier.width(12.dp)); Text(p.name, fontSize = 16.sp)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { vm.addingToPlaylist = null }) { Text("Cancel") } },
    )
}

@Composable
private fun NameDialog(vm: MainViewModel, then: (String) -> Unit) {
    var name by remember { mutableStateOf(vm.namingInitial) }
    val valid = Playlists.validName(name) && (name.trim().equals(vm.namingInitial, true) || !Playlists.exists(name))
    AlertDialog(
        onDismissRequest = { vm.naming = null },
        title = { Text(vm.namingTitle) },
        text = {
            OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") },
                supportingText = { if (name.isNotBlank() && !valid) Text(if (Playlists.exists(name)) "There's one with that name." else "A name can't use \\ / : * ? \" < > |") })
        },
        confirmButton = { TextButton(onClick = { vm.naming = null; then(name.trim()) }, enabled = valid) { Text("OK") } },
        dismissButton = { TextButton(onClick = { vm.naming = null }) { Text("Cancel") } },
    )
}

// ---------- pieces ----------

@Composable
fun Card(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Pd.Panel).padding(16.dp), content = content)
}

@Composable
fun Muted(text: String, size: Number = 14, modifier: Modifier = Modifier) {
    Text(text, color = Pd.Muted, fontSize = size.toFloat().sp, modifier = modifier)
}

@Composable
private fun SectionTitle(text: String) {
    Text(text.uppercase(), color = Pd.Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 6.dp))
}

fun time(seconds: Double): String {
    if (seconds <= 0) return "0:00"
    val t = seconds.toLong()
    return if (t >= 3600) "%d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60) else "%d:%02d".format(t / 60, t % 60)
}

/** YouTube / SoundCloud / Bandcamp / All three: where the Stream page searches (remembered, same as in Settings). */
@Composable
private fun SourceChips(vm: MainViewModel) {
    val prefs = com.athathin.musicdeck.MusicApp.prefs
    var current by remember { mutableStateOf(prefs.searchSource) }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((value, text) in com.athathin.musicdeck.STREAM_SOURCES) {
            FilterChip(
                selected = current == value,
                onClick = {
                    if (current == value) return@FilterChip
                    current = value
                    prefs.searchSource = value
                    if (vm.streamQuery.isNotBlank() && !Streaming.isLink(vm.streamQuery)) vm.streamSearch()
                },
                label = { Text(text) },
            )
        }
    }
}

/** "1 song", "12 songs". */
fun songCount(n: Int) = if (n == 1) "1 song" else "$n songs"
