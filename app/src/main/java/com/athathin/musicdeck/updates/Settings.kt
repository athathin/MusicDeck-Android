package com.athathin.musicdeck.updates

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.SettingsSuggest
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/** Settings › Appearance › Theme, the same three choices as the PC apps (there: "Follow Windows"). */
enum class ThemeChoice(val label: String) { Dark("Dark"), Light("Light"), System("Follow the phone") }

/**
 * The app's light or dark look. [dark] is Compose state: colors read through it (`if (Look.dark) … else …`) repaint
 * the whole app the moment the theme changes. Call [init] in the activity's onCreate and [FollowLook] in the app's theme.
 */
object Look {
    var choice by mutableStateOf(ThemeChoice.Dark)
        private set
    var dark by mutableStateOf(true)
        internal set
    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences("look", Context.MODE_PRIVATE)
        prefs = p
        choice = runCatching { ThemeChoice.valueOf(p.getString("theme", null) ?: "Dark") }.getOrDefault(ThemeChoice.Dark)
        dark = isDark(context)
    }

    fun choose(theme: ThemeChoice) {
        choice = theme
        prefs?.edit()?.putString("theme", theme.name)?.apply()
    }

    /** Dark or light outside Compose (widgets, notifications): the choice, or the phone's own setting. */
    fun isDark(context: Context): Boolean {
        if (prefs == null) {
            val saved = context.applicationContext.getSharedPreferences("look", Context.MODE_PRIVATE).getString("theme", null)
            choice = runCatching { ThemeChoice.valueOf(saved ?: "Dark") }.getOrDefault(ThemeChoice.Dark)
        }
        return when (choice) {
            ThemeChoice.Dark -> true
            ThemeChoice.Light -> false
            ThemeChoice.System -> (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }
    }

    /** One of two colors, by the look now. */
    fun pick(dark: Color, light: Color) = if (this.dark) dark else light
}

/** Put first in the app's theme: [Look.dark] follows the choice (and the phone's setting), the status bar's icons too. */
@Composable
fun FollowLook() {
    val system = isSystemInDarkTheme()
    Look.dark = when (Look.choice) {
        ThemeChoice.Dark -> true
        ThemeChoice.Light -> false
        ThemeChoice.System -> system
    }
    val view = LocalView.current
    val dark = Look.dark
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
}

/** A section of the app's own in its settings: a row in the list (icon, name, summary) that opens [content]. */
class SettingsPage(val name: String, val icon: ImageVector, val summary: String, val content: @Composable ColumnScope.() -> Unit)

/**
 * The settings, laid out like GameDeck's: a list of sections, each opening a page of cards. After the app's own [pages]
 * come Appearance (the theme, then [appearance] when given), System (updates, then [system], then Uninstall) and
 * Support (Donate, the GitHub page, Report a problem). [onClose] (when given) adds a back arrow to the list.
 */
@Composable
fun DeckSettings(
    pages: List<SettingsPage>,
    modifier: Modifier = Modifier,
    start: String? = null,
    appearance: (@Composable ColumnScope.() -> Unit)? = null,
    system: (@Composable ColumnScope.() -> Unit)? = null,
    onClose: (() -> Unit)? = null,
) {
    val c = Updates.colors
    val all = pages + listOf(
        SettingsPage("Appearance", Icons.Filled.Brush, "Dark, light or the phone's") { Kit.ThemeCard(); appearance?.invoke(this) },
        SettingsPage("System", Icons.Filled.SettingsSuggest, "Updates, uninstall") { SystemPage(system) },
        SettingsPage("Support", Icons.Filled.Favorite, "Donate, report a problem") { SupportPage() },
    )
    var open by rememberSaveable { mutableStateOf(start) }
    val page = all.firstOrNull { it.name == open }

    Column(modifier.fillMaxSize().background(c.background)) {
        if (page == null) {
            if (onClose != null) BackHandler(onBack = onClose)
            Row(Modifier.padding(start = 4.dp, end = 16.dp, top = 4.dp).height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onClose != null) IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = c.text) }
                else Spacer(Modifier.width(12.dp))
                Text("Settings", fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = c.text)
            }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
                   verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (section in all) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.panel)
                            .clickable { open = section.name }.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(section.icon, null, tint = c.accent)
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(section.name, color = c.text, fontWeight = FontWeight.SemiBold)
                            Text(section.summary, color = c.muted, fontSize = 13.sp)
                        }
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = c.muted)
                    }
                }
            }
        } else {
            BackHandler { open = null }
            Row(Modifier.padding(start = 4.dp, end = 16.dp, top = 4.dp).height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { open = null }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = c.text) }
                Text(page.name, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = c.text)
            }
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
                   verticalArrangement = Arrangement.spacedBy(8.dp)) {
                page.content(this)
            }
        }
    }
}

