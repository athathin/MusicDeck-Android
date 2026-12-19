package com.athathin.musicdeck

import android.app.Application
import android.content.Context
import com.athathin.musicdeck.data.Downloads
import com.athathin.musicdeck.data.Library
import com.athathin.musicdeck.data.Playlists
import com.athathin.musicdeck.data.Prefs
import com.athathin.musicdeck.data.Stats
import com.athathin.musicdeck.playback.Engine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class MusicApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ready(this)
    }

    companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        lateinit var prefs: Prefs
            private set
        private var done = false

        /** Settings, play counts, the player: once, whoever comes first (the app or the playback service). */
        fun ready(context: Context) {
            if (done) return
            done = true
            val app = context.applicationContext
            prefs = Prefs(app)
            Stats.init(app)
            Playlists.root = { prefs.musicFolder }
            Downloads.init(app, { prefs.musicFolder }, { prefs.downloadQuality })
            com.athathin.musicdeck.data.History.root = { prefs.musicFolder }
            com.athathin.musicdeck.data.SavedLinks.root = { prefs.musicFolder }
            com.athathin.musicdeck.data.Lyrics.cacheDir = app.filesDir
            com.athathin.musicdeck.data.Spotify.init(app.filesDir)
            com.athathin.musicdeck.data.Loudness.root = { prefs.musicFolder }
            com.athathin.musicdeck.data.Lyrics.musicRoot = { prefs.musicFolder }
            Engine.init(app, prefs)
            com.athathin.musicdeck.playback.Devices.start(app)
            com.athathin.musicdeck.data.Keeper.init(app, prefs)
            Engine.onChange = { com.athathin.musicdeck.playback.Widget.update(app, force = false) }
            scope.launch { reload(app) }
            // imported YouTube playlists: brought up to date a minute after starting, then every six hours
            scope.launch {
                kotlinx.coroutines.delay(60_000)
                while (true) {
                    runCatching { Playlists.updateAll() }
                    kotlinx.coroutines.delay(6 * 3600_000L)
                }
            }
        }

        /** Reads the songs again (and watches for changes; playlists too). */
        fun reload(context: Context) {
            Library.load(context, prefs.musicFolder)
            Library.watch(context) { prefs.musicFolder }
            runCatching { Playlists.watch() }
            Playlists.touch()
        }
    }
}
