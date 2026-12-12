package com.athathin.musicdeck.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.athathin.musicdeck.MainViewModel
import com.athathin.musicdeck.MusicApp
import com.athathin.musicdeck.SmartEdit
import com.athathin.musicdeck.data.Playlists
import com.athathin.musicdeck.data.SmartLists
import com.athathin.musicdeck.data.SmartRules
import com.athathin.musicdeck.data.Song
import com.athathin.musicdeck.data.TagCheck
import com.athathin.musicdeck.data.Tags
import com.athathin.musicdeck.data.Trims
import com.athathin.musicdeck.playback.Alarm
import com.athathin.musicdeck.playback.Engine
import java.io.File
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---------- speed and pitch ----------

fun speedText(speed: Double): String = java.math.BigDecimal.valueOf(speed).stripTrailingZeros().toPlainString() + "×"

/** "0.85× slowed", "1.2× speed, same pitch". */
fun speedNote(t: com.athathin.musicdeck.data.Trim): String =
    speedText(t.speed) + if (t.keepPitch) " speed, same pitch" else if (t.speed < 1) " slowed" else " sped up"

/** How fast a song plays (0.5× to 2×), with its pitch kept or going with the speed; the PC uses the same setting. */
@Composable
fun SpeedDialog(song: Song, close: (String?) -> Unit) {
    val trim = remember(song.id) { Trims.forSong(song) }
    var speed by remember { mutableFloatStateOf((trim?.speed ?: 1.0).toFloat()) }
    var keep by remember { mutableStateOf(trim?.keepPitch ?: false) }
    val playing = Engine.currentSong()?.id == song.id
    fun rounded() = Math.round(speed * 20) / 20.0
    LaunchedEffect(speed, keep) { if (playing) Engine.previewSpeed(rounded(), keep) }
    AlertDialog(
        onDismissRequest = { Engine.trimChanged(); close(null) },
        title = { Text("Speed of ${song.title}", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                Muted("Play it slower or faster, on this phone and on the PC. Its lyrics keep up." + if (playing) " You hear it as you move the slider." else "", 13)
                Spacer(Modifier.height(12.dp))
                Text(speedText(rounded()) + if (rounded() == 1.0) " (as it is)" else "", fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = Pd.Accent)
                Slider(speed, { speed = it }, valueRange = 0.5f..2f, steps = 29)
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (p in listOf(0.8, 0.9, 1.0, 1.1, 1.25)) FilterChip(rounded() == p, { speed = p.toFloat() }, label = { Text(speedText(p)) })
                }
                Row(Modifier.fillMaxWidth().padding(top = 8.dp).clickable { keep = !keep }, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Keep its pitch", fontSize = 15.sp)
                        Muted("Off: the pitch goes with the speed, the way slowed and sped-up versions sound.", 12)
                    }
                    Switch(keep, { keep = it })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                Trims.setSpeed(song, rounded(), keep)
                Engine.trimChanged()
                close(if (rounded() == 1.0) "Plays at its own speed" else "Plays at " + speedText(rounded()))
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = { Engine.trimChanged(); close(null) }) { Text("Cancel") } },
    )
}

// ---------- tags that disagree with the file's name ----------