@Composable
private fun ColumnScope.SystemPage(extra: (@Composable ColumnScope.() -> Unit)?) {
    val context = LocalContext.current
    UpdatesSection()
    extra?.invoke(this)
    Kit.Heading("Uninstall")
    Kit.Card {
        Kit.Title("Remove ${Updates.app} from this phone")
        Kit.Note("Android removes the app and everything it keeps on the phone (settings, pairing). Your own files are not touched.")
        Kit.SmallButton("Uninstall ${Updates.app}…", Modifier.padding(top = 10.dp), danger = true) {
            context.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${context.packageName}")))
        }
    }
}

@Composable
private fun SupportPage() {
    val context = LocalContext.current
    val c = Updates.colors
    fun open(url: String) = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    Kit.Card {
        Text("Enjoying ${Updates.app}?", color = c.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        Kit.Note("${Updates.app} is free, with no ads, no account and no tracking. If it makes your day a little nicer, a donation helps keep it going: new features and fixes.",
                 Modifier.padding(top = 6.dp))
        Button(onClick = { open("https://www.paypal.com/paypalme/athathin") }, colors = Kit.accentButton(), modifier = Modifier.padding(top = 14.dp)) {
            Icon(Icons.Filled.Favorite, null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text("Donate with PayPal", fontWeight = FontWeight.SemiBold)
        }
        Kit.Note("Opens paypal.me/athathin in your browser. Any amount is welcome, and thank you!", Modifier.padding(top = 10.dp))
    }
    Kit.Card {
        Kit.Title("${Updates.app} ${Updates.updater.current}")
        Kit.Note("Made by athathin. The code and every version are on GitHub.")
        Kit.Buttons {
            Kit.SmallButton("GitHub page") { open("https://github.com/${Updates.updater.repo}") }
            Kit.SmallButton("Report a problem") { open(Updates.feedbackUrl) }
        }
    }
}

/** The pieces of a settings page, like the PC's setting cards; colors from the app's [Updates.colors]. */
object Kit {
    private val bad get() = Look.pick(Color(0xFFFF6B6B), Color(0xFFC9343A))

    @Composable
    fun Heading(text: String) =
        Text(text, color = Updates.colors.text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, modifier = Modifier.padding(start = 4.dp, top = 12.dp, bottom = 2.dp))

    @Composable
    fun Title(text: String) = Text(text, color = Updates.colors.text, fontSize = 15.sp)

    @Composable
    fun Note(text: String, modifier: Modifier = Modifier) = Text(text, color = Updates.colors.muted, fontSize = 13.sp, modifier = modifier.padding(top = 2.dp))

    @Composable
    fun Card(content: @Composable ColumnScope.() -> Unit) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Updates.colors.panel).padding(16.dp)) { content() }
    }

    @Composable
    fun SwitchCard(title: String, note: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
        val c = Updates.colors
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.panel)
                .selectable(selected = checked, role = Role.Switch, onClick = { onChange(!checked) }).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Title(title)
                if (!note.isNullOrEmpty()) Note(note)
            }
            Spacer(Modifier.width(12.dp))
            Switch(checked = checked, onCheckedChange = null, colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White, checkedTrackColor = c.accent,
                uncheckedThumbColor = c.muted, uncheckedTrackColor = c.background, uncheckedBorderColor = c.line))
        }
    }

    /** Radio choices in a row (they wrap). */
    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    fun <T> Choices(options: List<T>, chosen: T, label: (T) -> String, onPick: (T) -> Unit) {
        val c = Updates.colors
        FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (option in options) {
                Row(
                    Modifier.clip(RoundedCornerShape(50)).selectable(selected = option == chosen, role = Role.RadioButton, onClick = { onPick(option) })
                        .padding(end = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = option == chosen, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = c.accent, unselectedColor = c.muted),
                                modifier = Modifier.padding(10.dp))
                    Text(label(option), color = c.text)
                }
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    fun Buttons(content: @Composable () -> Unit) {
        FlowRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }

    @Composable
    fun SmallButton(text: String, modifier: Modifier = Modifier, danger: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
        val c = Updates.colors
        Button(
            onClick = onClick, enabled = enabled, modifier = modifier.height(40.dp), shape = RoundedCornerShape(10.dp),
            colors = ButtonDefaults.buttonColors(containerColor = c.background, contentColor = if (danger) bad else c.text,
                                                 disabledContainerColor = c.background, disabledContentColor = c.muted),
        ) { Text(text, fontSize = 14.sp) }
    }

    @Composable
    fun accentButton() = ButtonDefaults.buttonColors(containerColor = Updates.colors.accent, contentColor = Color.White)

    /** Appearance › Theme. */
    @Composable
    fun ThemeCard() {
        Heading("Colors")
        Card {
            Title("Theme")
            Choices(ThemeChoice.entries, Look.choice, label = { it.label }, onPick = Look::choose)
        }
    }
}
