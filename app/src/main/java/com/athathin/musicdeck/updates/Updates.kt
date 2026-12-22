package com.athathin.musicdeck.updates

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException

/** The app's colors, for the Updates section and the release notes dialog. */
data class UpdateColors(val background: Color, val panel: Color, val line: Color, val text: Color, val muted: Color, val accent: Color)

/** Release notes on screen: [afterUpdate] = shown by itself after an update (with "Don't show again"). */
data class NotesShown(val release: Release, val afterUpdate: Boolean)

/**
 * Updates for a Deck phone app, the same way as the PC apps (Settings › Updates):
 * - "Install updates automatically" (on by default): once a day, when the app opens, the latest release is downloaded and
 *   handed to Android's installer whenever its version differs from this one (Android may ask to confirm).
 * - "Check now", "Release notes of this version", and the release notes shown once after an update (can be turned off).
 * Call [init] in the activity's onCreate, put [UpdatesHost] inside the app's theme and [UpdatesSection] in its settings.
 */
object Updates {
    lateinit var updater: Updater
        private set
    private var colorsOf: () -> UpdateColors = { UpdateColors(Color.Black, Color.DarkGray, Color.Gray, Color.White, Color.LightGray, Color.Blue) }
    /** The app's colors now (read from Compose state when the app has a light and a dark theme). */
    val colors: UpdateColors get() = colorsOf()
    /** False: this edition never updates itself (a Beta); only the release notes are offered. */
    var selfUpdate = true
        private set
    private lateinit var prefs: SharedPreferences
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    var auto by mutableStateOf(true)
        private set
    var showNotes by mutableStateOf(true)
        private set
    var busy by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set
    /** A release ready to install that waits for the user (the app may not install apps yet, or it was checked by hand). */
    var offer by mutableStateOf<Release?>(null)
        private set
    var notes by mutableStateOf<NotesShown?>(null)
        private set

    val app get() = updater.app
    val feedbackUrl get() = "https://github.com/${updater.repo}/issues/new/choose"

    fun init(context: Context, app: String, colors: UpdateColors) = init(context, app, selfUpdate = true) { colors }

    /** [colors] may read Compose state (a theme that changes); [selfUpdate] false: no checks or installs (a Beta edition). */
    fun init(context: Context, app: String, selfUpdate: Boolean, colors: () -> UpdateColors) {
        colorsOf = colors
        this.selfUpdate = selfUpdate
        if (::prefs.isInitialized) return
        updater = Updater(context.applicationContext, app)
        prefs = context.applicationContext.getSharedPreferences("updates", Context.MODE_PRIVATE)
        auto = prefs.getBoolean("auto", true)
        showNotes = prefs.getBoolean("showNotes", true)

        // after an update: this version's notes, once
        val now = updater.current
        val seen = prefs.getString("seen", null)
        fun seen() = prefs.edit().putString("seen", now).apply()
        if (seen == null || seen == now || !showNotes) seen()
        else scope.launch {
            try {
                updater.notesOf(now)?.let { notes = NotesShown(it, afterUpdate = true) }
                seen()
            } catch (_: IOException) { }   // GitHub can't be asked now: at the next start
        }

        if (selfUpdate && auto && System.currentTimeMillis() - prefs.getLong("checked", 0) > 20 * 3600_000L)
            scope.launch { delay(5_000); check(quiet = true) }
    }

    /** True once [init] ran (in this process). */
    val ready get() = ::prefs.isInitialized

    fun changeAuto(on: Boolean) { auto = on; prefs.edit().putBoolean("auto", on).apply() }
    fun changeShowNotes(on: Boolean) { showNotes = on; prefs.edit().putBoolean("showNotes", on).apply() }

    /** Looks for a release whose version differs. [quiet] = the daily check: says nothing, installs when allowed. */
    fun check(quiet: Boolean = false) {
        if (busy || !selfUpdate) return
        busy = true
        if (!quiet) status = "Looking for updates…"
        scope.launch {
            try {
                val release = updater.latest()
                prefs.edit().putLong("checked", System.currentTimeMillis()).apply()
                when {
                    !updater.isUpdate(release) -> if (!quiet) status = "You have the latest version (${updater.current})."
                    quiet && updater.mayInstall() -> { busy = false; install(release) }
                    else -> { offer = release; status = "$app ${release.version} is ready to install." }
                }
            } catch (e: Exception) {
                if (!quiet) status = "Couldn't check for updates: ${e.message ?: "no connection"}."
            } finally {
                busy = false
            }
        }
    }

