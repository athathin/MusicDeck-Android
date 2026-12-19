package com.athathin.musicdeck.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.athathin.musicdeck.MainViewModel
import com.athathin.musicdeck.data.Playlists
import androidx.compose.foundation.lazy.LazyColumn
import com.athathin.musicdeck.MusicApp
import com.athathin.musicdeck.data.History
import com.athathin.musicdeck.data.Roundup
import com.athathin.musicdeck.data.Song
import com.athathin.musicdeck.playback.Engine
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
internal fun Layer(title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BackHandler { close() }
    Surface(color = Pd.Background, modifier = Modifier.fillMaxSize().clickable(enabled = false) {}) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(4.dp)) {
                IconButton(onClick = close) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Text(title, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
            }
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
    }
}

// ---------- your year ----------

/** What you listened to this year (or another), on the phone and the PC together. */
@Composable
fun YearScreen(vm: MainViewModel) {
    var year by remember { mutableIntStateOf(LocalDate.now().year) }
    val years = remember { (listOf(LocalDate.now().year) + History.years()).distinct().sortedDescending() }
    var r by remember { mutableStateOf<Roundup?>(null) }
    LaunchedEffect(year) { r = null; r = withContext(Dispatchers.IO) { Roundup.of(year, History.read(year)) } }
    Layer("Your $year", { vm.year = false }) {
        if (years.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (y in years.take(5)) FilterChip(y == year, { year = y }, label = { Text(y.toString()) })
        }
        val x = r
        when {
            x == null -> CircularProgressIndicator(Modifier.padding(24.dp))
            x.plays == 0 -> Card { Muted(if (year == LocalDate.now().year) "Nothing yet. Every song you listen to (half of it, or 30 seconds) is counted here, on the phone and on the PC (SyncDeck brings the PC's plays over)." else "No plays in $year.", 14) }
            else -> {
                val hours = x.minutes / 60
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Tile(if (hours >= 10) "${hours.toInt()} h" else "${x.minutes.toInt()} min", "listening", Modifier.weight(1f))
                    Tile("${x.plays}", "plays", Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Tile("${x.songs}", "different songs", Modifier.weight(1f))
                    Tile("${x.artists}", "artists", Modifier.weight(1f))
                }
                Card {
                    Text("Top songs", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    x.topSongs.forEachIndexed { i, (title, artist, n) -> Ranked(i + 1, title, artist, if (n == 1) "1 play" else "$n plays") }
                }
                Card {
                    Text("Top artists", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    x.topArtists.forEachIndexed { i, (artist, n, min) -> Ranked(i + 1, artist, null, (if (n == 1) "1 play" else "$n plays") + " · ${"%.1f".format(min / 60)} h") }
                }
                Card {
                    Text("Minutes by month", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    val max = (x.minutesByMonth.maxOrNull() ?: 1.0).coerceAtLeast(1.0)
                    Row(Modifier.fillMaxWidth().height(130.dp).padding(top = 10.dp), verticalAlignment = Alignment.Bottom) {
                        val names = "JFMAMJJASOND"
                        for (m in 0 until 12) Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            val h = (100 * x.minutesByMonth[m] / max).toFloat()
                            Box(Modifier.padding(horizontal = 3.dp).fillMaxWidth().height(if (x.minutesByMonth[m] > 0) maxOf(3f, h).dp else 0.dp).clip(RoundedCornerShape(3.dp)).background(Pd.Accent))
                            Muted(names[m].toString(), 11, Modifier.padding(top = 4.dp))
                        }
                    }
                    val notes = buildList {
                        if (x.busiestHour >= 0) add("You listen most around ${java.time.LocalTime.of(x.busiestHour, 0).format(DateTimeFormatter.ofPattern("h a"))}.")
                        x.busiestDay?.let { add("Your biggest day: ${it.first.format(DateTimeFormatter.ofPattern("d MMMM"))}, ${it.second} songs.") }
                    }
                    if (notes.isNotEmpty()) Muted(notes.joinToString(" "), 13, Modifier.padding(top = 10.dp))
                }
                Muted("Counted on the phone and on the PC (SyncDeck brings the PC's plays over). A song counts after half of it, or 30 seconds.", 12)
            }
        }
    }
}

/** Statistics: the last 4 weeks, 12 months or all time; minutes each week; top songs and artists; phone and PC. */
@Composable
fun StatsScreen(vm: MainViewModel) {
    var range by remember { mutableIntStateOf(0) }   // 0: 4 weeks, 1: 12 months, 2: all time
    var x by remember { mutableStateOf<com.athathin.musicdeck.data.Listening?>(null) }
    var skipped by remember { mutableStateOf(emptyList<Triple<String, String, Int>>()) }
    LaunchedEffect(range) {
        x = null
        x = withContext(Dispatchers.IO) {
            val today = LocalDate.now()
            val zone = java.time.ZoneId.systemDefault()
            val from = when (range) { 0 -> today.minusWeeks(4); 1 -> today.minusMonths(12); else -> null }?.atStartOfDay(zone)?.toInstant()?.toEpochMilli()
            skipped = runCatching { com.athathin.musicdeck.data.Skips.top(from) }.getOrDefault(emptyList())
            val weeks = com.athathin.musicdeck.data.Listening.weeksFrom(today, zone)
            com.athathin.musicdeck.data.Listening.of(History.since(from?.let { minOf(it, weeks) }), from, today, zone)
        }
    }
    Layer("Statistics", { vm.stats = false }) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("4 weeks", "12 months", "All time").forEachIndexed { i, label -> FilterChip(range == i, { range = i }, label = { Text(label) }) }
        }
        val s = x
        when {
            s == null -> CircularProgressIndicator(Modifier.padding(24.dp))
            s.plays == 0 && s.weeks.all { it.second == 0.0 } -> Card { Muted("Nothing yet. Every song you listen to (half of it, or 30 seconds) is counted here, on the phone and on the PC (SyncDeck brings the PC's plays over).", 14) }
            else -> {
                val hours = s.minutes / 60
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Tile(if (hours >= 10) "${hours.toInt()} h" else "${s.minutes.toInt()} min", "listening", Modifier.weight(1f))
                    Tile("${s.plays}", "plays", Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Tile("${s.songs}", "different songs", Modifier.weight(1f))
                    Tile(if (s.streak >= 84) "84+" else "${s.streak}", if (s.streak == 1) "day in a row" else "days in a row", Modifier.weight(1f))
                }
                Card {
                    Text("Minutes each week", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    val max = (s.weeks.maxOfOrNull { it.second } ?: 1.0).coerceAtLeast(1.0)
                    Row(Modifier.fillMaxWidth().height(140.dp).padding(top = 10.dp), verticalAlignment = Alignment.Bottom) {
                        s.weeks.forEachIndexed { i, (monday, min) ->
                            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                if (min > 0) Text("${min.toInt()}", fontSize = 9.sp, color = Pd.Muted, maxLines = 1)
                                val h = (80 * min / max).toFloat()   // room left for the number above and the date below
                                Box(Modifier.padding(horizontal = 2.dp).fillMaxWidth().height(if (min > 0) maxOf(3f, h).dp else 0.dp).clip(RoundedCornerShape(3.dp))
                                    .background(if (i == s.weeks.lastIndex) Pd.AccentSoft else Pd.Accent))
                                Muted(if (i % 3 == 2 || i == s.weeks.lastIndex) monday.format(DateTimeFormatter.ofPattern("d/M")) else "", 9.5, Modifier.padding(top = 4.dp))
                            }
                        }
                    }
                    // a usual week: the average of the earlier weeks since the first with music
                    val earlier = s.weeks.dropLast(1).dropWhile { it.second == 0.0 }
                    Muted("This week so far: ${s.weeks.last().second.toInt()} min." + if (earlier.isNotEmpty()) " A usual week lately: ${earlier.map { it.second }.average().toInt()} min." else "", 12.5, Modifier.padding(top = 8.dp))
                }
                if (s.plays > 0) {
                    Card {
                        Text("Top songs", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        s.topSongs.forEachIndexed { i, (title, artist, n) -> Ranked(i + 1, title, artist, if (n == 1) "1 play" else "$n plays") }
                    }
                    Card {
                        Text("Top artists", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        s.topArtists.forEachIndexed { i, (artist, n, min) -> Ranked(i + 1, artist, null, (if (n == 1) "1 play · " else "$n plays · ") + if (min >= 60) "%.1f h".format(min / 60) else "${min.toInt()} min") }
                    }
                    Card {
                        Text("Where you listened", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        val total = (s.phoneMinutes + s.pcMinutes).coerceAtLeast(1.0)
                        val phone = (s.phoneMinutes / total).toFloat()
                        Row(Modifier.fillMaxWidth().padding(top = 10.dp).height(14.dp).clip(RoundedCornerShape(7.dp)).background(Pd.Panel)) {
                            if (phone > 0f) Box(Modifier.weight(maxOf(phone, 0.001f)).fillMaxHeight().background(Pd.Accent))
                            if (phone < 1f) Box(Modifier.weight(maxOf(1f - phone, 0.001f)).fillMaxHeight().background(Pd.Muted))
                        }
                        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                            Text("Phone · ${(phone * 100).roundToInt()}%", color = Pd.Accent, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            Muted("PC · ${100 - (phone * 100).roundToInt()}%", 13)
                        }
                    }
                }
                if (skipped.isNotEmpty()) Card {
                    Text("Most skipped", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                    skipped.forEachIndexed { i, (artist, title, n) -> Ranked(i + 1, title, artist.ifEmpty { "Unknown artist" }, if (n == 1) "1 skip" else "$n skips") }
                    Muted("Skipped with Next before half of the song (or 30 seconds) played. Smart shuffle plays often skipped songs later.", 12, Modifier.padding(top = 6.dp))
                }
                Muted("Counted on the phone and on the PC (SyncDeck brings the PC's plays over). A song counts after half of it, or 30 seconds.", 12)
            }
        }
    }
}

@Composable
private fun Tile(value: String, label: String, modifier: Modifier = Modifier) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(Pd.Panel).padding(16.dp)) {
        Text(value, fontSize = 28.sp, fontWeight = FontWeight.SemiBold, color = Pd.Accent)
        Muted(label, 13)
    }
}

@Composable
private fun Ranked(n: Int, title: String, sub: String?, right: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("$n", Modifier.width(28.dp), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = if (n <= 3) Pd.Accent else Pd.Muted)
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 14.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub != null) Muted(sub, 12)
        }
        Muted(right, 12.5, Modifier.padding(start = 10.dp))
    }
}