/** Songs whose tags name another version or artist than their file's name: fix each from the name, or leave it. */
@Composable
fun TagCheckScreen(vm: MainViewModel, songs: List<Song>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var issues by remember(songs) { mutableStateOf<List<TagCheck.Issue>?>(null) }
    LaunchedEffect(songs) { issues = withContext(Dispatchers.IO) { TagCheck.find(songs, MusicApp.prefs.tagCheckIgnored) } }
    Layer("Check tags", { vm.tagCheck = false }) {
        val list = issues
        when {
            list == null -> Muted("Looking…", 14)
            list.isEmpty() -> Muted("Every song's tags agree with its file's name.", 14)
            else -> {
                Muted((if (list.size == 1) "1 song's" else "${list.size} songs'") + " tags name another version or artist than the file's name. Wrong tags can bring the wrong lyrics. " +
                    "\"Use the file's name\" fixes the tags (the PC gets them when SyncDeck syncs); \"Leave it\" stops asking about the song on this phone.", 13.5)
                for (issue in list) Card {
                    Text(File(issue.song.id).name, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    @Composable
                    fun Change(label: String, old: String, new: String) = Text(buildAnnotatedString {
                        withStyle(SpanStyle(color = Pd.Muted)) { append("$label: ") }
                        withStyle(SpanStyle(color = Pd.Muted, textDecoration = TextDecoration.LineThrough)) { append(old) }
                        append("  →  $new")
                    }, fontSize = 13.5.sp, modifier = Modifier.padding(top = 4.dp))
                    if (issue.otherVersion) Change("Title", issue.song.title, issue.nameTitle)
                    if (issue.otherArtist) Change("Artist", issue.song.artist, issue.nameArtist)
                    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            scope.launch {
                                val ok = withContext(Dispatchers.IO) { runCatching { Tags.write(File(issue.song.id), TagCheck.fixFor(issue)) }.getOrDefault(false) }
                                if (!ok) { vm.say("Couldn't change ${File(issue.song.id).name}"); return@launch }
                                android.media.MediaScannerConnection.scanFile(context, arrayOf(issue.song.id), null, null)
                                issues = issues?.minus(issue)
                            }
                        }) { Text("Use the file's name") }
                        OutlinedButton(onClick = {
                            MusicApp.prefs.tagCheckIgnored = MusicApp.prefs.tagCheckIgnored + issue.song.id
                            issues = issues?.minus(issue)
                        }) { Text("Leave it") }
                    }
                    if (Tags.canEdit(issue.song.id)) TextButton(onClick = { vm.editTags = issue.song; issues = issues?.minus(issue) }) { Text("Edit details…") }
                }
            }
        }
    }
}

// ---------- your own smart playlists ----------