    fun install(release: Release) {
        if (busy || !selfUpdate) return
        busy = true
        offer = null
        status = "Downloading $app ${release.version}…"
        scope.launch {
            try {
                val file = updater.download(release) { p -> scope.launch { status = "Downloading $app ${release.version}… ${(p * 100).toInt()} %" } }
                status = if (updater.install(file)) "Installing $app ${release.version}…"
                         else { offer = release; "Allow $app to install apps (the screen that opened), then press Install again." }
            } catch (e: Exception) {
                offer = release
                status = e.message ?: "The update couldn't be downloaded."
            } finally {
                busy = false
            }
        }
    }

    fun later() { offer = null; status = "" }

    /** This version's notes, from its release on GitHub. */
    fun showCurrentNotes() {
        status = "Getting the release notes…"
        scope.launch {
            try {
                val release = updater.notesOf(updater.current)
                if (release == null) status = "There are no release notes of $app ${updater.current} on GitHub."
                else { status = ""; notes = NotesShown(release, afterUpdate = false) }
            } catch (e: IOException) {
                status = "Couldn't get the release notes: ${e.message ?: "no connection"}."
            }
        }
    }

    fun closeNotes(dontShowAgain: Boolean) {
        if (dontShowAgain) changeShowNotes(false)
        notes = null
    }

    internal fun failed(message: String?) { scope.launch { if (message != null) status = message } }
}

/** The release notes dialog when there is one to show (after an update, or asked for): put inside the app's theme. */
@Composable
fun UpdatesHost() {
    Updates.notes?.let { ReleaseNotesDialog(it) }
}

/** Settings › Updates: a card in the app's colors. */
@Composable
fun UpdatesSection(modifier: Modifier = Modifier) {
    val c = Updates.colors
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.panel).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column {
            Text("Updates", color = c.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(if (Updates.selfUpdate) "New versions of ${Updates.app}, from its GitHub page. You have ${Updates.updater.current}."
                 else "You have ${Updates.app} Beta ${Updates.updater.current}. The Beta doesn't update itself.", color = c.muted, fontSize = 13.sp)
        }
        if (Updates.selfUpdate) {
            SwitchLine("Install updates automatically", "Once a day when ${Updates.app} opens. Android may ask you to confirm.", Updates.auto, Updates::changeAuto)
            ButtonLine("Check for updates", if (Updates.busy) "Checking…" else "Check now", enabled = !Updates.busy) { Updates.check() }
            Updates.offer?.let { r ->
                ButtonLine("${Updates.app} ${r.version} is ready", "Install", enabled = !Updates.busy) { Updates.install(r) }
            }
        }
        if (Updates.status.isNotEmpty()) Text(Updates.status, color = c.muted, fontSize = 13.sp)
        ButtonLine("Release notes of this version", "Show") { Updates.showCurrentNotes() }
        SwitchLine("Show the release notes after an update", null, Updates.showNotes, Updates::changeShowNotes)
    }
}

@Composable
private fun SwitchLine(title: String, note: String?, on: Boolean, set: (Boolean) -> Unit) {
    val c = Updates.colors
    Row(Modifier.fillMaxWidth().clickable { set(!on) }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = c.text, fontSize = 15.sp)
            if (note != null) Text(note, color = c.muted, fontSize = 12.sp)
        }
        Switch(checked = on, onCheckedChange = set, colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White, checkedTrackColor = c.accent, uncheckedThumbColor = c.muted,
            uncheckedTrackColor = c.background, uncheckedBorderColor = c.line))
    }
}

@Composable
private fun ButtonLine(title: String, button: String, enabled: Boolean = true, onClick: () -> Unit) {
    val c = Updates.colors
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = c.text, fontSize = 15.sp, modifier = Modifier.weight(1f).padding(end = 12.dp))
        Box(Modifier.clip(RoundedCornerShape(8.dp)).background(if (enabled) c.accent else c.line)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(button, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
    }
}