// ---------- trims ----------

/** Where a song starts and stops (skip a long intro or outro), with "Where it's playing" for each. Same as the PC's trim window. */
@Composable
fun TrimDialog(song: Song, close: (String?) -> Unit) {
    val trim = remember(song.id) { com.athathin.musicdeck.data.Trims.forSong(song) }
    var start by remember { mutableStateOf(com.athathin.musicdeck.data.Trims.show(trim?.startMs?.takeIf { it > 0 })) }
    var end by remember { mutableStateOf(com.athathin.musicdeck.data.Trims.show(trim?.endMs)) }
    var error by remember { mutableStateOf("") }
    val playing = Engine.currentSong()?.id == song.id
    fun here() = com.athathin.musicdeck.data.Trims.show(Engine.player.currentPosition / 100 * 100)
    AlertDialog(
        onDismissRequest = { close(null) },
        title = { Text("Trim ${song.title}", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                Muted("Skip a long intro or outro: the song starts and stops here, on this phone and on the PC. Times as 1:05 or 65.", 13)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(start, { start = it; error = "" }, label = { Text("Start at (empty: the beginning)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (playing) TextButton(onClick = { start = here() }) { Text("Where it's playing") }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(end, { end = it; error = "" }, label = { Text("Stop at (empty: the end${if (song.seconds > 0) ", " + time(song.seconds) else ""})") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (playing) TextButton(onClick = { end = here() }) { Text("Where it's playing") }
                if (error.isNotEmpty()) Text(error, color = Pd.Bad, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                if (trim?.trimmed == true) TextButton(onClick = {
                    com.athathin.musicdeck.data.Trims.set(song, 0, null)
                    Engine.trimChanged()
                    close("Plays whole again")
                }) { Text("Play it whole") }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val a = com.athathin.musicdeck.data.Trims.parse(start) ?: 0
                var b = com.athathin.musicdeck.data.Trims.parse(end)
                when {
                    a < 0 || (b != null && b < 0) -> error = "Write times as 1:05 or 65."
                    b != null && b <= a + 5000 -> error = "It would stop before it starts (or after less than 5 seconds)."
                    else -> {
                        if (b != null && song.seconds > 0 && b >= song.seconds * 1000 - 500) b = null
                        com.athathin.musicdeck.data.Trims.set(song, a, b)
                        Engine.trimChanged()
                        close(if (a <= 0 && b == null) "Plays whole" else "Trimmed")
                    }
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = { close(null) }) { Text("Cancel") } },
    )
}

// ---------- duplicates ----------

/** Songs saved more than once, a group each: pick the copy to keep (the best one is first). */
@Composable
fun DuplicatesScreen(vm: MainViewModel, songs: List<Song>) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var groups by remember(songs) { mutableStateOf<List<List<Song>>?>(null) }
    LaunchedEffect(songs) { groups = withContext(Dispatchers.IO) { com.athathin.musicdeck.data.Duplicates.find(songs) } }
    val lists = remember(groups) { runCatching { Playlists.all() }.getOrDefault(emptyList()) }
    Layer("Duplicates", { vm.duplicates = false }) {
        val g = groups
        when {
            g == null -> Muted("Looking…", 14, Modifier.padding(16.dp))
            g.isEmpty() -> Muted("Every song in your music folder is there once.", 14, Modifier.padding(16.dp))
            else -> Column {
                run {
                    Muted((if (g.size == 1) "1 song is" else "${g.size} songs are") + " saved more than once. Keep one copy of each: the others are deleted " +
                        "(from the PC too, once SyncDeck syncs), and playlists switch to the one you keep.", 13.5, Modifier.padding(bottom = 12.dp))
                }
                for (group in g) {
                    Column(Modifier.padding(bottom = 18.dp)) {
                        Text("${group[0].artistOrUnknown} – ${group[0].title}", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        for ((i, s) in group.withIndex()) {
                            val f = java.io.File(s.id)
                            val size = f.length()
                            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(f.path.substringAfter("/Music/"), fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    val inLists = lists.count { p -> p.songs.any { it.id == s.id } }
                                    Muted(listOfNotNull(f.extension.uppercase(), time(s.seconds),
                                        com.athathin.musicdeck.data.Duplicates.kbps(s, size).takeIf { it > 0 }?.let { "$it kbps" },
                                        "%.1f MB".format(size / 1048576.0),
                                        if (inLists == 1) "in 1 playlist" else if (inLists > 1) "in $inLists playlists" else null).joinToString(" · "), 12)
                                }
                                val keep = {
                                    scope.launch {
                                        val gone = withContext(Dispatchers.IO) { com.athathin.musicdeck.data.Duplicates.keep(s, group) }
                                        android.media.MediaScannerConnection.scanFile(context, gone.toTypedArray(), null, null)
                                        if (gone.size < group.size - 1) vm.say("Some copies couldn't be deleted")
                                        groups = g - setOf(group)
                                    }
                                    Unit
                                }
                                if (i == 0) Button(onClick = keep) { Text("Keep") } else OutlinedButton(onClick = keep) { Text("Keep") }
                            }
                        }
                    }
                }
            }
        }
    }
}