/** Makes or changes one of your own smart playlists: a name and rules, with how many songs they pick right now. */
@Composable
fun SmartListScreen(vm: MainViewModel, songs: List<Song>, edit: SmartEdit) {
    val r = edit.rules
    fun n(v: Int?) = v?.toString() ?: ""
    fun t(s: Int?) = s?.let { "%d:%02d".format(it / 60, it % 60) } ?: ""
    var name by remember { mutableStateOf(edit.name ?: "") }
    var favorites by remember { mutableStateOf(r.favorites) }
    var artist by remember { mutableStateOf(r.artist) }
    var played by remember { mutableStateOf(n(r.playedWithinDays)) }
    var notPlayed by remember { mutableStateOf(n(r.notPlayedDays)) }
    var added by remember { mutableStateOf(n(r.addedWithinDays)) }
    var minPlays by remember { mutableStateOf(n(r.minPlays)) }
    var maxPlays by remember { mutableStateOf(n(r.maxPlays)) }
    var minLen by remember { mutableStateOf(t(r.minSeconds)) }
    var maxLen by remember { mutableStateOf(t(r.maxSeconds)) }
    var yearFrom by remember { mutableStateOf(n(r.yearFrom)) }
    var yearTo by remember { mutableStateOf(n(r.yearTo)) }
    var order by remember { mutableStateOf(r.order) }
    var limit by remember { mutableStateOf(if (r.limit > 0) n(r.limit) else "") }
    var error by remember { mutableStateOf("") }
    val plays by produceState<Map<String, SmartLists.Count>?>(null) {
        value = withContext(Dispatchers.IO) { SmartLists.playCounts() }
    }
    val favoriteKeys = remember { Playlists.favoriteKeys() }

    /** The rules as typed, or why they can't be read. */
    fun read(): Pair<SmartRules?, String?> {
        var why: String? = null
        fun num(s: String, what: String): Int? {
            if (s.isBlank()) return null
            return s.trim().toIntOrNull()?.takeIf { it >= 0 } ?: run { if (why == null) why = "$what: write a whole number."; null }
        }
        fun secs(s: String, what: String): Int? {
            val ms = Trims.parse(s) ?: return null
            if (ms < 0) { if (why == null) why = "$what: write a time as 3:30."; return null }
            return (ms / 1000).toInt()
        }
        val rules = SmartRules(
            favorites = favorites, artist = artist.trim(),
            playedWithinDays = num(played, "Played in the last"), notPlayedDays = num(notPlayed, "Not played in"), addedWithinDays = num(added, "Added in the last"),
            minPlays = num(minPlays, "Plays"), maxPlays = num(maxPlays, "Plays"), minSeconds = secs(minLen, "Length"), maxSeconds = secs(maxLen, "Length"),
            yearFrom = num(yearFrom, "Year"), yearTo = num(yearTo, "Year"), order = order, limit = num(limit, "At most") ?: 0,
        )
        return if (why == null) rules to null else null to why
    }

    Layer(if (edit.name == null) "New smart playlist" else "Change ${edit.name}", { vm.smartEdit = null }) {
        Muted("It fills itself from your songs with the rules you set, and keeps up as you play and add music. Leave a rule empty to skip it. The PC has it too.", 13.5)
        OutlinedTextField(name, { name = it; error = "" }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth().clickable { favorites = !favorites }, verticalAlignment = Alignment.CenterVertically) {
            Text("Only favourites", fontSize = 15.sp, modifier = Modifier.weight(1f))
            Switch(favorites, { favorites = it })
        }
        OutlinedTextField(artist, { artist = it }, label = { Text("Artists (any of them, commas between)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        @Composable
        fun Num(value: String, label: String, modifier: Modifier = Modifier.fillMaxWidth(), set: (String) -> Unit) =
            OutlinedTextField(value, set, label = { Text(label) }, singleLine = true, modifier = modifier, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        Num(played, "Played in the last … days") { played = it }
        Num(notPlayed, "Not played in … days") { notPlayed = it }
        Num(added, "Added in the last … days") { added = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Num(minPlays, "Plays at least", Modifier.weight(1f)) { minPlays = it }
            Num(maxPlays, "Plays at most", Modifier.weight(1f)) { maxPlays = it }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(minLen, { minLen = it }, label = { Text("Longer than (3:30)") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(maxLen, { maxLen = it }, label = { Text("Shorter than") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Num(yearFrom, "Year from", Modifier.weight(1f)) { yearFrom = it }
            Num(yearTo, "Year to", Modifier.weight(1f)) { yearTo = it }
        }
        Text("Order", fontSize = 13.sp, color = Pd.Muted)
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((key, label) in SmartLists.ORDERS) FilterChip(order == key, { order = key }, label = { Text(label) })
        }
        Num(limit, "At most … songs (empty: all)") { limit = it }

        val (rules, why) = read()
        val count = if (rules != null && plays != null) SmartLists.apply(name, rules, songs, plays!!, { it.key in favoriteKeys }, System.currentTimeMillis()).size else null
        if (count != null) Muted(if (count == 0) "No songs fit these rules right now." else "Picks ${songCount(count)} right now.", 13.5)
        val shown = error.ifEmpty { why ?: "" }
        if (shown.isNotEmpty()) Text(shown, color = Pd.Bad, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                val n = name.trim()
                val taken = Playlists.all().any { it.name.equals(n, true) } ||
                    SmartLists.all().any { it.first.equals(n, true) && !n.equals(edit.name, true) } ||
                    listOf("Most played", "Recently added", "Recently played", "Not played in a while").any { it.equals(n, true) }
                when {
                    !Playlists.validName(n) -> error = "Give it a name (without \\ / : * ? \" < > |)."
                    taken -> error = "There's a playlist with that name already."
                    rules == null -> error = why ?: ""
                    else -> runCatching { SmartLists.save(n, rules, edit.name) }.fold(
                        onSuccess = { vm.smartTick++; vm.playlist = n; vm.smartEdit = null },
                        onFailure = { error = "Couldn't save it: ${it.message}" })
                }
            }) { Text("Save") }
            OutlinedButton(onClick = { vm.smartEdit = null }) { Text("Cancel") }
        }
    }
}

// ---------- wake up to music ----------

private val DAY_LETTERS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

/** The alarm: on or off, the time and days, what plays, how fast it gets loud and how loud. */
@Composable
fun AlarmScreen(vm: MainViewModel) {
    val context = LocalContext.current
    val prefs = MusicApp.prefs
    var on by remember { mutableStateOf(prefs.alarmOn) }
    var time by remember { mutableIntStateOf(prefs.alarmTime) }
    var days by remember { mutableStateOf(prefs.alarmDays) }
    var list by remember { mutableStateOf(prefs.alarmList) }
    var rise by remember { mutableFloatStateOf(prefs.alarmRise.toFloat()) }
    var volume by remember { mutableFloatStateOf(prefs.alarmVolume.toFloat()) }
    var next by remember { mutableStateOf<java.time.ZonedDateTime?>(null) }
    val allowed = remember(on) { Alarm.allowed(context) }
    val lists = remember { runCatching { Playlists.all() }.getOrDefault(emptyList()) }
    fun save() {
        prefs.alarmOn = on; prefs.alarmTime = time; prefs.alarmDays = days; prefs.alarmList = list
        prefs.alarmRise = rise.toInt(); prefs.alarmVolume = volume.toInt()
        next = Alarm.schedule(context, prefs)
    }
    LaunchedEffect(on, time, days, list, rise, volume) { save() }
    Layer("Wake up to music", { vm.alarm = false }) {
        Card {
            Row(Modifier.fillMaxWidth().clickable { on = !on }, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("%02d:%02d".format(time / 60, time % 60), fontSize = 40.sp, fontWeight = FontWeight.SemiBold, color = if (on) Pd.Accent else Pd.Muted,
                        modifier = Modifier.clickable {
                            android.app.TimePickerDialog(context, { _, h, m -> time = h * 60 + m }, time / 60, time % 60, android.text.format.DateFormat.is24HourFormat(context)).show()
                        })
                    val n = next
                    Muted(when {
                        !on -> "Off. Tap the time to change it."
                        n == null -> "Can't ring: Android isn't letting MusicDeck set alarms."
                        else -> "Rings " + n.format(DateTimeFormatter.ofPattern("EEEE d MMMM, HH:mm", Locale.getDefault())) + "."
                    }, 13)
                }
                Switch(on, { on = it })
            }
            if (!allowed) TextButton(onClick = {
                runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)) }
            }) { Text("Allow alarms") }
        }
        Card {
            Text("Days", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                DAY_LETTERS.forEachIndexed { i, d ->
                    val day = i + 1
                    FilterChip(day in days, { days = if (day in days) days - day else days + day }, label = { Text(d) })
                }
            }
            Muted(if (days.isEmpty()) "No days: it rings once, then turns itself off." else "Every " + days.sorted().joinToString(", ") { DAY_LETTERS[it - 1] } + ".", 12.5)
        }
        Card {
            Text("What plays", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            var open by remember { mutableStateOf(false) }
            Box {
                OutlinedButton(onClick = { open = true }, modifier = Modifier.padding(top = 6.dp)) { Text(list.ifEmpty { "All your songs, shuffled" }) }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    DropdownMenuItem(text = { Text("All your songs, shuffled") }, onClick = { list = ""; open = false })
                    for (p in lists) DropdownMenuItem(text = { Text(p.name) }, onClick = { list = p.name; open = false })
                }
            }
        }
        Card {
            Text("Getting louder", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Muted(if (rise.toInt() == 0) "Starts at full volume." else "From silence to full over ${rise.toInt()} minute${if (rise.toInt() == 1) "" else "s"}.", 13)
            Slider(rise, { rise = it }, valueRange = 0f..15f, steps = 14)
            Text("Volume", fontWeight = FontWeight.SemiBold, fontSize = 16.sp, modifier = Modifier.padding(top = 8.dp))
            Muted("The phone's media volume goes up to ${volume.toInt()}% (never down) when it rings.", 13)
            Slider(volume, { volume = it }, valueRange = 10f..100f, steps = 17)
        }
        OutlinedButton(onClick = {
            vm.alarm = false
            if (!Alarm.start(context, 20)) vm.say("Nothing to play: add songs first")
        }) {
            Icon(Icons.Filled.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text("Try it now (20-second rise)")
        }
        Muted("Pause the music to stop it. The alarm rings even with the app closed, and comes back after the phone restarts.", 12.5)
    }
}
