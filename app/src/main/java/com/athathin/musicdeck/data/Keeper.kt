package com.athathin.musicdeck.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * "Keep on this phone": playlists whose streamed songs save themselves into Music/Downloads, so the playlist plays with
 * no internet. Runs when a kept playlist gets new songs (a followed playlist updating, say), when the app starts and when
 * the phone gets on Wi-Fi. Only on Wi-Fi unless Settings allows mobile data. Which playlists are kept is this phone's own
 * setting (the PC doesn't download them).
 */
object Keeper {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var prefs: Prefs
    private lateinit var connectivity: ConnectivityManager
    /** Songs that couldn't be saved this time the app runs (a Bandcamp song only for buyers, say): not tried again till next time. */
    private val failed = HashSet<String>()

    @OptIn(FlowPreview::class)
    fun init(context: Context, prefs: Prefs) {
        this.prefs = prefs
        connectivity = context.getSystemService(ConnectivityManager::class.java)
        Downloads.onFailed = { id -> synchronized(failed) { failed += id } }
        scope.launch { delay(20_000); syncNow() }
        scope.launch { Playlists.changed.drop(1).debounce(4_000).collect { syncNow() } }
        runCatching {
            connectivity.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) scope.launch { delay(3_000); syncNow() }
                }
            })
        }
    }

    fun isKept(name: String) = name in prefs.keptPlaylists

    fun setKept(name: String, on: Boolean) {
        prefs.keptPlaylists = if (on) prefs.keptPlaylists + name else prefs.keptPlaylists - name
        Playlists.touch()   // the screens show it
        if (on) scope.launch { synchronized(failed) { failed.clear() }; syncNow() }
    }

    fun renamed(old: String, new: String) { if (isKept(old)) prefs.keptPlaylists = prefs.keptPlaylists - old + new }
    fun deleted(name: String) { if (isKept(name)) prefs.keptPlaylists = prefs.keptPlaylists - name }

    /** Saving is allowed now: on Wi-Fi (or another unmetered network), or on mobile data when Settings says so. */
    fun canSaveNow(): Boolean {
        val caps = connectivity.getNetworkCapabilities(connectivity.activeNetwork ?: return false) ?: return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
        return prefs.keepOnMobile || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /** How many of the playlist's songs are on the phone (own files and saved copies), of how many. */
    fun status(p: Playlist): Pair<Int, Int> = p.songs.count { !it.isStream } to p.songs.size

    /** Queues the streamed songs of every kept playlist that aren't saved yet (in the background). */
    fun sync() { scope.launch { syncNow() } }

    private fun syncNow() {
        val kept = prefs.keptPlaylists
        if (kept.isEmpty() || !canSaveNow()) return
        val songs = kept.flatMap { name -> Playlists.get(name)?.songs.orEmpty() }
            .filter { it.isStream && synchronized(failed) { it.streamId !in failed } && !SavedLinks.savedElsewhereJustNow(it.id) }
            .distinctBy { it.id }
        if (songs.isNotEmpty()) Downloads.add(songs)
    }
}
