package com.athathin.musicdeck

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.athathin.musicdeck.data.Playlists
import com.athathin.musicdeck.data.Song
import com.athathin.musicdeck.data.Streaming
import com.athathin.musicdeck.playback.Engine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Page { Songs, Albums, Playlists, Stream }

/** What the screens are showing (pages, searches, what's open); the music itself is in [Engine]. */
/** A smart playlist being made (name null) or changed. */
data class SmartEdit(val name: String?, val rules: com.athathin.musicdeck.data.SmartRules)

class MainViewModel : ViewModel() {
    var page by mutableStateOf(Page.Songs)
    var search by mutableStateOf("")
    var album by mutableStateOf<String?>(null)
    var playlist by mutableStateOf<String?>(null)
    var nowPlaying by mutableStateOf(false)
    var nowTab by mutableStateOf(0)   // 0 cover, 1 lyrics, 2 queue
    var settings by mutableStateOf(false)
    var remote by mutableStateOf(false)
    var year by mutableStateOf(false)
    /** The song whose lyrics are being written (the lyrics editor layer), and a count of saves so views read them again. */
    var editLyrics by mutableStateOf<com.athathin.musicdeck.data.Song?>(null)
    var stats by mutableStateOf(false)
    var duplicates by mutableStateOf(false)
    var trimSong by mutableStateOf<com.athathin.musicdeck.data.Song?>(null)
    var speedSong by mutableStateOf<com.athathin.musicdeck.data.Song?>(null)
    var tagCheck by mutableStateOf(false)
    var alarm by mutableStateOf(false)
    var smartEdit by mutableStateOf<SmartEdit?>(null)
    /** Bumped when your own smart playlists change (the lists are worked out again). */
    var smartTick by mutableIntStateOf(0)
    /** Playlist folders folded shut on the Playlists page (this run only). */
    val closedFolders = androidx.compose.runtime.mutableStateListOf<String>()
    var editTags by mutableStateOf<com.athathin.musicdeck.data.Song?>(null)
    var lyricsSaves by mutableIntStateOf(0)
    var pickingFolder by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    /** Songs waiting for "Add to playlist" (the chooser is open while this isn't null). */
    var addingToPlaylist by mutableStateOf<List<Song>?>(null)
    var naming by mutableStateOf<((String) -> Unit)?>(null)
    var namingTitle by mutableStateOf("")
    var namingInitial by mutableStateOf("")

    var streamQuery by mutableStateOf("")
    var streamResults by mutableStateOf<List<Song>>(emptyList())
    var streamStatus by mutableStateOf("")
    var streamBusy by mutableStateOf(false)
    private var streamJob: Job? = null

    fun say(text: String) { message = text }

    /** Listening together: songs into the PC's queue. */
    fun shareWithPc(songs: List<com.athathin.musicdeck.data.Song>, next: Boolean) {
        viewModelScope.launch {
            say(kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.athathin.musicdeck.playback.Together.share(songs, next) })
        }
    }

    /** Searches YouTube (or opens a pasted link); [playFirst] plays the first result like a music bot's "play". */
    fun streamSearch(query: String = streamQuery, playFirst: Boolean = false) {
        val q = query.trim()
        if (q.isEmpty()) return
        streamQuery = q
        streamJob?.cancel()
        streamBusy = true
        val source = com.athathin.musicdeck.MusicApp.prefs.searchSource
        streamStatus = if (Streaming.isLink(q)) "Opening the link…" else "Searching " + (STREAM_SOURCES.firstOrNull { it.first == source }?.second ?: "YouTube") + "…"
        streamJob = viewModelScope.launch {
            try {
                val found = withContext(Dispatchers.IO) { Streaming.search(q, source) }
                streamResults = found
                streamStatus = if (found.isEmpty()) "Nothing found." else "${found.size} results for \"$q\""
                if (playFirst && found.isNotEmpty()) Engine.playList(found, 0)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                streamStatus = "Couldn't search: " + (e.message ?: e.javaClass.simpleName) +
                    if (e is java.io.IOException) " (is the internet on?)" else ""
            } finally {
                streamBusy = false
            }
        }
    }

    /** Saves the playlist link in the search box as a playlist that follows YouTube's. */
    fun importPlaylist(link: String) {
        streamBusy = true
        viewModelScope.launch {
            try {
                val name = withContext(Dispatchers.IO) { Playlists.import(link) }
                say("Saved as the playlist \"$name\": songs added on YouTube come in by themselves")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Couldn't save it: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                streamBusy = false
            }
        }
    }

    fun updatePlaylist(name: String) {
        viewModelScope.launch {
            try {
                val n = withContext(Dispatchers.IO) { Playlists.update(name) }
                say(if (n == 0) "$name is up to date" else "$n new song${if (n == 1) "" else "s"} added to $name")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Couldn't update it: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun download(songs: List<Song>) {
        val added = com.athathin.musicdeck.data.Downloads.add(songs)
        say(when {
            added == 0 -> if (songs.size == 1) "Already saved (or on its way)" else "Already saved (or on their way)"
            added == 1 -> "Downloading to Music/Downloads…"
            else -> "Downloading $added songs to Music/Downloads…"
        })
    }

    /** Asks for a playlist name, then runs [then] with it. */
    fun askName(title: String, initial: String = "", then: (String) -> Unit) {
        namingTitle = title
        namingInitial = initial
        naming = then
    }

    fun newPlaylistWith(songs: List<Song>) = askName("New playlist") { name ->
        Playlists.create(name, songs)
        say(if (songs.isEmpty()) "Made $name" else "Added to $name")
    }
}

/** Where the Stream page searches (the same choices as on the PC). */
val STREAM_SOURCES = listOf("youtube" to "YouTube", "soundcloud" to "SoundCloud", "bandcamp" to "Bandcamp", "all" to "All three")