private val UpdateBg = Color(0xFF3A3970)
private val UpdateFg = Color(0xFFC3C0FF)
private val UpdateDot = Color(0xFFA9A4FF)
private val FixBg = Color(0xFF4D3D16)
private val FixFg = Color(0xFFF5C451)
private val FixDot = Color(0xFFF5B82E)

/** The release notes: "Update" and "Bug fix" groups on a timeline, like the PC apps' window. */
@Composable
fun ReleaseNotesDialog(shown: NotesShown) {
    val c = Updates.colors
    val uri = LocalUriHandler.current
    var dont by remember(shown) { mutableStateOf(false) }
    val items = remember(shown) { ReleaseNotes.parse(shown.release.notes) }

    Dialog(onDismissRequest = { Updates.closeNotes(dont) }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val shape = RoundedCornerShape(14.dp)
        Column(Modifier.fillMaxWidth(0.94f).heightIn(max = 680.dp).clip(shape).background(c.background).border(1.dp, c.line, shape)
            .padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Release notes", color = c.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Box(Modifier.size(40.dp).clip(CircleShape).clickable { Updates.closeNotes(dont) }, contentAlignment = Alignment.Center) {
                    Text("✕", color = c.muted, fontSize = 18.sp)
                }
            }
            Text("Report a bug, request a feature, or share a thought", color = c.accent, fontSize = 14.sp,
                textDecoration = TextDecoration.Underline,
                modifier = Modifier.padding(end = 8.dp).clickable { uri.openUri(Updates.feedbackUrl) })
            Row(Modifier.padding(top = 18.dp, bottom = 12.dp), verticalAlignment = Alignment.Bottom) {
                Text("Version ${shown.release.version}", color = c.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                shown.release.date?.let { Text(it, color = c.muted, fontSize = 14.sp, modifier = Modifier.padding(start = 12.dp)) }
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(end = 8.dp)) {
                if (items.isEmpty()) Text("No notes for this version.", color = c.muted, fontSize = 14.sp)
                items.forEachIndexed { i, item ->
                    NoteRow(item, first = i == 0 || items[i - 1].kind != item.kind, last = i == items.lastIndex || items[i + 1].kind != item.kind)
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 14.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (shown.afterUpdate) Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable { dont = !dont }.padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = dont, onCheckedChange = { dont = it },
                        colors = CheckboxDefaults.colors(checkedColor = c.accent, uncheckedColor = c.muted, checkmarkColor = Color.White))
                    Text("Don't show again", color = c.text, fontSize = 14.sp)
                }
                Spacer(Modifier.weight(1f))
                Box(Modifier.clip(RoundedCornerShape(8.dp)).background(c.panel).border(1.dp, c.line, RoundedCornerShape(8.dp))
                    .clickable { Updates.closeNotes(dont) }.padding(horizontal = 22.dp, vertical = 10.dp)) {
                    Text("Close", color = c.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun NoteRow(item: ReleaseNotes.Item, first: Boolean, last: Boolean) {
    val c = Updates.colors
    val fix = item.kind == ReleaseNotes.Kind.BugFix
    val dot = if (fix) FixDot else UpdateDot
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Box(Modifier.width(76.dp)) {
            if (first) Text(if (fix) "Bug fix" else "Update", color = if (fix) FixFg else UpdateFg, fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(if (fix) FixBg else UpdateBg).padding(horizontal = 10.dp, vertical = 3.dp))
        }
        Box(Modifier.width(24.dp).fillMaxHeight().drawBehind {
            val x = size.width / 2
            val y = 10.dp.toPx()
            val stroke = 1.5.dp.toPx()
            if (!first) drawLine(c.line, Offset(x, 0f), Offset(x, y), stroke)
            if (!last) drawLine(c.line, Offset(x, y), Offset(x, size.height), stroke)
            drawCircle(dot, 4.dp.toPx(), Offset(x, y))
        })
        Text(buildAnnotatedString {
            for ((text, bold) in ReleaseNotes.runs(item.text))
                if (bold) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(text) } else append(text)
        }, color = c.text, fontSize = 14.sp, lineHeight = 20.sp,
            modifier = Modifier.weight(1f).padding(start = 6.dp, bottom = if (last) 18.dp else 10.dp))
    }
}
