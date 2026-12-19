package com.athathin.musicdeck

import com.athathin.musicdeck.updates.Look
import com.athathin.musicdeck.updates.UpdateColors
import com.athathin.musicdeck.updates.Updates
import com.athathin.musicdeck.updates.UpdatesHost
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.athathin.musicdeck.data.Library
import com.athathin.musicdeck.data.Streaming
import com.athathin.musicdeck.playback.Engine
import com.athathin.musicdeck.playback.PlaybackService
import com.athathin.musicdeck.ui.MusicDeckTheme
import com.athathin.musicdeck.ui.Pd
import com.athathin.musicdeck.ui.Screen
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()
    private var controller: ListenableFuture<MediaController>? = null
    private var handled: String? = null

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("handled", handled)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MusicApp.ready(this)
        enableEdgeToEdge()
        // a new song or link is handled once (not again when Android recreates the screen, or from recent apps)
        handled = savedInstanceState?.getString("handled")
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) handle(intent)
        Look.init(this)
        Updates.init(this, "MusicDeck", selfUpdate = true) { UpdateColors(Pd.Background, Pd.Panel, Pd.Line, Pd.Text, Pd.Muted, Pd.Accent) }
        setContent {
            MusicDeckTheme {
                UpdatesHost()
                Box(Modifier.fillMaxSize().background(Pd.Background)) {
                    Screen(vm, this@MainActivity)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        com.athathin.musicdeck.playback.Devices.visible.value = true
        // connecting to the playback service starts it: it shows the notification while music plays, also after the app closes
        controller = MediaController.Builder(this, SessionToken(this, android.content.ComponentName(this, PlaybackService::class.java))).buildAsync()
    }

    override fun onResume() {
        super.onResume()
        // back from "All files access": read the songs
        if (hasFiles()) MusicApp.scope.launch { MusicApp.reload(this@MainActivity) }
    }

    override fun onStop() {
        com.athathin.musicdeck.playback.Devices.visible.value = false
        controller?.let { MediaController.releaseFuture(it) }
        controller = null
        Engine.save()
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /** A song opened with MusicDeck plays; a YouTube link shared to it plays (or a playlist link opens). */
    private fun handle(intent: Intent?) {
        intent ?: return
        val key = intent.action + "|" + intent.dataString + "|" + intent.getStringExtra(Intent.EXTRA_TEXT)
        if (intent.action !in setOf(Intent.ACTION_VIEW, Intent.ACTION_SEND) || key == handled) return
        handled = key
        when (intent.action) {
            Intent.ACTION_VIEW -> {
                val uri = intent.data ?: return
                val path = pathOf(uri) ?: return vm.say("MusicDeck can only open songs stored on the phone.")
                Engine.playList(listOf(Library.get(path) ?: Library.read(path)))
                vm.nowPlaying = true
            }
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
                val link = Regex("""https?://\S+""").find(text)?.value ?: text
                if (!Streaming.isLink(link)) return vm.say("That isn't a YouTube, SoundCloud, Bandcamp or Spotify link.")
                vm.page = Page.Stream
                vm.streamSearch(link, playFirst = Streaming.songIdFromLink(link) != null)
            }
        }
    }

    private fun pathOf(uri: Uri): String? {
        if (uri.scheme == "file") return uri.path
        return runCatching {
            contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()?.takeIf { File(it).exists() }
    }

    fun hasFiles(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager() else true

    /** Android's "All files access" page for MusicDeck (songs, and playlists and lyrics, which are plain files). */
    fun askForFiles() {
        MusicApp.prefs.askedFiles = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))) }
                .onFailure { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        } else {
            requestPermissions(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
        }
    }

    fun openLink(url: String) = runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}
